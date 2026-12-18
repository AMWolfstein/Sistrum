package com.amwolfstein.sistrum.parity.scan

import android.content.Context
import androidx.work.Data
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.ProgressUpdater
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.impl.utils.taskexecutor.SerialExecutor
import androidx.work.impl.utils.taskexecutor.TaskExecutor
import com.amwolfstein.sistrum.library.scan.LibraryPhase
import com.amwolfstein.sistrum.library.scan.LibraryScanWorker
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import java.util.concurrent.Executor
import kotlin.time.Duration.Companion.hours

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ScanTestApplication::class, manifest = Config.NONE)
class LibraryWorkerTest {
    private lateinit var application: ScanTestApplication
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var repository: LocalLibraryRepository
    private lateinit var files: FakeLibraryFiles
    private lateinit var extractor: FakeExtractor
    private lateinit var clock: TestLibraryClock
    private lateinit var scanner: LibraryService

    @Before
    fun setUp() {
        application = RuntimeEnvironment.getApplication() as ScanTestApplication
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-worker-${System.nanoTime()}").apply { mkdirs() }
        storage = SistrumStorage(application, root, development = false, ioDispatcher = Dispatchers.IO)
        runBlocking { storage.start() }
        repository = LocalLibraryRepository(storage.database)
        files = FakeLibraryFiles()
        extractor = FakeExtractor()
        clock = TestLibraryClock()
        scanner =
            LibraryService(
                repository = repository,
                files = files,
                extractor = extractor,
                artwork = FakeArtwork(),
                clock = clock,
            )
        runBlocking { scanner.start() }
        application.runtime = FixedLibraryRuntime(application, scanner)
    }

    @After
    fun tearDown() {
        runBlocking { runCatching { scanner.shutdown() } }
        storage.close()
        root.deleteRecursively()
    }

    @Test
    fun D_13_worker_stop_during_foreground_setup_cancels_its_scan() =
        runBlocking {
            files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            scanner.addFolder("/Music")
            scanner.waitForSync()
            assertEquals(1, repository.state().trackCount)

            extractor.blocked = true
            files.set("/Music", (0 until 20).map { scanFile("/Music/$it.mp3") })
            val worker =
                LibraryScanWorker(
                    application,
                    parameters(neverCompletingForeground()),
                )
            val running = launch(Dispatchers.Default) { worker.doWork() }
            eventually { scanner.currentSnapshot().busy && extractor.active.get() > 0 }

            // WorkManager stops the worker while its initial setForeground() is
            // suspended. The application-owned scan must be cancelled anyway.
            running.cancel()
            running.join()

            eventually { !scanner.currentSnapshot().busy }
            assertEquals(LibraryPhase.Cancelled, scanner.currentSnapshot().phase)
            assertEquals(1, repository.state().trackCount)
            assertFalse(scanner.currentSnapshot().busy)
        }

    @Test
    fun D_13_worker_completion_starts_the_timer_after_the_whole_scan() =
        runBlocking {
            files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            scanner.addFolder("/Music")
            scanner.waitForSync()
            extractor.delayMillis = 50
            files.set("/Music", listOf(scanFile("/Music/one.mp3", size = 2, mtime = 2)))

            val worker =
                LibraryScanWorker(
                    application,
                    parameters(ForegroundUpdater { _, _, _ -> Futures.immediateFuture(null) }),
                )
            val running = launch(Dispatchers.Default) { worker.doWork() }
            eventually { extractor.active.get() == 1 }
            assertTrue(clock.pending().isEmpty())
            running.join()

            eventually { clock.pending() == listOf(1.hours) }
            assertEquals(2, files.scansPerformed.get())
        }

    @Test
    fun D_13_stopped_fallback_worker_never_cancels_another_runs_scan() =
        runBlocking {
            files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            scanner.addFolder("/Music")
            scanner.waitForSync()
            extractor.blocked = true
            files.set("/Music", (0 until 20).map { scanFile("/Music/$it.mp3") })

            // A periodic run owns the single-run lock.
            val periodic = scanner.reserveWorkerScan()!!
            val periodicRun = launch(Dispatchers.Default) { scanner.runWorkerScan(periodic) }
            eventually { extractor.active.get() > 0 }

            // A fallback worker arrives while the periodic run owns the lock. It
            // owns nothing: it must return at once without promoting or touching
            // the timer, and leave the accepted run alone.
            val timersBefore = clock.pending()
            var promoted = false
            val fallback =
                LibraryScanWorker(
                    application,
                    parameters(
                        ForegroundUpdater { _, _, _ ->
                            promoted = true
                            Futures.immediateFuture(null)
                        },
                    ),
                )
            fallback.doWork()
            assertFalse(promoted)
            assertEquals(timersBefore, clock.pending())
            assertTrue(scanner.currentSnapshot().busy)
            assertTrue(scanner.currentSnapshot().phase != LibraryPhase.Cancelled)
            // The notification of a different run id is ignored; the right id cancels.
            scanner.cancelWorkerScan(periodic + 1)
            assertTrue(scanner.currentSnapshot().busy)
            scanner.cancelWorkerScan(periodic)
            extractor.blocked = false
            eventually { !scanner.currentSnapshot().busy }
            periodicRun.join()
        }

    @Test
    fun D_13_delayed_fallback_worker_does_not_scan_after_manual_was_selected() =
        runBlocking {
            files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            scanner.addFolder("/Music")
            scanner.waitForSync()
            scanner.saveSettings(
                com.amwolfstein.sistrum.domain
                    .LibrarySettings(interval = "manual"),
            )
            val scans = files.scansPerformed.get()

            val worker =
                LibraryScanWorker(
                    application,
                    parameters(ForegroundUpdater { _, _, _ -> Futures.immediateFuture(null) }),
                )
            worker.doWork()
            assertEquals(scans, files.scansPerformed.get())
        }

    private fun neverCompletingForeground(): ForegroundUpdater = ForegroundUpdater { _, _, _ -> SettableFuture.create() }

    private fun parameters(foreground: ForegroundUpdater): WorkerParameters {
        val executor = Executor { it.run() }
        val serial =
            object : SerialExecutor {
                override fun execute(command: Runnable) = executor.execute(command)

                override fun hasPendingTasks(): Boolean = false
            }
        val taskExecutor =
            object : TaskExecutor {
                override fun getMainThreadExecutor(): Executor = executor

                override fun getSerialTaskExecutor(): SerialExecutor = serial

                override fun getCoroutineScope(): CoroutineScope = CoroutineScope(Dispatchers.Default)
            }
        val factory =
            object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters,
                ): ListenableWorker = throw UnsupportedOperationException("Not used by the test")
            }
        return WorkerParameters(
            UUID.randomUUID(),
            Data.EMPTY,
            emptySet(),
            WorkerParameters.RuntimeExtras(),
            0,
            0,
            executor,
            Dispatchers.Default,
            taskExecutor,
            factory,
            ProgressUpdater { _, _, _ -> Futures.immediateFuture(null) },
            foreground,
        )
    }
}
