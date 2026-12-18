package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.ui.components.HeroCard
import com.amwolfstein.sistrum.ui.components.LibraryVirtualList
import com.amwolfstein.sistrum.ui.components.MaterialSymbols
import com.amwolfstein.sistrum.ui.components.PlaylistContextMenu
import com.amwolfstein.sistrum.ui.components.PlaylistRow
import com.amwolfstein.sistrum.ui.components.SistrumDialog
import com.amwolfstein.sistrum.ui.components.SistrumPillButtonVariant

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
    onErrorDismiss: () -> Unit = {},
) {
    val listPadding =
        remember(contentPadding) {
            PaddingValues(top = contentPadding.calculateTopPadding(), bottom = contentPadding.calculateBottomPadding())
        }
    var contextPlaylistId by remember { mutableStateOf<String?>(null) }
    var editingPlaylist by remember { mutableStateOf<PlaylistListItem?>(null) }
    var deletingPlaylist by remember { mutableStateOf<PlaylistListItem?>(null) }
    LibraryVirtualList(
        items = uiState.playlists,
        isLoaded = uiState.isLoaded,
        key = { it.id },
        contentType = "playlist_row",
        listState = listState,
        contentPadding = listPadding,
        modifier = modifier,
        dividerTestTag = "playlist-row-divider",
        emptyContent = {
            Column(Modifier.fillMaxSize().padding(contentPadding), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                HeroCard(
                    symbol = MaterialSymbols.QueueMusic,
                    title = stringResource(R.string.playlists_empty_title),
                    description = stringResource(R.string.playlists_empty_description),
                )
            }
        },
    ) { playlist ->
        PlaylistContextMenu(
            playlistId = playlist.id,
            trackIds = playlist.trackIds,
            expanded = contextPlaylistId == playlist.id,
            pinned = if (playlist.isFavorite) null else playlist.isPinned,
            onDismiss = { if (contextPlaylistId == playlist.id) contextPlaylistId = null },
            onPlayNext = onPlaylistPlayNext,
            onAddToQueue = onPlaylistAddToQueue,
            onTogglePin = { onPlaylistPin(playlist.id) },
            onExport =
                if (playlist.isFavorite) {
                    null
                } else {
                    { onPlaylistExport(playlist.id, exportName(playlist)) }
                },
            onEdit = { editingPlaylist = playlist },
            onEditSmart =
                if (playlist.isSmart) {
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
                onClick = { onPlaylistClick(playlist.id) },
                onLongClick = { contextPlaylistId = playlist.id },
            )
        }
    }
    if (uiState.importPreviewName != null) {
        ImportPlaylistBottomSheet(
            initialName = uiState.importPreviewName,
            busy = uiState.importRunning,
            onDismiss = onPlaylistImportCancel,
            onImport = onPlaylistImportConfirm,
        )
    }
    uiState.error?.let { error ->
        SistrumDialog(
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
            onSave = { name, artwork, clearArtwork ->
                onPlaylistUpdate(playlist.id, name, artwork, clearArtwork)
                editingPlaylist = null
            },
        )
    }
    deletingPlaylist?.let { playlist ->
        SistrumDialog(
            title = stringResource(R.string.playlist_delete_confirm_title),
            description = stringResource(R.string.playlist_delete_confirm_description),
            dismissLabel = stringResource(R.string.cancel),
            onDismiss = { deletingPlaylist = null },
            confirmLabel = stringResource(R.string.playlist_delete),
            onConfirm = {
                onPlaylistDelete(playlist.id)
                deletingPlaylist = null
            },
            confirmVariant = SistrumPillButtonVariant.Destructive,
        )
    }
}

private fun exportName(playlist: PlaylistListItem): String {
    val invalid = charArrayOf('/', ':', '\u0000')
    val name = playlist.name.map { if (it in invalid || it.isISOControl()) '_' else it }.joinToString("")
    return "${name}_${System.currentTimeMillis() / 1_000}.m3u8"
}
