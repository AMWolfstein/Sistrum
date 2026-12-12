package me.misa198.airmedy.library.playlists

import android.content.Context
import android.net.Uri
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import me.misa198.airmedy.sync.AndroidLibrarySyncStore
import me.misa198.airmedy.sync.LibraryPlaylist
import me.misa198.airmedy.sync.LibraryTrack
import me.misa198.airmedy.sync.PlaylistMutation
import me.misa198.airmedy.sync.PlaylistMutationOperation
import me.misa198.airmedy.sync.PlaylistMutationPayload
import me.misa198.airmedy.sync.stagePlaylistArtwork

/** One read-only snapshot of the pre-T020 sync mirror. */
internal data class LegacyPlaylistSnapshot(
    val playlists: List<LibraryPlaylist> = emptyList(),
    val tracks: List<LibraryTrack> = emptyList(),
    val artworkPaths: Map<String, String> = emptyMap(),
) {
    val trackIds: Set<String> get() = tracks.mapTo(mutableSetOf(), LibraryTrack::id)
}

/**
 * Transitional access to playlists and favorites that still live in the sync
 * mirror. The local playlist tables are authoritative for every row created
 * after T011; rows that exist only in the mirror stay visible and editable
 * through the old desktop mutation path until T020 switches the browse screens
 * and T023 converts the stored data. Remove this bridge with those tasks.
 */
internal interface PlaylistLegacyBridge {
    val snapshot: Flow<LegacyPlaylistSnapshot>

    suspend fun create(name: String, artworkUri: Uri?, trackIds: List<String>): String
    suspend fun changeMembership(playlistId: String, trackIds: List<String>, add: Boolean)
    suspend fun update(playlistId: String, name: String, artworkUri: Uri?, clearArtwork: Boolean)
    suspend fun removeArtwork(playlistId: String)
    suspend fun delete(playlistId: String)
    suspend fun removeTrack(playlistId: String, trackId: String)
    suspend fun moveTrack(playlistId: String, trackId: String, previousTrackId: String?, nextTrackId: String?)
}

internal class SyncPlaylistBridge(
    private val context: Context,
    private val store: AndroidLibrarySyncStore,
) : PlaylistLegacyBridge {
    override val snapshot: Flow<LegacyPlaylistSnapshot> =
        combine(store.playlists, store.tracks, store.artworkPaths) { playlists, tracks, artworkPaths ->
            LegacyPlaylistSnapshot(playlists, tracks, artworkPaths)
        }

    override suspend fun create(name: String, artworkUri: Uri?, trackIds: List<String>): String {
        val playlistId = UUID.randomUUID().toString()
        val stagedArtwork = artworkUri?.let { uri ->
            runCatching {
                withContext(Dispatchers.IO) { stagePlaylistArtwork(context.contentResolver, context.filesDir, uri) }
            }.getOrNull()
        }
        store.createLocalPlaylist(
            PlaylistMutation(
                mutationId = UUID.randomUUID().toString(),
                playlistId = playlistId,
                operation = PlaylistMutationOperation.CREATE,
                updatedAt = System.currentTimeMillis(),
                payload = PlaylistMutationPayload(name = name),
            ),
            artwork = stagedArtwork,
            artworkMutationId = stagedArtwork?.let { UUID.randomUUID().toString() },
            initialTrackIds = trackIds,
        )
        return playlistId
    }

    override suspend fun changeMembership(playlistId: String, trackIds: List<String>, add: Boolean) {
        val operation = if (add) PlaylistMutationOperation.ADD_TRACK else PlaylistMutationOperation.REMOVE_TRACK
        trackIds.distinct().filter(String::isNotBlank).forEach { trackId ->
            store.queuePlaylistMutation(
                PlaylistMutation(
                    mutationId = UUID.randomUUID().toString(),
                    playlistId = playlistId,
                    operation = operation,
                    updatedAt = System.currentTimeMillis(),
                    payload = PlaylistMutationPayload(trackId = trackId),
                ),
            )
        }
    }

    override suspend fun update(playlistId: String, name: String, artworkUri: Uri?, clearArtwork: Boolean) {
        val updatedAt = System.currentTimeMillis()
        store.queuePlaylistMutation(
            PlaylistMutation(
                UUID.randomUUID().toString(),
                playlistId,
                PlaylistMutationOperation.UPDATE,
                updatedAt,
                PlaylistMutationPayload(name = name),
            ),
        )
        artworkUri?.let { uri ->
            val staged = runCatching {
                withContext(Dispatchers.IO) { stagePlaylistArtwork(context.contentResolver, context.filesDir, uri) }
            }.getOrNull()
            staged?.let {
                store.stagePlaylistArtwork(it)
                store.queuePlaylistMutation(
                    PlaylistMutation(
                        UUID.randomUUID().toString(),
                        playlistId,
                        PlaylistMutationOperation.SET_ARTWORK,
                        updatedAt + 1,
                        PlaylistMutationPayload(artworkSha256 = it.sha256),
                    ),
                )
            }
        }
        if (clearArtwork) {
            store.queuePlaylistMutation(
                PlaylistMutation(
                    UUID.randomUUID().toString(),
                    playlistId,
                    PlaylistMutationOperation.REMOVE_ARTWORK,
                    updatedAt + 1,
                ),
            )
        }
    }

    override suspend fun removeArtwork(playlistId: String) {
        store.queuePlaylistMutation(
            PlaylistMutation(
                UUID.randomUUID().toString(),
                playlistId,
                PlaylistMutationOperation.REMOVE_ARTWORK,
                System.currentTimeMillis(),
            ),
        )
    }

    override suspend fun delete(playlistId: String) {
        if (store.discardFailedLocalPlaylist(playlistId)) return
        store.queuePlaylistMutation(
            PlaylistMutation(
                UUID.randomUUID().toString(),
                playlistId,
                PlaylistMutationOperation.DELETE,
                System.currentTimeMillis(),
            ),
        )
    }

    override suspend fun removeTrack(playlistId: String, trackId: String) {
        store.queuePlaylistMutation(
            PlaylistMutation(
                UUID.randomUUID().toString(),
                playlistId,
                PlaylistMutationOperation.REMOVE_TRACK,
                System.currentTimeMillis(),
                PlaylistMutationPayload(trackId = trackId),
            ),
        )
    }

    override suspend fun moveTrack(
        playlistId: String,
        trackId: String,
        previousTrackId: String?,
        nextTrackId: String?,
    ) {
        store.queuePlaylistMutation(
            PlaylistMutation(
                UUID.randomUUID().toString(),
                playlistId,
                PlaylistMutationOperation.MOVE_TRACK,
                System.currentTimeMillis(),
                PlaylistMutationPayload(
                    trackId = trackId,
                    previousTrackId = previousTrackId,
                    nextTrackId = nextTrackId,
                ),
            ),
        )
    }
}
