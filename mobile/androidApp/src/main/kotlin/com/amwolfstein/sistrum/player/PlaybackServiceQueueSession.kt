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
import com.amwolfstein.sistrum.player.PlaybackService.Companion.maxQueueSize
import com.amwolfstein.sistrum.player.PlaybackService.Companion.mutedState
import com.amwolfstein.sistrum.player.PlaybackService.Companion.queueState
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

/** The caller holds [commandMutex]. Applies the limit that is saved now. */
internal suspend fun PlaybackService.applySavedQueueLimit() {
    val preferred = playbackPreferences.maxQueueSize.first() ?: return
    if (queue.maxSize == preferred) return
    // With nothing queued there is nothing to trim, and publishing could
    // save an empty queue over a session that is still being restored.
    if (queue.snapshot().originalTrackIds.isEmpty()) useQueueLimit(preferred) else applyMaxQueueSize(preferred)
}

/** The caller holds [commandMutex]. Only for a queue that is empty or about to be adopted. */
internal fun PlaybackService.useQueueLimit(size: Int) {
    queue.setMaxSize(size)
    maxQueueSize.value = size
}

/** [useQueueLimit] with the saved preference; false when none is saved or readable. */
internal suspend fun PlaybackService.useSavedQueueLimit(): Boolean {
    useQueueLimit(playbackPreferences.maxQueueSize.first() ?: return false)
    return true
}

/**
 * A queue-size edit keeps the prepared next deck unless it changes which
 * item follows the current one. A pending native hand-off is settled first,
 * so its identity is never dropped.
 */
internal suspend fun PlaybackService.applyMaxQueueSize(size: Int) {
    val output = decoder
    if (output != null && size < queue.maxSize && !output.isCrossfading()) {
        dependencies.beforeQueueResizePreloadRelease()
    }
    consumeNativeTransition()
    val target = preloadTarget
    if (target != null && target.first != queue.peekNextAtMaxSize(size)) {
        // The native guard is the authority: if it refuses, a promotion
        // won after the settle above and still needs its identity.
        val deckId = decoder?.preloadedDeckId ?: 0L
        if (deckId != 0L && decoder?.clearPreloaded(deckId) == false) consumeNativeTransition()
        cancelPreload()
    }
    queue.setMaxSize(size)
    maxQueueSize.value = size
    publishQueue()
    // If trimming removed the outgoing side, a still-running fade has no
    // valid partner and must be snapped; otherwise leave it alone.
    val outgoing = listeningFadeOutgoing
    if (outgoing != null && outgoing !in queue.snapshot().activeTrackIds) {
        finishListeningCrossfade()
        clearArtworkCrossfade()
        decoder?.snapCrossfade()
    }
    // The same next item with a new neighbour keeps its deck; only the
    // neighbour-dependent gain is recalculated.
    val next = queue.peekNext()
    if (next != null && preloadedItem != null && preloadTarget?.first == next) {
        val resized = next to followingId()
        if (resized != preloadTarget) {
            preloadTarget = resized
            playbackDeckGains.refresh()
        }
    }
    preloadNext()
}

internal fun PlaybackService.publishQueue() {
    val snapshot = queue.snapshot()
    maxQueueSize.value = queue.maxSize
    queueState.value = snapshot
    publishSessionQueue(snapshot)
    updateNowPlayingTransportState()
    // Capture before the asynchronous DataStore write. A later command can
    // close the decoder, but cannot change this immutable session snapshot.
    // Never persist a queue while the database has not opened: an empty
    // snapshot would erase the saved session a retry could restore.
    if (storageReady()) {
        sessionWriter.submit(currentSession(snapshot))
    }
    requestMoodRadioRefill()
}

/**
 * Titles for the system media queue are a library read, so it runs outside
 * the command lock. Only the newest snapshot is published.
 */
internal fun PlaybackService.publishSessionQueue(snapshot: PlaybackQueueSnapshot) {
    val ticket = synchronized(queueMetadataLock) { ++queueMetadataTicket }
    queueMetadataJob?.cancel()
    queueMetadataJob =
        scope.launch {
            val tracks =
                runCatching { AndroidPlaybackRuntime.requireLibrary().items(snapshot.activeTrackIds) }
                    .getOrDefault(emptyList())
                    .associateBy(PlaybackItem::trackId)
            ensureActive()
            val items =
                snapshot.activeTrackIds.mapIndexedNotNull { index, trackId ->
                    tracks[trackId]?.let { track ->
                        MediaSession.QueueItem(
                            MediaDescription
                                .Builder()
                                .setMediaId(track.trackId)
                                .setTitle(track.title)
                                .setSubtitle(track.artist)
                                .setDescription(track.album)
                                .build(),
                            index.toLong(),
                        )
                    }
                }
            synchronized(queueMetadataLock) {
                if (ticket == queueMetadataTicket) mediaSession.setQueue(items)
            }
        }
}

internal fun PlaybackService.currentSession(snapshot: PlaybackQueueSnapshot = queue.snapshot()): PlaybackSession {
    val rawPositionMs =
        when (val current = state.value) {
            is PlaybackState.Playing -> decoder?.positionMs() ?: current.positionMs
            is PlaybackState.Paused -> decoder?.positionMs() ?: current.positionMs
            else -> 0L
        }
    return PlaybackSession(
        queue = snapshot,
        positionMs = savedPositionFor(snapshot, state.value.trackIdOrNull(), rawPositionMs),
        trackId = snapshot.currentTrackId,
        maxQueueSize = queue.maxSize,
        volume = volume,
        muted = muted,
        preventSleep = preventSleep,
    )
}

/**
 * Teardown snapshot built only from published immutable state. onDestroy
 * runs without commandMutex, while a command may be mutating the queue or
 * closing the native decoder; reading decoder.positionMs() or queue.snapshot()
 * there would race those operations.
 */
internal fun PlaybackService.teardownSession(): PlaybackSession {
    val current = state.value
    val snapshot = queueState.value
    val rawPositionMs =
        when (current) {
            is PlaybackState.Playing -> current.positionMs
            is PlaybackState.Paused -> current.positionMs
            else -> 0L
        }
    return PlaybackSession(
        queue = snapshot,
        positionMs = savedPositionFor(snapshot, current.trackIdOrNull(), rawPositionMs),
        trackId = snapshot.currentTrackId,
        maxQueueSize = maxQueueSize.value,
        volume = volume,
        muted = muted,
        preventSleep = preventSleep,
    )
}

/**
 * Resets the live queue without deleting the saved controls. `queue.clear()`
 * would reset repeat and shuffle; restore an empty queue with the settings
 * that were loaded from the session instead.
 */
internal suspend fun PlaybackService.clearRestoredSession() {
    val settings = queue.snapshot()
    cancelPreload()
    decoder?.close()
    decoder = null
    queue.restore(
        PlaybackQueueSnapshot(
            originalTrackIds = emptyList(),
            activeTrackIds = emptyList(),
            currentIndex = -1,
            shuffle = settings.shuffle,
            repeatMode = settings.repeatMode,
        ),
    )
    queueState.value = queue.snapshot()
    mediaSession.setQueue(emptyList())
    state.value = PlaybackState.Idle
    mediaSession.setPlaybackState(androidPlaybackState(AndroidMediaPlaybackState.STATE_NONE, 0L))
    mediaSession.isActive = false
    foreground.remove()
    updateWakeLock()
    if (storageReady()) sessionWriter.submit(currentSession())
}

internal fun PlaybackService.playbackSource(item: PlaybackItem): PlaybackSource =
    item.audioUri?.let(PlaybackSource::Document)
        ?: PlaybackSource.Path(resolvePlaybackFile(filesDir, item.audioPath) ?: File(item.audioPath))

/** A finite volume change is an explicit unmute; mute never rewrites the stored volume. */
internal fun PlaybackService.setVolume(value: Float) {
    if (!value.isFinite()) return
    volume = value.coerceIn(0f, 1f)
    muted = false
    mutedState.value = false
    applyOutputGain()
}

internal fun PlaybackService.applyOutputGain() {
    decoder?.setFocusGain(outputGain(volume, muted, isDucked))
}

internal fun PlaybackService.updateWakeLock() {
    val lock = wakeLock ?: return
    val shouldHold = shouldHoldPlaybackWakeLock(state.value, preventSleep)
    if (shouldHold && !lock.isHeld) {
        lock.acquire()
    } else if (!shouldHold && lock.isHeld) {
        lock.release()
    }
}
