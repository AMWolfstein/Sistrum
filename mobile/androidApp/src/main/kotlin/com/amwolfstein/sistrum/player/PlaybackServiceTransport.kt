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
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionClearQueue
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionNext
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionPrevious
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionRemove
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionResume
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionSeek
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionSelect
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionStartMoodRadio
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionStop
import com.amwolfstein.sistrum.player.PlaybackService.Companion.intent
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

internal fun PlaybackService.useMuted(value: Boolean) {
    muted = value
    mutedState.value = value
    applyOutputGain()
}

internal suspend fun PlaybackService.skipToNext() {
    failedSkipTrackIds.clear()
    val previous = queue.snapshot().currentTrackId
    val transition = queue.next()
    if (transition == QueueTransition.StopAtCurrent && previous != null) queue.select(previous)
    handleTransition(transition, PlaybackEndReason.SKIPPED, preservePlaybackState = true, skipOnFailure = true)
}

/** Desktop fast-forward and rewind: past the end skips on, before the start clamps to it. */
internal suspend fun PlaybackService.seekBy(offsetMs: Long) {
    val durationMs =
        when (val current = state.value) {
            is PlaybackState.Playing -> current.durationMs
            is PlaybackState.Paused -> current.durationMs
            else -> return
        }
    val target = (decoder?.positionMs() ?: heldPositionMs()) + offsetMs
    if (durationMs > 0L && target > durationMs) skipToNext() else seekCurrent(target)
}

/**
 * A track-targeted favorite tap changes only the track the caller saw.
 * The library owns the flag; the change event patches the player like any
 * other favorite edit.
 */
internal fun PlaybackService.toggleFavorite(trackId: String) {
    if (trackId.isBlank()) return
    scope.launch {
        try {
            val favorite =
                localLibrary
                    .playbackTracks(listOf(trackId))
                    .firstOrNull()
                    ?.isFavorite ?: return@launch
            FavoriteUpdates(
                localTrackIds = { ids -> AndroidPlaylistRuntime.library().availablePlaybackTrackIDs(ids) },
                updateLocal = { id, value ->
                    val service =
                        (application as LibraryRuntimeHost).libraryRuntime.service
                            ?: error("The local library is still starting")
                    service.updateFavorite(id, value)
                },
            ).set(trackId, !favorite)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(PlaybackLogTag, "Unable to change the favorite flag", error)
        }
    }
}

internal fun PlaybackService.observeWidget() {
    scope.launch {
        // An unrestored service knows less than the saved widget does.
        restored.await()
        var last: PlayerWidgetSnapshot? = null
        combine(state, queueState) { playback, queue -> playback to queue }.collect { (playback, queue) ->
            val next = playerWidgetSnapshot(playback, queue, last) ?: return@collect
            if (last?.rendersLike(next) == true) return@collect
            last = next
            PlayerWidget.publish(applicationContext, next)
        }
    }
}

/** Commands after which desktop drops a selection that is still resolving. */
internal fun PlaybackService.supersedesPendingSelection(
    action: String,
    trackId: String?,
): Boolean =
    when {
        playbackActionReplacesRestoredQueue(action) -> true

        action == ActionStop || action == ActionClearQueue || action == ActionNext ||
            action == ActionPrevious || action == ActionSelect || action == ActionStartMoodRadio -> true

        action == ActionSeek -> trackId == null || trackId == state.value.trackIdOrNull()

        action == ActionRemove -> trackId == queueState.value.currentTrackId

        // Play on an empty queue selects the library, which is a selection too.
        action == ActionResume -> restored.isCompleted && queueState.value.originalTrackIds.isEmpty()

        else -> false
    }

internal fun PlaybackService.abandonRestore() {
    restoreJob.cancel()
    restored.complete(Unit)
}

internal suspend fun PlaybackService.awaitStorageReady() {
    (application as SistrumApplication).storage.status.first { it is StorageStatus.Ready }
}

internal fun PlaybackService.settleCommand() =
    foreground.commandFinished(::hasPlaybackPresentation) {
        // The open never succeeded; the saved session remains for a later retry.
        if (storageFailed()) stopSelf(latestStartId)
    }

/**
 * A command must never crash the process, and a failed storage open must
 * not wipe the saved playback session. Real playback failures still use
 * the normal [fail] state.
 */
internal fun PlaybackService.handleCommandFailure(
    action: String,
    error: Throwable,
) {
    Log.e(PlaybackLogTag, "Playback command failed action=$action", error)
    if (storageReady()) {
        fail(null, error.message ?: "Playback command failed")
    } else {
        state.value = PlaybackState.Failed(null, "Storage could not open")
        mediaSession.setPlaybackState(androidPlaybackState(AndroidMediaPlaybackState.STATE_ERROR, 0L))
        mediaSession.isActive = false
    }
}

/**
 * Removes queue entries whose track IDs left the authoritative local library.
 * The caller holds [commandMutex]; this must not take it again because the
 * event collector already owns it.
 */
internal suspend fun PlaybackService.reconcileWithLibrary(deleted: Set<String>) {
    consumeNativeTransition()
    if (preloadTarget?.first in deleted) cancelPreload()
    if (listeningFadeOutgoing in deleted) {
        decoder?.snapCrossfade()
        finishListeningCrossfade()
        clearArtworkCrossfade()
    }
    val before = queue.snapshot()
    if (before.originalTrackIds.isEmpty()) return
    val available = AndroidPlaybackRuntime.availableTrackIds(before.originalTrackIds)
    val transition = queue.retainAvailable(available)
    if (queue.snapshot() == before) return
    Log.d(PlaybackLogTag, "queue_unavailable_removed")
    val stateBefore = state.value
    when (transition) {
        is QueueTransition.Play -> {
            when (stateBefore) {
                is PlaybackState.Playing, is PlaybackState.Paused -> {
                    handleTransition(
                        transition,
                        PlaybackEndReason.SKIPPED,
                        preservePlaybackState = stateBefore is PlaybackState.Paused,
                        skipOnFailure = true,
                    )
                }

                // A stopped presentation has nothing to load; the new
                // selection becomes visible in the queue and on Play.
                else -> {
                    Unit
                }
            }
        }

        QueueTransition.StopAtCurrent, QueueTransition.Stop -> {
            endMoodRadio()
            stopPlayback()
        }

        QueueTransition.Unchanged -> {
            // The preloaded successor or the incoming side of a fade may be a removed track.
            if (listeningFadeOutgoing != null && listeningFadeOutgoing !in available) {
                finishListeningCrossfade()
                clearArtworkCrossfade()
                decoder?.snapCrossfade()
            }
            preloadNext()
        }
    }
    publishQueue()
}

/** Favorite flips patch the displayed item without changing queue order or transport. */
internal fun PlaybackService.syncFavorite(
    trackId: String,
    isFavorite: Boolean,
) {
    val patched = state.value.withFavorite(trackId, isFavorite)
    if (patched == state.value) return
    state.value = patched
    when (val current = patched) {
        is PlaybackState.Playing -> {
            publishNowPlaying(
                current.item,
                AndroidMediaPlaybackState.STATE_PLAYING,
                decoder?.positionMs() ?: current.positionMs,
                current.durationMs,
            )
        }

        is PlaybackState.Paused -> {
            publishNowPlaying(
                current.item,
                AndroidMediaPlaybackState.STATE_PAUSED,
                decoder?.positionMs() ?: current.positionMs,
                current.durationMs,
            )
        }

        else -> {
            Unit
        }
    }
}

/** Restores the selected item paused, so reopening the app never starts audio by itself. */
internal suspend fun PlaybackService.restoreCurrent(savedPositionMs: Long) {
    val trackId = queue.snapshot().currentTrackId
    if (trackId == null) {
        queueState.value = queue.snapshot()
        publishQueue()
        return
    }
    val item = AndroidPlaybackRuntime.controller().resolve(trackId)
    if (item == null) {
        state.value = PlaybackState.Idle
        publishQueue()
        return
    }
    // Publish the retained item before FFmpeg opens it, so Compose can mount the mini player.
    state.value = PlaybackState.Paused(item, savedPositionMs.coerceAtLeast(0L), durationMs = 0L)
    if (trackId == metadataEditTrackId || holdForRecovery(item)) {
        metadataEditHeld = true
        heldSkipBackwards = false
        publishHeld(item, savedPositionMs.coerceAtLeast(0L), item.durationMs, playing = false)
        showForeground(item)
        publishQueue()
        return
    }
    dependencies.beforeRestorePrepare()
    try {
        decoder?.close()
        decoder = FfmpegDecoder(applicationContext.contentResolver)
        decoder?.let {
            it.prepare(playbackSource(item), normalizationGain(item, queue.peekNext()))
            configureOutput(it)
            val positionMs = clampSeekPosition(savedPositionMs, it.durationMs())
            if (positionMs > 0L) it.seekTo(positionMs)
            it.pause()
            state.value = PlaybackState.Paused(item, positionMs, it.durationMs())
            publishNowPlaying(item, AndroidMediaPlaybackState.STATE_PAUSED, positionMs, it.durationMs())
            refreshNormalizationGains()
        }
        preloadNext()
        showForeground(item)
        publishQueue()
        Log.d(PlaybackLogTag, "Restored paused playback id=$trackId positionMs=${decoder?.positionMs()}")
    } catch (error: Throwable) {
        Log.w(PlaybackLogTag, "Unable to restore playback id=$trackId; keeping the saved queue", error)
        decoder?.close()
        decoder = null
        state.value = PlaybackState.Idle
        foreground.remove()
        publishQueue()
    }
}

internal fun PlaybackService.pauseCurrent() {
    finishListeningCrossfade()
    clearArtworkCrossfade()
    decoder?.pause()
    enqueueListening(listeningTracker?.pause(System.currentTimeMillis(), SystemClock.elapsedRealtime()))
    (state.value as? PlaybackState.Playing)?.let { current ->
        val positionMs = decoder?.positionMs() ?: current.positionMs
        state.value = PlaybackState.Paused(current.item, positionMs, current.durationMs)
        publishNowPlaying(current.item, AndroidMediaPlaybackState.STATE_PAUSED, positionMs, current.durationMs)
    }
    updateWakeLock()
    updateNotification()
}

internal fun PlaybackService.pauseForTransientFocusLoss() {
    resumeOnFocusGain = state.value is PlaybackState.Playing
    restoreFocusGain()
    pauseCurrent()
}

internal fun PlaybackService.duckForFocusLoss() {
    isDucked = true
    decoder?.setFocusGain(outputGain(volume, muted, ducked = true))
}

internal fun PlaybackService.restoreFocusGain() {
    isDucked = false
    decoder?.setFocusGain(outputGain(volume, muted, ducked = false))
}

internal suspend fun PlaybackService.restoreAfterFocusGain() {
    restoreFocusGain()
    if (!resumeOnFocusGain) return
    resumeOnFocusGain = false
    resumeCurrent()
}

internal suspend fun PlaybackService.resumeCurrent() {
    val paused = state.value as? PlaybackState.Paused
    val selectedId = queue.snapshot().currentTrackId
    if (selectedId != null && (selectedId == metadataEditTrackId || selectedId == recoveringTrackId) && decoder == null) {
        // Play on the reserved file only records the intent.
        val current = state.value
        if (current is PlaybackState.Playing && current.item.trackId == selectedId) return
        if (paused != null && paused.item.trackId == selectedId) {
            metadataEditHeld = true
            publishHeld(paused.item, paused.positionMs, paused.durationMs, playing = true)
            return
        }
    }
    if (selectedId == null) {
        // Swift `play()` with an empty order loads the whole library. A
        // non-empty queue with no current item (Append or Play Next before
        // the first track, or a restore that dropped the saved current)
        // selects its first remaining item and loads it.
        if (queue.snapshot().originalTrackIds.isEmpty()) {
            playLibrary()
            return
        }
        if (queue.restart() !is QueueTransition.Play) {
            stopPlayback()
            return
        }
        playCurrent(0L, skipOnFailure = true)
        return
    }
    if (shouldLoadSelectedOnResume(selectedId, paused?.item?.trackId)) {
        // Restore can leave a decoder on the previously stopped item while
        // Append or Play Next changes the selection. Play opens the selection.
        decoder?.close()
        decoder = null
        playCurrent(0L, skipOnFailure = true)
        return
    }
    val currentDecoder = decoder
    if (paused == null || currentDecoder == null || currentDecoder.isOutputDisconnected()) {
        if (currentDecoder?.isOutputDisconnected() == true) {
            currentDecoder.close()
            decoder = null
        }
        val positionMs =
            paused?.let {
                resumePositionMs(it.positionMs, it.durationMs, hasDecoder = currentDecoder != null)
            } ?: 0L
        playCurrent(positionMs, preserveSeekedToEnd = true, skipOnFailure = true, newAttempt = false)
        return
    }
    if (audioManager.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
        fail(paused.item.trackId, "Audio focus was not granted")
        return
    }
    restoreFocusGain()
    currentDecoder.play()
    val positionMs = currentDecoder.positionMs()
    if (listeningTracker?.activeTrackId == paused.item.trackId) {
        listeningTracker?.resume(
            paused.item.trackId,
            paused.durationMs.toInt(),
            positionMs,
            System.currentTimeMillis(),
            SystemClock.elapsedRealtime(),
        )
    } else {
        enqueueListening(
            listeningTracker?.start(
                paused.item.trackId,
                paused.durationMs.toInt(),
                positionMs,
                System.currentTimeMillis(),
                SystemClock.elapsedRealtime(),
            ),
        )
    }
    state.value = PlaybackState.Playing(paused.item, positionMs, paused.durationMs)
    updateWakeLock()
    publishNowPlaying(paused.item, AndroidMediaPlaybackState.STATE_PLAYING, positionMs, paused.durationMs)
    updateNotification()
    Log.d(PlaybackLogTag, "Playback resumed id=${paused.item.trackId} positionMs=$positionMs")
}

/**
 * A manual route change invalidates the old AAudio stream without being a
 * user pause. Recreate it on the new route and retain its rendered position.
 * A real device removal sends ACTION_AUDIO_BECOMING_NOISY, whose queued
 * pause action wins and leaves playback paused instead.
 */
internal suspend fun PlaybackService.recoverAfterOutputDisconnect() {
    val current = state.value as? PlaybackState.Playing ?: return
    val positionMs = decoder?.positionMs() ?: current.positionMs
    listeningTracker?.suspendForInterruption(SystemClock.elapsedRealtime())
    decoder?.close()
    decoder = null
    Log.w(PlaybackLogTag, "Audio output changed; recreating stream id=${current.item.trackId} positionMs=$positionMs")
    playCurrent(
        positionMs,
        startTracking = false,
        skipOnFailure = true,
        preserveSeekedToEnd = true,
        newAttempt = false,
    )
}

internal fun PlaybackService.seekCurrent(
    requestedPositionMs: Long,
    trackId: String? = null,
) {
    val current = state.value
    if (!shouldApplySeek(trackId, current.trackIdOrNull())) {
        Log.d(PlaybackLogTag, "Dropped seek for a replaced track requested=$trackId current=${current.trackIdOrNull()}")
        return
    }
    val item: PlaybackItem
    val durationMs: Long
    val playing: Boolean
    when (current) {
        is PlaybackState.Playing -> {
            item = current.item
            durationMs = current.durationMs
            playing = true
        }

        is PlaybackState.Paused -> {
            item = current.item
            durationMs = current.durationMs
            playing = false
        }

        else -> {
            return
        }
    }
    val targetPositionMs = clampSeekPosition(requestedPositionMs, durationMs)
    listeningSeekedToEnd = durationMs > 0L && targetPositionMs >= durationMs - 1L
    finishListeningCrossfade()
    clearArtworkCrossfade()
    val output = decoder
    if (output != null) {
        output.seekTo(targetPositionMs)
    } else {
        // Without an engine only an edit reservation keeps a seek.
        if (metadataEditTrackId == null && recoveringTrackId == null) return
        metadataEditHeld = true
    }
    listeningTracker?.seeked(targetPositionMs, System.currentTimeMillis())
    if (playing) {
        state.value = PlaybackState.Playing(item, targetPositionMs, durationMs)
        publishNowPlaying(item, AndroidMediaPlaybackState.STATE_PLAYING, targetPositionMs, durationMs)
    } else {
        state.value = PlaybackState.Paused(item, targetPositionMs, durationMs)
        publishNowPlaying(item, AndroidMediaPlaybackState.STATE_PAUSED, targetPositionMs, durationMs)
    }
    Log.d(PlaybackLogTag, "Seek requested id=${item.trackId} targetMs=$targetPositionMs playing=$playing")
}

internal fun PlaybackService.stopPlayback() {
    listeningSeekedToEnd = false
    finishListeningCrossfade()
    enqueueListening(listeningTracker?.finish(ListeningEndReason.STOPPED, System.currentTimeMillis(), SystemClock.elapsedRealtime()))
    clearArtworkCrossfade()
    decoder?.snapCrossfade()
    cancelPreload()
    decoder?.close()
    decoder = null
    audioManager.abandonAudioFocusRequest(focusRequest)
    state.value = PlaybackState.Idle
    updateWakeLock()
    mediaSession.setPlaybackState(androidPlaybackState(AndroidMediaPlaybackState.STATE_STOPPED, 0L))
    mediaSession.isActive = false
    foreground.remove()
}

/** Retains the final item when repeat-off playback or manual navigation exhausts the queue. */
internal fun PlaybackService.stopAtCurrentTrack(reason: PlaybackEndReason = PlaybackEndReason.COMPLETED) {
    val current = state.value
    val item: PlaybackItem
    val durationMs: Long
    when (current) {
        is PlaybackState.Playing -> {
            item = current.item
            durationMs = current.durationMs
        }

        is PlaybackState.Paused -> {
            item = current.item
            durationMs = current.durationMs
        }

        else -> {
            return stopPlayback()
        }
    }
    finishListeningCrossfade()
    enqueueListening(listeningTracker?.finish(listeningReason(reason), System.currentTimeMillis(), SystemClock.elapsedRealtime()))
    currentPlayEnded = true
    clearArtworkCrossfade()
    decoder?.snapCrossfade()
    cancelPreload()
    decoder?.close()
    decoder = null
    audioManager.abandonAudioFocusRequest(focusRequest)
    // Desktop exhaustion calls `stop()`: both manual and natural end reset
    // the saved position to zero and release sleep inhibition.
    val positionMs = stoppedCurrentPosition(reason, durationMs)
    state.value = PlaybackState.Paused(item, positionMs, durationMs)
    updateWakeLock()
    publishNowPlaying(item, AndroidMediaPlaybackState.STATE_PAUSED, positionMs, durationMs)
    updateNotification()
    Log.d(PlaybackLogTag, "Playback stopped at final queue track id=${item.trackId} positionMs=$positionMs")
}

internal fun PlaybackService.fail(
    trackId: String?,
    reason: String,
) {
    listeningSeekedToEnd = false
    Log.e(PlaybackLogTag, "playback_failed")
    finishListeningCrossfade()
    enqueueListening(listeningTracker?.finish(ListeningEndReason.STOPPED, System.currentTimeMillis(), SystemClock.elapsedRealtime()))
    clearArtworkCrossfade()
    cancelPreload()
    decoder?.close()
    decoder = null
    state.value = PlaybackState.Failed(trackId, reason)
    updateWakeLock()
    mediaSession.setPlaybackState(androidPlaybackState(AndroidMediaPlaybackState.STATE_ERROR, 0L))
    mediaSession.isActive = false
    foreground.remove()
}
