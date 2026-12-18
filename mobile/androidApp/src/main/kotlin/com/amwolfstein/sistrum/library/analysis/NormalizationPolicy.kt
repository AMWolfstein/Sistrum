package com.amwolfstein.sistrum.library.analysis

import com.amwolfstein.sistrum.player.NormalizationMode

/** Port of desktop `GainMetrics`: values read from the local `track_features` table. */
internal data class GainMetrics(
    val loudnessLUFS: Double,
    val truePeak: Double?,
    val albumAverageLUFS: Double?,
)

/** Port of desktop `NormalizationPolicy.gain` (pinned e03ae81), in dB. */
internal object NormalizationPolicy {
    fun gain(
        trackAlbumId: String?,
        nextAlbumId: String?,
        metrics: GainMetrics?,
        mode: NormalizationMode,
        target: Double,
        preventClip: Boolean,
    ): Double {
        if (metrics == null) return 0.0
        val sameAlbum = trackAlbumId != null && trackAlbumId == nextAlbumId
        val loudness =
            if (mode == NormalizationMode.Album && sameAlbum) {
                metrics.albumAverageLUFS ?: metrics.loudnessLUFS
            } else {
                metrics.loudnessLUFS
            }
        var gain = target - loudness
        val peak = metrics.truePeak
        if (preventClip && peak != null) gain = if (-peak < gain) -peak else gain
        return if (gain.isFinite()) gain else 0.0
    }
}
