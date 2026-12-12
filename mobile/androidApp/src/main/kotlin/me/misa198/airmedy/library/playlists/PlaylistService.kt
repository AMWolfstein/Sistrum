package me.misa198.airmedy.library.playlists

import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import me.misa198.airmedy.domain.Track
import me.misa198.airmedy.library.metadata.DiskArtworkCache
import me.misa198.airmedy.library.storage.LocalLibraryTimestamp

/** Desktop `PlaylistCoverFiles` boundary for a user-selected cover. */
internal fun interface PlaylistArtworkStore {
    /**
     * Saves the cover and keeps its cache registration open until the returned
     * publication is released by the service after the database commit.
     */
    suspend fun importCover(data: ByteArray): DiskArtworkCache.ArtworkPublication
}

/** Desktop `LibraryService.resolvePlaylistEntries` boundary for import. */
internal fun interface PlaylistEntryResolver {
    suspend fun resolve(entries: List<M3U8Entry>): List<String>
}

/**
 * Port of desktop `Application/Playlists/PlaylistService.swift` for manual
 * playlists and the virtual Favorites view. Smart rule evaluation belongs to
 * T012; a stored smart playlist is exported from its current stored rows.
 */
internal class PlaylistService(
    private val repository: LocalPlaylistRepository,
    private val files: PlaylistFiles,
    private val artwork: PlaylistArtworkStore,
    private val now: () -> String = { LocalLibraryTimestamp.format() },
    private val makeID: () -> String = { UUID.randomUUID().toString().lowercase() },
) {
    private val changes = MutableSharedFlow<PlaylistChange>(extraBufferCapacity = 64)

    fun changes(): SharedFlow<PlaylistChange> = changes.asSharedFlow()

    suspend fun playlists(): List<Playlist> = repository.playlists()

    suspend fun playlist(id: String): Playlist =
        repository.playlist(id) ?: throw PlaylistException(PlaylistError.NotFound)

    suspend fun create(name: String, description: String = "", trackIDs: List<String> = emptyList()): Playlist {
        if (name.isEmpty()) throw PlaylistException(PlaylistError.EmptyName)
        val stamp = now()
        val playlist = Playlist(
            id = makeID(),
            name = name,
            description = description,
            createdAt = stamp,
            updatedAt = stamp,
        )
        repository.create(playlist, trackIDs)
        changes.emit(PlaylistChange.Playlists)
        return playlist
    }

    suspend fun previewImport(location: String): M3U8Playlist = files.read(location)

    suspend fun exportM3U8(id: String, location: String) {
        editable(id)
        currentCoroutineContext().ensureActive()
        val playlist = playlist(id)
        val tracks = tracksOf(playlist, cap = null)
        files.write(playlist.name, tracks, location)
    }

    suspend fun importM3U8(preview: M3U8Playlist, name: String, resolver: PlaylistEntryResolver): Playlist {
        if (name.isEmpty()) throw PlaylistException(PlaylistError.EmptyName)
        currentCoroutineContext().ensureActive()
        val ids = resolver.resolve(preview.entries)
        currentCoroutineContext().ensureActive()
        return create(name, trackIDs = ids)
    }

    suspend fun update(id: String, name: String, description: String) {
        if (name.isEmpty()) throw PlaylistException(PlaylistError.EmptyName)
        editable(id)
        repository.updateDetails(id, name, description)
        changes.emit(PlaylistChange.Playlists)
    }

    suspend fun delete(id: String) {
        editable(id)
        repository.deletePlaylist(id)
        changes.emit(PlaylistChange.Playlists)
    }

    suspend fun togglePinned(id: String): Boolean {
        val pinned = repository.togglePinned(id)
        changes.emit(PlaylistChange.Playlists)
        return pinned
    }

    suspend fun tracks(id: String): List<Track> = tracksOf(playlist(id), cap = null)

    suspend fun trackIDs(id: String): List<String> = repository.trackIDs(id)

    /** At most [limit] tracks (a 4-track artwork mosaic) without extra evaluation. */
    suspend fun previewTracks(id: String, limit: Int): List<Track> {
        if (limit <= 0) throw PlaylistException(PlaylistError.InvalidLimit)
        return tracksOf(playlist(id), cap = limit)
    }

    suspend fun previewTrackIDs(id: String, limit: Int): List<String> {
        if (limit <= 0) throw PlaylistException(PlaylistError.InvalidLimit)
        return repository.trackIDs(id, limit)
    }

    private suspend fun tracksOf(playlist: Playlist, cap: Int?): List<Track> {
        if (playlist.isFavorites) return repository.playlistTracks(FavoritesPlaylistID, cap)
        // T012 adds live rule evaluation; T011 exports the rows the playlist
        // currently stores, which is the frozen snapshot behavior.
        return repository.playlistTracks(playlist.id, cap)
    }

    suspend fun addTracks(id: String, trackIDs: List<String>) {
        if (trackIDs.isEmpty()) return
        manual(id)
        repository.appendTracks(id, trackIDs)
        changes.emit(PlaylistChange.Tracks(id))
    }

    suspend fun removeTracks(id: String, trackIDs: List<String>) {
        if (trackIDs.isEmpty()) return
        manual(id)
        currentCoroutineContext().ensureActive()
        repository.removeTracks(id, trackIDs)
        changes.emit(PlaylistChange.Tracks(id))
    }

    /** Places [trackID] between its new neighbours; null means a playlist edge. */
    suspend fun moveTrack(id: String, trackID: String, after: String?, before: String?) {
        manual(id)
        repository.moveTrack(id, trackID, after, before)
        changes.emit(PlaylistChange.Tracks(id))
    }

    suspend fun playlistIDs(containing: String): List<String> = repository.playlistIDsContaining(containing)

    suspend fun setArtwork(id: String, data: ByteArray) {
        playlist(id)
        val publication = artwork.importCover(data)
        try {
            repository.setArtwork(id, publication.key)
        } finally {
            publication.release()
        }
        changes.emit(PlaylistChange.Playlists)
    }

    /** Clears the reference; the next artwork cleanup releases the cached file. */
    suspend fun removeArtwork(id: String) {
        repository.setArtwork(id, null)
        changes.emit(PlaylistChange.Playlists)
    }

    private fun editable(id: String) {
        if (id == FavoritesPlaylistID) throw PlaylistException(PlaylistError.SystemPlaylist)
    }

    private suspend fun manual(id: String) {
        editable(id)
        if (playlist(id).isSmart) throw PlaylistException(PlaylistError.SmartTracksLocked)
    }
}
