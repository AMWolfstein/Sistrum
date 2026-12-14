package me.misa198.airmedy.parity.browse

import me.misa198.airmedy.ui.components.AnchoredPopupMenuHost
import me.misa198.airmedy.ui.screens.TrackTableOptions
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasText
import androidx.compose.ui.unit.dp
import me.misa198.airmedy.ui.screens.ComposerDetailsUiState
import me.misa198.airmedy.ui.screens.ComposerDetailsContent
import me.misa198.airmedy.ui.screens.GenreDetailsUiState
import me.misa198.airmedy.ui.screens.GenreDetailsContent
import me.misa198.airmedy.ui.screens.ArtistDetailsUiState
import me.misa198.airmedy.ui.screens.ArtistDetailsContent
import me.misa198.airmedy.sync.LibraryComposer
import me.misa198.airmedy.sync.LibraryGenre
import me.misa198.airmedy.sync.LibraryArtist
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import android.app.Application
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.core.app.ApplicationProvider
import me.misa198.airmedy.R
import me.misa198.airmedy.player.PlaybackQueueSnapshot
import me.misa198.airmedy.settings.ThemeMode
import me.misa198.airmedy.sync.LibraryAlbum
import me.misa198.airmedy.sync.LibraryTrack
import me.misa198.airmedy.ui.components.HomeContent
import me.misa198.airmedy.ui.screens.AlbumDetailsContent
import me.misa198.airmedy.ui.screens.AlbumDetailsUiState
import me.misa198.airmedy.ui.screens.LibraryContent
import me.misa198.airmedy.ui.screens.LibraryTracksContent
import me.misa198.airmedy.ui.screens.LibraryTracksUiState
import me.misa198.airmedy.ui.screens.TrackColumn
import me.misa198.airmedy.ui.theme.AirmedyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE, qualifiers = "w900dp-h1600dp")
class LibraryScreensHostTest {
    @get:Rule val compose = createComposeRule()

    private fun text(id: Int) = ApplicationProvider.getApplicationContext<Application>().getString(id)

    private fun track(id: String, title: String, number: Int = 0) =
        LibraryTrack(id = id, title = title, artists = "Singer", trackNumber = number, sortTitle = title)

    @Test
    fun U_LIB_10_G_22_tracks_table_headers_and_rows_are_reachable() {
        var sorted: TrackColumn? = null
        var clicked: String? = null
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                LibraryTracksContent(
                    uiState = LibraryTracksUiState(tracks = listOf(track("1", "Song"))),
                    onSortColumn = { sorted = it },
                    onTrackClick = { clicked = it.id },
                )
            }
        }
        compose.onNodeWithTag("column-header-Title").performClick()
        compose.onNodeWithTag("track-table-row").performClick()
        compose.runOnIdle {
            assertEquals(TrackColumn.Title, sorted)
            assertEquals("1", clicked)
        }
    }

    @Test
    fun U_LIB_03_G_23_album_detail_shows_copyright_and_plays_the_sorted_rows() {
        var played: Triple<List<String>, String?, Boolean>? = null
        var openedArtist: String? = null
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                AlbumDetailsContent(
                    uiState = AlbumDetailsUiState(
                        album = LibraryAlbum(
                            "album", "Record", artist = "Curator", copyright = "(C) 1991 Label",
                            artistLinks = listOf("artist-1" to "Curator"),
                        ),
                        tracks = listOf(track("b", "Bravo", 1), track("a", "Alpha", 2)),
                    ),
                    onPlayDisplayed = { ids, start, shuffle -> played = Triple(ids, start, shuffle) },
                    onTrackArtistClick = { openedArtist = it.id },
                )
            }
        }
        compose.onNodeWithText("Curator").assertIsDisplayed()
        compose.onNodeWithText("Curator").performClick()
        compose.runOnIdle { assertEquals("artist-1", openedArtist) }
        compose.onNodeWithText("(C) 1991 Label").assertIsDisplayed()
        compose.onNodeWithTag("column-header-Title").performClick()
        compose.onNodeWithText("Bravo").performClick()
        compose.runOnIdle { assertEquals(Triple(listOf("a", "b"), "b", false), played) }
        // Third tap returns to the album order.
        compose.onNodeWithTag("column-header-Title").performClick()
        compose.onNodeWithTag("column-header-Title").performClick()
        compose.onNodeWithText("Alpha").performClick()
        compose.runOnIdle { assertEquals(listOf("b", "a"), played?.first) }
    }

    @Test
    fun U_LIB_03_G_23_album_detail_shows_both_dates_and_separates_the_discs() {
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                AlbumDetailsContent(
                    uiState = AlbumDetailsUiState(
                        album = LibraryAlbum(
                            "album", "Record", releaseDate = "2011-03-04", originalDate = "1991-09-24",
                        ),
                        tracks = listOf(
                            track("a", "Alpha", 1).copy(discNumber = 1),
                            track("b", "Bravo", 1).copy(discNumber = 2),
                        ),
                    ),
                )
            }
        }
        compose.onNodeWithText("${text(R.string.metadata_release_date)}: 2011-03-04").assertIsDisplayed()
        compose.onNodeWithText("${text(R.string.metadata_original_date)}: 1991-09-24").assertIsDisplayed()
        compose.onNodeWithText("${text(R.string.track_info_disc)} 1").assertExists()
        compose.onNodeWithText("${text(R.string.track_info_disc)} 2").assertExists()
    }

    @Test
    fun U_LIB_04_the_album_menu_plays_the_whole_album_whatever_the_filter_hides() {
        val played = mutableListOf<Pair<List<String>, Boolean>>()
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    AlbumDetailsContent(
                        uiState = AlbumDetailsUiState(
                            album = LibraryAlbum("album", "Record"),
                            tracks = listOf(track("a", "Alpha", 1), track("b", "Bravo", 2)),
                        ),
                        onPlayDisplayed = { ids, _, shuffle -> played += ids to shuffle },
                    )
                }
            }
        }
        fun menu(label: Int) {
            compose.onNodeWithContentDescription(text(R.string.album_row_more_options)).performClick()
            // Menu rows are the only actions inside the overlay's dismiss layer.
            compose.onNode(hasContentDescription(text(label)) and hasAnyAncestor(hasClickAction())).performClick()
        }
        compose.onNodeWithText(text(R.string.filter_placeholder_search)).performTextInput("Brav")
        menu(R.string.player_play)
        // The header buttons follow the visible rows.
        compose.onNodeWithText(text(R.string.player_play)).performClick()
        compose.onNodeWithText("Brav").performTextReplacement("nothing")
        menu(R.string.player_shuffle)
        compose.runOnIdle {
            assertEquals(listOf(listOf("a", "b") to false, listOf("b") to false, listOf("a", "b") to true), played)
        }
    }

    @Test
    fun U_LIB_06_U_LIB_08_U_LIB_09_each_album_group_header_has_its_own_play_and_menu_actions() {
        var page by mutableStateOf("artist")
        val calls = mutableListOf<String>()
        val albums = listOf(LibraryAlbum("first", "First"), LibraryAlbum("second", "Second"))
        val tracks = listOf(
            track("a", "Alpha").copy(albumId = "first"),
            track("b", "Bravo").copy(albumId = "second"),
            track("c", "Loose"),
        )
        val play: (List<String>, Boolean) -> Unit = { ids, shuffle -> calls += "$ids $shuffle" }
        val next: (List<String>) -> Unit = { calls += "next $it" }
        val favorite: (List<String>) -> Unit = { calls += "favorite $it" }
        var opened: String? = null
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    when (page) {
                        "artist" -> ArtistDetailsContent(
                            uiState = ArtistDetailsUiState(
                                artist = LibraryArtist("x", "Singer"), albums = albums, tracks = tracks,
                                albumlessTracks = tracks.drop(2),
                            ),
                            listState = rememberLazyListState(), contentPadding = PaddingValues(top = 56.dp),
                            onPlayGroup = play, onPlayNext = next, onAlbumAddToFavorites = favorite,
                            onAlbumClick = { opened = it.id },
                        )
                        "genre" -> GenreDetailsContent(
                            uiState = GenreDetailsUiState(
                                genre = LibraryGenre("x", "Folk"), albums = albums, tracks = tracks,
                                albumlessTracks = tracks.drop(2),
                            ),
                            listState = rememberLazyListState(), contentPadding = PaddingValues(top = 56.dp),
                            onPlayGroup = play, onPlayNext = next, onAlbumAddToFavorites = favorite,
                            onAlbumClick = { opened = it.id },
                        )
                        else -> ComposerDetailsContent(
                            uiState = ComposerDetailsUiState(
                                composer = LibraryComposer("x", "Writer"), albums = albums, tracks = tracks,
                                albumlessTracks = tracks.drop(2),
                            ),
                            listState = rememberLazyListState(), contentPadding = PaddingValues(top = 56.dp),
                            onPlayGroup = play, onPlayNext = next, onAlbumAddToFavorites = favorite,
                            onAlbumClick = { opened = it.id },
                        )
                    }
                }
            }
        }
        fun choose(group: String, label: Int) {
            compose.onNodeWithTag("album-group-more-$group").performClick()
            // Menu rows are the only actions inside the overlay's dismiss layer.
            compose.onNode(hasContentDescription(text(label)) and hasAnyAncestor(hasClickAction())).performClick()
        }
        listOf("artist", "genre", "composer").forEach { nextPage ->
            compose.runOnIdle { page = nextPage; calls.clear(); opened = null }
            choose("second", R.string.player_play)
            choose("first", R.string.player_shuffle)
            choose("second", R.string.track_context_play_next)
            choose("first", R.string.track_context_add_to_favorites)
            choose("albumless", R.string.player_play)
            compose.onNodeWithText("Second").performClick()
            compose.runOnIdle {
                assertEquals(
                    nextPage,
                    listOf("[b] false", "[a] true", "next [b]", "favorite [a]", "[c] false"),
                    calls,
                )
                assertEquals("second", opened)
            }
        }
    }

    @Test
    fun U_LIB_11_G_22_title_is_dragged_like_any_column_and_a_resize_preview_ends_with_the_drag() {
        var table by mutableStateOf(TrackTableOptions())
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                LibraryTracksContent(
                    uiState = LibraryTracksUiState(tracks = listOf(track("1", "Song")), table = table),
                    onResizeColumn = { column, width -> table = table.resize(column, width) },
                    onMoveColumn = { source, target -> table = table.move(source, target) },
                )
            }
        }
        fun bounds(id: String) = compose.onNodeWithTag("column-header-$id").getUnclippedBoundsInRoot()
        fun width(id: String) = bounds(id).let { it.right - it.left }

        compose.onNodeWithTag("column-header-Title").performTouchInput {
            down(Offset(20f, centerY))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            // Into the column to the right of Title.
            moveTo(Offset(width.toFloat() + 20f, centerY))
            up()
        }
        compose.runOnIdle {
            assertEquals(listOf("Number", "Artist", "Title"), table.columns.take(3).map { it.name })
        }
        assertTrue(bounds("Artist").left < bounds("Title").left)

        // Artist already has its minimum width: the drag must not leave it narrower than that.
        compose.runOnIdle { table = table.resize(TrackColumn.Artist, 140f) }
        val saved = width("Artist")
        compose.onNodeWithTag("column-resize-Artist", useUnmergedTree = true).performTouchInput {
            down(center)
            moveBy(Offset(-30f, 0f))
            moveBy(Offset(-600f, 0f))
        }
        assertEquals(saved, width("Artist"))
        compose.onNodeWithTag("column-resize-Artist", useUnmergedTree = true).performTouchInput { up() }
        assertEquals(saved, width("Artist"))

        // A second drag on the same column still previews, and release keeps header and table equal.
        compose.onNodeWithTag("column-resize-Artist", useUnmergedTree = true).performTouchInput {
            down(center)
            moveBy(Offset(30f, 0f))
            moveBy(Offset(60f, 0f))
        }
        assertTrue(width("Artist") > saved)
        compose.onNodeWithTag("column-resize-Artist", useUnmergedTree = true).performTouchInput { up() }
        compose.runOnIdle { assertEquals(table.widths.getValue(TrackColumn.Artist), width("Artist").value, 1f) }
        compose.onNodeWithTag("column-resize-Artist", useUnmergedTree = true).performTouchInput {
            down(center)
            moveBy(Offset(30f, 0f))
            moveBy(Offset(60f, 0f))
        }
        assertTrue(width("Artist").value > table.widths.getValue(TrackColumn.Artist) + 1f)
    }

    @Test
    fun U_HOME_02_a_home_section_plays_from_its_header() {
        var played: List<String>? = null
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                Home(keep = listOf(track("1", "Kept")), onPlayCarousel = { tracks -> played = tracks.map { it.id } })
            }
        }
        compose.onNodeWithContentDescription("${text(R.string.player_play)} ${text(R.string.home_keep_listening)}")
            .performClick()
        compose.runOnIdle { assertEquals(listOf("1"), played) }
    }

    @Test
    fun U_HOME_01_an_empty_home_leads_to_the_library_settings() {
        var opened = 0
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) { Home(onOpenSettings = { opened++ }) }
        }
        compose.onNodeWithText(text(R.string.home_empty_action)).performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun U_HOME_01_home_switches_from_overview_to_analytics() {
        var opened = 0
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) { Home(onOpenAnalytics = { opened++ }) }
        }
        compose.onNodeWithText(text(R.string.home_tab_overview)).performClick()
        compose.runOnIdle { assertEquals(0, opened) }
        compose.onNodeWithText(text(R.string.home_tab_analytics)).performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun U_HOME_05_recently_added_says_when_there_is_nothing() {
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) { LibraryContent(recentLoaded = true) }
        }
        compose.onNodeWithText(text(R.string.library_no_tracks)).assertExists()
        assertEquals(0, compose.onAllNodesWithTag("track-table-row").fetchSemanticsNodes().size)
    }

    @Test
    fun U_LIB_06_U_LIB_08_U_LIB_09_detail_pages_list_tracks_under_their_albums() {
        var page by mutableStateOf("artist")
        var clicked: String? = null
        val album = LibraryAlbum("album", "Record")
        val tracks = listOf(track("1", "Inside").copy(albumId = "album"), track("2", "Loose"))
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                when (page) {
                    "artist" -> ArtistDetailsContent(
                        uiState = ArtistDetailsUiState(
                            artist = LibraryArtist("x", "Singer"), albums = listOf(album), tracks = tracks,
                            albumlessTracks = tracks.drop(1),
                        ),
                        listState = rememberLazyListState(),
                        contentPadding = PaddingValues(top = 56.dp),
                        onTrackClick = { clicked = it },
                    )
                    "genre" -> GenreDetailsContent(
                        uiState = GenreDetailsUiState(
                            genre = LibraryGenre("x", "Folk"), albums = listOf(album), tracks = tracks,
                            albumlessTracks = tracks.drop(1),
                        ),
                        listState = rememberLazyListState(),
                        contentPadding = PaddingValues(top = 56.dp),
                        onTrackClick = { clicked = it },
                    )
                    else -> ComposerDetailsContent(
                        uiState = ComposerDetailsUiState(
                            composer = LibraryComposer("x", "Writer"), albums = listOf(album), tracks = tracks,
                            albumlessTracks = tracks.drop(1),
                        ),
                        listState = rememberLazyListState(),
                        contentPadding = PaddingValues(top = 56.dp),
                        onTrackClick = { clicked = it },
                    )
                }
            }
        }
        listOf("artist", "genre", "composer").forEach { next ->
            compose.runOnIdle { page = next; clicked = null }
            compose.onNodeWithText("Record").assertIsDisplayed()
            compose.onNodeWithText("Loose").assertIsDisplayed()
            compose.onNodeWithText("Inside").performClick()
            compose.runOnIdle { assertEquals(next, "1", clicked) }
        }
    }

    @Test
    fun U_LIB_10_the_playing_row_is_marked() {
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                LibraryTracksContent(
                    uiState = LibraryTracksUiState(tracks = listOf(track("1", "Song"), track("2", "Other"))),
                    playbackQueue = PlaybackQueueSnapshot(activeTrackIds = listOf("2"), currentIndex = 0),
                )
            }
        }
        compose.onAllNodesWithTag("track-table-row")[0].assertIsNotSelected()
        compose.onAllNodesWithTag("track-table-row")[1].assertIsSelected()
    }

    @androidx.compose.runtime.Composable
    private fun Home(
        keep: List<LibraryTrack> = emptyList(),
        onPlayCarousel: (List<LibraryTrack>) -> Unit = {},
        onOpenSettings: () -> Unit = {},
        onOpenAnalytics: () -> Unit = {},
    ) {
        HomeContent(
            isLoaded = true,
            keepListeningTracks = keep,
            mostPlayedTracks = emptyList(),
            forgottenTracks = emptyList(),
            onTrackClick = { _, _ -> },
            playbackQueue = PlaybackQueueSnapshot(),
            onTrackPlayNext = {},
            onTrackAddToQueue = {},
            onTrackFavoriteToggle = { _, _ -> },
            onTrackAlbumClick = {},
            onTrackArtistClick = {},
            onTrackContextBottomSheet = {},
            listState = rememberLazyListState(),
            contentPadding = PaddingValues(),
            onPlayCarousel = onPlayCarousel,
            onOpenSettings = onOpenSettings,
            onOpenAnalytics = onOpenAnalytics,
        )
    }
}
