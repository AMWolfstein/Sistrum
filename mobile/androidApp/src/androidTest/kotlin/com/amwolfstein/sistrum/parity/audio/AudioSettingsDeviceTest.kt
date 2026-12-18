package com.amwolfstein.sistrum.parity.audio

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.amwolfstein.sistrum.*
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.player.EqualizerProfile
import com.amwolfstein.sistrum.player.EqualizerSettings
import com.amwolfstein.sistrum.ui.screens.CrossfadeDurationSliderTrackTag
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AudioSettingsDeviceTest {
    @get:Rule val compose = createComposeRule()

    private fun label(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun click(id: Int) = compose.onNodeWithContentDescription(label(id)).performClick()

    @Test
    fun U_PLAY_11_D_25_U_DLG_05_open_equalizer_set_width_preamp_and_rename() {
        var width = 0f
        var gain = 0f
        var renamed = ""
        val profile = EqualizerProfile("user_a", "Original", List(10) { 0f }, false)
        val app = AppHarness(AppUiState(selectedDestination = AppDestination.Settings))
        compose.setContent {
            app.Render(
                destinations =
                    AppDestinationModels(
                        settings =
                            SettingsDestinationModel(
                                equalizer =
                                    EqualizerSettings(
                                        enabled = true,
                                        widthAvailable = true,
                                        presetKey = profile.key,
                                        userProfiles = listOf(profile),
                                    ),
                                onWidth = { width = it },
                                onPreamp = { gain = it },
                                onRename = { key, name -> renamed = "$key/$name" },
                            ),
                    ),
            )
        }
        click(R.string.settings_playback)
        click(R.string.equalizer_title)
        compose
            .onNodeWithContentDescription(label(R.string.equalizer_preamp))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(-6f) }
        compose
            .onNodeWithContentDescription(label(R.string.equalizer_width))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(200f) }
        assertEquals(-6f, gain, 0f)
        assertEquals(200f, width, 0f)
        click(R.string.equalizer_profile_menu)
        click(R.string.equalizer_rename)
        compose.onNode(hasSetTextAction()).performTextReplacement("Edited")
        click(R.string.save)
        assertEquals("user_a/Edited", renamed)
    }

    @Test
    fun U_SET_10_disabled_duration_and_last_enabled_value() {
        var seconds by mutableIntStateOf(0)
        val app = AppHarness(AppUiState(selectedDestination = AppDestination.Settings))
        compose.setContent {
            app.Render(
                destinations =
                    AppDestinationModels(
                        settings =
                            SettingsDestinationModel(
                                crossfadeSeconds = seconds,
                                lastEnabledCrossfadeSeconds = 7,
                                onCrossfadeSecondsChanged = { seconds = it },
                            ),
                    ),
            )
        }
        click(R.string.settings_playback)
        click(R.string.song_transition_title)
        compose.onNodeWithTag(CrossfadeDurationSliderTrackTag).assertIsNotEnabled()
        click(R.string.playback_crossfade)
        compose.onNodeWithTag(CrossfadeDurationSliderTrackTag).assertIsEnabled()
        assertEquals(7, seconds)
        compose
            .onNodeWithTag(CrossfadeDurationSliderTrackTag)
            .performSemanticsAction(SemanticsActions.SetProgress) { it(12f) }
        assertEquals(12, seconds)
    }
}
