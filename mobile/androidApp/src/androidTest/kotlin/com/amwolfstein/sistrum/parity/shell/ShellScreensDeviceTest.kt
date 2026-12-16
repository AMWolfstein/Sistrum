package com.amwolfstein.sistrum.parity.shell

import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import com.amwolfstein.sistrum.AppDestination
import com.amwolfstein.sistrum.AppStackPage
import com.amwolfstein.sistrum.AppUiState
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.ui.navigation.FullScreenPlayerControlsTestTag
import com.amwolfstein.sistrum.ui.navigation.FullScreenPlayerMuteTestTag
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Mini player, full-screen player, its panels and phone navigation through the real app screen. */
class ShellScreensDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()
    private val harness = ShellHarness(AppUiState(selectedDestination = AppDestination.Library))

    private fun show() {
        harness.playback = shellPlayback(calls)
        compose.setContent { harness.Render() }
    }

    private fun openFullScreen() {
        compose.onNodeWithText(shellItem.title).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(FullScreenPlayerControlsTestTag).assertIsDisplayed()
    }

    private fun back() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun click(description: Int) =
        compose.onAllNodesWithContentDescription(string(description)).onFirst().performClick()

    @Test
    fun U_SHELL_05_U_PLAY_01_U_PLAY_02_the_mini_player_sits_under_every_page_and_drives_the_player() {
        show()
        compose.onNodeWithText(shellItem.title).assertIsDisplayed()
        click(R.string.player_previous)
        click(R.string.player_pause)
        click(R.string.player_next)
        compose.runOnIdle { assertEquals(listOf("previous", "playPause", "next"), calls) }
    }

    @Test
    fun U_SHELL_01_U_SHELL_11_D_02_the_main_screen_and_the_mini_player_switch_without_losing_the_page() {
        show()
        openFullScreen()
        back()
        compose.onNodeWithTag(FullScreenPlayerControlsTestTag).assertDoesNotExist()
        compose.onNodeWithText(shellItem.title).assertIsDisplayed()
        assertEquals(AppDestination.Library, harness.state.selectedDestination)
    }

    @Test
    fun U_SHELL_07_U_PLAY_03_D_18_the_full_screen_player_slides_over_and_is_dragged_away() {
        show()
        openFullScreen()
        compose.onNodeWithTag("phone_player_layout").performTouchInput { swipeDown() }
        compose.waitForIdle()
        compose.onNodeWithTag(FullScreenPlayerControlsTestTag).assertDoesNotExist()
    }

    @Test
    fun U_PLAY_04_D_19_full_screen_artwork_can_be_square_or_a_spinning_record() {
        show()
        openFullScreen()
        compose.onNodeWithTag("vinyl_artwork").assertDoesNotExist()
        // A spinning record animates forever, so the clock is stepped by hand.
        compose.mainClock.autoAdvance = false
        harness.playback = shellPlayback(calls).copy(vinylArtwork = true)
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithTag("vinyl_artwork").assertExists()
    }

    @Test
    fun U_SHELL_06_D_APP_12_U_PLAY_07_the_queue_and_lyrics_panels_toggle_and_replace_each_other() {
        show()
        openFullScreen()
        click(R.string.player_queue)
        compose.waitForIdle()
        compose.onNodeWithTag("full_screen_queue_panel_header").assertExists()
        click(R.string.player_lyrics)
        compose.waitForIdle()
        compose.onNodeWithTag("full_screen_queue_panel_header").assertDoesNotExist()
        click(R.string.player_lyrics)
        compose.waitForIdle()
        compose.onNodeWithTag(FullScreenPlayerControlsTestTag).assertIsDisplayed()
    }

    @Test
    fun D_20_controls_that_desktop_shows_on_hover_are_always_reachable_by_touch() {
        show()
        openFullScreen()
        compose.onNodeWithTag(FullScreenPlayerMuteTestTag).performClick()
        compose.runOnIdle { assertEquals(listOf("mute"), calls) }
    }

    @Test
    fun U_SHELL_02_D_01_phone_navigation_reaches_the_sidebar_sections() {
        harness.playback = com.amwolfstein.sistrum.PlaybackModel()
        compose.setContent { harness.Render() }
        compose.onNodeWithText(string(R.string.library_artists)).performClick()
        compose.waitForIdle()
        assertEquals(AppStackPage.LibraryArtists, harness.state.stackFor(AppDestination.Library).last())
        back()
        assertEquals(AppStackPage.Root, harness.state.stackFor(AppDestination.Library).last())
        compose.onNodeWithContentDescription(string(R.string.destination_settings)).performClick()
        compose.waitForIdle()
        assertEquals(AppDestination.Settings, harness.state.selectedDestination)
    }

    @Test
    fun U_SHELL_10_D_APP_11_the_search_command_opens_search_and_back_dismisses_overlays_first() {
        show()
        openFullScreen()
        back()
        harness.searchRequest = 1
        compose.waitForIdle()
        assertEquals(AppDestination.Library, harness.state.selectedDestination)
        assertEquals(AppStackPage.LibrarySearch, harness.state.stackFor(AppDestination.Library).last())
    }

    @Test
    fun U_SHELL_12_dragging_the_player_grip_stands_in_for_the_window_drag_zone() {
        show()
        openFullScreen()
        // A short, slow drag on the grip moves the sheet and lets it settle back open.
        compose.onNodeWithTag("phone_player_layout").performTouchInput {
            swipe(topCenter + Offset(0f, 30f), topCenter + Offset(0f, 90f), durationMillis = 600)
        }
        compose.waitForIdle()
        compose.onNodeWithTag(FullScreenPlayerControlsTestTag).assertIsDisplayed()
    }
}
