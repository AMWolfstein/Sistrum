package com.amwolfstein.sistrum.library.analysis

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.scan.LibraryRuntimeHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException
import com.amwolfstein.sistrum.logging.SistrumLog as Log

/**
 * Android platform form of desktop background analysis (REFERENCE "Long
 * analysis and scans"): while the service reports `Analyzing`, a foreground
 * service shows the same progress values and a Cancel action. Cancel stops
 * the current pass only ([AnalysisService.cancelRun]); settings and results
 * are unchanged and pending tracks stay pending.
 *
 * [owner] is an admission gate, not a request: [AnalysisForegroundOwner.acquire]
 * suspends until [LibraryAnalysisService] has actually called
 * `startForeground`. A start request that Android accepts but the service
 * cannot promote must not let workers run without progress and Cancel.
 */
internal object AnalysisForeground {
    const val ChannelId = "library_analysis"
    const val NotificationId = 0x11C0
    private const val Tag = "SistrumAnalysis"
    private const val AdmissionTimeoutMs = 10_000L

    @Volatile internal var latest: AnalysisProgress = AnalysisProgress()
        private set

    private const val ExtraRequest = "com.amwolfstein.sistrum.extra.ANALYSIS_REQUEST"

    // Start requests and service instances overlap: stopping one pass and
    // starting the next runs before the old instance is destroyed on the main
    // thread. Every admission has an id, and an instance ends only its own.
    private class Request(
        val id: Long,
        val result: CompletableDeferred<Boolean> = CompletableDeferred(),
    )

    private var lastRequest = 0L
    private var pending: Request? = null
    private var current = 0L

    /** Admission gate used before analysis starts a long pass. */
    fun owner(context: Context): AnalysisForegroundOwner {
        val appContext = context.applicationContext
        return object : AnalysisForegroundOwner {
            override suspend fun acquire(progress: AnalysisProgress): Boolean {
                latest = progress
                val request = begin()
                return try {
                    appContext.startForegroundService(
                        Intent(appContext, LibraryAnalysisService::class.java).putExtra(ExtraRequest, request.id),
                    )
                    withTimeoutOrNull(AdmissionTimeoutMs) { request.result.await() } ?: false
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(Tag, "Analysis foreground start refused", error)
                    false
                } finally {
                    // A start that is still queued must not be stopped from
                    // here: Android requires it to reach startForeground first.
                    // The service sees the abandoned id and stops itself.
                    abandon(request)
                }
            }

            override fun update(progress: AnalysisProgress) {
                latest = progress
                if (isRunning()) LibraryAnalysisService.update(appContext)
            }

            override fun release() {
                if (end()) appContext.stopService(Intent(appContext, LibraryAnalysisService::class.java))
            }
        }
    }

    internal fun requestId(intent: Intent?): Long = intent?.getLongExtra(ExtraRequest, 0L) ?: 0L

    @Synchronized
    private fun begin(): Request {
        pending?.result?.complete(false)
        current = 0L
        return Request(++lastRequest).also { pending = it }
    }

    @Synchronized
    private fun abandon(request: Request) {
        if (pending === request) pending = null
    }

    @Synchronized
    private fun isRunning(): Boolean = current != 0L

    /** Ends ownership; false while a start is queued and must not be stopped from outside. */
    @Synchronized
    private fun end(): Boolean {
        current = 0L
        val queued = pending ?: return true
        pending = null
        queued.result.complete(false)
        return false
    }

    /** Called by the service only after `startForeground` returned. False if nobody waits for [id]. */
    @Synchronized
    internal fun admitted(id: Long): Boolean {
        val request = pending
        if (id == 0L || request == null || request.id != id) return id != 0L && current == id
        pending = null
        current = id
        request.result.complete(true)
        return true
    }

    @Synchronized
    internal fun refused(id: Long) {
        val request = pending?.takeIf { it.id == id } ?: return
        pending = null
        request.result.complete(false)
    }

    /** The instance that was admitted for [id] is gone. A newer request is not affected. */
    @Synchronized
    internal fun stopped(id: Long) {
        if (current == id) current = 0L
    }

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel =
            NotificationChannel(
                ChannelId,
                context.getString(R.string.library_analysis_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { setShowBadge(false) }
        manager.createNotificationChannel(channel)
    }

    fun notification(
        context: Context,
        progress: AnalysisProgress,
    ): Notification {
        ensureChannel(context)
        val cancel =
            PendingIntent.getService(
                context,
                3,
                Intent(context, LibraryAnalysisService::class.java).setAction(LibraryAnalysisService.ActionCancel),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val analyzing = progress.state == AnalysisProgress.State.Analyzing
        return NotificationCompat
            .Builder(context, ChannelId)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(context.getString(R.string.library_analysis_notification_title))
            .setContentText(
                context.getString(
                    R.string.library_analysis_analyzed,
                    progress.libraryDone,
                    progress.libraryTotal,
                    formattedAnalysisPercent(progress, java.util.Locale.getDefault()),
                ),
            ).setOngoing(analyzing)
            .setOnlyAlertOnce(true)
            .setProgress(
                progress.libraryTotal.coerceAtLeast(0),
                progress.libraryDone.coerceIn(0, progress.libraryTotal.coerceAtLeast(0)),
                progress.libraryTotal <= 0,
            ).apply {
                if (analyzing) addAction(0, context.getString(R.string.library_analysis_notification_cancel), cancel)
            }.build()
    }
}

/** Desktop `LibraryAnalysisSection`: `done * 100 / total` with integer division. */
internal fun analysisPercent(progress: AnalysisProgress): Int =
    if (progress.libraryTotal > 0) progress.libraryDone * 100 / progress.libraryTotal else 0

/** Desktop `.percent.scale(1).precision(.fractionLength(0))` for the current locale. */
internal fun formattedAnalysisPercent(
    progress: AnalysisProgress,
    locale: java.util.Locale,
): String =
    java.text.NumberFormat
        .getPercentInstance(locale)
        .apply { maximumFractionDigits = 0 }
        .format(analysisPercent(progress) / 100.0)

internal class LibraryAnalysisService : Service() {
    private var request = 0L
    private var cancelJob: Job? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val progress = AnalysisForeground.latest
        val starting = AnalysisForeground.requestId(intent)
        when (intent?.action) {
            ActionCancel -> {
                cancelRun()
                stop(startId)
                return START_NOT_STICKY
            }

            ActionUpdate -> {
                if (progress.state != AnalysisProgress.State.Analyzing) {
                    stop(startId)
                    return START_NOT_STICKY
                }
            }
        }
        try {
            startForeground(
                AnalysisForeground.NotificationId,
                AnalysisForeground.notification(this, progress),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
            // Ownership is real from here. Workers are admitted only after this
            // handshake, never because Android accepted the start request.
            if (starting != 0L) {
                if (AnalysisForeground.admitted(starting)) request = starting else stop(startId)
            }
        } catch (error: Exception) {
            Log.w("SistrumAnalysis", "Analysis foreground promotion failed", error)
            AnalysisForeground.refused(starting)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun cancelRun() {
        val analysis = (application as? LibraryRuntimeHost)?.libraryRuntime?.analysis ?: return
        cancelJob = analysis.requestCancelRun()
    }

    /** `stopSelf(startId)` keeps the service for a newer start that is still queued. */
    private fun stop(startId: Int) {
        AnalysisForeground.stopped(request)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    /** Data-sync foreground services have a time limit; respect it on both callbacks. */
    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) {
        cancelRun()
        stop(startId)
    }

    override fun onTimeout(startId: Int) {
        cancelRun()
        stop(startId)
    }

    override fun onDestroy() {
        AnalysisForeground.stopped(request)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ActionCancel = "com.amwolfstein.sistrum.action.CANCEL_LIBRARY_ANALYSIS"
        const val ActionUpdate = "com.amwolfstein.sistrum.action.UPDATE_LIBRARY_ANALYSIS"

        fun update(context: Context) {
            try {
                context.startService(Intent(context, LibraryAnalysisService::class.java).setAction(ActionUpdate))
            } catch (_: Exception) {
                // Not running and not allowed to start from the background.
            }
        }
    }
}
