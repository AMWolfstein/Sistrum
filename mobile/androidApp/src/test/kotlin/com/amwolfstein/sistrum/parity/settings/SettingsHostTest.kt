package com.amwolfstein.sistrum.parity.settings

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.amwolfstein.sistrum.settings.AppLanguage
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.screens.AboutContent
import com.amwolfstein.sistrum.ui.screens.AppearanceContent
import com.amwolfstein.sistrum.ui.screens.GeneralContent
import com.amwolfstein.sistrum.ui.screens.SettingsContent
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class SettingsHostTest {
    @get:Rule
    val compose = createComposeRule()

    @Before
    fun resetLocale() {
        com.amwolfstein.sistrum.settings.AppLocale
            .resetForTest(org.robolectric.RuntimeEnvironment.getApplication())
    }

    @Test
    fun U_SET_01_T019_settings_shell_lists_general_and_the_existing_categories() {
        var generalSelected = false
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                SettingsContent(
                    onGeneralSelected = { generalSelected = true },
                    onAppearanceSelected = {},
                    onLibrarySelected = {},
                    onPlaybackSelected = {},
                    onIntegrationSelected = {},
                    onAboutSelected = {},
                )
            }
        }
        compose.onNodeWithText("General").assertIsDisplayed().performClick()
        compose.onNodeWithText("Appearance").assertExists()
        compose.onNodeWithText("Playback").assertExists()
        compose.onNodeWithText("About").assertExists()
        compose.runOnIdle { assertTrue(generalSelected) }
    }

    @Test
    fun U_SET_03_D_09_D_10_T019_appearance_exposes_language_theme_and_accent() {
        var language = AppLanguage.English
        var theme = ThemeMode.System
        var accent = "#E11D48"
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AppearanceContent(
                    themeMode = theme,
                    onThemeModeSelected = { theme = it },
                    reduceTransparency = false,
                    onReduceTransparencyChanged = {},
                    language = language,
                    onLanguageSelected = { language = it },
                    accentColor = accent,
                    onAccentColorSelected = { accent = it },
                )
            }
        }
        compose.onNodeWithText("Language").assertIsDisplayed()
        compose.onNodeWithText("Theme").assertIsDisplayed()
        compose.onNodeWithTag("appearance.accent.#2563EB").assertExists()
        compose.onNodeWithText("Reduce transparency").assertIsDisplayed()
        // Selection popups live in a separate window that Robolectric host
        // composition does not expose; their model behavior is covered by the
        // persistence and playback-service tests.
        compose.onNodeWithText("English").assertIsDisplayed()
        compose.onNodeWithText("System").assertIsDisplayed()
        compose.onNodeWithTag("appearance.accent.#2563EB").performClick()
        compose.runOnIdle {
            assertEquals("#2563EB", accent)
            assertEquals(AppLanguage.English, language)
            assertEquals(ThemeMode.System, theme)
        }
    }

    @Test
    fun U_SET_18_T019_about_lists_every_bundled_license() {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AboutContent(onOpenExternalUrl = {})
            }
        }
        compose.onNodeWithText("License").assertExists()
        compose.onNodeWithText("Third-Party Licenses").assertExists()
        compose.onNodeWithText("TagLib License").assertExists()
        compose.onNodeWithText("Lua License").assertExists()
    }

    @Test
    fun U_SET_18_T019_about_shows_the_logo_banner_without_repeating_the_app_name() {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AboutContent(onOpenExternalUrl = {})
            }
        }
        compose.onNodeWithTag("about.logo.dark").assertExists()
        compose.onNodeWithTag("about.logo.light").assertDoesNotExist()
        compose.onNodeWithContentDescription("Sistrum").assertExists()
        compose.onNodeWithText("Sistrum").assertDoesNotExist()
        compose.onNodeWithText("A modern local music player").assertExists()
        compose.onNodeWithText("Version").assertExists()
    }

    @Test
    fun U_SET_18_T019_about_shows_the_light_logo_for_light_theme() {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Light) {
                AboutContent(onOpenExternalUrl = {})
            }
        }
        compose.onNodeWithTag("about.logo.light").assertExists()
        compose.onNodeWithTag("about.logo.dark").assertDoesNotExist()
        compose.onNodeWithContentDescription("Sistrum").assertExists()
    }

    @Test
    @Config(qualifiers = "night")
    fun U_SET_18_T019_about_uses_the_system_night_setting_only_for_system_theme() {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.System) {
                AboutContent(onOpenExternalUrl = {})
            }
        }
        compose.onNodeWithTag("about.logo.dark").assertExists()
        compose.onNodeWithTag("about.logo.light").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "night")
    fun U_SET_18_T019_about_light_theme_overrides_system_night_mode_for_the_logo() {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Light) {
                AboutContent(onOpenExternalUrl = {})
            }
        }
        compose.onNodeWithTag("about.logo.light").assertExists()
        compose.onNodeWithTag("about.logo.dark").assertDoesNotExist()
    }

    @Test
    fun U_SET_02_T019_general_exposes_the_queue_size_choice() {
        var queueSize = 1_000
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                GeneralContent(queueSize = queueSize, onQueueSizeChanged = { queueSize = it })
            }
        }
        compose.onNodeWithText("Behavior").assertIsDisplayed()
        compose.onNodeWithText("Max queue size").assertIsDisplayed()
        compose.onNodeWithText("1000").assertIsDisplayed()
        compose.onNodeWithText("Check for updates automatically").assertExists()
        compose.onNodeWithText("Check for updates now").assertExists()
        compose.runOnIdle { assertEquals(1_000, queueSize) }
    }
}
