package com.amwolfstein.sistrum.library.listening

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * V006 records every deleted library track, so a later write for the same ID
 * cannot recreate history after a delete. Attempts already underway may still
 * finish; new sessions/attempts for a deleted ID are refused.
 */
internal object ListeningDeletions {
    /** Whether a new playback of this ID on this phone must not be written. */
    fun blocksWrite(
        db: SupportSQLiteDatabase,
        trackId: String,
    ): Boolean =
        tableExists(db, "listening_deleted_tracks") &&
            db
                .query(
                    "SELECT 1 FROM listening_deleted_tracks WHERE track_id = ? LIMIT 1",
                    arrayOf<Any?>(trackId),
                ).use { it.moveToFirst() }

    private fun tableExists(
        db: SupportSQLiteDatabase,
        name: String,
    ): Boolean =
        db
            .query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1", arrayOf<Any?>(name))
            .use { it.moveToFirst() }
}
