package com.amwolfstein.sistrum.parity.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import com.amwolfstein.sistrum.settings.AppLanguage
import com.amwolfstein.sistrum.settings.AppearanceKeys
import com.amwolfstein.sistrum.settings.SettingsDefaults
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.settings.ThemePreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class SettingsPersistenceParityTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @After
    fun restoreLocale() {
        com.amwolfstein.sistrum.settings.AppLocale
            .resetForTest(context)
    }

    @Test
    fun D_09_D_10_T019_missing_preferences_use_the_desktop_defaults() =
        runBlocking {
            val preferences = ThemePreferences(context)
            preferences.dataStore.edit { it.clear() }
            com.amwolfstein.sistrum.settings.AppLocale
                .resetForTest(context)
            assertEquals(SettingsDefaults.Theme, preferences.themeMode.first())
            assertEquals(SettingsDefaults.AccentHex, preferences.accentColor.first())
            assertEquals(SettingsDefaults.ReduceTransparency, preferences.reduceTransparency.first())
            assertEquals(SettingsDefaults.Language, preferences.language.first())
        }

    @Test
    fun D_09_D_10_T019_settings_persist_under_the_desktop_keys() =
        runBlocking {
            val preferences = ThemePreferences(context)
            preferences.setThemeMode(ThemeMode.Dark)
            preferences.setAccentColor("#2563EB")
            preferences.setReduceTransparency(true)
            preferences.setLanguage(AppLanguage.German)

            assertEquals(ThemeMode.Dark, preferences.themeMode.first())
            assertEquals("#2563EB", preferences.accentColor.first())
            assertTrue(preferences.reduceTransparency.first())
            assertEquals(AppLanguage.German, preferences.language.first())

            val stored =
                preferences.dataStore.data
                    .first()
                    .asMap()
            assertEquals(
                "dark",
                stored[
                    androidx.datastore.preferences.core
                        .stringPreferencesKey(AppearanceKeys.Theme),
                ],
            )
            assertEquals(
                "#2563EB",
                stored[
                    androidx.datastore.preferences.core
                        .stringPreferencesKey(AppearanceKeys.Accent),
                ],
            )
            assertEquals(
                true,
                stored[
                    androidx.datastore.preferences.core
                        .booleanPreferencesKey(AppearanceKeys.ReduceTransparency),
                ],
            )
            assertFalse(
                stored.containsKey(
                    androidx.datastore.preferences.core
                        .stringPreferencesKey(AppearanceKeys.LegacyTheme),
                ),
            )

            assertEquals(
                "de",
                stored[
                    androidx.datastore.preferences.core
                        .stringPreferencesKey(AppearanceKeys.Language),
                ],
            )
            assertEquals(Locale.GERMAN, Locale.getDefault())
        }

    @Test
    fun D_10_T019_legacy_theme_is_read_once_and_an_invalid_accent_is_rejected() =
        runBlocking {
            val preferences = ThemePreferences(context)
            preferences.dataStore.edit { it.clear() }
            preferences.dataStore.edit {
                it[
                    androidx.datastore.preferences.core
                        .stringPreferencesKey(AppearanceKeys.LegacyTheme),
                ] = "light"
            }
            assertEquals(ThemeMode.Light, preferences.themeMode.first())

            val before = preferences.accentColor.first()
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { preferences.setAccentColor("not-a-color") }
            }
            assertEquals(before, preferences.accentColor.first())
            assertNull(
                preferences.dataStore.data
                    .first()
                    .asMap()[
                    androidx.datastore.preferences.core
                        .stringPreferencesKey(AppearanceKeys.Accent),
                ],
            )
        }
}
