package com.amwolfstein.sistrum.ui.screens

import com.amwolfstein.sistrum.domain.ArtworkSize
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.model.LibraryAlbum
import com.amwolfstein.sistrum.library.model.LibraryArtist
import com.amwolfstein.sistrum.library.model.LibraryComposer
import com.amwolfstein.sistrum.library.model.LibraryGenre
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.library.scan.LibrarySnapshot
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.logging.SistrumLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

internal data class LocalDetailSnapshot(
    val tracks: List<LibraryTrack> = emptyList(),
    val albums: List<LibraryAlbum> = emptyList(),
    val artists: List<LibraryArtist> = emptyList(),
    val composers: List<LibraryComposer> = emptyList(),
    /** Desktop `artistDetails`: track, track album-artist and album credits, by artist ID. */
    val artistTrackIds: Map<String, Set<String>> = emptyMap(),
    val genres: List<LibraryGenre> = emptyList(),
    /** Desktop `homeOverview()`: the three Home carousels, in ranking order. */
    val recentlyPlayed: List<LibraryTrack> = emptyList(),
    val mostListened: List<LibraryTrack> = emptyList(),
    val leastListened: List<LibraryTrack> = emptyList(),
    /** The last read failed; [tracks] and friends still hold the previous rows. */
    val failed: Boolean = false,
)

/**
 * The one source for Home, the library pages and their details: rows from the
 * local database. The last snapshot stays visible while the library is busy,
 * and favorites and counted plays reload it without waiting for a scan.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class LocalDetailSnapshots(
    private val library: LocalLibraryRepository,
    private val artwork: DiskArtworkCache,
    private val updates: StateFlow<LibrarySnapshot>?,
    private val favoriteChanges: Flow<Unit> = emptyFlow(),
) {
    private sealed interface Change {
        data class Snapshot(
            val value: LibrarySnapshot,
        ) : Change

        data object Favorites : Change
    }

    private val retries = MutableStateFlow(0)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Loads only while a screen subscribes. Retained view models keep
     * this instance across Activity recreation, so it is never closed; with no
     * subscriber it collects nothing and keeps the last rows.
     */
    val state: StateFlow<LocalDetailSnapshot?> =
        if (updates == null) {
            MutableStateFlow(null)
        } else {
            var current: LocalDetailSnapshot? = null
            merge(
                updates.map { Change.Snapshot(it) },
                favoriteChanges.map { Change.Favorites },
                com.amwolfstein.sistrum.library.artwork.LocalArtworkEvents.changes
                    .map { Change.Favorites },
                com.amwolfstein.sistrum.library.listening.LocalPlayCountEvents.changes
                    .map { Change.Favorites },
                retries.drop(1).map { Change.Favorites },
            )
                // A busy scan or index rebuild must not blank an open page, but
                // the first read happens even while one is running.
                .filterNot { it is Change.Snapshot && it.value.busy && current != null }
                .map {
                    val next =
                        try {
                            load()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            SistrumLog.w("LocalLibrary", "Reading the library failed: ${error.javaClass.simpleName}")
                            (current ?: LocalDetailSnapshot()).copy(failed = true)
                        }
                    next.also { current = it }
                }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)
        }

    fun retry() {
        retries.value++
    }

    // Playback order straight from the local library, whether or not any screen is loaded.
    suspend fun artistTrackIds(id: String): List<String> = trackIds { library.artistPlaybackTracks(id) }

    suspend fun genreTrackIds(id: String): List<String> = trackIds { library.genrePlaybackTracks(id) }

    suspend fun composerTrackIds(id: String): List<String> = trackIds { library.composerPlaybackTracks(id) }

    private suspend fun trackIds(read: suspend () -> List<com.amwolfstein.sistrum.domain.Track>): List<String> =
        withContext(Dispatchers.IO) { read().map { it.id } }

    private suspend fun load(): LocalDetailSnapshot {
        val tracks = library.allTracks()
        val albums = library.allAlbums()
        val albumCredits = albums.associate { album -> album.id to album.artists.map { it.id } }
        val trackArtwork = tracks.associate { it.id to artworkPath(it.artworkKey) }
        val artistTrackIds = mutableMapOf<String, MutableSet<String>>()
        // An artist, genre or composer was added when its first track was.
        val artistAdded = mutableMapOf<String, Long>()
        val artistNewestCover = mutableMapOf<String, ArtistTrackCover>()
        val genreAdded = mutableMapOf<String, Long>()
        val composerAdded = mutableMapOf<String, Long>()

        fun MutableMap<String, Long>.earliest(
            id: String,
            value: Long?,
        ) {
            if (value != null) merge(id, value, ::minOf)
        }
        for (track in tracks) {
            val credited =
                track.artists.map { it.id } + track.albumArtists.map { it.id } +
                    albumCredits[track.albumID].orEmpty()
            val cover =
                trackArtwork[track.id]?.let { path ->
                    ArtistTrackCover(
                        path = path,
                        releaseDate =
                            track.releaseDate.takeIf(String::isNotBlank)
                                ?: track.originalDate.takeIf(String::isNotBlank)
                                ?: track.albumReleaseDate.takeIf(String::isNotBlank)
                                ?: track.albumOriginalDate.takeIf(String::isNotBlank),
                        dateAdded = track.dateAdded,
                        trackId = track.id,
                    )
                }
            for (artistId in credited) {
                artistTrackIds.getOrPut(artistId) { mutableSetOf() }.add(track.id)
                artistAdded.earliest(artistId, track.dateAdded)
                if (cover != null) {
                    val current = artistNewestCover[artistId]
                    if (current == null || NewestTrackCoverOrder.compare(cover, current) > 0) {
                        artistNewestCover[artistId] = cover
                    }
                }
            }
            track.genres.forEach { genreAdded.earliest(it.id, track.dateAdded) }
            track.composers.forEach { composerAdded.earliest(it.id, track.dateAdded) }
        }
        val artistKeys = library.allArtistArtworks().associate { it.id to it.key }
        val mapped = tracks.map { it.toLibraryTrack(trackArtwork[it.id]) }
        val byId = mapped.associateBy { it.id }

        fun ranked(rows: List<Track>) = rows.map { byId[it.id] ?: it.toLibraryTrack(artworkPath(it.artworkKey)) }
        val overview = library.homeOverview()
        return LocalDetailSnapshot(
            tracks = mapped,
            albums = albums.map { it.toLibraryAlbum(artworkPath(it.artworkKey)) },
            artists =
                library.allArtists().map { artist ->
                    // A saved, local or fetched artist image wins; after that the artist
                    // borrows the cover of the newest song they have in the library.
                    val saved = artworkPath(artistKeys[artist.id])
                    artist
                        .toLibraryArtist(saved ?: artistNewestCover[artist.id]?.path)
                        .copy(createdAt = addedAt(artistAdded[artist.id]))
                },
            composers =
                library.allComposers().map {
                    it.toLibraryComposer().copy(createdAt = addedAt(composerAdded[it.id]))
                },
            artistTrackIds = artistTrackIds,
            genres =
                library.allGenres().map {
                    LibraryGenre(id = it.id, name = it.name, createdAt = addedAt(genreAdded[it.id]), sortName = it.name)
                },
            recentlyPlayed = ranked(overview.recentlyPlayed),
            mostListened = ranked(overview.mostListened),
            leastListened = ranked(overview.leastListened),
        )
    }

    private fun artworkPath(key: String?): String? {
        if (key.isNullOrBlank()) return null
        return artwork.artworkFile(key, ArtworkSize.Medium)?.absolutePath ?: artwork.artworkFile(key)?.absolutePath
    }
}

private data class ArtistTrackCover(
    val path: String,
    val releaseDate: String?,
    val dateAdded: Long?,
    val trackId: String,
)

/** Newest release first; tracks without a release date fall back to when they were added. */
private val NewestTrackCoverOrder =
    compareBy<ArtistTrackCover>(
        { it.releaseDate },
        { it.dateAdded },
        { it.trackId },
    )
