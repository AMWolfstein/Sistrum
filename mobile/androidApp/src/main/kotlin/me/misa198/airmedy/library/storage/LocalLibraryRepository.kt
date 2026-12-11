package me.misa198.airmedy.library.storage

import androidx.room.withTransaction
import java.time.Instant
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import me.misa198.airmedy.domain.Album
import me.misa198.airmedy.domain.Artist
import me.misa198.airmedy.domain.LibraryError
import me.misa198.airmedy.domain.LibraryException
import me.misa198.airmedy.domain.LibraryPolicy
import me.misa198.airmedy.domain.LibrarySettings
import me.misa198.airmedy.domain.MetadataRead
import me.misa198.airmedy.domain.Track
import me.misa198.airmedy.domain.WatchedFolder
import me.misa198.airmedy.library.Md5LibraryIdentity
import me.misa198.airmedy.sync.SyncDatabase

internal data class LocalLibraryState(
    val settings: LibrarySettings,
    val folders: List<WatchedFolder>,
    val trackCount: Int,
    val appliedSignature: String,
    val metadataVersion: Int,
)

/**
 * Typed repository for the authoritative local library. Every public method
 * works with domain values; SQL stays behind this boundary.
 */
internal class LocalLibraryRepository(
    private val database: SyncDatabase,
    private val identity: (String) -> String = Md5LibraryIdentity::id,
    private val timestamp: () -> String = { Instant.now().toString() },
) {
    private val dao = database.localLibraryDao()
    private val json = Json

    suspend fun settings(): LibrarySettings {
        val row = dao.settings() ?: throw LibraryException(LibraryError.InvalidSettings)
        val settings = LibrarySettings(
            interval = row.interval,
            artists = decodeDelimiters(row.artists),
            albumArtists = decodeDelimiters(row.albumArtists),
            genres = decodeDelimiters(row.genres),
            composers = decodeDelimiters(row.composers),
        )
        settings.validate()
        return settings
    }

    suspend fun state(): LocalLibraryState {
        val settings = settings()
        val sync = dao.syncState() ?: throw LibraryException(LibraryError.InvalidSettings)
        return LocalLibraryState(
            settings = settings,
            folders = dao.folders().map { WatchedFolder(it.id, it.path) },
            trackCount = dao.trackCount(),
            appliedSignature = sync.signature,
            metadataVersion = sync.metadataVersion,
        )
    }

    /**
     * Validates, writes the single settings row and re-splits every track's raw
     * metadata in one transaction. A failed re-split (for example a conflicting
     * normalization key) rolls the delimiters back with it.
     */
    suspend fun saveSettings(settings: LibrarySettings) {
        settings.validate()
        val encoded = listOf(
            encodeDelimiters(settings.artists),
            encodeDelimiters(settings.albumArtists),
            encodeDelimiters(settings.genres),
            encodeDelimiters(settings.composers),
        )
        database.withTransaction {
            val updated = dao.updateSettings(
                interval = settings.interval,
                artists = encoded[0],
                albumArtists = encoded[1],
                genres = encoded[2],
                composers = encoded[3],
            )
            check(updated == 1) { "The settings row is missing" }
            rebuildRelationships(settings)
        }
    }

    /** Rebuilds relationships from the raw fields using the saved settings. */
    suspend fun reloadRelationships() {
        database.withTransaction { rebuildRelationships(settings()) }
    }

    suspend fun addFolder(
        folder: WatchedFolder,
        bookmark: ByteArray,
        replacingIDs: List<String> = emptyList(),
    ) {
        database.withTransaction {
            for (existing in dao.folders()) {
                if (existing.path == folder.path) throw LibraryException(LibraryError.DuplicateFolder)
                if (LibraryPolicy.contains(root = existing.path, path = folder.path)) {
                    throw LibraryException(LibraryError.CoveredFolder)
                }
            }
            dao.insertFolder(folder.id, folder.path, bookmark, timestamp())
            for (id in replacingIDs) dao.deleteFolder(id)
        }
    }

    suspend fun removeFolder(id: String): Boolean = database.withTransaction {
        if (dao.folders().none { it.id == id }) return@withTransaction false
        dao.deleteFolder(id)
        true
    }

    suspend fun folders(): List<WatchedFolder> = dao.folders().map { WatchedFolder(it.id, it.path) }

    /**
     * Re-runs the domain import rules for every raw track. Album identity is
     * derived from the album title and the first credited artist, exactly as
     * `LibraryPolicy.build` does for a new import, so changing the album-artist
     * split can move a track to a different album instead of rewriting the
     * credits of the old album.
     */
    private suspend fun rebuildRelationships(settings: LibrarySettings) {
        for (raw in dao.rawTracks()) {
            val metadata = MetadataRead(
                track = Track(
                    id = raw.id,
                    path = raw.path,
                    title = raw.title,
                    artworkKey = raw.artworkKey,
                    rawArtistNames = raw.rawArtists,
                    rawAlbumArtistNames = raw.rawAlbumArtists,
                    rawGenreNames = raw.rawGenres,
                    rawComposerNames = raw.rawComposers,
                ),
                album = Album(
                    title = raw.albumTitle,
                    sortTitle = raw.albumSortTitle,
                    releaseDate = raw.albumReleaseDate,
                    originalDate = raw.albumOriginalDate,
                    copyright = raw.albumCopyright,
                    artworkKey = raw.albumArtworkKey,
                ),
            )
            val import = LibraryPolicy.build(metadata, settings, identity)
            val artists = import.artists
            val albumArtists = import.albumArtists

            // Both credit sets become rows before any album_artists foreign key
            // is inserted. A track whose album credits an artist the track
            // itself does not credit is a valid import.
            for (artist in (artists + albumArtists).distinctBy { it.id }) {
                dao.upsertArtist(artist.id, artist.name, artist.sortName, artist.normalizationKey, timestamp())
            }
            for (genre in import.genres) dao.upsertGenre(genre.id, genre.name, genre.normalizationKey)
            for (composer in import.composers) dao.upsertComposer(composer.id, composer.name, composer.normalizationKey)

            dao.clearTrackArtists(raw.id)
            artists.forEachIndexed { position, artist -> dao.insertTrackArtist(raw.id, artist.id, position) }
            dao.clearTrackAlbumArtists(raw.id)
            albumArtists.forEachIndexed { position, artist ->
                dao.insertTrackAlbumArtist(raw.id, artist.id, position)
            }
            dao.clearTrackGenres(raw.id)
            import.genres.forEachIndexed { position, genre -> dao.insertTrackGenre(raw.id, genre.id, position) }
            dao.clearTrackComposers(raw.id)
            import.composers.forEachIndexed { position, composer -> dao.insertTrackComposer(raw.id, composer.id, position) }

            if (import.album.title.isNotEmpty()) {
                val album = import.album
                // SQLiteStore.swift:232-303 keeps two keys. The album carries
                // the source album's artwork. Only a track without artwork
                // inherits an existing destination album's key, and that key is
                // written back to the track; an existing album wins even when
                // its key is empty.
                var trackArtwork = raw.artworkKey
                if (trackArtwork.isEmpty()) {
                    val existing = dao.albumArtworkKey(album.id)
                    if (existing != null) {
                        album.artworkKey = existing
                        trackArtwork = existing
                    }
                }
                dao.upsertAlbum(
                    id = album.id,
                    title = album.title,
                    sortTitle = album.sortTitle,
                    normalizationKey = album.normalizationKey,
                    releaseDate = album.releaseDate,
                    originalDate = album.originalDate,
                    copyright = album.copyright,
                    artworkKey = album.artworkKey,
                    now = timestamp(),
                )
                dao.updateTrackAlbum(raw.id, album.id)
                if (trackArtwork != raw.artworkKey) dao.updateTrackArtwork(raw.id, trackArtwork)
                val credits = if (albumArtists.isEmpty()) artists else albumArtists
                dao.clearAlbumArtists(album.id)
                credits.forEachIndexed { position, artist -> dao.insertAlbumArtist(album.id, artist.id, position) }
            } else {
                dao.updateTrackAlbum(raw.id, null)
            }
        }
        dao.cleanupArtists()
        dao.cleanupGenres()
        dao.cleanupComposers()
        dao.cleanupAlbums()
        dao.updateSyncState(settings.signature(), null, timestamp())
    }

    private fun decodeDelimiters(encoded: String): List<String> {
        val values = try {
            json.decodeFromString(ListSerializer(String.serializer()), encoded)
        } catch (failure: IllegalArgumentException) {
            throw LibraryException(LibraryError.InvalidSettings)
        }
        val settingsCheck = LibrarySettings(
            artists = values,
            albumArtists = values,
            genres = values,
            composers = values,
        )
        settingsCheck.validate()
        return values
    }

    private fun encodeDelimiters(values: List<String>): String =
        json.encodeToString(ListSerializer(String.serializer()), values)
}
