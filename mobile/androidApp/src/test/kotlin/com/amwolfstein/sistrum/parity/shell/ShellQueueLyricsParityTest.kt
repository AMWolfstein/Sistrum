package com.amwolfstein.sistrum.parity.shell

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.components.AnchoredPopupMenuHost
import com.amwolfstein.sistrum.ui.navigation.FullScreenQueuePanel
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Desktop queue-menu Refresh Lyrics rules. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ShellQueueLyricsParityTest {
    @get:Rule
    val compose = createComposeRule()

    private fun text(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    private fun showQueue(
        canRefresh: Boolean = true,
        onRefresh: (String) -> Unit = {},
    ) {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    Box(Modifier.size(400.dp, 320.dp)) {
                        FullScreenQueuePanel(
                            queue = PlaybackQueueSnapshot(activeTrackIds = listOf("a", "b"), currentIndex = 0),
                            tracks =
                                listOf(
                                    LibraryTrack("a", "Track A", "Artist"),
                                    LibraryTrack("b", "Track B", "Artist"),
                                ),
                            currentTrackId = "a",
                            isPlaying = true,
                            onTrackSelected = {},
                            onReorder = {},
                            onShuffleChange = {},
                            onRepeatModeChange = {},
                            onRefreshLyrics = onRefresh,
                            canRefreshLyrics = canRefresh,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun U_PLAY_07_U_LIB_12_queue_menu_refreshes_the_current_track_lyrics() {
        val refreshed = mutableListOf<String>()
        showQueue(onRefresh = { refreshed += it })
        compose.onNodeWithText("Track A").performTouchInput { longClick() }
        compose
            .onNodeWithText(text(R.string.track_context_refresh_lyrics))
            .assertIsEnabled()
            .performClick()
        compose.runOnIdle { assertEquals(listOf("a"), refreshed) }
    }

    @Test
    fun U_PLAY_07_U_LIB_12_queue_menu_disables_refresh_for_another_row() {
        showQueue()
        compose.onNodeWithText("Track B").performTouchInput { longClick() }
        compose.onNodeWithText(text(R.string.track_context_refresh_lyrics)).assertIsNotEnabled()
    }

    @Test
    fun U_PLAY_07_U_LIB_12_queue_menu_disables_refresh_when_lyrics_search_is_unavailable() {
        showQueue(canRefresh = false)
        compose.onNodeWithText("Track A").performTouchInput { longClick() }
        compose.onNodeWithText(text(R.string.track_context_refresh_lyrics)).assertIsNotEnabled()
    }
}
