package com.amwolfstein.sistrum.parity.browse

import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.player.PlaybackRequest
import com.amwolfstein.sistrum.player.boundedPlayRequest
import com.amwolfstein.sistrum.ui.screens.AlbumColumn
import com.amwolfstein.sistrum.ui.screens.AlbumTableOptions
import com.amwolfstein.sistrum.ui.screens.MaxColumnWidth
import com.amwolfstein.sistrum.ui.screens.TrackColumn
import com.amwolfstein.sistrum.ui.screens.TrackTableOptions
import com.amwolfstein.sistrum.ui.screens.columnWidths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Desktop `TrackTableOptions` behaviour. */

/**
 * The desktop track table UI was dropped from Android by user decision (G-22/U-LIB-11).
 * These baseline methods remain as host tests of the TrackTableOptions model and its
 * preference encoding that the app still keeps; they do not claim a desktop table is shown.
 */
class TrackTableParityTest {
    @Test
    fun G_22_every_desktop_library_column_exists_with_its_default_and_minimum() {
        assertEquals(
            listOf(
                "Number" to 48,
                "Title" to 180,
                "Artist" to 140,
                "Duration" to 96,
                "Album" to 140,
                "Year" to 70,
                "ReleaseDate" to 150,
                "OriginalDate" to 150,
                "Genre" to 120,
                "Favorite" to 52,
                "PlayCount" to 72,
                "DiscNumber" to 80,
                "TrackNumber" to 88,
                "AlbumArtist" to 140,
                "Composer" to 140,
                "DateAdded" to 100,
                "Actions" to 48,
            ),
            TrackColumn.entries.map { it.name to it.minWidth },
        )
        assertEquals(
            listOf("Number", "Title", "Artist", "Duration", "Album", "Year", "Favorite", "Actions"),
            TrackTableOptions().columns.map { it.name },
        )
        assertEquals(
            listOf(TrackColumn.Number, TrackColumn.Genre, TrackColumn.Favorite, TrackColumn.Actions),
            TrackColumn.entries.filter { it.sortOption == null },
        )
    }

    @Test
    fun G_22_a_header_sorts_ascending_then_descending_then_clears() {
        val tracks = listOf(track("b"), track("c"), track("a"))
        val ascending = TrackTableOptions().cycle(TrackColumn.Title)
        assertEquals(listOf("a", "b", "c"), ascending.display(tracks).map { it.id })
        val descending = ascending.cycle(TrackColumn.Title)
        assertEquals(listOf("c", "b", "a"), descending.display(tracks).map { it.id })
        val cleared = descending.cycle(TrackColumn.Title)
        assertNull(cleared.sort)
        assertEquals(listOf("b", "c", "a"), cleared.display(tracks).map { it.id })
        assertEquals(TrackColumn.Artist, descending.cycle(TrackColumn.Artist).sort)
        assertEquals(false, descending.cycle(TrackColumn.Artist).descending)
        assertNull(TrackTableOptions().cycle(TrackColumn.Genre).sort)
    }

    @Test
    fun G_22_columns_hide_show_move_and_resize_within_limits() {
        val table = TrackTableOptions()
        assertEquals(table, table.toggleColumn(TrackColumn.Title))
        assertTrue(TrackColumn.Genre in table.toggleColumn(TrackColumn.Genre).columns)
        assertTrue(TrackColumn.Album !in table.toggleColumn(TrackColumn.Album).columns)

        val moved = table.move(TrackColumn.Year, TrackColumn.Artist)
        assertEquals(
            listOf("Number", "Title", "Year", "Artist", "Duration", "Album", "Favorite", "Actions"),
            moved.columns.map { it.name },
        )
        // Desktop drags Title like any other column; only # and the actions stay put.
        assertEquals(
            listOf("Number", "Artist", "Title", "Duration", "Album", "Year", "Favorite", "Actions"),
            table.move(TrackColumn.Title, TrackColumn.Artist).columns.map { it.name },
        )
        assertEquals(table, table.toggleColumn(TrackColumn.Title))
        assertEquals(table, table.move(TrackColumn.Number, TrackColumn.Artist))
        assertEquals(table, table.move(TrackColumn.Artist, TrackColumn.Actions))

        assertEquals(140f, table.resize(TrackColumn.Artist, 1f).widths[TrackColumn.Artist])
        assertEquals(MaxColumnWidth, table.resize(TrackColumn.Artist, 9_000f).widths[TrackColumn.Artist])
    }

    @Test
    fun G_22_options_survive_encoding_and_a_damaged_value_falls_back() {
        val table =
            TrackTableOptions()
                .toggleColumn(TrackColumn.Composer)
                .move(TrackColumn.Composer, TrackColumn.Artist)
                .resize(TrackColumn.Title, 300f)
                .cycle(TrackColumn.Year)
                .cycle(TrackColumn.Year)
                .copy(compact = true)
        assertEquals(table, TrackTableOptions.decode(table.encode()))
        assertEquals(TrackTableOptions(), TrackTableOptions.decode(null))
        assertEquals(TrackTableOptions(), TrackTableOptions.decode("nonsense"))

        val albums =
            AlbumTableOptions()
                .toggleColumn(AlbumColumn.DateAdded)
                .resize(AlbumColumn.Title, 250f)
                .copy(compact = true)
        assertEquals(albums, AlbumTableOptions.decode(albums.encode()))
        assertEquals(albums, albums.toggleColumn(AlbumColumn.Title))
    }

    @Test
    fun G_22_spare_width_goes_to_unsized_flexible_columns() {
        fun widths(saved: Map<String, Float>) =
            columnWidths(
                listOf("number", "title", "artist"),
                minimum = { if (it == "number") 48f else 100f },
                saved = saved,
                flexible = { it != "number" },
                viewport = 448f,
            )
        assertEquals(listOf(48f, 200f, 200f), widths(emptyMap()).values.toList())
        assertEquals(listOf(48f, 120f, 280f), widths(mapOf("title" to 120f)).values.toList())
    }

    @Test
    fun U_LIB_10_a_large_list_is_cut_before_it_enters_the_playback_intent() {
        val ids = List(10) { "$it" }
        val request = boundedPlayRequest(PlaybackRequest(ids, 7), shuffled = false, maxSize = 4)
        assertEquals("7", request.trackIds[request.startIndex])
        assertEquals(4, request.trackIds.size)

        val shuffled = boundedPlayRequest(PlaybackRequest(ids, 0), shuffled = true, maxSize = 4, random = Random(1))
        assertEquals(4, shuffled.trackIds.size)
        assertEquals(shuffled.trackIds, shuffled.trackIds.sortedBy { it.toInt() })

        val small = PlaybackRequest(ids, 3)
        assertEquals(small, boundedPlayRequest(small, shuffled = false, maxSize = 20))
    }

    private fun track(id: String) = LibraryTrack(id = id, title = id, artists = "", sortTitle = id)
}
