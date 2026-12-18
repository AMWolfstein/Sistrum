package com.amwolfstein.sistrum.library.analysis

import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.library.scan.LibraryFiles
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import com.amwolfstein.sistrum.logging.SistrumLog as Log
import java.time.Duration as JavaDuration

/**
 * Long analysis needs a foreground owner with progress and Cancel
 * (REFERENCE "Long analysis and scans"). A denied start leaves the tracks
 * pending; the caller retries when Android allows a foreground start again.
 */
internal interface AnalysisForegroundOwner {
    /** Starts the foreground service and returns true only after `startForeground` succeeded. */
    suspend fun acquire(progress: AnalysisProgress): Boolean

    fun update(progress: AnalysisProgress) {}

    fun release() {}
}

private object AlwaysForeground : AnalysisForegroundOwner {
    override suspend fun acquire(progress: AnalysisProgress): Boolean = true
}

/**
 * Port of desktop `AnalysisService` (pinned e03ae81). The Swift actor becomes
 * one serial dispatcher: every state change runs on it, and like the actor
 * it is re-entered at each suspension (repository, analyzer, delays).
 *
 * Android platform form (REFERENCE "Long analysis and scans"): [cancelRun]
 * stops the current pass from the foreground notification without changing
 * the saved setting or any result; pending tracks stay pending and the pass
 * resumes on [resume], on enable, or on the next [start].
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class AnalysisService(
    private val repository: AnalysisRepository,
    private val analyzer: AudioAnalyzer,
    private val files: LibraryFiles,
    private val onEnabledChanged: suspend (Boolean) -> Unit = {},
    private val onAnalysisResultsChanged: suspend () -> Unit = {},
    private val processorCount: () -> Int = { Runtime.getRuntime().availableProcessors() },
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val idleDelay: Duration = 500.milliseconds,
    private val errorDelay: Duration = 1.seconds,
    private val moodDelay: Duration = 30.seconds,
    private val moodThreshold: Int = 100,
    private val moodBatch: Int = 256,
    private val now: () -> Instant = Instant::now,
    private val foreground: AnalysisForegroundOwner = AlwaysForeground,
    private val foregroundRetryDelay: Duration = 1.minutes,
) {
    private val actor = dispatcher.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + actor)

    private var settings =
        AnalysisSettings(enabled = false, workers = 2, moodVersion = 0, formulaVersion = 0, generation = 0, percentileGeneration = -1)
    private var progress = AnalysisProgress()
    private val subscribers = LinkedHashSet<Channel<AnalysisProgress>>()
    private var workers: List<Job> = emptyList()
    private var runId = Any()
    private var done = 0
    private var changed = 0
    private var moodTimer: Job? = null
    private var startupMood: Job? = null
    private var recomputing = false
    private var needsRecompute = false
    private var stopped = false
    private var changingSettings = false
    private var paused = false
    private var throttled = false
    private var foregroundBlocked = false
    private var foregroundRetry: Job? = null
    private var foregroundHeld = false
    private var starting = false
    private var rerunRequested = false
    private var passWatch: Job? = null

    val maxWorkers: Int get() = maxOf(1, processorCount() / 2)

    suspend fun currentSettings(): AnalysisSettings = withContext(actor) { settings }

    suspend fun currentProgress(): AnalysisProgress = withContext(actor) { progress }

    suspend fun isPaused(): Boolean = withContext(actor) { paused }

    suspend fun isThrottled(): Boolean = withContext(actor) { throttled }

    suspend fun moodAnalysisEnabled(): Boolean = withContext(actor) { settings.enabled }

    suspend fun moodDensityGrid(): com.amwolfstein.sistrum.smart.MoodDensityGrid = withContext(actor) { repository.moodDensityGrid() }

    /** Desktop `updates()`: the current value first, then the newest value only. */
    fun updates(): Flow<AnalysisProgress> =
        flow {
            val channel = Channel<AnalysisProgress>(Channel.CONFLATED)
            withContext(actor) {
                subscribers += channel
                channel.trySend(progress)
            }
            try {
                for (value in channel) emit(value)
            } finally {
                withContext(NonCancellable + actor) { subscribers -= channel }
            }
        }

    private fun publish() {
        for (channel in subscribers) channel.trySend(progress)
        foreground.update(progress)
    }

    suspend fun start() =
        withContext(actor) {
            stopped = false
            paused = false
            settings = repository.analysisSettings()
            refresh()
            val (_, computedAt) = repository.percentiles()
            if (settings.generation != settings.percentileGeneration ||
                // The formula version is durable on its own. The mood version is
                // also the calculation counter, so it cannot identify the formula.
                settings.formulaVersion < AnalysisMood.Version ||
                computedAt == null ||
                JavaDuration.between(computedAt, now()).toMillis() > 24.hours.inWholeMilliseconds
            ) {
                startupMood = scope.launch { guardedRecompute() }
            }
            if (settings.enabled) startWorkers()
        }

    suspend fun setEnabled(enabled: Boolean) =
        withContext(actor) {
            if (stopped) throw CancellationException("Analysis service stopped")
            if (changingSettings) throw LibraryException(LibraryError.Busy)
            if (settings.enabled == enabled) return@withContext
            changingSettings = true
            try {
                // The SQLite switch is committed even if the settings view model
                // is cancelled while it is submitting the change. Keep the running
                // service and playback reconciliation on the same side of that
                // commit as the stored value.
                withContext(NonCancellable) {
                    repository.saveAnalysisSettings(enabled = enabled, workers = null)
                    settings = settings.copy(enabled = enabled)
                    try {
                        onEnabledChanged(enabled)
                    } catch (error: Exception) {
                        report(error)
                    }
                    if (enabled) {
                        paused = false
                        startWorkers()
                    } else {
                        stopWorkers()
                    }
                    refresh()
                }
            } finally {
                changingSettings = false
            }
        }

    suspend fun setWorkerCount(count: Int) =
        withContext(actor) {
            if (stopped) throw CancellationException("Analysis service stopped")
            if (changingSettings) throw LibraryException(LibraryError.Busy)
            changingSettings = true
            try {
                val clamped = minOf(maxOf(count, 1), maxWorkers)
                repository.saveAnalysisSettings(enabled = null, workers = clamped)
                settings = settings.copy(workers = clamped)
                if (settings.enabled && !paused && !throttled) {
                    stopWorkers()
                    startWorkers()
                }
            } finally {
                changingSettings = false
            }
        }

    suspend fun failures(): List<AnalysisFailure> = repository.failedAnalysis()

    suspend fun retryFailures() =
        withContext(actor) {
            repository.retryAnalysis()
            refresh()
            if (settings.enabled && workers.isEmpty() && !paused && !throttled) startWorkers()
        }

    suspend fun libraryChanged() =
        withContext(actor) {
            repository.markAnalysisChanged()
            changed += 1
            scheduleMood()
            refresh()
            if (settings.enabled && workers.isEmpty() && !paused && !throttled) startWorkers()
        }

    /** Platform form: Cancel in the foreground notification. Settings and results stay as they are. */
    suspend fun cancelRun() = withContext(actor) { cancelRunOnActor() }

    /** Fire-and-forget cancel owned by the service scope, with non-cancellation failures logged. */
    internal fun requestCancelRun(): Job =
        scope.launch {
            try {
                cancelRunOnActor()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("SistrumAnalysis", "analysis_cancel_failed", error)
            }
        }

    private suspend fun cancelRunOnActor() {
        if (stopped || paused) return
        paused = true
        stopWorkers()
        refresh()
    }

    /** Resumes a pass stopped by [cancelRun]. */
    suspend fun resume() =
        withContext(actor) {
            if (stopped || !paused) return@withContext
            paused = false
            if (settings.enabled) startWorkers()
            refresh()
        }

    /**
     * Android platform form of D-16 (approved "Auto" difference): battery
     * saver or severe thermal status stops the workers; pending tracks stay
     * pending and the pass continues when the device recovers. Settings and
     * results are unchanged.
     */
    suspend fun setThrottled(value: Boolean) =
        withContext(actor) {
            if (stopped || throttled == value) return@withContext
            throttled = value
            if (value) {
                stopWorkers()
            } else if (settings.enabled && !paused) {
                startWorkers()
            }
            refresh()
        }

    suspend fun shutdown() {
        val (timer, startup) =
            withContext(actor) {
                stopped = true
                moodTimer?.cancel()
                startupMood?.cancel()
                foregroundRetry?.cancel()
                foregroundRetry = null
                stopWorkers()
                moodTimer to startupMood
            }
        timer?.join()
        startup?.join()
        withContext(actor) {
            for (channel in subscribers) channel.close()
            subscribers.clear()
        }
    }

    private suspend fun startWorkers() {
        // The actor is re-entered while a start waits for the store or for
        // admission; a second start would end the first one's service. Record
        // the request instead so work that arrived during the wait is not
        // ignored until the next scan or retry.
        if (starting) {
            rerunRequested = true
            return
        }
        starting = true
        try {
            do {
                rerunRequested = false
                admitAndLaunch()
            } while (rerunRequested && !stopped && settings.enabled && !paused && !throttled)
        } finally {
            starting = false
        }
    }

    private suspend fun admitAndLaunch() {
        if (workers.isNotEmpty() || stopped || paused || throttled) return
        foregroundRetry?.cancel()
        foregroundRetry = null
        // A foreground service exists for a pass that has work. An empty or
        // fully analyzed library must not leave an always-Done service behind.
        val initial =
            try {
                repository.analysisProgress(done = 0, active = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                report(error)
                return
            }
        if (initial.state != AnalysisProgress.State.Analyzing) {
            foregroundBlocked = false
            progress = initial
            publish()
            return
        }
        foregroundBlocked = false
        progress = initial
        done = 0
        // Publish Analyzing before admission so the first notification has the
        // Cancel action, even if the caller that retried is cancelled at its
        // next suspension.
        publish()
        if (!foreground.acquire(initial)) {
            // Android refused a foreground start. Keep every track pending;
            // retry later or on the next user-resumed start.
            foregroundBlocked = true
            scheduleForegroundRetry()
            refresh()
            return
        }
        // Disable, Cancel, battery saver or shutdown may have arrived while
        // waiting for admission.
        if (stopped || paused || throttled || !settings.enabled) {
            foreground.release()
            refresh()
            return
        }
        val count = minOf(maxOf(if (settings.workers <= 0) 2 else settings.workers, 1), maxWorkers)
        foregroundHeld = true
        foregroundBlocked = false
        foregroundRetry?.cancel()
        foregroundRetry = null
        val id = Any()
        // Claims belong to one run. A stop that suspends while native work is
        // still draining must not clear a newer run's live claims.
        val claims = HashSet<String>()
        runId = id
        workers = List(count) { scope.launch { worker(id, claims) } }
        passWatch?.cancel()
        passWatch =
            scope.launch {
                while (!stopped && workers.isNotEmpty()) {
                    delay(idleDelay)
                    val pending =
                        try {
                            repository.pendingAnalysis(limit = 1).isNotEmpty()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // A store error is not proof that the pass is done.
                            true
                        }
                    if (!pending && workers.isNotEmpty()) {
                        // Finish the pass and its foreground ownership. A later
                        // scan or retry starts a new pass with its own admission.
                        passWatch = null
                        stopWorkers()
                        refresh()
                        return@launch
                    }
                }
            }
        refresh()
    }

    private fun scheduleForegroundRetry() {
        foregroundRetry?.cancel()
        foregroundRetry =
            scope.launch {
                delay(foregroundRetryDelay)
                // Clear first: startWorkers cancels a stale retry, and cancelling
                // this coroutine would abort the admission at its next suspension.
                foregroundRetry = null
                if (!stopped && settings.enabled && !paused && !throttled) startWorkers()
            }
    }

    private suspend fun stopWorkers() {
        runId = Any()
        rerunRequested = false
        foregroundRetry?.cancel()
        foregroundRetry = null
        passWatch?.cancel()
        passWatch = null
        val old = workers
        workers = emptyList()
        old.forEach { it.cancel() }
        old.forEach { it.join() }
        if (foregroundHeld) {
            foregroundHeld = false
            foreground.release()
        }
        foregroundBlocked = false
    }

    /** Retries a pass that Android refused to admit to the foreground. */
    suspend fun retryForeground() =
        withContext(actor) {
            if (stopped || !settings.enabled || paused || throttled) return@withContext
            if (workers.isNotEmpty()) return@withContext
            foregroundRetry?.cancel()
            foregroundRetry = null
            startWorkers()
        }

    private suspend fun nextTrack(claims: MutableSet<String>): AnalysisTrack? {
        for (id in repository.pendingAnalysis(limit = 1_000)) {
            if (id in claims) continue
            // Claim before the store read suspends, so two workers never take the same track.
            claims += id
            val track =
                try {
                    repository.analysisTrack(id)
                } catch (error: Throwable) {
                    claims -= id
                    throw error
                }
            if (track == null || track.pending.isEmpty) {
                claims -= id
                continue
            }
            return track
        }
        return null
    }

    private suspend fun worker(
        id: Any,
        claims: MutableSet<String>,
    ) {
        while (currentCoroutineContext().isActive && runId === id) {
            try {
                val track = nextTrack(claims)
                if (track == null) {
                    delay(idleDelay)
                    continue
                }
                var succeeded = false
                try {
                    try {
                        val result =
                            files.openTrack(track.folder, track.path) { path ->
                                analyzer.analyze(path, track.pending)
                            }
                        currentCoroutineContext().ensureActive()
                        if (repository.saveFeatures(track.id, track.size to track.mtime, result, track.pending)) {
                            succeeded = true
                            changed += 1
                            scheduleMood()
                            // The queued playback deck may promote before the next
                            // position poll; refresh it as soon as new loudness
                            // and peak metrics are committed.
                            try {
                                onAnalysisResultsChanged()
                            } catch (_: Exception) {
                                // Playback refresh is best effort; stored analysis stays.
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        break
                    } catch (_: Exception) {
                        // A failed component is resolved until retry or a version change.
                        try {
                            repository.failAnalysis(track.id, track.size to track.mtime, track.pending)
                        } catch (_: Exception) {
                            break
                        }
                    }
                    if (succeeded) done += 1
                    refresh()
                } finally {
                    claims -= track.id
                }
            } catch (cancelled: CancellationException) {
                break
            } catch (error: Exception) {
                report(error)
                try {
                    delay(errorDelay)
                } catch (_: CancellationException) {
                    break
                }
            }
        }
    }

    private suspend fun refresh() {
        try {
            progress =
                repository.analysisProgress(
                    done = done,
                    active = settings.enabled && !paused && !throttled && !foregroundBlocked,
                )
            publish()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            report(error)
        }
    }

    private fun report(error: Throwable) {
        progress = progress.copy(error = error.message ?: error.toString())
        publish()
    }

    private suspend fun guardedRecompute() {
        try {
            recomputeMood()
        } catch (_: CancellationException) {
        } catch (error: Exception) {
            report(error)
        }
    }

    private fun scheduleMood() {
        moodTimer?.cancel()
        moodTimer =
            if (changed >= moodThreshold) {
                changed = 0
                scope.launch { guardedRecompute() }
            } else {
                scope.launch {
                    delay(moodDelay)
                    guardedRecompute()
                }
            }
    }

    private suspend fun recomputeMood() {
        if (stopped) return
        if (recomputing) {
            needsRecompute = true
            return
        }
        recomputing = true
        try {
            val generation = repository.analysisSettings().generation
            val rows = repository.rawFeatures()
            if (rows.isEmpty()) {
                repository.finishMood(generation)
                settings = settings.copy(percentileGeneration = generation)
                return
            }
            val percentiles = AnalysisMood.percentiles(rows.map { it.second })
            val version = maxOf(settings.moodVersion + 1, AnalysisMood.Version)
            repository.savePercentiles(
                percentiles,
                moodVersion = version,
                formulaVersion = AnalysisMood.Version,
                generation = generation,
            )
            settings =
                settings.copy(
                    moodVersion = version,
                    formulaVersion = AnalysisMood.Version,
                    percentileGeneration = -1,
                )
            for (batch in rows.chunked(moodBatch)) {
                currentCoroutineContext().ensureActive()
                val values =
                    batch.map { (id, features) ->
                        val (energy, danceability, brightness) = AnalysisMood.derive(features, percentiles)
                        MoodValues(id, energy, danceability, brightness)
                    }
                if (!repository.saveMood(values, version = version, generation = generation)) {
                    needsRecompute = true
                    return
                }
            }
            // Only a completed pass marks the generation current. A kill
            // between batches leaves the stored -1 and the next start
            // recomputes every mood value.
            if (repository.finishMood(generation)) {
                settings = settings.copy(percentileGeneration = generation)
            } else {
                needsRecompute = true
            }
            changed = 0
        } finally {
            recomputing = false
            if (needsRecompute && !stopped) {
                needsRecompute = false
                moodTimer = scope.launch { guardedRecompute() }
            }
        }
    }
}
