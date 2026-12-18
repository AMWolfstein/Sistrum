package com.amwolfstein.sistrum.parity.scan

import android.app.Application
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.library.scan.LibraryPhase
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.scan.scanWorkPolicy
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class LibrarySchedulerTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var repository: LocalLibraryRepository
    private lateinit var service: LibraryService
    private lateinit var clock: TestLibraryClock
    private lateinit var files: FakeLibraryFiles
    private lateinit var extractor: FakeExtractor
    private lateinit var scheduling: FakeScheduling

    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-schedule-${System.nanoTime()}").apply { mkdirs() }
        storage =
            SistrumStorage(
                context = RuntimeEnvironment.getApplication(),
                filesDir = root,
                development = false,
                ioDispatcher = Dispatchers.IO,
            )
        runBlocking { storage.start() }
        repository = LocalLibraryRepository(storage.database)
        clock = TestLibraryClock()
        files = FakeLibraryFiles()
        extractor = FakeExtractor()
        scheduling = FakeScheduling()
        service =
            LibraryService(
                repository = repository,
                files = files,
                extractor = extractor,
                artwork = FakeArtwork(),
                clock = clock,
                scheduling = scheduling,
            )
        runBlocking { service.start() }
    }

    @After
    fun tearDown() {
        runBlocking { runCatching { service.shutdown() } }
        storage.close()
        root.deleteRecursively()
    }

    @Test
    fun D_LIB_10_scheduler_startup_delay_manual_launch_and_interval_reschedule() =
        runBlocking {
            eventually { clock.pending() == listOf(5.seconds) }
            assertEquals(0, files.scansPerformed.get())

            clock.advance()
            eventually { clock.pending() == listOf(1.hours) }
            assertTrue(service.currentSnapshot().background)

            var settings = LibrarySettings(interval = "manual")
            service.saveSettings(settings)
            eventually { clock.pending().isEmpty() }

            settings = LibrarySettings(interval = "15s")
            service.saveSettings(settings)
            eventually { clock.pending() == listOf(15.seconds) }
            clock.advance()
            eventually { clock.pending() == listOf(15.seconds) }

            settings = LibrarySettings(interval = "launch")
            service.saveSettings(settings)
            eventually {
                val snapshot = service.currentSnapshot()
                snapshot.background && snapshot.phase == LibraryPhase.Complete
            }
            eventually { clock.pending().isEmpty() }
        }

    @Test
    fun D_13_scan_interval_work_policy_matches_the_approved_choices() {
        assertEquals(15L, scanWorkPolicy("15m").periodicMinutes)
        assertEquals(30L, scanWorkPolicy("30m").periodicMinutes)
        assertEquals(60L, scanWorkPolicy("1h").periodicMinutes)
        assertNull(scanWorkPolicy("launch").periodicMinutes)
        assertNull(scanWorkPolicy("manual").periodicMinutes)
        assertNull(scanWorkPolicy("15s").periodicMinutes)
    }

    @Test
    fun D_13_cold_worker_wake_waits_a_full_interval_after_a_slow_scan() =
        runBlocking {
            files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            service.addFolder("/Music")
            service.waitForSync()
            assertEquals(1, files.scansPerformed.get())
            eventually { clock.pending() == listOf(5.seconds) }

            extractor.delayMillis = 50
            files.set("/Music", listOf(scanFile("/Music/one.mp3", size = 2, mtime = 2)))

            // A cold WorkManager wake cancels the 5s startup pass. The next
            // in-process interval must start after the worker scan finishes, not
            // when the wake arrives, like the pinned Swift loop.
            service.onWorkerWake()
            eventually { clock.pending().isEmpty() }
            val runId = service.reserveWorkerScan()!!
            service.runWorkerScan(runId)
            eventually { extractor.active.get() == 1 }
            assertTrue(clock.pending().isEmpty())
            service.waitForSync()
            assertEquals(2, files.scansPerformed.get())
            service.onWorkerScanFinished()
            eventually { clock.pending() == listOf(1.hours) }
        }
}
