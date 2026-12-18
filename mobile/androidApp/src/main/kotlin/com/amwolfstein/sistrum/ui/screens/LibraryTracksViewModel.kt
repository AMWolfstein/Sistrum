package com.amwolfstein.sistrum.ui.screens

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.player.MaxCommandTracks
import com.amwolfstein.sistrum.player.MaxPlaybackQueueSize
import com.amwolfstein.sistrum.player.PlaybackController
import com.amwolfstein.sistrum.player.PlaybackLogTag
import com.amwolfstein.sistrum.player.PlaybackRequest
import com.amwolfstein.sistrum.ui.libraryAlphabeticalComparator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import kotlin.random.Random
import com.amwolfstein.sistrum.logging.SistrumLog as Log

enum class TrackSortOption(
    @StringRes val labelRes: Int,
) {
    Name(R.string.sort_name),
    Artist(R.string.sort_artist),
    Duration(R.string.track_info_duration),
    Album(R.string.sort_album),
    Year(R.string.track_info_year),
    ReleaseDate(R.string.sort_release_date),
    OriginalDate(R.string.sort_original_date),
    PlayCount(R.string.sort_play_count),
    DiscNumber(R.string.sort_disc_number),
    TrackNumber(R.string.sort_track_number),
    AlbumArtist(R.string.sort_album_artist),
    Composer(R.string.track_info_composer),
    DateAdded(R.string.sort_date_added),
}

enum class SortOrder {
    Ascending,
    Descending,
}

data class LibraryTracksUiState(
    val isLoaded: Boolean = true,
    val tracks: List<LibraryTrack> = emptyList(),
    val filterQuery: String = "",
    val sortOption: TrackSortOption = TrackSortOption.Name,
    val sortOrder: SortOrder = SortOrder.Ascending,
    val table: TrackTableOptions = TrackTableOptions(),
)

data class HomeUiState(
    val isLoaded: Boolean = false,
    val keepListeningTracks: List<LibraryTrack> = emptyList(),
    val mostPlayedTracks: List<LibraryTrack> = emptyList(),
    val forgottenTracks: List<LibraryTrack> = emptyList(),
    val failed: Boolean = false,
)

internal class LibraryTracksViewModel(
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
            LibraryTracksViewModel(local, playbackController, displayPreferences) as T
    }

    private val filterQueryFlow = MutableStateFlow("")

    val homeUiState: StateFlow<HomeUiState> =
        local.state
            .map { snapshot ->
                HomeUiState(
                    isLoaded = snapshot != null,
                    keepListeningTracks = snapshot?.recentlyPlayed.orEmpty(),
                    mostPlayedTracks = snapshot?.mostListened.orEmpty(),
                    forgottenTracks = snapshot?.leastListened.orEmpty(),
                    failed = snapshot?.failed == true,
                )
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = HomeUiState(),
            )

    val uiState: StateFlow<LibraryTracksUiState> =
        combine(
            local.state,
            displayPreferences.trackSort.selection,
            filterQueryFlow,
            displayPreferences.trackTable,
        ) { snapshot, (option, order), query, table ->
            val rawTracks = snapshot?.tracks.orEmpty()
            val sorted =
                sortTracks(
                    rawTracks.filter { matchesVisibleTrackTextFilter(query, it) },
                    option,
                    order,
                )
            LibraryTracksUiState(
                isLoaded = snapshot != null,
                tracks = sorted,
                filterQuery = query,
                sortOption = option,
                sortOrder = order,
                table = table,
            )
        }.flowOn(Dispatchers.Default).stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = LibraryTracksUiState(isLoaded = false),
        )

    fun setSortOption(option: TrackSortOption) {
        viewModelScope.launch { displayPreferences.trackSort.setOption(option) }
    }

    fun toggleSortOrder() {
        viewModelScope.launch { displayPreferences.trackSort.toggleOrder() }
    }

    fun sortByColumn(column: TrackColumn) = updateTable { it.cycle(column) }

    fun toggleColumn(column: TrackColumn) = updateTable { it.toggleColumn(column) }

    fun resizeColumn(
        column: TrackColumn,
        width: Float,
    ) = updateTable { it.resize(column, width) }

    fun moveColumn(
        source: TrackColumn,
        target: TrackColumn,
    ) = updateTable { it.move(source, target) }

    fun toggleCompact() = updateTable { it.copy(compact = !it.compact) }

    fun retry() = local.retry()

    private fun updateTable(change: (TrackTableOptions) -> TrackTableOptions) {
        viewModelScope.launch { displayPreferences.updateTrackTable(change) }
    }

    fun setFilterQuery(query: String) {
        filterQueryFlow.value = query
    }

    fun playTrack(trackId: String) {
        playFromQueue(trackId, uiState.value.tracks, "Track row")
    }

    fun playHomeTrack(
        tracks: List<LibraryTrack>,
        trackId: String,
    ) {
        playFromQueue(trackId, tracks, "Home track")
    }

    fun playAll(shuffle: Boolean) {
        // Only the transport limit applies here; the service cuts to the queue setting.
        collectionPlaybackRequestFor(uiState.value.tracks.map { it.id }, shuffle, maxSize = MaxCommandTracks)?.let { request ->
            if (shuffle) playbackController.shuffle(request) else playbackController.play(request)
        }
    }

    private fun playFromQueue(
        trackId: String,
        queueTracks: List<LibraryTrack>,
        source: String,
    ) {
        playbackRequestFor(queueTracks, trackId)?.let { request ->
            Log.d(PlaybackLogTag, "$source clicked id=$trackId queueSize=${request.trackIds.size} startIndex=${request.startIndex}")
            playbackController.play(request)
        } ?: Log.w(PlaybackLogTag, "$source click ignored: id=$trackId is not in its visible queue")
    }
}

/** Keeps track search aligned with the title and artist labels rendered in each row. */
internal fun matchesVisibleTrackTextFilter(
    query: String,
    track: LibraryTrack,
): Boolean = matchesLibraryTextFilter(query, track.title, track.artists)

internal fun playbackRequestFor(
    tracks: List<LibraryTrack>,
    trackId: String,
): PlaybackRequest? {
    val startIndex = tracks.indexOfFirst { it.id == trackId }
    return startIndex.takeIf { it >= 0 }?.let { PlaybackRequest(tracks.map { track -> track.id }, it) }
}

/** Bounds a collection action before it crosses the Android service Intent boundary. */
internal fun collectionPlaybackRequestFor(
    trackIds: List<String>,
    shuffle: Boolean,
    random: Random = Random.Default,
    maxSize: Int = MaxPlaybackQueueSize,
): PlaybackRequest? {
    val distinctIds = trackIds.distinct()
    val selected =
        if (shuffle) {
            distinctIds.shuffled(random).take(maxSize)
        } else {
            distinctIds.take(maxSize)
        }
    return selected.takeIf(List<String>::isNotEmpty)?.let(::PlaybackRequest)
}

internal fun sortTracks(
    tracks: List<LibraryTrack>,
    option: TrackSortOption,
    order: SortOrder,
): List<LibraryTrack> {
    val comparator =
        when (option) {
            TrackSortOption.Name -> {
                compareBy<LibraryTrack, String>(libraryAlphabeticalComparator) { it.sortTitle.ifBlank { it.title } }
            }

            TrackSortOption.Artist -> {
                compareBy<LibraryTrack, String>(libraryAlphabeticalComparator) { it.sortArtists }
            }

            TrackSortOption.Duration -> {
                compareBy<LibraryTrack> { it.duration }
            }

            TrackSortOption.Album -> {
                compareBy<LibraryTrack, String>(libraryAlphabeticalComparator) {
                    it.albumSortTitle.ifBlank { it.album }
                }
            }

            TrackSortOption.Year -> {
                return sortTracksByDate(tracks, order) { it.yearForSorting.takeIf { year -> year > 0 } }
            }

            TrackSortOption.ReleaseDate -> {
                return sortTracksByDate(tracks, order, LibraryTrack::releaseDateForSorting)
            }

            TrackSortOption.OriginalDate -> {
                return sortTracksByDate(tracks, order, LibraryTrack::originalDateForSorting)
            }

            TrackSortOption.PlayCount -> {
                compareBy<LibraryTrack> { it.playCount }
            }

            TrackSortOption.DiscNumber -> {
                compareBy<LibraryTrack> { it.discNumber }
            }

            TrackSortOption.TrackNumber -> {
                compareBy<LibraryTrack> { it.trackNumber }
            }

            TrackSortOption.AlbumArtist -> {
                compareBy<LibraryTrack, String>(libraryAlphabeticalComparator) { it.rawAlbumArtistNames }
            }

            TrackSortOption.Composer -> {
                compareBy<LibraryTrack, String>(libraryAlphabeticalComparator) { it.rawComposerNames }
            }

            TrackSortOption.DateAdded -> {
                compareBy<LibraryTrack> { it.createdAt }
            }
        }
    // Desktop's sort is stable: equal values keep the library order either way.
    return tracks.sortedWith(if (order == SortOrder.Descending) comparator.reversed() else comparator)
}

private fun <T : Comparable<T>> sortTracksByDate(
    tracks: List<LibraryTrack>,
    order: SortOrder,
    date: (LibraryTrack) -> T?,
): List<LibraryTrack> {
    val (known, unknown) = tracks.partition { date(it) != null }
    val byDate = compareBy<LibraryTrack> { date(it) }
    val knownSorted = known.sortedWith(if (order == SortOrder.Descending) byDate.reversed() else byDate)
    val addedAt =
        unknown.associate { track ->
            track.id to runCatching { Instant.parse(track.createdAt) }.getOrNull()
        }
    val unknownSorted =
        unknown.sortedWith(
            compareByDescending<LibraryTrack> { addedAt[it.id] }
                .thenBy(libraryAlphabeticalComparator) { it.sortTitle.ifBlank { it.title } }
                .thenBy { it.id },
        )
    return if (order == SortOrder.Descending) knownSorted + unknownSorted else unknownSorted + knownSorted
}
