package me.misa198.airmedy.ui.screens

import me.misa198.airmedy.ui.components.SelectableTrackList
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import me.misa198.airmedy.R
import me.misa198.airmedy.player.PlaybackQueueSnapshot
import me.misa198.airmedy.ui.components.LibraryTextFilter
import me.misa198.airmedy.ui.components.TrackTableHeader
import me.misa198.airmedy.ui.components.TrackTableRow
import me.misa198.airmedy.ui.components.trackColumnWidths
import me.misa198.airmedy.ui.components.AlbumContextMenu
import me.misa198.airmedy.ui.components.ArtworkHeroBackdrop
import me.misa198.airmedy.ui.components.DetailHero
import me.misa198.airmedy.ui.components.HeroCard
import me.misa198.airmedy.ui.components.MaterialSymbols
import me.misa198.airmedy.ui.components.TrackContextArtist
import me.misa198.airmedy.ui.components.trackContextArtists
import me.misa198.airmedy.ui.components.TrackContextMenu
import me.misa198.airmedy.ui.components.TrackContextMenuActions
import me.misa198.airmedy.ui.components.TrackContextBottomSheetRequest
import me.misa198.airmedy.ui.components.trackInfoArtworkSize
import me.misa198.airmedy.ui.theme.LocalAirmedyColors

private const val AlbumTrackDividerTag = "album-detail-track-divider"

@Composable
internal fun AlbumDetailsContent(
    uiState: AlbumDetailsUiState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    hazeState: HazeState? = null,
    onHeroColorChanged: (Color) -> Unit = {},
    onPlay: () -> Unit = {},
    onShuffle: () -> Unit = {},
    onTrackClick: (String) -> Unit = {},
    playbackQueue: PlaybackQueueSnapshot = PlaybackQueueSnapshot(),
    onTrackPlayNext: (String) -> Unit = {},
    onTrackAddToQueue: (String) -> Unit = {},
    onTrackFavoriteToggle: (String, Boolean) -> Unit = { _, _ -> },
    onTrackArtistClick: (TrackContextArtist) -> Unit = {},
    onAlbumPlayNext: (List<String>) -> Unit = {},
    onAlbumAddToQueue: (List<String>) -> Unit = {},
    onAlbumAddToFavorites: (List<String>) -> Unit = {},
    onTrackContextBottomSheet: (TrackContextBottomSheetRequest) -> Unit = {},
    onPlayDisplayed: ((List<String>, String?, Boolean) -> Unit)? = null,
    compact: Boolean = false,
) {
    val album = uiState.album
    if (album == null) {
        HeroCard(symbol = MaterialSymbols.Album, title = stringResource(R.string.album_details_empty_title), description = stringResource(R.string.album_details_empty_description), modifier = modifier.fillMaxSize().padding(contentPadding))
        return
    }
    val colors = LocalAirmedyColors.current
    var contextTrack by remember { mutableStateOf<String?>(null) }
    var albumMenuExpanded by remember(album.id) { mutableStateOf(false) }
    val trackCount = pluralStringResource(R.plurals.album_details_track_count, uiState.tracks.size, uiState.tracks.size)
    val totalDurationSeconds = remember(uiState.tracks) { albumTotalDurationSeconds(uiState.tracks) }
    val duration = formatAlbumTotalDuration(totalDurationSeconds, LocalConfiguration.current.locales[0])
    val metadata = if (album.year > 0) {
        stringResource(R.string.album_details_metadata_with_year, album.year, trackCount, duration)
    } else {
        stringResource(R.string.album_details_metadata, trackCount, duration)
    }
    // Desktop keeps the detail table's columns and sort only while the album is open.
    var savedTable by rememberSaveable(album.id) { mutableStateOf(AlbumDetailTable.encode()) }
    var query by rememberSaveable(album.id) { mutableStateOf("") }
    val table = remember(savedTable, compact) { TrackTableOptions.decode(savedTable).copy(compact = compact) }
    val rows = remember(table, query, uiState.tracks) { table.display(uiState.tracks, query, includeAlbum = false) }
    val rowIds = remember(rows) { rows.map { it.id } }
    val horizontalScroll = rememberScrollState()
    val playRows: (Boolean) -> Unit = { shuffle ->
        if (onPlayDisplayed != null) onPlayDisplayed(rowIds, null, shuffle)
        else if (shuffle) onShuffle() else onPlay()
    }
    // The album menu plays the album itself, whatever the filter or sort shows (desktop `playAlbum`).
    val playAlbum: (Boolean) -> Unit = { shuffle ->
        if (onPlayDisplayed != null) onPlayDisplayed(uiState.tracks.map { it.id }, null, shuffle)
        else if (shuffle) onShuffle() else onPlay()
    }
    // Disc headings belong to the album order; a column sort mixes the discs.
    val showDiscs = remember(table, uiState.tracks) {
        table.sort == null && uiState.tracks.map { albumDisc(it.discNumber) }.distinct().size > 1
    }
    val listPadding = PaddingValues(
        top = 0.dp,
        bottom = contentPadding.calculateBottomPadding(),
        start = 0.dp,
        end = 0.dp,
    )
    SelectableTrackList("album:${album.id}", rows) {
        BoxWithConstraints(modifier.fillMaxSize()) {
        val widths = trackColumnWidths(table, maxWidth.value - 44f)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding) {
            item("hero") {
                ArtworkHeroBackdrop(album.artworkPath, Modifier.fillMaxWidth(), onHeroColorChanged) {
                    DetailHero(
                        album.title,
                        album.artist.ifBlank { stringResource(R.string.album_unknown_artist) },
                        metadata,
                        stringResource(R.string.player_play),
                        stringResource(R.string.player_shuffle),
                        stringResource(R.string.album_row_more_options),
                        Modifier.fillMaxWidth().padding(
                            start = 24.dp,
                            top = contentPadding.calculateTopPadding(),
                            end = 24.dp,
                            bottom = 20.dp,
                        ),
                        album.artworkPath,
                        artworkSize = trackInfoArtworkSize,
                        onPlayClick = { playRows(false) },
                        onShuffleClick = { playRows(true) },
                        onMoreClick = { albumMenuExpanded = true },
                        // Desktop links each album artist; several open the picker sheet.
                        onSubtitleClick = album.artistLinks.map { (id, name) -> TrackContextArtist(id, name) }
                            .takeIf { it.isNotEmpty() }
                            ?.let { artists ->
                                {
                                    artists.singleOrNull()?.let(onTrackArtistClick)
                                        ?: onTrackContextBottomSheet(TrackContextBottomSheetRequest.Artists(artists))
                                }
                            },
                        moreAction = { moreButton ->
                            AlbumContextMenu(
                                tracks = uiState.tracks,
                                expanded = albumMenuExpanded,
                                onDismiss = { albumMenuExpanded = false },
                                hazeState = hazeState,
                                playbackQueue = playbackQueue,
                                onPlay = { playAlbum(false) },
                                onShuffle = { playAlbum(true) },
                                onPlayNext = onAlbumPlayNext,
                                onAddToQueue = onAlbumAddToQueue,
                                onAddToFavorites = onAlbumAddToFavorites,
                                onBottomSheetRequested = onTrackContextBottomSheet,
                                anchor = moreButton,
                            )
                        },
                    )
                }
            }
            item("table-header") {
                Column(Modifier.padding(horizontal = 22.dp)) {
                    listOf(
                        R.string.metadata_release_date to album.releaseDate,
                        R.string.metadata_original_date to album.originalDate,
                    ).filter { it.second.isNotBlank() }.forEach { (label, date) ->
                        Text(
                            text = "${stringResource(label)}: $date",
                            color = colors.textMuted,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
                        )
                    }
                    LibraryTextFilter(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = stringResource(R.string.filter_placeholder_search),
                    )
                    TrackTableHeader(
                        table = table,
                        widths = widths,
                        scrollState = horizontalScroll,
                        onSort = { savedTable = table.cycle(it).encode() },
                        onResize = { column, width -> savedTable = table.resize(column, width).encode() },
                        onMove = { source, target -> savedTable = table.move(source, target).encode() },
                    )
                }
            }
            itemsIndexed(rows, key = { _, track -> track.id }) { index, track ->
                val disc = albumDisc(track.discNumber)
                if (showDiscs && (index == 0 || albumDisc(rows[index - 1].discNumber) != disc)) {
                    Text(
                        text = "${stringResource(R.string.track_info_disc)} $disc",
                        color = colors.textMuted,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(start = 24.dp, top = 16.dp, end = 24.dp, bottom = 6.dp),
                    )
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp)
                        .height(1.dp)
                        .background(colors.borderGlass)
                        .testTag(AlbumTrackDividerTag),
                )
                TrackContextMenu(
                    track = track,
                    expanded = contextTrack == track.id,
                    onDismiss = { if (contextTrack == track.id) contextTrack = null },
                    actions = TrackContextMenuActions(goToAlbum = false),
                    playbackQueue = playbackQueue,
                    onPlayNext = { onTrackPlayNext(it.id) },
                    onAddToQueue = { onTrackAddToQueue(it.id) },
                    onFavoriteChange = { item, favorite -> onTrackFavoriteToggle(item.id, favorite) },
                    onGoToArtist = onTrackArtistClick,
                    onBottomSheetRequested = onTrackContextBottomSheet,
                ) {
                    TrackTableRow(
                        current = playbackQueue.currentTrackId == track.id,
                        track = track,
                        number = track.trackNumber.takeIf { it > 0 } ?: index + 1,
                        widths = widths,
                        compact = table.compact,
                        scrollState = horizontalScroll,
                        onClick = {
                            if (onPlayDisplayed != null) onPlayDisplayed(rowIds, track.id, false) else onTrackClick(track.id)
                        },
                        onMoreClick = { contextTrack = track.id },
                        onLongClick = { contextTrack = track.id },
                        onFavoriteChange = { onTrackFavoriteToggle(track.id, it) },
                        modifier = Modifier.padding(horizontal = 22.dp),
                        onArtistClick = trackContextArtists(track).firstOrNull()?.let { artist -> { onTrackArtistClick(artist) } },
                        moreDescription = R.string.album_track_row_more_options,
                    )
                }
                if (index == rows.lastIndex) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 22.dp)
                            .height(1.dp)
                            .background(colors.borderGlass)
                            .testTag(AlbumTrackDividerTag),
                    )
                }
            }
            album.copyright.takeIf(String::isNotBlank)?.let { copyright ->
                item("copyright") {
                    Text(
                        text = copyright,
                        color = colors.textMuted,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 24.dp, top = 16.dp, end = 24.dp, bottom = 12.dp),
                    )
                }
            }
        }
        }
    }
}

private val AlbumDetailTable = TrackTableOptions(visible = setOf(TrackColumn.Artist, TrackColumn.Duration))

/** Desktop counts an untagged disc as the first one. */
internal fun albumDisc(discNumber: Int): Int = discNumber.coerceAtLeast(1)
