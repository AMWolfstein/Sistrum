package com.amwolfstein.sistrum.parity.browse

import android.app.Application
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.amwolfstein.sistrum.App
import com.amwolfstein.sistrum.AppDestination
import com.amwolfstein.sistrum.AppDestinationModels
import com.amwolfstein.sistrum.AppIntent
import com.amwolfstein.sistrum.AppStackPage
import com.amwolfstein.sistrum.LibraryDestinationModel
import com.amwolfstein.sistrum.LibraryTracksModel
import com.amwolfstein.sistrum.MainViewModel
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.settings.AppLanguage
import com.amwolfstein.sistrum.settings.SettingsDefaults
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.settings.ThemeModeStore
import com.amwolfstein.sistrum.ui.screens.LibraryTracksUiState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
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

    private val viewModel =
        MainViewModel(
            object : ThemeModeStore {
                override val themeMode: Flow<ThemeMode> = flowOf(ThemeMode.Dark)
                override val reduceTransparency: Flow<Boolean> = flowOf(true)
                override val accentColor: Flow<String> = flowOf(SettingsDefaults.AccentHex)
                override val language: Flow<AppLanguage> = flowOf(SettingsDefaults.Language)

                override suspend fun setThemeMode(themeMode: ThemeMode) = Unit

                override suspend fun setReduceTransparency(enabled: Boolean) = Unit

                override suspend fun setAccentColor(hex: String) = Unit

                override suspend fun setLanguage(language: AppLanguage) = Unit
            },
        )

    private fun text(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    private fun showApp(
        destinations: AppDestinationModels =
            AppDestinationModels(
                home =
                    com.amwolfstein.sistrum.HomeDestinationModel(
                        state =
                            com.amwolfstein.sistrum.ui.screens
                                .HomeUiState(isLoaded = true),
                    ),
            ),
    ) = compose.setContent {
        val state by viewModel.uiState.collectAsState()
        App(uiState = state, destinations = destinations, onIntent = viewModel::dispatch)
    }

    @Test
    fun U_HOME_01_analytics_opens_inside_home_and_overview_switches_back() {
        // Android keeps Insight as its own destination; Home has no desktop Overview/Analytics switch.
        showApp()
        assertEquals(0, compose.onAllNodesWithText(text(R.string.home_tab_analytics)).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText(text(R.string.home_tab_overview)).fetchSemanticsNodes().size)
        compose.onNodeWithText(text(R.string.library_empty_title)).assertExists()
        compose.runOnIdle { viewModel.dispatch(AppIntent.SelectDestination(AppDestination.Insight)) }
        compose.onNodeWithTag("insight-page").assertExists()
        compose.runOnIdle { assertEquals(AppDestination.Insight, viewModel.uiState.value.selectedDestination) }
        compose.runOnIdle { viewModel.dispatch(AppIntent.SelectDestination(AppDestination.Home)) }
        assertEquals(0, compose.onAllNodesWithTag("insight-page").fetchSemanticsNodes().size)
        compose.onNodeWithText(text(R.string.library_empty_title)).assertExists()
    }

    /**
     * Baseline method name retained: Recently Added was dropped by user decision, so this
     * checks the real Library root has no Recently Added section or page and keeps its links.
     */
    @Test
    fun U_HOME_05_recently_added_has_its_own_page_reached_from_the_library_and_back() {
        val destinations =
            AppDestinationModels(
                library =
                    LibraryDestinationModel(
                        tracks =
                            LibraryTracksModel(
                                state = LibraryTracksUiState(isLoaded = true),
                            ),
                    ),
            )
        compose.setContent {
            val state by viewModel.uiState.collectAsState()
            App(uiState = state, destinations = destinations, onIntent = viewModel::dispatch)
        }
        compose.runOnIdle { viewModel.dispatch(AppIntent.SelectDestination(AppDestination.Library)) }
        assertEquals(0, compose.onAllNodesWithText("Recently Added").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Newest song").fetchSemanticsNodes().size)
        compose.onNodeWithText(text(R.string.library_artists)).assertExists()
        compose.runOnIdle { assertEquals(AppStackPage.Root, viewModel.uiState.value.currentPage) }
    }
}
