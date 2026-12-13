package me.misa198.airmedy.ui.screens

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import me.misa198.airmedy.player.PlaybackQueueSnapshot
import me.misa198.airmedy.sync.LibraryTrack
import me.misa198.airmedy.ui.components.InsetListDivider
import me.misa198.airmedy.ui.components.TrackContextBottomSheetRequest
import me.misa198.airmedy.ui.components.TrackContextMenu
import me.misa198.airmedy.ui.components.TrackContextMenuActions
import me.misa198.airmedy.ui.components.TrackRow

/** Desktop grouped track order for the section without an album. */
internal val albumlessTrackComparator: Comparator<LibraryTrack> =
    compareBy<LibraryTrack> { maxOf(1, it.discNumber) }
        .thenBy { it.trackNumber }
        .thenByDescending { it.releaseDateForSorting?.take(4).orEmpty() }
        .thenBy { it.sortTitle.ifBlank { it.title } }
        .thenBy { it.id }

/** Rows for the tracks an artist or composer page cannot reach through an album. */
internal fun LazyListScope.albumlessTrackRows(
    tracks: List<LibraryTrack>,
    playbackQueue: PlaybackQueueSnapshot,
    onTrackClick: (String) -> Unit,
    onPlayNext: (List<String>) -> Unit,
    onAddToQueue: (List<String>) -> Unit,
    onBottomSheetRequested: (TrackContextBottomSheetRequest) -> Unit,
) {
    items(tracks, key = { "track:${it.id}" }, contentType = { "albumless_track_row" }) { track ->
        var menuExpanded by remember(track.id) { mutableStateOf(false) }
        TrackContextMenu(
            track = track,
            expanded = menuExpanded,
            onDismiss = { menuExpanded = false },
            actions = TrackContextMenuActions(favorite = false, goToAlbum = false, goToArtists = false),
            playbackQueue = playbackQueue,
            onPlayNext = { onPlayNext(listOf(it.id)) },
            onAddToQueue = { onAddToQueue(listOf(it.id)) },
            onBottomSheetRequested = onBottomSheetRequested,
        ) {
            TrackRow(
                title = track.title,
                artist = track.artists,
                artworkPath = track.artworkPath,
                onClick = { onTrackClick(track.id) },
                onMoreClick = { menuExpanded = true },
                onLongClick = { menuExpanded = true },
            )
        }
        InsetListDivider()
    }
}
