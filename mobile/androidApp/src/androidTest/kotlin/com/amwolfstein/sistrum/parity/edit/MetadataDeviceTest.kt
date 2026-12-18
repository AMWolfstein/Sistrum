package com.amwolfstein.sistrum.parity.edit

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.amwolfstein.sistrum.domain.MetadataUpdate
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.components.TrackInfoContent
import com.amwolfstein.sistrum.ui.screens.MetadataEditContent
import com.amwolfstein.sistrum.ui.screens.MetadataEditUiState
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MetadataDeviceTest {
    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun U_PLAY_10_metadata_editor_shows_info_and_lyrics_and_saves() {
        var saved = false
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                MetadataEditContent(
                    state =
                        MetadataEditUiState(
                            trackId = "track",
                            ready = true,
                            draft = MetadataUpdate(title = "Track", artist = "Artist", albumTitle = "Album"),
                            numbers =
                                mapOf(
                                    MetadataEditUiState.NumberField.Bpm to "120",
                                    MetadataEditUiState.NumberField.TrackNumber to "1",
                                ),
                        ),
                    onUpdate = {},
                    onNumber = { _, _ -> },
                    onChooseArtwork = {},
                    onRemoveArtwork = {},
                    onExportArtwork = {},
                    onSaveOriginal = {},
                    onSave = { saved = true },
                    onRetry = {},
                    onDismiss = {},
                )
            }
        }
        composeTestRule.onNodeWithTag("metadata.title").performScrollTo().assertIsDisplayed()
        // The form scrolls inside the dialog, which scrolls too: drag the dialog first.
        composeTestRule.onNodeWithTag("metadata.tab.info").performTouchInput { swipeUp(startY = bottom, endY = bottom - 600f) }
        composeTestRule.onNodeWithTag("metadata.bpm").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("metadata.save").performClick()
        assertTrue(saved)
        composeTestRule.onNodeWithTag("metadata.tab.lyrics").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("metadata.lyrics").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun D_11_D_17_track_info_shows_the_path_and_open_share_actions() {
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                TrackInfoContent(
                    track =
                        LibraryTrack(
                            id = "track",
                            title = "Track",
                            artists = "Artist",
                            metadataJson = """{"format":"flac"}""",
                            audioPath = "/Music/Track.flac",
                        ),
                    onEditMetadata = {},
                    onOpenFile = {},
                    onShareFile = {},
                )
            }
        }
        composeTestRule.onNodeWithTag("trackInfo.openFile").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("trackInfo.shareFile").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("/Music/Track.flac").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun U_PLAY_08_track_info_offers_edit_open_and_share() {
        var edited = false
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                TrackInfoContent(
                    track =
                        LibraryTrack(
                            id = "track",
                            title = "Track",
                            artists = "Artist",
                            metadataJson = """{"duration":245,"format":"flac","file_path":"/Music/Track.flac"}""",
                            audioPath = "/Music/Track.flac",
                        ),
                    onEditMetadata = { edited = true },
                    onOpenFile = {},
                    onShareFile = {},
                )
            }
        }
        composeTestRule.onNodeWithTag("trackInfo.editMetadata").performClick()
        assertTrue(edited)
        composeTestRule.onNodeWithTag("trackInfo.openFile").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("trackInfo.shareFile").performScrollTo().assertIsDisplayed()
    }
}
