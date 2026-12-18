package com.amwolfstein.sistrum.library.scan

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.amwolfstein.sistrum.domain.LibrarySettings
import java.util.concurrent.TimeUnit

/**
 * Applies the approved Android background difference: periodic work exists
 * only for the 15/30/60 minute choices and may run late. `launch` is the
 * in-process startup pass, `manual` cancels background work, and the test-only
 * `15s` interval stays in the in-process scheduler because WorkManager cannot
 * repeat that fast. Enqueuing a separate `launch` worker would scan twice.
 */
internal class WorkManagerScanScheduling(
    context: Context,
) : ScanScheduling {
    private val workManager = WorkManager.getInstance(context.applicationContext)

    override fun apply(settings: LibrarySettings) {
        val periodic = scanWorkPolicy(settings.interval).periodicMinutes
        if (periodic == null) {
            workManager.cancelUniqueWork(ScanWorkNames.Periodic)
            // A queued one-time fallback must not scan after the user chose
            // Manual (or any non-periodic choice).
            workManager.cancelUniqueWork(ScanWorkNames.Fallback)
            return
        }
        val request =
            PeriodicWorkRequestBuilder<LibraryScanWorker>(periodic, TimeUnit.MINUTES)
                .setConstraints(Constraints.NONE)
                .build()
        workManager.enqueueUniquePeriodicWork(
            ScanWorkNames.Periodic,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }
}
