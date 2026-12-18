package com.amwolfstein.sistrum.library.analysis

import kotlin.math.exp

/**
 * Port of desktop `AnalysisMood` (pinned e03ae81). `min`/`max` follow Swift's
 * definitions (`min(x, y) = y < x ? y : x`, `max(x, y) = y >= x ? y : x`) so a
 * NaN input propagates exactly as on desktop.
 */
internal object AnalysisMood {
    const val Version = 2
    val names = listOf("rms", "spectral_centroid", "spectral_flux", "tempo", "crest", "onset_variance", "loudness_range")

    fun value(
        f: TrackFeatures,
        name: String,
    ): Double =
        when (name) {
            "rms" -> f.rms
            "spectral_centroid" -> f.spectralCentroid
            "spectral_flux" -> f.spectralFlux
            "tempo" -> f.tempo
            "crest" -> f.crest
            "onset_variance" -> f.onsetVariance
            else -> f.loudnessRange
        }

    fun percentiles(rows: List<TrackFeatures>): Map<String, AnalysisPercentile> {
        val result = LinkedHashMap<String, AnalysisPercentile>()
        for (name in names) {
            val sorted = rows.map { value(it, name) }.filter(Double::isFinite).sorted()
            if (sorted.isEmpty()) continue

            fun percentile(p: Double): Double {
                val rank = p * (sorted.size - 1).toDouble()
                val low = rank.toInt()
                val high = swiftMin(low + 1, sorted.size - 1)
                return sorted[low] + (rank - low.toDouble()) * (sorted[high] - sorted[low])
            }
            result[name] =
                AnalysisPercentile(
                    p1 = percentile(0.01),
                    p5 = percentile(0.05),
                    p50 = percentile(0.5),
                    p95 = percentile(0.95),
                    p99 = percentile(0.99),
                )
        }
        return result
    }

    fun normalize(
        value: Double,
        percentile: AnalysisPercentile?,
    ): Double {
        if (percentile == null) return 0.5
        val spread = (percentile.p95 - percentile.p5) / 2
        if (spread == 0.0) return 0.5
        val clamped = swiftMin(swiftMax(value, percentile.p1), percentile.p99)
        return 1 / (1 + exp(-2.5 * (clamped - percentile.p50) / spread))
    }

    fun tempoScore(tempo: Double): Double =
        when {
            tempo <= 60 || tempo >= 180 -> 0.0
            tempo <= 115 -> (tempo - 60) / 55
            else -> (180 - tempo) / 65
        }

    /** Returns (energy, danceability, brightness). */
    fun derive(
        f: TrackFeatures,
        p: Map<String, AnalysisPercentile>,
    ): Triple<Double, Double, Double> {
        fun norm(
            name: String,
            value: Double,
        ) = normalize(value, p[name])
        val energy =
            0.32 * norm("rms", f.rms) +
                0.23 * norm("spectral_centroid", f.spectralCentroid) +
                0.17 * norm("spectral_flux", f.spectralFlux) +
                0.18 * norm("tempo", swiftMin(f.tempo, 180.0)) +
                0.10 * (1 - norm("crest", f.crest))
        val danceability =
            0.45 * tempoScore(f.tempo) +
                0.30 * (1 - norm("onset_variance", f.onsetVariance)) +
                0.15 * (1 - norm("crest", f.crest)) +
                0.10 * (1 - norm("loudness_range", f.loudnessRange))
        return Triple(energy, danceability, norm("spectral_centroid", f.spectralCentroid))
    }

    private fun swiftMin(
        x: Double,
        y: Double,
    ): Double = if (y < x) y else x

    private fun swiftMax(
        x: Double,
        y: Double,
    ): Double = if (y >= x) y else x

    private fun swiftMin(
        x: Int,
        y: Int,
    ): Int = if (y < x) y else x
}
