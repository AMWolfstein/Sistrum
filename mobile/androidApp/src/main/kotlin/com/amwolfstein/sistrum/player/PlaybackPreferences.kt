package com.amwolfstein.sistrum.player

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.amwolfstein.sistrum.settings.emptyOnReadFailure
import com.amwolfstein.sistrum.settings.savePreference
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

internal val Context.playbackPreferencesDataStore by preferencesDataStore(name = "playback_preferences")
private val AutoAdvanceKey = booleanPreferencesKey("auto_advance_notifications")
private val CrossfadeSecondsKey = intPreferencesKey("crossfade_seconds")
private val LastEnabledCrossfadeSecondsKey = intPreferencesKey("last_enabled_crossfade_seconds")
private val BlendArtworkDuringCrossfadeKey = booleanPreferencesKey("blend_artwork_during_crossfade")
private val ShowFullscreenQualityBadgeKey = booleanPreferencesKey("show_fullscreen_quality_badge")
private val LivingArtworkBackgroundKey = booleanPreferencesKey("living_artwork_background")
private val LivingArtworkStyleKey = stringPreferencesKey("living_artwork_style")
private val KeepScreenOnForLyricsKey = booleanPreferencesKey("keep_screen_on_for_lyrics")
private val MaxQueueSizeKey = intPreferencesKey("max_queue_size")
private val PreventSleepKey = booleanPreferencesKey("prevent_sleep")
private val VinylArtworkKey = booleanPreferencesKey("fullscreen_vinyl_artwork")
private val LivingLyricsBackgroundKey = booleanPreferencesKey("living_lyrics_background")

/** Animation drawn where the background is set to Living artwork; values match the macOS setting. */
internal enum class LivingArtworkStyle(
    val storageValue: String,
) {
    Mesh("mesh"),
    Blurred("blurred"),
    ;

    companion object {
        fun fromStorage(value: String?): LivingArtworkStyle = entries.firstOrNull { it.storageValue == value } ?: Mesh
    }
}

internal data class CrossfadeSettings(
    val seconds: Int,
    val lastEnabledSeconds: Int,
    val blendArtworkDuringCrossfade: Boolean,
    val autoAdvanceNotifications: Boolean = true,
)

/** Persistent playback options, deliberately separate from the resumable queue session. */
internal class PlaybackPreferences(
    context: Context,
    private val store: DataStore<Preferences> = context.playbackPreferencesDataStore,
) {
    private val data = store.data.emptyOnReadFailure()

    private suspend fun save(change: (MutablePreferences) -> Unit): Boolean = savePreference { store.edit { change(it) } }

    val settings: Flow<CrossfadeSettings> =
        data.map { preferences ->
            val seconds = clampCrossfadeSeconds(preferences[CrossfadeSecondsKey] ?: CrossfadeDisabledSeconds)
            CrossfadeSettings(
                seconds = seconds,
                autoAdvanceNotifications = preferences[AutoAdvanceKey] ?: true,
                lastEnabledSeconds =
                    clampEnabledCrossfadeSeconds(
                        preferences[LastEnabledCrossfadeSecondsKey] ?: CrossfadeDefaultSeconds,
                    ),
                blendArtworkDuringCrossfade = preferences[BlendArtworkDuringCrossfadeKey] ?: true,
            )
        }

    val livingArtworkBackground: Flow<Boolean> =
        data.map {
            it[LivingArtworkBackgroundKey] ?: true
        }

    suspend fun setLivingArtworkBackground(enabled: Boolean): Boolean = save { it[LivingArtworkBackgroundKey] = enabled }

    val livingArtworkStyle: Flow<LivingArtworkStyle> =
        data.map {
            LivingArtworkStyle.fromStorage(it[LivingArtworkStyleKey])
        }

    suspend fun setLivingArtworkStyle(style: LivingArtworkStyle): Boolean = save { it[LivingArtworkStyleKey] = style.storageValue }

    val crossfadeSeconds: Flow<Int> = settings.map { it.seconds }
    val showFullscreenQualityBadge: Flow<Boolean> =
        data.map {
            it[ShowFullscreenQualityBadgeKey] ?: true
        }
    val keepScreenOnForLyrics: Flow<Boolean> =
        data.map {
            it[KeepScreenOnForLyricsKey] ?: false
        }

    /** Null means the legacy session file still owns the value. */
    val maxQueueSize: Flow<Int?> =
        data.map {
            it[MaxQueueSizeKey]?.takeIf { size -> size in PlaybackQueueSizeChoices }
        }

    /** Null means the legacy session file still owns the value. */
    val preventSleep: Flow<Boolean?> = data.map { it[PreventSleepKey] }

    suspend fun setPreventSleep(enabled: Boolean): Boolean = save { it[PreventSleepKey] = enabled }

    /** Full-screen artwork drawn as a spinning record instead of a square cover. */
    val vinylArtwork: Flow<Boolean> = data.map { it[VinylArtworkKey] ?: false }

    suspend fun setVinylArtwork(enabled: Boolean): Boolean = save { it[VinylArtworkKey] = enabled }

    /** The lyrics panel background: living artwork, or the plain surface. */
    val livingLyricsBackground: Flow<Boolean> = data.map { it[LivingLyricsBackgroundKey] ?: true }

    suspend fun setLivingLyricsBackground(enabled: Boolean): Boolean = save { it[LivingLyricsBackgroundKey] = enabled }

    suspend fun setAutoAdvanceNotifications(enabled: Boolean): Boolean = save { it[AutoAdvanceKey] = enabled }

    suspend fun setCrossfadeSeconds(seconds: Int): Boolean =
        save { preferences ->
            val clamped = clampCrossfadeSeconds(seconds)
            preferences[CrossfadeSecondsKey] = clamped
            if (clamped > CrossfadeDisabledSeconds) {
                preferences[LastEnabledCrossfadeSecondsKey] = clamped
            }
        }

    suspend fun setBlendArtworkDuringCrossfade(enabled: Boolean): Boolean =
        save { preferences ->
            preferences[BlendArtworkDuringCrossfadeKey] = enabled
        }

    suspend fun setShowFullscreenQualityBadge(enabled: Boolean): Boolean = save { it[ShowFullscreenQualityBadgeKey] = enabled }

    suspend fun setKeepScreenOnForLyrics(enabled: Boolean): Boolean = save { it[KeepScreenOnForLyricsKey] = enabled }

    suspend fun setMaxQueueSize(size: Int): Boolean {
        require(size in PlaybackQueueSizeChoices) { "Unsupported queue size" }
        return save { it[MaxQueueSizeKey] = size }
    }
}

internal const val CrossfadeDisabledSeconds = 0
internal const val CrossfadeDefaultSeconds = 4
internal const val CrossfadeMaxSeconds = 12

internal fun clampCrossfadeSeconds(seconds: Int): Int = seconds.coerceIn(CrossfadeDisabledSeconds, CrossfadeMaxSeconds)

internal fun clampEnabledCrossfadeSeconds(seconds: Int): Int = seconds.coerceIn(1, CrossfadeMaxSeconds)
