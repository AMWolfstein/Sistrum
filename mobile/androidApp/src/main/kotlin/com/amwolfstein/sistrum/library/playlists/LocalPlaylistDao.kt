package com.amwolfstein.sistrum.library.playlists

import androidx.room.Dao
import androidx.room.Query
import androidx.room.SkipQueryVerification

internal data class LocalPlaylistRow(
    val id: String,
    val name: String,
    val description: String,
    val artworkKey: String?,
    val pinnedAt: String?,
    val isSmart: Boolean,
    val rules: String?,
    val createdAt: String,
    val updatedAt: String,
)

internal data class LocalPlaylistPinRow(
    val pinnedAt: String?,
)

/**
 * Typed access to the playlist tables created by the desktop V006 port.
 * Queries that the database can verify are kept plain; the module skips the
 * Room schema verifier because these tables live in the native migration
 * ledger rather than Room entities, exactly like [LocalLibraryDao].
 */
@Dao
@SkipQueryVerification
internal interface LocalPlaylistDao {
    @Query(
        """
        SELECT id, name, description, COALESCE(artwork_key, '') AS artworkKey,
               pinned_at AS pinnedAt, is_smart AS isSmart, rules,
               created_at AS createdAt, updated_at AS updatedAt
        FROM playlists ORDER BY name, id
        """,
    )
    suspend fun playlists(): List<LocalPlaylistRow>

    @Query(
        """
        SELECT id, name, description, COALESCE(artwork_key, '') AS artworkKey,
               pinned_at AS pinnedAt, is_smart AS isSmart, rules,
               created_at AS createdAt, updated_at AS updatedAt
        FROM playlists WHERE id IN (:ids) ORDER BY name, id
        """,
    )
    suspend fun playlistsByIds(ids: List<String>): List<LocalPlaylistRow>

    @Query(
        """
        SELECT id, name, description, COALESCE(artwork_key, '') AS artworkKey,
               pinned_at AS pinnedAt, is_smart AS isSmart, rules,
               created_at AS createdAt, updated_at AS updatedAt
        FROM playlists WHERE id = :id
        """,
    )
    suspend fun playlist(id: String): LocalPlaylistRow?

    @Query(
        """
        INSERT INTO playlists
            (id, name, description, artwork_key, pinned_at, is_smart, rules, created_at, updated_at)
        VALUES (:id, :name, :description, :artworkKey, NULL, :isSmart, :rules, :now, :now)
        """,
    )
    suspend fun insertPlaylist(
        id: String,
        name: String,
        description: String,
        artworkKey: String?,
        isSmart: Boolean,
        rules: String?,
        now: String,
    )

    @Query(
        """
        UPDATE playlists SET rules = :rules, name = COALESCE(:name, name), updated_at = :now
        WHERE id = :id AND is_smart = 1
        """,
    )
    suspend fun updateSmartRules(
        id: String,
        rules: String,
        name: String?,
        now: String,
    ): Int

    @Query("UPDATE playlists SET name = :name, description = :description, updated_at = :now WHERE id = :id")
    suspend fun updateDetails(
        id: String,
        name: String,
        description: String,
        now: String,
    ): Int

    @Query("UPDATE playlists SET artwork_key = :artworkKey, updated_at = :now WHERE id = :id")
    suspend fun updateArtwork(
        id: String,
        artworkKey: String?,
        now: String,
    ): Int

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylist(id: String): Int

    @Query("SELECT pinned_at AS pinnedAt FROM playlists WHERE id = :id")
    suspend fun pin(id: String): LocalPlaylistPinRow?

    @Query("UPDATE playlists SET pinned_at = :pinnedAt, updated_at = :now WHERE id = :id")
    suspend fun updatePin(
        id: String,
        pinnedAt: String?,
        now: String,
    ): Int

    @Query("SELECT COALESCE(MAX(position), '') FROM playlist_tracks WHERE playlist_id = :playlistID")
    suspend fun lastPosition(playlistID: String): String

    @Query(
        """
        INSERT OR IGNORE INTO playlist_tracks (playlist_id, track_id, position)
        VALUES (:playlistID, :trackID, :position)
        """,
    )
    suspend fun insertMembership(
        playlistID: String,
        trackID: String,
        position: String,
    )

    @Query("SELECT track_id FROM playlist_tracks WHERE playlist_id = :playlistID ORDER BY position, track_id")
    suspend fun trackIDs(playlistID: String): List<String>

    @Query(
        "SELECT track_id FROM playlist_tracks WHERE playlist_id = :playlistID " +
            "ORDER BY position, track_id LIMIT :limit",
    )
    suspend fun trackIDs(
        playlistID: String,
        limit: Int,
    ): List<String>

    @Query("SELECT position FROM playlist_tracks WHERE playlist_id = :playlistID AND track_id = :trackID")
    suspend fun position(
        playlistID: String,
        trackID: String,
    ): String?

    @Query("UPDATE playlist_tracks SET position = :position WHERE playlist_id = :playlistID AND track_id = :trackID")
    suspend fun updatePosition(
        playlistID: String,
        trackID: String,
        position: String,
    )

    @Query("DELETE FROM playlist_tracks WHERE playlist_id = :playlistID")
    suspend fun clearMemberships(playlistID: String)

    @Query("DELETE FROM playlist_tracks WHERE playlist_id = :playlistID AND track_id IN (:trackIDs)")
    suspend fun removeMemberships(
        playlistID: String,
        trackIDs: List<String>,
    ): Int

    @Query("SELECT playlist_id FROM playlist_tracks WHERE track_id = :trackID ORDER BY playlist_id")
    suspend fun playlistIDs(trackID: String): List<String>

    @Query("SELECT id FROM tracks WHERE is_favorite = 1 ORDER BY sort_title, id")
    suspend fun favoriteTrackIDs(): List<String>

    @Query("SELECT id FROM tracks WHERE is_favorite = 1 ORDER BY sort_title, id LIMIT :limit")
    suspend fun favoriteTrackIDs(limit: Int): List<String>
}
