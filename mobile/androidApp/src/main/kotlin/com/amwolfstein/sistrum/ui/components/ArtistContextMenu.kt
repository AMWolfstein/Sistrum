package com.amwolfstein.sistrum.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import dev.chrisbanes.haze.HazeState

/** Context actions for the complete, ordered track scope of an artist. */
@Composable
internal fun ArtistContextMenu(
    trackIds: List<String>,
    expanded: Boolean,
    onDismiss: () -> Unit,
    onPlayNext: (List<String>) -> Unit = {},
    onAddToQueue: (List<String>) -> Unit = {},
    onBottomSheetRequested: (TrackContextBottomSheetRequest) -> Unit = {},
    addToPlaylistOnly: Boolean = false,
    /** Present only when the artist can take a local manual artwork key. */
    onEditArtwork: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    playbackQueue: PlaybackQueueSnapshot = PlaybackQueueSnapshot(),
    /** Shown instead of the actions while [trackIds] is being read or could not be. */
    readEntries: List<ContextActionMenuEntry>? = null,
    anchor: @Composable () -> Unit,
) {
    val orderedTrackIds = remember(trackIds) { trackIds.toList() }
    val showAddToQueue =
        remember(orderedTrackIds, playbackQueue.activeTrackIds) { collectionContextShowsAddToQueue(orderedTrackIds, playbackQueue) }
    val dismissAll = { onDismiss() }
    val closeAfter: ((() -> Unit) -> Unit) = { action ->
        action()
        dismissAll()
    }
    AnchoredPopupMenu(
        expanded = expanded,
        onDismissRequest = dismissAll,
        modifier = modifier,
        width = 272.dp,
        offset = DpOffset(x = (-8).dp, y = 8.dp),
        hazeState = hazeState,
        anchor = anchor,
    ) {
        ContextActionMenu(
            readEntries ?: buildList {
                add(
                    ContextActionMenuEntry.Action(stringResource(R.string.track_context_play_next), MaterialSymbols.QueuePlayNext) {
                        closeAfter { onPlayNext(orderedTrackIds) }
                    },
                )
                if (showAddToQueue) {
                    add(
                        ContextActionMenuEntry.Action(stringResource(R.string.track_context_add_to_queue), MaterialSymbols.AddToQueue) {
                            closeAfter { onAddToQueue(orderedTrackIds) }
                        },
                    )
                }
                add(
                    ContextActionMenuEntry.Action(stringResource(R.string.track_context_add_to_playlist), MaterialSymbols.PlaylistAdd) {
                        dismissAll()
                        onBottomSheetRequested(TrackContextBottomSheetRequest.Playlist(orderedTrackIds, addOnly = addToPlaylistOnly))
                    },
                )
                onEditArtwork?.let { editArtwork ->
                    add(ContextActionMenuEntry.Divider)
                    add(
                        ContextActionMenuEntry.Action(
                            label = stringResource(R.string.artist_artwork_edit),
                            symbol = MaterialSymbols.Edit,
                            testTag = "artistArtwork.edit",
                        ) {
                            closeAfter(editArtwork)
                        },
                    )
                }
            },
        )
    }
}
