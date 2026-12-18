package com.amwolfstein.sistrum.parity.smart

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.amwolfstein.sistrum.library.model.LibraryPlaylist
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.smart.MoodDensityGrid
import com.amwolfstein.sistrum.smart.MoodPlaylistSelection
import com.amwolfstein.sistrum.smart.SmartPlaylistConfig
import com.amwolfstein.sistrum.smart.SmartPlaylistJson
import com.amwolfstein.sistrum.smart.SmartPlaylistLimit
import com.amwolfstein.sistrum.smart.SmartRule
import com.amwolfstein.sistrum.smart.SmartRuleField
import com.amwolfstein.sistrum.smart.SmartRuleGroup
import com.amwolfstein.sistrum.smart.SmartRuleOperator
import com.amwolfstein.sistrum.smart.SmartRuleValue
import com.amwolfstein.sistrum.ui.screens.MoodDensityMap
import com.amwolfstein.sistrum.ui.screens.PlaylistDetailsUiState
import com.amwolfstein.sistrum.ui.screens.SmartPlaylistEditorSheet
import com.amwolfstein.sistrum.ui.screens.smartPlaylistEditorInput
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class SmartPlaylistEditorHostTest {
    @Before
    fun resetLocale() {
        com.amwolfstein.sistrum.settings.AppLocale
            .resetForTest(RuntimeEnvironment.getApplication())
    }

    @get:Rule val compose = createComposeRule()

    private val rule = SmartRule(SmartRuleField.Genre, SmartRuleOperator.Is, SmartRuleValue.Text("Jazz"))

    @Test
    fun G_11_unsupported_rule_tree_shows_the_message_and_never_saves_an_empty_draft() {
        var saved: SmartPlaylistConfig? = null
        // A nested group is valid desktop JSON but cannot be flattened by the editor.
        val unsupported =
            SmartPlaylistConfig(
                root = SmartRuleGroup(groups = listOf(SmartRuleGroup(groups = listOf(SmartRuleGroup(rules = listOf(rule)))))),
            )
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                SmartPlaylistEditorSheet(
                    editing = true,
                    initialName = "Nested rules",
                    initialConfig = unsupported,
                    onDismiss = {},
                    onSave = { _, config -> saved = config },
                )
            }
        }
        compose
            .onNodeWithText(
                "These saved rules use a shape this editor cannot show. They are kept unchanged.",
            ).assertExists()
        compose.onNodeWithText("Add rule").assertDoesNotExist()
        compose
            .onNodeWithTag("smart-playlist-save")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.runOnIdle { assertNull(saved) }
    }

    @Test
    fun G_11_mood_editor_draws_and_moves_on_the_density_map_and_follows_analysis_off() {
        var enabled by mutableStateOf(true)
        var saved: SmartPlaylistConfig? = null
        val grid =
            MoodDensityGrid(
                counts =
                    List(MoodDensityGrid.Size) { x ->
                        List(MoodDensityGrid.Size) { y ->
                            if (x == y) {
                                2
                            } else if ((x + y) % 11 == 0) {
                                1
                            } else {
                                0
                            }
                        }
                    },
                analyzedCount = 48,
                totalCount = 60,
            )
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                SmartPlaylistEditorSheet(
                    editing = false,
                    initialName = "Mood Mix",
                    initialConfig = MoodPlaylistSelection().config(SmartPlaylistLimit(), liveUpdating = true),
                    moodAnalysisEnabled = enabled,
                    loadMoodGrid = { grid },
                    onDismiss = {},
                    onSave = { _, config -> saved = config },
                )
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Mood density map 48 of 60").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Mood density map 48 of 60").assertExists()
        compose
            .onNodeWithTag("smart-playlist-save")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.runOnIdle {
            assertNotNull(saved)
            val ranges = saved!!.root.rules.map { it.operand() as com.amwolfstein.sistrum.smart.SmartRuleOperand.Range }
            assertEquals(0.25, ranges[1].lower, 0.001)
            assertEquals(0.75, ranges[1].upper, 0.001)
        }

        saved = null
        enabled = false
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Mood density map 48 of 60").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText("Turn on library analysis to create a mood playlist.").assertExists()
        compose
            .onNodeWithTag("smart-playlist-save")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.runOnIdle { assertNull(saved) }
    }

    @Test
    fun G_11_editor_gets_name_and_rules_from_the_running_details_state() {
        val raw =
            PlaylistDetailsUiState(
                playlists =
                    listOf(
                        LibraryPlaylist(
                            id = "smart",
                            name = "Morning Jazz",
                            trackIds = listOf("one"),
                            metadataJson = "{}",
                            isSmart = true,
                        ),
                    ),
                smartConfigs =
                    mapOf(
                        "smart" to SmartPlaylistConfig(root = SmartRuleGroup(rules = listOf(rule)), liveUpdating = true),
                    ),
            )
        // This is the App.kt lookup; the singular `playlist`/`smartConfig`
        // fields are null in the raw flow.
        val input = smartPlaylistEditorInput(raw, "smart")
        assertNotNull(input)
        assertEquals("Morning Jazz", input!!.name)
        assertEquals(
            rule,
            input.config!!
                .root.rules
                .single(),
        )

        var saved: SmartPlaylistConfig? = null
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                SmartPlaylistEditorSheet(
                    editing = true,
                    initialName = input.name,
                    initialConfig = input.config,
                    onDismiss = {},
                    onSave = { name, config -> saved = config.also { assertEquals("Morning Jazz", name) } },
                )
            }
        }
        // The existing rule is visible; Save uses it rather than an empty draft.
        compose.onAllNodesWithTag("smart-rule-value")[0].performTextClearance()
        compose.onAllNodesWithTag("smart-rule-value")[0].performTextInput("Jazz")
        compose.onNodeWithTag("smart-playlist-save").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.runOnIdle {
            assertEquals(
                SmartRuleValue.Text("Jazz"),
                saved!!
                    .root.groups
                    .single()
                    .rules
                    .single()
                    .value,
            )
        }
    }

    @Test
    fun G_11_mood_map_uses_the_current_rectangle_keeps_brightness_and_resizes_from_a_corner() {
        val grid =
            MoodDensityGrid(
                counts =
                    List(MoodDensityGrid.Size) { x ->
                        List(MoodDensityGrid.Size) { y -> if ((x + y) % 7 == 0) 1 else 0 }
                    },
                analyzedCount = 32,
                totalCount = 64,
            )
        var selection by mutableStateOf(
            MoodPlaylistSelection(
                energy = MoodPlaylistSelection.Bounds(0.5, 0.7),
                danceability = MoodPlaylistSelection.Bounds(0.5, 0.7),
                brightness = MoodPlaylistSelection.Bounds(0.3, 0.8),
            ),
        )
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                MoodDensityMap(grid, selection) { selection = it }
            }
        }
        val map = compose.onNodeWithTag("smart-mood-map")
        // Move the box left, then move it down from its new centre. A stale
        // pointer handler treats the second touch as a new tiny draw.
        map.performTouchInput {
            down(Offset(width * 0.6f, height * 0.4f))
            advanceEventTime(50)
            moveTo(Offset(width * 0.55f, height * 0.4f))
            advanceEventTime(50)
            moveTo(Offset(width * 0.45f, height * 0.4f))
            advanceEventTime(50)
            moveTo(Offset(width * 0.3f, height * 0.4f))
            advanceEventTime(50)
            up()
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue("the box moved left", selection.danceability.lower < 0.35)
            assertEquals(0.2, selection.danceability.upper - selection.danceability.lower, 0.03)
        }
        map.performTouchInput {
            down(Offset(width * 0.3f, height * 0.4f))
            advanceEventTime(50)
            moveTo(Offset(width * 0.3f, height * 0.45f))
            advanceEventTime(50)
            moveTo(Offset(width * 0.3f, height * 0.55f))
            advanceEventTime(50)
            moveTo(Offset(width * 0.3f, height * 0.6f))
            advanceEventTime(50)
            up()
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(
                "the second move kept the rectangle wide: $selection",
                selection.danceability.upper - selection.danceability.lower > 0.12,
            )
            assertEquals(0.3, selection.brightness.lower, 0.0001)
            assertEquals(0.8, selection.brightness.upper, 0.0001)
        }
        // Resize from the top-right corner; the opposite corner stays put.
        val before = selection
        val cornerX = (selection.danceability.upper - 0.02).toFloat()
        val cornerY = (1.0 - selection.energy.upper + 0.02).toFloat()
        map.performTouchInput {
            down(Offset(width * cornerX, height * cornerY))
            advanceEventTime(50)
            moveTo(Offset(width * (cornerX + 0.08f), height * (cornerY - 0.04f)))
            advanceEventTime(50)
            moveTo(Offset(width * (cornerX + 0.16f), height * (cornerY - 0.08f)))
            advanceEventTime(50)
            up()
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals("corner resize keeps the opposite edge", before.danceability.lower, selection.danceability.lower, 0.03)
            assertEquals(0.3, selection.brightness.lower, 0.0001)
            assertEquals(0.8, selection.brightness.upper, 0.0001)
            assertTrue(selection.danceability.upper > before.danceability.upper + 0.1)
        }
    }

    @Test
    fun G_11_save_rechecks_analysis_even_when_ready_is_still_rendered() {
        val grid = MoodDensityGrid.empty(totalCount = 10)
        var saved: SmartPlaylistConfig? = null
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                SmartPlaylistEditorSheet(
                    editing = false,
                    initialName = "Mood Mix",
                    initialConfig = MoodPlaylistSelection().config(SmartPlaylistLimit(), liveUpdating = true),
                    moodAnalysisEnabled = true,
                    loadMoodGrid = { grid },
                    recheckMoodAnalysis = { false },
                    onDismiss = {},
                    onSave = { _, config -> saved = config },
                )
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("smart-mood-map").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("smart-playlist-save").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.runOnIdle {
            assertNull("save must re-read the analysis switch", saved)
            assertTrue(
                compose.onAllNodesWithTag("smart-mood-map").fetchSemanticsNodes().isEmpty(),
            )
        }
        compose.onNodeWithText("Turn on library analysis to create a mood playlist.").assertExists()
    }

    @Test
    fun G_11_a_double_tap_saves_once_with_the_draft_that_was_approved() {
        val grid = MoodDensityGrid.empty(totalCount = 10)
        val recheck = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val savedNames = mutableListOf<String>()
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                SmartPlaylistEditorSheet(
                    editing = false,
                    initialName = "Mood Mix",
                    initialConfig = MoodPlaylistSelection().config(SmartPlaylistLimit(), liveUpdating = true),
                    moodAnalysisEnabled = true,
                    loadMoodGrid = { grid },
                    recheckMoodAnalysis = { recheck.await() },
                    onDismiss = {},
                    onSave = { name, _ -> savedNames += name },
                )
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("smart-mood-map").fetchSemanticsNodes().isNotEmpty()
        }
        val save = compose.onNodeWithTag("smart-playlist-save")
        save.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onNodeWithTag("smart-playlist-name").performTextClearance()
        compose.onNodeWithTag("smart-playlist-name").performTextInput("Changed later")
        save.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitForIdle()
        recheck.complete(true)
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(listOf("Mood Mix"), savedNames) }
    }

    @Test
    fun D_PLN_10_large_limit_saves_through_the_editor() {
        var saved: SmartPlaylistConfig? = null
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                SmartPlaylistEditorSheet(
                    editing = false,
                    initialName = "Large",
                    onDismiss = {},
                    onSave = { _, config -> saved = config },
                )
            }
        }
        compose.onAllNodesWithTag("smart-rule-value")[0].performTextInput("Jazz")
        compose.onNodeWithTag("smart-limit-switch").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.onNodeWithTag("smart-limit-count").performTextClearance()
        compose.onNodeWithTag("smart-limit-count").performTextInput("2147483648")
        compose.onNodeWithTag("smart-playlist-save").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.runOnIdle {
            assertEquals(2_147_483_648L, saved!!.limit.count)
            assertTrue(SmartPlaylistJson.encode(saved!!).contains("\"count\":2147483648"))
        }
    }
}
