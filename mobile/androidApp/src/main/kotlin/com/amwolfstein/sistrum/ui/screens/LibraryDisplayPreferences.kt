package com.amwolfstein.sistrum.ui.screens

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val Context.libraryDisplayDataStore by preferencesDataStore(name = "library_albums")
private val AlbumLayoutModeKey = stringPreferencesKey("layout_mode")
private val TrackTableKey = stringPreferencesKey("track_table_options")

// The track sort saved by the previous version, before the table options existed.
private val LegacyTrackSortKey = stringPreferencesKey("track_sort_option")
private val LegacyTrackDescendingKey = booleanPreferencesKey("track_sort_descending")
private val AlbumTableKey = stringPreferencesKey("album_table_options")

internal class LibraryDisplayPreferences(
    private val store: DataStore<Preferences>,
) {
    constructor(context: Context) : this(context.applicationContext.libraryDisplayDataStore)

    val layoutMode =
        store.data
            .map { preferences ->
                AlbumLayoutMode.fromStorage(preferences[AlbumLayoutModeKey])
            }.distinctUntilChanged()

    /** Desktop `trackTable.options` and `trackTable.compact`. */
    val trackTable = store.data.map(::trackTableOf).distinctUntilChanged()
    val albumTable = store.data.map { AlbumTableOptions.decode(it[AlbumTableKey]) }.distinctUntilChanged()
    val trackSort = LibrarySortPreferences(store, "track", TrackSortOption.entries, TrackSortOption.Name)
    val albumSort = LibrarySortPreferences(store, "album", AlbumSortOption.entries, AlbumSortOption.Name)
    val artistSort = LibrarySortPreferences(store, "artist", ArtistSortOption.entries, ArtistSortOption.Name)
    val genreSort = LibrarySortPreferences(store, "genre", GenreSortOption.entries, GenreSortOption.Name)
    val composerSort = LibrarySortPreferences(store, "composer", ComposerSortOption.entries, ComposerSortOption.Name)

    suspend fun updateTrackTable(change: (TrackTableOptions) -> TrackTableOptions) {
        store.edit { it[TrackTableKey] = change(trackTableOf(it)).encode() }
    }

    suspend fun updateAlbumTable(change: (AlbumTableOptions) -> AlbumTableOptions) {
        store.edit { it[AlbumTableKey] = change(AlbumTableOptions.decode(it[AlbumTableKey])).encode() }
    }

    /**
     * The previous sort counts only until the table options are first saved, so
     * a later Clear Sort is never undone by it.
     */
    private fun trackTableOf(preferences: Preferences): TrackTableOptions {
        preferences[TrackTableKey]?.let { return TrackTableOptions.decode(it) }
        val option = preferences[LegacyTrackSortKey]
        val descending = preferences[LegacyTrackDescendingKey]
        if (option == null && descending == null) return TrackTableOptions()
        val column = TrackColumn.entries.firstOrNull { it.sortOption?.name == option } ?: TrackColumn.Title
        return TrackTableOptions(sort = column, descending = descending == true)
    }

    suspend fun setLayoutMode(layoutMode: AlbumLayoutMode) {
        store.edit { it[AlbumLayoutModeKey] = layoutMode.storageValue }
    }
}

internal class LibrarySortPreferences<T : Enum<T>>(
    private val store: DataStore<Preferences>,
    section: String,
    options: List<T>,
    private val defaultOption: T,
) {
    private val optionKey = stringPreferencesKey("${section}_sort_option")
    private val descendingKey = booleanPreferencesKey("${section}_sort_descending")

    val selection =
        store.data
            .map { preferences ->
                val option = options.firstOrNull { it.name == preferences[optionKey] } ?: defaultOption
                val order = if (preferences[descendingKey] == true) SortOrder.Descending else SortOrder.Ascending
                option to order
            }.distinctUntilChanged()

    suspend fun setOption(option: T) {
        store.edit { it[optionKey] = option.name }
    }

    /** A header tap: the same column flips the direction, another one starts ascending. */
    suspend fun select(option: T) {
        store.edit {
            it[descendingKey] = (it[optionKey] ?: defaultOption.name) == option.name && it[descendingKey] != true
            it[optionKey] = option.name
        }
    }

    suspend fun toggleOrder() {
        store.edit { it[descendingKey] = it[descendingKey] != true }
    }
}
