package com.amwolfstein.sistrum.domain

import kotlin.math.sqrt

/**
 * Artwork-derived palette strings from `Domain/Playback/ThemeColors.swift`.
 * Values are uppercase `#RRGGBB`; the fallback is the desktop ArtworkPalette
 * default.
 */
data class ThemeColors(
    val vibrant: String,
    val muted: String,
    val dominant: String,
    val backdrop: String,
) {
    companion object {
        val fallback =
            ThemeColors(
                vibrant = "#E11D48",
                muted = "#6B7280",
                dominant = "#1F2937",
                backdrop = "#1F2937",
            )
    }
}

/** A persisted accent color and the foreground the desktop theme computes for it. */
data class ThemeColor(
    val hex: String,
    val rgb: Int,
) {
    val foreground: String
        get() {
            val red = ((rgb shr 16) and 0xFF).toDouble()
            val green = ((rgb shr 8) and 0xFF).toDouble()
            val blue = (rgb and 0xFF).toDouble()
            val luminance = sqrt(0.299 * red * red + 0.587 * green * green + 0.114 * blue * blue)
            return if (luminance >= 165) "#18181B" else "#FFFFFF"
        }

    companion object {
        fun parse(value: String): ThemeColor? {
            val hex = value.trimUnicodeWhitespace().uppercase()
            if (hex.length != 7 || !hex.startsWith("#")) return null
            if (!hex.drop(1).all { it in '0'..'9' || it in 'A'..'F' }) return null
            return ThemeColor(hex, hex.drop(1).toInt(16))
        }
    }
}
