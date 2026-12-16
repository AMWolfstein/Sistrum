package com.amwolfstein.sistrum.lastfm

import kotlinx.coroutines.flow.first
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository

/** Resolves Last.fm metadata from the local library. */
internal class LastFmCatalog(
    private val local: LocalLibraryRepository,
) {
    suspend fun resolve(trackId: String): LastFmTrack? {
        val track = local.playbackTracks(listOf(trackId)).firstOrNull() ?: return null
        return LastFmTrack(
            id = track.id,
            title = track.title,
            artist = track.artists.firstOrNull()?.name.orEmpty(),
            album = track.albumTitle,
            albumArtist = track.albumArtists.firstOrNull()?.name.orEmpty(),
            trackNumber = track.trackNumber,
            duration = track.duration,
        )
    }
}
