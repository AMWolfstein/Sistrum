package com.amwolfstein.sistrum.player
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.LruCache
import com.amwolfstein.sistrum.MainActivity
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.SistrumApplication
import com.amwolfstein.sistrum.library.listening.ListeningEffect
import com.amwolfstein.sistrum.library.listening.PlaybackListeningTracker
import com.amwolfstein.sistrum.library.metadata.MetadataRecoveryGate
import com.amwolfstein.sistrum.library.playlists.AndroidPlaylistRuntime
import com.amwolfstein.sistrum.library.playlists.FavoriteUpdates
import com.amwolfstein.sistrum.library.scan.LibraryRuntimeHost
import com.amwolfstein.sistrum.library.storage.LocalAnalysisRepository
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.StorageStatus
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.lyrics.LyricsLibraryService
import com.amwolfstein.sistrum.lyrics.SafLocalLyricsFiles
import com.amwolfstein.sistrum.mood.MoodRadioBatchSize
import com.amwolfstein.sistrum.mood.MoodRadioCandidateLimit
import com.amwolfstein.sistrum.mood.MoodRadioRefillThreshold
import com.amwolfstein.sistrum.mood.MoodRadioTrack
import com.amwolfstein.sistrum.mood.selectMoodRadioCandidates
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionNext
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionPrevious
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionTogglePlayPause
import com.amwolfstein.sistrum.player.PlaybackService.Companion.BackgroundPreferenceActions
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ChannelId
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ForegroundCommandActions
import com.amwolfstein.sistrum.player.PlaybackService.Companion.LegacyTrackAdvanceChannelId
import com.amwolfstein.sistrum.player.PlaybackService.Companion.NotificationId
import com.amwolfstein.sistrum.player.PlaybackService.Companion.NowPlayingArtworkSizePx
import com.amwolfstein.sistrum.player.PlaybackService.Companion.RemoteExtra
import com.amwolfstein.sistrum.player.PlaybackService.Companion.TrackAdvanceSilentChannelId
import com.amwolfstein.sistrum.player.PlaybackService.Companion.intent
import com.amwolfstein.sistrum.player.PlaybackService.Companion.nowPlayingArtworkCache
import com.amwolfstein.sistrum.player.PlaybackService.Companion.state
import com.amwolfstein.sistrum.widget.PlayerWidget
import com.amwolfstein.sistrum.widget.PlayerWidgetSnapshot
import com.amwolfstein.sistrum.widget.playerWidgetSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import android.media.session.PlaybackState as AndroidMediaPlaybackState
import com.amwolfstein.sistrum.library.listening.PlaybackEndReason as ListeningEndReason
import com.amwolfstein.sistrum.logging.SistrumLog as Log

internal suspend fun PlaybackService.notifyAdvance(
    previous: String?,
    item: PlaybackItem,
) {
    if (previous == null || !shouldNotifyTrackChange(previous, item.trackId)) return
    if (!playbackPreferences.settings.first().autoAdvanceNotifications) return
    val manager = getSystemService(NotificationManager::class.java)
    if (!manager.areNotificationsEnabled()) return
    // Desktop asks only for an alert, so the notice never makes a sound over
    // the music. Android freezes a channel's sound once created, so an
    // install carrying the old sounding channel moves to a fresh silent one.
    val channel = trackAdvanceChannel(manager) ?: return
    val notice =
        Notification
            .Builder(this, channel)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(
                item.title
                    .ifBlank { File(item.audioPath).nameWithoutExtension }
                    .ifBlank { getString(R.string.widget_unknown_track) },
            ).setContentText(
                item.artist.ifBlank { getString(R.string.widget_unknown_artist) } + " • " +
                    item.album.ifBlank { getString(R.string.album_unknown_title) },
            ).setLargeIcon(loadNowPlayingArtwork(item.artworkPath))
            .setContentIntent(nowPlayingContentIntent())
            .setAutoCancel(true)
            .build()
    runCatching { manager.notify("track-advance-${UUID.randomUUID()}", NotificationId, notice) }
        .onFailure { Log.w(PlaybackLogTag, "Track notification unavailable", it) }
}

/** Null when the user disabled the channel: that choice must not be bypassed. */
internal fun PlaybackService.trackAdvanceChannel(manager: NotificationManager): String? {
    val current = manager.getNotificationChannel(TrackAdvanceSilentChannelId)
    if (current != null) {
        return current.takeUnless { it.importance == NotificationManager.IMPORTANCE_NONE }?.id
    }
    val legacy = manager.getNotificationChannel(LegacyTrackAdvanceChannelId)
    if (legacy != null) {
        if (legacy.importance == NotificationManager.IMPORTANCE_NONE) return null
        // An old install created this channel with sound/vibration, and
        // Android ignores attempts to change those flags in place.
        if (legacy.sound != null || legacy.shouldVibrate()) {
            val importance =
                legacy.importance.takeIf {
                    it != NotificationManager.IMPORTANCE_NONE && it != NotificationManager.IMPORTANCE_UNSPECIFIED
                } ?: NotificationManager.IMPORTANCE_DEFAULT
            createSilentTrackAdvanceChannel(manager, TrackAdvanceSilentChannelId, importance)
            manager.deleteNotificationChannel(LegacyTrackAdvanceChannelId)
            return TrackAdvanceSilentChannelId
        }
        return legacy.id
    }
    createSilentTrackAdvanceChannel(manager, LegacyTrackAdvanceChannelId, NotificationManager.IMPORTANCE_DEFAULT)
    return LegacyTrackAdvanceChannelId
}

internal fun PlaybackService.createSilentTrackAdvanceChannel(
    manager: NotificationManager,
    id: String,
    importance: Int,
) {
    manager.createNotificationChannel(
        NotificationChannel(id, getString(R.string.track_advance), importance)
            .apply {
                setSound(null, null)
                enableVibration(false)
            },
    )
}

/**
 * Whether this command must show the temporary foreground notification.
 * The decision uses the real promotion state, never a published `Paused`
 * state from a restore whose decoder has not opened yet.
 */
internal fun PlaybackService.needsForegroundPlaceholder(
    action: String,
    intent: Intent,
): Boolean {
    if (action !in ForegroundCommandActions) return false
    if (foreground.isForegroundShown()) return false
    if (intent.getBooleanExtra(RemoteExtra, false)) return true
    if (!storageReady()) return true
    if (state.value !is PlaybackState.Idle) return true
    return action !in BackgroundPreferenceActions
}

internal fun PlaybackService.showForeground(item: PlaybackItem) {
    createChannel()
    foreground.promote {
        startForeground(NotificationId, notification(item), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }
}

/**
 * Satisfies the foreground-service deadline before the database is open.
 * The real track notification replaces it as soon as playback starts.
 */
internal fun PlaybackService.showStartupForeground() {
    createChannel()
    val notification =
        Notification
            .Builder(this, ChannelId)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(getString(R.string.playback_notification_preparing))
            .setContentIntent(nowPlayingContentIntent())
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setStyle(Notification.MediaStyle().setMediaSession(mediaSession.sessionToken))
            .build()
    startForeground(NotificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
}

internal fun PlaybackService.hasPlaybackPresentation(): Boolean =
    when (state.value) {
        is PlaybackState.Playing, is PlaybackState.Paused, is PlaybackState.Preparing -> true
        else -> false
    }

internal fun PlaybackService.storageReady(): Boolean = (application as SistrumApplication).storage.status.value is StorageStatus.Ready

internal fun PlaybackService.storageFailed(): Boolean = (application as SistrumApplication).storage.status.value is StorageStatus.Failed

internal fun PlaybackService.updateNotification() {
    val item =
        when (val current = state.value) {
            is PlaybackState.Playing -> current.item
            is PlaybackState.Paused -> current.item
            else -> return
        }
    getSystemService(NotificationManager::class.java).notify(NotificationId, notification(item))
}

/** Publishes metadata and transport state to Android System Now Playing surfaces. */
internal fun PlaybackService.publishNowPlaying(
    item: PlaybackItem,
    state: Int,
    positionMs: Long,
    durationMs: Long,
) {
    mediaSession.isActive = true
    val metadata =
        MediaMetadata
            .Builder()
            .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, item.trackId)
            .putString(MediaMetadata.METADATA_KEY_TITLE, item.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, item.artist)
            .apply { if (item.album.isNotBlank()) putString(MediaMetadata.METADATA_KEY_ALBUM, item.album) }
            .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
    loadNowPlayingArtwork(item.artworkPath)?.let { artwork ->
        metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artwork)
        metadata.putBitmap(MediaMetadata.METADATA_KEY_ART, artwork)
        metadata.putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, artwork)
    }
    mediaSession.setMetadata(metadata.build())
    mediaSession.setPlaybackState(androidPlaybackState(state, positionMs))
    Log.d(PlaybackLogTag, "Published Android Now Playing id=${item.trackId} state=$state")
}

internal fun PlaybackService.updateNowPlayingTransportState() {
    when (val current = state.value) {
        is PlaybackState.Playing -> {
            mediaSession.setPlaybackState(
                androidPlaybackState(AndroidMediaPlaybackState.STATE_PLAYING, decoder?.positionMs() ?: current.positionMs),
            )
        }

        is PlaybackState.Paused -> {
            mediaSession.setPlaybackState(
                androidPlaybackState(AndroidMediaPlaybackState.STATE_PAUSED, decoder?.positionMs() ?: current.positionMs),
            )
        }

        else -> {
            Unit
        }
    }
}

internal fun PlaybackService.refreshPlaybackPosition() {
    val current = state.value as? PlaybackState.Playing ?: return
    val positionMs = decoder?.positionMs()?.let { clampSeekPosition(it, current.durationMs) } ?: return
    if (positionMs == current.positionMs) return
    state.value = current.copy(positionMs = positionMs)
    mediaSession.setPlaybackState(androidPlaybackState(AndroidMediaPlaybackState.STATE_PLAYING, positionMs))
}

internal fun PlaybackService.enqueueListening(effects: List<ListeningEffect>?) {
    if (effects.isNullOrEmpty()) return
    listeningRuntime.recorder.submit(effects)
}

internal fun PlaybackService.listeningReason(reason: PlaybackEndReason): ListeningEndReason =
    when (reason) {
        PlaybackEndReason.COMPLETED -> ListeningEndReason.COMPLETED
        PlaybackEndReason.SKIPPED -> ListeningEndReason.SKIPPED
        PlaybackEndReason.STOPPED -> ListeningEndReason.STOPPED
    }

internal fun PlaybackService.finishListeningCrossfade() {
    fadeJob?.cancel()
    fadeJob = null
    listeningFadeOutgoing ?: return
    enqueueListening(listeningTracker?.crossfadeFinished(System.currentTimeMillis(), SystemClock.elapsedRealtime()))
    listeningFadeOutgoing = null
    listeningFadeStartedAt = 0
    listeningFadeStartedElapsed = 0
    listeningFadeMaxMs = 0
}

internal fun PlaybackService.androidPlaybackState(
    state: Int,
    positionMs: Long,
): AndroidMediaPlaybackState =
    AndroidMediaPlaybackState
        .Builder()
        .setActions(
            AndroidMediaPlaybackState.ACTION_PLAY or
                AndroidMediaPlaybackState.ACTION_PAUSE or
                AndroidMediaPlaybackState.ACTION_PLAY_PAUSE or
                AndroidMediaPlaybackState.ACTION_SKIP_TO_NEXT or
                AndroidMediaPlaybackState.ACTION_SKIP_TO_PREVIOUS or
                AndroidMediaPlaybackState.ACTION_SEEK_TO or
                AndroidMediaPlaybackState.ACTION_STOP,
        ).setActiveQueueItemId(activeQueueItemId(queue.snapshot()))
        .setState(state, positionMs, if (state == AndroidMediaPlaybackState.STATE_PLAYING) 1f else 0f)
        .build()

internal fun PlaybackService.loadNowPlayingArtwork(path: String?): Bitmap? {
    if (path.isNullOrBlank()) return null
    nowPlayingArtworkCache.get(path)?.let { return it }
    val artwork =
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sampleSize = 1
            while (bounds.outWidth / (sampleSize * 2) >= NowPlayingArtworkSizePx &&
                bounds.outHeight / (sampleSize * 2) >= NowPlayingArtworkSizePx
            ) {
                sampleSize *= 2
            }
            BitmapFactory.decodeFile(
                path,
                BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            )
        }.getOrNull()
    if (artwork != null) {
        nowPlayingArtworkCache.put(path, artwork)
    } else {
        Log.w(PlaybackLogTag, "now_playing_artwork_decode_failed")
    }
    return artwork
}

internal fun PlaybackService.notification(item: PlaybackItem): Notification {
    val playing = playsNow(state.value)
    val previous =
        Notification.Action
            .Builder(
                Icon.createWithResource(this, R.drawable.ic_widget_previous),
                getString(R.string.player_previous),
                commandPendingIntent(ActionPrevious, 201),
            ).build()
    val toggle =
        Notification.Action
            .Builder(
                Icon.createWithResource(this, if (playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play),
                getString(if (playing) R.string.player_pause else R.string.player_play),
                commandPendingIntent(ActionTogglePlayPause, 202),
            ).build()
    val next =
        Notification.Action
            .Builder(
                Icon.createWithResource(this, R.drawable.ic_widget_next),
                getString(R.string.player_next),
                commandPendingIntent(ActionNext, 203),
            ).build()
    return Notification
        .Builder(this, ChannelId)
        .setSmallIcon(R.drawable.ic_launcher_monochrome)
        .setContentTitle(item.title)
        .setContentText(item.artist)
        .setContentIntent(nowPlayingContentIntent())
        .setVisibility(Notification.VISIBILITY_PUBLIC)
        .setOnlyAlertOnce(true)
        .setOngoing(true)
        // Android 12/12L takes the notification buttons from the
        // notification itself; newer versions also mirror the session.
        .addAction(previous)
        .addAction(toggle)
        .addAction(next)
        .setStyle(
            Notification
                .MediaStyle()
                .setMediaSession(mediaSession.sessionToken)
                .setShowActionsInCompactView(0, 1, 2),
        ).build()
}

/** Notification actions target the same service, even after process death. */
internal fun PlaybackService.commandPendingIntent(
    action: String,
    requestCode: Int,
): PendingIntent =
    PendingIntent.getForegroundService(
        this,
        requestCode,
        intent(this, action)
            .putExtra(RemoteExtra, true)
            .setData(Uri.parse("sistrum-notification:$action")),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

internal fun PlaybackService.nowPlayingContentIntent(): PendingIntent =
    PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

internal fun PlaybackService.createChannel() {
    getSystemService(NotificationManager::class.java).createNotificationChannel(
        NotificationChannel(ChannelId, getString(R.string.playback_notification_channel), NotificationManager.IMPORTANCE_LOW),
    )
}
