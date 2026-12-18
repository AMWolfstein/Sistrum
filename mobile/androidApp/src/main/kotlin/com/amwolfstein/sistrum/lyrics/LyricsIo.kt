package com.amwolfstein.sistrum.lyrics

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Reads at most [maxBytes] + 1 bytes without relying on `InputStream.readNBytes`, which is API 33
 * while the app starts at API 31. A result longer than [maxBytes] is rejected by the caller.
 */
internal fun InputStream.readAtMost(maxBytes: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val chunk = ByteArray(8 * 1024)
    var total = 0
    while (total <= maxBytes) {
        val wanted = minOf(chunk.size, maxBytes + 1 - total)
        if (wanted <= 0) break
        val count = read(chunk, 0, wanted)
        if (count < 0) break
        output.write(chunk, 0, count)
        total += count
    }
    return output.toByteArray()
}

/** Swallows ordinary file access failures, never linker errors or cancellation. */
internal fun <T> ignoreLyricsFileFailure(block: () -> T): T? =
    try {
        block()
    } catch (_: Exception) {
        null
    }
