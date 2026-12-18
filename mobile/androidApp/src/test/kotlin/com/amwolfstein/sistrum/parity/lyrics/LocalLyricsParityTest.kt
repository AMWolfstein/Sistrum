package com.amwolfstein.sistrum.parity.lyrics

import android.database.sqlite.SQLiteDatabase
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.domain.TrackImport
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.library.storage.StoragePaths
import com.amwolfstein.sistrum.library.storage.StorageStatus
import com.amwolfstein.sistrum.lyrics.FilesystemLocalLyricsFiles
import com.amwolfstein.sistrum.lyrics.LocalLyricsSettings
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.lyrics.LyricsFolder
import com.amwolfstein.sistrum.lyrics.LyricsFormat
import com.amwolfstein.sistrum.lyrics.LyricsLibraryService
import com.amwolfstein.sistrum.lyrics.LyricsPluginInfo
import com.amwolfstein.sistrum.lyrics.LyricsPluginInspection
import com.amwolfstein.sistrum.lyrics.LyricsPluginPreferences
import com.amwolfstein.sistrum.lyrics.LyricsPluginProvider
import com.amwolfstein.sistrum.lyrics.LyricsPluginService
import com.amwolfstein.sistrum.lyrics.LyricsPluginSettings
import com.amwolfstein.sistrum.lyrics.LyricsPluginStatus
import com.amwolfstein.sistrum.lyrics.LyricsPluginStore
import com.amwolfstein.sistrum.lyrics.RawPluginLyric
import com.amwolfstein.sistrum.lyrics.completedLyricsFormats
import com.amwolfstein.sistrum.lyrics.readAtMost
import com.amwolfstein.sistrum.lyrics.sidecarExtension
import com.amwolfstein.sistrum.parity.storage.Version13Database
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class LocalLyricsParityTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var library: LocalLibraryRepository
    private lateinit var files: FilesystemLocalLyricsFiles
    private lateinit var service: LyricsLibraryService

    @Before
    fun setUp() =
        runBlocking {
            root = File(System.getProperty("java.io.tmpdir"), "sistrum-lyrics-${System.nanoTime()}").apply { mkdirs() }
            storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false)
            storage.start()
            library = LocalLibraryRepository(storage.database)
            files = FilesystemLocalLyricsFiles()
            service = LyricsLibraryService(library, files)
        }

    @After
    fun tearDown() {
        storage.close()
        root.deleteRecursively()
    }

    @Test
    fun D_LYR_02_sidecar_is_same_basename_and_follows_the_saved_format_order() =
        runBlocking {
            val music = File(root, "Album").apply { mkdirs() }
            val audio = writeAudio(music, "Song.flac")
            seed("song", audio, embedded = "")
            library.addFolder(WatchedFolder("music", music.path), "grant".toByteArray())

            File(music, "Song.txt").writeText("plain")
            File(music, "Song.lrc").writeText("[00:01.00]line")
            File(music, "Song.ttml")
                .writeText("<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div><p begin=\"1s\" end=\"2s\">line</p></div></body></tt>")

            var lyric = service.resolve("song")
            assertNotNull(lyric)
            assertEquals("local-ttml", lyric!!.source)
            assertEquals(LyricsFormat.TTML, lyric.format)

            File(music, "Song.ttml").delete()
            lyric = service.resolve("song")
            assertEquals("local-lrc", lyric!!.source)
            assertEquals(LyricsFormat.LRC, lyric.format)

            File(music, "Song.lrc").delete()
            lyric = service.resolve("song")
            assertEquals("local-txt", lyric!!.source)
            assertEquals(LyricsFormat.PLAIN_TEXT, lyric.format)
            assertEquals("plain", lyric.content)

            // A different basename is not a sidecar.
            File(music, "Song.txt").renameTo(File(music, "Other.txt"))
            File(music, "Other.txt").writeText("other")
            assertNull(service.resolve("song"))
        }

    @Test
    fun D_LYR_02_sidecar_subfolder_matches_exactly_then_case_insensitively_and_skips_invalid_names() =
        runBlocking {
            val music = File(root, "Album").apply { mkdirs() }
            val audio = writeAudio(music, "Song.flac")
            seed("song", audio, embedded = "")
            library.addFolder(WatchedFolder("music", music.path), "grant".toByteArray())
            val lower = File(music, "lyrics").apply { mkdirs() }
            File(lower, "Song.txt").writeText("subfolder")

            service.updateSettings { it.copy(subfolderEnabled = true, subfolderName = "Lyrics") }
            assertEquals("subfolder", service.resolve("song")?.content)

            // An invalid saved name never traverses outside the track directory.
            service.updateSettings { it.copy(subfolderName = "lyrics") }
            assertEquals("subfolder", service.resolve("song")?.content)

            val dedicated = File(root, "Dedicated").apply { mkdirs() }
            File(dedicated, "Song.lrc").writeText("[00:02.00]dedicated")
            // A legacy or externally edited row can carry an unsafe name; the reader must skip it.
            storage.database.openHelper.writableDatabase.execSQL(
                "UPDATE app_settings SET lyrics_subfolder_name='../Dedicated', lyrics_folder_enabled=1, " +
                    "lyrics_folder_path=?, lyrics_folder_uri=? WHERE id=1",
                arrayOf(dedicated.path, dedicated.toURI().toString()),
            )
            assertEquals("[00:02.00]dedicated", service.resolve("song")?.content)
        }

    @Test
    fun D_LYR_02_dedicated_folder_raw_content_bom_and_blank_files() =
        runBlocking {
            val music = File(root, "Album").apply { mkdirs() }
            val audio = writeAudio(music, "Song.flac")
            seed("song", audio, embedded = "")
            library.addFolder(WatchedFolder("music", music.path), "grant".toByteArray())
            val dedicated = File(root, "Dedicated").apply { mkdirs() }
            val raw = "\uFEFF[00:03.50]<00:03.50>line\r\n\n"
            File(dedicated, "Song.lrc").writeText(raw)

            service.updateSettings {
                it.copy(folderEnabled = true, folder = LyricsFolder(dedicated.path, dedicated.toURI().toString()))
            }
            val lyric = service.resolve("song")
            assertNotNull(lyric)
            assertEquals(raw.removePrefix("\uFEFF"), lyric!!.content)
            assertEquals("local-lrc", lyric.source)

            File(dedicated, "Song.lrc").writeText("   \n")
            assertNull(service.resolve("song"))
        }

    @Test
    fun D_LYR_04_D_DB_20_settings_and_cached_lyrics_survive_a_reopen() =
        runBlocking {
            val music = File(root, "Album").apply { mkdirs() }
            val audio = writeAudio(music, "Song.flac")
            seed("song", audio, embedded = "[00:01.00]embedded")
            library.addFolder(WatchedFolder("music", music.path), "grant".toByteArray())

            assertEquals(LocalLyricsSettings(), library.localLyricsSettings())
            val folder = LyricsFolder(File(root, "Dedicated").apply { mkdirs() }.path, "content://tree/lyrics")
            val saved =
                library.updateLocalLyricsSettings {
                    it.copy(
                        preferLocal = false,
                        subfolderEnabled = true,
                        subfolderName = "Lyrics",
                        folderEnabled = true,
                        folder = folder,
                    )
                }
            assertEquals(folder, saved.folder)

            val provider = Lyric("[00:02.00]provider", "lrclib-synced", LyricsFormat.LRC, "LRCLIB")
            library.saveLyrics(provider, "song")
            val stored = library.lyrics("song")
            assertEquals("[00:01.00]embedded", stored.embedded?.content)
            assertEquals(provider, stored.provider)
            val raw =
                storage.database.openHelper.writableDatabase
                    .query(
                        "SELECT content, source, format, meta FROM lyrics WHERE track_id='song'",
                    ).use { cursor ->
                        check(cursor.moveToFirst())
                        listOf(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getString(3))
                    }
            assertEquals(listOf(provider.content, provider.source, "LRC", "{\"credit\":\"LRCLIB\"}"), raw)
        }

    @Test
    fun D_LYR_04_local_settings_reject_unsafe_subfolder_names() =
        runBlocking {
            val before = library.localLyricsSettings()
            for (name in listOf("", ".", "..", "a/b", "a\\b", "a\u0000b")) {
                assertTrue(name, !LocalLyricsSettings.validSubfolder(name))
                try {
                    library.updateLocalLyricsSettings { it.copy(subfolderName = name) }
                    throw AssertionError("accepted unsafe subfolder: $name")
                } catch (_: IllegalArgumentException) {
                    // Expected.
                }
            }
            assertEquals(before, library.localLyricsSettings())
            assertEquals(LocalLyricsSettings(), library.localLyricsSettings())
            assertEquals("lyrics", library.localLyricsSettings().subfolderName)
        }

    @Test
    fun D_DB_20_credit_with_a_newline_round_trips_as_valid_json() =
        runBlocking {
            val music = File(root, "Album").apply { mkdirs() }
            val audio = writeAudio(music, "Song.flac")
            seed("song", audio, embedded = "")
            val lyric = Lyric("[00:01.00]line", "test", LyricsFormat.LRC, "a\nb")
            library.saveLyrics(lyric, "song")
            assertEquals("a\nb", library.lyrics("song").provider?.credit)
        }

    @Test
    fun D_LYR_02_D_LYR_04_stream_reads_are_capped_without_api_33_calls() {
        val bytes = ByteArray(16) { it.toByte() }
        assertEquals(16, ByteArrayInputStream(bytes).readAtMost(64).size)
        assertEquals(6, ByteArrayInputStream(bytes).readAtMost(5).size)
        assertEquals(0, ByteArrayInputStream(ByteArray(0)).readAtMost(5).size)
    }

    @Test
    fun D_LYR_06_manual_selection_failure_is_reported() =
        runBlocking {
            try {
                service.save(Lyric("[00:02.00]chosen", "manual", LyricsFormat.LRC), "missing")
                throw AssertionError("a selection for a missing track must not report success")
            } catch (_: IllegalStateException) {
                // The preview shows find_lyrics_save_failed when this error reaches it.
            }
        }

    @Test
    fun D_LYR_06_D_DB_20_synced_track_lyrics_and_selection_survive_upgrade() =
        runBlocking {
            val folder = File(root, "upgrade").apply { mkdirs() }
            val file = StoragePaths.databaseFile(folder, development = false)
            Version13Database.create(file)
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                // Isolate the desktop lyric document from the mobile provider cache fixture.
                database.execSQL("DELETE FROM provider_lyrics WHERE trackId = 'track-1'")
                database.execSQL(
                    "UPDATE sync_documents SET rawJson = ? WHERE kind = 'lyric' AND documentKey = 'track-1'",
                    arrayOf("""{"content":"[00:01.00]synced","source":"desktop","format":"LRC","meta":{"credit":"desk"}}"""),
                )
            }
            val upgraded = SistrumStorage(RuntimeEnvironment.getApplication(), folder, development = false)
            try {
                upgraded.start()
                assertEquals(StorageStatus.Ready, upgraded.status.value)
                val repository = LocalLibraryRepository(upgraded.database)
                val upgradedService = LyricsLibraryService(repository, files)
                val migrated = upgradedService.resolve("track-1")
                assertEquals("[00:01.00]synced", migrated?.content)
                assertEquals("desk", migrated?.credit)

                val selected = Lyric("[00:02.00]chosen", "manual", LyricsFormat.LRC)
                upgradedService.save(selected, "track-1")
                val reloaded = upgradedService.resolve("track-1")
                assertEquals(selected, reloaded)
                assertEquals(selected, repository.lyrics("track-1").provider)
                assertEquals(null, repository.lyrics("track-1").embedded)
            } finally {
                upgraded.close()
            }
        }

    @Test
    fun D_LYR_04_two_quick_settings_changes_both_persist() =
        runBlocking {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val slow =
                LocalLibraryRepository(
                    database = storage.database,
                    beforeLyricsSettingsWrite = {
                        // Hold the first transaction open while the second edit is launched.
                        if (entered.complete(Unit)) withTimeout(5_000) { release.await() }
                    },
                )
            val first = async { slow.updateLocalLyricsSettings { it.copy(preferLocal = false) } }
            withTimeout(5_000) { entered.await() }
            val second =
                async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    slow.updateLocalLyricsSettings { it.copy(folderEnabled = true) }
                }
            release.complete(Unit)
            first.await()
            second.await()
            val final = slow.localLyricsSettings()
            assertTrue(!final.preferLocal)
            assertTrue(final.folderEnabled)
        }

    @Test
    fun D_LYR_06_late_automatic_result_keeps_the_manual_selection() =
        runBlocking {
            seed("late", writeAudio(root, "late.mp3"), "")
            val selected = Lyric("[00:02.00]chosen", "manual", LyricsFormat.LRC)
            // The user saves a selection while the automatic lookup is still waiting for its provider.
            val provider =
                LyricsPluginProvider { _, _ ->
                    service.save(selected, "late")
                    listOf(RawPluginLyric(LyricsFormat.LRC, "lrclib", "Song", "", 200, "[00:01.00]automatic"))
                }
            val store =
                object : LyricsPluginStore {
                    override suspend fun inspect(id: String) =
                        LyricsPluginInspection(
                            LyricsPluginInfo(id, id, true, LyricsPluginStatus.Ready, listOf(LyricsFormat.LRC)),
                            if (id == "lrclib") provider else LyricsPluginProvider { _, _ -> emptyList() },
                        )

                    override suspend fun install(archive: ByteArray): String = error("unused")

                    override suspend fun remove(id: String) = error("unused")
                }
            val settings =
                object : LyricsPluginSettings {
                    override suspend fun read() = LyricsPluginPreferences()

                    override suspend fun save(preferences: LyricsPluginPreferences) = error("unused")
                }
            val automatic = LyricsLibraryService(library, files, LyricsPluginService(store, settings))

            assertEquals(selected, automatic.resolve("late"))
            assertEquals(selected, library.lyrics("late").provider)
        }

    @Test
    fun G_25_local_lyrics_defaults_folder_kinds_and_supported_extensions() =
        runBlocking {
            val settings = library.localLyricsSettings()
            assertTrue(settings.preferLocal)
            assertTrue(!settings.subfolderEnabled)
            assertEquals("lyrics", settings.subfolderName)
            assertTrue(!settings.folderEnabled)
            assertNull(settings.folder)
            assertEquals(
                listOf("ttml", "lqe", "lys", "yrc", "qrc", "spl", "lrc", "lyl", "txt"),
                LyricsFormat.entries.map { it.sidecarExtension },
            )
            assertEquals(LyricsFormat.entries, completedLyricsFormats(emptyList()))
            assertTrue(LocalLyricsSettings.validSubfolder("Lyrics"))
        }

    private suspend fun seed(
        id: String,
        audio: File,
        embedded: String,
    ) {
        library.persist(
            TrackImport(
                track = Track(id = id, path = audio.path, title = "Song", sortTitle = "Song", duration = 200),
                album = Album(id = "album-$id", title = "Album", sortTitle = "Album", normalizationKey = "album-$id"),
                artists = emptyList(),
                albumArtists = emptyList(),
                genres = emptyList(),
                composers = emptyList(),
                lyrics = embedded,
            ),
        )
    }

    private fun writeAudio(
        directory: File,
        name: String,
    ): File = File(directory, name).apply { writeBytes(byteArrayOf(1)) }
}
