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
    internal val database: SistrumDatabase,
    internal val identity: (String) -> String = Md5LibraryIdentity::id,
    internal val timestamp: () -> String = { LocalLibraryTimestamp.format() },
    private val beforeLyricsSettingsWrite: suspend () -> Unit = {},
) : LyricsRepository {
    /** Per-album artwork revisions; only albums whose cover changed are invalidated. */
    val artworkRevisions = AlbumArtworkRevisions()
    internal val dao = database.localLibraryDao()
    internal val searchIndex = LocalSearchIndex(database)
    internal val search get() = searchIndex
    internal val json = Json

    /** Favorite flag of every local track. */
    suspend fun favorites(): Map<String, Boolean> = dao.favorites().associate { it.id to it.isFavorite }

    suspend fun settings(): LibrarySettings {
        val row = dao.settings() ?: throw LibraryException(LibraryError.InvalidSettings)
        val settings =
            LibrarySettings(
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
        val encoded =
            listOf(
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
            val updated =
                dao.updateSettings(
                    interval = settings.interval,
                    artists = encoded[0],
                    albumArtists = encoded[1],
                    genres = encoded[2],
                    composers = encoded[3],
                )
            check(updated == 1) { "The settings row is missing" }
            rebuildRelationships(settings)
            search.rebuildInTransaction(database.openHelper.writableDatabase)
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

    suspend fun folderGrants(): List<FolderGrant> = dao.folders().map { FolderGrant(it.id, it.path, it.bookmark) }

    suspend fun updateBookmark(
        id: String,
        bookmark: ByteArray,
    ) {
        dao.updateBookmark(id, bookmark)
    }

    suspend fun trackID(path: String): String? = dao.trackID(path)

    suspend fun trackArtworkKey(trackId: String): String? = dao.trackArtworkKey(trackId)?.takeIf(String::isNotBlank)

    suspend fun albumTrackPathsWithArtwork(
        albumId: String,
        exceptId: String,
        key: String,
    ): List<String> = dao.albumTrackPathsWithArtwork(albumId, exceptId, key)

    /** The watched folder grant that owns [path], longest path first. */
    suspend fun folderForPath(path: String): com.amwolfstein.sistrum.library.scan.AccessibleFolder? =
        folderGrants()
            .filter { LibraryPolicy.contains(it.path, path) }
            .maxByOrNull { it.path.length }
            ?.let {
                com.amwolfstein.sistrum.library.scan
                    .AccessibleFolder(it.id, it.path, it.bookmark)
            }

    suspend fun trackStamps(root: String): List<LocalTrackStampRow> = dao.trackStamps(root, prefix(root))

    /** Applies the current delimiters and identity to a freshly read metadata edit. */
    suspend fun importForEdit(metadata: MetadataRead): TrackImport =
        LibraryPolicy.build(metadata, settings = settings(), identity = identity)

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
    suspend fun persist(value: TrackImport) = persist(value, editing = false)

    /** A metadata edit clears embedded lyrics even when the tag is now empty and prunes old entities. */
    suspend fun persistMetadataEdit(
        value: TrackImport,
        artworkRemoved: Boolean = false,
        coverStillEmbedded: Boolean = false,
    ) = persist(value, editing = true, artworkRemoved = artworkRemoved, coverStillEmbedded = coverStillEmbedded)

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
            val ids =
                dao
                    .trackPathsUnder(root, prefix(root))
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
        if (missing.isNotEmpty()) {
            LocalDataInvalidation.changed("daily_track_listening_stats", "daily_playback_attempt_stats", "tracks", "albums")
        }
        publishCoverChanges(before, after)
        return missing
    }

    suspend fun applySyncState(
        signature: String?,
        metadataVersion: Int?,
    ) {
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

    suspend fun setLocalArtwork(
        key: String,
        directory: String,
    ) {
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
            ArtistArtworkRecord(it.id, it.name, it.manualKey, it.localKey, it.onlineKey, it.provider, it.sourceURL, it.attempted)
        }

    /** True only when every write-time guard still held and the attempt was recorded. */
    suspend fun finishArtistArtwork(
        id: String,
        name: String,
        key: String?,
        provider: String?,
        sourceURL: String?,
    ): Boolean {
        val updated = dao.finishArtistArtwork(id, name, key, provider, sourceURL, timestamp()) == 1
        if (updated) {
            com.amwolfstein.sistrum.library.artwork.LocalArtworkEvents
                .changed()
        }
        return updated
    }

    suspend fun allArtistArtworks(): List<ArtistArtworkRecord> =
        dao.artistArtworks().map {
            ArtistArtworkRecord(it.id, it.name, it.manualKey, it.localKey, it.onlineKey, it.provider, it.sourceURL, it.attempted)
        }

    suspend fun artistArtworkAutomaticFetchEnabled(): Boolean =
        dao.artistArtworkSettings()?.automaticFetch ?: throw LibraryException(LibraryError.InvalidSettings)

    suspend fun saveArtistArtworkAutomaticFetchEnabled(enabled: Boolean) {
        check(dao.updateArtistArtworkAutomaticFetch(enabled) == 1) { "The settings row is missing" }
    }

    suspend fun artistArtworkProviderPreferences(): List<ArtistArtworkProviderPreference> {
        val json = dao.artistArtworkSettings()?.providersJson ?: throw LibraryException(LibraryError.InvalidSettings)
        return try {
            val decoded =
                kotlinx.serialization.json.Json
                    .parseToJsonElement(json)
            val array = decoded as? kotlinx.serialization.json.JsonArray ?: throw IllegalArgumentException()
            val providers =
                if (array.firstOrNull() is kotlinx.serialization.json.JsonPrimitive) {
                    array.mapNotNull { it.jsonPrimitive.contentOrNull }.map { ArtistArtworkProviderPreference(it) }
                } else {
                    array.map {
                        val value = it as kotlinx.serialization.json.JsonObject
                        ArtistArtworkProviderPreference(
                            id = value["id"]?.jsonPrimitive?.contentOrNull ?: throw IllegalArgumentException(),
                            enabled = value["enabled"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: true,
                        )
                    }
                }
            validateArtistArtworkOrder(providers)
            providers
        } catch (failure: Exception) {
            throw LibraryException(LibraryError.InvalidSettings)
        }
    }

    suspend fun saveArtistArtworkProviderPreferences(providers: List<ArtistArtworkProviderPreference>) {
        validateArtistArtworkOrder(providers)
        val encoded =
            kotlinx.serialization.json
                .JsonArray(
                    providers.map {
                        kotlinx.serialization.json.buildJsonObject {
                            put("id", it.id)
                            put("enabled", it.enabled)
                        }
                    },
                ).toString()
        check(dao.updateArtistArtworkProviders(encoded) == 1) { "The settings row is missing" }
    }

    suspend fun lyricsPluginSettingsState(): com.amwolfstein.sistrum.lyrics.StoredLyricsPluginSettings {
        val row = dao.lyricsPluginSettings() ?: throw LibraryException(LibraryError.InvalidSettings)
        val providers =
            json.decodeFromString(
                ListSerializer(
                    com.amwolfstein.sistrum.lyrics.LyricsProviderPreference
                        .serializer(),
                ),
                row.providersJson,
            )
        val savedFormats =
            json.decodeFromString(
                ListSerializer(
                    com.amwolfstein.sistrum.lyrics.LyricsFormat
                        .serializer(),
                ),
                row.formatsJson,
            )
        val formats =
            if (savedFormats ==
                listOf(
                    com.amwolfstein.sistrum.lyrics.LyricsFormat.TTML,
                    com.amwolfstein.sistrum.lyrics.LyricsFormat.LRC,
                    com.amwolfstein.sistrum.lyrics.LyricsFormat.PLAIN_TEXT,
                )
            ) {
                com.amwolfstein.sistrum.lyrics.LyricsFormat.entries
            } else {
                com.amwolfstein.sistrum.lyrics
                    .completedLyricsFormats(savedFormats)
            }
        val preferences =
            com.amwolfstein.sistrum.lyrics
                .LyricsPluginPreferences(providers, formats)
                .also { it.validate() }
        return com.amwolfstein.sistrum.lyrics
            .StoredLyricsPluginSettings(preferences, row.migrated)
    }

    suspend fun lyricsPluginPreferences(): com.amwolfstein.sistrum.lyrics.LyricsPluginPreferences = lyricsPluginSettingsState().preferences

    suspend fun saveLyricsPluginPreferences(preferences: com.amwolfstein.sistrum.lyrics.LyricsPluginPreferences) {
        preferences.validate()
        val providers =
            json.encodeToString(
                ListSerializer(
                    com.amwolfstein.sistrum.lyrics.LyricsProviderPreference
                        .serializer(),
                ),
                preferences.providers,
            )
        val formats =
            json.encodeToString(
                ListSerializer(
                    com.amwolfstein.sistrum.lyrics.LyricsFormat
                        .serializer(),
                ),
                preferences.formats,
            )
        check(dao.updateLyricsPluginSettings(providers, formats) == 1) { "The settings row is missing" }
    }

    suspend fun saveLyricsPluginPreferencesAndComplete(preferences: com.amwolfstein.sistrum.lyrics.LyricsPluginPreferences) {
        preferences.validate()
        val providers =
            json.encodeToString(
                ListSerializer(
                    com.amwolfstein.sistrum.lyrics.LyricsProviderPreference
                        .serializer(),
                ),
                preferences.providers,
            )
        val formats =
            json.encodeToString(
                ListSerializer(
                    com.amwolfstein.sistrum.lyrics.LyricsFormat
                        .serializer(),
                ),
                preferences.formats,
            )
        database.withTransaction {
            check(dao.updateLyricsPluginSettings(providers, formats) == 1) { "The settings row is missing" }
            check(dao.markLyricsPluginsMigrated() == 1) { "The settings row is missing" }
        }
    }

    suspend fun saveManualArtistArtwork(
        id: String,
        key: String,
    ) {
        check(dao.artistArtwork(id) != null) { "The artist is missing" }
        dao.updateArtistManualArtwork(id, key, timestamp())
        com.amwolfstein.sistrum.library.artwork.LocalArtworkEvents
            .changed()
    }

    suspend fun saveOnlineArtistArtwork(
        id: String,
        key: String,
    ) {
        check(dao.artistArtwork(id) != null) { "The artist is missing" }
        dao.updateArtistOnlineArtwork(id, key, timestamp())
    }

    /**
     * Album artwork exactly as the pinned desktop returns it: the stored
     * `albums.artwork_key` only. A blank key means the album view draws its
     * placeholder even when one of the album's tracks carries artwork; the
     * desktop never resolves an album cover through its tracks.
     */
    suspend fun albumArtworkKey(albumID: String): String? = dao.albumArtworkKey(albumID)?.takeIf { it.isNotBlank() }

    suspend fun artworkKeys(): Set<String> =
        dao
            .artworkKeys()
            .filterNotNull()
            .filter { it.isNotEmpty() }
            .toSet()

    suspend fun allArtists(): List<Artist> =
        dao.artists().map {
            Artist(it.id, it.name, it.normalizationKey, it.sortName)
        }

    suspend fun allGenres(): List<Genre> =
        dao.genres().map {
            Genre(it.id, it.name, it.normalizationKey)
        }

    suspend fun allComposers(): List<Composer> =
        dao.composers().map {
            Composer(it.id, it.name, it.normalizationKey)
        }

    /** Desktop `SQLiteStore.allAlbums`: ordered album credits win, otherwise track credits. */
    suspend fun allAlbums(): List<Album> = albumModels(dao.albums(), dao.albumCredits())

    suspend fun artistsByIds(ids: List<String>): List<Artist> {
        if (ids.isEmpty()) return emptyList()
        return dao.artistsByIds(ids).map { Artist(it.id, it.name, it.normalizationKey, it.sortName) }
    }

    suspend fun composersByIds(ids: List<String>): List<Composer> {
        if (ids.isEmpty()) return emptyList()
        return dao.composersByIds(ids).map { Composer(it.id, it.name, it.normalizationKey) }
    }

    /**
     * Desktop `SQLiteStore.homeOverview`: three fixed rankings, each capped at
     * 28, then hydrated in that exact order.
     */
    suspend fun homeOverview(): HomeOverview =
        HomeOverview(
            recentlyPlayed = hydrateTracks(dao.recentlyPlayedTrackIDs(HomeOverviewLimit)),
            mostListened = hydrateTracks(dao.mostListenedTrackIDs(HomeOverviewLimit)),
            leastListened = hydrateTracks(dao.leastListenedTrackIDs(HomeOverviewLimit)),
        )

    /** Desktop `SQLiteStore.recentlyAddedTracks`: creation order, limit and album-artwork fallback. */
    suspend fun recentlyAdded(limit: Int): List<Track> {
        if (limit !in 1..500) throw LibraryException(LibraryError.InvalidSettings)
        return hydrateTracks(dao.recentlyAddedTrackIDs(limit))
    }

    /** Desktop `SQLiteStore.playbackTracks(offset:limit:)`: sort-title pages, hydrated. */
    suspend fun libraryTracks(
        offset: Int,
        limit: Int,
    ): List<Track> {
        if (offset < 0 || limit !in 1..500) throw LibraryException(LibraryError.InvalidSettings)
        return hydrateRows(dao.browseTrackPage(offset, limit))
    }

    /** Every stored track with relationships, for playlist membership screens. */
    suspend fun allTracks(): List<Track> = hydrateRows(dao.rawTracks())

    /** Desktop `SQLiteStore.search`: ranked hits at most [SearchQuery.Limit]. */
    suspend fun searchHits(query: SearchQuery): List<SearchHit> = search.search(query)

    suspend fun searchDocumentCount(): Int = search.documentCount()

    suspend fun isSearchIndexInitialized(): Boolean = search.isInitialIndexComplete()

    /** Desktop `SQLiteStore.rebuildSearchIndex`; callers own the busy snapshot. */
    suspend fun rebuildSearchIndex() = search.rebuild()

    /** Local analysis rows for Mood Radio; incomplete feature rows stay blank. */
    suspend fun moodRadioTracks(): List<com.amwolfstein.sistrum.mood.MoodRadioTrack> = moodRadioModels(dao.moodRadioTracks())

    /** Mood Radio candidates only, so a refill never hydrates the whole library. */
    suspend fun moodRadioTracks(ids: List<String>): List<com.amwolfstein.sistrum.mood.MoodRadioTrack> {
        if (ids.isEmpty()) return emptyList()
        return moodRadioModels(dao.moodRadioTracks(ids))
    }

    /** Tracks the Mood Radio action can offer: analysis on and every feature present. */
    suspend fun moodRadioEligibleTrackIDs(): Set<String> = dao.moodRadioEligibleTrackIDs().toSet()

    /** Desktop `SQLiteStore.playbackTracks(ids:)`: requested order, missing IDs omitted. */
    suspend fun playbackTracks(ids: List<String>): List<Track> {
        if (ids.isEmpty()) return emptyList()
        return hydrateTracks(ids)
    }

    /** Desktop `SQLiteStore.albumTracks`: disc, track, sort title and ID beyond the detail page. */
    suspend fun albumPlaybackTracks(id: String): List<Track> {
        if (id.isEmpty()) throw LibraryException(LibraryError.InvalidSettings)
        currentCoroutineContext().ensureActive()
        return hydrateRows(dao.browseTracksForAlbum(id))
    }

    /** Desktop artist playback selection: every credit path in the grouped detail order. */
    suspend fun artistPlaybackTracks(id: String): List<Track> = artistDetails(id)?.tracks.orEmpty()

    suspend fun genrePlaybackTracks(id: String): List<Track> = genreDetails(id)?.tracks.orEmpty()

    suspend fun composerPlaybackTracks(id: String): List<Track> = composerDetails(id)?.tracks.orEmpty()

    /** Desktop `SQLiteStore.samplePlaybackTracks`: random sample, returned in library order. */
    suspend fun samplePlaybackTracks(limit: Int): List<Track> {
        if (limit <= 0) throw LibraryException(LibraryError.InvalidSettings)
        return hydrateTracks(dao.randomTrackIDs(limit))
    }

    /** IDs still represented by the authoritative local table, in requested order. */
    suspend fun availablePlaybackTrackIDs(ids: Collection<String>): Set<String> {
        if (ids.isEmpty()) return emptySet()
        val requested = ids.toList()
        val found = mutableSetOf<String>()
        for (batch in requested.distinct().chunked(500)) found += dao.existingTrackIDs(batch)
        return requested.filterTo(LinkedHashSet()) { it in found }
    }

    /** Desktop `SQLiteStore.artistDetails`: every credit path, de-duplicated, playback order. */
    suspend fun artistDetails(id: String): LibraryEntityDetails? {
        currentCoroutineContext().ensureActive()
        val header = dao.artistDetailHeader(id) ?: return null
        val tracks = hydrateTracks(dao.artistMatchingTrackIDs(id))
        val albums =
            albumsForTracksAndIDs(
                tracks = tracks,
                extraAlbumIDs = dao.artistMatchingAlbumIDs(id),
            )
        return entityDetails(
            name = header.name,
            albums = albums,
            tracks = tracks,
            artworkKey = header.artworkKey.ifBlank { null },
        )
    }

    /** Desktop `SQLiteStore.albumDetails`: the album and every track, never a page. */
    suspend fun albumDetails(id: String): LibraryEntityDetails? {
        currentCoroutineContext().ensureActive()
        val album = albumsForTracksAndIDs(emptyList(), listOf(id)).firstOrNull() ?: return null
        val tracks = hydrateRows(dao.browseTracksForAlbum(id))
        return LibraryEntityDetails(
            name = album.title,
            albums = listOf(album),
            tracks = tracks,
            artworkKey = album.artworkKey.ifBlank { null },
        )
    }

    suspend fun genreDetails(id: String): LibraryEntityDetails? {
        currentCoroutineContext().ensureActive()
        val name = dao.genreName(id)?.name ?: return null
        val tracks = hydrateTracks(dao.genreMatchingTrackIDs(id))
        return entityDetails(name, albumsForTracksAndIDs(tracks, emptyList()), tracks, artworkKey = null)
    }

    suspend fun composerDetails(id: String): LibraryEntityDetails? {
        currentCoroutineContext().ensureActive()
        val name = dao.composerName(id)?.name ?: return null
        val tracks = hydrateTracks(dao.composerMatchingTrackIDs(id))
        return entityDetails(name, albumsForTracksAndIDs(tracks, emptyList()), tracks, artworkKey = null)
    }

    suspend fun albumsByIds(ids: List<String>): List<Album> {
        val unique = ids.distinct()
        if (unique.isEmpty()) return emptyList()
        val rows = mutableListOf<LocalAlbumRow>()
        val credits = mutableListOf<LocalAlbumCreditRow>()
        for (batch in unique.chunked(500)) {
            rows += dao.albumsByIds(batch)
            credits += dao.albumCreditsByIds(batch)
        }
        return albumModels(rows, credits)
    }

    /** Desktop `updateFavorite`: atomically flips or sets the persisted flag. */
    suspend fun updateFavorite(
        id: String,
        setTo: Boolean?,
    ): Boolean =
        database.withTransaction {
            val updated = dao.setFavorite(id, setTo)
            if (updated == 0) throw LibraryException(LibraryError.MissingTrack)
            dao.isFavorite(id) ?: throw LibraryException(LibraryError.MissingTrack)
        }

    // Local lyrics

    override suspend fun lyrics(trackId: String): StoredLyrics {
        val row = dao.lyrics(trackId) ?: return StoredLyrics(null, null)
        val embedded = row.metaContent.takeIf(String::isNotEmpty)?.let { Lyric(it, "embedded") }
        val provider =
            if (row.content.isEmpty()) {
                null
            } else {
                val metaCredit =
                    runCatching {
                        json
                            .parseToJsonElement(row.meta)
                            .jsonObject["credit"]
                            ?.jsonPrimitive
                            ?.contentOrNull
                    }.getOrNull().orEmpty()
                Lyric(
                    content = row.content,
                    source = row.source,
                    format = LyricsFormat.entries.firstOrNull { it.name == row.format },
                    credit = row.credit.ifEmpty { metaCredit },
                )
            }
        return StoredLyrics(embedded, provider)
    }

    override suspend fun saveLyrics(
        lyric: Lyric,
        trackId: String,
        manual: Boolean,
    ) {
        currentCoroutineContext().ensureActive()
        if (dao.trackPath(trackId) == null) throw IllegalStateException("Track is not in the local library")
        val meta =
            buildJsonObject {
                if (lyric.credit.isNotEmpty()) put("credit", lyric.credit)
            }
        dao.saveLyrics(
            trackId = trackId,
            content = lyric.content,
            source = lyric.source,
            format = lyric.format?.name.orEmpty(),
            meta =
                json.encodeToString(
                    kotlinx.serialization.json.JsonObject
                        .serializer(),
                    meta,
                ),
            credit = lyric.credit,
            manual = manual,
            now = timestamp(),
        )
        LocalDataInvalidation.changed("lyrics")
    }

    override fun updates(trackId: String): Flow<Unit> =
        LocalDataInvalidation
            .observe("lyrics")
            .map { dao.lyrics(trackId) }
            .distinctUntilChanged()
            .map { }

    /** One transaction, so a reindex cannot land between the metadata check and the write. */
    override suspend fun saveFetchedLyrics(
        lyric: Lyric,
        trackId: String,
        query: LyricsPluginQuery,
    ): Boolean = database.withTransaction { super.saveFetchedLyrics(lyric, trackId, query) }

    override suspend fun isManualSelection(trackId: String): Boolean =
        dao.lyrics(trackId)?.let { it.manual && it.content.isNotEmpty() } == true

    /**
     * Desktop metadata edits clear the cached provider lyric but keep the embedded tag text and a
     * user's explicit selection. Existing rows default to manual, so old data is never destroyed.
     */
    suspend fun invalidateProviderLyrics(trackId: String) {
        val row = dao.lyrics(trackId) ?: return
        if (row.content.isEmpty() || row.manual) return
        dao.saveLyrics(
            trackId = trackId,
            content = "",
            source = "",
            format = "",
            meta = "{}",
            credit = "",
            manual = false,
            now = timestamp(),
        )
        LocalDataInvalidation.changed("lyrics")
    }

    override suspend fun localLyricsSettings(): LocalLyricsSettings {
        val row = dao.lyricsSettings() ?: throw LibraryException(LibraryError.InvalidSettings)
        val folder = row.folderUri.takeIf(String::isNotEmpty)?.let { LyricsFolder(row.folderPath, it) }
        return LocalLyricsSettings(
            preferLocal = row.preferLocal,
            subfolderEnabled = row.subfolderEnabled,
            subfolderName = row.subfolderName,
            folderEnabled = row.folderEnabled,
            folder = folder,
        )
    }

    override suspend fun updateLocalLyricsSettings(update: (LocalLyricsSettings) -> LocalLyricsSettings): LocalLyricsSettings =
        database.withTransaction {
            currentCoroutineContext().ensureActive()
            val updated = update(localLyricsSettings())
            if (!LocalLyricsSettings.validSubfolder(updated.subfolderName)) {
                throw IllegalArgumentException("invalid lyrics subfolder")
            }
            // The read and the write stay in one transaction so two quick settings edits cannot
            // overwrite each other with a stale copy of the other columns.
            beforeLyricsSettingsWrite()
            val result =
                dao.updateLyricsSettings(
                    preferLocal = updated.preferLocal,
                    subfolderEnabled = updated.subfolderEnabled,
                    subfolderName = updated.subfolderName,
                    folderEnabled = updated.folderEnabled,
                    folderPath = updated.folder?.path.orEmpty(),
                    folderUri = updated.folder?.uri.orEmpty(),
                )
            check(result == 1) { "The settings row is missing" }
            LocalDataInvalidation.changed("app_settings")
            updated
        }

    fun localLyricsSettingsFlow(): Flow<LocalLyricsSettings> =
        LocalDataInvalidation
            .observe("app_settings")
            .map { localLyricsSettings() }
            .distinctUntilChanged()

    override suspend fun trackPath(trackId: String): String? = dao.trackPath(trackId)

    override suspend fun accessibleFolder(path: String): LyricsFolder? =
        dao
            .folders()
            .filter { LibraryPolicy.contains(it.path, path) }
            .maxByOrNull { it.path.length }
            ?.let { LyricsFolder(it.path, it.bookmark.toString(Charsets.UTF_8)) }

    override suspend fun lyricsQuery(trackId: String): LyricsPluginQuery? {
        val track = playbackTracks(listOf(trackId)).firstOrNull() ?: return null
        val artist = track.artists.firstOrNull()?.name ?: track.rawArtistNames.substringBefore(',').trim()
        return LyricsPluginQuery(
            title = track.title,
            artist = artist,
            album = track.albumTitle,
            isrc = track.isrc,
            durationSeconds = track.duration,
        )
    }

    private companion object {
        const val HomeOverviewLimit = 28
    }
}
