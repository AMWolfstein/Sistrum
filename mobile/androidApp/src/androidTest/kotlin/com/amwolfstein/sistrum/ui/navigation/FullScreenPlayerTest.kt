package com.amwolfstein.sistrum.ui.navigation

import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.lyrics.LyricsAuxiliaryChoices
import com.amwolfstein.sistrum.lyrics.LyricsAuxiliaryTrackId
import com.amwolfstein.sistrum.lyrics.LyricsFormat
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.player.RepeatMode
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.components.AnchoredPopupMenuHost
import com.amwolfstein.sistrum.ui.components.TrackContextArtist
import com.amwolfstein.sistrum.ui.components.TrackContextBottomSheetRequest
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

private const val WordTimedTtml =
    """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="1s" end="3s"><span begin="1s" end="2s">Hello</span> <span begin="2s" end="3s">world</span></p></div></body></tt>"""

class FullScreenPlayerTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    /** Lyrics are parsed off the main thread; wait while the test drives the frames. */
    private fun waitForParsedLyrics(tag: String) {
        composeTestRule.waitUntil(5_000) {
            composeTestRule.mainClock.advanceTimeByFrame()
            composeTestRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun lyricsPanelKeepsScreenOnOnlyWhileEnabledVisibleAndPlaying() {
        var enabled by mutableStateOf(false)
        var visible by mutableStateOf(true)
        var playing by mutableStateOf(true)
        lateinit var window: Window
        composeTestRule.setContent {
            window = checkNotNull(LocalActivity.current).window
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayer(
                        modifier = Modifier.width(400.dp).height(900.dp),
                        visible = visible,
                        dragProgress = 0f,
                        isDragging = false,
                        openingFromMiniPlayerSwipe = false,
                        playbackState =
                            if (playing) {
                                PlaybackState.Playing(item, 0L, 120_000L)
                            } else {
                                PlaybackState.Paused(item, 0L, 120_000L)
                            },
                        keepScreenOnForLyrics = enabled,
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

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        composeTestRule.onNodeWithContentDescription(context.getString(R.string.player_lyrics)).performClick()
        composeTestRule.runOnIdle { assertFalse(window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0) }
        composeTestRule.runOnIdle { enabled = true }
        composeTestRule.runOnIdle { assertTrue(window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0) }
        composeTestRule.runOnIdle { playing = false }
        composeTestRule.runOnIdle { assertFalse(window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0) }
        composeTestRule.runOnIdle { playing = true }
        composeTestRule.runOnIdle { assertTrue(window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0) }
        composeTestRule.onNodeWithContentDescription(context.getString(R.string.player_queue)).performClick()
        composeTestRule.runOnIdle { assertFalse(window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0) }
        composeTestRule.onNodeWithContentDescription(context.getString(R.string.player_lyrics)).performClick()
        composeTestRule.runOnIdle { assertTrue(window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0) }
        composeTestRule.runOnIdle { enabled = false }
        composeTestRule.runOnIdle { assertFalse(window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0) }
        composeTestRule.runOnIdle { enabled = true }
        composeTestRule.runOnIdle { visible = false }
        composeTestRule.runOnIdle { assertFalse(window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0) }
    }

    @Test
    fun preparingPlaybackUsesMetadataDuration() {
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayer(
                        modifier = Modifier.width(400.dp).height(900.dp),
                        visible = true,
                        dragProgress = 0f,
                        isDragging = false,
                        openingFromMiniPlayerSwipe = false,
                        playbackState = PlaybackState.Preparing(item),
                        queueTracks =
                            listOf(
                                LibraryTrack(
                                    id = item.trackId,
                                    title = item.title,
                                    artists = item.artist,
                                    metadataJson = "{\"duration\":245}",
                                ),
                            ),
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

        composeTestRule.onNodeWithTag(FullScreenPlayerDurationTestTag).assertExists()
        composeTestRule.onNodeWithText("4:05").assertExists()
    }

    @Test
    fun pausedArtworkKeepsItsSizeWhenSkippingToTheNextTrack() {
        var playbackState by mutableStateOf<PlaybackState>(PlaybackState.Paused(item, 0L, 120_000L))
        val trackIds = listOf(item.trackId, secondItem.trackId)
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayer(
                        modifier = Modifier.width(400.dp).height(900.dp),
                        visible = true,
                        dragProgress = 0f,
                        isDragging = false,
                        openingFromMiniPlayerSwipe = false,
                        playbackState = playbackState,
                        queue = PlaybackQueueSnapshot(originalTrackIds = trackIds, activeTrackIds = trackIds, currentIndex = 0),
                        livingArtworkBackground = false,
                        volume = 0.5f,
                        onSeek = {},
                        onVolumeChange = {},
                        onPrevious = {},
                        onPlayPause = {},
                        onNext = { playbackState = PlaybackState.Preparing(secondItem, startPaused = true) },
                        onOpenMediaOutputSwitcher = {},
                        onDismiss = {},
                    )
                }
            }
        }

        val artwork = composeTestRule.onNodeWithTag(FullScreenPlayerArtworkTestTag)

        fun artworkWidth() = artwork.fetchSemanticsNode().boundsInRoot.width
        val pausedWidth = artworkWidth()
        composeTestRule.mainClock.autoAdvance = false
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        composeTestRule.onNodeWithContentDescription(context.getString(R.string.player_next)).performClick()
        composeTestRule.mainClock.advanceTimeBy(160)
        assertEquals(pausedWidth, artworkWidth(), 1f)

        composeTestRule.runOnIdle { playbackState = PlaybackState.Paused(secondItem, 0L, 120_000L) }
        composeTestRule.mainClock.advanceTimeBy(600)
        assertEquals(pausedWidth, artworkWidth(), 1f)

        composeTestRule.runOnIdle { playbackState = PlaybackState.Playing(secondItem, 0L, 120_000L) }
        composeTestRule.mainClock.advanceTimeBy(600)
        assertEquals(pausedWidth, artworkWidth() * 0.75f, 1f)
    }

    @Test
    fun qualityBadgeShowsSupportedFormatsAndRespectsSetting() {
        var showQualityBadge by mutableStateOf(true)
        var track by mutableStateOf(
            LibraryTrack(
                id = item.trackId,
                title = item.title,
                artists = item.artist,
                metadataJson = "{\"format\":\"mp3\",\"bitrate\":320}",
            ),
        )
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayer(
                        modifier = Modifier.width(400.dp).height(900.dp),
                        visible = true,
                        dragProgress = 0f,
                        isDragging = false,
                        openingFromMiniPlayerSwipe = false,
                        playbackState = PlaybackState.Playing(item, 0L, 120_000L),
                        queueTracks = listOf(track),
                        showQualityBadge = showQualityBadge,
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

        composeTestRule.onNodeWithTag(FullScreenPlayerQualityBadgeTestTag).assertExists()
        composeTestRule.onNodeWithText("Lossy").assertExists()
        val elapsedTimeBounds =
            composeTestRule
                .onNodeWithTag(FullScreenPlayerElapsedTimeTestTag)
                .fetchSemanticsNode()
                .boundsInRoot
        val durationBounds =
            composeTestRule
                .onNodeWithTag(FullScreenPlayerDurationTestTag)
                .fetchSemanticsNode()
                .boundsInRoot

        composeTestRule.runOnIdle {
            track = track.copy(metadataJson = "{\"format\":\"flac\",\"bit_depth\":16,\"sample_rate\":44100}")
        }
        composeTestRule.onNodeWithText("Lossless").assertExists()

        composeTestRule.runOnIdle {
            track = track.copy(metadataJson = "{\"format\":\"flac\",\"bit_depth\":24,\"sample_rate\":96000}")
        }
        composeTestRule.onNodeWithText("Hi-Res").assertExists()

        composeTestRule.runOnIdle {
            track = track.copy(metadataJson = "{\"format\":\"dsf\",\"bit_depth\":1,\"sample_rate\":2822400}")
        }
        composeTestRule.onNodeWithText("DSD").assertExists()

        composeTestRule.runOnIdle {
            track = track.copy(metadataJson = "{\"format\":\"m4a\"}")
        }
        composeTestRule.onAllNodesWithTag(FullScreenPlayerQualityBadgeTestTag).assertCountEquals(0)
        assertEquals(
            elapsedTimeBounds.left,
            composeTestRule
                .onNodeWithTag(FullScreenPlayerElapsedTimeTestTag)
                .fetchSemanticsNode()
                .boundsInRoot.left,
            0.5f,
        )
        assertEquals(
            durationBounds.right,
            composeTestRule
                .onNodeWithTag(FullScreenPlayerDurationTestTag)
                .fetchSemanticsNode()
                .boundsInRoot.right,
            0.5f,
        )

        composeTestRule.runOnIdle {
            track = track.copy(metadataJson = "{\"format\":\"dsf\",\"bit_depth\":1,\"sample_rate\":2822400}")
            showQualityBadge = false
        }
        composeTestRule.onAllNodesWithTag(FullScreenPlayerQualityBadgeTestTag).assertCountEquals(0)
    }

    @Test
    fun qualityDialogKeepsPhoneWidthInBothThemes() {
        // The separate quality dialog is gone: the badge now opens Track info. What the dialog test
        // guarded still holds for the badge, so it stays inside the phone width in both themes.
        var theme by mutableStateOf(ThemeMode.Light)
        var density = 1f
        val track =
            LibraryTrack(
                id = item.trackId,
                title = item.title,
                artists = item.artist,
                metadataJson = "{\"format\":\"flac\",\"bit_depth\":24,\"sample_rate\":96000}",
            )
        composeTestRule.setContent {
            density = LocalDensity.current.density
            SistrumTheme(themeMode = theme) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayer(
                        modifier = Modifier.width(400.dp).height(900.dp),
                        visible = true,
                        dragProgress = 0f,
                        isDragging = false,
                        openingFromMiniPlayerSwipe = false,
                        playbackState = PlaybackState.Playing(item, 0L, 120_000L),
                        queueTracks = listOf(track),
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

        fun assertCompactBadge() {
            val bounds = composeTestRule.onNodeWithTag(FullScreenPlayerQualityBadgeTestTag).fetchSemanticsNode().boundsInRoot
            assertTrue("Quality badge must stay within phone width", bounds.left >= 0f && bounds.right <= 420f * density + 1f)
        }
        assertCompactBadge()
        composeTestRule.runOnIdle { theme = ThemeMode.Dark }
        assertCompactBadge()
    }

    @Test
    fun qualityBadgeOpensTrackInfoAndMetadataTapDoesNot() {
        var bottomSheetRequest: TrackContextBottomSheetRequest? = null
        var closeThenCalls = 0
        val track =
            LibraryTrack(
                id = item.trackId,
                title = item.title,
                artists = item.artist,
                metadataJson = "{\"format\":\"mp3\",\"bitrate\":320}",
            )
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayer(
                        modifier = Modifier.width(400.dp).height(900.dp),
                        visible = true,
                        dragProgress = 0f,
                        isDragging = false,
                        openingFromMiniPlayerSwipe = false,
                        playbackState = PlaybackState.Playing(item, 0L, 120_000L),
                        queueTracks = listOf(track),
                        volume = 0.5f,
                        onSeek = {},
                        onVolumeChange = {},
                        onPrevious = {},
                        onPlayPause = {},
                        onNext = {},
                        onTrackContextBottomSheet = { bottomSheetRequest = it },
                        onCloseFullscreenThen = { action ->
                            closeThenCalls += 1
                            action()
                        },
                        onOpenMediaOutputSwitcher = {},
                        onDismiss = {},
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag(FullScreenPlayerQualityBadgeTestTag).assertExists().performClick()
        composeTestRule.runOnIdle {
            assertEquals(TrackContextBottomSheetRequest.Info(track), bottomSheetRequest)
            assertEquals(1, closeThenCalls)
        }
        composeTestRule.onAllNodesWithText("Sample rate").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("Bit depth").assertCountEquals(0)

        composeTestRule.runOnIdle { bottomSheetRequest = null }
        composeTestRule.onNodeWithText(item.title).performClick()
        composeTestRule.onNodeWithText(item.artist).performClick()
        composeTestRule.runOnIdle {
            assertTrue(bottomSheetRequest == null)
            assertEquals(1, closeThenCalls)
        }
    }

    @Test
    fun favoriteStarConfirmsOnlyWhenAdding() {
        val haptics = mutableListOf<HapticFeedbackType>()
        var change: Boolean? = null
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    CompositionLocalProvider(
                        LocalHapticFeedback provides
                            object : HapticFeedback {
                                override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                                    haptics += hapticFeedbackType
                                }
                            },
                    ) {
                        FullScreenPlayer(
                            modifier = Modifier.width(400.dp).height(900.dp),
                            visible = true,
                            dragProgress = 0f,
                            isDragging = false,
                            openingFromMiniPlayerSwipe = false,
                            playbackState = PlaybackState.Playing(item, 0L, 120_000L),
                            volume = 0.5f,
                            onSeek = {},
                            onVolumeChange = {},
                            onPrevious = {},
                            onPlayPause = {},
                            onNext = {},
                            onFavoriteToggle = { _, favorite -> change = favorite },
                            onOpenMediaOutputSwitcher = {},
                            onDismiss = {},
                        )
                    }
                }
            }
        }

        composeTestRule.onNodeWithContentDescription("Favorite").assertTextEquals("star").performClick()
        composeTestRule.runOnIdle {
            assertEquals(true, change)
            assertEquals(listOf(HapticFeedbackType.Confirm), haptics)
        }
    }

    @Test
    fun favoriteStarDoesNotConfirmWhenRemoving() {
        val haptics = mutableListOf<HapticFeedbackType>()
        var change: Boolean? = null
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    CompositionLocalProvider(
                        LocalHapticFeedback provides
                            object : HapticFeedback {
                                override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                                    haptics += hapticFeedbackType
                                }
                            },
                    ) {
                        FullScreenPlayer(
                            modifier = Modifier.width(400.dp).height(900.dp),
                            visible = true,
                            dragProgress = 0f,
                            isDragging = false,
                            openingFromMiniPlayerSwipe = false,
                            playbackState = PlaybackState.Playing(item, 0L, 120_000L),
                            volume = 0.5f,
                            onSeek = {},
                            onVolumeChange = {},
                            onPrevious = {},
                            onPlayPause = {},
                            onNext = {},
                            isFavorite = true,
                            onFavoriteToggle = { _, favorite -> change = favorite },
                            onOpenMediaOutputSwitcher = {},
                            onDismiss = {},
                        )
                    }
                }
            }
        }

        composeTestRule.onNodeWithContentDescription("Favorite").assertTextEquals("star").performClick()
        composeTestRule.runOnIdle {
            assertEquals(false, change)
            assertEquals(emptyList<HapticFeedbackType>(), haptics)
        }
    }

    @Test
    fun shortScreenCentersAndCapsArtworkByAvailableHeight() {
        var size by mutableStateOf(360.dp to 568.dp)
        var currentItem by mutableStateOf(item)
        var density = 1f
        composeTestRule.setContent {
            density = LocalDensity.current.density
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayer(
                        visible = true,
                        dragProgress = 0f,
                        isDragging = false,
                        openingFromMiniPlayerSwipe = false,
                        playbackState = PlaybackState.Playing(currentItem, 0L, 120_000L),
                        volume = 0.5f,
                        onSeek = {},
                        onVolumeChange = {},
                        onPrevious = {},
                        onPlayPause = {},
                        onNext = {},
                        onOpenMediaOutputSwitcher = {},
                        onDismiss = {},
                        modifier = Modifier.width(size.first).height(size.second),
                    )
                }
            }
        }

        fun assertArtworkLeavesRoomForControls() {
            val layout = composeTestRule.onNodeWithTag("phone_player_layout").fetchSemanticsNode().boundsInRoot
            val artwork = composeTestRule.onNodeWithTag(FullScreenPlayerArtworkTestTag).fetchSemanticsNode().boundsInRoot
            val controls = composeTestRule.onNodeWithTag(FullScreenPlayerControlsTestTag).fetchSemanticsNode().boundsInRoot
            assertEquals(layout.center.x, artwork.center.x, 1f)
            assertTrue("Compact controls must retain their touch targets", controls.height >= 160f * density)
            assertTrue("Compact controls must release their old height reserve", controls.height < 300f * density)
            assertTrue(controls.bottom <= layout.bottom + 1f)
            assertTrue(artwork.bottom <= controls.top)
            val metadata = composeTestRule.onNodeWithTag("phone_player_expanded_metadata").fetchSemanticsNode().boundsInRoot
            val topBlock = composeTestRule.onNodeWithTag(FullScreenPlayerArtworkSwipeTestTag).fetchSemanticsNode().boundsInRoot
            assertEquals("Metadata must sit just above seek controls", controls.top, metadata.bottom, 1f)
            assertEquals(
                "Artwork must center in the space above metadata",
                (topBlock.top + metadata.top - 24f * density) / 2f,
                artwork.center.y,
                1f,
            )
            assertTrue("Artwork must leave at least 24dp above metadata", artwork.bottom <= metadata.top - 24f * density + 1f)
        }
        assertArtworkLeavesRoomForControls()
        val artworkNode = composeTestRule.onNodeWithTag(FullScreenPlayerArtworkTestTag)
        val latinArtworkBounds = artworkNode.fetchSemanticsNode().boundsInRoot
        for ((title, artist) in listOf("夜に駆ける" to "幾田りら", "晴天" to "周杰倫", "밤편지" to "아이유")) {
            composeTestRule.runOnIdle { currentItem = secondItem.copy(title = title, artist = artist) }
            composeTestRule.onNodeWithText(title).assertExists()
            composeTestRule.onNodeWithText(artist).assertExists()
            assertEquals("Artwork bounds for $title", latinArtworkBounds, artworkNode.fetchSemanticsNode().boundsInRoot)
        }
        composeTestRule.runOnIdle { currentItem = item }
        assertEquals(latinArtworkBounds, artworkNode.fetchSemanticsNode().boundsInRoot)
        composeTestRule.runOnIdle { size = 475.dp to 751.dp }
        assertArtworkLeavesRoomForControls()
        val artwork = composeTestRule.onNodeWithTag(FullScreenPlayerArtworkTestTag).fetchSemanticsNode().boundsInRoot
        assertTrue("Fold cover artwork must grow into the space released by compact controls", artwork.width >= 240f * density)
        composeTestRule.runOnIdle { size = 390.dp to 1000.dp }
        assertArtworkLeavesRoomForControls()
    }

    @Test
    fun queueStatusBadgeWaitsForQueueButtonBackgroundToFadeOut() {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayer(
                        modifier = Modifier.width(400.dp).height(900.dp),
                        visible = true,
                        dragProgress = 0f,
                        isDragging = false,
                        openingFromMiniPlayerSwipe = false,
                        playbackState = PlaybackState.Playing(item, 0L, 120_000L),
                        queue = PlaybackQueueSnapshot(shuffle = true),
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

        composeTestRule.mainClock.advanceTimeBy(1_000)
        composeTestRule.onNodeWithTag(FullScreenQueueStatusBadgeTestTag).assertExists()
        composeTestRule.onNodeWithContentDescription("Queue").performClick()
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.onAllNodesWithTag(FullScreenQueueStatusBadgeTestTag).assertCountEquals(0)

        composeTestRule.onNodeWithContentDescription("Queue").performClick()
        composeTestRule.mainClock.advanceTimeBy(QueueStatusBadgeRevealDelayMs.toLong() - 1L)
        composeTestRule.onAllNodesWithTag(FullScreenQueueStatusBadgeTestTag).assertCountEquals(0)

        composeTestRule.mainClock.advanceTimeBy(1L)
        composeTestRule.onNodeWithTag(FullScreenQueueStatusBadgeTestTag).assertExists()
    }

    @Test
    fun swipingDownFromArtworkDismissesFullscreenPlayer() {
        var dismissCount = 0
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayer(
                        modifier = Modifier.width(400.dp).height(900.dp),
                        visible = true,
                        dragProgress = 0f,
                        isDragging = false,
                        openingFromMiniPlayerSwipe = false,
                        playbackState = PlaybackState.Playing(item, 0L, 120_000L),
                        volume = 0.5f,
                        onSeek = {},
                        onVolumeChange = {},
                        onPrevious = {},
                        onPlayPause = {},
                        onNext = {},
                        onOpenMediaOutputSwitcher = {},
                        onDismiss = { dismissCount++ },
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("full_screen_player_artwork").performTouchInput {
            swipeDown()
        }
        composeTestRule.runOnIdle { assertEquals(1, dismissCount) }
    }

    @Test
    fun boundarySwipeUsesTheLatestQueueAndCallback() {
        var queue by mutableStateOf(PlaybackQueueSnapshot())
        var callbackGeneration by mutableStateOf(1)
        var invokedGeneration: Int? = null
        composeTestRule.setContent {
            val onNext =
                if (callbackGeneration == 1) {
                    { invokedGeneration = 1 }
                } else {
                    { invokedGeneration = 2 }
                }
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayer(
                        modifier = Modifier.width(400.dp).height(900.dp),
                        visible = true,
                        dragProgress = 0f,
                        isDragging = false,
                        openingFromMiniPlayerSwipe = false,
                        playbackState = PlaybackState.Playing(item, 0L, 120_000L),
                        queue = queue,
                        volume = 0.5f,
                        onSeek = {},
                        onVolumeChange = {},
                        onPrevious = {},
                        onPlayPause = {},
                        onNext = onNext,
                        onOpenMediaOutputSwitcher = {},
                        onDismiss = {},
                    )
                }
            }
        }

        composeTestRule.runOnIdle {
            queue =
                PlaybackQueueSnapshot(
                    originalTrackIds = listOf(item.trackId),
                    activeTrackIds = listOf(item.trackId),
                    currentIndex = 0,
                )
            callbackGeneration = 2
        }
        composeTestRule
            .onNodeWithTag("full_screen_player_artwork_swipe_target")
            .performTouchInput { swipeLeft() }

        composeTestRule.runOnIdle { assertEquals(2, invokedGeneration) }
    }

    @Test
    fun moreOptionsUsesTheTrackContextMenuForTheCurrentTrack() {
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayer(
                        modifier = Modifier.width(400.dp).height(900.dp),
                        visible = true,
                        dragProgress = 0f,
                        isDragging = false,
                        openingFromMiniPlayerSwipe = false,
                        playbackState = PlaybackState.Playing(item, 0L, 120_000L),
                        queue = PlaybackQueueSnapshot(activeTrackIds = listOf(item.trackId), currentIndex = 0),
                        queueTracks = listOf(LibraryTrack(id = item.trackId, title = item.title, artists = item.artist)),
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

        composeTestRule.onNodeWithContentDescription("More options").performClick()
        composeTestRule.onNodeWithText("Track info").assertExists()
        composeTestRule.onNodeWithText("Add to playlist").assertExists()
    }

    @Test
    fun queueRowLongPressOpensQueueMenuWithoutAddToQueueOrCurrentTrackPlayNext() {
        var removedTrackId: String? = null
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenQueuePanel(
                        queue = PlaybackQueueSnapshot(activeTrackIds = listOf("track-1", "track-2"), currentIndex = 1),
                        tracks =
                            listOf(
                                LibraryTrack(id = "track-1", title = "Track 1", artists = "Artist"),
                                LibraryTrack(id = "track-2", title = "Track 2", artists = "Artist"),
                            ),
                        currentTrackId = "track-2",
                        isPlaying = true,
                        onTrackSelected = {},
                        onTrackRemoved = { removedTrackId = it },
                        onReorder = {},
                        onShuffleChange = {},
                        onRepeatModeChange = {},
                        modifier = Modifier.height(400.dp),
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Track 1").performTouchInput { longClick() }

        composeTestRule.onNodeWithText("Remove from queue").assertExists()
        composeTestRule.onAllNodesWithText("Add to queue").assertCountEquals(0)
        composeTestRule.onNodeWithText("Remove from queue").performClick()
        composeTestRule.runOnIdle { assertEquals("track-1", removedTrackId) }

        // The playing track cannot be removed or queued again.
        composeTestRule.onNodeWithText("Track 2").performTouchInput { longClick() }
        composeTestRule.onNodeWithText("Track info").assertExists()
        composeTestRule.onAllNodesWithText("Remove from queue").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("Add to queue").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("Play next").assertCountEquals(0)
    }

    @Test
    fun moreOptionsRequestsAnArtistPickerForCollaborations() {
        var bottomSheetRequest: TrackContextBottomSheetRequest? = null
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayer(
                        modifier = Modifier.width(400.dp).height(900.dp),
                        visible = true,
                        dragProgress = 0f,
                        isDragging = false,
                        openingFromMiniPlayerSwipe = false,
                        playbackState = PlaybackState.Playing(item, 0L, 120_000L),
                        queueTracks =
                            listOf(
                                LibraryTrack(
                                    id = item.trackId,
                                    title = item.title,
                                    artists = "Artist A, Artist B",
                                    metadataJson = """{"artists":[{"id":"artist-a","name":"Artist A"},{"id":"artist-b","name":"Artist B"}]}""",
                                ),
                            ),
                        volume = 0.5f,
                        onSeek = {},
                        onVolumeChange = {},
                        onPrevious = {},
                        onPlayPause = {},
                        onNext = {},
                        onTrackContextBottomSheet = { bottomSheetRequest = it },
                        onOpenMediaOutputSwitcher = {},
                        onDismiss = {},
                    )
                }
            }
        }

        composeTestRule.onNodeWithContentDescription("More options").performClick()
        composeTestRule.onNodeWithText("Go to artists").performClick()

        composeTestRule.runOnIdle {
            assertEquals(
                TrackContextBottomSheetRequest.Artists(
                    listOf(TrackContextArtist("artist-a", "Artist A"), TrackContextArtist("artist-b", "Artist B")),
                ),
                bottomSheetRequest,
            )
        }
    }

    @Test
    fun lyricsAndQueuePanelsToggleAndPersistAcrossTrackChanges() {
        val playbackState = mutableStateOf<PlaybackState>(PlaybackState.Playing(item, 0L, 120_000L))
        val emptyLyrics = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.player_lyrics_not_available)
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayer(
                        modifier = Modifier.width(400.dp).height(900.dp),
                        visible = true,
                        dragProgress = 0f,
                        isDragging = false,
                        openingFromMiniPlayerSwipe = false,
                        playbackState = playbackState.value,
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

        composeTestRule.onNodeWithContentDescription("Lyrics").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(emptyLyrics).assertExists()

        composeTestRule.runOnIdle {
            playbackState.value = PlaybackState.Playing(secondItem, 0L, 120_000L)
        }
        composeTestRule.onNodeWithText(emptyLyrics).assertExists()

        composeTestRule.onNodeWithContentDescription("Queue").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Queue").assertExists()

        composeTestRule.onNodeWithTag("full_screen_player_artwork").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithText("Queue").assertCountEquals(0)

        composeTestRule.onNodeWithContentDescription("Lyrics").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(emptyLyrics).assertExists()

        composeTestRule.onNodeWithTag("full_screen_player_artwork").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithText(emptyLyrics).assertCountEquals(0)
    }

    @Test
    fun lrcTranslationAppearsOnlyWhenSelectedAndLinesSeek() {
        var seekPositionMs: Long? = null
        var choices by mutableStateOf(LyricsAuxiliaryChoices())
        // The lyrics frame loop never goes idle, so the test drives the clock.
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayerLyricsPanel(
                        trackId = "track-1",
                        lyric = Lyric("[00:01.00]Primary\n[00:01.00]Translation\n[00:03.00]Next line", "test", LyricsFormat.LRC),
                        auxiliaryChoices = choices,
                        currentPositionMs = 1_000L,
                        onSeek = { seekPositionMs = it },
                        modifier = Modifier.height(240.dp),
                    )
                }
            }
        }
        composeTestRule.mainClock.advanceTimeBy(1_000)

        composeTestRule.onNodeWithTag("synced_lyrics_list").assertExists()
        composeTestRule.onNodeWithTag("lyrics_auxiliary_menu").assertExists()
        composeTestRule.onNodeWithText("Translation").assertDoesNotExist()
        composeTestRule.runOnIdle { choices = LyricsAuxiliaryChoices(translation = LyricsAuxiliaryTrackId.Untagged(1)) }
        composeTestRule.mainClock.advanceTimeBy(1_000)
        composeTestRule.onNodeWithText("Translation").assertExists()
        composeTestRule.onNodeWithTag("lyrics_line_1").performClick()
        composeTestRule.mainClock.advanceTimeBy(1_000)
        composeTestRule.runOnIdle { assertEquals(3_000L, seekPositionMs) }
    }

    @Test
    fun wordSyncedLrcStaysLineTimedLikeTheMacApp() {
        // The lyrics frame loop never goes idle, so the test drives the clock.
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayerLyricsPanel(
                        trackId = "track-1",
                        // A declared LRC stays line timed; only untagged (embedded) LRC sweeps words, as on macOS.
                        lyric = Lyric("[00:01]Hello <00:02>world<00:03>", "test", LyricsFormat.LRC),
                        currentPositionMs = 1_500L,
                        onSeek = {},
                        modifier = Modifier.height(240.dp),
                    )
                }
            }
        }
        composeTestRule.mainClock.advanceTimeBy(1_000)

        composeTestRule.onNodeWithText("Hello world").assertExists()
        composeTestRule.onAllNodesWithTag("lyrics_karaoke", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun wordTimedTtmlRendersKaraokeAndSeeks() {
        var seekPositionMs: Long? = null
        // The lyrics frame loop never goes idle, so the test drives the clock.
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayerLyricsPanel(
                        trackId = "track-1",
                        lyric = Lyric(WordTimedTtml, "local-ttml", LyricsFormat.TTML),
                        currentPositionMs = 1_500L,
                        onSeek = { seekPositionMs = it },
                        modifier = Modifier.width(180.dp).height(300.dp),
                    )
                }
            }
        }
        composeTestRule.mainClock.advanceTimeBy(1_000)

        waitForParsedLyrics("lyrics_karaoke")
        assertTrue(composeTestRule.onAllNodesWithTag("lyrics_karaoke", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        composeTestRule.onAllNodesWithTag("lyrics_karaoke_glow", useUnmergedTree = true).assertCountEquals(0)
        composeTestRule.onNodeWithTag("lyrics_line_0").performClick()
        composeTestRule.mainClock.advanceTimeBy(1_000)
        composeTestRule.runOnIdle { assertEquals(1_000L, seekPositionMs) }
    }

    @Test
    fun fullScreenPlayerShowsTtmlLyricsWithGlowAndSeeks() {
        var seekPositionMs: Long? = null
        // The lyrics frame loop never goes idle, so the test drives the clock.
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayer(
                        modifier = Modifier.width(400.dp).height(900.dp),
                        visible = true,
                        dragProgress = 0f,
                        isDragging = false,
                        openingFromMiniPlayerSwipe = false,
                        playbackState = PlaybackState.Playing(item, 1_500L, 120_000L),
                        lyrics = Lyric(WordTimedTtml, "local-ttml", LyricsFormat.TTML),
                        lyricsGlowEnabled = true,
                        volume = 0.5f,
                        onSeek = { seekPositionMs = it },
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
        composeTestRule.mainClock.advanceTimeBy(1_000)

        composeTestRule.onNodeWithContentDescription("Lyrics").performClick()
        composeTestRule.mainClock.advanceTimeBy(1_000)
        composeTestRule.mainClock.advanceTimeBy(1_000)
        waitForParsedLyrics("lyrics_karaoke_glow")
        assertTrue(composeTestRule.onAllNodesWithTag("lyrics_karaoke_glow", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        composeTestRule.onNodeWithTag("lyrics_line_0").performClick()
        composeTestRule.mainClock.advanceTimeBy(1_000)
        composeTestRule.runOnIdle { assertEquals(1_000L, seekPositionMs) }
    }

    @Test
    fun longGapShowsInterludeAndCreditFollowsTheLyrics() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // The lyrics frame loop never goes idle, so the test drives the clock.
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayerLyricsPanel(
                        trackId = "track-1",
                        lyric =
                            Lyric(
                                """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="9s" end="10s">Late start</p></div></body></tt>""",
                                "lrc-red-ttml",
                                LyricsFormat.TTML,
                                credit = "[lrc.red](https://lrc.red)",
                            ),
                        currentPositionMs = 0L,
                        onSeek = {},
                        modifier = Modifier.height(400.dp),
                    )
                }
            }
        }
        composeTestRule.mainClock.advanceTimeBy(1_000)

        composeTestRule.onNodeWithContentDescription(context.getString(R.string.player_lyrics_interlude)).assertExists()
        composeTestRule.onNodeWithTag("lyrics_credit").assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.player_lyrics_credit_prefix) + "lrc.red").assertExists()
    }

    @Test
    fun malformedTaggedLyricsShowTheInvalidState() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayerLyricsPanel(
                        trackId = "track-1",
                        lyric = Lyric("<tt><body></tt>", "test", LyricsFormat.TTML),
                        currentPositionMs = 0L,
                        onSeek = {},
                        modifier = Modifier.height(180.dp),
                    )
                }
            }
        }

        composeTestRule.onNodeWithText(context.getString(R.string.player_lyrics_invalid)).assertExists()
    }

    @Test
    fun loadingLyricsShowsAnimatedSkeleton() {
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayerLyricsPanel(
                        trackId = "track-1",
                        lyric = null,
                        loading = true,
                        currentPositionMs = 0L,
                        onSeek = {},
                        modifier = Modifier.height(180.dp),
                    )
                }
            }
        }

        composeTestRule.onAllNodesWithTag("lyrics_loading_skeleton").assertCountEquals(5)
    }

    @Test
    fun syncedLyricsTouchUsesTheLatestSeekCallbackAfterRecomposition() {
        var callbackGeneration by mutableStateOf(1)
        var invokedGeneration: Int? = null
        // The lyrics frame loop never goes idle, so the test drives the clock.
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            val onSeek: (Long) -> Unit =
                if (callbackGeneration == 1) {
                    { invokedGeneration = 1 }
                } else {
                    { invokedGeneration = 2 }
                }
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayerLyricsPanel(
                        trackId = "track-1",
                        lyric = Lyric("[00:03.00]Seekable line", "test"),
                        currentPositionMs = 1_000L,
                        onSeek = onSeek,
                        modifier = Modifier.height(180.dp),
                    )
                }
            }
        }
        composeTestRule.mainClock.advanceTimeBy(1_000)

        composeTestRule.runOnIdle { callbackGeneration = 2 }
        composeTestRule.mainClock.advanceTimeBy(1_000)
        composeTestRule.onNodeWithTag("lyrics_line_0").performTouchInput { click() }
        composeTestRule.mainClock.advanceTimeBy(1_000)

        composeTestRule.runOnIdle { assertEquals(2, invokedGeneration) }
    }

    @Test
    fun queueShowsTracksAndDispatchesPlaybackControls() {
        var selectedTrack: String? = null
        var shuffle: Boolean? = null
        var repeat: RepeatMode? = null
        var queue by mutableStateOf(
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("track-1", "track-2"),
                activeTrackIds = listOf("track-1", "track-2"),
                currentIndex = 0,
            ),
        )
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenPlayer(
                        modifier = Modifier.width(400.dp).height(900.dp),
                        visible = true,
                        dragProgress = 0f,
                        isDragging = false,
                        openingFromMiniPlayerSwipe = false,
                        playbackState = PlaybackState.Playing(item, 0L, 120_000L),
                        queue = queue,
                        queueTracks =
                            listOf(
                                LibraryTrack(id = "track-1", title = "Test title", artists = "Test artist"),
                                LibraryTrack(id = "track-2", title = "Next track", artists = "Next artist"),
                            ),
                        volume = 0.5f,
                        onSeek = {},
                        onVolumeChange = {},
                        onPrevious = {},
                        onPlayPause = {},
                        onNext = {},
                        onQueueTrackSelected = { selectedTrack = it },
                        onShuffleChange = {
                            shuffle = it
                            queue = queue.copy(shuffle = it)
                        },
                        onRepeatModeChange = {
                            repeat = it
                            queue = queue.copy(repeatMode = it)
                        },
                        onOpenMediaOutputSwitcher = {},
                        onDismiss = {},
                    )
                }
            }
        }

        composeTestRule.onNodeWithContentDescription("Queue").performClick()
        composeTestRule
            .onNodeWithTag("full_screen_queue_panel_header")
            .assertLeftPositionInRootIsEqualTo(20.dp)
        composeTestRule
            .onNodeWithTag("full_screen_queue_row-track-1")
            .assertLeftPositionInRootIsEqualTo(0.dp)
        composeTestRule
            .onNodeWithTag("full_screen_queue_row_content-track-1")
            .assertLeftPositionInRootIsEqualTo(20.dp)
        composeTestRule.onNodeWithContentDescription("More options").assertExists()
        composeTestRule.onNodeWithTag("playing_indicator").assertExists()
        composeTestRule.onNodeWithText("Next track").performClick()
        composeTestRule.onNodeWithContentDescription("Shuffle").performClick()
        composeTestRule.onNodeWithContentDescription("Repeat off").performClick()
        composeTestRule.onNodeWithContentDescription("Shuffle on").assertIsSelected()
        composeTestRule.onNodeWithContentDescription("Repeat all").assertIsSelected()

        composeTestRule.runOnIdle {
            assertEquals("track-2", selectedTrack)
            assertEquals(true, shuffle)
            assertEquals(RepeatMode.All, repeat)
        }
    }

    @Test
    fun queueDoesNotScrollWhenPlaybackAdvances() {
        val trackIds = List(12) { "queue-$it" }
        var queue by mutableStateOf(
            PlaybackQueueSnapshot(
                originalTrackIds = trackIds,
                activeTrackIds = trackIds,
                currentIndex = 0,
            ),
        )
        var currentTrackId by mutableStateOf(trackIds.first())
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenQueuePanel(
                        queue = queue,
                        tracks =
                            trackIds.mapIndexed { index, trackId ->
                                LibraryTrack(id = trackId, title = "Track $index", artists = "Artist")
                            },
                        currentTrackId = currentTrackId,
                        isPlaying = true,
                        onTrackSelected = {},
                        onReorder = {},
                        onShuffleChange = {},
                        onRepeatModeChange = {},
                        modifier = Modifier.height(112.dp),
                    )
                }
            }
        }

        composeTestRule.runOnIdle {
            queue = queue.copy(currentIndex = trackIds.lastIndex)
            currentTrackId = trackIds.last()
        }
        composeTestRule.onNodeWithText("Track 11").assertDoesNotExist()
    }

    @Test
    fun queueScrollsCurrentTrackIntoViewWhenPanelFirstOpens() {
        val trackIds = List(12) { "queue-$it" }
        val currentTrackId = trackIds.last()
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenQueuePanel(
                        queue =
                            PlaybackQueueSnapshot(
                                originalTrackIds = trackIds,
                                activeTrackIds = trackIds,
                                currentIndex = trackIds.lastIndex,
                            ),
                        tracks =
                            trackIds.mapIndexed { index, trackId ->
                                LibraryTrack(id = trackId, title = "Track $index", artists = "Artist")
                            },
                        currentTrackId = currentTrackId,
                        isPlaying = true,
                        onTrackSelected = {},
                        onReorder = {},
                        onShuffleChange = {},
                        onRepeatModeChange = {},
                        modifier = Modifier.height(112.dp),
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Track 11").assertExists()
    }

    @Test
    fun queueExposesASeparateReorderHandle() {
        var selectedTrack: String? = null
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    FullScreenQueuePanel(
                        queue = PlaybackQueueSnapshot(activeTrackIds = listOf("track-1"), currentIndex = 0),
                        tracks = listOf(LibraryTrack(id = "track-1", title = "Track 1", artists = "Artist")),
                        currentTrackId = "track-1",
                        isPlaying = false,
                        onTrackSelected = { selectedTrack = it },
                        onReorder = {},
                        onShuffleChange = {},
                        onRepeatModeChange = {},
                        modifier = Modifier.height(160.dp),
                    )
                }
            }
        }

        composeTestRule.onNodeWithContentDescription("Reorder track").assertExists()
        composeTestRule.onNodeWithText("Track 1").performClick()
        composeTestRule.runOnIdle { assertEquals("track-1", selectedTrack) }
    }

    private companion object {
        val item =
            PlaybackItem(
                trackId = "track-1",
                title = "Test title",
                artist = "Test artist",
                audioPath = "/audio/track-1.flac",
            )
        val secondItem =
            PlaybackItem(
                trackId = "track-2",
                title = "Next track",
                artist = "Next artist",
                audioPath = "/audio/track-2.flac",
            )
    }
}
