package com.amwolfstein.sistrum.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.screens.AlbumLayoutMode
import com.amwolfstein.sistrum.ui.screens.SortOrder
import com.amwolfstein.sistrum.ui.screens.TrackSortOption
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import dev.chrisbanes.haze.rememberHazeState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LibrarySortHeaderButtonTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun opensMenuAndHandlesOptionSelection() {
        var selectedOption: TrackSortOption? = null
        var orderToggled = false

        composeTestRule.setContent {
            val hazeState = rememberHazeState()
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = hazeState) {
                    LibrarySortHeaderButton(
                        hazeState = hazeState,
                        options =
                            listOf(
                                LibrarySortOption(TrackSortOption.Name, com.amwolfstein.sistrum.R.string.sort_name),
                                LibrarySortOption(TrackSortOption.Artist, com.amwolfstein.sistrum.R.string.sort_artist),
                            ),
                        selectedOption = TrackSortOption.Name,
                        sortOrder = SortOrder.Ascending,
                        onSortOptionSelected = { selectedOption = it },
                        onToggleSortOrder = { orderToggled = true },
                    )
                }
            }
        }

        composeTestRule.onNode(hasContentDescription("Sort by")).performClick()

        composeTestRule.onNodeWithText("Artist").assertExists()
        composeTestRule.onNodeWithText("Artist").performClick()
        assertTrue(selectedOption == TrackSortOption.Artist)
    }

    @Test
    fun scrollsToTheLastTrackSortOptionInAShortWindow() {
        var selectedOption: TrackSortOption? = null
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                Box(Modifier.height(240.dp)) {
                    AnchoredPopupMenuHost(hazeState = null) {
                        LibrarySortHeaderButton(
                            hazeState = null,
                            options = TrackSortOption.entries.map { LibrarySortOption(it, it.labelRes) },
                            selectedOption = TrackSortOption.Name,
                            sortOrder = SortOrder.Ascending,
                            onSortOptionSelected = { selectedOption = it },
                            onToggleSortOrder = {},
                        )
                    }
                }
            }
        }

        composeTestRule.onNode(hasContentDescription("Sort by")).performClick()
        composeTestRule.onNodeWithText("Date added").performScrollTo().performClick()
        assertTrue(selectedOption == TrackSortOption.DateAdded)
    }

    @Test
    fun albumDisplayOptionsSelectGridLayout() {
        var selectedLayout: AlbumLayoutMode? = null

        composeTestRule.setContent {
            val hazeState = rememberHazeState()
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = hazeState) {
                    LibrarySortHeaderButton(
                        hazeState = hazeState,
                        options = listOf(LibrarySortOption(TrackSortOption.Name, com.amwolfstein.sistrum.R.string.sort_name)),
                        selectedOption = TrackSortOption.Name,
                        sortOrder = SortOrder.Ascending,
                        onSortOptionSelected = {},
                        onToggleSortOrder = {},
                        layoutMode = AlbumLayoutMode.List,
                        onLayoutModeSelected = { selectedLayout = it },
                    )
                }
            }
        }

        composeTestRule.onNode(hasContentDescription("Album display options")).performClick()
        composeTestRule.onNodeWithText("Grid").performClick()
        assertTrue(selectedLayout == AlbumLayoutMode.Grid)
    }
}
