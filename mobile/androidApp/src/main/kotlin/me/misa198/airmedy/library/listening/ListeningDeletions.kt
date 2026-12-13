package me.misa198.airmedy.library.listening

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * V006 records every deleted library track, so history cannot bring it back. A
 * track that only left the sync mirror (unpair, plan switch) was not deleted and
 * keeps being recorded. An ID whose audio an active plan carries can still play,
 * so it is not deleted either; a plan row without audio does not count.
 */
internal object ListeningDeletions {
    /** IDs whose stored history a sync must not import. */
    fun blocked(db: SupportSQLiteDatabase): Set<String> {
        if (!tableExists(db, "listening_deleted_tracks")) return emptySet()
        return db.query("SELECT track_id FROM listening_deleted_tracks d WHERE ${notPlayable(db)}").use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
    }

    /** Whether a new playback of this ID on this phone must not be written. */
    fun blocksWrite(db: SupportSQLiteDatabase, trackId: String): Boolean =
        tableExists(db, "listening_deleted_tracks") && db.query(
            "SELECT 1 FROM listening_deleted_tracks d WHERE d.track_id = ? AND ${notPlayable(db)} LIMIT 1",
            arrayOf<Any?>(trackId),
        ).use { it.moveToFirst() }

    private fun notPlayable(db: SupportSQLiteDatabase): String =
        if (listOf("sync_tracks", "sync_plans", "sync_assets").any { !tableExists(db, it) }) {
            "1"
        } else {
            """
            NOT EXISTS (
                SELECT 1 FROM sync_tracks st
                JOIN sync_plans p ON p.planId = st.planId AND p.active = 1
                JOIN sync_assets audio ON audio.planId = st.planId AND audio.assetId = ('audio:' || st.trackId)
                WHERE st.trackId = d.track_id AND audio.relativePath IS NOT NULL
            )
            """.trimIndent()
        }

    private fun tableExists(db: SupportSQLiteDatabase, name: String): Boolean =
        db.query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1", arrayOf<Any?>(name))
            .use { it.moveToFirst() }
}
