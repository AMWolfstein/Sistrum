package me.misa198.airmedy.ui.screens

import android.content.Context
import android.net.Uri
import me.misa198.airmedy.logging.AirmedyLog as Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.misa198.airmedy.R
import me.misa198.airmedy.artwork.PlaylistCover
import me.misa198.airmedy.domain.ArtworkSize
import me.misa198.airmedy.library.metadata.DiskArtworkCache
import me.misa198.airmedy.library.playlists.FavoritesPlaylistID
import me.misa198.airmedy.library.playlists.LegacyPlaylistSnapshot
import me.misa198.airmedy.library.playlists.M3U8Entry
import me.misa198.airmedy.library.playlists.M3U8Playlist
import me.misa198.airmedy.library.playlists.PinnedPlaylistOrder
import me.misa198.airmedy.library.playlists.PinnedPlaylistOrderStore
import me.misa198.airmedy.library.playlists.Playlist
import me.misa198.airmedy.library.playlists.PlaylistBrowser
import me.misa198.airmedy.library.playlists.PlaylistEntryResolver
import me.misa198.airmedy.library.playlists.PlaylistLegacyBridge
import me.misa198.airmedy.library.playlists.PlaylistService
import me.misa198.airmedy.library.scan.FavoriteChange
import me.misa198.airmedy.library.scan.LibraryService
import me.misa198.airmedy.library.scan.LibrarySnapshot
import me.misa198.airmedy.library.storage.LocalLibraryRepository
import me.misa198.airmedy.smart.SmartPlaylistConfig
import me.misa198.airmedy.sync.LibraryPlaylist
import me.misa198.airmedy.sync.LibraryTrack
import me.misa198.airmedy.sync.metadataObject

internal data class PlaylistListItem(
    val id: String,
    val name: String,
    val trackIds: List<String> = emptyList(),
    val artworkPaths: List<String> = emptyList(),
    val customArtworkPath: String? = null,
    val syncFailed: Boolean = false,
    val isPinned: Boolean = false,
    val isSmart: Boolean = false,
    val description: String = "",
    /** A live local smart row whose result follows favorite changes. */
    val dependsOnFavorites: Boolean = false,
    /** A pre-T011 playlist that still lives only in the sync mirror. */
    val isLegacySync: Boolean = false,
) {
    val isFavorite: Boolean get() = id == FavoritesPlaylistID
    val isManual: Boolean get() = !isFavorite && !isSmart
}

internal data class LibraryPlaylistsUiState(
    val playlists: List<PlaylistListItem> = emptyList(),
    /** Full ordered list; the global picker must not follow the browser filter. */
    val allPlaylists: List<PlaylistListItem> = emptyList(),
    val isLoaded: Boolean = true,
    val importPreviewName: String? = null,
    val importRunning: Boolean = false,
    val filterQuery: String = "",
    val error: String? = null,
)

internal data class PlaylistSections(
    val favorites: PlaylistListItem?,
    val pinned: List<PlaylistListItem>,
    val rest: List<PlaylistListItem>,
)

/**
 * Favorites stays outside the reorderable pinned section: it is a fixed system
 * row with no Pin command or drag handle.
 */
internal fun playlistSections(items: List<PlaylistListItem>): PlaylistSections = PlaylistSections(
    favorites = items.firstOrNull { it.isFavorite },
    pinned = items.filter { !it.isFavorite && it.isPinned },
    rest = items.filter { !it.isFavorite && !it.isPinned },
)

/**
 * Maps the reorder library's lazy-column indices to the pinned playlist pair.
 * Favorites (when present) occupies index 0 and the pinned header follows, so
 * both are excluded from the movable range. A target outside the section
 * clamps to the nearest pinned row.
 */
internal fun pinnedReorderPair(
    fromIndex: Int,
    toIndex: Int,
    favoritesPresent: Boolean,
    filterPresent: Boolean,
    pinned: List<PlaylistListItem>,
): Pair<String, String>? {
    if (pinned.isEmpty()) return null
    val pinnedStart = (if (filterPresent) 1 else 0) + (if (favoritesPresent) 1 else 0) + 1
    val sourceIndex = fromIndex - pinnedStart
    if (sourceIndex !in pinned.indices) return null
    val targetIndex = (toIndex - pinnedStart).coerceIn(0, pinned.lastIndex)
    if (sourceIndex == targetIndex) return null
    return pinned[sourceIndex].id to pinned[targetIndex].id
}

internal class LibraryPlaylistsViewModel(
    private val context: Context,
    private val service: PlaylistService,
    private val library: LocalLibraryRepository,
    private val artwork: DiskArtworkCache,
    private val libraryService: () -> LibraryService?,
    favoriteChanges: SharedFlow<FavoriteChange>,
    libraryUpdates: StateFlow<LibrarySnapshot>,
    private val legacyBridge: PlaylistLegacyBridge? = null,
    private val resolveEntries: (suspend (List<M3U8Entry>) -> List<String>)? = null,
) : ViewModel() {
    class Factory(
        private val context: Context,
        private val service: PlaylistService,
        private val library: LocalLibraryRepository,
        private val artwork: DiskArtworkCache,
        private val libraryService: () -> LibraryService?,
        private val favoriteChanges: SharedFlow<FavoriteChange>,
        private val libraryUpdates: StateFlow<LibrarySnapshot>,
        private val legacyBridge: PlaylistLegacyBridge? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            LibraryPlaylistsViewModel(
                context, service, library, artwork, libraryService, favoriteChanges, libraryUpdates, legacyBridge,
            ) as T
    }

    private val pins = PinnedPlaylistOrderStore(context)
    private val reloadMutex = Mutex()
    private val _createdPlaylistIds = MutableSharedFlow<String>()
    val createdPlaylistIds: SharedFlow<String> = _createdPlaylistIds.asSharedFlow()
    private val _actionErrors = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val actionErrors: SharedFlow<String> = _actionErrors.asSharedFlow()
    private val _exportError = MutableStateFlow<String?>(null)

    /** State, not an event: an export can fail before any screen is collecting. */
    val exportError: StateFlow<String?> = _exportError.asStateFlow()

    fun clearExportError() {
        _exportError.value = null
    }
    private val _uiState = MutableStateFlow(LibraryPlaylistsUiState(isLoaded = false))
    val uiState: StateFlow<LibraryPlaylistsUiState> = _uiState.asStateFlow()
    private var pendingImport: M3U8Playlist? = null
    private var importJob: Job? = null
    private var importToken = 0L
    private var legacy = LegacyPlaylistSnapshot()

    init {
        viewModelScope.launch {
            service.changes().collect { reload() }
        }
        viewModelScope.launch {
            favoriteChanges.collect { refreshFavorites() }
        }
        viewModelScope.launch {
            libraryUpdates.collect { if (!it.busy) reload() }
        }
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
        try {
            val local = service.playlists()
            val localByID = local.associateBy(Playlist::id)
            val localIDs = localByID.keys
            val legacyModels = legacy.playlists
                .filter { it.id !in localIDs && !it.isFavorite }
                .map(::legacyPlaylist)
            val favoritesLabel = context.getString(R.string.library_favorites)
            val playlistLabel = context.getString(R.string.playlist_details_title)
            val models = local + legacyModels
            val sorted = PlaylistBrowser.apply(
                models,
                "",
                Locale.getDefault(),
                favoritesLabel,
                playlistLabel,
            )
            val items = sorted.mapNotNull { playlist ->
                try {
                    item(playlist, localByID[playlist.id])
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                }
            }
            val full = orderedItems(items)
            _uiState.update {
                it.copy(
                    playlists = visibleItems(full, it.filterQuery),
                    allPlaylists = full,
                    isLoaded = true,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            if (Log.isLoggable("LibraryPlaylists", Log.WARN)) {
                Log.w("LibraryPlaylists", "Could not load playlists", error)
            }
            _uiState.update { it.copy(isLoaded = true, error = error.message ?: "Could not load playlists") }
        }
    }

    /** Replaces only Favorites; unrelated covers and items keep their last value. */
    private suspend fun refreshFavorites() = reloadMutex.withLock {
        val state = _uiState.value
        if (state.allPlaylists.isEmpty()) return@withLock
        try {
            val local = service.playlists()
            val favorites = local.firstOrNull { it.isFavorites }
                ?: return@withLock
            val item = favoritesItem(favorites, favorites)
            var full = state.allPlaylists.map { if (it.isFavorite) item else it }
            // Desktop refreshes only covers/details whose rules depend on favorite
            // status. A frozen smart row keeps its saved membership untouched.
            for (dependent in full.filter { it.isSmart && !it.isLegacySync && it.dependsOnFavorites }) {
                val playlist = local.firstOrNull { it.id == dependent.id } ?: continue
                full = full.map { if (it.id == dependent.id) localItem(playlist) else it }
            }
            _uiState.update {
                it.copy(playlists = visibleItems(full, it.filterQuery), allPlaylists = full)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // A failed favorite refresh leaves the previous Favorites row intact.
        }
    }

    private fun visibleItems(full: List<PlaylistListItem>, query: String): List<PlaylistListItem> {
        val needle = me.misa198.airmedy.domain.LibraryPolicy.fold(query).lowercase()
        if (needle.isEmpty()) return full
        val favoritesLabel = context.getString(R.string.library_favorites)
        val playlistLabel = context.getString(R.string.playlist_details_title)
        return full.filter { item ->
            val displayName = if (item.isFavorite) favoritesLabel else item.name.ifEmpty { playlistLabel }
            me.misa198.airmedy.domain.LibraryPolicy.fold(displayName).lowercase().contains(needle)
        }
    }

    /**
     * Targets the current selection can actually write. Local playlists need
     * every ID in the local library; legacy playlists need every ID in the sync
     * mirror. The picker must not offer a target that would reject the batch.
     */
    suspend fun compatiblePlaylists(trackIds: List<String>): List<LibraryPlaylist> {
        val ids = trackIds.distinct().filter(String::isNotBlank)
        if (ids.isEmpty()) return emptyList()
        val local = runCatching { library.availablePlaybackTrackIDs(ids) }.getOrDefault(emptySet())
        val legacyIDs = legacy.trackIds
        return _uiState.value.allPlaylists
            .filter { !it.isFavorite && !it.isSmart }
            .filter { target ->
                if (target.isLegacySync) ids.all { it in legacyIDs } else ids.all { it in local }
            }
            .map(PlaylistListItem::toLibraryPlaylist)
    }

    /** Keeps an open picker's membership current across every committed write. */
    fun compatiblePlaylistUpdates(trackIds: List<String>): Flow<List<LibraryPlaylist>> = uiState
        .map { it.allPlaylists }
        .distinctUntilChanged()
        .map { compatiblePlaylists(trackIds) }

    private fun legacyPlaylist(playlist: LibraryPlaylist): Playlist = Playlist(
        id = playlist.id,
        name = playlist.name,
        artworkKey = playlistArtworkKey(playlist.metadataJson),
        isSmart = playlist.isSmart,
    )

    /** Favorites stays first; pinned rows follow the saved drag order. */
    private fun orderedItems(items: List<PlaylistListItem>): List<PlaylistListItem> {
        val favorites = items.filter { it.isFavorite }
        val pinned = items.filter { !it.isFavorite && it.isPinned }
        val rest = items.filter { !it.isFavorite && !it.isPinned }
        val savedOrder = pins.load().filterNot { it == FavoritesPlaylistID }
        val byID = pinned.associateBy(PlaylistListItem::id)
        val orderedPins = savedOrder.mapNotNull(byID::get) + pinned.filterNot { it.id in savedOrder }
        return favorites + orderedPins + rest
    }

    private suspend fun item(playlist: Playlist, local: Playlist?): PlaylistListItem {
        if (playlist.isFavorites) return favoritesItem(playlist, local)
        if (local != null) return localItem(local)
        val synced = legacy.playlists.firstOrNull { it.id == playlist.id }
            ?: throw IllegalStateException("Missing playlist ${playlist.id}")
        return legacyItem(synced)
    }

    private suspend fun localItem(playlist: Playlist): PlaylistListItem {
        val trackIDs = runCatching { service.trackIDs(playlist.id) }.getOrDefault(emptyList())
        val custom = playlist.artworkKey
        val keys = if (custom != null) {
            listOf(custom)
        } else {
            runCatching {
                PlaylistCover.fallbackKeys(service.previewTracks(playlist.id, 4).map { it.artworkKey })
            }.getOrDefault(emptyList())
        }
        return PlaylistListItem(
            id = playlist.id,
            name = playlist.name,
            trackIds = trackIDs,
            artworkPaths = artworkPaths(keys),
            customArtworkPath = custom?.let(::artworkPath),
            description = playlist.description,
            isPinned = playlist.pinnedAt != null,
            isSmart = playlist.isSmart,
            dependsOnFavorites = playlist.smartConfig?.dependsOnFavorites == true,
        )
    }

    private suspend fun favoritesItem(playlist: Playlist, local: Playlist?): PlaylistListItem {
        val localIDs = runCatching { service.trackIDs(playlist.id) }.getOrDefault(emptyList())
        val legacyFavorites = legacy.tracks
            .filter { it.isLegacyFavorite() }
            .map(LibraryTrack::id)
            .filterNot { it in localIDs }
        val localExisting = if (legacyFavorites.isEmpty()) {
            emptySet()
        } else {
            runCatching { library.availablePlaybackTrackIDs(legacyFavorites) }.getOrDefault(emptySet())
        }
        val merged = localIDs + legacyFavorites.filterNot { it in localExisting }
        val coverIDs = merged.take(4)
        val localCoverIDs = coverIDs.filter { it in localIDs }
        val localArtwork = runCatching {
            library.playbackTracks(localCoverIDs).associate { it.id to it.artworkKey }
        }.getOrDefault(emptyMap())
        val legacyArtwork = legacy.tracks.associate { it.id to (it.artworkKey ?: "") }
        val keys = PlaylistCover.fallbackKeys(
            coverIDs.map { id -> localArtwork[id].orEmpty().ifEmpty { legacyArtwork[id].orEmpty() } },
        )
        val legacyFavoritesPlaylist = legacy.playlists.firstOrNull { it.isFavorite }
        val legacyCustom = legacyFavoritesPlaylist?.let { playlistArtworkKey(it.metadataJson) }
        val custom = local?.artworkKey ?: legacyCustom ?: playlist.artworkKey
        val customPath = custom?.let(::artworkPathWithLegacy)
        return PlaylistListItem(
            id = playlist.id,
            name = playlist.name,
            trackIds = merged,
            // The browser row draws artworkPaths only, so a custom cover goes there.
            artworkPaths = customPath?.let(::listOf) ?: keys.mapNotNull(::artworkPathWithLegacy),
            customArtworkPath = customPath,
            description = playlist.description,
        )
    }

    private suspend fun legacyItem(playlist: LibraryPlaylist): PlaylistListItem {
        val available = legacy.trackIds
        val localExisting = runCatching {
            library.availablePlaybackTrackIDs(playlist.trackIds)
        }.getOrDefault(emptySet())
        val trackIDs = playlist.trackIds.filter { it in available || it in localExisting }
        return PlaylistListItem(
            id = playlist.id,
            name = playlist.name,
            trackIds = trackIDs,
            artworkPaths = playlistArtworkPaths(playlist, legacy.tracks, legacy.artworkPaths),
            customArtworkPath = playlistManualArtworkPath(playlist, legacy.artworkPaths),
            syncFailed = playlist.syncFailed,
            isSmart = playlist.isSmart,
            isLegacySync = true,
        )
    }

    private fun artworkPaths(keys: List<String>): List<String> = keys.mapNotNull(::artworkPath)

    private fun artworkPath(key: String): String? =
        artwork.artworkFile(key, ArtworkSize.Medium)?.absolutePath ?: artwork.artworkFile(key)?.absolutePath

    private fun artworkPathWithLegacy(key: String): String? =
        artworkPath(key) ?: legacy.artworkPaths[key]

    fun setFilterQuery(query: String) {
        _uiState.update {
            it.copy(filterQuery = query, playlists = visibleItems(it.allPlaylists, query))
        }
    }

    /** Creates a smart row locally; smart playlists never enter the legacy bridge. */
    fun createSmartPlaylist(rawName: String, config: SmartPlaylistConfig) {
        val name = rawName.trim()
        if (name.isEmpty()) return
        viewModelScope.launch {
            try {
                val playlist = service.createSmart(name, config = config)
                _createdPlaylistIds.emit(playlist.id)
                reload()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _actionErrors.emit(error.message ?: "Could not create smart playlist")
            }
        }
    }

    fun updateSmartRules(playlistId: String, name: String, config: SmartPlaylistConfig) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            try {
                val current = service.playlist(playlistId)
                service.updateSmartRules(
                    playlistId,
                    config,
                    name = trimmed.takeIf { it != current.name },
                )
                reload()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _actionErrors.emit(error.message ?: "Could not update smart playlist")
            }
        }
    }

    fun createPlaylist(rawName: String, artworkUri: Uri? = null, initialTrackIds: List<String> = emptyList()) {        val name = rawName.trim()
        if (name.isEmpty()) return
        val trackIDs = initialTrackIds.distinct().filter(String::isNotBlank)
        viewModelScope.launch {
            try {
                val localIDs = runCatching { library.availablePlaybackTrackIDs(trackIDs) }.getOrDefault(emptySet())
                val legacyIDs = legacy.trackIds
                val allLocal = trackIDs.all { it in localIDs }
                val allLegacy = trackIDs.all { it in legacyIDs }
                val playlistID = when {
                    trackIDs.isEmpty() || allLocal -> {
                        val playlist = service.create(name, trackIDs = trackIDs)
                        if (artworkUri != null) setArtwork(playlist.id, artworkUri)
                        playlist.id
                    }
                    allLegacy -> {
                        val bridge = legacyBridge ?: error("The playlist is still being converted")
                        bridge.create(name, artworkUri, trackIDs)
                    }
                    else -> {
                        _actionErrors.emit("This selection mixes tracks from the local library and the sync mirror. Nothing was created.")
                        return@launch
                    }
                }
                _createdPlaylistIds.emit(playlistID)
                reload()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _uiState.update { it.copy(error = error.message ?: "Could not create playlist") }
            }
        }
    }

    fun changePlaylistMembership(playlistId: String, trackIds: List<String>, add: Boolean) {
        if (playlistId == FavoritesPlaylistID) return
        viewModelScope.launch {
            try {
                val ids = trackIds.distinct().filter(String::isNotBlank)
                if (ids.isEmpty()) return@launch
                val item = _uiState.value.allPlaylists.firstOrNull { it.id == playlistId }
                if (item?.isSmart == true) {
                    _actionErrors.emit("Smart playlists fill themselves. Nothing was changed.")
                    return@launch
                }
                val local = item?.let { !it.isLegacySync } ?: (runCatching { service.playlist(playlistId) }.getOrNull() != null)
                val targetIDs = if (local) {
                    runCatching { library.availablePlaybackTrackIDs(ids) }.getOrDefault(emptySet())
                } else {
                    legacy.trackIds
                }
                if (!ids.all { it in targetIDs }) {
                    _actionErrors.emit(
                        if (local) {
                            "Some tracks are not in the local library yet. Nothing was added; rescan and try again."
                        } else {
                            "Some tracks are not in the sync mirror yet. Nothing was changed."
                        },
                    )
                    return@launch
                }
                if (!add && item != null && ids.none { it in item.trackIds }) {
                    _actionErrors.emit("The selected tracks are not in this playlist. Nothing was removed.")
                    return@launch
                }
                if (local) {
                    if (add) service.addTracks(playlistId, ids) else service.removeTracks(playlistId, ids)
                } else {
                    val bridge = legacyBridge ?: error("The playlist is still being converted")
                    bridge.changeMembership(playlistId, ids, add)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _actionErrors.emit(error.message ?: "Could not update playlist")
            }
        }
    }

    fun updatePlaylist(playlistId: String, rawName: String, artworkUri: Uri? = null, clearArtwork: Boolean = false) {
        val name = rawName.trim()
        if (playlistId != FavoritesPlaylistID && name.isEmpty()) return
        viewModelScope.launch {
            try {
                val item = _uiState.value.playlists.firstOrNull { it.id == playlistId }
                when {
                    item?.isLegacySync == true -> {
                        val bridge = legacyBridge ?: error("The playlist is still being converted")
                        bridge.update(playlistId, name, artworkUri, clearArtwork)
                    }
                    playlistId == FavoritesPlaylistID -> {
                        if (artworkUri != null) setArtwork(playlistId, artworkUri)
                        if (clearArtwork) {
                            service.removeArtwork(playlistId)
                            // Once the user clears the local cover, the legacy
                            // Favorites cover must not resurface as a fallback.
                            legacyBridge?.removeArtwork(playlistId)
                        }
                    }
                    else -> {
                        val current = service.playlist(playlistId)
                        service.update(playlistId, name, current.description)
                        if (artworkUri != null) setArtwork(playlistId, artworkUri)
                        if (clearArtwork) service.removeArtwork(playlistId)
                    }
                }
                reload()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _uiState.update { it.copy(error = error.message ?: "Could not update playlist") }
            }
        }
    }

    fun deletePlaylist(playlistId: String) {
        if (playlistId == FavoritesPlaylistID) return
        viewModelScope.launch {
            try {
                val item = _uiState.value.playlists.firstOrNull { it.id == playlistId }
                if (item?.isLegacySync == true) {
                    val bridge = legacyBridge ?: error("The playlist is still being converted")
                    bridge.delete(playlistId)
                } else {
                    service.delete(playlistId)
                }
                reload()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _uiState.update { it.copy(error = error.message ?: "Could not delete playlist") }
            }
        }
    }

    fun togglePinned(playlistId: String) {
        if (playlistId == FavoritesPlaylistID) return
        if (_uiState.value.playlists.firstOrNull { it.id == playlistId }?.isLegacySync == true) return
        viewModelScope.launch {
            try {
                service.togglePinned(playlistId)
                reload()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _uiState.update { it.copy(error = error.message ?: "Could not pin playlist") }
            }
        }
    }

    fun movePinned(source: String, target: String) {
        if (source == FavoritesPlaylistID || target == FavoritesPlaylistID) return
        val current = _uiState.value.allPlaylists
            .filter { it.isPinned && !it.isFavorite && !it.isLegacySync }
            .map { Playlist(it.id, it.name) }
        val moved = PinnedPlaylistOrder.moving(source, target, current) ?: return
        pins.save(moved)
        viewModelScope.launch { reload() }
    }

    fun previewImport(uri: Uri) {
        if (_uiState.value.importRunning) return
        val token = ++importToken
        importJob?.cancel()
        pendingImport = null
        _uiState.update { it.copy(importPreviewName = null, error = null) }
        val job = viewModelScope.launch {
            try {
                val preview = service.previewImport(uri.toString())
                if (token != importToken) return@launch
                pendingImport = preview
                _uiState.update { it.copy(importPreviewName = preview.name, error = null) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (token != importToken) return@launch
                pendingImport = null
                _uiState.update { it.copy(importPreviewName = null, error = error.message ?: "Could not read playlist") }
            }
        }
        importJob = job
        job.invokeOnCompletion {
            if (importJob === job) importJob = null
        }
    }

    fun confirmImport(rawName: String) {
        val preview = pendingImport ?: return
        val name = rawName.trim()
        if (name.isEmpty()) return
        if (_uiState.value.importRunning) return
        val token = ++importToken
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            _uiState.update { it.copy(importRunning = true, error = null) }
            try {
                val resolver = resolveEntries ?: { entries ->
                    libraryService()?.resolvePlaylistEntries(entries)
                        ?: error("The library is still starting")
                }
                service.importM3U8(preview, name, PlaylistEntryResolver(resolver))
                if (token != importToken) return@launch
                pendingImport = null
                _uiState.update { it.copy(importPreviewName = null, importRunning = false, error = null) }
                reload()
            } catch (cancelled: CancellationException) {
                if (token == importToken) _uiState.update { it.copy(importRunning = false) }
                throw cancelled
            } catch (error: Throwable) {
                if (token == importToken) {
                    _uiState.update { it.copy(importRunning = false, error = error.message ?: "Could not import playlist") }
                }
            }
        }
        importJob = job
        job.invokeOnCompletion {
            if (importJob === job) importJob = null
        }
        job.start()
    }

    fun cancelImport() {
        importToken++
        importJob?.cancel()
        importJob = null
        pendingImport = null
        _uiState.update { it.copy(importPreviewName = null, importRunning = false) }
    }

    fun exportPlaylist(playlistId: String, uri: Uri) {
        if (playlistId == FavoritesPlaylistID) return
        if (_uiState.value.playlists.firstOrNull { it.id == playlistId }?.isLegacySync == true) return
        viewModelScope.launch {
            try {
                service.exportM3U8(playlistId, uri.toString())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _exportError.value = error.message ?: "Could not export playlist"
            }
        }
    }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    private suspend fun setArtwork(playlistId: String, uri: Uri) {
        val data = withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    if (output.size() > MaxArtworkBytes) throw IllegalArgumentException("Artwork exceeds 32 MiB")
                }
                output.toByteArray()
            } ?: throw IllegalArgumentException("Cannot read the selected artwork")
        }
        service.setArtwork(playlistId, data)
    }

    private companion object {
        const val MaxArtworkBytes = 32 * 1024 * 1024
    }
}

internal const val FavoritesPlaylistId = "favorites"

internal fun PlaylistListItem.toLibraryPlaylist(): me.misa198.airmedy.sync.LibraryPlaylist =
    me.misa198.airmedy.sync.LibraryPlaylist(
        id = id,
        name = name,
        trackIds = trackIds,
        metadataJson = "{}",
        isSmart = isSmart,
        pinned = isPinned,
    )

/** Legacy helpers kept for the sync-mirror picker tests and screens. */
internal fun playlistsWithFavorites(
    playlists: List<me.misa198.airmedy.sync.LibraryPlaylist>,
    tracks: List<me.misa198.airmedy.sync.LibraryTrack> = emptyList(),
): List<me.misa198.airmedy.sync.LibraryPlaylist> {
    val favorites = playlists.firstOrNull { it.id == FavoritesPlaylistId }
        ?: me.misa198.airmedy.sync.LibraryPlaylist(FavoritesPlaylistId, "", emptyList(), "{}")
    val derivedFavorites = favorites.copy(trackIds = tracks.filter { it.isFavorite() }.map { it.id })
    return listOf(derivedFavorites) + playlists.filterNot { it.id == FavoritesPlaylistId }
}

internal fun playlistArtworkPaths(
    playlist: me.misa198.airmedy.sync.LibraryPlaylist,
    tracks: List<me.misa198.airmedy.sync.LibraryTrack>,
    artworkPaths: Map<String, String>,
): List<String> {
    playlistArtworkKey(playlist.metadataJson)?.let { key ->
        artworkPaths[key]?.let { return listOf(it) }
    }
    val tracksById = tracks.associateBy { it.id }
    return playlist.trackIds.asSequence()
        .mapNotNull(tracksById::get)
        .take(4)
        .mapNotNull { track -> track.artworkKey?.let { key -> key to track.artworkPath } }
        .filter { (_, path) -> !path.isNullOrBlank() }
        .distinctBy { (key, _) -> key }
        .map { (_, path) -> path!! }
        .toList()
}

internal fun playlistManualArtworkPath(
    playlist: me.misa198.airmedy.sync.LibraryPlaylist,
    artworkPaths: Map<String, String>,
): String? = playlistArtworkKey(playlist.metadataJson)?.let(artworkPaths::get)

internal fun playlistArtworkKey(metadataJson: String): String? = runCatching {
    val root = me.misa198.airmedy.sync.LibrarySyncProtocol.json.parseToJsonElement(metadataJson) as? kotlinx.serialization.json.JsonObject
    val playlist = root?.get("playlist") as? kotlinx.serialization.json.JsonObject ?: root
    (playlist?.get("artwork_key") as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
}.getOrNull()?.takeIf { it.isNotBlank() }

private fun LibraryTrack.isLegacyFavorite(): Boolean =
    (metadataObject()?.get("is_favorite") as? kotlinx.serialization.json.JsonPrimitive)
        ?.booleanOrNull == true
