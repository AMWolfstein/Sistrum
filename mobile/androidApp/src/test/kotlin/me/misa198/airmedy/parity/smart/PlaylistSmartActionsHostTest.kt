package me.misa198.airmedy.parity.smart

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import me.misa198.airmedy.settings.ThemeMode
import me.misa198.airmedy.smart.SmartPlaylistConfig
import me.misa198.airmedy.smart.SmartRule
import me.misa198.airmedy.smart.SmartRuleField
import me.misa198.airmedy.smart.SmartRuleGroup
import me.misa198.airmedy.smart.SmartRuleOperator
import me.misa198.airmedy.smart.SmartRuleValue
import me.misa198.airmedy.sync.LibraryPlaylist
import me.misa198.airmedy.sync.LibraryTrack
import me.misa198.airmedy.ui.components.AnchoredPopupMenuHost
import androidx.compose.foundation.lazy.LazyListState
import me.misa198.airmedy.ui.screens.LibraryPlaylistsContent
import me.misa198.airmedy.ui.screens.LibraryPlaylistsUiState
import me.misa198.airmedy.ui.screens.PlaylistDetailsContent
import me.misa198.airmedy.ui.screens.PlaylistDetailsUiState
import me.misa198.airmedy.ui.screens.PlaylistListItem
import me.misa198.airmedy.ui.theme.AirmedyTheme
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
    fun resetLocale() { me.misa198.airmedy.settings.AppLocale.resetForTest(RuntimeEnvironment.getApplication()) }

    @get:Rule val compose = createComposeRule()

    private val config = SmartPlaylistConfig(
        root = SmartRuleGroup(
            rules = listOf(SmartRule(SmartRuleField.Genre, SmartRuleOperator.Is, SmartRuleValue.Text("Jazz"))),
        ),
        liveUpdating = true,
    )

    @Test
    fun U_LIB_15_local_smart_detail_offers_edit_rules_but_no_reorder_or_drag() {
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    PlaylistDetailsContent(
                        uiState = state(local = true),
                        onPlaylistEditSmart = {},
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Drag to reorder track").assertDoesNotExist()
        compose.onNodeWithContentDescription("Album options").performClick()
        compose.onNodeWithText("Edit smart rules").assertExists()
        compose.onNodeWithText("Reorder playlist").assertDoesNotExist()
    }

    @Test
    fun U_LIB_15_synced_smart_detail_hides_edit_rules_and_reorder() {
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    PlaylistDetailsContent(
                        uiState = state(local = false),
                        onPlaylistEditSmart = {},
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Drag to reorder track").assertDoesNotExist()
        compose.onNodeWithContentDescription("Album options").performClick()
        compose.onNodeWithText("Edit smart rules").assertDoesNotExist()
        compose.onNodeWithText("Reorder playlist").assertDoesNotExist()
    }

    @Test
    fun U_LIB_14_browser_offers_edit_rules_only_for_a_local_smart_row() {
        var edited = false
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    LibraryPlaylistsContent(
                        uiState = LibraryPlaylistsUiState(
                            listOf(
                                PlaylistListItem("smart", "Local Smart", isSmart = true),
                                PlaylistListItem("legacy", "Synced Smart", isSmart = true, isLegacySync = true),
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

        compose.onNodeWithText("Synced Smart").performTouchInput { longClick() }
        compose.onNodeWithText("Edit smart rules").assertDoesNotExist()
    }

    private fun state(local: Boolean) = PlaylistDetailsUiState(
        playlist = LibraryPlaylist(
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
