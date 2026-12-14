package me.misa198.airmedy.library.storage

import androidx.room.Dao
import androidx.room.Query
import androidx.room.SkipQueryVerification
import kotlinx.coroutines.flow.Flow

internal data class LocalSettingsRow(
    val interval: String,
    val artists: String,
    val albumArtists: String,
    val genres: String,
    val composers: String,
)

internal data class LocalLyricsRow(
    val metaContent: String,
    val content: String,
    val source: String,
    val format: String,
    val meta: String,
    val credit: String,
    val manual: Boolean,
)

internal data class LocalLyricsSettingsRow(
    val preferLocal: Boolean,
    val subfolderEnabled: Boolean,
    val subfolderName: String,
    val folderEnabled: Boolean,
    val folderPath: String,
    val folderUri: String,
)

internal data class LocalSyncStateRow(
    val signature: String,
    val metadataVersion: Int,
    val updatedAt: String,
)

internal data class LocalFileStampRow(
    val fileSize: Long,
    val mtime: Long,
)

internal data class LocalFolderRow(
    val id: String,
    val path: String,
    val bookmark: ByteArray,
    val createdAt: String,
)

internal data class RawTrackRow(
    val id: String,
    val path: String,
    val title: String,
    val sortTitle: String,
    val albumId: String?,
    val albumTitle: String,
    val albumSortTitle: String,
    val albumNormalizationKey: String,
    val albumReleaseDate: String,
    val albumOriginalDate: String,
    val albumCopyright: String,
    val albumArtworkKey: String,
    val format: String,
    val codec: String,
    val artworkKey: String,
    val rawArtists: String,
    val rawAlbumArtists: String,
    val rawGenres: String,
    val rawComposers: String,
    val copyright: String,
    val label: String,
    val isrc: String,
    val otherMetadata: String,
    val releaseDate: String,
    val originalDate: String,
    val trackNumber: Int,
    val totalTracks: Int,
    val discNumber: Int,
    val totalDiscs: Int,
    val duration: Int,
    val bitrate: Int,
    val sampleRate: Int,
    val bitDepth: Int,
    val bpm: Int,
    val fileSize: Long,
    val mtime: Long,
    val playCount: Int,
    val isFavorite: Boolean,
    val createdAt: String,
)

internal data class LocalAlbumRow(
    val id: String,
    val title: String,
    val sortTitle: String,
    val normalizationKey: String,
    val releaseDate: String,
    val originalDate: String,
    val copyright: String,
    val artworkKey: String,
    val createdAt: String,
)

internal data class LocalAlbumCreditRow(
    val albumId: String,
    val id: String,
    val name: String,
    val sortName: String,
    val normalizationKey: String,
    val position: Int,
)

internal data class LocalArtistRow(
    val id: String,
    val name: String,
    val sortName: String,
    val normalizationKey: String,
)

internal data class LocalNamedRow(
    val id: String,
    val name: String,
    val normalizationKey: String,
)

internal data class LocalArtistDetailRow(
    val name: String,
    val artworkKey: String,
)

internal data class LocalNamedEntityRow(
    val name: String,
)

internal data class LocalTrackArtistRow(
    val trackId: String,
    val id: String,
    val name: String,
    val position: Int,
)

internal data class LocalTrackFacetRow(
    val trackId: String,
    val id: String,
    val name: String,
    val normalizationKey: String,
    val position: Int,
)

internal data class LocalFavoriteRow(
    val id: String,
    val isFavorite: Boolean,
)

internal data class LocalTrackStampRow(
    val id: String,
    val path: String,
    val fileSize: Long,
    val mtime: Long,
)

internal data class LocalTrackMetadataRow(
    val title: String,
    val rawArtists: String,
    val isrc: String,
    val duration: Int,
    val albumTitle: String?,
)

internal data class LocalTrackPathRow(val id: String, val path: String)

internal data class LocalMoodRadioRow(
    val id: String,
    val albumId: String,
    val artistId: String,
    val energy: Double?,
    val danceability: Double?,
    val brightness: Double?,
    val tempo: Double?,
)

internal data class LocalArtistIDRow(val id: String)

internal data class LocalArtistArtworkRow(
    val id: String,
    val name: String,
    val manualKey: String?,
    val localKey: String?,
    val onlineKey: String?,
    val provider: String?,
    val sourceURL: String?,
    val attempted: Boolean,
)

internal data class LocalArtistArtworkSettingsRow(
    val providersJson: String,
    val automaticFetch: Boolean,
)

internal data class LocalLyricsPluginSettingsRow(
    val providersJson: String,
    val formatsJson: String,
    val migrated: Boolean,
)

/**
 * Typed access to the authoritative local tables. Services never build SQL for
 * `app_settings`; the settings row is read and written through this DAO.
 */
@Dao
@SkipQueryVerification
internal interface LocalLibraryDao {
    @Query(
        """
        SELECT library_sync_interval AS interval,
               artist_delimiters AS artists,
               album_artist_delimiters AS albumArtists,
               genre_delimiters AS genres,
               composer_delimiters AS composers
        FROM app_settings WHERE id = 1
        """,
    )
    suspend fun settings(): LocalSettingsRow?

    @Query(
        """
        UPDATE app_settings
        SET library_sync_interval = :interval,
            artist_delimiters = :artists,
            album_artist_delimiters = :albumArtists,
            genre_delimiters = :genres,
            composer_delimiters = :composers
        WHERE id = 1
        """,
    )
    suspend fun updateSettings(
        interval: String,
        artists: String,
        albumArtists: String,
        genres: String,
        composers: String,
    ): Int

    @Query(
        """
        SELECT meta_content AS metaContent, content, source, format, meta, credit, manual
        FROM lyrics WHERE track_id = :trackId LIMIT 1
        """,
    )
    suspend fun lyrics(trackId: String): LocalLyricsRow?

    @Query(
        """
        INSERT INTO lyrics (track_id, meta_content, content, source, format, meta, credit, manual, created_at, updated_at)
        VALUES (:trackId, '', :content, :source, :format, :meta, :credit, :manual, :now, :now)
        ON CONFLICT(track_id) DO UPDATE SET
            content = excluded.content,
            source = excluded.source,
            format = excluded.format,
            meta = excluded.meta,
            credit = excluded.credit,
            manual = excluded.manual,
            updated_at = excluded.updated_at
        """,
    )
    suspend fun saveLyrics(
        trackId: String,
        content: String,
        source: String,
        manual: Boolean,
        format: String,
        meta: String,
        credit: String,
        now: String,
    ): Long

    @Query(
        """
        SELECT prefer_local_lyrics AS preferLocal,
               lyrics_subfolder_enabled AS subfolderEnabled,
               lyrics_subfolder_name AS subfolderName,
               lyrics_folder_enabled AS folderEnabled,
               lyrics_folder_path AS folderPath,
               lyrics_folder_uri AS folderUri
        FROM app_settings WHERE id = 1
        """,
    )
    suspend fun lyricsSettings(): LocalLyricsSettingsRow?

    @Query(
        """
        SELECT prefer_local_lyrics AS preferLocal,
               lyrics_subfolder_enabled AS subfolderEnabled,
               lyrics_subfolder_name AS subfolderName,
               lyrics_folder_enabled AS folderEnabled,
               lyrics_folder_path AS folderPath,
               lyrics_folder_uri AS folderUri
        FROM app_settings WHERE id = 1
        """,
    )
    fun observeLyricsSettings(): Flow<LocalLyricsSettingsRow>

    @Query("SELECT path FROM tracks WHERE id = :id LIMIT 1")
    suspend fun trackPath(id: String): String?

    @Query(
        """
        UPDATE app_settings SET
            prefer_local_lyrics = :preferLocal,
            lyrics_subfolder_enabled = :subfolderEnabled,
            lyrics_subfolder_name = :subfolderName,
            lyrics_folder_enabled = :folderEnabled,
            lyrics_folder_path = :folderPath,
            lyrics_folder_uri = :folderUri
        WHERE id = 1
        """,
    )
    suspend fun updateLyricsSettings(
        preferLocal: Boolean,
        subfolderEnabled: Boolean,
        subfolderName: String,
        folderEnabled: Boolean,
        folderPath: String,
        folderUri: String,
    ): Int

    @Query(
        """
        SELECT delimiters_signature AS signature,
               metadata_schema_version AS metadataVersion,
               updated_at AS updatedAt
        FROM library_sync_state WHERE id = 1
        """,
    )
    suspend fun syncState(): LocalSyncStateRow?

    @Query(
        """
        UPDATE library_sync_state
        SET delimiters_signature = :signature,
            metadata_schema_version = COALESCE(:metadataVersion, metadata_schema_version),
            updated_at = :updatedAt
        WHERE id = 1
        """,
    )
    suspend fun updateSyncState(signature: String, metadataVersion: Int?, updatedAt: String): Int

    @Query("SELECT count(*) FROM tracks")
    suspend fun trackCount(): Int

    @Query(
        """
        SELECT t.id AS id, COALESCE(t.album_id, '') AS albumId,
               COALESCE((SELECT ta.artist_id FROM track_artists ta
                         WHERE ta.track_id = t.id ORDER BY ta.position LIMIT 1), '') AS artistId,
               tf.energy AS energy, tf.danceability AS danceability,
               tf.brightness AS brightness, tf.tempo AS tempo
        FROM tracks t LEFT JOIN track_features tf ON tf.track_id = t.id
        ORDER BY t.sort_title, t.id
        """,
    )
    suspend fun moodRadioTracks(): List<LocalMoodRadioRow>

    @Query(
        """
        SELECT t.id AS id, COALESCE(t.album_id, '') AS albumId,
               COALESCE((SELECT ta.artist_id FROM track_artists ta
                         WHERE ta.track_id = t.id ORDER BY ta.position LIMIT 1), '') AS artistId,
               tf.energy AS energy, tf.danceability AS danceability,
               tf.brightness AS brightness, tf.tempo AS tempo
        FROM tracks t LEFT JOIN track_features tf ON tf.track_id = t.id
        WHERE t.id IN (:ids)
        ORDER BY t.sort_title, t.id
        """,
    )
    suspend fun moodRadioTracks(ids: List<String>): List<LocalMoodRadioRow>

    @Query(
        """
        SELECT t.id FROM tracks t
        WHERE (SELECT library_analysis_enabled FROM app_settings WHERE id = 1) = 1
        ORDER BY t.sort_title, t.id
        """,
    )
    suspend fun moodRadioEligibleTrackIDs(): List<String>

    @Query("SELECT count(*) FROM watched_folders")
    suspend fun folderCount(): Int

    @Query(
        """
        SELECT id, path, bookmark_data AS bookmark, created_at AS createdAt
        FROM watched_folders
        ORDER BY (julianday(created_at) IS NULL), julianday(created_at), id
        """,
    )
    suspend fun folders(): List<LocalFolderRow>

    @Query(
        """
        INSERT INTO watched_folders (id, path, bookmark_data, created_at)
        VALUES (:id, :path, :bookmark, :createdAt)
        """,
    )
    suspend fun insertFolder(id: String, path: String, bookmark: ByteArray, createdAt: String)

    @Query("DELETE FROM watched_folders WHERE id = :id")
    suspend fun deleteFolder(id: String)

    @Query(
        """
        SELECT t.id AS id, t.path AS path, t.title AS title, t.sort_title AS sortTitle,
               t.album_id AS albumId,
               COALESCE(a.title, '') AS albumTitle,
               COALESCE(a.sort_title, '') AS albumSortTitle,
               COALESCE(a.normalization_key, '') AS albumNormalizationKey,
               COALESCE(a.release_date, '') AS albumReleaseDate,
               COALESCE(a.original_date, '') AS albumOriginalDate,
               COALESCE(a.copyright, '') AS albumCopyright,
               COALESCE(a.artwork_key, '') AS albumArtworkKey,
               t.format AS format, t.codec AS codec, t.artwork_key AS artworkKey,
               t.raw_artist_names AS rawArtists,
               t.raw_album_artist_names AS rawAlbumArtists,
               t.raw_genre_names AS rawGenres,
               t.raw_composer_names AS rawComposers,
               t.copyright AS copyright, t.label AS label, t.isrc AS isrc,
               t.other_metadata AS otherMetadata,
               t.release_date AS releaseDate, t.original_date AS originalDate,
               t.track_number AS trackNumber, t.total_tracks AS totalTracks,
               t.disc_number AS discNumber, t.total_discs AS totalDiscs,
               t.duration AS duration, t.bitrate AS bitrate,
               t.sample_rate AS sampleRate, t.bit_depth AS bitDepth,
               t.bpm AS bpm, t.file_size AS fileSize, t.mtime AS mtime,
               t.play_count AS playCount, t.is_favorite AS isFavorite,
               t.created_at AS createdAt
        FROM tracks t LEFT JOIN albums a ON t.album_id = a.id ORDER BY t.id
        """,
    )
    suspend fun rawTracks(): List<RawTrackRow>

    @Query(
        """
        SELECT t.id AS id, t.path AS path, t.title AS title, t.sort_title AS sortTitle,
               t.album_id AS albumId,
               COALESCE(a.title, '') AS albumTitle,
               COALESCE(a.sort_title, '') AS albumSortTitle,
               COALESCE(a.normalization_key, '') AS albumNormalizationKey,
               COALESCE(a.release_date, '') AS albumReleaseDate,
               COALESCE(a.original_date, '') AS albumOriginalDate,
               COALESCE(a.copyright, '') AS albumCopyright,
               COALESCE(a.artwork_key, '') AS albumArtworkKey,
               t.format AS format, t.codec AS codec, t.artwork_key AS artworkKey,
               t.raw_artist_names AS rawArtists,
               t.raw_album_artist_names AS rawAlbumArtists,
               t.raw_genre_names AS rawGenres,
               t.raw_composer_names AS rawComposers,
               t.copyright AS copyright, t.label AS label, t.isrc AS isrc,
               t.other_metadata AS otherMetadata,
               t.release_date AS releaseDate, t.original_date AS originalDate,
               t.track_number AS trackNumber, t.total_tracks AS totalTracks,
               t.disc_number AS discNumber, t.total_discs AS totalDiscs,
               t.duration AS duration, t.bitrate AS bitrate,
               t.sample_rate AS sampleRate, t.bit_depth AS bitDepth,
               t.bpm AS bpm, t.file_size AS fileSize, t.mtime AS mtime,
               t.play_count AS playCount, t.is_favorite AS isFavorite,
               t.created_at AS createdAt
        FROM tracks t LEFT JOIN albums a ON t.album_id = a.id
        WHERE t.path = :root OR substr(t.path, 1, length(:prefix)) = :prefix
        ORDER BY t.id
        """,
    )
    suspend fun rawTracksUnder(root: String, prefix: String): List<RawTrackRow>

    @Query(
        """
        SELECT t.id AS id, t.path AS path, t.title AS title, t.sort_title AS sortTitle,
               t.album_id AS albumId,
               COALESCE(a.title, '') AS albumTitle,
               COALESCE(a.sort_title, '') AS albumSortTitle,
               COALESCE(a.normalization_key, '') AS albumNormalizationKey,
               COALESCE(a.release_date, '') AS albumReleaseDate,
               COALESCE(a.original_date, '') AS albumOriginalDate,
               COALESCE(a.copyright, '') AS albumCopyright,
               COALESCE(a.artwork_key, '') AS albumArtworkKey,
               t.format AS format, t.codec AS codec, t.artwork_key AS artworkKey,
               t.raw_artist_names AS rawArtists,
               t.raw_album_artist_names AS rawAlbumArtists,
               t.raw_genre_names AS rawGenres,
               t.raw_composer_names AS rawComposers,
               t.copyright AS copyright, t.label AS label, t.isrc AS isrc,
               t.other_metadata AS otherMetadata,
               t.release_date AS releaseDate, t.original_date AS originalDate,
               t.track_number AS trackNumber, t.total_tracks AS totalTracks,
               t.disc_number AS discNumber, t.total_discs AS totalDiscs,
               t.duration AS duration, t.bitrate AS bitrate,
               t.sample_rate AS sampleRate, t.bit_depth AS bitDepth,
               t.bpm AS bpm, t.file_size AS fileSize, t.mtime AS mtime,
               t.play_count AS playCount, t.is_favorite AS isFavorite,
               t.created_at AS createdAt
        FROM tracks t LEFT JOIN albums a ON t.album_id = a.id
        WHERE t.id IN (:ids)
        """,
    )
    suspend fun browseTracksByIds(ids: List<String>): List<RawTrackRow>

    @Query(
        """
        SELECT t.id AS id, t.path AS path, t.title AS title, t.sort_title AS sortTitle,
               t.album_id AS albumId,
               COALESCE(a.title, '') AS albumTitle,
               COALESCE(a.sort_title, '') AS albumSortTitle,
               COALESCE(a.normalization_key, '') AS albumNormalizationKey,
               COALESCE(a.release_date, '') AS albumReleaseDate,
               COALESCE(a.original_date, '') AS albumOriginalDate,
               COALESCE(a.copyright, '') AS albumCopyright,
               COALESCE(a.artwork_key, '') AS albumArtworkKey,
               t.format AS format, t.codec AS codec, t.artwork_key AS artworkKey,
               t.raw_artist_names AS rawArtists,
               t.raw_album_artist_names AS rawAlbumArtists,
               t.raw_genre_names AS rawGenres,
               t.raw_composer_names AS rawComposers,
               t.copyright AS copyright, t.label AS label, t.isrc AS isrc,
               t.other_metadata AS otherMetadata,
               t.release_date AS releaseDate, t.original_date AS originalDate,
               t.track_number AS trackNumber, t.total_tracks AS totalTracks,
               t.disc_number AS discNumber, t.total_discs AS totalDiscs,
               t.duration AS duration, t.bitrate AS bitrate,
               t.sample_rate AS sampleRate, t.bit_depth AS bitDepth,
               t.bpm AS bpm, t.file_size AS fileSize, t.mtime AS mtime,
               t.play_count AS playCount, t.is_favorite AS isFavorite,
               t.created_at AS createdAt
        FROM tracks t JOIN albums a ON a.id = t.album_id
        WHERE t.album_id = :albumId
        ORDER BY t.disc_number, t.track_number, t.sort_title, t.id
        """,
    )
    suspend fun browseTracksForAlbum(albumId: String): List<RawTrackRow>

    @Query(
        """
        SELECT t.id AS id, t.path AS path, t.title AS title, t.sort_title AS sortTitle,
               t.album_id AS albumId,
               COALESCE(a.title, '') AS albumTitle,
               COALESCE(a.sort_title, '') AS albumSortTitle,
               COALESCE(a.normalization_key, '') AS albumNormalizationKey,
               COALESCE(a.release_date, '') AS albumReleaseDate,
               COALESCE(a.original_date, '') AS albumOriginalDate,
               COALESCE(a.copyright, '') AS albumCopyright,
               COALESCE(a.artwork_key, '') AS albumArtworkKey,
               t.format AS format, t.codec AS codec, t.artwork_key AS artworkKey,
               t.raw_artist_names AS rawArtists,
               t.raw_album_artist_names AS rawAlbumArtists,
               t.raw_genre_names AS rawGenres,
               t.raw_composer_names AS rawComposers,
               t.copyright AS copyright, t.label AS label, t.isrc AS isrc,
               t.other_metadata AS otherMetadata,
               t.release_date AS releaseDate, t.original_date AS originalDate,
               t.track_number AS trackNumber, t.total_tracks AS totalTracks,
               t.disc_number AS discNumber, t.total_discs AS totalDiscs,
               t.duration AS duration, t.bitrate AS bitrate,
               t.sample_rate AS sampleRate, t.bit_depth AS bitDepth,
               t.bpm AS bpm, t.file_size AS fileSize, t.mtime AS mtime,
               t.play_count AS playCount, t.is_favorite AS isFavorite,
               t.created_at AS createdAt
        FROM tracks t LEFT JOIN albums a ON t.album_id = a.id
        ORDER BY t.sort_title, t.id LIMIT :limit OFFSET :offset
        """,
    )
    suspend fun browseTrackPage(offset: Int, limit: Int): List<RawTrackRow>

    // Text ordering is not safe for timestamps written before the fixed-width
    // format: "12:00:00Z" sorts after "12:00:00.001Z". Compare parsed instants
    // so both old mixed rows and new fractional rows stay chronological.
    @Query(
        "SELECT id FROM tracks WHERE play_count > 0 " +
            "ORDER BY (julianday(updated_at) IS NULL), julianday(updated_at) DESC, id LIMIT :limit",
    )
    suspend fun recentlyPlayedTrackIDs(limit: Int): List<String>

    @Query("SELECT id FROM tracks WHERE play_count > 0 ORDER BY play_count DESC, id LIMIT :limit")
    suspend fun mostListenedTrackIDs(limit: Int): List<String>

    @Query(
        "SELECT id FROM tracks " +
            "ORDER BY play_count, (julianday(updated_at) IS NULL), julianday(updated_at), id LIMIT :limit",
    )
    suspend fun leastListenedTrackIDs(limit: Int): List<String>

    @Query("SELECT id FROM tracks WHERE id IN (:ids)")
    suspend fun existingTrackIDs(ids: List<String>): List<String>

    @Query(
        "SELECT id FROM (SELECT id, sort_title FROM tracks ORDER BY random() LIMIT :limit) " +
            "ORDER BY sort_title, id",
    )
    suspend fun randomTrackIDs(limit: Int): List<String>

    @Query(
        "SELECT id FROM tracks " +
            "ORDER BY (julianday(created_at) IS NULL), julianday(created_at) DESC, id LIMIT :limit",
    )
    suspend fun recentlyAddedTrackIDs(limit: Int): List<String>

    @Query(
        """
        SELECT id, title, sort_title AS sortTitle, normalization_key AS normalizationKey,
               release_date AS releaseDate, original_date AS originalDate, copyright,
               artwork_key AS artworkKey, created_at AS createdAt
        FROM albums ORDER BY sort_title COLLATE NOCASE, id
        """,
    )
    suspend fun albums(): List<LocalAlbumRow>

    @Query(
        """
        SELECT id, title, sort_title AS sortTitle, normalization_key AS normalizationKey,
               release_date AS releaseDate, original_date AS originalDate, copyright,
               artwork_key AS artworkKey, created_at AS createdAt
        FROM albums WHERE id IN (:ids) ORDER BY sort_title COLLATE NOCASE, id
        """,
    )
    suspend fun albumsByIds(ids: List<String>): List<LocalAlbumRow>

    @Query(
        """
        WITH credits AS (
            SELECT album_id, artist_id, position FROM album_artists
            UNION ALL
            SELECT t.album_id, ta.artist_id, MIN(ta.position) AS position
            FROM tracks t JOIN track_artists ta ON ta.track_id = t.id
            WHERE t.album_id IS NOT NULL
              AND NOT EXISTS (SELECT 1 FROM album_artists aa WHERE aa.album_id = t.album_id)
            GROUP BY t.album_id, ta.artist_id
        )
        SELECT c.album_id AS albumId, a.id AS id, a.name AS name, a.sort_name AS sortName,
               a.normalization_key AS normalizationKey, c.position AS position
        FROM credits c JOIN artists a ON a.id = c.artist_id
        ORDER BY c.album_id, c.position, a.sort_name, a.id
        """,
    )
    suspend fun albumCredits(): List<LocalAlbumCreditRow>

    @Query(
        """
        WITH credits AS (
            SELECT album_id, artist_id, position FROM album_artists
            UNION ALL
            SELECT t.album_id, ta.artist_id, MIN(ta.position) AS position
            FROM tracks t JOIN track_artists ta ON ta.track_id = t.id
            WHERE t.album_id IS NOT NULL
              AND NOT EXISTS (SELECT 1 FROM album_artists aa WHERE aa.album_id = t.album_id)
            GROUP BY t.album_id, ta.artist_id
        )
        SELECT c.album_id AS albumId, a.id AS id, a.name AS name, a.sort_name AS sortName,
               a.normalization_key AS normalizationKey, c.position AS position
        FROM credits c JOIN artists a ON a.id = c.artist_id
        WHERE c.album_id IN (:ids)
        ORDER BY c.album_id, c.position, a.sort_name, a.id
        """,
    )
    suspend fun albumCreditsByIds(ids: List<String>): List<LocalAlbumCreditRow>

    @Query("SELECT id, name, sort_name AS sortName, normalization_key AS normalizationKey FROM artists ORDER BY sort_name COLLATE NOCASE, id")
    suspend fun artists(): List<LocalArtistRow>

    @Query("SELECT id, name, sort_name AS sortName, normalization_key AS normalizationKey FROM artists WHERE id IN (:ids)")
    suspend fun artistsByIds(ids: List<String>): List<LocalArtistRow>

    @Query(
        """
        SELECT id AS id, name AS name, artwork_key_manual AS manualKey, artwork_key_local AS localKey,
               artwork_key_online AS onlineKey, artwork_provider_online AS provider,
               artwork_source_online AS sourceURL, artwork_lookup_attempted AS attempted
        FROM artists ORDER BY name COLLATE NOCASE, id
        """,
    )
    suspend fun artistArtworks(): List<LocalArtistArtworkRow>

    @Query("SELECT id, name, normalization_key AS normalizationKey FROM genres ORDER BY name COLLATE NOCASE, id")
    suspend fun genres(): List<LocalNamedRow>

    @Query("SELECT id, name, normalization_key AS normalizationKey FROM composers ORDER BY name COLLATE NOCASE, id")
    suspend fun composers(): List<LocalNamedRow>

    @Query("SELECT id, name, normalization_key AS normalizationKey FROM composers WHERE id IN (:ids)")
    suspend fun composersByIds(ids: List<String>): List<LocalNamedRow>

    @Query(
        """
        SELECT name, COALESCE(NULLIF(artwork_key_manual,''), NULLIF(artwork_key_local,''),
               NULLIF(artwork_key_online,''), '') AS artworkKey
        FROM artists WHERE id = :id
        """,
    )
    suspend fun artistDetailHeader(id: String): LocalArtistDetailRow?

    @Query("SELECT name FROM genres WHERE id = :id")
    suspend fun genreName(id: String): LocalNamedEntityRow?

    @Query("SELECT name FROM composers WHERE id = :id")
    suspend fun composerName(id: String): LocalNamedEntityRow?

    @Query(
        """
        SELECT track_id AS id FROM track_artists WHERE artist_id = :id
        UNION SELECT track_id FROM track_album_artists WHERE artist_id = :id
        UNION SELECT t.id FROM tracks t WHERE t.album_id IN (
            SELECT album_id FROM album_artists WHERE artist_id = :id
        )
        """,
    )
    suspend fun artistMatchingTrackIDs(id: String): List<String>

    @Query(
        """
        SELECT album_id AS id FROM album_artists WHERE artist_id = :id
        UNION SELECT t.album_id FROM tracks t WHERE t.album_id IN (
            SELECT album_id FROM album_artists WHERE artist_id = :id
        )
        """,
    )
    suspend fun artistMatchingAlbumIDs(id: String): List<String>

    @Query("SELECT track_id AS id FROM track_genres WHERE genre_id = :id")
    suspend fun genreMatchingTrackIDs(id: String): List<String>

    @Query("SELECT track_id AS id FROM track_composers WHERE composer_id = :id")
    suspend fun composerMatchingTrackIDs(id: String): List<String>

    @Query(
        """
        SELECT r.track_id AS trackId, a.id AS id, a.name AS name, r.position AS position
        FROM track_artists r JOIN artists a ON a.id = r.artist_id
        WHERE r.track_id IN (:ids)
        ORDER BY r.track_id, r.position, a.id
        """,
    )
    suspend fun trackArtists(ids: List<String>): List<LocalTrackArtistRow>

    @Query(
        """
        SELECT r.track_id AS trackId, a.id AS id, a.name AS name, r.position AS position
        FROM track_album_artists r JOIN artists a ON a.id = r.artist_id
        WHERE r.track_id IN (:ids)
        ORDER BY r.track_id, r.position, a.id
        """,
    )
    suspend fun trackAlbumArtists(ids: List<String>): List<LocalTrackArtistRow>

    @Query(
        """
        SELECT r.track_id AS trackId, g.id AS id, g.name AS name,
               g.normalization_key AS normalizationKey, r.position AS position
        FROM track_genres r JOIN genres g ON g.id = r.genre_id
        WHERE r.track_id IN (:ids)
        ORDER BY r.track_id, r.position, g.id
        """,
    )
    suspend fun trackGenres(ids: List<String>): List<LocalTrackFacetRow>

    @Query(
        """
        SELECT r.track_id AS trackId, c.id AS id, c.name AS name,
               c.normalization_key AS normalizationKey, r.position AS position
        FROM track_composers r JOIN composers c ON c.id = r.composer_id
        WHERE r.track_id IN (:ids)
        ORDER BY r.track_id, r.position, c.id
        """,
    )
    suspend fun trackComposers(ids: List<String>): List<LocalTrackFacetRow>

    @Query(
        """
        SELECT id AS id, path AS path, file_size AS fileSize, mtime AS mtime
        FROM tracks
        WHERE path = :root OR substr(path, 1, length(:prefix)) = :prefix
        """,
    )
    suspend fun trackStamps(root: String, prefix: String): List<LocalTrackStampRow>

    @Query(
        """
        SELECT id AS id, path AS path FROM tracks
        WHERE path = :root OR substr(path, 1, length(:prefix)) = :prefix
        """,
    )
    suspend fun trackPathsUnder(root: String, prefix: String): List<LocalTrackPathRow>

    @Query("SELECT id FROM tracks WHERE path = :path LIMIT 1")
    suspend fun trackID(path: String): String?

    @Query("SELECT path FROM tracks WHERE album_id = :albumId AND id <> :exceptId AND artwork_key = :key")
    suspend fun albumTrackPathsWithArtwork(albumId: String, exceptId: String, key: String): List<String>

    @Query("SELECT artwork_key FROM tracks WHERE id = :id LIMIT 1")
    suspend fun trackArtworkKey(id: String): String?

    @Query(
        """
        SELECT artwork_key FROM tracks
        WHERE album_id = :albumId AND id <> :exceptId AND artwork_key <> ''
          AND artwork_key <> :inheritedKey
        ORDER BY disc_number, track_number, id LIMIT 1
        """,
    )
    suspend fun otherTrackArtworkKey(albumId: String, exceptId: String, inheritedKey: String): String?

    @Query(
        """
        UPDATE tracks SET artwork_key = :replacementKey
        WHERE album_id = :albumId AND id <> :exceptId AND artwork_key = :inheritedKey
        """,
    )
    suspend fun replaceInheritedTrackArtwork(
        albumId: String,
        exceptId: String,
        inheritedKey: String,
        replacementKey: String,
    )

    /** Desktop `SQLiteStore.persist`: the stamp read before the upsert. */
    @Query("SELECT file_size AS fileSize, mtime AS mtime FROM tracks WHERE path = :path")
    suspend fun previousStamp(path: String): LocalFileStampRow?

    @Query(
        """
        SELECT t.title AS title, t.raw_artist_names AS rawArtists, t.isrc AS isrc, t.duration AS duration,
               a.title AS albumTitle
        FROM tracks t LEFT JOIN albums a ON a.id = t.album_id
        WHERE t.path = :path LIMIT 1
        """,
    )
    suspend fun previousMetadata(path: String): LocalTrackMetadataRow?

    @Query("UPDATE tracks SET analysis_pending_mask = 3 WHERE id = :id")
    suspend fun resetAnalysisPending(id: String)

    @Query("DELETE FROM track_analysis_components WHERE track_id = :id")
    suspend fun deleteAnalysisComponents(id: String)

    @Query("DELETE FROM track_features WHERE track_id = :id")
    suspend fun deleteTrackFeatures(id: String)

    @Query("DELETE FROM tracks WHERE id IN (:ids)")
    suspend fun deleteTracks(ids: List<String>)

    @Query(
        """
        INSERT INTO tracks (id, path, title, sort_title, album_id, release_date, original_date,
            track_number, total_tracks, disc_number, total_discs, duration, bitrate, sample_rate,
            bit_depth, format, codec, artwork_key, raw_artist_names, raw_album_artist_names,
            raw_genre_names, raw_composer_names, copyright, label, isrc, bpm, other_metadata,
            file_size, mtime, created_at, updated_at)
        VALUES (:id, :path, :title, :sortTitle, :albumId, :releaseDate, :originalDate,
            :trackNumber, :totalTracks, :discNumber, :totalDiscs, :duration, :bitrate, :sampleRate,
            :bitDepth, :format, :codec, :artworkKey, :rawArtists, :rawAlbumArtists,
            :rawGenres, :rawComposers, :copyright, :label, :isrc, :bpm, :otherMetadata,
            :fileSize, :mtime, :now, :now)
        ON CONFLICT(path) DO UPDATE SET
            title = excluded.title, sort_title = excluded.sort_title,
            album_id = excluded.album_id, release_date = excluded.release_date,
            original_date = excluded.original_date, track_number = excluded.track_number,
            total_tracks = excluded.total_tracks, disc_number = excluded.disc_number,
            total_discs = excluded.total_discs, duration = excluded.duration,
            bitrate = excluded.bitrate, sample_rate = excluded.sample_rate,
            bit_depth = excluded.bit_depth, format = excluded.format, codec = excluded.codec,
            artwork_key = excluded.artwork_key, raw_artist_names = excluded.raw_artist_names,
            raw_album_artist_names = excluded.raw_album_artist_names,
            raw_genre_names = excluded.raw_genre_names,
            raw_composer_names = excluded.raw_composer_names,
            copyright = excluded.copyright, label = excluded.label, isrc = excluded.isrc,
            bpm = excluded.bpm, other_metadata = excluded.other_metadata,
            file_size = excluded.file_size, mtime = excluded.mtime, updated_at = excluded.updated_at
        """,
    )
    suspend fun upsertTrack(
        id: String,
        path: String,
        title: String,
        sortTitle: String,
        albumId: String?,
        releaseDate: String,
        originalDate: String,
        trackNumber: Int,
        totalTracks: Int,
        discNumber: Int,
        totalDiscs: Int,
        duration: Int,
        bitrate: Int,
        sampleRate: Int,
        bitDepth: Int,
        format: String,
        codec: String,
        artworkKey: String,
        rawArtists: String,
        rawAlbumArtists: String,
        rawGenres: String,
        rawComposers: String,
        copyright: String,
        label: String,
        isrc: String,
        bpm: Int,
        otherMetadata: String,
        fileSize: Long,
        mtime: Long,
        now: String,
    )

    @Query(
        """
        INSERT INTO lyrics (track_id, meta_content, created_at, updated_at)
        VALUES (:trackId, :content, :now, :now)
        ON CONFLICT(track_id) DO UPDATE SET
            meta_content = excluded.meta_content, updated_at = excluded.updated_at
        """,
    )
    suspend fun upsertLyrics(trackId: String, content: String, now: String)

    @Query(
        "UPDATE tracks SET is_favorite = CASE WHEN :setTo IS NULL THEN 1 - is_favorite ELSE :setTo END " +
            "WHERE id = :id",
    )
    suspend fun setFavorite(id: String, setTo: Boolean?): Int

    @Query("SELECT id, is_favorite AS isFavorite FROM tracks")
    suspend fun favorites(): List<LocalFavoriteRow>

    @Query("SELECT is_favorite FROM tracks WHERE id = :id LIMIT 1")
    suspend fun isFavorite(id: String): Boolean?

    @Query("UPDATE watched_folders SET bookmark_data = :bookmark WHERE id = :id")
    suspend fun updateBookmark(id: String, bookmark: ByteArray)

    @Query(
        """
        SELECT DISTINCT ta.artist_id AS id
        FROM track_album_artists ta JOIN tracks t ON t.id = ta.track_id
        WHERE t.path = :root OR substr(t.path, 1, length(:prefix)) = :prefix
        """,
    )
    suspend fun albumArtistIDsUnder(root: String, prefix: String): List<LocalArtistIDRow>

    @Query("SELECT id AS id FROM artists WHERE normalization_key = :key")
    suspend fun artistsByNormalizationKey(key: String): List<LocalArtistIDRow>

    @Query("UPDATE artists SET artwork_key_local = :key, updated_at = :now WHERE id = :id")
    suspend fun updateArtistLocalArtwork(id: String, key: String, now: String)

    @Query(
        """
        SELECT id AS id, name AS name,
               artwork_key_manual AS manualKey,
               artwork_key_local AS localKey,
               artwork_key_online AS onlineKey,
               artwork_provider_online AS provider,
               artwork_source_online AS sourceURL,
               artwork_lookup_attempted AS attempted
        FROM artists WHERE id = :id
        """,
    )
    suspend fun artistArtwork(id: String): LocalArtistArtworkRow?

    @Query("UPDATE artists SET artwork_key_manual = :key, updated_at = :now WHERE id = :id")
    suspend fun updateArtistManualArtwork(id: String, key: String, now: String)

    @Query("UPDATE artists SET artwork_key_online = :key, updated_at = :now WHERE id = :id")
    suspend fun updateArtistOnlineArtwork(id: String, key: String, now: String)

    /**
     * Desktop `SQLiteArtistArtworkPlugins.finishArtistArtwork`: the write re-checks the artist name,
     * the one-shot attempt flag, the automatic-fetch switch and manual/local precedence. A late
     * lookup therefore cannot overwrite a choice made after it started.
     */
    @Query(
        """
        UPDATE artists SET artwork_key_online = :key, artwork_provider_online = :provider,
               artwork_source_online = :sourceURL, artwork_lookup_attempted = 1, updated_at = :now
        WHERE id = :id AND name = :name AND artwork_lookup_attempted = 0
          AND EXISTS (SELECT 1 FROM app_settings WHERE id = 1 AND artist_artwork_automatic_fetch = 1)
          AND COALESCE(NULLIF(artwork_key_manual,''), NULLIF(artwork_key_local,''),
                       NULLIF(artwork_key_online,'')) IS NULL
        """,
    )
    suspend fun finishArtistArtwork(
        id: String,
        name: String,
        key: String?,
        provider: String?,
        sourceURL: String?,
        now: String,
    ): Int

    @Query(
        """
        SELECT artist_artwork_providers AS providersJson,
               artist_artwork_automatic_fetch AS automaticFetch
        FROM app_settings WHERE id = 1
        """,
    )
    suspend fun artistArtworkSettings(): LocalArtistArtworkSettingsRow?

    @Query("UPDATE app_settings SET artist_artwork_automatic_fetch = :enabled WHERE id = 1")
    suspend fun updateArtistArtworkAutomaticFetch(enabled: Boolean): Int

    @Query("UPDATE app_settings SET artist_artwork_providers = :json WHERE id = 1")
    suspend fun updateArtistArtworkProviders(json: String): Int

    @Query(
        """
        SELECT lyrics_providers AS providersJson, lyrics_format_order AS formatsJson,
               lyrics_plugins_migrated AS migrated
        FROM app_settings WHERE id = 1
        """,
    )
    suspend fun lyricsPluginSettings(): LocalLyricsPluginSettingsRow?

    @Query("UPDATE app_settings SET lyrics_providers = :providers, lyrics_format_order = :formats WHERE id = 1")
    suspend fun updateLyricsPluginSettings(providers: String, formats: String): Int

    @Query("UPDATE app_settings SET lyrics_plugins_migrated = 1 WHERE id = 1")
    suspend fun markLyricsPluginsMigrated(): Int

    @Query("SELECT album_id FROM tracks WHERE path = :path")
    suspend fun albumIDForPath(path: String): String?

    @Query("SELECT DISTINCT album_id FROM tracks WHERE id IN (:ids) AND album_id IS NOT NULL")
    suspend fun albumIDsForTracks(ids: List<String>): List<String>

    @Query("SELECT id FROM albums")
    suspend fun albumIDs(): List<String>

    @Query(
        """
        SELECT artwork_key AS artworkKey FROM tracks
        UNION SELECT artwork_key FROM albums
        UNION SELECT artwork_key_manual FROM artists
        UNION SELECT artwork_key_local FROM artists
        UNION SELECT artwork_key_online FROM artists
        UNION SELECT artwork_key FROM playlists
        """,
    )
    suspend fun artworkKeys(): List<String?>

    @Query("UPDATE library_sync_state SET delimiters_signature = :signature, updated_at = :now WHERE id = 1")
    suspend fun updateSyncSignature(signature: String, now: String): Int

    @Query("UPDATE library_sync_state SET metadata_schema_version = :version, updated_at = :now WHERE id = 1")
    suspend fun updateSyncMetadataVersion(version: Int, now: String): Int

    @Query("UPDATE library_sync_state SET updated_at = :now WHERE id = 1")
    suspend fun touchSyncState(now: String): Int

    @Query("UPDATE tracks SET album_id = :albumId WHERE id = :trackId")
    suspend fun updateTrackAlbum(trackId: String, albumId: String?)

    @Query("UPDATE tracks SET artwork_key = :artworkKey WHERE id = :trackId")
    suspend fun updateTrackArtwork(trackId: String, artworkKey: String)

    @Query("SELECT artwork_key FROM albums WHERE id = :id")
    suspend fun albumArtworkKey(id: String): String?

    @Query(
        """
        INSERT INTO albums (id, title, sort_title, normalization_key,
            release_date, original_date, copyright, artwork_key, created_at, updated_at)
        VALUES (:id, :title, :sortTitle, :normalizationKey,
            :releaseDate, :originalDate, :copyright, :artworkKey, :now, :now)
        ON CONFLICT(id) DO UPDATE SET
            title = excluded.title,
            sort_title = excluded.sort_title,
            normalization_key = excluded.normalization_key,
            release_date = excluded.release_date,
            original_date = excluded.original_date,
            copyright = excluded.copyright,
            artwork_key = excluded.artwork_key,
            updated_at = excluded.updated_at
        """,
    )
    suspend fun upsertAlbum(
        id: String,
        title: String,
        sortTitle: String,
        normalizationKey: String,
        releaseDate: String,
        originalDate: String,
        copyright: String,
        artworkKey: String,
        now: String,
    )

    @Query(
        """
        INSERT INTO artists (id, name, sort_name, normalization_key, created_at, updated_at)
        VALUES (:id, :name, :sortName, :normalizationKey, :now, :now)
        ON CONFLICT(id) DO UPDATE SET
            name = excluded.name,
            sort_name = excluded.sort_name,
            updated_at = excluded.updated_at
        """,
    )
    suspend fun upsertArtist(id: String, name: String, sortName: String, normalizationKey: String, now: String)

    @Query(
        """
        INSERT INTO genres (id, name, normalization_key)
        VALUES (:id, :name, :normalizationKey)
        ON CONFLICT(id) DO UPDATE SET name = excluded.name
        """,
    )
    suspend fun upsertGenre(id: String, name: String, normalizationKey: String)

    @Query(
        """
        INSERT INTO composers (id, name, normalization_key)
        VALUES (:id, :name, :normalizationKey)
        ON CONFLICT(id) DO UPDATE SET name = excluded.name
        """,
    )
    suspend fun upsertComposer(id: String, name: String, normalizationKey: String)

    @Query("DELETE FROM track_artists WHERE track_id = :trackId")
    suspend fun clearTrackArtists(trackId: String)

    @Query("INSERT INTO track_artists (track_id, artist_id, position) VALUES (:trackId, :artistId, :position)")
    suspend fun insertTrackArtist(trackId: String, artistId: String, position: Int)

    @Query("DELETE FROM track_album_artists WHERE track_id = :trackId")
    suspend fun clearTrackAlbumArtists(trackId: String)

    @Query("INSERT INTO track_album_artists (track_id, artist_id, position) VALUES (:trackId, :artistId, :position)")
    suspend fun insertTrackAlbumArtist(trackId: String, artistId: String, position: Int)

    @Query("DELETE FROM track_genres WHERE track_id = :trackId")
    suspend fun clearTrackGenres(trackId: String)

    @Query("INSERT INTO track_genres (track_id, genre_id, position) VALUES (:trackId, :genreId, :position)")
    suspend fun insertTrackGenre(trackId: String, genreId: String, position: Int)

    @Query("DELETE FROM track_composers WHERE track_id = :trackId")
    suspend fun clearTrackComposers(trackId: String)

    @Query("INSERT INTO track_composers (track_id, composer_id, position) VALUES (:trackId, :composerId, :position)")
    suspend fun insertTrackComposer(trackId: String, composerId: String, position: Int)

    @Query("DELETE FROM album_artists WHERE album_id = :albumId")
    suspend fun clearAlbumArtists(albumId: String)

    @Query("INSERT INTO album_artists (album_id, artist_id, position) VALUES (:albumId, :artistId, :position)")
    suspend fun insertAlbumArtist(albumId: String, artistId: String, position: Int)

    @Query(
        """
        DELETE FROM artists WHERE NOT EXISTS (SELECT 1 FROM track_artists WHERE artist_id = artists.id)
            AND NOT EXISTS (SELECT 1 FROM track_album_artists WHERE artist_id = artists.id)
            AND NOT EXISTS (SELECT 1 FROM album_artists WHERE artist_id = artists.id)
        """,
    )
    suspend fun cleanupArtists()

    @Query("DELETE FROM genres WHERE NOT EXISTS (SELECT 1 FROM track_genres WHERE genre_id = genres.id)")
    suspend fun cleanupGenres()

    @Query("DELETE FROM composers WHERE NOT EXISTS (SELECT 1 FROM track_composers WHERE composer_id = composers.id)")
    suspend fun cleanupComposers()

    @Query("DELETE FROM albums WHERE NOT EXISTS (SELECT 1 FROM tracks WHERE album_id = albums.id)")
    suspend fun cleanupAlbums()
}
