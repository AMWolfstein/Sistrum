package com.amwolfstein.sistrum.ui.screens

import androidx.annotation.StringRes
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.model.LibraryTrack

/** Desktop `TrackColumn`, without the analytics-only listened time. */
enum class TrackColumn(
    @StringRes val labelRes: Int,
    /** Minimum width in dp, as desktop `TrackColumn.minimum`. */
    val minWidth: Int,
    val sortOption: TrackSortOption? = null,
    val flexible: Boolean = false,
) {
    Number(R.string.track_table_number, 48),
    Title(R.string.track_table_title, 180, TrackSortOption.Name, flexible = true),
    Artist(R.string.sort_artist, 140, TrackSortOption.Artist, flexible = true),
    Duration(R.string.track_info_duration, 96, TrackSortOption.Duration),
    Album(R.string.sort_album, 140, TrackSortOption.Album, flexible = true),
    Year(R.string.track_info_year, 70, TrackSortOption.Year),
    ReleaseDate(R.string.sort_release_date, 150, TrackSortOption.ReleaseDate),
    OriginalDate(R.string.sort_original_date, 150, TrackSortOption.OriginalDate),
    Genre(R.string.track_table_genre, 120, flexible = true),
    Favorite(R.string.track_table_favorite, 52),
    PlayCount(R.string.sort_play_count, 72, TrackSortOption.PlayCount),
    DiscNumber(R.string.sort_disc_number, 80, TrackSortOption.DiscNumber),
    TrackNumber(R.string.sort_track_number, 88, TrackSortOption.TrackNumber),
    AlbumArtist(R.string.sort_album_artist, 140, TrackSortOption.AlbumArtist, flexible = true),
    Composer(R.string.track_info_composer, 140, TrackSortOption.Composer, flexible = true),
    DateAdded(R.string.sort_date_added, 100, TrackSortOption.DateAdded),
    Actions(R.string.track_table_actions, 48),
    ;

    /** Shown whatever the column menu says. */
    val required: Boolean get() = this == Number || this == Title || this == Actions

    /** Desktop pins only the number and actions columns; Title can be dragged elsewhere. */
    val movable: Boolean get() = this != Number && this != Actions
}

private val DefaultVisibleColumns =
    setOf(TrackColumn.Artist, TrackColumn.Duration, TrackColumn.Album, TrackColumn.Year, TrackColumn.Favorite)

/** Desktop `TrackTableOptions`: visibility, order, widths and the current sort. */
data class TrackTableOptions(
    val visible: Set<TrackColumn> = DefaultVisibleColumns,
    val order: List<TrackColumn> = TrackColumn.entries,
    val widths: Map<TrackColumn, Float> = emptyMap(),
    val sort: TrackColumn? = null,
    val descending: Boolean = false,
    val compact: Boolean = false,
) {
    /** The number column leads and the actions column closes every row. */
    val columns: List<TrackColumn>
        get() =
            listOf(TrackColumn.Number) +
                (order + TrackColumn.entries).distinct().filter {
                    it != TrackColumn.Number && it != TrackColumn.Actions && (it.required || it in visible)
                } + TrackColumn.Actions

    /** A new column sorts ascending, the next tap descending, the third clears. */
    fun cycle(column: TrackColumn): TrackTableOptions =
        when {
            column.sortOption == null -> this
            sort != column -> copy(sort = column, descending = false)
            !descending -> copy(descending = true)
            else -> copy(sort = null, descending = false)
        }

    fun toggleColumn(column: TrackColumn): TrackTableOptions =
        when {
            column.required -> this
            column in visible -> copy(visible = visible - column)
            else -> copy(visible = visible + column)
        }

    fun resize(
        column: TrackColumn,
        width: Float,
    ): TrackTableOptions = copy(widths = widths + (column to width.coerceIn(column.minWidth.toFloat(), MaxColumnWidth)))

    /** Desktop header drag: the source takes the target's place. */
    fun move(
        source: TrackColumn,
        target: TrackColumn,
    ): TrackTableOptions {
        if (source == target || !source.movable || !target.movable) return this
        val next = (order + TrackColumn.entries).distinct().toMutableList()
        val to = next.indexOf(target)
        next.remove(source)
        next.add(to, source)
        return copy(order = next)
    }

    /** Text filter first, then the sort; without a sort the given order stays. */
    internal fun display(
        tracks: List<LibraryTrack>,
        query: String = "",
        includeAlbum: Boolean = true,
    ): List<LibraryTrack> {
        val filtered =
            if (query.isBlank()) {
                tracks
            } else {
                tracks.filter {
                    if (includeAlbum) {
                        matchesLibraryTextFilter(query, it.title, it.artists, it.album)
                    } else {
                        matchesLibraryTextFilter(query, it.title, it.artists)
                    }
                }
            }
        val option = sort?.sortOption ?: return filtered
        return sortTracks(filtered, option, if (descending) SortOrder.Descending else SortOrder.Ascending)
    }

    fun encode(): String =
        listOf(
            visible.joinToString(",") { it.name },
            order.joinToString(",") { it.name },
            widths.entries.joinToString(",") { "${it.key.name}:${it.value}" },
            sort?.name.orEmpty(),
            descending.toString(),
            compact.toString(),
        ).joinToString(";")

    companion object {
        fun decode(value: String?): TrackTableOptions {
            val parts = value?.split(';')?.takeIf { it.size == 6 } ?: return TrackTableOptions()

            fun column(name: String) = TrackColumn.entries.firstOrNull { it.name == name }
            val order = parts[1].split(',').mapNotNull(::column)
            return TrackTableOptions(
                visible = parts[0].split(',').mapNotNull(::column).toSet(),
                order = order.ifEmpty { TrackColumn.entries },
                widths =
                    parts[2]
                        .split(',')
                        .mapNotNull { entry ->
                            val key = column(entry.substringBefore(':')) ?: return@mapNotNull null
                            val width = entry.substringAfter(':', "").toFloatOrNull() ?: return@mapNotNull null
                            key to width
                        }.toMap(),
                sort = column(parts[3])?.takeIf { it.sortOption != null },
                descending = parts[4].toBoolean(),
                compact = parts[5].toBoolean(),
            )
        }
    }
}

internal const val MaxColumnWidth = 600f

/** Album list columns (`albums.*` on desktop). Title is always shown. */
enum class AlbumColumn(
    @StringRes val labelRes: Int,
    val minWidth: Int,
    val sortOption: AlbumSortOption,
) {
    Title(R.string.track_table_title, 180, AlbumSortOption.Name),
    Artist(R.string.sort_artist, 140, AlbumSortOption.Artist),
    Year(R.string.track_info_year, 70, AlbumSortOption.Year),
    DateAdded(R.string.sort_date_added, 100, AlbumSortOption.DateAdded),
}

data class AlbumTableOptions(
    val visible: Set<AlbumColumn> = setOf(AlbumColumn.Artist, AlbumColumn.Year),
    val widths: Map<AlbumColumn, Float> = emptyMap(),
    val compact: Boolean = false,
) {
    val columns: List<AlbumColumn>
        get() = AlbumColumn.entries.filter { it == AlbumColumn.Title || it in visible }

    fun toggleColumn(column: AlbumColumn): AlbumTableOptions =
        when {
            column == AlbumColumn.Title -> this
            column in visible -> copy(visible = visible - column)
            else -> copy(visible = visible + column)
        }

    fun resize(
        column: AlbumColumn,
        width: Float,
    ): AlbumTableOptions = copy(widths = widths + (column to width.coerceIn(column.minWidth.toFloat(), MaxColumnWidth)))

    fun encode(): String =
        listOf(
            visible.joinToString(",") { it.name },
            widths.entries.joinToString(",") { "${it.key.name}:${it.value}" },
            compact.toString(),
        ).joinToString(";")

    companion object {
        fun decode(value: String?): AlbumTableOptions {
            val parts = value?.split(';')?.takeIf { it.size == 3 } ?: return AlbumTableOptions()

            fun column(name: String) = AlbumColumn.entries.firstOrNull { it.name == name }
            return AlbumTableOptions(
                visible = parts[0].split(',').mapNotNull(::column).toSet(),
                widths =
                    parts[1]
                        .split(',')
                        .mapNotNull { entry ->
                            val key = column(entry.substringBefore(':')) ?: return@mapNotNull null
                            val width = entry.substringAfter(':', "").toFloatOrNull() ?: return@mapNotNull null
                            key to width
                        }.toMap(),
                compact = parts[2].toBoolean(),
            )
        }
    }
}

/** Saved width or the minimum; spare room goes to flexible columns without one, else the last. */
internal fun <K> columnWidths(
    columns: List<K>,
    minimum: (K) -> Float,
    saved: Map<K, Float>,
    flexible: (K) -> Boolean,
    viewport: Float,
): Map<K, Float> {
    val widths = columns.associateWithTo(LinkedHashMap()) { maxOf(minimum(it), saved[it] ?: minimum(it)) }
    val extra = viewport - widths.values.sum()
    if (extra <= 0f || columns.isEmpty()) return widths
    val growing = columns.filter { flexible(it) && it !in saved }.ifEmpty { listOf(columns.last()) }
    growing.forEach { widths[it] = widths.getValue(it) + extra / growing.size }
    return widths
}
