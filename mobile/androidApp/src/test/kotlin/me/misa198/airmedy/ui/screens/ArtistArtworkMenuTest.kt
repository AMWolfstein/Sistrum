package me.misa198.airmedy.ui.screens

import android.app.Application
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import me.misa198.airmedy.settings.ThemeMode
import me.misa198.airmedy.library.model.LibraryArtist
import me.misa198.airmedy.library.model.LibraryTrack
import me.misa198.airmedy.ui.components.AnchoredPopupMenuHost
import me.misa198.airmedy.ui.theme.AirmedyTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE, qualifiers = "w900dp-h1600dp")
class ArtistArtworkMenuTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun editArtistArtworkMovesIntoTheArtistOverflowMenu() {
        var opened = false
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    ArtistDetailsContent(
                        uiState = ArtistDetailsUiState(
                            artist = LibraryArtist("artist", "Muse"),
                            allArtists = listOf(LibraryArtist("artist", "Muse")),
                            tracks = listOf(LibraryTrack("first", "First", "Muse")),
                        ),
                        listState = rememberLazyListState(),
                        onEditArtwork = { opened = true },
                    )
                }
            }
        }

        compose.onNodeWithTag("artistArtwork.edit").assertDoesNotExist()
        compose.onNodeWithContentDescription("Artist options").performClick()
        compose.onNodeWithText("Play next").assertIsDisplayed()
        compose.onNodeWithTag("artistArtwork.edit").assertIsDisplayed()
        compose.onNodeWithTag("artistArtwork.edit").performClick()
        assertTrue(opened)
        compose.onNodeWithTag("artistArtwork.edit").assertDoesNotExist()
    }

    @Test
    fun syncOnlyArtistDoesNotOfferArtworkEditingInTheMenu() {
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    ArtistDetailsContent(
                        uiState = ArtistDetailsUiState(
                            artist = LibraryArtist("artist", "Muse"),
                        ),
                        listState = rememberLazyListState(),
                    )
                }
            }
        }

        compose.onNodeWithContentDescription("Artist options").performClick()
        compose.onNodeWithText("Play next").assertIsDisplayed()
        compose.onNodeWithTag("artistArtwork.edit").assertDoesNotExist()
    }
}
