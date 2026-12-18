package com.amwolfstein.sistrum.library.listening

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.room.withTransaction
import com.amwolfstein.sistrum.library.storage.LocalDataInvalidation
import com.amwolfstein.sistrum.library.storage.LocalLibraryTimestamp
import com.amwolfstein.sistrum.library.storage.SistrumDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.ZoneId

/**
 * Local listening history in the app-scoped database. Rows already use the
 * migrated sync-store tables, so history recorded before T014 stays visible and
 * no track identity changes. Source IDs are kept separate; totals are summed
 * only when the caller asks for all sources.
 */

/** A local track was counted as played, so rankings built from the library are stale. */
internal object LocalPlayCountEvents {
    val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 8)

    fun changed() {
        changes.tryEmit(Unit)
    }
}

internal class LocalListeningRepository(
    private val database: SistrumDatabase,
    private val sourceDeviceId: suspend () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /** Test seam: runs after the in-transaction track check, before the write. */
    private val afterTrackCheck: (() -> Unit)? = null,
) : ListeningRepository {
    private val dao = database.localListeningDao()

    val dailyTrackStats: Flow<List<LocalDailyTrackStatRow>> =
        LocalDataInvalidation
            .observe("daily_track_listening_stats")
            .map { dao.dailyTrackStats() }
            .distinctUntilChanged()
    val dailyAttemptStats: Flow<List<LocalDailyAttemptStatRow>> =
        LocalDataInvalidation
            .observe("daily_playback_attempt_stats")
            .map { dao.dailyAttemptStats() }
            .distinctUntilChanged()

    suspend fun thisDeviceId(): String = source()

    override suspend fun recordSession(session: ListeningSession) {
        if (session.id.isEmpty() || session.trackId.isEmpty() || session.listenedSeconds <= 0) return
        val source = source()
        database.withTransaction {
            // A crossfade writes the outgoing share after its attempt closed; it starts where that attempt ended.
            val underway = {
                attemptExists(
                    "sourceDeviceId = ? AND trackId = ? AND (endReason IS NULL OR endedAt >= ?)",
                    source,
                    session.trackId,
                    session.startedAt,
                )
            }
            if (!mayRecord(session.trackId, underway)) return@withTransaction
            ListeningTrackSnapshots.refresh(database.openHelper.writableDatabase, listOf(session.trackId))
            val values =
                ContentValues().apply {
                    put("id", session.id)
                    put("sourceDeviceId", source)
                    put("trackId", session.trackId)
                    put("startedAt", session.startedAt)
                    put("endedAt", session.endedAt)
                    put("listenedSeconds", session.listenedSeconds)
                    put("qualifiedPlay", if (session.qualifiedPlay) 1 else 0)
                }
            if (db().insert("listening_sessions", SQLiteDatabase.CONFLICT_IGNORE, values) == -1L) return@withTransaction
            val playDay = ListeningDays.key(session.endedAt, zone())
            val days = ListeningDays.split(session.startedAt, session.endedAt, session.listenedSeconds, zone())
            for ((day, seconds) in days.toSortedMap()) {
                val play = if (session.qualifiedPlay && day == playDay) 1 else 0
                db().execSQL(
                    """
                    INSERT INTO daily_track_listening_stats
                        (sourceDeviceId, localDate, trackId, listenedSeconds, playCount)
                    VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT(sourceDeviceId, localDate, trackId) DO UPDATE SET
                        listenedSeconds = listenedSeconds + excluded.listenedSeconds,
                        playCount = playCount + excluded.playCount
                    """.trimIndent(),
                    arrayOf<Any?>(source, day, session.trackId, seconds, play),
                )
            }
        }
        LocalDataInvalidation.changed("listening_sessions", "daily_track_listening_stats")
    }

    override suspend fun recordAttemptStart(attempt: PlaybackAttempt) {
        if (attempt.id.isEmpty() || attempt.trackId.isEmpty()) return
        val source = source()
        database.withTransaction {
            if (!mayRecord(attempt.trackId)) return@withTransaction
            ListeningTrackSnapshots.refresh(database.openHelper.writableDatabase, listOf(attempt.trackId))
            if (insertAttempt(attempt, source)) {
                countAttempt(source, ListeningDays.key(attempt.startedAt, zone()))
            }
        }
        LocalDataInvalidation.changed("playback_attempts", "daily_playback_attempt_stats")
    }

    override suspend fun finalizeAttempt(attempt: PlaybackAttempt) {
        val reason = attempt.endReason ?: return
        if (attempt.id.isEmpty() || attempt.trackId.isEmpty()) return
        val source = source()
        val endedAt = attempt.endedAt ?: attempt.startedAt
        val day = ListeningDays.key(attempt.startedAt, zone())
        database.withTransaction {
            val underway = { attemptExists("id = ? AND trackId = ? AND endReason IS NULL", attempt.id, attempt.trackId) }
            if (!mayRecord(attempt.trackId, underway)) return@withTransaction
            val updated =
                db().update(
                    "playback_attempts",
                    SQLiteDatabase.CONFLICT_NONE,
                    ContentValues().apply {
                        put("endedAt", endedAt)
                        put("listenedSeconds", attempt.listenedSeconds)
                        put("endReason", reason.wireValue)
                    },
                    "id = ? AND endReason IS NULL",
                    arrayOf(attempt.id),
                )
            if (updated == 0) {
                val exists = db().query("SELECT 1 FROM playback_attempts WHERE id = ?", arrayOf(attempt.id)).use { it.moveToFirst() }
                if (exists) return@withTransaction
                // A dropped start write must still contribute one attempt.
                if (insertAttempt(attempt.copy(endedAt = endedAt, endReason = reason), source)) {
                    countAttempt(source, day)
                }
            }
            db().execSQL(
                """
                INSERT INTO daily_playback_attempt_stats
                    (sourceDeviceId, localDate, attempts, completed, skipped, stopped, listenedSeconds)
                VALUES (?, ?, 0, ?, ?, ?, ?)
                ON CONFLICT(sourceDeviceId, localDate) DO UPDATE SET
                    completed = completed + excluded.completed,
                    skipped = skipped + excluded.skipped,
                    stopped = stopped + excluded.stopped,
                    listenedSeconds = listenedSeconds + excluded.listenedSeconds
                """.trimIndent(),
                arrayOf<Any?>(
                    source,
                    day,
                    if (reason == PlaybackEndReason.COMPLETED) 1 else 0,
                    if (reason == PlaybackEndReason.SKIPPED) 1 else 0,
                    if (reason == PlaybackEndReason.STOPPED) 1 else 0,
                    attempt.listenedSeconds,
                ),
            )
        }
        LocalDataInvalidation.changed("playback_attempts", "daily_playback_attempt_stats", "tracks")
    }

    override suspend fun incrementPlayCount(trackId: String) {
        val updatedAt = LocalLibraryTimestamp.format(Instant.ofEpochMilli(clock()))
        val local = db().query("SELECT 1 FROM tracks WHERE id = ? LIMIT 1", arrayOf<Any?>(trackId)).use { it.moveToFirst() }
        if (local) {
            db().execSQL(
                "UPDATE tracks SET play_count = play_count + 1, updated_at = ? WHERE id = ?",
                arrayOf<Any?>(updatedAt, trackId),
            )
            LocalPlayCountEvents.changed()
            return
        }
        // A track that is not in the local library has no play count to update.
    }

    override suspend fun recoverOpenAttempts() {
        database.withTransaction {
            val open = mutableListOf<Pair<String, Long>>()
            // The delete trigger already removed attempts of deleted tracks. A
            // track that only left the sync mirror still has its attempt closed.
            db()
                .query(
                    "SELECT sourceDeviceId, startedAt FROM playback_attempts WHERE endReason IS NULL",
                ).use { cursor ->
                    val sourceIndex = cursor.getColumnIndexOrThrow("sourceDeviceId")
                    val startedIndex = cursor.getColumnIndexOrThrow("startedAt")
                    while (cursor.moveToNext()) open += cursor.getString(sourceIndex) to cursor.getLong(startedIndex)
                }
            if (open.isEmpty()) return@withTransaction
            db().execSQL(
                """
                UPDATE playback_attempts
                SET endedAt = startedAt, listenedSeconds = 0, endReason = 'stopped'
                WHERE endReason IS NULL
                """.trimIndent(),
            )
            for ((source, started) in open) {
                db().execSQL(
                    """
                    INSERT INTO daily_playback_attempt_stats
                        (sourceDeviceId, localDate, attempts, completed, skipped, stopped, listenedSeconds)
                    VALUES (?, ?, 0, 0, 0, 1, 0)
                    ON CONFLICT(sourceDeviceId, localDate) DO UPDATE SET stopped = stopped + 1
                    """.trimIndent(),
                    arrayOf<Any?>(source, ListeningDays.key(started, zone())),
                )
            }
        }
        LocalDataInvalidation.changed("playback_attempts", "daily_playback_attempt_stats")
    }

    override suspend fun cleanupListening(before: Long) {
        database.withTransaction {
            db().execSQL("DELETE FROM listening_sessions WHERE endedAt < ?", arrayOf<Any?>(before))
            db().execSQL("DELETE FROM playback_attempts WHERE startedAt < ?", arrayOf<Any?>(before))
        }
        LocalDataInvalidation
            .changed("listening_sessions", "playback_attempts", "daily_track_listening_stats", "daily_playback_attempt_stats")
    }

    suspend fun playCount(trackId: String): Int? = dao.playCount(trackId)

    private fun insertAttempt(
        attempt: PlaybackAttempt,
        source: String,
    ): Boolean {
        val values =
            ContentValues().apply {
                put("id", attempt.id)
                put("sourceDeviceId", source)
                put("trackId", attempt.trackId)
                put("startedAt", attempt.startedAt)
                put("endedAt", attempt.endedAt ?: 0L)
                put("startPositionMs", attempt.startPositionMs)
                put("listenedSeconds", attempt.listenedSeconds)
                attempt.endReason?.let { put("endReason", it.wireValue) }
            }
        return db().insert("playback_attempts", SQLiteDatabase.CONFLICT_IGNORE, values) != -1L
    }

    private fun countAttempt(
        source: String,
        day: String,
    ) {
        db().execSQL(
            """
            INSERT INTO daily_playback_attempt_stats
                (sourceDeviceId, localDate, attempts, completed, skipped, stopped, listenedSeconds)
            VALUES (?, ?, 1, 0, 0, 0, 0)
            ON CONFLICT(sourceDeviceId, localDate) DO UPDATE SET attempts = attempts + 1
            """.trimIndent(),
            arrayOf<Any?>(source, day),
        )
    }

    private suspend fun source(): String = sourceDeviceId().ifBlank { "mobile" }

    /**
     * Call inside the write transaction, so a delete cannot land between check
     * and write. Deletion removes attempts, so a remaining one began afterwards
     * on a playable copy: its own writes ([underway]) may finish even if that
     * copy has since left the plan. Nothing new may start then.
     */
    private fun mayRecord(
        trackId: String,
        underway: () -> Boolean = { false },
    ): Boolean {
        val allowed = !ListeningDeletions.blocksWrite(db(), trackId) || underway()
        if (allowed) afterTrackCheck?.invoke()
        return allowed
    }

    private fun attemptExists(
        where: String,
        vararg args: Any,
    ): Boolean =
        db()
            .query(
                "SELECT 1 FROM playback_attempts WHERE $where LIMIT 1",
                arrayOf<Any?>(*args),
            ).use { it.moveToFirst() }

    private fun db() = database.openHelper.writableDatabase
}
