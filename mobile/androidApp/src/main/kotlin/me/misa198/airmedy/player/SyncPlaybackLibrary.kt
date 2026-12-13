package me.misa198.airmedy.player

import java.io.File
import java.util.LinkedHashSet
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import me.misa198.airmedy.sync.LibraryTrack
import me.misa198.airmedy.sync.metadataObject

/**
 * T020 transition wrapper: the browse screens still send sync-mirror IDs while
 * the authoritative local library can be empty or use a different ID. Local
 * rows win; a missing ID falls back to the sync mirror's app-private asset so
 * every current playback entry point keeps working until T020 moves the
 * browsers to the local queries.
 */
internal class PlaybackLibraryWithFallback(
    private val primary: PlaybackLibrary,
    private val fallback: PlaybackLibrary,
) : PlaybackLibrary {
    override suspend fun item(trackId: String): PlaybackItem? =
        primary.item(trackId) ?: fallback.item(trackId)

    override suspend fun items(trackIds: List<String>): List<PlaybackItem> {
        val local = primary.items(trackIds).associateBy(PlaybackItem::trackId)
        val missing = trackIds.filterNot(local::containsKey)
        val synced = fallback.items(missing).associateBy(PlaybackItem::trackId)
        return trackIds.mapNotNull { local[it] ?: synced[it] }.distinctBy(PlaybackItem::trackId)
    }

    override suspend fun availableTrackIds(trackIds: Collection<String>): Set<String> {
        val local = primary.availableTrackIds(trackIds)
        val missing = trackIds.filterNot(local::contains)
        return LinkedHashSet<String>(local.size + missing.size).apply {
            addAll(local)
            addAll(fallback.availableTrackIds(missing))
        }
    }

    override suspend fun libraryItems(offset: Int, limit: Int): List<PlaybackItem> =
        primary.libraryItems(offset, limit)

    override suspend fun albumItems(albumId: String): List<PlaybackItem> = primary.albumItems(albumId)
    override suspend fun artistItems(artistId: String): List<PlaybackItem> = primary.artistItems(artistId)
    override suspend fun genreItems(genreId: String): List<PlaybackItem> = primary.genreItems(genreId)
    override suspend fun composerItems(composerId: String): List<PlaybackItem> = primary.composerItems(composerId)
    override suspend fun sampleItems(limit: Int): List<PlaybackItem> = primary.sampleItems(limit)
}

/**
 * Resolves the sync mirror's track IDs to the app-private audio assets the
 * pre-T008 player used. Library windows stay on the authoritative local tables;
 * only ID resolution and restore validation use this fallback.
 */
internal class SyncMirrorPlaybackLibrary(
    private val filesDir: File,
    private val tracks: suspend () -> List<LibraryTrack>,
    private val analysis: suspend (String) -> TrackAnalysis? = { null },
) : PlaybackLibrary {
    override suspend fun item(trackId: String): PlaybackItem? =
        tracks().firstOrNull { it.id == trackId }?.toPlaybackItem()

    override suspend fun items(trackIds: List<String>): List<PlaybackItem> {
        if (trackIds.isEmpty()) return emptyList()
        val byId = tracks().associateBy(LibraryTrack::id)
        return trackIds.mapNotNull { id -> byId[id]?.toPlaybackItem() }
    }

    override suspend fun availableTrackIds(trackIds: Collection<String>): Set<String> =
        items(trackIds.toList()).mapTo(LinkedHashSet<String>(), PlaybackItem::trackId)

    // The fallback is never a primary source for library windows; T020 moves
    // the browsers to the local queries.
    override suspend fun libraryItems(offset: Int, limit: Int): List<PlaybackItem> = emptyList()
    override suspend fun albumItems(albumId: String): List<PlaybackItem> = emptyList()
    override suspend fun artistItems(artistId: String): List<PlaybackItem> = emptyList()
    override suspend fun genreItems(genreId: String): List<PlaybackItem> = emptyList()
    override suspend fun composerItems(composerId: String): List<PlaybackItem> = emptyList()
    override suspend fun sampleItems(limit: Int): List<PlaybackItem> = emptyList()

    private suspend fun LibraryTrack.toPlaybackItem(): PlaybackItem? {
        val audio = resolvePlaybackFile(filesDir, audioPath)?.takeIf(File::isFile) ?: return null
        val artwork = resolvePlaybackFile(filesDir, artworkPath)?.takeIf(File::isFile)?.absolutePath
        val metadata = metadataObject()
        fun firstName(key: String): String = ((metadata?.get(key) as? JsonArray)?.firstOrNull() as? JsonObject)
            ?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
        return PlaybackItem(
            trackId = id,
            title = title,
            artist = playbackArtistNames(metadata, artists),
            audioPath = audio.absolutePath,
            artworkPath = artwork,
            albumId = albumId,
            analysis = analysis(id),
            album = album,
            albumArtist = firstName("album_artists"),
            trackNumber = trackNumber,
            isFavorite = (metadata?.get("is_favorite") as? JsonPrimitive)?.booleanOrNull == true,
            durationMs = duration * 1_000L,
        )
    }
}

/** Prefers the canonical credit names in sync metadata and keeps the display fallback. */
internal fun playbackArtistNames(metadata: JsonObject?, fallback: String): String =
    ((metadata?.get("artists") as? JsonArray).orEmpty())
        .mapNotNull { artist ->
            ((artist as? JsonObject)?.get("name") as? JsonPrimitive)
                ?.contentOrNull
                ?.trim()
                ?.takeIf(String::isNotEmpty)
        }
        .joinToString(", ")
        .ifBlank { fallback }
