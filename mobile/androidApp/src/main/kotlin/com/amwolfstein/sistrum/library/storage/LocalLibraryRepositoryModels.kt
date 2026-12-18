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

internal fun LocalLibraryRepository.validateArtistArtworkOrder(providers: List<ArtistArtworkProviderPreference>) {
    if (providers.map { it.id }.toSet().size != providers.size ||
        !providers.all {
            com.amwolfstein.sistrum.lyrics
                .validLyricsPluginId(it.id)
        }
    ) {
        throw LibraryException(LibraryError.InvalidSettings)
    }
}

internal fun LocalLibraryRepository.moodRadioModels(rows: List<LocalMoodRadioRow>): List<com.amwolfstein.sistrum.mood.MoodRadioTrack> =
    rows.map { row ->
        com.amwolfstein.sistrum.mood.MoodRadioTrack(
            id = row.id,
            albumId = row.albumId,
            primaryArtistId = row.artistId,
            energy = row.energy,
            danceability = row.danceability,
            brightness = row.brightness,
            tempo = row.tempo,
        )
    }

internal fun LocalLibraryRepository.entityDetails(
    name: String,
    albums: List<Album>,
    tracks: List<Track>,
    artworkKey: String?,
): LibraryEntityDetails {
    val grouped = GroupedAlbumTracks.prepare(tracks, albums, java.util.Locale.getDefault())
    val groupedAlbums = grouped.groups.mapNotNull { it.album }
    val groupedIDs = groupedAlbums.map(Album::id).toSet()
    val orderedAlbums = groupedAlbums + albums.filter { it.id !in groupedIDs }
    val orderedTracks = grouped.groups.flatMap(GroupedAlbumTracks.Group::tracks)
    return LibraryEntityDetails(name, orderedAlbums, orderedTracks, artworkKey)
}

internal suspend fun LocalLibraryRepository.albumsForTracksAndIDs(
    tracks: List<Track>,
    extraAlbumIDs: List<String>,
): List<Album> {
    val ids = (tracks.mapNotNull(Track::albumID) + extraAlbumIDs).distinct()
    if (ids.isEmpty()) return emptyList()
    return albumsByIds(ids)
}

internal fun LocalLibraryRepository.albumModels(
    rows: List<LocalAlbumRow>,
    credits: List<LocalAlbumCreditRow>,
): List<Album> {
    val artists = credits.groupBy(LocalAlbumCreditRow::albumId)
    return rows.map { row ->
        Album(
            id = row.id,
            title = row.title,
            sortTitle = row.sortTitle,
            normalizationKey = row.normalizationKey,
            releaseDate = row.releaseDate,
            originalDate = row.originalDate,
            copyright = row.copyright,
            artworkKey = row.artworkKey,
            artists =
                artists[row.id].orEmpty().map {
                    Artist(it.id, it.name, it.normalizationKey, it.sortName)
                },
            dateAdded = parseDateAdded(row.createdAt),
        )
    }
}

internal suspend fun LocalLibraryRepository.hydrateTracks(ids: List<String>): List<Track> {
    if (ids.isEmpty()) return emptyList()
    val rows = mutableMapOf<String, RawTrackRow>()
    for (batch in ids.distinct().chunked(500)) {
        dao.browseTracksByIds(batch).forEach { rows[it.id] = it }
    }
    return hydrateRows(ids.mapNotNull(rows::get))
}

internal suspend fun LocalLibraryRepository.hydrateRows(rows: List<RawTrackRow>): List<Track> {
    if (rows.isEmpty()) return emptyList()
    currentCoroutineContext().ensureActive()
    val tracks = rows.map(::browseTrack).toMutableList()
    val ids = tracks.map(Track::id)
    val artists = mutableMapOf<String, MutableList<com.amwolfstein.sistrum.domain.ArtistReference>>()
    val albumArtists = mutableMapOf<String, MutableList<com.amwolfstein.sistrum.domain.ArtistReference>>()
    val genres = mutableMapOf<String, MutableList<Genre>>()
    val composers = mutableMapOf<String, MutableList<Composer>>()
    for (batch in ids.chunked(500)) {
        dao.trackArtists(batch).forEach {
            artists.getOrPut(it.trackId, ::mutableListOf) +=
                com.amwolfstein.sistrum.domain
                    .ArtistReference(it.id, it.name)
        }
        dao.trackAlbumArtists(batch).forEach {
            albumArtists.getOrPut(it.trackId, ::mutableListOf) +=
                com.amwolfstein.sistrum.domain
                    .ArtistReference(it.id, it.name)
        }
        dao.trackGenres(batch).forEach {
            genres.getOrPut(it.trackId, ::mutableListOf) += Genre(it.id, it.name, it.normalizationKey)
        }
        dao.trackComposers(batch).forEach {
            composers.getOrPut(it.trackId, ::mutableListOf) += Composer(it.id, it.name, it.normalizationKey)
        }
    }
    tracks.forEach { track ->
        track.artists = artists[track.id].orEmpty()
        track.albumArtists = albumArtists[track.id].orEmpty()
        track.genres = genres[track.id].orEmpty()
        track.composers = composers[track.id].orEmpty()
    }
    return tracks
}

internal fun LocalLibraryRepository.browseTrack(row: RawTrackRow): Track =
    Track(
        id = row.id,
        path = row.path,
        title = row.title,
        sortTitle = row.sortTitle,
        albumID = row.albumId,
        albumTitle = row.albumTitle,
        albumSortTitle = row.albumSortTitle,
        albumReleaseDate = row.albumReleaseDate,
        albumOriginalDate = row.albumOriginalDate,
        releaseDate = row.releaseDate,
        originalDate = row.originalDate,
        dateAdded = parseDateAdded(row.createdAt),
        playCount = row.playCount,
        isFavorite = row.isFavorite,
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

internal fun LocalLibraryRepository.parseDateAdded(value: String): Long? {
    if (value.isBlank()) return null
    return runCatching { Instant.parse(value).toEpochMilli() }.getOrElse {
        runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrElse {
            runCatching {
                LocalDate
                    .parse(value)
                    .atStartOfDay()
                    .toInstant(ZoneOffset.UTC)
                    .toEpochMilli()
            }.getOrNull()
        }
    }
}

internal fun LocalLibraryRepository.prefix(root: String): String = if (root == "/") "/" else "$root/"

internal fun LocalLibraryRepository.metadataRead(row: RawTrackRow): MetadataRead {
    val track =
        Track(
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
            artworkKey = row.artworkKey,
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
            playCount = row.playCount,
            isFavorite = row.isFavorite,
            dateAdded = parseDateAdded(row.createdAt),
        )
    val album =
        Album(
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
