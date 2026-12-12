package me.misa198.airmedy.parity.storage

import android.app.Application
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import me.misa198.airmedy.MainActivity
import me.misa198.airmedy.library.storage.AirmedyStorage
import me.misa198.airmedy.library.storage.BootstrapStatus
import me.misa198.airmedy.library.storage.StoragePaths
import me.misa198.airmedy.library.storage.StorageStatus
import me.misa198.airmedy.player.PlaybackForeground
import me.misa198.airmedy.player.PlaybackQueueSnapshot
import me.misa198.airmedy.player.PlaybackService
import me.misa198.airmedy.player.PlaybackSession
import me.misa198.airmedy.player.PlaybackSessionStore
import me.misa198.airmedy.player.PlaybackState
import me.misa198.airmedy.player.RepeatMode
import me.misa198.airmedy.sync.LibrarySyncService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Real Activity and Service lifecycles over the production startup graph, with
 * only the database-open step held at the gate. These are the entry points the
 * failure screen, a media button and a foreground sync start use.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = StartupGateApplication::class, manifest = Config.NONE)
class StartupLifecycleTest {
    @Before
    fun setUp() {
        PlaybackService.state.value = PlaybackState.Idle
    }

    private fun app(): StartupGateApplication = RuntimeEnvironment.getApplication() as StartupGateApplication

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun awaitCondition(timeoutSeconds: Long = 15, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
        while (System.nanoTime() < deadline) {
            idle()
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("condition did not become true; bootstrap=${app().bootstrap.status.value}")
    }

    private fun awaitReady() {
        awaitCondition { app().bootstrap.status.value is BootstrapStatus.Ready }
    }

    private fun repeatCommand(service: PlaybackService, mode: RepeatMode, startId: Int) {
        service.onStartCommand(
            PlaybackService.intent(app(), PlaybackService.ActionSetRepeat).putExtra(PlaybackService.RepeatModeExtra, mode.name),
            0,
            startId,
        )
    }

    @Test
    fun D_APP_02_bootstrap_is_synchronous_and_services_run_before_ready() {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        // onStart/onResume run before the database open finishes.
        controller.create().start().resume()
        assertEquals(BootstrapStatus.Loading, app().bootstrap.status.value)
        // The app-scoped instance exists without opening the file.
        assertEquals(StorageStatus.Loading, app().storage.status.value)
        assertNotNull(app().storage.database)

        val playback = Robolectric.buildService(PlaybackService::class.java).create()
        val service = playback.get()
        // The foreground-service obligation is met before the database opens.
        repeatCommand(service, RepeatMode.All, 1)
        assertNotNull(shadowOf(service).lastForegroundNotification)
        assertTrue(shadowOf(service).isLastForegroundNotificationAttached)

        val sync = Robolectric.buildService(LibrarySyncService::class.java).create()
        val syncIntent = Intent(app(), LibrarySyncService::class.java)
            .putExtra(LibrarySyncService.RequestExtra, "payload")
            .putExtra(LibrarySyncService.HostExtra, "127.0.0.1")
            .putExtra(LibrarySyncService.PortExtra, 47832)
        sync.get().onStartCommand(syncIntent, 0, 1)
        // A foreground-service start must reach startForeground before stopping.
        assertNotNull(shadowOf(sync.get()).lastForegroundNotification)

        app().releaseStartup()
        awaitReady()
        assertEquals(BootstrapStatus.Ready, app().bootstrap.status.value)
        // The command ran after the open and the placeholder left cleanly.
        awaitCondition { shadowOf(service).isForegroundStopped }

        playback.destroy()
        sync.destroy()
        controller.pause().stop().destroy()
    }

    @Test
    fun D_APP_02_actionless_restore_start_creates_no_foreground_obligation() {
        val playback = Robolectric.buildService(PlaybackService::class.java).create()
        playback.get().onStartCommand(Intent(app(), PlaybackService::class.java), 0, 1)
        assertNull(shadowOf(playback.get()).lastForegroundNotification)
        assertFalse(shadowOf(playback.get()).isStoppedBySelf)
        playback.destroy()
    }

    @Test
    fun D_APP_02_launch_and_new_intents_survive_activity_recreation() {
        val launch = Intent(Intent.ACTION_VIEW, Uri.parse("airmedy://pair/v2?desktop=device-1&token=launch"))
        val first = Robolectric.buildActivity(MainActivity::class.java, launch).create().start().resume()
        assertEquals(1, first.get().pendingLinkCount())

        val lastFm = Intent(Intent.ACTION_VIEW, Uri.parse("airmedy://lastfm/auth?token=token-2"))
        first.newIntent(lastFm)
        assertEquals(2, first.get().pendingLinkCount())
        val state = Bundle()
        first.saveInstanceState(state).pause().stop().destroy()

        // The recreated Activity sees the same launch intent but a non-null
        // saved state, so it must not treat it as another open.
        val recreated = Robolectric.buildActivity(MainActivity::class.java, launch).create(state).start().resume()
        assertEquals(2, recreated.get().pendingLinkCount())
        app().releaseStartup()
        awaitReady()
        // Ready is published off the main thread; its collector may post late.
        awaitCondition { recreated.get().pendingLinkCount() == 0 }
        // The new intent object was delivered once, so its data is consumed.
        assertNull(lastFm.data)
        recreated.pause().stop().destroy()
    }

    @Test
    fun D_APP_02_same_uri_opened_twice_after_delivery_is_delivered_twice() {
        val uri = Uri.parse("airmedy://pair/v2?desktop=device-1&token=again")
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        app().releaseStartup()
        awaitReady()
        idle()

        val first = Intent(Intent.ACTION_VIEW, uri)
        controller.newIntent(first)
        idle()
        assertNull(first.data)

        val second = Intent(Intent.ACTION_VIEW, uri)
        controller.newIntent(second)
        idle()
        assertNull(second.data)
        assertEquals(0, controller.get().pendingLinkCount())
        controller.pause().stop().destroy()
    }

    @Test
    fun D_APP_03_links_wait_while_the_activity_is_stopped() {
        val link = Intent(Intent.ACTION_VIEW, Uri.parse("airmedy://pair/v2?desktop=device-1&token=stopped"))
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        controller.newIntent(link)
        app().releaseStartup()
        awaitReady()
        idle()
        assertNotNull("stopped Activity must not consume the link", link.data)
        assertEquals(1, controller.get().pendingLinkCount())

        controller.start().resume()
        idle()
        assertNull(link.data)
        assertEquals(0, controller.get().pendingLinkCount())
        controller.pause().stop().destroy()
    }

    @Test
    fun D_APP_03_playback_service_drops_the_placeholder_when_storage_fails() {
        // A corrupt product database is the failure path the blocking screen
        // reports; the service must promote, then leave and stop without
        // touching uninitialized fields.
        val file = StoragePaths.databaseFile(app().filesDir, development = me.misa198.airmedy.BuildConfig.FLAVOR == "dev")
        file.parentFile?.mkdirs()
        file.writeText("not sqlite")

        val saved = PlaybackSession(
            queue = PlaybackQueueSnapshot(
                originalTrackIds = listOf("track-1"),
                activeTrackIds = listOf("track-1"),
                currentIndex = 0,
            ),
            positionMs = 1234L,
        )
        runBlocking { PlaybackSessionStore(app()).save(saved) }

        val playback = Robolectric.buildService(PlaybackService::class.java).create()
        playback.get().onStartCommand(PlaybackService.intent(app(), PlaybackService.ActionPause), 0, 1)
        // The open is still held, so the command cannot have finished yet.
        assertNotNull(shadowOf(playback.get()).lastForegroundNotification)
        app().releaseStartup()
        awaitCondition { app().bootstrap.status.value is BootstrapStatus.Failed }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline && !shadowOf(playback.get()).isStoppedBySelf) {
            idle()
            Thread.sleep(10)
        }
        assertTrue(
            "stopped=${shadowOf(playback.get()).isStoppedBySelf} state=${PlaybackService.state.value} " +
                "fg=${shadowOf(playback.get()).isForegroundStopped} storage=${app().storage.status.value}",
            shadowOf(playback.get()).isStoppedBySelf,
        )
        assertTrue(shadowOf(playback.get()).isForegroundStopped)
        // Destroying the stopped service must not overwrite the saved session
        // with the empty queue it never restored.
        playback.destroy()
        assertEquals(saved, runBlocking { PlaybackSessionStore(app()).load() })
    }

    @Test
    fun D_DB_08_D_APP_03_services_never_write_to_a_database_startup_rejects() {
        val development = me.misa198.airmedy.BuildConfig.FLAVOR == "dev"
        val file = StoragePaths.databaseFile(app().filesDir, development)
        val seed = AirmedyStorage(app(), app().filesDir, development)
        runBlocking { seed.start() }
        // Old enough for the listening retention cleanup to delete it.
        seed.database.openHelper.writableDatabase.execSQL(
            "INSERT INTO listening_sessions (id, sourceDeviceId, trackId, startedAt, endedAt, listenedSeconds, qualifiedPlay) " +
                "VALUES ('old', 'device', 'track-1', 1, 2, 1, 0)",
        )
        seed.close()
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("DELETE FROM schema_migrations WHERE version = 2")
        }

        val playback = Robolectric.buildService(PlaybackService::class.java).create()
        playback.get().onStartCommand(PlaybackService.intent(app(), PlaybackService.ActionPause), 0, 1)
        app().releaseStartup()
        awaitCondition { shadowOf(playback.get()).isStoppedBySelf }
        assertTrue(app().storage.status.value is StorageStatus.Failed)
        playback.destroy()

        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
            database.rawQuery("SELECT count(*) FROM listening_sessions", null).use {
                it.moveToFirst()
                assertEquals(1, it.getInt(0))
            }
        }
    }

    @Test
    fun D_APP_02_command_issued_during_startup_is_saved() {
        val store = PlaybackSessionStore(app())
        runBlocking { store.clear() }
        val playback = Robolectric.buildService(PlaybackService::class.java).create()
        repeatCommand(playback.get(), RepeatMode.All, 1)
        assertNull(runBlocking { store.load() })
        app().releaseStartup()
        awaitCondition { runBlocking { store.load() }?.queue?.repeatMode == RepeatMode.All }
        playback.destroy()
    }

    @Test
    fun D_APP_05_playback_shutdown_flushes_the_saved_session() {
        app().releaseStartup()
        awaitReady()
        val store = PlaybackSessionStore(app())
        runBlocking { store.clear() }
        val playback = Robolectric.buildService(PlaybackService::class.java).create()
        repeatCommand(playback.get(), RepeatMode.All, 1)
        awaitCondition { runBlocking { store.load() }?.queue?.repeatMode == RepeatMode.All }
        playback.destroy()
        val saved = runBlocking { store.load() }
        assertEquals(RepeatMode.All, saved?.queue?.repeatMode)
    }

    @Test
    fun D_APP_06_playback_restore_publishes_no_queue_before_the_database_is_ready() {
        val store = PlaybackSessionStore(app())
        val queued = PlaybackSession(
            queue = PlaybackQueueSnapshot(listOf("queued"), listOf("queued"), currentIndex = 0),
            positionMs = 1_000L,
            trackId = "queued",
        )
        runBlocking { store.save(queued) }
        val playback = Robolectric.buildService(PlaybackService::class.java).create()
        idle()
        assertEquals(PlaybackQueueSnapshot(), PlaybackService.queueState.value)
        app().releaseStartup()
        awaitReady()
        // The restore ran only after Ready; an unknown local track leaves an
        // empty queue but keeps the saved session and controls for the next start.
        awaitCondition { runBlocking { store.load() }?.queue?.activeTrackIds?.isEmpty() == true }
        playback.destroy()
    }

    @Test
    fun D_APP_02_ready_storage_adds_no_placeholder() {
        app().releaseStartup()
        app().bootstrap.start()
        awaitReady()
        val playback = Robolectric.buildService(PlaybackService::class.java).create()
        repeatCommand(playback.get(), RepeatMode.All, 1)
        idle()
        assertNull(shadowOf(playback.get()).lastForegroundNotification)
        playback.destroy()
    }

    @Test
    fun D_APP_03_retry_restores_the_session_a_failed_open_kept() {
        val file = StoragePaths.databaseFile(app().filesDir, development = me.misa198.airmedy.BuildConfig.FLAVOR == "dev")
        file.parentFile?.mkdirs()
        file.writeText("not sqlite")
        val store = PlaybackSessionStore(app())
        // The track is not in the library, so a restore that runs drops the
        // queue entry but keeps the saved session for the next start.
        val saved = PlaybackSession(
            queue = PlaybackQueueSnapshot(listOf("gone"), listOf("gone"), currentIndex = 0),
            positionMs = 10L,
        )
        runBlocking { store.save(saved) }
        val playback = Robolectric.buildService(PlaybackService::class.java).create()
        playback.get().onStartCommand(Intent(app(), PlaybackService::class.java), 0, 1)
        app().releaseStartup()
        awaitCondition { app().bootstrap.status.value is BootstrapStatus.Failed }
        idle()
        assertEquals(saved, runBlocking { store.load() })

        assertTrue(file.delete())
        app().bootstrap.retry()
        awaitReady()
        awaitCondition {
            val restored = runBlocking { store.load() }
            restored?.queue?.activeTrackIds?.isEmpty() == true && restored.trackId == null
        }
        playback.destroy()
    }

    @Test
    fun D_APP_02_placeholder_stays_until_the_last_pending_command_finishes() {
        val events = mutableListOf<String>()
        val foreground = PlaybackForeground({ events += "placeholder" }, { events += "removed" })
        var idleCalls = 0
        // A cold Repeat, then Play while storage is still opening.
        repeat(2) {
            foreground.showPlaceholder()
            foreground.commandAdmitted()
        }
        foreground.commandFinished({ false }) { idleCalls++ }
        foreground.remove()
        assertEquals(listOf("placeholder"), events)
        assertEquals(0, idleCalls)
        foreground.promote { events += "playing" }
        foreground.commandFinished({ true }) { idleCalls++ }
        assertEquals(listOf("placeholder", "playing"), events)
        assertEquals(1, idleCalls)
        // The real notification is removed exactly when playback asks.
        foreground.commandAdmitted()
        foreground.remove()
        assertEquals(listOf("placeholder", "playing", "removed"), events)
    }

    @Test
    fun D_APP_03_playback_restart_waits_for_a_started_activity() {
        val file = StoragePaths.databaseFile(app().filesDir, development = me.misa198.airmedy.BuildConfig.FLAVOR == "dev")
        file.parentFile?.mkdirs()
        file.writeText("not sqlite")
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        app().releaseStartup()
        awaitCondition { app().bootstrap.status.value is BootstrapStatus.Failed }
        idle()
        controller.pause().stop()
        shadowOf(app() as Application).clearStartedServices()

        assertTrue(file.delete())
        app().bootstrap.retry()
        awaitReady()
        idle()
        assertFalse("a stopped Activity must not start the service", playbackStarted())

        controller.restart().start().resume()
        idle()
        assertTrue(playbackStarted())
        controller.pause().stop().destroy()
    }

    private fun playbackStarted(): Boolean {
        val shadow = shadowOf(app() as Application)
        return generateSequence { shadow.nextStartedService }
            .any { it.component?.className == PlaybackService::class.java.name }
    }

    @Test
    fun D_APP_03_destroy_while_commands_are_pending_does_not_crash() {
        val playback = Robolectric.buildService(PlaybackService::class.java).create()
        repeatCommand(playback.get(), RepeatMode.All, 1)
        repeatCommand(playback.get(), RepeatMode.One, 2)
        playback.destroy()
    }
}
