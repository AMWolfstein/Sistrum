package me.misa198.airmedy.ui.screens

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import me.misa198.airmedy.domain.ArtworkSize
import me.misa198.airmedy.library.metadata.DiskArtworkCache
import me.misa198.airmedy.library.scan.LibrarySnapshot
import me.misa198.airmedy.library.storage.LocalLibraryRepository
import me.misa198.airmedy.sync.LibraryAlbum
import me.misa198.airmedy.sync.LibraryArtist
import me.misa198.airmedy.sync.LibraryComposer
import me.misa198.airmedy.sync.LibraryTrack

internal data class LocalDetailSnapshot(
    val tracks: List<LibraryTrack> = emptyList(),
    val albums: List<LibraryAlbum> = emptyList(),
    val artists: List<LibraryArtist> = emptyList(),
    val composers: List<LibraryComposer> = emptyList(),
    /** Desktop `artistDetails`: track, track album-artist and album credits, by artist ID. */
    val artistTrackIds: Map<String, Set<String>> = emptyMap(),
)

/**
 * Local rows for the detail screens. Search resolves native IDs, while the
 * existing detail view models still carry the sync mirror; for an ID that
 * exists locally the native snapshot is the single source, exactly like the
 * desktop detail pages. The last snapshot stays visible while the library is
 * busy, and favorites reload it without waiting for a scan.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class LocalDetailSnapshots(
    private val library: LocalLibraryRepository,
    private val artwork: DiskArtworkCache,
    private val updates: StateFlow<LibrarySnapshot>?,
    private val favoriteChanges: Flow<Unit> = emptyFlow(),
) {
    private sealed interface Change {
        data class Snapshot(val value: LibrarySnapshot) : Change
        data object Favorites : Change
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Loads only while a detail screen subscribes. Retained view models keep
     * this instance across Activity recreation, so it is never closed; with no
     * subscriber it collects nothing and keeps the last rows.
     */
    val state: StateFlow<LocalDetailSnapshot?> =
        if (updates == null) {
            MutableStateFlow(null)
        } else {
            merge(
                updates.map { Change.Snapshot(it) },
                favoriteChanges.map { Change.Favorites },
                me.misa198.airmedy.library.artwork.LocalArtworkEvents.changes.map { Change.Favorites },
            )
                // A busy scan or index rebuild must not blank an open detail page.
                .filterNot { it is Change.Snapshot && it.value.busy }
                .map { load() }
                .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)
        }

    private suspend fun load(): LocalDetailSnapshot {
        val tracks = library.allTracks()
        val albums = library.allAlbums()
        val albumCredits = albums.associate { album -> album.id to album.artists.map { it.id } }
        val artistTrackIds = mutableMapOf<String, MutableSet<String>>()
        for (track in tracks) {
            val credited = track.artists.map { it.id } + track.albumArtists.map { it.id } +
                albumCredits[track.albumID].orEmpty()
            for (artistId in credited) artistTrackIds.getOrPut(artistId) { mutableSetOf() }.add(track.id)
        }
        val artistKeys = library.allArtistArtworks().associate { it.id to it.key }
        return LocalDetailSnapshot(
            tracks = tracks.map { it.toLibraryTrack(artworkPath(it.artworkKey)) },
            albums = albums.map { it.toLibraryAlbum(artworkPath(it.artworkKey)) },
            artists = library.allArtists().map { it.toLibraryArtist(artworkPath(artistKeys[it.id])) },
            composers = library.allComposers().map { it.toLibraryComposer() },
            artistTrackIds = artistTrackIds,
        )
    }

    private fun artworkPath(key: String?): String? {
        if (key.isNullOrBlank()) return null
        return artwork.artworkFile(key, ArtworkSize.Medium)?.absolutePath ?: artwork.artworkFile(key)?.absolutePath
    }
}

internal fun <T> mergeById(local: List<T>, synced: List<T>, id: (T) -> String): List<T> {
    if (local.isEmpty()) return synced
    val localIds = local.mapTo(mutableSetOf(), id)
    return local + synced.filter { id(it) !in localIds }
}
