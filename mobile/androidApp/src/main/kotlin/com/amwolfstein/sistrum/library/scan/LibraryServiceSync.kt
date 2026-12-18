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
import com.amwolfstein.sistrum.library.scan.LibraryService.ScanOwner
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

internal suspend fun LibraryService.addFolderNow(
    locator: String,
    id: Long,
) {
    if (!markWorkStarted(id)) return
    if (stopped) {
        failIfCurrent(id, LibraryPhase.Cancelled)
        return
    }
    val gate = CompletableDeferred<List<AccessibleFolder>>()
    var started = false
    try {
        mutate {
            val folder = files.select(locator)
            try {
                currentCoroutineContext().ensureActive()
                if (stopped) throw CancellationException("The library service is shutting down")
                val current = repository.state()
                val children =
                    current.folders
                        .filter { LibraryPolicy.contains(root = folder.path, path = it.path) }
                        .map { it.id }
                repository.addFolder(WatchedFolder(folder.id, folder.path), folder.bookmark, children)
            } catch (error: Throwable) {
                discardRejected(folder)
                throw error
            }
            refresh()
            currentCoroutineContext().ensureActive()
            if (stopped) throw CancellationException("The library service is shutting down")
            // The registration is committed like Swift's mutate, but a
            // cancel that arrived during admission prevents the scan.
            if (!admissionCancelled(id)) {
                gate.complete(listOf(folder))
                started = startScan(id, gate, fullSync = false)
            }
        }
        if (!started) failIfCurrent(id, LibraryPhase.Cancelled)
    } catch (cancelled: CancellationException) {
        if (!started) failIfCurrent(id, LibraryPhase.Cancelled)
        throw cancelled
    } catch (error: Throwable) {
        if (!started) failIfCurrent(id, LibraryPhase.Failed)
        throw error
    }
}

internal suspend fun LibraryService.restoreAccessNow(
    folder: WatchedFolder,
    locator: String,
    id: Long,
) {
    if (!markWorkStarted(id)) return
    if (stopped) {
        failIfCurrent(id, LibraryPhase.Cancelled)
        return
    }
    val gate = CompletableDeferred<List<AccessibleFolder>>()
    var started = false
    try {
        mutate {
            val selected = files.select(locator)
            try {
                currentCoroutineContext().ensureActive()
                if (stopped || selected.path != folder.path) {
                    throw LibraryException(LibraryError.UnavailableFolder)
                }
                val current = repository.state()
                if (current.folders.none { it.id == folder.id }) {
                    throw LibraryException(LibraryError.UnavailableFolder)
                }
                repository.updateBookmark(folder.id, selected.bookmark)
            } catch (error: Throwable) {
                discardRejected(selected)
                throw error
            }
            refresh()
            relinkOutcomes[id]?.complete(Unit)
            currentCoroutineContext().ensureActive()
            if (stopped) throw CancellationException("The library service is shutting down")
            if (!admissionCancelled(id)) {
                val restored = AccessibleFolder(folder.id, folder.path, selected.bookmark)
                gate.complete(listOf(restored))
                started = startScan(id, gate, fullSync = false)
            }
        }
        if (!started) failIfCurrent(id, LibraryPhase.Cancelled)
    } catch (cancelled: CancellationException) {
        relinkOutcomes[id]?.completeExceptionally(LibraryException(LibraryError.UnavailableFolder))
        if (!started) failIfCurrent(id, LibraryPhase.Cancelled)
        throw cancelled
    } catch (error: Throwable) {
        relinkOutcomes[id]?.completeExceptionally(error)
        if (!started) failIfCurrent(id, LibraryPhase.Failed)
        throw error
    }
}

/**
 * One timer pass. Returns false when the foreground owner refused and
 * handed the scan to the WorkManager fallback, which schedules the next
 * pass itself after it finishes. Otherwise the pass has completed when
 * this returns, so the interval always counts from completion.
 */
internal suspend fun LibraryService.timerPass(): Boolean {
    if (!foregroundOwner.ownsScans) {
        sync(background = true)
        waitForSync()
        return true
    }
    val id = begin(true, LibraryPhase.Scanning, ScanOwner.Scheduler)
    if (id == null) {
        // A run is active: leave it alone and wait for it, like Swift's Busy.
        val active = synchronized(admissionLock) { admission?.id }
        if (active != null) completedAdmission.first { it >= active }
        return true
    }
    val accepted =
        try {
            foregroundOwner.request(ForegroundScanRequest.FullSync(id, true))
        } catch (error: Throwable) {
            report(error, "")
            failIfCurrent(id, LibraryPhase.Failed)
            return true
        }
    if (!accepted) {
        failIfCurrent(id, LibraryPhase.Cancelled)
        return false
    }
    completedAdmission.first { it >= id }
    return true
}

internal suspend fun LibraryService.syncNow(
    background: Boolean,
    admitted: Boolean,
    admission: Long,
) {
    if (!markWorkStarted(admission)) {
        if (!admitted) failIfCurrent(admission, LibraryPhase.Cancelled)
        return
    }
    if (stopped) {
        failIfCurrent(admission, LibraryPhase.Cancelled)
        return
    }
    val gate = CompletableDeferred<List<AccessibleFolder>>()
    var started = false
    try {
        refresh()
        currentCoroutineContext().ensureActive()
        if (stopped) throw CancellationException("The library service is shutting down")
        val folders =
            repository.folderGrants().map {
                AccessibleFolder(it.id, it.path, it.bookmark)
            }
        // A cancel during state/grant reads is remembered by the token,
        // even though the scan job does not exist yet.
        if (!admissionCancelled(admission)) {
            gate.complete(folders)
            started = startScan(admission, gate, fullSync = true)
        }
        if (!started) failIfCurrent(admission, LibraryPhase.Cancelled)
    } catch (cancelled: CancellationException) {
        if (!started) failIfCurrent(admission, LibraryPhase.Cancelled)
        throw cancelled
    } catch (error: Throwable) {
        if (!started) {
            report(error, "")
            failIfCurrent(admission, LibraryPhase.Failed)
        }
    }
}

internal suspend fun LibraryService.refresh() {
    val state = repository.state()
    this.state = state
    _snapshot.update {
        it.copy(
            folders = state.folders,
            settings = state.settings,
            count = state.trackCount,
            pendingResync = state.trackCount > 0 && state.appliedSignature != state.settings.signature(),
            revision = it.revision + 1,
        )
    }
}

/**
 * A rejected pick must not keep a long-term platform grant. A grant that
 * another watched folder already owns is left alone.
 */
internal suspend fun LibraryService.discardRejected(selected: AccessibleFolder) {
    withContext(NonCancellable) {
        runCatching {
            val owned = repository.folderGrants().map { AccessibleFolder(it.id, it.path, it.bookmark) }
            files.discard(selected, owned)
        }
    }
}

internal fun LibraryService.applyScheduling(settings: LibrarySettings) {
    try {
        scheduling.apply(settings)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        // A platform scheduler failure must not take the scanner down; the
        // in-process timer still runs and the error stays visible.
        report(error, "")
    }
}

internal fun LibraryService.report(
    error: Throwable,
    path: String,
) {
    report(LibraryIssue(path, error.message?.takeIf { it.isNotBlank() } ?: error::class.java.simpleName))
}

internal fun LibraryService.report(issue: LibraryIssue) {
    _snapshot.update {
        it.copy(
            failed = it.failed + 1,
            // Keep a bounded diagnostic sample even for a library with many
            // broken files, exactly like the desktop service.
            issues = if (it.issues.size < 100) it.issues + issue else it.issues,
            revision = it.revision + 1,
        )
    }
}

internal suspend fun <T> LibraryService.mutate(operation: suspend () -> T): T {
    val task = scope.async { operation() }
    mutation = task
    try {
        // A folder mutation accepted by the service survives cancellation
        // of the caller, matching the Swift mutate helper.
        return withContext(NonCancellable) { task.await() }
    } finally {
        if (mutation === task) mutation = null
    }
}
