package me.misa198.airmedy.parity.listening

import android.app.Application
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.misa198.airmedy.library.listening.ListeningDays
import me.misa198.airmedy.library.listening.ListeningEffect
import me.misa198.airmedy.library.listening.ListeningRecorder
import me.misa198.airmedy.library.listening.ListeningSession
import me.misa198.airmedy.library.listening.LocalAnalyticsRepository
import me.misa198.airmedy.library.listening.LocalListeningRepository
import me.misa198.airmedy.library.storage.LocalLibraryRepository
import me.misa198.airmedy.library.listening.PlaybackAttempt
import me.misa198.airmedy.library.listening.PlaybackEndReason
import me.misa198.airmedy.library.listening.PlaybackListeningTracker
import me.misa198.airmedy.library.storage.AirmedyStorage
import me.misa198.airmedy.sync.AndroidLibrarySyncStore
import me.misa198.airmedy.player.DailyPlaybackAttemptStat
import me.misa198.airmedy.player.DailyTrackListeningStat
import me.misa198.airmedy.player.ListeningSession as LegacyListeningSession
import me.misa198.airmedy.player.PlaybackAttempt as LegacyPlaybackAttempt
import me.misa198.airmedy.sync.ListeningSyncProtocol
import me.misa198.airmedy.sync.ListeningSyncSnapshot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class ListeningParityTest {
    private val t0 = 1_800_000_000_000L
    private lateinit var root: File
    private lateinit var storage: AirmedyStorage
    private lateinit var repository: LocalListeningRepository
    private var id = 0

    @Before
    fun setUp() = runBlocking {
        root = File(System.getProperty("java.io.tmpdir"), "airmedy-listening-${System.nanoTime()}").apply { mkdirs() }
        storage = AirmedyStorage(
            RuntimeEnvironment.getApplication(),
            root,
            development = false,
            ioDispatcher = Dispatchers.IO,
        )
        storage.start()
        repository = repository("phone")
    }

    @After
    fun tearDown() {
        storage.close()
        root.deleteRecursively()
    }

    private fun repository(source: String) = LocalListeningRepository(storage.database, sourceDeviceId = { source })

    private fun tracker() = PlaybackListeningTracker { "id-${++id}" }

    private fun sessions(effects: List<ListeningEffect>): List<ListeningSession> =
        effects.mapNotNull { (it as? ListeningEffect.Session)?.value }

    private fun counted(effects: List<ListeningEffect>): Boolean =
        effects.any { it is ListeningEffect.PlayCounted }

    private fun finish(tracker: PlaybackListeningTracker, reason: PlaybackEndReason, at: Long) =
        tracker.finish(reason, at, at)

    // MARK: Tracker (desktop ListeningTests)

    @Test
    fun D_LST_01_flush_persists_played_time_and_drops_short_sessions() {
        val tracker = tracker()
        tracker.start("t", 200_000, 0, t0, t0)
        assertTrue(sessions(finish(tracker, PlaybackEndReason.SKIPPED, t0 + 9_000)).isEmpty())

        tracker.start("t", 200_000, 0, t0, t0)
        val effects = finish(tracker, PlaybackEndReason.STOPPED, t0 + 12_000)
        assertEquals(listOf(12), sessions(effects).map { it.listenedSeconds })
        assertEquals(t0, sessions(effects).first().startedAt)
    }

    @Test
    fun D_LST_01_checkpoint_persists_every_minute_of_uninterrupted_playback() {
        val tracker = tracker()
        tracker.start("t", 600_000, 0, t0, t0)
        assertTrue(sessions(tracker.tick("t", 59_000, true, t0 + 59_000, t0 + 59_000)).isEmpty())
        val first = sessions(tracker.tick("t", 60_000, true, t0 + 60_000, t0 + 60_000))
        assertEquals(listOf(60), first.map { it.listenedSeconds })
        assertEquals(t0 + 60_000, first.first().endedAt)
        assertEquals(listOf(15), sessions(finish(tracker, PlaybackEndReason.STOPPED, t0 + 75_000)).map { it.listenedSeconds })
    }

    @Test
    fun D_LST_01_interruption_flushes_active_time_before_suspending_both_clocks() {
        val tracker = tracker()
        tracker.start("t", 200_000, 0, t0, t0)
        tracker.suspendForInterruption(t0 + 20_000)
        tracker.resumeAfterInterruption(t0 + 50_000)
        val effects = finish(tracker, PlaybackEndReason.STOPPED, t0 + 60_000)
        assertEquals(listOf(30), sessions(effects).map { it.listenedSeconds })
        assertEquals(30, (effects.last() as ListeningEffect.AttemptFinished).value.listenedSeconds)
    }

    @Test
    fun D_LST_02_attempt_survives_pause_and_resume_while_sessions_split() {
        val tracker = tracker()
        val start = tracker.start("t", 200_000, 42_000, t0, t0)
        val paused = tracker.pause(t0 + 23_000, t0 + 23_000)
        val resumed = tracker.resume("t", 200_000, 65_000, t0 + 100_000, t0 + 100_000)
        val ended = finish(tracker, PlaybackEndReason.STOPPED, t0 + 160_000)

        val attempt = (start.single() as ListeningEffect.AttemptStarted).value
        assertEquals(42_000L, attempt.startPositionMs)
        assertTrue(resumed.isEmpty())
        assertEquals(listOf(23, 60), sessions(paused + ended).map { it.listenedSeconds })
        val finished = ended.last() as ListeningEffect.AttemptFinished
        assertEquals(attempt.id, finished.value.id)
        assertEquals(PlaybackEndReason.STOPPED, finished.value.endReason)
        assertEquals(83, finished.value.listenedSeconds)
        assertEquals(t0 + 160_000, finished.value.endedAt)
    }

    @Test
    fun D_LST_02_restored_track_resume_starts_session_and_attempt() {
        val tracker = tracker()
        tracker.selected("t", 200_000, 50_000, t0)
        assertTrue(finish(tracker, PlaybackEndReason.SKIPPED, t0 + 5_000).isEmpty())
        val resumed = tracker.resume("t", 200_000, 50_000, t0 + 10_000, t0 + 10_000)
        val attempt = (resumed.single() as ListeningEffect.AttemptStarted).value
        assertEquals(50_000L, attempt.startPositionMs)
        assertEquals(listOf(20), sessions(tracker.pause(t0 + 30_000, t0 + 30_000)).map { it.listenedSeconds })
    }

    @Test
    fun D_LST_02_starting_a_different_track_closes_the_open_attempt_instead_of_overwriting_it() {
        val tracker = tracker()
        tracker.start("outgoing", 200_000, 0, t0, t0)
        val effects = tracker.start("incoming", 200_000, 0, t0 + 5_000, t0 + 5_000)
        val closed = effects.filterIsInstance<ListeningEffect.AttemptFinished>().single()
        assertEquals("outgoing", closed.value.trackId)
        assertEquals(PlaybackEndReason.SKIPPED, closed.value.endReason)
        assertEquals("incoming", (effects.last() as ListeningEffect.AttemptStarted).value.trackId)
    }

    @Test
    fun D_LST_03_now_playing_and_play_thresholds_count_once() {
        val tracker = tracker()
        tracker.start("t", 200_000, 0, t0, t0)
        assertTrue(tracker.tick("t", 500, true, t0 + 500, t0 + 500).isEmpty())
        assertEquals(listOf<ListeningEffect>(ListeningEffect.NowPlaying("t")), tracker.tick("t", 3_000, true, t0 + 3_000, t0 + 3_000))
        val checkpoint = tracker.tick("t", 99_000, true, t0 + 99_000, t0 + 99_000)
        assertFalse(counted(checkpoint))
        assertEquals(listOf(false), sessions(checkpoint).map { it.qualifiedPlay })
        assertEquals(
            listOf<ListeningEffect>(
                ListeningEffect.PlayCounted("t"),
                ListeningEffect.Scrobble("t", t0),
            ),
            tracker.tick("t", 100_000, true, t0 + 100_000, t0 + 100_000),
        )
        assertTrue(tracker.tick("t", 150_000, true, t0 + 150_000, t0 + 150_000).isEmpty())
        val ended = sessions(finish(tracker, PlaybackEndReason.COMPLETED, t0 + 160_000))
        assertEquals(listOf(true), ended.map { it.qualifiedPlay })
        assertEquals(listOf(61), ended.map { it.listenedSeconds })
    }

    @Test
    fun D_LST_03_scrobble_cap_short_tracks_and_stale_reports_do_not_count() {
        val long = tracker()
        long.start("long", 1_200_000, 0, t0, t0)
        long.tick("long", 1_000, true, t0 + 1_000, t0 + 1_000)
        assertFalse(counted(long.tick("long", 239_000, true, t0 + 239_000, t0 + 239_000)))
        assertTrue(counted(long.tick("long", 240_000, true, t0 + 240_000, t0 + 240_000)))

        val short = tracker()
        short.start("short", 29_000, 0, t0, t0)
        short.tick("short", 1_000, true, t0 + 1_000, t0 + 1_000)
        assertFalse(counted(short.tick("short", 28_000, true, t0 + 28_000, t0 + 28_000)))

        val stale = tracker()
        stale.start("s", 200_000, 0, t0, t0)
        assertTrue(stale.tick("s", 150_000, true, t0 + 1_000, t0 + 1_000).isEmpty())
        assertTrue(stale.tick("other", 1_000, true, t0 + 1_000, t0 + 1_000).isEmpty())
        assertTrue(stale.tick("s", 1_000, false, t0 + 1_000, t0 + 1_000).isEmpty())
        assertFalse(counted(stale.tick("s", 110_000, false, t0 + 110_000, t0 + 110_000)))
    }

    @Test
    fun D_LST_02_seek_adjusts_scrobble_start_and_restart_counts_again() {
        val tracker = tracker()
        tracker.start("t", 200_000, 0, t0, t0)
        tracker.seeked(120_000, t0 + 5_000)
        val afterSeek = tracker.tick("t", 120_500, true, t0 + 5_500, t0 + 5_500)
        assertTrue(afterSeek.contains(ListeningEffect.Scrobble("t", t0 - 115_000)))
        assertFalse(counted(tracker.tick("t", 500, true, t0 + 200_000, t0 + 200_000)))
        assertTrue(counted(tracker.tick("t", 100_000, true, t0 + 300_000, t0 + 300_000)))
    }

    @Test
    fun D_LST_06_crossfade_splits_overlap_between_tracks() {
        val tracker = tracker()
        tracker.start("out", 200_000, 0, t0, t0)
        val handOff = tracker.crossfadeStarted("out", "in", 200_000, 8_000, t0 + 100_000, t0 + 100_000)
        assertEquals(listOf("out"), sessions(handOff).map { it.trackId })
        assertTrue(handOff.any { (it as? ListeningEffect.AttemptFinished)?.value?.endReason == PlaybackEndReason.COMPLETED })
        val share = sessions(tracker.crossfadeFinished(t0 + 104_000, t0 + 104_000))
        assertEquals(listOf("out"), share.map { it.trackId })
        assertEquals(listOf(2), share.map { it.listenedSeconds })
        assertEquals(listOf(false), share.map { it.qualifiedPlay })
        assertEquals(listOf(18), sessions(finish(tracker, PlaybackEndReason.STOPPED, t0 + 120_000)).map { it.listenedSeconds })
        assertTrue(tracker.crossfadeFinished(t0 + 130_000, t0 + 130_000).isEmpty())
    }

    @Test
    fun D_LST_07_seek_never_finishes_an_attempt_as_completed() {
        val tracker = tracker()
        tracker.start("t", 200_000, 0, t0, t0)
        tracker.seeked(199_000, t0 + 10_000)
        val effects = tracker.tick("t", 199_000, false, t0 + 10_000, t0 + 10_000)
        assertTrue(effects.none { it is ListeningEffect.AttemptFinished })
        assertEquals(PlaybackEndReason.SKIPPED, (finish(tracker, PlaybackEndReason.SKIPPED, t0 + 11_000).last() as ListeningEffect.AttemptFinished).value.endReason)
    }

    @Test
    fun D_LST_08_paused_ticks_and_short_stops_accrue_no_session_seconds() {
        val tracker = tracker()
        tracker.start("t", 200_000, 0, t0, t0)
        assertTrue(sessions(tracker.pause(t0 + 2_000, t0 + 2_000)).isEmpty())
        assertTrue(sessions(tracker.tick("t", 50_000, false, t0 + 50_000, t0 + 50_000)).isEmpty())
        assertTrue(sessions(finish(tracker, PlaybackEndReason.STOPPED, t0 + 60_000)).isEmpty())
    }

    @Test
    fun D_LST_04_local_day_split_at_midnight() {
        val zone = ZoneId.of("Asia/Ho_Chi_Minh")
        val start = LocalDate.of(2026, 7, 22).atTime(23, 59, 50).atZone(zone).toInstant().toEpochMilli()
        assertEquals(
            mapOf("2026-07-22" to 10, "2026-07-23" to 10),
            ListeningDays.split(start, start + 20_000, 20, zone),
        )
        assertEquals(mapOf("2026-07-22" to 7), ListeningDays.split(start, start, 7, zone))
    }

    @Test
    fun D_PLAY_19_crossfade_completion_finalizes_the_outgoing_attempt_and_preloads_the_next() {
        val tracker = tracker()
        val queue = me.misa198.airmedy.player.PlaybackQueue()
        assertEquals(
            me.misa198.airmedy.player.QueueTransition.Play("out"),
            queue.play(me.misa198.airmedy.player.PlaybackRequest(listOf("out", "in"), 0)),
        )
        tracker.start("out", 200_000, 0, t0, t0)
        val handOff = tracker.crossfadeStarted("out", "in", 200_000, 8_000, t0 + 100_000, t0 + 100_000)
        assertEquals(
            PlaybackEndReason.COMPLETED,
            (handOff.filterIsInstance<ListeningEffect.AttemptFinished>().single()).value.endReason,
        )
        assertEquals("in", (handOff.last() as ListeningEffect.AttemptStarted).value.trackId)
        assertEquals(me.misa198.airmedy.player.QueueTransition.Play("in"), queue.next())
    }

    @Test
    fun D_PLAY_24_end_of_track_advances_and_only_a_qualified_attempt_counts_a_play() {
        val queue = me.misa198.airmedy.player.PlaybackQueue()
        queue.play(me.misa198.airmedy.player.PlaybackRequest(listOf("a", "b"), 0))
        val completed = tracker()
        completed.start("a", 200_000, 0, t0, t0)
        completed.tick("a", 500, true, t0 + 500, t0 + 500)
        assertTrue(counted(completed.tick("a", 100_000, true, t0 + 100_000, t0 + 100_000)))
        val finish = finish(completed, PlaybackEndReason.COMPLETED, t0 + 120_000)
        assertEquals(PlaybackEndReason.COMPLETED, (finish.last() as ListeningEffect.AttemptFinished).value.endReason)
        assertEquals(me.misa198.airmedy.player.QueueTransition.Play("b"), queue.next())

        val skipped = tracker()
        skipped.start("b", 200_000, 0, t0, t0)
        skipped.tick("b", 1_000, true, t0 + 1_000, t0 + 1_000)
        assertFalse(counted(finish(skipped, PlaybackEndReason.SKIPPED, t0 + 20_000)))
    }

    @Test
    fun D_PLAY_25_failed_load_is_recorded_as_skipped_and_the_queue_advances() {
        val queue = me.misa198.airmedy.player.PlaybackQueue()
        queue.play(me.misa198.airmedy.player.PlaybackRequest(listOf("a", "b"), 0))
        val tracker = tracker()
        tracker.start("a", 200_000, 0, t0, t0)
        val effects = finish(tracker, PlaybackEndReason.SKIPPED, t0 + 1_000)
        assertEquals(PlaybackEndReason.SKIPPED, (effects.last() as ListeningEffect.AttemptFinished).value.endReason)
        assertEquals(me.misa198.airmedy.player.QueueTransition.Play("b"), queue.next())
    }

    @Test
    fun D_TST_02_queue_policy_and_listening_contract_share_one_selection() {
        val queue = me.misa198.airmedy.player.PlaybackQueue()
        queue.play(me.misa198.airmedy.player.PlaybackRequest(listOf("a", "b", "c"), 1))
        assertEquals("b", queue.snapshot().currentTrackId)
        assertEquals(me.misa198.airmedy.player.QueueTransition.Play("c"), queue.next())
        // The same selected track feeds the tracker, so the attempt and the queue agree.
        val tracker = tracker()
        val effects = tracker.start("b", 200_000, 0, t0, t0)
        assertEquals("b", (effects.single() as ListeningEffect.AttemptStarted).value.trackId)
    }

    @Test
    fun D_TST_13_listening_tests_use_a_deterministic_clock_and_never_sleep() {
        val first = tracker()
        val second = tracker()
        first.start("t", 200_000, 0, t0, t0)
        second.start("t", 200_000, 0, t0, t0)
        val a = sessions(finish(first, PlaybackEndReason.STOPPED, t0 + 12_000)).single()
        val b = sessions(finish(second, PlaybackEndReason.STOPPED, t0 + 12_000)).single()
        assertEquals(a.startedAt, b.startedAt)
        assertEquals(a.endedAt, b.endedAt)
        assertEquals(a.listenedSeconds, b.listenedSeconds)
    }

    @Test
    fun D_TST_27_sync_validation_error_text_is_exact() {
        val now = 1_800_000_000_000L
        val snapshot = ListeningSyncSnapshot(
            reconciliationId = "r",
            dailyAttempts = listOf(DailyPlaybackAttemptStat("m", "2027-01-15", 1, 1, 1, 0, 3)),
        )
        assertEquals(
            "daily_attempt[0] 2027-01-15: more ended than attempts 1, completed 1, skipped 1, stopped 0, listened_seconds 3",
            ListeningSyncProtocol.validationFailure(snapshot, now),
        )
    }

    @Test
    fun D_DB_16_listening_history_tables_and_migration_are_present() {
        val ledger = rows("SELECT name FROM schema_migrations WHERE version = 6").single()
        assertEquals(listOf("listening_history_cleanup"), ledger)
        for ((table, columns) in mapOf(
            "listening_sessions" to listOf("id", "sourceDeviceId", "trackId", "startedAt", "endedAt", "listenedSeconds", "qualifiedPlay"),
            "playback_attempts" to listOf("id", "sourceDeviceId", "trackId", "startedAt", "endedAt", "startPositionMs", "listenedSeconds", "endReason"),
            "daily_track_listening_stats" to listOf("sourceDeviceId", "localDate", "trackId", "listenedSeconds", "playCount"),
            "daily_playback_attempt_stats" to listOf("sourceDeviceId", "localDate", "attempts", "completed", "skipped", "stopped", "listenedSeconds"),
            "listening_track_snapshots" to listOf("track_id", "title", "album_title", "artwork_key"),
            "listening_track_snapshot_artists" to listOf("track_id", "artist_id", "name", "position"),
            "listening_track_snapshot_genres" to listOf("track_id", "genre_id", "name", "position"),
        )) {
            val actual = db().query("PRAGMA table_info($table)").use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
            }
            assertTrue("$table columns: $actual", actual.containsAll(columns))
        }
    }

    @Test
    fun D_DOM_30_listening_session_rules_are_minimum_ten_seconds_and_one_minute_checkpoints() {
        val tracker = tracker()
        tracker.start("t", 200_000, 0, t0, t0)
        assertTrue(sessions(finish(tracker, PlaybackEndReason.SKIPPED, t0 + 9_999)).isEmpty())
        tracker.start("t", 200_000, 0, t0, t0)
        assertEquals(listOf(10), sessions(finish(tracker, PlaybackEndReason.STOPPED, t0 + 10_000)).map { it.listenedSeconds })

        tracker.start("t", 200_000, 0, t0, t0)
        assertTrue(sessions(tracker.tick("t", 59_999, true, t0 + 59_999, t0 + 59_999)).isEmpty())
        assertEquals(listOf(60), sessions(tracker.tick("t", 60_000, true, t0 + 60_000, t0 + 60_000)).map { it.listenedSeconds })
        // A load alone and a skip before the play threshold record no play count.
        val loaded = tracker()
        loaded.selected("t", 200_000, 0, t0)
        assertTrue(finish(loaded, PlaybackEndReason.SKIPPED, t0 + 20_000).isEmpty())
        val skipped = tracker()
        skipped.start("short", 200_000, 0, t0, t0)
        skipped.tick("short", 1_000, true, t0 + 1_000, t0 + 1_000)
        assertFalse(counted(finish(skipped, PlaybackEndReason.SKIPPED, t0 + 20_000)))
    }

    // MARK: SQLite (desktop listening_repository_test write cases)

    @Test
    fun D_LST_09_D_LST_15_sessions_roll_up_by_local_day_once_and_play_counts_on_end_day() = runBlocking {
        track("t1")
        val calendar = ZoneId.systemDefault()
        val midnight = LocalDate.now().minusDays(1).atStartOfDay(calendar).toInstant().toEpochMilli()
        val session = ListeningSession("s1", "t1", midnight - 30_000, midnight + 30_000, 60, qualifiedPlay = true)
        repository.recordSession(session)
        repository.recordSession(session)
        repository.recordSession(ListeningSession("s2", "t1", midnight + 60_000, midnight + 105_000, 45, qualifiedPlay = false))
        repository.incrementPlayCount("t1")

        assertEquals(listOf(2), integers("SELECT count(*) FROM listening_sessions"))
        val rows = rows("SELECT localDate,listenedSeconds,playCount FROM daily_track_listening_stats ORDER BY localDate")
        assertEquals(
            listOf(ListeningDays.key(midnight - 30_000), ListeningDays.key(midnight)),
            rows.map { it[0] },
        )
        assertEquals(listOf("30", "75"), rows.map { it[1] })
        assertEquals(listOf("0", "1"), rows.map { it[2] })
        assertEquals(listOf(1), integers("SELECT play_count FROM tracks WHERE id='t1'"))
    }

    @Test
    fun D_LST_09_room_flow_emits_a_new_session_and_a_new_screen_reader_sees_it() = runBlocking {
        track("live")
        val emitted = CompletableDeferred<List<me.misa198.airmedy.library.listening.LocalDailyTrackStatRow>>()
        val collector = launch(Dispatchers.Default) {
            repository.dailyTrackStats.collect { rows ->
                if (rows.any { it.trackId == "live" }) {
                    emitted.complete(rows)
                    this@launch.cancel()
                }
            }
        }
        delay(100)
        repository.recordSession(ListeningSession("live-session", "live", t0, t0 + 20_000, 20, qualifiedPlay = false))
        val rows = withTimeout(5_000) { emitted.await() }
        collector.cancelAndJoin()
        assertEquals(20, rows.single { it.trackId == "live" }.listenedSeconds)

        // Activity recreation builds a new view model over the same repository;
        // its first read already includes the persisted session.
        val recreated = repository("phone").dailyTrackStats.first()
        assertEquals(20, recreated.single { it.trackId == "live" }.listenedSeconds)
    }

    @Test
    fun D_LST_09_activating_a_plan_completes_history_snapshots() = runBlocking {
        seedSyncPlan(active = 0)
        db().execSQL(
            "INSERT INTO daily_track_listening_stats (sourceDeviceId,localDate,trackId,listenedSeconds,playCount) " +
                "VALUES ('desktop','2026-01-02','sync',120,2)",
        )
        AndroidLibrarySyncStore(storage.database, root).activate("p")
        assertEquals(listOf("Sync Song"), strings("SELECT title FROM listening_track_snapshots WHERE track_id='sync'"))
    }

    @Test
    fun D_LST_09_unpairing_completes_snapshots_before_removing_sync_rows() = runBlocking {
        seedSyncPlan(active = 1)
        db().execSQL(
            "INSERT INTO daily_track_listening_stats (sourceDeviceId,localDate,trackId,listenedSeconds,playCount) " +
                "VALUES ('desktop','2026-01-02','sync',120,2)",
        )
        AndroidLibrarySyncStore(storage.database, root).clearAll()
        assertEquals(listOf(0), integers("SELECT count(*) FROM sync_tracks"))
        assertEquals(listOf("Sync Song"), strings("SELECT title FROM listening_track_snapshots WHERE track_id='sync'"))
        val insights = LocalAnalyticsRepository(storage.database, LocalLibraryRepository(storage.database))
            .listeningInsights(me.misa198.airmedy.library.listening.ListeningRange.ALL, null, t0)
        assertEquals("Sync Song", insights.topTracks.single { it.track.id == "sync" }.track.title)
    }

    @Test
    fun D_LST_05_storage_start_only_fills_missing_snapshots() = runBlocking {
        track("local")
        repository.recordAttemptStart(PlaybackAttempt("a", "local", t0, 0))
        db().execSQL("UPDATE listening_track_snapshots SET title='Cached Title' WHERE track_id='local'")
        storage.close()
        storage = AirmedyStorage(
            RuntimeEnvironment.getApplication(),
            root,
            development = false,
            ioDispatcher = Dispatchers.IO,
        )
        storage.start()
        repository = repository("phone")
        assertEquals(listOf("Cached Title"), strings("SELECT title FROM listening_track_snapshots WHERE track_id='local'"))
    }

    @Test
    fun D_LST_18_track_check_and_write_share_one_transaction() = runBlocking {
        track("race")
        val checks = mutableListOf<Boolean>()
        val racing = LocalListeningRepository(
            storage.database,
            sourceDeviceId = { "phone" },
            afterTrackCheck = { checks += db().inTransaction() },
        )
        racing.recordSession(ListeningSession("race-session", "race", t0, t0 + 20_000, 20, qualifiedPlay = true))
        racing.recordAttemptStart(PlaybackAttempt("race-attempt", "race", t0, 0))
        racing.finalizeAttempt(
            PlaybackAttempt(
                "race-attempt",
                "race",
                t0,
                0,
                endedAt = t0 + 10_000,
                listenedSeconds = 10,
                endReason = PlaybackEndReason.COMPLETED,
            ),
        )
        assertEquals(3, checks.size)
        assertTrue("every existence check must run inside the write transaction", checks.all { it })
    }

    @Test
    fun D_LST_09_unpairing_clears_sync_rows_but_keeps_this_phones_history() = runBlocking {
        track("phone-track")
        repository.recordSession(ListeningSession("phone-session", "phone-track", t0, t0 + 20_000, 20, qualifiedPlay = true))
        db().execSQL("INSERT INTO sync_plans (planId,desktopId,manifestJson,state,active) VALUES ('p','desk','{}','committed',1)")
        db().execSQL(
            "INSERT INTO sync_tracks (planId,trackId,title,artists,album,albumId,artworkKey,playCount,createdAt,discNumber,trackNumber,syncOrder,rawJson) " +
                "VALUES ('p','desk-track','Desk Song','Desk Artist','','','',0,'',0,0,0,'{}')",
        )
        assertEquals(listOf(1), integers("SELECT count(*) FROM sync_tracks"))

        AndroidLibrarySyncStore(storage.database, root).clearAll()

        assertEquals(listOf(0), integers("SELECT count(*) FROM sync_tracks"))
        assertEquals(listOf(1), integers("SELECT count(*) FROM listening_sessions"))
        assertEquals(listOf(1), integers("SELECT count(*) FROM daily_track_listening_stats"))
    }

    @Test
    fun D_LST_15_attempts_aggregate_recover_and_cleanup() = runBlocking {
        track("t1")
        val now = System.currentTimeMillis()
        for ((index, reason) in listOf(PlaybackEndReason.COMPLETED, PlaybackEndReason.SKIPPED, PlaybackEndReason.STOPPED).withIndex()) {
            var attempt = PlaybackAttempt("a$index", "t1", now, 12_000)
            repository.recordAttemptStart(attempt)
            attempt = attempt.copy(endedAt = now + 60_000, listenedSeconds = 60, endReason = reason)
            repository.finalizeAttempt(attempt)
            repository.finalizeAttempt(attempt)
        }
        repository.finalizeAttempt(
            PlaybackAttempt("lost", "t1", now, 0, endedAt = now + 5_000, listenedSeconds = 5, endReason = PlaybackEndReason.SKIPPED),
        )
        repository.recordAttemptStart(PlaybackAttempt("open", "t1", now, 0))
        repository.recoverOpenAttempts()

        val stats = rows("SELECT attempts,completed,skipped,stopped,listenedSeconds FROM daily_playback_attempt_stats").single()
        assertEquals(listOf("5", "1", "2", "2", "185"), stats)
        assertEquals(listOf("stopped"), rows("SELECT endReason FROM playback_attempts WHERE id='open'").single())
        assertEquals(listOf("0"), rows("SELECT listenedSeconds FROM playback_attempts WHERE id='open'").single())

        val old = now - 181L * 86_400_000
        repository.recordSession(ListeningSession("old", "t1", old, old + 60_000, 60, qualifiedPlay = false))
        repository.cleanupListening(now - 180L * 86_400_000)
        assertEquals(listOf(0), integers("SELECT count(*) FROM listening_sessions"))
        assertEquals(listOf(5), integers("SELECT count(*) FROM playback_attempts"))
        assertEquals("aggregates are kept", listOf(1), integers("SELECT count(*) FROM daily_track_listening_stats"))
    }

    @Test
    fun D_LST_16_validation_names_the_broken_row() {
        val now = 1_800_000_000_000L
        val valid = ListeningSyncSnapshot(
            reconciliationId = "r",
            sessions = listOf(
                LegacyListeningSession("s", "m", "t", now - 1_000, now, 1, false),
            ),
        )
        assertNull(ListeningSyncProtocol.validationFailure(valid, now))
        assertTrue(ListeningSyncProtocol.isValid(valid, now))

        val future = valid.copy(
            sessions = listOf(valid.sessions.single().copy(endedAt = now + 301_000)),
        )
        assertEquals(
            "session[0]: ended_at ${now + 301_000} after now ${now + 300_000}",
            ListeningSyncProtocol.validationFailure(future, now),
        )

        val attempt = valid.copy(attempts = listOf(LegacyPlaybackAttempt("a", "m", "t", now - 1_000, startPositionMs = 0)))
        assertEquals("attempt[0]: ended_at 0 before started_at ${now - 1_000}", ListeningSyncProtocol.validationFailure(attempt, now))

        val daily = valid.copy(
            dailyAttempts = listOf(DailyPlaybackAttemptStat("m", "2027-01-15", 1, 1, 1, 0, 3)),
        )
        assertEquals(
            "daily_attempt[0] 2027-01-15: more ended than attempts 1, completed 1, skipped 1, stopped 0, listened_seconds 3",
            ListeningSyncProtocol.validationFailure(daily, now),
        )

        val overflow = valid.copy(
            dailyAttempts = listOf(
                DailyPlaybackAttemptStat("m", "2027-01-15", 0, 1_000_000_000, 1_000_000_000, 1_000_000_000, 3),
            ),
        )
        assertEquals(
            "daily_attempt[0] 2027-01-15: more ended than attempts 0, completed 1000000000, " +
                "skipped 1000000000, stopped 1000000000, listened_seconds 3",
            ListeningSyncProtocol.validationFailure(overflow, now),
        )
    }

    @Test
    fun D_LST_18_deleting_a_track_removes_history_but_keeps_attempt_totals() = runBlocking {
        track("gone")
        repository.recordSession(ListeningSession("s", "gone", t0, t0 + 20_000, 20, qualifiedPlay = true))
        val attempt = PlaybackAttempt("a", "gone", t0, 0, endedAt = t0 + 20_000, listenedSeconds = 20, endReason = PlaybackEndReason.COMPLETED)
        repository.recordAttemptStart(attempt)
        repository.finalizeAttempt(attempt)
        assertEquals(listOf(1), integers("SELECT count(*) FROM daily_track_listening_stats"))

        db().execSQL("DELETE FROM tracks WHERE id = 'gone'")
        assertEquals(listOf(0), integers("SELECT count(*) FROM listening_sessions"))
        assertEquals(listOf(0), integers("SELECT count(*) FROM playback_attempts"))
        assertEquals(listOf(0), integers("SELECT count(*) FROM daily_track_listening_stats"))
        assertEquals(listOf(1), integers("SELECT count(*) FROM daily_playback_attempt_stats"))
    }

    @Test
    fun D_LST_18_late_writes_after_track_deletion_do_not_reinsert_history_or_double_count() = runBlocking {
        track("gone")
        val attempt = PlaybackAttempt("late", "gone", t0, 0)
        repository.recordAttemptStart(attempt)
        repository.recordSession(ListeningSession("late-session", "gone", t0, t0 + 20_000, 20, qualifiedPlay = false))
        db().execSQL("DELETE FROM tracks WHERE id = 'gone'")

        // The delete trigger removed the rows; these are the queue's late writes.
        repository.recordSession(ListeningSession("late-session-2", "gone", t0, t0 + 20_000, 20, qualifiedPlay = false))
        repository.finalizeAttempt(
            attempt.copy(endedAt = t0 + 20_000, listenedSeconds = 20, endReason = PlaybackEndReason.STOPPED),
        )

        assertEquals(listOf(0), integers("SELECT count(*) FROM listening_sessions"))
        assertEquals(listOf(0), integers("SELECT count(*) FROM playback_attempts"))
        assertEquals(listOf(0), integers("SELECT count(*) FROM daily_track_listening_stats"))
        assertEquals(
            "a deleted track's start counts once, and its late finish must not add another attempt",
            listOf("1", "0", "0", "0", "0"),
            rows("SELECT attempts,completed,skipped,stopped,listenedSeconds FROM daily_playback_attempt_stats").single(),
        )
    }

    @Test
    fun D_LST_03_D_LST_09_playback_effects_record_and_a_new_reader_sees_the_albumless_track() = runBlocking {
        track("session")
        val recorder = ListeningRecorder(repository)
        recorder.start()
        val tracker = tracker()
        recorder.submit(tracker.start("session", 200_000, 0, t0, t0))
        recorder.submit(tracker.tick("session", 500, true, t0 + 500, t0 + 500))
        recorder.submit(tracker.tick("session", 100_000, true, t0 + 100_000, t0 + 100_000))
        recorder.submit(finish(tracker, PlaybackEndReason.COMPLETED, t0 + 120_000))
        recorder.shutdown()

        assertEquals("the 60 s checkpoint is its own row", listOf(2), integers("SELECT count(*) FROM listening_sessions"))
        assertEquals(listOf("120"), rows("SELECT listenedSeconds FROM daily_track_listening_stats").single())
        assertEquals(listOf("1"), rows("SELECT playCount FROM daily_track_listening_stats").single())
        assertEquals(listOf(1), integers("SELECT play_count FROM tracks WHERE id='session'"))

        // A fresh reader sees the persisted rows, and the albumless track still hydrates.
        val fresh = repository("phone")
        assertEquals(1, fresh.dailyTrackStats.first().size)
        val insights = LocalAnalyticsRepository(storage.database, LocalLibraryRepository(storage.database))
            .listeningInsights(
                me.misa198.airmedy.library.listening.ListeningRange.SEVEN_DAYS,
                setOf("phone"),
                t0 + 200_000,
            )
        assertEquals(listOf("session"), insights.topTracks.map { it.track.id })
    }

    @Test
    fun D_LST_05_history_and_recovery_survive_a_process_reopen() = runBlocking {
        track("kept")
        val session = ListeningSession("s", "kept", t0, t0 + 20_000, 20, qualifiedPlay = true)
        repository.recordSession(session)
        repository.recordAttemptStart(PlaybackAttempt("open", "kept", t0, 0))
        storage.close()

        storage = AirmedyStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
        storage.start()
        repository = repository("phone")
        repository.recoverOpenAttempts()

        assertEquals(listOf(1), integers("SELECT count(*) FROM listening_sessions"))
        assertEquals(listOf("stopped"), rows("SELECT endReason FROM playback_attempts WHERE id='open'").single())
        val insights = LocalAnalyticsRepository(storage.database, LocalLibraryRepository(storage.database))
            .listeningInsights(
                me.misa198.airmedy.library.listening.ListeningRange.ALL,
                setOf("phone"),
                System.currentTimeMillis(),
            )
        assertEquals(20, insights.seconds)
        assertEquals(1, insights.plays)
    }

    @Test
    fun D_LST_05_D_LST_09_unpairing_during_a_synced_play_still_records_its_end() = runBlocking {
        seedSyncPlan(active = 1)
        repository.recordAttemptStart(PlaybackAttempt("synced", "sync", t0, 0))
        repository.recordAttemptStart(PlaybackAttempt("orphan", "sync", t0 + 1, 0))

        AndroidLibrarySyncStore(storage.database, root).clearAll()
        repository.recordSession(ListeningSession("synced-session", "sync", t0, t0 + 20_000, 20, qualifiedPlay = true))
        repository.finalizeAttempt(
            PlaybackAttempt("synced", "sync", t0, 0, endedAt = t0 + 20_000, listenedSeconds = 20, endReason = PlaybackEndReason.COMPLETED),
        )
        repository.recoverOpenAttempts()

        assertEquals(listOf(1), integers("SELECT count(*) FROM listening_sessions"))
        assertEquals(listOf("completed"), rows("SELECT endReason FROM playback_attempts WHERE id='synced'").single())
        assertEquals(listOf("stopped"), rows("SELECT endReason FROM playback_attempts WHERE id='orphan'").single())
    }

    @Test
    fun D_LST_18_a_sync_merge_does_not_revive_history_of_a_deleted_track() = runBlocking {
        track("gone")
        track("kept")
        db().execSQL("DELETE FROM tracks WHERE id = 'gone'")
        val store = AndroidLibrarySyncStore(storage.database, root)
        fun snapshot(trackId: String) = ListeningSyncSnapshot(
            reconciliationId = "r-$trackId",
            sessions = listOf(LegacyListeningSession("s-$trackId", "desk", trackId, t0, t0 + 20_000, 20, false)),
            attempts = listOf(
                LegacyPlaybackAttempt("a-$trackId", "desk", trackId, t0, endedAt = t0 + 20_000, startPositionMs = 0, listenedSeconds = 20, endReason = me.misa198.airmedy.player.PlaybackEndReason.COMPLETED),
            ),
            dailyTracks = listOf(DailyTrackListeningStat("desk", "2027-01-15", trackId, 20, 1)),
        )
        store.mergeListeningSnapshot(snapshot("gone"))
        store.mergeListeningSnapshot(snapshot("kept"))

        for (table in listOf("listening_sessions", "playback_attempts", "daily_track_listening_stats")) {
            assertEquals(table, listOf("kept"), strings("SELECT trackId FROM $table"))
        }

        // The same ID coming back to the library is a new track and is recorded again.
        track("gone")
        store.mergeListeningSnapshot(snapshot("gone"))
        assertEquals(listOf(2), integers("SELECT count(*) FROM listening_sessions"))
    }

    private fun seedSyncAudio() = db().execSQL(
        "INSERT INTO sync_assets (planId,assetId,kind,sha256,size,relativePath) VALUES ('p','audio:sync','audio','x',1,'sync/x.mp3')",
    )

    @Test
    fun D_LST_18_only_a_playable_sync_copy_lets_a_deleted_id_be_imported() = runBlocking {
        track("sync")
        db().execSQL("DELETE FROM tracks WHERE id = 'sync'")
        seedSyncPlan(active = 1)
        val store = AndroidLibrarySyncStore(storage.database, root)
        val snapshot = ListeningSyncSnapshot(
            reconciliationId = "r",
            sessions = listOf(LegacyListeningSession("s", "desk", "sync", t0, t0 + 20_000, 20, false)),
        )

        store.mergeListeningSnapshot(snapshot)
        assertEquals("a row without audio cannot play", listOf(0), integers("SELECT count(*) FROM listening_sessions"))

        seedSyncAudio()
        store.mergeListeningSnapshot(snapshot)
        assertEquals(listOf(1), integers("SELECT count(*) FROM listening_sessions"))
    }

    @Test
    fun D_LST_18_a_play_of_a_sync_copy_finishes_after_the_plan_is_removed() = runBlocking {
        track("sync")
        db().execSQL("DELETE FROM tracks WHERE id = 'sync'")
        seedSyncPlan(active = 1)
        seedSyncAudio()
        repository.recordAttemptStart(PlaybackAttempt("copy", "sync", t0, 0))

        AndroidLibrarySyncStore(storage.database, root).clearAll()
        repository.recordSession(ListeningSession("copy-session", "sync", t0, t0 + 20_000, 20, qualifiedPlay = false))
        repository.finalizeAttempt(
            PlaybackAttempt("copy", "sync", t0, 0, endedAt = t0 + 20_000, listenedSeconds = 20, endReason = PlaybackEndReason.COMPLETED),
        )

        assertEquals(listOf(1), integers("SELECT count(*) FROM listening_sessions"))
        assertEquals(listOf("completed"), rows("SELECT endReason FROM playback_attempts").single())
    }

    @Test
    fun D_LST_18_unpairing_during_a_crossfade_keeps_the_outgoing_share() = runBlocking {
        track("next")
        track("sync")
        db().execSQL("DELETE FROM tracks WHERE id = 'sync'")
        seedSyncPlan(active = 1)
        seedSyncAudio()
        val tracker = tracker()
        suspend fun write(effects: List<ListeningEffect>) = effects.forEach { effect ->
            when (effect) {
                is ListeningEffect.Session -> repository.recordSession(effect.value)
                is ListeningEffect.AttemptStarted -> repository.recordAttemptStart(effect.value)
                is ListeningEffect.AttemptFinished -> repository.finalizeAttempt(effect.value)
                else -> Unit
            }
        }
        write(tracker.start("sync", 200_000, 0, t0, 0))
        write(tracker.crossfadeStarted("sync", "next", 200_000, 8_000, t0 + 20_000, 20_000))
        AndroidLibrarySyncStore(storage.database, root).clearAll()
        write(tracker.crossfadeFinished(t0 + 28_000, 28_000))

        assertEquals(
            listOf(listOf("sync", "20"), listOf("sync", "4")),
            rows("SELECT trackId, listenedSeconds FROM listening_sessions ORDER BY listenedSeconds DESC"),
        )
    }

    @Test
    fun D_LST_18_an_earlier_attempt_does_not_let_a_deleted_id_record_a_new_one() = runBlocking {
        track("sync")
        db().execSQL("DELETE FROM tracks WHERE id = 'sync'")
        seedSyncPlan(active = 1)
        seedSyncAudio()
        val done = PlaybackAttempt("done", "sync", t0, 0, endedAt = t0 + 20_000, listenedSeconds = 20, endReason = PlaybackEndReason.COMPLETED)
        repository.recordAttemptStart(done)
        repository.finalizeAttempt(done)
        AndroidLibrarySyncStore(storage.database, root).clearAll()

        val late = done.copy(id = "late", startedAt = t0 + 30_000, endedAt = t0 + 30_000, listenedSeconds = 0, endReason = PlaybackEndReason.SKIPPED)
        repository.recordAttemptStart(late)
        repository.recordSession(ListeningSession("late-session", "sync", t0 + 30_000, t0 + 50_000, 20, qualifiedPlay = false))
        repository.finalizeAttempt(late)

        assertEquals(listOf("done"), strings("SELECT id FROM playback_attempts"))
        assertEquals(listOf(0), integers("SELECT count(*) FROM listening_sessions"))
        assertEquals(listOf(1), integers("SELECT attempts FROM daily_playback_attempt_stats"))
    }

    @Test
    fun D_LST_14_a_retagged_track_does_not_keep_its_old_genre_and_artist() = runBlocking {
        track("retag")
        val at = "2026-01-01T00:00:00.000Z"
        for (artist in listOf("old-artist", "new-artist")) {
            db().execSQL(
                "INSERT INTO artists (id,name,sort_name,normalization_key,created_at,updated_at) VALUES (?,?,?,?,?,?)",
                arrayOf<Any?>(artist, artist, artist, artist, at, at),
            )
        }
        for (genre in listOf("rock", "jazz")) {
            db().execSQL("INSERT INTO genres (id,name,normalization_key) VALUES (?,?,?)", arrayOf<Any?>(genre, genre, genre))
        }
        db().execSQL("INSERT INTO track_artists (track_id,artist_id,position) VALUES ('retag','old-artist',0)")
        db().execSQL("INSERT INTO track_genres (track_id,genre_id,position) VALUES ('retag','rock',0)")
        repository.recordSession(ListeningSession("first", "retag", t0, t0 + 20_000, 20, qualifiedPlay = false))

        db().execSQL("UPDATE track_artists SET artist_id = 'new-artist' WHERE track_id = 'retag'")
        db().execSQL("UPDATE track_genres SET genre_id = 'jazz' WHERE track_id = 'retag'")
        repository.recordSession(ListeningSession("second", "retag", t0, t0 + 20_000, 20, qualifiedPlay = false))

        assertEquals(listOf("jazz"), strings("SELECT genre_id FROM listening_track_snapshot_genres WHERE track_id='retag'"))
        assertEquals(listOf("new-artist"), strings("SELECT artist_id FROM listening_track_snapshot_artists WHERE track_id='retag'"))
    }

    private fun seedSyncPlan(active: Int) {
        db().execSQL(
            "INSERT INTO sync_plans (planId,desktopId,manifestJson,state,active) VALUES ('p','desk','{}','committed',?)",
            arrayOf<Any?>(active),
        )
        val raw = """{"title":"Sync Song","artists":[{"id":"sync-artist","name":"Sync Artist"}],"genres":[{"id":"sync-genre","name":"Sync Genre"}],"album":{"title":"Sync Album"},"artwork_key":"sync.jpg"}"""
        db().execSQL(
            "INSERT INTO sync_tracks (planId,trackId,title,artists,album,albumId,artworkKey,playCount,createdAt,discNumber,trackNumber,syncOrder,rawJson) " +
                "VALUES ('p','sync','Sync Song','Sync Artist','Sync Album','','sync.jpg',0,'',0,0,0,?)",
            arrayOf<Any?>(raw),
        )
    }

    private fun strings(sql: String): List<String> =
        rows(sql).map { it.single() }

    private fun track(id: String, format: String = "mp3", codec: String = "", bitDepth: Int = 16, sampleRate: Int = 44_100) {        db().execSQL(
            """
            INSERT INTO tracks (id,path,title,sort_title,format,codec,bit_depth,sample_rate,file_size,mtime,created_at,updated_at,duration)
            VALUES (?,?,?,?,?,?,?,?,100,0,'2026-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z',200)
            """.trimIndent(),
            arrayOf<Any?>(id, "/Music/$id.mp3", id, id, format, codec, bitDepth, sampleRate),
        )
    }

    private fun db(): SupportSQLiteDatabase = storage.database.openHelper.writableDatabase

    private fun rows(sql: String, args: Array<Any?> = emptyArray()): List<List<String>> =
        db().query(sql, args).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add((0 until cursor.columnCount).map { index -> cursor.getString(index).orEmpty() })
                }
            }
        }

    private fun integers(sql: String): List<Int> = rows(sql).map { it.single().toInt() }
}
