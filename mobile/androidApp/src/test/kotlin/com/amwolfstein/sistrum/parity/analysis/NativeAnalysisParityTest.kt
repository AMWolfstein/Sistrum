package com.amwolfstein.sistrum.parity.analysis

import com.amwolfstein.sistrum.library.analysis.AnalysisComponents
import com.amwolfstein.sistrum.library.analysis.AudioAnalysisException
import com.amwolfstein.sistrum.library.analysis.NativeAnalysisBridge
import com.amwolfstein.sistrum.library.analysis.NativeAudioAnalyzer
import com.amwolfstein.sistrum.library.analysis.TrackFeatures
import com.amwolfstein.sistrum.parity.support.TestReference
import com.amwolfstein.sistrum.parity.support.repoRoot
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.max
import kotlin.time.Duration.Companion.milliseconds

/**
 * Host build of the unmodified desktop NativeAnalysis sources (pinned
 * e03ae81) through `libsistrum_analysis`, checked against the T001 host
 * reference outputs (relative 1e-6) and the desktop `AnalysisTests` native
 * cases.
 */
class NativeAnalysisParityTest {
    companion object {
        private val Names =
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
        private lateinit var signals: File

        @BeforeClass
        @JvmStatic
        fun generateSignals() {
            signals = Files.createTempDirectory("analysis-signals").toFile()
            val script = File(repoRoot(), "workflow/tasks/M001/tools/signals.py")
            val process = ProcessBuilder("python3", "-B", script.path, signals.path).redirectErrorStream(true).start()
            val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
            check(process.waitFor() == 0) { "signals.py failed: $output" }
        }

        @AfterClass
        @JvmStatic
        fun removeSignals() {
            signals.deleteRecursively()
        }

        fun fixture(name: String): File = File(repoRoot(), "SistrumTests/LibraryFixtures.bundle/$name")
    }

    private val goldens: File = File(repoRoot(), "mobile/androidApp/src/test/resources/parity/analysis")

    private fun values(features: TrackFeatures) =
        listOf(
            features.loudnessLUFS,
            features.loudnessRange,
            features.truePeak,
            features.rms,
            features.crest,
            features.spectralCentroid,
            features.spectralRolloff,
            features.spectralFlatness,
            features.spectralFlux,
            features.zcr,
            features.tempo,
            features.onsetVariance,
        )

    private fun expected(
        golden: JsonObject,
        name: String,
    ): Double {
        val primitive = golden.getValue(name).jsonPrimitive
        return primitive.doubleOrNull ?: when (primitive.contentOrNull) {
            "-inf" -> Double.NEGATIVE_INFINITY
            "inf" -> Double.POSITIVE_INFINITY
            "nan" -> Double.NaN
            else -> error("unexpected value for $name: $primitive")
        }
    }

    private fun assertRelative(
        label: String,
        expected: Double,
        actual: Double,
        tolerance: Double = 1e-6,
    ) {
        if (expected.isNaN() || actual.isNaN() || expected.isInfinite() || actual.isInfinite()) {
            assertTrue("$label: expected $expected, got $actual", expected == actual || (expected.isNaN() && actual.isNaN()))
            return
        }
        val bound = tolerance * max(abs(expected), abs(actual))
        assertTrue("$label: expected $expected, got $actual", abs(expected - actual) <= bound || expected == actual)
    }

    private fun raw(
        file: File,
        components: AnalysisComponents = AnalysisComponents.All,
    ): Pair<Int, DoubleArray> {
        val handle = NativeAnalysisBridge.nativeCreateFlag()
        try {
            val out = DoubleArray(NativeAnalysisBridge.ResultCount)
            val code = NativeAnalysisBridge.nativeAnalyze(file.path.toByteArray(), components.rawValue, handle, out)
            return code to out
        } finally {
            NativeAnalysisBridge.nativeFreeFlag(handle)
        }
    }

    private fun compare(
        file: File,
        golden: JsonObject,
    ) {
        val code = golden["code"]?.jsonPrimitive?.intOrNull
        val (actualCode, out) = raw(file)
        if (code != null) {
            assertEquals("${file.name} error code", code, actualCode)
            return
        }
        assertEquals("${file.name} code", 0, actualCode)
        Names.forEachIndexed { index, name -> assertRelative("${file.name} $name", expected(golden, name), out[index]) }
    }

    @Test
    fun D_NTV_10_D_ANL_02_G_14_fixture_outputs_match_the_host_reference() {
        val files = goldens.listFiles { file -> file.name.endsWith(".json") && !file.name.startsWith("signal-") }!!.sorted()
        assertEquals(15, files.size)
        for (goldenFile in files) {
            val golden = Json.parseToJsonElement(goldenFile.readText()).jsonObject
            compare(fixture(goldenFile.name.removeSuffix(".json")), golden)
        }
    }

    @Test
    fun D_NTV_10_D_ANL_02_G_14_signal_outputs_match_the_host_reference() {
        val files = goldens.listFiles { file -> file.name.startsWith("signal-") }!!.sorted()
        assertEquals(9, files.size)
        for (goldenFile in files) {
            val golden = Json.parseToJsonElement(goldenFile.readText()).jsonObject
            val name = golden.getValue("file").jsonPrimitive.content
            compare(File(signals, name), golden)
        }
    }

    @Test
    fun D_ANL_04_D_TST_19_analyzer_reads_the_desktop_supported_formats() =
        runBlocking {
            // Desktop AnalysisTests.testNativeAnalyzerReadsSupportedFormats.
            for (name in listOf("sample.wav", "sample.mp3", "sample.flac", "sample.m4a", "sample.ogg", "sample.opus")) {
                val result = NativeAudioAnalyzer().analyze(fixture(name).path, AnalysisComponents.All)
                assertTrue(name, result.loudnessLUFS.isFinite())
                assertTrue(name, result.spectralCentroid.isFinite())
                assertTrue(name, result.tempo.isFinite())
            }
        }

    @Test
    fun D_ANL_02_D_TST_19_only_the_requested_component_runs_and_a_missing_file_fails() =
        runBlocking {
            // Desktop AnalysisTests.testNativeAnalyzerRunsOnlyRequestedComponentAndReportsMissingFile.
            val path = fixture("sample.wav").path
            val ffmpeg = NativeAudioAnalyzer().analyze(path, AnalysisComponents.Ffmpeg)
            assertEquals(0.0, ffmpeg.tempo, 0.0)
            assertEquals(0.0, ffmpeg.onsetVariance, 0.0)
            val aubio = NativeAudioAnalyzer().analyze(path, AnalysisComponents.Aubio)
            assertEquals(0.0, aubio.loudnessLUFS, 0.0)
            assertEquals(0.0, aubio.spectralCentroid, 0.0)
            try {
                NativeAudioAnalyzer().analyze("$path.missing", AnalysisComponents.All)
                fail("Missing file must fail")
            } catch (_: CancellationException) {
                fail("Missing file is not cancellation")
            } catch (_: AudioAnalysisException) {
            }
        }

    @Test
    fun D_ANL_02_component_runs_return_the_same_values_as_the_full_run() =
        runBlocking {
            val path = File(signals, "clicks128.wav").path
            val all = values(NativeAudioAnalyzer().analyze(path, AnalysisComponents.All))
            val ffmpeg = values(NativeAudioAnalyzer().analyze(path, AnalysisComponents.Ffmpeg))
            val aubio = values(NativeAudioAnalyzer().analyze(path, AnalysisComponents.Aubio))
            for (index in 0 until 10) {
                assertRelative("ffmpeg ${Names[index]}", all[index], ffmpeg[index])
                assertEquals(0.0, aubio[index], 0.0)
            }
            for (index in 10 until 12) {
                assertRelative("aubio ${Names[index]}", all[index], aubio[index])
                assertEquals(0.0, ffmpeg[index], 0.0)
            }
        }

    @Test
    fun D_ANL_03_D_NTV_11_timeout_cancels_the_native_run_and_reports_a_failure() =
        runBlocking {
            // 180 s on desktop; a short timeout exercises the same path on a 12 s signal.
            val started = System.nanoTime()
            try {
                NativeAudioAnalyzer(timeout = 20.milliseconds).analyze(File(signals, "noise.wav").path, AnalysisComponents.All)
                fail("A timed-out run must fail")
            } catch (_: CancellationException) {
                fail("A timeout is a failure, not cancellation")
            } catch (error: AudioAnalysisException) {
                assertEquals("Audio analysis failed (${NativeAnalysisBridge.Cancelled})", error.message)
            }
            assertTrue("the native run stopped early", System.nanoTime() - started < 20_000_000_000L)
        }

    @Test
    fun D_ANL_03_D_NTV_11_task_cancellation_stops_the_native_run_with_code_minus_5() =
        runBlocking {
            val path = File(signals, "noise.wav").path
            val run =
                async(Dispatchers.Default, start = CoroutineStart.DEFAULT) {
                    NativeAudioAnalyzer().analyze(path, AnalysisComponents.All)
                }
            // Wait until the IO worker is actually inside nativeAnalyze before cancelling.
            withTimeout(5_000) {
                while (true) {
                    val running =
                        Thread.getAllStackTraces().any { (thread, frames) ->
                            thread.isAlive &&
                                frames.any {
                                    it.className.endsWith("NativeAnalysisBridge") && it.methodName == "nativeAnalyze"
                                }
                        }
                    if (running) break
                    delay(2)
                }
            }
            val started = System.nanoTime()
            run.cancel()
            try {
                run.await()
                fail("A cancelled run must not return features")
            } catch (_: CancellationException) {
            }
            assertTrue("the native run stopped early", System.nanoTime() - started < 20_000_000_000L)
            // The raw bridge reports the desktop cancellation code for a pre-cancelled flag.
            val handle = NativeAnalysisBridge.nativeCreateFlag()
            try {
                NativeAnalysisBridge.nativeCancel(handle)
                val out = DoubleArray(NativeAnalysisBridge.ResultCount) { 7.0 }
                assertEquals(-5, NativeAnalysisBridge.nativeAnalyze(path.toByteArray(), 3, handle, out))
            } finally {
                NativeAnalysisBridge.nativeFreeFlag(handle)
            }
        }

    @Test
    fun D_NTV_10_D_DEP_05_D_DEP_06_D_DEP_07_unchanged_sources_pinned_versions_and_static_links() {
        val root = repoRoot()
        for (name in listOf("bridge.c", "ffmpeg_analyzer.h", "ffmpeg_shared_mu.c", "ffmpeg_shared_mu.h", "include/NativeAnalysis.h")) {
            val original = TestReference.bytes("Packages/NativeAnalysis/Sources/NativeAnalysis/$name")
            val copy = File(root, "mobile/NativeAnalysis/Sources/NativeAnalysis/$name").readBytes()
            assertTrue("$name differs from the pinned desktop source", original.contentEquals(copy))
        }
        val script = File(root, "mobile/NativeAnalysis/build-android.sh").readText()
        assertTrue(script.contains("FFMPEG_VERSION=\"9.1\""))
        assertTrue(script.contains("https://ffmpeg.org/releases/ffmpeg-\${FFMPEG_VERSION}.tar.gz"))
        assertTrue(script.contains("AUBIO_VERSION=\"0.4.9\""))
        assertTrue(script.contains("files.pythonhosted.org"))
        assertTrue(script.contains("FFTW_VERSION=\"3.3.11\""))
        for (flag in listOf("--enable-gpl", "--enable-nonfree", "--enable-version3")) {
            assertTrue("$flag must stay off", !script.contains(flag))
        }
        val cmake = File(root, "mobile/androidApp/src/main/cpp/CMakeLists.txt").readText()
        for (library in listOf(
            "libavfilter.a",
            "libavformat.a",
            "libavcodec.a",
            "libswresample.a",
            "libavutil.a",
            "libaubio.a",
            "libfftw3f.a",
        )) {
            assertTrue("$library is linked statically", cmake.contains(library))
        }
        val host = System.getProperty("sistrum.analysis.hostLibrary")
        if (host != null) {
            val needed =
                String(
                    ProcessBuilder("readelf", "-d", host)
                        .redirectErrorStream(true)
                        .start()
                        .inputStream
                        .readBytes(),
                ).lines()
                    .filter { "NEEDED" in it }
            assertTrue(
                "no FFmpeg, aubio or FFTW runtime dependency: $needed",
                needed.none { line ->
                    listOf("libav", "libsw", "aubio", "fftw").any { it in line }
                },
            )
        }
    }
}
