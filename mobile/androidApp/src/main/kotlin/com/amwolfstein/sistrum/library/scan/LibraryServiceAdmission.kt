package com.amwolfstein.sistrum.library.scan
import com.amwolfstein.sistrum.domain.ArtworkCache
import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.metadata.MetadataExtractor
import com.amwolfstein.sistrum.library.metadata.MetadataImporter
import com.amwolfstein.sistrum.library.metadata.ScanFile
import com.amwolfstein.sistrum.library.scan.LibraryService.Admission
import com.amwolfstein.sistrum.library.scan.LibraryService.ScanOwner
import com.amwolfstein.sistrum.library.scan.LibraryService.SchedulerStart
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.LocalLibraryState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration.Companion.seconds

internal fun LibraryService.cancelAdmission(
    workerOnly: Boolean,
    onlyId: Long? = null,
) {
    var release = false
    val job =
        synchronized(admissionLock) {
            val active = admission
            if (active == null) return
            if (workerOnly && (active.owner != ScanOwner.Worker || !active.scan)) return
            if (onlyId != null && active.id != onlyId) return
            active.cancelled = true
            if (active.job == null && !active.workStarted) {
                release = true
                null
            } else {
                active.job
            }
        }
    if (release) failBusy(LibraryPhase.Cancelled) else job?.cancel()
}

internal fun LibraryService.schedule(start: SchedulerStart) {
    scheduler?.cancel()
    scheduler =
        scope.launch {
            try {
                when (start) {
                    SchedulerStart.Startup -> {
                        clock.sleep(schedulerStartupDelay)
                        waitForSync()
                    }

                    SchedulerStart.AfterWorkerScan -> {
                        // The worker just scanned. Wait one full interval before
                        // the in-process timer scans again; never fire the
                        // startup pass that a cold WorkManager wake would
                        // otherwise duplicate.
                        val period = _snapshot.value.settings.periodSeconds
                        if (period == null) return@launch
                        clock.sleep(period.seconds)
                    }

                    SchedulerStart.Immediate -> {
                        Unit
                    }
                }
                while (!stopped) {
                    val settings = _snapshot.value.settings
                    if (settings.interval == "manual") break
                    if (!timerPass()) break
                    val period = settings.periodSeconds
                    if (period != null) clock.sleep(period.seconds) else break
                }
            } catch (_: CancellationException) {
                // Re-scheduling and shutdown both cancel this loop.
            } catch (error: Throwable) {
                report(error, "")
            }
        }
}

internal fun LibraryService.admissionCancelled(id: Long): Boolean =
    synchronized(admissionLock) {
        admission?.let { it.id == id && it.cancelled } ?: true
    }

internal fun LibraryService.markWorkStarted(id: Long): Boolean =
    synchronized(admissionLock) {
        val active = admission ?: return@synchronized false
        if (active.id != id || active.cancelled) return@synchronized false
        active.workStarted = true
        true
    }

internal fun LibraryService.begin(
    background: Boolean,
    phase: LibraryPhase,
    owner: ScanOwner,
    scan: Boolean = true,
): Long? {
    if (stopped || !busy.compareAndSet(false, true)) return null
    val id =
        synchronized(admissionLock) {
            val next = Admission(++admissionCounter, owner, scan)
            admission = next
            next.id
        }
    _snapshot.update {
        it.copy(
            busy = true,
            background = background,
            phase = phase,
            current = 0,
            total = 0,
            path = "",
            failed = 0,
            issues = emptyList(),
            revision = it.revision + 1,
        )
    }
    return id
}

/**
 * Starts the scan job after state/registration work. The completion hook
 * releases Busy even when the coroutine body never runs, which is what
 * `launch(start = LAZY)` plus an immediate cancel can do.
 */
internal fun LibraryService.startScan(
    id: Long,
    gate: CompletableDeferred<List<AccessibleFolder>>,
    fullSync: Boolean,
): Boolean {
    val scanJob =
        synchronized(admissionLock) {
            val active = admission
            if (active == null || active.id != id || active.cancelled) return false
            val job =
                scope.launch(
                    context = scanDispatcher ?: EmptyCoroutineContext,
                    start = CoroutineStart.LAZY,
                ) {
                    run(gate.await(), fullSync)
                }
            active.job = job
            job
        }
    scanJob.invokeOnCompletion { cause -> onScanCompleted(id, cause) }
    if (!scanJob.start()) {
        synchronized(admissionLock) {
            if (admission?.id == id && admission?.job === scanJob) admission?.job = null
        }
        return false
    }
    return true
}

internal fun LibraryService.onScanCompleted(
    id: Long,
    cause: Throwable?,
) {
    val release =
        synchronized(admissionLock) {
            val active = admission ?: return@synchronized false
            if (active.id != id) return@synchronized false
            active.job = null
            busy.get()
        }
    if (release) {
        failBusy(
            if (cause is CancellationException) LibraryPhase.Cancelled else LibraryPhase.Failed,
        )
    }
}

internal fun LibraryService.failIfCurrent(
    id: Long,
    phase: LibraryPhase,
) {
    val current = synchronized(admissionLock) { admission?.id == id }
    if (current) failBusy(phase)
}

internal fun LibraryService.claimAdmission(
    id: Long,
    job: Job,
) = synchronized(admissionLock) {
    val active =
        admission?.takeIf { it.id == id && !it.cancelled }
            ?: throw CancellationException("Playlist import cancelled")
    active.job = job
    active.workStarted = true
}

internal fun LibraryService.ownsAdmission(id: Long): Boolean = synchronized(admissionLock) { admission?.id == id }

/** Releases only the caller's own run, never a later one. */
internal fun LibraryService.finishBusy(id: Long) =
    synchronized(admissionLock) {
        if (admission?.id == id) finishBusy()
    }

internal fun LibraryService.finishBusy() {
    synchronized(admissionLock) {
        markCompleted()
        admission = null
    }
    busy.set(false)
    _snapshot.update { it.copy(busy = false, revision = it.revision + 1) }
}

internal fun LibraryService.markCompleted() {
    admission?.let {
        completedAdmission.value = maxOf(completedAdmission.value, it.id)
        // A relink released before it wrote the bookmark never hangs its caller.
        relinkOutcomes[it.id]?.completeExceptionally(LibraryException(LibraryError.UnavailableFolder))
    }
}

internal fun LibraryService.failBusy(phase: LibraryPhase) {
    synchronized(admissionLock) {
        markCompleted()
        admission = null
    }
    busy.set(false)
    _snapshot.update { it.copy(busy = false, phase = phase, revision = it.revision + 1) }
}

internal fun LibraryService.setPhase(phase: LibraryPhase) {
    _snapshot.update { it.copy(phase = phase, revision = it.revision + 1) }
}
