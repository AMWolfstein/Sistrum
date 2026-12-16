package com.amwolfstein.sistrum.ui.screens

import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.CompositionLocalProvider
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.lastfm.LastFmStatus
import com.amwolfstein.sistrum.lyrics.LyricsFormat
import com.amwolfstein.sistrum.lyrics.LyricsPluginInfo
import com.amwolfstein.sistrum.lyrics.LyricsPluginPreferences
import com.amwolfstein.sistrum.lyrics.LyricsPluginSettingsAction
import com.amwolfstein.sistrum.lyrics.LyricsPluginSettingsFailure
import com.amwolfstein.sistrum.lyrics.LyricsPluginSettingsState
import com.amwolfstein.sistrum.lyrics.LyricsPluginStatus
import com.amwolfstein.sistrum.lyrics.LyricsProviderPreference
import com.amwolfstein.sistrum.lyrics.LocalLyricsSettings
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.theme.AirmedyTheme
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class IntegrationContentTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun connectedAccountShowsUsernameAndDisconnects() {
        U_SET_12_connectedAccountShowsUsernameAndDisconnects()
    }

    @Test
    fun U_SET_12_connectedAccountShowsUsernameAndDisconnects() {
        var disconnected = false
        composeTestRule.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                LastFmContent(
                    status = LastFmStatus(connected = true, username = "listener"),
                    onConnect = {},
                    onDisconnect = { disconnected = true },
                )
            }
        }

        composeTestRule.onNodeWithText("Connected as listener").assertIsDisplayed()
        composeTestRule.onNodeWithTag("lastfm-icon").assertIsDisplayed()
            .assertWidthIsEqualTo(64.dp).assertHeightIsEqualTo(64.dp)
        composeTestRule.onNodeWithText("Disconnect").performClick()
        assertTrue(disconnected)
    }

    @Test
    fun connectedAccountUsesAvatarInsteadOfIcon() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val avatar = File(context.filesDir, "lastfm-test-avatar.png")
        avatar.outputStream().use {
            Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }

        composeTestRule.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                LastFmContent(
                    status = LastFmStatus(connected = true, username = "listener", avatarPath = avatar.absolutePath),
                    onConnect = {},
                    onDisconnect = {},
                )
            }
        }

        composeTestRule.waitUntil {
            composeTestRule.onAllNodesWithTag("lastfm-avatar").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("lastfm-avatar").assertIsDisplayed()
            .assertWidthIsEqualTo(64.dp).assertHeightIsEqualTo(64.dp)
        composeTestRule.onAllNodesWithTag("lastfm-icon").assertCountEquals(0)
        avatar.delete()
    }

    @Test
    fun lyricsSourceSelectionReportsAutoFetch() {
        // The desktop form replaced the mobile-only source picker with the local-lyrics preference.
        var prefer = true
        composeTestRule.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                LyricsContent(
                    localLyrics = LyricsSettingsUiState(settings = LocalLyricsSettings(preferLocal = true)),
                    onPreferLocalChanged = { prefer = it },
                )
            }
        }
        composeTestRule.onNodeWithTag("settings.lyrics.preferLocal").performClick()
        assertEquals(false, prefer)
        composeTestRule.onNodeWithText("Auto fetch").assertDoesNotExist()
    }

    @Test
    fun lyricsLocalSettingsExposeTogglesAndFolderChoice() {
        var prefer = true
        var subfolder = false
        var folder = false
        var chose = false
        var cleared = false
        composeTestRule.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                LyricsContent(
                    localLyrics = LyricsSettingsUiState(
                        settings = LocalLyricsSettings(
                            preferLocal = true,
                            subfolderEnabled = false,
                            folderEnabled = false,
                        ),
                    ),
                    onPreferLocalChanged = { prefer = it },
                    onSubfolderEnabledChanged = { subfolder = it },
                    onFolderEnabledChanged = { folder = it },
                    onChooseFolder = { chose = true },
                    onClearFolder = { cleared = true },
                )
            }
        }

        composeTestRule.onNodeWithTag("settings.lyrics.preferLocal").performClick()
        assertEquals(false, prefer)
        composeTestRule.onNodeWithTag("settings.lyrics.subfolderEnabled").performClick()
        assertEquals(true, subfolder)
        composeTestRule.onNodeWithTag("settings.lyrics.folderEnabled").performClick()
        assertEquals(true, folder)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        composeTestRule.onNodeWithText(context.getString(R.string.lyrics_glow)).assertDoesNotExist()
        assertTrue(chose.not())
        assertTrue(cleared.not())
    }

    @Test
    fun lyricsFolderChoiceAndClearAreExposedWhenEnabled() {
        var chose = false
        var cleared = false
        composeTestRule.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                LyricsContent(
                    localLyrics = LyricsSettingsUiState(
                        settings = LocalLyricsSettings(
                            folderEnabled = true,
                            folder = com.amwolfstein.sistrum.lyrics.LyricsFolder("/storage/emulated/0/Music", "content://tree"),
                        ),
                    ),
                    onChooseFolder = { chose = true },
                    onClearFolder = { cleared = true },
                )
            }
        }
        composeTestRule.onNodeWithTag("settings.lyrics.chooseFolder").performClick()
        assertTrue(chose)
        composeTestRule.onNodeWithText(
            InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.lyrics_clear_folder),
        ).performClick()
        assertTrue(cleared)
    }

    @Test
    fun pluginCardsOnlyExposeSwitchesForProviders() {
        var installRequested = false
        val actions = showPluginCards(onInstall = { installRequested = true })

        composeTestRule.onNodeWithText("Providers").assertIsDisplayed()
        composeTestRule.onNodeWithText("Built-in · 2.3.4").assertIsDisplayed()
        composeTestRule.onNodeWithText("Built-in").assertIsDisplayed()
        val formats = composeTestRule.onNodeWithText("Formats").assertIsDisplayed()
        val install = composeTestRule.onNodeWithText("Install plugin")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val provider = composeTestRule.onNodeWithContentDescription("LRCLIB").assertIsOn()
        val installBounds = install.fetchSemanticsNode().boundsInRoot
        assertTrue(provider.fetchSemanticsNode().boundsInRoot.bottom <= installBounds.top)
        assertTrue(installBounds.bottom <= formats.fetchSemanticsNode().boundsInRoot.top)
        install.performClick()
        provider.performClick()
        composeTestRule.onNodeWithContentDescription("TTML").assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription("Reorder TTML (.ttml)").assertIsDisplayed()
        composeTestRule.onNodeWithText("Lyricify Quick Export (.lqe)").assertIsDisplayed()

        composeTestRule.runOnIdle {
            assertTrue(installRequested)
            assertEquals(
                listOf(LyricsPluginSettingsAction.ToggleProvider("lrclib", false)),
                actions,
            )
        }
    }

    @Test
    fun formatDragLocksHorizontalMovementAndStaysInFormatCard() {
        val actions = showPluginCards()
        val handle = composeTestRule.onNodeWithContentDescription("Reorder TTML (.ttml)")
        val initial = handle.fetchSemanticsNode().boundsInRoot
        val finalSlot = composeTestRule.onNodeWithContentDescription("Reorder Plain text (.txt)").fetchSemanticsNode().boundsInRoot
        val provider = composeTestRule.onNodeWithContentDescription("Reorder LRCLIB")
        val providerBounds = provider.fetchSemanticsNode().boundsInRoot
        val moveDown = finalSlot.center.y - initial.center.y

        handle.performTouchInput {
            down(center)
            moveBy(Offset(-width.toFloat(), 0f))
            up()
        }
        composeTestRule.runOnIdle { assertTrue(actions.isEmpty()) }
        handle.performTouchInput {
            down(center)
            // Reordering starts after a long press.
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveBy(Offset(0f, moveDown))
            moveBy(Offset(-width.toFloat(), height.toFloat()))
        }
        val dragged = handle.fetchSemanticsNode().boundsInRoot
        assertEquals(initial.left, dragged.left, 1f)
        assertEquals(finalSlot.bottom, dragged.bottom, 2f)
        assertEquals(providerBounds, provider.fetchSemanticsNode().boundsInRoot)
        handle.performTouchInput { up() }
        composeTestRule.runOnIdle {
            assertEquals(listOf(LyricsPluginSettingsAction.MoveFormat(LyricsFormat.TTML, LyricsFormat.entries.lastIndex)), actions)
        }
    }

    @Test
    fun cancelRestoresProviderOrderWithoutSaving() {
        val actions = showPluginCards()
        val handle = composeTestRule.onNodeWithContentDescription("Reorder lrc.red")
        val middle = composeTestRule.onNodeWithContentDescription("Reorder LRCLIB")
        val initial = handle.fetchSemanticsNode().boundsInRoot
        val middleBounds = middle.fetchSemanticsNode().boundsInRoot
        val step = middleBounds.center.y - initial.center.y

        handle.performTouchInput {
            down(center)
            // Reordering starts after a long press.
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveBy(Offset(0f, step * 1.3f))
        }
        assertTrue(middle.fetchSemanticsNode().boundsInRoot.top < middleBounds.top)
        handle.performTouchInput { cancel() }
        assertEquals(initial, handle.fetchSemanticsNode().boundsInRoot)
        assertEquals(middleBounds, middle.fetchSemanticsNode().boundsInRoot)
        composeTestRule.runOnIdle { assertTrue(actions.isEmpty()) }
    }

    @Test
    fun installPluginRowIsDisabledWhenBusy() {
        showPluginCards(busy = true)
        composeTestRule.onNodeWithText("Install plugin").assertIsNotEnabled()
    }

    @Test
    fun swipingOnlyAnInstalledProviderRevealsDelete() {
        val actions = showPluginCards(includeCustom = true)
        composeTestRule.onNodeWithText("Installed · 3.4.5").assertIsDisplayed()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val delete = composeTestRule.onNodeWithText(context.getString(R.string.equalizer_profile_delete))
        val bundled = composeTestRule.onNodeWithContentDescription("Reorder LRCLIB")
        val custom = composeTestRule.onNodeWithContentDescription("Reorder Custom provider")

        delete.assertDoesNotExist()
        bundled.performTouchInput {
            down(center)
            moveBy(Offset(-3f * width, 0f))
            up()
        }
        delete.assertDoesNotExist()

        custom.performTouchInput {
            down(center)
            moveBy(Offset(-3f * width, 0f))
            cancel()
        }
        delete.assertDoesNotExist()

        custom.performTouchInput {
            down(center)
            moveBy(Offset(-3f * width, 0f))
            up()
        }
        delete.assertIsDisplayed()
        composeTestRule.runOnIdle { assertTrue(actions.isEmpty()) }
        custom.performTouchInput {
            down(center)
            moveBy(Offset(3f * width, 0f))
            up()
        }
        delete.assertDoesNotExist()

        custom.performTouchInput {
            down(center)
            moveBy(Offset(-3f * width, 0f))
            up()
        }
        delete.performTouchInput { click() }
        composeTestRule.runOnIdle {
            assertEquals(listOf(LyricsPluginSettingsAction.RemoveProvider("custom")), actions)
        }
    }

    @Test
    fun installPluginErrorShowsDialogWithDismissAction() {
        val actions = showPluginCards(failure = LyricsPluginSettingsFailure.Install)
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        composeTestRule.onNode(isDialog()).assertIsDisplayed()
        composeTestRule.onNodeWithText(context.getString(R.string.lyrics_plugins_install_error)).assertIsDisplayed()
        composeTestRule.onNodeWithText(context.getString(R.string.close)).performClick()
        composeTestRule.runOnIdle {
            assertEquals(listOf(LyricsPluginSettingsAction.DismissInstallError), actions)
        }
    }

    private fun showPluginCards(
        busy: Boolean = false,
        failure: LyricsPluginSettingsFailure? = null,
        includeCustom: Boolean = false,
        onInstall: () -> Unit = {},
    ): MutableList<LyricsPluginSettingsAction> {
        val actions = mutableListOf<LyricsPluginSettingsAction>()
        composeTestRule.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                // Smaller density so every card is on screen: the drag checks compare on-screen bounds.
                CompositionLocalProvider(LocalDensity provides Density(2f)) { Column {
                    LyricsPluginCards(
                        LyricsPluginSettingsState(
                            preferences = LyricsPluginPreferences().let { defaults ->
                                if (includeCustom) defaults.copy(providers = defaults.providers + LyricsProviderPreference("custom", true))
                                else defaults
                            },
                            providers = listOf(
                                LyricsPluginInfo("lrc-red", "lrc.red", true, LyricsPluginStatus.Ready),
                                LyricsPluginInfo("lrclib", "LRCLIB", true, LyricsPluginStatus.Ready, version = "2.3.4"),
                                LyricsPluginInfo("custom", "Custom provider", false, LyricsPluginStatus.Ready, version = "3.4.5"),
                            ).associateBy { it.id },
                            busy = busy,
                            failure = failure,
                        ),
                        actions::add,
                        onInstall,
                    )
                } }
            }
        }
        return actions
    }
    @Test
    fun U_SET_14_lyrics_plugin_settings_show_provider_cards_and_install() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        composeTestRule.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                LyricsContent(
                    localLyrics = LyricsSettingsUiState(),
                    plugins = LyricsPluginSettingsState(
                        preferences = LyricsPluginPreferences(),
                        providers = mapOf(
                            "lrclib" to LyricsPluginInfo("lrclib", "LRCLIB", true, LyricsPluginStatus.Ready),
                            "lrc-red" to LyricsPluginInfo("lrc-red", "lrc.red", true, LyricsPluginStatus.Ready),
                        ),
                    ),
                )
            }
        }
        composeTestRule.onNodeWithText(context.getString(R.string.lyrics_plugins_install)).assertIsDisplayed()
        composeTestRule.onNodeWithText("LRCLIB").assertIsDisplayed()
        composeTestRule.onNodeWithText("lrc.red").assertIsDisplayed()
    }

}
