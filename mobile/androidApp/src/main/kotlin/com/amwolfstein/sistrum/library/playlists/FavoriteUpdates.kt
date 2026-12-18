package com.amwolfstein.sistrum.library.playlists

import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.library.model.metadataObject
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.ui.screens.isFavorite
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Favorite writes from screens that hold track IDs only. The local library is
 * the single authority; an ID it does not hold is left alone.
 */
internal class FavoriteUpdates(
    private val localTrackIds: suspend (Collection<String>) -> Set<String>,
    private val updateLocal: suspend (String, Boolean) -> Boolean,
) {
    /** Returns true when the local database held the track. */
    suspend fun set(
        trackId: String,
        favorite: Boolean,
    ): Boolean {
        if (trackId.isBlank() || trackId !in localTrackIds(listOf(trackId))) return false
        updateLocal(trackId, favorite)
        return true
    }

    /** Album batch: one lookup for the whole set. */
    suspend fun setAll(
        trackIds: Collection<String>,
        favorite: Boolean,
    ) {
        val ids = trackIds.distinct().filter(String::isNotBlank)
        if (ids.isEmpty()) return
        val local = localTrackIds(ids)
        for (trackId in ids) if (trackId in local) updateLocal(trackId, favorite)
    }
}

/**
 * Track rows as the player should show them: the flag comes from the same place
 * [FavoriteUpdates] writes it, also before the rows themselves are reread.
 */
internal fun overlayLocalFavorites(
    rows: List<LibraryTrack>,
    local: Map<String, Boolean>,
): List<LibraryTrack> =
    rows.map { track ->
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
): Flow<Map<String, Boolean>> =
    merge(
        service.favoriteChanges(),
        service.snapshot.map { it.revision }.distinctUntilChanged(),
    ).conflate()
        .map { library.favorites() }
        .distinctUntilChanged()
