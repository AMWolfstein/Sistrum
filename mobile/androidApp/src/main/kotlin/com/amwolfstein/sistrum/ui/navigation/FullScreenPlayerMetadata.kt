package com.amwolfstein.sistrum.ui.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.player.ArtworkCrossfadeTransition
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.ui.components.MaterialSymbols
import com.amwolfstein.sistrum.ui.components.SistrumIconButton
import com.amwolfstein.sistrum.ui.components.SistrumIconButtonVariant
import com.amwolfstein.sistrum.ui.components.SistrumMarqueeText
import com.amwolfstein.sistrum.ui.components.TrackContextBottomSheetRequest
import com.amwolfstein.sistrum.ui.components.TrackContextMenu
import com.amwolfstein.sistrum.ui.components.TrackContextMenuActions
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors
import dev.chrisbanes.haze.HazeState

internal const val FullScreenPlayerMetadataSwipeTestTag = "full_screen_player_metadata_swipe_target"

private val MetadataLineHeightStyle = LineHeightStyle.Default.copy(trim = LineHeightStyle.Trim.None)

@Composable
internal fun FullScreenPlayerMetadataTransition(
    item: PlaybackItem,
    crossfade: ArtworkCrossfadeTransition?,
    displayedHorizontalSwipeOffset: Float,
    hazeState: HazeState?,
    compact: Boolean,
    isFavorite: Boolean,
    onFavoriteToggle: (String, Boolean) -> Unit,
    contextTrack: LibraryTrack?,
    contextMenuExpanded: Boolean,
    onContextMenuOpen: () -> Unit,
    onContextMenuDismiss: () -> Unit,
    playbackQueue: PlaybackQueueSnapshot,
    onTrackPlayNext: (String) -> Unit,
    onTrackAddToQueue: (String) -> Unit,
    moodRadioEligibleTrackIds: Set<String>,
    onStartMoodRadio: (String) -> Unit,
    onTrackGoToAlbum: (String) -> Unit,
    onTrackGoToArtist: (String) -> Unit,
    onTrackContextBottomSheet: (TrackContextBottomSheetRequest) -> Unit,
    onRefreshLyrics: (String) -> Unit,
    canRefreshLyrics: Boolean,
    onCloseFullscreenThen: ((() -> Unit) -> Unit),
    showMore: Boolean = true,
) {
    androidx.compose.animation.AnimatedContent(
        targetState = item,
        transitionSpec = {
            if (crossfade != null) {
                (slideInHorizontally(tween(200, easing = FastOutSlowInEasing)) { it / 4 } + fadeIn(tween(200, easing = FastOutSlowInEasing))) togetherWith
                    (
                        slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) { -it / 4 } +
                            fadeOut(tween(160, easing = FastOutSlowInEasing))
                    )
            } else {
                EnterTransition.None togetherWith ExitTransition.None
            }
        },
        label = "full-screen-player-metadata-crossfade",
    ) { animatedItem ->
        FullScreenPlayerMetadata(
            animatedItem,
            displayedHorizontalSwipeOffset,
            hazeState,
            compact,
            isFavorite,
            onFavoriteToggle,
            contextTrack,
            contextMenuExpanded,
            onContextMenuOpen,
            onContextMenuDismiss,
            playbackQueue,
            onTrackPlayNext,
            onTrackAddToQueue,
            moodRadioEligibleTrackIds,
            onStartMoodRadio,
            onTrackGoToAlbum,
            onTrackGoToArtist,
            onTrackContextBottomSheet,
            onRefreshLyrics,
            canRefreshLyrics,
            onCloseFullscreenThen,
            showMore,
        )
    }
}

@Composable
private fun FullScreenPlayerMetadata(
    item: PlaybackItem,
    displayedHorizontalSwipeOffset: Float,
    hazeState: HazeState?,
    compact: Boolean,
    isFavorite: Boolean,
    onFavoriteToggle: (String, Boolean) -> Unit,
    contextTrack: LibraryTrack?,
    contextMenuExpanded: Boolean,
    onContextMenuOpen: () -> Unit,
    onContextMenuDismiss: () -> Unit,
    playbackQueue: PlaybackQueueSnapshot,
    onTrackPlayNext: (String) -> Unit,
    onTrackAddToQueue: (String) -> Unit,
    moodRadioEligibleTrackIds: Set<String>,
    onStartMoodRadio: (String) -> Unit,
    onTrackGoToAlbum: (String) -> Unit,
    onTrackGoToArtist: (String) -> Unit,
    onTrackContextBottomSheet: (TrackContextBottomSheetRequest) -> Unit,
    onRefreshLyrics: (String) -> Unit,
    canRefreshLyrics: Boolean,
    onCloseFullscreenThen: ((() -> Unit) -> Unit),
    showMore: Boolean = true,
) {
    val colors = LocalSistrumColors.current
    val typography = MaterialTheme.typography
    val titleStyle = if (compact) typography.titleMedium else typography.titleLarge
    val artistStyle = if (compact) typography.bodySmall else typography.bodyMedium
    val hapticFeedback = androidx.compose.ui.platform.LocalHapticFeedback.current
    val favoriteScale = remember(item.trackId) { Animatable(1f) }
    var previousFavorite by remember(item.trackId) { mutableStateOf(isFavorite) }
    LaunchedEffect(item.trackId, isFavorite) {
        val wasAdded = isFavorite && !previousFavorite
        previousFavorite = isFavorite
        if (wasAdded) {
            favoriteScale.snapTo(1f)
            favoriteScale.animateTo(1.14f, tween(120, easing = FastOutSlowInEasing))
            favoriteScale.animateTo(1f, tween(180, easing = FastOutSlowInEasing))
        } else if (!isFavorite) {
            favoriteScale.snapTo(1f)
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier
                .weight(1f)
                .clipToBounds()
                .graphicsLayer { translationX = displayedHorizontalSwipeOffset }
                .semantics { testTag = FullScreenPlayerMetadataSwipeTestTag },
        ) {
            // Reserve the same line height for Latin and CJK fallback fonts.
            SistrumMarqueeText(
                item.title,
                colors.onPrimary,
                titleStyle.copy(fontWeight = FontWeight.Bold, lineHeight = 1.5.em, lineHeightStyle = MetadataLineHeightStyle),
                fade = true,
            )
            SistrumMarqueeText(
                item.artist,
                colors.foregroundSubtle,
                artistStyle.copy(lineHeight = 1.5.em, lineHeightStyle = MetadataLineHeightStyle),
                fade = true,
            )
        }
        Spacer(Modifier.width(4.dp))
        if (!compact) {
            SistrumIconButton(
                symbol = MaterialSymbols.Star,
                label = stringResource(R.string.player_heart),
                onClick = {
                    if (!isFavorite) hapticFeedback.performHapticFeedback(HapticFeedbackType.Confirm)
                    onFavoriteToggle(item.trackId, !isFavorite)
                },
                modifier =
                    Modifier.excludeFullScreenSwipe().graphicsLayer {
                        scaleX = favoriteScale.value
                        scaleY = favoriteScale.value
                    },
                variant = SistrumIconButtonVariant.Glass,
                tint = colors.onPrimary,
                glassColor = fullScreenSecondaryControlBackground(colors),
                hazeState = hazeState,
                showGlassBorder = false,
                circleSize = 36.dp,
                iconSize = 20.dp,
                filled = isFavorite,
                suppressPressedIndication = true,
            )
        }
        if (showMore) {
            @Composable fun moreButton(onClick: () -> Unit) =
                SistrumIconButton(
                    MaterialSymbols.MoreVert,
                    stringResource(R.string.player_more),
                    onClick,
                    variant = SistrumIconButtonVariant.Glass,
                    tint = colors.onPrimary,
                    glassColor = fullScreenSecondaryControlBackground(colors),
                    hazeState = hazeState,
                    showGlassBorder = false,
                    circleSize = if (compact) 32.dp else 36.dp,
                    iconSize = if (compact) 18.dp else 20.dp,
                )
            if (contextTrack == null) {
                moreButton({})
            } else {
                TrackContextMenu(
                    track = contextTrack,
                    expanded = contextMenuExpanded,
                    onDismiss = onContextMenuDismiss,
                    hazeState = hazeState,
                    playbackQueue = playbackQueue,
                    onPlayNext = { onTrackPlayNext(it.id) },
                    onAddToQueue = { onTrackAddToQueue(it.id) },
                    actions =
                        TrackContextMenuActions(
                            moodRadio = contextTrack.id in moodRadioEligibleTrackIds,
                            refreshLyrics = true,
                        ),
                    onStartMoodRadio = { onStartMoodRadio(it.id) },
                    onFavoriteChange = { track, favorite -> onFavoriteToggle(track.id, favorite) },
                    onGoToAlbum = { onTrackGoToAlbum(it.albumId) },
                    onGoToArtist = { onTrackGoToArtist(it.id) },
                    onBottomSheetRequested = { onCloseFullscreenThen { onTrackContextBottomSheet(it) } },
                    onRefreshLyrics = { onRefreshLyrics(it.id) },
                    canRefreshLyrics = canRefreshLyrics,
                    onCloseFullscreenThen = onCloseFullscreenThen,
                ) { moreButton(onContextMenuOpen) }
            }
        }
    }
}
