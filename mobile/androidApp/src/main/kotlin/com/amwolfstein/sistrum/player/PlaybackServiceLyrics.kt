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
import com.amwolfstein.sistrum.player.PlaybackService.Companion.lyricsGeneration
import com.amwolfstein.sistrum.player.PlaybackService.Companion.lyricsLock
import com.amwolfstein.sistrum.player.PlaybackService.Companion.lyricsPlay
import com.amwolfstein.sistrum.player.PlaybackService.Companion.lyricsState
import com.amwolfstein.sistrum.player.PlaybackService.Companion.publishLoadedLyrics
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

/**
 * Desktop `PlaybackService.requestLyrics`: one app-owned lyric per current track, cancelled when
 * the track changes. Every lyric surface reads this flow instead of resolving on its own.
 */
internal suspend fun PlaybackService.loadLyrics(
    trackId: String,
    generation: Int,
    force: Boolean = false,
) {
    val previous = lyricsState.value.takeIf { it.trackId == trackId }?.lyric
    if (!publishLoadedLyrics(generation, PlaybackLyricsState(trackId, previous, loading = true))) return
    try {
        val lyric =
            lyricsLibrary.resolve(trackId, force = force) {
                lyricsGeneration.get() == generation && state.value.trackIdOrNull() == trackId
            }
        publishLoadedLyrics(generation, PlaybackLyricsState(trackId, lyric))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        if (publishLoadedLyrics(generation, PlaybackLyricsState(trackId, previous, failed = true))) {
            Log.w(PlaybackLogTag, "Lyrics could not be loaded track=$trackId", failure)
        }
    }
}

/** Desktop `PlaybackService.refreshLyrics(trackID:)`: only the current track reloads, bypassing its cache. */
internal fun PlaybackService.refreshCurrentLyrics(trackId: String) {
    if (state.value.trackIdOrNull() != trackId) return
    synchronized(lyricsLock) { lyricsGeneration.incrementAndGet() }
    reloadCurrentLyrics(force = true)
}
