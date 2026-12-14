package me.misa198.airmedy.parity.browse

import android.app.Application
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import me.misa198.airmedy.App
import me.misa198.airmedy.ui.screens.LibraryTracksUiState
import me.misa198.airmedy.sync.LibraryTrack
import me.misa198.airmedy.LibraryTracksModel
import me.misa198.airmedy.LibraryDestinationModel
import me.misa198.airmedy.AppStackPage
import me.misa198.airmedy.AppIntent
import me.misa198.airmedy.AppDestinationModels
import androidx.compose.ui.test.onNodeWithContentDescription
import me.misa198.airmedy.AppDestination
import me.misa198.airmedy.MainViewModel
import me.misa198.airmedy.R
import me.misa198.airmedy.settings.AppLanguage
import me.misa198.airmedy.settings.SettingsDefaults
import me.misa198.airmedy.settings.ThemeMode
import me.misa198.airmedy.settings.ThemeModeStore
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Navigation through the real app shell and its view model. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE, qualifiers = "w900dp-h1600dp")
class HomeNavigationHostTest {
    @get:Rule
    val compose = createComposeRule()

    private val viewModel = MainViewModel(object : ThemeModeStore {
        override val themeMode: Flow<ThemeMode> = flowOf(ThemeMode.Dark)
        override val reduceTransparency: Flow<Boolean> = flowOf(true)
        override val accentColor: Flow<String> = flowOf(SettingsDefaults.AccentHex)
        override val language: Flow<AppLanguage> = flowOf(SettingsDefaults.Language)
        override suspend fun setThemeMode(themeMode: ThemeMode) = Unit
        override suspend fun setReduceTransparency(enabled: Boolean) = Unit
        override suspend fun setAccentColor(hex: String) = Unit
        override suspend fun setLanguage(language: AppLanguage) = Unit
    })

    private fun text(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    private fun showApp() = compose.setContent {
        val state by viewModel.uiState.collectAsState()
        App(uiState = state, onIntent = viewModel::dispatch)
    }

    @Test
    fun U_HOME_01_analytics_opens_inside_home_and_overview_switches_back() {
        showApp()
        compose.onNodeWithText(text(R.string.home_tab_analytics)).performClick()
        compose.onNodeWithTag("insight-page").assertExists()
        // The page title follows the tab, as on desktop: title and tab.
        assertEquals(2, compose.onAllNodesWithText(text(R.string.home_tab_analytics)).fetchSemanticsNodes().size)
        compose.runOnIdle { assertEquals(AppDestination.Home, viewModel.uiState.value.selectedDestination) }
        compose.onNodeWithText(text(R.string.home_tab_overview)).performClick()
        compose.runOnIdle { assertEquals(false, viewModel.uiState.value.homeAnalytics) }
        assertEquals(0, compose.onAllNodesWithTag("insight-page").fetchSemanticsNodes().size)
        compose.onNodeWithText(text(R.string.home_tab_overview)).assertIsSelected()
    }

    @Test
    fun U_HOME_05_recently_added_has_its_own_page_reached_from_the_library_and_back() {
        val played = mutableListOf<String>()
        val destinations = AppDestinationModels(
            library = LibraryDestinationModel(
                tracks = LibraryTracksModel(
                    state = LibraryTracksUiState(
                        recentTracks = listOf(LibraryTrack(id = "new", title = "Newest song", artists = "Singer")),
                        isLoaded = true,
                    ),
                    onRecentTrackClick = { played += it },
                ),
            ),
        )
        compose.setContent {
            val state by viewModel.uiState.collectAsState()
            App(uiState = state, destinations = destinations, onIntent = viewModel::dispatch)
        }
        compose.runOnIdle { viewModel.dispatch(AppIntent.SelectDestination(AppDestination.Library)) }
        compose.onNodeWithTag("recently-added-title").performClick()
        compose.runOnIdle {
            assertEquals(AppStackPage.LibraryRecentlyAdded, viewModel.uiState.value.currentPage)
        }
        // Only the grid: the library's own menu belongs to the root.
        assertEquals(0, compose.onAllNodesWithText(text(R.string.library_artists)).fetchSemanticsNodes().size)
        compose.onNodeWithText("Newest song").performClick()
        compose.runOnIdle { assertEquals(listOf("new"), played) }
        compose.onNodeWithContentDescription(text(R.string.navigate_back)).performClick()
        compose.runOnIdle { assertEquals(AppStackPage.Root, viewModel.uiState.value.currentPage) }
        compose.onNodeWithText(text(R.string.library_artists)).assertExists()
    }
}
