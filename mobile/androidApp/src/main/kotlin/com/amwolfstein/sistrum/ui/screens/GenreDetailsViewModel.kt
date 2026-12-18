package com.amwolfstein.sistrum.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.library.model.LibraryAlbum
import com.amwolfstein.sistrum.library.model.LibraryGenre
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.library.model.metadataObject
import com.amwolfstein.sistrum.player.PlaybackController
import com.amwolfstein.sistrum.player.PlaybackRequest
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class GenreDetailsUiState(
    val genre: LibraryGenre? = null,
    val albums: List<LibraryAlbum> = emptyList(),
    val tracks: List<LibraryTrack> = emptyList(),
    /** Tracks with no album row; they close [tracks] and get their own rows. */
    val albumlessTracks: List<LibraryTrack> = emptyList(),
    internal val allGenres: List<LibraryGenre> = emptyList(),
    internal val allAlbums: List<LibraryAlbum> = emptyList(),
)

internal class GenreDetailsViewModel(
    private val local: LocalDetailSnapshots,
    private val playbackController: PlaybackController,
) : ViewModel() {
    class Factory(
        private val local: LocalDetailSnapshots,
        private val playback: PlaybackController,
    ) : androidx.lifecycle.ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = GenreDetailsViewModel(local, playback) as T
    }

    val uiState: StateFlow<GenreDetailsUiState> =
        local.state
            .map { snapshot ->
                GenreDetailsUiState(
                    tracks = snapshot?.tracks.orEmpty(),
                    allGenres = snapshot?.genres.orEmpty(),
                    allAlbums = snapshot?.albums.orEmpty(),
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GenreDetailsUiState())

    fun play(
        genreId: String,
        shuffle: Boolean,
    ) {
        val tracks = genreDetailsUiStateFor(uiState.value, genreId).tracks
        if (tracks.isNotEmpty()) {
            val request = PlaybackRequest(tracks.map { it.id }, 0)
            if (shuffle) playbackController.shuffle(request) else playbackController.play(request)
        }
    }

    fun playTrack(
        genreId: String,
        trackId: String,
    ) {
        val page = genreDetailsUiStateFor(uiState.value, genreId)
        albumGroupRequest(page.tracks, page.albumlessTracks, trackId)?.let(playbackController::play)
    }

    /** For the browser menus: read when asked, as the detail page may never have loaded. */
    suspend fun orderedTrackIds(genreId: String): List<String> = local.genreTrackIds(genreId)
}

internal fun genreDetailsUiStateFor(
    state: GenreDetailsUiState,
    genreId: String,
): GenreDetailsUiState {
    val genre = state.allGenres.firstOrNull { it.id == genreId }
    val genreTracks = state.tracks.filter { genreId in it.genreIds() }
    val albumIds = genreTracks.mapNotNullTo(mutableSetOf()) { it.albumKey() }
    val page = groupedEntityPage(genreTracks, state.allAlbums.filter { it.id in albumIds })
    return GenreDetailsUiState(genre = genre, albums = page.albums, tracks = page.tracks, albumlessTracks = page.albumlessTracks)
}

private fun LibraryTrack.genreIds(): Set<String> {
    val root = metadataObject() ?: return emptySet()
    return (root["genres"] as? JsonArray)
        .orEmpty()
        .mapNotNull { genre ->
            (genre as? JsonObject)
                ?.get("id")
                ?.let { it as? JsonPrimitive }
                ?.content
                ?.takeIf(String::isNotBlank)
        }.toSet()
}
