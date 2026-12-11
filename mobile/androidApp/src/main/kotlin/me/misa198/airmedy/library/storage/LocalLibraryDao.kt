package me.misa198.airmedy.library.storage

import androidx.room.Dao
import androidx.room.Query
import androidx.room.SkipQueryVerification

internal data class LocalSettingsRow(
    val interval: String,
    val artists: String,
    val albumArtists: String,
    val genres: String,
    val composers: String,
)

internal data class LocalSyncStateRow(
    val signature: String,
    val metadataVersion: Int,
    val updatedAt: String,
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
    val albumId: String?,
    val albumTitle: String,
    val albumSortTitle: String,
    val albumReleaseDate: String,
    val albumOriginalDate: String,
    val albumCopyright: String,
    val albumArtworkKey: String,
    val artworkKey: String,
    val rawArtists: String,
    val rawAlbumArtists: String,
    val rawGenres: String,
    val rawComposers: String,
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

    @Query("SELECT count(*) FROM watched_folders")
    suspend fun folderCount(): Int

    @Query(
        """
        SELECT id, path, bookmark_data AS bookmark, created_at AS createdAt
        FROM watched_folders ORDER BY created_at, id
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
        SELECT t.id AS id, t.path AS path, t.title AS title, t.album_id AS albumId,
               COALESCE(a.title, '') AS albumTitle,
               COALESCE(a.sort_title, '') AS albumSortTitle,
               COALESCE(a.release_date, '') AS albumReleaseDate,
               COALESCE(a.original_date, '') AS albumOriginalDate,
               COALESCE(a.copyright, '') AS albumCopyright,
               COALESCE(a.artwork_key, '') AS albumArtworkKey,
               t.artwork_key AS artworkKey,
               t.raw_artist_names AS rawArtists,
               t.raw_album_artist_names AS rawAlbumArtists,
               t.raw_genre_names AS rawGenres,
               t.raw_composer_names AS rawComposers
        FROM tracks t LEFT JOIN albums a ON t.album_id = a.id ORDER BY t.id
        """,
    )
    suspend fun rawTracks(): List<RawTrackRow>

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
