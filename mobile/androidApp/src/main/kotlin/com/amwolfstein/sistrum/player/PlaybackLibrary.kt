package com.amwolfstein.sistrum.player

import com.amwolfstein.sistrum.domain.Track
import java.io.File

/**
 * Playback's read-only view of the authoritative local library. It replaces the
 * sync mirror for queue resolution and keeps IDs, order and metadata in one
 * place. Implementations must be safe to call from a background coroutine.
 */
internal interface PlaybackLibrary {
    suspend fun item(trackId: String): PlaybackItem?

    suspend fun items(trackIds: List<String>): List<PlaybackItem>

    suspend fun availableTrackIds(trackIds: Collection<String>): Set<String>

    suspend fun libraryItems(
        offset: Int,
        limit: Int,
    ): List<PlaybackItem>

    suspend fun albumItems(albumId: String): List<PlaybackItem>

    suspend fun artistItems(artistId: String): List<PlaybackItem>

    suspend fun genreItems(genreId: String): List<PlaybackItem>

    suspend fun composerItems(composerId: String): List<PlaybackItem>

    suspend fun sampleItems(limit: Int): List<PlaybackItem>
}

/** Track data the transport needs; paths are display/decoder hints, IDs are authoritative. */
data class PlaybackItem(
    val trackId: String,
    val title: String,
    val artist: String,
    val audioPath: String,
    val audioUri: String? = null,
    val artworkPath: String? = null,
    val albumId: String = "",
    val analysis: TrackAnalysis? = null,
    val album: String = "",
    val albumArtist: String = "",
    val trackNumber: Int = 0,
    val isFavorite: Boolean = false,
    /** Library duration in milliseconds; used by listening thresholds before the decoder opens. */
    val durationMs: Long = 0L,
)

internal fun Track.toPlaybackItem(
    artworkPath: String?,
    audioUri: String?,
    analysis: TrackAnalysis? = null,
): PlaybackItem =
    PlaybackItem(
        trackId = id,
        title = title,
        artist = artists.joinToString(", ") { it.name }.ifBlank { rawArtistNames },
        audioPath = path,
        audioUri = audioUri,
        artworkPath = artworkPath,
        albumId = albumID.orEmpty(),
        analysis = analysis,
        album = albumTitle,
        albumArtist = albumArtists.firstOrNull()?.name.orEmpty(),
        trackNumber = trackNumber,
        durationMs = duration * 1_000L,
        isFavorite = isFavorite,
    )

/** Small helper so tests and the service share the same artwork-file decision. */
internal fun artworkFileFor(
    cache: com.amwolfstein.sistrum.library.metadata.DiskArtworkCache,
    key: String,
): File? =
    key
        .takeIf(String::isNotBlank)
        ?.let { cache.artworkFile(it, com.amwolfstein.sistrum.domain.ArtworkSize.Medium) }
