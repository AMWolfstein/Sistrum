package me.misa198.airmedy.parity.shell

import android.appwidget.AppWidgetManager
import android.os.Looper
import android.view.View
import androidx.work.Configuration
import androidx.work.WorkManager
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.misa198.airmedy.R
import me.misa198.airmedy.domain.Album
import me.misa198.airmedy.domain.Track
import me.misa198.airmedy.domain.TrackImport
import me.misa198.airmedy.library.storage.BootstrapStatus
import me.misa198.airmedy.library.storage.LocalLibraryRepository
import me.misa198.airmedy.parity.audio.wav
import me.misa198.airmedy.parity.storage.StartupGateApplication
import me.misa198.airmedy.player.PlaybackQueueSnapshot
import me.misa198.airmedy.player.PlaybackService
import me.misa198.airmedy.player.PlaybackState
import me.misa198.airmedy.widget.PlayerWidget
import me.misa198.airmedy.widget.PlayerWidgetProvider
import me.misa198.airmedy.widget.PlayerWidgetStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

/** The widget's track-targeted controls against the real library and playback service. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = StartupGateApplication::class)
class ShellWidgetFavoriteParityTest {
    private val app get() = RuntimeEnvironment.getApplication() as StartupGateApplication
    private var service: ServiceController<PlaybackService>? = null
    private var widgetId = 0
    private var startId = 0

    @Before
    fun setUp() {
        app.releaseStartup()
        await { app.bootstrap.status.value is BootstrapStatus.Ready }
        runCatching { WorkManager.initialize(app, Configuration.Builder().build()) }
        val repository = LocalLibraryRepository(app.storage.database)
        app.libraryRuntime.attach(requireNotNull(app.bootstrap.graph))
        await { app.libraryRuntime.service != null }
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        val first = File(app.filesDir, "widget-a.wav")
        val second = File(app.filesDir, "widget-b.wav")
        wav(first, 4 * 48_000, 4096)
        wav(second, 4 * 48_000, 4096)
        runBlocking {
            repository.persist(track("a", first))
            repository.persist(track("b", second))
            repository.updateFavorite("b", true)
        }
        shadowOf(AppWidgetManager.getInstance(app)).setAlwaysRecreateViewsDuringUpdate(true)
        await(PlayerWidget.setEnabled(app, true))
        await(PlayerWidget.setTheme(app, me.misa198.airmedy.widget.PlayerWidgetTheme.System))
        widgetId = shadowOf(AppWidgetManager.getInstance(app))
            .createWidget(PlayerWidgetProvider::class.java, R.layout.widget_player)
        service = Robolectric.buildService(PlaybackService::class.java).create()
        service!!.get().onStartCommand(
            PlaybackService.intent(app, PlaybackService.ActionPlay)
                .putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "b")),
            0,
            ++startId,
        )
        await { (PlaybackService.state.value as? PlaybackState.Playing)?.item?.trackId == "a" }
        await { text(R.id.widget_title) == "Title a" }
    }

    @After
    fun tearDown() {
        runCatching { service?.destroy() }
        service = null
        runBlocking { runCatching { PlayerWidget.setEnabled(app, false) } }
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        app.storage.close()
    }

    private fun track(id: String, file: File) = TrackImport(
        track = Track(id = id, path = file.path, title = "Title $id", sortTitle = "Title $id", duration = 4_000),
        album = Album(id = "album-$id", title = "Album", sortTitle = "Album", normalizationKey = "album-$id"),
        artists = emptyList(),
        albumArtists = emptyList(),
        genres = emptyList(),
        composers = emptyList(),
        lyrics = "",
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadline) {
            idle()
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("timed out with state=${PlaybackService.state.value}")
    }

    private fun await(job: Job) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!job.isCompleted && System.nanoTime() < deadline) {
            idle()
            Thread.sleep(5)
        }
        assertTrue(job.isCompleted)
        idle()
    }

    private fun view(id: Int): View =
        shadowOf(AppWidgetManager.getInstance(app)).getViewFor(widgetId).findViewById(id)

    private fun text(id: Int) = (view(id) as android.widget.TextView).text.toString()

    private fun tapView(target: View): android.content.Intent {
        while (shadowOf(app).nextStartedService != null) Unit
        while (shadowOf(app).nextStartedActivity != null) Unit
        target.performClick()
        idle()
        return shadowOf(app).nextStartedService ?: shadowOf(app).nextStartedActivity
    }

    private fun favorites(): Map<String, Boolean> =
        runBlocking { LocalLibraryRepository(app.storage.database).favorites() }

    @Test
    fun D_03_U_TRAY_02_stale_widget_favorite_toggles_its_displayed_track_only() {
        val staleFavorite = view(R.id.widget_favorite)
        service!!.get().onStartCommand(
            PlaybackService.intent(app, PlaybackService.ActionNext).putExtra(PlaybackService.RemoteExtra, true),
            0,
            ++startId,
        )
        await { (PlaybackService.state.value as? PlaybackState.Playing)?.item?.trackId == "b" }
        await { text(R.id.widget_title) == "Title b" }
        assertTrue(favorites()["b"] == true)
        assertTrue(favorites()["a"] != true)

        val favoriteIntent = tapView(staleFavorite)
        assertEquals(PlaybackService.ActionToggleFavorite, favoriteIntent.action)
        assertEquals("a", favoriteIntent.getStringExtra(PlaybackService.TrackIdExtra))
        assertTrue(favoriteIntent.getBooleanExtra(PlaybackService.RemoteExtra, false))

        service!!.get().onStartCommand(favoriteIntent, 0, ++startId)
        await { favorites()["a"] == true }
        assertTrue("the new current track's favorite must stay unchanged", favorites()["b"] == true)
        await { runBlocking { PlayerWidgetStore(app).snapshot.first().trackId == "b" } }
    }
}
