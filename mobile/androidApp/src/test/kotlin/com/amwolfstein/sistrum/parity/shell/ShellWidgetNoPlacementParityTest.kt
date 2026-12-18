package com.amwolfstein.sistrum.parity.shell

import android.app.AlarmManager
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.os.Looper
import android.view.View
import android.widget.TextView
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.parity.support.PlaybackStateResetRule
import com.amwolfstein.sistrum.parity.support.idleMainLooper
import com.amwolfstein.sistrum.parity.support.joinBounded
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.widget.PlayerWidget
import com.amwolfstein.sistrum.widget.PlayerWidgetProvider
import com.amwolfstein.sistrum.widget.PlayerWidgetReconcileReceiver
import com.amwolfstein.sistrum.widget.PlayerWidgetSnapshot
import com.amwolfstein.sistrum.widget.PlayerWidgetStore
import com.amwolfstein.sistrum.widget.PlayerWidgetTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** No widget on the home screen means playback does not write widget data or decode artwork for nobody. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ShellWidgetNoPlacementParityTest {
    @get:Rule val playbackStateReset = PlaybackStateResetRule()
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
    }

    private fun await(job: Job) {
        joinBounded(job, timeoutMs = 10_000, message = "job did not complete")
        idleMainLooper()
    }

    private fun reconcileAlarms() =
        shadowOf(app.getSystemService(AlarmManager::class.java))
            .scheduledAlarms
            .filter {
                val intent = shadowOf(it.operation).savedIntent
                intent?.action == PlayerWidget.ReconcileAction &&
                    intent.component == ComponentName(app, PlayerWidgetReconcileReceiver::class.java)
            }

    @Test
    fun D_03_U_TRAY_02_publishing_without_a_placed_widget_writes_nothing_and_refresh_shows_live_track() {
        val store = PlayerWidgetStore(app)
        runBlocking { store.save(PlayerWidgetSnapshot(trackId = "before", title = "Before")) }
        val job =
            PlayerWidget.publish(
                app,
                PlayerWidgetSnapshot(
                    trackId = "not-placed",
                    title = "Should not be saved",
                    playing = true,
                    artworkPath = "/missing-artwork.jpg",
                ),
            )
        await(job)
        val stored = runBlocking { store.snapshot.first() }
        assertEquals("no widget placed must not overwrite the saved snapshot", "before", stored.trackId)
        assertEquals("Before", stored.title)
        assertFalse(stored.playing)
        assertTrue(reconcileAlarms().isEmpty())

        // Explicit settings still persist when no widget is placed.
        await(PlayerWidget.setEnabled(app, true))
        await(PlayerWidget.setTheme(app, PlayerWidgetTheme.Black))
        assertEquals(PlayerWidgetTheme.Black, runBlocking { PlayerWidgetStore(app).settings.first() }.theme)

        // A widget placed during live playback catches up from the real player.
        val live = PlaybackItem("live", "Live song", "Artist", "/tmp/live.wav")
        PlaybackService.state.value = PlaybackState.Playing(live, 1_200L, 4_000L)
        PlaybackService.queueState.value =
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("live"),
                activeTrackIds = listOf("live"),
                currentIndex = 0,
            )
        val widgetId =
            shadowOf(AppWidgetManager.getInstance(app))
                .createWidget(PlayerWidgetProvider::class.java, R.layout.widget_player)
        await(PlayerWidget.refresh(app))
        val view = shadowOf(AppWidgetManager.getInstance(app)).getViewFor(widgetId)
        assertEquals("Live song", view.findViewById<TextView>(R.id.widget_title).text.toString())
        val label = view.findViewById<View>(R.id.widget_play_pause).contentDescription.toString()
        assertTrue(label.isNotBlank())
        assertTrue(label != app.getString(R.string.player_play))
        assertTrue(label != app.getString(R.string.player_pause))
        assertTrue(runBlocking { PlayerWidgetStore(app).snapshot.first().trackId == "live" })
        assertTrue(reconcileAlarms().isNotEmpty())
    }
}
