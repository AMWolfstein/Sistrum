package com.amwolfstein.sistrum.library.listening

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Local calendar day keys and the desktop midnight split. */
internal object ListeningDays {
    fun key(
        epochMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String =
        Instant
            .ofEpochMilli(epochMs)
            .atZone(zone)
            .toLocalDate()
            .toString()

    fun key(date: LocalDate): String = date.toString()

    /**
     * Distributes listened seconds across local days in proportion to wall
     * time (desktop `splitListeningByLocalDate`); the last day receives the
     * remainder.
     */
    fun split(
        start: Long,
        end: Long,
        seconds: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Map<String, Int> {
        if (end <= start) return mapOf(key(start, zone) to seconds)
        val wall = end - start
        val result = linkedMapOf<String, Int>()
        var remaining = seconds
        var cursor = start
        while (cursor < end) {
            val cursorDate = Instant.ofEpochMilli(cursor).atZone(zone)
            val midnight =
                cursorDate
                    .toLocalDate()
                    .plusDays(1)
                    .atStartOfDay(zone)
                    .toInstant()
                    .toEpochMilli()
            val next = minOf(midnight, end)
            var part = (((next - cursor).toDouble() / wall) * seconds).toInt()
            if (next == end) part = remaining
            if (part > 0) {
                val day = cursorDate.toLocalDate().toString()
                result[day] = (result[day] ?: 0) + part
                remaining -= part
            }
            cursor = next
        }
        if (result.isEmpty()) result[key(start, zone)] = seconds
        return result
    }
}
