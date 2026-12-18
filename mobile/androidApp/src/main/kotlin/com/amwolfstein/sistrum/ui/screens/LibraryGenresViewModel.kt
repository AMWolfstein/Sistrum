package com.amwolfstein.sistrum.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.library.model.LibraryGenre
import com.amwolfstein.sistrum.ui.libraryAlphabeticalComparator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class GenreSortOption {
    Name,
    DateAdded,
}

data class LibraryGenresUiState(
    val isLoaded: Boolean = true,
    val genres: List<LibraryGenre> = emptyList(),
    val filterQuery: String = "",
    val sortOption: GenreSortOption = GenreSortOption.Name,
    val sortOrder: SortOrder = SortOrder.Ascending,
)

internal class LibraryGenresViewModel(
    local: LocalDetailSnapshots,
    private val sortPreferences: LibrarySortPreferences<GenreSortOption>,
) : ViewModel() {
    class Factory(
        private val local: LocalDetailSnapshots,
        private val sortPreferences: LibrarySortPreferences<GenreSortOption>,
    ) : androidx.lifecycle.ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = LibraryGenresViewModel(local, sortPreferences) as T
    }

    private val filterQueryFlow = MutableStateFlow("")
    private val appliedFilterQuery = filterQueryFlow.debouncedLibrarySearchQuery()

    val uiState: StateFlow<LibraryGenresUiState> =
        combine(
            local.state,
            sortPreferences.selection,
            filterQueryFlow,
            appliedFilterQuery,
        ) { snapshot, (option, order), query, appliedQuery ->
            LibraryGenresUiState(
                isLoaded = snapshot != null,
                genres = sortGenres(snapshot?.genres.orEmpty().filter { matchesLibraryTextFilter(appliedQuery, it.name) }, option, order),
                filterQuery = query,
                sortOption = option,
                sortOrder = order,
            )
        }.flowOn(Dispatchers.Default).stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = LibraryGenresUiState(isLoaded = false),
        )

    fun setSortOption(option: GenreSortOption) {
        viewModelScope.launch { sortPreferences.setOption(option) }
    }

    fun setFilterQuery(query: String) {
        filterQueryFlow.value = query
    }

    fun toggleSortOrder() {
        viewModelScope.launch { sortPreferences.toggleOrder() }
    }
}

internal fun sortGenres(
    genres: List<LibraryGenre>,
    option: GenreSortOption,
    order: SortOrder,
): List<LibraryGenre> {
    val comparator =
        when (option) {
            GenreSortOption.Name -> {
                compareBy<LibraryGenre, String>(libraryAlphabeticalComparator) { it.sortName }
                    .thenBy { it.id }
            }

            GenreSortOption.DateAdded -> {
                compareBy<LibraryGenre> { it.createdAt }
                    .thenBy(libraryAlphabeticalComparator) { it.sortName }
                    .thenBy { it.id }
            }
        }
    val sorted = genres.sortedWith(comparator)
    return if (order == SortOrder.Descending) sorted.reversed() else sorted
}
