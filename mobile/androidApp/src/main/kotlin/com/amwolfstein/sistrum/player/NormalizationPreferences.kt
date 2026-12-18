package com.amwolfstein.sistrum.player

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.amwolfstein.sistrum.SistrumApplication
import com.amwolfstein.sistrum.library.storage.LocalAnalysisRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val NormalizationEnabledKey = booleanPreferencesKey("normalization_enabled")
private val NormalizationModeKey = stringPreferencesKey("normalization_mode")
private val NormalizationTargetKey = floatPreferencesKey("normalization_target_lufs")
private val NormalizationPreventClipKey = booleanPreferencesKey("normalization_prevent_clip")

/** One control's edit. Each edit changes only the field that control owns. */
internal typealias NormalizationEdit = NormalizationSettings.() -> NormalizationSettings

internal object NormalizationEdits {
    fun enabled(value: Boolean): NormalizationEdit = { copy(enabled = value) }

    fun mode(value: NormalizationMode): NormalizationEdit = { copy(mode = value) }

    fun targetLufs(value: Float): NormalizationEdit = { copy(targetLufs = value) }

    fun preventClip(value: Boolean): NormalizationEdit = { copy(preventClip = value) }
}

/** Desktop `PlaybackError.analysisRequired`: normalization needs library analysis. */
internal class NormalizationAnalysisRequiredException : IllegalStateException("Normalization requires library analysis")

/**
 * Desktop playback normalization settings (pinned e03ae81). Enabling needs
 * library analysis (`setNormalizationEnabled`), the target must be finite in
 * -40...-5 (`setNormalizationTarget`), and a non-finite saved target restores
 * as -14.
 */
internal class NormalizationPreferences(
    private val context: Context,
    private val analysisEnabled: suspend () -> Boolean = {
        LocalAnalysisRepository((context.applicationContext as SistrumApplication).storage.database).analysisEnabled()
    },
) {
    val settings: Flow<NormalizationSettings> = context.playbackPreferencesDataStore.data.map(::read)

    suspend fun update(transform: (NormalizationSettings) -> NormalizationSettings) {
        val stored = read(context.playbackPreferencesDataStore.data.first())
        if (!stored.enabled && transform(stored).enabled && !analysisEnabled()) throw NormalizationAnalysisRequiredException()
        context.playbackPreferencesDataStore.edit { values ->
            val current = read(values)
            val next = transform(current)
            if (next.targetLufs != current.targetLufs) {
                require(next.targetLufs.isFinite() && next.targetLufs in -40f..-5f) { "Invalid normalization target" }
            }
            values[NormalizationEnabledKey] = next.enabled
            values[NormalizationModeKey] = next.mode.name
            values[NormalizationTargetKey] = next.targetLufs
            values[NormalizationPreventClipKey] = next.preventClip
        }
    }

    suspend fun disable() {
        context.playbackPreferencesDataStore.edit { values -> values[NormalizationEnabledKey] = false }
    }

    private fun read(value: Preferences) =
        NormalizationSettings(
            enabled = value[NormalizationEnabledKey] ?: false,
            mode = if (value[NormalizationModeKey] == NormalizationMode.Album.name) NormalizationMode.Album else NormalizationMode.Track,
            targetLufs = (value[NormalizationTargetKey] ?: -14f).let { if (it.isFinite()) it else -14f },
            preventClip = value[NormalizationPreventClipKey] ?: true,
        )
}
