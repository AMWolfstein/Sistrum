package me.misa198.airmedy.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.longOrNull
import me.misa198.airmedy.player.PlaybackController
import me.misa198.airmedy.player.PlaybackRequest
import me.misa198.airmedy.sync.AndroidLibrarySyncStore
import me.misa198.airmedy.sync.LibraryAlbum
import me.misa198.airmedy.sync.LibraryTrack
import me.misa198.airmedy.sync.metadataObject
import java.util.Locale

data class AlbumDetailsUiState(
    val album: LibraryAlbum? = null,
    val tracks: List<LibraryTrack> = emptyList(),
    internal val albums: List<LibraryAlbum> = emptyList(),
    /** Native rows for a local album; when present they replace the mirror copy. */
    internal val localAlbums: List<LibraryAlbum> = emptyList(),
    internal val localTracks: List<LibraryTrack> = emptyList(),
)

internal class AlbumDetailsViewModel(
    syncStore: AndroidLibrarySyncStore,
    private val playbackController: PlaybackController,
    local: LocalDetailSnapshots? = null,
) : ViewModel() {
    class Factory(
        private val store: AndroidLibrarySyncStore,
        private val playback: PlaybackController,
        private val local: LocalDetailSnapshots? = null,
    ) : androidx.lifecycle.ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = AlbumDetailsViewModel(store, playback, local) as T
    }
    val uiState: StateFlow<AlbumDetailsUiState> = combine(
        syncStore.albums.onStart { emit(emptyList()) },
        syncStore.tracks.onStart { emit(emptyList()) },
        local?.state ?: flowOf(null),
    ) { albums, tracks, snapshot ->
        val localTracks = snapshot?.tracks.orEmpty()
        val localAlbums = snapshot?.albums.orEmpty()
        AlbumDetailsUiState(
            tracks = mergeById(localTracks, tracks, LibraryTrack::id),
            albums = mergeById(localAlbums, albums, LibraryAlbum::id),
            localTracks = localTracks,
            localAlbums = localAlbums,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AlbumDetailsUiState())

    fun play(albumId: String, shuffle: Boolean) {
        val tracks = albumDetailsUiStateFor(uiState.value, albumId).tracks
        if (tracks.isNotEmpty()) {
            val request = PlaybackRequest(tracks.map { it.id }, 0)
            if (shuffle) playbackController.shuffle(request) else playbackController.play(request)
        }
    }

    fun playTrack(albumId: String, trackId: String) {
        val tracks = albumDetailsUiStateFor(uiState.value, albumId).tracks
        albumPlaybackRequestFor(tracks, trackId)?.let(playbackController::play)
    }
}

internal fun albumPlaybackRequestFor(tracks: List<LibraryTrack>, trackId: String): PlaybackRequest? {
    val startIndex = tracks.indexOfFirst { it.id == trackId }
    return startIndex.takeIf { it >= 0 }?.let { PlaybackRequest(tracks.map { it.id }, it) }
}

internal fun albumDetailsUiStateFor(state: AlbumDetailsUiState, albumId: String): AlbumDetailsUiState {
    // Desktop detail pages read the native library only. When the album exists
    // locally, mirror rows (which may hold the same song under another ID) and
    // mirror-only tracks are ignored instead of being merged in.
    val local = state.localAlbums.any { it.id == albumId }
    val sourceTracks = if (local) state.localTracks else state.tracks
    val tracks = sourceTracks.filter { track ->
        track.albumId == albumId || track.metadataObject()
            ?.get("album")
            ?.let { it as? kotlinx.serialization.json.JsonObject }
            ?.get("id")
            ?.let { it as? kotlinx.serialization.json.JsonPrimitive }
            ?.content == albumId
    }.sortedWith(
        compareBy<LibraryTrack> { if (it.discNumber > 0) it.discNumber else Int.MAX_VALUE }
            .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
            .thenBy { it.syncOrder },
    )
    return AlbumDetailsUiState(state.albums.firstOrNull { it.id == albumId }, tracks)
}

internal fun albumTotalDurationSeconds(tracks: List<LibraryTrack>): Long = tracks.sumOf { track ->
    (track.metadataObject()?.get("duration") as? kotlinx.serialization.json.JsonPrimitive)
        ?.longOrNull
        ?.coerceAtLeast(0L)
        ?: 0L
}

internal fun formatAlbumTotalDuration(totalSeconds: Long, locale: Locale): String {
    val seconds = totalSeconds.coerceAtLeast(0L)
    val hours = seconds / 3_600L
    val minutes = seconds % 3_600L / 60L
    val remainder = seconds % 60L
    return if (hours > 0) {
        String.format(locale, "%d:%02d:%02d", hours, minutes, remainder)
    } else {
        String.format(locale, "%d:%02d", minutes, remainder)
    }
}
