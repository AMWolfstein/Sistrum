package com.amwolfstein.sistrum.parity.shell

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.os.Bundle
import android.os.Looper
import android.os.Process
import android.service.media.MediaBrowserService
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import com.amwolfstein.sistrum.MainActivity
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.parity.audio.wav
import com.amwolfstein.sistrum.parity.storage.StartupGateApplication
import com.amwolfstein.sistrum.parity.support.PlaybackStateResetRule
import com.amwolfstein.sistrum.parity.support.awaitCondition
import com.amwolfstein.sistrum.parity.support.idleMainLooper
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.player.MediaResumptionService
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackLibrary
import com.amwolfstein.sistrum.player.PlaybackMediaButtonReceiver
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackSession
import com.amwolfstein.sistrum.player.PlaybackSessionStore
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.widget.PlayerWidget
import com.amwolfstein.sistrum.widget.PlayerWidgetProvider
import com.amwolfstein.sistrum.widget.PlayerWidgetSnapshot
import com.amwolfstein.sistrum.widget.PlayerWidgetStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBinder
import org.robolectric.shadows.ShadowInstrumentation
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.util.concurrent.TimeUnit

/** System media entry points after the process is gone: media button and media resumption browser. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = StartupGateApplication::class,
    shadows = [RecordingMediaSessionShadow::class],
)
class ShellMediaResumptionParityTest {
    @get:Rule val playbackStateReset = PlaybackStateResetRule()
    private val app get() = RuntimeEnvironment.getApplication() as StartupGateApplication
    private val controllers = mutableListOf<ServiceController<PlaybackService>>()
    private val resumers = mutableListOf<ServiceController<MediaResumptionService>>()
    private var startId = 0
    private val tracks = LinkedHashMap<String, PlaybackItem>()
    private val savedPositionMs = 1_500L

    @Before
    fun setUp() {
        RecordingMediaSessionShadow.reset()
        ShadowBinder.reset()
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        runBlocking { PlaybackSessionStore(app).clear() }
        app.releaseStartup()
        listOf("a", "b").forEach { id ->
            val file = File(app.filesDir, "resume-$id.wav")
            wav(file, 4 * 48_000, 4096)
            tracks[id] = PlaybackItem(id, "Title $id", "Artist", file.absolutePath, durationMs = 4_000L)
        }
        AndroidPlaybackRuntime.initialize(app, Library(tracks))
    }

    @After
    fun tearDown() {
        controllers.forEach { runCatching { it.destroy() } }
        controllers.clear()
        resumers.forEach { runCatching { it.destroy() } }
        resumers.clear()
        ShadowBinder.reset()
        RecordingMediaSessionShadow.reset()
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
    }

    private fun idle() = idleMainLooper()

    private fun await(condition: () -> Boolean) =
        awaitCondition(
            timeoutMs = 15_000,
            message = "timed out with state=${PlaybackService.state.value} queue=${PlaybackService.queueState.value}",
            condition = condition,
        )

    private fun startFirstServiceAndEndIt() {
        val first = Robolectric.buildService(PlaybackService::class.java).create()
        controllers += first
        first.get().onStartCommand(
            PlaybackService
                .intent(app, PlaybackService.ActionPlay)
                .putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "b")),
            0,
            ++startId,
        )
        await { (PlaybackService.state.value as? PlaybackState.Playing)?.item?.trackId == "a" }
        first.get().onStartCommand(PlaybackService.intent(app, PlaybackService.ActionPause), 0, ++startId)
        await { PlaybackService.state.value is PlaybackState.Paused }
        val ended = first.get()
        first.destroy()
        controllers.remove(first)
        runBlocking { ended.awaitDestroyCleanupForTest() }
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        saveSessionOn("a", savedPositionMs)
    }

    private fun saveSessionOn(
        id: String,
        positionMs: Long,
    ) {
        runBlocking {
            PlaybackSessionStore(app).save(
                PlaybackSession(
                    queue =
                        PlaybackQueueSnapshot(
                            originalTrackIds = listOf("a", "b"),
                            activeTrackIds = listOf("a", "b"),
                            currentIndex = 0,
                        ),
                    positionMs = positionMs,
                    trackId = id,
                ),
            )
        }
    }

    private fun shadowInstrumentation(): ShadowInstrumentation {
        val activityThread = RuntimeEnvironment.getActivityThread()
        val instrumentation = activityThread.javaClass.getMethod("getInstrumentation").invoke(activityThread)
        return Shadow.extract(instrumentation)
    }

    private fun sentBroadcasts(): List<Intent> {
        val method = ShadowInstrumentation::class.java.getDeclaredMethod("getBroadcastIntents")
        method.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return method.invoke(shadowInstrumentation()) as List<Intent>
    }

    private fun clearBroadcasts() {
        val method = ShadowInstrumentation::class.java.getDeclaredMethod("clearBroadcastIntents")
        method.isAccessible = true
        method.invoke(shadowInstrumentation())
    }

    /**
     * Follows the framework MediaButtonReceiverHolder dispatch: a registered
     * broadcast receiver gets an explicit ACTION_MEDIA_BUTTON broadcast with
     * EXTRA_KEY_EVENT; a legacy PendingIntent receives the same intent as fill-in.
     */
    private fun dispatchSystemMediaButton(keyCode: Int): Intent? {
        val event = KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, keyCode, 0)
        val fillIn = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, event)
        clearBroadcasts()
        shadowOf(app).clearStartedServices()
        val registered = RecordingMediaSessionShadow.broadcastReceiver
        val delivered =
            if (registered != null) {
                Intent(fillIn).setComponent(registered)
            } else {
                val pending = RecordingMediaSessionShadow.pendingReceiver
                assertNotNull("MediaSession must register a media button receiver", pending)
                pending!!.send(app, 0, fillIn)
                sentBroadcasts().lastOrNull()
                    ?: shadowOf(pending).savedIntent
            }
        val component = delivered.component
        assertNotNull("system media button has no receiver component", component)
        val resolved = app.packageManager.queryBroadcastReceivers(delivered, 0)
        assertTrue(
            "media button receiver must resolve through the manifest",
            resolved.any { it.activityInfo.name == component!!.className },
        )
        val receiver = Class.forName(component!!.className).getDeclaredConstructor().newInstance() as BroadcastReceiver
        receiver.onReceive(app, delivered)
        idle()
        return shadowOf(app).nextStartedService
    }

    @Test
    fun D_03_D_SYN_35_media_button_from_media_session_registration_resumes_saved_track_and_position() {
        startFirstServiceAndEndIt()
        val started = dispatchSystemMediaButton(KeyEvent.KEYCODE_MEDIA_PLAY)
        assertNotNull("media button from the real registration must start the service", started)
        assertEquals(
            ComponentName(app, PlaybackMediaButtonReceiver::class.java),
            RecordingMediaSessionShadow.broadcastReceiver,
        )
        assertEquals(ComponentName(app, PlaybackService::class.java), started!!.component)
        assertEquals(PlaybackService.ActionResume, started.action)
        assertTrue(started.getBooleanExtra(PlaybackService.RemoteExtra, false))

        val restarted = Robolectric.buildService(PlaybackService::class.java).create()
        controllers += restarted
        restarted.get().onStartCommand(started, 0, ++startId)
        await {
            val playing = PlaybackService.state.value as? PlaybackState.Playing
            playing?.item?.trackId == "a" && playing.positionMs >= savedPositionMs - 200L
        }
        val playing = PlaybackService.state.value as PlaybackState.Playing
        assertEquals("a", PlaybackService.queueState.value.currentTrackId)
        assertTrue("resumed at saved position, was ${playing.positionMs}", playing.positionMs >= savedPositionMs - 200L)
    }

    private fun installSignedPackage(
        name: String,
        uid: Int,
    ) {
        val pm = shadowOf(app.packageManager)
        val signature = Signature(byteArrayOf(1, 2, 3, 4))
        val info =
            PackageInfo().apply {
                packageName = name
                @Suppress("DEPRECATION")
                signatures = arrayOf(signature)
                applicationInfo = ApplicationInfo().apply { packageName = name }
            }
        pm.installPackage(info)
        pm.setPackagesForUid(uid, name)
    }

    private fun contextWithPackage(name: String): Context =
        object : ContextWrapper(app) {
            override fun getPackageName(): String = name
        }

    private fun resumptionService(): ServiceController<MediaResumptionService> =
        Robolectric.buildService(MediaResumptionService::class.java).create().also { resumers += it }

    private fun sessionOf(service: MediaResumptionService): MediaSession =
        MediaResumptionService::class.java
            .getDeclaredField("session")
            .apply { isAccessible = true }
            .get(service) as MediaSession

    private fun dispatchPlay(
        session: MediaSession,
        clientUid: Int,
    ) {
        val method =
            MediaSession::class.java
                .getDeclaredMethod(
                    "dispatchPlay",
                    MediaSessionManager.RemoteUserInfo::class.java,
                ).apply { isAccessible = true }
        method.invoke(session, MediaSessionManager.RemoteUserInfo("com.android.systemui", Process.myPid(), clientUid))
        idle()
    }

    @Test
    fun D_03_D_24_media_browser_discovery_and_binding_after_service_ends_resumes_saved_position() {
        startFirstServiceAndEndIt()
        val component = ComponentName(app, MediaResumptionService::class.java)
        val discovered =
            app.packageManager
                .queryIntentServices(
                    Intent(MediaBrowserService.SERVICE_INTERFACE).setPackage(app.packageName),
                    0,
                ).firstOrNull { it.serviceInfo.name == MediaResumptionService::class.java.name }
        assertNotNull("the resumption service must be discoverable as a MediaBrowserService", discovered)
        assertTrue("media browser service must be exported for System UI", discovered!!.serviceInfo.exported)

        val systemUiUid = 10042
        installSignedPackage("android", 1000)
        installSignedPackage("com.android.systemui", systemUiUid)
        ShadowBinder.setCallingUid(systemUiUid)
        ShadowBinder.setCallingPid(Process.myPid())

        val bound = resumptionService()
        val binder = bound.get().onBind(Intent(MediaBrowserService.SERVICE_INTERFACE).setComponent(component))
        assertNotNull("binding after service end must return the browser binder", binder)
        val bindIntent = Intent(MediaBrowserService.SERVICE_INTERFACE).setComponent(component)
        shadowOf(app).setComponentNameAndServiceForBindServiceForIntent(bindIntent, component, binder)
        shadowOf(app).setBindServiceCallsOnServiceConnectedDirectly(true)

        var connected = false
        var failed = false
        val browser =
            android.media.browse.MediaBrowser(
                contextWithPackage("com.android.systemui"),
                component,
                object : android.media.browse.MediaBrowser.ConnectionCallback() {
                    override fun onConnected() {
                        connected = true
                    }

                    override fun onConnectionFailed() {
                        failed = true
                    }
                },
                Bundle().apply { putBoolean(MediaBrowserService.BrowserRoot.EXTRA_RECENT, true) },
            )
        try {
            browser.connect()
            await { connected || failed }
            assertTrue("System UI browser connection failed", connected)
            assertFalse(failed)
            assertNotNull("resumption must expose the session token", browser.sessionToken)
            assertEquals(sessionOf(bound.get()).sessionToken, browser.sessionToken)

            val root = browser.root
            var children: List<android.media.browse.MediaBrowser.MediaItem>? = null
            browser.subscribe(
                root,
                object : android.media.browse.MediaBrowser.SubscriptionCallback() {
                    override fun onChildrenLoaded(
                        parentId: String,
                        list: List<android.media.browse.MediaBrowser.MediaItem>,
                    ) {
                        children = list
                    }
                },
            )
            await { children != null }
            val items = children!!
            assertEquals("only the last track is exposed", 1, items.size)
            val item = items.single()
            assertTrue("recent item must be playable", item.flags and android.media.browse.MediaBrowser.MediaItem.FLAG_PLAYABLE != 0)
            assertFalse(
                "recent item is not a library folder",
                item.flags and android.media.browse.MediaBrowser.MediaItem.FLAG_BROWSABLE != 0,
            )
            assertEquals("a", item.mediaId)
            assertEquals("Title a", item.description.title.toString())
            assertEquals("Artist", item.description.subtitle.toString())

            var otherChildren: List<android.media.browse.MediaBrowser.MediaItem>? = null
            var otherErrored = false
            browser.subscribe(
                "library",
                object : android.media.browse.MediaBrowser.SubscriptionCallback() {
                    override fun onChildrenLoaded(
                        parentId: String,
                        list: List<android.media.browse.MediaBrowser.MediaItem>,
                    ) {
                        otherChildren = list
                    }

                    override fun onError(id: String) {
                        otherErrored = true
                    }
                },
            )
            await { otherChildren != null || otherErrored }
            assertTrue("no library browsing", otherChildren.isNullOrEmpty())

            shadowOf(app).clearStartedServices()
            dispatchPlay(sessionOf(bound.get()), systemUiUid)
            val started = shadowOf(app).nextStartedService
            assertNotNull("Play must start the player on its own, not only through the binding", started)
            assertEquals(ComponentName(app, PlaybackService::class.java), started!!.component)
            assertEquals(PlaybackService.ActionResume, started.action)
            assertTrue(started.getBooleanExtra(PlaybackService.RemoteExtra, false))
            val player = Robolectric.buildService(PlaybackService::class.java).create()
            controllers += player
            player.get().onStartCommand(started, 0, ++startId)
            assertNotNull("foreground before restore", shadowOf(player.get()).lastForegroundNotification)

            // The last client leaves and Android destroys the bound-only service.
            browser.disconnect()
            resumers.remove(bound)
            bound.destroy()
            await {
                val playing = PlaybackService.state.value as? PlaybackState.Playing
                playing?.item?.trackId == "a" && playing.positionMs >= savedPositionMs - 200L
            }
            val playing = PlaybackService.state.value as PlaybackState.Playing
            assertEquals("a", PlaybackService.queueState.value.currentTrackId)
            assertTrue("resumed at saved position, was ${playing.positionMs}", playing.positionMs >= savedPositionMs - 200L)
        } finally {
            runCatching { browser.disconnect() }
        }
    }

    @Test
    fun D_03_D_24_media_browser_rejects_untrusted_callers() {
        val component = ComponentName(app, MediaResumptionService::class.java)
        val service = resumptionService()
        val binder = service.get().onBind(Intent(MediaBrowserService.SERVICE_INTERFACE).setComponent(component))
        assertNotNull("binding after service end must return the browser binder", binder)
        val evilUid = 10077
        installSignedPackage("com.example.evil", evilUid)
        ShadowBinder.setCallingUid(evilUid)
        ShadowBinder.setCallingPid(Process.myPid())
        shadowOf(app).setComponentNameAndServiceForBindServiceForIntent(
            Intent(MediaBrowserService.SERVICE_INTERFACE).setComponent(component),
            component,
            binder,
        )
        shadowOf(app).setBindServiceCallsOnServiceConnectedDirectly(true)
        var connected = false
        var failed = false
        val browser =
            android.media.browse.MediaBrowser(
                contextWithPackage("com.example.evil"),
                component,
                object : android.media.browse.MediaBrowser.ConnectionCallback() {
                    override fun onConnected() {
                        connected = true
                    }

                    override fun onConnectionFailed() {
                        failed = true
                    }
                },
                Bundle().apply { putBoolean(MediaBrowserService.BrowserRoot.EXTRA_RECENT, true) },
            )
        try {
            browser.connect()
            await { connected || failed }
            assertTrue("untrusted browser must be refused", failed)
            assertFalse("untrusted browser must not connect", connected)
        } finally {
            runCatching { browser.disconnect() }
        }
    }

    @Test
    fun D_03_D_SYN_35_media_button_receiver_is_private() {
        val receiver =
            app.packageManager.getReceiverInfo(
                ComponentName(app, PlaybackMediaButtonReceiver::class.java),
                0,
            )
        assertFalse("other apps must not be able to send media button commands", receiver.exported)
    }

    @Test
    fun D_03_D_SYN_35_playback_command_service_is_private() {
        val command = app.packageManager.getServiceInfo(ComponentName(app, PlaybackService::class.java), 0)
        assertFalse("other apps must not be able to send playback commands", command.exported)
        val browse = app.packageManager.getServiceInfo(ComponentName(app, MediaResumptionService::class.java), 0)
        assertEquals(
            "only the system may start or bind the exported browse service",
            "android.permission.MEDIA_CONTENT_CONTROL",
            browse.permission,
        )
        assertTrue(
            app.packageManager
                .queryIntentServices(
                    Intent(MediaBrowserService.SERVICE_INTERFACE).setPackage(app.packageName),
                    0,
                ).none { it.serviceInfo.name == PlaybackService::class.java.name },
        )
    }

    @Test
    fun D_03_U_TRAY_02_widget_added_after_the_player_ended_shows_the_saved_track_not_an_old_snapshot() {
        runBlocking {
            PlayerWidgetStore(app).save(PlayerWidgetSnapshot(trackId = "a", title = "Title a", playing = true))
            PlaybackSessionStore(app).save(
                PlaybackSession(
                    queue =
                        PlaybackQueueSnapshot(
                            originalTrackIds = listOf("a", "b"),
                            activeTrackIds = listOf("a", "b"),
                            currentIndex = 1,
                        ),
                    positionMs = savedPositionMs,
                    trackId = "b",
                ),
            )
        }
        val manager = shadowOf(AppWidgetManager.getInstance(app))
        manager.setAlwaysRecreateViewsDuringUpdate(true)
        val widgetId = manager.createWidget(PlayerWidgetProvider::class.java, R.layout.widget_player)
        val job = PlayerWidget.refresh(app)
        await { job.isCompleted }
        val view = manager.getViewFor(widgetId)
        assertEquals("Title b", view.findViewById<TextView>(R.id.widget_title).text.toString())
        shadowOf(app).clearStartedServices()
        view.findViewById<View>(R.id.widget_favorite).performClick()
        idle()
        assertEquals("b", shadowOf(app).nextStartedService.getStringExtra(PlaybackService.TrackIdExtra))
    }

    @Test
    fun D_03_D_24_a_refused_background_start_leaves_a_tap_to_resume() {
        startFirstServiceAndEndIt()
        val service = resumptionService().get()
        service.startPlayer = { throw IllegalStateException("background start not allowed") }
        dispatchPlay(sessionOf(service), 10042)
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        val offer = manager.getNotification(MediaResumptionService.ResumeNotificationId)
        assertNotNull("a refused start must leave the user a way to resume", offer)
        val tap = shadowOf(offer.contentIntent)
        assertTrue("only a foreground start keeps the player alive", tap.isForegroundService)
        assertEquals(ComponentName(app, PlaybackService::class.java), tap.savedIntent.component)
        assertEquals(PlaybackService.ActionResume, tap.savedIntent.action)
        assertTrue(tap.savedIntent.getBooleanExtra(PlaybackService.RemoteExtra, false))

        shadowOf(app).clearStartedServices()
        offer.contentIntent.send()
        idle()
        val started = shadowOf(app).nextStartedService
        assertNotNull("tapping the offer must start the player", started)
        assertEquals(ComponentName(app, PlaybackService::class.java), started!!.component)
        val player = Robolectric.buildService(PlaybackService::class.java).create()
        controllers += player
        assertEquals(null, manager.getNotification(MediaResumptionService.ResumeNotificationId))
        player.get().onStartCommand(started, 0, ++startId)
        await {
            val playing = PlaybackService.state.value as? PlaybackState.Playing
            playing?.item?.trackId == "a" && playing.positionMs >= savedPositionMs - 200L
        }
    }

    private fun refusePlayAndAssertMessage() {
        startFirstServiceAndEndIt()
        ShadowToast.reset()
        val service = resumptionService().get()
        service.startPlayer = { throw IllegalStateException("background start not allowed") }
        dispatchPlay(sessionOf(service), 10042)
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        assertEquals(null, manager.getNotification(MediaResumptionService.ResumeNotificationId))
        assertEquals(app.getString(R.string.playback_open_app_to_resume), ShadowToast.getTextOfLatestToast())
        val card = RecordingMediaSessionShadow.sessionActivity
        assertNotNull("the media card must be able to open the app", card)
        assertEquals(ComponentName(app, MainActivity::class.java), shadowOf(card).savedIntent.component)
    }

    @Test
    fun D_03_D_24_a_refused_start_with_app_notifications_off_says_to_open_the_app() {
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        manager.setNotificationsEnabled(false)
        try {
            refusePlayAndAssertMessage()
        } finally {
            manager.setNotificationsEnabled(true)
        }
    }

    @Test
    fun D_03_D_24_a_refused_start_with_the_playback_channel_blocked_says_to_open_the_app() {
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.deleteNotificationChannel("playback")
        manager.createNotificationChannel(
            NotificationChannel("playback", "Playback", NotificationManager.IMPORTANCE_NONE),
        )
        try {
            refusePlayAndAssertMessage()
        } finally {
            manager.deleteNotificationChannel("playback")
        }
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

/** Records what the real MediaSession registration was given, like the system server holds it. */
@Implements(MediaSession::class)
class RecordingMediaSessionShadow {
    @Implementation
    fun setMediaButtonReceiver(pendingIntent: PendingIntent?) {
        pendingReceiver = pendingIntent
    }

    @Implementation
    fun setSessionActivity(pendingIntent: PendingIntent?) {
        sessionActivity = pendingIntent
    }

    @Implementation
    fun setMediaButtonBroadcastReceiver(component: ComponentName?) {
        broadcastReceiver = component
    }

    companion object {
        @Volatile var broadcastReceiver: ComponentName? = null

        @Volatile var pendingReceiver: PendingIntent? = null

        @Volatile var sessionActivity: PendingIntent? = null

        fun reset() {
            broadcastReceiver = null
            pendingReceiver = null
            sessionActivity = null
        }
    }
}
