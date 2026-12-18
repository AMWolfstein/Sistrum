package com.amwolfstein.sistrum.parity.browse

import android.app.Application
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.listening.LocalListeningRepository
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.scan.LibrarySnapshot
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.parity.support.awaitConditionSuspend
import com.amwolfstein.sistrum.player.PlaybackController
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.ui.screens.AlbumColumn
import com.amwolfstein.sistrum.ui.screens.AlbumDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.ArtistDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.ComposerDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.GenreDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.LibraryAlbumsViewModel
import com.amwolfstein.sistrum.ui.screens.LibraryArtistsViewModel
import com.amwolfstein.sistrum.ui.screens.LibraryComposersViewModel
import com.amwolfstein.sistrum.ui.screens.LibraryDisplayPreferences
import com.amwolfstein.sistrum.ui.screens.LibraryGenresViewModel
import com.amwolfstein.sistrum.ui.screens.LibraryTracksViewModel
import com.amwolfstein.sistrum.ui.screens.LocalDetailSnapshots
import com.amwolfstein.sistrum.ui.screens.SortOrder
import com.amwolfstein.sistrum.ui.screens.TrackColumn
import com.amwolfstein.sistrum.ui.screens.TrackSortOption
import com.amwolfstein.sistrum.ui.screens.albumDetailsUiStateFor
import com.amwolfstein.sistrum.ui.screens.artistDetailsUiStateFor
import com.amwolfstein.sistrum.ui.screens.composerDetailsUiStateFor
import com.amwolfstein.sistrum.ui.screens.genreDetailsUiStateFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** The T020 screens' view models over a real local database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class LibraryScreensViewModelParityTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var library: LocalLibraryRepository
    private lateinit var db: SupportSQLiteDatabase
    private lateinit var snapshots: LocalDetailSnapshots
    private lateinit var preferences: LibraryDisplayPreferences
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val playback = PlaybackController(RuntimeEnvironment.getApplication()) { null }

    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-screens-${System.nanoTime()}").apply { mkdirs() }
        storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, false, Dispatchers.IO)
        runBlocking { storage.start() }
        db = storage.database.openHelper.writableDatabase
        library = LocalLibraryRepository(storage.database)
        snapshots =
            LocalDetailSnapshots(
                library,
                DiskArtworkCache(File(root, "artwork"), Dispatchers.IO),
                MutableStateFlow(LibrarySnapshot()),
            )
        val store = PreferenceDataStoreFactory.create(scope = storeScope) { File(root, "display.preferences_pb") }
        preferences = LibraryDisplayPreferences(store)
    }

    @After
    fun tearDown() {
        scope.cancel()
        storeScope.cancel()
        storage.close()
        root.deleteRecursively()
    }

    @Test
    fun U_HOME_01_U_HOME_02_home_carousels_come_from_the_local_play_signals() =
        runBlocking {
            val once = add("Once")
            val often = add("Often")
            val never = add("Never")
            db.execSQL("UPDATE tracks SET play_count=1, updated_at='2026-05-01T00:00:00Z' WHERE id=?", arrayOf(once))
            db.execSQL("UPDATE tracks SET play_count=7, updated_at='2026-04-01T00:00:00Z' WHERE id=?", arrayOf(often))
            val viewModel = tracksViewModel()
            val home = viewModel.homeUiState.collected()

            await { home.value.isLoaded }
            assertEquals(listOf(once, often), home.value.keepListeningTracks.map { it.id })
            assertEquals(listOf(often, once), home.value.mostPlayedTracks.map { it.id })
            assertEquals(
                never,
                home.value.forgottenTracks
                    .first()
                    .id,
            )
            assertEquals(false, home.value.failed)
        }

    @Test
    fun U_HOME_02_rankings_follow_a_play_counted_while_home_is_open() =
        runBlocking {
            val once = add("Once")
            val never = add("Never")
            db.execSQL("UPDATE tracks SET play_count=1, updated_at='2026-05-01T00:00:00Z' WHERE id=?", arrayOf(once))
            val home = tracksViewModel().homeUiState.collected()
            await { home.value.isLoaded }
            assertEquals(listOf(once), home.value.keepListeningTracks.map { it.id })
            // The write the recorder makes when a play counts, with Home still subscribed.
            val listening = LocalListeningRepository(storage.database, sourceDeviceId = { "phone" })

            listening.incrementPlayCount(never)
            await { home.value.keepListeningTracks.map { it.id } == listOf(never, once) }
            listening.incrementPlayCount(never)
            await { home.value.mostPlayedTracks.map { it.id } == listOf(never, once) }
        }

    /**
     * Baseline method name retained: Recently Added was dropped by user decision, so this
     * checks the Library view model exposes no recently-added slice and Tracks keeps all songs.
     */
    @Test
    fun U_HOME_05_recently_added_lists_the_newest_fifty_local_tracks() =
        runBlocking {
            val ids = (1..52).map { add("Song $it") }
            ids.forEachIndexed { index, id ->
                db.execSQL(
                    "UPDATE tracks SET created_at=? WHERE id=?",
                    arrayOf("2026-01-01T00:00:%02dZ".format(index), id),
                )
            }
            val state = tracksViewModel().uiState.collected()

            await { state.value.tracks.size == 52 }
            assertEquals(
                ids.toSet(),
                state.value.tracks
                    .map { it.id }
                    .toSet(),
            )
        }

    /**
     * Baseline method name retained: the desktop column table UI was dropped by user decision.
     * This checks Android Tracks still sorts by its sort option and order, filters by visible
     * labels, and keeps its display preferences across view models.
     */
    @Test
    fun U_LIB_10_U_LIB_11_tracks_sort_filter_and_columns_persist_across_view_models() =
        runBlocking {
            add("Bravo", artist = "Zed")
            add("Alpha", artist = "Yan")
            add("Charlie", artist = "Xia")
            val viewModel = tracksViewModel()
            val state = viewModel.uiState.collected()
            await { state.value.tracks.size == 3 }
            // The Android library starts sorted by name and keeps its sort menu state.
            assertEquals(listOf("Alpha", "Bravo", "Charlie"), state.value.tracks.map { it.title })
            assertEquals(TrackSortOption.Name, state.value.sortOption)
            assertEquals(SortOrder.Ascending, state.value.sortOrder)

            viewModel.toggleSortOrder()
            await { state.value.sortOrder == SortOrder.Descending }
            assertEquals(listOf("Charlie", "Bravo", "Alpha"), state.value.tracks.map { it.title })
            viewModel.setSortOption(TrackSortOption.Artist)
            await { state.value.sortOption == TrackSortOption.Artist }
            assertEquals(listOf("Bravo", "Alpha", "Charlie"), state.value.tracks.map { it.title })

            viewModel.toggleColumn(TrackColumn.Genre)
            await { TrackColumn.Genre in state.value.table.visible }
            viewModel.moveColumn(TrackColumn.Genre, TrackColumn.Artist)
            await { state.value.table.columns[2] == TrackColumn.Genre }
            viewModel.resizeColumn(TrackColumn.Genre, 200f)
            await { state.value.table.widths[TrackColumn.Genre] == 200f }

            val reopened = tracksViewModel().uiState.collected()
            await { reopened.value.tracks.size == 3 }
            assertEquals(state.value.table, reopened.value.table)
            assertEquals(TrackSortOption.Artist, reopened.value.sortOption)
            assertEquals(SortOrder.Descending, reopened.value.sortOrder)
            assertEquals(listOf("Bravo", "Alpha", "Charlie"), reopened.value.tracks.map { it.title })

            viewModel.setFilterQuery("yan")
            await { state.value.tracks.size == 1 }
            assertEquals(
                "Alpha",
                state.value.tracks
                    .single()
                    .title,
            )
        }

    /**
     * The Android albums menu keeps list/grid layout and sorting; desktop column toggles and
     * Compact Mode are dropped. This also checks the retained display preferences round-trip.
     */
    @Test
    fun U_LIB_01_U_LIB_02_albums_browse_sort_and_keep_their_list_options() =
        runBlocking {
            add("One", album = "Beta")
            add("Two", album = "Alpha")
            val viewModel = LibraryAlbumsViewModel(snapshots, playback, preferences)
            val state = viewModel.uiState.collected()
            await { state.value.albums.size == 2 }
            assertEquals(listOf("Alpha", "Beta"), state.value.albums.map { it.title })

            viewModel.sortByColumn(AlbumColumn.Title)
            await {
                state.value.albums
                    .firstOrNull()
                    ?.title == "Beta"
            }
            viewModel.toggleColumn(AlbumColumn.DateAdded)
            viewModel.toggleCompact()
            await { state.value.table.compact && AlbumColumn.DateAdded in state.value.table.visible }
            viewModel.setFilterQuery("alp")
            await { state.value.albums.size == 1 }
        }

    @Test
    fun U_LIB_05_U_LIB_08_U_LIB_09_artists_genres_and_composers_are_read_locally() =
        runBlocking {
            add("One", artist = "Singer", genre = "Jazz", composer = "Writer")
            val artists = LibraryArtistsViewModel(snapshots, preferences.artistSort).uiState.collected()
            val genres = LibraryGenresViewModel(snapshots, preferences.genreSort).uiState.collected()
            val composers = LibraryComposersViewModel(snapshots, preferences.composerSort).uiState.collected()

            await { artists.value.artists.isNotEmpty() && genres.value.genres.isNotEmpty() && composers.value.composers.isNotEmpty() }
            assertEquals(listOf("Singer"), artists.value.artists.map { it.name })
            assertEquals(listOf("Jazz"), genres.value.genres.map { it.name })
            assertEquals(listOf("Writer"), composers.value.composers.map { it.name })
        }

    @Test
    fun U_LIB_03_U_LIB_04_G_23_album_detail_has_credits_date_copyright_and_disc_order() =
        runBlocking {
            val second = add("Second disc", album = "Double", albumArtist = "Curator", disc = 2, number = 1)
            val b = add("First disc B", album = "Double", albumArtist = "Curator", disc = 1, number = 2)
            val a = add("First disc A", album = "Double", albumArtist = "Curator", disc = 1, number = 1)
            db.execSQL("UPDATE albums SET copyright='(C) 1991 Label', release_date='2023-08', original_date='1991'")
            val viewModel = AlbumDetailsViewModel(snapshots, playback)
            val state = viewModel.uiState.collected()
            await { state.value.albums.isNotEmpty() }
            val albumId =
                state.value.albums
                    .single()
                    .id
            val page = albumDetailsUiStateFor(state.value, albumId)

            assertEquals(listOf(a, b, second), page.tracks.map { it.id })
            val album = requireNotNull(page.album)
            assertEquals("Curator", album.artist)
            assertEquals("(C) 1991 Label", album.copyright)
            assertEquals("2023-08", album.releaseDate)
            assertEquals("1991", album.originalDate)
            assertEquals(2023, album.year)
            assertNull(albumDetailsUiStateFor(state.value, "missing").album)
        }

    @Test
    fun U_LIB_06_U_LIB_08_U_LIB_09_detail_pages_group_local_albums_and_keep_loose_tracks() =
        runBlocking {
            add("One", artist = "Singer", album = "Record", composer = "Writer", genre = "Folk")
            add("Loose", artist = "Singer", album = "", composer = "Writer", genre = "Folk")
            val artists = ArtistDetailsViewModel(snapshots, playback).uiState.collected()
            val composers = ComposerDetailsViewModel(snapshots, playback).uiState.collected()
            val genreViewModel = GenreDetailsViewModel(snapshots, playback)
            val genres = genreViewModel.uiState.collected()
            await { artists.value.tracks.size == 2 && composers.value.tracks.size == 2 && genres.value.tracks.size == 2 }
            val genreId =
                db.query("SELECT id FROM genres WHERE name='Folk'").use {
                    check(it.moveToFirst())
                    it.getString(0)
                }
            val genre = genreDetailsUiStateFor(genres.value, genreId)
            assertEquals(listOf("Record"), genre.albums.map { it.title })
            assertEquals(listOf("One", "Loose"), genre.tracks.map { it.title })
            assertEquals(listOf("Loose"), genre.albumlessTracks.map { it.title })

            val artist = artistDetailsUiStateFor(artists.value, Md5Ids.artist(db, "Singer"))
            assertEquals(listOf("Record"), artist.albums.map { it.title })
            assertEquals(listOf("One", "Loose"), artist.tracks.map { it.title })
            val composer = composerDetailsUiStateFor(composers.value, Md5Ids.composer(db, "Writer"))
            assertEquals(listOf("Record"), composer.albums.map { it.title })
            assertEquals(listOf("One", "Loose"), composer.tracks.map { it.title })
        }

    private object Md5Ids {
        fun artist(
            db: SupportSQLiteDatabase,
            name: String,
        ) = id(db, "artists", name)

        fun composer(
            db: SupportSQLiteDatabase,
            name: String,
        ) = id(db, "composers", name)

        private fun id(
            db: SupportSQLiteDatabase,
            table: String,
            name: String,
        ): String =
            db.query("SELECT id FROM $table WHERE name=?", arrayOf<Any?>(name)).use {
                check(it.moveToFirst())
                it.getString(0)
            }
    }

    private fun tracksViewModel() = LibraryTracksViewModel(snapshots, playback, preferences)

    @Test
    fun U_LIB_06_U_LIB_08_U_LIB_09_a_tapped_row_queues_only_its_album_group() =
        runBlocking {
            fun names(
                title: String,
                album: String,
                number: Int,
            ) = runBlocking {
                add(title, artist = "Singer", album = album, composer = "Writer", genre = "Folk", number = number)
            }
            val first = listOf(names("A1", "First", 1), names("A2", "First", 2))
            val second = listOf(names("B1", "Second", 1), names("B2", "Second", 2))
            val loose = listOf(names("Loose", "", 0))
            val artists = ArtistDetailsViewModel(snapshots, playback)
            val genres = GenreDetailsViewModel(snapshots, playback)
            val composers = ComposerDetailsViewModel(snapshots, playback)
            val artistState = artists.uiState.collected()
            val genreState = genres.uiState.collected()
            val composerState = composers.uiState.collected()
            await {
                artistState.value.tracks.size == 5 && genreState.value.tracks.size == 5 &&
                    composerState.value.tracks.size == 5
            }

            fun id(
                table: String,
                name: String,
            ) = db.query("SELECT id FROM $table WHERE name=?", arrayOf<Any?>(name)).use {
                check(it.moveToFirst())
                it.getString(0)
            }
            val started = shadowOf(RuntimeEnvironment.getApplication())

            fun queued(): List<String>? {
                val intent = started.nextStartedService ?: return null
                return intent.getStringArrayExtra(PlaybackService.TrackIdsExtra)?.toList()
            }
            val pages: List<(String) -> Unit> =
                listOf(
                    { artists.playTrack(id("artists", "Singer"), it) },
                    { genres.playTrack(id("genres", "Folk"), it) },
                    { composers.playTrack(id("composers", "Writer"), it) },
                )
            for (tap in pages) {
                for ((tapped, group) in listOf(first[1] to first, second[0] to second, loose[0] to loose)) {
                    tap(tapped)
                    assertEquals(group, queued())
                }
            }
        }

    /**
     * Baseline method name retained: Android keeps the saved sort option and order through
     * its sort menu; there is no desktop third-click cleared state.
     */
    @Test
    fun U_LIB_11_the_previous_track_sort_opens_once_and_a_cleared_sort_stays_cleared() =
        runBlocking {
            val store = PreferenceDataStoreFactory.create(scope = storeScope) { File(root, "previous.preferences_pb") }
            store.edit {
                it[stringPreferencesKey("track_sort_option")] = "Name"
                it[booleanPreferencesKey("track_sort_descending")] = true
            }
            val first = add("Alpha")
            val second = add("Bravo")

            fun open() = LibraryTracksViewModel(snapshots, playback, LibraryDisplayPreferences(store)).uiState.collected()

            val upgraded = open()
            await { upgraded.value.tracks.map { it.id } == listOf(second, first) }
            assertEquals(TrackSortOption.Name, upgraded.value.sortOption)
            assertEquals(SortOrder.Descending, upgraded.value.sortOrder)
            assertEquals(TrackColumn.Title, upgraded.value.table.sort)

            LibraryTracksViewModel(snapshots, playback, LibraryDisplayPreferences(store)).toggleSortOrder()
            await { upgraded.value.sortOrder == SortOrder.Ascending }
            val reopened = open()
            await { reopened.value.isLoaded && reopened.value.tracks.size == 2 }
            assertEquals(SortOrder.Ascending, reopened.value.sortOrder)
            assertEquals(listOf(first, second), reopened.value.tracks.map { it.id })
        }

    @Test
    fun U_LIB_01_U_LIB_10_D_PLAY_01_header_play_and_shuffle_hand_the_service_more_than_a_thousand() =
        runBlocking {
            add("Track 0000", album = "Long")
            repeat(1_199) { add("Track %04d".format(it + 1), album = "Long", number = it + 1) }
            val started = shadowOf(RuntimeEnvironment.getApplication())
            val tracks = tracksViewModel()
            val albums = LibraryAlbumsViewModel(snapshots, playback, preferences)
            val trackState = tracks.uiState.collected()
            val albumState = albums.uiState.collected()
            await { trackState.value.tracks.size == 1_200 && albumState.value.tracks.size == 1_200 }

            for (play in listOf<(Boolean) -> Unit>(tracks::playAll, albums::playAll)) {
                for (shuffle in listOf(false, true)) {
                    play(shuffle)
                    // Albums are grouped off the UI thread, so the request arrives a little later.
                    var intent: android.content.Intent? = null
                    await {
                        intent = intent ?: started.nextStartedService
                        intent != null
                    }
                    val ids = checkNotNull(intent!!.getStringArrayExtra(PlaybackService.TrackIdsExtra))
                    assertEquals(1_200, ids.distinct().size)
                }
            }
        }

    private fun <T> StateFlow<T>.collected(): StateFlow<T> = also { flow -> scope.launch { flow.collect {} } }

    private suspend fun await(condition: () -> Boolean) =
        awaitConditionSuspend(
            timeoutMs = 15_000,
            message = "condition did not become true",
            pumpMain = true,
            pollMs = 10,
            condition = condition,
        )

    private suspend fun add(
        title: String,
        artist: String = "Artist",
        album: String = "Album",
        albumArtist: String = "",
        genre: String = "",
        composer: String = "",
        disc: Int = 0,
        number: Int = 0,
    ): String {
        val value =
            LibraryPolicy.build(
                MetadataRead(
                    track =
                        Track(
                            path = "/Music/$title.flac",
                            title = title,
                            rawArtistNames = artist,
                            rawAlbumArtistNames = albumArtist,
                            rawGenreNames = genre,
                            rawComposerNames = composer,
                            mtime = 1,
                            trackNumber = number,
                            discNumber = disc,
                        ),
                    album = Album(title = album),
                ),
                LibrarySettings(),
                Md5LibraryIdentity::id,
            )
        library.persist(value)
        return value.track.id
    }
}
