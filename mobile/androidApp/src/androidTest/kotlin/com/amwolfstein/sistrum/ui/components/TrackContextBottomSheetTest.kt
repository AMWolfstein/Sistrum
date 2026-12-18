package com.amwolfstein.sistrum.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.library.model.LibraryPlaylist
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.lyrics.LyricsFormat
import com.amwolfstein.sistrum.lyrics.LyricsSearchResult
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.components.AnchoredPopupMenuHost
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TrackContextBottomSheetTest {
    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun findLyricsPreviewPopRestoresResultScrollPosition() {
        val results =
            (0..30).map { index ->
                LyricsSearchResult("provider", "Result $index", "Artist", 245, Lyric("Lyrics", "provider", LyricsFormat.PLAIN_TEXT, ""))
            }
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    TrackContextBottomSheet(
                        request =
                            TrackContextBottomSheetRequest
                                .FindLyrics(LibraryTrack(id = "track-1", title = "Track", artists = "Artist")),
                        onDismiss = {},
                        onArtistSelected = {},
                        onSearchLyrics = { _, _, _ -> results },
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Search").performClick()
        composeTestRule.onNodeWithTag("find_lyrics_results").performScrollToIndex(25)
        composeTestRule.onNodeWithText("Result 25").performClick()
        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.onNodeWithText("Result 25").assertIsDisplayed()
    }

    @Test
    fun playlistRowAddsSingleTrackWhenItIsNotAMember() {
        var change: Triple<String, List<String>, Boolean>? = null
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    TrackContextBottomSheet(
                        request = TrackContextBottomSheetRequest.Playlist(listOf("track-1")),
                        onDismiss = {},
                        onArtistSelected = {},
                        playlists = listOf(LibraryPlaylist("playlist-1", "Road trip", emptyList(), "{}")),
                        onPlaylistMembershipChange = { id, ids, add -> change = Triple(id, ids, add) },
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Road trip").performClick()

        assertEquals(Triple("playlist-1", listOf("track-1"), true), change)
    }

    @Test
    fun playlistRowAddsEveryMissingTrackForAnAlbumSelection() {
        var change: Triple<String, List<String>, Boolean>? = null
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    TrackContextBottomSheet(
                        request = TrackContextBottomSheetRequest.Playlist(listOf("track-1", "track-2")),
                        onDismiss = {},
                        onArtistSelected = {},
                        playlists = listOf(LibraryPlaylist("playlist-1", "Road trip", listOf("track-1"), "{}")),
                        onPlaylistMembershipChange = { id, ids, add -> change = Triple(id, ids, add) },
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Road trip").performClick()

        assertEquals(Triple("playlist-1", listOf("track-2"), true), change)
    }

    @Test
    fun trackInfoRendersSelectedTrackMetadata() {
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    TrackContextBottomSheet(
                        request =
                            TrackContextBottomSheetRequest.Info(
                                LibraryTrack(
                                    id = "track-1",
                                    title = "Track",
                                    artists = "Artist",
                                    metadataJson = """{"format":"flac","duration":245,"sample_rate":96000,"bit_depth":24}""",
                                ),
                            ),
                        onDismiss = {},
                        onArtistSelected = {},
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Track").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Artist").onFirst().assertIsDisplayed()
        composeTestRule.onNodeWithText("4:05").assertIsDisplayed()
        composeTestRule.onNodeWithText("Hi-Res").assertIsDisplayed()
    }

    @Test
    fun findLyricsPreviewPopRestoresSearchThenSavesTheSelectedResult() {
        var selected: LyricsSearchResult? = null
        val result =
            LyricsSearchResult(
                "lrc.red",
                "Found track",
                "Found artist",
                245,
                Lyric(
                    """<tt xmlns:ttm="http://www.w3.org/ns/ttml#metadata"><body><div><p begin="1s" end="2s">Preview lyrics<span ttm:role="x-roman">Romanized lyrics</span><span ttm:role="x-translation">Translated lyrics</span></p></div></body></tt>""",
                    "lrc-red-ttml",
                    LyricsFormat.TTML,
                    "[lrc.red](https://lrc.red)",
                ),
            )
        composeTestRule.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                AnchoredPopupMenuHost(hazeState = null) {
                    TrackContextBottomSheet(
                        request =
                            TrackContextBottomSheetRequest.FindLyrics(
                                LibraryTrack(id = "track-1", title = "Track", artists = "Artist", metadataJson = "{\"duration\":245}"),
                            ),
                        onDismiss = {},
                        onArtistSelected = {},
                        onSearchLyrics = { _, _, _ -> listOf(result) },
                        onLyricsSelected = { _, lyric, _ ->
                            selected = lyric
                            false
                        },
                    )
                }
            }
        }

        composeTestRule.onAllNodesWithText("Track title").assertCountEquals(0)
        composeTestRule.onNodeWithContentDescription("Track title").apply {
            performTextClearance()
            performTextInput("Retained title")
        }
        composeTestRule.onNodeWithText("Search").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Found track").performClick()
        composeTestRule.waitUntil(3_000) {
            composeTestRule.onAllNodesWithText("  <body>").fetchSemanticsNodes().isNotEmpty()
        }
        val header = composeTestRule.onNodeWithTag("bottom-sheet-header").fetchSemanticsNode().boundsInRoot
        val pill = composeTestRule.onNodeWithTag("lyrics_preview_mode").fetchSemanticsNode().boundsInRoot
        val editor = composeTestRule.onNodeWithTag("lyrics_source_editor")
        assertTrue(pill.top >= header.bottom)
        assertEquals(editor.fetchSemanticsNode().boundsInRoot.right, pill.right, 1f)
        composeTestRule.onNodeWithText("Raw").assertIsSelected()
        val lineNumber = composeTestRule.onNodeWithText("2").assertIsDisplayed()
        val bodyTag = composeTestRule.onNodeWithText("  <body>").assertIsDisplayed()
        val paragraph = composeTestRule.onNodeWithText("<p begin=", substring = true)
        assertEquals(bodyTag.fetchSemanticsNode().size.height, paragraph.fetchSemanticsNode().size.height)
        val numberStart = lineNumber.fetchSemanticsNode().positionInRoot.x
        val paragraphStart = paragraph.fetchSemanticsNode().positionInRoot.x
        // The editor box is taller than its three source lines, so swipe on the lines.
        composeTestRule.onNodeWithTag("lyrics_source_editor").performTouchInput {
            swipe(Offset(width * 0.9f, 40.dp.toPx()), Offset(width * 0.1f, 40.dp.toPx()), durationMillis = 200)
        }
        assertEquals(numberStart, lineNumber.fetchSemanticsNode().positionInRoot.x, 1f)
        assertTrue(paragraph.fetchSemanticsNode().positionInRoot.x < paragraphStart)
        composeTestRule.onNodeWithText("Credit: lrc.red").assertIsDisplayed()

        composeTestRule.onNodeWithText("Preview").performClick().assertIsSelected()
        composeTestRule.onNodeWithText("Preview lyrics").assertIsDisplayed()
        composeTestRule.onNodeWithText("Romanized lyrics").assertIsDisplayed()
        composeTestRule.onNodeWithText("Translated lyrics").assertIsDisplayed()
        composeTestRule.onNodeWithText("Credit: lrc.red").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("  <body>").assertCountEquals(0)

        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.waitUntil(1_000) {
            composeTestRule.onAllNodesWithContentDescription("Track title").fetchSemanticsNodes().isNotEmpty()
        }
        // The leading icon is a font glyph that also counts as text.
        composeTestRule
            .onNodeWithContentDescription("Track title")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("Retained title")))
        composeTestRule.onNodeWithText("Found track").performClick()
        composeTestRule.waitUntil(3_000) {
            composeTestRule.onAllNodesWithText("  <body>").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Select").performClick()

        assertEquals(result, selected)
    }
}
