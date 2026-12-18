package com.amwolfstein.sistrum.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.domain.ArtworkSize
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.model.LibraryAlbum
import com.amwolfstein.sistrum.library.model.LibraryArtist
import com.amwolfstein.sistrum.library.model.LibraryComposer
import com.amwolfstein.sistrum.library.model.LibraryPlaylist
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.library.scan.LibraryPhase
import com.amwolfstein.sistrum.library.scan.LibrarySnapshot
import com.amwolfstein.sistrum.library.search.LocalSearchResults
import com.amwolfstein.sistrum.library.search.PlaylistPreviewProvider
import com.amwolfstein.sistrum.library.search.SearchProvider
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class LibrarySearchUiState(
    val query: String = "",
    /** The committed query whose rows are in this state; null while a new request runs. */
    val resultsQuery: String? = null,
    val isLoaded: Boolean = true,
    val loading: Boolean = false,
    val failed: Boolean = false,
    val tracks: List<LibraryTrack> = emptyList(),
    val albums: List<LibraryAlbum> = emptyList(),
    val artists: List<LibraryArtist> = emptyList(),
    val playlists: List<LibraryPlaylist> = emptyList(),
    val composers: List<LibraryComposer> = emptyList(),
)

/**
 * Local search screen. Requests are versioned and cancelled on every input;
 * a result is published only for the query that produced it. Library, playlist
 * and favorite changes refresh the visible query, like the desktop SearchView.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class LibrarySearchViewModel(
    private val searchService: SearchProvider,
    private val library: LocalLibraryRepository,
    private val playlistPreviews: PlaylistPreviewProvider,
    private val artwork: DiskArtworkCache,
    libraryUpdates: StateFlow<LibrarySnapshot>,
    playlistChanges: Flow<Unit> = MutableStateFlow(Unit),
    favoriteChanges: Flow<Unit> = MutableStateFlow(Unit),
) : ViewModel() {
    class Factory(
        private val searchService: SearchProvider,
        private val library: LocalLibraryRepository,
        private val playlistPreviews: PlaylistPreviewProvider,
        private val artwork: DiskArtworkCache,
        private val libraryUpdates: StateFlow<LibrarySnapshot>,
        private val playlistChanges: Flow<Unit> = MutableStateFlow(Unit),
        private val favoriteChanges: Flow<Unit> = MutableStateFlow(Unit),
    ) : androidx.lifecycle.ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            LibrarySearchViewModel(
                searchService,
                library,
                playlistPreviews,
                artwork,
                libraryUpdates,
                playlistChanges,
                favoriteChanges,
            ) as T
    }

    private val _uiState = MutableStateFlow(LibrarySearchUiState(isLoaded = false))
    val uiState: StateFlow<LibrarySearchUiState> = _uiState.asStateFlow()

    private var requestJob: Job? = null
    private var version = 0L

    init {
        viewModelScope.launch {
            merge(
                libraryUpdates
                    .filter { !it.busy && it.phase == LibraryPhase.Complete }
                    .map { Unit },
                playlistChanges,
                favoriteChanges,
            ).collect { refresh() }
        }
    }

    fun setQuery(value: String) {
        val trimmed = value.trim()
        _uiState.update {
            it.copy(
                query = value,
                resultsQuery = if (trimmed.isEmpty()) null else it.resultsQuery,
                loading = trimmed.isNotEmpty(),
                failed = false,
                tracks = if (trimmed.isEmpty()) emptyList() else it.tracks,
                albums = if (trimmed.isEmpty()) emptyList() else it.albums,
                artists = if (trimmed.isEmpty()) emptyList() else it.artists,
                playlists = if (trimmed.isEmpty()) emptyList() else it.playlists,
                composers = if (trimmed.isEmpty()) emptyList() else it.composers,
            )
        }
        requestJob?.cancel()
        val current = ++version
        if (trimmed.isEmpty()) {
            requestJob = null
            _uiState.update { it.copy(isLoaded = true, loading = false, failed = false, resultsQuery = null) }
            return
        }
        // Keep the previous rows visible only with their own resultsQuery; a
        // new request never relabels them with the new input.
        _uiState.update {
            it.copy(
                resultsQuery = null,
                tracks = emptyList(),
                albums = emptyList(),
                artists = emptyList(),
                playlists = emptyList(),
                composers = emptyList(),
            )
        }
        requestJob =
            viewModelScope.launch {
                delay(LibrarySearchDebounceMs)
                runSearch(trimmed, current)
            }
    }

    fun retry() {
        val text = _uiState.value.query.trim()
        if (text.isEmpty()) return
        requestJob?.cancel()
        val current = ++version
        _uiState.update { it.copy(loading = true, failed = false) }
        requestJob = viewModelScope.launch { runSearch(text, current) }
    }

    fun clear() = setQuery("")

    /**
     * Loads an album's tracks only when a search menu action needs them.
     * Album order is the desktop disc/track order, never the match order.
     */
    fun loadAlbumTracks(
        albumId: String,
        onLoaded: (List<Track>) -> Unit,
    ) {
        viewModelScope.launch {
            val tracks =
                withContext(Dispatchers.IO) {
                    runCatching { library.albumPlaybackTracks(albumId) }.getOrDefault(emptyList())
                }
            if (tracks.isNotEmpty()) onLoaded(tracks)
        }
    }

    private fun refresh() {
        val text = _uiState.value.query.trim()
        if (text.isEmpty()) return
        requestJob?.cancel()
        val current = ++version
        requestJob = viewModelScope.launch { runSearch(text, current) }
    }

    private suspend fun runSearch(
        text: String,
        request: Long,
    ) {
        try {
            val results = searchService.search(text)
            if (request != version || _uiState.value.query.trim() != text) return
            publish(text, results)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            if (request != version || _uiState.value.query.trim() != text) return
            _uiState.update {
                it.copy(
                    isLoaded = true,
                    loading = false,
                    failed = true,
                    resultsQuery = null,
                    tracks = emptyList(),
                    albums = emptyList(),
                    artists = emptyList(),
                    playlists = emptyList(),
                    composers = emptyList(),
                )
            }
        }
    }

    private suspend fun publish(
        text: String,
        results: LocalSearchResults,
    ) {
        // Artwork file checks and playlist preview evaluation touch the disk, so
        // they stay off the UI thread. Albums are not expanded here: their
        // tracks are loaded by [loadAlbumTracks] when a menu action asks for them.
        val payload =
            withContext(Dispatchers.IO) {
                val tracks = results.tracks.map { it.toLibraryTrack(artworkPath(it.artworkKey)) }
                val albums = results.albums.map { album -> album.toLibraryAlbum(artworkPath(album.artworkKey)) }
                val artists = results.artists.map { artist -> artist.toLibraryArtist() }
                val composers = results.composers.map { composer -> composer.toLibraryComposer() }
                val playlists =
                    results.playlists.map { playlist ->
                        val preview =
                            runCatching {
                                playlistPreviews.previewTracks(playlist.id, PlaylistPreviewLimit)
                            }.getOrDefault(emptyList())
                        playlist.toLibraryPlaylist(
                            trackIds = preview.map { it.id },
                            artworkPath = artworkPath(playlist.artworkKey),
                            artworkPaths = preview.mapNotNull { artworkPath(it.artworkKey) },
                        )
                    }
                SearchPayload(tracks, albums, artists, playlists, composers)
            }
        _uiState.update {
            it.copy(
                isLoaded = true,
                loading = false,
                failed = false,
                resultsQuery = text,
                tracks = payload.tracks,
                albums = payload.albums,
                artists = payload.artists,
                playlists = payload.playlists,
                composers = payload.composers,
            )
        }
    }

    private fun artworkPath(key: String?): String? {
        if (key.isNullOrBlank()) return null
        return artwork.artworkFile(key, ArtworkSize.Medium)?.absolutePath ?: artwork.artworkFile(key)?.absolutePath
    }

    private data class SearchPayload(
        val tracks: List<LibraryTrack>,
        val albums: List<LibraryAlbum>,
        val artists: List<LibraryArtist>,
        val playlists: List<LibraryPlaylist>,
        val composers: List<LibraryComposer>,
    )

    private companion object {
        const val PlaylistPreviewLimit = 4
    }
}

/** Kept for the browser filters, which search their already-loaded rows in memory. */
internal const val LibrarySearchDebounceMs = 200L

@OptIn(FlowPreview::class)
internal fun Flow<String>.debouncedLibrarySearchQuery(): Flow<String> =
    debounce { query ->
        if (query.isBlank()) 0L else LibrarySearchDebounceMs
    }
