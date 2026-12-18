package com.amwolfstein.sistrum.library.listening

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Display metadata kept beside listening history. An imported or deleted
 * track may no longer have a library row, so top lists read the snapshot
 * instead of joining `tracks`.
 */
internal object ListeningTrackSnapshots {
    fun refresh(
        db: SupportSQLiteDatabase,
        trackIds: Collection<String>,
    ) {
        for (batch in trackIds.filter(String::isNotBlank).distinct().chunked(MaxBatch)) {
            val placeholders = batch.joinToString(",") { "?" }
            val args = batch.toTypedArray()
            db.execSQL(
                """
                INSERT OR REPLACE INTO listening_track_snapshots
                    (track_id, title, album_title, artwork_key)
                SELECT t.id, t.title, COALESCE(al.title, ''), COALESCE(t.artwork_key, '')
                FROM tracks t LEFT JOIN albums al ON al.id = t.album_id
                WHERE t.id IN ($placeholders)
                """.trimIndent(),
                args,
            )
            // Replace the credits, so a retagged track does not keep its old ones.
            for (table in CreditTables) {
                db.execSQL(
                    "DELETE FROM $table WHERE track_id IN (SELECT id FROM tracks WHERE id IN ($placeholders))",
                    args,
                )
            }
            db.execSQL(
                """
                INSERT OR REPLACE INTO listening_track_snapshot_artists
                    (track_id, artist_id, name, position)
                SELECT ta.track_id, a.id, a.name, ta.position
                FROM track_artists ta JOIN artists a ON a.id = ta.artist_id
                WHERE ta.track_id IN ($placeholders)
                """.trimIndent(),
                args,
            )
            db.execSQL(
                """
                INSERT OR REPLACE INTO listening_track_snapshot_genres
                    (track_id, genre_id, name, position)
                SELECT tg.track_id, g.id, g.name, tg.position
                FROM track_genres tg JOIN genres g ON g.id = tg.genre_id
                WHERE tg.track_id IN ($placeholders)
                """.trimIndent(),
                args,
            )
        }
    }

    /** Fill metadata for the track IDs named by the listening tables. */
    fun refreshForHistory(
        db: SupportSQLiteDatabase,
        force: Boolean = false,
    ) {
        if (!tableExists(db, "tracks")) return
        val ids =
            db
                .query(
                    """
            SELECT h.trackId FROM (
                SELECT trackId FROM daily_track_listening_stats
                UNION SELECT trackId FROM listening_sessions
                UNION SELECT trackId FROM playback_attempts
            ) h
            WHERE EXISTS (SELECT 1 FROM tracks t WHERE t.id = h.trackId)
            ${if (force) "" else "AND NOT EXISTS (SELECT 1 FROM listening_track_snapshots s WHERE s.track_id = h.trackId)"}
            """.trimIndent(),
                ).use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                }
        refresh(db, ids)
    }

    private fun tableExists(
        db: SupportSQLiteDatabase,
        name: String,
    ): Boolean =
        db
            .query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1", arrayOf<Any?>(name))
            .use { it.moveToFirst() }

    private const val MaxBatch = 500
    private val CreditTables = listOf("listening_track_snapshot_artists", "listening_track_snapshot_genres")
}
