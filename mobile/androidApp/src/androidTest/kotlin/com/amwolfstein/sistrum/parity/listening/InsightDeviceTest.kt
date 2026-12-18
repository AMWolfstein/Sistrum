package com.amwolfstein.sistrum.parity.listening

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.screens.InsightContent
import com.amwolfstein.sistrum.ui.screens.InsightPeriod
import com.amwolfstein.sistrum.ui.screens.InsightPoint
import com.amwolfstein.sistrum.ui.screens.InsightTopArtist
import com.amwolfstein.sistrum.ui.screens.InsightTopTrack
import com.amwolfstein.sistrum.ui.screens.InsightUiState
import com.amwolfstein.sistrum.ui.screens.LibraryInsightState
import com.amwolfstein.sistrum.ui.screens.ListeningInsightState
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Rule
import org.junit.Test

class InsightDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun U_HOME_03_insight_library_metrics() {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Light) {
                InsightContent(
                    state =
                        InsightUiState(
                            library =
                                LibraryInsightState(
                                    tracks = 6,
                                    albums = 3,
                                    artists = 2,
                                    playlists = 1,
                                    bytes = 6_000,
                                    growth = listOf(InsightPoint("2026-01-01", 6)),
                                ),
                        ),
                    listState = rememberLazyListState(),
                    contentPadding = PaddingValues(),
                    onLibraryPeriodSelected = {},
                    onListeningPeriodSelected = {},
                    onArtistClick = {},
                    onTrackClick = {},
                )
            }
        }
        compose.onNodeWithTag("insight-library-size").assertIsDisplayed()
        compose.onNodeWithTag("insight-playlists").assertIsDisplayed()
        compose.onNodeWithText("6", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun U_HOME_04_insight_listening_metrics() {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Light) {
                InsightContent(
                    state =
                        InsightUiState(
                            listening =
                                ListeningInsightState(
                                    listenedSeconds = 3_600,
                                    plays = 6,
                                    streakDays = 3,
                                    averageSessionSeconds = 80,
                                    activity = listOf(InsightPoint("2026-01-01", 3_600)),
                                    topArtists = listOf(InsightTopArtist("artist", "Artist", null, 3_600)),
                                    topTracks = listOf(InsightTopTrack(LibraryTrack("track", "Track", "Artist"), 6, 3_600)),
                                ),
                        ),
                    listState = rememberLazyListState(),
                    contentPadding = PaddingValues(),
                    onLibraryPeriodSelected = {},
                    onListeningPeriodSelected = {},
                    onArtistClick = {},
                    onTrackClick = {},
                )
            }
        }
        compose.onNodeWithTag("insight-source-filter").assertDoesNotExist()
        compose.onNodeWithTag("insight-listening-period").assertIsDisplayed()
        compose.onNodeWithTag("insight-page").performScrollToNode(hasText("Track"))
        compose.onNodeWithText("Track").assertIsDisplayed()
        compose.onAllNodesWithText("6 plays").onFirst().assertIsDisplayed()
    }
}
