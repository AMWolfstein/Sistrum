package me.misa198.airmedy.parity.playlists

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import me.misa198.airmedy.settings.ThemeMode
import me.misa198.airmedy.ui.components.AnchoredPopupMenuHost
import me.misa198.airmedy.ui.screens.CreatePlaylistBottomSheet
import me.misa198.airmedy.ui.screens.ImportPlaylistBottomSheet
import me.misa198.airmedy.ui.screens.LibraryPlaylistsContent
import me.misa198.airmedy.ui.screens.LibraryPlaylistsUiState
import me.misa198.airmedy.ui.screens.PlaylistListItem
import me.misa198.airmedy.ui.theme.AirmedyTheme
import org.junit.Assert.assertEquals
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
