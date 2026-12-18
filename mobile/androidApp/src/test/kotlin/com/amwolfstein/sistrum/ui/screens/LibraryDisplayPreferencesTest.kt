package com.amwolfstein.sistrum.ui.screens

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LibraryDisplayPreferencesTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test
    fun restoresSortsForEveryLibraryScreenIndependently() =
        runTest {
            val file = File(temporaryFolder.root, "library_albums.preferences_pb")
            val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val store = PreferenceDataStoreFactory.create(scope = firstScope) { file }
                store.edit {
                    it[stringPreferencesKey("layout_mode")] = "grid"
                    it[stringPreferencesKey("track_sort_option")] = "OriginalDate"
                    it[booleanPreferencesKey("track_sort_descending")] = true
                }
                val preferences = LibraryDisplayPreferences(store)
                // The previous version's track sort carries over to the table.
                assertEquals(
                    TrackTableOptions(sort = TrackColumn.OriginalDate, descending = true),
                    preferences.trackTable.first(),
                )
                assertEquals(AlbumSortOption.Name to SortOrder.Ascending, preferences.albumSort.selection.first())
                assertEquals(ArtistSortOption.Name to SortOrder.Ascending, preferences.artistSort.selection.first())
                assertEquals(GenreSortOption.Name to SortOrder.Ascending, preferences.genreSort.selection.first())
                assertEquals(ComposerSortOption.Name to SortOrder.Ascending, preferences.composerSort.selection.first())

                preferences.updateTrackTable { it.cycle(TrackColumn.Year).cycle(TrackColumn.Year).toggleColumn(TrackColumn.Genre) }
                preferences.updateAlbumTable { it.toggleColumn(AlbumColumn.DateAdded).resize(AlbumColumn.Title, 240f) }
                preferences.albumSort.setOption(AlbumSortOption.Year)
                preferences.artistSort.setOption(ArtistSortOption.DateAdded)
                preferences.artistSort.toggleOrder()
                preferences.genreSort.setOption(GenreSortOption.DateAdded)
                preferences.composerSort.setOption(ComposerSortOption.DateAdded)
                preferences.composerSort.toggleOrder()
            } finally {
                firstScope.coroutineContext.job.cancelAndJoin()
            }

            val secondScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val reopened = LibraryDisplayPreferences(PreferenceDataStoreFactory.create(scope = secondScope) { file })
                val tracks = reopened.trackTable.first()
                assertEquals(TrackColumn.Year, tracks.sort)
                assertEquals(true, tracks.descending)
                assertEquals(true, TrackColumn.Genre in tracks.visible)
                assertEquals(true, AlbumColumn.DateAdded in reopened.albumTable.first().visible)
                assertEquals(240f, reopened.albumTable.first().widths[AlbumColumn.Title])
                assertEquals(AlbumSortOption.Year to SortOrder.Ascending, reopened.albumSort.selection.first())
                assertEquals(ArtistSortOption.DateAdded to SortOrder.Descending, reopened.artistSort.selection.first())
                assertEquals(GenreSortOption.DateAdded to SortOrder.Ascending, reopened.genreSort.selection.first())
                assertEquals(ComposerSortOption.DateAdded to SortOrder.Descending, reopened.composerSort.selection.first())
                assertEquals(AlbumLayoutMode.Grid, reopened.layoutMode.first())
            } finally {
                secondScope.coroutineContext.job.cancelAndJoin()
            }
        }
}
