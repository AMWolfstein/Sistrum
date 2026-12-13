package me.misa198.airmedy.lastfm

import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import me.misa198.airmedy.library.storage.LocalLibraryRepository
import me.misa198.airmedy.sync.AndroidLibrarySyncStore
import me.misa198.airmedy.sync.metadataObject

/** Resolves Last.fm metadata from the whole local library first, then the sync mirror. */
internal class LastFmCatalog(
    private val local: LocalLibraryRepository,
    private val sync: AndroidLibrarySyncStore,
) {
    suspend fun resolve(trackId: String): LastFmTrack? {
        local.playbackTracks(listOf(trackId)).firstOrNull()?.let { track ->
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
        return sync.lastFmTrack(trackId)
    }
}

internal suspend fun AndroidLibrarySyncStore.lastFmTrack(trackId: String): LastFmTrack? {
    val track = tracks.first().firstOrNull { it.id == trackId } ?: return null
    val metadata = track.metadataObject()
    fun firstName(key: String): String = ((metadata?.get(key) as? JsonArray)?.firstOrNull() as? JsonObject)
        ?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
    return LastFmTrack(
        id = track.id,
        title = track.title,
        artist = firstName("artists").ifBlank { track.artists.substringBefore(",").trim() },
        album = track.album,
        albumArtist = firstName("album_artists"),
        trackNumber = track.trackNumber,
        duration = track.duration,
    )
}
