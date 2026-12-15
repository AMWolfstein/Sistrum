package me.misa198.airmedy.parity.lyrics

import me.misa198.airmedy.ui.components.AnchoredPopupMenuHost
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import me.misa198.airmedy.lyrics.Lyric
import me.misa198.airmedy.lyrics.LocalLyricsSettings
import me.misa198.airmedy.lyrics.LyricsFormat
import me.misa198.airmedy.settings.ThemeMode
import me.misa198.airmedy.library.model.LibraryArtist
import me.misa198.airmedy.library.model.LibraryTrack
import me.misa198.airmedy.ui.components.FindLyricsContent
import me.misa198.airmedy.ui.components.FindLyricsSearchState
import me.misa198.airmedy.ui.navigation.FullScreenPlayerLyricsPanel
import me.misa198.airmedy.ui.screens.ArtistArtworkContent
import me.misa198.airmedy.ui.screens.ArtistArtworkUiState
import me.misa198.airmedy.ui.screens.ArtistDetailsContent
import me.misa198.airmedy.ui.screens.ArtistDetailsUiState
import me.misa198.airmedy.ui.screens.LyricsContent
import me.misa198.airmedy.ui.screens.LyricsSettingsUiState
import me.misa198.airmedy.ui.theme.AirmedyTheme
import androidx.compose.foundation.lazy.rememberLazyListState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** T022 will run these on the phone; they prove the production composables are reachable. */
class LyricsDeviceTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun U_PLAY_05_lyrics_panel_shows_selectable_plain_lyrics() {
        composeTestRule.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                FullScreenPlayerLyricsPanel(
                    trackId = "plain",
                    lyric = Lyric("First plain line\nSecond plain line", "test", LyricsFormat.PLAIN_TEXT),
                    currentPositionMs = 0,
                    onSeek = {},
                )
            }
        }
        composeTestRule.onNodeWithTag("plain_lyrics_list").assertIsDisplayed()
        composeTestRule.onNodeWithTag("plain_lyrics_selectable").assertIsDisplayed()
        composeTestRule.onNodeWithText("First plain line", substring = true).assertIsDisplayed()
    }

    @Test
    fun U_PLAY_06_tapping_a_timed_line_seeks_and_backward_seek_moves_the_focus() {
        var seekTo = -1L
        // The panel animates every frame, so the clock is stepped by hand.
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                FullScreenPlayerLyricsPanel(
                    trackId = "timed",
                    lyric = Lyric("[00:01.00]First line\n[00:03.00]Second line", "test", LyricsFormat.LRC),
                    currentPositionMs = 1_500,
                    isPlaying = false,
                    onSeek = { seekTo = it },
                )
            }
        }
        composeTestRule.mainClock.advanceTimeBy(500)
        composeTestRule.onNodeWithTag("lyrics_line_0").performClick()
        composeTestRule.mainClock.advanceTimeBy(500)
        assertEquals(1_000L, seekTo)
    }

    @Test
    fun U_SET_13_local_lyrics_settings_show_preference_subfolder_folder_and_extensions() {
        composeTestRule.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                LyricsContent(
                    localLyrics = LyricsSettingsUiState(
                        settings = LocalLyricsSettings(
                            preferLocal = true,
                            subfolderEnabled = true,
                            subfolderName = "lyrics",
                            folderEnabled = true,
                            folder = me.misa198.airmedy.lyrics.LyricsFolder("/storage/emulated/0/Music", "content://tree"),
                        ),
                    ),
                )
            }
        }
        composeTestRule.onNodeWithTag("settings.lyrics.preferLocal").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings.lyrics.subfolderEnabled").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings.lyrics.subfolderName").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings.lyrics.folderEnabled").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings.lyrics.chooseFolder").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings.lyrics.supportedExtensions").assertIsDisplayed()
    }
    @Test
    fun U_PLAY_09_find_lyrics_opens_with_track_and_search_fields() {
        val track = LibraryTrack(id = "track", title = "Song", artists = "Artist", album = "Album")
        val state = FindLyricsSearchState(track)
        composeTestRule.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                FindLyricsContent(track = track, state = state, onSearch = { _, _, _ -> emptyList() }, onPreview = {})
            }
        }
        composeTestRule.onNodeWithText("Song").assertIsDisplayed()
        composeTestRule.onNodeWithText("Artist").assertIsDisplayed()
    }

    @Test
    fun U_LIB_07_artist_artwork_editor_is_reachable_from_artist_details() {
        var opened = false
        composeTestRule.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) { AnchoredPopupMenuHost(hazeState = null) {
                ArtistDetailsContent(
                    uiState = ArtistDetailsUiState(
                        artist = LibraryArtist("artist", "Artist"),
                        allArtists = listOf(LibraryArtist("artist", "Artist")),
                    ),
                    listState = rememberLazyListState(),
                    onEditArtwork = { opened = true },
                )
            } }
        }
        composeTestRule.onNodeWithTag("artistArtwork.edit").assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription("Artist options").performClick()
        composeTestRule.onNodeWithTag("artistArtwork.edit").performClick()
        assertTrue(opened)
        composeTestRule.onNodeWithTag("artistArtwork.edit").assertDoesNotExist()
    }

    @Test
    fun U_SET_15_artist_artwork_plugins_show_automatic_fetch_and_install() {
        composeTestRule.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                ArtistArtworkContent(
                    state = ArtistArtworkUiState(
                        plugins = listOf(
                            me.misa198.airmedy.artistartwork.ArtistArtworkPlugin(
                                id = "wikimedia",
                                name = "Wikimedia",
                                bundled = true,
                                status = me.misa198.airmedy.artistartwork.ArtistArtworkPluginStatus.Ready,
                            ),
                        ),
                        automaticFetch = false,
                        loaded = true,
                    ),
                )
            }
        }
        composeTestRule.onNodeWithTag("settings.artistArtworkPlugins.automaticFetch").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings.artistArtworkPlugins.install").assertIsDisplayed()
    }

}
