package com.amwolfstein.sistrum.parity.shell

import android.app.Application
import com.amwolfstein.sistrum.AppDestination
import com.amwolfstein.sistrum.AppIntent
import com.amwolfstein.sistrum.AppStackPage
import com.amwolfstein.sistrum.MainViewModel
import com.amwolfstein.sistrum.destination
import com.amwolfstein.sistrum.player.PlaybackPreferences
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.settings.AppLanguage
import com.amwolfstein.sistrum.settings.SettingsDefaults
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.settings.ThemeModeStore
import com.amwolfstein.sistrum.ui.navigation.VinylRotation
import com.amwolfstein.sistrum.ui.navigation.canNavigateNext
import com.amwolfstein.sistrum.ui.navigation.canNavigatePrevious
import com.amwolfstein.sistrum.ui.navigation.vinylArmDegrees
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Navigation that replaces the desktop sidebar, and the fullscreen appearance state. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class ShellLayoutParityTest {
    private fun navigation(block: suspend kotlinx.coroutines.test.TestScope.(MainViewModel) -> Unit) {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            runTest(dispatcher) {
                val viewModel = MainViewModel(Themes)
                backgroundScope.launch { viewModel.uiState.collect() }
                advanceUntilIdle()
                block(viewModel)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun D_APP_15_album_details_open_under_the_library_albums_section() =
        navigation { viewModel ->
            viewModel.dispatch(AppIntent.OpenAlbumDetails("album"))
            advanceUntilIdle()
            assertEquals(AppDestination.Library, viewModel.uiState.value.selectedDestination)
            assertEquals("album", viewModel.uiState.value.selectedAlbumId)
            assertEquals(
                AppStackPage.AlbumDetails,
                viewModel.uiState.value
                    .stackFor(AppDestination.Library)
                    .last(),
            )
        }

    @Test
    fun D_APP_13_D_TST_15_phone_navigation_replaces_the_resizable_sidebar() =
        navigation { viewModel ->
            // Every desktop sidebar entry is a page of one of the phone's destinations; there is no width to keep.
            listOf(
                AppStackPage.LibraryArtists,
                AppStackPage.LibraryAlbums,
                AppStackPage.LibraryTracks,
                AppStackPage.LibraryGenres,
                AppStackPage.LibraryComposers,
                AppStackPage.LibraryPlaylists,
                AppStackPage.LibrarySearch,
            ).forEach { page ->
                viewModel.dispatch(AppIntent.ShowPageFromRoot(page))
                advanceUntilIdle()
                assertEquals(
                    page,
                    viewModel.uiState.value
                        .stackFor(page.destination)
                        .last(),
                )
            }
            listOf(AppDestination.Home, AppDestination.Insight, AppDestination.Settings).forEach { destination ->
                viewModel.dispatch(AppIntent.SelectDestination(destination))
                advanceUntilIdle()
                assertEquals(destination, viewModel.uiState.value.selectedDestination)
            }
        }

    @Test
    fun D_TST_08_transport_availability_follows_the_queue() {
        val queued = PlaybackQueueSnapshot(activeTrackIds = listOf("a", "b"), currentIndex = 1)
        assertTrue(queued.canNavigateNext())
        assertTrue(queued.canNavigatePrevious())
        val nothingCurrent = queued.copy(currentIndex = -1)
        assertFalse(nothingCurrent.canNavigateNext())
        assertFalse(nothingCurrent.canNavigatePrevious())
    }

    @Test
    fun G_27_vinyl_and_lyrics_background_choices_survive_a_restart() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            assertFalse(PlaybackPreferences(app).vinylArtwork.first())
            assertTrue(PlaybackPreferences(app).livingLyricsBackground.first())
            assertTrue(PlaybackPreferences(app).setVinylArtwork(true))
            assertTrue(PlaybackPreferences(app).setLivingLyricsBackground(false))
            assertTrue(PlaybackPreferences(app).vinylArtwork.first())
            assertFalse(PlaybackPreferences(app).livingLyricsBackground.first())
        }

    @Test
    fun G_27_the_record_spins_up_and_coasts_down_and_the_arm_follows() {
        val started = VinylRotation().advance(1f, playing = true)
        assertEquals(30f, started.speed, 0.001f)
        val stopped = started.advance(5f, playing = false)
        assertEquals(0f, stopped.speed, 0.001f)
        assertEquals(stopped, stopped.advance(5f, playing = false))
        assertEquals(-9f, vinylArmDegrees(playing = false, progress = 0.5f), 0f)
        assertEquals(12f, vinylArmDegrees(playing = true, progress = 0.5f), 0f)
        assertEquals(22f, vinylArmDegrees(playing = true, progress = 2f), 0f)
    }

    private object Themes : ThemeModeStore {
        override val themeMode: Flow<ThemeMode> = MutableStateFlow(SettingsDefaults.Theme)
        override val reduceTransparency: Flow<Boolean> = MutableStateFlow(SettingsDefaults.ReduceTransparency)
        override val accentColor: Flow<String> = MutableStateFlow(SettingsDefaults.AccentHex)
        override val language: Flow<AppLanguage> = MutableStateFlow(SettingsDefaults.Language)

        override suspend fun setThemeMode(themeMode: ThemeMode) = Unit

        override suspend fun setReduceTransparency(enabled: Boolean) = Unit

        override suspend fun setAccentColor(accent: String) = Unit

        override suspend fun setLanguage(language: AppLanguage) = Unit
    }
}
