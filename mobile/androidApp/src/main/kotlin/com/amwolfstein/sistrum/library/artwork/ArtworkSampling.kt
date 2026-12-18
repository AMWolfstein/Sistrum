package com.amwolfstein.sistrum.library.artwork

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.amwolfstein.sistrum.artwork.ArtworkPalette
import com.amwolfstein.sistrum.library.metadata.ExifOrientation
import kotlin.math.roundToInt

/**
 * The Android half of desktop `ArtworkPaletteReader.pixels`: decode a cached
 * image into an upright thumbnail that fits `maxSize`, then collect opaque
 * (alpha >= 50%) RGB pixels. The original uses ImageIO thumbnails with
 * `kCGImageSourceCreateThumbnailWithTransform`; BitmapFactory ignores EXIF, so
 * the transform is applied explicitly here.
 */
internal object ArtworkSampling {
    data class Sampled(
        val width: Int,
        val height: Int,
        val pixels: List<ArtworkPalette.RGB>,
    )

    fun sample(
        data: ByteArray,
        maxSize: Int,
    ): Sampled? {
        if (data.isEmpty() || maxSize <= 0) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        // Never upscale: a 20 px cover samples at 20 px, like ImageIO.
        val box = minOf(maxSize, maxOf(bounds.outWidth, bounds.outHeight))
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= box) sample *= 2
        var decoded =
            BitmapFactory.decodeByteArray(
                data,
                0,
                data.size,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            ) ?: return null
        decoded = ExifOrientation.apply(decoded, ExifOrientation.of(data))
        val longest = maxOf(decoded.width, decoded.height)
        val scaled =
            if (longest > box && longest > 0) {
                val ratio = box.toFloat() / longest
                val width = (decoded.width * ratio).roundToInt().coerceIn(1, box)
                val height = (decoded.height * ratio).roundToInt().coerceIn(1, box)
                Bitmap.createScaledBitmap(decoded, width, height, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }
        return try {
            val pixels = IntArray(scaled.width * scaled.height)
            scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
            val colors = ArrayList<ArtworkPalette.RGB>(pixels.size)
            for (pixel in pixels) {
                val alpha = pixel ushr 24
                // The desktop reader draws into a premultipliedLast sRGB
                // context and feeds those stored bytes to the palette. Android
                // getPixels() returns straight ARGB, so premultiply here to keep
                // translucent covers on the same vector (alpha 128 red -> #800000).
                if (alpha < 128) continue

                fun premultiplied(channel: Int): Int = (channel * alpha + 127) / 255
                colors +=
                    ArtworkPalette.RGB(
                        r = premultiplied((pixel shr 16) and 0xFF),
                        g = premultiplied((pixel shr 8) and 0xFF),
                        b = premultiplied(pixel and 0xFF),
                    )
            }
            Sampled(scaled.width, scaled.height, colors)
        } finally {
            scaled.recycle()
        }
    }
}
