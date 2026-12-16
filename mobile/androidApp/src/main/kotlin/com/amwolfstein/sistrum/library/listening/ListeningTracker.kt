package com.amwolfstein.sistrum.library.listening

import java.util.UUID

/**
 * Port of the pinned desktop `Domain/Listening/Listening.swift` tracker.
 *
 * The player supplies transport boundaries, a wall clock for stored
 * timestamps, and a monotonic clock for audible seconds. Keeping the two
 * clocks apart means a device clock change cannot create or erase listening
 * time, while stored rows still use the desktop's wall-clock ordering.
 */
internal class PlaybackListeningTracker(
    private val makeId: () -> String = { UUID.randomUUID().toString().lowercase() },
) {
    private class Session(
        val trackId: String,
        var start: Long,
        var activeAt: Long?,
        var seconds: Int = 0,
        var qualified: Boolean = false,
    )

    private class Attempt(
        var value: PlaybackAttempt,
        var activeAt: Long?,
    )

    private class Threshold(
        val trackId: String,
        val durationMs: Int,
        var start: Long,
        var nowPlayingReported: Boolean = false,
        var counted: Boolean = false,
        var confirmed: Boolean = false,
    )

    private class Fade(
        val outgoingId: String,
        val start: Long,
        val maxMs: Long,
    )

    private var session: Session? = null
    private var attempt: Attempt? = null
    private var threshold: Threshold? = null
    private var fade: Fade? = null

    val activeTrackId: String? get() = session?.trackId ?: attempt?.value?.trackId

    val openAttemptTrackId: String? get() = attempt?.value?.trackId

    /** A track became audible from [positionMs] (hard load or gapless hand-off). */
    fun start(
        trackId: String,
        durationMs: Int,
        positionMs: Long,
        now: Long,
        activeNow: Long,
    ): List<ListeningEffect> {
        val effects = mutableListOf<ListeningEffect>()
        // Restarting the same track while its attempt is still open is a resume,
        // not a new attempt. This covers output recovery while paused and any
        // caller that reloads the current track.
        if (attempt?.value?.trackId == trackId) {
            return resume(trackId, durationMs, positionMs, now, activeNow)
        }
        // A rejected hand-off or a missed caller must not silently overwrite an
        // open attempt for a different track.
        if (attempt?.value?.trackId?.let { it != trackId } == true) {
            effects += finish(PlaybackEndReason.SKIPPED, now, activeNow)
        }
        session = Session(trackId, now, activeNow)
        val value = PlaybackAttempt(makeId(), trackId, now, positionMs)
        attempt = Attempt(value, activeNow)
        threshold = Threshold(trackId, durationMs, now - positionMs)
        effects += ListeningEffect.AttemptStarted(value)
        return effects
    }

    /** A track was loaded without playing (restored session, navigation while paused). */
    fun selected(trackId: String, durationMs: Int, positionMs: Long, now: Long) {
        threshold = Threshold(trackId, durationMs, now - positionMs)
    }

    /** Persists the current session and finishes the attempt. */
    fun finish(reason: PlaybackEndReason, now: Long, activeNow: Long): List<ListeningEffect> {
        val effects = flush(now, activeNow).toMutableList()
        pauseAttempt(activeNow)
        attempt?.value?.let { value ->
            effects += ListeningEffect.AttemptFinished(value.copy(endedAt = now, endReason = reason))
        }
        attempt = null
        return effects
    }

    /** Pause stops both clocks and persists the session so analytics stays current. */
    fun pause(now: Long, activeNow: Long): List<ListeningEffect> {
        pauseAttempt(activeNow)
        return flush(now, activeNow)
    }

    /** Resuming continues the attempt and starts a fresh session. */
    fun resume(
        trackId: String,
        durationMs: Int,
        positionMs: Long,
        now: Long,
        activeNow: Long,
    ): List<ListeningEffect> {
        val effects = mutableListOf<ListeningEffect>()
        when {
            session == null -> session = Session(trackId, now, activeNow)
            session?.activeAt == null -> session?.activeAt = activeNow
        }
        if (attempt?.value?.trackId == trackId) {
            if (attempt?.activeAt == null) attempt?.activeAt = activeNow
        } else {
            val value = PlaybackAttempt(makeId(), trackId, now, positionMs)
            attempt = Attempt(value, activeNow)
            effects += ListeningEffect.AttemptStarted(value)
        }
        if (threshold?.trackId != trackId) {
            threshold = Threshold(trackId, durationMs, now - positionMs)
        }
        return effects
    }

    /** A seek moves the threshold start so the stale-position guard accepts the new position. */
    fun seeked(positionMs: Long, now: Long) {
        threshold?.start = now - positionMs
        threshold?.confirmed = true
    }

    /** Crossfade hand-off: outgoing completes, incoming owns the overlap until split. */
    fun crossfadeStarted(
        outgoingId: String,
        incomingId: String,
        durationMs: Int,
        fadeMs: Long,
        now: Long,
        activeNow: Long,
    ): List<ListeningEffect> {
        val effects = finish(PlaybackEndReason.COMPLETED, now, activeNow).toMutableList()
        effects += start(incomingId, durationMs, 0, now, activeNow)
        fade = Fade(outgoingId, now, fadeMs)
        return effects
    }

    /** Splits the actual overlap equally between outgoing and incoming. */
    fun crossfadeFinished(now: Long, activeNow: Long): List<ListeningEffect> {
        val current = fade ?: return emptyList()
        fade = null
        val overlapSeconds = (minOf(now - current.start, current.maxMs) / 1_000).toInt()
        var share = overlapSeconds / 2
        if (share < 1) return emptyList()
        session?.activeAt?.let { activeAt ->
            session?.seconds = (session?.seconds ?: 0) + ((activeNow - activeAt).coerceAtLeast(0) / 1_000).toInt()
            session?.activeAt = activeNow
        }
        share = minOf(share, session?.seconds ?: 0)
        session?.seconds = (session?.seconds ?: 0) - share
        if (share <= 0) return emptyList()
        return listOf(
            ListeningEffect.Session(
                ListeningSession(makeId(), current.outgoingId, current.start, now, share, qualifiedPlay = false),
            ),
        )
    }

    /** Position tick while a track is current (threshold then checkpoint). */
    fun tick(
        trackId: String,
        positionMs: Long,
        playing: Boolean,
        now: Long,
        activeNow: Long,
    ): List<ListeningEffect> =
        threshold(trackId, positionMs, playing, now) + checkpoint(now, activeNow)

    private fun threshold(trackId: String, positionMs: Long, playing: Boolean, now: Long): List<ListeningEffect> {
        val value = threshold?.takeIf { it.trackId == trackId } ?: return emptyList()
        // A position far beyond wall time since start is a stale engine report.
        if (!value.counted && positionMs > now - value.start + 5_000) return emptyList()
        if (positionMs < 2_000) value.confirmed = true
        // Restart of the same track (Repeat One, seek to start).
        if (positionMs < 1_000 && value.counted) {
            value.counted = false
            value.confirmed = true
            value.start = now
        }
        if (!playing || !value.confirmed) return emptyList()
        val effects = mutableListOf<ListeningEffect>()
        if (!value.nowPlayingReported && positionMs >= NowPlayingPositionMs) {
            value.nowPlayingReported = true
            effects += ListeningEffect.NowPlaying(trackId)
        }
        if (value.counted || value.durationMs < MinimumScrobbleDurationMs ||
            (positionMs < value.durationMs / 2 && positionMs < ScrobbleCapPositionMs)
        ) {
            return effects
        }
        value.counted = true
        value.confirmed = false
        if (session?.trackId == trackId) session?.qualified = true
        effects += ListeningEffect.PlayCounted(trackId)
        effects += ListeningEffect.Scrobble(trackId, value.start)
        return effects
    }

    /** Persists long uninterrupted sessions every minute so a crash loses little. */
    private fun checkpoint(now: Long, activeNow: Long): List<ListeningEffect> {
        val current = session ?: return emptyList()
        val activeAt = current.activeAt ?: return emptyList()
        if (now - current.start < CheckpointIntervalMs) return emptyList()
        val seconds = current.seconds + ((activeNow - activeAt).coerceAtLeast(0) / 1_000).toInt()
        session = Session(current.trackId, now, activeNow)
        return record(current.trackId, current.start, now, seconds, current.qualified)
    }

    private fun flush(now: Long, activeNow: Long): List<ListeningEffect> {
        val current = session ?: return emptyList()
        session = null
        var seconds = current.seconds
        current.activeAt?.let { seconds += ((activeNow - it).coerceAtLeast(0) / 1_000).toInt() }
        return record(current.trackId, current.start, now, seconds.coerceAtLeast(0), current.qualified)
    }

    private fun pauseAttempt(activeNow: Long) {
        val current = attempt ?: return
        val activeAt = current.activeAt ?: return
        current.value = current.value.copy(
            listenedSeconds = current.value.listenedSeconds + ((activeNow - activeAt).coerceAtLeast(0) / 1_000).toInt(),
        )
        current.activeAt = null
    }

    /**
     * Output interruption excludes wall time without closing the session or
     * attempt; the desktop tracker has no direct equivalent because its audio
     * engine does not recreate the stream on a route change.
     */
    fun suspendForInterruption(activeNow: Long) {
        session?.let { current ->
            current.activeAt?.let { activeAt ->
                current.seconds += ((activeNow - activeAt).coerceAtLeast(0) / 1_000).toInt()
                current.activeAt = null
            }
        }
        attempt?.let { current ->
            current.activeAt?.let { activeAt ->
                current.value = current.value.copy(
                    listenedSeconds = current.value.listenedSeconds +
                        ((activeNow - activeAt).coerceAtLeast(0) / 1_000).toInt(),
                )
                current.activeAt = null
            }
        }
    }

    fun resumeAfterInterruption(activeNow: Long) {
        session?.activeAt = activeNow
        attempt?.activeAt = activeNow
    }

    private fun record(trackId: String, start: Long, end: Long, seconds: Int, qualified: Boolean): List<ListeningEffect> {
        if (seconds < MinimumSessionSeconds) return emptyList()
        return listOf(ListeningEffect.Session(ListeningSession(makeId(), trackId, start, end, seconds, qualified)))
    }

    private companion object {
        const val MinimumSessionSeconds = 10
        const val CheckpointIntervalMs = 60_000L
        const val NowPlayingPositionMs = 3_000L
        const val ScrobbleCapPositionMs = 240_000L
        const val MinimumScrobbleDurationMs = 30_000
    }
}
