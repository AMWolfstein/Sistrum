package com.amwolfstein.sistrum.settings

import androidx.compose.ui.graphics.Color
import com.amwolfstein.sistrum.player.MaxPlaybackQueueSize
import com.amwolfstein.sistrum.player.PlaybackQueueSizeChoices

/** The pinned desktop defaults for every preference owned by T019. */
internal object SettingsDefaults {
    val Theme = ThemeMode.System
    val Language = AppLanguage.English
    const val AccentHex = "#E11D48"
    const val ReduceTransparency = false
    const val QueueSize = MaxPlaybackQueueSize
    val QueueSizes = PlaybackQueueSizeChoices.sorted()
}

/**
 * Desktop `ThemeColor` (pinned e03ae81): `#RRGGBB`, uppercase storage, and a
 * readable foreground chosen from the accent's perceived luminance.
 */
internal data class AccentColor(
    val hex: String,
    val rgb: Int,
) {
    val color: Color
        get() =
            Color(
                red = ((rgb shr 16) and 0xFF) / 255f,
                green = ((rgb shr 8) and 0xFF) / 255f,
                blue = (rgb and 0xFF) / 255f,
                alpha = 1f,
            )

    val onColor: Color
        get() {
            val red = ((rgb shr 16) and 0xFF).toDouble()
            val green = ((rgb shr 8) and 0xFF).toDouble()
            val blue = (rgb and 0xFF).toDouble()
            val luminance = kotlin.math.sqrt(0.299 * red * red + 0.587 * green * green + 0.114 * blue * blue)
            return if (luminance >= 165) Color(0xFF18181B) else Color.White
        }

    companion object {
        val Presets =
            listOf(
                "#E11D48",
                "#2563EB",
                "#7E22CE",
                "#DB2777",
                "#EA580C",
                "#CA8A04",
                "#15803D",
            ).mapNotNull(::parse)

        fun parse(value: String?): AccentColor? {
            val hex = value?.trim()?.uppercase().orEmpty()
            if (hex.length != 7 || !hex.startsWith("#") || hex.drop(1).any { it !in "0123456789ABCDEF" }) {
                return null
            }
            return AccentColor(hex, hex.drop(1).toInt(16))
        }

        fun normalize(value: String?): String = parse(value)?.hex ?: SettingsDefaults.AccentHex
    }
}

internal object AppearanceKeys {
    /** Desktop UserDefaults keys for the values shared with the desktop contract. */
    const val Theme = "appearance.theme"
    const val Accent = "appearance.primaryColor"
    const val Language = "appearance.language"

    /** Existing Android key, read only so a previous install keeps its theme. */
    const val LegacyTheme = "theme_mode"
    const val ReduceTransparency = "reduce_transparency"
}
