package me.misa198.airmedy.parity.browse

import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.Modifier
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import me.misa198.airmedy.R
import me.misa198.airmedy.domain.LibrarySettings
import me.misa198.airmedy.domain.WatchedFolder
import me.misa198.airmedy.library.scan.LibraryIssue
import me.misa198.airmedy.library.scan.LibraryPhase
import me.misa198.airmedy.settings.ThemeMode
import me.misa198.airmedy.ui.screens.LibrarySettingsContent
import me.misa198.airmedy.ui.screens.LibrarySettingsUiState
import me.misa198.airmedy.ui.theme.AirmedyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LibrarySettingsDeviceTest {
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun U_SET_05_library_folders_actions_progress_and_failures() {
        var state by mutableStateOf(
            LibrarySettingsUiState(
                isLoaded = true,
                folders = listOf(WatchedFolder("root", "/Music")),
            ),
        )
        var added = 0
        var removed: WatchedFolder? = null
        var relinked: WatchedFolder? = null
        var synced = 0
        var optimized = 0
        var cancelled = 0
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Light) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    LibrarySettingsContent(
                        state = state,
                        onAddFolder = { added++ },
                        onRemoveFolder = { removed = it },
                        onRelinkFolder = { relinked = it },
                        onSync = { synced++ },
                        onOptimizeSearch = { optimized++ },
                        onCancel = { cancelled++ },
                    )
                }
            }
        }

        compose.onNodeWithTag("library.addFolder").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, added) }
        compose.onNodeWithTag("library.sync").performScrollTo().performClick()
        compose.onNodeWithTag("library.optimize").performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText(context.getString(R.string.library_optimize_search_followup)).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, synced)
            assertEquals("Optimize Search dispatches the local rebuild", 1, optimized)
        }

        compose.onNodeWithTag("library.relinkFolder.root").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("root", relinked?.id) }

        compose.onNodeWithTag("library.removeFolder.root").performScrollTo().performClick()
        // The dialog title and its confirm button carry the same label.
        compose.onAllNodes(hasText(context.getString(R.string.library_remove_folder_title)) and hasAnyAncestor(isDialog()))
            .onFirst().assertIsDisplayed()
        compose.onAllNodesWithText(context.getString(R.string.library_remove_folder)).onLast().performClick()
        compose.runOnIdle { assertEquals("root", removed?.id) }

        state = state.copy(
            snapshotBusy = true,
            phase = LibraryPhase.Scanning,
            current = 4,
            total = 10,
            path = "/Music/song.flac",
        )
        compose.onNodeWithText(context.getString(R.string.library_phase_scanning)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.library_progress_count, 4, 10)).assertIsDisplayed()
        compose.onNodeWithTag("library.progress.path").assertTextContains("/Music/song.flac")
        // Busy controls lock, and neither Back nor an outside tap may cancel a
        // scan; only the explicit Cancel button does.
        compose.onNodeWithTag("library.addFolder").assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.library_interval_manual)).assertIsNotEnabled()
        Espresso.pressBack()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(0, cancelled) }
        compose.onNodeWithText(context.getString(R.string.library_phase_scanning)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.cancel)).performClick()
        compose.runOnIdle { assertEquals(1, cancelled) }

        state = state.copy(phase = LibraryPhase.Removing)
        compose.onNodeWithText(context.getString(R.string.cancel)).assertDoesNotExist()

        state = state.copy(
            snapshotBusy = false,
            phase = LibraryPhase.Failed,
            failed = 1,
            issues = listOf(LibraryIssue("/Music/bad.flac", "Unreadable", null)),
        )
        compose.onNodeWithTag("library.failures").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.library_failed_count, 1)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("/Music/bad.flac").performScrollTo().assertIsDisplayed()
        assertFalse(compose.onAllNodesWithText("/Music/song.flac").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun U_SET_07_library_delimiters_interval_and_pending_resync() {
        var state by mutableStateOf(
            LibrarySettingsUiState(
                isLoaded = true,
                folders = listOf(WatchedFolder("root", "/Music")),
                settings = LibrarySettings(),
                pendingResync = true,
            ),
        )
        var saved: LibrarySettings? = null
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Light) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    LibrarySettingsContent(
                        state = state,
                        onSettingsChanged = {
                            saved = it
                            state = state.copy(settings = it)
                        },
                    )
                }
            }
        }

        compose.onNodeWithTag("library.pendingResync").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.library_interval_manual)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals("manual", saved?.interval) }

        compose.onNodeWithTag("library.delimiters.artists.input").performScrollTo().performTextInput("|")
        compose.onNodeWithTag("library.delimiters.artists.add").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(saved?.artists?.contains("|") == true) }

        // Duplicate and overlong tokens stay in the editor with their error and
        // never reach the service.
        val before = saved
        compose.onNodeWithTag("library.delimiters.artists.input").performScrollTo().performTextInput("|")
        compose.onNodeWithTag("library.delimiters.artists.add").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.library_delimiter_error_duplicate)).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(before, saved) }

        compose.onNodeWithTag("library.delimiters.artists.remove.|").performScrollTo().performClick()
        compose.runOnIdle { assertFalse(saved?.artists?.contains("|") == true) }

        compose.onNodeWithTag("library.delimiters.artists.input").performScrollTo().performTextInput("123456")
        compose.onNodeWithTag("library.delimiters.artists.add").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.library_delimiter_error_too_long)).performScrollTo().assertIsDisplayed()
    }
}
