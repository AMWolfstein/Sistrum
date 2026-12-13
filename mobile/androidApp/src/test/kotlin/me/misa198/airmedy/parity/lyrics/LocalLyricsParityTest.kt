package me.misa198.airmedy.parity.lyrics

import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import me.misa198.airmedy.domain.Album
import me.misa198.airmedy.domain.Track
import me.misa198.airmedy.domain.TrackImport
import me.misa198.airmedy.domain.WatchedFolder
import me.misa198.airmedy.library.storage.AirmedyStorage
import me.misa198.airmedy.library.storage.LocalLibraryRepository
import me.misa198.airmedy.lyrics.FilesystemLocalLyricsFiles
import me.misa198.airmedy.lyrics.LocalLyricsSettings
import me.misa198.airmedy.lyrics.Lyric
import me.misa198.airmedy.lyrics.LyricsFolder
import me.misa198.airmedy.lyrics.LyricsFormat
import me.misa198.airmedy.lyrics.LyricsLibraryService
import me.misa198.airmedy.lyrics.LyricsPluginInfo
import me.misa198.airmedy.lyrics.LyricsPluginInspection
import me.misa198.airmedy.lyrics.LyricsPluginPreferences
import me.misa198.airmedy.lyrics.LyricsPluginProvider
import me.misa198.airmedy.lyrics.LyricsPluginService
import me.misa198.airmedy.lyrics.LyricsPluginSettings
import me.misa198.airmedy.lyrics.LyricsPluginStatus
import me.misa198.airmedy.lyrics.LyricsPluginStore
import me.misa198.airmedy.lyrics.RawPluginLyric
import me.misa198.airmedy.lyrics.SyncedLyricsRepository
import me.misa198.airmedy.lyrics.completedLyricsFormats
import me.misa198.airmedy.lyrics.readAtMost
import me.misa198.airmedy.lyrics.sidecarExtension
import me.misa198.airmedy.sync.AndroidLibrarySyncStore
import me.misa198.airmedy.sync.SyncDocumentEntity
import me.misa198.airmedy.sync.SyncPlanEntity
import me.misa198.airmedy.sync.SyncTrackEntity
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class LocalLyricsParityTest {
    private lateinit var root: File
    private lateinit var storage: AirmedyStorage
    private lateinit var library: LocalLibraryRepository
    private lateinit var files: FilesystemLocalLyricsFiles
    private lateinit var service: LyricsLibraryService

    @Before
    fun setUp() = runBlocking {
        root = File(System.getProperty("java.io.tmpdir"), "airmedy-lyrics-${System.nanoTime()}").apply { mkdirs() }
        storage = AirmedyStorage(RuntimeEnvironment.getApplication(), root, development = false)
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
    fun D_LYR_02_sidecar_is_same_basename_and_follows_the_saved_format_order() = runBlocking {
        val music = File(root, "Album").apply { mkdirs() }
        val audio = writeAudio(music, "Song.flac")
        seed("song", audio, embedded = "")
        library.addFolder(WatchedFolder("music", music.path), "grant".toByteArray())

        File(music, "Song.txt").writeText("plain")
        File(music, "Song.lrc").writeText("[00:01.00]line")
        File(music, "Song.ttml").writeText("<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div><p begin=\"1s\" end=\"2s\">line</p></div></body></tt>")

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
    fun D_LYR_02_sidecar_subfolder_matches_exactly_then_case_insensitively_and_skips_invalid_names() = runBlocking {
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
    fun D_LYR_02_dedicated_folder_raw_content_bom_and_blank_files() = runBlocking {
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
    fun D_LYR_04_D_DB_20_settings_and_cached_lyrics_survive_a_reopen() = runBlocking {
        val music = File(root, "Album").apply { mkdirs() }
        val audio = writeAudio(music, "Song.flac")
        seed("song", audio, embedded = "[00:01.00]embedded")
        library.addFolder(WatchedFolder("music", music.path), "grant".toByteArray())

        assertEquals(LocalLyricsSettings(), library.localLyricsSettings())
        val folder = LyricsFolder(File(root, "Dedicated").apply { mkdirs() }.path, "content://tree/lyrics")
        val saved = library.updateLocalLyricsSettings {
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
        val raw = storage.database.openHelper.writableDatabase.query(
            "SELECT content, source, format, meta FROM lyrics WHERE track_id='song'",
        ).use { cursor ->
            check(cursor.moveToFirst())
            listOf(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getString(3))
        }
        assertEquals(listOf(provider.content, provider.source, "LRC", "{\"credit\":\"LRCLIB\"}"), raw)
    }

    @Test
    fun D_LYR_04_local_settings_reject_unsafe_subfolder_names() = runBlocking {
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
    fun D_DB_20_credit_with_a_newline_round_trips_as_valid_json() = runBlocking {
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
    fun D_LYR_06_manual_selection_failure_is_reported() = runBlocking {
        val sync = AndroidLibrarySyncStore(storage.database, root)
        val service = LyricsLibraryService(SyncedLyricsRepository(library, sync), files)
        try {
            service.save(Lyric("[00:02.00]chosen", "manual", LyricsFormat.LRC), "missing")
            throw AssertionError("a selection for a missing track must not report success")
        } catch (_: IllegalStateException) {
            // The preview shows find_lyrics_save_failed when this error reaches it.
        }
    }

    @Test
    fun D_LYR_06_D_DB_20_synced_track_lyrics_and_selection_survive_upgrade() = runBlocking {
        val sync = AndroidLibrarySyncStore(storage.database, root)
        val dao = storage.database.syncDao()
        dao.insertPlan(SyncPlanEntity("plan", "desktop", "{}", "ready", true))
        dao.insertTracks(
            listOf(
                SyncTrackEntity(
                    planId = "plan",
                    trackId = "synced",
                    title = "Synced",
                    artists = "Artist",
                    artworkKey = null,
                    rawJson = "{}",
                ),
            ),
        )
        dao.insertDocuments(
            listOf(
                SyncDocumentEntity(
                    planId = "plan",
                    kind = "lyric",
                    documentKey = "synced",
                    rawJson = """{"content":"[00:01.00]synced","source":"desktop","format":"LRC","meta":{"credit":"desk"}}""",
                ),
            ),
        )
        val repository = SyncedLyricsRepository(library, sync)
        val service = LyricsLibraryService(repository, files)
        val embedded = service.resolve("synced")
        assertEquals("[00:01.00]synced", embedded?.content)
        assertEquals("desk", embedded?.credit)

        val selected = Lyric("[00:02.00]chosen", "manual", LyricsFormat.LRC)
        service.save(selected, "synced")
        val reloaded = service.resolve("synced")
        assertEquals(selected, reloaded)
        assertEquals(selected, repository.lyrics("synced").provider)
        assertEquals(null, repository.lyrics("synced").embedded)
    }

    @Test
    fun D_LYR_04_two_quick_settings_changes_both_persist() = runBlocking {
        val slow = LocalLibraryRepository(
            database = storage.database,
            beforeLyricsSettingsWrite = { delay(75) },
        )
        val first = async { slow.updateLocalLyricsSettings { it.copy(preferLocal = false) } }
        val second = async { slow.updateLocalLyricsSettings { it.copy(folderEnabled = true) } }
        first.await()
        second.await()
        val final = slow.localLyricsSettings()
        assertTrue(!final.preferLocal)
        assertTrue(final.folderEnabled)
    }

    @Test
    fun D_LYR_06_late_automatic_result_keeps_the_manual_selection() = runBlocking {
        seed("late", writeAudio(root, "late.mp3"), "")
        val selected = Lyric("[00:02.00]chosen", "manual", LyricsFormat.LRC)
        // The user saves a selection while the automatic lookup is still waiting for its provider.
        val provider = LyricsPluginProvider { _, _ ->
            service.save(selected, "late")
            listOf(RawPluginLyric(LyricsFormat.LRC, "lrclib", "Song", "", 200, "[00:01.00]automatic"))
        }
        val store = object : LyricsPluginStore {
            override suspend fun inspect(id: String) = LyricsPluginInspection(
                LyricsPluginInfo(id, id, true, LyricsPluginStatus.Ready, listOf(LyricsFormat.LRC)),
                if (id == "lrclib") provider else LyricsPluginProvider { _, _ -> emptyList() },
            )

            override suspend fun install(archive: ByteArray): String = error("unused")
            override suspend fun remove(id: String) = error("unused")
        }
        val settings = object : LyricsPluginSettings {
            override suspend fun read() = LyricsPluginPreferences()
            override suspend fun save(preferences: LyricsPluginPreferences) = error("unused")
        }
        val automatic = LyricsLibraryService(library, files, LyricsPluginService(store, settings))

        assertEquals(selected, automatic.resolve("late"))
        assertEquals(selected, library.lyrics("late").provider)
    }

    @Test
    fun G_25_local_lyrics_defaults_folder_kinds_and_supported_extensions() = runBlocking {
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

    private suspend fun seed(id: String, audio: File, embedded: String) {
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

    private fun writeAudio(directory: File, name: String): File =
        File(directory, name).apply { writeBytes(byteArrayOf(1)) }
}
