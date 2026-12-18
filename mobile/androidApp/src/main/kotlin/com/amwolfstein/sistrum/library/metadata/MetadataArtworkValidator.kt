package com.amwolfstein.sistrum.library.metadata

import android.graphics.Bitmap
import android.graphics.BitmapFactory

internal data class ArtworkDimensions(
    val width: Int,
    val height: Int,
)

/**
 * The decode boundary used while validating an embedded or fetched picture.
 *
 * Production always uses [BitmapArtworkDecoder]; the interface exists so a test
 * can prove that the size limits run before any decode is attempted.
 */
internal interface ArtworkDecoder {
    fun bounds(data: ByteArray): ArtworkDimensions?

    fun decodes(
        data: ByteArray,
        dimensions: ArtworkDimensions,
    ): Boolean
}

/**
 * Port of `NativeMetadataArtworkFiles.mime` from the pinned source.
 *
 * Embedded tag pictures are accepted only as JPEG or PNG, at most 32 MiB,
 * 16384 px per side and 40 megapixels. The container must be structurally
 * complete, the header bounds are checked before a bounded decode, and the
 * image must actually decode. Fetched artist images deliberately use the
 * generic desktop cache rules instead (see `corrections.md`).
 */
internal object MetadataArtworkValidator {
    const val MaxBytes = 32 * 1024 * 1024
    const val MaxSide = 16_384
    const val MaxPixels = 40_000_000L

    private val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    private val jpegSignature = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())

    /** Returns `image/png` or `image/jpeg`; throws [IllegalArgumentException] otherwise. */
    fun validate(
        data: ByteArray,
        decoder: ArtworkDecoder = BitmapArtworkDecoder,
    ): String {
        require(data.isNotEmpty() && data.size <= MaxBytes) { "Artwork exceeds 32 MiB or is empty" }
        val mime = mime(data)
        require(ImageCompleteness.isComplete(data)) { "Artwork is incomplete" }
        val dimensions =
            decoder.bounds(data)
                ?: throw IllegalArgumentException("Artwork has no readable dimensions")
        require(dimensions.width > 0 && dimensions.height > 0) { "Artwork has invalid dimensions" }
        require(dimensions.width <= MaxSide && dimensions.height <= MaxSide) {
            "Artwork exceeds 16384 px per side"
        }
        require(dimensions.width.toLong() * dimensions.height.toLong() <= MaxPixels) {
            "Artwork exceeds 40 megapixels"
        }
        require(decoder.decodes(data, dimensions)) { "Artwork cannot be decoded" }
        return mime
    }

    fun isAccepted(data: ByteArray): Boolean = runCatching { validate(data) }.isSuccess

    fun mime(data: ByteArray): String =
        when {
            data.startsWith(pngSignature) -> "image/png"
            data.startsWith(jpegSignature) -> "image/jpeg"
            else -> throw IllegalArgumentException("Artwork is not JPEG or PNG")
        }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
        if (size < prefix.size) return false
        for (index in prefix.indices) if (this[index] != prefix[index]) return false
        return true
    }
}

/** Header bounds first, then one bounded software decode in the platform decoder. */
internal object BitmapArtworkDecoder : ArtworkDecoder {
    /**
     * The sampled decode keeps the decoded longest side at or below this value.
     * It is a memory bound for the proof-of-decode bitmap, not a claim that the
     * source itself is at most 512 px.
     */
    private const val MaxDecodeSide = 512

    override fun bounds(data: ByteArray): ArtworkDimensions? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        return ArtworkDimensions(options.outWidth, options.outHeight)
    }

    override fun decodes(
        data: ByteArray,
        dimensions: ArtworkDimensions,
    ): Boolean {
        var sample = 1
        val longest = maxOf(dimensions.width, dimensions.height)
        while ((longest + sample - 1) / sample > MaxDecodeSide) sample *= 2
        return try {
            val bitmap: Bitmap =
                BitmapFactory.decodeByteArray(
                    data,
                    0,
                    data.size,
                    BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    },
                ) ?: return false
            bitmap.recycle()
            true
        } catch (_: RuntimeException) {
            false
        }
    }
}
