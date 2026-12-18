package com.amwolfstein.sistrum.library.scan

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Cancel action of the worker notification. It stops the worker-owned scan of
 * the run id in the intent only; the periodic WorkRequest stays enqueued for the next wake.
 */
internal class LibraryScanCancelReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent?.action != Action) return
        val application = context.applicationContext as? LibraryRuntimeHost ?: return
        val runId = intent.getLongExtra(ExtraRunId, -1L)
        if (runId < 0) return
        application.libraryRuntime.service?.cancelWorkerScan(runId)
    }

    companion object {
        const val ExtraRunId = "com.amwolfstein.sistrum.extra.LIBRARY_WORKER_RUN"
        const val Action = "com.amwolfstein.sistrum.action.CANCEL_LIBRARY_WORKER_SCAN"
    }
}
