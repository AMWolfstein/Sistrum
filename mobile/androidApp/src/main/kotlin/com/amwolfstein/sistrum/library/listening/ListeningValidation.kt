package com.amwolfstein.sistrum.library.listening

import com.amwolfstein.sistrum.player.DailyPlaybackAttemptStat
import com.amwolfstein.sistrum.player.DailyTrackListeningStat
import com.amwolfstein.sistrum.player.ListeningSession
import com.amwolfstein.sistrum.player.PlaybackAttempt

/** A listening history snapshot kept local (no upload transport). */
internal data class ListeningSnapshotData(
    val reconciliationId: String,
    val sessions: List<ListeningSession> = emptyList(),
    val attempts: List<PlaybackAttempt> = emptyList(),
    val dailyTracks: List<DailyTrackListeningStat> = emptyList(),
    val dailyAttempts: List<DailyPlaybackAttemptStat> = emptyList(),
    val signature: String = "",
)

/**
 * Desktop `ListeningSyncSnapshot.validationFailure`: the first broken row,
 * named without its contents. Kept as a pure local validator for history data.
 */
internal object ListeningValidation {
    fun validationFailure(
        snapshot: ListeningSnapshotData,
        nowMs: Long,
    ): String? {
        val datePattern = Regex("""\d{4}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\d|3[01])""")
        val latest = nowMs + 300_000

        fun counter(value: Int) = value in 0..1_000_000_000

        fun identifier(value: String) = value.isNotEmpty() && value.encodeToByteArray().size <= 128

        fun span(
            started: Long,
            ended: Long,
        ): String? =
            when {
                started <= 0 -> "started_at $started"
                ended < started -> "ended_at $ended before started_at $started"
                ended > latest -> "ended_at $ended after now $latest"
                else -> null
            }

        snapshot.sessions.forEachIndexed { index, row ->
            val at = "session[$index]"
            if (!identifier(row.id) || row.sourceDeviceId.isEmpty() || !identifier(row.trackId)) return "$at: identifier"
            span(row.startedAt, row.endedAt)?.let { return "$at: $it" }
            if (!counter(row.listenedSeconds)) return "$at: listened_seconds ${row.listenedSeconds}"
        }
        snapshot.attempts.forEachIndexed { index, row ->
            val at = "attempt[$index]"
            if (!identifier(row.id) || row.sourceDeviceId.isEmpty() || !identifier(row.trackId)) return "$at: identifier"
            span(row.startedAt, row.endedAt)?.let { return "$at: $it" }
            if (!counter(row.listenedSeconds)) return "$at: listened_seconds ${row.listenedSeconds}"
            if (row.endReason == null) return "$at: end_reason ''"
        }
        snapshot.dailyTracks.forEachIndexed { index, row ->
            val at = "daily_track[$index] ${row.localDate}"
            if (row.sourceDeviceId.isEmpty() || !identifier(row.trackId)) return "$at: identifier"
            if (!datePattern.matches(row.localDate)) return "$at: local_date"
            if (!counter(row.listenedSeconds) || !counter(row.playCount)) {
                return "$at: listened_seconds ${row.listenedSeconds}, play_count ${row.playCount}"
            }
        }
        snapshot.dailyAttempts.forEachIndexed { index, row ->
            val at = "daily_attempt[$index] ${row.localDate}"
            if (row.sourceDeviceId.isEmpty()) return "$at: identifier"
            if (!datePattern.matches(row.localDate)) return "$at: local_date"
            val counts =
                "attempts ${row.attempts}, completed ${row.completed}, skipped ${row.skipped}, " +
                    "stopped ${row.stopped}, listened_seconds ${row.listenedSeconds}"
            if (!counter(row.attempts) || !counter(row.completed) || !counter(row.skipped) ||
                !counter(row.stopped) || !counter(row.listenedSeconds)
            ) {
                return "$at: $counts"
            }
            if (row.completed.toLong() + row.skipped.toLong() + row.stopped.toLong() > row.attempts.toLong()) {
                return "$at: more ended than $counts"
            }
        }
        return null
    }

    fun isValid(
        snapshot: ListeningSnapshotData,
        nowMs: Long,
    ): Boolean = validationFailure(snapshot, nowMs) == null
}
