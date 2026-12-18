package com.amwolfstein.sistrum.library.listening

import java.time.Instant
import java.time.ZoneId

/** Splits a listening span across local calendar days, matching the desktop split. */
internal fun splitListeningByDate(
    startedAt: Long,
    endedAt: Long,
    seconds: Int,
): Map<String, Int> {
    if (seconds <= 0 || endedAt <= startedAt) return mapOf(localDate(startedAt) to seconds.coerceAtLeast(0))
    val zone = ZoneId.systemDefault()
    val result = linkedMapOf<String, Int>()
    var cursor = Instant.ofEpochMilli(startedAt).atZone(zone)
    val end = Instant.ofEpochMilli(endedAt).atZone(zone)
    var remaining = seconds
    val wallMs = endedAt - startedAt
    while (cursor.isBefore(end)) {
        val next = minOf(cursor.toLocalDate().plusDays(1).atStartOfDay(zone), end)
        val part =
            if (next ==
                end
            ) {
                remaining
            } else {
                (((next.toInstant().toEpochMilli() - cursor.toInstant().toEpochMilli()).toDouble() / wallMs) * seconds).toInt()
            }
        if (part > 0) result[cursor.toLocalDate().toString()] = (result[cursor.toLocalDate().toString()] ?: 0) + part
        remaining -= part
        cursor = next
    }
    return result.ifEmpty { mapOf(localDate(startedAt) to seconds) }
}

private fun localDate(epochMs: Long): String =
    Instant
        .ofEpochMilli(epochMs)
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
        .toString()
