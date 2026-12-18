package com.amwolfstein.sistrum.parity.browse

import android.app.Application
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.browse.GroupedAlbumTracks
import com.amwolfstein.sistrum.library.metadata.ScanFile
import com.amwolfstein.sistrum.library.scan.ForegroundScanOwner
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.scan.ScanScheduling
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.LocalLibraryTimestamp
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.parity.scan.FakeArtwork
import com.amwolfstein.sistrum.parity.scan.FakeExtractor
import com.amwolfstein.sistrum.parity.scan.FakeLibraryFiles
import com.amwolfstein.sistrum.parity.scan.TestLibraryClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class LibraryBrowseParityTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var db: SupportSQLiteDatabase

    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-browse-${System.nanoTime()}").apply { mkdirs() }
        storage =
            SistrumStorage(
                context = RuntimeEnvironment.getApplication(),
                filesDir = root,
                development = false,
                ioDispatcher = Dispatchers.IO,
            )
        runBlocking { storage.start() }
        db = storage.database.openHelper.writableDatabase
    }

    @After
    fun tearDown() {
        storage.close()
        root.deleteRecursively()
    }

    private fun repository(): LocalLibraryRepository = LocalLibraryRepository(storage.database)

    private fun album(
        id: String,
        title: String,
        artwork: String = "",
        release: String = "",
        original: String = "",
    ) {
        db.execSQL(
            "INSERT INTO albums (id,title,sort_title,normalization_key,release_date,original_date,artwork_key,created_at,updated_at) " +
                "VALUES (?,?,?,?,?,?,?,'2026-01-01','2026-01-01')",
            arrayOf<Any?>(id, title, title, id, release, original, artwork),
        )
    }

    private fun artist(
        id: String,
        name: String = id,
        sortName: String = name,
    ) {
        db.execSQL(
            "INSERT INTO artists (id,name,sort_name,normalization_key,created_at,updated_at) VALUES (?,?,?,?,'2026-01-01','2026-01-01')",
            arrayOf<Any?>(id, name, sortName, id),
        )
    }

    private fun track(
        id: String,
        albumId: String? = null,
        trackNumber: Int = 0,
        discNumber: Int = 0,
        playCount: Int = 0,
        updatedAt: String = "2026-01-01",
        createdAt: String = "2026-01-01T00:00:00Z",
        artwork: String = "",
        release: String = "",
        original: String = "",
        duration: Int = 0,
    ) {
        db.execSQL(
            "INSERT INTO tracks (id,path,title,sort_title,album_id,track_number,disc_number,duration," +
                "artwork_key,release_date,original_date,play_count,file_size,mtime,created_at,updated_at) " +
                "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,0,0,?,?)",
            arrayOf<Any?>(
                id,
                "/Music/$id.mp3",
                id,
                id,
                albumId,
                trackNumber,
                discNumber,
                duration,
                artwork,
                release,
                original,
                playCount,
                createdAt,
                updatedAt,
            ),
        )
    }

    private fun trackArtist(
        trackId: String,
        artistId: String,
        position: Int = 0,
    ) {
        db.execSQL("INSERT INTO track_artists (track_id,artist_id,position) VALUES (?,?,?)", arrayOf<Any?>(trackId, artistId, position))
    }

    private fun trackAlbumArtist(
        trackId: String,
        artistId: String,
        position: Int = 0,
    ) {
        db
            .execSQL(
                "INSERT INTO track_album_artists (track_id,artist_id,position) VALUES (?,?,?)",
                arrayOf<Any?>(trackId, artistId, position),
            )
    }

    private fun albumArtist(
        albumId: String,
        artistId: String,
        position: Int = 0,
    ) {
        db.execSQL("INSERT INTO album_artists (album_id,artist_id,position) VALUES (?,?,?)", arrayOf<Any?>(albumId, artistId, position))
    }

    private fun genre(
        trackId: String,
        genreId: String,
        name: String = genreId,
    ) {
        db.execSQL("INSERT OR IGNORE INTO genres (id,name,normalization_key) VALUES (?,?,?)", arrayOf<Any?>(genreId, name, genreId))
        db.execSQL("INSERT INTO track_genres (track_id,genre_id,position) VALUES (?,?,0)", arrayOf<Any?>(trackId, genreId))
    }

    private fun composer(
        trackId: String,
        composerId: String,
        name: String = composerId,
    ) {
        db
            .execSQL(
                "INSERT OR IGNORE INTO composers (id,name,normalization_key) VALUES (?,?,?)",
                arrayOf<Any?>(composerId, name, composerId),
            )
        db.execSQL("INSERT INTO track_composers (track_id,composer_id,position) VALUES (?,?,0)", arrayOf<Any?>(trackId, composerId))
    }

    @Test
    fun D_LIB_30_home_overview_ranks_stored_play_signals_and_hydrates_relations() =
        runBlocking {
            album("album", "Home Album", artwork = "cover", release = "2024-06")
            artist("artist", "Artist")
            for (index in 0 until 28) track("t$index", updatedAt = "2026-01-01")
            track("played", albumId = "album", playCount = 5, updatedAt = "2026-02-01")
            track("top", albumId = "album", playCount = 9, updatedAt = "2026-03-01")
            trackArtist("top", "artist")

            val overview = repository().homeOverview()
            assertEquals(listOf("top", "played"), overview.recentlyPlayed.map(Track::id))
            assertEquals(listOf("top", "played"), overview.mostListened.map(Track::id))
            assertEquals(28, overview.leastListened.size)
            assertEquals("t0", overview.leastListened.first().id)
            assertTrue(overview.leastListened.none { it.id == "top" })
            val hydrated = overview.mostListened.first()
            assertEquals("Home Album", hydrated.albumTitle)
            assertEquals("cover", hydrated.artworkKey)
            assertEquals(listOf("Artist"), hydrated.artists.map { it.name })
            assertEquals(9, hydrated.playCount)

            // After the library sync updates signals, the next query reflects them.
            db.execSQL("UPDATE tracks SET play_count=0, updated_at='2026-04-01' WHERE id='top'")
            val refreshed = repository().homeOverview()
            assertEquals(listOf("played"), refreshed.recentlyPlayed.map(Track::id))
            assertEquals(listOf("played"), refreshed.mostListened.map(Track::id))
            assertEquals("t0", refreshed.leastListened.first().id)
        }

    @Test
    fun D_LIB_30_home_overview_hydrates_scanned_tracks_after_a_real_sync() =
        runBlocking {
            val repository = repository()
            val files = FakeLibraryFiles()
            val extractor = FakeExtractor()
            files.set("/Music/Home", listOf(ScanFile("/Music/Home/song.mp3", 1, 1)))
            extractor.rawArtists["/Music/Home/song.mp3"] = "Scanned Artist"
            extractor.albumTitles["/Music/Home/song.mp3"] = "Scanned Album"
            val service =
                LibraryService(
                    repository = repository,
                    files = files,
                    extractor = extractor,
                    artwork = FakeArtwork(),
                    clock = TestLibraryClock(),
                    scheduling = ScanScheduling.None,
                    foregroundOwner = ForegroundScanOwner.Direct,
                )
            try {
                service.start()
                service.addFolder("/Music/Home")
                service.waitForSync()
                val unplayed = repository.homeOverview()
                assertTrue(unplayed.recentlyPlayed.isEmpty())
                assertTrue(unplayed.mostListened.isEmpty())
                assertEquals(1, unplayed.leastListened.size)

                db.execSQL("UPDATE tracks SET play_count=3 WHERE path='/Music/Home/song.mp3'")
                val overview = repository.homeOverview()
                val track = overview.mostListened.single()
                assertEquals("Scanned Album", track.albumTitle)
                assertEquals(listOf("Scanned Artist"), track.artists.map { it.name })
                assertEquals(3, track.playCount)
            } finally {
                service.shutdown()
            }
        }

    @Test
    fun D_LIB_31_artist_details_deduplicate_all_credit_paths_in_playback_order() =
        runBlocking {
            artist("artist", "Artist")
            artist("guest", "Guest")
            album("credited", "Credited", release = "2023-08", original = "1991")
            album("mixed", "Mixed", release = "2022")
            albumArtist("credited", "artist")
            track("all-three", albumId = "credited", trackNumber = 2, discNumber = 3)
            track("album-only", albumId = "credited", trackNumber = 1)
            track("track-album-artist", albumId = "mixed", trackNumber = 1)
            track("unrelated", albumId = "mixed", trackNumber = 2)
            track("no-album", trackNumber = 1)
            for (trackID in listOf("all-three", "no-album")) trackArtist(trackID, "artist")
            trackArtist("album-only", "guest")
            trackArtist("track-album-artist", "guest")
            trackArtist("unrelated", "guest")
            trackAlbumArtist("all-three", "artist")
            trackAlbumArtist("track-album-artist", "artist")
            trackAlbumArtist("unrelated", "guest")

            val result = repository().artistDetails("artist")
            assertNotNull(result)
            assertEquals("Artist", result!!.name)
            assertEquals(setOf("credited", "mixed"), result.albums.map(Album::id).toSet())
            assertEquals(
                setOf("all-three", "album-only", "track-album-artist", "no-album"),
                result.tracks.map(Track::id).toSet(),
            )
            assertEquals(result.tracks.map(Track::id).distinct(), result.tracks.map(Track::id))
            assertEquals(
                listOf("guest"),
                result.tracks
                    .first { it.id == "album-only" }
                    .artists
                    .map { it.id },
            )
            assertEquals(3, result.tracks.first { it.id == "all-three" }.discNumber)
            assertEquals("2023-08", result.albums.first { it.id == "credited" }.releaseDate)
            assertEquals("1991", result.albums.first { it.id == "credited" }.originalDate)
            assertNull(repository().artistDetails("missing"))
        }

    @Test
    fun D_LIB_31_genre_composer_and_album_details_match_only_their_tracks() =
        runBlocking {
            album("album", "Album", artwork = "cover", release = "2020")
            track("both", albumId = "album", trackNumber = 1, discNumber = 2)
            track("genre-only", albumId = "album", trackNumber = 2)
            track("composer-only", trackNumber = 3)
            track("neither", albumId = "album", trackNumber = 4)
            genre("both", "genre", "Genre")
            genre("genre-only", "genre", "Genre")
            composer("both", "composer", "Composer")
            composer("composer-only", "composer", "Composer")

            val genreDetails = repository().genreDetails("genre")
            val composerDetails = repository().composerDetails("composer")
            assertNotNull(genreDetails)
            assertNotNull(composerDetails)
            assertEquals("Genre", genreDetails!!.name)
            assertEquals(setOf("both", "genre-only"), genreDetails.tracks.map(Track::id).toSet())
            assertEquals(setOf("both", "composer-only"), composerDetails!!.tracks.map(Track::id).toSet())
            assertEquals(listOf("cover"), genreDetails.albums.map(Album::artworkKey))
            assertNull(genreDetails.artworkKey)
            assertNull(repository().genreDetails("missing"))
            assertNull(repository().composerDetails("missing"))

            val albumDetails = repository().albumDetails("album")
            assertNotNull(albumDetails)
            assertEquals("Album", albumDetails!!.name)
            assertEquals(setOf("both", "genre-only", "neither"), albumDetails.tracks.map(Track::id).toSet())
            assertEquals("cover", albumDetails.artworkKey)
            assertNull(repository().albumDetails("missing"))
        }

    @Test
    fun D_LIB_31_grouped_order_matches_playback_without_truncating_large_albums() {
        val albums =
            listOf(
                Album(id = "earlier", title = "A", releaseDate = "2000"),
                Album(id = "b", title = "B", releaseDate = "2020"),
                Album(id = "a", title = "A", releaseDate = "2020"),
                Album(id = "empty", title = "Empty", releaseDate = "2025"),
            )
        val bigAlbum = (1..600).reversed().map { Track(id = "b$it", albumID = "b", trackNumber = it, duration = 60) }
        val tracks =
            bigAlbum +
                listOf(
                    Track(id = "no-album", duration = 45),
                    Track(id = "a2", albumID = "a", trackNumber = 1, discNumber = 2, duration = 120),
                    Track(id = "a1", albumID = "a", trackNumber = 2, duration = 180),
                    Track(id = "old", albumID = "earlier"),
                )
        val grouped = GroupedAlbumTracks.prepare(tracks, albums, Locale.ENGLISH)
        assertEquals(listOf("a", "b", "earlier", null), grouped.groups.map { it.album?.id })
        assertEquals(listOf(300, 36_000, 0, 45), grouped.groups.map { it.duration })
        assertEquals(36_345, grouped.duration)
        assertEquals(listOf("a1", "a2") + (1..600).map { "b$it" } + listOf("old", "no-album"), grouped.trackIDs)
        assertEquals(608, grouped.rows.size)
        assertEquals(
            608,
            grouped.rows
                .map { row ->
                    when (row) {
                        is GroupedAlbumTracks.Row.AlbumRow -> "album:${row.group}"
                        is GroupedAlbumTracks.Row.TrackRow -> row.track.id
                    }
                }.distinct()
                .size,
        )
    }

    @Test
    fun D_LIB_31_grouped_track_titles_use_swift_order_and_album_titles_use_locale() {
        val albums =
            listOf(
                Album(id = "tie", title = "Tie Album", releaseDate = "2020"),
                Album(id = "zoo", title = "Zoo", releaseDate = "1999"),
                Album(id = "apple", title = "apple", releaseDate = "1999"),
            )
        val tracks =
            listOf(
                Track(id = "track-zoo", albumID = "tie", sortTitle = "Zoo", releaseDate = "2020", duration = 60),
                Track(id = "track-apple", albumID = "tie", sortTitle = "apple", releaseDate = "2020", duration = 60),
                Track(id = "zoo-track", albumID = "zoo", duration = 60),
                Track(id = "apple-track", albumID = "apple", duration = 60),
            )
        val grouped = GroupedAlbumTracks.prepare(tracks, albums, Locale.ENGLISH)
        // The desktop keeps locale comparison for album titles, where "apple"
        // sorts before "Zoo", but uses Swift string ordering for tracks with the
        // same disc, track number and year, where "Zoo" sorts before "apple".
        assertEquals(listOf("tie", "apple", "zoo"), grouped.groups.map { it.album?.id })
        assertEquals(
            listOf("track-zoo", "track-apple", "apple-track", "zoo-track"),
            grouped.trackIDs,
        )
    }

    @Test
    fun D_LIB_31_grouped_track_titles_compare_unicode_scalars() {
        val album = Album(id = "tie", title = "Tie Album", releaseDate = "2020")
        val tracks =
            listOf(
                Track(id = "fullwidth", albumID = "tie", sortTitle = "\uFF21\u9762", releaseDate = "2020"),
                Track(id = "emoji", albumID = "tie", sortTitle = "\uD83C\uDFB5 Interlude", releaseDate = "2020"),
                Track(id = "replacement", albumID = "tie", sortTitle = "\uFFFD", releaseDate = "2020"),
                Track(id = "supplementary", albumID = "tie", sortTitle = "\uD800\uDC00", releaseDate = "2020"),
            )
        val grouped = GroupedAlbumTracks.prepare(tracks, listOf(album), Locale.ENGLISH)
        // Swift compares normalized Unicode scalar values. UTF-16 code units
        // would put the emoji's leading surrogate first and reverse this order.
        assertEquals(
            listOf("fullwidth", "replacement", "supplementary", "emoji"),
            grouped.trackIDs,
        )
    }

    @Test
    fun D_LIB_31_grouped_order_matches_playback_without_truncating_a_room_album() =
        runBlocking {
            album("huge", "Huge", release = "2020")
            artist("artist", "Artist")
            albumArtist("huge", "artist")
            for (number in 600 downTo 1) {
                track("h$number", albumId = "huge", trackNumber = number, duration = 1)
            }
            val details = repository().artistDetails("artist")
            assertNotNull(details)
            assertEquals(600, details!!.tracks.size)
            assertEquals((1..600).map { "h$it" }, details.tracks.map(Track::id))
            assertEquals(1, details.albums.size)
            assertEquals("huge", details.albums.single().id)
        }

    @Test
    fun D_LIB_32_album_credits_prefer_ordered_album_credits_then_deduplicated_track_credits() =
        runBlocking {
            album("credited", "Credited")
            album("fallback", "Fallback")
            album("empty", "Empty")
            artist("a", "A")
            artist("b", "B")
            artist("c", "C")
            albumArtist("credited", "b", 0)
            albumArtist("credited", "a", 1)
            track("one", albumId = "credited")
            trackArtist("one", "c")
            track("two", albumId = "fallback")
            track("three", albumId = "fallback")
            trackArtist("two", "a", 0)
            trackArtist("two", "b", 1)
            trackArtist("three", "a", 0)
            trackArtist("three", "c", 2)

            val albums = repository().allAlbums().associateBy(Album::id)
            assertEquals(listOf("b", "a"), albums.getValue("credited").artists.map { it.id })
            assertEquals(listOf("a", "b", "c"), albums.getValue("fallback").artists.map { it.id })
            assertEquals(emptyList<String>(), albums.getValue("empty").artists.map { it.id })
            assertEquals(
                listOf("credited", "empty", "fallback"),
                repository().allAlbums().map(Album::id),
            )
        }

    @Test
    fun D_LIB_32_entity_lists_use_stored_identity_and_sort_order() =
        runBlocking {
            artist("z", "Zebra")
            artist("a", "Ánh", "Anh")
            album("z", "The Zebra")
            album("a", "An Album")
            for (table in listOf("genres", "composers")) {
                db.execSQL("INSERT INTO $table (id,name,normalization_key) VALUES ('z','Zebra','z'),('a','Ambient','a')")
            }
            val repository = repository()
            assertEquals(listOf("a", "z"), repository.allArtists().map { it.id })
            assertEquals(listOf("An Album", "The Zebra"), repository.allAlbums().map { it.title })
            assertEquals(listOf("Ambient", "Zebra"), repository.allGenres().map { it.name })
            assertEquals(listOf("Ambient", "Zebra"), repository.allComposers().map { it.name })
        }

    @Test
    fun library_track_page_keeps_stored_sort_order_and_bounds() =
        runBlocking {
            track("c")
            track("a")
            track("b")
            val repository = repository()
            assertEquals(listOf("a", "b", "c"), repository.libraryTracks(0, 10).map(Track::id))
            assertEquals(listOf("b"), repository.libraryTracks(1, 1).map(Track::id))
            try {
                repository.libraryTracks(-1, 1)
                fail("negative offset must be rejected")
            } catch (expected: LibraryException) {
                assertEquals(LibraryError.InvalidSettings, expected.error)
            }
            try {
                repository.libraryTracks(0, 0)
                fail("zero limit must be rejected")
            } catch (expected: LibraryException) {
                assertEquals(LibraryError.InvalidSettings, expected.error)
            }
        }

    @Test
    fun D_LIB_33_partial_album_and_track_dates_are_preserved() =
        runBlocking {
            album("album", "Album", release = "2023-08", original = "1991")
            track("track", albumId = "album", release = "2026-01", original = "1998-06-15")
            val album = repository().allAlbums().single()
            assertEquals("2023-08", album.releaseDate)
            assertEquals("1991", album.originalDate)
            val track = repository().albumDetails("album")!!.tracks.single()
            assertEquals("2026-01", track.releaseDate)
            assertEquals("1998-06-15", track.originalDate)
            assertEquals("2023-08", track.albumReleaseDate)
            assertEquals("1991", track.albumOriginalDate)
        }

    @Test
    fun D_LIB_34_recently_added_uses_creation_order_limit_and_album_artwork() =
        runBlocking {
            album("album", "Album", artwork = "cover")
            for (index in 0..54) {
                track(
                    id = "t$index",
                    albumId = "album",
                    createdAt = String.format("20%02d-01-01T00:00:00Z", index),
                    artwork = "",
                )
            }
            val recent = repository().recentlyAdded(50)
            assertEquals(50, recent.size)
            assertEquals("t54", recent.first().id)
            assertEquals("t5", recent.last().id)
            assertEquals("Album", recent.first().albumTitle)
            assertEquals("cover", recent.first().artworkKey)
            assertEquals("t54", repository().recentlyAdded(1).single().id)
            // The raw stored reader keeps the track key blank; only the display
            // projection falls back to the album cover.
            val raw = repository().tracks(null).first { it.track.id == "t54" }
            assertEquals("", raw.track.artworkKey)
            assertEquals("cover", raw.album.artworkKey)
            try {
                repository().recentlyAdded(0)
                fail("limit 0 must be rejected")
            } catch (expected: LibraryException) {
                assertEquals(LibraryError.InvalidSettings, expected.error)
            }
            try {
                repository().recentlyAdded(501)
                fail("limit above 500 must be rejected")
            } catch (expected: LibraryException) {
                assertEquals(LibraryError.InvalidSettings, expected.error)
            }
        }

    @Test
    fun D_LIB_30_home_overview_orders_mixed_precision_timestamps() =
        runBlocking {
            track(
                id = "older",
                playCount = 1,
                updatedAt = "2026-01-01T12:00:00Z",
            )
            track(
                id = "newer",
                playCount = 1,
                updatedAt = "2026-01-01T12:00:00.001Z",
            )
            val overview = repository().homeOverview()
            // Mixed rows already on disk must compare by instant, not by text.
            assertEquals(listOf("newer", "older"), overview.recentlyPlayed.map(Track::id))
            assertEquals(listOf("older", "newer"), overview.leastListened.map(Track::id))
        }

    @Test
    fun D_LIB_34_recently_added_orders_mixed_precision_timestamps() =
        runBlocking {
            track(id = "older", createdAt = "2026-01-01T12:00:00Z")
            track(id = "newer", createdAt = "2026-01-01T12:00:00.001Z")
            assertEquals(listOf("newer", "older"), repository().recentlyAdded(10).map(Track::id))
        }

    @Test
    fun G_10_millisecond_timestamp_format_is_fixed_width_at_exact_seconds() {
        assertEquals("2026-01-01T12:00:00.000Z", LocalLibraryTimestamp.format(Instant.parse("2026-01-01T12:00:00Z")))
        assertEquals("2026-01-01T12:00:00.001Z", LocalLibraryTimestamp.format(Instant.parse("2026-01-01T12:00:00.001Z")))
        assertEquals("2026-01-01T12:00:00.000Z", LocalLibraryTimestamp.format(Instant.parse("2026-01-01T14:00:00+02:00")))
    }

    @Test
    fun G_10_real_scan_stores_the_fixed_width_timestamp() =
        runBlocking {
            val repository =
                LocalLibraryRepository(
                    storage.database,
                    timestamp = { LocalLibraryTimestamp.format(Instant.parse("2026-01-01T12:00:00Z")) },
                )
            val files = FakeLibraryFiles()
            val extractor = FakeExtractor()
            files.set("/Music/Stamp", listOf(ScanFile("/Music/Stamp/song.mp3", 1, 1)))
            extractor.rawArtists["/Music/Stamp/song.mp3"] = "Artist"
            val service =
                LibraryService(
                    repository = repository,
                    files = files,
                    extractor = extractor,
                    artwork = FakeArtwork(),
                    clock = TestLibraryClock(),
                    scheduling = ScanScheduling.None,
                    foregroundOwner = ForegroundScanOwner.Direct,
                )
            try {
                service.start()
                service.addFolder("/Music/Stamp")
                service.waitForSync()
            } finally {
                service.shutdown()
            }
            db.query("SELECT created_at FROM tracks WHERE path='/Music/Stamp/song.mp3'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("2026-01-01T12:00:00.000Z", cursor.getString(0))
            }
        }

    @Test
    fun G_10_recently_added_uses_local_first_seen_timestamps_from_the_real_scan() =
        runBlocking {
            var now = "2026-01-01T00:00:00Z"
            val repository = LocalLibraryRepository(storage.database, timestamp = { now })
            val files = FakeLibraryFiles()
            val extractor = FakeExtractor()
            files.set("/Music/A", listOf(ScanFile("/Music/A/old.mp3", 1, 9_999_999)))
            files.set("/Music/B", listOf(ScanFile("/Music/B/new.mp3", 1, 1)))
            extractor.rawArtists["/Music/A/old.mp3"] = "Artist"
            extractor.rawArtists["/Music/B/new.mp3"] = "Artist"
            val service =
                LibraryService(
                    repository = repository,
                    files = files,
                    extractor = extractor,
                    artwork = FakeArtwork(),
                    clock = TestLibraryClock(),
                    scheduling = ScanScheduling.None,
                    foregroundOwner = ForegroundScanOwner.Direct,
                )
            try {
                service.start()
                service.addFolder("/Music/A")
                service.waitForSync()
                now = "2026-02-01T00:00:00Z"
                service.addFolder("/Music/B")
                service.waitForSync()

                val recent = repository.recentlyAdded(10)
                assertEquals(listOf("/Music/B/new.mp3", "/Music/A/old.mp3"), recent.map(Track::path))
                assertNotNull(recent.first().dateAdded)
                assertNotNull(recent.last().dateAdded)
                assertTrue(recent.first().dateAdded!! > recent.last().dateAdded!!)
                assertEquals(
                    "Artist",
                    recent
                        .first()
                        .artists
                        .single()
                        .name,
                )
            } finally {
                service.shutdown()
            }
        }
}
