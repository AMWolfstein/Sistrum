package com.amwolfstein.sistrum.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.domain.ArtworkSize
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.model.LibraryPlaylist
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.library.model.metadataObject
import com.amwolfstein.sistrum.library.playlists.FavoritesPlaylistID
import com.amwolfstein.sistrum.library.playlists.Playlist
import com.amwolfstein.sistrum.library.playlists.PlaylistService
import com.amwolfstein.sistrum.library.scan.FavoriteChange
import com.amwolfstein.sistrum.library.scan.LibrarySnapshot
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.player.PlaybackController
import com.amwolfstein.sistrum.player.PlaybackRequest
import com.amwolfstein.sistrum.smart.SmartPlaylistConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import java.util.Locale

internal data class PlaylistDetailsUiState(
    val playlist: LibraryPlaylist? = null,
    val tracks: List<LibraryTrack> = emptyList(),
    val artworkPaths: List<String> = emptyList(),
    val customArtworkPath: String? = null,
    /** Rules of the selected local smart playlist, nil for manual or unreadable rules. */
    val smartConfig: SmartPlaylistConfig? = null,
    internal val playlists: List<LibraryPlaylist> = emptyList(),
    internal val allTracks: List<LibraryTrack> = emptyList(),
    internal val artworkPathByKey: Map<String, String> = emptyMap(),
    internal val localPlaylistIds: Set<String> = emptySet(),
    internal val localTrackIds: Set<String> = emptySet(),
    internal val smartConfigs: Map<String, SmartPlaylistConfig> = emptyMap(),
)

internal class PlaylistDetailsViewModel(
    private val service: PlaylistService,
    private val library: LocalLibraryRepository,
    private val artwork: DiskArtworkCache,
    private val playbackController: PlaybackController,
    favoriteChanges: SharedFlow<FavoriteChange>,
    libraryUpdates: StateFlow<LibrarySnapshot>,
    /** Test seam: lets a host test order a full reload against a favorite patch. */
    private val trackIds: suspend (String) -> List<String> = service::trackIDs,
) : ViewModel() {
    class Factory(
        private val service: PlaylistService,
        private val library: LocalLibraryRepository,
        private val artwork: DiskArtworkCache,
        private val playback: PlaybackController,
        private val favoriteChanges: SharedFlow<FavoriteChange>,
        private val libraryUpdates: StateFlow<LibrarySnapshot>,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            PlaylistDetailsViewModel(
                service,
                library,
                artwork,
                playback,
                favoriteChanges,
                libraryUpdates,
            ) as T
    }

    private val _uiState = MutableStateFlow(PlaylistDetailsUiState())
    val uiState: StateFlow<PlaylistDetailsUiState> = _uiState.asStateFlow()

    /** A full reload and a favorite patch must never publish out of order. */
    private val reloadMutex = Mutex()

    init {
        viewModelScope.launch { service.changes().collect { reload() } }
        viewModelScope.launch { favoriteChanges.collect { refreshFavorites(it) } }
        viewModelScope.launch { libraryUpdates.collect { if (!it.busy) reload() } }
        viewModelScope.launch { reload() }
    }

    private suspend fun reload() =
        reloadMutex.withLock {
            try {
                val localPlaylists = service.playlists()
                val localTracks = library.allTracks()
                val localTrackIds = localTracks.mapTo(mutableSetOf(), Track::id)
                val allTracks = localTracks.map { it.toLibraryTrack(artworkPath(it.artworkKey)) }
                val artworkPaths =
                    buildMap {
                        for (track in localTracks) {
                            if (track.artworkKey.isNotEmpty()) {
                                pathFor(track.artworkKey)?.let { put(track.artworkKey, it) }
                            }
                        }
                        for (playlist in localPlaylists) {
                            playlist.artworkKey?.let { key -> pathFor(key)?.let { put(key, it) } }
                        }
                    }
                val localIds = localPlaylists.mapTo(mutableSetOf(), Playlist::id)
                val localUI =
                    localPlaylists.map { playlist ->
                        val trackIDs = runCatching { trackIds(playlist.id) }.getOrDefault(emptyList())
                        val localArtwork = playlist.artworkKey
                        val metadata = localArtwork?.let { """{"playlist":{"artwork_key":"$it"}}""" } ?: "{}"
                        LibraryPlaylist(
                            id = playlist.id,
                            name = playlist.name,
                            trackIds = trackIDs,
                            metadataJson = metadata,
                            isSmart = playlist.isSmart,
                            pinned = playlist.isFavorites || playlist.pinnedAt != null,
                        )
                    }
                _uiState.update {
                    PlaylistDetailsUiState(
                        playlists = localUI,
                        allTracks = allTracks,
                        artworkPathByKey = artworkPaths,
                        localPlaylistIds = localIds,
                        localTrackIds = localTrackIds,
                        smartConfigs =
                            localPlaylists
                                .filter(Playlist::isSmart)
                                .mapNotNull { playlist -> playlist.smartConfig?.let { playlist.id to it } }
                                .toMap(),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // Keep the last rendered state on a transient read failure.
            }
        }

    /** Favorites and live favorite-dependent smart rows change here. */
    private suspend fun refreshFavorites(change: FavoriteChange) =
        reloadMutex.withLock {
            val state = _uiState.value
            if (state.playlists.isEmpty()) return@withLock
            try {
                val favorites = service.playlists().firstOrNull { it.isFavorites } ?: return@withLock
                val localFavorites = runCatching { trackIds(FavoritesPlaylistID) }.getOrDefault(emptyList())
                val localArtwork = favorites.artworkKey
                val metadata = localArtwork?.let { """{"playlist":{"artwork_key":"$it"}}""" } ?: "{}"
                val updatedFavorites =
                    LibraryPlaylist(
                        id = FavoritesPlaylistID,
                        name = favorites.name,
                        trackIds = localFavorites,
                        metadataJson = metadata,
                        pinned = true,
                    )
                val patchedTracks =
                    state.allTracks.map { track ->
                        if (track.id == change.trackID) track.withFavorite(change.isFavorite) else track
                    }
                // A live smart playlist whose rules read favorites re-evaluates from
                // the committed flag. Frozen smart rows keep their saved snapshot.
                val refreshedSmart =
                    state.playlists
                        .filter { state.smartConfigs[it.id]?.dependsOnFavorites == true }
                        .mapNotNull { playlist ->
                            runCatching { trackIds(playlist.id) }.getOrNull()?.let { playlist.id to it }
                        }.toMap()
                _uiState.update { current ->
                    current.copy(
                        playlists =
                            current.playlists.map {
                                when {
                                    it.isFavorite -> updatedFavorites
                                    it.id in refreshedSmart -> it.copy(trackIds = refreshedSmart.getValue(it.id))
                                    else -> it
                                }
                            },
                        allTracks = patchedTracks,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // Keep the previous Favorites row; the next full refresh recovers.
            }
        }

    fun play(
        playlistId: String,
        shuffle: Boolean,
    ) {
        val tracks = playlistDetailsUiStateFor(uiState.value, playlistId).tracks
        if (tracks.isNotEmpty()) {
            val request = PlaybackRequest(tracks.map { it.id }, 0)
            if (shuffle) playbackController.shuffle(request) else playbackController.play(request)
        }
    }

    fun playTrack(
        playlistId: String,
        trackId: String,
    ) {
        val tracks = playlistDetailsUiStateFor(uiState.value, playlistId).tracks
        albumPlaybackRequestFor(tracks, trackId)?.let(playbackController::play)
    }

    fun removeTrack(
        playlistId: String,
        trackId: String,
    ) {
        val state = uiState.value
        val playlist = playlistDetailsUiStateFor(state, playlistId).playlist ?: return
        if (!playlist.isManual || trackId.isBlank()) return
        viewModelScope.launch {
            try {
                service.removeTracks(playlistId, listOf(trackId))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
            }
        }
    }

    fun moveTrack(
        playlistId: String,
        trackId: String,
        previousTrackId: String?,
        nextTrackId: String?,
    ) {
        val state = uiState.value
        val playlist = playlistDetailsUiStateFor(state, playlistId).playlist ?: return
        if (!playlist.isManual || trackId.isBlank()) return
        viewModelScope.launch {
            try {
                service.moveTrack(playlistId, trackId, previousTrackId, nextTrackId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
            }
        }
    }

    private fun pathFor(key: String): String? =
        artwork.artworkFile(key, ArtworkSize.Medium)?.absolutePath ?: artwork.artworkFile(key)?.absolutePath

    private fun artworkPath(key: String): String? =
        artwork.artworkFile(key, ArtworkSize.Medium)?.absolutePath ?: artwork.artworkFile(key)?.absolutePath
}

private fun LibraryTrack.withFavorite(favorite: Boolean): LibraryTrack {
    val root =
        runCatching {
            kotlinx.serialization.json.Json
                .parseToJsonElement(metadataJson) as? JsonObject
        }.getOrNull() ?: JsonObject(emptyMap())
    return copy(metadataJson = JsonObject(root + ("is_favorite" to JsonPrimitive(favorite))).toString())
}

internal fun playlistMoveAnchors(
    trackIds: List<String>,
    trackId: String,
): Pair<String?, String?> {
    val index = trackIds.indexOf(trackId)
    return trackIds.getOrNull(index - 1) to trackIds.getOrNull(index + 1)
}

/** The exact input App.kt hands to the smart editor for an existing row. */
internal data class SmartPlaylistEditorInput(
    val name: String,
    val config: SmartPlaylistConfig?,
)

/**
 * Details state keeps rows and configs in separate maps; the singular fields
 * exist only after this selection. App.kt must not read the raw state, or an
 * existing smart row opens without its name and rules.
 */
internal fun smartPlaylistEditorInput(
    state: PlaylistDetailsUiState,
    playlistId: String,
): SmartPlaylistEditorInput? {
    val selected = playlistDetailsUiStateFor(state, playlistId)
    val playlist = selected.playlist ?: return null
    return SmartPlaylistEditorInput(playlist.name, selected.smartConfig)
}

internal fun playlistDetailsUiStateFor(
    state: PlaylistDetailsUiState,
    playlistId: String,
): PlaylistDetailsUiState {
    val basePlaylist =
        state.playlists.firstOrNull { it.id == playlistId }
            ?: if (playlistId == FavoritesPlaylistID) {
                // Host callers that build a state without the seeded Favorites row
                // still derive the virtual list from track metadata.
                LibraryPlaylist(
                    id = FavoritesPlaylistID,
                    name = "Favorites",
                    trackIds = state.allTracks.filter(LibraryTrack::isFavorite).map { it.id },
                    metadataJson = "{}",
                )
            } else {
                null
            }
            ?: return PlaylistDetailsUiState()
    val tracksById = state.allTracks.associateBy { it.id }
    val tracks = basePlaylist.trackIds.mapNotNull(tracksById::get)
    return PlaylistDetailsUiState(
        playlist = basePlaylist,
        tracks = tracks,
        artworkPaths = playlistArtworkPaths(basePlaylist, state.allTracks, state.artworkPathByKey),
        customArtworkPath = playlistManualArtworkPath(basePlaylist, state.artworkPathByKey),
        smartConfig = state.smartConfigs[basePlaylist.id],
        localPlaylistIds = state.localPlaylistIds,
    )
}

internal fun LibraryTrack.isFavorite(): Boolean =
    (metadataObject()?.get("is_favorite") as? kotlinx.serialization.json.JsonPrimitive)
        ?.booleanOrNull == true

internal fun playlistTotalDurationSeconds(tracks: List<LibraryTrack>): Long =
    tracks.sumOf { track ->
        (track.metadataObject()?.get("duration") as? kotlinx.serialization.json.JsonPrimitive)
            ?.longOrNull
            ?.coerceAtLeast(0L)
            ?: 0L
    }

internal fun formatPlaylistTotalDuration(
    totalSeconds: Long,
    day: (Long) -> String,
    hour: (Long) -> String,
    minute: (Long) -> String,
    second: (Long) -> String,
): String {
    val seconds = totalSeconds.coerceAtLeast(0L)
    val days = seconds / 86_400L
    val hours = seconds % 86_400L / 3_600L
    val minutes = seconds % 3_600L / 60L
    val remainder = seconds % 60L
    return when {
        days > 0 -> "${day(days)} ${hour(hours)}"
        hours > 0 -> "${hour(hours)} ${minute(minutes)}"
        minutes > 0 -> minute(minutes)
        else -> second(remainder)
    }
}
