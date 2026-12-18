package com.amwolfstein.sistrum.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.library.model.LibraryArtist
import com.amwolfstein.sistrum.ui.libraryAlphabeticalComparator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class ArtistSortOption {
    Name,
    DateAdded,
}

data class LibraryArtistsUiState(
    val isLoaded: Boolean = true,
    val artists: List<LibraryArtist> = emptyList(),
    val filterQuery: String = "",
    val sortOption: ArtistSortOption = ArtistSortOption.Name,
    val sortOrder: SortOrder = SortOrder.Ascending,
)

internal class LibraryArtistsViewModel(
    local: LocalDetailSnapshots,
    private val sortPreferences: LibrarySortPreferences<ArtistSortOption>,
) : ViewModel() {
    class Factory(
        private val local: LocalDetailSnapshots,
        private val sortPreferences: LibrarySortPreferences<ArtistSortOption>,
    ) : androidx.lifecycle.ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = LibraryArtistsViewModel(local, sortPreferences) as T
    }

    private val filterQueryFlow = MutableStateFlow("")
    private val appliedFilterQuery = filterQueryFlow.debouncedLibrarySearchQuery()

    val uiState: StateFlow<LibraryArtistsUiState> =
        combine(
            local.state,
            sortPreferences.selection,
            filterQueryFlow,
            appliedFilterQuery,
        ) { snapshot, (option, order), query, appliedQuery ->
            LibraryArtistsUiState(
                isLoaded = snapshot != null,
                artists = sortArtists(snapshot?.artists.orEmpty().filter { matchesLibraryTextFilter(appliedQuery, it.name) }, option, order),
                filterQuery = query,
                sortOption = option,
                sortOrder = order,
            )
        }.flowOn(Dispatchers.Default).stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = LibraryArtistsUiState(isLoaded = false),
        )

    fun setSortOption(option: ArtistSortOption) {
        viewModelScope.launch { sortPreferences.setOption(option) }
    }

    fun setFilterQuery(query: String) {
        filterQueryFlow.value = query
    }

    fun toggleSortOrder() {
        viewModelScope.launch { sortPreferences.toggleOrder() }
    }
}

internal fun sortArtists(
    artists: List<LibraryArtist>,
    option: ArtistSortOption,
    order: SortOrder,
): List<LibraryArtist> {
    val comparator =
        when (option) {
            ArtistSortOption.Name -> {
                compareBy<LibraryArtist, String>(libraryAlphabeticalComparator) { it.sortName }
                    .thenBy { it.id }
            }

            ArtistSortOption.DateAdded -> {
                compareBy<LibraryArtist> { it.createdAt }
                    .thenBy(libraryAlphabeticalComparator) { it.sortName }
                    .thenBy { it.id }
            }
        }
    val sorted = artists.sortedWith(comparator)
    return if (order == SortOrder.Descending) sorted.reversed() else sorted
}
