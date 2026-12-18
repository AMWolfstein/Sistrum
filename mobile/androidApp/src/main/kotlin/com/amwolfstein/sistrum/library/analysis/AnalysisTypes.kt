package com.amwolfstein.sistrum.library.analysis

import com.amwolfstein.sistrum.library.scan.AccessibleFolder

/** Port of desktop `AnalysisComponents` (option set: ffmpeg = 1, aubio = 2). */
@JvmInline
internal value class AnalysisComponents(
    val rawValue: Int,
) {
    operator fun contains(other: AnalysisComponents): Boolean = rawValue and other.rawValue == other.rawValue

    val isEmpty: Boolean get() = rawValue == 0

    companion object {
        val None = AnalysisComponents(0)
        val Ffmpeg = AnalysisComponents(1)
        val Aubio = AnalysisComponents(2)
        val All = AnalysisComponents(3)
    }
}

/** Port of desktop `TrackFeatures`; native fields default to zero, mood values to null. */
internal data class TrackFeatures(
    val loudnessLUFS: Double = 0.0,
    val loudnessRange: Double = 0.0,
    val truePeak: Double = 0.0,
    val rms: Double = 0.0,
    val crest: Double = 0.0,
    val spectralCentroid: Double = 0.0,
    val spectralRolloff: Double = 0.0,
    val spectralFlatness: Double = 0.0,
    val spectralFlux: Double = 0.0,
    val zcr: Double = 0.0,
    val tempo: Double = 0.0,
    val onsetVariance: Double = 0.0,
    val energy: Double? = null,
    val danceability: Double? = null,
    val brightness: Double? = null,
)

internal data class AnalysisPercentile(
    val p1: Double,
    val p5: Double,
    val p50: Double,
    val p95: Double,
    val p99: Double,
)

internal data class AnalysisTrack(
    val id: String,
    val path: String,
    val size: Long,
    val mtime: Long,
    val folder: AccessibleFolder,
    val pending: AnalysisComponents,
)

internal data class AnalysisFailure(
    val id: String,
    val title: String,
    val path: String,
    val components: AnalysisComponents,
)

internal data class AnalysisProgress(
    val done: Int = 0,
    val total: Int = 0,
    val libraryDone: Int = 0,
    val libraryTotal: Int = 0,
    val failed: Int = 0,
    val state: State = State.Done,
    val error: String? = null,
) {
    enum class State { Analyzing, Done }
}

internal data class AnalysisSettings(
    val enabled: Boolean,
    val workers: Int,
    val moodVersion: Int,
    val formulaVersion: Int,
    val generation: Int,
    val percentileGeneration: Int,
)

/** One row passed to `saveMood`: track id, energy, danceability, brightness. */
internal data class MoodValues(
    val id: String,
    val energy: Double,
    val danceability: Double,
    val brightness: Double,
)

/** Port of desktop `AnalysisRepository`. */
internal interface AnalysisRepository {
    suspend fun analysisSettings(): AnalysisSettings

    suspend fun saveAnalysisSettings(
        enabled: Boolean?,
        workers: Int?,
    )

    suspend fun markAnalysisChanged()

    suspend fun pendingAnalysis(limit: Int): List<String>

    suspend fun analysisTrack(id: String): AnalysisTrack?

    suspend fun saveFeatures(
        id: String,
        stamp: Pair<Long, Long>,
        features: TrackFeatures,
        components: AnalysisComponents,
    ): Boolean

    suspend fun failAnalysis(
        id: String,
        stamp: Pair<Long, Long>,
        components: AnalysisComponents,
    )

    suspend fun analysisProgress(
        done: Int,
        active: Boolean,
    ): AnalysisProgress

    suspend fun failedAnalysis(): List<AnalysisFailure>

    suspend fun retryAnalysis(): List<String>

    suspend fun rawFeatures(): List<Pair<String, TrackFeatures>>

    suspend fun saveMood(
        values: List<MoodValues>,
        version: Int,
        generation: Int,
    ): Boolean

    suspend fun savePercentiles(
        values: Map<String, AnalysisPercentile>,
        moodVersion: Int,
        formulaVersion: Int,
        generation: Int,
    )

    /**
     * Marks the percentile generation complete after every mood batch has
     * committed. Until this succeeds, `percentileGeneration` stays unfinished
     * so a restart recomputes instead of keeping mixed-version mood values.
     */
    suspend fun finishMood(generation: Int): Boolean

    suspend fun percentiles(): Pair<Map<String, AnalysisPercentile>, java.time.Instant?>

    suspend fun moodDensityGrid(): com.amwolfstein.sistrum.smart.MoodDensityGrid
}

/** Port of desktop `AudioAnalyzer`. */
internal fun interface AudioAnalyzer {
    suspend fun analyze(
        path: String,
        components: AnalysisComponents,
    ): TrackFeatures
}

/** Error raised for a non-cancellation native failure ("Audio analysis failed (code)"). */
internal class AudioAnalysisException(
    message: String,
) : Exception(message)
