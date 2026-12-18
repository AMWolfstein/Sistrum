package com.amwolfstein.sistrum.player

import com.amwolfstein.sistrum.library.analysis.NormalizationPolicy
import com.amwolfstein.sistrum.library.storage.LocalAnalysisRepository
import kotlinx.coroutines.CancellationException
import com.amwolfstein.sistrum.logging.SistrumLog as Log

/**
 * Desktop `PlaybackService.gain(for:next:)` (pinned e03ae81): the gain is
 * zero unless normalization is on and library analysis is enabled; otherwise
 * it is computed from the local analysis tables (`gainMetrics`) with
 * `NormalizationPolicy` and applied per deck by the T009 engine.
 * Desktop restores normalization as `saved && analysisEnabled`, so a saved
 * "on" with analysis off is turned off here.
 */
internal class PlaybackNormalization(
    private val repository: () -> LocalAnalysisRepository,
    private val disable: suspend () -> Unit,
    private val resolve: suspend (String) -> PlaybackItem?,
) {
    suspend fun gain(
        settings: NormalizationSettings,
        item: PlaybackItem,
        nextId: String?,
    ): Float {
        if (!settings.enabled) return 0f
        val analysis = repository()
        if (!analysis.analysisEnabled()) {
            // Desktop applies zero directly when analysis turns off. Saving the
            // preference is secondary: a DataStore failure must neither fail
            // playback nor leave the live deck normalized. The next handoff
            // retries the write.
            try {
                disable()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("SistrumPlayback", "Unable to save the normalization-off preference", error)
            }
            return 0f
        }
        val albumId = item.albumId.ifEmpty { null }
        val metrics = analysis.gainMetrics(item.trackId, albumId)
        val next = nextId?.let { resolve(it) }
        return NormalizationPolicy
            .gain(
                trackAlbumId = albumId,
                nextAlbumId = next?.albumId?.ifEmpty { null },
                metrics = metrics,
                mode = settings.mode,
                target = settings.targetLufs.toDouble(),
                preventClip = settings.preventClip,
            ).toFloat()
    }
}
