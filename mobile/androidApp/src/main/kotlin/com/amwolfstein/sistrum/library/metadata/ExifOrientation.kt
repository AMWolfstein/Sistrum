package com.amwolfstein.sistrum.library.metadata

import android.graphics.Bitmap
import android.graphics.Matrix

/**
 * Applies the stored EXIF orientation, including the mirrored cases.
 *
 * The desktop asks ImageIO for `kCGImageSourceCreateThumbnailWithTransform`,
 * which produces an upright thumbnail. Android's `BitmapFactory` ignores the
 * orientation tag, so the cache applies the same transform itself for both the
 * 64 px and 640 px variants, on first save and when a variant is backfilled.
 */
internal object ExifOrientation {
    const val Normal = 1

    /**
     * Reads orientation 1..8 from JPEG APP1, PNG `eXIf` or WebP `EXIF`;
     * default 1. These are the formats the cache accepts and that ImageIO can
     * transform.
     */
    fun of(data: ByteArray): Int =
        when {
            data.matches(0, JpegSignature) -> jpegOrientation(data)
            data.matches(0, PngSignature) -> pngOrientation(data)
            data.matches(0, Riff) && data.matches(8, Webp) -> webpOrientation(data)
            else -> Normal
        }

    private fun jpegOrientation(data: ByteArray): Int {
        var index = 2
        while (index < data.size) {
            if (u8(data, index) != 0xff) return Normal
            // A marker may be preceded by any number of 0xFF fill bytes.
            while (index < data.size && u8(data, index) == 0xff) index++
            if (index >= data.size) return Normal
            val marker = u8(data, index)
            index++
            when {
                marker == 0xd8 || marker == 0x01 || marker in 0xd0..0xd7 -> continue
                marker == 0xda || marker == 0xd9 -> return Normal
            }
            if (index + 2 > data.size) return Normal
            val length = u16(data, index)
            if (length < 2 || index + length > data.size) return Normal
            if (marker == 0xe1 && length >= 8 && data.matches(index + 2, ExifHeader)) {
                parseTiff(data, index + 8, index + length)?.let { return it }
                return Normal
            }
            index += length
        }
        return Normal
    }

    /** PNG stores the TIFF payload in an `eXIf` chunk, before IDAT. */
    private fun pngOrientation(data: ByteArray): Int {
        var index = 8
        while (index + 12 <= data.size) {
            val length = read32be(data, index)
            if (length > (data.size - index - 12).toLong()) return Normal
            val type = ascii(data, index + 4)
            val start = index + 8
            val end = start + length.toInt()
            if (type == "eXIf") {
                parseTiff(data, start, end)?.let { return it }
            }
            if (type == "IDAT" || type == "IEND") return Normal
            index = end + 4
        }
        return Normal
    }

    /** WebP stores EXIF either as a raw TIFF block or after `Exif\0\0`. */
    private fun webpOrientation(data: ByteArray): Int {
        if (data.size < 12) return Normal
        val declaredEnd = read32le(data, 4) + 8
        val end = minOf(declaredEnd, data.size.toLong())
        var index = 12
        while (index + 8 <= end) {
            val length = read32le(data, index + 4)
            val start = index.toLong() + 8
            val next = start + length + (length and 1L)
            if (next > end) return Normal
            if (ascii(data, index) == "EXIF") {
                val tiff = if (data.matches(start.toInt(), ExifHeader)) start.toInt() + 6 else start.toInt()
                parseTiff(data, tiff, next.toInt())?.let { return it }
            }
            index = next.toInt()
        }
        return Normal
    }

    /** Returns an upright copy; the source is recycled when a new bitmap is made. */
    fun apply(
        bitmap: Bitmap,
        orientation: Int,
    ): Bitmap {
        if (orientation == Normal) return bitmap
        val matrix = Matrix()
        when (orientation) {
            2 -> {
                matrix.setScale(-1f, 1f)
            }

            3 -> {
                matrix.setRotate(180f)
            }

            4 -> {
                matrix.setScale(1f, -1f)
            }

            5 -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }

            6 -> {
                matrix.setRotate(90f)
            }

            7 -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }

            8 -> {
                matrix.setRotate(-90f)
            }

            else -> {
                return bitmap
            }
        }
        val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (upright !== bitmap) bitmap.recycle()
        return upright
    }

    /** `start` points at the TIFF header (`II`/`MM`) and `end` is the segment end. */
    private fun parseTiff(
        data: ByteArray,
        start: Int,
        end: Int,
    ): Int? {
        if (start + 8 > end) return null
        val little =
            when {
                data[start] == 'I'.code.toByte() && data[start + 1] == 'I'.code.toByte() -> true
                data[start] == 'M'.code.toByte() && data[start + 1] == 'M'.code.toByte() -> false
                else -> return null
            }
        if (read16(data, start + 2, little) != 42) return null
        val ifdOffset = read32(data, start + 4, little)
        val ifd = start.toLong() + ifdOffset
        if (ifd < start || ifd + 2 > end) return null
        val entries = read16(data, ifd.toInt(), little)
        if (entries > 512) return null
        for (index in 0 until entries) {
            val entry = ifd.toInt() + 2 + index * 12
            if (entry + 12 > end) return null
            if (read16(data, entry, little) != 0x0112) continue
            val type = read16(data, entry + 2, little)
            val count = read32(data, entry + 4, little)
            if (type != 3 || count < 1) return null
            // A SHORT value lives in the first two bytes of the value field.
            val value = read16(data, entry + 8, little)
            return if (value in 1..8) value else null
        }
        return null
    }

    private fun read32be(
        data: ByteArray,
        offset: Int,
    ): Long =
        (u8(data, offset).toLong() shl 24) or
            (u8(data, offset + 1).toLong() shl 16) or
            (u8(data, offset + 2).toLong() shl 8) or
            u8(data, offset + 3).toLong()

    private fun read32le(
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

    private fun read16(
        data: ByteArray,
        offset: Int,
        little: Boolean,
    ): Int =
        if (little) {
            u8(data, offset) or (u8(data, offset + 1) shl 8)
        } else {
            (u8(data, offset) shl 8) or u8(data, offset + 1)
        }

    private fun read32(
        data: ByteArray,
        offset: Int,
        little: Boolean,
    ): Long {
        val bytes =
            longArrayOf(
                u8(data, offset).toLong(),
                u8(data, offset + 1).toLong(),
                u8(data, offset + 2).toLong(),
                u8(data, offset + 3).toLong(),
            )
        return if (little) {
            bytes[0] or (bytes[1] shl 8) or (bytes[2] shl 16) or (bytes[3] shl 24)
        } else {
            (bytes[0] shl 24) or (bytes[1] shl 16) or (bytes[2] shl 8) or bytes[3]
        }
    }

    private fun u8(
        data: ByteArray,
        offset: Int,
    ): Int = data[offset].toInt() and 0xff

    private fun u16(
        data: ByteArray,
        offset: Int,
    ): Int = (u8(data, offset) shl 8) or u8(data, offset + 1)

    private fun ByteArray.matches(
        offset: Int,
        expected: ByteArray,
    ): Boolean {
        if (offset < 0 || offset + expected.size > size) return false
        for (index in expected.indices) if (this[offset + index] != expected[index]) return false
        return true
    }

    private val ExifHeader = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII)
    private val JpegSignature = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())
    private val PngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    private val Riff = "RIFF".toByteArray(Charsets.US_ASCII)
    private val Webp = "WEBP".toByteArray(Charsets.US_ASCII)
}
