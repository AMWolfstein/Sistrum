package com.amwolfstein.sistrum.artwork

import com.amwolfstein.sistrum.domain.ThemeColor
import com.amwolfstein.sistrum.domain.ThemeColors
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Port of desktop `Airmedy/Infrastructure/Library/ArtworkPalette.swift`:
 * 3-cluster k-means (10 iterations) with farthest-point seeds, then
 * Vibrant/Dominant/Muted. All math is integer/float arithmetic and runs
 * locally; nothing here can perform I/O.
 */
object ArtworkPalette {
    data class RGB(
        val r: Int,
        val g: Int,
        val b: Int,
    ) {
        init {
            require(r in 0..255 && g in 0..255 && b in 0..255) { "RGB channels are 0...255" }
        }
    }

    val fallback: ThemeColors get() = ThemeColors.fallback

    fun extract(
        pixels: List<RGB>,
        backdropPixels: List<RGB>,
    ): ThemeColors {
        if (pixels.isEmpty()) return ThemeColors.fallback
        val backdrop = average(backdropPixels)
        val centers = kMeans(pixels, requested = 3, iterations = 10)
        if (centers.isEmpty()) return ThemeColors.fallback
        val counts = IntArray(centers.size)
        for (pixel in pixels) counts[nearest(pixel, centers)]++
        val vibrant = mostVibrant(centers, counts.toList())
        val dominant = largest(counts.toList())
        return ThemeColors(
            vibrant = hex(centers[vibrant]),
            muted = hex(muted(centers, counts.toList(), vibrant, dominant, backdrop)),
            dominant = hex(centers[dominant]),
            backdrop = hex(backdrop),
        )
    }

    fun average(pixels: List<RGB>): RGB {
        if (pixels.isEmpty()) return RGB(0, 0, 0)
        var r = 0L
        var g = 0L
        var b = 0L
        for (pixel in pixels) {
            r += pixel.r
            g += pixel.g
            b += pixel.b
        }
        val count = pixels.size.toLong()
        return RGB((r / count).toInt(), (g / count).toInt(), (b / count).toInt())
    }

    fun kMeans(
        pixels: List<RGB>,
        requested: Int,
        iterations: Int,
    ): List<RGB> {
        val k = min(requested, pixels.size)
        if (k <= 0) return emptyList()
        // Spread seeds across the color space so large flat backgrounds cannot
        // initialize every cluster to the same color.
        val centers = MutableList(k) { pixels[0] }
        for (index in 1 until k) {
            var best = -1
            for (pixel in pixels) {
                val distance = squaredDistance(pixel, centers[nearest(pixel, centers.subList(0, index))])
                if (distance > best) {
                    centers[index] = pixel
                    best = distance
                }
            }
        }
        val assignments = IntArray(pixels.size) { -1 }
        repeat(iterations) {
            var changed = false
            pixels.forEachIndexed { index, pixel ->
                val center = nearest(pixel, centers)
                if (assignments[index] != center) {
                    assignments[index] = center
                    changed = true
                }
            }
            if (!changed) return centers
            val sums = Array(k) { LongArray(3) }
            val counts = IntArray(k)
            pixels.forEachIndexed { index, pixel ->
                val center = assignments[index]
                sums[center][0] += pixel.r
                sums[center][1] += pixel.g
                sums[center][2] += pixel.b
                counts[center]++
            }
            for (index in centers.indices) {
                if (counts[index] == 0) continue
                centers[index] =
                    RGB(
                        (sums[index][0] / counts[index]).toInt(),
                        (sums[index][1] / counts[index]).toInt(),
                        (sums[index][2] / counts[index]).toInt(),
                    )
            }
        }
        return centers
    }

    fun nearest(
        pixel: RGB,
        centers: List<RGB>,
    ): Int {
        var best = 0
        var bestDistance = Int.MAX_VALUE
        centers.forEachIndexed { index, center ->
            val distance = squaredDistance(pixel, center)
            if (distance < bestDistance) {
                best = index
                bestDistance = distance
            }
        }
        return best
    }

    /** Clusters under 0.4% of pixels are ignored; colorfulness is damped below 2%. */
    fun mostVibrant(
        centers: List<RGB>,
        counts: List<Int>,
    ): Int {
        val total = counts.sum()
        var best = largest(counts)
        var bestScore = -1.0
        centers.forEachIndexed { index, center ->
            val ratio = counts[index].toDouble() / total.toDouble()
            if (ratio < 0.004) return@forEachIndexed
            val score = vibrance(center) * min(1.0, sqrt(ratio / 0.02))
            if (score > bestScore) {
                best = index
                bestScore = score
            }
        }
        return best
    }

    fun largest(counts: List<Int>): Int {
        var best = 0
        var bestCount = -1
        counts.forEachIndexed { index, count ->
            if (count > bestCount) {
                best = index
                bestCount = count
            }
        }
        return best
    }

    /** The prominent remaining cluster, or the backdrop when it covers under 2%. */
    fun muted(
        centers: List<RGB>,
        counts: List<Int>,
        vibrant: Int,
        dominant: Int,
        backdrop: RGB,
    ): RGB {
        var best = -1
        var bestCount = -1
        var total = 0
        counts.forEachIndexed { index, count ->
            total += count
            if (index != vibrant && index != dominant && count > bestCount) {
                best = index
                bestCount = count
            }
        }
        return if (best == -1 || bestCount * 50 < total) backdrop else centers[best]
    }

    /** HSV saturation x value. With normalized channels this equals max - min. */
    fun vibrance(color: RGB): Double {
        val r = color.r / 255.0
        val g = color.g / 255.0
        val b = color.b / 255.0
        val maximum = maxOf(r, g, b)
        val minimum = minOf(r, g, b)
        if (maximum <= 0.0) return 0.0
        return (maximum - minimum) / maximum * maximum
    }

    fun hex(color: RGB): String {
        val alphabet = "0123456789ABCDEF"
        return buildString(7) {
            append('#')
            for (channel in intArrayOf(color.r, color.g, color.b)) {
                append(alphabet[channel shr 4])
                append(alphabet[channel and 0x0F])
            }
        }
    }

    /** Case-insensitive `#RRGGBB` parsing that rejects malformed strings. */
    fun parseHex(value: String): RGB? {
        val parsed = ThemeColor.parse(value) ?: return null
        return RGB(
            r = (parsed.rgb shr 16) and 0xFF,
            g = (parsed.rgb shr 8) and 0xFF,
            b = parsed.rgb and 0xFF,
        )
    }

    private fun squaredDistance(
        a: RGB,
        b: RGB,
    ): Int {
        val dr = a.r - b.r
        val dg = a.g - b.g
        val db = a.b - b.b
        return dr * dr + dg * dg + db * db
    }
}
