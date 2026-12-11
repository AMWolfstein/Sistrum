package me.misa198.airmedy.library.storage

import androidx.room.withTransaction
import java.time.Instant
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
import me.misa198.airmedy.domain.TrackImport
import me.misa198.airmedy.domain.WatchedFolder
import me.misa198.airmedy.library.Md5LibraryIdentity
import me.misa198.airmedy.library.artwork.AlbumArtworkRevisions
import me.misa198.airmedy.library.artwork.ArtistArtworkRecord
import me.misa198.airmedy.sync.SyncDatabase

internal data class LocalLibraryState(
    val settings: LibrarySettings,
    val folders: List<WatchedFolder>,
    val trackCount: Int,
    val appliedSignature: String,
    val metadataVersion: Int,
)

/** A persisted watched folder plus the platform grant needed to read it. */
internal data class FolderGrant(
    val id: String,
    val path: String,
    val bookmark: ByteArray,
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
    /** Per-album artwork revisions; only albums whose cover changed are invalidated. */
    val artworkRevisions = AlbumArtworkRevisions()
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
        var before = emptyMap<String, String?>()
        var after = emptyMap<String, String?>()
        database.withTransaction {
            val albumIDs = dao.albumIDs()
            before = effectiveAlbumCovers(albumIDs)
            val updated = dao.updateSettings(
                interval = settings.interval,
                artists = encoded[0],
                albumArtists = encoded[1],
                genres = encoded[2],
                composers = encoded[3],
            )
            check(updated == 1) { "The settings row is missing" }
            rebuildRelationships(settings)
            after = effectiveAlbumCovers(albumIDs + dao.albumIDs())
        }
        publishCoverChanges(before, after)
    }

    /** Rebuilds relationships from the raw fields using the saved settings. */
    suspend fun reloadRelationships() {
        var before = emptyMap<String, String?>()
        var after = emptyMap<String, String?>()
        database.withTransaction {
            val albumIDs = dao.albumIDs()
            before = effectiveAlbumCovers(albumIDs)
            rebuildRelationships(settings())
            after = effectiveAlbumCovers(albumIDs + dao.albumIDs())
        }
        publishCoverChanges(before, after)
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

    /**
     * Desktop `removeFolder` commits the folder and every track under it in one
     * transaction, then returns the deleted IDs so playback can reconcile.
     */
    suspend fun removeFolder(folder: WatchedFolder): Set<String> {
        var deleted = emptySet<String>()
        var before = emptyMap<String, String?>()
        var after = emptyMap<String, String?>()
        database.withTransaction {
            currentCoroutineContext().ensureActive()
            deleted = dao.trackPathsUnder(folder.path, prefix(folder.path)).map { it.id }.toSet()
            val albumIDs = albumIDsForTracks(deleted)
            before = effectiveAlbumCovers(albumIDs)
            deleteTracksInBatches(deleted.toList())
            dao.deleteFolder(folder.id)
            cleanupEntities()
            after = effectiveAlbumCovers(albumIDs)
        }
        publishCoverChanges(before, after)
        return deleted
    }

    suspend fun folders(): List<WatchedFolder> = dao.folders().map { WatchedFolder(it.id, it.path) }

    suspend fun folderGrants(): List<FolderGrant> =
        dao.folders().map { FolderGrant(it.id, it.path, it.bookmark) }

    suspend fun updateBookmark(id: String, bookmark: ByteArray) {
        dao.updateBookmark(id, bookmark)
    }

    suspend fun trackID(path: String): String? = dao.trackID(path)

    suspend fun trackStamps(root: String): List<LocalTrackStampRow> =
        dao.trackStamps(root, prefix(root))

    /** Full stored metadata under [root], or the whole library when null. */
    suspend fun tracks(root: String?): List<MetadataRead> {
        val rows = if (root == null) dao.rawTracks() else dao.rawTracksUnder(root, prefix(root))
        return rows.map(::metadataRead)
    }

    /**
     * Port of desktop `SQLiteStore.persist`: relationships and the track row
     * commit together. A conflict on the path keeps the existing track ID,
     * play count, favorite flag and creation date.
     */
    suspend fun persist(value: TrackImport) {
        val now = timestamp()
        var before = emptyMap<String, String?>()
        var after = emptyMap<String, String?>()
        database.withTransaction {
            currentCoroutineContext().ensureActive()
            val previousAlbumID = dao.albumIDForPath(value.track.path)
            val affectedAlbums = setOfNotNull(previousAlbumID, value.track.albumID)
            before = effectiveAlbumCovers(affectedAlbums)
            for (artist in (value.artists + value.albumArtists).distinctBy { it.id }) {
                dao.upsertArtist(artist.id, artist.name, artist.sortName, artist.normalizationKey, now)
            }
            for (genre in value.genres) dao.upsertGenre(genre.id, genre.name, genre.normalizationKey)
            for (composer in value.composers) dao.upsertComposer(composer.id, composer.name, composer.normalizationKey)

            var track = value.track
            val albumID = track.albumID
            if (albumID != null) {
                var album = value.album
                if (track.artworkKey.isEmpty()) {
                    val existing = dao.albumArtworkKey(albumID)
                    if (existing != null) {
                        album = album.copy(artworkKey = existing)
                        track = track.copy(artworkKey = existing)
                    }
                }
                dao.upsertAlbum(
                    id = albumID,
                    title = album.title,
                    sortTitle = album.sortTitle,
                    normalizationKey = album.normalizationKey,
                    releaseDate = album.releaseDate,
                    originalDate = album.originalDate,
                    copyright = album.copyright,
                    artworkKey = album.artworkKey,
                    now = now,
                )
                val credits = if (value.albumArtists.isEmpty()) value.artists else value.albumArtists
                dao.clearAlbumArtists(albumID)
                credits.forEachIndexed { position, artist -> dao.insertAlbumArtist(albumID, artist.id, position) }
            }

            // The desktop resets analysis when an existing stamp changes.
            // Analysis tables arrive with T010; the track stamp itself is
            // updated here so a later task can derive the same decision.
            dao.upsertTrack(
                id = track.id,
                path = track.path,
                title = track.title,
                sortTitle = track.sortTitle,
                albumId = albumID,
                releaseDate = track.releaseDate,
                originalDate = track.originalDate,
                trackNumber = track.trackNumber,
                totalTracks = track.totalTracks,
                discNumber = track.discNumber,
                totalDiscs = track.totalDiscs,
                duration = track.duration,
                bitrate = track.bitrate,
                sampleRate = track.sampleRate,
                bitDepth = track.bitDepth,
                format = track.format,
                codec = track.codec,
                artworkKey = track.artworkKey,
                rawArtists = track.rawArtistNames,
                rawAlbumArtists = track.rawAlbumArtistNames,
                rawGenres = track.rawGenreNames,
                rawComposers = track.rawComposerNames,
                copyright = track.copyright,
                label = track.label,
                isrc = track.isrc,
                bpm = track.bpm,
                otherMetadata = track.otherMetadata,
                fileSize = track.fileSize,
                mtime = track.mtime,
                now = now,
            )

            dao.clearTrackArtists(track.id)
            value.artists.forEachIndexed { position, artist -> dao.insertTrackArtist(track.id, artist.id, position) }
            dao.clearTrackAlbumArtists(track.id)
            value.albumArtists.forEachIndexed { position, artist ->
                dao.insertTrackAlbumArtist(track.id, artist.id, position)
            }
            dao.clearTrackGenres(track.id)
            value.genres.forEachIndexed { position, genre -> dao.insertTrackGenre(track.id, genre.id, position) }
            dao.clearTrackComposers(track.id)
            value.composers.forEachIndexed { position, composer -> dao.insertTrackComposer(track.id, composer.id, position) }
            if (value.lyrics.isNotEmpty()) dao.upsertLyrics(track.id, value.lyrics, now)
            currentCoroutineContext().ensureActive()
            after = effectiveAlbumCovers(affectedAlbums)
        }
        publishCoverChanges(before, after)
    }

    /**
     * Deletes tracks under [root] that the completed scan did not find. The
     * caller only reaches this after a fully successful folder walk; an
     * unavailable folder therefore never deletes anything.
     */
    suspend fun reconcile(
        root: String,
        found: Set<String>,
        protectedDirectories: Set<String> = emptySet(),
    ): Set<String> {
        var missing = emptySet<String>()
        var before = emptyMap<String, String?>()
        var after = emptyMap<String, String?>()
        database.withTransaction {
            currentCoroutineContext().ensureActive()
            val ids = dao.trackPathsUnder(root, prefix(root))
                .filter { it.path !in found }
                // An ambiguous directory may still contain the file. Keep every
                // track under it while verified siblings reconcile normally.
                .filter { row -> protectedDirectories.none { LibraryPolicy.contains(it, row.path) } }
                .map { it.id }
            val albumIDs = albumIDsForTracks(ids)
            before = effectiveAlbumCovers(albumIDs)
            deleteTracksInBatches(ids)
            cleanupEntities()
            after = effectiveAlbumCovers(albumIDs)
            missing = ids.toSet()
        }
        publishCoverChanges(before, after)
        return missing
    }

    suspend fun applySyncState(signature: String?, metadataVersion: Int?) {
        val now = timestamp()
        database.withTransaction {
            currentCoroutineContext().ensureActive()
            cleanupEntities()
            if (signature != null) {
                check(dao.updateSyncSignature(signature, now) == 1) { "The sync state row is missing" }
            }
            if (metadataVersion != null) {
                check(dao.updateSyncMetadataVersion(metadataVersion, now) == 1) { "The sync state row is missing" }
            }
            check(dao.touchSyncState(now) == 1) { "The sync state row is missing" }
        }
    }

    suspend fun setLocalArtwork(key: String, directory: String) {
        val now = timestamp()
        database.withTransaction {
            var ids = dao.albumArtistIDsUnder(directory, prefix(directory)).map { it.id }
            if (ids.isEmpty()) {
                val name = directory.trimEnd('/').substringAfterLast('/')
                ids = dao.artistsByNormalizationKey(LibraryPolicy.normalizationKey(name)).map { it.id }
            }
            if (ids.distinct().size == 1) dao.updateArtistLocalArtwork(ids.first(), key, now)
        }
    }

    suspend fun artistArtwork(id: String): ArtistArtworkRecord? =
        dao.artistArtwork(id)?.let {
            ArtistArtworkRecord(it.id, it.name, it.manualKey, it.localKey, it.onlineKey)
        }

    suspend fun saveManualArtistArtwork(id: String, key: String) {
        check(dao.artistArtwork(id) != null) { "The artist is missing" }
        dao.updateArtistManualArtwork(id, key, timestamp())
    }

    suspend fun saveOnlineArtistArtwork(id: String, key: String) {
        check(dao.artistArtwork(id) != null) { "The artist is missing" }
        dao.updateArtistOnlineArtwork(id, key, timestamp())
    }

    /**
     * Album artwork exactly as the pinned desktop returns it: the stored
     * `albums.artwork_key` only. A blank key means the album view draws its
     * placeholder even when one of the album's tracks carries artwork; the
     * desktop never resolves an album cover through its tracks.
     */
    suspend fun albumArtworkKey(albumID: String): String? =
        dao.albumArtworkKey(albumID)?.takeIf { it.isNotBlank() }

    /**
     * Snapshot of the covers before/after a mutation. Only the stored album key
     * can change the displayed cover, so only a stored-key change bumps the
     * album revision.
     */
    private suspend fun effectiveAlbumCovers(albumIDs: Collection<String>): Map<String, String?> =
        albumIDs.toSet().associateWith { albumArtworkKey(it) }

    private suspend fun albumIDsForTracks(trackIDs: Collection<String>): Set<String> {
        if (trackIDs.isEmpty()) return emptySet()
        val albums = mutableSetOf<String>()
        for (batch in trackIDs.toList().chunked(500)) albums += dao.albumIDsForTracks(batch)
        return albums
    }

    private fun publishCoverChanges(before: Map<String, String?>, after: Map<String, String?>) {
        for (albumID in before.keys + after.keys) {
            if (before[albumID] != after[albumID]) artworkRevisions.artworkChanged(albumID)
        }
    }

    suspend fun artworkKeys(): Set<String> =
        dao.artworkKeys().filterNotNull().filter { it.isNotEmpty() }.toSet()

    /** Desktop `updateFavorite`: atomically flips or sets the persisted flag. */
    suspend fun updateFavorite(id: String, setTo: Boolean?): Boolean = database.withTransaction {
        val updated = dao.setFavorite(id, setTo)
        if (updated == 0) throw LibraryException(LibraryError.MissingTrack)
        dao.isFavorite(id) ?: throw LibraryException(LibraryError.MissingTrack)
    }

    private suspend fun deleteTracksInBatches(ids: List<String>) {
        for (batch in ids.chunked(500)) {
            currentCoroutineContext().ensureActive()
            dao.deleteTracks(batch)
        }
    }

    private suspend fun cleanupEntities() {
        // Same order as Swift SQLiteStore.cleanupEntities: albums first so an
        // album_artists row cannot keep an otherwise orphan artist (and its
        // cached artwork key) alive after its last album is removed.
        dao.cleanupAlbums()
        dao.cleanupArtists()
        dao.cleanupGenres()
        dao.cleanupComposers()
    }

    private fun prefix(root: String): String = if (root == "/") "/" else "$root/"

    private fun metadataRead(row: RawTrackRow): MetadataRead {
        val track = Track(
            id = row.id,
            path = row.path,
            title = row.title,
            sortTitle = row.sortTitle,
            albumID = row.albumId,
            releaseDate = row.releaseDate,
            originalDate = row.originalDate,
            trackNumber = row.trackNumber,
            totalTracks = row.totalTracks,
            discNumber = row.discNumber,
            totalDiscs = row.totalDiscs,
            duration = row.duration,
            bitrate = row.bitrate,
            sampleRate = row.sampleRate,
            bitDepth = row.bitDepth,
            format = row.format,
            codec = row.codec,
            artworkKey = row.artworkKey.ifBlank { row.albumArtworkKey },
            rawArtistNames = row.rawArtists,
            rawAlbumArtistNames = row.rawAlbumArtists,
            rawGenreNames = row.rawGenres,
            rawComposerNames = row.rawComposers,
            copyright = row.copyright,
            bpm = row.bpm,
            label = row.label,
            isrc = row.isrc,
            otherMetadata = row.otherMetadata,
            fileSize = row.fileSize,
            mtime = row.mtime,
        )
        val album = Album(
            id = row.albumId.orEmpty(),
            title = row.albumTitle,
            sortTitle = row.albumSortTitle,
            normalizationKey = row.albumNormalizationKey,
            releaseDate = row.albumReleaseDate,
            originalDate = row.albumOriginalDate,
            copyright = row.albumCopyright,
            artworkKey = row.albumArtworkKey,
        )
        return MetadataRead(track = track, album = album)
    }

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
        // The relationships are current, but the applied delimiter signature
        // stays unchanged so the service still marks a resync pending and runs
        // the desktop re-split path. File tags are never read again.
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
