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
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionPlay
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionPlayAlbum
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionPlayCollection
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionShuffle
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionShuffleLibrary
import com.amwolfstein.sistrum.player.PlaybackService.Companion.intent
import com.amwolfstein.sistrum.player.PlaybackService.Companion.lyricsPlay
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

internal suspend fun PlaybackService.handleTransition(
    transition: QueueTransition,
    previousReason: PlaybackEndReason = PlaybackEndReason.STOPPED,
    preservePlaybackState: Boolean = false,
    skipOnFailure: Boolean = false,
    skipBackwards: Boolean = false,
) {
    when (transition) {
        is QueueTransition.Play -> {
            finishListeningCrossfade()
            enqueueListening(
                listeningTracker?.finish(listeningReason(previousReason), System.currentTimeMillis(), SystemClock.elapsedRealtime()),
            )
            // Desktop passes the existing transport state: only a playing session
            // keeps playing; paused or stopped navigation loads the item silently.
            playCurrent(
                startPaused = preservePlaybackState && (state.value is PlaybackState.Paused || state.value is PlaybackState.Idle),
                skipOnFailure = skipOnFailure,
                skipBackwards = skipBackwards,
            )
        }

        QueueTransition.StopAtCurrent -> {
            stopAtCurrentTrack(previousReason)
        }

        QueueTransition.Stop -> {
            stopPlayback()
        }

        QueueTransition.Unchanged -> {
            Unit
        }
    }
}

/**
 * Desktop end-of-queue: `advance()` parks the cursor past the end, then the
 * service reselects the finished track before stopping. Play therefore
 * replays that track instead of restarting the queue at its first item.
 */
internal suspend fun PlaybackService.advanceAfterCompletion() {
    // Desktop loading the next track drops a selection that is still resolving.
    requestGeneration.incrementAndGet()
    val previous = queue.snapshot().currentTrackId
    val transition = queue.next()
    if (transition == QueueTransition.StopAtCurrent && previous != null) queue.select(previous)
    handleTransition(transition, PlaybackEndReason.COMPLETED, skipOnFailure = true)
}

/** A seek to the end is a skip even though the engine reports its normal end event. */
internal suspend fun PlaybackService.advanceAfterSeekedEnd() {
    requestGeneration.incrementAndGet()
    val previous = queue.snapshot().currentTrackId
    val transition = queue.next()
    if (transition == QueueTransition.StopAtCurrent && previous != null) queue.select(previous)
    handleTransition(transition, PlaybackEndReason.SKIPPED, skipOnFailure = true)
}

internal suspend fun PlaybackService.playCurrent(
    startPositionMs: Long = 0L,
    startPaused: Boolean = false,
    startTracking: Boolean = true,
    skipOnFailure: Boolean = false,
    preserveSeekedToEnd: Boolean = false,
    skipBackwards: Boolean = false,
    newAttempt: Boolean = true,
    requestFocus: Boolean = true,
) {
    if (!preserveSeekedToEnd) listeningSeekedToEnd = false
    finishListeningCrossfade()
    clearArtworkCrossfade()
    val trackId = queue.snapshot().currentTrackId ?: return stopPlayback()
    if (trackId == metadataEditTrackId) {
        // The file is reserved for an edit: publish the selection and transport intent
        // without opening it. finishMetadataEdit loads it.
        val item =
            AndroidPlaybackRuntime.controller().resolve(trackId)
                ?: return if (skipOnFailure) {
                    skipFailedTrack(trackId, "Audio asset is not available", startPaused, skipBackwards)
                } else {
                    fail(trackId, "Audio asset is not available")
                }
        return holdCurrent(item, startPositionMs, startPaused, newAttempt, skipBackwards)
    }
    Log.d(PlaybackLogTag, "Preparing current queue track id=$trackId")
    val item =
        AndroidPlaybackRuntime.controller().resolve(trackId)
            ?: return if (skipOnFailure) {
                recordFailedAttempt(trackId)
                skipFailedTrack(trackId, "Audio asset is not available", startPaused, skipBackwards)
            } else {
                recordFailedAttempt(trackId)
                fail(trackId, "Audio asset is not available")
            }
    if (holdForRecovery(item)) return holdCurrent(item, startPositionMs, startPaused, newAttempt, skipBackwards)
    if (newAttempt || currentPlayEnded) lyricsPlay.value++
    currentPlayEnded = false
    state.value = PlaybackState.Preparing(item, startPaused = startPaused)
    publishNowPlaying(item, AndroidMediaPlaybackState.STATE_BUFFERING, positionMs = 0L, durationMs = 0L)
    // Promote before audio APIs so a user-started session can continue after the UI leaves.
    showForeground(item)
    if (requestFocus && audioManager.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
        return fail(trackId, "Audio focus was not granted")
    }
    restoreFocusGain()
    try {
        if (trackId == recoveryRefusedTrackId) error("The interrupted edit of this file could not be undone")
        cancelPreload()
        if (decoder?.isOutputDisconnected() == true) {
            decoder?.close()
            decoder = null
        }
        val preparedDecoder = decoder ?: FfmpegDecoder(applicationContext.contentResolver)
        decoder = null
        try {
            preparedDecoder.prepare(playbackSource(item), normalizationGain(item, queue.peekNext()))
            configureOutput(preparedDecoder)
            if (startPositionMs > 0L) preparedDecoder.seekTo(clampSeekPosition(startPositionMs, preparedDecoder.durationMs()))
            if (startPaused) {
                preparedDecoder.pause()
                state.value = PlaybackState.Paused(item, preparedDecoder.positionMs(), preparedDecoder.durationMs())
                publishNowPlaying(item, AndroidMediaPlaybackState.STATE_PAUSED, preparedDecoder.positionMs(), preparedDecoder.durationMs())
            } else {
                preparedDecoder.play()
                state.value = PlaybackState.Playing(item, preparedDecoder.positionMs(), preparedDecoder.durationMs())
                updateWakeLock()
                publishNowPlaying(item, AndroidMediaPlaybackState.STATE_PLAYING, preparedDecoder.positionMs(), preparedDecoder.durationMs())
            }
            decoder = preparedDecoder
            metadataEditHeld = false
            metadataEditNewAttempt = false
            failedSkipTrackIds.clear()
            // Desktop `load` applies gain again after the deck opens, so a
            // change that landed during the open is not lost.
            refreshNormalizationGains()
            if (!startPaused && startTracking) {
                enqueueListening(
                    listeningTracker?.start(
                        item.trackId,
                        preparedDecoder.durationMs().toInt(),
                        preparedDecoder.positionMs(),
                        System.currentTimeMillis(),
                        SystemClock.elapsedRealtime(),
                    ),
                )
            }
            if (!startPaused && !startTracking) listeningTracker?.resumeAfterInterruption(SystemClock.elapsedRealtime())
        } catch (error: Throwable) {
            preparedDecoder.close()
            throw error
        }
        preloadNext()
        Log.d(PlaybackLogTag, "Playback started id=$trackId durationMs=${decoder?.durationMs()}")
    } catch (error: Throwable) {
        recordFailedAttempt(trackId)
        if (skipOnFailure) {
            skipFailedTrack(trackId, error.message ?: "Unable to decode audio", startPaused, skipBackwards)
        } else {
            fail(trackId, error.message ?: "Unable to decode audio")
        }
    }
}

/** D-PLAY-25 records one skipped attempt for a file that never opened. */
internal fun PlaybackService.recordFailedAttempt(trackId: String) {
    val now = System.currentTimeMillis()
    val elapsed = SystemClock.elapsedRealtime()
    finishListeningCrossfade()
    // A reload of a track that was already playing (resume, output recovery)
    // ends the attempt it has; only a track that never opened gets a new one.
    if (listeningTracker?.openAttemptTrackId != trackId) {
        enqueueListening(listeningTracker?.finish(ListeningEndReason.SKIPPED, now, elapsed))
        enqueueListening(listeningTracker?.start(trackId, 0, 0, now, elapsed))
    }
    enqueueListening(listeningTracker?.finish(ListeningEndReason.SKIPPED, now, elapsed))
}

/**
 * D-PLAY-25: a failed load is one skipped attempt and the queue moves on.
 * The desktop source stops here (`PlaybackService.swift:1077-1080` at
 * e03ae81); this row deliberately asks for the skip policy.
 */
internal suspend fun PlaybackService.skipFailedTrack(
    trackId: String,
    reason: String,
    startPaused: Boolean,
    backwards: Boolean,
) {
    listeningSeekedToEnd = false
    failedSkipTrackIds += trackId
    Log.e(PlaybackLogTag, "playback_load_failed")
    if (moodRadioStartInFlight) return fail(trackId, reason)
    finishListeningCrossfade()
    clearArtworkCrossfade()
    cancelPreload()
    decoder?.snapCrossfade()
    decoder?.close()
    decoder = null
    // With nothing loadable behind a Previous, turn around rather than stall.
    var direction = backwards
    var transition = queue.skipUnplayable(failedSkipTrackIds, direction)
    if (transition == QueueTransition.StopAtCurrent && direction) {
        direction = false
        transition = queue.skipUnplayable(failedSkipTrackIds, direction)
    }
    if (transition is QueueTransition.Play) {
        // The state is already Preparing, so the caller's paused intent is
        // passed on instead of being read back from it.
        playCurrent(startPaused = startPaused, skipOnFailure = true, skipBackwards = direction)
    } else {
        fail(trackId, reason)
    }
    // Output recovery and preload fallback have no command that publishes the move.
    publishQueue()
}

/** Looks a selection up without changing anything; null rejects the request. */
internal suspend fun PlaybackService.resolveSelection(
    action: String,
    trackIds: List<String>,
    startIndex: Int,
    shuffled: Boolean,
    collectionKind: String?,
    selectedTrackId: String?,
): (() -> QueueTransition)? =
    when (action) {
        ActionPlay -> resolveRequest(trackIds, startIndex, shuffled = false)
        ActionShuffle -> resolveRequest(trackIds, startIndex, shuffled = true)
        ActionPlayAlbum -> resolveAlbum(trackIds.firstOrNull(), shuffled, selectedTrackId)
        ActionPlayCollection -> resolveCollection(collectionKind, trackIds.firstOrNull(), selectedTrackId)
        ActionShuffleLibrary -> resolveLibraryShuffle()
        else -> null
    }

/** Desktop album playback: requested item for an ordered run, sampled whole album for shuffle. */
internal suspend fun PlaybackService.resolveAlbum(
    albumId: String?,
    shuffled: Boolean,
    selectedTrackId: String?,
): (() -> QueueTransition)? {
    if (albumId.isNullOrEmpty()) return null
    val library = AndroidPlaybackRuntime.requireLibrary()
    val items = library.albumItems(albumId)
    val candidates = items.ifEmpty { listOfNotNull(selectedTrackId?.let { library.item(it) }) }
    return playWindow(candidates, selectedTrackId, shuffled)
}

/**
 * The returned command runs under [commandMutex] and cuts the window there,
 * so a limit changed during the library lookup still keeps the tapped track.
 */
internal fun PlaybackService.playWindow(
    items: List<PlaybackItem>,
    selectedTrackId: String?,
    shuffled: Boolean,
): (() -> QueueTransition)? {
    if (items.isEmpty()) return null
    return {
        val window = albumPlaybackWindow(items, selectedTrackId, queue.maxSize, shuffled)
        when {
            window == null -> QueueTransition.Unchanged
            shuffled -> queue.playShuffled(PlaybackRequest(window.trackIds, 0))
            else -> queue.play(PlaybackRequest(window.trackIds, window.startIndex))
        }
    }
}

/** Desktop Play artist/genre/composer centres the selected track in a max-size window. */
internal suspend fun PlaybackService.resolveCollection(
    kind: String?,
    collectionId: String?,
    selectedTrackId: String?,
): (() -> QueueTransition)? {
    if (collectionId.isNullOrEmpty()) return null
    val library = AndroidPlaybackRuntime.requireLibrary()
    val items =
        when (kind) {
            PlaybackCollectionKind.Artist.raw -> library.artistItems(collectionId)
            PlaybackCollectionKind.Genre.raw -> library.genreItems(collectionId)
            PlaybackCollectionKind.Composer.raw -> library.composerItems(collectionId)
            else -> return null
        }
    return playWindow(items, selectedTrackId, shuffled = false)
}

/**
 * Desktop library-wide shuffle samples up to the queue capacity. The largest
 * capacity is read so the sample can be cut to the limit in force at commit.
 */
internal suspend fun PlaybackService.resolveLibraryShuffle(): (() -> QueueTransition)? {
    val items = AndroidPlaybackRuntime.requireLibrary().sampleItems(PlaybackQueueSizeChoices.max())
    return playWindow(items, selectedTrackId = null, shuffled = true)
}

/**
 * Desktop `playTracks` and `shuffleTracks`: resolve the requested IDs before
 * replacing the live queue, dropping missing ones. Play keeps a max-size
 * window that contains the tapped item and rejects a tap on an unavailable
 * one; Shuffle samples the whole request.
 */
internal suspend fun PlaybackService.resolveRequest(
    trackIds: List<String>,
    startIndex: Int,
    shuffled: Boolean,
): (() -> QueueTransition)? {
    val selectedId = trackIds.getOrNull(startIndex) ?: if (shuffled) null else return null
    val items = AndroidPlaybackRuntime.requireLibrary().items(trackIds).distinctBy(PlaybackItem::trackId)
    if (!shuffled && items.none { it.trackId == selectedId }) {
        // Swift playTracks throws before touching the live track, queue or restore.
        Log.w(PlaybackLogTag, "Rejected play request: selected track is no longer available id=$selectedId")
        return null
    }
    return playWindow(items, selectedId, shuffled)
}

/** Desktop Play on an empty queue selects the library pages in order. */
internal suspend fun PlaybackService.playLibrary() {
    applySavedQueueLimit()
    val library = AndroidPlaybackRuntime.requireLibrary()
    val values = mutableListOf<PlaybackItem>()
    while (values.size < queue.maxSize) {
        val limit = minOf(500, queue.maxSize - values.size)
        val page = library.libraryItems(values.size, limit)
        values += page
        if (page.size < limit) break
    }
    if (values.isEmpty()) {
        stopPlayback()
        return
    }
    val shuffled = queue.snapshot().shuffle
    val transition =
        if (shuffled) {
            queue.playShuffled(PlaybackRequest(values.map(PlaybackItem::trackId), 0))
        } else {
            queue.play(PlaybackRequest(values.map(PlaybackItem::trackId), 0))
        }
    failedSkipTrackIds.clear()
    handleTransition(transition, PlaybackEndReason.SKIPPED, skipOnFailure = true)
}
