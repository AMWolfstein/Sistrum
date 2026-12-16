package com.amwolfstein.sistrum.library.listening

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Serializes listening writes off the playback path (desktop
 * `ListeningRecorder`). Recovery and retention cleanup run before any write
 * from this launch. A full queue drops the new write with a report instead of
 * stalling transport.
 */
internal class ListeningRecorder(
    private val repository: ListeningRepository,
    private val sink: ScrobbleSink? = null,
    private val report: (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private sealed interface Work {
        data class Effect(val value: ListeningEffect) : Work
        data class Maintenance(val cutoff: Long) : Work
    }

    private val jobs = Channel<Work>(QueueSize)
    private var worker: Job? = null

    /** Starts the worker after storage opened; recovery runs first. */
    @Synchronized
    fun start() {
        if (worker != null) return
        jobs.trySend(Work.Maintenance(now() - RetentionMillis))
        worker = scope.launch {
            for (job in jobs) run(job)
        }
    }

    /** Never blocks; a full queue drops this write. */
    fun submit(effects: List<ListeningEffect>) {
        if (effects.isEmpty()) return
        start()
        for (effect in effects) {
            if (jobs.trySend(Work.Effect(effect)).isFailure) {
                report("Listening history queue full; dropped a write")
            }
        }
    }

    /** Drains queued writes, then stops. Later submissions are dropped. */
    suspend fun shutdown() {
        jobs.close()
        withTimeoutOrNull(ShutdownTimeoutMs) { worker?.join() }
        worker = null
    }

    private suspend fun run(work: Work) {
        try {
            when (work) {
                is Work.Maintenance -> {
                    repository.recoverOpenAttempts()
                    repository.cleanupListening(work.cutoff)
                }
                is Work.Effect -> when (val effect = work.value) {
                    is ListeningEffect.Session -> repository.recordSession(effect.value)
                    is ListeningEffect.AttemptStarted -> repository.recordAttemptStart(effect.value)
                    is ListeningEffect.AttemptFinished -> repository.finalizeAttempt(effect.value)
                    is ListeningEffect.PlayCounted -> repository.incrementPlayCount(effect.trackId)
                    is ListeningEffect.NowPlaying -> sink?.nowPlaying(effect.trackId)
                    is ListeningEffect.Scrobble -> sink?.scrobble(effect.trackId, effect.startedAt)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            report("Listening history write failed: ${error.message ?: error::class.java.simpleName}")
        }
    }

    private companion object {
        const val QueueSize = 64
        const val RetentionMillis = 180L * 24 * 60 * 60 * 1_000
        const val ShutdownTimeoutMs = 2_000L
    }
}
