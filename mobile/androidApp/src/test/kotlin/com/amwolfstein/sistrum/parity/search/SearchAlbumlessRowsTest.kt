package com.amwolfstein.sistrum.parity.search

import android.app.Application
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.library.model.LibraryArtist
import com.amwolfstein.sistrum.library.model.LibraryComposer
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.screens.ArtistDetailsContent
import com.amwolfstein.sistrum.ui.screens.ArtistDetailsUiState
import com.amwolfstein.sistrum.ui.screens.ComposerDetailsContent
import com.amwolfstein.sistrum.ui.screens.ComposerDetailsUiState
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE, qualifiers = "w400dp-h1600dp")
class SearchAlbumlessRowsTest {
    @get:Rule val compose = createComposeRule()

    private val loose = LibraryTrack("loose", "Loose Song", "Solo Singer")

    @Test
    fun G_09_D_SRC_09_artist_page_shows_and_plays_tracks_without_an_album() {
        var clicked: String? = null
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                ArtistDetailsContent(
                    uiState =
                        ArtistDetailsUiState(
                            artist = LibraryArtist("artist", "Solo Singer"),
                            tracks = listOf(loose),
                            albumlessTracks = listOf(loose),
                        ),
                    listState = rememberLazyListState(),
                    onTrackClick = { clicked = it },
                )
            }
        }
        compose.onNodeWithText("Loose Song").performClick()
        compose.runOnIdle { assertEquals("loose", clicked) }
    }

    @Test
    fun G_09_D_SRC_09_composer_page_shows_and_plays_tracks_without_an_album() {
        var clicked: String? = null
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Dark) {
                ComposerDetailsContent(
                    uiState =
                        ComposerDetailsUiState(
                            composer = LibraryComposer("composer", "Writer"),
                            tracks = listOf(loose),
                            albumlessTracks = listOf(loose),
                        ),
                    listState = rememberLazyListState(),
                    // The app always pads this hero below the top bar.
                    contentPadding = PaddingValues(top = 80.dp),
                    onTrackClick = { clicked = it },
                )
            }
        }
        compose.onNodeWithText("Loose Song").performClick()
        compose.runOnIdle { assertEquals("loose", clicked) }
    }
}
