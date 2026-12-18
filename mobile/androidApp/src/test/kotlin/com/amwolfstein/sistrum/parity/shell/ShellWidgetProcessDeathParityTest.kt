package com.amwolfstein.sistrum.parity.shell

import android.app.AlarmManager
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.os.Looper
import android.view.View
import android.widget.TextView
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.parity.audio.wav
import com.amwolfstein.sistrum.parity.storage.StartupGateApplication
import com.amwolfstein.sistrum.parity.support.PlaybackStateResetRule
import com.amwolfstein.sistrum.parity.support.awaitCondition
import com.amwolfstein.sistrum.parity.support.awaitJob
import com.amwolfstein.sistrum.parity.support.idleMainLooper
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.player.FfmpegDecoder
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackLibrary
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackSessionStore
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.widget.PlayerWidget
import com.amwolfstein.sistrum.widget.PlayerWidgetProvider
import com.amwolfstein.sistrum.widget.PlayerWidgetReconcileReceiver
import com.amwolfstein.sistrum.widget.PlayerWidgetStore
import com.amwolfstein.sistrum.widget.PlayerWidgetTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.util.concurrent.TimeUnit

/** A widget survives abrupt process death without onDestroy by reconciling against the real player. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = StartupGateApplication::class, manifest = Config.NONE)
class ShellWidgetProcessDeathParityTest {
    @get:Rule val playbackStateReset = PlaybackStateResetRule()
    private val app get() = RuntimeEnvironment.getApplication() as StartupGateApplication
    private val controllers = mutableListOf<ServiceController<PlaybackService>>()
    private var widgetId = 0
    private var startId = 0
    private val tracks = LinkedHashMap<String, PlaybackItem>()

    @Before
    fun setUp() {
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        runBlocking { PlaybackSessionStore(app).clear() }
        app.releaseStartup()
        widgetId =
            shadowOf(AppWidgetManager.getInstance(app))
                .createWidget(PlayerWidgetProvider::class.java, R.layout.widget_player)
        await(PlayerWidget.setEnabled(app, true))
        await(PlayerWidget.setTheme(app, PlayerWidgetTheme.System))
        listOf("a", "b").forEach { id ->
            val file = File(app.filesDir, "widget-$id.wav")
            wav(file, 4 * 48_000, 4096)
            tracks[id] = PlaybackItem(id, "Title $id", "Artist", file.absolutePath, durationMs = 4_000L)
        }
        AndroidPlaybackRuntime.initialize(app, Library(tracks))
    }

    @After
    fun tearDown() {
        val stopped = controllers.map { it.get() }
        controllers.forEach { runCatching { it.destroy() } }
        controllers.clear()
        runBlocking { runCatching { PlayerWidget.setEnabled(app, false) } }
        stopped.forEach { service ->
            runBlocking { withTimeout(5_000) { service.awaitDestroyCleanupForTest() } }
        }
        app.storage.close()
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
    }

    private fun idle() = idleMainLooper()

    private fun await(condition: () -> Boolean) =
        awaitCondition(timeoutMs = 15_000, message = "timed out with state=${PlaybackService.state.value}", condition = condition)

    private fun await(job: kotlinx.coroutines.Job) = awaitJob(job, timeoutMs = 10_000, message = "job did not complete")

    private fun widgetView(): View = shadowOf(AppWidgetManager.getInstance(app)).getViewFor(widgetId)

    private fun playPauseLabel(): String = widgetView().findViewById<View>(R.id.widget_play_pause).contentDescription.toString()

    private fun assertNeutralControl() {
        val label = playPauseLabel()
        assertTrue("widget control needs an accessible label", label.isNotBlank())
        assertNotEquals("widget must not claim Pause", app.getString(R.string.player_pause), label)
        assertNotEquals("widget must not claim Play while it cannot verify state", app.getString(R.string.player_play), label)
    }

    private fun elapsedText(): String = (widgetView().findViewById<TextView>(R.id.widget_elapsed)).text.toString()

    private fun reconcileAlarms() =
        shadowOf(app.getSystemService(AlarmManager::class.java))
            .scheduledAlarms
            .filter {
                val intent = shadowOf(it.operation).savedIntent
                intent?.action == PlayerWidget.ReconcileAction &&
                    intent.component == ComponentName(app, PlayerWidgetReconcileReceiver::class.java)
            }

    private fun abruptDeath(first: ServiceController<PlaybackService>) {
        // Abrupt death: the service never gets onDestroy and never publishes a stopped widget.
        val old = first.get()
        val scope =
            PlaybackService::class.java
                .getDeclaredField("scope")
                .apply { isAccessible = true }
                .get(old) as CoroutineScope
        scope.cancel()
        val decoderField = PlaybackService::class.java.getDeclaredField("decoder").apply { isAccessible = true }
        (decoderField.get(old) as? FfmpegDecoder)?.close()
        decoderField.set(old, null)
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        idle()
    }

    private fun playFromWidget(): android.content.Intent {
        while (shadowOf(app).nextStartedService != null) Unit
        widgetView().findViewById<View>(R.id.widget_play_pause).performClick()
        idle()
        val started = shadowOf(app).nextStartedService
        assertNotNull(started)
        assertEquals(PlaybackService.ActionTogglePlayPause, started.action)
        assertEquals(ComponentName(app, PlaybackService::class.java), started.component)
        assertTrue(started.getBooleanExtra(PlaybackService.RemoteExtra, false))
        return started
    }

    @Test
    fun D_03_U_TRAY_02_process_death_without_onDestroy_reconciles_the_widget_and_first_play_resumes() {
        val first = Robolectric.buildService(PlaybackService::class.java).create()
        controllers += first
        first.get().onStartCommand(
            PlaybackService
                .intent(app, PlaybackService.ActionPlay)
                .putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "b")),
            0,
            ++startId,
        )
        await { PlaybackService.state.value is PlaybackState.Playing }
        await { runBlocking { PlaybackSessionStore(app).load()?.trackId == "a" } }
        await { elapsedText().isNotEmpty() }
        await { reconcileAlarms().isNotEmpty() }
        assertNeutralControl()

        abruptDeath(first)
        assertNeutralControl()

        val alarm = reconcileAlarms().first()
        val reconcileIntent = shadowOf(alarm.operation).savedIntent
        assertEquals(PlayerWidget.ReconcileAction, reconcileIntent.action)
        PlayerWidgetReconcileReceiver().onReceive(app, reconcileIntent)
        await { runBlocking { !PlayerWidgetStore(app).snapshot.first().playing } }
        await { reconcileAlarms().isEmpty() }
        assertNeutralControl()

        // The elapsed label stays frozen at the last saved position instead of ticking forever.
        val frozen = elapsedText()
        // Advance the controlled clock well past a would-be tick window and drain the looper.
        ShadowSystemClock.advanceBy(10, TimeUnit.SECONDS)
        idle()
        assertEquals(frozen, elapsedText())

        val started = playFromWidget()
        val second = Robolectric.buildService(PlaybackService::class.java).create()
        controllers += second
        second.get().onStartCommand(started, 0, ++startId)
        await {
            PlaybackService.state.value is PlaybackState.Playing &&
                PlaybackService.queueState.value.currentTrackId == "a"
        }
        assertNeutralControl()
    }

    @Test
    fun D_03_U_TRAY_02_without_alarm_delivery_widget_never_claims_pause_and_first_play_resumes() {
        val first = Robolectric.buildService(PlaybackService::class.java).create()
        controllers += first
        first.get().onStartCommand(
            PlaybackService
                .intent(app, PlaybackService.ActionPlay)
                .putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "b")),
            0,
            ++startId,
        )
        await { PlaybackService.state.value is PlaybackState.Playing }
        await { runBlocking { PlaybackSessionStore(app).load()?.trackId == "a" } }
        await { elapsedText().isNotEmpty() }
        await { reconcileAlarms().isNotEmpty() }
        val alarm = reconcileAlarms().first()
        assertTrue("watchdog must be allow-while-idle", alarm.isAllowWhileIdle)
        assertNeutralControl()

        // Simulate process death with its watchdog alarm never delivered.
        abruptDeath(first)
        assertNeutralControl()

        val started = playFromWidget()
        val second = Robolectric.buildService(PlaybackService::class.java).create()
        controllers += second
        second.get().onStartCommand(started, 0, ++startId)
        await {
            PlaybackService.state.value is PlaybackState.Playing &&
                PlaybackService.queueState.value.currentTrackId == "a"
        }
        await { elapsedText().isNotEmpty() }
        assertNeutralControl()
    }

    private class Library(
        private val tracks: Map<String, PlaybackItem>,
    ) : PlaybackLibrary {
        override suspend fun item(trackId: String) = tracks[trackId]

        override suspend fun items(trackIds: List<String>) = trackIds.mapNotNull(tracks::get)

        override suspend fun availableTrackIds(trackIds: Collection<String>) = trackIds.filter(tracks::containsKey).toSet()

        override suspend fun libraryItems(
            offset: Int,
            limit: Int,
        ) = tracks.values.drop(offset).take(limit)

        override suspend fun albumItems(albumId: String): List<PlaybackItem> = emptyList()

        override suspend fun artistItems(artistId: String): List<PlaybackItem> = emptyList()

        override suspend fun genreItems(genreId: String): List<PlaybackItem> = emptyList()

        override suspend fun composerItems(composerId: String): List<PlaybackItem> = emptyList()

        override suspend fun sampleItems(limit: Int) = tracks.values.take(limit)
    }
}
