package me.misa198.airmedy.ui.screens

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.misa198.airmedy.R
import me.misa198.airmedy.ui.components.AirmedyDialog
import me.misa198.airmedy.ui.components.AirmedyPillButtonVariant
import me.misa198.airmedy.ui.components.HeroCard
import me.misa198.airmedy.ui.components.LibraryTextFilter
import me.misa198.airmedy.ui.components.LibraryVirtualList
import me.misa198.airmedy.ui.components.MaterialSymbol
import me.misa198.airmedy.ui.components.MaterialSymbols
import me.misa198.airmedy.ui.components.PlaylistContextMenu
import me.misa198.airmedy.ui.components.PlaylistRow
import me.misa198.airmedy.ui.theme.LocalAirmedyColors
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@Composable
internal fun LibraryPlaylistsContent(
    uiState: LibraryPlaylistsUiState,
    modifier: Modifier = Modifier,
    listState: LazyListState,
    contentPadding: PaddingValues = PaddingValues(),
    onPlaylistClick: (String) -> Unit = {},
    onPlaylistPlayNext: (List<String>) -> Unit = {},
    onPlaylistAddToQueue: (List<String>) -> Unit = {},
    onPlaylistUpdate: (String, String, android.net.Uri?, Boolean) -> Unit = { _, _, _, _ -> },
    onPlaylistDelete: (String) -> Unit = {},
    onPlaylistImportConfirm: (String) -> Unit = {},
    onPlaylistImportCancel: () -> Unit = {},
    onPlaylistExport: (playlistId: String, fileName: String) -> Unit = { _, _ -> },
    onPlaylistEditSmart: (String) -> Unit = {},
    onPlaylistPin: (String) -> Unit = {},
    onPlaylistMovePinned: (String, String) -> Unit = { _, _ -> },
    onFilterQueryChange: (String) -> Unit = {},
    onErrorDismiss: () -> Unit = {},
) {
    val listPadding = remember(contentPadding) {
        PaddingValues(top = contentPadding.calculateTopPadding(), bottom = contentPadding.calculateBottomPadding())
    }
    val colors = LocalAirmedyColors.current
    var contextPlaylistId by remember { mutableStateOf<String?>(null) }
    var editingPlaylist by remember { mutableStateOf<PlaylistListItem?>(null) }
    var deletingPlaylist by remember { mutableStateOf<PlaylistListItem?>(null) }
    val sections = playlistSections(uiState.playlists)
    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        pinnedReorderPair(from.index, to.index, sections.favorites != null, filterPresent = true, sections.pinned)?.let { (source, target) ->
            onPlaylistMovePinned(source, target)
        }
    }
    LibraryVirtualList(
        items = uiState.playlists,
        isLoaded = uiState.isLoaded,
        key = { it.id },
        contentType = "playlist_row",
        listState = listState,
        contentPadding = listPadding,
        modifier = modifier,
        dividerTestTag = "playlist-row-divider",
        filterKey = "playlists",
        filterActive = uiState.filterQuery.isNotBlank(),
        filterContent = {
            LibraryTextFilter(
                value = uiState.filterQuery,
                onValueChange = onFilterQueryChange,
                placeholder = stringResource(R.string.filter_placeholder_search),
            )
        },
        emptyContent = {
            Column(Modifier.fillMaxSize().padding(contentPadding), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                HeroCard(
                    symbol = MaterialSymbols.QueueMusic,
                    title = stringResource(
                        if (uiState.filterQuery.isBlank()) R.string.playlists_empty_title else R.string.playlists_no_match_title,
                    ),
                    description = stringResource(
                        if (uiState.filterQuery.isBlank()) R.string.playlists_empty_description else R.string.filter_no_match_description,
                    ),
                )
            }
        },
        customItemsContent = {
            sections.favorites?.let { favorites ->
                item(key = favorites.id, contentType = "playlist_row") {
                    Box {
                        PlaylistContextMenu(
                            playlistId = favorites.id,
                            trackIds = favorites.trackIds,
                            expanded = contextPlaylistId == favorites.id,
                            pinned = null,
                            onDismiss = { if (contextPlaylistId == favorites.id) contextPlaylistId = null },
                            onPlayNext = onPlaylistPlayNext,
                            onAddToQueue = onPlaylistAddToQueue,
                            onExport = null,
                            onEdit = { editingPlaylist = favorites },
                            anchor = {
                                PlaylistRow(
                                    favorites.id,
                                    stringResource(R.string.library_favorites),
                                    favorites.artworkPaths,
                                    syncFailed = favorites.syncFailed,
                                    onClick = { onPlaylistClick(favorites.id) },
                                    onLongClick = { contextPlaylistId = favorites.id },
                                )
                            },
                        )
                        PlaylistDivider()
                    }
                }
            }
            if (sections.pinned.isNotEmpty()) {
                item(key = "pinned-header", contentType = "playlist-section") {
                    Text(
                        text = stringResource(R.string.playlist_pinned_section),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.textMuted,
                        modifier = Modifier.padding(start = 24.dp, top = 12.dp, bottom = 4.dp),
                    )
                }
                items(sections.pinned, key = { it.id }, contentType = { "playlist_row" }) { playlist ->
                    ReorderableItem(reorder, key = playlist.id) { _ ->
                        Box {
                            PlaylistContextMenu(
                                playlistId = playlist.id,
                                trackIds = playlist.trackIds,
                                expanded = contextPlaylistId == playlist.id,
                                pinned = if (playlist.isLegacySync) null else playlist.isPinned,
                                onDismiss = { if (contextPlaylistId == playlist.id) contextPlaylistId = null },
                                onPlayNext = onPlaylistPlayNext,
                                onAddToQueue = onPlaylistAddToQueue,
                                onTogglePin = { onPlaylistPin(playlist.id) },
                                onExport = if (playlist.isFavorite || playlist.isLegacySync) null else {
                                    { onPlaylistExport(playlist.id, exportName(playlist)) }
                                },
                                onEdit = { editingPlaylist = playlist },
                                onEditSmart = if (playlist.isSmart && !playlist.isLegacySync) {
                                    { onPlaylistEditSmart(playlist.id) }
                                } else {
                                    null
                                },
                                onDelete = { deletingPlaylist = playlist },
                            ) {
                                PlaylistRow(
                                    playlist.id,
                                    playlist.name,
                                    playlist.artworkPaths,
                                    syncFailed = playlist.syncFailed,
                                    onClick = { onPlaylistClick(playlist.id) },
                                    onLongClick = { contextPlaylistId = playlist.id },
                                    trailingContent = {
                                        MaterialSymbol(
                                            symbol = MaterialSymbols.Reorder,
                                            contentDescription = stringResource(R.string.playlist_reorder_drag_handle),
                                            size = 20.dp,
                                            tint = colors.textMuted,
                                            modifier = Modifier
                                                .testTag("playlist-drag-handle-${playlist.id}")
                                                .draggableHandle(),
                                        )
                                    },
                                )
                            }
                            PlaylistDivider()
                        }
                    }
                }
            }
            items(sections.rest, key = { it.id }, contentType = { "playlist_row" }) { playlist ->
                Box {
                    PlaylistContextMenu(
                        playlistId = playlist.id,
                        trackIds = playlist.trackIds,
                        expanded = contextPlaylistId == playlist.id,
                        pinned = if (playlist.isFavorite || playlist.isLegacySync) null else playlist.isPinned,
                        onDismiss = { if (contextPlaylistId == playlist.id) contextPlaylistId = null },
                        onPlayNext = onPlaylistPlayNext,
                        onAddToQueue = onPlaylistAddToQueue,
                        onTogglePin = { onPlaylistPin(playlist.id) },
                        onExport = if (playlist.isFavorite || playlist.isLegacySync) null else {
                            { onPlaylistExport(playlist.id, exportName(playlist)) }
                        },
                        onEdit = { editingPlaylist = playlist },
                        onEditSmart = if (playlist.isSmart && !playlist.isLegacySync) {
                            { onPlaylistEditSmart(playlist.id) }
                        } else {
                            null
                        },
                        onDelete = { deletingPlaylist = playlist },
                    ) {
                        PlaylistRow(
                            playlist.id,
                            if (playlist.isFavorite) stringResource(R.string.library_favorites) else playlist.name,
                            playlist.artworkPaths,
                            syncFailed = playlist.syncFailed,
                            onClick = { onPlaylistClick(playlist.id) },
                            onLongClick = { contextPlaylistId = playlist.id },
                        )
                    }
                    PlaylistDivider()
                }
            }
        },
    ) { }
    if (uiState.importPreviewName != null) {
        ImportPlaylistBottomSheet(
            initialName = uiState.importPreviewName,
            busy = uiState.importRunning,
            onDismiss = onPlaylistImportCancel,
            onImport = onPlaylistImportConfirm,
        )
    }
    uiState.error?.let { error ->
        AirmedyDialog(
            title = stringResource(R.string.playlist_error),
            description = error,
            dismissLabel = stringResource(R.string.ok),
            onDismiss = onErrorDismiss,
            confirmLabel = stringResource(R.string.ok),
            onConfirm = onErrorDismiss,
        )
    }
    editingPlaylist?.let { playlist ->
        EditPlaylistBottomSheet(
            initialName = playlist.name,
            artworkPath = playlist.customArtworkPath,
            showNameInput = !playlist.isFavorite,
            onDismiss = { editingPlaylist = null },
            onSave = { name, artwork, clearArtwork -> onPlaylistUpdate(playlist.id, name, artwork, clearArtwork); editingPlaylist = null },
        )
    }
    deletingPlaylist?.let { playlist ->
        AirmedyDialog(
            title = stringResource(R.string.playlist_delete_confirm_title),
            description = stringResource(R.string.playlist_delete_confirm_description),
            dismissLabel = stringResource(R.string.cancel),
            onDismiss = { deletingPlaylist = null },
            confirmLabel = stringResource(R.string.playlist_delete),
            onConfirm = { onPlaylistDelete(playlist.id); deletingPlaylist = null },
            confirmVariant = AirmedyPillButtonVariant.Destructive,
        )
    }
}

@Composable
private fun PlaylistDivider() {
    val colors = LocalAirmedyColors.current
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .height(1.dp)
            .background(colors.borderGlass),
    )
}

private fun exportName(playlist: PlaylistListItem): String {
    val invalid = charArrayOf('/', ':', '\u0000')
    val name = playlist.name.map { if (it in invalid || it.isISOControl()) '_' else it }.joinToString("")
    return "${name}_${System.currentTimeMillis() / 1_000}.m3u8"
}
