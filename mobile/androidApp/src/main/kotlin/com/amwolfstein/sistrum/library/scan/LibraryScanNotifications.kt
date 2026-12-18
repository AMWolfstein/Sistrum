package com.amwolfstein.sistrum.library.scan

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo
import com.amwolfstein.sistrum.R

internal object LibraryScanNotifications {
    const val ChannelId = "library_scan"
    const val NotificationId = 0x11B7
    const val WorkerNotificationId = 0x11B8

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel =
            NotificationChannel(
                ChannelId,
                context.getString(R.string.library_scan_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                description = context.getString(R.string.library_scan_notification_title)
            }
        manager.createNotificationChannel(channel)
    }

    fun notification(
        context: Context,
        snapshot: LibrarySnapshot,
    ): Notification {
        ensureChannel(context)
        val cancel =
            PendingIntent.getService(
                context,
                2,
                Intent(context, LibraryScanService::class.java).setAction(LibraryScanService.ActionCancel),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val text =
            when {
                snapshot.failed > 0 && !snapshot.busy -> {
                    context.getString(R.string.library_scan_notification_failed)
                }

                !snapshot.busy -> {
                    context.getString(R.string.library_scan_notification_complete)
                }

                snapshot.total > 0 -> {
                    context.getString(R.string.library_scan_notification_progress, snapshot.current, snapshot.total)
                }

                else -> {
                    context.getString(R.string.library_scan_notification_title)
                }
            }
        return NotificationCompat
            .Builder(context, ChannelId)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(context.getString(R.string.library_scan_notification_title))
            .setContentText(text)
            .setOngoing(snapshot.busy)
            .setOnlyAlertOnce(true)
            .setProgress(
                snapshot.total.coerceAtLeast(0),
                snapshot.current.coerceIn(0, snapshot.total.coerceAtLeast(0)),
                snapshot.total <= 0,
            ).apply {
                if (snapshot.busy) addAction(0, context.getString(R.string.library_scan_notification_cancel), cancel)
            }.build()
    }

    /** Cancel action of one worker run; [runId] is -1 for a run that owns no scan. */
    fun workerCancelIntent(
        context: Context,
        runId: Long,
    ): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            (runId and 0x3fffffff).toInt() + 16,
            Intent(context, LibraryScanCancelReceiver::class.java)
                .setAction(LibraryScanCancelReceiver.Action)
                .putExtra(LibraryScanCancelReceiver.ExtraRunId, runId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    fun workerNotification(
        context: Context,
        snapshot: LibrarySnapshot,
        cancel: PendingIntent?,
    ): Notification {
        ensureChannel(context)
        val text =
            when {
                snapshot.failed > 0 && !snapshot.busy -> {
                    context.getString(R.string.library_scan_notification_failed)
                }

                !snapshot.busy -> {
                    context.getString(R.string.library_scan_notification_complete)
                }

                snapshot.total > 0 -> {
                    context.getString(R.string.library_scan_notification_progress, snapshot.current, snapshot.total)
                }

                else -> {
                    context.getString(R.string.library_scan_notification_title)
                }
            }
        return NotificationCompat
            .Builder(context, ChannelId)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(context.getString(R.string.library_scan_notification_title))
            .setContentText(text)
            .setOngoing(snapshot.busy)
            .setOnlyAlertOnce(true)
            .setProgress(
                snapshot.total.coerceAtLeast(0),
                snapshot.current.coerceIn(0, snapshot.total.coerceAtLeast(0)),
                snapshot.total <= 0,
            ).apply {
                if (snapshot.busy && cancel != null) {
                    addAction(
                        0,
                        context.getString(R.string.library_scan_notification_cancel),
                        cancel,
                    )
                }
            }.build()
    }

    fun workerForegroundInfo(
        context: Context,
        snapshot: LibrarySnapshot,
        cancel: PendingIntent?,
    ): ForegroundInfo =
        ForegroundInfo(
            WorkerNotificationId,
            workerNotification(context, snapshot, cancel),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
}
