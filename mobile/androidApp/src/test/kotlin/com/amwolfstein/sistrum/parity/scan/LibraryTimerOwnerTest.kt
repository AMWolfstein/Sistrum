package com.amwolfstein.sistrum.parity.scan

import android.app.Application
import java.io.File
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.library.scan.ForegroundScanRequest
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.scan.scanWorkPolicy
import com.amwolfstein.sistrum.library.storage.AirmedyStorage
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class LibraryTimerOwnerTest {
    private lateinit var root: File
    private lateinit var storage: AirmedyStorage
    private lateinit var repository: LocalLibraryRepository
    private lateinit var service: LibraryService
    private lateinit var clock: TestLibraryClock
    private lateinit var files: FakeLibraryFiles
    private lateinit var owner: FakeForegroundScanOwner

    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "airmedy-timer-${System.nanoTime()}").apply { mkdirs() }
        storage = AirmedyStorage(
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
        service = LibraryService(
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
            is ForegroundScanRequest.FullSync ->
                service.syncAdmitted(request.background, request.admission)
            is ForegroundScanRequest.AddFolder -> service.addFolderAdmitted(request.locator, request.admission)
            is ForegroundScanRequest.RestoreAccess ->
                service.restoreAccessAdmitted(request.folder, request.locator, request.admission)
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
    fun D_13_timer_scans_use_the_foreground_owner_and_reserve_before_the_request() = runBlocking {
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
    fun D_13_timer_tick_never_touches_a_running_user_scan() = runBlocking {
        seed()
        service.saveSettings(LibrarySettings(interval = "15m"))
        eventually { owner.requests.size == 2 }
        deliver(owner.requests.last())
        eventually { clock.pending() == listOf(15.minutes) }

        // A user sync holds the single-run lock; its request is not consumed yet.
        service.sync()
        val manual = owner.requests.last() as ForegroundScanRequest.FullSync
        assertTrue(!manual.background)
        clock.advance()
        // The timer asks nothing of the owner and leaves the run alone.
        Thread.sleep(300)
        assertEquals(3, owner.requests.size)
        assertTrue(service.currentSnapshot().busy)
        assertTrue(clock.pending().isEmpty())
        deliver(manual)
        service.waitForSync()
        assertEquals(3, files.scansPerformed.get())
        // The timer waited for the user's run and then counted the full interval.
        eventually { clock.pending() == listOf(15.minutes) }
    }

    @Test
    fun D_13_refused_foreground_start_hands_the_pass_to_the_worker_and_releases_busy() = runBlocking {
        seed()
        owner.accept = false
        service.saveSettings(LibrarySettings(interval = "15m"))

        eventually { owner.requests.size == 2 }
        eventually { !service.currentSnapshot().busy }
        // The in-process timer does not sleep: the fallback worker schedules the next pass.
        Thread.sleep(300)
        assertTrue(clock.pending().isEmpty())
        // A later user scan is not blocked by the refused reservation.
        owner.accept = true
        service.sync()
        assertTrue(service.currentSnapshot().busy)
        service.cancel()
        assertTrue(!service.currentSnapshot().busy)
    }
}
