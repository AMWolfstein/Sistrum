package com.amwolfstein.sistrum.parity.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.datastore.preferences.core.edit
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.settings.AppLanguage
import com.amwolfstein.sistrum.settings.AppLocale
import com.amwolfstein.sistrum.settings.ThemePreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = android.app.Application::class, manifest = Config.NONE)
class AppLanguageParityTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @After
    fun restoreLocale() {
        AppLocale.resetForTest(context)
    }

    @Test
    fun D_09_locale_wrap_reads_no_storage_in_attach_base_context() {
        val base = RuntimeEnvironment.getApplication()
        val noStorage =
            object : ContextWrapper(base) {
                override fun getSharedPreferences(
                    name: String,
                    mode: Int,
                ): SharedPreferences = error("storage must not be read on the main attach path")
            }
        AppLocale.resetForTest(context)
        AppLocale.remember(AppLanguage.German)
        AppLocale.wrap(noStorage)
        AppLocale.resetForTest(context)
    }

    @Test
    fun D_09_the_selected_language_wraps_resources_and_changes_visible_text() =
        runBlocking {
            val preferences = ThemePreferences(context)
            preferences.dataStore.edit { it.clear() }
            AppLocale.resetForTest(context)
            val english = AppLocale.wrap(context).getString(R.string.settings_appearance)
            preferences.setLanguage(AppLanguage.German)
            val german = AppLocale.wrap(context).getString(R.string.settings_appearance)
            assertEquals("Erscheinungsbild", german)
            assertNotEquals(english, german)
            assertEquals(
                "de",
                AppLocale
                    .wrap(context)
                    .resources.configuration.locales[0]
                    .language,
            )
        }

    @Test
    fun D_09_D_10_T019_new_settings_strings_are_translated_after_a_language_change() =
        runBlocking {
            val preferences = ThemePreferences(context)
            preferences.dataStore.edit { it.clear() }
            preferences.setLanguage(AppLanguage.German)
            val wrapped = AppLocale.wrap(context)
            assertEquals("Sprache", wrapped.getString(R.string.appearance_language_title))
            assertEquals("Akzentfarbe", wrapped.getString(R.string.appearance_accent_title))
            assertEquals("Allgemein", wrapped.getString(R.string.general_title))
            assertEquals("Verhalten", wrapped.getString(R.string.general_behavior_title))
            assertEquals("Maximale Warteschlangengröße", wrapped.getString(R.string.playback_max_queue_size))
            assertEquals("Automatisch nach Updates suchen", wrapped.getString(R.string.general_auto_updates))
            assertEquals("TagLib-Lizenz", wrapped.getString(R.string.about_taglib_license))
            assertEquals("App-Datengröße", wrapped.getString(R.string.about_data_usage))
            assertEquals("Speichereinstellungen", wrapped.getString(R.string.about_storage_settings))
        }

    @Test
    fun D_09_T019_a_cold_start_with_a_persisted_language_needs_one_recreate() =
        runBlocking {
            val preferences = ThemePreferences(context)
            preferences.dataStore.edit { it.clear() }
            preferences.setLanguage(AppLanguage.German)
            // A fresh process attaches before DataStore is read, so no cache exists.
            AppLocale.resetForTest(context)
            val persisted = preferences.language.first()
            assertEquals(AppLanguage.German, persisted)
            assertFalse(AppLocale.currentLocaleMatches(context, persisted))
            AppLocale.remember(persisted)
            assertTrue(AppLocale.currentLocaleMatches(context, persisted))
            assertEquals("Erscheinungsbild", AppLocale.wrap(context).getString(R.string.settings_appearance))
        }

    @Test
    fun D_09_every_picker_language_applies_its_android_locale() =
        runBlocking {
            val preferences = ThemePreferences(context)
            preferences.dataStore.edit { it.clear() }
            for (language in AppLanguage.entries) {
                preferences.setLanguage(language)
                val wrapped = AppLocale.wrap(context)
                assertEquals(
                    language.code,
                    wrapped.resources.configuration.locales[0]
                        .language,
                )
                assertEquals(language, preferences.language.first())
            }
        }
}
