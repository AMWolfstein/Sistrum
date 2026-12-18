package com.amwolfstein.sistrum.parity.plugins

import androidx.datastore.preferences.core.edit
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.lyrics.AndroidLyricsPluginSettings
import com.amwolfstein.sistrum.lyrics.LegacyLrclibKey
import com.amwolfstein.sistrum.lyrics.lyricsDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class LyricsPluginSettingsMigrationTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var repository: LocalLibraryRepository

    @Before
    fun setUp() {
        runBlocking {
            root = File(System.getProperty("java.io.tmpdir"), "sistrum-lyrics-migration-${System.nanoTime()}").apply { mkdirs() }
            storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false)
            storage.start()
            repository = LocalLibraryRepository(storage.database)
            RuntimeEnvironment.getApplication().lyricsDataStore.edit { it.clear() }
        }
    }

    @After
    fun tearDown() {
        storage.close()
        root.deleteRecursively()
    }

    @Test
    fun D_DB_19_V010_copies_enable_lrclib_once_then_reads_only_the_database(): Unit =
        runBlocking {
            val context = RuntimeEnvironment.getApplication()
            context.lyricsDataStore.edit { it[LegacyLrclibKey] = false }
            val settings = AndroidLyricsPluginSettings(context, repository)

            val imported = settings.read()
            assertFalse(imported.providers.first { it.id == "lrclib" }.enabled)
            assertTrue(repository.lyricsPluginSettingsState().migrated)
            // The one-time import clears the old keys.
            assertNull(context.lyricsDataStore.data.first()[LegacyLrclibKey])

            // A stale legacy value written later is ignored: reads use the database only.
            context.lyricsDataStore.edit { it[LegacyLrclibKey] = true }
            assertFalse(
                settings
                    .read()
                    .providers
                    .first { it.id == "lrclib" }
                    .enabled,
            )
            assertTrue(repository.lyricsPluginSettingsState().migrated)
        }
}
