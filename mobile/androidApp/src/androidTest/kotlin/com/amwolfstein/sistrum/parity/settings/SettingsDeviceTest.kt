package com.amwolfstein.sistrum.parity.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.settings.AppLanguage
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.components.AnchoredPopupMenuHost
import com.amwolfstein.sistrum.ui.screens.AboutContent
import com.amwolfstein.sistrum.ui.screens.AppearanceContent
import com.amwolfstein.sistrum.ui.screens.GeneralContent
import com.amwolfstein.sistrum.ui.screens.SettingsContent
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import com.amwolfstein.sistrum.update.AppUpdate
import com.amwolfstein.sistrum.update.AppUpdateDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Connected UI coverage for the T019 rows; run on the physical phone in T022. */
class SettingsDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun U_SET_01_T019_settings_shell_lists_general_and_the_existing_categories() {
        var general = false
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    SettingsContent(
                        onGeneralSelected = { general = true },
                        onAppearanceSelected = {},
                        onLibrarySelected = {},
                        onPlaybackSelected = {},
                        onIntegrationSelected = {},
                        onAboutSelected = {},
                    )
                }
            }
        }
        compose.onNodeWithText(context.getString(R.string.settings_general)).assertIsDisplayed().performClick()
        compose.onNodeWithText(context.getString(R.string.settings_appearance)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.settings_about)).assertIsDisplayed()
        compose.runOnIdle { assertTrue(general) }
    }

    @Test
    fun U_SET_02_T019_general_behavior_offers_every_queue_size() {
        var selected = 0
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    GeneralContent(queueSize = 1_000, onQueueSizeChanged = { selected = it })
                }
            }
        }
        compose.onNodeWithText(context.getString(R.string.playback_max_queue_size)).assertIsDisplayed()
        compose.onNodeWithText("1000").performClick()
        compose.onNodeWithText("3000").performClick()
        compose.runOnIdle { assertEquals(3_000, selected) }
    }

    @Test
    fun U_SET_03_D_09_D_10_appearance_changes_language_and_accent() {
        var language = AppLanguage.English
        var accent = "#E11D48"
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    AppearanceContent(
                        themeMode = ThemeMode.Dark,
                        onThemeModeSelected = {},
                        reduceTransparency = false,
                        onReduceTransparencyChanged = {},
                        language = language,
                        onLanguageSelected = { language = it },
                        accentColor = accent,
                        onAccentColorSelected = { accent = it },
                    )
                }
            }
        }
        compose.onNodeWithText("English").performClick()
        compose.onNodeWithText("Deutsch").performClick()
        compose.onNodeWithTag("appearance.accent.#2563EB").performClick()
        compose.runOnIdle {
            assertEquals(AppLanguage.German, language)
            assertEquals("#2563EB", accent)
        }
    }

    @Test
    fun U_SET_18_D_26_T019_about_shows_bundled_licenses_instead_of_finder() {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    AboutContent(onOpenExternalUrl = {})
                }
            }
        }
        compose.onNodeWithText(context.getString(R.string.about_license)).assertExists()
        compose.onNodeWithText(context.getString(R.string.about_taglib_license)).assertExists()
        compose.onNodeWithText(context.getString(R.string.about_lua_license)).assertExists()
        compose.onNodeWithText(context.getString(R.string.about_data_usage)).assertExists()
        compose.onNodeWithText(context.getString(R.string.about_storage_settings)).assertExists()
        compose.onNodeWithText(context.getString(R.string.about_open_data_folder)).assertDoesNotExist()
    }

    @Test
    fun D_08_U_SET_19_T019_update_notice_downloads_manually() {
        var opened: String? = null
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    AppUpdateDialog(
                        update = AppUpdate("2.0.0", "Notes", "https://github.com/AMWolfstein/Sistrum/releases/tag/android-v2.0.0"),
                        onDismiss = {},
                        onUpdate = { opened = it },
                    )
                }
            }
        }
        compose.onNodeWithText(context.getString(R.string.app_update_action)).performClick()
        compose.runOnIdle {
            assertEquals("https://github.com/AMWolfstein/Sistrum/releases/tag/android-v2.0.0", opened)
        }
    }
}
