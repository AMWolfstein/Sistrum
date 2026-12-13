package me.misa198.airmedy.library.listening

import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Display metadata kept beside listening history. Migrated history can name a
 * track whose local file was never imported, and unpairing removes sync rows,
 * so top lists must not depend on either table still having the row.
 *
 * Android SQLite does not ship JSON1 on every supported version, so sync
 * `rawJson` is parsed in Kotlin and stored as normalized rows.
 */
internal object ListeningTrackSnapshots {
    fun refresh(db: SupportSQLiteDatabase, trackIds: Collection<String>) {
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
            if (tableExists(db, "sync_tracks")) {
                db.query(
                    """
                    SELECT st.trackId, st.title, st.rawJson, st.artworkKey
                    FROM sync_tracks st
                    WHERE st.trackId IN ($placeholders)
                      AND st.planId IN (SELECT planId FROM sync_plans WHERE active = 1)
                      AND NOT EXISTS (SELECT 1 FROM tracks t WHERE t.id = st.trackId)
                    """.trimIndent(),
                    args,
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        storeSyncMetadata(
                            db,
                            trackId = cursor.getString(0),
                            fallbackTitle = cursor.getString(1).orEmpty(),
                            rawJson = cursor.getString(2).orEmpty(),
                            fallbackArtwork = cursor.getString(3).orEmpty(),
                        )
                    }
                }
            }
        }
    }

    /** Fill metadata for the track IDs named by the migrated listening tables. */
    fun refreshForHistory(db: SupportSQLiteDatabase, force: Boolean = false) {
        if (!tableExists(db, "sync_tracks") || !tableExists(db, "sync_plans")) return
        val ids = db.query(
            """
            SELECT h.trackId FROM (
                SELECT trackId FROM daily_track_listening_stats
                UNION SELECT trackId FROM listening_sessions
                UNION SELECT trackId FROM playback_attempts
            ) h
            ${if (force) "" else "WHERE NOT EXISTS (SELECT 1 FROM listening_track_snapshots s WHERE s.track_id = h.trackId)"}
            """.trimIndent(),
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        refresh(db, ids)
    }

    private fun storeSyncMetadata(
        db: SupportSQLiteDatabase,
        trackId: String,
        fallbackTitle: String,
        rawJson: String,
        fallbackArtwork: String,
    ) {
        val root = runCatching { Json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
        val title = (root?.get("title") as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
            ?: fallbackTitle.ifBlank { trackId }
        val album = (root?.get("album") as? JsonObject)
        val albumTitle = (album?.get("title") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val artwork = (root?.get("artwork_key") as? JsonPrimitive)?.contentOrNull
            ?.takeIf(String::isNotBlank) ?: fallbackArtwork
        db.execSQL(
            "INSERT OR REPLACE INTO listening_track_snapshots (track_id, title, album_title, artwork_key) VALUES (?,?,?,?)",
            arrayOf<Any?>(trackId, title, albumTitle, artwork),
        )
        // Unreadable metadata keeps the credits that were stored before.
        if (root != null) {
            for (table in CreditTables) db.execSQL("DELETE FROM $table WHERE track_id = ?", arrayOf<Any?>(trackId))
        }
        val artists = root?.get("artists") as? JsonArray
        artists.orEmpty().forEachIndexed { index, value ->
            val (id, name) = credit(value) ?: return@forEachIndexed
            db.execSQL(
                "INSERT OR REPLACE INTO listening_track_snapshot_artists (track_id, artist_id, name, position) VALUES (?,?,?,?)",
                arrayOf<Any?>(trackId, id, name, index),
            )
        }
        val genres = root?.get("genres") as? JsonArray
        genres.orEmpty().forEachIndexed { index, value ->
            val (id, name) = credit(value) ?: return@forEachIndexed
            db.execSQL(
                "INSERT OR REPLACE INTO listening_track_snapshot_genres (track_id, genre_id, name, position) VALUES (?,?,?,?)",
                arrayOf<Any?>(trackId, id, name, index),
            )
        }
    }

    private fun credit(value: kotlinx.serialization.json.JsonElement): Pair<String, String>? = when (value) {
        is JsonObject -> {
            val name = (value["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (name.isEmpty()) null
            else {
                val id = (value["id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { name }
                id to name
            }
        }
        is JsonPrimitive -> value.contentOrNull?.trim()?.takeIf(String::isNotEmpty)?.let { it to it }
        else -> null
    }

    private fun tableExists(db: SupportSQLiteDatabase, name: String): Boolean =
        db.query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1", arrayOf<Any?>(name))
            .use { it.moveToFirst() }

    private const val MaxBatch = 500
    private val CreditTables = listOf("listening_track_snapshot_artists", "listening_track_snapshot_genres")
}
