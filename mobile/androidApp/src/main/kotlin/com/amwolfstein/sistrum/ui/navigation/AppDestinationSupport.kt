package com.amwolfstein.sistrum.ui.navigation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.AppDestination
import com.amwolfstein.sistrum.AppDestinationModels
import com.amwolfstein.sistrum.AppIntent
import com.amwolfstein.sistrum.AppStackPage
import com.amwolfstein.sistrum.StackPageEntry
import com.amwolfstein.sistrum.library.model.LibraryGenre
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.components.HomeContent
import com.amwolfstein.sistrum.ui.components.StackPageLayout
import com.amwolfstein.sistrum.ui.screens.AboutContent
import com.amwolfstein.sistrum.ui.screens.AlbumDetailsContent
import com.amwolfstein.sistrum.ui.screens.AlbumDetailsUiState
import com.amwolfstein.sistrum.ui.screens.AlbumSortOption
import com.amwolfstein.sistrum.ui.screens.AppearanceContent
import com.amwolfstein.sistrum.ui.screens.ArtistArtworkContent
import com.amwolfstein.sistrum.ui.screens.ArtistDetailsContent
import com.amwolfstein.sistrum.ui.screens.ArtistDetailsUiState
import com.amwolfstein.sistrum.ui.screens.ComposerDetailsContent
import com.amwolfstein.sistrum.ui.screens.ComposerDetailsUiState
import com.amwolfstein.sistrum.ui.screens.EqualizerContent
import com.amwolfstein.sistrum.ui.screens.GeneralContent
import com.amwolfstein.sistrum.ui.screens.GenreDetailsContent
import com.amwolfstein.sistrum.ui.screens.GenreDetailsUiState
import com.amwolfstein.sistrum.ui.screens.HomeUiState
import com.amwolfstein.sistrum.ui.screens.InsightContent
import com.amwolfstein.sistrum.ui.screens.InsightPeriod
import com.amwolfstein.sistrum.ui.screens.InsightUiState
import com.amwolfstein.sistrum.ui.screens.IntegrationContent
import com.amwolfstein.sistrum.ui.screens.LibraryAlbumsContent
import com.amwolfstein.sistrum.ui.screens.LibraryAlbumsUiState
import com.amwolfstein.sistrum.ui.screens.LibraryArtistsContent
import com.amwolfstein.sistrum.ui.screens.LibraryArtistsUiState
import com.amwolfstein.sistrum.ui.screens.LibraryComposersContent
import com.amwolfstein.sistrum.ui.screens.LibraryComposersUiState
import com.amwolfstein.sistrum.ui.screens.LibraryContent
import com.amwolfstein.sistrum.ui.screens.LibraryGenresContent
import com.amwolfstein.sistrum.ui.screens.LibraryGenresUiState
import com.amwolfstein.sistrum.ui.screens.LibraryPlaylistsContent
import com.amwolfstein.sistrum.ui.screens.LibraryPlaylistsUiState
import com.amwolfstein.sistrum.ui.screens.LibrarySearchContent
import com.amwolfstein.sistrum.ui.screens.LibrarySearchUiState
import com.amwolfstein.sistrum.ui.screens.LibrarySettingsContent
import com.amwolfstein.sistrum.ui.screens.LibraryTracksContent
import com.amwolfstein.sistrum.ui.screens.LibraryTracksUiState
import com.amwolfstein.sistrum.ui.screens.LyricsContent
import com.amwolfstein.sistrum.ui.screens.PlaybackSettingsContent
import com.amwolfstein.sistrum.ui.screens.PlaylistDetailsContent
import com.amwolfstein.sistrum.ui.screens.PlaylistDetailsUiState
import com.amwolfstein.sistrum.ui.screens.SettingsContent
import com.amwolfstein.sistrum.ui.screens.SongTransitionContent
import com.amwolfstein.sistrum.ui.screens.TrackSortOption
import com.amwolfstein.sistrum.ui.screens.VolumeNormalizationContent
import com.amwolfstein.sistrum.ui.screens.albumDetailsUiStateFor
import com.amwolfstein.sistrum.ui.screens.artistArtworkTarget
import com.amwolfstein.sistrum.ui.screens.artistDetailsUiStateFor
import com.amwolfstein.sistrum.ui.screens.composerDetailsUiStateFor
import com.amwolfstein.sistrum.ui.screens.genreDetailsUiStateFor
import com.amwolfstein.sistrum.ui.screens.playlistDetailsUiStateFor
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

internal typealias PageKey = StackPageEntry

internal enum class ContentScrollDirection {
    Up,
    Down,
}

internal data class ContentScrollDelta(
    val direction: ContentScrollDirection,
    val distancePx: Float,
)

internal fun contentScrollDelta(consumedY: Float): ContentScrollDelta? =
    when {
        consumedY < 0f -> ContentScrollDelta(ContentScrollDirection.Up, -consumedY)
        consumedY > 0f -> ContentScrollDelta(ContentScrollDirection.Down, consumedY)
        else -> null
    }

@Composable
internal fun HomeDestinationContent(content: @Composable () -> Unit) = content()

@Composable
internal fun InsightDestinationContent(content: @Composable () -> Unit) = content()

@Composable
internal fun LibraryDestinationContent(content: @Composable () -> Unit) = content()

@Composable
internal fun SettingsDestinationContent(content: @Composable () -> Unit) = content()

internal fun isForwardTransition(
    target: PageKey,
    initial: PageKey,
): Boolean = target.index > initial.index
