package com.amwolfstein.sistrum.domain

/**
 * Domain entities from the pinned desktop `Airmedy/Domain/Library/Library.swift`.
 *
 * A track keeps both its raw tag strings and the entities split from them. The
 * raw fields are the authority when library delimiters change.
 */
data class Track(
    var id: String = "",
    var path: String = "",
    var title: String = "",
    var sortTitle: String = "",
    var albumID: String? = null,
    var albumTitle: String = "",
    var albumSortTitle: String = "",
    var dateAdded: Long? = null,
    var playCount: Int = 0,
    var releaseDate: String = "",
    var originalDate: String = "",
    var albumReleaseDate: String = "",
    var albumOriginalDate: String = "",
    var trackNumber: Int = 0,
    var totalTracks: Int = 0,
    var discNumber: Int = 0,
    var totalDiscs: Int = 0,
    var duration: Int = 0,
    var bitrate: Int = 0,
    var sampleRate: Int = 0,
    var bitDepth: Int = 0,
    var format: String = "",
    var codec: String = "",
    var artworkKey: String = "",
    var rawArtistNames: String = "",
    var artists: List<ArtistReference> = emptyList(),
    var rawAlbumArtistNames: String = "",
    var albumArtists: List<ArtistReference> = emptyList(),
    var rawGenreNames: String = "",
    var genres: List<Genre> = emptyList(),
    var rawComposerNames: String = "",
    var composers: List<Composer> = emptyList(),
    var copyright: String = "",
    var bpm: Int = 0,
    var label: String = "",
    var isrc: String = "",
    var otherMetadata: String = "{}",
    var fileSize: Long = 0,
    var mtime: Long = 0,
    var isFavorite: Boolean = false,
)

data class ArtistReference(
    val id: String,
    val name: String,
)

data class Artist(
    val id: String,
    val name: String,
    val normalizationKey: String,
    val sortName: String,
)

data class Genre(
    val id: String,
    val name: String,
    val normalizationKey: String,
)

data class Composer(
    val id: String,
    val name: String,
    val normalizationKey: String,
)

data class Album(
    var id: String = "",
    var title: String = "",
    var sortTitle: String = "",
    var normalizationKey: String = "",
    var releaseDate: String = "",
    var originalDate: String = "",
    var copyright: String = "",
    var artworkKey: String = "",
    var artists: List<Artist> = emptyList(),
    var dateAdded: Long? = null,
)

data class MetadataRead(
    var track: Track,
    var album: Album,
    var artwork: ByteArray? = null,
    var lyrics: String = "",
)

data class TrackImport(
    var track: Track,
    var album: Album,
    var artists: List<Artist>,
    var albumArtists: List<Artist>,
    var genres: List<Genre>,
    var composers: List<Composer>,
    var lyrics: String,
)

data class WatchedFolder(
    val id: String,
    val path: String,
)

/** Resized artwork variants kept beside each original (desktop `sm` / `md`). */
enum class ArtworkSize(
    val rawValue: String,
) {
    Small("sm"),
    Medium("md"),
}

interface ArtworkCache {
    suspend fun original(key: String): ByteArray?

    suspend fun save(data: ByteArray): String

    suspend fun artwork(
        key: String,
        size: ArtworkSize,
    ): ByteArray?

    suspend fun cleanup(activeKeys: suspend () -> Set<String>)
}
