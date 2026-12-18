package com.amwolfstein.sistrum.parity.plugins

import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.domain.TrackImport
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.lyrics.FilesystemLocalLyricsFiles
import com.amwolfstein.sistrum.lyrics.LocalLyricsSettings
import com.amwolfstein.sistrum.lyrics.LyricsFormat
import com.amwolfstein.sistrum.lyrics.LyricsLibraryService
import com.amwolfstein.sistrum.lyrics.LyricsPluginInfo
import com.amwolfstein.sistrum.lyrics.LyricsPluginInspection
import com.amwolfstein.sistrum.lyrics.LyricsPluginPreferences
import com.amwolfstein.sistrum.lyrics.LyricsPluginProvider
import com.amwolfstein.sistrum.lyrics.LyricsPluginQuery
import com.amwolfstein.sistrum.lyrics.LyricsPluginService
import com.amwolfstein.sistrum.lyrics.LyricsPluginSettings
import com.amwolfstein.sistrum.lyrics.LyricsPluginStatus
import com.amwolfstein.sistrum.lyrics.LyricsPluginStore
import com.amwolfstein.sistrum.lyrics.LyricsProviderPreference
import com.amwolfstein.sistrum.lyrics.RawPluginLyric
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class LocalLyricsResolutionParityTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var repository: LocalLibraryRepository
    private lateinit var service: LyricsLibraryService
    private var duringLookup: suspend () -> Unit = {}

    @Before
    fun setUp() =
        runBlocking {
            root = File(System.getProperty("java.io.tmpdir"), "sistrum-resolution-${System.nanoTime()}").apply { mkdirs() }
            storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false)
            storage.start()
            repository = LocalLibraryRepository(storage.database)
            val provider =
                LyricsPluginProvider { _, _ ->
                    runBlocking { duringLookup() }
                    listOf(RawPluginLyric(LyricsFormat.LRC, "custom", "Song", "Artist", 3, "[00:01]provider"))
                }
            val store =
                object : LyricsPluginStore {
                    override suspend fun inspect(id: String) =
                        LyricsPluginInspection(
                            LyricsPluginInfo(id, id, false, LyricsPluginStatus.Ready, listOf(LyricsFormat.LRC)),
                            provider,
                        )

                    override suspend fun install(archive: ByteArray): String = error("unsupported")

                    override suspend fun remove(id: String) = Unit
                }
            val settings =
                object : LyricsPluginSettings {
                    var value =
                        LyricsPluginPreferences(
                            providers = listOf(LyricsProviderPreference("custom", true)),
                            formats = LyricsFormat.entries,
                        )

                    override suspend fun read() = value

                    override suspend fun save(preferences: LyricsPluginPreferences) {
                        value = preferences
                    }
                }
            service =
                LyricsLibraryService(
                    repository,
                    FilesystemLocalLyricsFiles(),
                    LyricsPluginService(store, settings),
                    report = { _, _ -> },
                )
        }

    @After
    fun tearDown() {
        storage.close()
        root.deleteRecursively()
    }

    @Test
    fun D_LYR_01_D_LYR_03_local_embedded_provider_order_and_prefer_local() =
        runBlocking {
            val music = File(root, "Music").apply { mkdirs() }
            val audio = File(music, "Song.flac").apply { writeBytes(byteArrayOf(1)) }
            repository.persist(
                TrackImport(
                    track = Track(id = "song", path = audio.path, title = "Song", sortTitle = "Song", duration = 3),
                    album = Album(id = "album", title = "Album", sortTitle = "Album", normalizationKey = "album"),
                    artists = emptyList(),
                    albumArtists = emptyList(),
                    genres = emptyList(),
                    composers = emptyList(),
                    lyrics = "[00:02]embedded",
                ),
            )
            repository.addFolder(WatchedFolder("music", music.path), byteArrayOf(1, 2))
            File(music, "Song.lrc").writeText("[00:03]sidecar")

            assertEquals("[00:03]sidecar", service.resolve("song")?.content)
            File(music, "Song.lrc").delete()
            assertEquals("[00:02]embedded", service.resolve("song")?.content)
            repository.invalidateProviderLyrics("song")
            repository.updateLocalLyricsSettings { it.copy(preferLocal = false) }
            assertEquals("[00:01]provider", service.resolve("song")?.content)
            File(music, "Song.lrc").writeText("[00:03]sidecar")
            assertEquals("[00:01]provider", service.resolve("song")?.content)
        }

    @Test
    fun D_LYR_05_a_reindexed_metadata_change_invalidates_the_provider_cache(): Unit =
        runBlocking {
            val music = File(root, "Music").apply { mkdirs() }
            val audio = File(music, "Song.flac").apply { writeBytes(byteArrayOf(1)) }

            fun import(title: String) =
                TrackImport(
                    track = Track(id = "song", path = audio.path, title = title, sortTitle = title, duration = 3),
                    album = Album(id = "album", title = "Album", sortTitle = "Album", normalizationKey = "album"),
                    artists = emptyList(),
                    albumArtists = emptyList(),
                    genres = emptyList(),
                    composers = emptyList(),
                    lyrics = "[00:02]embedded",
                )
            repository.persist(import("Song"))
            repository.addFolder(WatchedFolder("music", music.path), byteArrayOf(1, 2))
            repository.updateLocalLyricsSettings { it.copy(preferLocal = false) }
            assertEquals("[00:01]provider", service.resolve("song")?.content)
            assertEquals("[00:01]provider", repository.lyrics("song").provider?.content)

            repository.persist(import("Renamed"))
            assertNull(repository.lyrics("song").provider)
            assertEquals("[00:02]embedded", repository.lyrics("song").embedded?.content)
        }

    @Test
    fun D_LYR_05_a_result_for_metadata_reindexed_during_the_lookup_is_not_cached(): Unit =
        runBlocking {
            val music = File(root, "Music").apply { mkdirs() }
            val audio = File(music, "Song.flac").apply { writeBytes(byteArrayOf(1)) }

            fun import(title: String) =
                TrackImport(
                    track = Track(id = "song", path = audio.path, title = title, sortTitle = title, duration = 3),
                    album = Album(id = "album", title = "Album", sortTitle = "Album", normalizationKey = "album"),
                    artists = emptyList(),
                    albumArtists = emptyList(),
                    genres = emptyList(),
                    composers = emptyList(),
                    lyrics = "",
                )
            repository.persist(import("Wrong title"))
            repository.addFolder(WatchedFolder("music", music.path), byteArrayOf(1, 2))
            repository.updateLocalLyricsSettings { it.copy(preferLocal = false) }
            // Nothing cached before or after the reindex, so only the metadata shows it happened.
            duringLookup = { repository.persist(import("Song")) }

            assertNull(service.resolve("song"))
            assertNull(repository.lyrics("song").provider)

            duringLookup = {}
            assertEquals("[00:01]provider", service.resolve("song")?.content)
            assertEquals("[00:01]provider", repository.lyrics("song").provider?.content)
        }

    @Test
    fun D_LYR_05_reindex_keeps_a_manual_selection_and_embedded_text(): Unit =
        runBlocking {
            val music = File(root, "Music").apply { mkdirs() }
            val audio = File(music, "Song.flac").apply { writeBytes(byteArrayOf(1)) }

            fun import(title: String) =
                TrackImport(
                    track = Track(id = "song", path = audio.path, title = title, sortTitle = title, duration = 3),
                    album = Album(id = "album", title = "Album", sortTitle = "Album", normalizationKey = "album"),
                    artists = emptyList(),
                    albumArtists = emptyList(),
                    genres = emptyList(),
                    composers = emptyList(),
                    lyrics = "[00:02]embedded",
                )
            repository.persist(import("Song"))
            repository.addFolder(WatchedFolder("music", music.path), byteArrayOf(1, 2))
            repository.updateLocalLyricsSettings { it.copy(preferLocal = false) }
            assertEquals("[00:01]provider", service.resolve("song")?.content)

            service.save(
                com.amwolfstein.sistrum.lyrics
                    .Lyric("[00:09]manual", "custom-synced", LyricsFormat.LRC),
                "song",
            )
            assertEquals("[00:09]manual", repository.lyrics("song").provider?.content)

            repository.persist(import("Renamed"))
            // The manual selection survives; only an automatic provider cache may be invalidated.
            assertEquals("[00:09]manual", repository.lyrics("song").provider?.content)
            assertEquals("[00:02]embedded", repository.lyrics("song").embedded?.content)
        }

    @Test
    fun D_LPL_27_the_local_track_duration_and_isrc_reach_find_lyrics_and_save_to_file_writes_a_sidecar(): Unit =
        runBlocking {
            val music = File(root, "Music").apply { mkdirs() }
            val audio = File(music, "Song.flac").apply { writeBytes(byteArrayOf(1)) }
            repository.persist(
                TrackImport(
                    track =
                        Track(
                            id = "song",
                            path = audio.path,
                            title = "Song",
                            sortTitle = "Song",
                            duration = 217,
                            isrc = "USABC1234567",
                        ),
                    album = Album(id = "album", title = "Album", sortTitle = "Album", normalizationKey = "album"),
                    artists =
                        listOf(
                            com.amwolfstein.sistrum.domain.Artist(
                                id = "artist",
                                name = "Artist",
                                normalizationKey = "artist",
                                sortName = "Artist",
                            ),
                        ),
                    albumArtists = emptyList(),
                    genres = emptyList(),
                    composers = emptyList(),
                    lyrics = "",
                ),
            )
            repository.addFolder(WatchedFolder("music", music.path), byteArrayOf(1, 2))

            var queried: LyricsPluginQuery? = null
            val provider =
                LyricsPluginProvider { query, _ ->
                    queried = query
                    listOf(
                        RawPluginLyric(
                            LyricsFormat.LRC,
                            "custom",
                            "Song",
                            "Artist",
                            217,
                            "[00:01]line",
                        ),
                    )
                }
            val store =
                object : LyricsPluginStore {
                    override suspend fun inspect(id: String) =
                        LyricsPluginInspection(
                            LyricsPluginInfo(id, id, false, LyricsPluginStatus.Ready, listOf(LyricsFormat.LRC)),
                            provider,
                        )

                    override suspend fun install(archive: ByteArray): String = error("unsupported")

                    override suspend fun remove(id: String) = Unit
                }
            val settings =
                object : LyricsPluginSettings {
                    var value =
                        LyricsPluginPreferences(
                            providers = listOf(LyricsProviderPreference("custom", true)),
                            formats = LyricsFormat.entries,
                        )

                    override suspend fun read() = value

                    override suspend fun save(preferences: LyricsPluginPreferences) {
                        value = preferences
                    }
                }
            val android =
                com.amwolfstein.sistrum.lyrics.AndroidLyricsService(
                    repository,
                    LyricsPluginService(store, settings),
                )
            val result = android.search("song", "Song", "Artist").single()
            assertEquals(217, queried?.durationSeconds)
            assertEquals("USABC1234567", queried?.isrc)
            assertEquals(217, result.duration)

            val searchResult =
                com.amwolfstein.sistrum.lyrics.LyricsSearchResult(
                    provider = "custom",
                    trackName = "Song",
                    artistName = "Artist",
                    duration = 217,
                    lyric =
                        com.amwolfstein.sistrum.lyrics
                            .Lyric("[00:01]line", "custom-synced", LyricsFormat.LRC),
                )
            service.export(searchResult, "song")
            assertEquals("[00:01]line", File(music, "Song.lrc").readText())
            assertThrows(IllegalArgumentException::class.java) { runBlocking { service.export(searchResult, "song") } }
        }

    @Test
    fun D_DB_19_lyrics_provider_order_and_format_order_persist_in_the_settings_row() =
        runBlocking {
            val defaults = repository.lyricsPluginPreferences()
            assertEquals(listOf("lrc-red", "lrclib"), defaults.providers.map { it.id })
            assertEquals(LyricsFormat.entries, defaults.formats)
            val saved =
                defaults.copy(
                    providers =
                        listOf(
                            LyricsProviderPreference("lrclib", false),
                            LyricsProviderPreference("lrc-red", true),
                        ),
                    formats =
                        listOf(LyricsFormat.LRC, LyricsFormat.TTML) +
                            LyricsFormat.entries.filter {
                                it != LyricsFormat.LRC && it != LyricsFormat.TTML
                            },
                )
            repository.saveLyricsPluginPreferences(saved)
            assertEquals(saved, repository.lyricsPluginPreferences())
        }

    @Test
    fun D_LYR_05_provider_result_is_cached_and_invalidated_without_losing_embedded_text() =
        runBlocking {
            val music = File(root, "Music").apply { mkdirs() }
            val audio = File(music, "Song.flac").apply { writeBytes(byteArrayOf(1)) }
            repository.persist(
                TrackImport(
                    track = Track(id = "song", path = audio.path, title = "Song", sortTitle = "Song", duration = 3),
                    album = Album(id = "album", title = "Album", sortTitle = "Album", normalizationKey = "album"),
                    artists = emptyList(),
                    albumArtists = emptyList(),
                    genres = emptyList(),
                    composers = emptyList(),
                    lyrics = "[00:02]embedded",
                ),
            )
            repository.addFolder(WatchedFolder("music", music.path), byteArrayOf(1, 2))
            repository.updateLocalLyricsSettings { it.copy(preferLocal = false) }
            assertEquals("[00:01]provider", service.resolve("song")?.content)
            assertEquals("[00:01]provider", repository.lyrics("song").provider?.content)
            assertEquals("[00:02]embedded", repository.lyrics("song").embedded?.content)

            repository.invalidateProviderLyrics("song")
            assertNull(repository.lyrics("song").provider)
            assertEquals("[00:02]embedded", repository.lyrics("song").embedded?.content)
        }
}
