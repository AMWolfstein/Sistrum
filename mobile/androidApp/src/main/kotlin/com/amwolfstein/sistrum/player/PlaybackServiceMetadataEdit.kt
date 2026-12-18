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
import com.amwolfstein.sistrum.player.PlaybackService.Companion.intent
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

/** Loads what was held back, following the transport intent the visible state carries. */
internal suspend fun PlaybackService.releaseHeld() {
    val held = metadataEditHeld
    val newAttempt = metadataEditNewAttempt
    val skipBackwards = heldSkipBackwards
    metadataEditHeld = false
    metadataEditNewAttempt = false
    val current = state.value
    val positionMs =
        when (current) {
            is PlaybackState.Playing -> current.positionMs
            is PlaybackState.Paused -> current.positionMs
            else -> null
        }
    // Stopped, untouched, or already reloaded by a later command: nothing to restore.
    if (!held || positionMs == null || decoder != null) {
        preloadNext()
        return
    }
    playCurrent(
        startPositionMs = positionMs,
        startPaused = true,
        preserveSeekedToEnd = true,
        skipOnFailure = true,
        skipBackwards = skipBackwards,
        newAttempt = newAttempt,
        requestFocus = false,
    )
    if (current is PlaybackState.Playing && state.value is PlaybackState.Paused) resumeCurrent()
    reloadCurrentLyrics()
    publishQueue()
}

internal fun PlaybackService.holdCurrent(
    item: PlaybackItem,
    positionMs: Long,
    paused: Boolean,
    newAttempt: Boolean,
    skipBackwards: Boolean,
) {
    cancelPreload()
    decoder?.close()
    decoder = null
    metadataEditHeld = true
    heldSkipBackwards = skipBackwards
    if (newAttempt) metadataEditNewAttempt = true
    publishHeld(item, positionMs, maxOf(item.durationMs, positionMs), playing = !paused)
    showForeground(item)
}

/**
 * True when no decoder may open [item] yet. Recovery runs without the command lock, so other
 * commands and service teardown never wait for slow storage.
 */
internal fun PlaybackService.holdForRecovery(item: PlaybackItem): Boolean {
    if (item.trackId == recoveringTrackId) return true
    val gate = application as? MetadataRecoveryGate ?: return false
    if (item.trackId == recoveryRefusedTrackId || !gate.needsRecovery(item.audioPath)) return false
    recoveringTrackId = item.trackId
    recoveryWait?.cancel()
    recoveryWait =
        scope.launch {
            val restored =
                try {
                    gate.awaitRecovery(item.audioPath)
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.w(PlaybackLogTag, "Unable to recover id=${item.trackId}", error)
                    false
                }
            commandMutex.withLock {
                if (recoveringTrackId != item.trackId) return@withLock
                recoveringTrackId = null
                if (!restored) recoveryRefusedTrackId = item.trackId
                releaseHeld()
                recoveryRefusedTrackId = null
            }
        }
    return true
}

internal fun PlaybackService.heldPositionMs(): Long {
    if (metadataEditTrackId == null && recoveringTrackId == null) return 0L
    return when (val current = state.value) {
        is PlaybackState.Playing -> current.positionMs
        is PlaybackState.Paused -> current.positionMs
        else -> 0L
    }
}

internal fun PlaybackService.publishHeld(
    item: PlaybackItem,
    positionMs: Long,
    durationMs: Long,
    playing: Boolean,
) {
    state.value =
        if (playing) {
            PlaybackState.Playing(item, positionMs, durationMs)
        } else {
            PlaybackState.Paused(item, positionMs, durationMs)
        }
    publishNowPlaying(
        item,
        if (playing) AndroidMediaPlaybackState.STATE_PLAYING else AndroidMediaPlaybackState.STATE_PAUSED,
        positionMs,
        durationMs,
    )
    updateWakeLock()
    updateNotification()
}

/** A file left torn by an interrupted edit is restored before any decoder opens it. */
internal suspend fun PlaybackService.awaitFileRecovery(item: PlaybackItem) {
    (application as? MetadataRecoveryGate)?.awaitRecovery(item.audioPath)
}
