package com.amwolfstein.sistrum.library.scan

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration.Companion.seconds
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.LocalLibraryState

internal data class LibraryIssue(
    val path: String,
    val message: String,
    val reason: LibraryError? = null,
)

internal enum class LibraryPhase(val rawValue: String) {
    Idle("idle"),
    Scanning("scanning"),
    Importing("importing"),
    Splitting("splitting"),
    Removing("removing"),
    Indexing("indexing"),
    Complete("complete"),
    Cancelled("cancelled"),
    Failed("failed"),
}

internal data class LibrarySnapshot(
    val folders: List<WatchedFolder> = emptyList(),
    val settings: LibrarySettings = LibrarySettings(),
    val count: Int = 0,
    val pendingResync: Boolean = false,
    val busy: Boolean = false,
    val background: Boolean = false,
    val current: Int = 0,
    val total: Int = 0,
    val path: String = "",
    val phase: LibraryPhase = LibraryPhase.Idle,
    val failed: Int = 0,
    val issues: List<LibraryIssue> = emptyList(),
    val revision: Long = 0,
)

/** A persisted favorite flip, published only for explicit favorite changes. */
internal data class FavoriteChange(val trackID: String, val isFavorite: Boolean)

/**
 * Port of desktop `LibraryService`.
 *
 * One run at a time: every entry point reserves [LibrarySnapshot.busy] with a
 * compare-and-set before any work, so a second sync is rejected instead of
 * queued. Folder mutations survive cancellation of the caller that requested
 * them, exactly like the Swift `mutate` helper, while [cancel] only stops the
 * active scan and never deletes existing tracks.
 */
internal class LibraryService(
    private val repository: LocalLibraryRepository,
    private val files: LibraryFiles,
    private val extractor: MetadataExtractor,
    private val artwork: ArtworkCache,
    private val identity: (String) -> String = Md5LibraryIdentity::id,
    private val clock: LibraryClock = SystemLibraryClock,
    private val scheduling: ScanScheduling = ScanScheduling.None,
    private val foregroundOwner: ForegroundScanOwner = ForegroundScanOwner.Direct,
    workers: Int = 8,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val scanDispatcher: CoroutineDispatcher? = null,
    private val onChanged: suspend () -> Unit = {},
    private val onTracksDeleted: suspend (Set<String>) -> Unit = {},
    private val onFavoriteChanged: suspend (FavoriteChange) -> Unit = {},
    private val editRegistry: com.amwolfstein.sistrum.library.metadata.MetadataEditRegistry =
        com.amwolfstein.sistrum.library.metadata.MetadataEditRegistry(),
) {
    private val workers = maxOf(1, minOf(workers, 8))
    private val _snapshot = MutableStateFlow(LibrarySnapshot())
    private val _favoriteChanges = MutableSharedFlow<FavoriteChange>(extraBufferCapacity = 64)
    private val busy = AtomicBoolean(false)
    private var state: LocalLibraryState? = null
    private var scheduler: Job? = null
    private var mutation: Job? = null
    @Volatile private var stopped = false
    private val admissionLock = Any()
    private val relinkOutcomes = java.util.concurrent.ConcurrentHashMap<Long, CompletableDeferred<Unit>>()
    private var admissionCounter = 0L
    private val completedAdmission = MutableStateFlow(0L)
    private var admission: Admission? = null

    private enum class ScanOwner { User, Scheduler, Worker }
    private enum class SchedulerStart { Startup, Immediate, AfterWorkerScan }

    /**
     * One reserved run. A request keeps its [id] until the admitted operation
     * consumes it, so a Cancel that arrives before consumption can release the
     * Busy reservation without releasing a newer run.
     */
    private class Admission(val id: Long, val owner: ScanOwner, val scan: Boolean) {
        var cancelled = false
        var workStarted = false
        var job: Job? = null
    }

    val snapshot: StateFlow<LibrarySnapshot> = _snapshot.asStateFlow()

    fun updates(): StateFlow<LibrarySnapshot> = snapshot

    fun favoriteChanges(): SharedFlow<FavoriteChange> = _favoriteChanges.asSharedFlow()

    val favoriteSubscriberCount: Int get() = _favoriteChanges.subscriptionCount.value

    fun currentSnapshot(): LibrarySnapshot = _snapshot.value

    suspend fun start() {
        stopped = false
        refresh()
        rebuildSearchIndexIfEmpty()
        applyScheduling(_snapshot.value.settings)
        if (scheduler == null) schedule(SchedulerStart.Startup)
    }

    suspend fun shutdown() {
        stopped = true
        val activeJob = synchronized(admissionLock) { admission?.job }
        scheduler?.cancel()
        activeJob?.cancel()
        mutation?.cancel()
        scheduler?.join()
        activeJob?.join()
        mutation?.join()
        scheduler = null
        mutation = null
        busy.set(false)
        synchronized(admissionLock) { admission = null }
        // An owned, awaited task can read committed state even though the run
        // was cancelled; the same applies here before the scope is dropped.
        withContext(NonCancellable) {
            runCatching { refresh() }
        }
        scope.cancel()
    }

    fun cancel() {
        cancelAdmission(workerOnly = false)
    }

    /**
     * Cancels the scan of one WorkManager run. The id comes from
     * [reserveWorkerScan], so a stopped fallback worker or a stale
     * notification can never cancel another run's scan.
     */
    fun cancelWorkerScan(runId: Long) {
        cancelAdmission(workerOnly = true, onlyId = runId)
    }

    /**
     * Releases a reservation whose foreground start was destroyed before it
     * consumed it. A reservation that already started its work is left to
     * its own cancellation path.
     */
    fun releaseUnconsumed(id: Long) {
        val release = synchronized(admissionLock) {
            val active = admission ?: return
            if (active.id != id || active.workStarted || active.job != null) return
            active.cancelled = true
            true
        }
        if (release) failBusy(LibraryPhase.Cancelled)
    }

    private fun cancelAdmission(workerOnly: Boolean, onlyId: Long? = null) {
        var release = false
        val job = synchronized(admissionLock) {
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

    /**
     * A WorkManager wake replaces the in-process startup pass. No interval is
     * scheduled here: the worker calls [onWorkerScanFinished] after its run so
     * the next in-process scan waits the full period after completion, like
     * the pinned Swift scheduler.
     */
    fun onWorkerWake() {
        if (!stopped) scheduler?.cancel()
    }

    /** Schedules the next periodic pass after a worker-owned run has finished. */
    fun onWorkerScanFinished() {
        if (!stopped) schedule(SchedulerStart.AfterWorkerScan)
    }

    /**
     * Reserves the single-run lock for a worker. Returns the run id, or null
     * when another run owns the lock; the worker then only joins that run.
     */
    fun reserveWorkerScan(): Long? {
        if (stopped) return null
        return begin(background = true, phase = LibraryPhase.Scanning, owner = ScanOwner.Worker)
    }

    /** Runs the scan reserved by [reserveWorkerScan]. */
    suspend fun runWorkerScan(runId: Long) {
        syncNow(background = true, admitted = true, admission = runId)
    }

    suspend fun waitForSync() {
        synchronized(admissionLock) { admission?.job }?.join()
    }

    suspend fun addFolder(locator: String) {
        val id = begin(false, LibraryPhase.Scanning, ScanOwner.User)
            ?: throw LibraryException(LibraryError.Busy)
        if (foregroundOwner.ownsScans) {
            try {
                foregroundOwner.request(ForegroundScanRequest.AddFolder(locator, id))
            } catch (error: Throwable) {
                failIfCurrent(id, LibraryPhase.Failed)
                throw error
            }
            return
        }
        addFolderNow(locator, id)
    }

    /** Runs an add already reserved by [addFolder] and started by the foreground service. */
    internal suspend fun addFolderAdmitted(locator: String, admission: Long) {
        addFolderNow(locator, admission)
    }

    private suspend fun addFolderNow(locator: String, id: Long) {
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
                    val children = current.folders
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

    suspend fun restoreAccess(folder: WatchedFolder, locator: String) {
        val id = begin(false, LibraryPhase.Scanning, ScanOwner.User)
            ?: throw LibraryException(LibraryError.Busy)
        if (foregroundOwner.ownsScans) {
            // Like the pinned Swift relink, the call completes only once the
            // selection is validated and the bookmark is written, or rethrows
            // the rejection. The foreground service runs the work later.
            val outcome = CompletableDeferred<Unit>()
            relinkOutcomes[id] = outcome
            try {
                try {
                    foregroundOwner.request(ForegroundScanRequest.RestoreAccess(folder, locator, id))
                } catch (error: Throwable) {
                    failIfCurrent(id, LibraryPhase.Failed)
                    throw error
                }
                outcome.await()
            } finally {
                relinkOutcomes.remove(id)
            }
            return
        }
        restoreAccessNow(folder, locator, id)
    }

    /** Runs a relink already reserved by [restoreAccess] and started by the foreground service. */
    internal suspend fun restoreAccessAdmitted(folder: WatchedFolder, locator: String, admission: Long) {
        restoreAccessNow(folder, locator, admission)
    }

    private suspend fun restoreAccessNow(folder: WatchedFolder, locator: String, id: Long) {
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

    suspend fun removeFolder(folder: WatchedFolder) {
        if (begin(false, LibraryPhase.Removing, ScanOwner.User, scan = false) == null) {
            throw LibraryException(LibraryError.Busy)
        }
        try {
            mutate {
                try {
                    val deleted = repository.removeFolder(folder)
                    notifyTracksDeleted(deleted)
                    onChanged()
                    artwork.cleanup { repository.artworkKeys() }
                    refresh()
                    setPhase(LibraryPhase.Complete)
                } catch (error: Throwable) {
                    // A cache-cleanup failure must still publish the committed
                    // folder deletion.
                    withContext(NonCancellable) { runCatching { refresh() } }
                    setPhase(LibraryPhase.Failed)
                    throw error
                }
            }
        } catch (cancelled: CancellationException) {
            failBusy(LibraryPhase.Cancelled)
            throw cancelled
        } catch (error: Throwable) {
            failBusy(LibraryPhase.Failed)
            throw error
        } finally {
            finishBusy()
        }
    }

    suspend fun saveSettings(settings: LibrarySettings) {
        settings.validate()
        val oldInterval = _snapshot.value.settings.interval
        if (stopped || !busy.compareAndSet(false, true)) {
            throw LibraryException(LibraryError.Busy)
        }
        synchronized(admissionLock) {
            admission = Admission(++admissionCounter, ScanOwner.User, scan = false).apply {
                workStarted = true
            }
        }
        _snapshot.update {
            it.copy(busy = true, background = false, phase = LibraryPhase.Idle, revision = it.revision + 1)
        }
        var reschedule = false
        try {
            mutate {
                repository.saveSettings(settings)
                refresh()
            }
            applyScheduling(settings)
            // The new scheduler must see busy=false, like the serialized Swift
            // actor after its defer; otherwise its immediate launch sync is
            // rejected as busy and never runs.
            reschedule = oldInterval != settings.interval && !stopped
        } catch (cancelled: CancellationException) {
            setPhase(LibraryPhase.Cancelled)
            throw cancelled
        } finally {
            finishBusy()
        }
        if (reschedule) schedule(SchedulerStart.Immediate)
    }

    /** Test seam: pauses inside the optimize job before it touches the index. */
    internal var optimizeStartGate: CompletableDeferred<Unit>? = null

    /** Test seam: runs after admission and before the job is registered. */
    internal var beforeOptimizeRegistration: (() -> Unit)? = null

    /**
     * Desktop `optimizeSearch`: a cancellable foreground rebuild with the
     * Indexing phase, or a background rebuild used after the V007 upgrade.
     * The job is registered under the admission lock before it starts, so a
     * Cancel either releases the reservation immediately or cancels the job.
     */
    suspend fun optimizeSearch(background: Boolean = false) {
        val owner = if (background) ScanOwner.Scheduler else ScanOwner.User
        val id = begin(background, LibraryPhase.Indexing, owner, scan = false) ?: return
        beforeOptimizeRegistration?.invoke()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                optimizeStartGate?.await()
                currentCoroutineContext().ensureActive()
                repository.rebuildSearchIndex()
                setPhase(LibraryPhase.Complete)
            } catch (cancelled: CancellationException) {
                setPhase(LibraryPhase.Cancelled)
                throw cancelled
            } catch (error: Throwable) {
                report(error, "")
                setPhase(LibraryPhase.Failed)
            }
        }
        try {
            claimAdmission(id, job)
        } catch (_: CancellationException) {
            job.cancel()
            return
        }
        job.invokeOnCompletion { cause ->
            if (cause == null) {
                finishBusy(id)
            } else {
                failIfCurrent(id, if (cause is CancellationException) LibraryPhase.Cancelled else LibraryPhase.Failed)
            }
        }
        if (!job.start()) {
            synchronized(admissionLock) {
                if (admission?.id == id && admission?.job === job) admission?.job = null
            }
        }
    }

    /**
     * Startup check from desktop `rebuildSearchIndexIfEmpty`, expressed as an
     * explicit marker: an upgrade, a playlists-only library, a partial index
     * and a failed first run all stay incomplete until a rebuild commits.
     */
    suspend fun rebuildSearchIndexIfEmpty() {
        val complete = runCatching { repository.isSearchIndexInitialized() }.getOrElse {
            report(it, "")
            return
        }
        if (complete) return
        optimizeSearch(background = true)
    }

    suspend fun sync(background: Boolean = false) {        if (foregroundOwner.ownsScans) {
            val id = begin(background, LibraryPhase.Scanning, if (background) ScanOwner.Scheduler else ScanOwner.User)
                ?: return
            try {
                if (!foregroundOwner.request(ForegroundScanRequest.FullSync(id, background))) {
                    // The owner handed the scan to its background fallback.
                    failIfCurrent(id, LibraryPhase.Cancelled)
                }
            } catch (error: Throwable) {
                report(error, "")
                failIfCurrent(id, LibraryPhase.Failed)
            }
            return
        }
        val owner = if (background) ScanOwner.Scheduler else ScanOwner.User
        val id = begin(background, LibraryPhase.Scanning, owner) ?: return
        syncNow(background, admitted = true, admission = id)
    }

    /**
     * One timer pass. Returns false when the foreground owner refused and
     * handed the scan to the WorkManager fallback, which schedules the next
     * pass itself after it finishes. Otherwise the pass has completed when
     * this returns, so the interval always counts from completion.
     */
    private suspend fun timerPass(): Boolean {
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
        val accepted = try {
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

    /** Runs a full sync already reserved by [sync] and started by the foreground service. */
    internal suspend fun syncAdmitted(background: Boolean, admission: Long) {
        syncNow(background, admitted = true, admission = admission)
    }

    private suspend fun syncNow(background: Boolean, admitted: Boolean, admission: Long) {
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
            val folders = repository.folderGrants().map {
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

    suspend fun toggleFavorite(id: String): Boolean = updateFavorite(id, null)

    suspend fun addFavorites(ids: List<String>) {
        for (id in ids) {
            currentCoroutineContext().ensureActive()
            updateFavorite(id, true)
        }
    }

    suspend fun updateFavorite(id: String, setTo: Boolean?): Boolean {
        val favorite = repository.updateFavorite(id, setTo)
        val change = FavoriteChange(id, favorite)
        _favoriteChanges.emit(change)
        onFavoriteChanged(change)
        return favorite
    }

    /**
     * Desktop `resolvePlaylistEntries`: keep file order, import a file under a
     * watched folder that the scanner has not seen yet, and skip every entry
     * that does not resolve. Callers create the playlist only after this
     * returns, so a cancelled import leaves no playlist and no membership.
     */
    suspend fun resolvePlaylistEntries(entries: List<com.amwolfstein.sistrum.library.playlists.M3U8Entry>): List<String> {
        if (entries.isEmpty()) return emptyList()
        val id = begin(false, LibraryPhase.Importing, ScanOwner.User, scan = false)
            ?: throw LibraryException(LibraryError.Busy)
        var inserted = false
        var released = false
        try {
            // The work runs as the admission's job, so a Cancel stops this job
            // and the admission stays owned until it has really exited.
            val resolved = coroutineScope {
                claimAdmission(id, currentCoroutineContext()[Job]!!)
                val state = repository.state()
                val folders = repository.folderGrants().map { AccessibleFolder(it.id, it.path, it.bookmark) }
                val settings = state.settings
                val importer = MetadataImporter(
                    artwork = artwork,
                    extractor = extractor,
                    reportArtworkError = { file, error -> report(error, file.path) },
                )
                val ids = mutableListOf<String>()
                for (entry in entries) {
                    if (admissionCancelled(id)) throw CancellationException("Playlist import cancelled")
                    currentCoroutineContext().ensureActive()
                    val folder = folders.firstOrNull { LibraryPolicy.contains(it.path, entry.path) } ?: continue
                    val file = try {
                        files.audioFile(folder, entry.path)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        report(error, entry.path)
                        null
                    } ?: continue
                    val existing = repository.trackID(file.path)
                    if (existing != null) {
                        ids += existing
                        continue
                    }
                    try {
                        files.withAccess(folder) {
                            val metadata = files.open(file) { importer.read(it) }
                            var track = metadata.track
                            val album = metadata.album
                            if (track.title.isEmpty() && entry.title.isNotEmpty()) {
                                track = track.copy(
                                    title = entry.title,
                                    sortTitle = track.sortTitle.ifEmpty { LibraryPolicy.sort(entry.title) },
                                )
                            }
                            if (track.rawArtistNames.isEmpty() && entry.artist.isNotEmpty()) {
                                track = track.copy(rawArtistNames = entry.artist)
                            }
                            currentCoroutineContext().ensureActive()
                            val value = LibraryPolicy.build(
                                metadata.copy(track = track, album = album),
                                settings,
                                identity,
                            )
                            currentCoroutineContext().ensureActive()
                            repository.persist(value)
                            ids += value.track.id
                            inserted = true
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        report(error, entry.path)
                    }
                }
                currentCoroutineContext().ensureActive()
                if (inserted) {
                    refresh()
                    onChanged()
                }
                ids
            }
            // A Cancel that lands after the last suspension must still stop the
            // caller before it creates the playlist, so check and release at once.
            synchronized(admissionLock) {
                if (admissionCancelled(id)) throw CancellationException("Playlist import cancelled")
                setPhase(LibraryPhase.Complete)
                finishBusy(id)
                released = true
            }
            return resolved
        } catch (cancelled: CancellationException) {
            if (ownsAdmission(id)) setPhase(LibraryPhase.Cancelled)
            if (inserted) {
                withContext(NonCancellable) {
                    runCatching { refresh() }
                    runCatching { onChanged() }
                }
            }
            throw cancelled
        } catch (error: Throwable) {
            report(error, "")
            setPhase(LibraryPhase.Failed)
            throw error
        } finally {
            if (!released) finishBusy(id)
        }
    }

    /** Favorites already persisted elsewhere (mobile reconciliation) reach the same observers. */
    suspend fun favoritesChangedExternally(changes: List<FavoriteChange>) {
        for (change in changes) {
            _favoriteChanges.emit(change)
            onFavoriteChanged(change)
        }
    }

    private suspend fun run(folders: List<AccessibleFolder>, fullSync: Boolean) {
        val settings = _snapshot.value.settings
        val priorCount = _snapshot.value.count
        val force = (state?.metadataVersion ?: 0) < MetadataVersion
        try {
            for (original in folders) {
                currentCoroutineContext().ensureActive()
                try {
                    var folder = original
                    files.refreshedBookmark(folder)?.let { bookmark ->
                        repository.updateBookmark(folder.id, bookmark)
                        folder = folder.copy(bookmark = bookmark)
                    }
                    val selected = folder
                    files.withAccess(selected) {
                        scanFolder(selected, settings, force)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    report(error, original.path)
                }
            }
            currentCoroutineContext().ensureActive()
            if (fullSync && state?.appliedSignature != settings.signature()) {
                setPhase(LibraryPhase.Splitting)
                val tracks = repository.tracks(root = null)
                _snapshot.update {
                    it.copy(total = tracks.size, current = 0, revision = it.revision + 1)
                }
                for (metadata in tracks) {
                    currentCoroutineContext().ensureActive()
                    repository.persist(LibraryPolicy.build(metadata, settings, identity))
                    _snapshot.update { snapshot ->
                        val current = snapshot.current + 1
                        snapshot.copy(
                            current = current,
                            path = metadata.track.path,
                            revision = if (current % 32 == 0) snapshot.revision + 1 else snapshot.revision,
                        )
                    }
                }
                repository.applySyncState(signature = settings.signature(), metadataVersion = null)
            }
            if (_snapshot.value.failed == 0) {
                repository.applySyncState(
                    signature = if (priorCount == 0) settings.signature() else null,
                    metadataVersion = if (fullSync) MetadataVersion else null,
                )
            }
            currentCoroutineContext().ensureActive()
            artwork.cleanup { repository.artworkKeys() }
            onChanged()
            refresh()
            setPhase(LibraryPhase.Complete)
        } catch (cancelled: CancellationException) {
            setPhase(LibraryPhase.Cancelled)
            withContext(NonCancellable) { runCatching { refresh() } }
        } catch (error: Throwable) {
            report(error, _snapshot.value.path)
            setPhase(LibraryPhase.Failed)
        } finally {
            finishBusy()
        }
    }

    private sealed interface Parsed {
        data class Metadata(val value: MetadataRead, val epoch: Long) : Parsed
        data class Failure(val path: String, val message: String) : Parsed
    }

    private suspend fun scanFolder(folder: AccessibleFolder, settings: LibrarySettings, force: Boolean) {
        setPhase(LibraryPhase.Scanning)
        _snapshot.update { it.copy(path = folder.path, revision = it.revision + 1) }
        val scan = files.scan(folder)
        currentCoroutineContext().ensureActive()
        val stamps = repository.trackStamps(folder.path).associateBy { it.path }
        // An empty listing the provider could not prove (SAF turns a failed
        // listFiles() into an empty cursor) cannot authorize deletion of the
        // tracks it might hide. Verified siblings still import and reconcile,
        // so moving the last song out of an old album does not freeze the
        // whole root. Only the deletion of tracks under an ambiguous directory
        // is withheld, and the metadata version is not advanced while any
        // ambiguity remains.
        val protectedDirectories = scan.unverifiedDirectories.filterTo(sortedSetOf()) { directory ->
            stamps.values.any { track -> LibraryPolicy.contains(directory, track.path) }
        }
        protectedDirectories.forEach { directory ->
            report(LibraryIssue(directory, "Empty listing of $directory could not be verified"))
        }
        val pending = scan.files.filter { file ->
            if (force) return@filter true
            val track = stamps[file.path] ?: return@filter true
            track.fileSize != file.size || track.mtime != file.mtime
        }
        _snapshot.update {
            it.copy(
                total = scan.files.size,
                current = scan.files.size - pending.size,
                phase = LibraryPhase.Importing,
                revision = it.revision + 1,
            )
        }

        val importer = MetadataImporter(
            artwork = artwork,
            extractor = extractor,
            reportArtworkError = { file, error -> report(error, file.path) },
        )
        val pendingReads = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        fun releaseRead(path: String) {
            if (pendingReads.remove(path)) editRegistry.endRead(path)
        }
        try {
        coroutineScope {
            val queue = Channel<ScanFile>(capacity = workers)
            val results = Channel<Parsed>(capacity = workers)
            val workersJob = launch(start = CoroutineStart.DEFAULT) {
                coroutineScope {
                    repeat(this@LibraryService.workers) {
                        launch {
                            for (file in queue) {
                                val epoch = editRegistry.beginRead(file.path)
                                pendingReads += file.path
                                val parsed = try {
                                    Parsed.Metadata(files.open(file) { importer.read(it) }, epoch)
                                } catch (cancelled: CancellationException) {
                                    releaseRead(file.path)
                                    throw cancelled
                                } catch (error: Throwable) {
                                    releaseRead(file.path)
                                    Parsed.Failure(
                                        file.path,
                                        error.message?.takeIf { it.isNotBlank() }
                                            ?: error::class.java.simpleName,
                                    )
                                }
                                try {
                                    results.send(parsed)
                                } catch (cancelled: CancellationException) {
                                    releaseRead(file.path)
                                    throw cancelled
                                }
                            }
                        }
                    }
                }
                results.close()
            }
            val producerJob = launch {
                try {
                    for (file in pending) queue.send(file)
                } catch (_: ClosedSendChannelException) {
                    // A cancelled worker closed the queue; cancellation is
                    // handled by the enclosing scope.
                } finally {
                    queue.close()
                }
            }
            for (parsed in results) {
                currentCoroutineContext().ensureActive()
                when (parsed) {
                    is Parsed.Failure -> {
                        _snapshot.update { it.copy(path = parsed.path, revision = it.revision + 1) }
                        report(LibraryIssue(parsed.path, parsed.message))
                    }
                    is Parsed.Metadata -> {
                        val metadata = parsed.value
                        val path = metadata.track.path
                        _snapshot.update { it.copy(path = path, revision = it.revision + 1) }
                        var publishOwned = false
                        try {
                            currentCoroutineContext().ensureActive()
                            publishOwned = true
                            // The epoch check and the database write share one critical section,
                            // so a read taken before an edit can never commit after that edit.
                            editRegistry.publish(
                                path,
                                parsed.epoch,
                            ) {
                                repository.persist(LibraryPolicy.build(metadata, settings, identity))
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Throwable) {
                            report(error, path)
                        } finally {
                            if (publishOwned) {
                                // publish() always ends the read in its own finally.
                                pendingReads.remove(path)
                            } else {
                                releaseRead(path)
                            }
                        }
                    }
                }
                _snapshot.update { snapshot ->
                    val current = snapshot.current + 1
                    snapshot.copy(
                        current = current,
                        revision = if (current % 16 == 0 || current == snapshot.total) {
                            snapshot.revision + 1
                        } else {
                            snapshot.revision
                        },
                    )
                }
            }
            producerJob.join()
            workersJob.join()
        }
        } finally {
            // A cancelled scan may abandon parsed results before publish; release
            // their active-read reservations so idle paths can still be evicted.
            pendingReads.toList().forEach(::releaseRead)
        }

        currentCoroutineContext().ensureActive()
        for (directory in scan.imageDirectories) {
            try {
                val data = files.artistImage(folder, directory) ?: continue
                val key = artwork.save(data)
                repository.setLocalArtwork(key, directory)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                report(error, directory)
            }
        }
        currentCoroutineContext().ensureActive()
        val deleted = repository.reconcile(
            root = folder.path,
            found = scan.files.map { it.path }.toSet(),
            protectedDirectories = protectedDirectories,
        )
        notifyTracksDeleted(deleted)
        refresh()
    }

    private suspend fun notifyTracksDeleted(ids: Set<String>) {
        if (ids.isEmpty()) return
        // The deletion is already committed, even if the scan was just cancelled.
        withContext(NonCancellable) { onTracksDeleted(ids) }
    }

    private fun schedule(start: SchedulerStart) {
        scheduler?.cancel()
        scheduler = scope.launch {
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
                    SchedulerStart.Immediate -> Unit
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

    /** A metadata edit changed the database without a folder scan. */
    internal suspend fun notifyExternalEdit() {
        refresh()
    }

    private suspend fun refresh() {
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
    private suspend fun discardRejected(selected: AccessibleFolder) {
        withContext(NonCancellable) {
            runCatching {
                val owned = repository.folderGrants().map { AccessibleFolder(it.id, it.path, it.bookmark) }
                files.discard(selected, owned)
            }
        }
    }

    private fun admissionCancelled(id: Long): Boolean = synchronized(admissionLock) {
        admission?.let { it.id == id && it.cancelled } ?: true
    }

    private fun markWorkStarted(id: Long): Boolean = synchronized(admissionLock) {
        val active = admission ?: return@synchronized false
        if (active.id != id || active.cancelled) return@synchronized false
        active.workStarted = true
        true
    }

    private fun begin(
        background: Boolean,
        phase: LibraryPhase,
        owner: ScanOwner,
        scan: Boolean = true,
    ): Long? {
        if (stopped || !busy.compareAndSet(false, true)) return null
        val id = synchronized(admissionLock) {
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
    private fun startScan(
        id: Long,
        gate: CompletableDeferred<List<AccessibleFolder>>,
        fullSync: Boolean,
    ): Boolean {
        val scanJob = synchronized(admissionLock) {
            val active = admission
            if (active == null || active.id != id || active.cancelled) return false
            val job = scope.launch(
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

    private fun onScanCompleted(id: Long, cause: Throwable?) {
        val release = synchronized(admissionLock) {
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

    private fun failIfCurrent(id: Long, phase: LibraryPhase) {
        val current = synchronized(admissionLock) { admission?.id == id }
        if (current) failBusy(phase)
    }

    private fun claimAdmission(id: Long, job: Job) = synchronized(admissionLock) {
        val active = admission?.takeIf { it.id == id && !it.cancelled }
            ?: throw CancellationException("Playlist import cancelled")
        active.job = job
        active.workStarted = true
    }

    private fun ownsAdmission(id: Long): Boolean = synchronized(admissionLock) { admission?.id == id }

    /** Releases only the caller's own run, never a later one. */
    private fun finishBusy(id: Long) = synchronized(admissionLock) {
        if (admission?.id == id) finishBusy()
    }

    private fun finishBusy() {
        synchronized(admissionLock) { markCompleted(); admission = null }
        busy.set(false)
        _snapshot.update { it.copy(busy = false, revision = it.revision + 1) }
    }

    private fun markCompleted() {
        admission?.let {
            completedAdmission.value = maxOf(completedAdmission.value, it.id)
            // A relink released before it wrote the bookmark never hangs its caller.
            relinkOutcomes[it.id]?.completeExceptionally(LibraryException(LibraryError.UnavailableFolder))
        }
    }

    private fun failBusy(phase: LibraryPhase) {
        synchronized(admissionLock) { markCompleted(); admission = null }
        busy.set(false)
        _snapshot.update { it.copy(busy = false, phase = phase, revision = it.revision + 1) }
    }

    private fun setPhase(phase: LibraryPhase) {
        _snapshot.update { it.copy(phase = phase, revision = it.revision + 1) }
    }

    private fun applyScheduling(settings: LibrarySettings) {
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

    private fun report(error: Throwable, path: String) {
        report(LibraryIssue(path, error.message?.takeIf { it.isNotBlank() } ?: error::class.java.simpleName))
    }

    private fun report(issue: LibraryIssue) {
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

    private suspend fun <T> mutate(operation: suspend () -> T): T {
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

    private companion object {
        const val MetadataVersion = 1
    }
}
