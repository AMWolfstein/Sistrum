package me.misa198.airmedy.library.playlists

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.misa198.airmedy.library.scan.LibraryService
import me.misa198.airmedy.library.storage.LocalLibraryRepository
import me.misa198.airmedy.sync.LibraryTrack
import me.misa198.airmedy.sync.metadataObject
import me.misa198.airmedy.ui.screens.isFavorite

/**
 * Small transition boundary between the local favorite authority and the
 * legacy sync mirror. Local tracks always write through [LibraryService];
 * tracks that only exist in the sync mirror keep using the old desktop
 * mutation path until T020/T023 move those screens and convert the data.
 *
 * Remove this bridge with the sync-mirror fallback when the browse screens
 * read local tracks.
 */
internal class FavoriteUpdates(
    private val localTrackIds: suspend (Collection<String>) -> Set<String>,
    private val updateLocal: suspend (String, Boolean) -> Boolean,
    private val updateLegacy: suspend (String, Boolean) -> Unit,
    private val onLegacyUpdated: suspend (String, Boolean) -> Unit = { _, _ -> },
) {
    /** Returns true when the local database held the track. */
    suspend fun set(trackId: String, favorite: Boolean): Boolean {
        if (trackId.isBlank()) return false
        val local = trackId in localTrackIds(listOf(trackId))
        if (local) {
            updateLocal(trackId, favorite)
        } else {
            updateLegacy(trackId, favorite)
            onLegacyUpdated(trackId, favorite)
        }
        return local
    }

    /** Album batch: one lookup and one sync path decision for the whole set. */
    suspend fun setAll(trackIds: Collection<String>, favorite: Boolean) {
        val ids = trackIds.distinct().filter(String::isNotBlank)
        if (ids.isEmpty()) return
        val local = localTrackIds(ids)
        for (trackId in ids) {
            if (trackId in local) {
                updateLocal(trackId, favorite)
            } else {
                updateLegacy(trackId, favorite)
                onLegacyUpdated(trackId, favorite)
            }
        }
    }
}

/**
 * Mirror tracks as the player should show them: for a track the local library
 * holds, the flag comes from the same place [FavoriteUpdates] writes it.
 */
internal fun overlayLocalFavorites(mirror: List<LibraryTrack>, local: Map<String, Boolean>): List<LibraryTrack> =
    mirror.map { track ->
        val favorite = local[track.id]
        if (favorite == null || favorite == track.isFavorite()) {
            track
        } else {
            val root = track.metadataObject() ?: JsonObject(emptyMap())
            track.copy(metadataJson = JsonObject(root + ("is_favorite" to JsonPrimitive(favorite))).toString())
        }
    }

/**
 * Local favorite flags, read again after each favorite write and library change.
 * The tracks table is native SQLite, so Room cannot observe it.
 */
internal fun localFavoritesFlow(
    library: LocalLibraryRepository,
    service: LibraryService,
): Flow<Map<String, Boolean>> = merge(
    service.favoriteChanges(),
    service.snapshot.map { it.revision }.distinctUntilChanged(),
)
    .conflate()
    .map { library.favorites() }
    .distinctUntilChanged()
