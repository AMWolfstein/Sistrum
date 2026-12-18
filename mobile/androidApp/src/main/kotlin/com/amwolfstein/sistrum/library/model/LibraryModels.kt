package com.amwolfstein.sistrum.library.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

/** Display models shared by the local library, home and detail screens. */
data class LibraryTrack(
    val id: String = "",
    val title: String,
    val artists: String,
    val album: String = "",
    val albumId: String = "",
    val artworkKey: String? = null,
    val playCount: Int = 0,
    val createdAt: String = "",
    val updatedAt: String = "",
    val discNumber: Int = 0,
    val trackNumber: Int = 0,
    val syncOrder: Int = 0,
    /** Canonical metadata JSON for display details. */
    val metadataJson: String = "{}",
    val artworkPath: String? = null,
    val audioPath: String? = null,
    val sortTitle: String = "",
    val sortArtists: String = "",
    val duration: Int = 0,
    val albumSortTitle: String = "",
    val releaseDate: String = "",
    val originalDate: String = "",
    val rawAlbumArtistNames: String = "",
    val rawComposerNames: String = "",
    val albumReleaseDate: String = "",
    val albumOriginalDate: String = "",
) {
    val releaseDateForSorting: String? get() =
        releaseDate.takeUnless(String::isBlank)
            ?: originalDate.takeUnless(String::isBlank)
            ?: albumReleaseDate.takeUnless(String::isBlank)

    val originalDateForSorting: String? get() =
        originalDate.takeUnless(String::isBlank)
            ?: releaseDate.takeUnless(String::isBlank)
            ?: albumOriginalDate.takeUnless(String::isBlank)
            ?: albumReleaseDate.takeUnless(String::isBlank)

    val yearForSorting: Int get() =
        releaseYear(releaseDate).takeIf { it > 0 }
            ?: releaseYear(originalDate).takeIf { it > 0 }
            ?: releaseYear(albumReleaseDate)
}

data class LibraryPlaylist(
    val id: String,
    val name: String,
    val trackIds: List<String>,
    val metadataJson: String,
    val isSmart: Boolean = false,
    val pinned: Boolean = false,
    /** Local playlist cover resolved from the artwork cache. */
    val artworkPath: String? = null,
    /** First preview tracks' artwork in playlist order, for the desktop-style mosaic. */
    val artworkPaths: List<String> = emptyList(),
) {
    val isFavorite: Boolean get() = id == "favorites"
    val isManual: Boolean get() = !isFavorite && !isSmart
}

/** True for a smart playlist document, whose membership is read-only. */
internal fun isSmartDocument(rawJson: String): Boolean {
    val root = runCatching { Json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
    val value = (root?.get("playlist") as? JsonObject ?: root)?.get("is_smart") as? JsonPrimitive
    return value?.contentOrNull == "true"
}

/** Reads non-indexed metadata without requiring a Room schema change. */
fun LibraryTrack.metadataObject(): JsonObject? =
    runCatching {
        Json.parseToJsonElement(metadataJson) as? JsonObject
    }.getOrNull()

data class LibraryArtist(
    val id: String,
    val name: String,
    val createdAt: String = "",
    val artworkPath: String? = null,
    val sortName: String = "",
)

data class LibraryAlbum(
    val id: String,
    val title: String,
    val artist: String = "",
    val copyright: String = "",
    val createdAt: String = "",
    val artworkPath: String? = null,
    /** Desktop `YYYY`, `YYYY-MM` or `YYYY-MM-DD`; empty when unknown. */
    val releaseDate: String = "",
    /** Falls back to the release date, as on desktop. */
    val originalDate: String = "",
    val sortTitle: String = "",
    val sortArtist: String = "",
    /** Album artists as ID to name, for the detail header links. */
    val artistLinks: List<Pair<String, String>> = emptyList(),
) {
    /** The displayed Year derives from the release date. */
    val year: Int get() = releaseYear(releaseDate)
}

/** The leading four-digit year of a partial date, or 0. */
internal fun releaseYear(date: String): Int = date.takeIf { it.length >= 4 && it.take(4).all(Char::isDigit) }?.take(4)?.toInt() ?: 0

data class LibraryGenre(
    val id: String,
    val name: String,
    val createdAt: String = "",
    val sortName: String = "",
)

data class LibraryComposer(
    val id: String,
    val name: String,
    val createdAt: String = "",
    val artworkPath: String? = null,
    val sortName: String = "",
)

internal data class LibraryTrackRow(
    val id: String,
    val title: String,
    val artists: String,
    val album: String,
    val albumId: String = "",
    val artworkKey: String?,
    val playCount: Int,
    val createdAt: String,
    val discNumber: Int = 0,
    val trackNumber: Int = 0,
    val syncOrder: Int = 0,
    val artworkPath: String?,
    val audioPath: String?,
    val rawJson: String,
)

internal fun trackDisplayTitle(value: String): String = value.ifBlank { "Unknown song" }

internal fun trackDisplayArtists(value: String): String = value.ifBlank { "Unknown artist" }

internal fun libraryArtistsFrom(
    tracks: List<LibraryTrackRow>,
    artworkPaths: Map<String, String>,
): List<LibraryArtist> {
    val artists = linkedMapOf<String, LibraryArtist>()
    tracks.forEach { track ->
        val root =
            runCatching { Json.parseToJsonElement(track.rawJson) as? JsonObject }.getOrNull()
                ?: return@forEach
        ((root["artists"] as? JsonArray).orEmpty()).forEach { value ->
            val artist = value as? JsonObject ?: return@forEach
            val id = artist.string("id")?.takeIf(String::isNotBlank) ?: return@forEach
            val name =
                artist
                    .string("name")
                    ?.trim()
                    .orEmpty()
                    .takeIf(String::isNotEmpty) ?: return@forEach
            val artworkKey =
                artist.string("artwork_key")?.takeIf(String::isNotBlank)
                    ?: listOf("artwork_key_manual", "artwork_key_local", "artwork_key_online")
                        .firstNotNullOfOrNull { key -> artist.string(key)?.takeIf(String::isNotBlank) }
            val candidate =
                LibraryArtist(
                    id = id,
                    name = name,
                    sortName = artist.string("sort_name").orEmpty(),
                    createdAt = artist.string("created_at").orEmpty(),
                    artworkPath = artworkKey?.let(artworkPaths::get),
                )
            artists[id] = artists[id]?.let { existing ->
                existing.copy(
                    sortName = existing.sortName.ifBlank { candidate.sortName },
                    artworkPath = existing.artworkPath ?: candidate.artworkPath,
                    createdAt =
                        listOf(existing.createdAt, candidate.createdAt)
                            .filter(String::isNotBlank)
                            .minOrNull()
                            .orEmpty(),
                )
            } ?: candidate
        }
    }
    return artists.values.toList()
}

internal fun libraryAlbumsFrom(
    tracks: List<LibraryTrackRow>,
    artworkPaths: Map<String, String>,
): List<LibraryAlbum> {
    val albums = linkedMapOf<String, LibraryAlbum>()
    tracks.forEach { track ->
        val root =
            runCatching { Json.parseToJsonElement(track.rawJson) as? JsonObject }.getOrNull()
                ?: return@forEach
        val album = root["album"] as? JsonObject ?: return@forEach
        val id = album.string("id")?.takeIf(String::isNotBlank) ?: return@forEach
        val title =
            album
                .string("title")
                ?.trim()
                .orEmpty()
                .takeIf(String::isNotEmpty) ?: return@forEach
        val candidate =
            LibraryAlbum(
                id = id,
                title = title,
                sortTitle = album.string("sort_title").orEmpty(),
                artist = root.arrayNames("album_artists").ifBlank { root.arrayNames("artists") },
                copyright = album.string("copyright").orEmpty(),
                sortArtist = root.arraySortNames("album_artists").ifBlank { root.arraySortNames("artists") },
                createdAt = album.string("created_at").orEmpty().ifBlank { track.createdAt },
                artworkPath = album.string("artwork_key")?.takeIf(String::isNotBlank)?.let(artworkPaths::get),
                releaseDate = album.string("release_date").orEmpty(),
                originalDate = album.string("original_date").orEmpty().ifBlank { album.string("release_date").orEmpty() },
            )
        albums[id] = albums[id]?.let { existing ->
            existing.copy(
                sortTitle = existing.sortTitle.ifBlank { candidate.sortTitle },
                artist = existing.artist.ifBlank { candidate.artist },
                copyright = existing.copyright.ifBlank { candidate.copyright },
                sortArtist = existing.sortArtist.ifBlank { candidate.sortArtist },
                artworkPath = existing.artworkPath ?: candidate.artworkPath,
                createdAt =
                    listOf(existing.createdAt, candidate.createdAt)
                        .filter(String::isNotBlank)
                        .minOrNull()
                        .orEmpty(),
                releaseDate = existing.releaseDate.ifBlank { candidate.releaseDate },
                originalDate = existing.originalDate.ifBlank { candidate.originalDate },
            )
        } ?: candidate
    }
    return albums.values.toList()
}

internal fun libraryGenresFrom(tracks: List<LibraryTrackRow>): List<LibraryGenre> {
    val genres = linkedMapOf<String, LibraryGenre>()
    tracks.forEach { track ->
        val root =
            runCatching { Json.parseToJsonElement(track.rawJson) as? JsonObject }.getOrNull()
                ?: return@forEach

        fun addGenre(
            id: String,
            rawName: String,
            sortName: String,
            createdAt: String,
        ) {
            val name = rawName.trim()
            if (id.isBlank() || name.isBlank()) return
            val candidate =
                LibraryGenre(
                    id = id,
                    name = name,
                    sortName = sortName,
                    createdAt = createdAt,
                )
            genres[id] = genres[id]?.let { existing ->
                existing.copy(
                    sortName = existing.sortName.ifBlank { candidate.sortName },
                    createdAt =
                        listOf(existing.createdAt, candidate.createdAt)
                            .filter(String::isNotBlank)
                            .minOrNull()
                            .orEmpty(),
                )
            } ?: candidate
        }

        (root["genres"] as? JsonArray).orEmpty().forEach { value ->
            val genre = value as? JsonObject ?: return@forEach
            addGenre(
                genre.string("id").orEmpty(),
                genre.string("name") ?: genre.string("title") ?: "",
                genre.string("normalization_key").orEmpty(),
                genre.string("created_at").orEmpty().ifBlank { track.createdAt },
            )
        }
    }
    return genres.values.toList()
}

internal fun libraryComposersFrom(
    tracks: List<LibraryTrackRow>,
    artworkPaths: Map<String, String>,
): List<LibraryComposer> {
    val composers = linkedMapOf<String, LibraryComposer>()
    val composerIdsByName = mutableMapOf<String, String>()
    tracks.forEach { track ->
        val root =
            runCatching { Json.parseToJsonElement(track.rawJson) as? JsonObject }.getOrNull()
                ?: return@forEach

        fun addComposer(
            rawId: String,
            rawName: String,
            sortName: String,
            artworkKey: String?,
            createdAt: String,
        ) {
            val name = rawName.trim()
            if (rawId.isBlank() || name.isBlank()) return
            val canonicalName = name.lowercase(Locale.ROOT)
            val previousId = composerIdsByName[canonicalName]
            val id = rawId
            val candidate =
                LibraryComposer(
                    id = id,
                    name = name,
                    sortName = sortName,
                    createdAt = createdAt,
                    artworkPath = artworkKey?.let(artworkPaths::get),
                )
            val existing =
                when {
                    previousId == id -> composers[id]
                    previousId != null -> composers.remove(previousId)
                    else -> composers.remove(id)
                }
            composers[id] = existing?.let { existing ->
                existing.copy(
                    sortName = existing.sortName.ifBlank { candidate.sortName },
                    artworkPath = existing.artworkPath ?: candidate.artworkPath,
                    createdAt =
                        listOf(existing.createdAt, candidate.createdAt)
                            .filter(String::isNotBlank)
                            .minOrNull()
                            .orEmpty(),
                )
            } ?: candidate
            composerIdsByName[canonicalName] = id
        }

        (root["composers"] as? JsonArray).orEmpty().forEach { value ->
            val composer = value as? JsonObject ?: return@forEach
            val artworkKey =
                composer.string("artwork_key")?.takeIf(String::isNotBlank)
                    ?: listOf("artwork_key_manual", "artwork_key_local", "artwork_key_online")
                        .firstNotNullOfOrNull { key -> composer.string(key)?.takeIf(String::isNotBlank) }
            addComposer(
                composer.string("id").orEmpty(),
                composer.string("name") ?: composer.string("title") ?: "",
                composer.string("normalization_key").orEmpty(),
                artworkKey,
                composer.string("created_at").orEmpty().ifBlank { track.createdAt },
            )
        }
    }
    return composers.values.toList()
}

private fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.arrayNames(name: String): String =
    ((this[name] as? JsonArray).orEmpty())
        .mapNotNull { (it as? JsonObject)?.string("name")?.trim()?.takeIf(String::isNotEmpty) }
        .joinToString(", ")

private fun JsonObject.arraySortNames(name: String): String =
    ((this[name] as? JsonArray).orEmpty())
        .mapNotNull { (it as? JsonObject)?.string("sort_name")?.trim()?.takeIf(String::isNotEmpty) }
        .joinToString(", ")
