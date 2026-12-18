package com.amwolfstein.sistrum.library.browse

import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.Track
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/** Port of the desktop `HomeOverview` used by the three Home carousels. */
internal data class HomeOverview(
    val recentlyPlayed: List<Track>,
    val mostListened: List<Track>,
    val leastListened: List<Track>,
) {
    val isEmpty: Boolean get() = leastListened.isEmpty()
}

/** Port of the desktop `LibraryEntityDetails` returned by artist/genre/composer details. */
internal data class LibraryEntityDetails(
    val name: String,
    val albums: List<Album>,
    val tracks: List<Track>,
    val artworkKey: String?,
)

/**
 * Port of `Airmedy/Presentation/Library/GroupedAlbumTracks.swift`.
 *
 * Tracks are grouped by album, albums are ordered by release year descending
 * then title, and tracks inside a group use disc, track, year, sort title and
 * id. The albumless section stays last. Nothing here truncates an album.
 */
internal data class GroupedAlbumTracks(
    val groups: List<Group>,
    val rows: List<Row>,
    val trackIDs: List<String>,
    val duration: Int,
) {
    data class Group(
        val album: Album?,
        val tracks: List<Track>,
        val trackIDs: List<String>,
        val duration: Int,
    )

    sealed interface Row {
        data class AlbumRow(
            val album: Album?,
            val group: Int,
        ) : Row

        data class TrackRow(
            val track: Track,
            val group: Int,
            val index: Int,
        ) : Row
    }

    companion object {
        fun prepare(
            tracks: List<Track>,
            albums: List<Album>,
            locale: Locale = Locale.ENGLISH,
        ): GroupedAlbumTracks {
            val byID = albums.associateBy(Album::id)
            val grouped = tracks.groupBy(Track::albumID)
            val collator = Collator.getInstance(locale)
            val keys =
                grouped.keys.sortedWith { left, right ->
                    if (left == null) return@sortedWith 1
                    if (right == null) return@sortedWith -1
                    val albumLeft = byID[left]
                    val albumRight = byID[right]
                    val yearLeft = releaseYear(albumLeft)
                    val yearRight = releaseYear(albumRight)
                    if (yearLeft != yearRight) return@sortedWith yearRight.compareTo(yearLeft)
                    val title = collator.compare(albumLeft?.title.orEmpty(), albumRight?.title.orEmpty())
                    if (title != 0) title else left.compareTo(right)
                }

            val groups = mutableListOf<Group>()
            val rows = mutableListOf<Row>()
            val trackIDs = mutableListOf<String>()
            for (key in keys) {
                val ordered =
                    grouped[key].orEmpty().sortedWith { left, right ->
                        val disc = maxOf(1, left.discNumber).compareTo(maxOf(1, right.discNumber))
                        if (disc != 0) return@sortedWith disc
                        if (left.trackNumber != right.trackNumber) return@sortedWith left.trackNumber.compareTo(right.trackNumber)
                        val year = releaseYear(left).compareTo(releaseYear(right))
                        if (year != 0) return@sortedWith -year
                        val title = swiftStringCompare(left.sortTitle, right.sortTitle)
                        if (title != 0) return@sortedWith title
                        left.id.compareTo(right.id)
                    }
                val album = key?.let { byID[it] ?: Album(id = it, title = ordered.firstOrNull()?.albumTitle.orEmpty()) }
                val groupIndex = groups.size
                val ids = ordered.map(Track::id)
                val total = ordered.sumOf(Track::duration)
                groups += Group(album, ordered, ids, total)
                rows += Row.AlbumRow(album, groupIndex)
                ordered.forEachIndexed { index, track -> rows += Row.TrackRow(track, groupIndex, index) }
                trackIDs += ids
            }
            return GroupedAlbumTracks(groups, rows, trackIDs, groups.sumOf(Group::duration))
        }

        fun releaseYear(track: Track): Int = track.releaseDate.take(4).toIntOrNull() ?: 0

        fun releaseYear(album: Album?): Int = album?.releaseDate?.take(4)?.toIntOrNull() ?: 0
    }
}

/**
 * Swift `String` ordering, not the locale collator: `Zoo` precedes `apple`.
 * NFC makes canonically equivalent spellings equal, then Unicode scalar values
 * (not UTF-16 code units) decide, so full-width `Ａ面` precedes the supplementary
 * `🎵 Interlude` exactly as Swift does.
 */
private fun swiftStringCompare(
    left: String,
    right: String,
): Int {
    val a = Normalizer.normalize(left, Normalizer.Form.NFC)
    val b = Normalizer.normalize(right, Normalizer.Form.NFC)
    var leftIndex = 0
    var rightIndex = 0
    while (leftIndex < a.length && rightIndex < b.length) {
        val leftScalar = a.codePointAt(leftIndex)
        val rightScalar = b.codePointAt(rightIndex)
        if (leftScalar != rightScalar) return leftScalar.compareTo(rightScalar)
        leftIndex += Character.charCount(leftScalar)
        rightIndex += Character.charCount(rightScalar)
    }
    return when {
        leftIndex < a.length -> 1
        rightIndex < b.length -> -1
        else -> 0
    }
}
