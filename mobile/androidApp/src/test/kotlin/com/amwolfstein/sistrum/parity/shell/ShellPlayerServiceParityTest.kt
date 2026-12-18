package com.amwolfstein.sistrum.parity.shell

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.media.AudioAttributes
import android.net.Uri
import android.os.Looper
import android.view.KeyEvent
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.parity.audio.render
import com.amwolfstein.sistrum.parity.audio.wav
import com.amwolfstein.sistrum.parity.storage.StartupGateApplication
import com.amwolfstein.sistrum.parity.support.PlaybackStateResetRule
import com.amwolfstein.sistrum.parity.support.awaitCondition
import com.amwolfstein.sistrum.parity.support.joinBounded
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.player.FfmpegDecoder
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackLibrary
import com.amwolfstein.sistrum.player.PlaybackMediaButtonReceiver
import com.amwolfstein.sistrum.player.PlaybackPreferences
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackSession
import com.amwolfstein.sistrum.player.PlaybackSessionStore
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.player.RepeatMode
import com.amwolfstein.sistrum.player.fadeWindowMs
import com.amwolfstein.sistrum.widget.playerWidgetSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import java.io.File
import java.util.concurrent.TimeUnit

/** The real service with no activity: what widget, notification, media keys and shortcuts all drive. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = StartupGateApplication::class, manifest = Config.NONE)
class ShellPlayerServiceParityTest {
    @get:Rule val playbackStateReset = PlaybackStateResetRule()
    private var service: ServiceController<PlaybackService>? = null
    private var pendingRestoreRelease: CompletableDeferred<Unit>? = null
    private var startId = 0
    private val tracks = LinkedHashMap<String, PlaybackItem>()
    private val app get() = RuntimeEnvironment.getApplication() as StartupGateApplication
    private val preferences get() = PlaybackPreferences(app)
    private val state get() = PlaybackService.state.value
    private val queue get() = PlaybackService.queueState.value

    @Before
    fun setUp() {
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        runBlocking { PlaybackSessionStore(app).clear() }
        app.releaseStartup()
        listOf("a", "b").forEach { id ->
            val file = File(app.filesDir, "shell-$id.wav")
            wav(file, 4 * 48_000, 4096)
            tracks[id] = PlaybackItem(id, "Title $id", "", file.absolutePath, durationMs = 4_000L)
        }
        AndroidPlaybackRuntime.initialize(app, Library(tracks))
    }

    @After
    fun tearDown() {
        pendingRestoreRelease?.complete(Unit)
        pendingRestoreRelease = null
        val stopped = service?.get()
        service?.destroy()
        service = null
        if (stopped != null) {
            runBlocking { withTimeout(5_000) { stopped.awaitDestroyCleanupForTest() } }
        }
        app.storage.close()
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        PlaybackService.artworkCrossfade.value = null
    }

    private fun await(condition: () -> Boolean) =
        awaitCondition(timeoutMs = 10_000, message = "timed out with $state and $queue", condition = condition)

    /** Waits until any in-flight service command/poll (and its side effects) has finished. */
    private fun awaitCommandLockIdle() {
        val owner = service!!.get()
        val mutex =
            owner.javaClass
                .getDeclaredField("commandMutex")
                .apply { isAccessible = true }
                .get(owner) as Mutex
        runBlocking { withTimeout(5_000) { mutex.withLock { } } }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun command(
        action: String,
        edit: Intent.() -> Unit = {},
    ): Job? {
        val owner = service!!.get()
        val scope =
            owner.javaClass
                .getDeclaredField("scope")
                .apply { isAccessible = true }
                .get(owner) as CoroutineScope
        val scopeJob = scope.coroutineContext[Job]!!
        val before = scopeJob.children.toSet()
        owner.onStartCommand(PlaybackService.intent(app, action).apply(edit), 0, ++startId)
        return scopeJob.children.firstOrNull { it !in before }
    }

    private fun remote(
        action: String,
        edit: Intent.() -> Unit = {},
    ): Job? =
        command(action) {
            putExtra(PlaybackService.RemoteExtra, true)
            edit()
        }

    private fun joinJob(
        job: Job,
        what: String = "command",
    ) {
        joinBounded(job, timeoutMs = 10_000, message = "Timed out waiting for $what")
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun playing(id: String) = (state as? PlaybackState.Playing)?.item?.trackId == id && queue.currentTrackId == id

    private fun start(crossfadeSeconds: Int = 0) {
        runBlocking { preferences.setCrossfadeSeconds(crossfadeSeconds) }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "b")) }
        await { playing("a") }
    }

    private fun <T> withPlayer(block: FfmpegDecoder.() -> T): T {
        val owner = service!!.get()

        fun field(name: String) =
            owner.javaClass
                .getDeclaredField(name)
                .apply { isAccessible = true }
                .get(owner)
        return runBlocking { (field("commandMutex") as Mutex).withLock { (field("decoder") as FfmpegDecoder).block() } }
    }

    @Test
    fun D_SYN_35_D_APP_07_D_APP_10_remote_commands_work_without_an_activity_and_keep_queue_rules() {
        start()
        remote(PlaybackService.ActionTogglePlayPause)
        await { state is PlaybackState.Paused }
        remote(PlaybackService.ActionTogglePlayPause)
        await { playing("a") }
        remote(PlaybackService.ActionToggleShuffle)
        await { queue.shuffle }
        remote(PlaybackService.ActionToggleShuffle)
        await { !queue.shuffle }
        listOf(RepeatMode.All, RepeatMode.One, RepeatMode.Off).forEach { mode ->
            remote(PlaybackService.ActionCycleRepeat)
            await { queue.repeatMode == mode }
        }
        remote(PlaybackService.ActionToggleMute)
        await { PlaybackService.mutedState.value }
        remote(PlaybackService.ActionToggleMute)
        await { !PlaybackService.mutedState.value }
        // The widget reads the same state the in-app players do.
        assertEquals("a", playerWidgetSnapshot(state, queue, null)!!.trackId)
        remote(PlaybackService.ActionNext)
        await { playing("b") }
        // Repeat is off: the queue ends instead of wrapping.
        remote(PlaybackService.ActionNext)
        await { state is PlaybackState.Paused }
    }

    @Test
    fun D_APP_07_D_SYN_35_a_remote_toggle_after_a_process_restart_resumes_the_saved_queue() {
        start()
        remote(PlaybackService.ActionPause)
        await { state is PlaybackState.Paused }
        service!!.destroy()
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        service = Robolectric.buildService(PlaybackService::class.java).create()
        remote(PlaybackService.ActionTogglePlayPause)
        await { playing("a") }
    }

    @Test
    fun D_APP_07_remote_toggle_with_nothing_queued_is_harmless() {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        remote(PlaybackService.ActionTogglePlayPause)
        remote(PlaybackService.ActionToggleFavorite)
        remote(PlaybackService.ActionSeekBy) { putExtra(PlaybackService.PositionMsExtra, 10_000L) }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(queue.currentTrackId)
    }

    @Test
    fun D_ART_15_the_artwork_blend_lasts_the_fade_bounded_by_the_track() {
        // Twelve seconds of fade on a four-second track blends for half the track.
        assertEquals(2_000L, fadeWindowMs(12, 4_000L))
        assertEquals(3_000L, fadeWindowMs(3, 120_000L))
        start(crossfadeSeconds = 12)
        await { withPlayer { hasPreloaded() } }
        withPlayer { render(2 * 48_000 + 100) }
        await { PlaybackService.artworkCrossfade.value != null }
        assertEquals(2_000L, PlaybackService.artworkCrossfade.value!!.durationMs)
    }

    @Test
    fun D_ART_16_a_blend_for_a_replaced_track_is_discarded() {
        start(crossfadeSeconds = 12)
        await { withPlayer { hasPreloaded() } }
        withPlayer { render(2 * 48_000 + 100) }
        await { PlaybackService.artworkCrossfade.value != null }
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("a")) }
        await { playing("a") && PlaybackService.artworkCrossfade.value == null }
    }

    @Test
    fun D_APP_17_D_DEP_26_an_automatic_advance_posts_a_silent_notice_with_desktop_wording() {
        start()
        await { withPlayer { hasPreloaded() } }
        withPlayer { render(4 * 48_000 + 100) }
        await { playing("b") }
        val manager = app.getSystemService(NotificationManager::class.java)

        fun notice() = manager.activeNotifications.singleOrNull { it.tag?.startsWith("track-advance-") == true }
        await { notice() != null }
        val extras = notice()!!.notification.extras
        assertEquals("Title b", extras.getString("android.title"))
        assertEquals("Unknown artist • Unknown Album", extras.getString("android.text"))
        assertNull(manager.getNotificationChannel("track-advance").sound)
        assertTrue(notice()!!.notification.contentIntent != null)
    }

    private fun saveSessionOn(id: String) {
        runBlocking {
            PlaybackSessionStore(app).save(
                PlaybackSession(
                    queue =
                        PlaybackQueueSnapshot(
                            originalTrackIds = listOf(id),
                            activeTrackIds = listOf(id),
                            currentIndex = 0,
                        ),
                    positionMs = 0L,
                    trackId = id,
                ),
            )
        }
    }

    private fun serviceNotification(title: String): android.app.Notification? =
        app
            .getSystemService(NotificationManager::class.java)
            .activeNotifications
            .firstOrNull { it.notification.extras?.getString("android.title") == title }
            ?.notification

    @Test
    fun D_APP_08_D_03_widget_command_during_restore_promotes_before_the_file_opens() {
        saveSessionOn("a")
        val pausedPublished = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        pendingRestoreRelease = release
        val controller = Robolectric.buildService(PlaybackService::class.java)
        app.playbackDependencies.beforeRestorePrepare = {
            pausedPublished.complete(Unit)
            release.await()
        }
        service = controller.create()
        try {
            await { pausedPublished.isCompleted }
            val paused = state as? PlaybackState.Paused
            assertNotNull(paused)
            assertEquals("a", paused!!.item.trackId)
            val shadow = shadowOf(service!!.get())
            // Restore published Paused, but has not opened the file or promoted the notification yet.
            assertNull(shadow.lastForegroundNotification)
            remote(PlaybackService.ActionTogglePlayPause)
            await { shadow.lastForegroundNotification != null && shadow.isLastForegroundNotificationAttached }
            // The command is still waiting for restore and has not started audio.
            assertTrue(state is PlaybackState.Paused)
        } finally {
            release.complete(Unit)
            pendingRestoreRelease = null
        }
        await { playing("a") }
    }

    @Test
    fun D_05_D_03_two_pending_play_pause_presses_during_restore_cancel_out() {
        saveSessionOn("a")
        val pausedPublished = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        pendingRestoreRelease = release
        val controller = Robolectric.buildService(PlaybackService::class.java)
        app.playbackDependencies.beforeRestorePrepare = {
            pausedPublished.complete(Unit)
            release.await()
        }
        service = controller.create()
        val firstToggle: Job
        val secondToggle: Job
        val volumeCommand: Job
        try {
            await { pausedPublished.isCompleted }
            assertTrue(state is PlaybackState.Paused)
            firstToggle = checkNotNull(remote(PlaybackService.ActionTogglePlayPause)) { "no first toggle job" }
            secondToggle = checkNotNull(remote(PlaybackService.ActionTogglePlayPause)) { "no second toggle job" }
            volumeCommand =
                checkNotNull(command(PlaybackService.ActionSetVolume) { putExtra(PlaybackService.VolumeExtra, 0.25f) }) {
                    "no volume job"
                }
            // All three are pending while restore is held; nothing has run yet.
            assertTrue(!firstToggle.isCompleted && !secondToggle.isCompleted && !volumeCommand.isCompleted)
        } finally {
            release.complete(Unit)
            pendingRestoreRelease = null
        }
        joinJob(firstToggle, "first toggle")
        joinJob(secondToggle, "second toggle")
        joinJob(volumeCommand, "volume command")
        // The session writer is asynchronous; its saved volume proves the queued commands reached it.
        await { runBlocking { PlaybackSessionStore(app).load()?.volume == 0.25f } }
        assertTrue("two pending toggles from Paused must end Paused, was $state", state is PlaybackState.Paused)
    }

    @Test
    fun D_03_D_24_media_notification_actions_exist_and_drive_the_same_service() {
        start()
        val manager = app.getSystemService(NotificationManager::class.java)
        await { manager.activeNotifications.any { it.notification.actions?.size == 3 } }
        val notification = serviceNotification("Title a")
        assertNotNull(notification)
        val actions = notification!!.actions!!.toList()
        assertEquals(
            listOf(
                app.getString(R.string.player_previous),
                app.getString(R.string.player_pause),
                app.getString(R.string.player_next),
            ),
            actions.map { it.title.toString() },
        )
        actions.forEach { action ->
            val pending = shadowOf(action.actionIntent)
            assertTrue(pending.isForegroundServiceIntent)
            val intent = pending.savedIntent
            assertEquals(ComponentName(app, PlaybackService::class.java), intent.component)
            assertTrue(intent.getBooleanExtra(PlaybackService.RemoteExtra, false))
        }
        service!!.get().onStartCommand(shadowOf(actions[1].actionIntent).savedIntent, 0, ++startId)
        await { state is PlaybackState.Paused }
    }

    @Test
    fun D_03_D_24_notification_action_resumes_saved_session_when_service_is_gone() {
        start()
        remote(PlaybackService.ActionPause)
        await { state is PlaybackState.Paused }
        val manager = app.getSystemService(NotificationManager::class.java)
        await {
            manager.activeNotifications.any {
                it.notification.extras?.getString("android.title") == "Title a" &&
                    it.notification.actions
                        ?.getOrNull(1)
                        ?.title == app.getString(R.string.player_play)
            }
        }
        val notification = serviceNotification("Title a")
        assertNotNull(notification)
        val playIntent = shadowOf(notification!!.actions!![1].actionIntent).savedIntent
        await { runBlocking { PlaybackSessionStore(app).load()?.trackId == "a" } }
        service!!.destroy()
        service = null
        // A fresh process has only the saved session and the system PendingIntent.
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        val restarted = Robolectric.buildService(PlaybackService::class.java)
        service = restarted.create()
        restarted.get().onStartCommand(playIntent, 0, ++startId)
        await { playing("a") }
    }

    @Test
    fun D_03_D_05_media_button_resumes_saved_session_when_service_is_gone() {
        start()
        remote(PlaybackService.ActionPause)
        await { state is PlaybackState.Paused }
        await { runBlocking { PlaybackSessionStore(app).load()?.trackId == "a" } }
        service!!.destroy()
        service = null
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        shadowOf(app).clearStartedServices()
        val event = KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0)
        PlaybackMediaButtonReceiver().onReceive(
            app,
            Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, event),
        )
        val started = shadowOf(app).nextStartedService
        assertNotNull(started)
        assertEquals(ComponentName(app, PlaybackService::class.java), started.component)
        assertEquals(PlaybackService.ActionResume, started.action)
        assertTrue(started.getBooleanExtra(PlaybackService.RemoteExtra, false))
        val restarted = Robolectric.buildService(PlaybackService::class.java)
        service = restarted.create()
        restarted.get().onStartCommand(started, 0, ++startId)
        await { playing("a") }
    }

    private fun advanceToSecondTrack() {
        start()
        await { withPlayer { hasPreloaded() } }
        withPlayer { render(4 * 48_000 + 100) }
        await { playing("b") }
    }

    @Test
    fun D_APP_17_D_DEP_26_an_old_sounding_advance_channel_is_migrated_to_a_silent_one() {
        val manager = app.getSystemService(NotificationManager::class.java)
        val oldSound = Uri.parse("content://settings/system/notification_sound")
        val attributes =
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .build()
        manager.createNotificationChannel(
            NotificationChannel("track-advance", "Track advance", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(oldSound, attributes)
                enableVibration(true)
            },
        )
        assertNotNull(manager.getNotificationChannel("track-advance").sound)
        advanceToSecondTrack()
        await { manager.activeNotifications.any { it.tag?.startsWith("track-advance-") == true } }
        val notice = manager.activeNotifications.single { it.tag?.startsWith("track-advance-") == true }
        assertEquals("track-advance-silent", notice.notification.channelId)
        val migrated = manager.getNotificationChannel("track-advance-silent")
        assertNotNull(migrated)
        assertNull(migrated!!.sound)
        assertFalse(migrated.shouldVibrate())
        assertNull(manager.getNotificationChannel("track-advance"))
    }

    @Test
    fun D_APP_17_D_DEP_26_a_user_disabled_advance_channel_is_not_bypassed() {
        val manager = app.getSystemService(NotificationManager::class.java)
        val oldSound = Uri.parse("content://settings/system/notification_sound")
        val attributes =
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .build()
        manager.createNotificationChannel(
            NotificationChannel("track-advance", "Track advance", NotificationManager.IMPORTANCE_NONE).apply {
                setSound(oldSound, attributes)
            },
        )
        advanceToSecondTrack()
        awaitCommandLockIdle()
        assertNull(manager.activeNotifications.singleOrNull { it.tag?.startsWith("track-advance-") == true })
        assertNull(manager.getNotificationChannel("track-advance-silent"))
        assertEquals(NotificationManager.IMPORTANCE_NONE, manager.getNotificationChannel("track-advance").importance)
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
