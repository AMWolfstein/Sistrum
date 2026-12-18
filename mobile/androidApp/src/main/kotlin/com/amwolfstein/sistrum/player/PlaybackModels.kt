package com.amwolfstein.sistrum.player

import android.media.AudioManager
import com.amwolfstein.sistrum.lyrics.Lyric

internal const val PlaybackLogTag = "SistrumPlayback"

internal fun clampSeekPosition(
    positionMs: Long,
    durationMs: Long,
): Long = positionMs.coerceAtLeast(0L).let { position -> if (durationMs > 0L) position.coerceAtMost(durationMs) else position }

/** Queue item IDs are their active-order indexes, as required by Android's MediaSession. */
internal fun activeQueueItemId(snapshot: PlaybackQueueSnapshot): Long =
    snapshot.currentIndex.takeIf { it in snapshot.activeTrackIds.indices }?.toLong() ?: -1L

/** Android sends this action when the current music output is about to become audible. */
internal fun audioBecomingNoisyRequiresPause(action: String?): Boolean = action == AudioManager.ACTION_AUDIO_BECOMING_NOISY

internal enum class AudioFocusChangeAction { Pause, PauseAndResumeOnGain, Duck, Restore, Ignore }

internal fun audioFocusChangeAction(change: Int): AudioFocusChangeAction =
    when (change) {
        AudioManager.AUDIOFOCUS_LOSS -> AudioFocusChangeAction.Pause
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> AudioFocusChangeAction.PauseAndResumeOnGain
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> AudioFocusChangeAction.Duck
        AudioManager.AUDIOFOCUS_GAIN -> AudioFocusChangeAction.Restore
        else -> AudioFocusChangeAction.Ignore
    }

/** AAudio streams cannot be restarted after Android disconnects their output route. */
internal fun audioOutputDisconnectRequiresRecovery(isOutputDisconnected: Boolean): Boolean = isOutputDisconnected

/**
 * Play resumes the decoder only while it still holds the selected queue item.
 * A restored decoder can retain the previously stopped item while Append or
 * Play Next changes the selection, including the past-end insertion rules.
 */
internal fun shouldLoadSelectedOnResume(
    selectedTrackId: String?,
    stateItemId: String?,
): Boolean = selectedTrackId != null && selectedTrackId != stateItemId

/** Desktop exhaustion calls `stop()`, so both manual and natural end save position zero. */
@Suppress("UNUSED_PARAMETER")
internal fun stoppedCurrentPosition(
    reason: PlaybackEndReason,
    durationMs: Long,
): Long = 0L

/** Pure policy shared by the service ticker and host tests. */
internal fun shouldStartCrossfade(
    crossfadeSeconds: Int,
    positionMs: Long,
    durationMs: Long,
    hasPreloadedNext: Boolean,
): Boolean {
    if (!hasPreloadedNext || crossfadeSeconds <= 0 || durationMs < 2_000L) return false
    val remainingMs = durationMs - positionMs
    val effectiveFadeMs = fadeWindowMs(crossfadeSeconds, durationMs)
    return remainingMs in 401..effectiveFadeMs
}

internal const val PlaybackPollIntervalMs = 200L
internal const val CrossfadePollIntervalMs = 25L
internal const val CrossfadePollLeadMs = 500L

/**
 * Position polling is 200 ms normally. Near the crossfade window poll at 25 ms
 * so the full fade starts within the device timing tolerance (50 ms) instead
 * of draining the outgoing track early and cutting the overlap short.
 *
 * Fast polling only helps when the service can actually begin the fade: the
 * next track is preloaded and no fade (or its 300 ms cleanup timer) is still
 * active. Polling fast while preload is pending or the fade is already running
 * cannot start a fade earlier and only wakes the service unnecessarily.
 */
internal fun playbackPollDelayMs(
    crossfadeSeconds: Int,
    positionMs: Long,
    durationMs: Long,
    preloadedNextReady: Boolean = true,
    fadeActive: Boolean = false,
): Long {
    if (fadeActive || !preloadedNextReady || crossfadeSeconds <= 0 || durationMs < 2_000L) {
        return PlaybackPollIntervalMs
    }
    val remainingMs = durationMs - positionMs
    val fadeMs = fadeWindowMs(crossfadeSeconds, durationMs)
    return if (remainingMs > 0L && remainingMs <= fadeMs + CrossfadePollLeadMs) {
        CrossfadePollIntervalMs
    } else {
        PlaybackPollIntervalMs
    }
}

internal fun fadeWindowMs(
    seconds: Int,
    durationMs: Long,
) = minOf(clampCrossfadeSeconds(seconds) * 1_000L, durationMs.coerceAtLeast(0) / 2)

/** Audible overlap only. A late start still uses the full ramp on the incoming deck. */
internal fun crossfadeDurationMs(
    crossfadeSeconds: Int,
    positionMs: Long,
    durationMs: Long,
): Long =
    minOf(
        fadeWindowMs(crossfadeSeconds, durationMs),
        (durationMs - positionMs).coerceAtLeast(0L),
    )

/**
 * The native engine has exactly two source slots. During a fade they belong to
 * the incoming and outgoing tracks, so the queue's following item cannot be
 * loaded until the outgoing slot has been retired.
 */
internal fun canPreloadNext(isCrossfading: Boolean): Boolean = !isCrossfading

/** Normalized engine volume; mute is separate and a duck request scales the same value. */
internal fun outputGain(
    volume: Float,
    muted: Boolean,
    ducked: Boolean,
): Float = if (muted) 0f else volume.coerceIn(0f, 1f) * if (ducked) 0.2f else 1f

/** Visual lifecycle for an automatic native audio crossfade; manual changes never create one. */
internal data class ArtworkCrossfadeTransition(
    val id: Long,
    val fromArtworkPath: String?,
    val toArtworkPath: String?,
    val startedAtElapsedMs: Long,
    val durationMs: Long = 3_000,
) {
    fun progressAt(elapsedRealtimeMs: Long): Float = ((elapsedRealtimeMs - startedAtElapsedMs) / durationMs.toFloat()).coerceIn(0f, 1f)
}

sealed interface PlaybackState {
    data object Idle : PlaybackState

    data class Preparing(
        val item: PlaybackItem,
        val startPaused: Boolean = false,
    ) : PlaybackState

    data class Playing(
        val item: PlaybackItem,
        val positionMs: Long,
        val durationMs: Long,
    ) : PlaybackState

    data class Paused(
        val item: PlaybackItem,
        val positionMs: Long,
        val durationMs: Long,
    ) : PlaybackState

    data class Failed(
        val trackId: String?,
        val reason: String,
    ) : PlaybackState
}

/** Desktop `PlaybackLyrics`: the one lyric and its loading/failure state shared by every surface. */
internal data class PlaybackLyricsState(
    val trackId: String? = null,
    val lyric: Lyric? = null,
    val loading: Boolean = false,
    val failed: Boolean = false,
)

/**
 * A surface may only show a lyric that belongs to its current track. While the new track's lyric
 * is loading, the previous track's text is replaced by an empty loading state.
 */
internal fun visiblePlaybackLyrics(
    state: PlaybackState,
    lyrics: PlaybackLyricsState,
): PlaybackLyricsState {
    val current = state.trackIdOrNull()
    return if (lyrics.trackId == current) lyrics else PlaybackLyricsState(trackId = current, loading = current != null)
}

internal fun PlaybackState.itemOrNull(): PlaybackItem? =
    when (this) {
        is PlaybackState.Preparing -> item
        is PlaybackState.Playing -> item
        is PlaybackState.Paused -> item
        PlaybackState.Idle, is PlaybackState.Failed -> null
    }

internal fun PlaybackState.trackIdOrNull(): String? = itemOrNull()?.trackId

/**
 * A saved position belongs to the saved track. A queue-only change (Append,
 * Play Next, removal) may select another item while the old decoder still
 * reports the previous position; that position must not be stored for it.
 */
internal fun savedPositionFor(
    snapshot: PlaybackQueueSnapshot,
    itemId: String?,
    positionMs: Long,
): Long = if (itemId != null && itemId == snapshot.currentTrackId) positionMs.coerceAtLeast(0L) else 0L

/** Whether a play/pause control should pause, as a track that is still opening will start by itself. */
internal fun playsNow(state: PlaybackState): Boolean =
    state is PlaybackState.Playing || (state is PlaybackState.Preparing && !state.startPaused)

/** Sleep inhibition is held only while playing and when the setting allows it. */
internal fun shouldHoldPlaybackWakeLock(
    state: PlaybackState,
    preventSleep: Boolean,
): Boolean = preventSleep && state is PlaybackState.Playing

/** A stopped-at-end item replays from the start; a paused item resumes where it is. */
internal fun resumePositionMs(
    positionMs: Long,
    durationMs: Long,
    hasDecoder: Boolean,
): Long = if (!hasDecoder && durationMs > 0L && positionMs >= durationMs) 0L else positionMs.coerceAtLeast(0L)

/** A seek names the track its caller saw; a replaced track drops the seek. */
internal fun shouldApplySeek(
    requestedTrackId: String?,
    currentTrackId: String?,
): Boolean = requestedTrackId == null || requestedTrackId == currentTrackId

/** A native hand-off is trusted only when the promoted slot is the queue's next item. */
internal fun rejectedPreloadHandoff(
    transition: QueueTransition,
    incomingId: String?,
): Boolean = incomingId == null || transition !is QueueTransition.Play || transition.trackId != incomingId

/** A same-track gapless loop must not emit a false track-change notification. */
internal fun shouldNotifyTrackChange(
    previousTrackId: String?,
    incomingTrackId: String,
): Boolean = previousTrackId != incomingTrackId

/** Patches favorite data without changing queue order, transport or position. */
internal fun PlaybackState.withFavorite(
    trackId: String,
    isFavorite: Boolean,
): PlaybackState =
    when (this) {
        is PlaybackState.Preparing -> {
            if (item.trackId == trackId) copy(item = item.copy(isFavorite = isFavorite)) else this
        }

        is PlaybackState.Playing -> {
            if (item.trackId == trackId) copy(item = item.copy(isFavorite = isFavorite)) else this
        }

        is PlaybackState.Paused -> {
            if (item.trackId == trackId) copy(item = item.copy(isFavorite = isFavorite)) else this
        }

        PlaybackState.Idle, is PlaybackState.Failed -> {
            this
        }
    }

/** A newly selected queue takes precedence over restoring the prior session. */
internal fun playbackActionReplacesRestoredQueue(action: String?): Boolean =
    when (action) {
        PlaybackService.ActionPlay, PlaybackService.ActionShuffle,
        PlaybackService.ActionPlayAlbum, PlaybackService.ActionPlayCollection, PlaybackService.ActionShuffleLibrary,
        -> true

        else -> false
    }

internal fun interface PlaybackItemResolver {
    suspend fun resolve(trackId: String): PlaybackItem?
}
