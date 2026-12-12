package me.misa198.airmedy.parity.playlists

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import me.misa198.airmedy.settings.ThemeMode
import me.misa198.airmedy.ui.components.AnchoredPopupMenuHost
import me.misa198.airmedy.smart.SmartPlaylistConfig
import me.misa198.airmedy.smart.SmartRule
import me.misa198.airmedy.smart.SmartRuleField
import me.misa198.airmedy.smart.SmartRuleOperator
import me.misa198.airmedy.smart.SmartRuleValue
import me.misa198.airmedy.sync.LibraryTrack
import me.misa198.airmedy.ui.components.PlaylistContextMenu
import me.misa198.airmedy.ui.components.TrackContextMenu
import me.misa198.airmedy.ui.components.TrackContextMenuActions
import me.misa198.airmedy.ui.screens.CreatePlaylistBottomSheet
import me.misa198.airmedy.ui.screens.ImportPlaylistBottomSheet
import me.misa198.airmedy.ui.screens.LibraryPlaylistsContent
import me.misa198.airmedy.ui.screens.LibraryPlaylistsUiState
import me.misa198.airmedy.ui.screens.PlaylistDetailsContent
import me.misa198.airmedy.ui.screens.PlaylistDetailsUiState
import me.misa198.airmedy.ui.screens.PlaylistListItem
import me.misa198.airmedy.ui.screens.SmartPlaylistEditorSheet
import me.misa198.airmedy.ui.theme.AirmedyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Compose checks for the playlist editor and pinned section; run on the phone at T022. */
class PlaylistEditorDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun U_DLG_04_playlist_editor_requires_name_and_import_preview_seeds_the_name() {
        var created: String? = null
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                CreatePlaylistBottomSheet(onDismiss = {}, onCreate = { name, _ -> created = name })
            }
        }
        compose.onNodeWithTag("playlist-create-button").assertIsNotEnabled()
        compose.onNodeWithTag("playlist-name-input").performTextInput("  Night Drive  ")
        compose.onNodeWithTag("playlist-create-button").performClick()
        assertEquals("Night Drive", created)

        var imported: String? = null
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                ImportPlaylistBottomSheet(initialName = "Écoute", onDismiss = {}, onImport = { imported = it })
            }
        }
        compose.onNodeWithText("Écoute").assertExists()
        compose.onNodeWithTag("playlist-create-button").performClick()
        assertEquals("Écoute", imported)
    }

    @Test
    fun U_LIB_13_browser_shows_a_smart_playlist_row() {
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                LibraryPlaylistsContent(
                    uiState = LibraryPlaylistsUiState(
                        listOf(PlaylistListItem("smart", "Smart Mix", isSmart = true)),
                    ),
                    listState = LazyListState(),
                )
            }
        }
        compose.onNodeWithText("Smart Mix").assertExists()
    }

    @Test
    fun U_LIB_14_context_menu_offers_edit_rules_only_for_smart_playlists() {
        var edited = false
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    PlaylistContextMenu(
                        playlistId = "smart",
                        trackIds = emptyList(),
                        expanded = true,
                        onDismiss = {},
                        onEditSmart = { edited = true },
                        anchor = { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier) },
                    )
                }
            }
        }
        compose.onNodeWithText("Edit smart rules").performClick()
        assertTrue(edited)
    }

    @Test
    fun U_LIB_15_playlist_detail_renders_live_smart_tracks() {
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                PlaylistDetailsContent(
                    uiState = PlaylistDetailsUiState(
                        playlist = me.misa198.airmedy.sync.LibraryPlaylist(
                            id = "smart",
                            name = "Smart Mix",
                            trackIds = listOf("one"),
                            metadataJson = "{}",
                            isSmart = true,
                        ),
                        tracks = listOf(LibraryTrack(id = "one", title = "One", artists = "Artist")),
                    ),
                )
            }
        }
        compose.onNodeWithText("Smart Mix").assertExists()
        compose.onNodeWithText("One").assertExists()
    }

    @Test
    fun U_LIB_16_smart_editor_saves_valid_rules() {
        var saved: SmartPlaylistConfig? = null
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                SmartPlaylistEditorSheet(
                    editing = false,
                    initialName = "Mood Mix",
                    onDismiss = {},
                    onSave = { _, config -> saved = config },
                )
            }
        }
        // A creation sheet starts from an empty draft; enter the rule through
        // the visible form so Save is exercising the real editor path.
        compose.onAllNodesWithTag("smart-rule-value")[0].performTextInput("Jazz")
        compose.onNodeWithTag("smart-playlist-save").performClick()
        compose.runOnIdle {
            assertTrue(saved != null)
            // The editor flattens the visible leaf into a child group, exactly
            // like the desktop draft does on save.
            assertEquals(emptyList<SmartRule>(), saved!!.root.rules)
            val savedRule = saved!!.root.groups.single().rules.single()
            assertEquals(SmartRuleField.Genre, savedRule.field)
            assertEquals(SmartRuleValue.Text("Jazz"), savedRule.value)
            assertEquals(SmartRuleOperator.Is, savedRule.op)
        }
    }

    @Test
    fun U_PLAY_12_mood_radio_action_is_offered_for_analyzed_tracks() {
        var started: String? = null
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                TrackContextMenu(
                    track = LibraryTrack(id = "seed", title = "Seed", artists = "Artist"),
                    expanded = true,
                    onDismiss = {},
                    actions = TrackContextMenuActions(moodRadio = true),
                    onStartMoodRadio = { started = it.id },
                    anchor = { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier) },
                )
            }
        }
        compose.onNodeWithText("Start Mood Radio").performClick()
        assertEquals("seed", started)
    }

    @Test
    fun D_23_pinned_playlists_drag_reorders_and_favorites_has_no_handle() {
        var movedFrom: String? = null
        var movedTo: String? = null
        compose.setContent {
            AirmedyTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    LibraryPlaylistsContent(
                        uiState = LibraryPlaylistsUiState(
                            listOf(
                                PlaylistListItem("favorites", "Favorites"),
                                PlaylistListItem("pinned", "Pinned Mix", isPinned = true),
                                PlaylistListItem("second", "Second Mix", isPinned = true),
                                PlaylistListItem("other", "Other Mix"),
                            ),
                        ),
                        listState = LazyListState(),
                        onPlaylistMovePinned = { from, to ->
                            movedFrom = from
                            movedTo = to
                        },
                    )
                }
            }
        }
        compose.onNodeWithText("Pinned").assertExists()
        compose.onNodeWithText("Favorites").assertExists()
        compose.onNodeWithText("Pinned Mix").assertExists()
        // Favorites is fixed above the section; only the two pinned manual rows
        // expose the drag handle.
        compose.onAllNodesWithContentDescription("Drag to reorder track").assertCountEquals(2)
        compose.onNodeWithTag("playlist-drag-handle-pinned").performTouchInput {
            swipe(start = center, end = center + Offset(0f, 220f), durationMillis = 800)
        }
        compose.waitForIdle()
        assertEquals("pinned", movedFrom)
        assertEquals("second", movedTo)
    }
}
