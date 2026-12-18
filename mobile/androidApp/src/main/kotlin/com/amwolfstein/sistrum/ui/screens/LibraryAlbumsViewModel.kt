package com.amwolfstein.sistrum.ui.screens

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.model.LibraryAlbum
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.player.MaxCommandTracks
import com.amwolfstein.sistrum.player.PlaybackController
import com.amwolfstein.sistrum.ui.libraryAlphabeticalComparator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AlbumSortOption(
    @StringRes val labelRes: Int,
) {
    Name(R.string.sort_name),
    Artist(R.string.sort_artist),
    Year(R.string.track_info_year),
    DateAdded(R.string.sort_date_added),
}

enum class AlbumLayoutMode(
    val storageValue: String,
) {
    List("list"),
    Grid("grid"),
    ;

    companion object {
        fun fromStorage(value: String?): AlbumLayoutMode = entries.firstOrNull { it.storageValue == value } ?: List
    }
}

data class LibraryAlbumsUiState(
    val isLoaded: Boolean = true,
    val albums: List<LibraryAlbum> = emptyList(),
    internal val tracks: List<LibraryTrack> = emptyList(),
    val filterQuery: String = "",
    val sortOption: AlbumSortOption = AlbumSortOption.Name,
    val sortOrder: SortOrder = SortOrder.Ascending,
    val layoutMode: AlbumLayoutMode = AlbumLayoutMode.List,
    val table: AlbumTableOptions = AlbumTableOptions(),
    val failed: Boolean = false,
)

internal class LibraryAlbumsViewModel(
    private val local: LocalDetailSnapshots,
    private val playbackController: PlaybackController,
    private val displayPreferences: LibraryDisplayPreferences,
) : ViewModel() {
    class Factory(
        private val local: LocalDetailSnapshots,
        private val playbackController: PlaybackController,
        private val displayPreferences: LibraryDisplayPreferences,
    ) : androidx.lifecycle.ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            LibraryAlbumsViewModel(local, playbackController, displayPreferences) as T
    }

    private val filterQueryFlow = MutableStateFlow("")

    private val sortedAlbumsState =
        combine(
            local.state,
            displayPreferences.albumSort.selection,
            filterQueryFlow,
            filterQueryFlow.debouncedLibrarySearchQuery(),
        ) { snapshot, (option, order), query, applied ->
            LibraryAlbumsUiState(
                isLoaded = snapshot != null,
                albums =
                    sortAlbums(
                        snapshot?.albums.orEmpty().filter { matchesLibraryTextFilter(applied, it.title, it.artist) },
                        option,
                        order,
                    ),
                tracks = snapshot?.tracks.orEmpty(),
                filterQuery = query,
                sortOption = option,
                sortOrder = order,
                failed = snapshot?.failed == true,
            )
        }

    val uiState: StateFlow<LibraryAlbumsUiState> =
        combine(
            sortedAlbumsState,
            displayPreferences.layoutMode,
            displayPreferences.albumTable,
        ) { state, layoutMode, table ->
            state.copy(layoutMode = layoutMode, table = table)
        }.flowOn(Dispatchers.Default).stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = LibraryAlbumsUiState(isLoaded = false),
        )

    fun retry() = local.retry()

    fun setSortOption(option: AlbumSortOption) {
        viewModelScope.launch { displayPreferences.albumSort.setOption(option) }
    }

    /** List header tap. */
    fun sortByColumn(column: AlbumColumn) {
        viewModelScope.launch { displayPreferences.albumSort.select(column.sortOption) }
    }

    fun toggleColumn(column: AlbumColumn) {
        viewModelScope.launch { displayPreferences.updateAlbumTable { it.toggleColumn(column) } }
    }

    fun resizeColumn(
        column: AlbumColumn,
        width: Float,
    ) {
        viewModelScope.launch { displayPreferences.updateAlbumTable { it.resize(column, width) } }
    }

    fun toggleCompact() {
        viewModelScope.launch { displayPreferences.updateAlbumTable { it.copy(compact = !it.compact) } }
    }

    fun setFilterQuery(query: String) {
        filterQueryFlow.value = query
    }

    fun toggleSortOrder() {
        viewModelScope.launch { displayPreferences.albumSort.toggleOrder() }
    }

    fun setLayoutMode(layoutMode: AlbumLayoutMode) {
        viewModelScope.launch { displayPreferences.setLayoutMode(layoutMode) }
    }

    private var playAllJob: Job? = null

    fun playAll(shuffle: Boolean) {
        val state = uiState.value
        playAllJob?.cancel()
        playAllJob =
            viewModelScope.launch {
                // A large library is grouped and sorted off the UI thread.
                val request =
                    withContext(Dispatchers.Default) {
                        // Only the transport limit applies here; the service cuts to the queue setting.
                        collectionPlaybackRequestFor(albumCollectionTrackIdsFor(state), shuffle, maxSize = MaxCommandTracks)
                    } ?: return@launch
                if (shuffle) playbackController.shuffle(request) else playbackController.play(request)
            }
    }
}

/** The visible albums in their order, each in album order; one pass over the tracks. */
internal fun albumCollectionTrackIdsFor(state: LibraryAlbumsUiState): List<String> {
    val byAlbum = state.tracks.groupBy { it.albumKey() }
    return state.albums.flatMap { album -> byAlbum[album.id].orEmpty().sortedWith(albumTrackOrder).map { it.id } }
}

internal fun sortAlbums(
    albums: List<LibraryAlbum>,
    option: AlbumSortOption,
    order: SortOrder,
): List<LibraryAlbum> {
    val primary =
        when (option) {
            AlbumSortOption.Name -> compareBy<LibraryAlbum, String>(libraryAlphabeticalComparator) { it.sortTitle }
            AlbumSortOption.Artist -> compareBy<LibraryAlbum, String>(libraryAlphabeticalComparator) { it.sortArtist }
            AlbumSortOption.Year -> compareBy<LibraryAlbum> { it.year }
            AlbumSortOption.DateAdded -> compareBy<LibraryAlbum> { it.createdAt }
        }
    // Desktop: ties stay in title order, also when the column is descending.
    return albums.sortedWith(
        (if (order == SortOrder.Descending) primary.reversed() else primary)
            .thenBy(libraryAlphabeticalComparator) { it.sortTitle }
            .thenBy { it.id },
    )
}
