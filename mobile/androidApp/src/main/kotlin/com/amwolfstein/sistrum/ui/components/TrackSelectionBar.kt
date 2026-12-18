package com.amwolfstein.sistrum.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.ui.screens.isFavorite
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors

/** What the desktop menu offers for several tracks. */
internal data class TrackSelectionActions(
    val ids: List<String>,
    /** Tracks not queued yet; "Add to queue" appends only these. */
    val appendIds: List<String>,
    val favoriteIds: List<String>,
    val canAddToPlaylist: Boolean,
    val removeFromPlaylistId: String?,
)

internal fun trackSelectionActions(
    list: TrackSelectionList,
    selection: TrackSelection,
    queue: PlaybackQueueSnapshot,
): TrackSelectionActions {
    val tracks: List<LibraryTrack> = list.selected(selection)
    val queued = queue.activeTrackIds.toSet() + listOfNotNull(queue.currentTrackId)
    return TrackSelectionActions(
        ids = tracks.map { it.id },
        appendIds = tracks.map { it.id }.filterNot(queued::contains),
        favoriteIds = tracks.filterNot { it.isFavorite() }.map { it.id },
        canAddToPlaylist = list.playlist == null,
        removeFromPlaylistId = list.playlist?.takeIf { it.isManual }?.id,
    )
}

internal const val TrackSelectionBarTestTag = "track.selection.bar"

@Composable
internal fun TrackSelectionBar(
    host: TrackSelectionHost,
    queue: PlaybackQueueSnapshot,
    onPlayNext: (List<String>) -> Unit,
    onAddToQueue: (List<String>) -> Unit,
    onFavorite: (String, Boolean) -> Unit,
    onAddToPlaylist: (List<String>) -> Unit,
    onRemoveFromPlaylist: (playlistId: String, trackIds: List<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val list = host.activeList ?: return
    val actions = trackSelectionActions(list, host.selection, queue)
    if (actions.ids.isEmpty()) return
    BackHandler { host.clear() }
    val colors = LocalSistrumColors.current
    var menuExpanded by remember { mutableStateOf(false) }

    fun finish(action: () -> Unit) {
        action()
        menuExpanded = false
        host.clear()
    }
    val shape = RoundedCornerShape(24.dp)
    Row(
        modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(colors.glassOpaque)
            .border(1.dp, colors.borderGlass, shape)
            .heightIn(min = 56.dp)
            .padding(horizontal = 8.dp)
            .testTag(TrackSelectionBarTestTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = host::clear) {
            MaterialSymbol(MaterialSymbols.Close, stringResource(R.string.selection_exit), tint = colors.textMain)
        }
        Text(
            stringResource(R.string.selection_count, actions.ids.size),
            Modifier.weight(1f).padding(horizontal = 8.dp),
            style = MaterialTheme.typography.titleSmall,
            color = colors.textMain,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        AnchoredPopupMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            width = 272.dp,
            offset = DpOffset(x = 0.dp, y = 8.dp),
            anchor = {
                IconButton(onClick = { menuExpanded = true }, modifier = Modifier.testTag("track.selection.actions")) {
                    MaterialSymbol(MaterialSymbols.MoreVert, stringResource(R.string.track_row_more_options), tint = colors.textMain)
                }
            },
        ) {
            ContextActionMenu(
                buildList {
                    add(
                        ContextActionMenuEntry.Action(stringResource(R.string.track_context_play_next), MaterialSymbols.QueuePlayNext) {
                            finish { onPlayNext(actions.ids) }
                        },
                    )
                    add(
                        ContextActionMenuEntry.Action(
                            stringResource(
                                if (actions.appendIds.isEmpty()) {
                                    R.string.track_context_already_in_queue
                                } else {
                                    R.string.track_context_add_to_queue
                                },
                            ),
                            MaterialSymbols.AddToQueue,
                            enabled = actions.appendIds.isNotEmpty(),
                        ) { finish { onAddToQueue(actions.appendIds) } },
                    )
                    add(
                        ContextActionMenuEntry.Action(
                            stringResource(R.string.track_context_add_to_favorites),
                            MaterialSymbols.Star,
                            enabled = actions.favoriteIds.isNotEmpty(),
                        ) { finish { actions.favoriteIds.forEach { onFavorite(it, true) } } },
                    )
                    if (actions.canAddToPlaylist) {
                        add(
                            ContextActionMenuEntry
                                .Action(stringResource(R.string.track_context_add_to_playlist), MaterialSymbols.PlaylistAdd) {
                                    finish { onAddToPlaylist(actions.ids) }
                                },
                        )
                    }
                    actions.removeFromPlaylistId?.let { playlistId ->
                        add(
                            ContextActionMenuEntry.Action(
                                stringResource(R.string.track_context_remove_from_playlist),
                                MaterialSymbols.PlaylistRemove,
                                destructive = true,
                            ) { finish { onRemoveFromPlaylist(playlistId, actions.ids) } },
                        )
                    }
                },
            )
        }
    }
}
