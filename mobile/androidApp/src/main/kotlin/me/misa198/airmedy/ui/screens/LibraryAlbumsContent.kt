package me.misa198.airmedy.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.chrisbanes.haze.HazeState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.misa198.airmedy.R
import me.misa198.airmedy.sync.LibraryAlbum
import me.misa198.airmedy.ui.components.ColumnTableHeader
import me.misa198.airmedy.ui.components.TableHeaderColumn
import me.misa198.airmedy.ui.components.MaterialSymbol
import me.misa198.airmedy.ui.components.rememberArtworkThumbnail
import me.misa198.airmedy.ui.theme.LocalAirmedyColors
import me.misa198.airmedy.ui.components.AlbumContextMenu
import me.misa198.airmedy.ui.components.DiscGridItem
import me.misa198.airmedy.ui.components.HeroCard
import me.misa198.airmedy.ui.components.LibraryVirtualList
import me.misa198.airmedy.ui.components.LibraryPlaybackActions
import me.misa198.airmedy.ui.components.LibraryTextFilter
import me.misa198.airmedy.ui.components.MaterialSymbols
import me.misa198.airmedy.ui.components.TrackContextBottomSheetRequest
import me.misa198.airmedy.ui.components.discGridColumnCount
import me.misa198.airmedy.ui.components.discGridItems
import me.misa198.airmedy.player.PlaybackQueueSnapshot

internal fun albumCellText(column: AlbumColumn, album: LibraryAlbum, unknownArtist: String): String = when (column) {
    AlbumColumn.Title -> album.title
    AlbumColumn.Artist -> album.artist.ifBlank { unknownArtist }
    AlbumColumn.Year -> album.year.takeIf { it > 0 }?.toString().orEmpty()
    AlbumColumn.DateAdded -> album.createdAt.take(10)
}

@Composable
private fun AlbumTableRow(
    album: LibraryAlbum,
    widths: Map<AlbumColumn, Float>,
    compact: Boolean,
    unknownArtist: String,
    scrollState: ScrollState,
    onClick: (() -> Unit)?,
    onLongClick: () -> Unit,
) {
    val colors = LocalAirmedyColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .testTag(if (compact) "album-table-row-compact" else "album-table-row")
            .combinedClickable(onClick = { onClick?.invoke() }, onLongClick = onLongClick)
            .horizontalScroll(scrollState)
            .height(if (compact) 40.dp else 60.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        widths.forEach { (column, width) ->
            Row(Modifier.width(width.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (column == AlbumColumn.Title && !compact) {
                    val bitmap = rememberArtworkThumbnail(album.artworkPath)
                    Box(
                        Modifier.padding(end = 10.dp).size(48.dp).clip(RoundedCornerShape(8.dp)).background(colors.glassElevated),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (bitmap != null) {
                            Image(bitmap, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                        } else {
                            MaterialSymbol(MaterialSymbols.Album, contentDescription = null, size = 20.dp, tint = colors.textMuted)
                        }
                    }
                }
                Text(
                    albumCellText(column, album, unknownArtist),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (column == AlbumColumn.Title) colors.textMain else colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun LibraryAlbumsContent(
    uiState: LibraryAlbumsUiState,
    modifier: Modifier = Modifier,
    listState: LazyListState = remember(uiState.sortOption, uiState.sortOrder) { LazyListState() },
    contentPadding: PaddingValues = PaddingValues(),
    onAlbumClick: ((me.misa198.airmedy.sync.LibraryAlbum) -> Unit)? = null,
    hazeState: HazeState? = null,
    playbackQueue: PlaybackQueueSnapshot = PlaybackQueueSnapshot(),
    onAlbumPlay: (String, Boolean) -> Unit = { _, _ -> },
    onAlbumPlayNext: (List<String>) -> Unit = {},
    onAlbumAddToQueue: (List<String>) -> Unit = {},
    onAlbumAddToFavorites: (List<String>) -> Unit = {},
    onTrackContextBottomSheet: (TrackContextBottomSheetRequest) -> Unit = {},
    onPlayAll: (Boolean) -> Unit = {},
    onFilterQueryChange: (String) -> Unit = {},
    onSortColumn: (AlbumColumn) -> Unit = {},
    onResizeColumn: (AlbumColumn, Float) -> Unit = { _, _ -> },
) {
    var contextAlbumId by remember { mutableStateOf<String?>(null) }
    val horizontalScroll = rememberScrollState()
    val table = uiState.table
    val listMode = uiState.layoutMode == AlbumLayoutMode.List
    val unknownArtist = stringResource(R.string.album_unknown_artist)
    val gridItems = remember(uiState.albums, unknownArtist, table.visible) {
        uiState.albums.map { album ->
            DiscGridItem(
                id = album.id,
                title = album.title,
                subtitle = table.columns.drop(1)
                    .map { albumCellText(it, album, unknownArtist) }
                    .filter(String::isNotBlank)
                    .joinToString(" · "),
                artworkPath = album.artworkPath,
                fallbackSymbol = MaterialSymbols.Album,
            )
        }
    }
    val listPadding = remember(contentPadding) {
        PaddingValues(
            top = contentPadding.calculateTopPadding(),
            bottom = contentPadding.calculateBottomPadding(),
            start = 0.dp,
            end = 0.dp,
        )
    }
    BoxWithConstraints(modifier = modifier) {
        val columns = discGridColumnCount(maxWidth - 48.dp)
        val widths = remember(table, maxWidth) {
            columnWidths(table.columns, { it.minWidth.toFloat() }, table.widths, { it == AlbumColumn.Title || it == AlbumColumn.Artist }, maxWidth.value)
        }
        LibraryVirtualList(
            items = uiState.albums,
            isLoaded = uiState.isLoaded,
            key = { album -> album.id },
            contentType = "album_row",
            listState = listState,
            contentPadding = listPadding,
            modifier = Modifier.fillMaxSize(),
            dividerTestTag = "album-row-divider",
            filterKey = "albums",
            filterActive = uiState.filterQuery.isNotBlank(),
            filterContent = {
                LibraryTextFilter(
                    value = uiState.filterQuery,
                    onValueChange = onFilterQueryChange,
                    placeholder = stringResource(R.string.filter_placeholder_search),
                )
            },
            leadingContent = {
                Column {
                    LibraryPlaybackActions(
                        playLabel = stringResource(R.string.player_play),
                        shuffleLabel = stringResource(R.string.player_shuffle),
                        onPlay = { onPlayAll(false) },
                        onShuffle = { onPlayAll(true) },
                        hazeState = hazeState,
                    )
                    if (listMode) {
                        ColumnTableHeader(
                            columns = widths.map { (column, width) ->
                                TableHeaderColumn(
                                    column, column.name, stringResource(column.labelRes), width, sortable = true,
                                    minWidth = column.minWidth.toFloat(),
                                )
                            },
                            scrollState = horizontalScroll,
                            sorted = AlbumColumn.entries.firstOrNull { it.sortOption == uiState.sortOption },
                            descending = uiState.sortOrder == SortOrder.Descending,
                            onSort = onSortColumn,
                            onResize = onResizeColumn,
                        )
                    }
                }
            },
            alphabeticalIndexKey = when (uiState.sortOption) {
                AlbumSortOption.Name -> { album -> album.sortTitle.ifBlank { album.title } }
                AlbumSortOption.Artist -> { album -> album.sortArtist.ifBlank { album.artist } }
                else -> null
            },
            alphabeticalIndexItemsPerLazyItem = if (uiState.layoutMode == AlbumLayoutMode.Grid) columns else 1,
            emptyContent = {
                Column(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    HeroCard(
                        title = stringResource(if (uiState.filterQuery.isBlank()) R.string.albums_empty_title else R.string.albums_no_match_title),
                        description = stringResource(if (uiState.filterQuery.isBlank()) R.string.albums_empty_description else R.string.filter_no_match_description),
                        symbol = MaterialSymbols.Album,
                    )
                }
            },
            customItemsContent = if (uiState.layoutMode == AlbumLayoutMode.Grid) {
                {
                    discGridItems(
                        items = gridItems,
                        columns = columns,
                        horizontalContentPadding = 24.dp,
                        onClick = { albumId -> uiState.albums.find { it.id == albumId }?.let { album -> onAlbumClick?.invoke(album) } },
                        onLongClick = { albumId -> contextAlbumId = albumId },
                        itemWrapper = { item, itemModifier, content ->
                            val album = uiState.albums.find { it.id == item.id }
                            if (album == null) {
                                content()
                            } else {
                                val tracks = if (contextAlbumId == album.id) {
                                    remember(album.id, uiState.tracks) {
                                        albumDetailsUiStateFor(AlbumDetailsUiState(albums = uiState.albums, tracks = uiState.tracks), album.id).tracks
                                    }
                                } else {
                                    emptyList()
                                }
                                AlbumContextMenu(
                                    tracks = tracks,
                                    expanded = contextAlbumId == album.id,
                                    onDismiss = { if (contextAlbumId == album.id) contextAlbumId = null },
                                    hazeState = hazeState,
                                    playbackQueue = playbackQueue,
                                    onPlay = { onAlbumPlay(album.id, false) },
                                    onShuffle = { onAlbumPlay(album.id, true) },
                                    onPlayNext = onAlbumPlayNext,
                                    onAddToQueue = onAlbumAddToQueue,
                                    onAddToFavorites = onAlbumAddToFavorites,
                                    onBottomSheetRequested = onTrackContextBottomSheet,
                                    modifier = itemModifier,
                                    anchor = content,
                                )
                            }
                        },
                    )
                }
            } else {
                null
            },
        ) { album ->
            val tracks = if (contextAlbumId == album.id) {
                remember(album.id, uiState.tracks) {
                    albumDetailsUiStateFor(AlbumDetailsUiState(albums = uiState.albums, tracks = uiState.tracks), album.id).tracks
                }
            } else {
                emptyList()
            }
            AlbumContextMenu(
                tracks = tracks,
                expanded = contextAlbumId == album.id,
                onDismiss = { if (contextAlbumId == album.id) contextAlbumId = null },
                hazeState = hazeState,
                playbackQueue = playbackQueue,
                onPlay = { onAlbumPlay(album.id, false) },
                onShuffle = { onAlbumPlay(album.id, true) },
                onPlayNext = onAlbumPlayNext,
                onAddToQueue = onAlbumAddToQueue,
                onAddToFavorites = onAlbumAddToFavorites,
                onBottomSheetRequested = onTrackContextBottomSheet,
            ) {
                AlbumTableRow(
                    album = album,
                    widths = widths,
                    compact = table.compact,
                    unknownArtist = unknownArtist,
                    scrollState = horizontalScroll,
                    onClick = onAlbumClick?.let { callback -> { callback(album) } },
                    onLongClick = { contextAlbumId = album.id },
                )
            }
        }
    }
}
