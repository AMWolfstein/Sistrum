package com.amwolfstein.sistrum.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.library.model.LibraryComposer
import com.amwolfstein.sistrum.ui.libraryAlphabeticalComparator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class ComposerSortOption {
    Name,
    DateAdded,
}

data class LibraryComposersUiState(
    val isLoaded: Boolean = true,
    val composers: List<LibraryComposer> = emptyList(),
    val filterQuery: String = "",
    val sortOption: ComposerSortOption = ComposerSortOption.Name,
    val sortOrder: SortOrder = SortOrder.Ascending,
)

internal class LibraryComposersViewModel(
    local: LocalDetailSnapshots,
    private val sortPreferences: LibrarySortPreferences<ComposerSortOption>,
) : ViewModel() {
    class Factory(
        private val local: LocalDetailSnapshots,
        private val sortPreferences: LibrarySortPreferences<ComposerSortOption>,
    ) : androidx.lifecycle.ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = LibraryComposersViewModel(local, sortPreferences) as T
    }

    private val filterQueryFlow = MutableStateFlow("")
    private val appliedFilterQuery = filterQueryFlow.debouncedLibrarySearchQuery()

    val uiState: StateFlow<LibraryComposersUiState> =
        combine(
            local.state,
            sortPreferences.selection,
            filterQueryFlow,
            appliedFilterQuery,
        ) { snapshot, (option, order), query, appliedQuery ->
            LibraryComposersUiState(
                isLoaded = snapshot != null,
                composers =
                    sortComposers(
                        snapshot?.composers.orEmpty().filter { matchesLibraryTextFilter(appliedQuery, it.name) },
                        option,
                        order,
                    ),
                filterQuery = query,
                sortOption = option,
                sortOrder = order,
            )
        }.flowOn(Dispatchers.Default).stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = LibraryComposersUiState(isLoaded = false),
        )

    fun setSortOption(option: ComposerSortOption) {
        viewModelScope.launch { sortPreferences.setOption(option) }
    }

    fun setFilterQuery(query: String) {
        filterQueryFlow.value = query
    }

    fun toggleSortOrder() {
        viewModelScope.launch { sortPreferences.toggleOrder() }
    }
}

internal fun sortComposers(
    composers: List<LibraryComposer>,
    option: ComposerSortOption,
    order: SortOrder,
): List<LibraryComposer> {
    val comparator =
        when (option) {
            ComposerSortOption.Name -> {
                compareBy<LibraryComposer, String>(libraryAlphabeticalComparator) { it.sortName }
                    .thenBy { it.id }
            }

            ComposerSortOption.DateAdded -> {
                compareBy<LibraryComposer> { it.createdAt }
                    .thenBy(libraryAlphabeticalComparator) { it.sortName }
                    .thenBy { it.id }
            }
        }
    val sorted = composers.sortedWith(comparator)
    return if (order == SortOrder.Descending) sorted.reversed() else sorted
}
