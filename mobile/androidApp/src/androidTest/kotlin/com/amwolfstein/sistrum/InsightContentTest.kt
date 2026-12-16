package com.amwolfstein.sistrum

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.ui.screens.InsightPeriod
import com.amwolfstein.sistrum.ui.screens.InsightLineChart
import com.amwolfstein.sistrum.ui.screens.InsightDonut
import com.amwolfstein.sistrum.ui.screens.InsightPoint
import com.amwolfstein.sistrum.ui.screens.InsightSourceFilter
import com.amwolfstein.sistrum.ui.screens.InsightSourceOption
import com.amwolfstein.sistrum.ui.screens.InsightTopTrack
import com.amwolfstein.sistrum.ui.screens.InsightTopArtist
import com.amwolfstein.sistrum.ui.screens.InsightUiState
import com.amwolfstein.sistrum.ui.screens.LibraryInsightState
import com.amwolfstein.sistrum.ui.screens.ListeningInsightState
import com.amwolfstein.sistrum.ui.theme.AirmedyTheme
import com.amwolfstein.sistrum.ui.theme.LocalAirmedyColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class InsightContentTest {
    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun insightReplacesPlaceholderAndExposesFiltersAndExpandableTracks() {
        var state by mutableStateOf(
            InsightUiState(
                sourceOptions = listOf(
                    InsightSourceOption(InsightSourceFilter.All),
                    InsightSourceOption(InsightSourceFilter.ThisPhone),
                    InsightSourceOption(InsightSourceFilter.Device("other"), "Other phone"),
                ),
                library = LibraryInsightState(tracks = 6),
                listening = ListeningInsightState(
                    listenedSeconds = 3_600,
                    topArtists = listOf(InsightTopArtist("artist-1", "Artist name", null, 60)),
                    topTracks = (1..6).map { index ->
                        InsightTopTrack(LibraryTrack("track-$index", "Track $index", "Artist"), index, index * 60)
                    },
                ),
            ),
        )
        composeTestRule.setContent {
            App(
                uiState = AppUiState(selectedDestination = AppDestination.Insight),
                destinations = AppDestinationModels(
                    insight = InsightDestinationModel(
                        state = state,
                        onListeningPeriodSelected = { state = state.copy(listeningPeriod = it) },
                        onSourceSelected = { state = state.copy(sourceFilter = it) },
                    ),
                ),
            )
        }

        composeTestRule.onNodeWithTag("insight-page").assertIsDisplayed()
        val libraryWidth = composeTestRule.onNodeWithTag("insight-library-size").fetchSemanticsNode().boundsInRoot.width
        val playlistWidth = composeTestRule.onNodeWithTag("insight-playlists").fetchSemanticsNode().boundsInRoot.width
        assertTrue(libraryWidth > playlistWidth)
        composeTestRule.onAllNodesWithText("Insight will appear here.").assertCountEquals(0)
        // The listening filters are in a later lazy item; the first "7D" belongs to the library section.
        composeTestRule.onNodeWithTag("insight-page").performScrollToNode(hasTestTag("insight-listening-period"))
        composeTestRule.onNodeWithTag("insight-listening-period").performClick()
        composeTestRule.onNodeWithText("30D").performClick()
        assertEquals(InsightPeriod.ThirtyDays, state.listeningPeriod)
        composeTestRule.onNodeWithText("All devices").performClick()
        composeTestRule.onNodeWithText("Other phone").performClick()
        assertEquals(InsightSourceFilter.Device("other"), state.sourceFilter)
        composeTestRule.onNodeWithTag("insight-page").performScrollToNode(hasText("Artist name"))
        composeTestRule.onNodeWithText("Artist name").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Track 6").assertCountEquals(0)
        composeTestRule.onNodeWithTag("insight-top-tracks-toggle").performScrollTo()
        // The top artist card shows the same duration, so take the track row, which comes later.
        composeTestRule.onAllNodesWithText("1 min").onLast().assertIsDisplayed()
        composeTestRule.onNodeWithText("1 plays").assertIsDisplayed()
        composeTestRule.onNode(hasContentDescription("Track options")).assertDoesNotExist()
        composeTestRule.onAllNodesWithTag("insight-track-divider").assertCountEquals(4)
        // Lift the toggle clear of the bottom navigation before tapping it.
        composeTestRule.onNodeWithTag("insight-page").performTouchInput { swipeUp() }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("insight-top-tracks-toggle").performClick()
        composeTestRule.onNodeWithTag("insight-page").performScrollToNode(hasText("Track 6"))
        composeTestRule.onNodeWithText("Track 6").assertIsDisplayed()
    }

    @Test
    fun failedInsightShowsRetryInsteadOfEmptyMetricCards() {
        var retries = 0
        var state by mutableStateOf(
            InsightUiState(libraryFailed = true, listeningFailed = true),
        )
        composeTestRule.setContent {
            App(
                uiState = AppUiState(selectedDestination = AppDestination.Insight),
                destinations = AppDestinationModels(
                    insight = InsightDestinationModel(
                        state = state,
                        onRetry = {
                            retries++
                            state = state.copy(libraryFailed = false, listeningFailed = false)
                        },
                    ),
                ),
            )
        }
        composeTestRule.onNodeWithTag("insight-error").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("insight-library-size").assertCountEquals(0)
        composeTestRule.onNodeWithTag("insight-library-period").assertIsDisplayed()
        composeTestRule.onNodeWithTag("insight-source-filter").assertIsDisplayed()
        composeTestRule.onNodeWithTag("insight-listening-period").assertIsDisplayed()
        composeTestRule.onNodeWithTag("insight-retry").performClick()
        assertEquals(1, retries)
        composeTestRule.onNodeWithTag("insight-library-size").assertIsDisplayed()
    }

    @Test
    fun libraryGrowthChartDoesNotScrollForLongRanges() {
        composeTestRule.setContent {
            AirmedyTheme(ThemeMode.Dark) { InsightLineChart((1..31).map { InsightPoint(it.toString(), it) }, "Library growth") }
        }

        composeTestRule.onNodeWithContentDescription("Library growth").assert(!hasScrollAction())
    }

    @Test
    fun libraryGrowthChartDisplaysASingleDataPoint() {
        composeTestRule.setContent {
            AirmedyTheme(ThemeMode.Dark) { InsightLineChart(listOf(InsightPoint("2026", 1)), "Single library growth point") }
        }

        composeTestRule.onNodeWithContentDescription("Single library growth point").assertIsDisplayed()
    }

    @Test
    fun donutChartDisplaysASingleValue() {
        composeTestRule.setContent {
            AirmedyTheme(ThemeMode.Dark) { InsightDonut(listOf(1 to LocalAirmedyColors.current.primary), "1", "Single donut value") }
        }

        composeTestRule.onNodeWithContentDescription("Single donut value").assertIsDisplayed()
    }
}
