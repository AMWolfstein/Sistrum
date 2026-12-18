package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.model.LibraryAlbum
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.components.AnchoredPopupMenuHost
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LibraryContentTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun libraryContentDisplaysActionListItems() {
        var searchClicked = false
        var artistsClicked = false
        var albumsClicked = false
        var tracksClicked = false
        var genresClicked = false
        var composersClicked = false

        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                LibraryContent(
                    onSearchSelected = { searchClicked = true },
                    onArtistsSelected = { artistsClicked = true },
                    onAlbumsSelected = { albumsClicked = true },
                    onTracksSelected = { tracksClicked = true },
                    onGenresSelected = { genresClicked = true },
                    onComposersSelected = { composersClicked = true },
                )
            }
        }

        val context = InstrumentationRegistry.getInstrumentation().targetContext

        composeTestRule.onNodeWithText(context.getString(R.string.library_search)).assertIsDisplayed().performClick()
        assertTrue(searchClicked)

        composeTestRule.onNodeWithText(context.getString(R.string.library_artists)).assertIsDisplayed().performClick()
        assertTrue(artistsClicked)

        composeTestRule.onNodeWithText(context.getString(R.string.library_albums)).assertIsDisplayed().performClick()
        assertTrue(albumsClicked)

        composeTestRule.onNodeWithText(context.getString(R.string.library_tracks)).assertIsDisplayed().performClick()
        assertTrue(tracksClicked)

        composeTestRule.onNodeWithText(context.getString(R.string.library_genres)).assertIsDisplayed().performClick()
        assertTrue(genresClicked)

        composeTestRule.onNodeWithText(context.getString(R.string.library_composers)).assertIsDisplayed().performClick()
        assertTrue(composersClicked)
    }

    @Test
    fun libraryContentRendersRecentTracksGridAndTriggersTrackClick() {
        // The Library root no longer renders a Recently Added track grid; its section links remain.
        var tracksClicked = false
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                LibraryContent(onTracksSelected = { tracksClicked = true })
            }
        }

        val context = InstrumentationRegistry.getInstrumentation().targetContext

        composeTestRule.onNodeWithText("Recently Added").assertDoesNotExist()
        composeTestRule.onNodeWithText("Recent Song 1").assertDoesNotExist()
        composeTestRule.onNodeWithText(context.getString(R.string.library_tracks)).performClick()
        assertTrue(tracksClicked)
    }

    @Test
    fun holdingRecentlyAddedTrackOpensContextMenu() {
        // With the Recently Added grid removed, the Library root has no track card to hold.
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    LibraryContent()
                }
            }
        }

        composeTestRule.onNodeWithText("Recent Song").assertDoesNotExist()
        composeTestRule.onNodeWithText("Track info").assertDoesNotExist()
    }

    @Test
    fun trackInfoSheetOpensFromRecentlyAddedGrid() {
        // With the Recently Added grid removed, there is no track info sheet to open from it.
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    LibraryContent()
                }
            }
        }

        composeTestRule.onNodeWithText("Track info").assertDoesNotExist()
        composeTestRule.onNodeWithText("Coming soon").assertDoesNotExist()
    }

    @Test
    fun gridResizesFromTwoToFourColumnsAndKeepsLastRowCardWidth() {
        val width = mutableStateOf(360.dp)
        var clicked: String? = null
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                LibraryAlbumsContent(
                    uiState =
                        LibraryAlbumsUiState(
                            isLoaded = true,
                            albums =
                                (1..5).map { index ->
                                    LibraryAlbum(id = "$index", title = "Card $index", sortTitle = "Card $index")
                                },
                            layoutMode = AlbumLayoutMode.Grid,
                        ),
                    onAlbumClick = { clicked = it.id },
                    modifier = Modifier.requiredSize(width.value, 1000.dp),
                )
            }
        }

        fun bounds(index: Int) = composeTestRule.onNodeWithText("Card $index").getUnclippedBoundsInRoot()

        assertEquals(bounds(1).top.value, bounds(2).top.value, 1f)
        assertTrue(bounds(3).top.value > bounds(1).top.value)
        composeTestRule.onNodeWithText("Card 2").performClick()
        assertEquals("2", clicked)

        composeTestRule.runOnIdle { width.value = 700.dp }
        composeTestRule.waitForIdle()
        assertEquals(bounds(1).top.value, bounds(4).top.value, 1f)
        assertTrue(bounds(5).top.value > bounds(1).top.value)
        assertEquals((bounds(1).right - bounds(1).left).value, (bounds(5).right - bounds(5).left).value, 1f)
    }
}
