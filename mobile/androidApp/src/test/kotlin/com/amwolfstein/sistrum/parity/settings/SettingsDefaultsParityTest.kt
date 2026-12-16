package com.amwolfstein.sistrum.parity.settings

import com.amwolfstein.sistrum.player.MaxPlaybackQueueSize
import com.amwolfstein.sistrum.settings.AccentColor
import com.amwolfstein.sistrum.settings.AppLanguage
import com.amwolfstein.sistrum.settings.AppearanceKeys
import com.amwolfstein.sistrum.settings.SettingsDefaults
import com.amwolfstein.sistrum.settings.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-09/D-10 and the T019 default catalog, pinned to desktop e03ae81. */
class SettingsDefaultsParityTest {
    @Test
    fun D_09_D_10_T019_defaults_match_the_desktop_contract() {
        assertEquals(ThemeMode.System, SettingsDefaults.Theme)
        assertEquals(AppLanguage.English, SettingsDefaults.Language)
        assertEquals("#E11D48", SettingsDefaults.AccentHex)
        assertFalse(SettingsDefaults.ReduceTransparency)
        assertEquals(MaxPlaybackQueueSize, SettingsDefaults.QueueSize)
        assertEquals(listOf(100, 500, 1_000, 2_000, 3_000), SettingsDefaults.QueueSizes)
    }

    @Test
    fun D_09_the_language_picker_has_the_twelve_desktop_languages() {
        assertEquals(
            listOf("en", "zh", "vi", "ja", "ko", "de", "fr", "es", "pt", "it", "ru", "th"),
            AppLanguage.entries.map { it.code },
        )
        assertEquals(
            listOf("English", "中文", "Tiếng Việt", "日本語", "한국어", "Deutsch", "Français", "Español", "Português", "Italiano", "Русский", "ไทย"),
            AppLanguage.entries.map { it.title },
        )
        assertEquals(AppLanguage.English, AppLanguage.fromStorage(null))
        assertEquals(AppLanguage.English, AppLanguage.fromStorage("unknown"))
        AppLanguage.entries.forEach { assertEquals(it, AppLanguage.fromStorage(it.code)) }
    }

    @Test
    fun D_10_accent_presets_validate_hex_and_pick_a_contrasting_foreground() {
        val presets = AccentColor.Presets.map { it.hex }
        assertEquals(listOf("#E11D48", "#2563EB", "#7E22CE", "#DB2777", "#EA580C", "#CA8A04", "#15803D"), presets)
        assertEquals("#2563EB", AccentColor.parse("  #2563eb ")?.hex)
        assertNull(AccentColor.parse("2563EB"))
        assertNull(AccentColor.parse("#2563EG"))
        assertNull(AccentColor.parse("#12345"))
        assertNotNull(AccentColor.parse(SettingsDefaults.AccentHex)!!.onColor)
        assertEquals("#E11D48", AccentColor.normalize("bad"))
    }

    @Test
    fun D_10_persistence_keys_are_stable_and_desktop_named() {
        assertEquals("appearance.theme", AppearanceKeys.Theme)
        assertEquals("appearance.primaryColor", AppearanceKeys.Accent)
        assertEquals("appearance.language", AppearanceKeys.Language)
        assertEquals("theme_mode", AppearanceKeys.LegacyTheme)
        assertEquals("reduce_transparency", AppearanceKeys.ReduceTransparency)
        assertEquals(ThemeMode.Oled, ThemeMode.fromStorage("black"))
        assertEquals(ThemeMode.System, ThemeMode.fromStorage("missing"))
        assertTrue(ThemeMode.entries.all { ThemeMode.fromStorage(it.storageValue) == it })
    }
}
