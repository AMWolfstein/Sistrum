package com.amwolfstein.sistrum.library.analysis

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** JNI surface of `libsistrum_analysis` (analysis_jni.c over the desktop NativeAnalysis bridge). */
internal object NativeAnalysisBridge {
    const val Cancelled = -5
    const val ResultCount = 12

    init {
        val host = System.getProperty("sistrum.analysis.hostLibrary")
        if (host == null) {
            System.loadLibrary("sistrum_analysis")
        } else {
            // Each Robolectric sandbox owns a class loader; the JVM binds a
            // native library path to one loader, so load a private copy.
            val source = File(host)
            val library = File.createTempFile("analysis-", ".so", source.parentFile)
            try {
                source.inputStream().use { input -> library.outputStream().use { input.copyTo(it) } }
                System.load(library.absolutePath)
            } finally {
                library.delete()
            }
        }
    }

    @JvmStatic external fun nativeCreateFlag(): Long

    @JvmStatic external fun nativeCancel(handle: Long)

    @JvmStatic external fun nativeFreeFlag(handle: Long)

    @JvmStatic external fun nativeAnalyze(
        path: ByteArray,
        components: Int,
        handle: Long,
        out: DoubleArray,
    ): Int
}

/**
 * Port of desktop `FFmpegAudioAnalyzer` (pinned e03ae81): one native run per
 * call, a 180 s timeout that cancels the run and reports a failure, and task
 * cancellation that sets the same native flag and surfaces as cancellation.
 */
internal class NativeAudioAnalyzer(
    private val timeout: Duration = 180.seconds,
) : AudioAnalyzer {
    override suspend fun analyze(
        path: String,
        components: AnalysisComponents,
    ): TrackFeatures {
        currentCoroutineContext().ensureActive()
        if (components.isEmpty || path.contains('\u0000')) {
            throw AudioAnalysisException("Invalid file name")
        }
        val bytes = path.toByteArray(Charsets.UTF_8)
        val handle = NativeAnalysisBridge.nativeCreateFlag()
        if (handle == 0L) throw AudioAnalysisException("Audio analysis failed (-6)")
        val timedOut = AtomicBoolean(false)
        val out = DoubleArray(NativeAnalysisBridge.ResultCount)
        try {
            val code =
                coroutineScope {
                    val timer =
                        launch {
                            delay(timeout)
                            timedOut.set(true)
                            NativeAnalysisBridge.nativeCancel(handle)
                        }
                    val watcher =
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            try {
                                awaitCancellation()
                            } finally {
                                NativeAnalysisBridge.nativeCancel(handle)
                            }
                        }
                    val result =
                        withContext(Dispatchers.IO) {
                            NativeAnalysisBridge.nativeAnalyze(bytes, components.rawValue, handle, out)
                        }
                    timer.cancel()
                    watcher.cancel()
                    result
                }
            currentCoroutineContext().ensureActive()
            if (code != 0) {
                if (code == NativeAnalysisBridge.Cancelled && !timedOut.get()) {
                    throw CancellationException("Audio analysis cancelled")
                }
                throw AudioAnalysisException("Audio analysis failed ($code)")
            }
            return TrackFeatures(
                loudnessLUFS = out[0],
                loudnessRange = out[1],
                truePeak = out[2],
                rms = out[3],
                crest = out[4],
                spectralCentroid = out[5],
                spectralRolloff = out[6],
                spectralFlatness = out[7],
                spectralFlux = out[8],
                zcr = out[9],
                tempo = out[10],
                onsetVariance = out[11],
            )
        } finally {
            NativeAnalysisBridge.nativeFreeFlag(handle)
        }
    }
}
