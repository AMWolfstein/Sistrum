package com.amwolfstein.sistrum.library.playlists

import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.search.LocalSearchIndex
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.LocalLibraryTimestamp
import com.amwolfstein.sistrum.library.storage.SistrumDatabase
import com.amwolfstein.sistrum.smart.SmartPlaylistConfig
import com.amwolfstein.sistrum.smart.SmartPlaylistJson
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.Instant

/**
 * Desktop `SQLitePlaylists` over the native V006 schema. Every write commits
 * its rows in one transaction; callers publish change notifications only
 * after the transaction returns.
 */
internal class LocalPlaylistRepository(
    private val database: SistrumDatabase,
    private val library: LocalLibraryRepository,
    private val clock: () -> String = { LocalLibraryTimestamp.format() },
    private val now: () -> Instant = Instant::now,
    private val search: LocalSearchIndex = LocalSearchIndex(database),
) {
    private val dao = database.localPlaylistDao()

    suspend fun playlists(): List<Playlist> = dao.playlists().map(::playlist)

    suspend fun playlistsByIds(ids: List<String>): List<Playlist> {
        if (ids.isEmpty()) return emptyList()
        return dao.playlistsByIds(ids).map(::playlist)
    }

    suspend fun playlist(id: String): Playlist? = dao.playlist(id)?.let(::playlist)

    suspend fun create(
        playlist: Playlist,
        trackIDs: List<String>,
    ) {
        val config = playlist.smartConfig
        val rules = config?.let(SmartPlaylistJson::encode)
        // Desktop: a smart row must have rules, and smart membership is never hand-edited.
        if (playlist.isSmart != (rules != null)) throw PlaylistException(PlaylistError.InvalidRule)
        if (playlist.isSmart && trackIDs.isNotEmpty()) throw PlaylistException(PlaylistError.SmartTracksLocked)
        database.withTransaction {
            currentCoroutineContext().ensureActive()
            dao.insertPlaylist(
                id = playlist.id,
                name = playlist.name,
                description = playlist.description,
                artworkKey = playlist.artworkKey,
                isSmart = playlist.isSmart,
                rules = rules,
                now = clock(),
            )
            search.upsertPlaylist(
                database.openHelper.writableDatabase,
                playlist.id,
                playlist.name,
                playlist.description,
            )
            if (config != null) materialize(playlist.id, config)
            append(playlist.id, trackIDs)
        }
    }

    suspend fun updateDetails(
        id: String,
        name: String,
        description: String,
    ) {
        val now = clock()
        database.withTransaction {
            if (dao.updateDetails(id, name, description, now) == 0) {
                throw PlaylistException(PlaylistError.NotFound)
            }
            search.upsertPlaylist(database.openHelper.writableDatabase, id, name, description)
        }
    }

    /** Replaces rules, optionally renames, and refreshes a frozen snapshot in one transaction. */
    suspend fun updateSmartRules(
        id: String,
        config: SmartPlaylistConfig,
        name: String?,
    ) {
        val rules = SmartPlaylistJson.encode(config)
        database.withTransaction {
            currentCoroutineContext().ensureActive()
            if (dao.updateSmartRules(id, rules, name, clock()) == 0) {
                throw PlaylistException(PlaylistError.NotFound)
            }
            val row = dao.playlist(id) ?: throw PlaylistException(PlaylistError.NotFound)
            search.upsertPlaylist(database.openHelper.writableDatabase, id, row.name, row.description)
            materialize(id, config)
        }
    }

    suspend fun setArtwork(
        id: String,
        key: String?,
    ) {
        if (dao.updateArtwork(id, key, clock()) == 0) {
            throw PlaylistException(PlaylistError.NotFound)
        }
    }

    suspend fun deletePlaylist(id: String) {
        if (dao.deletePlaylist(id) == 0) throw PlaylistException(PlaylistError.NotFound)
    }

    suspend fun togglePinned(id: String): Boolean {
        val row = dao.pin(id) ?: throw PlaylistException(PlaylistError.NotFound)
        val now = clock()
        val pinned = if (row.pinnedAt == null) now else null
        if (dao.updatePin(id, pinned, now) == 0) throw PlaylistException(PlaylistError.NotFound)
        return pinned != null
    }

    suspend fun trackIDs(
        id: String,
        limit: Int? = null,
    ): List<String> {
        if (id == FavoritesPlaylistID) {
            return if (limit == null) dao.favoriteTrackIDs() else dao.favoriteTrackIDs(limit)
        }
        return if (limit == null) dao.trackIDs(id) else dao.trackIDs(id, limit)
    }

    suspend fun favoriteTrackIDs(limit: Int? = null): List<String> =
        if (limit == null) dao.favoriteTrackIDs() else dao.favoriteTrackIDs(limit)

    suspend fun playlistTracks(
        id: String,
        limit: Int? = null,
    ): List<Track> = library.playbackTracks(trackIDs(id, limit))

    /** Desktop `matchingTracks`: live rule evaluation, hydrated in query order. */
    suspend fun matchingTracks(
        config: SmartPlaylistConfig,
        cap: Int? = null,
    ): List<Track> {
        val ids =
            database.withTransaction {
                currentCoroutineContext().ensureActive()
                matchIDs(matchDatabase, config, cap)
            }
        return library.playbackTracks(ids)
    }

    suspend fun appendTracks(
        playlistID: String,
        trackIDs: List<String>,
    ) {
        if (trackIDs.isEmpty()) return
        database.withTransaction {
            currentCoroutineContext().ensureActive()
            append(playlistID, trackIDs)
        }
    }

    private suspend fun append(
        playlistID: String,
        trackIDs: List<String>,
    ) {
        if (trackIDs.isEmpty()) return
        val last = dao.lastPosition(playlistID).takeIf { it.isNotEmpty() }
        val ranks = PlaylistOrdering.appended(last, trackIDs.size)
        for ((index, trackID) in trackIDs.withIndex()) {
            currentCoroutineContext().ensureActive()
            dao.insertMembership(playlistID, trackID, ranks[index])
        }
    }

    /**
     * Desktop `materialize`: clears any snapshot, and a frozen playlist then
     * stores the current match in rank order. A live playlist keeps no rows.
     */
    private suspend fun materialize(
        playlistID: String,
        config: SmartPlaylistConfig,
    ) {
        dao.clearMemberships(playlistID)
        if (config.liveUpdating) return
        append(playlistID, matchIDs(matchDatabase, config, cap = null))
    }

    private val matchDatabase: SupportSQLiteDatabase get() = database.openHelper.writableDatabase

    private fun matchIDs(
        db: SupportSQLiteDatabase,
        config: SmartPlaylistConfig,
        cap: Int?,
    ): List<String> {
        val (sql, values) = SmartPlaylistSql.selectIdsSql(config, now(), cap)
        return db.query(sql, values.toTypedArray()).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }
    }

    suspend fun removeTracks(
        playlistID: String,
        trackIDs: List<String>,
    ) {
        if (trackIDs.isEmpty()) return
        database.withTransaction {
            currentCoroutineContext().ensureActive()
            for (batch in trackIDs.distinct().chunked(500)) dao.removeMemberships(playlistID, batch)
        }
    }

    suspend fun moveTrack(
        playlistID: String,
        trackID: String,
        after: String?,
        before: String?,
    ) {
        database.withTransaction {
            currentCoroutineContext().ensureActive()

            suspend fun rank(id: String): String =
                dao.position(playlistID, id)
                    ?: throw PlaylistException(PlaylistError.MissingTrack)
            val current = rank(trackID)
            val position = PlaylistOrdering.position(after?.let { rank(it) }, before?.let { rank(it) })
            if (current == position) return@withTransaction
            dao.updatePosition(playlistID, trackID, position)
            if (!PlaylistOrdering.needsRebalance(position)) return@withTransaction
            val ids = dao.trackIDs(playlistID)
            for ((id, rank) in ids.zip(PlaylistOrdering.rebalanced(ids.size))) {
                dao.updatePosition(playlistID, id, rank)
            }
        }
    }

    suspend fun playlistIDsContaining(trackID: String): List<String> = dao.playlistIDs(trackID)

    private fun playlist(row: LocalPlaylistRow): Playlist =
        Playlist(
            id = row.id,
            name = row.name,
            description = row.description,
            artworkKey = row.artworkKey?.takeIf { it.isNotEmpty() },
            pinnedAt = row.pinnedAt,
            isSmart = row.isSmart,
            smartConfig =
                if (row.isSmart) {
                    row.rules?.let { rules -> runCatching { SmartPlaylistJson.decode(rules) }.getOrNull() }
                } else {
                    null
                },
            createdAt = row.createdAt,
            updatedAt = row.updatedAt,
        )
}
