package com.amwolfstein.sistrum.parity.analysis

import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.domain.TrackImport
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.analysis.AnalysisComponents
import com.amwolfstein.sistrum.library.analysis.AnalysisService
import com.amwolfstein.sistrum.library.analysis.AudioAnalysisException
import com.amwolfstein.sistrum.library.analysis.AudioAnalyzer
import com.amwolfstein.sistrum.library.analysis.TrackFeatures
import com.amwolfstein.sistrum.library.scan.LibraryFiles
import com.amwolfstein.sistrum.library.storage.LocalAnalysisRepository
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.parity.scan.FakeLibraryFiles
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds

/** Scripted analyzer: optional per-path gates and failures, call log and concurrency counters. */
internal class ScriptedAnalyzer : AudioAnalyzer {
    val calls = ConcurrentLinkedQueue<Pair<String, AnalysisComponents>>()
    val started = ConcurrentLinkedQueue<String>()
    val cancelled = AtomicInteger()
    val active = AtomicInteger()
    val maximum = AtomicInteger()
    val count = AtomicInteger()
    val gates = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    @Volatile var holdAll: CompletableDeferred<Unit>? = null
    val failing = ConcurrentHashMap.newKeySet<String>()

    @Volatile var features: (String, AnalysisComponents, Int) -> TrackFeatures = { path, _, _ -> featuresFor(path) }

    fun gate(path: String): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { gates[path] = it }

    override suspend fun analyze(
        path: String,
        components: AnalysisComponents,
    ): TrackFeatures {
        val call = count.incrementAndGet()
        calls.add(path to components)
        started.add(path)
        val running = active.incrementAndGet()
        maximum.accumulateAndGet(running) { left, right -> maxOf(left, right) }
        try {
            try {
                holdAll?.await()
                gates[path]?.await()
            } catch (cancel: CancellationException) {
                cancelled.incrementAndGet()
                throw cancel
            }
            if (path in failing) throw AudioAnalysisException("Audio analysis failed (-1)")
            return features(path, components, call)
        } finally {
            active.decrementAndGet()
        }
    }

    companion object {
        /** Distinct, deterministic features per path. */
        fun featuresFor(path: String): TrackFeatures {
            val seed = (path.hashCode() and 0x7fff).toDouble() / 0x7fff
            return TrackFeatures(
                loudnessLUFS = -30 + 20 * seed,
                loudnessRange = 2 + 10 * seed,
                truePeak = -6 + 5 * seed,
                rms = -40 + 35 * seed,
                crest = 2 + 10 * (1 - seed),
                spectralCentroid = 100 + 4900 * seed,
                spectralRolloff = 1000 + seed,
                spectralFlatness = seed / 10,
                spectralFlux = 0.1 + 4.9 * seed,
                zcr = seed / 5,
                tempo = 60 + 120 * seed,
                onsetVariance = 0.1 + 4.9 * (1 - seed),
            )
        }
    }
}

/** A real SistrumStorage with the local library and analysis repositories. */

/** The worker jobs currently launched by the service; useful as a deterministic completion signal. */
internal fun AnalysisService.analysisWorkersForTest(): List<Job> =
    AnalysisService::class.java
        .getDeclaredField("workers")
        .apply { isAccessible = true }
        .get(this) as List<Job>

internal suspend fun joinAnalysisWorkers(
    workers: List<Job>,
    message: String,
) {
    kotlinx.coroutines.withTimeout(10_000) {
        workers.forEach { it.join() }
    }
}

internal class AnalysisHarness {
    val root: File = File(System.getProperty("java.io.tmpdir"), "sistrum-analysis-${System.nanoTime()}").apply { mkdirs() }
    val storage =
        SistrumStorage(
            context = RuntimeEnvironment.getApplication(),
            filesDir = root,
            development = false,
            ioDispatcher = Dispatchers.IO,
        )
    val disabledCalls = AtomicInteger()
    val services = mutableListOf<AnalysisService>()

    init {
        runBlocking { storage.start() }
    }

    val library = LocalLibraryRepository(storage.database)
    val repository = LocalAnalysisRepository(storage.database) { disabledCalls.incrementAndGet() }

    fun service(
        analyzer: AudioAnalyzer,
        files: LibraryFiles = FakeLibraryFiles(),
        processors: Int = 8,
        moodThreshold: Int = 100,
        moodDelayMillis: Long = 30_000,
        moodBatch: Int = 256,
        onEnabledChanged: suspend (Boolean) -> Unit = {},
        onAnalysisResultsChanged: suspend () -> Unit = {},
        repository: com.amwolfstein.sistrum.library.analysis.AnalysisRepository = this.repository,
        foreground: com.amwolfstein.sistrum.library.analysis.AnalysisForegroundOwner =
            object : com.amwolfstein.sistrum.library.analysis.AnalysisForegroundOwner {
                override suspend fun acquire(progress: com.amwolfstein.sistrum.library.analysis.AnalysisProgress): Boolean = true
            },
    ) = AnalysisService(
        repository = repository,
        analyzer = analyzer,
        files = files,
        onEnabledChanged = onEnabledChanged,
        onAnalysisResultsChanged = onAnalysisResultsChanged,
        processorCount = { processors },
        idleDelay = 5.milliseconds,
        errorDelay = 5.milliseconds,
        moodDelay = moodDelayMillis.milliseconds,
        moodThreshold = moodThreshold,
        moodBatch = moodBatch,
        foreground = foreground,
        foregroundRetryDelay = 20.milliseconds,
    ).also { services += it }

    suspend fun folder(path: String = "/Music") {
        library.addFolder(WatchedFolder(id = "f-$path", path = path), byteArrayOf(1))
    }

    fun import(
        path: String,
        size: Long = 100,
        mtime: Long = 1,
        album: String = "",
        title: String = path.substringAfterLast('/'),
    ): TrackImport =
        LibraryPolicy.build(
            MetadataRead(track = Track(path = path, title = title, fileSize = size, mtime = mtime), album = Album(title = album)),
            LibrarySettings(),
            Md5LibraryIdentity::id,
        )

    suspend fun track(
        path: String,
        size: Long = 100,
        mtime: Long = 1,
        album: String = "",
        title: String = path.substringAfterLast('/'),
    ): String {
        val value = import(path, size, mtime, album, title)
        library.persist(value)
        return value.track.id
    }

    fun int(
        sql: String,
        vararg args: Any,
    ): Int =
        storage.database.openHelper.writableDatabase
            .query(sql, args)
            .use { if (it.moveToFirst() && !it.isNull(0)) it.getInt(0) else -1 }

    fun double(
        sql: String,
        vararg args: Any,
    ): Double? =
        storage.database.openHelper.writableDatabase
            .query(sql, args)
            .use { if (it.moveToFirst() && !it.isNull(0)) it.getDouble(0) else null }

    fun pending(id: String): Int = int("SELECT analysis_pending_mask FROM tracks WHERE id=?", id)

    fun close() {
        services.forEach { runBlocking { runCatching { it.shutdown() } } }
        storage.close()
        root.deleteRecursively()
    }
}
