package com.amwolfstein.sistrum.library.search

import java.util.Locale
import com.amwolfstein.sistrum.domain.LibraryPolicy

/** Desktop `SearchDocumentType`; the raw value is the index `doc_type` keyword. */
internal enum class SearchDocumentType(val raw: String) {
    Track("track"),
    Album("album"),
    Artist("artist"),
    Playlist("playlist"),
    Composer("composer");

    companion object {
        fun fromRaw(raw: String): SearchDocumentType? = entries.firstOrNull { it.raw == raw }
    }
}

internal data class SearchHit(
    val id: String,
    val type: SearchDocumentType,
    val score: Double,
)

/** One indexed document. Text is already folded; raw audio and artwork are never stored. */
internal data class SearchDocument(
    val type: SearchDocumentType,
    val id: String,
    val title: String,
    val name: String = "",
    val artistNames: List<String> = emptyList(),
    val albumName: String = "",
    val genres: List<String> = emptyList(),
    val description: String = "",
) {
    companion object {
        fun track(id: String, title: String, artists: List<String>, album: String, genres: List<String>) =
            SearchDocument(
                type = SearchDocumentType.Track,
                id = id,
                title = SearchPolicy.fold(title),
                artistNames = artists.map(SearchPolicy::fold),
                albumName = SearchPolicy.fold(album),
                genres = genres.map(SearchPolicy::fold),
            )

        fun album(id: String, title: String, artists: List<String>) =
            SearchDocument(
                type = SearchDocumentType.Album,
                id = id,
                title = SearchPolicy.fold(title),
                artistNames = artists.map(SearchPolicy::fold),
            )

        fun artist(id: String, name: String): SearchDocument {
            val folded = SearchPolicy.fold(name)
            return SearchDocument(type = SearchDocumentType.Artist, id = id, title = folded, name = folded)
        }

        fun playlist(id: String, name: String, description: String) =
            SearchDocument(
                type = SearchDocumentType.Playlist,
                id = id,
                title = SearchPolicy.fold(name),
                description = SearchPolicy.fold(description),
            )

        fun composer(id: String, name: String) =
            SearchDocument(type = SearchDocumentType.Composer, id = id, title = SearchPolicy.fold(name))
    }
}

internal fun SearchDocument.fields(): List<Pair<String, String>> = listOf(
    "title" to title,
    "name" to name,
    "artist_names" to artistNames.joinToString("\n"),
    "album_name" to albumName,
    "genres" to genres.joinToString("\n"),
    "description" to description,
)

/** Desktop `bleve.go` request: folded terms, all required, every term a prefix. */
internal data class SearchQuery(val text: String) {
    val terms: List<List<String>> = SearchPolicy.fold(text)
        .replace("*", "")
        // Swift splits on `Character.isWhitespace`, which includes Unicode
        // space separators such as U+00A0. Java's `\s` does not, so a pasted
        // non-breaking space would turn two terms into one compound phrase.
        .split(Regex("[\\s\\p{Z}]+"))
        .map(SearchPolicy::tokens)
        .filter(List<String>::isNotEmpty)

    val isEmpty: Boolean get() = terms.isEmpty()

    /** FTS5 expression: each term is a quoted token sequence with its last token as prefix. */
    val expression: String
        get() = terms.joinToString(" ") { tokens -> "\"${tokens.joinToString(" ")}\"*" }

    /** The exact phrase boosted when the query has more than one whitespace-separated term. */
    val phraseExpression: String?
        get() = if (terms.size > 1) "\"${terms.flatten().joinToString(" ")}\"" else null

    companion object {
        const val Limit = 200
    }
}

internal object SearchPolicy {
    /** Desktop `LibraryPolicy.fold` then the analyzer lowercase filter. */
    fun fold(text: String): String = LibraryPolicy.fold(text).lowercase(Locale.ROOT)

    /** Runs of letters and digits. Only these reach FTS syntax, so user input cannot inject it. */
    fun tokens(text: String): List<String> =
        SearchTokenPattern.findAll(text).map(MatchResult::value).toList()

    private val SearchTokenPattern = Regex("[\\p{L}\\p{N}]+")
}

/** Desktop `PlaylistService.previewTracks`: live smart evaluation, first N in playlist order. */
internal fun interface PlaylistPreviewProvider {
    suspend fun previewTracks(id: String, limit: Int): List<com.amwolfstein.sistrum.domain.Track>
}

/** Domain rows resolved from ranked hits, in desktop order. */
internal data class LocalSearchResults(
    val tracks: List<com.amwolfstein.sistrum.domain.Track> = emptyList(),
    val albums: List<com.amwolfstein.sistrum.domain.Album> = emptyList(),
    val artists: List<com.amwolfstein.sistrum.domain.Artist> = emptyList(),
    val playlists: List<com.amwolfstein.sistrum.library.playlists.Playlist> = emptyList(),
    val composers: List<com.amwolfstein.sistrum.domain.Composer> = emptyList(),
) {
    val isEmpty: Boolean
        get() = tracks.isEmpty() && albums.isEmpty() && artists.isEmpty() &&
            playlists.isEmpty() && composers.isEmpty()
}
