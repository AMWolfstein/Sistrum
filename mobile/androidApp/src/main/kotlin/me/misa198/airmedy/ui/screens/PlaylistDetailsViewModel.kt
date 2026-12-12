package me.misa198.airmedy.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import java.util.Locale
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
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import me.misa198.airmedy.domain.ArtworkSize
import me.misa198.airmedy.domain.Track
import me.misa198.airmedy.library.metadata.DiskArtworkCache
import me.misa198.airmedy.library.playlists.FavoritesPlaylistID
import me.misa198.airmedy.library.playlists.LegacyPlaylistSnapshot
import me.misa198.airmedy.library.playlists.Playlist
import me.misa198.airmedy.library.playlists.PlaylistLegacyBridge
import me.misa198.airmedy.library.playlists.PlaylistService
import me.misa198.airmedy.library.scan.FavoriteChange
import me.misa198.airmedy.library.scan.LibrarySnapshot
import me.misa198.airmedy.library.storage.LocalLibraryRepository
import me.misa198.airmedy.player.PlaybackController
import me.misa198.airmedy.player.PlaybackRequest
import me.misa198.airmedy.smart.SmartPlaylistConfig
import me.misa198.airmedy.sync.LibraryPlaylist
import me.misa198.airmedy.sync.LibraryTrack
import me.misa198.airmedy.sync.metadataObject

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
    private val legacyBridge: PlaylistLegacyBridge? = null,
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
        private val legacyBridge: PlaylistLegacyBridge? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            PlaylistDetailsViewModel(
                service, library, artwork, playback, favoriteChanges, libraryUpdates, legacyBridge,
            ) as T
    }

    private val _uiState = MutableStateFlow(PlaylistDetailsUiState())
    val uiState: StateFlow<PlaylistDetailsUiState> = _uiState.asStateFlow()
    private var legacy = LegacyPlaylistSnapshot()
    /** A full reload and a favorite patch must never publish out of order. */
    private val reloadMutex = Mutex()

    init {
        viewModelScope.launch { service.changes().collect { reload() } }
        viewModelScope.launch { favoriteChanges.collect { refreshFavorites(it) } }
        viewModelScope.launch { libraryUpdates.collect { if (!it.busy) reload() } }
        legacyBridge?.let { bridge ->
            viewModelScope.launch {
                bridge.snapshot.collect { snapshot ->
                    legacy = snapshot
                    reload()
                }
            }
        }
        viewModelScope.launch { reload() }
    }

    private suspend fun reload() = reloadMutex.withLock {
        try {            val localPlaylists = service.playlists()
            val localTracks = library.allTracks()
            val localTrackIds = localTracks.mapTo(mutableSetOf(), Track::id)
            val legacyTrackIds = legacy.tracks.mapTo(mutableSetOf(), LibraryTrack::id)
            val legacyTracks = legacy.tracks.filter { it.id !in localTrackIds }
            val allTracks = localTracks.map { it.toLibraryTrack(artworkPath(it.artworkKey)) } + legacyTracks
            val artworkPaths = buildMap {
                for (track in localTracks) {
                    if (track.artworkKey.isNotEmpty()) {
                        pathFor(track.artworkKey)?.let { put(track.artworkKey, it) }
                    }
                }
                for (playlist in localPlaylists) {
                    playlist.artworkKey?.let { key -> pathFor(key)?.let { put(key, it) } }
                }
                putAll(legacy.artworkPaths)
            }
            val localIds = localPlaylists.mapTo(mutableSetOf(), Playlist::id)
            val legacyFavoritesArtwork = legacy.playlists.firstOrNull { it.isFavorite }
                ?.let { playlistArtworkKey(it.metadataJson) }
            val localUI = localPlaylists.map { playlist ->
                val trackIDs = runCatching { trackIds(playlist.id) }.getOrDefault(emptyList())
                val localArtwork = playlist.artworkKey
                val metadata = when {
                    localArtwork != null -> """{"playlist":{"artwork_key":"$localArtwork"}}"""
                    playlist.isFavorites && legacyFavoritesArtwork != null ->
                        """{"playlist":{"artwork_key":"$legacyFavoritesArtwork"}}"""
                    else -> "{}"
                }
                LibraryPlaylist(
                    id = playlist.id,
                    name = playlist.name,
                    trackIds = trackIDs,
                    metadataJson = metadata,
                    isSmart = playlist.isSmart,
                    pinned = playlist.isFavorites || playlist.pinnedAt != null,
                )
            }
            val favorites = localUI.firstOrNull { it.id == FavoritesPlaylistID }
            val legacyFavoriteIDs = legacy.tracks
                .filter { it.isFavorite() }
                .map(LibraryTrack::id)
                .filterNot { it in localTrackIds }
            val favoritesWithLegacy = favorites?.let { item ->
                item.copy(trackIds = item.trackIds + legacyFavoriteIDs.filterNot { it in item.trackIds })
            }
            val withLegacyFavorites = localUI.map { item ->
                if (item.id == FavoritesPlaylistID) favoritesWithLegacy ?: item else item
            }
            val legacyUI = legacy.playlists
                .filter { it.id !in localIds && !it.isFavorite }
                .map { playlist ->
                    playlist.copy(
                        trackIds = playlist.trackIds.filter { id -> id in localTrackIds || id in legacyTrackIds },
                    )
                }
            _uiState.update {
                PlaylistDetailsUiState(
                    playlists = withLegacyFavorites + legacyUI,
                    allTracks = allTracks,
                    artworkPathByKey = artworkPaths,
                    localPlaylistIds = localIds,
                    localTrackIds = localTrackIds,
                    smartConfigs = localPlaylists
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
    private suspend fun refreshFavorites(change: FavoriteChange) = reloadMutex.withLock {
        val state = _uiState.value
        if (state.playlists.isEmpty()) return@withLock
        try {
            val favorites = service.playlists().firstOrNull { it.isFavorites } ?: return@withLock
            val localFavorites = runCatching { trackIds(FavoritesPlaylistID) }.getOrDefault(emptyList())
            val legacyFavorites = legacy.tracks
                .filter { it.isFavorite() && it.id !in state.localTrackIds }
                .sortedWith(compareBy({ it.sortTitle.ifBlank { it.title } }, LibraryTrack::id))
                .map(LibraryTrack::id)
            val legacyFavoritesArtwork = legacy.playlists.firstOrNull { it.isFavorite }
                ?.let { playlistArtworkKey(it.metadataJson) }
            val localArtwork = favorites.artworkKey
            val metadata = when {
                localArtwork != null -> """{"playlist":{"artwork_key":"$localArtwork"}}"""
                legacyFavoritesArtwork != null -> """{"playlist":{"artwork_key":"$legacyFavoritesArtwork"}}"""
                else -> "{}"
            }
            val updatedFavorites = LibraryPlaylist(
                id = FavoritesPlaylistID,
                name = favorites.name,
                trackIds = localFavorites + legacyFavorites.filterNot { it in localFavorites },
                metadataJson = metadata,
                pinned = true,
            )
            val patchedTracks = state.allTracks.map { track ->
                if (track.id == change.trackID) track.withFavorite(change.isFavorite) else track
            }
            // A live smart playlist whose rules read favorites re-evaluates from
            // the committed flag. Frozen smart rows keep their saved snapshot.
            val refreshedSmart = state.playlists
                .filter { state.smartConfigs[it.id]?.dependsOnFavorites == true }
                .mapNotNull { playlist ->
                    runCatching { trackIds(playlist.id) }.getOrNull()?.let { playlist.id to it }
                }
                .toMap()
            _uiState.update { current ->
                current.copy(
                    playlists = current.playlists.map {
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

    fun play(playlistId: String, shuffle: Boolean) {
        val tracks = playlistDetailsUiStateFor(uiState.value, playlistId).tracks
        if (tracks.isNotEmpty()) {
            val request = PlaybackRequest(tracks.map { it.id }, 0)
            if (shuffle) playbackController.shuffle(request) else playbackController.play(request)
        }
    }

    fun playTrack(playlistId: String, trackId: String) {
        val tracks = playlistDetailsUiStateFor(uiState.value, playlistId).tracks
        albumPlaybackRequestFor(tracks, trackId)?.let(playbackController::play)
    }

    fun removeTrack(playlistId: String, trackId: String) {
        val state = uiState.value
        val playlist = playlistDetailsUiStateFor(state, playlistId).playlist ?: return
        if (!playlist.isManual || trackId.isBlank()) return
        viewModelScope.launch {
            try {
                if (playlistId in state.localPlaylistIds) {
                    service.removeTracks(playlistId, listOf(trackId))
                } else {
                    legacyBridge?.removeTrack(playlistId, trackId)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
            }
        }
    }

    fun moveTrack(playlistId: String, trackId: String, previousTrackId: String?, nextTrackId: String?) {
        val state = uiState.value
        val playlist = playlistDetailsUiStateFor(state, playlistId).playlist ?: return
        if (!playlist.isManual || trackId.isBlank()) return
        viewModelScope.launch {
            try {
                if (playlistId in state.localPlaylistIds) {
                    service.moveTrack(playlistId, trackId, previousTrackId, nextTrackId)
                } else {
                    legacyBridge?.moveTrack(playlistId, trackId, previousTrackId, nextTrackId)
                }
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

private fun Track.toLibraryTrack(artworkPath: String?): LibraryTrack {
    val metadata = buildJsonObject {
        put("duration", duration)
        put("is_favorite", isFavorite)
        put("album", albumTitle)
        put("artwork_key", artworkKey)
        putJsonArray("artists") {
            for (artist in artists) {
                add(buildJsonObject {
                    put("id", artist.id)
                    put("name", artist.name)
                })
            }
        }
    }
    return LibraryTrack(
        id = id,
        title = title,
        artists = artists.joinToString(", ") { it.name },
        album = albumTitle,
        albumId = albumID.orEmpty(),
        artworkKey = artworkKey.takeIf { it.isNotEmpty() },
        playCount = playCount,
        createdAt = "",
        metadataJson = metadata.toString(),
        artworkPath = artworkPath,
        sortTitle = sortTitle,
        duration = duration,
        sortArtists = artists.joinToString(", ") { it.sortNameOrName() },
        albumSortTitle = albumSortTitle,
        releaseDate = releaseDate,
        originalDate = originalDate,
        rawAlbumArtistNames = rawAlbumArtistNames,
        rawComposerNames = rawComposerNames,
        albumReleaseDate = albumReleaseDate,
        albumOriginalDate = albumOriginalDate,
    )
}

private fun me.misa198.airmedy.domain.ArtistReference.sortNameOrName(): String = name

private fun LibraryTrack.withFavorite(favorite: Boolean): LibraryTrack {
    val root = runCatching {
        me.misa198.airmedy.sync.LibrarySyncProtocol.json.parseToJsonElement(metadataJson) as? JsonObject
    }.getOrNull() ?: JsonObject(emptyMap())
    return copy(metadataJson = JsonObject(root + ("is_favorite" to JsonPrimitive(favorite))).toString())
}

internal fun playlistMoveAnchors(trackIds: List<String>, trackId: String): Pair<String?, String?> {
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
    val basePlaylist = state.playlists.firstOrNull { it.id == playlistId }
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

internal fun LibraryTrack.isFavorite(): Boolean = (metadataObject()?.get("is_favorite") as? kotlinx.serialization.json.JsonPrimitive)
    ?.booleanOrNull == true

internal fun playlistTotalDurationSeconds(tracks: List<LibraryTrack>): Long = tracks.sumOf { track ->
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
