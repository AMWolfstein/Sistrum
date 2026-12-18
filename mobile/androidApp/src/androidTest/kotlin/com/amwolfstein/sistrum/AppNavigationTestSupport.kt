package com.amwolfstein.sistrum

import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.amwolfstein.sistrum.library.model.LibraryArtist
import com.amwolfstein.sistrum.library.model.LibraryComposer
import com.amwolfstein.sistrum.library.model.LibraryGenre
import com.amwolfstein.sistrum.library.model.LibraryPlaylist
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.navigation.FullScreenPlayerQualityBadgeTestTag
import com.amwolfstein.sistrum.ui.screens.InsightTopTrack
import com.amwolfstein.sistrum.ui.screens.InsightUiState
import com.amwolfstein.sistrum.ui.screens.LibraryArtistsUiState
import com.amwolfstein.sistrum.ui.screens.LibraryComposersUiState
import com.amwolfstein.sistrum.ui.screens.LibraryGenresUiState
import com.amwolfstein.sistrum.ui.screens.LibraryTracksUiState
import com.amwolfstein.sistrum.ui.screens.ListeningInsightState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

internal class AppHarness(
    initialState: AppUiState = AppUiState(),
) {
    var state by mutableStateOf(initialState)
        private set
    val intents = mutableListOf<AppIntent>()

    @androidx.compose.runtime.Composable
    fun Render(
        playbackState: PlaybackState = PlaybackState.Idle,
        destinations: AppDestinationModels = AppDestinationModels(),
    ) {
        App(
            uiState = state,
            playback = PlaybackModel(state = playbackState),
            destinations = destinations,
            onIntent = ::dispatch,
        )
    }

    private fun dispatch(intent: AppIntent) {
        intents += intent
        state = reduceAppState(state, intent)
    }
}

internal fun reduceAppState(
    state: AppUiState,
    intent: AppIntent,
): AppUiState =
    when (intent) {
        is AppIntent.SelectDestination -> {
            if (intent.destination == state.selectedDestination) {
                state.copy(destinationStacks = state.destinationStacks + (intent.destination to listOf(AppStackPage.Root)))
            } else {
                state.copy(selectedDestination = intent.destination)
            }
        }

        is AppIntent.OpenPage -> {
            val stack = state.stackFor(intent.page.destination)
            state.copy(
                selectedDestination = intent.page.destination,
                destinationStacks =
                    if (stack.lastOrNull() == intent.page) {
                        state.destinationStacks
                    } else {
                        state.destinationStacks + (intent.page.destination to stack + intent.page)
                    },
            )
        }

        is AppIntent.ShowPageFromRoot -> {
            state.copy(
                selectedDestination = intent.page.destination,
                destinationStacks = state.destinationStacks + (intent.page.destination to listOf(AppStackPage.Root, intent.page)),
            )
        }

        is AppIntent.OpenAlbumDetails -> {
            val stack = state.stackFor(AppDestination.Library)
            state.copy(
                selectedDestination = AppDestination.Library,
                selectedAlbumId = intent.albumId,
                destinationStacks =
                    if (stack.lastOrNull() == AppStackPage.AlbumDetails) {
                        state.destinationStacks
                    } else {
                        state.destinationStacks + (AppDestination.Library to stack + AppStackPage.AlbumDetails)
                    },
            )
        }

        is AppIntent.OpenPlaylistDetails -> {
            val stack = state.stackFor(AppDestination.Library)
            state.copy(
                selectedDestination = AppDestination.Library,
                selectedPlaylistId = intent.playlistId,
                destinationStacks =
                    if (stack.lastOrNull() == AppStackPage.PlaylistDetails) {
                        state.destinationStacks
                    } else {
                        state.destinationStacks + (AppDestination.Library to stack + AppStackPage.PlaylistDetails)
                    },
            )
        }

        is AppIntent.OpenArtistDetails -> {
            val stack = state.stackFor(AppDestination.Library)
            state.copy(
                selectedDestination = AppDestination.Library,
                selectedArtistId = intent.artistId,
                destinationStacks =
                    if (stack.lastOrNull() == AppStackPage.ArtistDetails) {
                        state.destinationStacks
                    } else {
                        state.destinationStacks + (AppDestination.Library to stack + AppStackPage.ArtistDetails)
                    },
            )
        }

        is AppIntent.OpenGenreDetails -> {
            val stack = state.stackFor(AppDestination.Library)
            state.copy(
                selectedDestination = AppDestination.Library,
                selectedGenreId = intent.genreId,
                destinationStacks =
                    if (stack.lastOrNull() == AppStackPage.GenreDetails) {
                        state.destinationStacks
                    } else {
                        state.destinationStacks + (AppDestination.Library to stack + AppStackPage.GenreDetails)
                    },
            )
        }

        is AppIntent.OpenComposerDetails -> {
            val stack = state.stackFor(AppDestination.Library)
            state.copy(
                selectedDestination = AppDestination.Library,
                selectedComposerId = intent.composerId,
                destinationStacks =
                    if (stack.lastOrNull() == AppStackPage.ComposerDetails) {
                        state.destinationStacks
                    } else {
                        state.destinationStacks + (AppDestination.Library to stack + AppStackPage.ComposerDetails)
                    },
            )
        }

        AppIntent.NavigateBack -> {
            val stack = state.stackFor(state.selectedDestination)
            if (stack.size > 1) {
                state.copy(destinationStacks = state.destinationStacks + (state.selectedDestination to stack.dropLast(1)))
            } else {
                state
            }
        }

        is AppIntent.SetThemeMode -> {
            state.copy(themeMode = intent.themeMode)
        }

        is AppIntent.SetReduceTransparency -> {
            state.copy(reduceTransparency = intent.enabled)
        }

        is AppIntent.SetAccentColor -> {
            state.copy(accentColor = intent.hex)
        }

        is AppIntent.SetLanguage -> {
            state.copy(language = intent.language)
        }

        is AppIntent.OpenExternalUrl -> {
            state
        }
    }
