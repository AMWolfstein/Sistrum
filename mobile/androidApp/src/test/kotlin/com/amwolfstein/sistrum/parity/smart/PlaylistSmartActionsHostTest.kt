package com.amwolfstein.sistrum.parity.smart

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.amwolfstein.sistrum.library.model.LibraryPlaylist
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.smart.SmartPlaylistConfig
import com.amwolfstein.sistrum.smart.SmartRule
import com.amwolfstein.sistrum.smart.SmartRuleField
import com.amwolfstein.sistrum.smart.SmartRuleGroup
import com.amwolfstein.sistrum.smart.SmartRuleOperator
import com.amwolfstein.sistrum.smart.SmartRuleValue
import com.amwolfstein.sistrum.ui.components.AnchoredPopupMenuHost
import com.amwolfstein.sistrum.ui.screens.LibraryPlaylistsContent
import com.amwolfstein.sistrum.ui.screens.LibraryPlaylistsUiState
import com.amwolfstein.sistrum.ui.screens.PlaylistDetailsContent
import com.amwolfstein.sistrum.ui.screens.PlaylistDetailsUiState
import com.amwolfstein.sistrum.ui.screens.PlaylistListItem
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertEquals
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
class PlaylistSmartActionsHostTest {
    @Before
    fun resetLocale() {
        com.amwolfstein.sistrum.settings.AppLocale
            .resetForTest(RuntimeEnvironment.getApplication())
    }

    @get:Rule val compose = createComposeRule()

    private val config =
        SmartPlaylistConfig(
            root =
                SmartRuleGroup(
                    rules = listOf(SmartRule(SmartRuleField.Genre, SmartRuleOperator.Is, SmartRuleValue.Text("Jazz"))),
                ),
            liveUpdating = true,
        )

    @Test
    fun U_LIB_15_local_smart_detail_offers_edit_rules_but_no_reorder_or_drag() {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    PlaylistDetailsContent(
                        uiState = state(local = true),
                        onPlaylistEditSmart = {},
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Drag to reorder track").assertDoesNotExist()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Edit smart rules").assertExists()
        compose.onNodeWithText("Reorder playlist").assertDoesNotExist()
    }

    @Test
    fun U_LIB_15_synced_smart_detail_hides_edit_rules_and_reorder() {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    PlaylistDetailsContent(
                        uiState = state(local = false),
                        onPlaylistEditSmart = {},
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Drag to reorder track").assertDoesNotExist()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Edit smart rules").assertDoesNotExist()
        compose.onNodeWithText("Reorder playlist").assertDoesNotExist()
    }

    @Test
    fun U_LIB_14_browser_offers_edit_rules_only_for_a_local_smart_row() {
        var edited = false
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    LibraryPlaylistsContent(
                        uiState =
                            LibraryPlaylistsUiState(
                                listOf(
                                    PlaylistListItem("smart", "Local Smart", isSmart = true),
                                    PlaylistListItem("legacy", "Plain List"),
                                ),
                            ),
                        listState = LazyListState(),
                        onPlaylistEditSmart = { edited = true },
                    )
                }
            }
        }
        compose.onNodeWithText("Local Smart").performTouchInput { longClick() }
        compose.onNodeWithText("Edit smart rules").performClick()
        compose.runOnIdle { assert(edited) }

        compose.onNodeWithText("Plain List").performTouchInput { longClick() }
        compose.onNodeWithText("Edit smart rules").assertDoesNotExist()
    }

    private fun state(local: Boolean) =
        PlaylistDetailsUiState(
            playlist =
                LibraryPlaylist(
                    id = "smart",
                    name = "Smart Mix",
                    trackIds = listOf("one"),
                    metadataJson = "{}",
                    isSmart = true,
                ),
            tracks = listOf(LibraryTrack(id = "one", title = "One", artists = "Artist")),
            smartConfig = config,
            localPlaylistIds = if (local) setOf("smart") else emptySet(),
        )
}
