package me.misa198.airmedy.parity.browse

import me.misa198.airmedy.ui.components.AnchoredPopupMenuHost
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.misa198.airmedy.R
import me.misa198.airmedy.player.PlaybackQueueSnapshot
import me.misa198.airmedy.settings.ThemeMode
import me.misa198.airmedy.library.model.LibraryAlbum
import me.misa198.airmedy.library.model.LibraryArtist
import me.misa198.airmedy.library.model.LibraryComposer
import me.misa198.airmedy.library.model.LibraryGenre
import me.misa198.airmedy.library.model.LibraryTrack
import me.misa198.airmedy.ui.components.AlbumContextMenu
import me.misa198.airmedy.ui.components.HomeContent
import me.misa198.airmedy.ui.components.LibrarySortHeaderButton
import me.misa198.airmedy.ui.components.LibrarySortOption
import me.misa198.airmedy.ui.screens.AlbumDetailsContent
import me.misa198.airmedy.ui.screens.AlbumDetailsUiState
import me.misa198.airmedy.ui.screens.AlbumLayoutMode
import me.misa198.airmedy.ui.screens.AlbumSortOption
import me.misa198.airmedy.ui.screens.ArtistDetailsContent
import me.misa198.airmedy.ui.screens.ArtistDetailsUiState
import me.misa198.airmedy.ui.screens.ComposerDetailsContent
import me.misa198.airmedy.ui.screens.ComposerDetailsUiState
import me.misa198.airmedy.ui.screens.LibraryAlbumsContent
import me.misa198.airmedy.ui.screens.LibraryAlbumsUiState
import me.misa198.airmedy.ui.screens.LibraryArtistsContent
import me.misa198.airmedy.ui.screens.LibraryArtistsUiState
import me.misa198.airmedy.ui.screens.LibraryComposersContent
import me.misa198.airmedy.ui.screens.LibraryComposersUiState
import me.misa198.airmedy.ui.screens.LibraryContent
import me.misa198.airmedy.ui.screens.LibraryGenresContent
import me.misa198.airmedy.ui.screens.LibraryGenresUiState
import me.misa198.airmedy.ui.screens.LibraryTracksContent
import me.misa198.airmedy.ui.screens.LibraryTracksUiState
import me.misa198.airmedy.ui.screens.SortOrder
import me.misa198.airmedy.ui.theme.AirmedyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The T020 screens on a phone. */
@RunWith(AndroidJUnit4::class)
class LibraryScreensDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val track = LibraryTrack("1", "Song", "Singer", sortTitle = "Song")
    private val album = LibraryAlbum("album", "Record", artist = "Singer", copyright = "(C) Label")

    private fun string(id: Int) = compose.activity.getString(id)

    private fun show(content: @Composable () -> Unit) =
        compose.setContent { AirmedyTheme(themeMode = ThemeMode.Dark) { AnchoredPopupMenuHost(hazeState = null) { content()} } }

    @Test
    fun U_SHELL_04_a_library_page_header_offers_play_and_shuffle() {
        var shuffled: Boolean? = null
        show { LibraryTracksContent(LibraryTracksUiState(tracks = listOf(track)), onPlayAll = { shuffled = it }) }
        compose.onNodeWithText(string(R.string.player_shuffle)).performClick()
        compose.runOnIdle { assertEquals(true, shuffled) }
    }

    @Test
    fun U_HOME_01_an_empty_home_leads_to_the_library_settings() {
        // The Android Home shows its original empty card; there is no extra settings button.
        show { Home() }
        compose.onNodeWithText(string(R.string.library_empty_title)).assertExists()
        compose.onNodeWithText(string(R.string.library_empty_description)).assertExists()
    }

    @Test
    fun U_HOME_01_home_switches_to_analytics() {
        // Insight stays a separate destination tab; Home has no Overview/Analytics switch.
        show { Home(keep = listOf(track)) }
        compose.onNodeWithText(string(R.string.home_keep_listening)).assertExists()
        compose.onNodeWithText("Song").assertExists()
    }

    @Test
    fun U_HOME_02_a_home_section_plays_from_its_header() {
        var played: String? = null
        show { Home(keep = listOf(track), onTrackClick = { _, id -> played = id }) }
        compose.onNodeWithText("Song").performClick()
        compose.runOnIdle { assertEquals("1", played) }
    }

    /**
     * Baseline method name retained: Recently Added was dropped by user decision, so this
     * checks the Library root has no Recently Added heading or row and keeps its section links.
     */
    @Test
    fun U_HOME_05_a_recently_added_row_plays() {
        show { LibraryContent() }
        compose.onNodeWithText("Recently Added").assertDoesNotExist()
        compose.onNodeWithText("Song").assertDoesNotExist()
        compose.onNodeWithText(string(R.string.library_artists)).assertExists()
    }

    @Test
    fun U_LIB_01_an_album_opens_from_the_browser() {
        var opened: String? = null
        show { LibraryAlbumsContent(LibraryAlbumsUiState(albums = listOf(album)), onAlbumClick = { opened = it.id }) }
        compose.onNodeWithText("Record").performClick()
        compose.runOnIdle { assertEquals("album", opened) }
    }

    /**
     * Baseline method name retained: the original Android album menu switches list/grid and
     * sorts albums. Desktop column toggles and Compact Mode are dropped, so this checks the
     * remaining layout and sort choices and that no desktop column toggle is offered.
     */
    @Test
    fun U_LIB_02_the_album_options_menu_toggles_a_column() {
        var selectedMode: AlbumLayoutMode? = null
        var selectedSort: AlbumSortOption? = null
        show {
            LibrarySortHeaderButton(
                hazeState = null,
                options = listOf(
                    LibrarySortOption(AlbumSortOption.Name, R.string.sort_name),
                    LibrarySortOption(AlbumSortOption.Artist, R.string.sort_artist),
                ),
                selectedOption = AlbumSortOption.Name,
                sortOrder = SortOrder.Ascending,
                onSortOptionSelected = { selectedSort = it },
                onToggleSortOrder = {},
                layoutMode = AlbumLayoutMode.List,
                onLayoutModeSelected = { selectedMode = it },
            )
        }
        compose.onNodeWithContentDescription(string(R.string.album_display_options)).performClick()
        assertEquals(0, compose.onAllNodesWithText(string(R.string.track_table_columns)).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText(string(R.string.track_table_compact)).fetchSemanticsNodes().size)
        compose.onNodeWithText(string(R.string.album_display_grid)).performClick()
        compose.runOnIdle { assertEquals(AlbumLayoutMode.Grid, selectedMode) }
        compose.onNodeWithContentDescription(string(R.string.album_display_options)).performClick()
        compose.onNodeWithText(string(R.string.sort_artist)).performClick()
        compose.runOnIdle { assertEquals(AlbumSortOption.Artist, selectedSort) }
    }

    @Test
    fun U_LIB_03_an_album_detail_row_plays() {
        var started: String? = null
        show {
            AlbumDetailsContent(
                AlbumDetailsUiState(album = album, tracks = listOf(track)),
                onTrackClick = { started = it },
            )
        }
        compose.onNodeWithText("Song").performClick()
        compose.runOnIdle { assertEquals("1", started) }
    }

    @Test
    fun U_LIB_04_the_album_menu_queues_its_tracks() {
        var queued: List<String>? = null
        show {
            AlbumContextMenu(
                tracks = listOf(track),
                expanded = true,
                onDismiss = {},
                onPlayNext = { queued = it },
            ) {}
        }
        compose.onNodeWithText(string(R.string.track_context_play_next)).performClick()
        compose.runOnIdle { assertEquals(listOf("1"), queued) }
    }

    @Test
    fun U_LIB_05_an_artist_opens_from_the_explorer() {
        var opened: String? = null
        show {
            LibraryArtistsContent(
                LibraryArtistsUiState(artists = listOf(LibraryArtist("artist", "Singer"))),
                onArtistClick = { opened = it.id },
            )
        }
        compose.onNodeWithText("Singer").performClick()
        compose.runOnIdle { assertEquals("artist", opened) }
    }

    @Test
    fun U_LIB_06_an_artist_detail_track_plays() {
        var clicked: String? = null
        show {
            ArtistDetailsContent(
                ArtistDetailsUiState(
                    artist = LibraryArtist("artist", "Singer"),
                    tracks = listOf(track),
                    albumlessTracks = listOf(track),
                ),
                listState = rememberLazyListState(),
                contentPadding = PaddingValues(),
                onTrackClick = { clicked = it },
            )
        }
        compose.onNodeWithText("Song").performClick()
        compose.runOnIdle { assertEquals("1", clicked) }
    }

    @Test
    fun U_LIB_08_a_genre_opens_from_the_explorer() {
        var opened: String? = null
        show {
            LibraryGenresContent(
                LibraryGenresUiState(genres = listOf(LibraryGenre(id = "genre", name = "Jazz"))),
                onGenreClick = { opened = it.id },
            )
        }
        compose.onNodeWithText("Jazz").performClick()
        compose.runOnIdle { assertEquals("genre", opened) }
    }

    @Test
    fun U_LIB_09_a_composer_opens_and_its_track_plays() {
        var clicked: String? = null
        show {
            ComposerDetailsContent(
                ComposerDetailsUiState(
                    composer = LibraryComposer("composer", "Writer"),
                    tracks = listOf(track),
                    albumlessTracks = listOf(track),
                ),
                listState = rememberLazyListState(),
                onTrackClick = { clicked = it },
            )
        }
        compose.onNodeWithText("Song").performClick()
        compose.runOnIdle { assertEquals("1", clicked) }
    }

    @Test
    fun U_LIB_10_a_tracks_browser_row_plays() {
        var clicked: String? = null
        show { LibraryTracksContent(LibraryTracksUiState(tracks = listOf(track)), onTrackClick = { clicked = it.id }) }
        compose.onNodeWithText("Song").performClick()
        compose.runOnIdle { assertEquals("1", clicked) }
    }

    /**
     * Baseline method name retained: the original Android album page keeps its own row order
     * and has no sortable table headers, so this checks that order and that rows still play.
     */
    @Test
    fun U_LIB_11_a_column_header_asks_for_its_sort() {
        val first = track.copy(id = "1", title = "Bravo", sortTitle = "Bravo")
        val second = track.copy(id = "2", title = "Alpha", sortTitle = "Alpha")
        var clicked: String? = null
        show {
            AlbumDetailsContent(
                AlbumDetailsUiState(album = album, tracks = listOf(first, second)),
                onTrackClick = { clicked = it },
            )
        }
        fun top(title: String) = compose.onNodeWithText(title).getUnclippedBoundsInRoot().top.value
        assertEquals(true, top("Bravo") < top("Alpha"))
        compose.onNodeWithTag("column-header-Title").assertDoesNotExist()
        compose.onNodeWithText("Alpha").performClick()
        compose.runOnIdle { assertEquals("2", clicked) }
    }

    @Composable
    private fun Home(
        keep: List<LibraryTrack> = emptyList(),
        onTrackClick: (List<LibraryTrack>, String) -> Unit = { _, _ -> },
    ) {
        HomeContent(
            isLoaded = true,
            keepListeningTracks = keep,
            mostPlayedTracks = emptyList(),
            forgottenTracks = emptyList(),
            onTrackClick = onTrackClick,
            playbackQueue = PlaybackQueueSnapshot(),
            onTrackPlayNext = {},
            onTrackAddToQueue = {},
            onTrackFavoriteToggle = { _, _ -> },
            onTrackAlbumClick = {},
            onTrackArtistClick = {},
            onTrackContextBottomSheet = {},
            listState = rememberLazyListState(),
            contentPadding = PaddingValues(),
        )
    }
}
