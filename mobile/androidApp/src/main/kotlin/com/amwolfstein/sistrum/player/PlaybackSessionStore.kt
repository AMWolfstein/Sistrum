package com.amwolfstein.sistrum.player

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private val Context.playbackDataStore by preferencesDataStore(name = "playback_session")
private val QueueSnapshotKey = stringPreferencesKey("queue_snapshot")
private val PreservedSnapshotKey = stringPreferencesKey("queue_snapshot_before_local_only")
private val PreservationCheckedKey = booleanPreferencesKey("queue_snapshot_preservation_checked")

/**
 * Everything needed to reopen the current item without resuming audio
 * automatically. `trackId` owns `positionMs`, so a saved position is never
 * applied to a different selected track.
 */
internal data class PlaybackSession(
    val queue: PlaybackQueueSnapshot = PlaybackQueueSnapshot(),
    val positionMs: Long = 0L,
    val trackId: String? = null,
    val maxQueueSize: Int = MaxPlaybackQueueSize,
    val volume: Float = 1f,
    val muted: Boolean = false,
    val preventSleep: Boolean = false,
)

private val PlaybackSessionJson = Json { ignoreUnknownKeys = true }

/** Accept queue-only sessions written before position persistence was added. */
internal fun decodePlaybackSession(encoded: String): PlaybackSession {
    val root = PlaybackSessionJson.parseToJsonElement(encoded).jsonObject
    return if ("queue" in root) {
        PlaybackSession(
            queue = PlaybackSessionJson.decodeFromJsonElement(root.getValue("queue")),
            positionMs = root["positionMs"]?.jsonPrimitive?.longOrNull ?: 0L,
            trackId = root["trackId"]?.jsonPrimitive?.contentOrNull,
            maxQueueSize = root["maxQueueSize"]?.jsonPrimitive?.intOrNull ?: MaxPlaybackQueueSize,
            volume = root["volume"]?.jsonPrimitive?.floatOrNull ?: 1f,
            muted = root["muted"]?.jsonPrimitive?.booleanOrNull ?: false,
            preventSleep = root["preventSleep"]?.jsonPrimitive?.booleanOrNull ?: false,
        )
    } else {
        PlaybackSession(queue = PlaybackSessionJson.decodeFromString<PlaybackQueueSnapshot>(encoded))
    }
}

@Serializable
private data class StoredPlaybackQueueSnapshot(
    val originalTrackIds: List<String> = emptyList(),
    val activeTrackIds: List<String> = emptyList(),
    val currentIndex: Int = -1,
    val shuffle: Boolean = false,
    val repeatMode: String = RepeatMode.Off.raw,
)

private fun PlaybackQueueSnapshot.toStored(): StoredPlaybackQueueSnapshot =
    StoredPlaybackQueueSnapshot(
        originalTrackIds = originalTrackIds,
        activeTrackIds = activeTrackIds,
        currentIndex = currentIndex,
        shuffle = shuffle,
        // T008 writes the desktop lowercase wire values. Readers still accept
        // the legacy Kotlin enum names through RepeatModeSerializer.
        repeatMode = repeatMode.raw,
    )

internal fun encodePlaybackSession(session: PlaybackSession): String =
    buildJsonObject {
        put("queue", PlaybackSessionJson.encodeToJsonElement(session.queue.toStored()))
        if (session.positionMs != 0L) put("positionMs", session.positionMs)
        session.trackId?.let { put("trackId", it) }
        if (session.maxQueueSize != MaxPlaybackQueueSize) put("maxQueueSize", session.maxQueueSize)
        if (session.volume != 1f) put("volume", session.volume)
        if (session.muted) put("muted", true)
        if (session.preventSleep) put("preventSleep", true)
    }.toString()

/** Android-private persistence adapter; queue semantics remain in sharedLogic. */
internal class PlaybackSessionStore(
    private val context: Context,
    private val localTrackIds: suspend (Collection<String>) -> Set<String> = AndroidPlaybackRuntime::availableTrackIds,
) {
    suspend fun load(): PlaybackSession? {
        val encoded = context.playbackDataStore.data.first()[QueueSnapshotKey] ?: return null
        return runCatching { decodePlaybackSession(encoded) }
            .getOrElse {
                // A corrupt or obsolete payload must not trap every subsequent
                // app launch in the same failed restoration attempt.
                clear()
                null
            }
    }

    suspend fun save(session: PlaybackSession) {
        context.playbackDataStore.edit { preferences ->
            preserveSessionFromBeforeLocalOnly(preferences)
            preferences[QueueSnapshotKey] = encodePlaybackSession(session)
        }
    }

    /**
     * The session saved by a version that also played synced tracks, as it was
     * before the first local-only save dropped their IDs. T023 converts it.
     */
    suspend fun preservedSession(): PlaybackSession? =
        context.playbackDataStore.data
            .first()[PreservedSnapshotKey]
            ?.let { runCatching { decodePlaybackSession(it) }.getOrNull() }

    /**
     * Runs inside the first write only, so every path that overwrites the old
     * session (restore, a selection during restore, a reset) keeps it first.
     */
    private suspend fun preserveSessionFromBeforeLocalOnly(preferences: MutablePreferences) {
        if (preferences[PreservationCheckedKey] == true) return
        preferences[QueueSnapshotKey]?.let { previous ->
            val ids =
                runCatching { decodePlaybackSession(previous).queue.originalTrackIds }.getOrNull()
                    ?: return@let
            // A failed lookup keeps the copy: losing it cannot be undone.
            val local = runCatching { localTrackIds(ids) }.getOrDefault(emptySet())
            if (ids.any { it !in local }) preferences[PreservedSnapshotKey] = previous
        }
        preferences[PreservationCheckedKey] = true
    }

    /** Makes the stored session look as a previous version left it. */
    internal suspend fun forgetPreservationForTest() {
        context.playbackDataStore.edit { preferences ->
            preferences.remove(PreservedSnapshotKey)
            preferences.remove(PreservationCheckedKey)
        }
    }

    suspend fun clear() {
        context.playbackDataStore.edit { preferences -> preferences.remove(QueueSnapshotKey) }
    }
}
