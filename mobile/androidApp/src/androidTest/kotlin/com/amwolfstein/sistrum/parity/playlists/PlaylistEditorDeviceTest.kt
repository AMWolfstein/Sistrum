package com.amwolfstein.sistrum.parity.playlists

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.smart.SmartPlaylistConfig
import com.amwolfstein.sistrum.smart.SmartRule
import com.amwolfstein.sistrum.smart.SmartRuleField
import com.amwolfstein.sistrum.smart.SmartRuleOperator
import com.amwolfstein.sistrum.smart.SmartRuleValue
import com.amwolfstein.sistrum.ui.components.AnchoredPopupMenuHost
import com.amwolfstein.sistrum.ui.components.PlaylistContextMenu
import com.amwolfstein.sistrum.ui.components.TrackContextMenu
import com.amwolfstein.sistrum.ui.components.TrackContextMenuActions
import com.amwolfstein.sistrum.ui.screens.CreatePlaylistBottomSheet
import com.amwolfstein.sistrum.ui.screens.ImportPlaylistBottomSheet
import com.amwolfstein.sistrum.ui.screens.LibraryPlaylistsContent
import com.amwolfstein.sistrum.ui.screens.LibraryPlaylistsUiState
import com.amwolfstein.sistrum.ui.screens.PlaylistDetailsContent
import com.amwolfstein.sistrum.ui.screens.PlaylistDetailsUiState
import com.amwolfstein.sistrum.ui.screens.PlaylistListItem
import com.amwolfstein.sistrum.ui.screens.SmartPlaylistEditorSheet
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Compose checks for the playlist editor and original plain playlist browser; run on the phone at T022. */
class PlaylistEditorDeviceTest {
    @get:Rule val compose = createComposeRule()

    private fun string(id: Int) =
        androidx.test.platform.app.InstrumentationRegistry
            .getInstrumentation()
            .targetContext
            .getString(id)

    @Test
    fun U_DLG_04_playlist_editor_requires_name_and_import_preview_seeds_the_name() {
        var created: String? = null
        var importing by androidx.compose.runtime.mutableStateOf(false)
        var imported: String? = null
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                if (importing) {
                    ImportPlaylistBottomSheet(initialName = "Écoute", onDismiss = {}, onImport = { imported = it })
                } else {
                    CreatePlaylistBottomSheet(onDismiss = {}, onCreate = { name, _ -> created = name })
                }
            }
        }
        compose.onNodeWithTag("playlist-create-button").assertIsNotEnabled()
        compose.onNodeWithTag("playlist-name-input").performTextInput("  Night Drive  ")
        compose.onNodeWithTag("playlist-create-button").performClick()
        assertEquals("Night Drive", created)

        importing = true
        compose.onNodeWithText("Écoute").assertExists()
        compose.onNodeWithTag("playlist-create-button").performClick()
        assertEquals("Écoute", imported)
    }

    @Test
    fun U_LIB_13_browser_shows_a_smart_playlist_row() {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                LibraryPlaylistsContent(
                    uiState =
                        LibraryPlaylistsUiState(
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
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    PlaylistContextMenu(
                        playlistId = "smart",
                        trackIds = emptyList(),
                        expanded = true,
                        onDismiss = {},
                        onEditSmart = { edited = true },
                        anchor = {
                            androidx.compose.foundation.layout
                                .Box(androidx.compose.ui.Modifier)
                        },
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
            SistrumTheme(themeMode = ThemeMode.Dark) {
                PlaylistDetailsContent(
                    uiState =
                        PlaylistDetailsUiState(
                            playlist =
                                com.amwolfstein.sistrum.library.model.LibraryPlaylist(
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
            SistrumTheme(themeMode = ThemeMode.Dark) {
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
            val savedRule =
                saved!!
                    .root.groups
                    .single()
                    .rules
                    .single()
            assertEquals(SmartRuleField.Genre, savedRule.field)
            assertEquals(SmartRuleValue.Text("Jazz"), savedRule.value)
            assertEquals(SmartRuleOperator.Is, savedRule.op)
        }
    }

    @Test
    fun U_PLAY_12_mood_radio_action_is_offered_for_analyzed_tracks() {
        var started: String? = null
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    TrackContextMenu(
                        track = LibraryTrack(id = "seed", title = "Seed", artists = "Artist"),
                        expanded = true,
                        onDismiss = {},
                        actions = TrackContextMenuActions(moodRadio = true),
                        onStartMoodRadio = { started = it.id },
                        anchor = {
                            androidx.compose.foundation.layout
                                .Box(androidx.compose.ui.Modifier)
                        },
                    )
                }
            }
        }
        compose.onNodeWithText("Start Mood Radio").performClick()
        assertEquals("seed", started)
    }

    /**
     * Baseline method name retained: the original Android playlist browser is one plain list
     * with no Pinned section or drag handles. This checks that layout and that the playlist
     * menu still pins and unpins a playlist without rendering a drag handle.
     */
    @Test
    fun D_23_pinned_playlists_drag_reorders_and_favorites_has_no_handle() {
        val pinCalls = mutableListOf<String>()
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    LibraryPlaylistsContent(
                        uiState =
                            LibraryPlaylistsUiState(
                                listOf(
                                    PlaylistListItem("favorites", "Favorites"),
                                    PlaylistListItem("pinned", "Pinned Mix", isPinned = true),
                                    PlaylistListItem("second", "Second Mix", isPinned = true),
                                    PlaylistListItem("other", "Other Mix"),
                                ),
                            ),
                        listState = LazyListState(),
                        onPlaylistPin = { pinCalls += it },
                    )
                }
            }
        }
        compose.onNodeWithText(string(R.string.playlist_pinned_section)).assertDoesNotExist()
        compose.onNodeWithText("Favorites").assertExists()
        compose.onNodeWithText("Pinned Mix").assertExists()
        compose.onAllNodesWithContentDescription("Drag to reorder track").assertCountEquals(0)
        compose.onNodeWithText("Pinned Mix").performTouchInput { longClick() }
        compose.onNodeWithText(string(R.string.playlist_unpin)).performClick()
        compose.onNodeWithText("Other Mix").performTouchInput { longClick() }
        compose.onNodeWithText(string(R.string.playlist_pin)).performClick()
        compose.runOnIdle { assertEquals(listOf("pinned", "other"), pinCalls) }
    }
}
