package com.amwolfstein.sistrum.parity.settings

import android.app.Application
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.edit
import com.amwolfstein.sistrum.App
import com.amwolfstein.sistrum.AppDestination
import com.amwolfstein.sistrum.AppDestinationModels
import com.amwolfstein.sistrum.AppIntent
import com.amwolfstein.sistrum.MainViewModel
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.SettingsDestinationModel
import com.amwolfstein.sistrum.settings.AppLanguage
import com.amwolfstein.sistrum.settings.SettingsDefaults
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.settings.ThemeModeStore
import com.amwolfstein.sistrum.update.AppUpdatePreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The General screen reached through the real app shell, not composed in isolation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE, qualifiers = "w411dp-h891dp")
class UpdateSettingsHostTest {
    @get:Rule
    val compose = createComposeRule()

    private val viewModel =
        MainViewModel(
            object : ThemeModeStore {
                override val themeMode: Flow<ThemeMode> = flowOf(ThemeMode.Dark)
                override val reduceTransparency: Flow<Boolean> = flowOf(true)
                override val accentColor: Flow<String> = flowOf(SettingsDefaults.AccentHex)
                override val language: Flow<AppLanguage> = flowOf(SettingsDefaults.Language)

                override suspend fun setThemeMode(themeMode: ThemeMode) = Unit

                override suspend fun setReduceTransparency(enabled: Boolean) = Unit

                override suspend fun setAccentColor(hex: String) = Unit

                override suspend fun setLanguage(language: AppLanguage) = Unit
            },
        )

    private fun savedAutomaticChecks(preferences: AppUpdatePreferences): Boolean =
        runBlocking { preferences.automaticChecks.first { it != null } == true }

    @Test
    fun U_SET_02_T019_general_updates_toggle_and_manual_check_reach_the_screen_from_the_app_shell() {
        val context = RuntimeEnvironment.getApplication()
        val preferences = AppUpdatePreferences(context)
        runBlocking { preferences.dataStore.edit { it.clear() } }
        var manualChecks = 0
        var shownAutomaticChecks: Boolean? = null
        compose.setContent {
            val state by viewModel.uiState.collectAsState()
            val automaticUpdateChecks by preferences.automaticChecks.collectAsState(initial = null)
            shownAutomaticChecks = automaticUpdateChecks
            val scope = rememberCoroutineScope()
            App(
                uiState = state,
                destinations =
                    AppDestinationModels(
                        settings =
                            SettingsDestinationModel(
                                automaticUpdates = automaticUpdateChecks ?: AppUpdatePreferences.DefaultAutomaticChecks,
                                onAutomaticUpdatesChanged = { enabled ->
                                    scope.launch { preferences.setAutomaticChecks(enabled) }
                                },
                                onCheckForUpdates = { manualChecks++ },
                            ),
                    ),
                onIntent = viewModel::dispatch,
            )
        }
        compose.runOnIdle { viewModel.dispatch(AppIntent.SelectDestination(AppDestination.Settings)) }
        compose.onNodeWithText(context.getString(R.string.settings_general)).assertIsDisplayed().performClick()
        val toggle = compose.onNodeWithTag("general.autoUpdates", useUnmergedTree = true)
        toggle.assertIsOn()

        toggle.performClick()
        compose.waitUntil(5_000) { shownAutomaticChecks == false }
        toggle.assertIsOff()
        assertFalse(savedAutomaticChecks(preferences))

        compose.onNodeWithText(context.getString(R.string.general_auto_updates)).performClick()
        compose.waitUntil(5_000) { shownAutomaticChecks == true }
        toggle.assertIsOn()
        assertTrue(savedAutomaticChecks(preferences))

        toggle.performClick()
        compose.waitUntil(5_000) { shownAutomaticChecks == false }
        toggle.assertIsOff()
        assertFalse(savedAutomaticChecks(preferences))

        compose.onNodeWithText(context.getString(R.string.general_check_updates)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, manualChecks) }
    }
}
