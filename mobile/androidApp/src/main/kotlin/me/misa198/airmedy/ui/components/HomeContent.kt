package me.misa198.airmedy.ui.components

import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.misa198.airmedy.R
import me.misa198.airmedy.player.PlaybackQueueSnapshot
import me.misa198.airmedy.sync.LibraryTrack
import me.misa198.airmedy.ui.theme.LocalAirmedyColors
import java.time.LocalTime

@Composable
internal fun HomeContent(
    isLoaded: Boolean,
    keepListeningTracks: List<LibraryTrack>,
    mostPlayedTracks: List<LibraryTrack>,
    forgottenTracks: List<LibraryTrack>,
    onTrackClick: (List<LibraryTrack>, String) -> Unit,
    playbackQueue: PlaybackQueueSnapshot,
    onTrackPlayNext: (LibraryTrack) -> Unit,
    onTrackAddToQueue: (LibraryTrack) -> Unit,
    onTrackFavoriteToggle: (LibraryTrack, Boolean) -> Unit,
    onTrackAlbumClick: (LibraryTrack) -> Unit,
    onTrackArtistClick: (TrackContextArtist) -> Unit,
    onTrackContextBottomSheet: (TrackContextBottomSheetRequest) -> Unit,
    listState: LazyListState,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    onPlayCarousel: (List<LibraryTrack>) -> Unit = {},
    failed: Boolean = false,
    onRetry: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenAnalytics: () -> Unit = {},
    hour: Int = remember { LocalTime.now().hour },
) {
    val layoutDirection = LocalLayoutDirection.current
    val titleHorizontalPadding = contentPadding.calculateStartPadding(layoutDirection)
    LazyColumn(
        modifier = modifier,
        state = listState,
        contentPadding = PaddingValues(
            top = contentPadding.calculateTopPadding(),
            bottom = contentPadding.calculateBottomPadding(),
        ),
        verticalArrangement = Arrangement.spacedBy(36.dp),
    ) {
        item {
            HomeTabSwitch(
                analytics = false,
                onSelect = { analytics -> if (analytics) onOpenAnalytics() },
                modifier = Modifier.padding(horizontal = titleHorizontalPadding),
            )
        }
        if (failed) item {
            HomeNotice(
                title = stringResource(R.string.storage_recovery),
                action = stringResource(R.string.insight_retry),
                onAction = onRetry,
            )
        }
        if (!isLoaded && keepListeningTracks.isEmpty() && mostPlayedTracks.isEmpty() && forgottenTracks.isEmpty()) {
            return@LazyColumn
        }
        if (keepListeningTracks.isEmpty() && mostPlayedTracks.isEmpty() && forgottenTracks.isEmpty()) {
            // A failed read is not an empty library.
            if (!failed) item {
                Column(
                    modifier = Modifier.padding(horizontal = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    HeroCard(
                        symbol = MaterialSymbols.MusicNote,
                        iconBackground = LocalAirmedyColors.current.primary,
                        title = stringResource(R.string.home_empty_title),
                        description = stringResource(R.string.home_empty_description),
                    )
                    TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.home_empty_action)) }
                }
            }
        } else {
            item {
                Text(
                    text = stringResource(homeSubtitleRes(hour)),
                    style = MaterialTheme.typography.bodyLarge,
                    color = LocalAirmedyColors.current.textMuted,
                    modifier = Modifier.padding(horizontal = titleHorizontalPadding),
                )
            }
            if (keepListeningTracks.isNotEmpty()) item {
                HomeTrackSection(
                    titleRes = R.string.home_keep_listening,
                    onPlay = { onPlayCarousel(keepListeningTracks) },
                    tracks = keepListeningTracks,
                    onTrackClick = onTrackClick,
                    playbackQueue = playbackQueue,
                    onTrackPlayNext = onTrackPlayNext,
                    onTrackAddToQueue = onTrackAddToQueue,
                    onTrackFavoriteToggle = onTrackFavoriteToggle,
                    onTrackAlbumClick = onTrackAlbumClick,
                    onTrackArtistClick = onTrackArtistClick,
                    onTrackContextBottomSheet = onTrackContextBottomSheet,
                    titleHorizontalPadding = titleHorizontalPadding,
                )
            }
            if (mostPlayedTracks.isNotEmpty()) item {
                HomeTrackSection(
                    titleRes = R.string.home_most_played,
                    onPlay = { onPlayCarousel(mostPlayedTracks) },
                    tracks = mostPlayedTracks,
                    onTrackClick = onTrackClick,
                    playbackQueue = playbackQueue,
                    onTrackPlayNext = onTrackPlayNext,
                    onTrackAddToQueue = onTrackAddToQueue,
                    onTrackFavoriteToggle = onTrackFavoriteToggle,
                    onTrackAlbumClick = onTrackAlbumClick,
                    onTrackArtistClick = onTrackArtistClick,
                    onTrackContextBottomSheet = onTrackContextBottomSheet,
                    titleHorizontalPadding = titleHorizontalPadding,
                )
            }
            if (forgottenTracks.isNotEmpty()) item {
                HomeTrackSection(
                    titleRes = R.string.home_forgotten,
                    onPlay = { onPlayCarousel(forgottenTracks) },
                    tracks = forgottenTracks,
                    onTrackClick = onTrackClick,
                    playbackQueue = playbackQueue,
                    onTrackPlayNext = onTrackPlayNext,
                    onTrackAddToQueue = onTrackAddToQueue,
                    onTrackFavoriteToggle = onTrackFavoriteToggle,
                    onTrackAlbumClick = onTrackAlbumClick,
                    onTrackArtistClick = onTrackArtistClick,
                    onTrackContextBottomSheet = onTrackContextBottomSheet,
                    titleHorizontalPadding = titleHorizontalPadding,
                )
            }
        }
    }
}

/** Desktop's Overview/Analytics switch at the top of Home. */
@Composable
internal fun HomeTabSwitch(analytics: Boolean, onSelect: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalAirmedyColors.current
    Row(modifier) {
        listOf(false to R.string.home_tab_overview, true to R.string.home_tab_analytics).forEach { (tab, label) ->
            val current = tab == analytics
            TextButton(onClick = { onSelect(tab) }, modifier = Modifier.semantics { selected = current }) {
                Text(
                    stringResource(label),
                    color = if (current) colors.primary else colors.textMuted,
                    fontWeight = if (current) FontWeight.SemiBold else null,
                )
            }
        }
    }
}

@Composable
private fun HomeTrackSection(
    titleRes: Int,
    tracks: List<LibraryTrack>,
    onTrackClick: (List<LibraryTrack>, String) -> Unit,
    playbackQueue: PlaybackQueueSnapshot,
    onTrackPlayNext: (LibraryTrack) -> Unit,
    onTrackAddToQueue: (LibraryTrack) -> Unit,
    onTrackFavoriteToggle: (LibraryTrack, Boolean) -> Unit,
    onTrackAlbumClick: (LibraryTrack) -> Unit,
    onTrackArtistClick: (TrackContextArtist) -> Unit,
    onTrackContextBottomSheet: (TrackContextBottomSheetRequest) -> Unit,
    titleHorizontalPadding: androidx.compose.ui.unit.Dp,
    onPlay: () -> Unit,
) {
    if (tracks.isEmpty()) return

    val colors = LocalAirmedyColors.current
    var contextTrack by remember { mutableStateOf<LibraryTrack?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = titleHorizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val title = stringResource(titleRes)
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textMain,
                modifier = Modifier.weight(1f).padding(vertical = 4.dp),
            )
            val playDescription = "${stringResource(R.string.player_play)} $title"
            TextButton(onClick = onPlay, modifier = Modifier.semantics { contentDescription = playDescription }) {
                Text(stringResource(R.string.player_play))
            }
        }
        LazyHorizontalGrid(
            rows = GridCells.Fixed(homeTrackSectionRows(tracks.size)),
            modifier = Modifier
                .fillMaxWidth()
                .height(homeTrackSectionHeight(tracks.size)),
            contentPadding = PaddingValues(horizontal = titleHorizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            items(tracks.size, key = { index -> tracks[index].id }) { index ->
                val track = tracks[index]
                TrackContextMenu(
                    track = track,
                    expanded = contextTrack?.id == track.id,
                    onDismiss = { if (contextTrack?.id == track.id) contextTrack = null },
                    modifier = Modifier.width(128.dp),
                    playbackQueue = playbackQueue,
                    onPlayNext = onTrackPlayNext,
                    onAddToQueue = onTrackAddToQueue,
                    onFavoriteChange = onTrackFavoriteToggle,
                    onGoToAlbum = onTrackAlbumClick,
                    onGoToArtist = onTrackArtistClick,
                    onBottomSheetRequested = onTrackContextBottomSheet,
                ) {
                    DiscCard(
                    title = track.title,
                    subtitle = track.artists,
                    artworkPath = track.artworkPath,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onTrackClick(tracks, track.id) },
                    onLongClick = { contextTrack = track },
                    )
                }
            }
        }
    }
}

/** Desktop rotates the subtitle with the hour. */
internal fun homeSubtitleRes(hour: Int): Int = when (hour % 3) {
    0 -> R.string.home_welcome
    1 -> R.string.home_ready
    else -> R.string.home_discover
}

@Composable
private fun HomeNotice(title: String, action: String, onAction: () -> Unit) {
    Column(Modifier.padding(horizontal = 24.dp)) {
        Text(title, color = LocalAirmedyColors.current.textMain, style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = onAction) { Text(action) }
    }
}

internal fun homeTrackSectionRows(trackCount: Int) = minOf(trackCount, 2)

internal fun homeTrackSectionHeight(trackCount: Int) = if (homeTrackSectionRows(trackCount) == 1) 182.dp else 384.dp
