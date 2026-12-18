package com.amwolfstein.sistrum.parity.playlists

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.metadata.MetadataExtractor
import com.amwolfstein.sistrum.library.metadata.ScanFile
import com.amwolfstein.sistrum.library.model.LibraryPlaylist
import com.amwolfstein.sistrum.library.playlists.AndroidPlaylistFiles
import com.amwolfstein.sistrum.library.playlists.FavoritesPlaylistID
import com.amwolfstein.sistrum.library.playlists.FilePlaylistFiles
import com.amwolfstein.sistrum.library.playlists.LocalPlaylistRepository
import com.amwolfstein.sistrum.library.playlists.M3U8Codec
import com.amwolfstein.sistrum.library.playlists.PinnedPlaylistOrder
import com.amwolfstein.sistrum.library.playlists.Playlist
import com.amwolfstein.sistrum.library.playlists.PlaylistArtworkStore
import com.amwolfstein.sistrum.library.playlists.PlaylistBrowser
import com.amwolfstein.sistrum.library.playlists.PlaylistChange
import com.amwolfstein.sistrum.library.playlists.PlaylistCoverRequest
import com.amwolfstein.sistrum.library.playlists.PlaylistEntryResolver
import com.amwolfstein.sistrum.library.playlists.PlaylistError
import com.amwolfstein.sistrum.library.playlists.PlaylistException
import com.amwolfstein.sistrum.library.playlists.PlaylistFileError
import com.amwolfstein.sistrum.library.playlists.PlaylistFileException
import com.amwolfstein.sistrum.library.playlists.PlaylistOrdering
import com.amwolfstein.sistrum.library.playlists.PlaylistService
import com.amwolfstein.sistrum.library.scan.AccessibleFolder
import com.amwolfstein.sistrum.library.scan.FolderScan
import com.amwolfstein.sistrum.library.scan.LibraryFiles
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.scan.ScanScheduling
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.ui.components.ContextActionMenuEntry
import com.amwolfstein.sistrum.ui.components.TrackContextMenuCallbacks
import com.amwolfstein.sistrum.ui.components.TrackContextMenuLabels
import com.amwolfstein.sistrum.ui.components.trackContextMenuEntries
import com.amwolfstein.sistrum.ui.screens.PlaylistListItem
import com.amwolfstein.sistrum.ui.screens.pinnedReorderPair
import com.amwolfstein.sistrum.ui.screens.playlistTrackMenuActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaylistParityTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var library: LocalLibraryRepository
    private lateinit var repository: LocalPlaylistRepository
    private lateinit var files: FilePlaylistFiles
    private lateinit var service: PlaylistService
    private lateinit var artwork: DiskArtworkCache

    @Before
    fun setUp() =
        runBlocking {
            root = File(System.getProperty("java.io.tmpdir"), "sistrum-playlists-${System.nanoTime()}").apply { mkdirs() }
            storage =
                SistrumStorage(
                    RuntimeEnvironment.getApplication(),
                    root,
                    development = false,
                    ioDispatcher = Dispatchers.IO,
                )
            storage.start()
            library = LocalLibraryRepository(storage.database)
            repository = LocalPlaylistRepository(storage.database, library)
            files = FilePlaylistFiles()
            artwork = DiskArtworkCache(File(root, "artwork"), Dispatchers.IO)
            var nextID = 0
            service =
                PlaylistService(
                    repository = repository,
                    files = files,
                    artwork = { data -> artwork.publishCover(data) },
                    makeID = { "p${nextID++}" },
                )
        }

    @After
    fun tearDown() {
        storage.close()
        root.deleteRecursively()
    }

    private fun db(): SupportSQLiteDatabase = storage.database.openHelper.writableDatabase

    private fun executable(
        sql: String,
        args: Array<Any?> = emptyArray(),
    ) {
        db().execSQL(sql, args)
    }

    private fun insertAlbum(
        id: String = "album",
        title: String = "Đêm",
    ) {
        executable(
            "INSERT INTO albums (id,title,sort_title,normalization_key,created_at,updated_at) VALUES (?,?,?,?,?,?)",
            arrayOf(id, title, title.lowercase(), id, "x", "x"),
        )
    }

    private fun insertTrack(
        id: String,
        favorite: Boolean = false,
        duration: Int = 0,
        title: String = id,
        artist: String = "",
        genre: String = "",
        albumId: String? = null,
    ) {
        executable(
            """
            INSERT INTO tracks
                (id,path,title,sort_title,album_id,duration,raw_artist_names,raw_genre_names,
                 is_favorite,mtime,created_at,updated_at)
            VALUES (?,?,?,?,?,?,?,?,?,0,'2026-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')
            """.trimIndent(),
            arrayOf(id, "/Music/$id.mp3", title, title, albumId, duration, artist, genre, if (favorite) 1 else 0),
        )
    }

    private fun count(sql: String): Int = db().query(sql).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

    @Test
    fun D_DOM_22_D_PLN_01_D_PLN_26_favorites_is_virtual_and_playlists_have_their_own_ids() =
        runBlocking {
            insertTrack("a", favorite = true, title = "A")
            insertTrack("b", favorite = true, title = "B")
            insertTrack("c", title = "C")

            val seeded = repository.playlists().first { it.isFavorites }
            assertEquals("Favorites", seeded.name)
            assertFalse(seeded.isSmart)
            assertEquals(0, count("SELECT count(*) FROM playlist_tracks WHERE playlist_id='favorites'"))

            insertTrack("d", title = "D")
            val first = service.create("Same")
            val second = service.create("Same")
            assertNotEquals(first.id, second.id)
            assertEquals(2, repository.playlists().count { it.name == "Same" })

            assertEquals(listOf("a", "b"), service.tracks("favorites").map(Track::id))
            library.updateFavorite("c", true)
            assertEquals(listOf("a", "b", "c"), service.tracks("favorites").map(Track::id))
            assertEquals(0, count("SELECT count(*) FROM playlist_tracks WHERE playlist_id='favorites'"))
            val favoriteError = assertThrows(PlaylistException::class.java) { runBlocking { service.delete("favorites") } }
            assertEquals(PlaylistError.SystemPlaylist, favoriteError.error)
        }

    @Test
    fun D_PLN_02_D_PLN_04_membership_is_unique_and_cascades() =
        runBlocking {
            insertTrack("t1")
            insertTrack("t2")
            insertTrack("t3")
            val playlist = service.create("Mix", trackIDs = listOf("t1", "t2"))
            service.addTracks(playlist.id, listOf("t2", "t3", "t1"))
            assertEquals(listOf("t1", "t2", "t3"), service.tracks(playlist.id).map(Track::id))
            assertEquals(3, count("SELECT count(*) FROM playlist_tracks WHERE playlist_id='${playlist.id}'"))

            executable("DELETE FROM tracks WHERE id='t1'")
            assertEquals(listOf("t2", "t3"), service.tracks(playlist.id).map(Track::id))
            service.delete(playlist.id)
            assertEquals(0, count("SELECT count(*) FROM playlist_tracks"))
            val missingError = assertThrows(PlaylistException::class.java) { runBlocking { service.delete(playlist.id) } }
            assertEquals(PlaylistError.NotFound, missingError.error)
        }

    @Test
    fun D_PLN_03_ordering_appends_moves_and_keeps_lexical_order() =
        runBlocking {
            for (id in listOf("t1", "t2", "t3", "t4", "t5")) insertTrack(id)
            assertEquals("0|hzzzzz:", PlaylistOrdering.appended(null, 1).single())
            val ranks = PlaylistOrdering.appended(null, 3)
            assertEquals(ranks.sorted(), ranks)
            assertEquals(3, ranks.toSet().size)
            val more = PlaylistOrdering.appended(ranks.last(), 2)
            assertTrue(ranks.last() < more[0] && more[0] < more[1])
            assertThrows(PlaylistException::class.java) { PlaylistOrdering.appended("garbage", 1) }
            assertEquals("0|hzzzzz:", PlaylistOrdering.position(null, null))
            assertTrue(PlaylistOrdering.position(null, ranks[0]) < ranks[0])
            val middle = PlaylistOrdering.position(ranks[0], ranks[1])
            assertTrue(ranks[0] < middle && middle < ranks[1])

            val playlist = service.create("Mix", trackIDs = listOf("t1", "t2", "t3", "t4"))
            service.addTracks(playlist.id, listOf("t5"))
            service.moveTrack(playlist.id, "t4", after = null, before = "t1")
            service.moveTrack(playlist.id, "t1", after = "t2", before = "t3")
            service.moveTrack(playlist.id, "t2", after = "t3", before = null)
            assertEquals(listOf("t4", "t1", "t3", "t2", "t5"), service.tracks(playlist.id).map(Track::id))
            assertThrows(PlaylistException::class.java) {
                runBlocking { service.moveTrack(playlist.id, "missing", after = null, before = null) }
            }.also { assertEquals(PlaylistError.MissingTrack, it.error) }

            repeat(30) {
                service.moveTrack(playlist.id, "t2", after = "t4", before = "t1")
                service.moveTrack(playlist.id, "t1", after = "t4", before = "t2")
            }
            val longest = count("SELECT max(length(position)) FROM playlist_tracks")
            assertTrue("ranks rebalance", longest <= PlaylistOrdering.maxRankLength)
        }

    @Test
    fun D_PLN_05_D_PLN_06_D_PLN_28_create_preserves_order_rolls_back_and_publishes_after_commit() =
        runBlocking {
            insertTrack("t1")
            insertTrack("t2")
            val events = mutableListOf<PlaylistChange>()
            val committedAtEvent = mutableListOf<String>()
            val collector =
                launch {
                    service.changes().collect { change ->
                        events += change
                        committedAtEvent +=
                            when (change) {
                                PlaylistChange.Playlists -> {
                                    "playlists=" +
                                        repository
                                            .playlists()
                                            .map(Playlist::name)
                                            .sorted()
                                            .joinToString()
                                }

                                is PlaylistChange.Tracks -> {
                                    "tracks=" + repository.trackIDs(change.playlistID).joinToString()
                                }

                                is PlaylistChange.Rules -> {
                                    "rules=" + change.playlistID
                                }
                            }
                    }
                }
            yield()

            assertThrows(PlaylistException::class.java) { runBlocking { service.create("") } }
                .also { assertEquals(PlaylistError.EmptyName, it.error) }
            assertEquals(1, repository.playlists().size)
            assertEquals(0, events.size)

            val playlist = service.create("Selected", trackIDs = listOf("t2", "t1", "t2"))
            assertEquals(listOf("t2", "t1"), service.tracks(playlist.id).map(Track::id))
            yield()
            while (committedAtEvent.size < events.size) yield()
            assertEquals(listOf<PlaylistChange>(PlaylistChange.Playlists), events)
            assertEquals("playlists=Favorites, Selected", committedAtEvent.single())

            val beforeFailure = events.size
            assertThrows(Exception::class.java) {
                runBlocking { service.create("Incomplete", trackIDs = listOf("t1", "missing")) }
            }
            yield()
            assertEquals(beforeFailure, events.size)
            assertEquals(0, repository.playlists().count { it.name == "Incomplete" })
            assertEquals(2, count("SELECT count(*) FROM playlist_tracks"))

            val cancelled =
                async {
                    currentCoroutineContext()[Job]?.cancel()
                    service.create("Cancelled", trackIDs = listOf("t1"))
                }
            assertTrue(runCatching { cancelled.await() }.exceptionOrNull() is CancellationException)
            assertEquals(0, repository.playlists().count { it.name == "Cancelled" })

            service.addTracks(playlist.id, listOf("t2"))
            yield()
            while (committedAtEvent.size < events.size) yield()
            assertEquals(PlaylistChange.Tracks(playlist.id), events.last())
            assertTrue(committedAtEvent.last().startsWith("tracks="))
            assertTrue(committedAtEvent.last().contains("t1"))
            service.removeTracks(playlist.id, listOf("t2", "t1", "missing"))
            yield()
            assertEquals(PlaylistChange.Tracks(playlist.id), events.last())
            assertTrue(service.tracks(playlist.id).isEmpty())
            assertEquals(2, count("SELECT count(*) FROM tracks"))
            collector.cancel()

            insertTrack("t3")
            assertTrue(library.updateFavorite("t3", true))
            assertTrue(library.updateFavorite("t3", true))
            assertFalse(library.updateFavorite("t3", false))
            assertFalse(library.updateFavorite("t3", false))
            assertTrue(library.updateFavorite("t3", true))
        }

    @Test
    fun D_PLN_07_pinned_order_moves_only_crossed_rows_and_clamps_at_the_ends() {
        val favorites = Playlist("favorites", "Favorites")
        val first = Playlist("first", "First", pinnedAt = "1")
        val second = Playlist("second", "Second", pinnedAt = "2")
        val third = Playlist("third", "Third", pinnedAt = "3")
        val new = Playlist("new", "New", pinnedAt = "4")
        val pins = listOf(first, second, third)
        assertEquals(pins, PinnedPlaylistOrder.apply(emptyList(), pins))

        // The screen maps lazy-column indices to this pair; Favorites and the
        // section header sit above the movable rows.
        val items =
            listOf(
                PlaylistListItem("favorites", "Favorites"),
                PlaylistListItem("first", "First", isPinned = true),
                PlaylistListItem("second", "Second", isPinned = true),
                PlaylistListItem("third", "Third", isPinned = true),
                PlaylistListItem("new", "New", isPinned = true),
            )
        assertEquals(
            "second" to "first",
            pinnedReorderPair(4, 3, favoritesPresent = true, filterPresent = true, pinned = listOf(items[1], items[2], items[3])),
        )
        assertNull(pinnedReorderPair(1, 3, favoritesPresent = true, filterPresent = true, pinned = listOf(items[1], items[2], items[3])))
        assertNull(pinnedReorderPair(2, 3, favoritesPresent = true, filterPresent = true, pinned = listOf(items[1], items[2], items[3])))
        assertEquals(
            "second" to "third",
            pinnedReorderPair(4, 99, favoritesPresent = true, filterPresent = true, pinned = listOf(items[1], items[2], items[3])),
        )
        assertEquals(
            "second" to "first",
            pinnedReorderPair(4, -99, favoritesPresent = true, filterPresent = true, pinned = listOf(items[1], items[2], items[3])),
        )

        val saved = PinnedPlaylistOrder.moving("second", "first", pins)!!
        assertEquals(listOf("second", "first", "third"), saved)
        assertEquals(
            listOf("second", "first", "third"),
            PinnedPlaylistOrder.apply(saved, pins).map(Playlist::id),
        )
        assertEquals(
            listOf("second", "first", "new"),
            PinnedPlaylistOrder.apply(saved, listOf(first, second, new)).map(Playlist::id),
        )
        assertNull(PinnedPlaylistOrder.moving("first", "allPlaylists", pins))
        assertNull(PinnedPlaylistOrder.moving("missing", "first", pins))
    }

    @Test
    fun D_PLN_08_browser_filters_localized_favorites_and_orders_duplicate_names_by_id() {
        val application = RuntimeEnvironment.getApplication()

        fun label(locale: Locale): Pair<String, String> {
            val configuration = Configuration(application.resources.configuration).apply { setLocale(locale) }
            val context: Context = application.createConfigurationContext(configuration)
            return context.getString(R.string.library_favorites) to context.getString(R.string.playlist_details_title)
        }
        val (viFavorites, viPlaylist) = label(Locale("vi"))
        val (frFavorites, frPlaylist) = label(Locale("fr"))
        assertEquals("Yêu thích", viFavorites)
        assertEquals("Favoris", frFavorites)

        val favorites = Playlist("favorites", "Favorites")
        val first = Playlist("a", "Điện")
        val second = Playlist("b", "Điện")
        val items = listOf(second, first, favorites)
        assertEquals(
            listOf("favorites", "a", "b"),
            PlaylistBrowser.apply(items, "", Locale("vi"), viFavorites, viPlaylist).map(Playlist::id),
        )
        assertEquals(listOf("a", "b"), PlaylistBrowser.apply(items, "dien", Locale("vi"), viFavorites, viPlaylist).map(Playlist::id))
        assertEquals(
            listOf("favorites"),
            PlaylistBrowser.apply(items, "yeu thich", Locale("vi"), viFavorites, viPlaylist).map(Playlist::id),
        )
        assertEquals("Yêu thích", PlaylistBrowser.displayName(favorites, viFavorites, viPlaylist))
        assertEquals("Favoris", PlaylistBrowser.displayName(favorites, frFavorites, frPlaylist))
    }

    @Test
    fun D_PLN_09_track_menu_ends_with_destructive_removal_only_for_manual_playlists() {
        fun labels() =
            TrackContextMenuLabels(
                removeFromQueue = "Remove from queue",
                playNext = "Play next",
                addToQueue = "Add to queue",
                trackInfo = "Track info",
                findLyrics = "Find lyrics",
                startMoodRadio = "Start mood radio",
                removeFromFavorites = "Remove from favorites",
                addToFavorites = "Add to favorites",
                addToPlaylist = "Add to playlist",
                goToAlbum = "Go to album",
                goToArtist = "Go to artist",
                goToArtists = "Go to artists",
                removeFromPlaylist = "Remove from playlist",
            )

        fun callbacks() =
            TrackContextMenuCallbacks(
                removeFromQueue = {},
                playNext = {},
                addToQueue = {},
                trackInfo = {},
                findLyrics = {},
                startMoodRadio = {},
                toggleFavorite = {},
                addToPlaylist = {},
                goToAlbum = {},
                goToArtist = {},
                goToArtists = {},
                removeFromPlaylist = {},
            )

        fun entries(playlist: LibraryPlaylist) =
            trackContextMenuEntries(
                actions = playlistTrackMenuActions(playlist),
                favorite = false,
                showPlayNext = false,
                showAddToQueue = false,
                showMoodRadio = false,
                hasNavigationActions = false,
                hasAlbum = false,
                hasArtists = false,
                artistCount = 0,
                labels = labels(),
                callbacks = callbacks(),
            )

        val manual = entries(LibraryPlaylist("manual", "Manual", emptyList(), "{}"))
        val last = manual.last() as ContextActionMenuEntry.Action
        assertEquals("Remove from playlist", last.label)
        assertTrue(last.destructive)
        assertEquals(1, manual.count { it is ContextActionMenuEntry.Action && it.destructive })
        assertTrue(
            entries(LibraryPlaylist("smart", "Smart", emptyList(), "{}", isSmart = true)).none {
                it is ContextActionMenuEntry.Action && it.destructive
            },
        )
        assertTrue(
            entries(LibraryPlaylist("favorites", "Favorites", emptyList(), "{}")).none {
                it is ContextActionMenuEntry.Action && it.destructive
            },
        )
    }

    @Test
    fun D_PLN_17_D_PLN_18_D_TST_18_D_PLN_20_export_writes_desktop_bytes_in_membership_order() =
        runBlocking {
            insertAlbum()
            insertTrack("a", title = "a")
            insertTrack(
                "b",
                duration = 67,
                title = "Bản nhạc",
                artist = "Ca sĩ; Khách",
                genre = "Jazz; Pop",
                albumId = "album",
            )
            val playlist = service.create("Buổi\ntối", trackIDs = listOf("b", "a"))
            val destination = File(root, "Export.m3u8")
            service.exportM3U8(playlist.id, destination.path)

            val tagged =
                listOf(
                    "#EXTINF:67,Ca sĩ; Khách - Bản nhạc",
                    "#EXTALB:Đêm",
                    "#EXTART:Ca sĩ; Khách",
                    "#EXTGENRE:Jazz",
                    "/Music/b.mp3",
                ).joinToString("\n", postfix = "\n")
            val expected = "#EXTM3U\n#EXTENC:UTF-8\n#PLAYLIST:Buổi tối\n" + tagged + "#EXTINF:0,a\n/Music/a.mp3\n"
            assertEquals(expected, destination.readText())
            assertEquals(
                listOf("/Music/b.mp3", "/Music/a.mp3"),
                service.previewImport(destination.path).entries.map { it.path },
            )

            executable(
                """
            INSERT INTO playlists (id,name,description,is_smart,rules,created_at,updated_at)
            VALUES ('smart','Smart','',1,'{"root":{"rules":[{"field":"is_favorite","op":"is","value":true}]}}','x','x')
            """.trimIndent(),
            )
            executable(
                "INSERT INTO playlist_tracks (playlist_id,track_id,position) VALUES ('smart','b','0|hzzzzz:')",
            )
            service.exportM3U8("smart", destination.path)
            assertEquals("#EXTM3U\n#EXTENC:UTF-8\n#PLAYLIST:Smart\n" + tagged, destination.readText())
        }

    @Test
    fun D_PLN_19_D_TST_18_export_preserves_destination_on_failure_or_cancellation() =
        runBlocking {
            insertTrack("bad", title = "bad")
            executable("UPDATE tracks SET path='/Music/bad' || char(10) || '/other.mp3' WHERE id='bad'")
            val playlist = service.create("Invalid", trackIDs = listOf("bad"))
            val destination = File(root, "existing.m3u8").apply { writeText("Existing file") }

            assertThrows(PlaylistFileException::class.java) {
                runBlocking { service.exportM3U8(playlist.id, destination.path) }
            }.also { assertEquals(PlaylistFileError.InvalidFileName, it.error) }
            for ((id, expected) in listOf("missing" to PlaylistError.NotFound, "favorites" to PlaylistError.SystemPlaylist)) {
                assertThrows(PlaylistException::class.java) {
                    runBlocking { service.exportM3U8(id, destination.path) }
                }.also { assertEquals(expected, it.error) }
            }
            val cancelled =
                async {
                    currentCoroutineContext()[Job]?.cancel()
                    service.exportM3U8(playlist.id, destination.path)
                }
            assertTrue(runCatching { cancelled.await() }.exceptionOrNull() is CancellationException)
            assertEquals("Existing file", destination.readText())
        }

    @Test
    fun D_PLN_19_D_TST_18_provider_export_refuses_existing_bytes_and_writes_a_new_document() =
        runBlocking {
            insertTrack("a", title = "A")
            val playlist = service.create("Provider", trackIDs = listOf("a"))
            val tracks = service.tracks(playlist.id)
            val resolver = RuntimeEnvironment.getApplication().contentResolver
            val shadow = Shadows.shadowOf(resolver)
            val existing = Uri.parse("content://com.amwolfstein.sistrum.test/existing.m3u8")
            val original = "#EXTM3U\n#EXTENC:UTF-8\n#PLAYLIST:Old\n/Music/old.mp3\n".toByteArray()
            shadow.registerInputStreamSupplier(existing) { ByteArrayInputStream(original) }
            var existingOutputOpened = false
            shadow.registerOutputStreamSupplier(existing) {
                existingOutputOpened = true
                ByteArrayOutputStream()
            }
            val androidFiles = AndroidPlaylistFiles(resolver, files)
            assertThrows(PlaylistFileException::class.java) {
                runBlocking { androidFiles.write("Provider", tracks, existing.toString()) }
            }.also { assertEquals(PlaylistFileError.WriteFailed, it.error) }
            assertFalse("a non-empty document must never be opened for truncation", existingOutputOpened)
            val stillThere = resolver.openInputStream(existing)!!.use { it.readBytes() }
            assertArrayEquals(original, stillThere)

            val unreadable = Uri.parse("content://com.amwolfstein.sistrum.test/unreadable.m3u8")
            var unreadableOutputOpened = false
            shadow.registerOutputStreamSupplier(unreadable) {
                unreadableOutputOpened = true
                ByteArrayOutputStream()
            }
            assertThrows(PlaylistFileException::class.java) {
                runBlocking { androidFiles.write("Provider", tracks, unreadable.toString()) }
            }.also { assertEquals(PlaylistFileError.WriteFailed, it.error) }
            assertFalse("an unverifiable destination must fail closed", unreadableOutputOpened)

            val fresh = Uri.parse("content://com.amwolfstein.sistrum.test/fresh.m3u8")
            shadow.registerInputStreamSupplier(fresh) { ByteArrayInputStream(ByteArray(0)) }
            val sink = ByteArrayOutputStream()
            shadow.registerOutputStreamSupplier(fresh) { sink }
            androidFiles.write("Provider", tracks, fresh.toString())
            assertEquals(
                "#EXTM3U\n#EXTENC:UTF-8\n#PLAYLIST:Provider\n#EXTINF:0,A\n/Music/a.mp3\n",
                sink.toString(Charsets.UTF_8.name()),
            )

            val destination = File(root, "atomic.m3u8").apply { writeText("Original bytes") }
            val interrupted = FilePlaylistFiles(beforeReplace = { currentCoroutineContext().cancel() })
            assertThrows(CancellationException::class.java) {
                runBlocking { interrupted.write("Interrupted", tracks, destination.path) }
            }
            assertEquals("Original bytes", destination.readText())
        }

    @Test
    fun D_PLN_21_D_PLN_22_D_PLN_23_D_PLN_25_import_preserves_order_and_skips_unwatched_entries() =
        runBlocking {
            val music = File(root, "Music").apply { mkdirs() }
            val outside = File(root, "outside.flac").apply { writeText("x") }
            for (name in listOf("tagged.flac", "untagged.flac", "corrupt.flac", "text.txt")) {
                File(music, name).writeText("x")
            }
            runCatching {
                java.nio.file.Files.createSymbolicLink(
                    File(music, "escape.flac").toPath(),
                    outside.toPath(),
                )
            }
            val folder = AccessibleFolder("folder", music.path, "grant".toByteArray())
            library.addFolder(WatchedFolder(folder.id, folder.path), folder.bookmark)

            val playlistFile = File(root, "list.m3u8")
            val rootPath = music.path
            val lines =
                listOf(
                    "\uFEFF#EXTM3U",
                    "#PLAYLIST:Écoute",
                    "#EXTART:Fallback artist",
                    "#EXTINF:120,Ignored artist - Fallback title",
                    "#EXTALB:Ignored album",
                    "$rootPath/untagged.flac",
                    "#EXTINF:0,Ignored artist - Ignored title",
                    "$rootPath/tagged.flac",
                    "$rootPath/untagged.flac",
                    "$rootPath/missing.flac",
                    "$rootPath/escape.flac",
                    "$rootPath/corrupt.flac",
                    "$rootPath/text.txt",
                    "untagged.flac",
                    "https://example.org/track.flac",
                    "$rootPath/../outside.flac",
                )
            playlistFile.writeText(lines.joinToString("\r\n"))
            val preview = service.previewImport(playlistFile.path)
            assertEquals("Écoute", preview.name)
            assertEquals(10, preview.entries.size)
            assertEquals("Fallback artist", preview.entries.first().artist)
            assertEquals(
                "",
                preview.entries
                    .drop(2)
                    .first()
                    .title,
            )

            playlistFile.writeText("invalid")
            val libraryService = libraryService(music, folder)
            val imported = service.importM3U8(preview, "Renamed", entryResolver(libraryService, music, folder))
            assertEquals("Renamed", imported.name)
            assertEquals(listOf("Fallback title", "Tagged title"), service.tracks(imported.id).map(Track::title))
            assertEquals(listOf("Fallback artist", "Tagged artist"), service.tracks(imported.id).map(Track::rawArtistNames))
            assertEquals(2, libraryService.currentSnapshot().count)
            libraryService.shutdown()

            val repeatImport =
                service.importM3U8(
                    com.amwolfstein.sistrum.library.playlists.M3U8Playlist(
                        entries =
                            listOf(
                                com.amwolfstein.sistrum.library.playlists
                                    .M3U8Entry(path = "$rootPath/untagged.flac", title = "Replacement"),
                            ),
                    ),
                    "Repeat",
                    entryResolver(libraryService(music, folder), music, folder),
                )
            assertEquals(listOf("Fallback title"), service.tracks(repeatImport.id).map(Track::title))

            val empty =
                service.importM3U8(
                    com.amwolfstein.sistrum.library.playlists.M3U8Playlist(
                        entries =
                            listOf(
                                com.amwolfstein.sistrum.library.playlists
                                    .M3U8Entry(path = "relative.flac"),
                            ),
                    ),
                    "Empty",
                    PlaylistEntryResolver { emptyList() },
                )
            assertTrue(service.tracks(empty.id).isEmpty())
        }

    @Test
    fun D_PLN_23_watched_import_reappears_through_library_reconciliation_not_playlist() =
        runBlocking {
            val music = File(root, "Watched").apply { mkdirs() }
            val song = File(music, "song.flac").apply { writeText("x") }
            val folder = AccessibleFolder("watched", music.path, "grant".toByteArray())
            library.addFolder(WatchedFolder(folder.id, folder.path), folder.bookmark)
            val files = FilesystemLibraryFiles(folder)
            val scan =
                LibraryService(
                    repository = library,
                    files = files,
                    extractor = PlaylistImportExtractor(),
                    artwork = artwork,
                    scheduling = ScanScheduling.None,
                )
            val imported =
                service.importM3U8(
                    com.amwolfstein.sistrum.library.playlists.M3U8Playlist(
                        entries =
                            listOf(
                                com.amwolfstein.sistrum.library.playlists
                                    .M3U8Entry(path = song.path, title = "Song"),
                            ),
                    ),
                    "Watched",
                    PlaylistEntryResolver { entries -> scan.resolvePlaylistEntries(entries) },
                )
            assertEquals(listOf("Song"), service.tracks(imported.id).map(Track::title))
            assertEquals(1, scan.currentSnapshot().count)

            song.delete()
            scan.sync()
            scan.waitForSync()
            assertNull(library.trackID(song.path))
            assertTrue("track deletion cascades the membership", service.tracks(imported.id).isEmpty())

            song.writeText("x")
            scan.sync()
            scan.waitForSync()
            assertNotNull("the normal library scan picks the file up again", library.trackID(song.path))
            assertTrue("the playlist does not re-add it by itself", service.tracks(imported.id).isEmpty())
            scan.shutdown()
        }

    @Test
    fun D_PLN_21_D_PLN_25_missing_header_and_cancelled_import_leave_no_playlist() =
        runBlocking {
            val playlistFile = File(root, "list.m3u").apply { writeText("#EXTINF:0,Title\n/song.flac") }
            assertThrows(PlaylistFileException::class.java) {
                runBlocking { service.previewImport(playlistFile.path) }
            }.also { assertEquals(PlaylistFileError.Corrupt, it.error) }

            val cancelled =
                async {
                    currentCoroutineContext()[Job]?.cancel()
                    service.importM3U8(
                        com.amwolfstein.sistrum.library.playlists
                            .M3U8Playlist(),
                        "Cancelled",
                        PlaylistEntryResolver { emptyList() },
                    )
                }
            assertTrue(runCatching { cancelled.await() }.exceptionOrNull() is CancellationException)
            assertEquals(1, repository.playlists().size)
            assertTrue(repository.playlists().single().isFavorites)
        }

    @Test
    fun D_PLN_24_files_larger_than_16_mib_are_rejected_before_parsing() =
        runBlocking {
            val large = File(root, "large.m3u8")
            large.outputStream().use { output -> output.write(ByteArray(M3U8Codec.MaxBytes + 1) { '#'.code.toByte() }) }
            assertThrows(PlaylistFileException::class.java) {
                runBlocking { service.previewImport(large.path) }
            }.also { assertEquals(PlaylistFileError.TooLarge, it.error) }
            assertTrue(repository.playlists().single().isFavorites)
        }

    @Test
    fun D_PLN_17_D_PLN_18_D_PLN_24_codec_handles_crlf_blank_lines_vt_ff_and_large_input() =
        runBlocking {
            val crlf = "\r\n\r\n#EXTM3U\r\n#PLAYLIST:Windows\r\n\r\n#EXTINF:12,Artist - Title\r\n/Music/a.mp3\r\n\r\n"
            val parsed = M3U8Codec.parse(crlf.toByteArray())
            assertEquals("Windows", parsed.name)
            assertEquals(
                listOf(
                    com.amwolfstein.sistrum.library.playlists
                        .M3U8Entry("/Music/a.mp3", "Title", "Artist"),
                ),
                parsed.entries,
            )

            val vtTrack =
                Track(
                    path = "/Music/vt.mp3",
                    title = "A\u000Bb\u000Cc",
                    rawArtistNames = "X\u000BY",
                    albumTitle = "Al\u000Cbum",
                    duration = 3,
                )
            val bytes = M3U8Codec.write("P\u000Bq", listOf(vtTrack))
            assertEquals(
                "#EXTM3U\n#EXTENC:UTF-8\n#PLAYLIST:P q\n" +
                    "#EXTINF:3,X Y - A b c\n#EXTALB:Al bum\n#EXTART:X Y\n/Music/vt.mp3\n",
                bytes.toString(Charsets.UTF_8),
            )
            assertThrows(PlaylistFileException::class.java) {
                runBlocking { M3U8Codec.write("P", listOf(vtTrack.copy(path = "/Music/a\u000B.mp3"))) }
            }.also { assertEquals(PlaylistFileError.InvalidFileName, it.error) }

            val large = StringBuilder("#EXTM3U\n")
            repeat(200_000) { large.append("#EXTINF:0,T$it\n/Music/t$it.mp3\n") }
            val data = large.toString().toByteArray()
            assertTrue(data.size < M3U8Codec.MaxBytes)
            val playlist = withTimeout(15_000) { M3U8Codec.parse(data) }
            assertEquals(200_000, playlist.entries.size)
            assertEquals("/Music/t0.mp3", playlist.entries.first().path)
            assertEquals("/Music/t199999.mp3", playlist.entries.last().path)

            var lastProgress = 0
            val cancelled =
                async {
                    M3U8Codec.parse(data) { lines ->
                        lastProgress = lines
                        if (lines >= 256) currentCoroutineContext().cancel()
                    }
                }
            assertTrue(runCatching { cancelled.await() }.exceptionOrNull() is CancellationException)
            assertTrue("parser stopped after cancellation, saw $lastProgress", lastProgress <= 256)
        }

    @Test
    fun D_ART_06_D_PLN_27_playlist_cover_uses_only_first_four_tracks_and_only_favorites_refresh() {
        val keys = listOf("", "a", "a", "b", "c", "d").map { Track(artworkKey = it) }
        assertEquals(listOf("a"), PlaylistCoverRequest.of(Playlist("normal", "N"), null, 0, 0).fallbackKeys(keys.map(Track::artworkKey)))
        assertEquals(
            listOf("a", "b", "c", "d"),
            PlaylistCoverRequest.of(Playlist("normal", "N"), null, 0, 0).fallbackKeys(keys.takeLast(4).map(Track::artworkKey)),
        )
        assertEquals(
            emptyList<String>(),
            PlaylistCoverRequest.of(Playlist("normal", "N"), null, 0, 0).fallbackKeys(emptyList()),
        )

        val favorites = Playlist("favorites", "Favorites")
        val normal = Playlist("normal", "Normal")
        val request = PlaylistCoverRequest.of(favorites, "library", 0, 0)
        assertNotEquals(request, PlaylistCoverRequest.of(favorites, "library", 1, 0))
        val custom = favorites.copy(artworkKey = "custom")
        assertEquals(
            PlaylistCoverRequest.of(custom, "library", 0, 0),
            PlaylistCoverRequest.of(custom, "library", 1, 1),
        )
        assertEquals(
            PlaylistCoverRequest.of(normal, "library", 0, 0),
            PlaylistCoverRequest.of(normal, "library", 1, 0),
        )
        assertNotEquals(
            PlaylistCoverRequest.of(normal, "library", 0, 0),
            PlaylistCoverRequest.of(normal, "changed", 0, 0),
        )
    }

    @Test
    fun D_PLN_28_favorite_cover_survives_cleanup_and_failed_replacement() =
        runBlocking {
            val red = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC"
            val blue = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGNgYPgPAAEDAQAIicLsAAAAAElFTkSuQmCC"
            val redBytes =
                java.util.Base64
                    .getDecoder()
                    .decode(red)
            val blueBytes =
                java.util.Base64
                    .getDecoder()
                    .decode(blue)
            service.setArtwork("favorites", redBytes)
            val initial = service.playlist("favorites")
            assertNotNull(initial.artworkKey)
            assertTrue(library.artworkKeys().contains(initial.artworkKey!!))

            val started = kotlinx.coroutines.CompletableDeferred<Unit>()
            val release = kotlinx.coroutines.CompletableDeferred<Unit>()
            var publishedKey: String? = null
            val gated =
                PlaylistService(
                    repository = repository,
                    files = files,
                    artwork = { data ->
                        val publication = artwork.publishCover(data)
                        publishedKey = publication.key
                        started.complete(Unit)
                        release.await()
                        publication
                    },
                )
            val replacement = launch { gated.setArtwork("favorites", blueBytes) }
            started.await()

            // The cover is on disk but not yet committed. Cleanup must not take a
            // key snapshot in this window, or it can delete the about-to-be-active
            // replacement.
            var activeKeysCalled = false
            artwork.cleanup {
                activeKeysCalled = true
                library.artworkKeys()
            }
            assertFalse("cleanup must wait for the database commit", activeKeysCalled)
            release.complete(Unit)
            replacement.join()

            val key = publishedKey!!
            assertEquals(key, gated.playlist("favorites").artworkKey)
            assertNotEquals(initial.artworkKey, key)
            assertNotNull(artwork.artwork(key, com.amwolfstein.sistrum.domain.ArtworkSize.Medium))
            artwork.cleanup { library.artworkKeys() }
            assertNotNull(
                "the committed replacement survives the next cleanup",
                artwork.artwork(key, com.amwolfstein.sistrum.domain.ArtworkSize.Medium),
            )

            val cancelled =
                async {
                    currentCoroutineContext()[Job]?.cancel()
                    service.setArtwork("favorites", redBytes)
                }
            assertTrue(runCatching { cancelled.await() }.exceptionOrNull() is CancellationException)
            val failing =
                PlaylistService(
                    repository = repository,
                    files = files,
                    artwork = PlaylistArtworkStore { throw IllegalArgumentException("invalid image") },
                )
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { failing.setArtwork("favorites", ByteArray(1)) }
            }
            assertEquals(key, service.playlist("favorites").artworkKey)

            service.removeArtwork("favorites")
            assertNull(service.playlist("favorites").artworkKey)
            artwork.cleanup { library.artworkKeys() }
            assertNull(artwork.artwork(key, com.amwolfstein.sistrum.domain.ArtworkSize.Medium))
        }

    @Test
    fun D_DB_17_playlists_v006_schema_columns_indexes_and_cascades() =
        runBlocking {
            fun columns(table: String): List<String> =
                db().query("PRAGMA table_info($table)").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
                }
            assertTrue(
                columns("playlists").containsAll(
                    listOf("id", "name", "description", "artwork_key", "pinned_at", "is_smart", "rules", "created_at", "updated_at"),
                ),
            )
            assertEquals(listOf("playlist_id", "track_id", "position"), columns("playlist_tracks"))
            val indexes =
                db().query("PRAGMA index_list(playlist_tracks)").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
                }
            assertTrue(indexes.containsAll(listOf("idx_playlist_tracks_order", "idx_playlist_tracks_track_id")))
            assertEquals(
                "playlists",
                db().query("SELECT name FROM schema_migrations WHERE version=4").use {
                    it.moveToFirst()
                    it.getString(0)
                },
            )
            assertEquals(1, count("SELECT count(*) FROM playlists WHERE id='favorites'"))
            assertEquals(1, count("SELECT count(*) FROM sqlite_master WHERE name='idx_tracks_created_at'"))

            insertTrack("t1")
            executable("INSERT INTO playlists (id,name,created_at,updated_at) VALUES ('p','P','x','x')")
            executable("INSERT INTO playlist_tracks (playlist_id,track_id,position) VALUES ('p','t1','0|hzzzzz:')")
            executable("DELETE FROM tracks WHERE id='t1'")
            assertEquals(0, count("SELECT count(*) FROM playlist_tracks"))
            executable(
                "INSERT INTO tracks (id,path,title,sort_title,mtime,created_at,updated_at) VALUES ('t2','/Music/t2.mp3','t2','t2',0,'x','x')",
            )
            executable("INSERT INTO playlist_tracks (playlist_id,track_id,position) VALUES ('p','t2','0|hzzzzz:')")
            executable("DELETE FROM playlists WHERE id='p'")
            assertEquals(0, count("SELECT count(*) FROM playlist_tracks"))
        }

    @Test
    fun G_12_G_13_local_playlist_authority_edits_favorites_and_m3u8_without_desktop_mutations() =
        runBlocking {
            insertTrack("a")
            insertTrack("b")
            val playlist = service.create("Local", trackIDs = listOf("a"))
            service.update(playlist.id, "Renamed", "")
            service.addTracks(playlist.id, listOf("b"))
            service.moveTrack(playlist.id, "b", after = null, before = "a")
            assertEquals(listOf("b", "a"), service.tracks(playlist.id).map(Track::id))
            assertTrue(service.togglePinned(playlist.id))
            assertEquals("Renamed", service.playlist(playlist.id).name)
            assertNotNull(service.playlist(playlist.id).pinnedAt)

            assertTrue(library.updateFavorite("a", true))
            assertEquals(listOf("a"), service.tracks(FavoritesPlaylistID).map(Track::id))
            assertEquals("a", library.trackID("/Music/a.mp3"))
            assertFalse(library.updateFavorite("a", false))

            val destination = File(root, "local.m3u8")
            service.exportM3U8(playlist.id, destination.path)
            val preview = service.previewImport(destination.path)
            assertEquals(listOf("/Music/b.mp3", "/Music/a.mp3"), preview.entries.map { it.path })
            val imported =
                service.importM3U8(
                    preview,
                    "Imported",
                    PlaylistEntryResolver { entries ->
                        entries.mapNotNull { entry -> library.trackID(entry.path) }
                    },
                )
            assertEquals(listOf("b", "a"), service.tracks(imported.id).map(Track::id))

            service.delete(playlist.id)
            assertTrue(service.playlists().none { it.id == playlist.id })
        }

    private fun libraryService(
        music: File,
        folder: AccessibleFolder,
    ): LibraryService {
        val fakeFiles =
            object : LibraryFiles {
                override suspend fun select(locator: String) = folder

                override suspend fun scan(folder: AccessibleFolder) = FolderScan(emptyList(), emptyList())
            }
        return LibraryService(
            repository = library,
            files = fakeFiles,
            extractor = PlaylistImportExtractor(),
            artwork = artwork,
            scheduling = ScanScheduling.None,
        )
    }

    private fun entryResolver(
        libraryService: LibraryService,
        music: File,
        folder: AccessibleFolder,
    ): PlaylistEntryResolver = PlaylistEntryResolver { entries -> libraryService.resolvePlaylistEntries(entries) }
}

private class FilesystemLibraryFiles(
    private val folder: AccessibleFolder,
) : LibraryFiles {
    override suspend fun select(locator: String) = folder

    override suspend fun scan(folder: AccessibleFolder): FolderScan {
        val files =
            File(folder.path)
                .listFiles()
                .orEmpty()
                .filter { it.isFile }
                .sortedBy { it.name }
                .map { ScanFile(it.path, it.length(), it.lastModified() / 1_000) }
        return FolderScan(files, emptyList())
    }
}

private class PlaylistImportExtractor : MetadataExtractor {
    override suspend fun extract(file: ScanFile): MetadataRead {
        if (file.path.endsWith("/corrupt.flac")) throw IllegalArgumentException("Corrupt ${file.path}")
        val track =
            Track(
                path = file.path,
                fileSize = file.size,
                mtime = file.mtime,
                title = if (file.path.endsWith("/tagged.flac")) "Tagged title" else "",
                rawArtistNames = if (file.path.endsWith("/tagged.flac")) "Tagged artist" else "",
            )
        return MetadataRead(track = track, album = Album())
    }
}
