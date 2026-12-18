package com.amwolfstein.sistrum.library.metadata

/** Image containers the artwork cache can store. */
internal enum class ArtworkFormat(
    val suffix: String,
) {
    Jpeg(".jpg"),
    Png(".png"),
    Webp(".webp"),
}

/**
 * Structural completeness checks for the containers the cache accepts.
 *
 * Android's `BitmapFactory` returns a bitmap for `kIncompleteInput`, so a
 * non-null decode result is not proof that the artwork is complete. These
 * checks follow the container structure instead (JPEG segments and EOI, PNG
 * chunks through IEND, WebP RIFF chunks), which behaves the same on the host
 * and on the phone. The platform decode still runs afterwards; only the last
 * few platform-specific decoder quirks remain device-only.
 */
internal object ImageCompleteness {
    private val JpegSignature = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())
    private val PngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    private val Riff = "RIFF".toByteArray(Charsets.US_ASCII)
    private val Webp = "WEBP".toByteArray(Charsets.US_ASCII)

    fun formatOf(data: ByteArray): ArtworkFormat? =
        when {
            data.startsWith(JpegSignature) -> ArtworkFormat.Jpeg
            data.startsWith(PngSignature) -> ArtworkFormat.Png
            data.startsWith(Riff) && data.size >= 12 && data.matches(8, Webp) -> ArtworkFormat.Webp
            else -> null
        }

    fun isComplete(data: ByteArray): Boolean =
        when (formatOf(data)) {
            ArtworkFormat.Jpeg -> jpegComplete(data)
            ArtworkFormat.Png -> pngComplete(data)
            ArtworkFormat.Webp -> webpComplete(data)
            null -> false
        }

    /**
     * Walks JPEG markers in order. A crop inside compressed data has no EOI,
     * while marker fill bytes and restart markers stay legal.
     */
    private fun jpegComplete(data: ByteArray): Boolean {
        if (data.size < 4 || u8(data, 0) != 0xff || u8(data, 1) != 0xd8) return false
        var index = 2
        var sawStartOfScan = false
        while (index + 1 < data.size) {
            if (u8(data, index) != 0xff) {
                if (!sawStartOfScan) return false
                index++
                continue
            }
            var markerIndex = index + 1
            while (markerIndex < data.size && u8(data, markerIndex) == 0xff) markerIndex++
            if (markerIndex >= data.size) return false
            val marker = u8(data, markerIndex)
            index = markerIndex + 1
            when {
                marker == 0xd9 -> {
                    return sawStartOfScan
                }

                marker == 0x00 -> {
                    if (!sawStartOfScan) return false
                }

                marker in 0xd0..0xd7 -> {
                    if (!sawStartOfScan) return false
                }

                marker == 0xd8 || marker == 0x01 -> {
                    Unit
                }

                else -> {
                    if (index + 2 > data.size) return false
                    val length = u16be(data, index)
                    if (length < 2 || index + length > data.size) return false
                    if (marker == 0xda) sawStartOfScan = true
                    index += length
                }
            }
        }
        return false
    }

    /** Requires a valid IHDR, at least one IDAT and the IEND chunk. */
    private fun pngComplete(data: ByteArray): Boolean {
        var index = 8
        var first = true
        var sawImageData = false
        while (index + 12 <= data.size) {
            val length = u32be(data, index)
            if (length > (data.size - index - 12).toLong()) return false
            val type = ascii(data, index + 4)
            if (first && type != "IHDR") return false
            first = false
            when (type) {
                "IDAT" -> sawImageData = true
                "IEND" -> return sawImageData && length == 0L
            }
            index += 12 + length.toInt()
        }
        return false
    }

    /** Requires every RIFF chunk to fit inside the declared WebP payload. */
    private fun webpComplete(data: ByteArray): Boolean {
        if (data.size < 12 || !data.matches(0, Riff) || !data.matches(8, Webp)) return false
        val end = u32le(data, 4) + 8
        if (end < 12 || end > data.size) return false
        var index = 12
        while (index < end) {
            if (index + 8 > end) return false
            val length = u32le(data, index + 4)
            val next = index + 8L + length + (length and 1L)
            if (next > end) return false
            index = next.toInt()
        }
        return index.toLong() == end
    }

    private fun u8(
        data: ByteArray,
        offset: Int,
    ): Int = data[offset].toInt() and 0xff

    private fun u16be(
        data: ByteArray,
        offset: Int,
    ): Int = (u8(data, offset) shl 8) or u8(data, offset + 1)

    private fun u32be(
        data: ByteArray,
        offset: Int,
    ): Long =
        (u8(data, offset).toLong() shl 24) or
            (u8(data, offset + 1).toLong() shl 16) or
            (u8(data, offset + 2).toLong() shl 8) or
            u8(data, offset + 3).toLong()

    private fun u32le(
        data: ByteArray,
        offset: Int,
    ): Long =
        u8(data, offset).toLong() or
            (u8(data, offset + 1).toLong() shl 8) or
            (u8(data, offset + 2).toLong() shl 16) or
            (u8(data, offset + 3).toLong() shl 24)

    private fun ascii(
        data: ByteArray,
        offset: Int,
    ): String = String(data, offset, 4, Charsets.US_ASCII)

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean = matches(0, prefix)

    private fun ByteArray.matches(
        offset: Int,
        expected: ByteArray,
    ): Boolean {
        if (offset < 0 || offset + expected.size > size) return false
        for (index in expected.indices) if (this[offset + index] != expected[index]) return false
        return true
    }
}
