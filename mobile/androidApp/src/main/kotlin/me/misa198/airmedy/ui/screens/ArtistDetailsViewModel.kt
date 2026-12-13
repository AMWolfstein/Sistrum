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
import me.misa198.airmedy.sync.LibraryArtist
import me.misa198.airmedy.sync.LibraryTrack
import me.misa198.airmedy.sync.metadataObject
import me.misa198.airmedy.ui.libraryAlphabeticalComparator

data class ArtistDetailsUiState(
    val artist: LibraryArtist? = null,
    val albums: List<LibraryAlbum> = emptyList(),
    val tracks: List<LibraryTrack> = emptyList(),
    /** Tracks with no album row; they close [tracks] and get their own rows. */
    val albumlessTracks: List<LibraryTrack> = emptyList(),
    internal val allArtists: List<LibraryArtist> = emptyList(),
    internal val allAlbums: List<LibraryAlbum> = emptyList(),
    /** Native rows for a local artist; when present they replace the mirror copy. */
    internal val localArtists: List<LibraryArtist> = emptyList(),
    internal val localTracks: List<LibraryTrack> = emptyList(),
    internal val localArtistTrackIds: Map<String, Set<String>> = emptyMap(),
)

internal class ArtistDetailsViewModel(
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
            ArtistDetailsViewModel(store, playback, local) as T
    }

    val uiState: StateFlow<ArtistDetailsUiState> = combine(
        syncStore.artists,
        syncStore.albums.onStart { emit(emptyList()) },
        syncStore.tracks.onStart { emit(emptyList()) },
        local?.state ?: flowOf(null),
    ) { artists, albums, tracks, snapshot ->
        val localTracks = snapshot?.tracks.orEmpty()
        val localArtists = snapshot?.artists.orEmpty()
        ArtistDetailsUiState(
            tracks = mergeById(localTracks, tracks, LibraryTrack::id),
            allArtists = mergeById(localArtists, artists, LibraryArtist::id),
            allAlbums = mergeById(snapshot?.albums.orEmpty(), albums, LibraryAlbum::id),
            localTracks = localTracks,
            localArtists = localArtists,
            localArtistTrackIds = snapshot?.artistTrackIds.orEmpty(),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ArtistDetailsUiState())

    fun play(artistId: String, shuffle: Boolean) {
        val tracks = artistDetailsUiStateFor(uiState.value, artistId).tracks
        if (tracks.isNotEmpty()) {
            val request = PlaybackRequest(tracks.map { it.id }, 0)
            if (shuffle) playbackController.shuffle(request) else playbackController.play(request)
        }
    }

    fun playTrack(artistId: String, trackId: String) {
        val tracks = artistDetailsUiStateFor(uiState.value, artistId).tracks
        albumPlaybackRequestFor(tracks, trackId)?.let(playbackController::play)
    }

    fun orderedTrackIds(artistId: String): List<String> =
        artistDetailsUiStateFor(uiState.value, artistId).tracks.map(LibraryTrack::id)
}

/** The artist whose details page is open, even when the aggregate `artist` field is empty. */
internal fun artistArtworkTarget(state: ArtistDetailsUiState, artistId: String): LibraryArtist? =
    artistDetailsUiStateFor(state, artistId).artist

/** Only a local artist row can take a manual artwork key; sync-only artists cannot be edited. */
internal fun canEditArtistArtwork(state: ArtistDetailsUiState, artistId: String): Boolean =
    artistId.isNotEmpty() && state.localArtists.any { it.id == artistId }

internal fun artistDetailsUiStateFor(
    state: ArtistDetailsUiState,
    artistId: String,
): ArtistDetailsUiState {
    val artist = state.allArtists.firstOrNull { it.id == artistId }
    val local = state.localArtists.any { it.id == artistId }
    val artistTracks = if (local) {
        val ids = state.localArtistTrackIds[artistId].orEmpty()
        state.localTracks.filter { it.id in ids }
    } else {
        state.tracks.filter { artistId in it.artistIds() }
    }
    val tracksByAlbumId = artistTracks.groupBy { it.albumIdentifier() }
    val albums = state.allAlbums
        .filter { it.id in tracksByAlbumId }
        .sortedWith(
            compareBy<LibraryAlbum, String>(libraryAlphabeticalComparator) { it.sortTitle }
                .thenBy(libraryAlphabeticalComparator) { it.sortArtist }
                .thenBy { it.id },
        )
    val albumIds = albums.mapTo(mutableSetOf()) { it.id }
    val albumless = artistTracks.filter { it.albumIdentifier() !in albumIds }.sortedWith(albumlessTrackComparator)
    val tracks = albums.flatMap { album ->
        tracksByAlbumId[album.id].orEmpty().sortedWith(albumTrackComparator)
    } + albumless
    return ArtistDetailsUiState(artist = artist, albums = albums, tracks = tracks, albumlessTracks = albumless)
}

private val albumTrackComparator = compareBy<LibraryTrack> {
    if (it.discNumber > 0) it.discNumber else Int.MAX_VALUE
}.thenBy {
    if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE
}.thenBy { it.syncOrder }

private fun LibraryTrack.albumIdentifier(): String? = albumId.takeIf(String::isNotBlank)
    ?: metadataObject()?.get("album")
        ?.let { it as? JsonObject }
        ?.get("id")
        ?.let { it as? JsonPrimitive }
        ?.content
        ?.takeIf(String::isNotBlank)

private fun LibraryTrack.artistIds(): Set<String> = metadataObject()
    ?.get("artists")
    ?.let { it as? JsonArray }
    .orEmpty()
    .mapNotNull { value ->
        (value as? JsonObject)
            ?.get("id")
            ?.let { it as? JsonPrimitive }
            ?.content
            ?.takeIf(String::isNotBlank)
    }
    .toSet()
