package com.amwolfstein.sistrum.library.scan

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.amwolfstein.sistrum.domain.WatchedFolder

/**
 * A scan admitted by the service. Add and relink scans run under the same
 * foreground owner as a full sync, so a large first import always has a
 * progress notification and a working cancel action.
 */
internal sealed interface ForegroundScanRequest {
    /** [background] marks a timer pass; it is reserved by the caller like every other scan. */
    val admissionId: Long

    data class FullSync(
        val admission: Long,
        val background: Boolean = false,
    ) : ForegroundScanRequest {
        override val admissionId: Long get() = admission
    }

    data class AddFolder(
        val locator: String,
        val admission: Long,
    ) : ForegroundScanRequest {
        override val admissionId: Long get() = admission
    }

    data class RestoreAccess(
        val folder: WatchedFolder,
        val locator: String,
        val admission: Long,
    ) : ForegroundScanRequest {
        override val admissionId: Long get() = admission
    }
}

/**
 * Starts the platform foreground owner. `Direct` is used by tests and by
 * non-Android callers: the scan runs on the caller instead of a Service.
 */
internal interface ForegroundScanOwner {
    val ownsScans: Boolean

    /**
     * Returns true when the owner accepted the reserved scan. False means a
     * timer scan was handed to the WorkManager fallback and the caller must
     * release its reservation.
     */
    fun request(request: ForegroundScanRequest): Boolean

    object Direct : ForegroundScanOwner {
        override val ownsScans: Boolean = false

        override fun request(request: ForegroundScanRequest): Boolean = true
    }
}

/**
 * Starts [LibraryScanService] with the admitted operation.
 *
 * Android 12+ refuses a foreground-service start from the background. A timer
 * scan then falls back to a one-time WorkManager scan: the worker still shows
 * progress and Cancel, and WorkManager owns the background-start exemption.
 */
internal class ServiceForegroundScanOwner(
    context: Context,
) : ForegroundScanOwner {
    private val appContext = context.applicationContext

    override val ownsScans: Boolean = true

    override fun request(request: ForegroundScanRequest): Boolean {
        try {
            appContext.startForegroundService(LibraryScanService.intent(appContext, request))
            return true
        } catch (denied: ForegroundServiceStartNotAllowedException) {
            if (request !is ForegroundScanRequest.FullSync || !request.background) throw denied
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                ScanWorkNames.Fallback,
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<LibraryScanWorker>().build(),
            )
            return false
        }
    }
}

internal object ScanWorkNames {
    const val Periodic = "sistrum-library-scan-periodic"
    const val Fallback = "sistrum-library-scan-now"
}

/** Intent encoding for the foreground service; kept beside the request model. */
internal object ForegroundScanIntent {
    const val ActionSync = "com.amwolfstein.sistrum.action.LIBRARY_SCAN_SYNC"
    const val ActionAddFolder = "com.amwolfstein.sistrum.action.LIBRARY_SCAN_ADD_FOLDER"
    const val ActionRestoreAccess = "com.amwolfstein.sistrum.action.LIBRARY_SCAN_RESTORE_ACCESS"
    const val ExtraLocator = "com.amwolfstein.sistrum.extra.LIBRARY_SCAN_LOCATOR"
    const val ExtraFolderId = "com.amwolfstein.sistrum.extra.LIBRARY_SCAN_FOLDER_ID"
    const val ExtraFolderPath = "com.amwolfstein.sistrum.extra.LIBRARY_SCAN_FOLDER_PATH"
    const val ExtraAdmission = "com.amwolfstein.sistrum.extra.LIBRARY_SCAN_ADMISSION"
    const val ExtraBackground = "com.amwolfstein.sistrum.extra.LIBRARY_SCAN_BACKGROUND"

    fun encode(
        intent: Intent,
        request: ForegroundScanRequest,
    ): Intent =
        when (request) {
            is ForegroundScanRequest.FullSync -> {
                intent
                    .setAction(ActionSync)
                    .putExtra(ExtraAdmission, request.admission)
                    .putExtra(ExtraBackground, request.background)
            }

            is ForegroundScanRequest.AddFolder -> {
                intent
                    .setAction(ActionAddFolder)
                    .putExtra(ExtraLocator, request.locator)
                    .putExtra(ExtraAdmission, request.admission)
            }

            is ForegroundScanRequest.RestoreAccess -> {
                intent
                    .setAction(ActionRestoreAccess)
                    .putExtra(ExtraFolderId, request.folder.id)
                    .putExtra(ExtraFolderPath, request.folder.path)
                    .putExtra(ExtraLocator, request.locator)
                    .putExtra(ExtraAdmission, request.admission)
            }
        }

    fun decode(intent: Intent?): ForegroundScanRequest? =
        when (intent?.action) {
            ActionSync -> {
                admission(intent)?.let {
                    ForegroundScanRequest.FullSync(it, intent.getBooleanExtra(ExtraBackground, false))
                }
            }

            ActionAddFolder -> {
                val locator = intent.getStringExtra(ExtraLocator)
                val admission = admission(intent)
                if (locator != null && admission != null) {
                    ForegroundScanRequest.AddFolder(locator, admission)
                } else {
                    null
                }
            }

            ActionRestoreAccess -> {
                val id = intent.getStringExtra(ExtraFolderId)
                val path = intent.getStringExtra(ExtraFolderPath)
                val locator = intent.getStringExtra(ExtraLocator)
                val admission = admission(intent)
                if (id != null && path != null && locator != null && admission != null) {
                    ForegroundScanRequest.RestoreAccess(WatchedFolder(id, path), locator, admission)
                } else {
                    null
                }
            }

            else -> {
                null
            }
        }

    private fun admission(intent: Intent): Long? = intent.getLongExtra(ExtraAdmission, -1L).takeIf { it >= 0 }
}
