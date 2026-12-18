package com.amwolfstein.sistrum.parity.analysis

import android.app.Application
import android.content.Intent
import android.os.PowerManager
import com.amwolfstein.sistrum.library.analysis.AnalysisPowerMonitor
import com.amwolfstein.sistrum.library.analysis.AnalysisProgress
import com.amwolfstein.sistrum.parity.scan.eventually
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * D-16 Android form (approved "Auto" difference): the user's worker count
 * capped by CPU, and battery saver or severe thermal status holds the pass
 * without changing settings or results.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class AnalysisPowerParityTest {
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
    fun D_16_battery_saver_or_heat_holds_the_pass_and_it_continues_afterwards() =
        runBlocking {
            h.folder("/Music")
            val ids = (1..4).map { h.track("/Music/$it.wav") }
            val analyzer = ScriptedAnalyzer().apply { holdAll = CompletableDeferred() }
            val service = h.service(analyzer, processors = 4)
            service.start()
            service.setEnabled(true)
            eventually { analyzer.started.isNotEmpty() }
            service.setThrottled(true)
            assertTrue(service.isThrottled())
            eventually { analyzer.cancelled.get() >= 1 }
            assertEquals(AnalysisProgress.State.Done, service.currentProgress().state)
            assertTrue(ids.all { h.pending(it) == 3 })
            assertTrue(h.repository.analysisSettings().enabled)
            // A worker change or re-enable while held does not start work.
            analyzer.holdAll = null
            val calls = analyzer.count.get()
            service.setWorkerCount(2)
            service.setEnabled(false)
            service.setEnabled(true)
            assertTrue("no worker starts while throttled", service.analysisWorkersForTest().isEmpty())
            assertEquals(calls, analyzer.count.get())
            assertTrue(ids.all { h.pending(it) == 3 })
            service.setThrottled(false)
            eventually { ids.all { h.pending(it) == 0 } }
            eventually { service.currentProgress().libraryDone == 4 }
            assertFalse(service.isThrottled())
        }

    @Test
    fun D_16_power_monitor_reports_battery_saver_and_severe_thermal_status() {
        val context = RuntimeEnvironment.getApplication()
        val power = shadowOf(context.getSystemService(PowerManager::class.java))
        power.setIsPowerSaveMode(false)
        power.setCurrentThermalStatus(PowerManager.THERMAL_STATUS_NONE)
        val values = mutableListOf<Boolean>()
        val monitor = AnalysisPowerMonitor(context) { values += it }
        monitor.start()
        assertEquals(listOf(false), values)
        power.setIsPowerSaveMode(true)
        context.sendBroadcast(Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(false, true), values)
        power.setIsPowerSaveMode(false)
        context.sendBroadcast(Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(false, true, false), values)
        power.setCurrentThermalStatus(PowerManager.THERMAL_STATUS_MODERATE)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(false, true, false), values)
        power.setCurrentThermalStatus(PowerManager.THERMAL_STATUS_SEVERE)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(false, true, false, true), values)
        power.setCurrentThermalStatus(PowerManager.THERMAL_STATUS_LIGHT)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(false, true, false, true, false), values)
        monitor.close()
        power.setIsPowerSaveMode(true)
        context.sendBroadcast(Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        ShadowLooper.idleMainLooper()
        assertEquals(5, values.size)
    }
}
