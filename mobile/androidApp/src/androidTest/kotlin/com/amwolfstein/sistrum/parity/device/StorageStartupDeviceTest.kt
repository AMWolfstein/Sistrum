package com.amwolfstein.sistrum.parity.device

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.amwolfstein.sistrum.library.storage.BootstrapStatus
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.screens.StorageStartupScreen
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StorageStartupDeviceTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun U_SHELL_08_startup_failure_shows_message_and_retry() {
        var retried = false
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.System) {
                StorageStartupScreen(
                    status = BootstrapStatus.Failed("database is locked"),
                    onRetry = { retried = true },
                )
            }
        }
        composeTestRule.onNodeWithTag("storage.failed").assertIsDisplayed()
        composeTestRule.onNodeWithText("database is locked").assertIsDisplayed()
        composeTestRule.onNodeWithTag("storage.retry").performClick()
        assertTrue(retried)
    }

    @Test
    fun U_SHELL_08_loading_state_hides_the_main_ui() {
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.System) {
                StorageStartupScreen(status = BootstrapStatus.Loading, onRetry = {})
            }
        }
        composeTestRule.onNodeWithTag("storage.loading").assertIsDisplayed()
        composeTestRule.onNodeWithTag("storage.retry").assertDoesNotExist()
    }
}
