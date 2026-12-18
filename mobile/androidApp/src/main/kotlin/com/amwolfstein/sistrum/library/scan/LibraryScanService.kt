package com.amwolfstein.sistrum.library.scan

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * User-visible foreground scan (`G-01`, `D-LIB-10`). Every admitted scan,
 * including the first add, a relink and a timer pass, runs here so it always
 * has progress and a cancel action. The service promotes immediately, then
 * follows the shared scanner snapshot until the run is finished or cancelled.
 */
internal class LibraryScanService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var observation: Job? = null

    /** Bumped by every start; an observer of an older start must not stop or publish for a newer one. */
    @Volatile private var generation = 0

    /**
     * Makes "is this still the newest start?" and the publish/stop that
     * follows one atomic step, also against onStartCommand, so a paused old
     * observer can never remove the notification a newer start installed.
     */
    private val lifecycle = Any()

    @Volatile private var pendingAdmission: Long? = null

    override fun onCreate() {
        super.onCreate()
        LibraryScanNotifications.ensureChannel(this)
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == ActionCancel) {
            // cancel() releases a reservation that the destroyed service will
            // never consume, so Busy cannot be stranded.
            (application as? LibraryRuntimeHost)?.libraryRuntime?.service?.cancel()
            stopSelf()
            return START_NOT_STICKY
        }
        val request = ForegroundScanIntent.decode(intent)
        if (request == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val initial =
            (application as? LibraryRuntimeHost)?.libraryRuntime?.service?.currentSnapshot()
                ?: LibrarySnapshot(busy = true, phase = LibraryPhase.Scanning)
        val mine =
            synchronized(lifecycle) {
                val next = ++generation
                pendingAdmission = request.admissionId
                startForeground(
                    LibraryScanNotifications.NotificationId,
                    LibraryScanNotifications.notification(this, initial),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
                next
            }
        observation?.cancel()
        observation =
            scope.launch {
                val runtime =
                    (application as? LibraryRuntimeHost)?.libraryRuntime ?: run {
                        stopSelf(startId)
                        return@launch
                    }
                val scanner =
                    runtime.awaitService() ?: run {
                        stopSelf(startId)
                        return@launch
                    }
                // Observe before starting the work so the first progress update is
                // never missed, then run the admitted operation under this owner.
                launch {
                    scanner.snapshot.collect { snapshot ->
                        deliver(snapshot, startId, mine)
                    }
                }
                try {
                    when (request) {
                        is ForegroundScanRequest.FullSync -> {
                            scanner.syncAdmitted(background = request.background, admission = request.admission)
                        }

                        is ForegroundScanRequest.AddFolder -> {
                            scanner.addFolderAdmitted(request.locator, request.admission)
                        }

                        is ForegroundScanRequest.RestoreAccess -> {
                            scanner.restoreAccessAdmitted(request.folder, request.locator, request.admission)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // The scanner reports the failure in its snapshot.
                } finally {
                    // A failed admission may have set a terminal snapshot before
                    // the observer was scheduled. Deliver that state and stop
                    // here instead of cancelling the observer first.
                    deliver(scanner.currentSnapshot(), startId, mine)
                }
            }
        return START_NOT_STICKY
    }

    private fun deliver(
        snapshot: LibrarySnapshot,
        startId: Int,
        mine: Int,
    ) {
        synchronized(lifecycle) {
            if (generation != mine) return
            publish(snapshot)
            stopIfTerminal(snapshot, startId, mine)
        }
    }

    private fun publish(snapshot: LibrarySnapshot) {
        try {
            startForeground(
                LibraryScanNotifications.NotificationId,
                LibraryScanNotifications.notification(this, snapshot),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (_: Exception) {
            // The service may already be stopping.
        }
    }

    private fun stopIfTerminal(
        snapshot: LibrarySnapshot,
        startId: Int,
        mine: Int,
    ) {
        if (snapshot.busy || snapshot.phase !in TerminalPhases) return
        // stopSelf(startId) is a no-op when Android already delivered a newer
        // start, and the generation check keeps a paused old observer from
        // removing the notification of the newer run.
        if (generation != mine) return
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) {
        (application as? LibraryRuntimeHost)?.libraryRuntime?.service?.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        // A reservation this service never consumed (destroyed before its
        // start ran) must not leave the scanner Busy for every later scan.
        pendingAdmission?.let {
            (application as? LibraryRuntimeHost)?.libraryRuntime?.service?.releaseUnconsumed(it)
        }
        observation?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ActionCancel = "com.amwolfstein.sistrum.action.CANCEL_LIBRARY_SCAN"

        private val TerminalPhases =
            setOf(
                LibraryPhase.Complete,
                LibraryPhase.Failed,
                LibraryPhase.Cancelled,
                LibraryPhase.Idle,
            )

        internal fun intent(
            context: Context,
            request: ForegroundScanRequest,
        ): Intent =
            ForegroundScanIntent.encode(
                Intent(context, LibraryScanService::class.java),
                request,
            )

        fun cancel(context: Context) {
            context.startService(
                Intent(context, LibraryScanService::class.java).setAction(ActionCancel),
            )
        }
    }
}
