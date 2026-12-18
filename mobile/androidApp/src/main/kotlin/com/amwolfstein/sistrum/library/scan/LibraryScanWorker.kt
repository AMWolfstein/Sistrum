package com.amwolfstein.sistrum.library.scan

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.amwolfstein.sistrum.SistrumApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Background half of `D-LIB-10` / `D-13`. The worker shares the app-scoped
 * [LibraryService], so it cannot start a second overlapping scan and still
 * obeys the same cancellation and per-file rules as the foreground service.
 *
 * The whole body is wrapped so a stop during `setForeground()` still cancels
 * the application-owned scan. The notification Cancel action reaches
 * [LibraryScanCancelReceiver] and cancels only the current run, leaving the
 * recurring WorkRequest in place. The next in-process interval starts only
 * after this run finishes.
 */
internal class LibraryScanWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val application = applicationContext as? SistrumApplication ?: return Result.failure()
        val scanner =
            application.libraryRuntime.awaitService()
                ?: return if (runAttemptCount < 3) Result.retry() else Result.failure()
        // A delayed fallback must not scan after the user chose Manual.
        if (scanner.currentSnapshot().settings.interval == "manual") return Result.success()
        var progress: Job? = null
        // Only the run that owns the scan may promote, publish progress or
        // touch the timer. A worker that lost the single-run lock leaves the
        // accepted run, its notification and its interval alone.
        val runId = scanner.reserveWorkerScan() ?: return Result.success()
        try {
            // Replace the 5s startup pass before it can fire on this cold wake.
            scanner.onWorkerWake()
            val cancel = LibraryScanNotifications.workerCancelIntent(applicationContext, runId)
            scanner.runWorkerScan(runId)
            coroutineScope {
                progress =
                    launch {
                        scanner.snapshot.collect { snapshot ->
                            try {
                                setForeground(
                                    LibraryScanNotifications.workerForegroundInfo(
                                        applicationContext,
                                        snapshot,
                                        cancel,
                                    ),
                                )
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                // A refused update must not stop the scan; the
                                // initial foreground attempt below reports the cause.
                            }
                        }
                    }
                try {
                    setForeground(
                        LibraryScanNotifications.workerForegroundInfo(
                            applicationContext,
                            scanner.currentSnapshot(),
                            cancel,
                        ),
                    )
                    scanner.waitForSync()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // If promotion is refused the scan still runs inside the
                    // worker's time box; cancellation still reaches it below.
                } finally {
                    // The collector never completes on its own; cancel it
                    // before coroutineScope waits for its children.
                    progress?.cancel()
                }
            }
        } finally {
            progress?.cancel()
            scanner.cancelWorkerScan(runId)
            run {
                // Wait for the cancellation to unwind before starting the next
                // interval. A worker that only joined someone else's scan must
                // not block its own stop on that unrelated run.
                withContext(NonCancellable) { runCatching { scanner.waitForSync() } }
            }
            scanner.onWorkerScanFinished()
        }
        return Result.success()
    }
}
