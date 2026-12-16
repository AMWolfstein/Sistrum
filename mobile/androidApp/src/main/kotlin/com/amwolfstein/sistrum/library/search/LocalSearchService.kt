package com.amwolfstein.sistrum.library.search

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.amwolfstein.sistrum.library.playlists.LocalPlaylistRepository
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository

/**
 * Desktop `SearchService`: resolve ranked index hits to committed library rows.
 * A stale hit whose entity disappeared is skipped instead of failing.
 */
internal interface SearchProvider {
    suspend fun search(text: String): LocalSearchResults
}

internal class LocalSearchService(
    private val library: LocalLibraryRepository,
    private val playlists: LocalPlaylistRepository,
) : SearchProvider {
    override suspend fun search(text: String): LocalSearchResults {
        val query = SearchQuery(text)
        if (query.isEmpty) return LocalSearchResults()
        val hits = library.searchHits(query)
        currentCoroutineContext().ensureActive()

        val seen = HashSet<String>()
        val ids = linkedMapOf<SearchDocumentType, MutableList<String>>()
        for (hit in hits) {
            if (seen.add("${hit.type.raw}:${hit.id}")) {
                ids.getOrPut(hit.type) { mutableListOf() }.add(hit.id)
            }
        }
        currentCoroutineContext().ensureActive()

        val tracks = ordered(ids[SearchDocumentType.Track], library::playbackTracks) { it.id }
        val albums = ordered(ids[SearchDocumentType.Album], library::albumsByIds) { it.id }
        val artists = ordered(ids[SearchDocumentType.Artist], library::artistsByIds) { it.id }
        val playlists = ordered(ids[SearchDocumentType.Playlist], playlists::playlistsByIds) { it.id }
        val composers = ordered(ids[SearchDocumentType.Composer], library::composersByIds) { it.id }
        return LocalSearchResults(
            tracks = tracks,
            albums = albums,
            artists = artists,
            playlists = playlists,
            composers = composers,
        )
    }

    private suspend fun <T> ordered(
        wanted: List<String>?,
        load: suspend (List<String>) -> List<T>,
        id: (T) -> String,
    ): List<T> {
        if (wanted.isNullOrEmpty()) return emptyList()
        val found = load(wanted).associateBy(id)
        currentCoroutineContext().ensureActive()
        return wanted.mapNotNull(found::get)
    }
}
