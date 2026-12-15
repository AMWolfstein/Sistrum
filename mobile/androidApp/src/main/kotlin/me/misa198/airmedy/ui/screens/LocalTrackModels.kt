package me.misa198.airmedy.ui.screens

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import me.misa198.airmedy.domain.Track
import me.misa198.airmedy.library.metadata.MetadataFallbacks
import me.misa198.airmedy.library.model.LibraryTrack

/** Maps a hydrated native track to the display DTO the Compose screens share. */
internal fun Track.toLibraryTrack(artworkPath: String?): LibraryTrack {
    val metadata = buildJsonObject {
        put("duration", duration)
        put("is_favorite", isFavorite)
        put("album", albumTitle)
        put("artwork_key", artworkKey)
        // The player quality badge and the track info sheet read these.
        put("format", format)
        put("codec", codec)
        put("bitrate", bitrate)
        put("sample_rate", sampleRate)
        put("bit_depth", bitDepth)
        put("file_size", fileSize)
        put("raw_artist_names", rawArtistNames)
        put("raw_genre_names", rawGenreNames)
        put("raw_composer_names", rawComposerNames)
        put("release_date", releaseDate)
        put("original_date", originalDate)
        put("disc_number", discNumber)
        put("total_discs", totalDiscs)
        put("track_number", trackNumber)
        put("total_tracks", totalTracks)
        put("label", label)
        put("copyright", copyright)
        put("isrc", isrc)
        put("bpm", bpm)
        putJsonArray("artists") {
            for (artist in artists) {
                add(buildJsonObject {
                    put("id", artist.id)
                    put("name", artist.name)
                })
            }
        }
        putJsonArray("genres") {
            for (genre in genres) {
                add(buildJsonObject {
                    put("id", genre.id)
                    put("name", genre.name)
                })
            }
        }
        putJsonArray("composers") {
            for (composer in composers) {
                add(buildJsonObject {
                    put("id", composer.id)
                    put("name", composer.name)
                })
            }
        }
    }
    return LibraryTrack(
        id = id,
        // Desktop shows the file name for a file without a title tag.
        title = MetadataFallbacks.displayTitle(this),
        artists = artists.joinToString(", ") { it.name },
        album = albumTitle,
        albumId = albumID.orEmpty(),
        artworkKey = artworkKey.takeIf { it.isNotEmpty() },
        playCount = playCount,
        createdAt = addedAt(dateAdded),
        metadataJson = metadata.toString(),
        artworkPath = artworkPath,
        audioPath = path,
        sortTitle = sortTitle,
        discNumber = discNumber,
        trackNumber = trackNumber,
        duration = duration,
        sortArtists = artists.joinToString(", ") { it.name },
        albumSortTitle = albumSortTitle,
        releaseDate = releaseDate,
        originalDate = originalDate,
        rawAlbumArtistNames = rawAlbumArtistNames,
        rawComposerNames = rawComposerNames,
        albumReleaseDate = albumReleaseDate,
        albumOriginalDate = albumOriginalDate,
    )
}

private val AddedAtFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
    .withZone(ZoneOffset.UTC)

/** Fixed width, so the text order of two values is their time order. */
internal fun addedAt(millis: Long?): String = millis?.let { AddedAtFormat.format(Instant.ofEpochMilli(it)) }.orEmpty()

internal fun me.misa198.airmedy.domain.Album.toLibraryAlbum(artworkPath: String?): me.misa198.airmedy.library.model.LibraryAlbum =
    me.misa198.airmedy.library.model.LibraryAlbum(
        id = id,
        title = title,
        artist = artists.joinToString(", ") { it.name },
        copyright = copyright,
        artworkPath = artworkPath,
        artistLinks = artists.map { it.id to it.name },
        // Desktop sorts by the title when the file carries no sort tag.
        sortTitle = sortTitle.ifBlank { title },
        sortArtist = artists.firstOrNull()?.let { it.sortName.ifBlank { it.name } }.orEmpty(),
        createdAt = addedAt(dateAdded),
        releaseDate = releaseDate,
        originalDate = originalDate,
    )

internal fun me.misa198.airmedy.domain.Artist.toLibraryArtist(
    artworkPath: String? = null,
): me.misa198.airmedy.library.model.LibraryArtist =
    me.misa198.airmedy.library.model.LibraryArtist(id = id, name = name, sortName = sortName.ifBlank { name }, artworkPath = artworkPath)

internal fun me.misa198.airmedy.domain.Composer.toLibraryComposer(): me.misa198.airmedy.library.model.LibraryComposer =
    me.misa198.airmedy.library.model.LibraryComposer(id = id, name = name, sortName = name)

internal fun me.misa198.airmedy.library.playlists.Playlist.toLibraryPlaylist(
    trackIds: List<String>,
    artworkPath: String?,
    artworkPaths: List<String> = emptyList(),
): me.misa198.airmedy.library.model.LibraryPlaylist = me.misa198.airmedy.library.model.LibraryPlaylist(
    id = id,
    name = name,
    trackIds = trackIds,
    metadataJson = buildJsonObject {
        if (artworkKey != null) {
            put("playlist", buildJsonObject { put("artwork_key", artworkKey) })
        }
    }.toString(),
    isSmart = isSmart,
    pinned = pinnedAt != null,
    artworkPath = artworkPath,
    artworkPaths = artworkPaths,
)
