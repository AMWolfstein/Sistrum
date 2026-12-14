package me.misa198.airmedy.parity.browse

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasAnyAncestor
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.misa198.airmedy.R
import me.misa198.airmedy.domain.Album
import me.misa198.airmedy.domain.LibraryPolicy
import me.misa198.airmedy.domain.LibrarySettings
import me.misa198.airmedy.domain.MetadataRead
import me.misa198.airmedy.domain.Track
import me.misa198.airmedy.library.Md5LibraryIdentity
import me.misa198.airmedy.library.metadata.DiskArtworkCache
import me.misa198.airmedy.library.scan.LibrarySnapshot
import me.misa198.airmedy.library.storage.AirmedyStorage
import me.misa198.airmedy.library.storage.LocalLibraryRepository
import me.misa198.airmedy.player.MaxCommandTracks
import me.misa198.airmedy.player.PlaybackController
import me.misa198.airmedy.player.PlaybackService
import me.misa198.airmedy.settings.ThemeMode
import me.misa198.airmedy.ui.components.AnchoredPopupMenuHost
import me.misa198.airmedy.ui.components.TrackContextBottomSheetRequest
import me.misa198.airmedy.ui.screens.AlbumDetailsContent
import me.misa198.airmedy.ui.screens.albumDetailsUiStateFor
import me.misa198.airmedy.ui.screens.AlbumDetailsViewModel
import me.misa198.airmedy.ui.screens.ArtistDetailsContent
import me.misa198.airmedy.ui.screens.ArtistDetailsViewModel
import me.misa198.airmedy.ui.screens.ComposerDetailsViewModel
import me.misa198.airmedy.ui.screens.GenreDetailsViewModel
import me.misa198.airmedy.ui.screens.LibraryAlbumsContent
import me.misa198.airmedy.ui.screens.LibraryAlbumsViewModel
import me.misa198.airmedy.ui.screens.LibraryArtistsContent
import me.misa198.airmedy.ui.screens.LibraryArtistsViewModel
import me.misa198.airmedy.ui.screens.LibraryComposersContent
import me.misa198.airmedy.ui.screens.LibraryComposersViewModel
import me.misa198.airmedy.ui.screens.LibraryDisplayPreferences
import me.misa198.airmedy.ui.screens.LibraryGenresContent
import me.misa198.airmedy.ui.screens.LibraryGenresViewModel
import me.misa198.airmedy.ui.screens.LibraryTracksContent
import me.misa198.airmedy.ui.screens.LibraryTracksViewModel
import me.misa198.airmedy.ui.screens.LocalDetailSnapshots
import me.misa198.airmedy.ui.screens.TrackColumn
import me.misa198.airmedy.ui.screens.artistDetailsUiStateFor
import me.misa198.airmedy.ui.screens.composerDetailsUiStateFor
import me.misa198.airmedy.ui.screens.genreDetailsUiStateFor
import me.misa198.airmedy.ui.theme.AirmedyTheme
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The library browsers over a real local database, with no detail page ever opened. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE, qualifiers = "w900dp-h1600dp")
class LibraryBrowserActionsParityTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var root: File
    private lateinit var storage: AirmedyStorage
    private lateinit var library: LocalLibraryRepository
    private lateinit var db: SupportSQLiteDatabase
    private lateinit var snapshots: LocalDetailSnapshots
    private lateinit var preferences: LibraryDisplayPreferences
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var storeJob: Job = SupervisorJob()
    private val playback = PlaybackController(RuntimeEnvironment.getApplication()) { null }
    private val started = shadowOf(RuntimeEnvironment.getApplication())

    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "airmedy-browsers-${System.nanoTime()}").apply { mkdirs() }
        storage = AirmedyStorage(RuntimeEnvironment.getApplication(), root, false, Dispatchers.IO)
        runBlocking { storage.start() }
        db = storage.database.openHelper.writableDatabase
        library = LocalLibraryRepository(storage.database)
        snapshots = LocalDetailSnapshots(
            library,
            DiskArtworkCache(File(root, "artwork"), Dispatchers.IO),
            MutableStateFlow(LibrarySnapshot()),
        )
        preferences = openPreferences()
    }

    @After
    fun tearDown() {
        scope.cancel()
        storeJob.cancel()
        storage.close()
        root.deleteRecursively()
    }

    @Test
    fun U_LIB_01_U_LIB_04_U_LIB_05_album_menu_plays_and_shuffles_on_the_first_visit() = runBlocking {
        add("One", album = "Record", number = 1)
        val albums = LibraryAlbumsViewModel(snapshots, playback, preferences)
        // Never subscribed, as when the album page has not been opened yet.
        val details = AlbumDetailsViewModel(snapshots, playback)
        show {
            val state by albums.uiState.collectAsState()
            LibraryAlbumsContent(uiState = state, onAlbumPlay = details::play)
        }
        val albumId = id("albums", "title", "Record")

        for ((label, shuffled) in listOf(R.string.player_play to false, R.string.player_shuffle to true)) {
            longPress("Record")
            choose(label)
            val intent = checkNotNull(started.nextStartedService) { "the menu choice was ignored" }
            assertEquals(PlaybackService.ActionPlayAlbum, intent.action)
            assertEquals(albumId, intent.getStringExtra(PlaybackService.AlbumIdExtra))
            assertEquals(shuffled, intent.getBooleanExtra(PlaybackService.ShuffledExtra, false))
        }
    }

    @Test
    fun U_LIB_06_U_LIB_08_U_LIB_09_browser_menus_act_on_the_tracks_on_the_first_visit() = runBlocking {
        val first = add("One", artist = "Singer", composer = "Writer", genre = "Folk", number = 1)
        val second = add("Two", artist = "Singer", composer = "Writer", genre = "Folk", number = 2)
        val artists = LibraryArtistsViewModel(snapshots, preferences.artistSort)
        val genres = LibraryGenresViewModel(snapshots, preferences.genreSort)
        val composers = LibraryComposersViewModel(snapshots, preferences.composerSort)
        val artistDetails = ArtistDetailsViewModel(snapshots, playback)
        val genreDetails = GenreDetailsViewModel(snapshots, playback)
        val composerDetails = ComposerDetailsViewModel(snapshots, playback)
        val page = mutableStateOf(0)
        val next = mutableListOf<List<String>>()
        val queued = mutableListOf<List<String>>()
        val playlist = mutableListOf<List<String>>()
        val sheet: (TrackContextBottomSheetRequest) -> Unit = {
            playlist += (it as TrackContextBottomSheetRequest.Playlist).trackIds
        }
        show {
            when (page.value) {
                0 -> {
                    val state by artists.uiState.collectAsState()
                    LibraryArtistsContent(
                        uiState = state,
                        orderedTrackIdsForArtist = artistDetails::orderedTrackIds,
                        onArtistPlayNext = { next += it },
                        onArtistAddToQueue = { queued += it },
                        onTrackContextBottomSheet = sheet,
                    )
                }
                1 -> {
                    val state by genres.uiState.collectAsState()
                    LibraryGenresContent(
                        uiState = state,
                        orderedTrackIdsForGenre = genreDetails::orderedTrackIds,
                        onGenrePlayNext = { next += it },
                        onGenreAddToQueue = { queued += it },
                        onTrackContextBottomSheet = sheet,
                    )
                }
                else -> {
                    val state by composers.uiState.collectAsState()
                    LibraryComposersContent(
                        uiState = state,
                        orderedTrackIdsForComposer = composerDetails::orderedTrackIds,
                        onComposerPlayNext = { next += it },
                        onComposerAddToQueue = { queued += it },
                        onTrackContextBottomSheet = sheet,
                    )
                }
            }
        }

        listOf("Singer", "Folk", "Writer").forEachIndexed { index, name ->
            compose.runOnIdle { page.value = index }
            for (label in listOf(
                R.string.track_context_play_next,
                R.string.track_context_add_to_queue,
                R.string.track_context_add_to_playlist,
            )) {
                longPress(name)
                choose(label)
            }
        }

        compose.runOnIdle {
            val all = List(3) { listOf(first, second) }
            assertEquals(all, next)
            assertEquals(all, queued)
            assertEquals(all, playlist)
        }
    }

    @Test
    fun U_LIB_06_U_LIB_08_U_LIB_09_entity_pages_and_queues_follow_the_desktop_album_order() = runBlocking {
        fun song(title: String, album: String, number: Int, disc: Int = 0) = runBlocking {
            add(title, artist = "Singer", album = album, composer = "Writer", genre = "Folk", disc = disc, number = number)
        }
        // Names and years disagree: Alpha is the oldest, Undated has no year.
        val old = song("Old", "Alpha", 1)
        val zulu = song("Zulu song", "Zulu", 1)
        val third = song("Third", "Beta", 3, disc = 1)
        // No disc number counts as disc 1.
        val second = song("Second", "Beta", 2)
        val lastDisc = song("Encore", "Beta", 1, disc = 2)
        val first = song("First", "Beta", 1, disc = 1)
        val undated = song("Undated song", "Aardvark", 1)
        val loose = song("Loose", "", 0)
        for ((album, date) in listOf("Alpha" to "2001", "Zulu" to "2020-01-01", "Beta" to "2020-06", "Aardvark" to "")) {
            db.execSQL("UPDATE albums SET release_date=? WHERE title=?", arrayOf(date, album))
        }
        val expected = listOf(first, second, third, lastDisc, zulu, old, undated, loose)
        val albumOrder = listOf("Beta", "Zulu", "Alpha", "Aardvark")
        val artists = ArtistDetailsViewModel(snapshots, playback)
        val genres = GenreDetailsViewModel(snapshots, playback)
        val composers = ComposerDetailsViewModel(snapshots, playback)
        val singer = id("artists", "name", "Singer")
        val folk = id("genres", "name", "Folk")
        val writer = id("composers", "name", "Writer")

        // The browser menu queue, read before any page has loaded.
        assertEquals(expected, artists.orderedTrackIds(singer))
        assertEquals(expected, genres.orderedTrackIds(folk))
        assertEquals(expected, composers.orderedTrackIds(writer))

        val artistState = artists.uiState.collected()
        val genreState = genres.uiState.collected()
        val composerState = composers.uiState.collected()
        await {
            artistState.value.tracks.size == 8 && genreState.value.tracks.size == 8 &&
                composerState.value.tracks.size == 8
        }
        val artist = artistDetailsUiStateFor(artistState.value, singer)
        val genre = genreDetailsUiStateFor(genreState.value, folk)
        val composer = composerDetailsUiStateFor(composerState.value, writer)
        for (albums in listOf(artist.albums, genre.albums, composer.albums)) {
            assertEquals(albumOrder, albums.map { it.title })
        }
        for (tracks in listOf(artist.tracks, genre.tracks, composer.tracks)) {
            assertEquals(expected, tracks.map { it.id })
        }
        // Header Play of each page hands the player the same order.
        for (play in listOf({ artists.play(singer, false) }, { genres.play(folk, false) }, { composers.play(writer, false) })) {
            play()
            val intent = checkNotNull(started.nextStartedService)
            assertArrayEquals(expected.toTypedArray(), intent.getStringArrayExtra(PlaybackService.TrackIdsExtra))
        }

        show { ArtistDetailsContent(uiState = artist, listState = rememberLazyListState()) }
        val tops = albumOrder.map { compose.onNodeWithText(it).getUnclippedBoundsInRoot().top.value }
        assertEquals(tops.sorted(), tops)
    }

    @Test
    fun U_LIB_01_D_PLAY_01_albums_header_play_leaves_the_ui_thread_free_on_a_large_library() = runBlocking {
        val perAlbum = 8
        val albumCount = MaxCommandTracks / perAlbum + 25
        val seed = add("Seed", album = "Seed album")
        val seedAlbum = id("albums", "title", "Seed album")
        clone("albums", seedAlbum, albumCount, mapOf(
            "id" to "'album-' || n.i",
            "title" to "printf('Album %04d', n.i)",
            "sort_title" to "printf('Album %04d', n.i)",
            "normalization_key" to "'key-' || n.i",
        ))
        // Stored backwards, so only the track number gives the album order.
        clone("tracks", seed, albumCount * perAlbum, mapOf(
            "id" to "printf('t-%04d-%d', (n.i - 1) / $perAlbum + 1, $perAlbum - (n.i - 1) % $perAlbum)",
            "path" to "'/Music/' || n.i",
            "album_id" to "'album-' || ((n.i - 1) / $perAlbum + 1)",
            "track_number" to "$perAlbum - (n.i - 1) % $perAlbum",
        ))
        db.execSQL("DELETE FROM tracks WHERE id=?", arrayOf(seed))
        db.execSQL("DELETE FROM albums WHERE id=?", arrayOf(seedAlbum))
        val albums = LibraryAlbumsViewModel(snapshots, playback, preferences)
        val state = albums.uiState.collected()
        await { state.value.tracks.size == albumCount * perAlbum && state.value.albums.size == albumCount }
        val visible = (1..albumCount).flatMap { album -> (1..perAlbum).map { "t-%04d-%d".format(album, it) } }

        albums.playAll(false)

        // Grouping and sorting run elsewhere, so nothing has started inside the tap.
        assertNull(started.nextStartedService)
        var ids: Array<String>? = null
        await { ids = ids ?: started.nextStartedService?.getStringArrayExtra(PlaybackService.TrackIdsExtra); ids != null }
        assertEquals(visible.take(MaxCommandTracks), ids?.toList())
    }

    @Test
    fun G_22_U_LIB_11_the_number_column_resizes_in_place_and_keeps_its_width() = runBlocking {
        add("Only", number = 1)
        val tracks = LibraryTracksViewModel(snapshots, playback, preferences)
        val shown = mutableStateOf(tracks)
        show {
            val viewModel = shown.value
            val state by viewModel.uiState.collectAsState()
            LibraryTracksContent(uiState = state, onTrackClick = {}, onResizeColumn = viewModel::resizeColumn)
        }
        fun bounds(column: String) = compose.onNodeWithTag("column-header-$column").getUnclippedBoundsInRoot()
        fun width() = bounds("Number").let { it.right - it.left }
        fun assertRowFollowsHeader() {
            // The number cell pads its text by 12 dp on each side.
            val cell = compose.onNodeWithText("1", useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertEquals(bounds("Number").left.value, (cell.left - 12.dp).value, 1f)
            assertEquals(bounds("Title").left.value, (cell.right + 12.dp).value, 1f)
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Only").fetchSemanticsNodes().isNotEmpty() }
        val before = width()
        val left = bounds("Number").left
        assertRowFollowsHeader()

        compose.onNodeWithTag("column-resize-Number", useUnmergedTree = true).performTouchInput {
            swipe(center, Offset(center.x + 90f, center.y), durationMillis = 300)
        }

        compose.waitUntil(10_000) { width() > before + 20.dp }
        val resized = width()
        assertEquals(left, bounds("Number").left)
        assertTrue(bounds("Title").left >= bounds("Number").right - 1.dp)
        assertRowFollowsHeader()

        // A new store over the same file, as after the app is started again.
        await { File(root, "display.preferences_pb").length() > 0 }
        storeJob.cancelAndJoin()
        val reopened = LibraryTracksViewModel(snapshots, playback, openPreferences())
        val reopenedState = reopened.uiState.collected()
        await { TrackColumn.Number in reopenedState.value.table.widths }
        compose.runOnIdle { shown.value = reopened }
        compose.waitUntil(10_000) { (width() - resized).value in -1f..1f }
        assertRowFollowsHeader()
    }

    @Test
    fun U_LIB_03_U_LIB_04_album_page_and_menus_follow_the_playback_order() = runBlocking {
        // Untagged and repeated numbers, added out of order.
        val encore = add("Encore", album = "Record", disc = 2, number = 1)
        val two = add("Second", album = "Record", number = 2)
        val bravo = add("Bravo", album = "Record", number = 1)
        val lead = add("Lead", album = "Record", disc = 1, number = 1)
        val alpha = add("Alpha", album = "Record", number = 1)
        val intro = add("Intro", album = "Record")
        val expected = listOf(intro, alpha, bravo, two, lead, encore)
        val albumId = id("albums", "title", "Record")
        assertEquals(expected, library.albumPlaybackTracks(albumId).map { it.id })
        val albums = LibraryAlbumsViewModel(snapshots, playback, preferences)
        val details = AlbumDetailsViewModel(snapshots, playback)
        val albumsState = albums.uiState.collected()
        val detailsState = details.uiState.collected()
        await { detailsState.value.tracks.size == 6 && albumsState.value.tracks.size == 6 }
        val page = mutableStateOf(0)
        val next = mutableListOf<List<String>>()
        val queued = mutableListOf<List<String>>()
        show {
            if (page.value == 0) {
                val state by albums.uiState.collectAsState()
                LibraryAlbumsContent(uiState = state, onAlbumPlayNext = { next += it }, onAlbumAddToQueue = { queued += it })
            } else {
                AlbumDetailsContent(
                    uiState = albumDetailsUiStateFor(detailsState.value, albumId),
                    onPlayDisplayed = details::playDisplayed,
                    onAlbumPlayNext = { next += it },
                    onAlbumAddToQueue = { queued += it },
                )
            }
        }
        for (label in listOf(R.string.track_context_play_next, R.string.track_context_add_to_queue)) {
            longPress("Record")
            choose(label)
        }

        compose.runOnIdle { page.value = 1 }
        val tops = listOf("Intro", "Alpha", "Bravo", "Second", "Lead", "Encore")
            .map { compose.onNodeWithText(it).getUnclippedBoundsInRoot().top.value }
        assertEquals(tops.sorted(), tops)
        compose.onNodeWithContentDescription(text(R.string.player_play)).performClick()
        compose.waitForIdle()
        assertArrayEquals(
            expected.toTypedArray(),
            checkNotNull(started.nextStartedService).getStringArrayExtra(PlaybackService.TrackIdsExtra),
        )
        for (label in listOf(R.string.track_context_play_next, R.string.track_context_add_to_queue)) {
            compose.onNodeWithContentDescription(text(R.string.album_row_more_options)).performClick()
            choose(label)
        }
        compose.runOnIdle {
            assertEquals(List(2) { expected }, next)
            assertEquals(List(2) { expected }, queued)
        }
    }

    @Test
    fun G_22_U_LIB_03_album_detail_columns_move_with_their_cells() = runBlocking {
        add("Only", artist = "Singer", album = "Record", number = 1)
        db.execSQL("UPDATE tracks SET duration=61")
        val albumId = id("albums", "title", "Record")
        val details = AlbumDetailsViewModel(snapshots, playback)
        val state = details.uiState.collected()
        await { state.value.tracks.size == 1 }
        show { AlbumDetailsContent(uiState = albumDetailsUiStateFor(state.value, albumId)) }
        fun header(column: String) = compose.onNodeWithTag("column-header-$column").getUnclippedBoundsInRoot().left.value
        fun cell(value: String) = compose.onAllNodesWithText(value, useUnmergedTree = true).onLast()
            .getUnclippedBoundsInRoot().left.value
        assertTrue(header("Artist") < header("Duration"))
        assertTrue(cell("Singer") < cell("1:01"))
        val distance = header("Duration") - header("Artist")

        // Long press the Duration title and drop it on Artist.
        compose.onNodeWithTag("column-header-Duration").performTouchInput {
            down(center)
            advanceEventTime(1_000)
            repeat(10) { moveBy(Offset(-(distance + 8f).dp.toPx() / 10f, 0f)) }
            up()
        }
        compose.waitForIdle()

        assertTrue(header("Duration") < header("Artist"))
        assertTrue(cell("1:01") < cell("Singer"))
    }

    @Test
    fun G_22_U_LIB_11_the_number_column_stays_pinned_while_the_others_scroll() = runBlocking {
        add("Only", number = 1)
        val tracks = LibraryTracksViewModel(snapshots, playback, preferences)
        show {
            val state by tracks.uiState.collectAsState()
            LibraryTracksContent(uiState = state, onTrackClick = {}, onResizeColumn = tracks::resizeColumn)
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Only").fetchSemanticsNodes().isNotEmpty() }
        fun header(column: String) = compose.onNodeWithTag("column-header-$column").getUnclippedBoundsInRoot()
        fun number() = compose.onNodeWithText("1", useUnmergedTree = true).getUnclippedBoundsInRoot()
        fun title() = compose.onNodeWithText("Only", useUnmergedTree = true).getUnclippedBoundsInRoot()
        // Widest saved widths (the store caps each), so the table is wider than the screen.
        compose.runOnIdle {
            listOf(TrackColumn.Title, TrackColumn.Artist, TrackColumn.Album).forEach { tracks.resizeColumn(it, 5_000f) }
        }
        compose.waitUntil(10_000) {
            listOf("Title", "Artist", "Album").all { column -> header(column).let { it.right - it.left } > 400.dp }
        }
        val numberHeader = header("Number").left
        val numberCell = number().left
        val titleHeader = header("Title").left
        val titleCell = title().left

        compose.onNodeWithTag("column-header-Title").performTouchInput {
            swipe(Offset(500.dp.toPx(), centerY), Offset(200.dp.toPx(), centerY), durationMillis = 300)
        }
        compose.waitForIdle()

        val moved = (titleHeader - header("Title").left).value
        assertTrue("the columns did not scroll", moved > 100f)
        assertEquals(moved, (titleCell - title().left).value, 1f)
        assertEquals(numberHeader, header("Number").left)
        assertEquals(numberCell, number().left)
        assertEquals(header("Number").left.value, (number().left - 12.dp).value, 1f)
    }

    @Test
    fun U_LIB_05_U_LIB_08_U_LIB_09_a_tap_outside_a_loading_menu_keeps_it_closed() = runBlocking {
        add("One", artist = "Singer", composer = "Writer", genre = "Folk")
        val artists = LibraryArtistsViewModel(snapshots, preferences.artistSort)
        val genres = LibraryGenresViewModel(snapshots, preferences.genreSort)
        val composers = LibraryComposersViewModel(snapshots, preferences.composerSort)
        var answer = CompletableDeferred<List<String>>()
        var cancelled = 0
        val read: suspend (String) -> List<String> = {
            try {
                answer.await()
            } catch (stopped: CancellationException) {
                cancelled++
                throw stopped
            }
        }
        val page = mutableStateOf(0)
        show {
            when (page.value) {
                0 -> {
                    val state by artists.uiState.collectAsState()
                    LibraryArtistsContent(uiState = state, orderedTrackIdsForArtist = read)
                }
                1 -> {
                    val state by genres.uiState.collectAsState()
                    LibraryGenresContent(uiState = state, orderedTrackIdsForGenre = read)
                }
                else -> {
                    val state by composers.uiState.collectAsState()
                    LibraryComposersContent(uiState = state, orderedTrackIdsForComposer = read)
                }
            }
        }
        fun shown(label: Int) = compose.onAllNodes(hasContentDescription(text(label))).fetchSemanticsNodes().isNotEmpty()
        fun tapOutside() {
            compose.onRoot().performTouchInput { click(Offset(width - 5f, height - 5f)) }
            compose.waitForIdle()
        }
        fun assertStaysClosed() {
            answer.complete(listOf("late"))
            compose.waitForIdle()
            assertTrue(!shown(R.string.library_menu_loading))
            assertTrue(!shown(R.string.track_context_play_next))
        }

        listOf("Singer", "Folk", "Writer").forEachIndexed { index, name ->
            compose.runOnIdle { page.value = index }
            cancelled = 0
            answer = CompletableDeferred()
            longPress(name)
            compose.waitForIdle()
            assertTrue(shown(R.string.library_menu_loading))
            tapOutside()
            assertEquals(1, cancelled)
            assertStaysClosed()

            // The same while a retry is reading.
            answer = CompletableDeferred<List<String>>().apply { completeExceptionally(IllegalStateException()) }
            longPress(name)
            compose.waitForIdle()
            answer = CompletableDeferred()
            choose(R.string.storage_retry)
            assertTrue(shown(R.string.library_menu_loading))
            tapOutside()
            assertEquals(2, cancelled)
            assertStaysClosed()
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun G_22_U_LIB_11_a_wide_number_column_leaves_a_narrow_screen_usable() = runBlocking {
        add("Only", number = 1)
        val tracks = LibraryTracksViewModel(snapshots, playback, preferences)
        val resizes = mutableListOf<Float>()
        show {
            val state by tracks.uiState.collectAsState()
            LibraryTracksContent(uiState = state, onTrackClick = {}, onResizeColumn = { column, width ->
                resizes += width
                tracks.resizeColumn(column, width)
            })
        }
        fun bounds(column: String) = compose.onNodeWithTag("column-header-$column").getUnclippedBoundsInRoot()
        fun width() = bounds("Number").let { it.right - it.left }
        fun assertRestOnScreen() {
            val screen = compose.onRoot().getUnclippedBoundsInRoot().right
            val actions = compose.onNodeWithContentDescription(text(R.string.track_row_more_options))
                .getUnclippedBoundsInRoot()
            assertTrue("the actions button left the screen", actions.right <= screen)
            assertTrue("no room for the other columns", screen - bounds("Number").right >= 160.dp)
            assertEquals(bounds("Number").right.value, bounds("Title").left.value, 1f)
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Only").fetchSemanticsNodes().isNotEmpty() }
        val saved = tracks.uiState.collected()

        // As saved on a wider screen.
        compose.runOnIdle { tracks.resizeColumn(TrackColumn.Number, 600f) }
        await { saved.value.table.widths[TrackColumn.Number] == 600f }
        compose.waitUntil(10_000) { width() > 100.dp }
        assertRestOnScreen()
        val capped = width()

        // Dragging further right cannot push the rest away.
        compose.onNodeWithTag("column-resize-Number", useUnmergedTree = true).performTouchInput {
            down(center)
            moveBy(Offset(300f, 0f))
        }
        compose.waitForIdle()
        assertEquals(capped.value, width().value, 1f)
        compose.onNodeWithTag("column-resize-Number", useUnmergedTree = true).performTouchInput { up() }
        // Neither that drag nor the accessibility action replaces the wider saved width.
        val widen = compose.onNodeWithTag("column-header-Number").fetchSemanticsNode()
            .config[SemanticsActions.CustomActions].single { it.label == text(R.string.track_table_widen) }
        compose.runOnIdle { widen.action() }
        compose.waitForIdle()
        assertEquals(emptyList<Float>(), resizes)
        assertEquals(600f, saved.value.table.widths[TrackColumn.Number])

        compose.onNodeWithTag("column-resize-Number", useUnmergedTree = true).performTouchInput {
            swipe(center, Offset(center.x - 100f, center.y), durationMillis = 300)
        }
        compose.waitUntil(10_000) { width() < capped - 40.dp }
        assertRestOnScreen()
    }

    @Test
    fun U_LIB_05_U_LIB_08_U_LIB_09_a_reopened_menu_waits_for_its_own_read_and_can_retry() = runBlocking {
        add("One", artist = "Singer", composer = "Writer", genre = "Folk")
        val artists = LibraryArtistsViewModel(snapshots, preferences.artistSort)
        val genres = LibraryGenresViewModel(snapshots, preferences.genreSort)
        val composers = LibraryComposersViewModel(snapshots, preferences.composerSort)
        var answer = CompletableDeferred(listOf("first"))
        val read: suspend (String) -> List<String> = { answer.await() }
        val page = mutableStateOf(0)
        val next = mutableListOf<List<String>>()
        show {
            when (page.value) {
                0 -> {
                    val state by artists.uiState.collectAsState()
                    LibraryArtistsContent(uiState = state, orderedTrackIdsForArtist = read, onArtistPlayNext = { next += it })
                }
                1 -> {
                    val state by genres.uiState.collectAsState()
                    LibraryGenresContent(uiState = state, orderedTrackIdsForGenre = read, onGenrePlayNext = { next += it })
                }
                else -> {
                    val state by composers.uiState.collectAsState()
                    LibraryComposersContent(uiState = state, orderedTrackIdsForComposer = read, onComposerPlayNext = { next += it })
                }
            }
        }
        fun shown(label: Int) = compose.onAllNodes(hasContentDescription(text(label))).fetchSemanticsNodes().isNotEmpty()

        listOf("Singer", "Folk", "Writer").forEachIndexed { index, name ->
            compose.runOnIdle { page.value = index }
            next.clear()
            answer = CompletableDeferred(listOf("first"))
            longPress(name)
            choose(R.string.track_context_play_next)

            // The second opening is still reading: nothing from the first is offered.
            answer = CompletableDeferred()
            longPress(name)
            compose.waitForIdle()
            assertTrue(shown(R.string.library_menu_loading))
            assertTrue(!shown(R.string.track_context_play_next))
            answer.complete(listOf("first", "second"))
            choose(R.string.track_context_play_next)

            answer = CompletableDeferred<List<String>>().apply { completeExceptionally(IllegalStateException()) }
            longPress(name)
            compose.waitUntil(10_000) { shown(R.string.storage_retry) }
            assertTrue(shown(R.string.library_phase_failed))
            assertTrue(!shown(R.string.track_context_play_next))
            answer = CompletableDeferred(listOf("third"))
            choose(R.string.storage_retry)
            choose(R.string.track_context_play_next)

            compose.runOnIdle {
                assertEquals(listOf(listOf("first"), listOf("first", "second"), listOf("third")), next)
            }
        }
    }

    private fun text(label: Int) = RuntimeEnvironment.getApplication().getString(label)

    private fun openPreferences(): LibraryDisplayPreferences {
        storeJob = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(storeJob + Dispatchers.IO)) {
            File(root, "display.preferences_pb")
        }
        return LibraryDisplayPreferences(store)
    }

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        AirmedyTheme(themeMode = ThemeMode.Dark) { AnchoredPopupMenuHost(hazeState = null) { content() } }
    }

    private fun longPress(name: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(name).performTouchInput { longClick() }
    }

    /** Menu rows are the only actions inside the overlay's dismiss layer. */
    private fun choose(label: Int) {
        val text = RuntimeEnvironment.getApplication().getString(label)
        val row = hasContentDescription(text) and hasAnyAncestor(hasClickAction())
        compose.waitUntil(10_000) { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(row).performClick()
        compose.waitForIdle()
    }

    private fun clone(table: String, source: String, count: Int, overrides: Map<String, String>) {
        val columns = db.query("PRAGMA table_info($table)").use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
        }
        val values = columns.joinToString { overrides[it] ?: "s.\"$it\"" }
        db.execSQL(
            "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<$count) " +
                "INSERT INTO $table (${columns.joinToString { "\"$it\"" }}) " +
                "SELECT $values FROM $table s, n WHERE s.id=?",
            arrayOf(source),
        )
    }

    private fun id(table: String, column: String, value: String): String =
        db.query("SELECT id FROM $table WHERE $column=?", arrayOf<Any?>(value)).use {
            check(it.moveToFirst())
            it.getString(0)
        }

    private suspend fun add(
        title: String,
        artist: String = "Artist",
        album: String = "Album",
        genre: String = "",
        composer: String = "",
        disc: Int = 0,
        number: Int = 0,
    ): String {
        val value = LibraryPolicy.build(
            MetadataRead(
                track = Track(
                    path = "/Music/$title.flac",
                    title = title,
                    rawArtistNames = artist,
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

    private fun <T> StateFlow<T>.collected(): StateFlow<T> = also { flow -> scope.launch { flow.collect {} } }

    private suspend fun await(condition: () -> Boolean) = withTimeout(30_000) {
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(10)
        }
    }
}
