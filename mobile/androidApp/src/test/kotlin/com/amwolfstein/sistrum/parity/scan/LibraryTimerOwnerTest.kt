package com.amwolfstein.sistrum.parity.scan

import android.app.Application
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.library.scan.ForegroundScanRequest
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.scan.scanWorkPolicy
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class LibraryTimerOwnerTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var repository: LocalLibraryRepository
    private lateinit var service: LibraryService
    private lateinit var clock: TestLibraryClock
    private lateinit var files: FakeLibraryFiles
    private lateinit var owner: FakeForegroundScanOwner

    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-timer-${System.nanoTime()}").apply { mkdirs() }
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
        owner = FakeForegroundScanOwner()
        service =
            LibraryService(
                repository = repository,
                files = files,
                extractor = FakeExtractor(),
                artwork = FakeArtwork(),
                clock = clock,
                scheduling = FakeScheduling(),
                foregroundOwner = owner,
            )
    }

    @After
    fun tearDown() {
        runBlocking { runCatching { service.shutdown() } }
        storage.close()
        root.deleteRecursively()
    }

    /** Plays the Android service: consumes the newest request the owner received. */
    private suspend fun deliver(request: ForegroundScanRequest) {
        when (request) {
            is ForegroundScanRequest.FullSync -> {
                service.syncAdmitted(request.background, request.admission)
            }

            is ForegroundScanRequest.AddFolder -> {
                service.addFolderAdmitted(request.locator, request.admission)
            }

            is ForegroundScanRequest.RestoreAccess -> {
                service.restoreAccessAdmitted(request.folder, request.locator, request.admission)
            }
        }
    }

    private suspend fun seed() {
        files.set("/Music", listOf(scanFile("/Music/one.mp3")))
        service.addFolder("/Music")
        deliver(owner.requests.single())
        service.waitForSync()
        assertEquals(1, files.scansPerformed.get())
    }

    @Test
    fun D_13_timer_scans_use_the_foreground_owner_and_reserve_before_the_request() =
        runBlocking {
            assertEquals(15L, scanWorkPolicy("15m").periodicMinutes)
            seed()
            service.saveSettings(LibrarySettings(interval = "15m"))

            eventually { owner.requests.size == 2 }
            val timer = owner.requests.last() as ForegroundScanRequest.FullSync
            assertTrue(timer.background)
            // The reservation exists before the service sees the request, and no
            // interval is counted while the scan has not even been delivered.
            assertTrue(service.currentSnapshot().busy)
            assertTrue(clock.pending().isEmpty())
            assertEquals(1, files.scansPerformed.get())
            deliver(timer)
            service.waitForSync()
            assertEquals(2, files.scansPerformed.get())
            // The interval starts only after the scan completed.
            eventually { clock.pending() == listOf(15.minutes) }
        }

    @Test
    fun D_13_timer_tick_never_touches_a_running_user_scan() =
        runBlocking {
            seed()
            service.saveSettings(LibrarySettings(interval = "15m"))
            eventually { owner.requests.size == 2 }
            deliver(owner.requests.last())
            eventually { clock.pending() == listOf(15.minutes) }

            // A user sync holds the single-run lock; its request is not consumed yet.
            service.sync()
            val manual = owner.requests.last() as ForegroundScanRequest.FullSync
            assertTrue(!manual.background)
            val completedAdmission =
                service.javaClass
                    .getDeclaredField("completedAdmission")
                    .apply { isAccessible = true }
                    .get(service) as MutableStateFlow<Long>
            assertEquals(0, completedAdmission.subscriptionCount.value)
            clock.advance()
            // The timer pass has reached its wait on the held user reservation.
            eventually { completedAdmission.subscriptionCount.value == 1 }
            // The timer asks nothing of the owner and leaves the running reservation alone.
            assertEquals(3, owner.requests.size)
            assertTrue(service.currentSnapshot().busy)
            assertTrue(clock.pending().isEmpty())
            assertEquals(2, files.scansPerformed.get())
            deliver(manual)
            service.waitForSync()
            // The timer pass ran, waited for the user's run and then armed the full interval.
            eventually { clock.pending() == listOf(15.minutes) }
            // It asked nothing of the owner and did not touch the running user scan.
            assertEquals(3, owner.requests.size)
            assertEquals(3, files.scansPerformed.get())
        }

    @Test
    fun D_13_refused_foreground_start_hands_the_pass_to_the_worker_and_releases_busy() =
        runBlocking {
            seed()
            owner.accept = false
            service.saveSettings(LibrarySettings(interval = "15m"))

            eventually { owner.requests.size == 2 }
            eventually { !service.currentSnapshot().busy }
            // The refused pass ends the in-process timer: the fallback worker schedules the next pass.
            val schedulerJob =
                service.javaClass
                    .getDeclaredField("scheduler")
                    .apply { isAccessible = true }
                    .get(service) as kotlinx.coroutines.Job?
            if (schedulerJob != null) kotlinx.coroutines.withTimeout(5_000) { schedulerJob.join() }
            assertTrue(clock.pending().isEmpty())
            // A later user scan is not blocked by the refused reservation.
            owner.accept = true
            service.sync()
            assertTrue(service.currentSnapshot().busy)
            service.cancel()
            assertTrue(!service.currentSnapshot().busy)
        }
}
