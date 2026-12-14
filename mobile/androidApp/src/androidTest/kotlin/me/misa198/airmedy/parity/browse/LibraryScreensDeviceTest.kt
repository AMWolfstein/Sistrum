package me.misa198.airmedy.parity.browse

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.misa198.airmedy.R
import me.misa198.airmedy.player.PlaybackQueueSnapshot
import me.misa198.airmedy.settings.ThemeMode
import me.misa198.airmedy.sync.LibraryAlbum
import me.misa198.airmedy.sync.LibraryArtist
import me.misa198.airmedy.sync.LibraryComposer
import me.misa198.airmedy.sync.LibraryGenre
import me.misa198.airmedy.sync.LibraryTrack
import me.misa198.airmedy.ui.components.AlbumContextMenu
import me.misa198.airmedy.ui.components.HomeContent
import me.misa198.airmedy.ui.components.LibraryMenuToggle
import me.misa198.airmedy.ui.components.LibrarySortHeaderButton
import me.misa198.airmedy.ui.components.LibrarySortOption
import me.misa198.airmedy.ui.screens.AlbumDetailsContent
import me.misa198.airmedy.ui.screens.AlbumDetailsUiState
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
        compose.setContent { AirmedyTheme(themeMode = ThemeMode.Dark) { content() } }

    @Test
    fun U_SHELL_04_a_library_page_header_offers_play_and_shuffle() {
        var shuffled: Boolean? = null
        show { LibraryTracksContent(LibraryTracksUiState(tracks = listOf(track)), onPlayAll = { shuffled = it }) }
        compose.onNodeWithText(string(R.string.player_shuffle)).performClick()
        compose.runOnIdle { assertEquals(true, shuffled) }
    }

    @Test
    fun U_HOME_01_an_empty_home_leads_to_the_library_settings() {
        var opened = 0
        show { Home(onOpenSettings = { opened++ }) }
        compose.onNodeWithText(string(R.string.home_empty_action)).performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun U_HOME_01_home_switches_to_analytics() {
        var opened = 0
        show { Home(onOpenAnalytics = { opened++ }) }
        compose.onNodeWithText(string(R.string.home_tab_analytics)).performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun U_HOME_02_a_home_section_plays_from_its_header() {
        var played = 0
        show { Home(keep = listOf(track), onPlayCarousel = { played = it.size }) }
        compose.onNodeWithContentDescription("${string(R.string.player_play)} ${string(R.string.home_keep_listening)}")
            .performClick()
        compose.runOnIdle { assertEquals(1, played) }
    }

    @Test
    fun U_HOME_05_a_recently_added_row_plays() {
        var clicked: String? = null
        show { LibraryContent(recentTracks = listOf(track), recentLoaded = true, onTrackClick = { clicked = it }) }
        compose.onNodeWithText("Song").performClick()
        compose.runOnIdle { assertEquals("1", clicked) }
    }

    @Test
    fun U_LIB_01_an_album_opens_from_the_browser() {
        var opened: String? = null
        show { LibraryAlbumsContent(LibraryAlbumsUiState(albums = listOf(album)), onAlbumClick = { opened = it.id }) }
        compose.onNodeWithText("Record").performClick()
        compose.runOnIdle { assertEquals("album", opened) }
    }

    @Test
    fun U_LIB_02_the_album_options_menu_toggles_a_column() {
        var toggled = 0
        show {
            LibrarySortHeaderButton(
                hazeState = null,
                options = emptyList<LibrarySortOption<Int>>(),
                selectedOption = null,
                sortOrder = SortOrder.Ascending,
                onSortOptionSelected = {},
                onToggleSortOrder = {},
                toggles = listOf(LibraryMenuToggle(R.string.track_info_year, true) { toggled++ }),
            )
        }
        compose.onNodeWithContentDescription(string(R.string.sort_by)).performClick()
        compose.onNodeWithText(string(R.string.track_info_year)).performClick()
        compose.runOnIdle { assertEquals(1, toggled) }
    }

    @Test
    fun U_LIB_03_an_album_detail_row_plays() {
        var started: String? = null
        show {
            AlbumDetailsContent(
                AlbumDetailsUiState(album = album, tracks = listOf(track)),
                onPlayDisplayed = { _, start, _ -> started = start },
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
        compose.onNodeWithTag("track-table-row").performClick()
        compose.runOnIdle { assertEquals("1", clicked) }
    }

    @Test
    fun U_LIB_11_a_column_header_asks_for_its_sort() {
        var sorted: String? = null
        show { LibraryTracksContent(LibraryTracksUiState(tracks = listOf(track)), onSortColumn = { sorted = it.name }) }
        compose.onNodeWithTag("column-header-Title").performClick()
        compose.runOnIdle { assertEquals("Title", sorted) }
    }

    @Composable
    private fun Home(
        keep: List<LibraryTrack> = emptyList(),
        onPlayCarousel: (List<LibraryTrack>) -> Unit = {},
        onOpenAnalytics: () -> Unit = {},
        onOpenSettings: () -> Unit = {},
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
            onOpenAnalytics = onOpenAnalytics, onOpenSettings = onOpenSettings,
        )
    }
}
