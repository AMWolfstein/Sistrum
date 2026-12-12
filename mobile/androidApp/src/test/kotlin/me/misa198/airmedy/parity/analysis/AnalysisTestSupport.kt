package me.misa198.airmedy.parity.analysis

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import me.misa198.airmedy.domain.Album
import me.misa198.airmedy.domain.LibraryPolicy
import me.misa198.airmedy.domain.LibrarySettings
import me.misa198.airmedy.domain.MetadataRead
import me.misa198.airmedy.domain.Track
import me.misa198.airmedy.domain.TrackImport
import me.misa198.airmedy.domain.WatchedFolder
import me.misa198.airmedy.library.Md5LibraryIdentity
import me.misa198.airmedy.library.analysis.AnalysisComponents
import me.misa198.airmedy.library.analysis.AnalysisService
import me.misa198.airmedy.library.analysis.AudioAnalysisException
import me.misa198.airmedy.library.analysis.AudioAnalyzer
import me.misa198.airmedy.library.storage.LocalAnalysisRepository
import me.misa198.airmedy.library.analysis.TrackFeatures
import me.misa198.airmedy.library.scan.LibraryFiles
import me.misa198.airmedy.library.storage.AirmedyStorage
import me.misa198.airmedy.library.storage.LocalLibraryRepository
import me.misa198.airmedy.parity.scan.FakeLibraryFiles
import org.robolectric.RuntimeEnvironment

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

    override suspend fun analyze(path: String, components: AnalysisComponents): TrackFeatures {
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
                loudnessLUFS = -30 + 20 * seed, loudnessRange = 2 + 10 * seed, truePeak = -6 + 5 * seed,
                rms = -40 + 35 * seed, crest = 2 + 10 * (1 - seed), spectralCentroid = 100 + 4900 * seed,
                spectralRolloff = 1000 + seed, spectralFlatness = seed / 10, spectralFlux = 0.1 + 4.9 * seed,
                zcr = seed / 5, tempo = 60 + 120 * seed, onsetVariance = 0.1 + 4.9 * (1 - seed),
            )
        }
    }
}

/** A real AirmedyStorage with the local library and analysis repositories. */
internal class AnalysisHarness {
    val root: File = File(System.getProperty("java.io.tmpdir"), "airmedy-analysis-${System.nanoTime()}").apply { mkdirs() }
    val storage = AirmedyStorage(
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
        repository: me.misa198.airmedy.library.analysis.AnalysisRepository = this.repository,
        foreground: me.misa198.airmedy.library.analysis.AnalysisForegroundOwner =
            object : me.misa198.airmedy.library.analysis.AnalysisForegroundOwner {
                override suspend fun acquire(progress: me.misa198.airmedy.library.analysis.AnalysisProgress): Boolean = true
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

    fun import(path: String, size: Long = 100, mtime: Long = 1, album: String = "", title: String = path.substringAfterLast('/')): TrackImport =
        LibraryPolicy.build(
            MetadataRead(track = Track(path = path, title = title, fileSize = size, mtime = mtime), album = Album(title = album)),
            LibrarySettings(),
            Md5LibraryIdentity::id,
        )

    suspend fun track(path: String, size: Long = 100, mtime: Long = 1, album: String = "", title: String = path.substringAfterLast('/')): String {
        val value = import(path, size, mtime, album, title)
        library.persist(value)
        return value.track.id
    }

    fun int(sql: String, vararg args: Any): Int =
        storage.database.openHelper.writableDatabase.query(sql, args).use { if (it.moveToFirst() && !it.isNull(0)) it.getInt(0) else -1 }

    fun double(sql: String, vararg args: Any): Double? =
        storage.database.openHelper.writableDatabase.query(sql, args).use { if (it.moveToFirst() && !it.isNull(0)) it.getDouble(0) else null }

    fun pending(id: String): Int = int("SELECT analysis_pending_mask FROM tracks WHERE id=?", id)

    fun close() {
        services.forEach { runBlocking { runCatching { it.shutdown() } } }
        storage.close()
        root.deleteRecursively()
    }
}
