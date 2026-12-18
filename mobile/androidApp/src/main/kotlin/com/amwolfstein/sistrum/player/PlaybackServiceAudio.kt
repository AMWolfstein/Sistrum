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
import com.amwolfstein.sistrum.player.PlaybackService.Companion.artworkCrossfade
import com.amwolfstein.sistrum.player.PlaybackService.Companion.blendArtworkDuringCrossfade
import com.amwolfstein.sistrum.player.PlaybackService.Companion.crossfadeSeconds
import com.amwolfstein.sistrum.player.PlaybackService.Companion.lyricsPlay
import com.amwolfstein.sistrum.player.PlaybackService.Companion.nextArtworkCrossfadeId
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

internal fun PlaybackService.applyTransitionSettings(settings: CrossfadeSettings) {
    crossfadeSeconds.value = settings.seconds
    decoder?.setGapless(settings.seconds == 0)
    blendArtworkDuringCrossfade.value = settings.blendArtworkDuringCrossfade
    if (!settings.blendArtworkDuringCrossfade) clearArtworkCrossfade()
}

internal suspend fun PlaybackService.configureOutput(output: FfmpegDecoder) {
    // Re-read after the slow open. The collectors can be waiting on commandMutex.
    equalizerSettings = equalizerPreferences.settings.first()
    check(!equalizerSettings.invalidSnapshot) { "Invalid saved equalizer profile" }
    output.setGlobalDspConfig(equalizerDspConfig(equalizerSettings))
    applyTransitionSettings(playbackPreferences.settings.first())
    output.setGapless(crossfadeSeconds.value == 0)
    output.setFocusGain(outputGain(volume, muted, isDucked))
    check(output.supportsPlaybackRate(1f))
}

internal fun PlaybackService.cancelPreload() {
    preloadJob?.cancel()
    preloadJob = null
    preloadTarget = null
    preloadedItem = null
    // A native gapless promotion clears the queued flag under the same
    // native edit as the slot swap. Pass the id: the clear must not free a
    // deck that won that race, and the identity stays for ConsumeTransition.
    val output = decoder ?: return
    output.clearPreloaded(output.preloadedDeckId)
}

internal fun PlaybackService.followingId(): String? {
    val snapshot = queue.snapshot()
    return when (snapshot.repeatMode) {
        RepeatMode.One -> {
            snapshot.currentTrackId
        }

        RepeatMode.Off -> {
            snapshot.activeTrackIds.getOrNull(snapshot.currentIndex + 2)
        }

        RepeatMode.All -> {
            snapshot.activeTrackIds.let { ids ->
                if (ids.isEmpty()) null else ids[(snapshot.currentIndex + 2) % ids.size]
            }
        }
    }
}

// Resolve and prefill outside the command lock. The detached deck never
// touches the live engine until the queue and command ticket still match.
internal fun PlaybackService.preloadNext() {
    val output = decoder ?: return
    if (output.isCrossfading() || listeningFadeOutgoing != null) return
    val next = queue.peekNext() ?: return cancelPreload()
    if (next == metadataEditTrackId) return cancelPreload()
    val target = next to followingId()
    // A rejected preload is retried on a new request, never on every tick.
    if (preloadTarget == target && (preloadTicket == requestGeneration.get() || preloadedItem != null)) return
    cancelPreload()
    val ticket = requestGeneration.get()
    preloadTarget = target
    preloadTicket = ticket
    val job =
        scope.launch {
            try {
                val item = AndroidPlaybackRuntime.controller().resolve(next) ?: return@launch
                awaitFileRecovery(item)
                val gain = normalizationGain(item, target.second)
                ensureActive()
                if (ticket != requestGeneration.get()) return@launch
                output.openDeck(playbackSource(item), gain).use { deck ->
                    commandMutex.withLock {
                        ensureActive()
                        if (ticket == requestGeneration.get() && output === decoder &&
                            preloadTarget == target && queue.peekNext() == next && !output.isCrossfading()
                        ) {
                            if (playbackDeckGains.install(output, deck, item, target.second)) preloadedItem = item
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(PlaybackLogTag, "Unable to preload next id=$next", error)
            }
        }
    preloadJob = job
    preloadJobs += job
    job.invokeOnCompletion { preloadJobs -= job }
}

internal suspend fun PlaybackService.consumeNativeTransition() {
    val transition = decoder?.consumeTransition() ?: return
    acceptTransition(transition)
}

internal suspend fun PlaybackService.acceptTransition(transition: NativeTransition) {
    preloadTarget = null
    // A seek to the end may reach us as a native end event before the
    // poll's seek branch sees it; keep the user's end reason.
    val seekedToEnd = listeningSeekedToEnd
    listeningSeekedToEnd = false
    val endReason = if (seekedToEnd) ListeningEndReason.SKIPPED else ListeningEndReason.COMPLETED
    val incoming = preloadedItem
    val queueTransition = queue.next()
    if (rejectedPreloadHandoff(queueTransition, incoming?.trackId)) {
        // A missing, stale or rejected preload falls back to loading the
        // queue's selected track normally instead of failing the queue.
        // Desktop `ended()` falls back with `ending: .completed`; close the
        // outgoing attempt first so the hard load starts a new one.
        Log.w(PlaybackLogTag, "Rejected preloaded hand-off; loading the queue selection")
        finishListeningCrossfade()
        enqueueListening(
            listeningTracker?.finish(
                endReason,
                System.currentTimeMillis(),
                SystemClock.elapsedRealtime(),
            ),
        )
        if (queueTransition is QueueTransition.Play) {
            playCurrent(skipOnFailure = true)
        } else {
            handleTransition(
                queueTransition,
                if (seekedToEnd) PlaybackEndReason.SKIPPED else PlaybackEndReason.COMPLETED,
            )
        }
        return
    }
    incoming ?: return
    val previousTrackId = state.value.trackIdOrNull()
    preloadedItem = null
    val currentDecoder = decoder ?: return
    val positionMs = currentDecoder.positionMs()
    val durationMs = currentDecoder.durationMs()
    if (transition == NativeTransition.CrossfadeStarted && !seekedToEnd) {
        val outgoingId = (state.value as? PlaybackState.Playing)?.item?.trackId
        val now = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        listeningFadeOutgoing = outgoingId
        listeningFadeStartedAt = now
        listeningFadeStartedElapsed = elapsed
        if (outgoingId != null) {
            enqueueListening(
                listeningTracker?.crossfadeStarted(
                    outgoingId,
                    incoming.trackId,
                    incoming.durationMs.toInt(),
                    listeningFadeMaxMs,
                    now,
                    elapsed,
                ),
            )
        } else {
            enqueueListening(listeningTracker?.finish(ListeningEndReason.COMPLETED, now, elapsed))
            enqueueListening(listeningTracker?.start(incoming.trackId, incoming.durationMs.toInt(), positionMs, now, elapsed))
        }
        val deadlineMs = listeningFadeMaxMs + 300L
        fadeJob =
            scope.launch {
                delay(deadlineMs)
                commandMutex.withLock {
                    ensureActive()
                    if (decoder !== currentDecoder) return@withLock
                    fadeJob = null
                    currentDecoder.snapCrossfade()
                    finishListeningCrossfade()
                    clearArtworkCrossfade()
                    preloadNext()
                }
            }
    } else {
        clearArtworkCrossfade()
        val now = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        enqueueListening(listeningTracker?.finish(endReason, now, elapsed))
        enqueueListening(listeningTracker?.start(incoming.trackId, incoming.durationMs.toInt(), positionMs, now, elapsed))
    }
    lyricsPlay.value++
    state.value = PlaybackState.Playing(incoming, positionMs, durationMs)
    // Repeat One promotes the same track again; it is a new attempt but
    // never a false track-change notification.
    publishNowPlaying(incoming, AndroidMediaPlaybackState.STATE_PLAYING, positionMs, durationMs)
    updateNotification()
    notifyAdvance(previousTrackId, incoming)
    // Desktop `ended()` reapplies gain right after a hand-off. The incoming
    // deck may have been preloaded before its analysis finished or before
    // the latest settings change, including a native gapless promotion.
    refreshNormalizationGains()
    // During a crossfade both native slots are live (incoming + outgoing).
    // Loading i+2 here would reuse the outgoing slot and cut i off instead
    // of letting it fade out. The ticker reloads after the fade completes.
    if (canPreloadNext(currentDecoder.isCrossfading())) preloadNext()
    publishQueue()
    Log.d(PlaybackLogTag, "Consumed native transition=$transition id=${incoming.trackId}")
}

/** Desktop `PlaybackService.gain(for:next:)`, see [PlaybackNormalization]. */
internal suspend fun PlaybackService.normalizationGain(
    item: PlaybackItem,
    nextId: String?,
): Float = playbackNormalization.gain(normalizationSettings, item, nextId)

internal suspend fun PlaybackService.refreshNormalizationGains() {
    playbackDeckGains.refresh()
}

internal suspend fun PlaybackService.maybeStartCrossfade(): Boolean {
    val current = state.value as? PlaybackState.Playing ?: return false
    val currentDecoder = decoder ?: return false
    val incoming = preloadedItem ?: return false
    if (listeningSeekedToEnd) return false
    if (currentDecoder.isCrossfading() || listeningFadeOutgoing != null ||
        queue.snapshot().currentTrackId != current.item.trackId || queue.peekNext() != incoming.trackId
    ) {
        return false
    }
    if (!shouldStartCrossfade(
            crossfadeSeconds = crossfadeSeconds.value,
            positionMs = currentDecoder.positionMs(),
            durationMs = current.durationMs,
            hasPreloadedNext = preloadedItem != null && currentDecoder.hasPreloaded(),
        )
    ) {
        return false
    }
    val effectiveDurationMs = fadeWindowMs(crossfadeSeconds.value, current.durationMs)
    // Desktop `maybeCrossfade` resolves the incoming gain immediately
    // before the native fade starts, not when the deck was preloaded.
    val incomingGain = normalizationGain(incoming, followingId())
    if (!currentDecoder.beginCrossfade(effectiveDurationMs, incomingGain)) {
        preloadedItem = null
        currentDecoder.clearPreloaded(currentDecoder.preloadedDeckId)
        return false
    }
    listeningFadeMaxMs = effectiveDurationMs
    if (blendArtworkDuringCrossfade.value) {
        nextArtworkCrossfadeId += 1
        artworkCrossfade.value =
            ArtworkCrossfadeTransition(
                id = nextArtworkCrossfadeId,
                durationMs = effectiveDurationMs,
                fromArtworkPath = current.item.artworkPath,
                toArtworkPath = incoming.artworkPath,
                startedAtElapsedMs = SystemClock.elapsedRealtime(),
            )
    }
    return true
}

internal fun PlaybackService.clearArtworkCrossfade() {
    artworkCrossfade.value = null
}
