package me.misa198.airmedy.parity.scan

import android.app.Application
import android.app.Notification
import me.misa198.airmedy.library.scan.LibraryPhase
import me.misa198.airmedy.library.scan.LibraryScanCancelReceiver
import me.misa198.airmedy.library.scan.LibraryScanNotifications
import me.misa198.airmedy.library.scan.LibrarySnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class LibraryScanNotificationsTest {
    @Test
    fun D_13_worker_notification_shows_progress_and_a_cancel_action() {
        val context = RuntimeEnvironment.getApplication()
        val cancel = LibraryScanNotifications.workerCancelIntent(context, 7L)
        val notification = LibraryScanNotifications.workerNotification(
            context,
            LibrarySnapshot(busy = true, phase = LibraryPhase.Importing, current = 3, total = 10),
            cancel,
        )

        assertEquals(10, notification.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertEquals(3, notification.extras.getInt(Notification.EXTRA_PROGRESS))
        assertEquals(
            context.getString(me.misa198.airmedy.R.string.library_scan_notification_cancel),
            notification.actions.single().title.toString(),
        )
        // The action is a per-run broadcast, not WorkManager's request cancel.
        val saved = Shadows.shadowOf(cancel).savedIntent
        assertEquals(LibraryScanCancelReceiver.Action, saved.action)
        assertTrue(saved.component?.className == LibraryScanCancelReceiver::class.java.name)
        // The run id travels with the action, so a stale tap cannot cancel another run.
        assertEquals(7L, saved.getLongExtra(LibraryScanCancelReceiver.ExtraRunId, -1L))
    }
}
