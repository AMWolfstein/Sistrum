package com.amwolfstein.sistrum.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.library.model.LibraryAlbum
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.library.model.metadataObject
import com.amwolfstein.sistrum.player.PlaybackController
import com.amwolfstein.sistrum.player.PlaybackRequest
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.longOrNull
import java.util.Locale

data class AlbumDetailsUiState(
    val album: LibraryAlbum? = null,
    val tracks: List<LibraryTrack> = emptyList(),
    internal val albums: List<LibraryAlbum> = emptyList(),
)

internal class AlbumDetailsViewModel(
    local: LocalDetailSnapshots,
    private val playbackController: PlaybackController,
) : ViewModel() {
    class Factory(
        private val local: LocalDetailSnapshots,
        private val playback: PlaybackController,
    ) : androidx.lifecycle.ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = AlbumDetailsViewModel(local, playback) as T
    }

    val uiState: StateFlow<AlbumDetailsUiState> =
        local.state
            .map { snapshot ->
                AlbumDetailsUiState(
                    tracks = snapshot?.tracks.orEmpty(),
                    albums = snapshot?.albums.orEmpty(),
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AlbumDetailsUiState())

    /** The service reads the album itself, so this works before any page has loaded its rows. */
    fun play(
        albumId: String,
        shuffle: Boolean,
    ) = playbackController.playAlbum(albumId, shuffle)

    /** Plays the rows as the detail table shows them (sorted or searched). */
    fun playDisplayed(
        trackIds: List<String>,
        startTrackId: String? = null,
        shuffle: Boolean = false,
    ) {
        val start = startTrackId?.let(trackIds::indexOf) ?: 0
        if (trackIds.isEmpty() || start < 0) return
        val request = PlaybackRequest(trackIds, start)
        if (shuffle) playbackController.shuffle(request) else playbackController.play(request)
    }

    fun playTrack(
        albumId: String,
        trackId: String,
    ) {
        val tracks = albumDetailsUiStateFor(uiState.value, albumId).tracks
        albumPlaybackRequestFor(tracks, trackId)?.let(playbackController::play)
    }
}

internal fun albumPlaybackRequestFor(
    tracks: List<LibraryTrack>,
    trackId: String,
): PlaybackRequest? {
    val startIndex = tracks.indexOfFirst { it.id == trackId }
    return startIndex.takeIf { it >= 0 }?.let { PlaybackRequest(tracks.map { it.id }, it) }
}

internal fun albumDetailsUiStateFor(
    state: AlbumDetailsUiState,
    albumId: String,
): AlbumDetailsUiState {
    val tracks = state.tracks.filter { it.albumKey() == albumId }.sortedWith(albumTrackOrder)
    return AlbumDetailsUiState(state.albums.firstOrNull { it.id == albumId }, tracks)
}

/** Desktop `SQLiteStore.albumTracks`, the order album playback reads: untagged numbers come first. */
internal val albumTrackOrder: Comparator<LibraryTrack> =
    compareBy<LibraryTrack> { it.discNumber }
        .thenBy { it.trackNumber }
        .thenBy { it.sortTitle }
        .thenBy { it.id }

internal fun albumTotalDurationSeconds(tracks: List<LibraryTrack>): Long =
    tracks.sumOf { track ->
        (track.metadataObject()?.get("duration") as? kotlinx.serialization.json.JsonPrimitive)
            ?.longOrNull
            ?.coerceAtLeast(0L)
            ?: 0L
    }

internal fun formatAlbumTotalDuration(
    totalSeconds: Long,
    locale: Locale,
): String {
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
