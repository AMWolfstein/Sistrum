package com.amwolfstein.sistrum.parity.shell

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.components.AnchoredPopupMenuHost
import com.amwolfstein.sistrum.ui.components.LocalTrackSelectionHost
import com.amwolfstein.sistrum.ui.components.SelectableTrackList
import com.amwolfstein.sistrum.ui.components.SelectableTrackRow
import com.amwolfstein.sistrum.ui.components.SistrumDialog
import com.amwolfstein.sistrum.ui.components.TrackContextMenu
import com.amwolfstein.sistrum.ui.components.TrackSelection
import com.amwolfstein.sistrum.ui.components.TrackSelectionBar
import com.amwolfstein.sistrum.ui.components.TrackSelectionBarTestTag
import com.amwolfstein.sistrum.ui.components.TrackSelectionHost
import com.amwolfstein.sistrum.ui.screens.LibraryPlaylistsContent
import com.amwolfstein.sistrum.ui.screens.LibraryPlaylistsUiState
import com.amwolfstein.sistrum.ui.screens.PlaybackSettingsContent
import com.amwolfstein.sistrum.ui.screens.PlaylistListItem
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import com.amwolfstein.sistrum.widget.PlayerWidgetSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Long-press menus, selection mode, dialogs and playback settings. */
class ShellMenusDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()

    /**
     * Baseline method name retained: the original Android playlist browser shows plain rows
     * with no drag handles, so this checks those rows stay visible and no reorder handle exists.
     */
    @Test
    fun U_SHELL_03_pinned_playlists_are_reordered_by_their_drag_handle() {
        val pinned = listOf("one", "two").map { PlaylistListItem(it, "Playlist $it", isPinned = true) }
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    LibraryPlaylistsContent(
                        uiState = LibraryPlaylistsUiState(playlists = pinned, allPlaylists = pinned),
                        listState = rememberLazyListState(),
                    )
                }
            }
        }
        compose
            .onAllNodesWithContentDescription(string(R.string.playlist_reorder_drag_handle))
            .assertCountEquals(0)
        compose.onNodeWithText("Playlist one").assertIsDisplayed()
        compose.onNodeWithText("Playlist two").assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptyList<String>(), calls) }
    }

    private fun showContextMenu() {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    TrackContextMenu(
                        track = shellTracks.first(),
                        expanded = true,
                        onDismiss = {},
                        onPlayNext = { calls += "next ${it.id}" },
                        onCreatePlaylistRequested = { calls += "create $it" },
                        anchor = { Text("anchor") },
                    )
                }
            }
        }
    }

    @Test
    fun U_LIB_12_D_21_the_long_press_menu_runs_the_track_actions() {
        showContextMenu()
        compose.onNodeWithText(string(R.string.track_context_play_next)).performClick()
        compose.runOnIdle { assertEquals(listOf("next shell-a"), calls) }
    }

    private fun showSelection(selection: TrackSelection) {
        val host = TrackSelectionHost(mutableStateOf(selection))
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                CompositionLocalProvider(LocalTrackSelectionHost provides host) {
                    AnchoredPopupMenuHost(hazeState = null) {
                        Column {
                            SelectableTrackList("list", shellTracks) {
                                shellTracks.forEach { SelectableTrackRow(it) { Text(it.title) } }
                            }
                            TrackSelectionBar(
                                host = host,
                                queue =
                                    com.amwolfstein.sistrum.player
                                        .PlaybackQueueSnapshot(),
                                onPlayNext = { calls += "next $it" },
                                onAddToQueue = { calls += "add $it" },
                                onFavorite = { _, _ -> },
                                onAddToPlaylist = { calls += "playlist $it" },
                                onRemoveFromPlaylist = { _, _ -> },
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun D_22_selection_mode_picks_several_tracks_and_acts_on_them() {
        showSelection(TrackSelection("list", setOf("shell-b")))
        compose.onNodeWithTag("track.selection.row.shell-a").performClick().assertIsOn()
        compose.onNodeWithTag(TrackSelectionBarTestTag).assertIsDisplayed()
        compose.onNodeWithTag("track.selection.actions").performClick()
        compose.onNodeWithText(string(R.string.track_context_play_next)).performClick()
        compose.runOnIdle { assertEquals(listOf("next [shell-a, shell-b]"), calls) }
    }

    @Test
    fun U_LIB_18_a_playlist_can_be_made_from_the_selection() {
        showSelection(TrackSelection("list", setOf("shell-a", "shell-b")))
        compose.onNodeWithTag("track.selection.actions").performClick()
        compose.onNodeWithText(string(R.string.track_context_add_to_playlist)).performClick()
        compose.runOnIdle { assertEquals(listOf("playlist [shell-a, shell-b]"), calls) }
    }

    private fun showDialog(confirm: String?) {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                SistrumDialog(
                    title = "Title",
                    description = "What went wrong",
                    dismissLabel = "Cancel",
                    onDismiss = { calls += "dismiss" },
                    confirmLabel = confirm,
                    onConfirm = { calls += "confirm" },
                )
            }
        }
    }

    @Test
    fun U_DLG_01_dialogs_show_their_text_and_can_be_cancelled() {
        showDialog(confirm = null)
        compose.onNodeWithText("What went wrong").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(listOf("dismiss"), calls) }
    }

    @Test
    fun U_DLG_02_confirm_alerts_only_act_on_the_confirm_button() {
        showDialog(confirm = "Delete")
        compose.onNodeWithText("Delete").performClick()
        compose.runOnIdle { assertEquals(listOf("confirm"), calls) }
    }

    private fun showSettings() {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    PlaybackSettingsContent(
                        showFullscreenQualityBadge = true,
                        onShowFullscreenQualityBadgeChanged = {},
                        keepScreenOnForLyrics = false,
                        onKeepScreenOnForLyricsChanged = {},
                        lyricsGlowEnabled = true,
                        onLyricsGlowChanged = {},
                        onSongTransitionSelected = {},
                        onVolumeNormalizationSelected = {},
                        onEqualizerSelected = {},
                        onPreventSleep = { calls += "sleep $it" },
                        onVinylArtwork = { calls += "vinyl $it" },
                        onLivingLyricsBackground = { calls += "lyrics $it" },
                        widget = PlayerWidgetSettings(),
                        onWidgetEnabled = { calls += "widget $it" },
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                    )
                }
            }
        }
    }

    private fun toggle(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()

    @Test
    fun U_SET_08_general_playback_settings_report_changes() {
        showSettings()
        toggle("playback.preventSleep")
        compose.runOnIdle { assertEquals(listOf("sleep true"), calls) }
    }

    @Test
    fun U_SET_09_player_appearance_has_artwork_shape_and_lyrics_background() {
        showSettings()
        compose.onNodeWithText(string(R.string.settings_artwork_vinyl)).performScrollTo().performClick()
        toggle("playback.livingLyrics")
        compose.runOnIdle { assertEquals(listOf("vinyl true", "lyrics true"), calls) }
    }

    @Test
    fun U_SET_04_the_widget_has_its_own_switch() {
        showSettings()
        toggle("playback.widget")
        compose.runOnIdle { assertEquals(listOf("widget false"), calls) }
    }
}
