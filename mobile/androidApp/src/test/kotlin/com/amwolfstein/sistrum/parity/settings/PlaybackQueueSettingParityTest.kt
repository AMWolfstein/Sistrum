package com.amwolfstein.sistrum.parity.settings

import android.content.Intent
import android.os.Looper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import com.amwolfstein.sistrum.library.storage.BootstrapStatus
import com.amwolfstein.sistrum.parity.audio.render
import com.amwolfstein.sistrum.parity.audio.wav
import com.amwolfstein.sistrum.parity.storage.StartupGateApplication
import com.amwolfstein.sistrum.parity.support.PlaybackStateResetRule
import com.amwolfstein.sistrum.parity.support.awaitCondition
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.player.PlaybackCollectionKind
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackLibrary
import com.amwolfstein.sistrum.player.PlaybackPreferences
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackSession
import com.amwolfstein.sistrum.player.PlaybackSessionStore
import com.amwolfstein.sistrum.player.playbackPreferencesDataStore
import com.amwolfstein.sistrum.player.trackIdOrNull
import com.amwolfstein.sistrum.settings.PreferenceStorage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
import java.io.IOException
import java.util.concurrent.TimeUnit

/** D-APP/U-SET behavior: changing the queue size changes the live playback queue. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = StartupGateApplication::class, manifest = Config.NONE)
class PlaybackQueueSettingParityTest {
    @get:Rule val playbackStateReset = PlaybackStateResetRule()
    private val app get() = RuntimeEnvironment.getApplication() as StartupGateApplication
    private var service: ServiceController<PlaybackService>? = null
    private val TestMaxQueueSizeKey = intPreferencesKey("max_queue_size")

    @Before
    fun setUp() {
        // These flows are process-wide; an earlier test class can leave values behind.
        PlaybackService.state.value = com.amwolfstein.sistrum.player.PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        PlaybackService.maxQueueSize.value = com.amwolfstein.sistrum.player.MaxPlaybackQueueSize
        app.releaseStartup()
        await { app.bootstrap.status.value is BootstrapStatus.Ready }
        runBlocking { PlaybackPreferences(app).setMaxQueueSize(1_000) }
        val file = File(app.filesDir, "queue-setting.wav")
        wav(file, 30 * 48_000, 4096)
        val items =
            (0 until 150).associate { index ->
                "queue-$index" to PlaybackItem("queue-$index", "Track $index", "Artist", file.absolutePath)
            }
        initializeLibrary(items)
    }

    private fun initializeLibrary(items: Map<String, PlaybackItem>) {
        AndroidPlaybackRuntime.initialize(
            app,
            object : PlaybackLibrary {
                override suspend fun item(trackId: String) = items[trackId]

                override suspend fun items(trackIds: List<String>) = trackIds.mapNotNull(items::get)

                override suspend fun availableTrackIds(trackIds: Collection<String>) = trackIds.filter(items::containsKey).toSet()

                override suspend fun libraryItems(
                    offset: Int,
                    limit: Int,
                ) = items.values.toList()

                override suspend fun albumItems(albumId: String) = items.values.toList()

                override suspend fun artistItems(artistId: String) = items.values.toList()

                override suspend fun genreItems(genreId: String) = emptyList<PlaybackItem>()

                override suspend fun composerItems(composerId: String) = emptyList<PlaybackItem>()

                override suspend fun sampleItems(limit: Int) = items.values.take(limit)
            },
        )
    }

    @After
    fun tearDown() {
        val stopped = service?.get()
        service?.destroy()
        service = null
        PlaybackService.state.value = com.amwolfstein.sistrum.player.PlaybackState.Idle
        PlaybackService.queueState.value =
            com.amwolfstein.sistrum.player
                .PlaybackQueueSnapshot()
        PlaybackService.maxQueueSize.value = com.amwolfstein.sistrum.player.MaxPlaybackQueueSize
        runBlocking { PlaybackPreferences(app).setMaxQueueSize(com.amwolfstein.sistrum.player.MaxPlaybackQueueSize) }
        if (stopped != null) {
            runBlocking { withTimeout(5_000) { stopped.awaitDestroyCleanupForTest() } }
        }
        app.storage.close()
    }

    @Test
    fun U_SET_01_T019_shrinking_a_wrapping_queue_replaces_the_stale_preload() {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        val ids = (0 until 150).map { "queue-$it" }.toTypedArray()
        service!!.get().onStartCommand(
            PlaybackService
                .intent(app, PlaybackService.ActionPlay)
                .putExtra(PlaybackService.TrackIdsExtra, ids)
                .putExtra(PlaybackService.StartIndexExtra, 149),
            0,
            1,
        )
        service!!.get().onStartCommand(
            PlaybackService
                .intent(app, PlaybackService.ActionSetRepeat)
                .putExtra(PlaybackService.RepeatModeExtra, "All"),
            0,
            2,
        )
        await {
            PlaybackService.state.value is com.amwolfstein.sistrum.player.PlaybackState.Playing &&
                PlaybackService.state.value.trackIdOrNull() == "queue-149"
        }
        await { service!!.get().preloadedTrackIdForTest() == "queue-0" }

        runBlocking { PlaybackPreferences(app).setMaxQueueSize(100) }
        await { PlaybackService.maxQueueSize.value == 100 }
        await { PlaybackService.queueState.value.activeTrackIds.size == 100 }
        await { service!!.get().preloadedTrackIdForTest() == "queue-50" }
        assertEquals("queue-149", PlaybackService.state.value.trackIdOrNull())
        assertEquals(
            "queue-50",
            PlaybackService.queueState.value.activeTrackIds
                .first(),
        )
    }

    @Test
    fun U_SET_02_T019_a_saved_session_is_not_replaced_by_the_queue_size_preference() =
        runBlocking {
            val ids = (0 until 150).map { "queue-$it" }
            val snapshot =
                PlaybackQueueSnapshot(
                    originalTrackIds = ids,
                    activeTrackIds = ids,
                    currentIndex = 0,
                    repeatMode = com.amwolfstein.sistrum.player.RepeatMode.All,
                )
            PlaybackSessionStore(app).save(
                PlaybackSession(queue = snapshot, trackId = "queue-0", positionMs = 1_000L, maxQueueSize = 500),
            )
            PlaybackPreferences(app).setMaxQueueSize(500)
            service = Robolectric.buildService(PlaybackService::class.java).create()
            await { PlaybackService.queueState.value.activeTrackIds.size == 150 }
            assertEquals(500, PlaybackService.maxQueueSize.value)
            val stored = PlaybackSessionStore(app).load()
            assertEquals(150, stored?.queue?.activeTrackIds?.size)
            assertEquals("queue-0", stored?.trackId)
            Unit
        }

    @Test
    fun U_SET_02_T019_a_size_preference_arriving_after_create_keeps_the_restoring_queue() =
        runBlocking {
            val ids = (0 until 150).map { "queue-$it" }
            val snapshot =
                PlaybackQueueSnapshot(
                    originalTrackIds = ids,
                    activeTrackIds = ids,
                    currentIndex = 0,
                    repeatMode = com.amwolfstein.sistrum.player.RepeatMode.All,
                )
            PlaybackSessionStore(app).save(PlaybackSession(queue = snapshot, trackId = "queue-0", maxQueueSize = 500))
            PlaybackPreferences(app).setMaxQueueSize(1_000)
            val release = createServiceWithHeldRestore()
            // The preference changes while restore is in flight.
            PlaybackPreferences(app).setMaxQueueSize(500)
            release.complete(Unit)
            await { PlaybackService.queueState.value.activeTrackIds.size == 150 }
            await { PlaybackService.maxQueueSize.value == 500 }
            assertEquals(
                150,
                PlaybackSessionStore(app)
                    .load()
                    ?.queue
                    ?.activeTrackIds
                    ?.size,
            )
            Unit
        }

    @Test
    fun U_SET_02_T019_a_size_preference_cannot_publish_or_persist_before_restore_finishes() =
        runBlocking {
            val store = ControlledPreferencesStore()
            PlaybackPreferences(app, store).setMaxQueueSize(100)
            val release = createServiceWithHeldSessionLoad(savedTracks = 150, store = store)
            val unpublishedQueue = PlaybackService.queueState.value

            // Restore is still before settingsRestored. A settings preference is read and
            // handled, proving preference collection is active while the early guard holds.
            PlaybackPreferences(app, store).setCrossfadeSeconds(7)
            await { PlaybackService.crossfadeSeconds.value == 7 }
            assertEquals(
                "the early queue limit must stay unchanged before settingsRestored",
                com.amwolfstein.sistrum.player.MaxPlaybackQueueSize,
                PlaybackService.maxQueueSize.value,
            )
            assertSame(
                "size preference handling must not publish an empty queue before restore adopts the session",
                unpublishedQueue,
                PlaybackService.queueState.value,
            )
            assertEquals(
                150,
                PlaybackSessionStore(app)
                    .load()
                    ?.queue
                    ?.activeTrackIds
                    ?.size,
            )

            release.complete(Unit)
            await { PlaybackService.queueState.value.activeTrackIds.size == 100 }
            assertEquals(100, PlaybackService.maxQueueSize.value)
            await {
                runBlocking {
                    PlaybackSessionStore(app)
                        .load()
                        ?.queue
                        ?.activeTrackIds
                        ?.size
                } == 100
            }
            Unit
        }

    @Test
    fun U_SET_02_T019_a_promotion_between_the_check_and_cancel_is_still_consumed() {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        service!!.get().onStartCommand(
            PlaybackService
                .intent(app, PlaybackService.ActionPlay)
                .putExtra(PlaybackService.TrackIdsExtra, arrayOf("queue-0", "queue-1", "queue-2")),
            0,
            1,
        )
        await {
            PlaybackService.state.value is com.amwolfstein.sistrum.player.PlaybackState.Playing &&
                PlaybackService.state.value.trackIdOrNull() == "queue-0"
        }
        await { service!!.get().preloadedTrackIdForTest() == "queue-1" }
        // Move next to the gapless boundary so the render-driven promotion
        // below takes a few blocks instead of decoding half a minute of audio.
        service!!.get().onStartCommand(
            PlaybackService
                .intent(app, PlaybackService.ActionSeek)
                .putExtra(PlaybackService.PositionMsExtra, 29_950L)
                .putExtra(PlaybackService.TrackIdExtra, "queue-0"),
            0,
            2,
        )
        await {
            PlaybackService.state.value.trackIdOrNull() == "queue-0" &&
                (PlaybackService.state.value as? com.amwolfstein.sistrum.player.PlaybackState.Playing)?.positionMs == 29_950L
        }
        var promoted = false
        app.playbackDependencies.beforeQueueResizePreloadRelease = {
            val decoder = service!!.get().decoderForTest()!!
            val deadline = System.nanoTime() + 10_000_000_000L
            while (decoder.hasPreloaded() && System.nanoTime() < deadline) {
                decoder.render(4096)
                Thread.sleep(2)
            }
            promoted = !decoder.hasPreloaded()
        }
        runBlocking { PlaybackPreferences(app).setMaxQueueSize(500) }
        await { PlaybackService.maxQueueSize.value == 500 }
        await { promoted && PlaybackService.state.value.trackIdOrNull() == "queue-1" }
        await { service!!.get().preloadedTrackIdForTest() == "queue-2" }
    }

    @Test
    fun U_SET_01_T019_queue_size_setting_changes_and_persists_live_playback() {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        val ids = (0 until 150).map { "queue-$it" }.toTypedArray()
        service!!.get().onStartCommand(
            PlaybackService
                .intent(app, PlaybackService.ActionAppend)
                .putExtra(PlaybackService.TrackIdsExtra, ids),
            0,
            1,
        )
        await { PlaybackService.queueState.value.activeTrackIds.size == 150 }
        assertEquals(1_000, PlaybackService.maxQueueSize.value)

        runBlocking { PlaybackPreferences(app).setMaxQueueSize(100) }

        await { PlaybackService.maxQueueSize.value == 100 }
        await { PlaybackService.queueState.value.activeTrackIds.size == 100 }
        assertEquals(100, PlaybackService.maxQueueSize.value)
        await { runBlocking { PlaybackSessionStore(app).load()?.maxQueueSize } == 100 }
        assertTrue(PlaybackService.queueState.value.activeTrackIds.size <= 100)
    }

    @Test
    fun U_SET_02_T019_a_stale_size_preference_cannot_trim_the_restored_queue() =
        runBlocking {
            val store = ControlledPreferencesStore()
            val ids = (0 until 150).map { "queue-$it" }
            val snapshot = PlaybackQueueSnapshot(originalTrackIds = ids, activeTrackIds = ids, currentIndex = 0)
            PlaybackSessionStore(app).save(
                PlaybackSession(queue = snapshot, trackId = "queue-0", positionMs = 1_000L, maxQueueSize = 500),
            )
            app.playbackDependencies.preferencesStore = store
            service = Robolectric.buildService(PlaybackService::class.java).create()
            // Let restore adopt the non-empty queue under its saved limit before the stale preference arrives.
            await { store.activeCollectors == 3 }
            await { PlaybackService.queueState.value.activeTrackIds.size == 150 }
            assertEquals(500, PlaybackService.maxQueueSize.value)
            val mutex =
                service!!
                    .get()
                    .javaClass
                    .getDeclaredField("commandMutex")
                    .apply { isAccessible = true }
                    .get(service!!.get()) as Mutex
            val staleDeliveries =
                java.util.concurrent.atomic
                    .AtomicInteger()
            store.observeDeliveries { preferences ->
                if (preferences[TestMaxQueueSizeKey] == 100) staleDeliveries.incrementAndGet()
            }

            // Hold the handler lock while every active collector receives the old value 100.
            mutex.lock()
            try {
                PlaybackPreferences(app, store).setMaxQueueSize(100)
                await { staleDeliveries.get() >= store.activeCollectors }
                // Replace 100 with 1000 before the stale emission is handled; the handler must re-read.
                PlaybackPreferences(app, store).setMaxQueueSize(1_000)
            } finally {
                mutex.unlock()
            }
            await { PlaybackService.maxQueueSize.value == 1_000 }
            await { runBlocking { PlaybackSessionStore(app).load()?.maxQueueSize } == 1_000 }
            // The stale 100 handler runs against the adopted 150-track queue: applying it
            // would trim/publish 100 tracks, so all three assertions below would fail.
            assertEquals(150, PlaybackService.queueState.value.activeTrackIds.size)
            assertEquals(1_000, PlaybackService.maxQueueSize.value)
            val stored = PlaybackSessionStore(app).load()
            assertEquals(150, stored?.queue?.activeTrackIds?.size)
            Unit
        }

    @Test
    fun D_PLAY_32_U_SET_02_T019_a_limit_raised_during_restore_keeps_the_whole_saved_queue() =
        runBlocking {
            val release = createServiceWithHeldAdoption(savedTracks = 150, currentIndex = 120)
            PlaybackPreferences(app).setMaxQueueSize(1_000)
            release.complete(Unit)
            await { PlaybackService.queueState.value.currentTrackId == "queue-120" }
            assertEquals(150, PlaybackService.queueState.value.activeTrackIds.size)
            assertEquals(1_000, PlaybackService.maxQueueSize.value)
            await { runBlocking { PlaybackSessionStore(app).load()?.maxQueueSize } == 1_000 }
            val stored = PlaybackSessionStore(app).load()
            assertEquals(150, stored?.queue?.activeTrackIds?.size)
            assertEquals("queue-120", stored?.trackId)
            assertEquals(1_000L, stored?.positionMs)
        }

    @Test
    fun U_SET_02_T019_a_selection_during_restore_uses_a_limit_raised_during_restore() =
        runBlocking {
            createServiceWithHeldAdoption(savedTracks = 3, currentIndex = 0)
            PlaybackPreferences(app).setMaxQueueSize(1_000)
            await { PlaybackService.maxQueueSize.value == 1_000 }
            service!!.get().onStartCommand(
                PlaybackService
                    .intent(app, PlaybackService.ActionPlay)
                    .putExtra(PlaybackService.TrackIdsExtra, (0 until 150).map { "queue-$it" }.toTypedArray()),
                0,
                1,
            )
            await { PlaybackService.queueState.value.activeTrackIds.size >= 100 }
            assertEquals(150, PlaybackService.queueState.value.activeTrackIds.size)
        }

    @Test
    fun D_PLAY_32_U_SET_02_T019_a_limit_lowered_during_restore_keeps_the_current_track() =
        runBlocking {
            val release = createServiceWithHeldAdoption(savedTracks = 150, currentIndex = 120, limit = 1_000)
            PlaybackPreferences(app).setMaxQueueSize(100)
            release.complete(Unit)
            await { PlaybackService.queueState.value.currentTrackId == "queue-120" }
            assertEquals(100, PlaybackService.queueState.value.activeTrackIds.size)
            await {
                runBlocking {
                    PlaybackSessionStore(app)
                        .load()
                        ?.queue
                        ?.activeTrackIds
                        ?.size
                } == 100
            }
            val stored = PlaybackSessionStore(app).load()
            assertEquals("queue-120", stored?.trackId)
            assertEquals(1_000L, stored?.positionMs)
        }

    @Test
    fun U_SET_02_T019_a_limit_lowered_before_play_commits_keeps_the_tapped_track() =
        changeLimitBeforeCommit(1_000, 100, PlaybackService.ActionPlay, expected = 100, current = "queue-120") {
            putExtra(PlaybackService.TrackIdsExtra, (0 until 150).map { "queue-$it" }.toTypedArray())
            putExtra(PlaybackService.StartIndexExtra, 120)
        }

    @Test
    fun U_SET_02_T019_a_limit_raised_before_play_album_commits_fills_the_queue() =
        changeLimitBeforeCommit(100, 1_000, PlaybackService.ActionPlayAlbum, expected = 150, current = "queue-120") {
            putExtra(PlaybackService.AlbumIdExtra, "all")
            putExtra(PlaybackService.TrackIdExtra, "queue-120")
        }

    @Test
    fun U_SET_02_T019_a_limit_lowered_before_play_collection_commits_keeps_the_tapped_track() =
        changeLimitBeforeCommit(1_000, 100, PlaybackService.ActionPlayCollection, expected = 100, current = "queue-120") {
            putExtra(PlaybackService.CollectionKindExtra, PlaybackCollectionKind.Artist.raw)
            putExtra(PlaybackService.CollectionIdExtra, "all")
            putExtra(PlaybackService.TrackIdExtra, "queue-120")
        }

    @Test
    fun U_SET_02_T019_a_limit_raised_before_library_shuffle_commits_fills_the_queue() =
        changeLimitBeforeCommit(100, 1_000, PlaybackService.ActionShuffleLibrary, expected = 150, current = null) {}

    /** Holds a selection after it resolved, saves another limit, then lets it commit. */
    private fun changeLimitBeforeCommit(
        limit: Int,
        changed: Int,
        action: String,
        expected: Int,
        current: String?,
        extras: Intent.() -> Unit,
    ) = runBlocking {
        PlaybackPreferences(app).setMaxQueueSize(limit)
        forgetSavedSession()
        val resolved = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val controller = Robolectric.buildService(PlaybackService::class.java)
        app.playbackDependencies.beforeSelectionCommit = {
            resolved.complete(Unit)
            release.await()
        }
        service = controller.create()
        await { PlaybackService.maxQueueSize.value == limit }
        service!!.get().onStartCommand(PlaybackService.intent(app, action).apply(extras), 0, 1)
        await { resolved.isCompleted }
        PlaybackPreferences(app).setMaxQueueSize(changed)
        await { PlaybackService.maxQueueSize.value == changed }
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        release.complete(Unit)
        await {
            val queue = PlaybackService.queueState.value
            queue.activeTrackIds.size == expected && (current == null || queue.currentTrackId == current)
        }
    }

    private suspend fun forgetSavedSession() {
        PlaybackSessionStore(app).save(PlaybackSession(queue = PlaybackQueueSnapshot()))
    }

    /** A service that read [limit] and validated its saved queue, but has not adopted it. */
    private suspend fun createServiceWithHeldAdoption(
        savedTracks: Int,
        currentIndex: Int,
        limit: Int? = 100,
        store: DataStore<Preferences>? = null,
    ): CompletableDeferred<Unit> {
        val ids = (0 until savedTracks).map { "queue-$it" }
        val snapshot = PlaybackQueueSnapshot(originalTrackIds = ids, activeTrackIds = ids, currentIndex = currentIndex)
        PlaybackSessionStore(app).save(
            PlaybackSession(queue = snapshot, trackId = "queue-$currentIndex", positionMs = 1_000L, maxQueueSize = 500),
        )
        store?.let { app.playbackDependencies.preferencesStore = it }
        if (limit != null) {
            if (store != null) {
                PlaybackPreferences(app, store).setMaxQueueSize(limit)
            } else {
                PlaybackPreferences(app).setMaxQueueSize(limit)
            }
        }
        val validated = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val controller = Robolectric.buildService(PlaybackService::class.java)
        app.playbackDependencies.beforeRestoredQueueAdopt = {
            validated.complete(Unit)
            release.await()
        }
        service = controller.create()
        await { validated.isCompleted }
        return release
    }

    @Test
    fun D_PLAY_32_U_SET_02_T019_an_unreadable_preference_file_keeps_the_saved_session() =
        runBlocking {
            val ids = (0 until 150).map { "queue-$it" }
            val snapshot = PlaybackQueueSnapshot(originalTrackIds = ids, activeTrackIds = ids, currentIndex = 3)
            PlaybackSessionStore(app).save(
                PlaybackSession(queue = snapshot, trackId = "queue-3", positionMs = 1_000L, maxQueueSize = 500),
            )
            val controller = Robolectric.buildService(PlaybackService::class.java)
            val store = BreakableStore()
            app.playbackDependencies.preferencesStore = store
            service = controller.create()
            await { PlaybackService.queueState.value.activeTrackIds.size == 150 }
            await { store.reads.get() > 0 }
            assertEquals(500, PlaybackService.maxQueueSize.value)
            val stored = PlaybackSessionStore(app).load()
            assertEquals(150, stored?.queue?.activeTrackIds?.size)
            assertEquals("queue-3", stored?.trackId)
            assertEquals(1_000L, stored?.positionMs)
        }

    @Test
    fun U_SET_02_T019_a_lower_limit_that_keeps_the_next_track_keeps_its_prepared_deck() {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        service!!.get().onStartCommand(
            PlaybackService
                .intent(app, PlaybackService.ActionPlay)
                .putExtra(PlaybackService.TrackIdsExtra, arrayOf("queue-0", "queue-1", "queue-2")),
            0,
            1,
        )
        await { service!!.get().preloadedTrackIdForTest() == "queue-1" }
        val deck = service!!.get().decoderForTest()!!.preloadedDeckId

        runBlocking { PlaybackPreferences(app).setMaxQueueSize(500) }
        await { PlaybackService.maxQueueSize.value == 500 }

        assertEquals("queue-1", service!!.get().preloadedTrackIdForTest())
        assertEquals(deck, service!!.get().decoderForTest()!!.preloadedDeckId)
    }

    @Test
    fun U_SET_02_T019_the_first_play_without_a_session_uses_the_saved_limit() {
        runBlocking { PlaybackPreferences(app).setMaxQueueSize(2_000) }
        val file = File(app.filesDir, "queue-setting.wav")
        val items =
            (0 until 1_500).associate { index ->
                "queue-$index" to PlaybackItem("queue-$index", "Track $index", "Artist", file.absolutePath)
            }
        initializeLibrary(items)
        runBlocking { forgetSavedSession() }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        service!!.get().onStartCommand(
            PlaybackService
                .intent(app, PlaybackService.ActionPlay)
                .putExtra(PlaybackService.TrackIdsExtra, items.keys.toTypedArray()),
            0,
            1,
        )
        // An earlier test's queue can still be published; wait for this one.
        await { PlaybackService.queueState.value.activeTrackIds.size > 150 }
        assertEquals(1_500, PlaybackService.queueState.value.activeTrackIds.size)
        assertEquals(2_000, PlaybackService.maxQueueSize.value)
    }

    @Test
    fun U_SET_02_T019_a_failed_save_is_reported_and_a_later_save_applies_in_the_same_service() =
        runBlocking {
            val store = BreakableStore()
            val controller = Robolectric.buildService(PlaybackService::class.java)
            app.playbackDependencies.preferencesStore = store
            service = controller.create()
            await { store.reads.get() > 0 }
            val failure = async(start = CoroutineStart.UNDISPATCHED) { PreferenceStorage.failedSaves.first() }
            assertFalse(PlaybackPreferences(app, store).setMaxQueueSize(500))
            withTimeout(5_000) { failure.await() }

            store.broken = false
            assertTrue(PlaybackPreferences(app, store).setMaxQueueSize(500))
            await { PlaybackService.maxQueueSize.value == 500 }
        }

    /** The real playback store, with reads and writes that can be made to fail. */
    private inner class BreakableStore : DataStore<Preferences> {
        @Volatile var broken = true
        val reads =
            java.util.concurrent.atomic
                .AtomicInteger()
        private val real = app.playbackPreferencesDataStore

        override val data: Flow<Preferences> =
            flow {
                reads.incrementAndGet()
                if (broken) throw IOException("unreadable")
                emitAll(real.data)
            }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            if (broken) throw IOException("unwritable")
            return real.updateData(transform)
        }
    }

    /**
     * Test-owned preferences store: the service reads real-shaped snapshots from a state
     * the test controls, and each collector delivery is observable before downstream handling.
     */
    private class ControlledPreferencesStore : DataStore<Preferences> {
        private val state = MutableStateFlow<Preferences>(emptyPreferences())
        private val writeLock = Mutex()
        private val active =
            java.util.concurrent.atomic
                .AtomicInteger()

        @Volatile private var onDeliver: ((Preferences) -> Unit)? = null
        val activeCollectors: Int get() = active.get()

        fun observeDeliveries(observer: (Preferences) -> Unit) {
            onDeliver = observer
        }

        override val data: Flow<Preferences> =
            flow {
                active.incrementAndGet()
                try {
                    state.collect { preferences ->
                        onDeliver?.invoke(preferences)
                        emit(preferences)
                    }
                } finally {
                    active.decrementAndGet()
                }
            }

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            writeLock.withLock {
                transform(state.value).also { state.value = it }
            }
    }

    private suspend fun createServiceWithHeldSessionLoad(
        savedTracks: Int,
        store: DataStore<Preferences>,
    ): CompletableDeferred<Unit> {
        val ids = (0 until savedTracks).map { "queue-$it" }
        val snapshot = PlaybackQueueSnapshot(originalTrackIds = ids, activeTrackIds = ids, currentIndex = 0)
        PlaybackSessionStore(app).save(
            PlaybackSession(queue = snapshot, trackId = "queue-0", positionMs = 1_000L, maxQueueSize = 500),
        )
        app.playbackDependencies.preferencesStore = store
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val controller = Robolectric.buildService(PlaybackService::class.java)
        app.playbackDependencies.beforeSessionLoad = {
            entered.complete(Unit)
            release.await()
        }
        service = controller.create()
        await { entered.isCompleted }
        return release
    }

    private suspend fun createServiceWithHeldRestore(): CompletableDeferred<Unit> {
        val restoring = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val controller = Robolectric.buildService(PlaybackService::class.java)
        app.playbackDependencies.beforeSessionLoad = {
            restoring.complete(Unit)
            release.await()
        }
        service = controller.create()
        withTimeout(10_000) { restoring.await() }
        return release
    }

    private fun await(condition: () -> Boolean) =
        awaitCondition(
            timeoutMs = 10_000,
            message = "Timed out with queue=${PlaybackService.queueState.value.activeTrackIds.size} max=${PlaybackService.maxQueueSize.value}",
            condition = condition,
        )
}
