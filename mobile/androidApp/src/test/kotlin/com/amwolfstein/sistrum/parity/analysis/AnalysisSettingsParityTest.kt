package com.amwolfstein.sistrum.parity.analysis

import android.app.Application
import com.amwolfstein.sistrum.library.analysis.AnalysisRepository
import com.amwolfstein.sistrum.library.analysis.AnalysisService
import com.amwolfstein.sistrum.parity.scan.eventually
import com.amwolfstein.sistrum.ui.screens.AnalysisSettingsModel
import com.amwolfstein.sistrum.ui.screens.lufsSliderValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Desktop `AnalysisSettingsModel` (pinned e03ae81) on the real analysis
 * service and store: load, worker slider clamp and save, busy guard,
 * failures and retry, error text, and the Android Cancel/Resume form.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class AnalysisSettingsParityTest {
    private lateinit var h: AnalysisHarness
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before
    fun setUp() {
        h = AnalysisHarness()
    }

    @After
    fun tearDown() {
        scope.cancel()
        h.close()
    }

    private suspend fun loaded(
        service: AnalysisService,
        repositoryError: (Throwable) -> String = { "failed: ${it.message}" },
    ): AnalysisSettingsModel {
        val model = AnalysisSettingsModel(service, scope, repositoryError)
        scope.launch { model.observe() }
        eventually { model.state.value.isLoaded }
        return model
    }

    private suspend fun idle(model: AnalysisSettingsModel) = eventually { !model.state.value.busy }

    @Test
    fun G_18_D_16_worker_slider_is_capped_by_cpu_and_saved_on_release() =
        runBlocking {
            h.repository.saveAnalysisSettings(enabled = null, workers = 9)
            val service = h.service(ScriptedAnalyzer(), processors = 6)
            service.start()
            val model = loaded(service)
            assertEquals(3, model.state.value.maxWorkers)
            assertEquals(3, model.state.value.workerChoice)
            assertFalse(model.state.value.settings.enabled)
            model.chooseWorkers(10)
            assertEquals(3, model.state.value.workerChoice)
            model.chooseWorkers(0)
            assertEquals(1, model.state.value.workerChoice)
            // Choosing alone does not save (desktop saves on release).
            assertEquals(9, h.repository.analysisSettings().workers)
            model.chooseWorkers(2)
            assertTrue(model.saveWorkerChoice())
            idle(model)
            assertEquals(2, h.repository.analysisSettings().workers)
            assertEquals(2, model.state.value.settings.workers)
        }

    @Test
    fun G_18_G_19_toggle_busy_guard_failures_retry_and_progress() =
        runBlocking {
            h.folder("/Music")
            val bad = h.track("/Music/bad.wav", title = "Bad")
            h.track("/Music/good.wav", title = "Good")
            val analyzer =
                ScriptedAnalyzer().apply {
                    failing += "/Music/bad.wav"
                    holdAll = CompletableDeferred()
                }
            val saveGate = CompletableDeferred<Unit>()
            val saveStarted = CompletableDeferred<Unit>()
            val gatedRepository =
                object : AnalysisRepository by h.repository {
                    override suspend fun saveAnalysisSettings(
                        enabled: Boolean?,
                        workers: Int?,
                    ) {
                        saveStarted.complete(Unit)
                        saveGate.await()
                        h.repository.saveAnalysisSettings(enabled, workers)
                    }
                }
            val service = h.service(analyzer, repository = gatedRepository)
            service.start()
            val model = loaded(service)
            assertEquals(0, model.state.value.percent)
            try {
                assertTrue(model.setEnabled(true))
                eventually { saveStarted.isCompleted }
                // Every command is ignored while one runs.
                assertFalse(model.retry())
                assertFalse(model.saveWorkerChoice())
            } finally {
                saveGate.complete(Unit)
            }
            idle(model)
            assertTrue(model.state.value.settings.enabled)
            assertTrue(h.repository.analysisEnabled())
            eventually { model.state.value.progress.state == com.amwolfstein.sistrum.library.analysis.AnalysisProgress.State.Analyzing }
            analyzer.holdAll!!.complete(Unit)
            eventually {
                model.state.value.failures
                    .map { it.id } == listOf(bad)
            }
            eventually { model.state.value.progress.libraryDone == 1 && model.state.value.progress.failed == 1 }
            assertEquals(50, model.state.value.percent)
            analyzer.failing.clear()
            assertTrue(model.retry())
            idle(model)
            eventually { model.state.value.progress.libraryDone == 2 }
            eventually {
                model.state.value.failures
                    .isEmpty()
            }
            assertEquals(100, model.state.value.percent)
            assertTrue(model.setEnabled(false))
            idle(model)
            assertFalse(model.state.value.settings.enabled)
            assertFalse(h.repository.analysisEnabled())
            assertEquals(1, h.disabledCalls.get())
        }

    @Test
    fun G_19_command_errors_are_shown_and_dismissed() =
        runBlocking {
            val failingRepository =
                object : AnalysisRepository by h.repository {
                    override suspend fun saveAnalysisSettings(
                        enabled: Boolean?,
                        workers: Int?,
                    ): Unit = throw IllegalStateException("disk full")
                }
            val service = h.service(ScriptedAnalyzer(), repository = failingRepository)
            service.start()
            val model = loaded(service)
            assertTrue(model.setEnabled(true))
            idle(model)
            assertEquals("failed: disk full", model.state.value.error)
            assertFalse(model.state.value.settings.enabled)
            model.dismissError()
            assertNull(model.state.value.error)
            // The busy flag is cleared after a failure.
            assertTrue(model.saveWorkerChoice())
            idle(model)
            assertEquals("failed: disk full", model.state.value.error)
        }

    @Test
    fun G_19_notification_cancel_pauses_and_resume_continues() =
        runBlocking {
            h.folder("/Music")
            val ids = (1..3).map { h.track("/Music/$it.wav") }
            val analyzer = ScriptedAnalyzer().apply { holdAll = CompletableDeferred() }
            val service = h.service(analyzer)
            service.start()
            val model = loaded(service)
            assertTrue(model.setEnabled(true))
            idle(model)
            eventually { analyzer.started.isNotEmpty() }
            service.cancelRun()
            eventually { model.state.value.paused }
            eventually { analyzer.cancelled.get() >= 1 }
            assertTrue(model.state.value.settings.enabled)
            analyzer.holdAll = null
            assertTrue(model.resume())
            idle(model)
            assertFalse(model.state.value.paused)
            eventually { ids.all { h.pending(it) == 0 } }
            eventually { model.state.value.progress.libraryDone == 3 }
        }

    @Test
    fun G_16_lufs_slider_shows_the_saved_target_inside_its_range() {
        assertEquals(-14f, lufsSliderValue(-14f), 0f)
        assertEquals(-24f, lufsSliderValue(-40f), 0f)
        assertEquals(-6f, lufsSliderValue(-5f), 0f)
    }
}
