package com.amwolfstein.sistrum.parity.settings

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.settings.AppLanguage
import com.amwolfstein.sistrum.settings.AppLocale
import com.amwolfstein.sistrum.settings.AppearanceKeys
import com.amwolfstein.sistrum.settings.ThemePreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class AppLocalePlatformParityTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @After
    fun reset() {
        AppLocale.resetForTest(context)
    }

    private fun setPlatformLocales(vararg tags: String) {
        context.getSystemService(LocaleManager::class.java)!!.applicationLocales =
            LocaleList.forLanguageTags(tags.joinToString(","))
    }

    @Test
    fun D_09_T019_the_default_platform_locale_matches_english_without_recreating() {
        setPlatformLocales()
        assertTrue(AppLocale.currentLocaleMatches(context, AppLanguage.English))
        assertEquals(AppLanguage.English, runBlocking { ThemePreferences(context).language.first() })
    }

    @Test
    fun D_09_T019_platform_locale_is_the_source_and_external_changes_are_seen() =
        runBlocking {
            setPlatformLocales("de")
            val preferences = ThemePreferences(context)
            assertEquals(AppLanguage.German, withTimeout(2_000) { preferences.language.first() })

            // Android settings replaced the app locale; the same store must follow it.
            setPlatformLocales("fr")
            assertEquals(
                AppLanguage.French,
                withTimeout(2_000) { preferences.language.first { it == AppLanguage.French } },
            )
        }

    @Test
    fun D_09_T019_an_in_app_language_write_becomes_the_platform_locale() =
        runBlocking {
            setPlatformLocales()
            val preferences = ThemePreferences(context)
            preferences.setLanguage(AppLanguage.German)
            assertEquals(AppLanguage.German, AppLocale.platformLanguage(context))
            assertEquals(AppLanguage.German, preferences.language.first())
            // Relaunch keeps the platform choice, not the legacy DataStore value.
            assertEquals(AppLanguage.German, ThemePreferences(context).language.first())
        }

    private fun freshPreferences() =
        ThemePreferences(context).also { preferences ->
            runBlocking { preferences.dataStore.edit { it.clear() } }
            setPlatformLocales()
        }

    private fun screenTitle(): String {
        // What the platform gives a screen: the app locale, else the system's.
        val locales = context.getSystemService(LocaleManager::class.java)!!.applicationLocales
        val configuration = android.content.res.Configuration(context.resources.configuration)
        if (!locales.isEmpty) configuration.setLocales(locales)
        return AppLocale
            .wrap(context.createConfigurationContext(configuration))
            .getString(R.string.settings_appearance)
    }

    @Test
    fun D_09_T019_first_launch_on_a_german_phone_sets_the_english_default() =
        runBlocking {
            RuntimeEnvironment.setQualifiers("+de")
            val preferences = freshPreferences()
            preferences.initializePlatformLocale()
            assertEquals(AppLanguage.English, AppLocale.platformLanguage(context))
            assertEquals("Appearance", screenTitle())
        }

    @Test
    fun D_09_T019_the_android_12_choice_moves_to_the_platform_after_an_upgrade() =
        runBlocking {
            val preferences = freshPreferences()
            preferences.dataStore.edit { it[stringPreferencesKey(AppearanceKeys.Language)] = "fr" }
            preferences.initializePlatformLocale()
            assertEquals(AppLanguage.French, AppLocale.platformLanguage(context))
            assertEquals("Apparence", screenTitle())
        }

    @Test
    fun D_09_T019_a_later_system_default_choice_follows_the_phone_language() =
        runBlocking {
            RuntimeEnvironment.setQualifiers("+de")
            val preferences = freshPreferences()
            preferences.initializePlatformLocale()
            preferences.setLanguage(AppLanguage.French)
            setPlatformLocales() // "System default" in Android settings.
            preferences.initializePlatformLocale() // Next launch.
            assertEquals(null, AppLocale.platformLanguage(context))
            assertEquals("Erscheinungsbild", screenTitle())
            assertEquals(AppLanguage.German, preferences.language.first())
            assertTrue(AppLocale.currentLocaleMatches(context, AppLanguage.German))
        }

    @Test
    fun D_09_T019_an_app_locale_chosen_in_android_settings_is_kept_at_first_launch() =
        runBlocking {
            val preferences = freshPreferences()
            setPlatformLocales("fr")
            preferences.initializePlatformLocale()
            assertEquals(AppLanguage.French, AppLocale.platformLanguage(context))
        }

    @Test
    @Config(sdk = [31])
    fun D_09_T019_on_android_12_a_german_phone_shows_the_english_default_before_load() {
        RuntimeEnvironment.setQualifiers("+de")
        assertEquals("Appearance", AppLocale.wrap(context).getString(R.string.settings_appearance))
    }
}
