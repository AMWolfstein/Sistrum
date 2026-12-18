package com.amwolfstein.sistrum.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.library.model.LibraryAlbum
import com.amwolfstein.sistrum.library.model.LibraryComposer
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

data class ComposerDetailsUiState(
    val composer: LibraryComposer? = null,
    val albums: List<LibraryAlbum> = emptyList(),
    val tracks: List<LibraryTrack> = emptyList(),
    /** Tracks with no album row; they close [tracks] and get their own rows. */
    val albumlessTracks: List<LibraryTrack> = emptyList(),
    internal val allComposers: List<LibraryComposer> = emptyList(),
    internal val allAlbums: List<LibraryAlbum> = emptyList(),
)

internal class ComposerDetailsViewModel(
    private val local: LocalDetailSnapshots,
    private val playbackController: PlaybackController,
) : ViewModel() {
    class Factory(
        private val local: LocalDetailSnapshots,
        private val playback: PlaybackController,
    ) : androidx.lifecycle.ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = ComposerDetailsViewModel(local, playback) as T
    }

    val uiState: StateFlow<ComposerDetailsUiState> =
        local.state
            .map { snapshot ->
                ComposerDetailsUiState(
                    tracks = snapshot?.tracks.orEmpty(),
                    allComposers = snapshot?.composers.orEmpty(),
                    allAlbums = snapshot?.albums.orEmpty(),
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ComposerDetailsUiState())

    fun play(
        composerId: String,
        shuffle: Boolean,
    ) {
        val tracks = composerDetailsUiStateFor(uiState.value, composerId).tracks
        if (tracks.isNotEmpty()) {
            val request = PlaybackRequest(tracks.map { it.id }, 0)
            if (shuffle) playbackController.shuffle(request) else playbackController.play(request)
        }
    }

    fun playTrack(
        composerId: String,
        trackId: String,
    ) {
        val page = composerDetailsUiStateFor(uiState.value, composerId)
        albumGroupRequest(page.tracks, page.albumlessTracks, trackId)?.let(playbackController::play)
    }

    /** For the browser menus: read when asked, as the detail page may never have loaded. */
    suspend fun orderedTrackIds(composerId: String): List<String> = local.composerTrackIds(composerId)
}

internal fun composerDetailsUiStateFor(
    state: ComposerDetailsUiState,
    composerId: String,
): ComposerDetailsUiState {
    val composer = state.allComposers.firstOrNull { it.id == composerId }
    val composerTracks = state.tracks.filter { composerId in it.composerIds() }
    val albumIds = composerTracks.mapNotNullTo(mutableSetOf()) { it.albumKey() }
    val page = groupedEntityPage(composerTracks, state.allAlbums.filter { it.id in albumIds })
    return ComposerDetailsUiState(composer = composer, albums = page.albums, tracks = page.tracks, albumlessTracks = page.albumlessTracks)
}

private fun LibraryTrack.composerIds(): Set<String> {
    val root = metadataObject() ?: return emptySet()
    return (root["composers"] as? JsonArray)
        .orEmpty()
        .mapNotNull { composer ->
            (composer as? JsonObject)
                ?.get("id")
                ?.let { it as? JsonPrimitive }
                ?.content
                ?.takeIf(String::isNotBlank)
        }.toSet()
}
