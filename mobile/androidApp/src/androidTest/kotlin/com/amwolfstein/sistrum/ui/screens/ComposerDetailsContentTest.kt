package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.amwolfstein.sistrum.library.model.LibraryAlbum
import com.amwolfstein.sistrum.library.model.LibraryComposer
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.components.AnchoredPopupMenuHost
import com.amwolfstein.sistrum.ui.components.TrackContextBottomSheetRequest
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ComposerDetailsContentTest {
    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun displaysComposerSummaryAndOpensSelectedAlbum() {
        var selectedAlbumId: String? = null
        var playCount = 0
        var shuffleCount = 0
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    ComposerDetailsContent(
                        uiState =
                            ComposerDetailsUiState(
                                composer = LibraryComposer("glass", "Philip Glass"),
                                albums =
                                    listOf(
                                        LibraryAlbum("album", "Glassworks", "Philip Glass"),
                                        LibraryAlbum("album-2", "Koyaanisqatsi", "Philip Glass"),
                                    ),
                                tracks = List(3) { index -> LibraryTrack("$index", "Track $index", "Philip Glass") },
                            ),
                        listState = rememberLazyListState(),
                        onPlay = { playCount++ },
                        onShuffle = { shuffleCount++ },
                        onAlbumClick = { selectedAlbumId = it.id },
                    )
                }
            }
        }

        composeTestRule.onAllNodesWithText("Philip Glass").onFirst().assertExists()
        composeTestRule.onNodeWithText("2 albums · 3 tracks").assertExists()
        composeTestRule.onNodeWithText("Play").performClick()
        composeTestRule.onNodeWithContentDescription("Shuffle").performClick()
        composeTestRule.onNodeWithText("Glassworks").performClick()
        composeTestRule.onAllNodesWithTag("composer-detail-album-divider").assertCountEquals(3)
        assertEquals(1, playCount)
        assertEquals(1, shuffleCount)
        assertEquals("album", selectedAlbumId)
    }

    @Test
    fun displaysUnavailableStateWhenComposerIsMissing() {
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    ComposerDetailsContent(ComposerDetailsUiState(), listState = rememberLazyListState())
                }
            }
        }

        composeTestRule.onNodeWithText("Composer unavailable").assertExists()
    }

    @Test
    fun doesNotDisplayAnAlbumDividerForOneAlbum() {
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    ComposerDetailsContent(
                        uiState =
                            ComposerDetailsUiState(
                                composer = LibraryComposer("glass", "Philip Glass"),
                                albums = listOf(LibraryAlbum("album", "Glassworks", "Philip Glass")),
                            ),
                        listState = rememberLazyListState(),
                    )
                }
            }
        }

        composeTestRule.onAllNodesWithTag("composer-detail-album-divider").assertCountEquals(2)
    }

    @Test
    fun composerMoreMenuUsesOrderedTracksForPlayNextAndPlaylist() {
        var nextIds: List<String>? = null
        var playlistIds: List<String>? = null
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    ComposerDetailsContent(
                        uiState =
                            ComposerDetailsUiState(
                                composer = LibraryComposer("bach", "Bach"),
                                tracks =
                                    listOf(
                                        LibraryTrack("first", "First", "Artist"),
                                        LibraryTrack("second", "Second", "Artist"),
                                    ),
                            ),
                        listState = rememberLazyListState(),
                        onPlayNext = { nextIds = it },
                        onTrackContextBottomSheet = { request ->
                            playlistIds = (request as TrackContextBottomSheetRequest.Playlist).trackIds
                        },
                    )
                }
            }
        }

        composeTestRule.onNodeWithContentDescription("Composer options").performClick()
        composeTestRule.onNodeWithText("Play next").performClick()
        assertEquals(listOf("first", "second"), nextIds)

        composeTestRule.onNodeWithContentDescription("Composer options").performClick()
        composeTestRule.onNodeWithText("Add to playlist").performClick()
        assertEquals(listOf("first", "second"), playlistIds)
    }
}
