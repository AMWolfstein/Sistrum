package me.misa198.airmedy.library.listening

import androidx.room.Dao
import androidx.room.Query
import androidx.room.SkipQueryVerification
import kotlinx.coroutines.flow.Flow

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
    fun observeDailyTrackStats(): Flow<List<LocalDailyTrackStatRow>>

    @Query("SELECT * FROM daily_playback_attempt_stats")
    fun observeDailyAttemptStats(): Flow<List<LocalDailyAttemptStatRow>>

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
