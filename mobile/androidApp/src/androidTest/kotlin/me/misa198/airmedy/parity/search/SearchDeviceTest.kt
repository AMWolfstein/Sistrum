package me.misa198.airmedy.parity.search

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import me.misa198.airmedy.settings.ThemeMode
import me.misa198.airmedy.library.model.LibraryArtist
import me.misa198.airmedy.library.model.LibraryTrack
import me.misa198.airmedy.ui.screens.LibrarySearchContent
import me.misa198.airmedy.ui.screens.LibrarySearchUiState
import me.misa198.airmedy.ui.theme.AirmedyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Device row U-LIB-17; host query coverage lives in SearchParityTest. */
class SearchDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun U_LIB_17_search_screen_shows_local_results_and_routes_a_track_tap() {
        var played: String? = null
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                LibrarySearchContent(
                    uiState = LibrarySearchUiState(
                        query = "blue",
                        resultsQuery = "blue",
                        tracks = listOf(LibraryTrack(id = "t", title = "Blue", artists = "Blue Band", album = "Blue Album")),
                        artists = listOf(LibraryArtist(id = "a", name = "Blue Band")),
                    ),
                    onTrackClick = { played = it },
                )
            }
        }
        compose.onNodeWithText("Blue").assertExists()
        // The band appears both as the track subtitle and as an artist result.
        compose.onAllNodesWithText("Blue Band").assertCountEquals(2)
        compose.onNodeWithText("Blue").performClick()
        compose.runOnIdle { assertEquals("t", played) }
    }
}
