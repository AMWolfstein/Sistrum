package com.amwolfstein.sistrum.lyrics

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsPreferencesTest {
    @Test
    fun glowDefaultsOnAndPersists() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val key = booleanPreferencesKey("lyrics_glow")
            val original = context.lyricsDataStore.data.first()[key]
            try {
                context.lyricsDataStore.edit { it.remove(key) }
                assertTrue(LyricsPreferences(context).settings.first().glowEnabled)
                LyricsPreferences(context).setGlowEnabled(false)
                assertFalse(LyricsPreferences(context).settings.first().glowEnabled)
                LyricsPreferences(context).setGlowEnabled(true)
                assertTrue(LyricsPreferences(context).settings.first().glowEnabled)
            } finally {
                context.lyricsDataStore.edit { preferences ->
                    if (original == null) preferences.remove(key) else preferences[key] = original
                }
            }
        }

    @Test
    fun pluginSettingsPersistFormatOrderAndProviderEnablement() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val key = stringPreferencesKey("lyrics_plugin_preferences")
            val original = context.lyricsDataStore.data.first()[key]
            // The legacy value is imported into the database once; make this database import it again
            // and put the stored row back afterwards.
            val database = (context.applicationContext as com.amwolfstein.sistrum.SistrumApplication).storage.database
            val stored =
                database.openHelper.writableDatabase
                    .query("SELECT lyrics_providers, lyrics_format_order, lyrics_plugins_migrated FROM app_settings WHERE id = 1")
                    .use {
                        check(it.moveToFirst())
                        arrayOf<Any>(it.getString(0), it.getString(1), it.getInt(2))
                    }
            try {
                database.openHelper.writableDatabase.execSQL("UPDATE app_settings SET lyrics_plugins_migrated = 0 WHERE id = 1")
                context.lyricsDataStore.edit { it[key] = """{"formats":["LRC","PLAIN_TEXT","TTML"],"disabledFormats":["LRC"]}""" }
                val service = createLyricsPluginService(context)
                val legacy = service.preferences()
                val formats = listOf(LyricsFormat.LRC, LyricsFormat.PLAIN_TEXT, LyricsFormat.TTML)
                assertEquals((formats + LyricsFormat.entries).distinct(), legacy.formats)
                val saved =
                    service.updatePreferences {
                        it.copy(
                            providers = it.providers.reversed().map { provider -> provider.copy(enabled = false) },
                            formats = it.formats.reversed(),
                        )
                    }
                assertEquals(saved, createLyricsPluginService(context).preferences())
            } finally {
                database.openHelper.writableDatabase.execSQL(
                    "UPDATE app_settings SET lyrics_providers = ?, lyrics_format_order = ?, lyrics_plugins_migrated = ? WHERE id = 1",
                    stored,
                )
                context.lyricsDataStore.edit { preferences ->
                    if (original == null) preferences.remove(key) else preferences[key] = original
                }
            }
        }
}
