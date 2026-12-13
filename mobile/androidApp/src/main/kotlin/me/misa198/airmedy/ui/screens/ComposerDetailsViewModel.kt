package me.misa198.airmedy.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.misa198.airmedy.player.PlaybackController
import me.misa198.airmedy.player.PlaybackRequest
import me.misa198.airmedy.sync.AndroidLibrarySyncStore
import me.misa198.airmedy.sync.LibraryAlbum
import me.misa198.airmedy.sync.LibraryComposer
import me.misa198.airmedy.sync.LibraryTrack
import me.misa198.airmedy.sync.metadataObject
import me.misa198.airmedy.ui.libraryAlphabeticalComparator

data class ComposerDetailsUiState(
    val composer: LibraryComposer? = null,
    val albums: List<LibraryAlbum> = emptyList(),
    val tracks: List<LibraryTrack> = emptyList(),
    /** Tracks with no album row; they close [tracks] and get their own rows. */
    val albumlessTracks: List<LibraryTrack> = emptyList(),
    internal val allComposers: List<LibraryComposer> = emptyList(),
    internal val allAlbums: List<LibraryAlbum> = emptyList(),
    /** Native rows for a local composer; when present they replace the mirror copy. */
    internal val localComposers: List<LibraryComposer> = emptyList(),
    internal val localTracks: List<LibraryTrack> = emptyList(),
)

internal class ComposerDetailsViewModel(
    syncStore: AndroidLibrarySyncStore,
    private val playbackController: PlaybackController,
    local: LocalDetailSnapshots? = null,
) : ViewModel() {
    class Factory(
        private val store: AndroidLibrarySyncStore,
        private val playback: PlaybackController,
        private val local: LocalDetailSnapshots? = null,
    ) : androidx.lifecycle.ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            ComposerDetailsViewModel(store, playback, local) as T
    }

    val uiState: StateFlow<ComposerDetailsUiState> = combine(
        syncStore.composers,
        syncStore.albums.onStart { emit(emptyList()) },
        syncStore.tracks.onStart { emit(emptyList()) },
        local?.state ?: flowOf(null),
    ) { composers, albums, tracks, snapshot ->
        val localTracks = snapshot?.tracks.orEmpty()
        val localComposers = snapshot?.composers.orEmpty()
        ComposerDetailsUiState(
            tracks = mergeById(localTracks, tracks, LibraryTrack::id),
            allComposers = mergeById(localComposers, composers, LibraryComposer::id),
            allAlbums = mergeById(snapshot?.albums.orEmpty(), albums, LibraryAlbum::id),
            localTracks = localTracks,
            localComposers = localComposers,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ComposerDetailsUiState())

    fun play(composerId: String, shuffle: Boolean) {
        val tracks = composerDetailsUiStateFor(uiState.value, composerId).tracks
        if (tracks.isNotEmpty()) {
            val request = PlaybackRequest(tracks.map { it.id }, 0)
            if (shuffle) playbackController.shuffle(request) else playbackController.play(request)
        }
    }

    fun playTrack(composerId: String, trackId: String) {
        val tracks = composerDetailsUiStateFor(uiState.value, composerId).tracks
        albumPlaybackRequestFor(tracks, trackId)?.let(playbackController::play)
    }

    fun orderedTrackIds(composerId: String): List<String> =
        composerDetailsUiStateFor(uiState.value, composerId).tracks.map(LibraryTrack::id)
}

internal fun composerDetailsUiStateFor(
    state: ComposerDetailsUiState,
    composerId: String,
): ComposerDetailsUiState {
    val composer = state.allComposers.firstOrNull { it.id == composerId }
    val local = state.localComposers.any { it.id == composerId }
    val composerTracks = (if (local) state.localTracks else state.tracks).filter { composerId in it.composerIds() }
    val tracksByAlbumId = composerTracks.groupBy { it.composerAlbumIdentifier() }
    val albums = state.allAlbums
        .filter { it.id in tracksByAlbumId }
        .sortedWith(
            compareBy<LibraryAlbum, String>(libraryAlphabeticalComparator) { it.sortTitle }
                .thenBy(libraryAlphabeticalComparator) { it.sortArtist }
                .thenBy { it.id },
        )
    val albumIds = albums.mapTo(mutableSetOf()) { it.id }
    val albumless = composerTracks.filter { it.composerAlbumIdentifier() !in albumIds }.sortedWith(albumlessTrackComparator)
    val tracks = albums.flatMap { album ->
        tracksByAlbumId[album.id].orEmpty().sortedWith(composerAlbumTrackComparator)
    } + albumless
    return ComposerDetailsUiState(composer = composer, albums = albums, tracks = tracks, albumlessTracks = albumless)
}

private val composerAlbumTrackComparator = compareBy<LibraryTrack> {
    if (it.discNumber > 0) it.discNumber else Int.MAX_VALUE
}.thenBy {
    if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE
}.thenBy { it.syncOrder }

private fun LibraryTrack.composerAlbumIdentifier(): String? = albumId.takeIf(String::isNotBlank)
    ?: metadataObject()?.get("album")
        ?.let { it as? JsonObject }
        ?.get("id")
        ?.let { it as? JsonPrimitive }
        ?.content
        ?.takeIf(String::isNotBlank)

private fun LibraryTrack.composerIds(): Set<String> {
    val root = metadataObject() ?: return emptySet()
    return (root["composers"] as? JsonArray).orEmpty().mapNotNull { composer ->
        (composer as? JsonObject)?.get("id")?.let { it as? JsonPrimitive }?.content?.takeIf(String::isNotBlank)
    }.toSet()
}
