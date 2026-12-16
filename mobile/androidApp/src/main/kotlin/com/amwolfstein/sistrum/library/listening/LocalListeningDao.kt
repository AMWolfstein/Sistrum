package com.amwolfstein.sistrum.library.listening

import androidx.room.Dao
import androidx.room.Query
import androidx.room.SkipQueryVerification

internal data class LocalDailyTrackStatRow(
    val sourceDeviceId: String,
    val localDate: String,
    val trackId: String,
    val listenedSeconds: Int,
    val playCount: Int,
)

internal data class LocalDailyAttemptStatRow(
    val sourceDeviceId: String,
    val localDate: String,
    val attempts: Int,
    val completed: Int,
    val skipped: Int,
    val stopped: Int,
    val listenedSeconds: Int,
)

@Dao
@SkipQueryVerification
internal interface LocalListeningDao {
    @Query("SELECT * FROM daily_track_listening_stats")
    suspend fun dailyTrackStats(): List<LocalDailyTrackStatRow>

    @Query("SELECT * FROM daily_playback_attempt_stats")
    suspend fun dailyAttemptStats(): List<LocalDailyAttemptStatRow>

    @Query(
        """
        SELECT sourceDeviceId FROM daily_track_listening_stats
        UNION
        SELECT sourceDeviceId FROM daily_playback_attempt_stats
        UNION
        SELECT sourceDeviceId FROM listening_sessions
        UNION
        SELECT sourceDeviceId FROM playback_attempts
        """,
    )
    suspend fun sources(): List<String>

    @Query("SELECT play_count FROM tracks WHERE id = :trackId")
    suspend fun playCount(trackId: String): Int?
}
