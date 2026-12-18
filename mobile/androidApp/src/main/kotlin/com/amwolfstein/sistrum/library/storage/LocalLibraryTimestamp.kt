package com.amwolfstein.sistrum.library.storage

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The desktop `SQLiteStore.timestampFormat` at `e03ae81`: UTC ISO-8601 with
 * exactly three fractional digits. A fixed width keeps stored timestamps
 * lexicographically chronological, including the exact-second boundary that
 * `Instant.toString()` drops.
 */
internal object LocalLibraryTimestamp {
    private val formatter =
        DateTimeFormatter
            .ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
            .withZone(ZoneOffset.UTC)

    fun format(instant: Instant = Instant.now()): String = formatter.format(instant)
}
