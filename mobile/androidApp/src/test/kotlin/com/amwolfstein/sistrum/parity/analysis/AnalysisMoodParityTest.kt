package com.amwolfstein.sistrum.parity.analysis

import com.amwolfstein.sistrum.library.analysis.AnalysisMood
import com.amwolfstein.sistrum.library.analysis.AnalysisPercentile
import com.amwolfstein.sistrum.library.analysis.TrackFeatures
import com.amwolfstein.sistrum.parity.support.repoRoot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Desktop `AnalysisMood` (pinned e03ae81). The literals come from the T001
 * vector of `AnalysisTests#testMoodPercentilesAndFormulas`; the exact expected
 * mood values were computed with an independent Python implementation of the
 * desktop source formulas (not with this port). Tolerance: absolute 1e-9.
 */
class AnalysisMoodParityTest {
    private val tolerance = 1e-9

    private fun vector(): List<String> {
        val file = File(repoRoot(), "mobile/androidApp/src/test/resources/parity/vectors/mood.json")
        return Json
            .parseToJsonElement(file.readText())
            .jsonObject
            .getValue("AnalysisTests#testMoodPercentilesAndFormulas")
            .jsonArray
            .map { it.jsonPrimitive.content }
    }

    private fun features(values: List<Double>) =
        TrackFeatures(
            rms = values[0],
            crest = values[1],
            spectralCentroid = values[2],
            spectralFlux = values[3],
            tempo = values[4],
            onsetVariance = values[5],
        )

    private fun assertPercentile(
        expected: List<Double>,
        actual: AnalysisPercentile?,
    ) {
        requireNotNull(actual)
        listOf(actual.p1, actual.p5, actual.p50, actual.p95, actual.p99).zip(expected).forEach { (value, wanted) ->
            assertEquals(wanted, value, tolerance)
        }
    }

    private fun assertTriple(
        expected: List<Double>,
        actual: Triple<Double, Double, Double>,
    ) {
        assertEquals(expected[0], actual.first, tolerance)
        assertEquals(expected[1], actual.second, tolerance)
        assertEquals(expected[2], actual.third, tolerance)
    }

    @Test
    fun D_TST_19_D_ANL_10_D_ANL_11_desktop_mood_vector() {
        val v = vector()
        val low = features(v.subList(0, 6).map(String::toDouble))
        val high = features(v.subList(6, 12).map(String::toDouble))
        val percentiles = AnalysisMood.percentiles(listOf(low, high))
        assertEquals("\"rms\"", v[12])
        assertEquals(v[13].toDouble(), percentiles.getValue("rms").p50, tolerance)
        assertEquals(v[15].toDouble(), AnalysisMood.normalize(v[14].toDouble(), null), tolerance)
        val a = AnalysisMood.derive(low, percentiles)
        val b = AnalysisMood.derive(high, percentiles)
        assertTrue(b.first > a.first)
        assertTrue(b.second > a.second)
        assertTrue(b.third > a.third)
        // Exact values (independent Python evaluation of the desktop formulas).
        assertTriple(listOf(0.06167473878348326, 0.07775363245256747, 0.06167473878348324), a)
        assertTriple(listOf(0.9383252612165167, 0.9222463675474325, 0.9383252612165167), b)
    }

    @Test
    fun D_ANL_01_D_ANL_17_feature_names_and_version() {
        assertEquals(
            listOf("rms", "spectral_centroid", "spectral_flux", "tempo", "crest", "onset_variance", "loudness_range"),
            AnalysisMood.names,
        )
        assertEquals(2, AnalysisMood.Version)
    }

    @Test
    fun D_ANL_10_percentiles_interpolate_over_finite_values_only() {
        val two =
            AnalysisMood
                .percentiles(
                    listOf(features(vector().subList(0, 6).map(String::toDouble)), features(vector().subList(6, 12).map(String::toDouble))),
                )
        assertPercentile(listOf(-39.65, -38.25, -22.5, -6.75, -5.350000000000001), two["rms"])
        assertPercentile(listOf(149.0, 345.0, 2550.0, 4755.0, 4951.0), two["spectral_centroid"])
        assertPercentile(listOf(60.55, 62.75, 87.5, 112.25, 114.45), two["tempo"])
        assertPercentile(listOf(2.1, 2.5, 7.0, 11.5, 11.9), two["crest"])
        assertPercentile(listOf(0.0, 0.0, 0.0, 0.0, 0.0), two["loudness_range"])
        val corpus = corpus()
        val p = AnalysisMood.percentiles(corpus)
        assertPercentile(listOf(-39.22, -36.1, -11.5, -5.600000000000001, -5.120000000000001), p["rms"])
        assertPercentile(listOf(4.0, 20.0, 2000.0, 4600.0, 4920.0), p["spectral_centroid"])
        assertPercentile(listOf(0.004, 0.020000000000000004, 1.0, 4.6, 4.92), p["spectral_flux"])
        assertPercentile(listOf(2.4, 12.0, 115.0, 190.0, 198.0), p["tempo"])
        assertPercentile(listOf(0.08, 0.4, 3.0, 10.799999999999999, 11.76), p["crest"])
        assertPercentile(listOf(0.004, 0.020000000000000004, 0.5, 4.199999999999999, 4.84), p["onset_variance"])
        assertPercentile(listOf(0.0, 0.0, 1.5, 6.399999999999999, 6.879999999999999), p["loudness_range"])
        // A feature with no finite value has no percentile row.
        assertNull(AnalysisMood.percentiles(listOf(TrackFeatures(rms = Double.NEGATIVE_INFINITY)))["rms"])
    }

    @Test
    fun D_ANL_11_normalize_clamps_and_handles_missing_or_flat_percentiles() {
        val p = AnalysisPercentile(p1 = 0.0, p5 = 1.0, p50 = 5.0, p95 = 9.0, p99 = 10.0)
        assertEquals(0.5, AnalysisMood.normalize(5.0, p), tolerance)
        // Values outside P1...P99 are clamped first.
        assertEquals(AnalysisMood.normalize(10.0, p), AnalysisMood.normalize(1_000.0, p), 0.0)
        assertEquals(1 / (1 + kotlin.math.exp(-2.5 * 5 / 4)), AnalysisMood.normalize(10.0, p), tolerance)
        assertEquals(0.5, AnalysisMood.normalize(3.0, AnalysisPercentile(1.0, 2.0, 3.0, 2.0, 4.0)), 0.0)
        assertEquals(0.5, AnalysisMood.normalize(3.0, null), 0.0)
    }

    @Test
    fun D_ANL_12_D_ANL_13_D_ANL_14_D_ANL_15_D_ANL_16_derive_matches_the_source_formulas() {
        val corpus = corpus()
        val p = AnalysisMood.percentiles(corpus)
        val expected =
            listOf(
                listOf(0.10845335965803587, 0.08019947622356195, 0.11162629947186878),
                listOf(0.7771519644224013, 0.8042536802680296, 0.9603715492229705),
                listOf(0.47777504537857207, 0.34427790970217426, 0.5),
                listOf(0.7223523042586923, 0.24865162364457075, 0.7487022826237373),
            )
        for (index in expected.indices) {
            val first = AnalysisMood.derive(corpus[index], p)
            assertTriple(expected[index], first)
            // Deterministic: the same percentiles give the same values.
            assertEquals(first, AnalysisMood.derive(corpus[index], p))
        }
        assertEquals(0.0, AnalysisMood.tempoScore(60.0), 0.0)
        assertEquals(0.0, AnalysisMood.tempoScore(180.0), 0.0)
        assertEquals(1.0, AnalysisMood.tempoScore(115.0), tolerance)
        assertEquals(0.5, AnalysisMood.tempoScore(87.5), tolerance)
        assertEquals(1.0 / 65, AnalysisMood.tempoScore(179.0), tolerance)
    }

    /** low, high, mid, fast and one row whose rms and loudness range are not finite. */
    private fun corpus(): List<TrackFeatures> =
        listOf(
            TrackFeatures(rms = -40.0, crest = 12.0, spectralCentroid = 100.0, spectralFlux = 0.1, tempo = 60.0, onsetVariance = 5.0),
            TrackFeatures(rms = -5.0, crest = 2.0, spectralCentroid = 5000.0, spectralFlux = 5.0, tempo = 115.0, onsetVariance = 0.1),
            TrackFeatures(
                rms = -14.0,
                crest = 6.0,
                spectralCentroid = 2000.0,
                spectralFlux = 1.0,
                tempo = 150.0,
                onsetVariance = 1.0,
                loudnessRange = 7.0,
            ),
            TrackFeatures(
                rms = -9.0,
                crest = 3.0,
                spectralCentroid = 3000.0,
                spectralFlux = 3.0,
                tempo = 200.0,
                onsetVariance = 0.5,
                loudnessRange = 3.0,
            ),
            TrackFeatures(rms = Double.NEGATIVE_INFINITY, loudnessRange = Double.NaN),
        )
}
