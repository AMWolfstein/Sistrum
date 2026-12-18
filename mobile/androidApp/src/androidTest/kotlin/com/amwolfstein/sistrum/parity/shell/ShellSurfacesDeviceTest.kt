package com.amwolfstein.sistrum.parity.shell

import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.view.KeyEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.amwolfstein.sistrum.MainActivity
import com.amwolfstein.sistrum.SistrumApplication
import com.amwolfstein.sistrum.library.storage.BootstrapStatus
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.player.AndroidPlaybackSession
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.player.shouldHoldPlaybackWakeLock
import com.amwolfstein.sistrum.widget.PlayerWidgetProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Service, notification, media keys, widget and activity on a real device. */
class ShellSurfacesDeviceTest {
    private val player = ShellPlayer()
    private val notifications get() = targetContext.getSystemService(NotificationManager::class.java)

    @Before
    fun setUp() = player.start()

    @After
    fun tearDown() = player.stop()

    private fun remote(action: String) = player.command(action) { putExtra(PlaybackService.RemoteExtra, true) }

    private fun key(
        code: Int,
        meta: Int = 0,
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val now = android.os.SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta))
        instrumentation.sendKeySync(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta))
    }

    @Test
    fun D_APP_08_every_surface_reads_the_one_app_wide_player() {
        assertSame(AndroidPlaybackRuntime.controller().state, AndroidPlaybackRuntime.controller().state)
        remote(PlaybackService.ActionNext)
        player.await {
            AndroidPlaybackRuntime
                .controller()
                .queue.value.currentTrackId == "shell-b"
        }
    }

    @Test
    fun U_SHELL_09_D_05_hardware_keys_drive_the_player_from_the_main_screen() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // Keys only reach the player once the activity has focus and the library is ready.
            val bootstrap = (targetContext.applicationContext as SistrumApplication).bootstrap
            player.await {
                var focused = false
                scenario.onActivity { focused = it.hasWindowFocus() }
                focused && bootstrap.status.value is BootstrapStatus.Ready
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            // The listener has been using the screen before reaching for the keyboard.
            InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
            key(KeyEvent.KEYCODE_SPACE)
            player.await { player.state is PlaybackState.Paused }
            key(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
            player.await { player.queue.currentTrackId == "shell-b" }
        }
    }

    @Test
    fun U_SHELL_13_leaving_and_reopening_the_app_keeps_playback() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.recreate()
            assertTrue(player.state is PlaybackState.Playing)
        }
        assertTrue(player.state is PlaybackState.Playing)
    }

    @Test
    fun D_APP_17_D_DEP_26_an_automatic_advance_posts_a_notification_that_opens_the_app() {
        player.command(PlaybackService.ActionSeek) {
            putExtra(PlaybackService.PositionMsExtra, 29_500L)
            putExtra(PlaybackService.TrackIdExtra, "shell-a")
        }
        player.await {
            notifications.activeNotifications.any {
                it.notification.extras.getString("android.title") == "Title shell-b" && it.notification.contentIntent != null
            }
        }
    }

    @Test
    fun D_03_U_TRAY_02_the_media_notification_and_widget_provider_stand_in_for_the_tray() {
        assertNotNull(AndroidPlaybackSession.tokenOrNull())
        player.await { notifications.activeNotifications.isNotEmpty() }
        assertTrue(
            AppWidgetManager.getInstance(targetContext).installedProviders.any {
                it.provider == ComponentName(targetContext, PlayerWidgetProvider::class.java)
            },
        )
    }

    @Test
    fun D_24_U_TRAY_03_show_opens_the_app_and_stop_ends_the_player() {
        val launch = targetContext.packageManager.getLaunchIntentForPackage(targetContext.packageName)
        assertEquals(MainActivity::class.java.name, launch!!.component!!.className)
        remote(PlaybackService.ActionStop)
        player.await { player.state is PlaybackState.Idle }
    }

    @Test
    fun G_28_prevent_sleep_holds_the_processor_only_while_playing() {
        val playing = player.state
        assertTrue(shouldHoldPlaybackWakeLock(playing, preventSleep = true))
        remote(PlaybackService.ActionTogglePlayPause)
        player.await { player.state is PlaybackState.Paused }
        assertTrue(!shouldHoldPlaybackWakeLock(player.state, preventSleep = true))
    }

    @Test
    fun G_29_platform_differences_there_is_no_login_start_and_one_main_screen() {
        val boot =
            targetContext.packageManager
                .queryBroadcastReceivers(
                    Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(targetContext.packageName),
                    0,
                ).filter { it.activityInfo.name.startsWith("com.amwolfstein.sistrum") }
        assertTrue(boot.isEmpty())
        assertEquals(
            MainActivity::class.java.name,
            targetContext.packageManager
                .getLaunchIntentForPackage(targetContext.packageName)!!
                .component!!
                .className,
        )
    }
}
