package com.amwolfstein.sistrum.parity.shell

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import com.amwolfstein.sistrum.App
import com.amwolfstein.sistrum.AppDestinationModels
import com.amwolfstein.sistrum.AppIntent
import com.amwolfstein.sistrum.AppStackPage
import com.amwolfstein.sistrum.LibraryDestinationModel
import com.amwolfstein.sistrum.LibraryPlaylistsModel
import com.amwolfstein.sistrum.LibraryTracksModel
import com.amwolfstein.sistrum.MainViewModel
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.settings.AppLanguage
import com.amwolfstein.sistrum.settings.SettingsDefaults
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.settings.ThemeModeStore
import com.amwolfstein.sistrum.ui.screens.LibraryTracksUiState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Create-playlist-from-selection keeps its request and picks across screen recreation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE, qualifiers = "w900dp-h1600dp")
class ShellPlaylistSelectionRestoreParityTest {
    @get:Rule
    val compose = createComposeRule()

    private val viewModel =
        MainViewModel(
            object : ThemeModeStore {
                override val themeMode: Flow<ThemeMode> = flowOf(ThemeMode.Dark)
                override val reduceTransparency: Flow<Boolean> = flowOf(SettingsDefaults.ReduceTransparency)
                override val accentColor: Flow<String> = flowOf(SettingsDefaults.AccentHex)
                override val language: Flow<AppLanguage> = flowOf(SettingsDefaults.Language)

                override suspend fun setThemeMode(themeMode: ThemeMode) = Unit

                override suspend fun setReduceTransparency(enabled: Boolean) = Unit

                override suspend fun setAccentColor(accent: String) = Unit

                override suspend fun setLanguage(language: AppLanguage) = Unit
            },
        )

    private fun text(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    @Test
    fun U_LIB_18_create_playlist_from_selection_survives_rotation_with_its_tracks_and_name() {
        var createdWithTracks: Triple<String, Uri?, List<String>>? = null
        var createdPlain: String? = null
        val tracks =
            listOf(
                LibraryTrack("a", "First Song", "Artist"),
                LibraryTrack("b", "Second Song", "Artist"),
            )
        val destinations =
            AppDestinationModels(
                library =
                    LibraryDestinationModel(
                        tracks =
                            LibraryTracksModel(
                                state = LibraryTracksUiState(tracks = tracks, isLoaded = true),
                            ),
                        playlists =
                            LibraryPlaylistsModel(
                                onCreate = { name, _ -> createdPlain = name },
                                onCreateWithTracks = { name, _, ids -> createdWithTracks = Triple(name, null, ids) },
                            ),
                    ),
            )
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            val state by viewModel.uiState.collectAsState()
            App(uiState = state, destinations = destinations, onIntent = viewModel::dispatch)
        }
        compose.runOnIdle { viewModel.dispatch(AppIntent.ShowPageFromRoot(AppStackPage.LibraryTracks)) }
        compose.waitForIdle()

        compose.onAllNodesWithContentDescription(text(R.string.track_row_more_options))[0].performClick()
        compose.onNodeWithText(text(R.string.selection_start)).performClick()
        compose.onNodeWithTag("track.selection.row.b").performClick()
        compose.onNodeWithTag("track.selection.actions").performClick()
        compose.onNodeWithText(text(R.string.track_context_add_to_playlist)).performClick()
        // Sheets are separate dialog windows on the host runner; invoke the
        // node's click semantics rather than injecting cross-window touches.
        compose
            .onNodeWithText(text(R.string.track_context_create_playlist))
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
        compose.waitForIdle()
        compose.onNodeWithTag("playlist-name-input").performTextInput("Road Trip")
        compose.waitForIdle()

        // Rotation/activity recreation while the create sheet is open.
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithTag("playlist-name-input").assertExists()
        compose
            .onNodeWithTag("playlist-create-button")
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
        compose.waitForIdle()

        compose.runOnIdle {
            assertEquals("Road Trip", createdWithTracks?.first)
            assertEquals(listOf("a", "b"), createdWithTracks?.third)
            assertNull(createdPlain)
        }
    }
}
