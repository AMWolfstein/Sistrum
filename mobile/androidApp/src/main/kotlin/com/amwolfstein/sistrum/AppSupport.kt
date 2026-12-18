package com.amwolfstein.sistrum

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.library.model.LibraryPlaylist
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.smart.MoodDensityGrid
import com.amwolfstein.sistrum.ui.components.AnchoredPopupMenuHost
import com.amwolfstein.sistrum.ui.components.LibrarySortHeaderButton
import com.amwolfstein.sistrum.ui.components.LibrarySortOption
import com.amwolfstein.sistrum.ui.components.LocalTrackSelectionHost
import com.amwolfstein.sistrum.ui.components.MaterialSymbols
import com.amwolfstein.sistrum.ui.components.SistrumBottomSheet
import com.amwolfstein.sistrum.ui.components.SistrumDialog
import com.amwolfstein.sistrum.ui.components.SistrumGlassIconButton
import com.amwolfstein.sistrum.ui.components.SistrumPillButtonVariant
import com.amwolfstein.sistrum.ui.components.StackPageHeader
import com.amwolfstein.sistrum.ui.components.TrackContextBottomSheet
import com.amwolfstein.sistrum.ui.components.TrackContextBottomSheetRequest
import com.amwolfstein.sistrum.ui.components.TrackSelection
import com.amwolfstein.sistrum.ui.components.TrackSelectionBar
import com.amwolfstein.sistrum.ui.components.TrackSelectionHost
import com.amwolfstein.sistrum.ui.components.TrackSelectionSaver
import com.amwolfstein.sistrum.ui.navigation.AppDestinationContent
import com.amwolfstein.sistrum.ui.navigation.CompactNavigationHeight
import com.amwolfstein.sistrum.ui.navigation.ContentScrollDirection
import com.amwolfstein.sistrum.ui.navigation.FloatingNavigationBottomMargin
import com.amwolfstein.sistrum.ui.navigation.FloatingNavigationContentGap
import com.amwolfstein.sistrum.ui.navigation.FloatingNavigationHeight
import com.amwolfstein.sistrum.ui.navigation.FullScreenPlayer
import com.amwolfstein.sistrum.ui.navigation.MiniPlayerHeight
import com.amwolfstein.sistrum.ui.navigation.MiniPlayerNavigationGap
import com.amwolfstein.sistrum.ui.navigation.NavigationChrome
import com.amwolfstein.sistrum.ui.navigation.NavigationChromeScrollAccumulator
import com.amwolfstein.sistrum.ui.navigation.PlayerFoldingFeature
import com.amwolfstein.sistrum.ui.navigation.showsMiniPlayer
import com.amwolfstein.sistrum.ui.navigation.titleRes
import com.amwolfstein.sistrum.ui.screens.AlbumSortOption
import com.amwolfstein.sistrum.ui.screens.ArtistSortOption
import com.amwolfstein.sistrum.ui.screens.ComposerSortOption
import com.amwolfstein.sistrum.ui.screens.CreateEqualizerProfileBottomSheet
import com.amwolfstein.sistrum.ui.screens.CreatePlaylistBottomSheet
import com.amwolfstein.sistrum.ui.screens.EqualizerProfileMenuBottomSheet
import com.amwolfstein.sistrum.ui.screens.GenreSortOption
import com.amwolfstein.sistrum.ui.screens.SmartPlaylistEditorSheet
import com.amwolfstein.sistrum.ui.screens.TrackSortOption
import com.amwolfstein.sistrum.ui.screens.smartPlaylistEditorInput
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import com.amwolfstein.sistrum.update.AppUpdate
import com.amwolfstein.sistrum.update.AppUpdateDialog
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.launch
import java.time.LocalTime

internal enum class EqualizerProfileSheet { Menu, Create, Rename, DeleteConfirmation }

/** One create-playlist request: the open sheet and, for a selection, the tracks it will contain. */
internal data class CreatePlaylistSheetRequest(
    val trackIds: List<String>? = null,
)

internal val CreatePlaylistSheetRequestSaver: Saver<CreatePlaylistSheetRequest?, Any> =
    Saver(
        save = { request ->
            request?.let { listOf<Any>(it.trackIds != null) + it.trackIds.orEmpty() }
        },
        restore = { saved ->
            val values = saved as? List<*> ?: return@Saver null
            val fromSelection = values.firstOrNull() as? Boolean ?: false
            val ids = values.drop(1).filterIsInstance<String>()
            CreatePlaylistSheetRequest(trackIds = if (fromSelection) ids else null)
        },
    )

internal fun shouldShowHeaderBlur(
    isContentScrolled: Boolean,
    destinationChanged: Boolean,
    previousHeaderWasBlurred: Boolean,
): Boolean = isContentScrolled || (destinationChanged && previousHeaderWasBlurred)

internal fun homeGreetingTitleRes(hour: Int): Int =
    when (hour) {
        in 0..11 -> R.string.home_greeting_morning
        in 12..16 -> R.string.home_greeting_afternoon
        in 17..20 -> R.string.home_greeting_evening
        else -> R.string.home_greeting_night
    }

@Composable
internal fun AlbumHeroHeaderGradient(
    color: Color?,
    visible: Boolean,
) {
    val fade by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(1500, easing = FastOutSlowInEasing),
        label = "album-header-glass-colour-fade",
    )
    color?.takeIf { fade > 0.01f }?.let {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .background(
                        Brush.verticalGradient(
                            0f to it.copy(alpha = 0.36f * fade),
                            1f to it.copy(alpha = 0f),
                        ),
                    ),
        )
    }
}

@Composable
internal fun LazyListState.resetAfterPagePop(generation: Int) {
    LaunchedEffect(generation) {
        if (generation > 0) scrollToItem(0)
    }
}
