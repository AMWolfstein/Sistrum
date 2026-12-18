package com.amwolfstein.sistrum.ui.navigation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.AppDestination
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.components.AnchoredPopupMenuHost
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import dev.chrisbanes.haze.rememberHazeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MiniPlayerTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun hidesWhenPlaybackIsIdleOrFailed() {
        var playbackState by mutableStateOf<PlaybackState>(PlaybackState.Idle)
        composeTestRule.setContent { NavigationChromeForTest(playbackState) }
        composeTestRule.onAllNodesWithText(item.title).assertCountEquals(0)

        playbackState = PlaybackState.Failed(item.trackId, "unavailable")
        composeTestRule.onAllNodesWithText(item.title).assertCountEquals(0)
    }

    @Test
    fun displaysMetadataAndDispatchesTransportControls() {
        val calls = mutableListOf<String>()
        composeTestRule.setContent {
            NavigationChromeForTest(
                state = PlaybackState.Playing(item, positionMs = 0L, durationMs = 120_000L),
                queue = PlaybackQueueSnapshot(activeTrackIds = listOf(item.trackId), currentIndex = 0),
                onPrevious = { calls += "previous" },
                onPlayPause = { calls += "pause" },
                onNext = { calls += "next" },
            )
        }

        composeTestRule.onNodeWithText(item.title).assertExists()
        composeTestRule.onNodeWithText(item.artist).assertExists()
        composeTestRule.onNodeWithContentDescription("Previous").assertWidthIsEqualTo(38.dp).performClick()
        composeTestRule.onNodeWithContentDescription("Pause").assertWidthIsEqualTo(40.dp).performClick()
        composeTestRule.onNodeWithContentDescription("Next").assertWidthIsEqualTo(38.dp).performClick()

        assertEquals(listOf("previous", "pause", "next"), calls)
    }

    @Test
    fun newlyStartedPlaybackSlidesMiniPlayerUpFromNavigation() {
        var playbackState by mutableStateOf<PlaybackState>(PlaybackState.Idle)
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            NavigationChromeForTest(playbackState)
        }

        playbackState = PlaybackState.Playing(item, positionMs = 0L, durationMs = 120_000L)
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.mainClock.advanceTimeByFrame()
        val startingTop =
            composeTestRule
                .onNodeWithText(item.title)
                .fetchSemanticsNode()
                .boundsInRoot.top

        composeTestRule.mainClock.advanceTimeBy(300)
        val restingTop =
            composeTestRule
                .onNodeWithText(item.title)
                .fetchSemanticsNode()
                .boundsInRoot.top

        assertTrue(
            "Mini player should slide upward when playback starts (start=$startingTop, end=$restingTop)",
            restingTop < startingTop,
        )
    }

    @Test
    fun pausedStateUsesPlayAndPreparingDisablesTheTransportToggle() {
        var playbackState by mutableStateOf<PlaybackState>(PlaybackState.Paused(item, 0L, 120_000L))
        composeTestRule.setContent { NavigationChromeForTest(playbackState) }
        composeTestRule.onNodeWithContentDescription("Play").assertExists()

        playbackState = PlaybackState.Preparing(item)
        composeTestRule.onNodeWithContentDescription("Play").assertIsNotEnabled()
    }

    @Test
    fun playPauseControlTransitionsItsAccessibleStateWithPlayback() {
        var playbackState by mutableStateOf<PlaybackState>(PlaybackState.Paused(item, 0L, 120_000L))
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent { NavigationChromeForTest(playbackState) }

        composeTestRule.onNodeWithContentDescription("Play").assertExists()
        playbackState = PlaybackState.Playing(item, positionMs = 0L, durationMs = 120_000L)
        composeTestRule.mainClock.advanceTimeBy(260)

        composeTestRule.onNodeWithContentDescription("Pause").assertExists()
    }

    @Test
    fun draggingMiniPlayerDownDismissesIt() {
        var dismisses = 0
        var opens = 0
        composeTestRule.setContent {
            NavigationChromeForTest(
                state = PlaybackState.Playing(item, positionMs = 0L, durationMs = 120_000L),
                onDismiss = { dismisses += 1 },
                onOpenFullScreenPlayer = { opens += 1 },
            )
        }

        composeTestRule.onNodeWithText(item.title).performTouchInput { swipeDown() }
        composeTestRule.waitUntil(timeoutMillis = 2_000) { dismisses == 1 }
        composeTestRule.waitForIdle()

        assertEquals(1, dismisses)
        assertEquals(0, opens)
        // The merged node is the whole touch target, which stays put; the title slides away.
        composeTestRule.onNodeWithText(item.title, useUnmergedTree = true).assertIsNotDisplayed()
    }

    @Test
    fun reversingADownwardMiniPlayerDragReturnsItToRestWithoutDismissing() {
        var dismisses = 0
        var opens = 0
        composeTestRule.setContent {
            NavigationChromeForTest(
                state = PlaybackState.Playing(item, positionMs = 0L, durationMs = 120_000L),
                onDismiss = { dismisses += 1 },
                onOpenFullScreenPlayer = { opens += 1 },
            )
        }

        composeTestRule.onNodeWithText(item.title).performTouchInput {
            down(center)
            moveBy(Offset(x = 0f, y = 64f))
            moveBy(Offset(x = 0f, y = -64f))
            up()
        }
        composeTestRule.waitForIdle()

        assertEquals(0, dismisses)
        assertEquals(0, opens)
        composeTestRule.onNodeWithText(item.title).assertExists()
    }

    @Test
    fun draggingMiniPlayerUpOpensTheFullScreenPlayer() {
        var opens = 0
        composeTestRule.setContent {
            NavigationChromeForTest(
                state = PlaybackState.Playing(item, positionMs = 0L, durationMs = 120_000L),
                onFullScreenPlayerDragEnd = { shouldOpen -> if (shouldOpen) opens += 1 },
            )
        }

        composeTestRule.onNodeWithText(item.title).performTouchInput { swipeUp() }
        composeTestRule.waitUntil(timeoutMillis = 2_000) { opens == 1 }

        assertEquals(1, opens)
    }

    @Test
    fun longPressingMiniPlayerOpensTheCurrentTrackContextMenu() {
        var opens = 0
        composeTestRule.setContent {
            NavigationChromeForTest(
                state = PlaybackState.Playing(item, positionMs = 0L, durationMs = 120_000L),
                contextTrack = LibraryTrack(id = item.trackId, title = item.title, artists = item.artist),
                onOpenFullScreenPlayer = { opens += 1 },
            )
        }

        composeTestRule.onNodeWithText(item.title).performTouchInput { longClick() }

        composeTestRule.onNodeWithText("Track info").assertExists()
        assertEquals(0, opens)
    }

    @Test
    fun reversingAnUpwardMiniPlayerDragToASubSlopRemainderDoesNotOpenFullscreen() {
        var opens = 0
        composeTestRule.setContent {
            NavigationChromeForTest(
                state = PlaybackState.Playing(item, positionMs = 0L, durationMs = 120_000L),
                onOpenFullScreenPlayer = { opens += 1 },
            )
        }

        composeTestRule.onNodeWithText(item.title).performTouchInput {
            down(center)
            moveBy(Offset(x = 0f, y = -64f))
            moveBy(Offset(x = 0f, y = 56f))
            up()
        }
        composeTestRule.waitForIdle()

        assertEquals(0, opens)
        composeTestRule.onNodeWithText(item.title).assertExists()
    }

    @Test
    fun swipingMetadataLeftSkipsToTheNextTrackWithNoVerticalPlayerAction() {
        val calls = mutableListOf<String>()
        composeTestRule.setContent {
            NavigationChromeForTest(
                state = PlaybackState.Playing(item, positionMs = 0L, durationMs = 120_000L),
                onNext = { calls += "next" },
                onDismiss = { calls += "dismiss" },
                onOpenFullScreenPlayer = { calls += "open" },
            )
        }

        swipeMetadata(item.title, -80.dp)
        composeTestRule.waitUntil(timeoutMillis = 2_000) { calls.isNotEmpty() }

        assertEquals(listOf("next"), calls)
    }

    @Test
    fun swipingMetadataRightReturnsToThePreviousTrack() {
        val calls = mutableListOf<String>()
        composeTestRule.setContent {
            NavigationChromeForTest(
                state = PlaybackState.Playing(item, positionMs = 0L, durationMs = 120_000L),
                onPrevious = { calls += "previous" },
            )
        }

        swipeMetadata(item.artist, 80.dp)
        composeTestRule.waitUntil(timeoutMillis = 2_000) { calls.isNotEmpty() }

        assertEquals(listOf("previous"), calls)
    }

    @Test
    fun shortSlowMetadataDragDoesNotDispatchTransport() {
        val calls = mutableListOf<String>()
        composeTestRule.setContent {
            NavigationChromeForTest(
                state = PlaybackState.Playing(item, positionMs = 0L, durationMs = 120_000L),
                onPrevious = { calls += "previous" },
                onNext = { calls += "next" },
            )
        }

        composeTestRule.onNodeWithText(item.title).performTouchInput {
            down(center)
            moveBy(Offset(x = 20f, y = 0f), delayMillis = 300)
            up()
        }
        composeTestRule.waitForIdle()

        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun metadataSwipeUsesTheLatestQueueNavigationAvailability() {
        var queue by mutableStateOf(PlaybackQueueSnapshot())
        val calls = mutableListOf<String>()
        composeTestRule.setContent {
            NavigationChromeForTest(
                state = PlaybackState.Playing(item, positionMs = 0L, durationMs = 120_000L),
                queue = queue,
                onNext = { calls += "next" },
            )
        }

        // The mini-player remains mounted while playback queue state changes.
        // Swipe must observe the new queue just like the visible Next button.
        queue =
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("track-1", "track-2"),
                activeTrackIds = listOf("track-1", "track-2"),
                currentIndex = 0,
            )
        swipeMetadata(item.title, -80.dp)
        composeTestRule.waitUntil(timeoutMillis = 2_000) { calls.isNotEmpty() }

        assertEquals(listOf("next"), calls)
    }

    @Test
    fun compactChromeShowsTheActiveDestinationPlayPauseAndNext() {
        var compact by mutableStateOf(true)
        val calls = mutableListOf<String>()
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    NavigationChrome(
                        selectedDestination = AppDestination.Home,
                        playbackState = PlaybackState.Playing(item, positionMs = 0L, durationMs = 120_000L),
                        hazeState = rememberHazeState(),
                        compact = compact,
                        onExpandClick = { compact = false },
                        onDestinationSelected = {},
                        onPreviousClick = { calls += "previous" },
                        onPlayPauseClick = { calls += "pause" },
                        onNextClick = { calls += "next" },
                        onMiniPlayerDismiss = { compact = false },
                    )
                }
            }
        }

        composeTestRule.onNodeWithContentDescription("Home").assertExists()
        composeTestRule.onNodeWithContentDescription("Home").assertWidthIsEqualTo(48.dp)
        composeTestRule.onAllNodes(hasContentDescription("Previous")).assertCountEquals(0)
        composeTestRule.onNodeWithContentDescription("Pause").performClick()
        composeTestRule.onNodeWithContentDescription("Next").performClick()
        assertEquals(listOf("pause", "next"), calls)

        composeTestRule.onNodeWithContentDescription("Home").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Previous").assertExists()
        composeTestRule.onNodeWithContentDescription("Next").assertExists()
    }

    /** Swipes across the title or artist itself; the merged node also covers the transport buttons. */
    private fun swipeMetadata(
        text: String,
        distance: Dp,
    ) {
        composeTestRule.onNodeWithText(text, useUnmergedTree = true).performTouchInput {
            val start = if (distance.value < 0) Offset(-distance.toPx(), centerY) else Offset(1f, centerY)
            swipe(start, start + Offset(distance.toPx(), 0f), durationMillis = 200)
        }
    }

    @androidx.compose.runtime.Composable
    private fun NavigationChromeForTest(
        state: PlaybackState,
        queue: PlaybackQueueSnapshot = PlaybackQueueSnapshot(),
        onPrevious: () -> Unit = {},
        onPlayPause: () -> Unit = {},
        onNext: () -> Unit = {},
        onDismiss: () -> Unit = {},
        onOpenFullScreenPlayer: () -> Unit = {},
        contextTrack: LibraryTrack? = null,
        onFullScreenPlayerDragEnd: (Boolean) -> Unit = {},
    ) {
        SistrumTheme(themeMode = ThemeMode.Dark) {
            AnchoredPopupMenuHost(hazeState = null) {
                NavigationChrome(
                    selectedDestination = AppDestination.Home,
                    playbackState = state,
                    playbackQueue = queue,
                    hazeState = rememberHazeState(),
                    onDestinationSelected = {},
                    onPreviousClick = onPrevious,
                    onPlayPauseClick = onPlayPause,
                    onNextClick = onNext,
                    onMiniPlayerDismiss = onDismiss,
                    onOpenFullScreenPlayer = onOpenFullScreenPlayer,
                    onFullScreenPlayerDragEnd = onFullScreenPlayerDragEnd,
                    contextTrack = contextTrack,
                )
            }
        }
    }

    private companion object {
        val item =
            PlaybackItem(
                trackId = "track-1",
                title = "A very long title that should move across the mini player",
                artist = "A very long artist name that should also move",
                audioPath = "/audio/track-1.flac",
            )
    }
}
