package com.amwolfstein.sistrum.parity.analysis

import androidx.test.platform.app.InstrumentationRegistry
import com.amwolfstein.sistrum.library.analysis.AnalysisComponents
import com.amwolfstein.sistrum.library.analysis.NativeAnalysisBridge
import com.amwolfstein.sistrum.library.analysis.NativeAudioAnalyzer
import com.amwolfstein.sistrum.library.scan.LibraryRuntimeHost
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/**
 * The packaged FFmpeg 9.1 + aubio 0.4.9/FFTW3F analyzer on a device,
 * against the host reference outputs (REFERENCE device tolerances: loudness,
 * LRA and true peak 0.1 absolute, tempo 0.5 BPM, other values relative 1e-3).
 * Never run by the host gate.
 */
class AnalysisDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val names =
        listOf(
            "loudness_lufs",
            "loudness_range",
            "true_peak",
            "rms",
            "crest",
            "spectral_centroid",
            "spectral_rolloff",
            "spectral_flatness",
            "spectral_flux",
            "zcr",
            "tempo",
            "onset_variance",
        )

    private fun fixture(name: String): File {
        val target = File(instrumentation.targetContext.cacheDir, "analysis-fixtures/$name")
        target.parentFile!!.mkdirs()
        instrumentation.context.assets
            .open(name)
            .use { input -> target.outputStream().use { input.copyTo(it) } }
        return target
    }

    private fun golden(name: String): JSONObject =
        JSONObject(
            instrumentation.context.assets
                .open("$name.json")
                .bufferedReader()
                .use { it.readText() },
        )

    private fun expected(
        golden: JSONObject,
        name: String,
    ): Double =
        when (val value = golden.get(name)) {
            is Number -> value.toDouble()
            "-inf" -> Double.NEGATIVE_INFINITY
            "inf" -> Double.POSITIVE_INFINITY
            "nan" -> Double.NaN
            else -> error("unexpected $name: $value")
        }

    private fun assertDevice(
        label: String,
        name: String,
        expected: Double,
        actual: Double,
    ) {
        if (!expected.isFinite() || !actual.isFinite()) {
            assertTrue("$label: expected $expected, got $actual", expected == actual || (expected.isNaN() && actual.isNaN()))
            return
        }
        val ok =
            when (name) {
                "loudness_lufs", "loudness_range", "true_peak" -> abs(expected - actual) <= 0.1
                "tempo" -> abs(expected - actual) <= 0.5
                else -> abs(expected - actual) <= 1e-3 * max(abs(expected), abs(actual))
            }
        assertTrue("$label: expected $expected, got $actual", ok)
    }

    @Test
    fun D_NTV_08_D_NTV_09_D_NTV_10_fixture_outputs_match_the_host_reference_on_device() {
        val goldens =
            instrumentation.context.assets
                .list("")!!
                .filter { it.endsWith(".json") && !it.startsWith("signal-") }
                .sorted()
        assertEquals(15, goldens.size)
        for (goldenName in goldens) {
            val name = goldenName.removeSuffix(".json")
            val golden = golden(name)
            val handle = NativeAnalysisBridge.nativeCreateFlag()
            try {
                val out = DoubleArray(NativeAnalysisBridge.ResultCount)
                val code =
                    NativeAnalysisBridge.nativeAnalyze(fixture(name).path.toByteArray(), AnalysisComponents.All.rawValue, handle, out)
                if (golden.has("code")) {
                    assertEquals("$name error code", golden.getInt("code"), code)
                    continue
                }
                assertEquals("$name code", 0, code)
                names.forEachIndexed { index, field -> assertDevice("$name $field", field, expected(golden, field), out[index]) }
            } finally {
                NativeAnalysisBridge.nativeFreeFlag(handle)
            }
        }
    }

    @Test
    fun D_ANL_04_D_NTV_10_analyzer_reads_the_desktop_supported_formats_on_device() =
        runBlocking {
            for (name in listOf("sample.wav", "sample.mp3", "sample.flac", "sample.m4a", "sample.ogg", "sample.opus")) {
                val result = NativeAudioAnalyzer().analyze(fixture(name).path, AnalysisComponents.All)
                assertTrue(name, result.loudnessLUFS.isFinite())
                assertTrue(name, result.spectralCentroid.isFinite())
                assertTrue(name, result.tempo.isFinite())
            }
        }

    @Test
    fun D_16_real_service_caps_workers_at_half_the_cpu_count() =
        runBlocking {
            val host = instrumentation.targetContext.applicationContext as LibraryRuntimeHost
            val service = host.libraryRuntime.awaitAnalysis()
            assertNotNull(service)
            assertEquals(max(1, Runtime.getRuntime().availableProcessors() / 2), service!!.maxWorkers)
        }
}
