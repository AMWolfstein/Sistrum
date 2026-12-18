package com.amwolfstein.sistrum.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

/**
 * Broadcasts committed analysis results to playback. The decoder thread can
 * promote a preloaded deck on its own, so the service must refresh both live
 * decks as soon as new loudness/peak metrics land instead of waiting for the
 * next position poll, which would render the first promoted frames at the old
 * gain.
 */
internal object PlaybackAnalysisEvents {
    private val changed = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 1)

    val results: SharedFlow<Unit> = changed.asSharedFlow()

    fun resultsChanged() {
        changed.tryEmit(Unit)
    }
}

/**
 * Applies the resolved normalization gain to the active and preloaded decks,
 * and reapplies it whenever analysis commits new metrics. Deck writes go
 * through the engine's stable serial, so a promotion between the lookup and
 * the write cannot move the gain to another deck.
 */
internal class PlaybackDeckGains(
    private val scope: CoroutineScope,
    private val decoder: () -> FfmpegDecoder?,
    private val active: () -> PlaybackItem?,
    private val nextId: () -> String?,
    private val preloaded: () -> PlaybackItem?,
    private val followingId: () -> String?,
    private val gain: suspend (PlaybackItem, String?) -> Float,
    private val refreshLock: Mutex? = null,
) {
    private val refreshes = AtomicInteger()
    private val collectors = AtomicInteger()

    /** Number of completed refreshes; tests use it to await event delivery. */
    internal val refreshCount: Int get() = refreshes.get()

    /** Number of started result collectors. */
    internal val subscriberCount: Int get() = collectors.get()

    fun start() {
        scope.launch {
            collectors.incrementAndGet()
            PlaybackAnalysisEvents.results.collect {
                // Production serializes this with every other gain write so an
                // event cannot apply an older settings snapshot after a newer
                // preference update.
                if (refreshLock == null) refresh() else refreshLock.withLock { refresh() }
            }
            collectors.decrementAndGet()
        }
    }

    /**
     * Installs a detached deck at the gain that is current now. Settings or
     * analysis may have changed while it was opening, and a write by deck id
     * before the install would be dropped by the engine.
     */
    suspend fun install(
        output: FfmpegDecoder,
        deck: FfmpegDecoder.Deck,
        item: PlaybackItem,
        nextId: String?,
    ): Boolean = output.preload(deck, gain(item, nextId))

    suspend fun refresh() {
        val output = decoder() ?: return
        val playing = active() ?: return
        output.setDeckNormalizationGain(output.activeDeckId, gain(playing, nextId()))
        val queued = preloaded()
        if (queued != null) {
            output.setDeckNormalizationGain(output.preloadedDeckId, gain(queued, followingId()))
        }
        refreshes.incrementAndGet()
    }
}

/**
 * Turns the committed analysis switch into a live playback update. The saved
 * normalization preference is a separate DataStore write that can fail; it
 * must not decide whether an already playing deck stays normalized.
 */
internal class PlaybackAnalysisGate(
    private val scope: CoroutineScope,
    private val analysisEnabled: Flow<Boolean?>,
    private val onDisabled: suspend () -> Unit,
) {
    fun start() =
        scope.launch {
            analysisEnabled.collect { enabled ->
                if (enabled == false) onDisabled()
            }
        }
}
