package com.amwolfstein.sistrum.ui.screens

import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.library.model.metadataObject
import com.amwolfstein.sistrum.ui.libraryAlphabeticalComparator
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * In-memory text matcher kept for the library browser filters and their
 * regression vectors. The search screen itself queries the native FTS index.
 */
internal fun searchTracks(
    tracks: List<LibraryTrack>,
    query: String,
    candidateIds: Set<String>? = null,
): List<LibraryTrack> =
    searchLibrary(
        tracks,
        query,
        { track -> listOf(track.title, track.artists, track.album) + trackGenres(track) },
        { it.sortTitle },
        { it.id },
        candidateIds,
    )

internal fun <T> searchLibrary(
    items: List<T>,
    query: String,
    fields: (T) -> List<String>,
    sortName: (T) -> String,
    id: (T) -> String,
    candidateIds: Set<String>? = null,
): List<T> {
    val phrase = normalizedLibrarySearchText(query).trim()
    if (phrase.isEmpty()) return emptyList()
    val terms = searchTokens(phrase)
    return items
        .asSequence()
        .filter { candidateIds == null || id(it) in candidateIds }
        .mapNotNull { item ->
            val normalizedFields = fields(item).map(::normalizedLibrarySearchText)
            if (!terms.all { term -> normalizedFields.any { field -> searchTokens(field).any { it.startsWith(term) } } }) {
                null
            } else {
                item to
                    when {
                        normalizedFields.any { it == phrase } -> 0
                        normalizedFields.any { it.startsWith(phrase) } -> 1
                        else -> 2
                    }
            }
        }.sortedWith(
            compareBy<Pair<T, Int>> { it.second }.thenBy(libraryAlphabeticalComparator) { sortName(it.first) }.thenBy { id(it.first) },
        ).map(Pair<T, Int>::first)
        .toList()
}

private val SearchTokenPattern = Regex("[\\p{L}\\p{N}]+")

/** Mirrors Bleve's word-token matching for punctuation-delimited metadata. */
internal fun searchTokens(value: String): List<String> =
    SearchTokenPattern.findAll(normalizedLibrarySearchText(value)).map { it.value }.toList()

private fun trackGenres(track: LibraryTrack): List<String> =
    track.metadataObject().metadataValues(
        "genres",
        "genre",
        "raw_genre_names",
        "raw_genres",
        "genre_names",
    )

private fun JsonObject?.metadataValues(vararg keys: String): List<String> =
    keys.flatMap { key ->
        when (val value = this?.get(key)) {
            is JsonArray -> value.flatMap { it.metadataValues() }
            else -> value.metadataValues()
        }
    }

private fun JsonElement?.metadataValues(): List<String> =
    when (this) {
        is JsonPrimitive -> {
            listOfNotNull(contentOrNull)
        }

        is JsonObject -> {
            listOfNotNull(
                (this["name"] as? JsonPrimitive)?.contentOrNull,
                (this["title"] as? JsonPrimitive)?.contentOrNull,
                (this["description"] as? JsonPrimitive)?.contentOrNull,
            )
        }

        is JsonArray -> {
            flatMap { it.metadataValues() }
        }

        else -> {
            emptyList()
        }
    }
