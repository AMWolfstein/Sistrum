package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class WorkerCountSliderTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun boundsAreBelowTheWorkerTrackAndTapsSelectDiscreteCounts() {
        var selectedWorkers by mutableStateOf(2)
        var committed = 0
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Light) {
                WorkerCountSlider(
                    workers = selectedWorkers,
                    maxWorkers = 4,
                    contentDescription = "Concurrent Workers",
                    enabled = true,
                    onWorkersChanged = { selectedWorkers = it },
                    onWorkersCommitted = { committed++ },
                    modifier =
                        androidx.compose.ui.Modifier
                            .width(280.dp),
                )
            }
        }

        val trackBounds =
            composeTestRule
                .onNodeWithTag(WorkerCountSliderTrackTag)
                .assertIsEnabled()
                .fetchSemanticsNode()
                .boundsInRoot
        val minimumBounds =
            composeTestRule
                .onNodeWithTag(WorkerCountSliderMinimumTag)
                .fetchSemanticsNode()
                .boundsInRoot
        val maximumBounds =
            composeTestRule
                .onNodeWithTag(WorkerCountSliderMaximumTag)
                .fetchSemanticsNode()
                .boundsInRoot

        assertTrue(minimumBounds.top >= trackBounds.bottom)
        assertTrue(maximumBounds.top >= trackBounds.bottom)
        assertTrue(
            (trackBounds.right - trackBounds.left) >
                (minimumBounds.right - minimumBounds.left) + (maximumBounds.right - maximumBounds.left),
        )

        composeTestRule
            .onNodeWithTag(WorkerCountSliderTrackTag)
            .performTouchInput { click(centerRight - Offset(2f, 0f)) }
        composeTestRule.runOnIdle {
            assertEquals(4, selectedWorkers)
            assertEquals(1, committed)
        }

        composeTestRule
            .onNodeWithTag(WorkerCountSliderTrackTag)
            .performTouchInput { click(centerLeft + Offset(2f, 0f)) }
        composeTestRule.runOnIdle {
            assertEquals(1, selectedWorkers)
            assertEquals(2, committed)
        }
    }

    @Test
    fun disabledWorkerSliderKeepsItsValue() {
        var selectedWorkers by mutableStateOf(3)
        var committed = 0
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Light) {
                WorkerCountSlider(
                    workers = selectedWorkers,
                    maxWorkers = 4,
                    contentDescription = "Concurrent Workers",
                    enabled = false,
                    onWorkersChanged = { selectedWorkers = it },
                    onWorkersCommitted = { committed++ },
                    modifier =
                        androidx.compose.ui.Modifier
                            .width(280.dp),
                )
            }
        }

        composeTestRule
            .onNodeWithTag(WorkerCountSliderTrackTag)
            .assertIsNotEnabled()
            .performTouchInput { click(centerRight - Offset(2f, 0f)) }
        composeTestRule.runOnIdle {
            assertEquals(3, selectedWorkers)
            assertEquals(0, committed)
        }
    }
}
