package com.amwolfstein.sistrum.parity.analysis

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.core.app.ApplicationProvider
import com.amwolfstein.sistrum.App
import com.amwolfstein.sistrum.AppDestination
import com.amwolfstein.sistrum.AppDestinationModels
import com.amwolfstein.sistrum.AppHarness
import com.amwolfstein.sistrum.AppUiState
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.SettingsDestinationModel
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.analysis.AnalysisComponents
import com.amwolfstein.sistrum.library.analysis.AnalysisFailure
import com.amwolfstein.sistrum.library.analysis.AnalysisProgress
import com.amwolfstein.sistrum.library.analysis.AnalysisSettings
import com.amwolfstein.sistrum.player.NormalizationMode
import com.amwolfstein.sistrum.player.NormalizationSettings
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.components.AnchoredPopupMenuHost
import com.amwolfstein.sistrum.ui.screens.AnalysisSettingsUiState
import com.amwolfstein.sistrum.ui.screens.LibraryAnalysisActions
import com.amwolfstein.sistrum.ui.screens.LibrarySettingsContent
import com.amwolfstein.sistrum.ui.screens.LibrarySettingsUiState
import com.amwolfstein.sistrum.ui.screens.VolumeNormalizationContent
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Settings → Library → Analysis and Settings → Playback → Volume normalization. Never run by the host gate. */
class AnalysisSettingsDeviceTest {
    @get:Rule val compose = createComposeRule()

    private fun label(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun analysisState(enabled: Boolean) =
        AnalysisSettingsUiState(
            settings =
                AnalysisSettings(
                    enabled = enabled,
                    workers = 2,
                    moodVersion = 2,
                    formulaVersion = 2,
                    generation = 4,
                    percentileGeneration = 4,
                ),
            maxWorkers = 4,
            isLoaded = true,
            workerChoice = 2,
        )

    @Test
    fun U_SET_06_D_16_library_analysis_toggle_progress_failures_workers_and_resume() {
        var analysis by mutableStateOf(analysisState(enabled = false))
        var toggled: Boolean? = null
        var chosen = 0
        var committed = 0
        var retried = 0
        var resumed = 0
        var dismissed = 0
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Light) {
                AnchoredPopupMenuHost(hazeState = null) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        LibrarySettingsContent(
                            state = LibrarySettingsUiState(isLoaded = true, folders = listOf(WatchedFolder("root", "/Music"))),
                            analysis = analysis,
                            analysisActions =
                                LibraryAnalysisActions(
                                    onEnabledChanged = { toggled = it },
                                    onWorkersChanged = { chosen = it },
                                    onWorkersCommitted = { committed++ },
                                    onRetry = { retried++ },
                                    onResume = { resumed++ },
                                    onErrorDismissed = { dismissed++ },
                                ),
                        )
                    }
                }
            }
        }
        compose
            .onNodeWithTag("analysis.enabled")
            .performScrollTo()
            .assertIsOff()
            .performClick()
        compose.runOnIdle { assertEquals(true, toggled) }
        // Workers are off until analysis is on (desktop `.disabled(!enabled)`).
        compose.onNodeWithTag("analysis.workers").assertIsNotEnabled()
        analysis =
            analysisState(enabled = true).copy(
                progress =
                    AnalysisProgress(
                        done = 1,
                        total = 3,
                        libraryDone = 1,
                        libraryTotal = 4,
                        failed = 1,
                        state = AnalysisProgress.State.Analyzing,
                    ),
                failures = listOf(AnalysisFailure("t1", "Broken", "/Music/broken.wav", AnalysisComponents.All)),
                paused = true,
            )
        compose.onNodeWithTag("analysis.enabled").assertIsOn()
        compose.onNodeWithTag("analysis.analyzing").assertIsDisplayed()
        compose.onNodeWithTag("analysis.progress").assertTextContains("1", substring = true)
        compose.onNodeWithText("Broken").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("analysis.retry").performScrollTo().performClick()
        compose.onNodeWithTag("analysis.resume").performScrollTo().performClick()
        compose
            .onNodeWithTag("analysis.workers")
            .performScrollTo()
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(4f) }
        compose.runOnIdle {
            assertEquals(1, retried)
            assertEquals(1, resumed)
            assertEquals(4, chosen)
        }
        // D-16: battery saver or heat holds the pass and says so.
        analysis = analysis.copy(throttled = true)
        compose.onNodeWithTag("analysis.throttled").performScrollTo().assertIsDisplayed()
        // Busy disables every control while a command runs.
        analysis = analysis.copy(busy = true)
        compose.onNodeWithTag("analysis.enabled").assertIsNotEnabled()
        compose.onNodeWithTag("analysis.retry").assertIsNotEnabled()
        compose.onNodeWithTag("analysis.workers").assertIsNotEnabled()
        analysis = analysis.copy(busy = false, error = "disk full")
        compose.onNodeWithText("disk full").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.ok)).performClick()
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test
    fun U_SET_11_volume_normalization_needs_analysis_and_edits_mode_target_and_clip() {
        var available by mutableStateOf(false)
        var settings by mutableStateOf(NormalizationSettings())
        val app = AppHarness(AppUiState(selectedDestination = AppDestination.Settings))
        compose.setContent {
            app.Render(
                destinations =
                    AppDestinationModels(
                        settings =
                            SettingsDestinationModel(
                                normalizationAvailable = available,
                                normalization = settings,
                                onNormalizationChanged = { edit -> settings = settings.edit() },
                            ),
                    ),
            )
        }
        compose.onNodeWithContentDescription(label(R.string.settings_playback)).performClick()
        compose.onNodeWithContentDescription(label(R.string.playback_volume_normalization)).performClick()
        compose.onNodeWithTag("normalization.requiresAnalysis").assertIsDisplayed()
        compose.onNodeWithTag("playback.normalization").assertIsNotEnabled()
        compose.onNodeWithTag("normalization.target").assertIsNotEnabled()
        available = true
        compose.onNodeWithTag("playback.normalization").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(true, settings.enabled) }
        compose.onNodeWithText(label(R.string.normalization_track_mode)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.normalization_album_mode)).performClick()
        compose.runOnIdle { assertEquals(NormalizationMode.Album, settings.mode) }
        compose
            .onNodeWithTag("normalization.target")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(-10f) }
        compose.runOnIdle { assertEquals(-10f, settings.targetLufs, 0f) }
        compose.onNodeWithTag("normalization.targetValue").assertTextContains("-10", substring = true)
        compose
            .onNodeWithTag("normalization.preventClip")
            .performScrollTo()
            .assertIsOn()
            .performClick()
        compose.runOnIdle { assertEquals(false, settings.preventClip) }
    }

    @Test
    fun U_SET_11_a_second_drag_keeps_album_mode_and_prevent_clip() {
        var settings by mutableStateOf(NormalizationSettings(enabled = true))
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Light) {
                AnchoredPopupMenuHost(hazeState = null) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        VolumeNormalizationContent(
                            normalizationAvailable = true,
                            normalization = settings,
                            onNormalizationChanged = { edit -> settings = settings.edit() },
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag("normalization.target").performTouchInput { swipeRight() }
        compose.onNodeWithText(label(R.string.normalization_track_mode)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.normalization_album_mode)).performClick()
        compose.onNodeWithTag("normalization.preventClip").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(NormalizationMode.Album, settings.mode)
            assertEquals(false, settings.preventClip)
        }
        compose.onNodeWithTag("normalization.target").performScrollTo().performTouchInput { swipeLeft() }
        compose.runOnIdle {
            assertEquals(NormalizationMode.Album, settings.mode)
            assertEquals(false, settings.preventClip)
        }
    }
}
