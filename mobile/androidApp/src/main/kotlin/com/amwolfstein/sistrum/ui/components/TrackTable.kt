package com.amwolfstein.sistrum.ui.components

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.Image
import androidx.annotation.StringRes
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.library.model.metadataObject
import com.amwolfstein.sistrum.ui.screens.TrackColumn
import com.amwolfstein.sistrum.ui.screens.TrackTableOptions
import com.amwolfstein.sistrum.ui.screens.columnWidths
import com.amwolfstein.sistrum.ui.screens.isFavorite
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors

/** Room that stays for the scrolling columns beside a wide number column. */
private const val ScrollingColumnsReserve = 120f

/** The pinned number column never scrolls, so it must leave the rest of the table on screen. */
private fun maxNumberWidth(viewport: Float): Float =
    (viewport - TrackColumn.Actions.minWidth - ScrollingColumnsReserve)
        .coerceAtLeast(TrackColumn.Number.minWidth.toFloat())

/**
 * Column widths in dp for a table drawn in a [viewport] dp wide area. A saved
 * number width is only shown narrower, never changed, so a wider screen gets it back.
 */
internal fun trackColumnWidths(table: TrackTableOptions, viewport: Float): Map<TrackColumn, Float> {
    val saved = table.widths.mapValues { (column, width) ->
        if (column == TrackColumn.Number) width.coerceAtMost(maxNumberWidth(viewport)) else width
    }
    return columnWidths(table.columns, { it.minWidth.toFloat() }, saved, { it.flexible }, viewport)
}

@Composable
internal fun TrackTableHeader(
    table: TrackTableOptions,
    widths: Map<TrackColumn, Float>,
    scrollState: ScrollState,
    onSort: (TrackColumn) -> Unit,
    onResize: (TrackColumn, Float) -> Unit,
    onMove: (TrackColumn, TrackColumn) -> Unit,
    modifier: Modifier = Modifier,
) = BoxWithConstraints(modifier.fillMaxWidth()) {
    val numberLimit = maxNumberWidth(maxWidth.value)
    Row(Modifier.fillMaxWidth()) {
    val columns = widths.filterKeys { it != TrackColumn.Actions }.map { (column, width) ->
        TableHeaderColumn(
            key = column,
            id = column.name,
            label = stringResource(column.labelRes),
            width = width,
            sortable = column.sortOption != null,
            movable = column.movable,
            resizable = true,
            minWidth = column.minWidth.toFloat(),
            maxWidth = if (column == TrackColumn.Number) numberLimit else Float.MAX_VALUE,
        )
    }
    val (pinned, scrolling) = columns.partition { it.key == TrackColumn.Number }
    // Desktop pins the number column: it has its own scroll state, which never moves.
    if (pinned.isNotEmpty()) {
        ColumnTableHeader(
            columns = pinned,
            scrollState = rememberScrollState(),
            sorted = table.sort,
            descending = table.descending,
            onSort = onSort,
            onResize = onResize,
        )
    }
    ColumnTableHeader(
        modifier = Modifier.weight(1f),
        columns = scrolling,
        scrollState = scrollState,
        sorted = table.sort,
        descending = table.descending,
        onSort = onSort,
        onResize = onResize,
        onMove = onMove,
    )
    // The actions column stays on screen, so its header is only the space above the buttons.
    Spacer(Modifier.width(TrackColumn.Actions.minWidth.dp))
    }
}

/** One track as table cells; all but the number scroll horizontally together with the header. */
@Composable
internal fun TrackTableRow(
    track: LibraryTrack,
    number: Int,
    widths: Map<TrackColumn, Float>,
    compact: Boolean,
    scrollState: ScrollState,
    onClick: (() -> Unit)?,
    onMoreClick: () -> Unit,
    onLongClick: () -> Unit,
    onFavoriteChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onArtistClick: (() -> Unit)? = null,
    @StringRes moreDescription: Int = R.string.track_row_more_options,
    /** Desktop marks the row that is playing. */
    current: Boolean = false,
) {
    val colors = LocalSistrumColors.current
    Row(
        modifier
            .fillMaxWidth()
            .testTag(if (compact) "track-table-row-compact" else "track-table-row")
            .semantics { selected = current }
            .combinedClickable(onClick = { onClick?.invoke() }, onLongClick = onLongClick)
            .height(if (compact) 40.dp else 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val cells: @Composable (Map<TrackColumn, Float>) -> Unit = { shown ->
            shown.forEach { (column, width) ->
            val cell = Modifier.width(width.dp)
            when (column) {
                TrackColumn.Title -> Row(cell.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!compact) TrackTableArtwork(track.artworkPath)
                    Text(
                        track.title,
                        Modifier.padding(start = if (compact) 4.dp else 10.dp),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (current) colors.primary else colors.textMain,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TrackColumn.Favorite -> Box(cell, contentAlignment = Alignment.Center) {
                    val favorite = track.isFavorite()
                    IconButton(onClick = { onFavoriteChange(!favorite) }, modifier = Modifier.size(40.dp)) {
                        MaterialSymbol(
                            symbol = MaterialSymbols.Star,
                            contentDescription = stringResource(
                                if (favorite) R.string.track_context_remove_from_favorites
                                else R.string.track_context_add_to_favorites,
                            ),
                            size = 18.dp,
                            tint = if (favorite) colors.primary else colors.textMuted.copy(alpha = 0.4f),
                        )
                    }
                }
                TrackColumn.Actions -> Unit
                else -> {
                    val text = remember(column, track, number) { trackCellText(column, track, number) }
                    val click = onArtistClick?.takeIf { column == TrackColumn.Artist }
                    Text(
                        text,
                        cell.then(if (click == null) Modifier else Modifier.combinedClickable(onClick = click))
                            .padding(horizontal = 12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            }
        }
        cells(widths.filterKeys { it == TrackColumn.Number })
        Row(
            Modifier.weight(1f).horizontalScroll(scrollState),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            cells(widths.filterKeys { it != TrackColumn.Number })
        }
        Box(Modifier.width(TrackColumn.Actions.minWidth.dp), contentAlignment = Alignment.Center) {
            IconButton(onClick = onMoreClick, modifier = Modifier.size(40.dp)) {
                MaterialSymbol(
                    symbol = MaterialSymbols.MoreVert,
                    contentDescription = stringResource(moreDescription),
                    size = 20.dp,
                    tint = colors.textMuted,
                )
            }
        }
    }
}

@Composable
private fun TrackTableArtwork(path: String?) {
    val colors = LocalSistrumColors.current
    val bitmap = rememberArtworkThumbnail(path)
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)).background(colors.glassElevated),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        } else {
            MaterialSymbol(MaterialSymbols.MusicNote, contentDescription = null, size = 18.dp, tint = colors.textMuted)
        }
    }
}

/** Text of the plain cells; a missing value stays empty, never "0". */
internal fun trackCellText(column: TrackColumn, track: LibraryTrack, number: Int): String = when (column) {
    TrackColumn.Number -> number.toString()
    TrackColumn.Title -> track.title
    TrackColumn.Artist -> track.artists
    TrackColumn.Duration -> formatTrackDuration(track.duration.toLong())
    TrackColumn.Album -> track.album
    TrackColumn.Year -> track.yearForSorting.takeIf { it > 0 }?.toString().orEmpty()
    TrackColumn.ReleaseDate -> track.releaseDate.take(10)
    TrackColumn.OriginalDate -> track.originalDate.take(10)
    TrackColumn.Genre -> (track.metadataObject()?.get("genres") as? JsonArray).orEmpty()
        .mapNotNull { ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull }
        .joinToString(", ")
    TrackColumn.PlayCount -> track.playCount.toString()
    TrackColumn.DiscNumber -> track.discNumber.takeIf { it > 0 }?.toString().orEmpty()
    TrackColumn.TrackNumber -> track.trackNumber.takeIf { it > 0 }?.toString().orEmpty()
    TrackColumn.AlbumArtist -> track.rawAlbumArtistNames
    TrackColumn.Composer -> track.rawComposerNames
    TrackColumn.DateAdded -> track.createdAt.take(10)
    TrackColumn.Favorite, TrackColumn.Actions -> ""
}
