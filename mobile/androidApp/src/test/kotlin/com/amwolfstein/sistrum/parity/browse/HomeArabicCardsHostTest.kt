package com.amwolfstein.sistrum.parity.browse

import android.app.Application
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.components.HomeContent
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE, qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeArabicCardsHostTest {
    @get:Rule val compose = createComposeRule()

    private fun track(
        id: String,
        title: String,
        artist: String,
    ) = LibraryTrack(id = id, title = title, artists = artist, sortTitle = title)

    private fun showHome(
        title: String,
        artist: String,
        fontScale: Float = 1f,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                SistrumTheme(themeMode = ThemeMode.Light) {
                    HomeContent(
                        isLoaded = true,
                        keepListeningTracks = listOf(track("1", title, artist)),
                        mostPlayedTracks = emptyList(),
                        forgottenTracks = emptyList(),
                        onTrackClick = { _, _ -> },
                        playbackQueue = PlaybackQueueSnapshot(),
                        onTrackPlayNext = {},
                        onTrackAddToQueue = {},
                        onTrackFavoriteToggle = { _, _ -> },
                        onTrackAlbumClick = {},
                        onTrackArtistClick = {},
                        onTrackContextBottomSheet = {},
                        listState = rememberLazyListState(),
                        contentPadding = PaddingValues(),
                        modifier = Modifier.width(411.dp),
                    )
                }
            }
        }
    }

    private fun lineHeight(text: String): Int {
        val results = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single().size.height
    }

    @Test
    fun U_HOME_arabic_title_uses_the_same_line_metrics_as_the_english_artist() {
        val title = "بحبكك عن الأيام"
        val artist = "Ramy Sabry"
        showHome(title, artist)
        assertEquals(
            "Arabic title and Latin artist must reserve the same line height",
            lineHeight(title),
            lineHeight(artist),
        )
        val titleBounds = compose.onNodeWithText(title, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val artistBounds = compose.onNodeWithText(artist, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(titleBounds.bottom <= artistBounds.top)
    }

    @Test
    fun U_HOME_arabic_title_and_artist_are_not_clipped_with_larger_text() {
        val title = "بحبكك عن الأيام"
        val artist = "عمرو دياب"
        showHome(title, artist, fontScale = 1.2f)
        val titleBounds = compose.onNodeWithText(title, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val artistBounds = compose.onNodeWithText(artist, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(
            "The Arabic title and artist must reserve the same line height",
            lineHeight(title),
            lineHeight(artist),
        )
        val density =
            compose
                .onRoot()
                .fetchSemanticsNode()
                .layoutInfo.density.density
        assertTrue(
            "The Arabic artist line must keep its full measured height inside the section height",
            (artistBounds.bottom - artistBounds.top).value >= lineHeight(artist) / density,
        )
        assertTrue(artistBounds.bottom > titleBounds.bottom)
        assertTrue(
            "The artist text stays inside the card bounds",
            artistBounds.bottom <= compose.onNodeWithText(title).getUnclippedBoundsInRoot().bottom,
        )
    }
}
