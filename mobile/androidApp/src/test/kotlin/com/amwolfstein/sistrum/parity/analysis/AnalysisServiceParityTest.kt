package com.amwolfstein.sistrum.parity.analysis

import android.app.Application
import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.library.analysis.AnalysisComponents
import com.amwolfstein.sistrum.library.analysis.AnalysisForegroundOwner
import com.amwolfstein.sistrum.library.analysis.AnalysisMood
import com.amwolfstein.sistrum.library.analysis.AnalysisProgress
import com.amwolfstein.sistrum.library.analysis.AnalysisRepository
import com.amwolfstein.sistrum.library.analysis.AnalysisSettings
import com.amwolfstein.sistrum.library.analysis.AudioAnalyzer
import com.amwolfstein.sistrum.library.analysis.MoodValues
import com.amwolfstein.sistrum.library.analysis.TrackFeatures
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.storage.LocalSchemaMigrator
import com.amwolfstein.sistrum.library.storage.SistrumLocalSchema
import com.amwolfstein.sistrum.parity.scan.FakeArtwork
import com.amwolfstein.sistrum.parity.scan.FakeExtractor
import com.amwolfstein.sistrum.parity.scan.FakeLibraryFiles
import com.amwolfstein.sistrum.parity.scan.eventually
import com.amwolfstein.sistrum.parity.scan.scanFile
import com.amwolfstein.sistrum.parity.support.repoRoot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

/**
 * Ports of desktop `AnalysisTests` (pinned e03ae81) and the pinned
 * `AnalysisService` guards, on the real local SQLite store, the real library
 * persist path and the real analysis service with a scripted analyzer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class AnalysisServiceParityTest {
    private lateinit var h: AnalysisHarness

    @Before
    fun setUp() {
        h = AnalysisHarness()
    }

    @After
    fun tearDown() {
        h.close()
    }

    @Test
    fun D_ANL_05_committed_features_notify_playback_results() =
        runBlocking {
            h.folder("/Music")
            val id = h.track("/Music/one.wav")
            val events = AtomicInteger()
            val service = h.service(ScriptedAnalyzer(), onAnalysisResultsChanged = { events.incrementAndGet() })
            service.start()
            service.setEnabled(true)
            eventually { h.pending(id) == 0 }
            eventually { events.get() >= 1 }
        }

    @Test
    fun D_ANL_05_D_ANL_07_D_ANL_09_D_DB_14_component_persistence_failure_retry_and_changed_file() =
        runBlocking {
            // Desktop AnalysisTests.testComponentPersistenceFailureRetryAndChangedFile.
            val store = h.repository
            h.folder("/Music")
            val id = h.track("/Music/one.wav", size = 100, mtime = 1, title = "One")
            assertEquals(AnalysisComponents.All, store.analysisTrack(id)?.pending)
            assertEquals(0, store.analysisSettings().generation)
            val features = TrackFeatures(loudnessLUFS = -14.0)
            assertTrue(store.saveFeatures(id, 100L to 1L, features, AnalysisComponents.Ffmpeg))
            assertEquals(1, store.analysisSettings().generation)
            assertEquals(AnalysisComponents.Aubio, store.analysisTrack(id)?.pending)
            store.failAnalysis(id, 100L to 1L, AnalysisComponents.Aubio)
            assertEquals(1, store.analysisProgress(done = 1, active = true).failed)
            assertEquals(listOf(id), store.retryAnalysis())
            assertEquals(AnalysisComponents.Aubio, store.analysisTrack(id)?.pending)
            assertTrue(store.saveFeatures(id, 100L to 1L, features, AnalysisComponents.Aubio))
            assertEquals(1, store.analysisProgress(done = 2, active = true).libraryDone)
            val generation = store.analysisSettings().generation
            store.markAnalysisChanged()
            assertFalse(store.saveMood(listOf(MoodValues(id, 0.5, 0.5, 0.5)), version = 2, generation = generation))
            h.library.persist(h.import("/Music/one.wav", size = 101, mtime = 1, title = "One"))
            assertEquals(AnalysisComponents.All, store.analysisTrack(id)?.pending)
            assertFalse(store.saveFeatures(id, 100L to 1L, features, AnalysisComponents.All))
            assertTrue(store.rawFeatures().isEmpty())
            store.markAnalysisChanged()
            val changed = store.analysisSettings()
            assertNotEquals(changed.generation, changed.percentileGeneration)
            // Desktop SQLiteStore.persist deletes the analysis rows of a changed file.
            assertEquals(0, h.int("SELECT count(*) FROM track_features WHERE track_id=?", id))
            assertEquals(0, h.int("SELECT count(*) FROM track_analysis_components WHERE track_id=?", id))
        }

    @Test
    fun D_ANL_05_unchanged_file_keeps_its_analysis_and_mtime_change_resets_it() =
        runBlocking {
            h.folder("/Music")
            val id = h.track("/Music/one.wav", size = 100, mtime = 1)
            assertTrue(h.repository.saveFeatures(id, 100L to 1L, TrackFeatures(loudnessLUFS = -9.0), AnalysisComponents.All))
            h.library.persist(h.import("/Music/one.wav", size = 100, mtime = 1, title = "Renamed"))
            assertEquals(0, h.pending(id))
            assertEquals(-9.0, h.double("SELECT loudness_lufs FROM track_features WHERE track_id=?", id)!!, 0.0)
            h.library.persist(h.import("/Music/one.wav", size = 100, mtime = 2))
            assertEquals(3, h.pending(id))
            assertNull(h.double("SELECT loudness_lufs FROM track_features WHERE track_id=?", id))
        }

    @Test
    fun D_ANL_06_disabling_cancels_inflight_and_leaves_track_pending() =
        runBlocking {
            // Desktop AnalysisTests.testDisablingCancelsInflightAndLeavesTrackPending.
            h.folder("/Music")
            val id = h.track("/Music/one.wav")
            val analyzer = ScriptedAnalyzer().apply { holdAll = CompletableDeferred() }
            val service = h.service(analyzer)
            service.start()
            service.setEnabled(true)
            eventually { analyzer.started.isNotEmpty() }
            service.setEnabled(false)
            assertEquals(1, analyzer.cancelled.get())
            assertEquals(AnalysisComponents.All, h.repository.analysisTrack(id)?.pending)
            assertEquals(0, h.int("SELECT count(*) FROM track_features"))
            assertEquals(0, h.int("SELECT count(*) FROM track_analysis_components"))
            assertFalse(h.repository.analysisSettings().enabled)
            assertEquals(1, h.disabledCalls.get())
            assertEquals(AnalysisProgress.State.Done, service.currentProgress().state)
        }

    @Test
    fun D_ANL_06_cancel_after_the_settings_commit_still_stops_workers_and_playback() =
        runBlocking {
            h.folder("/Music")
            h.track("/Music/one.wav")
            val analyzer = ScriptedAnalyzer().apply { holdAll = CompletableDeferred() }
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val repository =
                com.amwolfstein.sistrum.library.storage.LocalAnalysisRepository(h.storage.database) {
                    h.disabledCalls.incrementAndGet()
                    entered.complete(Unit)
                    release.await()
                }
            val service = h.service(analyzer, repository = repository)
            service.start()
            service.setEnabled(true)
            eventually { analyzer.started.isNotEmpty() }
            val disabling = async { service.setEnabled(false) }
            entered.await()
            // SQLite already holds the off switch; the caller now goes away.
            assertFalse(h.repository.analysisSettings().enabled)
            disabling.cancel()
            release.complete(Unit)
            eventually { analyzer.cancelled.get() >= 1 }
            eventually { !service.currentSettings().enabled }
            eventually { service.currentProgress().state == AnalysisProgress.State.Done }
            assertFalse(h.repository.analysisSettings().enabled)
            assertEquals(1, h.disabledCalls.get())
        }

    @Test
    fun D_ANL_06_a_data_store_failure_after_commit_does_not_abort_the_switch() =
        runBlocking {
            h.folder("/Music")
            h.track("/Music/one.wav")
            h.repository.saveAnalysisSettings(enabled = true, workers = null)
            val repository =
                com.amwolfstein.sistrum.library.storage.LocalAnalysisRepository(h.storage.database) {
                    throw IllegalStateException("data store unavailable")
                }
            repository.saveAnalysisSettings(enabled = false, workers = null)
            assertFalse(repository.analysisEnabled())
        }

    @Test
    fun D_ANL_08_an_older_stop_does_not_clear_a_newer_runs_claims() =
        runBlocking {
            h.folder("/Music")
            val ids = (1..2).map { h.track("/Music/$it.wav") }
            val analyzer = ReentrantAnalyzer()
            val service = h.service(analyzer, processors = 8)
            service.start()
            service.setWorkerCount(3)
            service.setEnabled(true)
            eventually { analyzer.oldStarted.get() == 2 }
            val stopping = async { service.setThrottled(true) }
            eventually { analyzer.oldCancelled.get() == 2 }
            // Battery saver recovers while the old workers are still draining.
            analyzer.newPhase = true
            service.setThrottled(false)
            eventually { analyzer.newStarted.get() >= 2 }
            analyzer.drainGate.complete(Unit)
            stopping.await()
            // The old stop has returned; its completion is the signal that any
            // claim clearing it did has already run before the new gate opens.
            analyzer.newGate.complete(Unit)
            eventually { ids.all { h.pending(it) == 0 } }
            for (id in ids) {
                val path =
                    h.storage.database.openHelper.writableDatabase
                        .query(
                            "SELECT path FROM tracks WHERE id=?",
                            arrayOf(id),
                        ).use {
                            it.moveToFirst()
                            it.getString(0)
                        }
                assertEquals("claimed once by the newer run: $path", 1, analyzer.newCalls.count { it == path })
            }
        }

    @Test
    fun D_ANL_17_unfinished_mood_batches_are_recomputed_after_restart() =
        runBlocking {
            h.folder("/Music")
            val ids = (1..3).map { h.track("/Music/$it.wav") }
            for (id in ids) {
                assertTrue(h.repository.saveFeatures(id, 100L to 1L, ScriptedAnalyzer.featuresFor(id), AnalysisComponents.All))
            }
            val interrupted =
                object : AnalysisRepository by h.repository {
                    private val saves = AtomicInteger()

                    override suspend fun saveMood(
                        values: List<com.amwolfstein.sistrum.library.analysis.MoodValues>,
                        version: Int,
                        generation: Int,
                    ): Boolean {
                        val saved = h.repository.saveMood(values, version, generation)
                        if (saves.incrementAndGet() == 1) throw CancellationException("simulated process death")
                        return saved
                    }
                }
            val first = h.service(ScriptedAnalyzer(), repository = interrupted, moodBatch = 1)
            first.start()
            eventually { h.int("SELECT count(*) FROM track_features WHERE mood_version>0") == 1 }
            first.shutdown()
            assertEquals(-1, h.repository.analysisSettings().percentileGeneration)
            val second = h.service(ScriptedAnalyzer(), moodBatch = 1)
            second.start()
            eventually { h.int("SELECT count(*) FROM track_features WHERE mood_version>0") == 3 }
            assertEquals(
                h.repository.analysisSettings().generation,
                h.repository.analysisSettings().percentileGeneration,
            )
        }

    @Test
    fun D_ANL_17_a_formula_only_version_bump_recomputes_current_percentiles() =
        runBlocking {
            h.folder("/Music")
            val ids = (1..3).map { h.track("/Music/$it.wav") }
            for (id in ids) {
                assertTrue(h.repository.saveFeatures(id, 100L to 1L, ScriptedAnalyzer.featuresFor(id), AnalysisComponents.All))
            }
            val first = h.service(ScriptedAnalyzer(), moodBatch = 1)
            first.start()
            eventually {
                h.repository.analysisSettings().let {
                    it.percentileGeneration == it.generation &&
                        h.int("SELECT count(*) FROM track_features WHERE mood_version=2") == 3
                }
            }
            first.shutdown()
            val current = h.repository.analysisSettings()
            assertEquals(current.generation, current.percentileGeneration)
            assertEquals(AnalysisMood.Version, current.formulaVersion)
            // Simulate a library computed by the previous formula at the same generation.
            h.storage.database.openHelper.writableDatabase
                .execSQL("UPDATE app_settings SET mood_derivation_version=1")
            h.storage.database.openHelper.writableDatabase
                .execSQL("UPDATE app_settings SET mood_formula_version=1")
            h.storage.database.openHelper.writableDatabase
                .execSQL("UPDATE track_features SET mood_version=1")
            val second = h.service(ScriptedAnalyzer(), moodBatch = 1)
            second.start()
            eventually {
                h.repository.analysisSettings().let {
                    it.percentileGeneration == it.generation &&
                        h.int("SELECT count(*) FROM track_features WHERE mood_version=2") == 3
                }
            }
            assertEquals(
                h.repository.analysisSettings().generation,
                h.repository.analysisSettings().percentileGeneration,
            )
        }

    @Test
    fun D_ANL_17_a_formula_upgrade_recomputes_a_library_recalculated_many_times() =
        runBlocking {
            h.folder("/Music")
            val ids = (1..3).map { h.track("/Music/$it.wav") }
            for (id in ids) {
                assertTrue(h.repository.saveFeatures(id, 100L to 1L, ScriptedAnalyzer.featuresFor(id), AnalysisComponents.All))
            }
            val first = h.service(ScriptedAnalyzer(), moodBatch = 1)
            first.start()
            // Wait for the percentile write too, or shutdown can cut it off.
            eventually {
                h.repository.analysisSettings().let {
                    it.percentileGeneration == it.generation &&
                        h.int("SELECT count(*) FROM track_features WHERE mood_version=2") == 3
                }
            }
            first.shutdown()
            // Four further recalculation passes leave the calculation counter at 6.
            // The stored formula is still the old one, and the percentile set is
            // current at this generation. Only a separate formula identifier can
            // tell that this library was never produced by the new formula.
            h.storage.database.openHelper.writableDatabase.execSQL(
                "UPDATE app_settings SET mood_derivation_version=6,mood_formula_version=1",
            )
            h.storage.database.openHelper.writableDatabase
                .execSQL("UPDATE track_features SET mood_version=6")
            val stale = h.repository.analysisSettings()
            assertEquals(stale.generation, stale.percentileGeneration)
            assertEquals(6, stale.moodVersion)
            assertEquals(1, stale.formulaVersion)

            val second = h.service(ScriptedAnalyzer(), moodBatch = 1)
            second.start()
            eventually {
                h.repository.analysisSettings().let {
                    it.percentileGeneration == it.generation &&
                        h.int("SELECT count(*) FROM track_features WHERE mood_version=7") == 3
                }
            }
            assertEquals(AnalysisMood.Version, h.repository.analysisSettings().formulaVersion)
            assertEquals(
                h.repository.analysisSettings().generation,
                h.repository.analysisSettings().percentileGeneration,
            )
        }

    @Test
    fun D_16_long_analysis_waits_for_a_foreground_owner() =
        runBlocking {
            h.folder("/Music")
            val id = h.track("/Music/one.wav")
            var admitted = false
            val owner =
                object : AnalysisForegroundOwner {
                    override suspend fun acquire(progress: AnalysisProgress): Boolean = admitted
                }
            val analyzer = ScriptedAnalyzer()
            val service = h.service(analyzer, foreground = owner)
            service.start()
            service.setEnabled(true)
            // A foreground retry may briefly publish Analyzing; the refused pass
            // settles on Done without running the analyzer.
            eventually { service.currentProgress().state == AnalysisProgress.State.Done }
            assertEquals(0, analyzer.calls.size)
            assertEquals(AnalysisComponents.All, h.repository.analysisTrack(id)?.pending)
            admitted = true
            service.retryForeground()
            eventually { h.pending(id) == 0 }
        }

    @Test
    fun D_16_foreground_is_not_started_without_work_and_releases_when_the_pass_ends() =
        runBlocking {
            val owner = RecordingForeground()
            val analyzer = ScriptedAnalyzer()
            val service = h.service(analyzer, foreground = owner)
            service.start()
            service.setEnabled(true)
            eventually { service.currentProgress().state == AnalysisProgress.State.Done }
            // An empty library is Done; no foreground service should exist.
            assertEquals(0, owner.acquires.get())
            assertEquals(AnalysisProgress.State.Done, service.currentProgress().state)

            h.folder("/Music")
            val id = h.track("/Music/one.wav")
            service.libraryChanged()
            eventually { h.pending(id) == 0 }
            eventually { owner.releases.get() == 1 }
            assertEquals(1, owner.acquires.get())
            // The notification always had a Cancel action from the first update.
            assertEquals(AnalysisProgress.State.Analyzing, owner.progressStates.single())
        }

    @Test
    fun D_16_retry_from_app_resume_admits_workers_and_publishes_progress_first() =
        runBlocking {
            h.folder("/Music")
            val id = h.track("/Music/one.wav")
            val owner = RecordingForeground(admitted = false)
            val analyzer = ScriptedAnalyzer()
            val service = h.service(analyzer, foreground = owner)
            service.start()
            service.setEnabled(true)
            eventually { owner.attempts.get() >= 1 }
            assertEquals(0, analyzer.calls.size)
            owner.admitted = true
            // MainActivity.onResume calls this production entry point.
            service.retryForeground()
            eventually { analyzer.calls.isNotEmpty() }
            eventually { h.pending(id) == 0 }
            assertEquals(AnalysisProgress.State.Analyzing, owner.progressStates.last())
        }

    @Test
    fun D_16_destroying_the_previous_service_does_not_refuse_the_next_admission() =
        runBlocking {
            val app = org.robolectric.RuntimeEnvironment.getApplication()
            val owner =
                com.amwolfstein.sistrum.library.analysis.AnalysisForeground
                    .owner(app)
            val progress = AnalysisProgress(state = AnalysisProgress.State.Analyzing, libraryTotal = 1)

            val first = async(Dispatchers.Default) { owner.acquire(progress) }
            val firstIntent = startedService(app)
            val old = serviceController().create()
            old.get().onStartCommand(firstIntent, 0, 1)
            assertTrue(first.await())
            owner.release()

            val second = async(Dispatchers.Default) { owner.acquire(progress) }
            val secondIntent = startedService(app)
            // The main thread destroys the old instance after the new request.
            old.destroy()
            val next = serviceController().create()
            next.get().onStartCommand(secondIntent, 0, 2)
            assertTrue(second.await())
            owner.release()
            next.destroy()
            Unit
        }

    @Test
    fun D_16_a_start_abandoned_while_queued_reaches_the_foreground_before_stopping() =
        runBlocking {
            val app = org.robolectric.RuntimeEnvironment.getApplication()
            val shadow = org.robolectric.Shadows.shadowOf(app)
            val owner =
                com.amwolfstein.sistrum.library.analysis.AnalysisForeground
                    .owner(app)
            val progress = AnalysisProgress(state = AnalysisProgress.State.Analyzing, libraryTotal = 1)

            val admission = async(Dispatchers.Default) { owner.acquire(progress) }
            val intent = startedService(app)
            owner.release()
            assertFalse(admission.await())
            // Stopping a service before its startForeground crashes on Android.
            assertNull(shadow.nextStoppedService)

            val controller = serviceController().create()
            controller.get().onStartCommand(intent, 0, 3)
            val service = org.robolectric.Shadows.shadowOf(controller.get())
            // Only startForeground records the id; removing the notification keeps it.
            assertEquals(
                com.amwolfstein.sistrum.library.analysis.AnalysisForeground.NotificationId,
                service.lastForegroundNotificationId,
            )
            assertEquals(3, service.stopSelfId)
            controller.destroy()
            Unit
        }

    @Test
    fun D_16_request_cancel_run_is_owned_by_the_analysis_service() =
        runBlocking {
            h.folder("/Music")
            val id = h.track("/Music/one.wav")
            val analyzer = ScriptedAnalyzer()
            val gate = analyzer.gate("/Music/one.wav")
            val service = h.service(analyzer)
            service.start()
            service.setEnabled(true)
            eventually { analyzer.started.isNotEmpty() }
            val cancel = service.requestCancelRun()
            kotlinx.coroutines.withTimeout(5_000) { cancel.join() }
            assertTrue(service.isPaused())
            assertEquals(1, analyzer.cancelled.get())
            assertEquals(3, h.pending(id))
            analyzer.gates.clear()
            gate.complete(Unit)
            Unit
        }

    @Test
    fun D_16_disable_or_cancel_while_waiting_for_admission_starts_no_workers() =
        runBlocking {
            h.folder("/Music")
            val id = h.track("/Music/one.wav")
            val admission = CompletableDeferred<Boolean>()
            val attempts = AtomicInteger()
            val releases = AtomicInteger()
            val owner =
                object : AnalysisForegroundOwner {
                    override suspend fun acquire(progress: AnalysisProgress): Boolean {
                        attempts.incrementAndGet()
                        return admission.await()
                    }

                    override fun release() {
                        releases.incrementAndGet()
                    }
                }
            val analyzer = ScriptedAnalyzer()
            val service = h.service(analyzer, foreground = owner)
            service.start()
            val enable = async(Dispatchers.Default) { service.setEnabled(true) }
            eventually { attempts.get() == 1 }
            // A second trigger must not open a second admission.
            service.libraryChanged()
            assertEquals(1, attempts.get())
            service.cancelRun()
            admission.complete(true)
            enable.await()
            eventually { releases.get() == 1 }
            assertEquals(1, releases.get())
            assertEquals(0, analyzer.calls.size)
            assertEquals(AnalysisComponents.All, h.repository.analysisTrack(id)?.pending)
        }

    private fun serviceController() =
        org.robolectric.Robolectric.buildService(
            com.amwolfstein.sistrum.library.analysis.LibraryAnalysisService::class.java,
        )

    private suspend fun startedService(app: Application): android.content.Intent {
        var intent: android.content.Intent? = null
        eventually {
            intent = intent ?: org.robolectric.Shadows
                .shadowOf(app)
                .nextStartedService
            intent != null
        }
        return checkNotNull(intent)
    }

    @Test
    fun D_16_foreground_service_time_limit_stops_the_service() {
        val controller =
            org.robolectric.Robolectric
                .buildService(
                    com.amwolfstein.sistrum.library.analysis.LibraryAnalysisService::class.java,
                ).create()
        val service = controller.get()
        service.onTimeout(7)
        assertEquals(
            7,
            org.robolectric.Shadows
                .shadowOf(service)
                .stopSelfId,
        )
        controller.destroy()
    }

    @Test
    fun D_ANL_05_G_14_file_changed_while_being_analyzed_is_discarded_and_analyzed_again() =
        runBlocking {
            h.folder("/Music")
            val id = h.track("/Music/one.wav", size = 100, mtime = 1)
            val analyzer = ScriptedAnalyzer()
            val gate = analyzer.gate("/Music/one.wav")
            analyzer.features = { _, _, call -> TrackFeatures(loudnessLUFS = -10.0 - call) }
            val service = h.service(analyzer)
            service.start()
            service.setEnabled(true)
            eventually { analyzer.started.isNotEmpty() }
            h.library.persist(h.import("/Music/one.wav", size = 200, mtime = 5))
            analyzer.gates.remove("/Music/one.wav")
            gate.complete(Unit)
            eventually { h.pending(id) == 0 }
            assertEquals(2, analyzer.count.get())
            // Only the second run (new stamp) is stored.
            assertEquals(-12.0, h.double("SELECT loudness_lufs FROM track_features WHERE track_id=?", id)!!, 0.0)
            eventually { service.currentProgress().libraryDone == 1 }
        }

    @Test
    fun D_ANL_05_file_deleted_while_being_analyzed_leaves_no_rows() =
        runBlocking {
            h.folder("/Music")
            val id = h.track("/Music/one.wav")
            val analyzer = ScriptedAnalyzer()
            val gate = analyzer.gate("/Music/one.wav")
            val service = h.service(analyzer)
            service.start()
            service.setEnabled(true)
            val workers = service.analysisWorkersForTest()
            eventually { analyzer.started.isNotEmpty() }
            h.storage.database.openHelper.writableDatabase
                .execSQL("DELETE FROM tracks WHERE id=?", arrayOf(id))
            gate.complete(Unit)
            eventually { service.currentProgress().libraryTotal == 0 }
            joinAnalysisWorkers(workers, "deleted-track workers")
            assertEquals(0, h.int("SELECT count(*) FROM track_features"))
            assertEquals(0, h.int("SELECT count(*) FROM track_analysis_components"))
            assertEquals(1, analyzer.count.get())
        }

    @Test
    fun D_ANL_07_G_14_failed_component_waits_for_retry_and_is_never_published_as_complete() =
        runBlocking {
            h.folder("/Music")
            val bad = h.track("/Music/bad.wav", title = "Bad")
            val good = h.track("/Music/good.wav", title = "Good")
            val analyzer = ScriptedAnalyzer().apply { failing += "/Music/bad.wav" }
            val service = h.service(analyzer)
            service.start()
            service.setEnabled(true)
            val workers = service.analysisWorkersForTest()
            eventually { h.pending(bad) == 0 && h.pending(good) == 0 }
            eventually { service.currentProgress().failed == 1 }
            eventually { service.currentProgress().libraryDone == 1 }
            val failures = service.failures()
            assertEquals(listOf(bad), failures.map { it.id })
            assertEquals(AnalysisComponents.All, failures.single().components)
            assertEquals("Bad", failures.single().title)
            assertEquals(0, h.int("SELECT count(*) FROM track_features WHERE track_id=?", bad))
            // Wait for the failed pass's workers to stop before checking that nothing re-picked it.
            eventually { service.currentProgress().state == AnalysisProgress.State.Done }
            joinAnalysisWorkers(workers, "failed-component workers")
            assertEquals(1, analyzer.calls.count { it.first == "/Music/bad.wav" })
            assertTrue(h.repository.rawFeatures().none { it.first == bad })
            analyzer.failing.clear()
            service.retryFailures()
            eventually { service.currentProgress().libraryDone == 2 }
            assertEquals(0, service.currentProgress().failed)
            assertEquals(2, analyzer.calls.count { it.first == "/Music/bad.wav" })
            assertTrue(service.failures().isEmpty())
        }

    @Test
    fun D_ANL_08_D_16_worker_count_is_capped_by_cpu_and_changes_keep_completed_rows() =
        runBlocking {
            h.folder("/Music")
            val ids = (1..12).map { h.track("/Music/$it.wav") }
            val analyzer = ScriptedAnalyzer().apply { holdAll = CompletableDeferred() }
            val service = h.service(analyzer, processors = 6)
            assertEquals(3, service.maxWorkers)
            assertEquals(1, h.service(analyzer, processors = 1).maxWorkers)
            service.start()
            service.setWorkerCount(10)
            assertEquals(3, h.repository.analysisSettings().workers)
            service.setWorkerCount(0)
            assertEquals(1, h.repository.analysisSettings().workers)
            service.setWorkerCount(2)
            service.setEnabled(true)
            assertEquals("only the capped workers are launched", 2, service.analysisWorkersForTest().size)
            eventually { analyzer.active.get() == 2 }
            assertEquals(2, analyzer.maximum.get())
            val release = analyzer.holdAll!!
            analyzer.holdAll = null
            release.complete(Unit)
            eventually { service.currentProgress().libraryDone >= 4 }
            val before = service.currentProgress().libraryDone
            service.setWorkerCount(3)
            assertTrue(service.currentProgress().libraryDone >= before)
            eventually { ids.all { h.pending(it) == 0 } }
            eventually { service.currentProgress().libraryDone == 12 }
            assertTrue(analyzer.maximum.get() <= 3)
            // Every track analyzed exactly once apart from runs cancelled by the change.
            assertEquals(12, h.int("SELECT count(*) FROM track_features"))
        }

    @Test
    fun D_ANL_09_G_14_restart_mid_queue_resumes_without_redoing_finished_tracks() =
        runBlocking {
            h.folder("/Music")
            val ids = (1..4).map { h.track("/Music/$it.wav") }
            val first = ScriptedAnalyzer()
            val gate = first.gate("/Music/3.wav")
            val service = h.service(first)
            service.start()
            service.setWorkerCount(1)
            service.setEnabled(true)
            eventually { first.started.contains("/Music/3.wav") }
            service.shutdown()
            assertEquals(1, first.cancelled.get())
            gate.complete(Unit)
            assertEquals(listOf(0, 0, 3, 3), ids.map(h::pending))
            val progress = h.repository.analysisProgress(done = 0, active = true)
            assertEquals(2, progress.libraryDone)
            assertEquals(2, progress.total)
            val second = ScriptedAnalyzer()
            val restarted = h.service(second)
            restarted.start()
            eventually { ids.all { h.pending(it) == 0 } }
            assertEquals(listOf("/Music/3.wav", "/Music/4.wav"), second.calls.map { it.first }.sorted())
            eventually { restarted.currentProgress().libraryDone == 4 }
        }

    @Test
    fun T010_start_request_during_admission_is_not_ignored() =
        runBlocking {
            h.folder("/Music")
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val firstRead =
                java.util.concurrent.atomic
                    .AtomicBoolean(true)
            val racing =
                object : AnalysisRepository by h.repository {
                    override suspend fun analysisProgress(
                        done: Int,
                        active: Boolean,
                    ): AnalysisProgress {
                        if (active && firstRead.compareAndSet(true, false)) {
                            entered.complete(Unit)
                            release.await()
                            // Stale snapshot: the library was still empty when this read began.
                            return AnalysisProgress(state = AnalysisProgress.State.Done)
                        }
                        return h.repository.analysisProgress(done, active)
                    }
                }
            val service = h.service(ScriptedAnalyzer(), repository = racing)
            service.start()
            val enabling = async { service.setEnabled(true) }
            entered.await()
            val id = h.track("/Music/new.wav")
            service.libraryChanged()
            release.complete(Unit)
            enabling.await()
            eventually(timeoutMillis = 5_000) { h.pending(id) == 0 }
        }

    @Test
    fun D_ANL_08_G_19_setting_toggled_during_a_change_is_busy_and_cancel_pauses_the_run() =
        runBlocking {
            h.folder("/Music")
            val id = h.track("/Music/one.wav")
            val hold = CompletableDeferred<Unit>()
            val entered = CompletableDeferred<Unit>()
            val analyzer = ScriptedAnalyzer()
            // Register the gate before enabling: enabled workers start inside
            // setEnabled and must not finish before the gate is in place.
            val gate = analyzer.gate("/Music/one.wav")
            val service =
                h.service(analyzer, onEnabledChanged = {
                    if (it) {
                        entered.complete(Unit)
                        hold.await()
                    }
                })
            service.start()
            val enabling = async { service.setEnabled(true) }
            entered.await()
            try {
                service.setEnabled(false)
                fail("A second settings change must be busy")
            } catch (busy: LibraryException) {
                assertEquals(LibraryError.Busy, busy.error)
            }
            try {
                service.setWorkerCount(1)
                fail("A worker change during a settings change must be busy")
            } catch (busy: LibraryException) {
                assertEquals(LibraryError.Busy, busy.error)
            }
            hold.complete(Unit)
            enabling.await()
            // Platform form: Cancel pauses the pass without changing the setting or results.
            eventually { analyzer.started.isNotEmpty() }
            service.cancelRun()
            assertTrue(service.isPaused())
            assertEquals(1, analyzer.cancelled.get())
            assertTrue(h.repository.analysisSettings().enabled)
            assertEquals(3, h.pending(id))
            assertEquals(AnalysisProgress.State.Done, service.currentProgress().state)
            analyzer.gates.clear()
            gate.complete(Unit)
            assertEquals(3, h.pending(id))
            service.resume()
            assertFalse(service.isPaused())
            eventually { h.pending(id) == 0 }
        }

    @Test
    fun D_ANL_17_G_15_mood_is_recomputed_on_a_generation_change_with_the_current_version() =
        runBlocking {
            h.folder("/Music")
            val ids = (1..5).map { h.track("/Music/$it.wav") }
            val analyzer = ScriptedAnalyzer()
            val service = h.service(analyzer, moodThreshold = 5)
            service.start()
            service.setEnabled(true)
            eventually { ids.all { h.pending(it) == 0 } }
            eventually { h.int("SELECT count(*) FROM track_features WHERE mood_version=2") == 5 }
            eventually { h.repository.analysisSettings().let { it.percentileGeneration == it.generation } }
            val settings = h.repository.analysisSettings()
            assertEquals(2, settings.moodVersion)
            assertEquals(AnalysisMood.Version, settings.formulaVersion)
            assertEquals(settings.generation, settings.percentileGeneration)
            // The stored mood is the desktop formula over the stored percentiles.
            val rows = h.repository.rawFeatures()
            val (percentiles, computedAt) = h.repository.percentiles()
            assertNotNull(computedAt)
            assertEquals(AnalysisMood.percentiles(rows.map { it.second }), percentiles)
            for ((id, features) in rows) {
                val (energy, danceability, brightness) = AnalysisMood.derive(features, percentiles)
                assertEquals(energy, h.double("SELECT energy FROM track_features WHERE track_id=?", id)!!, 1e-9)
                assertEquals(danceability, h.double("SELECT danceability FROM track_features WHERE track_id=?", id)!!, 1e-9)
                assertEquals(brightness, h.double("SELECT brightness FROM track_features WHERE track_id=?", id)!!, 1e-9)
            }
            service.shutdown()
            // A library change bumps the generation; the next start recomputes with version max(v + 1, 2).
            h.repository.markAnalysisChanged()
            val restarted = h.service(ScriptedAnalyzer())
            restarted.start()
            eventually { h.repository.analysisSettings().let { it.percentileGeneration == it.generation } }
            assertEquals(3, h.repository.analysisSettings().moodVersion)
            eventually { h.int("SELECT count(*) FROM track_features WHERE mood_version=3") == 5 }
        }

    @Test
    fun D_ANL_17_stale_generation_mood_batch_is_rejected_and_recomputed() =
        runBlocking {
            h.folder("/Music")
            val ids = (1..3).map { h.track("/Music/$it.wav") }
            for (id in ids) {
                assertTrue(h.repository.saveFeatures(id, 100L to 1L, ScriptedAnalyzer.featuresFor(id), AnalysisComponents.All))
            }
            val saves = AtomicInteger()
            val racing =
                object : com.amwolfstein.sistrum.library.analysis.AnalysisRepository by h.repository {
                    override suspend fun saveMood(
                        values: List<MoodValues>,
                        version: Int,
                        generation: Int,
                    ): Boolean {
                        // The first batch races a library change.
                        if (saves.incrementAndGet() == 1) h.repository.markAnalysisChanged()
                        return h.repository.saveMood(values, version, generation)
                    }
                }
            val service = h.service(ScriptedAnalyzer(), repository = racing)
            service.start()
            eventually { h.int("SELECT count(*) FROM track_features WHERE mood_version>0") == 3 }
            eventually { h.repository.analysisSettings().let { it.percentileGeneration == it.generation } }
            assertTrue(saves.get() >= 2)
            val settings = h.repository.analysisSettings()
            assertEquals(settings.generation, settings.percentileGeneration)
        }

    @Test
    fun D_ANL_09_G_14_G_19_scanner_changes_reach_the_analysis_queue() =
        runBlocking {
            val analyzer = ScriptedAnalyzer()
            val analysis = h.service(analyzer)
            val files = FakeLibraryFiles()
            files.set("/Music", listOf(scanFile("/Music/one.mp3", size = 10, mtime = 1)))
            val scanner =
                LibraryService(
                    repository = h.library,
                    files = files,
                    extractor = FakeExtractor(),
                    artwork = FakeArtwork(),
                    onChanged = { analysis.libraryChanged() },
                )
            try {
                analysis.start()
                scanner.start()
                analysis.setEnabled(true)
                val generation = h.repository.analysisSettings().generation
                scanner.addFolder("/Music")
                scanner.waitForSync()
                val id = h.library.trackID("/Music/one.mp3")!!
                eventually { h.pending(id) == 0 }
                assertTrue(h.repository.analysisSettings().generation > generation)
                assertEquals(listOf("/Music/one.mp3" to AnalysisComponents.All), analyzer.calls.toList())
                files.set("/Music", listOf(scanFile("/Music/one.mp3", size = 11, mtime = 2)))
                scanner.sync()
                scanner.waitForSync()
                eventually { analyzer.calls.size == 2 && h.pending(id) == 0 }
                eventually { analysis.currentProgress().libraryDone == 1 }
            } finally {
                scanner.shutdown()
            }
        }

    @Test
    fun D_ANL_21_analysis_is_local_only() =
        runBlocking {
            h.folder("/Music")
            val id = h.track("/Music/one.wav")
            val removedTables = listOf("sync_plans", "sync_assets", "sync_tracks", "sync_playlists", "sync_documents", "playlist_mutations")
            val service = h.service(ScriptedAnalyzer(), moodThreshold = 1)
            service.start()
            service.setEnabled(true)
            eventually { h.pending(id) == 0 }
            eventually { h.int("SELECT count(*) FROM track_features WHERE mood_version>0") == 1 }
            for (table in removedTables) {
                assertEquals(
                    "$table must not remain in the standalone schema",
                    0,
                    h.int("SELECT count(*) FROM sqlite_master WHERE type='table' AND name=?", table),
                )
            }
            val sources =
                File(repoRoot(), "mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/analysis")
                    .listFiles()!!
                    .filter { it.extension == "kt" } +
                    File(repoRoot(), "mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalAnalysisRepository.kt")
            assertTrue(sources.size > 1 && sources.all { it.isFile })
            for (source in sources) {
                val text = source.readText()
                for (word in listOf("java.net", "okhttp", "HttpURLConnection", "sync_", "SyncStore", "SyncService", "AndroidSyncRuntime")) {
                    assertFalse("${source.name} uses $word", text.contains(word))
                }
            }
        }

    @Test
    fun D_DB_14_v003_tables_defaults_and_upgrade_of_a_v002_file() {
        // Fresh store: V003 columns and defaults (desktop SQLiteMigration+V003LibraryAnalysis).
        val settings = runBlocking { h.repository.analysisSettings() }
        assertEquals(
            AnalysisSettings(enabled = false, workers = 2, moodVersion = 0, formulaVersion = 0, generation = 0, percentileGeneration = -1),
            settings,
        )
        assertEquals(10, h.int("SELECT max(version) FROM schema_migrations"))
        assertEquals(1, h.int("SELECT count(*) FROM schema_migrations WHERE version=3 AND name='library_analysis'"))
        for (table in listOf("track_analysis_components", "track_features", "feature_percentiles")) {
            assertEquals(table, 1, h.int("SELECT count(*) FROM sqlite_master WHERE type='table' AND name=?", table))
        }
        assertEquals(1, h.int("SELECT count(*) FROM sqlite_master WHERE type='index' AND name='idx_analysis_pending'"))
        // A V001-V002 file (T009 Android) receives V003 on open; existing tracks become pending.
        val file = File(h.root, "v002.db")
        val helper =
            androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
                androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration
                    .builder(org.robolectric.RuntimeEnvironment.getApplication())
                    .name(file.absolutePath)
                    .callback(
                        object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(1) {
                            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit

                            override fun onUpgrade(
                                db: androidx.sqlite.db.SupportSQLiteDatabase,
                                oldVersion: Int,
                                newVersion: Int,
                            ) = Unit
                        },
                    ).build(),
            )
        val db = helper.writableDatabase
        try {
            LocalSchemaMigrator.apply(db, SistrumLocalSchema.migrations.take(2))
            val columns =
                db.query("PRAGMA table_info(tracks)").use { row ->
                    buildList {
                        while (row.moveToNext()) {
                            if (row.getInt(3) == 1 && row.isNull(4)) add(row.getString(1) to row.getString(2))
                        }
                    }
                }
            val values: List<Any> =
                columns.map { (name, type) ->
                    when (name) {
                        "id" -> "old"
                        "path" -> "/Music/old.wav"
                        else -> if (type.uppercase().contains("INT")) 0L as Any else ""
                    }
                }
            db.execSQL(
                "INSERT INTO tracks(${columns.joinToString(",") { it.first }}) VALUES (${columns.joinToString(",") { "?" }})",
                values.toTypedArray(),
            )
            LocalSchemaMigrator.upgrade(db, SistrumLocalSchema.migrations)
            assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), LocalSchemaMigrator.appliedVersions(db))
            LocalSchemaMigrator.validate(db, SistrumLocalSchema.migrations)
            assertEquals(
                3,
                db.query("SELECT analysis_pending_mask FROM tracks WHERE id='old'").use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
            assertEquals(
                -1,
                db.query("SELECT percentile_generation FROM app_settings WHERE id=1").use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
            assertEquals(
                0,
                db.query("SELECT mood_formula_version FROM app_settings WHERE id=1").use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
            // Running again is a no-op.
            LocalSchemaMigrator.upgrade(db, SistrumLocalSchema.migrations)
            assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), LocalSchemaMigrator.appliedVersions(db))
        } finally {
            helper.close()
        }
    }
}

/** Records foreground admission/release and the progress each admission saw. */
private class RecordingForeground(
    var admitted: Boolean = true,
) : AnalysisForegroundOwner {
    val attempts = AtomicInteger()
    val acquires = AtomicInteger()
    val releases = AtomicInteger()
    val progressStates = ConcurrentLinkedQueue<AnalysisProgress.State>()

    override suspend fun acquire(progress: AnalysisProgress): Boolean {
        attempts.incrementAndGet()
        progressStates.add(progress.state)
        if (!admitted) return false
        acquires.incrementAndGet()
        return true
    }

    override fun release() {
        releases.incrementAndGet()
    }
}

/**
 * First run blocks in normal analysis, then ignores cancellation long enough
 * for a newer run to start (a native decoder still draining). The first run
 * never saves features; the second run must analyze each track once.
 */
private class ReentrantAnalyzer : AudioAnalyzer {
    val oldStarted = AtomicInteger()
    val oldCancelled = AtomicInteger()
    val newStarted = AtomicInteger()
    val oldGate = CompletableDeferred<Unit>()
    val drainGate = CompletableDeferred<Unit>()
    val newGate = CompletableDeferred<Unit>()
    val newCalls = ConcurrentLinkedQueue<String>()

    @Volatile var newPhase = false

    override suspend fun analyze(
        path: String,
        components: AnalysisComponents,
    ): TrackFeatures {
        if (!newPhase) {
            oldStarted.incrementAndGet()
            try {
                oldGate.await()
            } catch (cancelled: CancellationException) {
                oldCancelled.incrementAndGet()
                withContext(NonCancellable) { drainGate.await() }
                throw cancelled
            }
        } else {
            newCalls.add(path)
            newStarted.incrementAndGet()
            newGate.await()
        }
        return ScriptedAnalyzer.featuresFor(path)
    }
}
