package com.amwolfstein.sistrum.parity.playback

import android.content.Intent
import android.os.Looper
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.library.scan.ForegroundScanOwner
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.storage.BootstrapStatus
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.parity.scan.FakeArtwork
import com.amwolfstein.sistrum.parity.scan.FakeExtractor
import com.amwolfstein.sistrum.parity.scan.FakeLibraryFiles
import com.amwolfstein.sistrum.parity.scan.FakeScheduling
import com.amwolfstein.sistrum.parity.scan.TestLibraryClock
import com.amwolfstein.sistrum.parity.scan.scanFile
import com.amwolfstein.sistrum.parity.storage.StartupGateApplication
import com.amwolfstein.sistrum.parity.support.PlaybackStateResetRule
import com.amwolfstein.sistrum.parity.support.awaitCondition
import com.amwolfstein.sistrum.parity.support.idleMainLooper
import com.amwolfstein.sistrum.parity.support.joinBounded
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.player.ArtworkCrossfadeTransition
import com.amwolfstein.sistrum.player.CrossfadeDisabledSeconds
import com.amwolfstein.sistrum.player.LocalPlaybackLibrary
import com.amwolfstein.sistrum.player.MaxPlaybackQueueSize
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackLibrary
import com.amwolfstein.sistrum.player.PlaybackLibraryEvents
import com.amwolfstein.sistrum.player.PlaybackLyricsState
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackSession
import com.amwolfstein.sistrum.player.PlaybackSessionStore
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.player.RepeatMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import org.robolectric.shadows.ShadowPowerManager
import java.io.File
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Drives the real playback service commands over a gated application graph.
 * Decoding fails on the host, so the queue, saved session and wake-lock wiring
 * are the observable production state these cases assert.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = StartupGateApplication::class, manifest = Config.NONE)
class PlaybackServiceCommandTest {
    @get:Rule val playbackStateReset = PlaybackStateResetRule()
    private var playback: ServiceController<PlaybackService>? = null
    private val scanners = mutableListOf<LibraryService>()
    private val startId = AtomicInteger(0)
    private lateinit var store: PlaybackSessionStore

    @Before
    fun setUp() {
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        store = PlaybackSessionStore(app())
        runBlocking { store.clear() }
    }

    @After
    fun tearDown() {
        playback?.destroy()
        playback = null
        scanners.forEach { scanner -> runBlocking { runCatching { scanner.shutdown() } } }
        scanners.clear()
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
    }

    private fun app(): StartupGateApplication = RuntimeEnvironment.getApplication() as StartupGateApplication

    private fun idle() = idleMainLooper()

    private fun awaitCondition(
        timeoutSeconds: Long = 15,
        condition: () -> Boolean,
    ) = awaitCondition(
        timeoutMs = timeoutSeconds * 1_000,
        message = "condition did not become true; state=${PlaybackService.state.value}",
        condition = condition,
    )

    private fun startApp() {
        app().releaseStartup()
        awaitCondition { app().bootstrap.status.value is BootstrapStatus.Ready }
    }

    private fun startPlayback(): PlaybackService {
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        playback = controller
        return controller.get()
    }

    private fun stopPlayback() {
        playback?.destroy()
        playback = null
    }

    private fun recordStates(): Pair<MutableList<PlaybackState>, Job> {
        val states = Collections.synchronizedList(mutableListOf<PlaybackState>())
        val job =
            CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
                PlaybackService.state.collect { states += it }
            }
        return states to job
    }

    private fun command(
        service: PlaybackService,
        action: String,
        edit: Intent.() -> Unit = {},
    ): Job? {
        val scope =
            service.javaClass
                .getDeclaredField("scope")
                .apply { isAccessible = true }
                .get(service) as CoroutineScope
        val scopeJob = scope.coroutineContext[Job]!!
        val before = scopeJob.children.toSet()
        service.onStartCommand(
            PlaybackService.intent(app(), action).apply(edit),
            0,
            startId.incrementAndGet(),
        )
        return scopeJob.children.firstOrNull { it !in before }
    }

    private fun join(
        job: Job,
        what: String = "command",
    ) {
        joinBounded(job, timeoutMs = 10_000, message = "Timed out waiting for $what")
        idle()
    }

    private fun restoreJob(service: PlaybackService): Job =
        service.javaClass
            .getDeclaredField("restoreJob")
            .apply { isAccessible = true }
            .get(service) as Job

    private fun queue() = PlaybackService.queueState.value

    private fun session(): PlaybackSession? = runBlocking { store.load() }

    private var realAudioPath: String? = null

    private fun item(id: String) =
        PlaybackItem(
            trackId = id,
            title = id,
            artist = id,
            audioPath = realAudioPath ?: "/Music/$id.flac",
            albumId = "album",
        )

    private fun useFakeLibrary(
        vararg ids: String,
        gate: java.util.concurrent.CountDownLatch? = null,
        realAudio: Boolean = false,
    ): FakePlaybackLibrary {
        realAudioPath =
            if (realAudio) {
                val file = File(app().filesDir, "command-test.wav")
                com.amwolfstein.sistrum.parity.audio
                    .wav(file, 96_000, 4096)
                file.absolutePath
            } else {
                null
            }
        val library = FakePlaybackLibrary(ids.associateWith(::item), gate)
        AndroidPlaybackRuntime.initialize(app(), library)
        return library
    }

    /** The event case runs the real local tables, independent of an earlier fake library. */
    private fun useLocalLibrary() {
        val application = app()
        AndroidPlaybackRuntime.initialize(
            application,
            LocalPlaybackLibrary(
                context = application,
                repository = LocalLibraryRepository(application.storage.database),
                artwork = DiskArtworkCache(File(application.filesDir, "artwork")),
            ),
        )
    }

    private class FakePlaybackLibrary(
        items: Map<String, PlaybackItem>,
        private val gate: java.util.concurrent.CountDownLatch? = null,
    ) : PlaybackLibrary {
        val tracks = LinkedHashMap(items)

        /** Opens once restore validation has reached the gate. */
        val gateEntered = java.util.concurrent.CountDownLatch(1)

        /** Set to hold a lookup after it has read which IDs are available. */
        var holdAfterRead: java.util.concurrent.CountDownLatch? = null
        val idsRead = java.util.concurrent.CountDownLatch(1)

        /** A request naming [slowId] blocks until [slowLookup] opens. */
        var slowId: String? = null
        val slowLookup = java.util.concurrent.CountDownLatch(1)
        val slowStarted = java.util.concurrent.CountDownLatch(1)

        override suspend fun item(trackId: String): PlaybackItem? = tracks[trackId]

        override suspend fun items(trackIds: List<String>): List<PlaybackItem> {
            if (slowId in trackIds) {
                slowStarted.countDown()
                slowLookup.await(10, TimeUnit.SECONDS)
            }
            return trackIds.mapNotNull(tracks::get)
        }

        override suspend fun availableTrackIds(trackIds: Collection<String>): Set<String> {
            gate?.let {
                gateEntered.countDown()
                it.await(10, TimeUnit.SECONDS)
            }
            val found = trackIds.filter(tracks::containsKey).toSet()
            idsRead.countDown()
            holdAfterRead?.await(10, TimeUnit.SECONDS)
            return found
        }

        override suspend fun libraryItems(
            offset: Int,
            limit: Int,
        ): List<PlaybackItem> = tracks.values.drop(offset).take(limit)

        override suspend fun albumItems(albumId: String): List<PlaybackItem> = tracks.values.filter { it.albumId == albumId }

        override suspend fun artistItems(artistId: String): List<PlaybackItem> = emptyList()

        override suspend fun genreItems(genreId: String): List<PlaybackItem> = emptyList()

        override suspend fun composerItems(composerId: String): List<PlaybackItem> = emptyList()

        override suspend fun sampleItems(limit: Int): List<PlaybackItem> = tracks.values.take(limit)
    }

    @Test
    fun D_LIB_13_committed_deletion_reaches_the_running_playback_service_without_blocking_commands() {
        startApp()
        useLocalLibrary()
        val repository = LocalLibraryRepository(app().storage.database)
        val files = FakeLibraryFiles()
        val root = "/Music"
        files.set(root, listOf("a", "b", "c").map { scanFile("$root/$it.mp3") })
        val scanner =
            LibraryService(
                repository = repository,
                files = files,
                extractor = FakeExtractor(),
                artwork = FakeArtwork(),
                clock = TestLibraryClock(),
                scheduling = FakeScheduling(),
                foregroundOwner = ForegroundScanOwner.Direct,
                onTracksDeleted = { ids -> PlaybackLibraryEvents.tracksDeleted(ids) },
            )
        scanners += scanner
        runBlocking {
            scanner.start()
            scanner.addFolder(root)
            scanner.waitForSync()
        }
        val ids = runBlocking { listOf("a", "b", "c").map { repository.trackID("$root/$it.mp3")!! } }
        runBlocking {
            store.save(
                PlaybackSession(
                    queue = PlaybackQueueSnapshot(originalTrackIds = ids, activeTrackIds = ids, currentIndex = 0),
                    positionMs = 0L,
                    trackId = ids[0],
                    preventSleep = true,
                ),
            )
        }
        val service = startPlayback()
        awaitCondition { queue().originalTrackIds == ids }
        awaitCondition { PlaybackLibraryEvents.subscriberCount.value > 0 }

        // The scanner commits a real folder rescan; the production callback
        // publishes the event the running service consumes.
        files.set(root, listOf("a", "c").map { scanFile("$root/$it.mp3") })
        runBlocking {
            scanner.sync()
            scanner.waitForSync()
        }
        val expected = listOf(ids[0], ids[2])
        awaitCondition { queue().originalTrackIds == expected }
        awaitCondition { session()?.queue?.originalTrackIds == expected }

        // A queue command after reconciliation proves the event collector
        // released commandMutex instead of holding it through a second lock.
        command(service, PlaybackService.ActionAppend) {
            putExtra(PlaybackService.TrackIdsExtra, arrayOf("late"))
        }
        awaitCondition { queue().originalTrackIds == expected + "late" }
    }

    @Test
    fun D_PLAY_32_play_selects_the_first_remaining_item_when_the_queue_has_no_current() {
        startApp()
        useFakeLibrary("a", "b", realAudio = true)
        val service = startPlayback()
        command(service, PlaybackService.ActionAppend) {
            putExtra(PlaybackService.TrackIdsExtra, arrayOf("a"))
        }
        awaitCondition { queue().originalTrackIds == listOf("a") && queue().currentTrackId == null }

        command(service, PlaybackService.ActionResume)
        awaitCondition { queue().currentTrackId == "a" }
        assertFalse(PlaybackService.state.value is PlaybackState.Idle)
    }

    @Test
    fun D_PLAY_32_play_after_restore_without_a_current_selects_the_first_item() {
        startApp()
        useFakeLibrary("a", "b", realAudio = true)
        runBlocking {
            store.save(
                PlaybackSession(
                    queue =
                        PlaybackQueueSnapshot(
                            originalTrackIds = listOf("a", "b"),
                            activeTrackIds = listOf("a", "b"),
                            currentIndex = -1,
                        ),
                ),
            )
        }
        val service = startPlayback()
        awaitCondition { queue().originalTrackIds == listOf("a", "b") && queue().currentTrackId == null }

        command(service, PlaybackService.ActionResume)
        awaitCondition { queue().currentTrackId == "a" }
        assertFalse(PlaybackService.state.value is PlaybackState.Idle)
    }

    @Test
    fun D_PLAY_32_play_resolves_requested_ids_before_replacing_the_live_queue() {
        startApp()
        val library = useFakeLibrary("a", "b", realAudio = true)
        library.tracks["c"] = PlaybackItem("c", "c", "c", "/Music/c.flac")
        val service = startPlayback()
        command(service, PlaybackService.ActionPlay) {
            putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "b"))
            putExtra(PlaybackService.StartIndexExtra, 0)
        }
        awaitCondition { queue().originalTrackIds == listOf("a", "b") && queue().currentTrackId == "a" }
        command(service, PlaybackService.ActionStop)
        awaitCondition { PlaybackService.state.value is PlaybackState.Idle }

        // A is playing at a real position when the user taps a stale B.
        PlaybackService.state.value = PlaybackState.Playing(item("a"), 5_000L, 120_000L)
        command(service, PlaybackService.ActionPlay) {
            putExtra(PlaybackService.TrackIdsExtra, arrayOf("missing", "c"))
            putExtra(PlaybackService.StartIndexExtra, 0)
        }
        // The rejection must not close the decoder, publish Failed, replace the
        // queue or save A's position as zero.
        // A following command is serialized behind it and saves A's live position.
        command(service, PlaybackService.ActionSetVolume) {
            putExtra(PlaybackService.VolumeExtra, 0.5f)
        }
        awaitCondition { session()?.trackId == "a" && session()?.positionMs == 5_000L }
        assertEquals(listOf("a", "b"), queue().originalTrackIds)
        val playing = PlaybackService.state.value as? PlaybackState.Playing
        assertNotNull(playing)
        assertEquals("a", playing!!.item.trackId)
        assertEquals(5_000L, playing.positionMs)

        // A mixed request still drops the missing ID and starts the tapped one.
        command(service, PlaybackService.ActionPlay) {
            putExtra(PlaybackService.TrackIdsExtra, arrayOf("missing", "c"))
            putExtra(PlaybackService.StartIndexExtra, 1)
        }
        awaitCondition { queue().originalTrackIds == listOf("c") && queue().currentTrackId == "c" }
        val failed = PlaybackService.state.value as? PlaybackState.Failed
        assertNotNull(failed)
        assertNotEquals("Audio asset is not available", failed!!.reason)
    }

    @Test
    fun D_PLAY_32_stale_play_during_startup_restore_keeps_the_saved_session() {
        startApp()
        val restoreGate = java.util.concurrent.CountDownLatch(1)
        val library = useFakeLibrary("a", "b", gate = restoreGate)
        runBlocking {
            store.save(
                PlaybackSession(
                    queue =
                        PlaybackQueueSnapshot(
                            originalTrackIds = listOf("a", "b"),
                            activeTrackIds = listOf("a", "b"),
                            currentIndex = 1,
                            repeatMode = RepeatMode.All,
                        ),
                    volume = 0.4f,
                    muted = true,
                ),
            )
        }
        val service = startPlayback()
        assertTrue("restore reached validation", library.gateEntered.await(10, TimeUnit.SECONDS))
        // The tap arrives while the saved session is still being restored. Hold its lookup so
        // the tap is known to be handled before restore is released.
        library.slowId = "missing"
        val tap = checkNotNull(play(service, "missing")) { "no tap command job" }
        assertTrue(library.slowStarted.await(5, TimeUnit.SECONDS))
        library.slowLookup.countDown()
        join(tap, "rejected tap during restore")
        // The rejected tap must not have overwritten the saved session with an empty queue.
        val beforeRestore = session()
        assertEquals(listOf("a", "b"), beforeRestore?.queue?.originalTrackIds)
        assertEquals(RepeatMode.All, beforeRestore?.queue?.repeatMode)
        restoreGate.countDown()
        awaitCondition { queue().originalTrackIds == listOf("a", "b") && queue().currentTrackId == "b" }
        assertEquals(RepeatMode.All, queue().repeatMode)
        idle()
        val saved = session()
        assertEquals(listOf("a", "b"), saved?.queue?.originalTrackIds)
        assertEquals(RepeatMode.All, saved?.queue?.repeatMode)
        assertEquals(0.4f, saved?.volume ?: 0f, 1e-4f)
        assertEquals(true, saved?.muted)
    }

    @Test
    fun D_PLAY_32_stop_during_a_slow_lookup_keeps_the_player_stopped() {
        startApp()
        val library = useFakeLibrary("a", "b")
        val service = startPlayback()
        play(service, "a")
        awaitCondition { queue().currentTrackId == "a" }
        library.slowId = "b"
        val (states, collector) = recordStates()
        try {
            val slowPlay = checkNotNull(play(service, "b")) { "no slow play command job" }
            assertTrue(library.slowStarted.await(10, TimeUnit.SECONDS))
            command(service, PlaybackService.ActionStop)
            awaitCondition { PlaybackService.state.value is PlaybackState.Idle }
            states.clear()
            library.slowLookup.countDown()
            join(slowPlay, "superseded slow play")
            assertEquals(listOf("a"), queue().originalTrackIds)
            assertEquals(PlaybackState.Idle, PlaybackService.state.value)
            assertFalse(states.any { it is PlaybackState.Preparing })
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun D_PLAY_32_a_slow_first_selection_does_not_override_a_later_one() {
        startApp()
        val library = useFakeLibrary("a", "b")
        val service = startPlayback()
        library.slowId = "a"
        val slowPlay = checkNotNull(play(service, "a")) { "no slow play command job" }
        assertTrue(library.slowStarted.await(10, TimeUnit.SECONDS))
        play(service, "b")
        awaitCondition { queue().currentTrackId == "b" }
        library.slowLookup.countDown()
        join(slowPlay, "superseded slow selection")
        assertEquals(listOf("b"), queue().originalTrackIds)
    }

    @Test
    fun D_DB_15_D_PLAY_26_D_PLAY_32_a_play_before_restore_keeps_the_saved_controls() {
        useFakeLibrary("a", "b")
        runBlocking {
            store.save(
                PlaybackSession(
                    queue =
                        PlaybackQueueSnapshot(
                            originalTrackIds = listOf("b"),
                            activeTrackIds = listOf("b"),
                            currentIndex = 0,
                            repeatMode = RepeatMode.All,
                        ),
                    volume = 0.4f,
                    muted = true,
                    preventSleep = true,
                    maxQueueSize = 100,
                ),
            )
        }
        // The tap is admitted while storage is still opening.
        val service = startPlayback()
        play(service, "a")
        startApp()
        awaitCondition {
            val saved = session()
            saved?.trackId == "a" &&
                queue().originalTrackIds == listOf("a") &&
                saved.queue.repeatMode == RepeatMode.All &&
                abs(saved.volume - 0.4f) < 1e-4f &&
                saved.muted && saved.preventSleep && saved.maxQueueSize == 100
        }
        val saved = session()!!
        assertEquals(RepeatMode.All, saved.queue.repeatMode)
        assertEquals(0.4f, saved.volume, 1e-4f)
        assertTrue(saved.muted)
        assertTrue(saved.preventSleep)
        assertEquals(100, saved.maxQueueSize)
    }

    @Test
    fun D_DB_15_D_PLAY_32_a_superseded_tap_during_restore_keeps_the_saved_queue() {
        startApp()
        val restoreGate = java.util.concurrent.CountDownLatch(1)
        val library = useFakeLibrary("a", "b", gate = restoreGate)
        saveQueueOnB()
        val service = startPlayback()
        assertTrue("restore reached validation", library.gateEntered.await(10, TimeUnit.SECONDS))
        // Hold the command lock so the first tap stays between lookup and commit.
        val lock =
            PlaybackService::class.java
                .getDeclaredField("commandMutex")
                .apply { isAccessible = true }
                .get(service) as Mutex
        runBlocking { withTimeout(5_000) { lock.lock() } }
        val firstResolved = CompletableDeferred<Unit>()
        app().playbackDependencies.beforeSelectionCommit = { firstResolved.complete(Unit) }
        val firstTap: Job
        val secondTap: Job
        try {
            firstTap = checkNotNull(play(service, "a")) { "no first tap command job" }
            // The first tap has resolved its selection and is now queued on the held command lock.
            runBlocking { withTimeout(5_000) { firstResolved.await() } }
            library.slowId = "missing"
            secondTap = checkNotNull(play(service, "missing")) { "no second tap command job" }
            assertTrue(library.slowStarted.await(5, TimeUnit.SECONDS))
            library.slowLookup.countDown()
            join(secondTap, "superseding missing tap")
            assertFalse("the first tap waits behind the held command lock", firstTap.isCompleted)
        } finally {
            lock.unlock()
        }
        join(firstTap, "superseded first tap")
        assertEquals(listOf("a", "b"), session()?.queue?.originalTrackIds)
        assertEquals(5_000L, session()?.positionMs)
        restoreGate.countDown()
        awaitCondition { queue().originalTrackIds == listOf("a", "b") && queue().currentTrackId == "b" }
    }

    @Test
    fun D_PLAY_32_an_accepted_tap_does_not_wait_for_saved_queue_validation() {
        startApp()
        val restoreGate = java.util.concurrent.CountDownLatch(1)
        useFakeLibrary("a", "b", gate = restoreGate)
        saveQueueOnB()
        val service = startPlayback()
        val restore = restoreJob(service)
        play(service, "a")
        awaitCondition(timeoutSeconds = 5) { queue().originalTrackIds == listOf("a") }
        restoreGate.countDown()
        join(restore, "restore validation")
        assertEquals(listOf("a"), queue().originalTrackIds)
        assertEquals("a", queue().currentTrackId)
    }

    @Test
    fun D_LIB_13_D_PLAY_33_a_deletion_committed_during_restore_is_pruned() {
        startApp()
        val library = useFakeLibrary("a", "b", "c")
        val release = java.util.concurrent.CountDownLatch(1)
        library.holdAfterRead = release
        runBlocking {
            store.save(
                PlaybackSession(
                    queue =
                        PlaybackQueueSnapshot(
                            originalTrackIds = listOf("a", "b", "c"),
                            activeTrackIds = listOf("a", "b", "c"),
                            currentIndex = 0,
                        ),
                ),
            )
        }
        startPlayback()
        assertTrue(library.idsRead.await(10, TimeUnit.SECONDS))
        library.tracks.remove("b")
        PlaybackLibraryEvents.tracksDeleted(setOf("b"))
        release.countDown()
        awaitCondition { queue().originalTrackIds == listOf("a", "c") }
        awaitCondition { session()?.queue?.originalTrackIds == listOf("a", "c") }
        assertEquals("a", queue().currentTrackId)
    }

    @Test
    fun D_PLAY_32_a_tap_beyond_queue_capacity_plays_the_tapped_track() {
        startApp()
        val ids = (1..1_200).map { "t$it" }
        useFakeLibrary(*ids.toTypedArray())
        val service = startPlayback()
        command(service, PlaybackService.ActionPlay) {
            putExtra(PlaybackService.TrackIdsExtra, ids.toTypedArray())
            putExtra(PlaybackService.StartIndexExtra, 1_199)
        }
        awaitCondition { queue().currentTrackId == "t1200" }
        assertEquals(ids.takeLast(1_000), queue().originalTrackIds)
    }

    @Test
    fun D_PLAY_21_shuffling_a_request_beyond_capacity_samples_all_of_it() {
        startApp()
        val ids = (1..2_000).map { "t$it" }
        useFakeLibrary(*ids.toTypedArray(), realAudio = true)
        val service = startPlayback()
        command(service, PlaybackService.ActionShuffle) {
            putExtra(PlaybackService.TrackIdsExtra, ids.toTypedArray())
            putExtra(PlaybackService.StartIndexExtra, 0)
        }
        awaitCondition { queue().originalTrackIds.size == 1_000 }
        val kept = queue().originalTrackIds
        // A uniform sample of half the request cannot be its first half.
        assertTrue(kept.any { it.drop(1).toInt() > 1_000 })
        assertEquals(kept.sortedBy { it.drop(1).toInt() }, kept)
        assertTrue(queue().shuffle)
    }

    private fun saveQueueOnB() =
        runBlocking {
            store.save(
                PlaybackSession(
                    queue =
                        PlaybackQueueSnapshot(
                            originalTrackIds = listOf("a", "b"),
                            activeTrackIds = listOf("a", "b"),
                            currentIndex = 1,
                        ),
                    positionMs = 5_000L,
                    trackId = "b",
                ),
            )
        }

    private fun play(
        service: PlaybackService,
        id: String,
    ): Job? =
        command(service, PlaybackService.ActionPlay) {
            putExtra(PlaybackService.TrackIdsExtra, arrayOf(id))
            putExtra(PlaybackService.StartIndexExtra, 0)
        }

    @Test
    fun D_PLAY_32_next_and_remove_after_stop_load_the_successor_without_starting_audio() {
        startApp()
        useFakeLibrary("a", "b", "c", realAudio = true)
        val service = startPlayback()
        command(service, PlaybackService.ActionAppend) {
            putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "b", "c"))
        }
        awaitCondition { queue().originalTrackIds == listOf("a", "b", "c") }
        command(service, PlaybackService.ActionSelect) {
            putExtra(PlaybackService.TrackIdExtra, "b")
        }
        awaitCondition { queue().currentTrackId == "b" }
        command(service, PlaybackService.ActionStop)
        awaitCondition { PlaybackService.state.value is PlaybackState.Idle }

        val (states, collector) = recordStates()
        try {
            command(service, PlaybackService.ActionNext)
            awaitCondition { queue().currentTrackId == "c" }
            awaitCondition { states.any { it is PlaybackState.Preparing && it.item.trackId == "c" } }
            assertFalse(states.any { it is PlaybackState.Preparing && !it.startPaused })

            command(service, PlaybackService.ActionStop)
            awaitCondition { PlaybackService.state.value is PlaybackState.Idle }
            command(service, PlaybackService.ActionPrevious)
            awaitCondition { queue().currentTrackId == "b" }
            command(service, PlaybackService.ActionStop)
            awaitCondition { PlaybackService.state.value is PlaybackState.Idle }
            states.clear()
            command(service, PlaybackService.ActionRemove) {
                putExtra(PlaybackService.TrackIdExtra, "b")
            }
            awaitCondition { queue().activeTrackIds == listOf("a", "c") && queue().currentTrackId == "c" }
            awaitCondition { states.any { it is PlaybackState.Preparing && it.item.trackId == "c" } }
            assertFalse(states.any { it is PlaybackState.Preparing && !it.startPaused })
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun D_PLAY_32_removing_the_paused_current_loads_the_successor_paused() {
        startApp()
        useFakeLibrary("a", "b", realAudio = true)
        val service = startPlayback()
        command(service, PlaybackService.ActionAppend) {
            putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "b"))
        }
        awaitCondition { queue().originalTrackIds == listOf("a", "b") }
        command(service, PlaybackService.ActionSelect) {
            putExtra(PlaybackService.TrackIdExtra, "a")
        }
        awaitCondition { queue().currentTrackId == "a" }
        PlaybackService.state.value = PlaybackState.Paused(item("a"), 5_000L, 120_000L)

        val (states, collector) = recordStates()
        try {
            command(service, PlaybackService.ActionRemove) {
                putExtra(PlaybackService.TrackIdExtra, "a")
            }
            awaitCondition { queue().currentTrackId == "b" }
            awaitCondition {
                states.any { state ->
                    state is PlaybackState.Preparing && state.item.trackId == "b" && state.startPaused
                }
            }
            assertFalse(
                states.any { state ->
                    state is PlaybackState.Preparing && state.item.trackId == "b" && !state.startPaused
                },
            )
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun D_PLAY_32_removing_the_playing_current_loads_the_successor_playing() {
        startApp()
        useFakeLibrary("a", "b", realAudio = true)
        val service = startPlayback()
        command(service, PlaybackService.ActionAppend) {
            putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "b"))
        }
        awaitCondition { queue().originalTrackIds == listOf("a", "b") }
        command(service, PlaybackService.ActionSelect) {
            putExtra(PlaybackService.TrackIdExtra, "a")
        }
        awaitCondition { queue().currentTrackId == "a" }
        PlaybackService.state.value = PlaybackState.Playing(item("a"), 5_000L, 120_000L)

        val (states, collector) = recordStates()
        try {
            command(service, PlaybackService.ActionRemove) {
                putExtra(PlaybackService.TrackIdExtra, "a")
            }
            awaitCondition { queue().currentTrackId == "b" }
            awaitCondition {
                states.any { state ->
                    state is PlaybackState.Preparing && state.item.trackId == "b" && !state.startPaused
                }
            }
            assertFalse(
                states.any { state ->
                    state is PlaybackState.Preparing && state.item.trackId == "b" && state.startPaused
                },
            )
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun D_PLAY_32_removing_the_last_paused_item_stops_without_loading() {
        startApp()
        useFakeLibrary("a")
        val service = startPlayback()
        command(service, PlaybackService.ActionAppend) {
            putExtra(PlaybackService.TrackIdsExtra, arrayOf("a"))
        }
        awaitCondition { queue().originalTrackIds == listOf("a") }
        command(service, PlaybackService.ActionSelect) {
            putExtra(PlaybackService.TrackIdExtra, "a")
        }
        awaitCondition { queue().currentTrackId == "a" }
        PlaybackService.state.value = PlaybackState.Paused(item("a"), 5_000L, 120_000L)

        command(service, PlaybackService.ActionRemove) {
            putExtra(PlaybackService.TrackIdExtra, "a")
        }
        awaitCondition { queue().activeTrackIds.isEmpty() && PlaybackService.state.value is PlaybackState.Idle }
        awaitCondition { session()?.queue?.activeTrackIds?.isEmpty() == true }
    }

    @Test
    fun D_DB_15_D_PLAY_26_D_PLAY_32_restore_keeps_saved_controls_when_the_queue_is_empty() {
        startApp()
        useFakeLibrary()
        val first = startPlayback()
        command(first, PlaybackService.ActionSetRepeat) {
            putExtra(PlaybackService.RepeatModeExtra, RepeatMode.All.name)
        }
        awaitCondition { session()?.queue?.repeatMode == RepeatMode.All }
        command(first, PlaybackService.ActionSetShuffle) {
            putExtra(PlaybackService.EnabledExtra, true)
        }
        awaitCondition { session()?.queue?.shuffle == true }
        command(first, PlaybackService.ActionSetVolume) {
            putExtra(PlaybackService.VolumeExtra, 0.4f)
        }
        awaitCondition { abs((session()?.volume ?: 0f) - 0.4f) < 1e-4f }
        command(first, PlaybackService.ActionSetMuted) {
            putExtra(PlaybackService.EnabledExtra, true)
        }
        awaitCondition { session()?.muted == true }
        stopPlayback()

        startPlayback()
        awaitCondition { keepsEmptyControls() && queue().repeatMode == RepeatMode.All && queue().shuffle }
        assertEquals(RepeatMode.All, queue().repeatMode)
        assertTrue(queue().shuffle)
        stopPlayback()

        startPlayback()
        awaitCondition { keepsEmptyControls() && queue().repeatMode == RepeatMode.All && queue().shuffle }
        assertEquals(RepeatMode.All, queue().repeatMode)
        assertTrue(queue().shuffle)
    }

    @Test
    fun D_DB_15_D_PLAY_32_restore_keeps_saved_controls_when_every_track_is_gone() {
        startApp()
        useFakeLibrary()
        runBlocking {
            store.save(
                PlaybackSession(
                    queue =
                        PlaybackQueueSnapshot(
                            originalTrackIds = listOf("gone"),
                            activeTrackIds = listOf("gone"),
                            currentIndex = 0,
                            shuffle = true,
                            repeatMode = RepeatMode.All,
                        ),
                    positionMs = 9_000L,
                    trackId = "gone",
                    maxQueueSize = 2_000,
                    volume = 0.3f,
                    muted = true,
                    preventSleep = true,
                ),
            )
        }
        startPlayback()
        awaitCondition {
            val saved = session()
            saved != null && saved.queue.repeatMode == RepeatMode.All && saved.queue.shuffle &&
                saved.queue.activeTrackIds.isEmpty() && abs(saved.volume - 0.3f) < 1e-4f &&
                saved.muted && saved.maxQueueSize == 2_000 && saved.preventSleep
        }
        assertTrue(queue().activeTrackIds.isEmpty())
        assertEquals(RepeatMode.All, queue().repeatMode)
        assertTrue(queue().shuffle)
    }

    private fun keepsEmptyControls(): Boolean {
        val saved = session() ?: return false
        return saved.queue.repeatMode == RepeatMode.All && saved.queue.shuffle &&
            saved.queue.activeTrackIds.isEmpty() && abs(saved.volume - 0.4f) < 1e-4f && saved.muted
    }

    @Test
    fun D_PLAY_33_production_runtime_resolves_only_local_library_tracks() {
        AndroidPlaybackRuntime.initialize(app(), app() as com.amwolfstein.sistrum.SistrumApplication)
        assertTrue(AndroidPlaybackRuntime.requireLibrary() is com.amwolfstein.sistrum.player.LocalPlaybackLibrary)
        assertEquals(emptySet<String>(), runBlocking { AndroidPlaybackRuntime.availableTrackIds(listOf("sync-1")) })
    }

    @Test
    fun D_PLAY_33_restore_keeps_a_mixed_session_for_conversion_before_the_local_only_save() {
        startApp()
        useFakeLibrary("a")
        saveAsPreviousVersion(listOf("sync-1", "a", "sync-2"))
        startPlayback()
        awaitCondition { session()?.queue?.originalTrackIds == listOf("a") }
        assertPreserved(listOf("sync-1", "a", "sync-2"))

        // A later start saves again and must not replace the old session.
        stopPlayback()
        val restarted = startPlayback()
        val restore = restoreJob(restarted)
        awaitCondition { queue().originalTrackIds == listOf("a") }
        join(restore, "mixed-session restore")
        assertPreserved(listOf("sync-1", "a", "sync-2"))
    }

    @Test
    fun D_PLAY_33_restore_keeps_an_all_synced_session_for_conversion_before_the_local_only_save() {
        startApp()
        useFakeLibrary()
        saveAsPreviousVersion(listOf("sync-1", "sync-2"))
        startPlayback()
        awaitCondition { session()?.queue?.originalTrackIds?.isEmpty() == true }
        assertPreserved(listOf("sync-1", "sync-2"))
    }

    private fun saveAsPreviousVersion(ids: List<String>) =
        runBlocking {
            store.save(
                PlaybackSession(
                    queue = PlaybackQueueSnapshot(originalTrackIds = ids, activeTrackIds = ids, currentIndex = 0),
                    positionMs = 7_000L,
                    trackId = ids.first(),
                ),
            )
            store.forgetPreservationForTest()
        }

    private fun assertPreserved(ids: List<String>) {
        val preserved = runBlocking { store.preservedSession() }
        assertEquals(ids, preserved?.queue?.originalTrackIds)
        assertEquals(ids.first(), preserved?.trackId)
        assertEquals(7_000L, preserved?.positionMs)
    }

    @Test
    fun D_PLAY_34_queue_exhaustion_releases_the_wake_lock_and_saves_position_zero() {
        startApp()
        useFakeLibrary("a", "b")
        val service = startPlayback()
        command(service, PlaybackService.ActionAppend) {
            putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "b"))
        }
        awaitCondition { queue().originalTrackIds == listOf("a", "b") }
        command(service, PlaybackService.ActionSelect) {
            putExtra(PlaybackService.TrackIdExtra, "b")
        }
        awaitCondition { queue().currentTrackId == "b" }

        // The host cannot hold a real decoder; this is the production state
        // `stopAtCurrentTrack` receives when the final item finishes.
        PlaybackService.state.value = PlaybackState.Paused(item("b"), 0L, 120_000L)
        val lock = ShadowPowerManager.getLatestWakeLock()
        assertNotNull(lock)
        lock.acquire()
        assertTrue(lock.isHeld)

        command(service, PlaybackService.ActionNext)
        awaitCondition {
            (PlaybackService.state.value as? PlaybackState.Paused)?.positionMs == 0L && !lock.isHeld
        }
        val saved = session()
        assertEquals(0L, saved?.positionMs)
        assertEquals("b", saved?.trackId)
    }

    @Test
    fun D_APP_02_destroy_does_not_wait_for_a_blocked_command_and_persists_the_snapshot() {
        startApp()
        useFakeLibrary("a")
        val service = startPlayback()
        command(service, PlaybackService.ActionAppend) {
            putExtra(PlaybackService.TrackIdsExtra, arrayOf("a"))
        }
        awaitCondition {
            queue().originalTrackIds == listOf("a") &&
                session()?.queue?.originalTrackIds == listOf("a")
        }
        val lock =
            PlaybackService::class.java
                .getDeclaredField("commandMutex")
                .apply { isAccessible = true }
                .get(service) as Mutex
        runBlocking { withTimeout(5_000) { lock.lock() } }
        // Only the teardown save can satisfy the final assertion now.
        runBlocking { store.clear() }
        val previousPolicy = android.os.StrictMode.getThreadPolicy()
        android.os.StrictMode.setThreadPolicy(
            android.os.StrictMode.ThreadPolicy
                .Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .detectNetwork()
                .penaltyDeath()
                .build(),
        )
        try {
            command(service, PlaybackService.ActionSetVolume) {
                putExtra(PlaybackService.VolumeExtra, 0.2f)
            }
            val started = System.nanoTime()
            playback?.destroy()
            playback = null
            val elapsed = System.nanoTime() - started
            assertTrue("onDestroy blocked for $elapsed ns", elapsed < TimeUnit.SECONDS.toNanos(2))
        } finally {
            android.os.StrictMode.setThreadPolicy(previousPolicy)
            lock.unlock()
        }
        runBlocking { withTimeout(5_000) { service.awaitDestroyCleanupForTest() } }
        awaitCondition { session()?.queue?.originalTrackIds == listOf("a") }
    }

    @Test
    fun D_APP_02_destroy_saves_the_published_position_without_reading_the_decoder() {
        startApp()
        useFakeLibrary("a", realAudio = true)
        val service = startPlayback()
        command(service, PlaybackService.ActionPlay) {
            putExtra(PlaybackService.TrackIdsExtra, arrayOf("a"))
        }
        awaitCondition {
            PlaybackService.state.value is PlaybackState.Playing &&
                service.decoderPositionForTest() != null
        }
        val lock =
            PlaybackService::class.java
                .getDeclaredField("commandMutex")
                .apply { isAccessible = true }
                .get(service) as Mutex
        runBlocking { withTimeout(5_000) { lock.lock() } }
        try {
            // The decoder is really open and near 0 ms; the published position
            // is what teardown must save without touching the native handle.
            PlaybackService.state.value = PlaybackState.Paused(item("a"), 7_500L, 120_000L)
            runBlocking { store.clear() }
            playback?.destroy()
            playback = null
        } finally {
            lock.unlock()
        }
        runBlocking { withTimeout(5_000) { service.awaitDestroyCleanupForTest() } }
        awaitCondition { session()?.trackId == "a" && session()?.positionMs == 7_500L }
    }

    @Test
    fun D_APP_02_recreated_service_starts_with_clean_companion_state() {
        startApp()
        useFakeLibrary()
        val first = startPlayback()

        fun pollute() {
            PlaybackService.state.value = PlaybackState.Playing(item("a"), 1_000L, 10_000L)
            PlaybackService.queueState.value =
                PlaybackQueueSnapshot(
                    originalTrackIds = listOf("a"),
                    activeTrackIds = listOf("a"),
                    currentIndex = 0,
                )
            PlaybackService.maxQueueSize.value = 100
            PlaybackService.mutedState.value = true
            PlaybackService.lyricsState.value =
                PlaybackLyricsState(
                    "a",
                    com.amwolfstein.sistrum.lyrics
                        .Lyric("line", "test"),
                )
            PlaybackService.lyricsPlay.value = 3
            PlaybackService.lyricsGeneration.set(7)
            PlaybackService.crossfadeSeconds.value = 8
            PlaybackService.blendArtworkDuringCrossfade.value = false
            PlaybackService.artworkCrossfade.value =
                ArtworkCrossfadeTransition(
                    id = 1,
                    fromArtworkPath = "/a",
                    toArtworkPath = "/b",
                    startedAtElapsedMs = 0,
                )
            PlaybackService.moodRadioActive.value = true
        }
        pollute()
        stopPlayback()
        runBlocking { withTimeout(5_000) { first.awaitDestroyCleanupForTest() } }
        runBlocking { store.clear() }
        // Stale values left after a teardown must not reach the next service.
        pollute()
        startPlayback()
        assertEquals(PlaybackState.Idle, PlaybackService.state.value)
        assertEquals(PlaybackQueueSnapshot(), PlaybackService.queueState.value)
        assertEquals(MaxPlaybackQueueSize, PlaybackService.maxQueueSize.value)
        assertFalse(PlaybackService.mutedState.value)
        assertEquals(PlaybackLyricsState(), PlaybackService.lyricsState.value)
        assertEquals(0, PlaybackService.lyricsPlay.value)
        assertEquals(0, PlaybackService.lyricsGeneration.get())
        assertEquals(CrossfadeDisabledSeconds, PlaybackService.crossfadeSeconds.value)
        assertTrue(PlaybackService.blendArtworkDuringCrossfade.value)
        assertNull(PlaybackService.artworkCrossfade.value)
        assertFalse(PlaybackService.moodRadioActive.value)
    }

    @Test
    fun D_PLAY_26_volume_change_unmutes_and_mute_toggle_keeps_the_previous_volume() {
        startApp()
        val service = startPlayback()
        command(service, PlaybackService.ActionSetMuted) {
            putExtra(PlaybackService.EnabledExtra, true)
        }
        awaitCondition { session()?.muted == true }

        command(service, PlaybackService.ActionSetVolume) {
            putExtra(PlaybackService.VolumeExtra, 0.4f)
        }
        awaitCondition {
            val saved = session()
            saved != null && abs(saved.volume - 0.4f) < 1e-4f && !saved.muted
        }

        command(service, PlaybackService.ActionSetMuted) {
            putExtra(PlaybackService.EnabledExtra, true)
        }
        awaitCondition { session()?.muted == true }
        command(service, PlaybackService.ActionSetMuted) {
            putExtra(PlaybackService.EnabledExtra, false)
        }
        awaitCondition {
            val saved = session()
            saved != null && !saved.muted && abs(saved.volume - 0.4f) < 1e-4f
        }
    }
}
