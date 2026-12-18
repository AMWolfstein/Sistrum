package com.amwolfstein.sistrum.parity.scan

import android.content.Intent
import com.amwolfstein.sistrum.library.scan.ForegroundScanRequest
import com.amwolfstein.sistrum.library.scan.LibraryPhase
import com.amwolfstein.sistrum.library.scan.LibraryScanService
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ScanTestApplication::class, manifest = Config.NONE)
class LibraryScanServiceTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var repository: LocalLibraryRepository
    private lateinit var files: FakeLibraryFiles
    private lateinit var owner: FakeForegroundScanOwner
    private lateinit var scanner: LibraryService
    private lateinit var extractor: FakeExtractor
    private val controllers = mutableListOf<org.robolectric.android.controller.ServiceController<LibraryScanService>>()

    @Before
    fun setUp() {
        val application = RuntimeEnvironment.getApplication() as ScanTestApplication
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-service-${System.nanoTime()}").apply { mkdirs() }
        storage = SistrumStorage(application, root, development = false, ioDispatcher = Dispatchers.IO)
        runBlocking { storage.start() }
        repository = LocalLibraryRepository(storage.database)
        files = FakeLibraryFiles()
        owner = FakeForegroundScanOwner()
        extractor = FakeExtractor()
        scanner =
            LibraryService(
                repository = repository,
                files = files,
                extractor = extractor,
                artwork = FakeArtwork(),
                foregroundOwner = owner,
            )
        runBlocking { scanner.start() }
        application.runtime = FixedLibraryRuntime(application, scanner)
    }

    @After
    fun tearDown() {
        controllers.forEach { runCatching { it.destroy() } }
        runBlocking { runCatching { scanner.shutdown() } }
        storage.close()
        root.deleteRecursively()
    }

    private fun startService(request: ForegroundScanRequest): LibraryScanService {
        val application = RuntimeEnvironment.getApplication()
        val intent = LibraryScanService.intent(application, request)
        val controller = Robolectric.buildService(LibraryScanService::class.java, intent).create()
        controllers.add(controller)
        controller.startCommand(0, controllers.size)
        return controller.get()
    }

    @Test
    fun D_LIB_06_cancel_before_reserved_request_is_consumed_releases_busy() =
        runBlocking {
            files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            scanner.addFolder("/Music")
            val add = owner.requests.single() as ForegroundScanRequest.AddFolder
            assertTrue(scanner.currentSnapshot().busy)

            // The real Cancel command stops the service before the reserved add
            // is consumed. It must release Busy, not strand it forever.
            val application = RuntimeEnvironment.getApplication()
            val cancel =
                Robolectric
                    .buildService(
                        LibraryScanService::class.java,
                        Intent(application, LibraryScanService::class.java)
                            .setAction(LibraryScanService.ActionCancel),
                    ).create()
            controllers.add(cancel)
            cancel.startCommand(0, 1)

            eventually { !scanner.currentSnapshot().busy }
            assertEquals(LibraryPhase.Cancelled, scanner.currentSnapshot().phase)

            // The queued request still arrives, but its reservation is gone.
            val service = startService(add)
            eventually { Shadows.shadowOf(service).isStoppedBySelf }
            assertEquals(0, repository.state().folders.size)
            assertEquals(0, files.scansPerformed.get())
            assertFalse(scanner.currentSnapshot().busy)
        }

    @Test
    fun D_LIB_06_failed_admission_stops_the_real_service_after_failed_state() =
        runBlocking {
            files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            scanner.addFolder("/Music")
            val first = owner.requests.single() as ForegroundScanRequest.AddFolder
            scanner.addFolderAdmitted(first.locator, first.admission)
            scanner.waitForSync()
            assertEquals(1, repository.state().trackCount)

            // Reserve an add that will fail as a duplicate. The service must
            // deliver the Failed snapshot and stop; the observer must not be
            // cancelled before it can stop the foreground service.
            scanner.addFolder("/Music")
            val duplicate = owner.requests.last() as ForegroundScanRequest.AddFolder
            val service = startService(duplicate)
            eventually { scanner.currentSnapshot().phase == LibraryPhase.Failed }
            assertFalse(scanner.currentSnapshot().busy)
            eventually { Shadows.shadowOf(service).isStoppedBySelf }
            assertEquals(1, repository.state().folders.size)
        }

    @Test
    fun D_LIB_06_a_destroyed_start_releases_its_unconsumed_reservation() =
        runBlocking {
            files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            scanner.addFolder("/Music")
            val add = owner.requests.single() as ForegroundScanRequest.AddFolder
            assertTrue(scanner.currentSnapshot().busy)

            // Destroyed right after its start, whether or not it got to consume.
            val application = RuntimeEnvironment.getApplication()
            val controller =
                Robolectric
                    .buildService(
                        LibraryScanService::class.java,
                        LibraryScanService.intent(application, add),
                    ).create()
            controller.startCommand(0, 1)
            controller.destroy()

            eventually { !scanner.currentSnapshot().busy }
            // Busy is not stranded: the next scan is admitted.
            scanner.sync()
            assertTrue(scanner.currentSnapshot().busy)
            scanner.cancel()
            assertFalse(scanner.currentSnapshot().busy)
        }

    @Test
    fun D_LIB_06_release_unconsumed_only_releases_its_own_untouched_reservation() =
        runBlocking {
            files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            scanner.addFolder("/Music")
            val add = owner.requests.single() as ForegroundScanRequest.AddFolder

            scanner.releaseUnconsumed(add.admission + 1)
            assertTrue(scanner.currentSnapshot().busy)
            scanner.releaseUnconsumed(add.admission)
            assertFalse(scanner.currentSnapshot().busy)
            assertEquals(LibraryPhase.Cancelled, scanner.currentSnapshot().phase)
        }

    @Test
    fun D_LIB_06_an_older_start_never_stops_the_service_of_a_newer_running_scan() =
        runBlocking {
            files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            scanner.addFolder("/Music")
            val first = owner.requests.single() as ForegroundScanRequest.AddFolder
            val service = startService(first)
            eventually { Shadows.shadowOf(service).isStoppedBySelf }
            eventually { !scanner.currentSnapshot().busy }

            // Android delivers a second start to the same instance while the
            // first run's observer is still winding down.
            extractor.blocked = true
            files.set("/Music", (0 until 5).map { scanFile("/Music/$it.mp3") })
            scanner.sync()
            val second = owner.requests.last() as ForegroundScanRequest.FullSync
            val controller = controllers.last()
            val intent = LibraryScanService.intent(RuntimeEnvironment.getApplication(), second)
            controller.withIntent(intent).startCommand(0, 99)
            eventually { extractor.active.get() > 0 }
            assertTrue(scanner.currentSnapshot().busy)
            extractor.blocked = false
            eventually { !scanner.currentSnapshot().busy }
            eventually { Shadows.shadowOf(controller.get()).isStoppedBySelf }
        }

    @Test
    fun D_LIB_06_back_to_back_starts_keep_the_notification_of_the_newest_scan() =
        runBlocking {
            files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            scanner.addFolder("/Music")
            val first = owner.requests.single() as ForegroundScanRequest.AddFolder
            val service = startService(first)
            val controller = controllers.last()
            repeat(15) { round ->
                // A new scan is delivered the moment the previous one finishes,
                // without waiting for the old observer to wind down.
                eventually { !scanner.currentSnapshot().busy }
                extractor.blocked = true
                files.set("/Music", (0 until 3).map { scanFile("/Music/$round-$it.mp3", mtime = round + 2L) })
                scanner.sync()
                val next = owner.requests.last() as ForegroundScanRequest.FullSync
                controller
                    .withIntent(LibraryScanService.intent(RuntimeEnvironment.getApplication(), next))
                    .startCommand(0, 100 + round)
                eventually { extractor.active.get() > 0 }
                // Busy scan: its foreground notification must still be attached.
                assertTrue(scanner.currentSnapshot().busy)
                assertTrue(Shadows.shadowOf(service).isLastForegroundNotificationAttached)
                extractor.blocked = false
            }
            eventually { !scanner.currentSnapshot().busy }
        }
}
