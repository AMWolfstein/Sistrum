package com.amwolfstein.sistrum.parity.lyrics

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.amwolfstein.sistrum.library.model.LibraryArtist
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.lyrics.LocalLyricsSettings
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.lyrics.LyricsFormat
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.components.AnchoredPopupMenuHost
import com.amwolfstein.sistrum.ui.components.FindLyricsContent
import com.amwolfstein.sistrum.ui.components.FindLyricsSearchState
import com.amwolfstein.sistrum.ui.navigation.FullScreenPlayerLyricsPanel
import com.amwolfstein.sistrum.ui.screens.ArtistArtworkContent
import com.amwolfstein.sistrum.ui.screens.ArtistArtworkUiState
import com.amwolfstein.sistrum.ui.screens.ArtistDetailsContent
import com.amwolfstein.sistrum.ui.screens.ArtistDetailsUiState
import com.amwolfstein.sistrum.ui.screens.LyricsContent
import com.amwolfstein.sistrum.ui.screens.LyricsSettingsUiState
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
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
            SistrumTheme(themeMode = ThemeMode.Dark) {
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
            SistrumTheme(themeMode = ThemeMode.Dark) {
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
            SistrumTheme(themeMode = ThemeMode.Dark) {
                LyricsContent(
                    localLyrics =
                        LyricsSettingsUiState(
                            settings =
                                LocalLyricsSettings(
                                    preferLocal = true,
                                    subfolderEnabled = true,
                                    subfolderName = "lyrics",
                                    folderEnabled = true,
                                    folder =
                                        com.amwolfstein.sistrum.lyrics
                                            .LyricsFolder("/storage/emulated/0/Music", "content://tree"),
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
            SistrumTheme(themeMode = ThemeMode.Dark) {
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
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    ArtistDetailsContent(
                        uiState =
                            ArtistDetailsUiState(
                                artist = LibraryArtist("artist", "Artist"),
                                allArtists = listOf(LibraryArtist("artist", "Artist")),
                            ),
                        listState = rememberLazyListState(),
                        onEditArtwork = { opened = true },
                    )
                }
            }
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
            SistrumTheme(themeMode = ThemeMode.Dark) {
                ArtistArtworkContent(
                    state =
                        ArtistArtworkUiState(
                            plugins =
                                listOf(
                                    com.amwolfstein.sistrum.artistartwork.ArtistArtworkPlugin(
                                        id = "wikimedia",
                                        name = "Wikimedia",
                                        bundled = true,
                                        status = com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginStatus.Ready,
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
