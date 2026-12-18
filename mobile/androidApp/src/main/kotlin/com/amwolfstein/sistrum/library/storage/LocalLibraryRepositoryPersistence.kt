package com.amwolfstein.sistrum.library.storage

import androidx.room.withTransaction
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkProviderPreference
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.Artist
import com.amwolfstein.sistrum.domain.Composer
import com.amwolfstein.sistrum.domain.Genre
import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.domain.TrackImport
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.artwork.AlbumArtworkRevisions
import com.amwolfstein.sistrum.library.artwork.ArtistArtworkRecord
import com.amwolfstein.sistrum.library.browse.GroupedAlbumTracks
import com.amwolfstein.sistrum.library.browse.HomeOverview
import com.amwolfstein.sistrum.library.browse.LibraryEntityDetails
import com.amwolfstein.sistrum.library.search.LocalSearchIndex
import com.amwolfstein.sistrum.library.search.SearchHit
import com.amwolfstein.sistrum.library.search.SearchQuery
import com.amwolfstein.sistrum.library.storage.SistrumDatabase
import com.amwolfstein.sistrum.lyrics.LocalLyricsSettings
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.lyrics.LyricsFolder
import com.amwolfstein.sistrum.lyrics.LyricsFormat
import com.amwolfstein.sistrum.lyrics.LyricsPluginQuery
import com.amwolfstein.sistrum.lyrics.LyricsRepository
import com.amwolfstein.sistrum.lyrics.StoredLyrics
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

internal suspend fun LocalLibraryRepository.persist(
    value: TrackImport,
    editing: Boolean,
    artworkRemoved: Boolean = false,
    coverStillEmbedded: Boolean = false,
) {
    val now = timestamp()
    var before = emptyMap<String, String?>()
    var after = emptyMap<String, String?>()
    database.withTransaction {
        currentCoroutineContext().ensureActive()
        val previousStamp = dao.previousStamp(value.track.path)
        val previousMetadata = dao.previousMetadata(value.track.path)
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
        val previousTrackArtwork = dao.trackArtworkKey(track.id).orEmpty()
        if (albumID != null) {
            var album = value.album
            if (track.artworkKey.isEmpty()) {
                if (editing && artworkRemoved) {
                    // The edited track no longer supplies a cover. Another track's inherited
                    // copy of the removed album key is not an independent cover, so only a
                    // different embedded key may replace it.
                    val replacement =
                        if (previousTrackArtwork.isEmpty()) {
                            ""
                        } else if (coverStillEmbedded) {
                            previousTrackArtwork
                        } else {
                            dao
                                .otherTrackArtworkKey(
                                    albumID,
                                    track.id,
                                    previousTrackArtwork,
                                ).orEmpty()
                        }
                    album = album.copy(artworkKey = replacement)
                    if (previousTrackArtwork.isNotEmpty()) {
                        dao.replaceInheritedTrackArtwork(
                            albumID,
                            track.id,
                            previousTrackArtwork,
                            replacement,
                        )
                    }
                } else {
                    val existing = dao.albumArtworkKey(albumID)
                    if (existing != null) {
                        album = album.copy(artworkKey = existing)
                        track = track.copy(artworkKey = existing)
                    }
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
        // Desktop `SQLiteStore.persist`: a changed size or mtime puts both
        // analysis components back into the queue and drops the stale rows.
        if (previousStamp != null &&
            (previousStamp.fileSize != track.fileSize || previousStamp.mtime != track.mtime)
        ) {
            dao.resetAnalysisPending(track.id)
            dao.deleteAnalysisComponents(track.id)
            dao.deleteTrackFeatures(track.id)
        }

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
        val metadataChanged =
            previousMetadata != null && (
                previousMetadata.title != value.track.title ||
                    previousMetadata.rawArtists != value.track.rawArtistNames ||
                    previousMetadata.isrc != value.track.isrc ||
                    previousMetadata.duration != value.track.duration ||
                    previousMetadata.albumTitle.orEmpty() != value.album.title
            )
        // Desktop metadata edits clear the cached provider lyric; the embedded tag text survives
        // because upsertLyrics only replaces meta_content below.
        if (metadataChanged) invalidateProviderLyrics(track.id)
        if (editing || value.lyrics.isNotEmpty()) dao.upsertLyrics(track.id, value.lyrics, now)
        search.indexImport(database.openHelper.writableDatabase, value, track)
        if (editing) cleanupEntities()
        currentCoroutineContext().ensureActive()
        after = effectiveAlbumCovers(affectedAlbums)
    }
    LocalDataInvalidation.changed(
        "lyrics",
        "tracks",
        "albums",
        "artists",
        "genres",
        "composers",
        "daily_track_listening_stats",
        "daily_playback_attempt_stats",
    )
    publishCoverChanges(before, after)
}

/**
 * Snapshot of the covers before/after a mutation. Only the stored album key
 * can change the displayed cover, so only a stored-key change bumps the
 * album revision.
 */
internal suspend fun LocalLibraryRepository.effectiveAlbumCovers(albumIDs: Collection<String>): Map<String, String?> =
    albumIDs.toSet().associateWith { albumArtworkKey(it) }

internal suspend fun LocalLibraryRepository.albumIDsForTracks(trackIDs: Collection<String>): Set<String> {
    if (trackIDs.isEmpty()) return emptySet()
    val albums = mutableSetOf<String>()
    for (batch in trackIDs.toList().chunked(500)) albums += dao.albumIDsForTracks(batch)
    return albums
}

internal fun LocalLibraryRepository.publishCoverChanges(
    before: Map<String, String?>,
    after: Map<String, String?>,
) {
    for (albumID in before.keys + after.keys) {
        if (before[albumID] != after[albumID]) artworkRevisions.artworkChanged(albumID)
    }
}

internal suspend fun LocalLibraryRepository.deleteTracksInBatches(ids: List<String>) {
    for (batch in ids.chunked(500)) {
        currentCoroutineContext().ensureActive()
        dao.deleteTracks(batch)
    }
}

internal suspend fun LocalLibraryRepository.cleanupEntities() {
    // Same order as Swift SQLiteStore.cleanupEntities: albums first so an
    // album_artists row cannot keep an otherwise orphan artist (and its
    // cached artwork key) alive after its last album is removed.
    dao.cleanupAlbums()
    dao.cleanupArtists()
    dao.cleanupGenres()
    dao.cleanupComposers()
}

/**
 * Re-runs the domain import rules for every raw track. Album identity is
 * derived from the album title and the first credited artist, exactly as
 * `LibraryPolicy.build` does for a new import, so changing the album-artist
 * split can move a track to a different album instead of rewriting the
 * credits of the old album.
 */
internal suspend fun LocalLibraryRepository.rebuildRelationships(settings: LibrarySettings) {
    for (raw in dao.rawTracks()) {
        val metadata =
            MetadataRead(
                track =
                    Track(
                        id = raw.id,
                        path = raw.path,
                        title = raw.title,
                        artworkKey = raw.artworkKey,
                        rawArtistNames = raw.rawArtists,
                        rawAlbumArtistNames = raw.rawAlbumArtists,
                        rawGenreNames = raw.rawGenres,
                        rawComposerNames = raw.rawComposers,
                    ),
                album =
                    Album(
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

internal fun LocalLibraryRepository.decodeDelimiters(encoded: String): List<String> {
    val values =
        try {
            json.decodeFromString(ListSerializer(String.serializer()), encoded)
        } catch (failure: IllegalArgumentException) {
            throw LibraryException(LibraryError.InvalidSettings)
        }
    val settingsCheck =
        LibrarySettings(
            artists = values,
            albumArtists = values,
            genres = values,
            composers = values,
        )
    settingsCheck.validate()
    return values
}

internal fun LocalLibraryRepository.encodeDelimiters(values: List<String>): String =
    json.encodeToString(ListSerializer(String.serializer()), values)
