package com.amwolfstein.sistrum.parity.audio

import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.datastore.preferences.core.edit
import com.amwolfstein.sistrum.library.storage.BootstrapStatus
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.mood.MoodRadioTrack
import com.amwolfstein.sistrum.parity.storage.StartupGateApplication
import com.amwolfstein.sistrum.parity.support.PlaybackStateResetRule
import com.amwolfstein.sistrum.parity.support.awaitCondition
import com.amwolfstein.sistrum.parity.support.joinBounded
import com.amwolfstein.sistrum.player.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real service, DataStore, FFmpeg and JNI. Only AAudio's clock is driven by the test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = StartupGateApplication::class, manifest = Config.NONE)
class PlaybackCrossfadeTest {
    @get:Rule val playbackStateReset = PlaybackStateResetRule()
    private val app get() = RuntimeEnvironment.getApplication() as StartupGateApplication
    private val preferences get() = PlaybackPreferences(app)
    private val queue get() = PlaybackService.queueState.value
    private val state get() = PlaybackService.state.value
    private var service: ServiceController<PlaybackService>? = null
    private var startId = 0
    private val tracks = ConcurrentHashMap<String, PlaybackItem>()
    private val album = mutableListOf<PlaybackItem>()
    private val sample = mutableListOf<PlaybackItem>()
    private val emptyLookup = CountDownLatch(1)
    private var blocked: String? = null

    @Volatile private var blockQueueMetadata = false
    private val entered = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private val exited = CountDownLatch(1)

    @Before
    fun setup() {
        app.releaseStartup()
        await { app.bootstrap.status.value is BootstrapStatus.Ready }
        runBlocking {
            app.listening.start()
            app.listening.awaitSourceDeviceId()
            PlaybackSessionStore(app).clear()
            app.playbackPreferencesDataStore.edit { it.clear() }
            preferences.setAutoAdvanceNotifications(true)
        }
        for ((i, id) in listOf("a", "b", "c", "d", "e", "f").withIndex()) {
            val file = File(app.filesDir, "$id.wav")
            wav(file, 96000, 4096 * (i + 1), 0)
            tracks[id] = PlaybackItem(id, id, id, file.absolutePath)
        }
        AndroidPlaybackRuntime.initialize(
            app,
            object : PlaybackLibrary {
                override suspend fun libraryItems(
                    offset: Int,
                    limit: Int,
                ): List<PlaybackItem> = emptyList()

                override suspend fun artistItems(artistId: String): List<PlaybackItem> = emptyList()

                override suspend fun genreItems(genreId: String): List<PlaybackItem> = emptyList()

                override suspend fun composerItems(composerId: String): List<PlaybackItem> = emptyList()

                override suspend fun albumItems(albumId: String): List<PlaybackItem> {
                    if (albumId == "album") return album.toList()
                    emptyLookup.countDown()
                    return emptyList()
                }

                override suspend fun sampleItems(limit: Int): List<PlaybackItem> {
                    val result = sample.take(limit)
                    if (result.isEmpty()) emptyLookup.countDown()
                    return result
                }

                override suspend fun item(trackId: String): PlaybackItem? {
                    val item = tracks[trackId]
                    if (blocked == trackId) {
                        entered.countDown()
                        release.await(10, TimeUnit.SECONDS)
                        exited.countDown()
                    }
                    return item
                }

                override suspend fun items(trackIds: List<String>): List<PlaybackItem> {
                    if (blockQueueMetadata) release.await(30, TimeUnit.SECONDS)
                    return trackIds.mapNotNull(tracks::get)
                }

                override suspend fun availableTrackIds(trackIds: Collection<String>) = trackIds.filter(tracks::containsKey).toSet()
            },
        )
    }

    @After
    fun teardown() {
        release.countDown()
        val stopped = service?.get()
        service?.destroy()
        service = null
        app.playbackDependencies.moodRadioBackend = null
        if (stopped != null) {
            runBlocking { withTimeout(5_000) { stopped.awaitDestroyCleanupForTest() } }
        }
        app.storage.close()
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
    }

    private fun await(condition: () -> Boolean) =
        awaitCondition(timeoutMs = 10_000, message = "Timed out with $state and $queue", condition = condition)

    private fun serviceField(name: String): Any? {
        val owner = service!!.get()
        return owner.javaClass
            .getDeclaredField(name)
            .apply { isAccessible = true }
            .get(owner)
    }

    private fun serviceScopeJob(): Job {
        val scope = serviceField("scope") as CoroutineScope
        return scope.coroutineContext[Job]!!
    }

    /** Returns the job launched for this command when it is still visible (held commands), else null. */
    private fun command(
        action: String,
        edit: Intent.() -> Unit = {},
    ): Job? {
        val before = serviceScopeJob().children.toSet()
        service!!.get().onStartCommand(PlaybackService.intent(app, action).apply(edit), 0, ++startId)
        return serviceScopeJob().children.firstOrNull { it !in before }
    }

    private fun commandJob(
        action: String,
        edit: Intent.() -> Unit = {},
    ): Job = checkNotNull(command(action, edit)) { "no command job was created for $action" }

    private fun join(
        job: Job,
        what: String = "job",
    ) {
        joinBounded(job, timeoutMs = 10_000, message = "Timed out waiting for $what")
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Runs one poll tick under the command lock instead of waiting for the real-time ticker. */
    private fun pollAudioForTest() {
        val owner = service!!.get()
        val mutex =
            owner.javaClass
                .getDeclaredField("commandMutex")
                .apply { isAccessible = true }
                .get(owner) as Mutex
        val poll =
            owner.javaClass
                .getDeclaredMethod("pollAudio", kotlin.coroutines.Continuation::class.java)
                .apply { isAccessible = true }
        runBlocking {
            mutex.withLock {
                kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Unit> { continuation ->
                    poll.invoke(owner, continuation)
                }
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun moodRadioRefillJobForTest(): Job? = serviceField("moodRadioRefillJob") as Job?

    private fun preloadJobForTest(): Job? = serviceField("preloadJob") as Job?

    private fun play(seconds: Int = 1) {
        runBlocking { preferences.setCrossfadeSeconds(seconds) }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "b", "c")) }
        await { playing("a") }
        if (blocked == null) await { withPlayer { hasPreloaded() } }
    }

    private fun playing(id: String) = state is PlaybackState.Playing && queue.currentTrackId == id && state.trackIdOrNull() == id

    private fun seedTrack(id: String) {
        app.storage.database.openHelper.writableDatabase.execSQL(
            """
            INSERT OR REPLACE INTO tracks
                (id,path,title,sort_title,file_size,mtime,created_at,updated_at,duration)
            VALUES (?,?,?,?,0,0,'2026-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z',2)
            """.trimIndent(),
            arrayOf<Any?>(id, "/Music/$id.wav", id, id),
        )
    }

    private fun brokenTrack(id: String) {
        seedTrack(id)
        val corrupt = File(app.filesDir, "$id.wav").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        tracks[id] = PlaybackItem(id, id, id, corrupt.absolutePath)
    }

    private fun longTrack(id: String) {
        seedTrack(id)
        val file = File(app.filesDir, "$id.wav")
        wav(file, 30 * 48_000, 4096)
        tracks[id] = PlaybackItem(id, id, id, file.absolutePath)
    }

    private fun playCount(trackId: String): Int =
        app.storage.database.openHelper.writableDatabase
            .query(
                "SELECT COALESCE(play_count,0) FROM tracks WHERE id = ?",
                arrayOf<Any?>(trackId),
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

    private fun attemptRows(trackId: String): List<Pair<String?, Int>> =
        app.storage.database.openHelper.writableDatabase
            .query(
                "SELECT endReason,listenedSeconds FROM playback_attempts WHERE trackId = ? ORDER BY startedAt",
                arrayOf<Any?>(trackId),
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getInt(1))
                }
            }

    private fun listeningCount(
        table: String,
        trackId: String,
    ): Int =
        app.storage.database.openHelper.writableDatabase
            .query(
                "SELECT count(*) FROM $table WHERE trackId = ?",
                arrayOf<Any?>(trackId),
            ).use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }

    private fun dailyAttempts(): Int =
        app.storage.database.openHelper.writableDatabase
            .query(
                "SELECT COALESCE(SUM(attempts),0) FROM daily_playback_attempt_stats",
            ).use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }

    private fun awaitListening(condition: () -> Boolean) =
        awaitCondition(timeoutMs = 10_000, message = "Timed out waiting for listening history; state=$state", condition = condition)

    @Test
    fun D_LYR_02_D_LYR_06_every_new_play_of_the_same_track_rereads_local_lyrics() {
        longTrack("g")
        val library = LocalLibraryRepository(app.storage.database)

        fun write(text: String) = runBlocking { library.saveLyrics(Lyric(text, "manual"), "g") }

        fun shown() =
            PlaybackService.lyricsState.value.lyric
                ?.content
        write("first")
        runBlocking { preferences.setCrossfadeSeconds(0) }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        val play = { command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("g")) } }
        play()
        await { playing("g") && shown() == "first" }

        write("second")
        play()
        await { shown() == "second" }

        // Repeat One hands the same track to the preloaded deck without a hard load.
        command(PlaybackService.ActionSetRepeat) {
            putExtra(PlaybackService.RepeatModeExtra, RepeatMode.One.name)
        }
        await { queue.repeatMode == RepeatMode.One && withPlayer { hasPreloaded() } }
        write("third")
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (shown() != "third" && System.nanoTime() < deadline) {
            withPlayer { render(96_000) }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        await { shown() == "third" }
    }

    @Test
    fun D_LYR_02_D_LYR_06_replay_after_the_queue_ends_rereads_but_resume_after_pause_does_not() {
        longTrack("g")
        val library = LocalLibraryRepository(app.storage.database)

        fun write(text: String) = runBlocking { library.saveLyrics(Lyric(text, "manual"), "g") }

        fun writeStored(text: String) =
            runBlocking {
                app.storage.database.openHelper.writableDatabase.execSQL(
                    "UPDATE lyrics SET content = ? WHERE track_id = ?",
                    arrayOf<Any?>(text, "g"),
                )
            }

        fun shown() =
            PlaybackService.lyricsState.value.lyric
                ?.content
        write("first")
        runBlocking { preferences.setCrossfadeSeconds(0) }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("g")) }
        await { playing("g") && shown() == "first" }

        // A stored change without a repository notification: pause/resume keeps the
        // current play unchanged, while replay/next rereads the local lyric.
        writeStored("second")
        command(PlaybackService.ActionPause)
        await { state is PlaybackState.Paused }
        command(PlaybackService.ActionResume)
        await { playing("g") }
        assertEquals("an ordinary resume is the same play", "first", shown())

        command(PlaybackService.ActionNext)
        await { state is PlaybackState.Paused }
        command(PlaybackService.ActionResume)
        await { playing("g") && shown() == "second" }
    }

    private fun <T> withPlayer(block: FfmpegDecoder.() -> T): T {
        val owner = service!!.get()

        fun field(name: String) =
            owner.javaClass
                .getDeclaredField(name)
                .apply { isAccessible = true }
                .get(owner)
        return runBlocking {
            (field("commandMutex") as Mutex).withLock { (field("decoder") as FfmpegDecoder).block() }
        }
    }

    private fun notices() =
        app
            .getSystemService(NotificationManager::class.java)
            .activeNotifications
            .filter { it.tag?.startsWith("track-advance-") == true }
            .map { it.notification.extras.getString("android.title") }

    @Test
    fun D_PLAY_17_D_PLAY_18_D_AUD_12_completed_fade_preloads_c_without_self_cancellation() {
        play(99)
        assertEquals(12, PlaybackService.crossfadeSeconds.value)
        withPlayer { render(47000) }
        pollAudioForTest()
        pollAudioForTest()
        assertTrue(playing("a"))
        withPlayer { render(25000) }
        await { playing("b") }
        assertEquals(1000L, PlaybackService.artworkCrossfade.value!!.durationMs)
        assertEquals(listOf("b"), notices())
        withPlayer {
            assertTrue(isCrossfading())
            assertFalse(hasPreloaded())
            val halfway = render(12001)
            assertEquals(
                .25f * kotlin.math.sin(Math.PI / 8).toFloat() + .125f * kotlin.math.cos(Math.PI / 8).toFloat(),
                halfway[24000],
                1e-6f,
            )
            assertTrue(isCrossfading())
            render(35999)
            assertFalse(isCrossfading())
        }
        await { withPlayer { hasPreloaded() } }
        assertTrue(playing("b"))
        assertEquals(listOf("b"), notices())
    }

    @Test
    fun D_PLAY_18_rejected_preloaded_handoff_hard_loads_b_and_queues_c() {
        seedTrack("a")
        seedTrack("b")
        play()
        withPlayer {
            AudioHost.rejectStart(handle())
            render(96100)
        }
        await { playing("b") && withPlayer { hasPreloaded() } }
        assertEquals(.25f, withPlayer { render(1)[0] }, 0f)
        assertEquals(listOf("b"), notices())
        awaitListening { attemptRows("a").singleOrNull()?.first != null && attemptRows("b").size == 1 }
        assertEquals("the hard-load fallback completes the outgoing attempt once", "completed", attemptRows("a").single().first)
    }

    @Test
    fun D_PLAY_25_failed_load_records_a_skipped_attempt_and_advances() {
        seedTrack("a")
        seedTrack("bad")
        seedTrack("c")
        val corrupt = File(app.filesDir, "bad.wav").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        tracks["bad"] = PlaybackItem("bad", "Bad", "", corrupt.absolutePath)
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) {
            putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "bad", "c"))
        }
        await { playing("a") }
        withPlayer { render(96_100) }
        await { playing("c") }
        awaitListening { attemptRows("bad").singleOrNull()?.first != null }
        assertEquals("skipped", attemptRows("bad").single().first)
        assertTrue(state !is PlaybackState.Failed)
    }

    @Test
    fun D_PLAY_25_play_skips_a_broken_first_track() {
        brokenTrack("bad")
        seedTrack("a")
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("bad", "a")) }
        await { playing("a") }
        awaitListening { attemptRows("bad").singleOrNull()?.first != null }
        assertEquals("skipped", attemptRows("bad").single().first)
    }

    @Test
    fun D_PLAY_25_next_skips_a_broken_track() {
        brokenTrack("bad")
        seedTrack("a")
        seedTrack("c")
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "bad", "c")) }
        await { playing("a") }
        command(PlaybackService.ActionNext)
        await { playing("c") }
        awaitListening { attemptRows("bad").singleOrNull()?.first != null }
        assertEquals("skipped", attemptRows("bad").single().first)
    }

    private fun playQueue(vararg ids: String) {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf(*ids)) }
    }

    private fun corrupt(id: String) {
        val file = File(app.filesDir, "$id-corrupt.wav").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        tracks[id] = PlaybackItem(id, id, id, file.absolutePath)
    }

    private fun pausedAt(id: String) = state is PlaybackState.Paused && state.trackIdOrNull() == id

    @Test
    fun D_PLAY_25_next_while_paused_skips_a_broken_track_without_starting_audio() {
        brokenTrack("bad")
        seedTrack("a")
        seedTrack("c")
        playQueue("a", "bad", "c")
        await { playing("a") }
        command(PlaybackService.ActionPause)
        await { pausedAt("a") }
        command(PlaybackService.ActionNext)
        await { pausedAt("c") || playing("c") }
        assertTrue("a skip must not start audio: $state", pausedAt("c"))
    }

    @Test
    fun D_PLAY_25_previous_while_paused_skips_a_broken_track_without_starting_audio() {
        brokenTrack("bad")
        seedTrack("a")
        seedTrack("c")
        playQueue("a", "bad", "c")
        await { playing("a") }
        command(PlaybackService.ActionNext)
        await { playing("c") }
        awaitListening { attemptRows("bad").size == 1 }
        command(PlaybackService.ActionPause)
        await { pausedAt("c") }
        command(PlaybackService.ActionPrevious)
        // Previous keeps walking backwards past the broken file.
        awaitListening { attemptRows("bad").size == 2 }
        await { pausedAt("a") || playing("a") }
        assertTrue("a skip must not start audio: $state", pausedAt("a"))
    }

    @Test
    fun D_PLAY_25_previous_with_only_broken_tracks_behind_turns_forward() {
        brokenTrack("bad")
        seedTrack("b")
        seedTrack("c")
        playQueue("bad", "b", "c")
        await { playing("b") }
        command(PlaybackService.ActionPrevious)
        awaitListening { attemptRows("bad").size == 2 }
        await { playing("b") }
    }

    @Test
    fun D_PLAY_25_repeat_one_moves_past_a_broken_track() {
        brokenTrack("bad")
        seedTrack("a")
        seedTrack("c")
        playQueue("a", "bad", "c")
        await { playing("a") }
        command(PlaybackService.ActionSetRepeat) { putExtra(PlaybackService.RepeatModeExtra, RepeatMode.One.name) }
        command(PlaybackService.ActionSelect) { putExtra(PlaybackService.TrackIdExtra, "bad") }
        await { playing("c") }
        assertEquals(RepeatMode.One, queue.repeatMode)
    }

    @Test
    fun D_PLAY_25_rejected_preload_fallback_skips_a_broken_track() {
        seedTrack("a")
        seedTrack("b")
        seedTrack("c")
        play()
        corrupt("b")
        withPlayer {
            AudioHost.rejectStart(handle())
            render(96_100)
        }
        await { playing("c") }
        awaitListening { attemptRows("b").singleOrNull()?.first != null }
        assertEquals("skipped", attemptRows("b").single().first)
    }

    @Test
    fun D_PLAY_25_output_recovery_skips_a_track_that_no_longer_opens_and_counts_it_once() {
        longTrack("long")
        seedTrack("b")
        playQueue("long", "b")
        await { playing("long") }
        awaitListening { attemptRows("long").size == 1 }
        corrupt("long")
        withPlayer { AudioHost.disconnect(handle()) }
        await { playing("b") }
        awaitListening { attemptRows("long").singleOrNull()?.first == "skipped" && attemptRows("b").size == 1 }
        assertEquals("the open attempt ends; no second one is made", 1, attemptRows("long").size)
    }

    @Test
    fun D_PLAY_25_removing_the_current_track_skips_a_broken_successor() {
        brokenTrack("bad")
        seedTrack("a")
        seedTrack("c")
        playQueue("a", "bad", "c")
        await { playing("a") }
        command(PlaybackService.ActionRemove) { putExtra(PlaybackService.TrackIdExtra, "a") }
        await { playing("c") }
    }

    @Test
    fun D_PLAY_25_repeat_all_with_broken_files_stops_after_one_pass() {
        listOf("bad1", "bad2", "bad3").forEach(::brokenTrack)
        service = Robolectric.buildService(PlaybackService::class.java).create()
        val playJob =
            commandJob(PlaybackService.ActionPlay) {
                putExtra(PlaybackService.TrackIdsExtra, arrayOf("bad1", "bad2", "bad3"))
            }
        command(PlaybackService.ActionSetRepeat) { putExtra(PlaybackService.RepeatModeExtra, RepeatMode.All.name) }
        await { state is PlaybackState.Failed }
        awaitListening { listOf("bad1", "bad2", "bad3").all { attemptRows(it).size == 1 } }
        join(playJob, "repeat-all broken pass")
        assertEquals("one pass over the queue", 3, dailyAttempts())
        assertTrue(state is PlaybackState.Failed)
    }

    @Test
    fun D_PLAY_25_unresolved_queue_item_records_a_skipped_attempt() {
        seedTrack("ghost")
        seedTrack("a")
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("a")) }
        await { playing("a") }
        command(PlaybackService.ActionAppend) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("ghost")) }
        withPlayer { render(96_100) }
        await { state is PlaybackState.Failed }
        awaitListening { attemptRows("ghost").singleOrNull()?.first != null }
        assertEquals("skipped", attemptRows("ghost").single().first)
    }

    @Test
    fun D_LST_07_seek_to_the_end_does_not_count_a_play_and_survives_output_recovery() {
        longTrack("long")
        seedTrack("b")
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("long", "b")) }
        await { playing("long") }
        command(PlaybackService.ActionSeek) { putExtra(PlaybackService.PositionMsExtra, 30_000L) }
        await { (state as? PlaybackState.Playing)?.positionMs?.let { it >= 29_000L } == true }
        withPlayer { AudioHost.disconnect(handle()) }
        await { playing("long") && withPlayer { !isOutputDisconnected() && hasPreloaded() } }
        withPlayer { render(48_000) }
        await { playing("b") }
        awaitListening { attemptRows("long").singleOrNull()?.first != null }
        assertEquals("skipped", attemptRows("long").single().first)
        assertEquals("a seek to the end must not count a play", 0, playCount("long"))
    }

    @Test
    fun D_LST_01_paused_output_loss_keeps_the_same_open_attempt() {
        seedTrack("a")
        play()
        awaitListening { attemptRows("a").size == 1 }
        ShadowSystemClock.advanceBy(20, TimeUnit.SECONDS)
        command(PlaybackService.ActionPause)
        await { state is PlaybackState.Paused }
        withPlayer { AudioHost.disconnect(handle()) }
        ShadowSystemClock.advanceBy(5, TimeUnit.SECONDS)
        command(PlaybackService.ActionResume)
        await { playing("a") }
        // The state is published before the command finishes; wait for its lock.
        withPlayer { }
        assertEquals("resume continues the open attempt", 1, attemptRows("a").size)
        ShadowSystemClock.advanceBy(10, TimeUnit.SECONDS)
        command(PlaybackService.ActionStop)
        awaitListening { attemptRows("a").singleOrNull()?.first == "stopped" }
        assertEquals("20s playing plus 10s after resume, not the paused 5s", 30, attemptRows("a").single().second)
    }

    @Test
    fun D_LST_07_seek_to_the_end_is_a_skip_not_a_completed_play() {
        seedTrack("a")
        seedTrack("b")
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "b")) }
        await { playing("a") }
        command(PlaybackService.ActionSeek) { putExtra(PlaybackService.PositionMsExtra, 2_000L) }
        await { (state as? PlaybackState.Playing)?.positionMs == 1_999L }
        withPlayer { render(9_600) }
        await { playing("b") }
        awaitListening { attemptRows("a").singleOrNull()?.first != null }
        assertEquals("skipped", attemptRows("a").single().first)
    }

    @Test
    fun D_LST_05_D_LST_09_sync_only_playback_records_and_recovers_history() {
        // A migrated library track (formerly sync-only) is recorded from the
        // local table and recovers an interrupted attempt after restart.
        val file = File(app.filesDir, "sync.wav")
        wav(file, 96_000, 4096)
        app.storage.database.openHelper.writableDatabase.execSQL(
            "INSERT INTO tracks (id,path,title,sort_title,file_size,mtime,created_at,updated_at,duration) " +
                "VALUES ('sync',?,'Sync Song','Sync Song',?,0,'2026-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z',100)",
            arrayOf<Any?>(file.absolutePath, file.length()),
        )
        tracks["sync"] = PlaybackItem("sync", "Sync Song", "Sync Artist", file.absolutePath)
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("sync")) }
        await { playing("sync") }
        awaitListening { attemptRows("sync").size == 1 }
        assertEquals(
            "Sync Song",
            app.storage.database.openHelper.writableDatabase
                .query(
                    "SELECT title FROM listening_track_snapshots WHERE track_id = 'sync'",
                ).use { cursor ->
                    cursor.moveToFirst()
                    cursor.getString(0)
                },
        )
        command(PlaybackService.ActionStop)
        awaitListening { attemptRows("sync").single().first == "stopped" }
        app.storage.database.openHelper.writableDatabase.execSQL(
            "INSERT INTO playback_attempts (id,sourceDeviceId,trackId,startedAt,endedAt,startPositionMs,listenedSeconds,endReason) " +
                "VALUES ('open-sync','phone','sync',?,0,0,0,NULL)",
            arrayOf<Any?>(System.currentTimeMillis()),
        )
        runBlocking { app.listening.repository.recoverOpenAttempts() }
        assertEquals(
            "stopped",
            app.storage.database.openHelper.writableDatabase
                .query(
                    "SELECT endReason FROM playback_attempts WHERE id = 'open-sync'",
                ).use { cursor ->
                    cursor.moveToFirst()
                    cursor.getString(0)
                },
        )
    }

    @Test
    fun D_LST_18_deleting_the_playing_track_does_not_resurrect_or_double_count_history() {
        seedTrack("a")
        seedTrack("b")
        play()
        await { playing("a") }
        awaitListening { listeningCount("playback_attempts", "a") == 1 }
        val attemptsBefore = dailyAttempts()
        app.storage.database.openHelper.writableDatabase
            .execSQL("DELETE FROM tracks WHERE id = 'a'")
        tracks.remove("a")
        PlaybackLibraryEvents.tracksDeleted(setOf("a"))
        await { playing("b") }
        awaitListening { attemptRows("a").isEmpty() && attemptRows("b").size == 1 }
        assertEquals("only b's start may reach the daily total", attemptsBefore + 1, dailyAttempts())
        assertEquals(0, listeningCount("listening_sessions", "a"))
        assertEquals(0, listeningCount("daily_track_listening_stats", "a"))
    }

    @Test
    fun D_AUD_11_repeat_and_disabled_notifications_still_update_transport() {
        play(0)
        command(PlaybackService.ActionSetRepeat) { putExtra(PlaybackService.RepeatModeExtra, RepeatMode.One.name) }
        await { queue.repeatMode == RepeatMode.One && withPlayer { hasPreloaded() } }
        assertEquals(.125f, withPlayer { render(96100).last { it != 0f } }, 0f)
        await { playing("a") && withPlayer { hasPreloaded() } }
        assertTrue(notices().isEmpty())
        command(PlaybackService.ActionSetRepeat) { putExtra(PlaybackService.RepeatModeExtra, RepeatMode.Off.name) }
        await { queue.repeatMode == RepeatMode.Off }
        command(PlaybackService.ActionNext)
        await { playing("b") && withPlayer { hasPreloaded() } }
        runBlocking { preferences.setAutoAdvanceNotifications(false) }
        withPlayer { render(96100) }
        await { playing("c") }
        assertTrue(notices().isEmpty())
        runBlocking { preferences.setAutoAdvanceNotifications(true) }
        command(PlaybackService.ActionSetRepeat) { putExtra(PlaybackService.RepeatModeExtra, RepeatMode.All.name) }
        await { queue.repeatMode == RepeatMode.All && withPlayer { hasPreloaded() } }
        withPlayer { render(96100) }
        await { playing("a") }
        assertEquals(listOf("a"), notices())
    }

    @Test
    fun G_17_D_TST_07_mood_radio_starts_with_the_seed_and_survives_queue_edits() {
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = true

                override suspend fun seedExists(trackId: String) = true

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ) = emptyList<MoodRadioTrack>()
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        await { PlaybackService.moodRadioActive.value && queue.activeTrackIds == listOf("a") }

        command(PlaybackService.ActionAppend) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("c", "d")) }
        await { queue.activeTrackIds == listOf("a", "c", "d") }
        command(PlaybackService.ActionPlayNext) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("e")) }
        await { "e" in queue.activeTrackIds }
        command(PlaybackService.ActionReorder) {
            putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "c", "d", "e"))
        }
        await { queue.activeTrackIds == listOf("a", "c", "d", "e") }
        command(PlaybackService.ActionRemove) { putExtra(PlaybackService.TrackIdExtra, "c") }
        await { queue.activeTrackIds == listOf("a", "d", "e") }
        assertTrue("queue edits keep the station", PlaybackService.moodRadioActive.value)
    }

    @Test
    fun G_17_D_TST_07_mood_radio_refill_runs_outside_the_command_lock_and_rechecks() {
        val entered = CountDownLatch(1)
        val releaseRank = CountDownLatch(1)
        val rankCalls =
            java.util.concurrent.atomic
                .AtomicInteger()
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = true

                override suspend fun seedExists(trackId: String) = true

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ): List<MoodRadioTrack> {
                    if (excluding.isEmpty()) return listOf(track("b"))
                    rankCalls.incrementAndGet()
                    entered.countDown()
                    releaseRank.await(10, TimeUnit.SECONDS)
                    return listOf(track("d"))
                }
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        await { PlaybackService.moodRadioActive.value && queue.activeTrackIds == listOf("a", "b") }
        command(PlaybackService.ActionNext)
        assertTrue("refill query entered", entered.await(5, TimeUnit.SECONDS))

        // The audio command lock must still serve transport while ranking.
        command(PlaybackService.ActionPause)
        await { state is PlaybackState.Paused }
        assertEquals(1, rankCalls.get())

        releaseRank.countDown()
        await { queue.activeTrackIds == listOf("a", "b", "d") }
        assertTrue(PlaybackService.moodRadioActive.value)
        assertFalse(state is PlaybackState.Failed)
    }

    @Test
    fun G_17_D_TST_07_mood_radio_refill_error_does_not_fail_playback() {
        val attempted = CountDownLatch(1)
        val rankCalls =
            java.util.concurrent.atomic
                .AtomicInteger()
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = true

                override suspend fun seedExists(trackId: String) = true

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ): List<MoodRadioTrack> {
                    if (excluding.isEmpty()) return listOf(track("b"))
                    rankCalls.incrementAndGet()
                    attempted.countDown()
                    error("rank query failed")
                }
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        await { PlaybackService.moodRadioActive.value && queue.activeTrackIds == listOf("a", "b") }
        command(PlaybackService.ActionNext)
        assertTrue(attempted.await(5, TimeUnit.SECONDS))
        // One attempt per queue state (start, then Next). Several ticker periods
        // must not retry the same state.
        await { rankCalls.get() == 2 }
        repeat(3) { pollAudioForTest() }
        moodRadioRefillJobForTest()?.let { join(it, "mood radio refill retry") }
        assertEquals(2, rankCalls.get())
        assertEquals(listOf("a", "b"), queue.activeTrackIds)
        assertFalse(state is PlaybackState.Failed)
        assertTrue(PlaybackService.moodRadioActive.value)
    }

    @Test
    fun G_17_D_TST_07_mood_radio_cancel_drops_a_late_refill() {
        val entered = CountDownLatch(1)
        val releaseRank = CountDownLatch(1)
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = true

                override suspend fun seedExists(trackId: String) = true

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ): List<MoodRadioTrack> {
                    if (excluding.isEmpty()) return listOf(track("b"))
                    entered.countDown()
                    releaseRank.await(10, TimeUnit.SECONDS)
                    return listOf(track("d"), track("e"), track("f"))
                }
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        await { PlaybackService.moodRadioActive.value && queue.activeTrackIds == listOf("a", "b") }
        command(PlaybackService.ActionNext)
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val refillJob = checkNotNull(moodRadioRefillJobForTest()) { "refill job was not registered" }

        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("a")) }
        await { !PlaybackService.moodRadioActive.value && queue.activeTrackIds == listOf("a") }
        releaseRank.countDown()
        join(refillJob, "cancelled refill")
        assertEquals(listOf("a"), queue.activeTrackIds)
        assertFalse(PlaybackService.moodRadioActive.value)
    }

    @Test
    fun G_17_D_TST_07_mood_radio_refill_rechecks_analysis_before_appending() {
        val entered = CountDownLatch(1)
        val releaseRank = CountDownLatch(1)
        var analysisOff = false
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = !analysisOff

                override suspend fun seedExists(trackId: String) = true

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ): List<MoodRadioTrack> {
                    if (excluding.isEmpty()) return emptyList()
                    entered.countDown()
                    releaseRank.await(10, TimeUnit.SECONDS)
                    return listOf(track("d"))
                }
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        await { PlaybackService.moodRadioActive.value && queue.activeTrackIds == listOf("a") }
        assertTrue("refill query entered", entered.await(5, TimeUnit.SECONDS))
        analysisOff = true
        releaseRank.countDown()
        await { !PlaybackService.moodRadioActive.value }
        assertEquals(listOf("a"), queue.activeTrackIds)
        assertFalse(state is PlaybackState.Failed)
    }

    @Test
    fun G_17_D_TST_07_mood_radio_refill_drops_when_the_library_revision_changes() {
        val entered = CountDownLatch(1)
        val releaseRank = CountDownLatch(1)
        val rankCalls =
            java.util.concurrent.atomic
                .AtomicInteger()
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = true

                override suspend fun seedExists(trackId: String) = true

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ): List<MoodRadioTrack> {
                    if (excluding.isEmpty()) return listOf(track("b"))
                    if (rankCalls.incrementAndGet() > 1) return emptyList()
                    entered.countDown()
                    releaseRank.await(10, TimeUnit.SECONDS)
                    return listOf(track("d"))
                }
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        await { PlaybackService.moodRadioActive.value && queue.activeTrackIds == listOf("a", "b") }
        command(PlaybackService.ActionNext)
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val refillJob = checkNotNull(moodRadioRefillJobForTest()) { "refill job was not registered" }
        PlaybackLibraryEvents.tracksDeleted(setOf("z"))
        await { service!!.get().libraryRevisionForTest() > 0 }
        releaseRank.countDown()
        join(refillJob, "refill after library change")
        assertEquals(listOf("a", "b"), queue.activeTrackIds)
        assertTrue(PlaybackService.moodRadioActive.value)
    }

    @Test
    fun G_17_mood_radio_start_searches_outside_the_command_lock_and_a_newer_play_wins() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = true

                override suspend fun seedExists(trackId: String) = true

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ): List<MoodRadioTrack> {
                    if (excluding.isNotEmpty()) return emptyList()
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    return listOf(track("b"))
                }
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        val startJob = commandJob(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        assertTrue("start search entered", entered.await(5, TimeUnit.SECONDS))

        // The service must still admit a transport command while ranking runs.
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("c")) }
        await { playing("c") && queue.activeTrackIds == listOf("c") }

        release.countDown()
        join(startJob, "superseded mood radio start")
        assertEquals(listOf("c"), queue.activeTrackIds)
        assertFalse(PlaybackService.moodRadioActive.value)
    }

    @Test
    fun G_17_mood_radio_start_failure_leaves_the_queue_and_station_alone() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = true

                override suspend fun seedExists(trackId: String) = true

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ): List<MoodRadioTrack> {
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    if (excluding.isEmpty()) error("rank query failed")
                    return emptyList()
                }
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "b")) }
        await { playing("a") && queue.activeTrackIds == listOf("a", "b") }
        val startJob = commandJob(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        assertTrue("failure search entered", entered.await(5, TimeUnit.SECONDS))
        release.countDown()
        join(startJob, "failed mood radio start")
        assertEquals(listOf("a", "b"), queue.activeTrackIds)
        assertFalse(PlaybackService.moodRadioActive.value)
        assertFalse(state is PlaybackState.Failed)
    }

    @Test
    fun G_17_mood_radio_start_is_dropped_when_analysis_turns_off_during_the_search() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var analysisOff = false
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = !analysisOff

                override suspend fun seedExists(trackId: String) = true

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ): List<MoodRadioTrack> {
                    if (excluding.isNotEmpty()) return emptyList()
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    return listOf(track("b"))
                }
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "b")) }
        await { playing("a") && queue.activeTrackIds == listOf("a", "b") }
        val startJob = commandJob(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        analysisOff = true
        release.countDown()
        join(startJob, "mood radio start turned off")
        assertEquals(listOf("a", "b"), queue.activeTrackIds)
        assertFalse(PlaybackService.moodRadioActive.value)
        assertFalse(state is PlaybackState.Failed)
    }

    @Test
    fun G_17_mood_radio_start_is_dropped_when_the_library_changes_during_the_search() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = true

                override suspend fun seedExists(trackId: String) = true

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ): List<MoodRadioTrack> {
                    if (excluding.isNotEmpty()) return emptyList()
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    return listOf(track("b"))
                }
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "b")) }
        await { playing("a") && queue.activeTrackIds == listOf("a", "b") }
        val startJob = commandJob(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        PlaybackLibraryEvents.tracksDeleted(setOf("z"))
        await { service!!.get().libraryRevisionForTest() > 0 }
        release.countDown()
        join(startJob, "mood radio start after library change")
        assertEquals(listOf("a", "b"), queue.activeTrackIds)
        assertFalse(PlaybackService.moodRadioActive.value)
    }

    @Test
    fun G_17_mood_radio_refill_analysis_check_does_not_hold_the_command_lock() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls =
            java.util.concurrent.atomic
                .AtomicInteger()
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled(): Boolean {
                    // Start reads the switch before and after its search; the refill
                    // check is the third call and blocks here.
                    if (calls.incrementAndGet() > 2) {
                        entered.countDown()
                        release.await(10, TimeUnit.SECONDS)
                    }
                    return true
                }

                override suspend fun seedExists(trackId: String) = true

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ): List<MoodRadioTrack> = if (excluding.isEmpty()) listOf(track("b")) else listOf(track("d"))
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        await { PlaybackService.moodRadioActive.value && queue.activeTrackIds == listOf("a", "b") }
        command(PlaybackService.ActionNext)
        assertTrue("refill analysis check entered", entered.await(5, TimeUnit.SECONDS))
        command(PlaybackService.ActionPause)
        await { state is PlaybackState.Paused }
        release.countDown()
        await { queue.activeTrackIds == listOf("a", "b", "d") }
        assertTrue(PlaybackService.moodRadioActive.value)
    }

    @Test
    fun U_SET_02_T019_lowering_the_limit_keeps_a_valid_crossfade() {
        longTrack("a")
        longTrack("b")
        longTrack("c")
        play(seconds = 4)
        await { playing("a") }
        command(PlaybackService.ActionSeek) {
            putExtra(PlaybackService.PositionMsExtra, 26_000L)
            putExtra(PlaybackService.TrackIdExtra, "a")
        }
        await { service!!.get().isCrossfadingForTest() }
        runBlocking { preferences.setMaxQueueSize(500) }
        await { PlaybackService.maxQueueSize.value == 500 }
        assertTrue("a valid crossfade survives a limit change", service!!.get().isCrossfadingForTest())
    }

    @Test
    fun G_17_mood_radio_does_not_keep_current_while_a_crossfade_is_running() {
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = true

                override suspend fun seedExists(trackId: String) = true

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ): List<MoodRadioTrack> = if (excluding.isEmpty()) listOf(track("c")) else emptyList()
            }
        play(99)
        withPlayer { render(47000) }
        pollAudioForTest()
        pollAudioForTest()
        withPlayer { render(25000) }
        await { playing("b") && withPlayer { isCrossfading() } }

        command(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "b") }
        await { queue.activeTrackIds == listOf("b", "c") && playing("b") }
        // Keeping the current track would leave the old fade running; the
        // station must reload the seed instead.
        assertFalse(withPlayer { isCrossfading() })
        assertTrue(PlaybackService.moodRadioActive.value)
    }

    private val libraryRuntime get() = app.libraryRuntime

    /** This host app never attaches the analysis service, so the test owns the switch. */
    private fun analysisSwitchOn() {
        libraryRuntime.publishAnalysisEnabledForTest(true)
    }

    /** Station a then b, with the first refill (d) committed through [atCommit]. */
    private fun startStationWithRefillHook(atCommit: suspend () -> Unit) {
        val committed = CountDownLatch(1)
        val releaseCommit = CompletableDeferred<Unit>()
        val refillJob =
            java.util.concurrent.atomic
                .AtomicReference<Job?>()
        val hookRan =
            java.util.concurrent.atomic
                .AtomicBoolean()
        val rankCalls =
            java.util.concurrent.atomic
                .AtomicInteger()
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = true

                override suspend fun seedExists(trackId: String) = true

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ): List<MoodRadioTrack> {
                    if (excluding.isEmpty()) return listOf(track("b"))
                    return if (rankCalls.incrementAndGet() == 1) listOf(track("d")) else emptyList()
                }

                override suspend fun beforeRefillCommit() {
                    if (hookRan.compareAndSet(false, true)) {
                        refillJob.set(kotlin.coroutines.coroutineContext[Job])
                        atCommit()
                        committed.countDown()
                        releaseCommit.await()
                    }
                }
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        assertTrue("refill reached its commit", committed.await(10, TimeUnit.SECONDS))
        val job = checkNotNull(refillJob.get()) { "refill job was not captured" }
        releaseCommit.complete(Unit)
        join(job, "mood radio refill commit")
    }

    @Test
    fun G_17_mood_radio_refill_is_dropped_when_analysis_turns_off_at_commit_time() {
        analysisSwitchOn()
        startStationWithRefillHook { libraryRuntime.publishAnalysisEnabledForTest(false) }
        await { !PlaybackService.moodRadioActive.value }
        assertEquals(listOf("a", "b"), queue.activeTrackIds)
    }

    @Test
    fun G_17_mood_radio_refill_is_dropped_when_a_track_is_deleted_at_commit_time() {
        startStationWithRefillHook {
            PlaybackLibraryEvents.tracksDeleted(setOf("z"))
            kotlinx.coroutines.delay(300)
        }
        assertEquals(listOf("a", "b"), queue.activeTrackIds)
        assertTrue(PlaybackService.moodRadioActive.value)
    }

    @Test
    fun G_17_mood_radio_start_stays_dropped_after_analysis_turns_off_and_on_again() {
        analysisSwitchOn()
        val entered = CountDownLatch(1)
        val releaseRank = CountDownLatch(1)
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = true

                override suspend fun seedExists(trackId: String) = true

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ): List<MoodRadioTrack> {
                    if (excluding.isNotEmpty()) return emptyList()
                    entered.countDown()
                    releaseRank.await(10, TimeUnit.SECONDS)
                    return listOf(track("b"))
                }
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "c")) }
        await { playing("a") }
        val startJob = commandJob(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        libraryRuntime.publishAnalysisEnabledForTest(false)
        libraryRuntime.publishAnalysisEnabledForTest(true)
        releaseRank.countDown()
        join(startJob, "mood radio start after analysis flip")
        assertEquals(listOf("a", "c"), queue.activeTrackIds)
        assertFalse(PlaybackService.moodRadioActive.value)
    }

    @Test
    fun G_17_mood_radio_seed_that_fails_to_load_never_becomes_a_station() {
        tracks["g"] = PlaybackItem("g", "g", "g", File(app.filesDir, "missing.wav").absolutePath)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = true

                override suspend fun seedExists(trackId: String): Boolean {
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    return true
                }

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ) = if (excluding.isEmpty()) listOf(track("b")) else emptyList()
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        val startJob = commandJob(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "g") }
        assertTrue("seed check entered", entered.await(5, TimeUnit.SECONDS))
        release.countDown()
        await { state is PlaybackState.Failed }
        join(startJob, "mood radio seed failure")
        assertFalse(PlaybackService.moodRadioActive.value)
    }

    @Test
    fun G_17_mood_radio_queue_titles_are_read_outside_the_command_lock() {
        val entered = CountDownLatch(1)
        val releaseRank = CountDownLatch(1)
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = true

                override suspend fun seedExists(trackId: String) = true

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ): List<MoodRadioTrack> {
                    if (excluding.isEmpty()) return listOf(track("b"))
                    entered.countDown()
                    releaseRank.await(10, TimeUnit.SECONDS)
                    return listOf(track("d"))
                }
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        await { playing("a") }
        blockQueueMetadata = true
        releaseRank.countDown()
        await { queue.activeTrackIds == listOf("a", "b", "d") }
        command(PlaybackService.ActionPause)
        await { state is PlaybackState.Paused }
        blockQueueMetadata = false
    }

    @Test
    fun G_17_mood_radio_refill_consumes_a_pending_native_transition_first() {
        runBlocking { preferences.setCrossfadeSeconds(0) }
        val entered = CountDownLatch(1)
        val releaseRank = CountDownLatch(1)
        val laterSeeds = java.util.concurrent.CopyOnWriteArrayList<String>()
        val rankCalls =
            java.util.concurrent.atomic
                .AtomicInteger()
        val hookRan =
            java.util.concurrent.atomic
                .AtomicBoolean()
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = true

                override suspend fun seedExists(trackId: String) = true

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ): List<MoodRadioTrack> {
                    if (excluding.isEmpty()) return listOf(track("b"))
                    if (rankCalls.incrementAndGet() == 1) {
                        entered.countDown()
                        releaseRank.await(10, TimeUnit.SECONDS)
                        return listOf(track("d"))
                    }
                    laterSeeds += seedId
                    return listOf(track("e"))
                }

                override suspend fun beforeRefillCommit() {
                    // The command lock is held here, so the ticker cannot consume
                    // the promotion first: the refill itself has to.
                    if (hookRan.compareAndSet(false, true)) {
                        val owner = service!!.get()
                        val decoder =
                            owner.javaClass
                                .getDeclaredField("decoder")
                                .apply { isAccessible = true }
                                .get(owner)
                        (decoder as FfmpegDecoder).render(96100)
                    }
                }
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        await { playing("a") && withPlayer { hasPreloaded() } }
        releaseRank.countDown()
        await { queue.activeTrackIds == listOf("a", "b", "e") && playing("b") }
        assertTrue("later refills seed from the promoted track", laterSeeds.all { it == "b" })
    }

    @Test
    fun G_17_mood_radio_start_is_dropped_when_analysis_flips_during_the_seed_check() {
        analysisSwitchOn()
        val entered = CountDownLatch(1)
        val releaseSeed = CountDownLatch(1)
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = true

                override suspend fun seedExists(trackId: String): Boolean {
                    entered.countDown()
                    releaseSeed.await(10, TimeUnit.SECONDS)
                    return true
                }

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ) = if (excluding.isEmpty()) listOf(track("b")) else emptyList()
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("a", "c")) }
        await { playing("a") }
        val startJob = commandJob(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        libraryRuntime.publishAnalysisEnabledForTest(false)
        libraryRuntime.publishAnalysisEnabledForTest(true)
        releaseSeed.countDown()
        join(startJob, "mood radio start after seed flip")
        assertEquals(listOf("a", "c"), queue.activeTrackIds)
        assertFalse(PlaybackService.moodRadioActive.value)
    }

    @Test
    fun G_17_analysis_off_is_published_before_the_linked_preference_is_saved() =
        runBlocking {
            analysisSwitchOn()
            val offs = libraryRuntime.analysisOffCount.value
            var seen: Pair<Boolean?, Int>? = null
            libraryRuntime.analysisCommittedOff {
                seen = libraryRuntime.analysisEnabled.value to libraryRuntime.analysisOffCount.value
            }
            assertEquals(false to offs + 1, seen)
        }

    @Test
    fun G_17_mood_radio_from_a_finished_queue_reopens_the_seed_file() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        app.playbackDependencies.moodRadioBackend =
            object : PlaybackService.MoodRadioBackend {
                override suspend fun analysisEnabled() = true

                override suspend fun seedExists(trackId: String): Boolean {
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    return true
                }

                override suspend fun similarTracks(
                    seedId: String,
                    excluding: List<String>,
                ) = emptyList<MoodRadioTrack>()
            }
        runBlocking { preferences.setCrossfadeSeconds(0) }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("a")) }
        await { playing("a") }
        withPlayer { render(96100) }
        await { state is PlaybackState.Paused }
        assertTrue(File(app.filesDir, "a.wav").delete())

        val startJob = commandJob(PlaybackService.ActionStartMoodRadio) { putExtra(PlaybackService.TrackIdExtra, "a") }
        assertTrue("seed check entered", entered.await(5, TimeUnit.SECONDS))
        release.countDown()
        await { state is PlaybackState.Failed }
        join(startJob, "mood radio from finished queue")
        assertFalse(PlaybackService.moodRadioActive.value)
    }

    private fun track(id: String) = MoodRadioTrack(id, energy = 0.5, danceability = 0.5, brightness = 0.5, tempo = 100.0)

    @Test
    fun D_PLAY_18_seek_for_replaced_track_is_dropped_and_current_seek_finishes_fade() {
        play()
        withPlayer { render(60000) }
        await { playing("b") }

        fun seek(id: String): Job {
            val mutex = serviceField("commandMutex") as Mutex
            lateinit var job: Job
            runBlocking {
                // Hold the lock so the launched seek job cannot finish before it is captured.
                mutex.withLock {
                    job =
                        commandJob(PlaybackService.ActionSeek) {
                            putExtra(PlaybackService.TrackIdExtra, id)
                            putExtra(PlaybackService.PositionMsExtra, 500L)
                        }
                }
            }
            return job
        }
        val staleSeek = seek("a")
        join(staleSeek, "dropped seek for replaced track")
        await { withPlayer { isCrossfading() } }
        withPlayer {
            assertTrue(isCrossfading())
            assertEquals(0L, positionMs())
        }
        val currentSeek = seek("b")
        join(currentSeek, "seek for current track")
        await { withPlayer { positionMs() == 500L && !isCrossfading() && hasPreloaded() } }
        assertEquals(.25f, withPlayer { render(1)[0] }, 0f)
    }

    @Test
    fun D_PLAY_18_stop_during_fade_retires_both_decks() {
        play()
        withPlayer { render(60000) }
        await { playing("b") && withPlayer { isCrossfading() } }
        command(PlaybackService.ActionStop)
        await { state is PlaybackState.Idle && PlaybackService.artworkCrossfade.value == null }
        command(PlaybackService.ActionResume)
        await { playing("b") && withPlayer { hasPreloaded() } }
        assertEquals(.25f, withPlayer { render(1)[0] }, 0f)
    }

    @Test
    fun D_PLAY_18_deletion_during_preload_prunes_b_before_lookup_returns() {
        blocked = "b"
        play()
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        tracks.remove("b")
        PlaybackLibraryEvents.tracksDeleted(setOf("b"))
        await { queue.activeTrackIds == listOf("a", "c") && withPlayer { hasPreloaded() } }
        release.countDown()
        assertTrue(exited.await(5, TimeUnit.SECONDS))
        withPlayer { render(60000) }
        await { playing("c") }
        assertEquals(.375f, withPlayer { render(48002)[96000] }, 0f)
    }

    @Test
    fun D_PLAY_18_new_selection_during_preload_does_not_wait_or_adopt_stale_deck() {
        blocked = "b"
        play()
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        await { preloadJobForTest() != null }
        val stalePreload = checkNotNull(preloadJobForTest()) { "blocked b preload job was not captured" }
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("c")) }
        await { playing("c") }
        release.countDown()
        assertTrue(exited.await(5, TimeUnit.SECONDS))
        join(stalePreload, "superseded preload")
        withPlayer {
            assertFalse(hasPreloaded())
            assertEquals(.375f, render(1)[0], 0f)
        }
    }

    @Test
    fun D_PLAY_31_settings_changed_during_restore_apply_from_first_sample() {
        blocked = "a"
        runBlocking {
            PlaybackSessionStore(app).save(
                PlaybackSession(
                    queue = PlaybackQueueSnapshot(listOf("a", "b"), listOf("a", "b"), 0),
                    trackId = "a",
                    positionMs = 500,
                    volume = .5f,
                ),
            )
        }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        runBlocking {
            EqualizerPreferences(app).apply {
                setEnabled(true)
                setWidth(0f)
            }
            preferences.setCrossfadeSeconds(9)
        }
        release.countDown()
        await { state is PlaybackState.Paused && queue.currentTrackId == "a" }
        command(PlaybackService.ActionResume)
        await { playing("a") }
        assertEquals(9, PlaybackService.crossfadeSeconds.value)
        withPlayer {
            assertEquals(500L, positionMs())
            assertArrayEquals(floatArrayOf(.03125f, .03125f), render(1), 0f)
        }
    }

    @Test
    fun D_PLAY_18_timer_detaches_before_following_preload_when_output_stalls() {
        play()
        withPlayer { render(60000) }
        await { playing("b") && withPlayer { isCrossfading() } }
        // No more hardware callbacks. Desktop still completes at duration + 300ms.
        await { withPlayer { !isCrossfading() && hasPreloaded() } }
        assertNull(PlaybackService.artworkCrossfade.value)
        assertTrue(playing("b"))
    }

    @Test
    fun D_PLAY_18_paused_or_last_400ms_cannot_begin_and_unrelated_edits_keep_fade() {
        play()
        command(PlaybackService.ActionPause)
        await { state is PlaybackState.Paused }
        withPlayer { seekTo(1500) }
        pollAudioForTest()
        pollAudioForTest()
        assertTrue(state is PlaybackState.Paused)
        withPlayer { seekTo(1600) }
        command(PlaybackService.ActionResume)
        await { playing("a") }
        pollAudioForTest()
        pollAudioForTest()
        assertTrue(playing("a"))
        withPlayer { seekTo(1500) }
        await { playing("b") }
        command(PlaybackService.ActionRemove) { putExtra(PlaybackService.TrackIdExtra, "c") }
        await { queue.activeTrackIds == listOf("a", "b") }
        withPlayer { assertTrue(isCrossfading()) }
    }

    @Test
    fun D_PLAY_18_a_selection_after_native_promotion_survives_the_pending_event() {
        play(0)
        withPlayer { render(96100) }
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("c")) }
        await { playing("c") }
        assertEquals(listOf("c"), queue.activeTrackIds)
    }

    @Test
    fun D_PLAY_28_corrupt_custom_profile_cannot_start_the_output() {
        runBlocking {
            app.playbackPreferencesDataStore.edit {
                it[
                    androidx.datastore.preferences.core
                        .stringPreferencesKey("equalizer_user_profiles"),
                ] =
                    """[{"key":"user_x","name":"X","gains":[0]}]"""
            }
        }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, arrayOf("a")) }
        await { state is PlaybackState.Failed }
        assertEquals("Invalid saved equalizer profile", (state as PlaybackState.Failed).reason)
    }

    @Test
    fun D_AUD_21_noisy_route_pauses_and_disconnected_output_reopens_at_the_cursor() {
        play()
        withPlayer { render(12000) }
        app.sendBroadcast(Intent(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        await { state is PlaybackState.Paused }
        withPlayer {
            AudioHost.disconnect(handle())
            assertEquals(250L, positionMs())
        }
        command(PlaybackService.ActionResume)
        await { playing("a") }
        withPlayer {
            assertEquals(250L, positionMs())
            assertEquals(.125f, render(1)[0], 0f)
            AudioHost.disconnect(handle())
        }
        await { playing("a") && withPlayer { !isOutputDisconnected() && hasPreloaded() } }
        assertEquals(250L, withPlayer { positionMs() })
    }

    @Test
    fun D_LST_01_output_change_keeps_the_open_attempt_and_accrues_listened_time() {
        seedTrack("a")
        play()
        await { playing("a") }
        awaitListening { attemptRows("a").size == 1 }
        ShadowSystemClock.advanceBy(20, TimeUnit.SECONDS)
        withPlayer { AudioHost.disconnect(handle()) }
        await { playing("a") && withPlayer { !isOutputDisconnected() && hasPreloaded() } }
        assertEquals("the interrupted attempt stays open", 1, attemptRows("a").size)
        ShadowSystemClock.advanceBy(10, TimeUnit.SECONDS)
        command(PlaybackService.ActionStop)
        awaitListening { attemptRows("a").singleOrNull()?.first == "stopped" }
        assertEquals("20s before the output change plus 10s after", 30, attemptRows("a").single().second)
    }

    // The T008 library tests supply disc ordering and sampling. Exercise both
    // PlaybackCrossfadeTests selections through the service and decoder here.
    @Test
    fun D_PLAY_20_album_keeps_disc_order_empty_lookup_and_filtered_unshuffle() {
        val ids = (listOf(120) + (1..119)).map { it.toString().padStart(3, '0') }
        album.addAll(ids.map { tracks.getValue("a").copy(trackId = it).also { row -> tracks[it] = row } })
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlayAlbum) { putExtra(PlaybackService.AlbumIdExtra, "album") }
        await { playing("120") }
        assertEquals(ids, queue.activeTrackIds)
        command(PlaybackService.ActionPlayAlbum) { putExtra(PlaybackService.AlbumIdExtra, "missing") }
        assertTrue(emptyLookup.await(5, TimeUnit.SECONDS))
        assertEquals(ids, queue.activeTrackIds)
        val filtered = listOf("120", "003", "055")
        command(PlaybackService.ActionShuffle) { putExtra(PlaybackService.TrackIdsExtra, filtered.toTypedArray()) }
        await { queue.shuffle && queue.activeTrackIds.toSet() == filtered.toSet() }
        command(PlaybackService.ActionSetShuffle) { putExtra(PlaybackService.EnabledExtra, false) }
        await { !queue.shuffle }
        assertEquals(filtered, queue.activeTrackIds)
    }

    @Test
    fun D_PLAY_23_empty_then_whole_library_sample_restores_source_order_and_current() {
        runBlocking { PlaybackSessionStore(app).save(PlaybackSession(maxQueueSize = 100)) }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionShuffleLibrary)
        assertTrue(emptyLookup.await(5, TimeUnit.SECONDS))
        assertTrue(queue.activeTrackIds.isEmpty())
        assertFalse(queue.shuffle)
        val ids = (1..200).map { it.toString().padStart(3, '0') }
        sample.addAll(ids.map { tracks.getValue("b").copy(trackId = it).also { row -> tracks[it] = row } })
        sample.removeAll { it.trackId.toInt() % 2 == 1 }
        command(PlaybackService.ActionShuffleLibrary)
        await { queue.shuffle && queue.activeTrackIds.size == 100 && playing(queue.activeTrackIds.first()) }
        val selected = queue.currentTrackId
        assertEquals(.25f, withPlayer { render(1)[0] }, 0f)
        command(PlaybackService.ActionSetShuffle) { putExtra(PlaybackService.EnabledExtra, false) }
        await { !queue.shuffle }
        assertEquals(sample.map { it.trackId }, queue.activeTrackIds)
        assertEquals(selected, queue.currentTrackId)
    }
}
