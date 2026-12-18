package com.amwolfstein.sistrum.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaDescription
import android.media.browse.MediaBrowser
import android.media.session.MediaSession
import android.os.Bundle
import android.os.Process
import android.service.media.MediaBrowserService
import android.widget.Toast
import com.amwolfstein.sistrum.MainActivity
import com.amwolfstein.sistrum.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import android.media.session.PlaybackState as AndroidMediaPlaybackState
import com.amwolfstein.sistrum.logging.SistrumLog as Log

/**
 * System media resumption. System UI binds here, reads the last track and
 * presses Play on this session. The player itself is then started on its own,
 * so it outlives this binding, and its command service stays private.
 */
class MediaResumptionService : MediaBrowserService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaSession

    override fun onCreate() {
        super.onCreate()
        session =
            MediaSession(this, "SistrumResumption").apply {
                // Opening the card opens the app, which shows the saved track.
                setSessionActivity(
                    PendingIntent.getActivity(
                        this@MediaResumptionService,
                        ResumeRequestCode,
                        Intent(this@MediaResumptionService, MainActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
                setCallback(
                    object : MediaSession.Callback() {
                        override fun onPlay() {
                            startPlayback()
                        }
                    },
                )
                setPlaybackState(
                    AndroidMediaPlaybackState
                        .Builder()
                        .setActions(AndroidMediaPlaybackState.ACTION_PLAY or AndroidMediaPlaybackState.ACTION_PLAY_PAUSE)
                        .setState(AndroidMediaPlaybackState.STATE_PAUSED, 0L, 0f)
                        .build(),
                )
            }
        setSessionToken(session.sessionToken)
    }

    override fun onDestroy() {
        scope.cancel()
        session.release()
        super.onDestroy()
    }

    /** Replaced in tests to stand in for the system refusing the start. */
    internal var startPlayer: (Intent) -> Unit = { startForegroundService(it) }

    /** A remote start, so the player shows its foreground notification before any heavy work. */
    private fun startPlayback() {
        val resume =
            PlaybackService
                .intent(this, PlaybackService.ActionResume)
                .putExtra(PlaybackService.RemoteExtra, true)
        runCatching { startPlayer(resume) }.onFailure {
            Log.w(PlaybackLogTag, "Unable to start resumed playback", it)
            offerResume(resume)
        }
    }

    /**
     * Android 12 and 12L can refuse a start from the background. A tap on a
     * notification is always allowed to start the player. When the user has
     * blocked that notification, a short message points them to the app
     * instead. Android may also hide the message if every notification of the
     * app is off; the media card and the app itself still open the saved track.
     */
    private fun offerResume(resume: Intent) {
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(
                    PlaybackService.ChannelId,
                    getString(R.string.playback_notification_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
            val tap =
                PendingIntent.getForegroundService(
                    this,
                    ResumeRequestCode,
                    resume,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            val blocked =
                !manager.areNotificationsEnabled() ||
                    manager.getNotificationChannel(PlaybackService.ChannelId)?.importance ==
                    NotificationManager.IMPORTANCE_NONE
            if (blocked) {
                Toast.makeText(this, R.string.playback_open_app_to_resume, Toast.LENGTH_LONG).show()
                return@runCatching
            }
            manager.notify(
                ResumeNotificationId,
                Notification
                    .Builder(this, PlaybackService.ChannelId)
                    .setSmallIcon(R.drawable.ic_launcher_monochrome)
                    .setContentTitle(getString(R.string.app_name))
                    .setContentText(getString(R.string.player_play))
                    .setContentIntent(tap)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setAutoCancel(true)
                    .build(),
            )
        }.onFailure { Log.w(PlaybackLogTag, "Unable to offer resumed playback", it) }
    }

    override fun onGetRoot(
        clientPackageName: String,
        clientUid: Int,
        rootHints: Bundle?,
    ): BrowserRoot? {
        if (!isTrustedBrowserClient(clientPackageName, clientUid)) return null
        val recent = rootHints?.getBoolean(BrowserRoot.EXTRA_RECENT) == true
        val extras = if (recent) Bundle().apply { putBoolean(BrowserRoot.EXTRA_RECENT, true) } else null
        return BrowserRoot(ResumptionRootId, extras)
    }

    override fun onLoadChildren(
        parentId: String,
        result: Result<List<MediaBrowser.MediaItem>>,
    ) {
        if (parentId != ResumptionRootId) {
            result.sendResult(emptyList())
            return
        }
        result.detach()
        scope.launch {
            val items =
                runCatching { withContext(Dispatchers.IO) { listOfNotNull(resumableMediaItem()) } }
                    .onFailure { Log.w(PlaybackLogTag, "Unable to answer media resumption request", it) }
                    .getOrDefault(emptyList())
            runCatching { result.sendResult(items) }
        }
    }

    private fun isTrustedBrowserClient(
        clientPackageName: String,
        clientUid: Int,
    ): Boolean =
        runCatching {
            if (clientUid == Process.myUid() && clientPackageName == packageName) return@runCatching true
            if (clientPackageName != SystemUiPackage) return@runCatching false
            val packages = packageManager.getPackagesForUid(clientUid) ?: return@runCatching false
            if (packages.none { it == clientPackageName }) return@runCatching false
            packageManager.checkSignatures("android", SystemUiPackage) == PackageManager.SIGNATURE_MATCH
        }.getOrDefault(false)

    /** Only the last track is resumable; no library browsing is exposed. */
    private suspend fun resumableMediaItem(): MediaBrowser.MediaItem? {
        val item = PlaybackService.state.value.liveItem() ?: loadSavedPlayback(this)?.item ?: return null
        val title =
            item.title
                .ifBlank { File(item.audioPath).nameWithoutExtension }
                .ifBlank { getString(R.string.widget_unknown_track) }
        val icon = decodeSampledArtwork(item.artworkPath, ArtworkSizePx) ?: appIcon()
        val description =
            MediaDescription
                .Builder()
                .setMediaId(item.trackId)
                .setTitle(title)
                .setSubtitle(item.artist.ifBlank { getString(R.string.widget_unknown_artist) })
                .apply { if (icon != null) setIconBitmap(icon) }
                .build()
        return MediaBrowser.MediaItem(description, MediaBrowser.MediaItem.FLAG_PLAYABLE)
    }

    private fun PlaybackState.liveItem(): PlaybackItem? =
        when (this) {
            is PlaybackState.Preparing -> item
            is PlaybackState.Playing -> item
            is PlaybackState.Paused -> item
            else -> null
        }

    private fun appIcon(): Bitmap? =
        runCatching {
            val drawable = packageManager.getApplicationIcon(packageName)
            Bitmap.createBitmap(AppIconSizePx, AppIconSizePx, Bitmap.Config.ARGB_8888).also {
                drawable.setBounds(0, 0, AppIconSizePx, AppIconSizePx)
                drawable.draw(Canvas(it))
            }
        }.getOrNull()

    internal companion object {
        const val ResumeNotificationId = 2010
        private const val ResumeRequestCode = 2010
        private const val ResumptionRootId = "sistrum-resumption"
        private const val SystemUiPackage = "com.android.systemui"
        private const val ArtworkSizePx = 512
        private const val AppIconSizePx = 96
    }
}
