package com.amwolfstein.sistrum.parity.shell

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.navigation.FullScreenPlayer
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Desktop G-27 appearance choices applied in every full-player layout that shows the surface. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class ShellPlayerAppearanceParityTest {
    @get:Rule
    val compose = createComposeRule()

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val item = PlaybackItem("track-1", "Title", "Artist", "/audio/track-1.flac")

    private fun label(id: Int) = app.getString(id)

    private fun backgroundChoice(): String {
        val living = compose.onAllNodesWithTag("player_background_living").fetchSemanticsNodes().isNotEmpty()
        val solid = compose.onAllNodesWithTag("player_background_solid").fetchSemanticsNodes().isNotEmpty()
        assertTrue("exactly one player background choice applies", living != solid)
        return if (living) "background_living" else "background_solid"
    }

    @Composable
    private fun Player(
        size: Pair<Dp, Dp>,
        vinyl: Boolean,
        livingArtwork: Boolean,
        livingLyrics: Boolean,
    ) {
        SistrumTheme(themeMode = ThemeMode.Dark) {
            Box(Modifier.requiredSize(size.first, size.second)) {
                FullScreenPlayer(
                    visible = true,
                    dragProgress = 0f,
                    isDragging = false,
                    openingFromMiniPlayerSwipe = false,
                    // Paused keeps the record's frame loop from holding Compose busy in the host runner.
                    playbackState = PlaybackState.Paused(item, 0L, 120_000L),
                    queue = PlaybackQueueSnapshot(activeTrackIds = listOf("track-1"), currentIndex = 0),
                    queueTracks =
                        listOf(
                            com.amwolfstein.sistrum.library.model
                                .LibraryTrack(id = "track-1", title = "Title", artists = "Artist"),
                        ),
                    lyrics = Lyric("First line", "test"),
                    livingArtworkBackground = livingArtwork,
                    livingLyricsBackground = livingLyrics,
                    vinylArtwork = vinyl,
                    volume = 0.5f,
                    onSeek = {},
                    onVolumeChange = {},
                    onPrevious = {},
                    onPlayPause = {},
                    onNext = {},
                    onOpenMediaOutputSwitcher = {},
                    onDismiss = {},
                )
            }
        }
    }

    @Test
    fun G_27_wide_player_applies_the_lyrics_background_and_full_player_background_choices() {
        var livingArtwork by mutableStateOf(false)
        var livingLyrics by mutableStateOf(true)
        compose.setContent {
            Player(1000.dp to 600.dp, vinyl = false, livingArtwork = livingArtwork, livingLyrics = livingLyrics)
        }
        // Wide layout shows the lyrics panel by default and must use its own choice.
        assertEquals("background_living", backgroundChoice())
        compose.runOnIdle { livingLyrics = false }
        compose.waitForIdle()
        assertEquals("background_solid", backgroundChoice())

        compose.onAllNodesWithContentDescription(label(R.string.player_queue)).onFirst().performClick()
        compose.waitForIdle()
        compose.runOnIdle { livingArtwork = true }
        compose.waitForIdle()
        assertEquals("background_living", backgroundChoice())
        compose.runOnIdle { livingArtwork = false }
        compose.waitForIdle()
        assertEquals("background_solid", backgroundChoice())
    }

    @Test
    fun G_27_square_player_applies_vinyl_artwork_and_the_lyrics_background_choice() {
        var vinyl by mutableStateOf(false)
        var livingArtwork by mutableStateOf(false)
        var livingLyrics by mutableStateOf(true)
        compose.setContent {
            Player(360.dp to 360.dp, vinyl = vinyl, livingArtwork = livingArtwork, livingLyrics = livingLyrics)
        }
        compose.onNodeWithTag("square_player_layout").assertExists()
        compose.onNodeWithTag("vinyl_artwork").assertDoesNotExist()
        compose.onNodeWithTag("square_player_artwork_background").assertExists()
        compose.runOnIdle { vinyl = true }
        compose.waitForIdle()
        compose.onNodeWithTag("vinyl_artwork").assertExists()

        compose.onAllNodesWithContentDescription(label(R.string.player_lyrics)).onFirst().performClick()
        compose.waitForIdle()
        assertEquals("background_living", backgroundChoice())
        compose.runOnIdle { livingLyrics = false }
        compose.waitForIdle()
        assertEquals("background_solid", backgroundChoice())
    }

    @Test
    fun G_27_phone_player_applies_vinyl_artwork_and_the_lyrics_background_choice() {
        var vinyl by mutableStateOf(true)
        var livingArtwork by mutableStateOf(false)
        var livingLyrics by mutableStateOf(true)
        compose.setContent {
            Player(400.dp to 900.dp, vinyl = vinyl, livingArtwork = livingArtwork, livingLyrics = livingLyrics)
        }
        compose.onNodeWithTag("vinyl_artwork").assertExists()
        compose.runOnIdle { vinyl = false }
        compose.waitForIdle()
        compose.onNodeWithTag("vinyl_artwork").assertDoesNotExist()

        compose.onAllNodesWithContentDescription(label(R.string.player_lyrics)).onFirst().performClick()
        compose.waitForIdle()
        assertEquals("background_living", backgroundChoice())
        compose.runOnIdle { livingLyrics = false }
        compose.waitForIdle()
        assertEquals("background_solid", backgroundChoice())
    }
}
