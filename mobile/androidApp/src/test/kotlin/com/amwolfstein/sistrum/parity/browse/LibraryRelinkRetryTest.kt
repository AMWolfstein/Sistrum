package com.amwolfstein.sistrum.parity.browse

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import com.amwolfstein.sistrum.MainActivity
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.metadata.ScanFile
import com.amwolfstein.sistrum.library.scan.AccessibleFolder
import com.amwolfstein.sistrum.library.scan.AndroidLibraryRuntime
import com.amwolfstein.sistrum.library.scan.FolderScan
import com.amwolfstein.sistrum.library.scan.ForegroundScanOwner
import com.amwolfstein.sistrum.library.scan.LibraryFiles
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.scan.ScanScheduling
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.parity.scan.FakeArtwork
import com.amwolfstein.sistrum.parity.scan.FakeExtractor
import com.amwolfstein.sistrum.parity.scan.FakeLibraryFiles
import com.amwolfstein.sistrum.parity.scan.FixedLibraryRuntime
import com.amwolfstein.sistrum.parity.scan.ScanTestApplication
import com.amwolfstein.sistrum.parity.scan.TestLibraryClock
import com.amwolfstein.sistrum.parity.support.awaitConditionSuspend
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.ui.screens.LibrarySettingsViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * The picker result travels through the real ViewModel, real [LibraryService]
 * and real Room repository. A missing service or a busy scan only delays it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ScanTestApplication::class, manifest = Config.NONE)
class LibraryRelinkRetryTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var repository: LocalLibraryRepository
    private val services = mutableListOf<LibraryService>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-relink-${System.nanoTime()}").apply { mkdirs() }
        storage =
            SistrumStorage(
                context = RuntimeEnvironment.getApplication(),
                filesDir = root,
                development = false,
                ioDispatcher = Dispatchers.IO,
            )
        runBlocking { storage.start() }
        repository = LocalLibraryRepository(storage.database)
    }

    @After
    fun tearDown() {
        services.forEach { service -> runBlocking { service.shutdown() } }
        storage.close()
        root.deleteRecursively()
        Dispatchers.resetMain()
    }

    @Test
    fun U_SET_05_relink_result_waits_for_the_service_to_open() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication() as ScanTestApplication
            val service = prepareService()
            val folder = repository.state().folders.single()
            val before = bookmark(folder.id)
            val runtime = GatedLibraryRuntime(app, service)
            app.runtime = runtime
            val model = LibrarySettingsViewModel(app, SavedStateHandle())

            // The picker callback runs exactly this method before the service exists.
            model.restoreAccess(folder, "/Music")
            assertFalse("nothing may be submitted while the service is opening", changed(folder, before))

            runtime.open()
            await { changed(folder, before) }
            assertNull(model.uiState.value.error)
        }

    @Test
    fun U_SET_05_relink_result_waits_for_a_busy_scan() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication() as ScanTestApplication
            val files = GatedLibraryFiles()
            val service = prepareService(files)
            app.runtime = FixedLibraryRuntime(app, service)
            val model = LibrarySettingsViewModel(app, SavedStateHandle())
            await { model.uiState.value.isLoaded }
            val folder = repository.state().folders.single()
            val before = bookmark(folder.id)

            // Hold the scheduled scan at its folder selection so the service is
            // visibly busy when the picker result arrives.
            files.blockSelection = true
            service.sync()
            await { model.uiState.value.snapshotBusy }
            model.restoreAccess(folder, "/Music")
            assertFalse("a busy scan must not swallow the selection", changed(folder, before))

            files.blockSelection = false
            files.selectionGate.complete(Unit)
            service.waitForSync()
            await { !model.uiState.value.busy }
            await { changed(folder, before) }
            assertNull(model.uiState.value.error)
        }

    @Test
    fun U_SET_05_relink_result_survives_process_recreation() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication() as ScanTestApplication
            val service = prepareService()
            val folder = repository.state().folders.single()
            val before = bookmark(folder.id)
            val saved = SavedStateHandle()

            // First process: the service never opens, so the result is still pending.
            app.runtime = GatedLibraryRuntime(app, service)
            val first = LibrarySettingsViewModel(app, saved)
            first.restoreAccess(folder, "/Music")
            assertFalse(changed(folder, before))

            // A new process restores the same SavedStateHandle and its new runtime
            // finally becomes ready. The old ViewModel's gate never opens.
            app.runtime = GatedLibraryRuntime(app, service)
            val recreated = LibrarySettingsViewModel(app, saved)
            (app.runtime as GatedLibraryRuntime).open()
            await { changed(folder, before) }
            assertNull(recreated.uiState.value.error)
        }

    @Test
    fun U_SET_05_activity_picker_result_waits_for_the_service_to_open() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication() as ScanTestApplication
            val service = prepareService()
            val folder = repository.state().folders.single()
            val before = bookmark(folder.id)
            val runtime = GatedLibraryRuntime(app, service)
            app.runtime = runtime
            initializeRuntimeDependencies(app)
            val controller =
                Robolectric
                    .buildActivity(MainActivity::class.java)
                    .create()
                    .start()
                    .resume()
            val activity = controller.get()

            activity.rememberLibraryRelinkTarget(folder)
            activity.handleLibraryFolderPicked(Uri.parse("/Music"))
            assertFalse("the picker result must be retained, not dropped", changed(folder, before))

            runtime.open()
            await { changed(folder, before) }
            controller.pause().stop().destroy()
            Unit
        }

    @Test
    fun U_SET_05_activity_picker_result_waits_for_a_busy_scan() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication() as ScanTestApplication
            val files = GatedLibraryFiles()
            val service = prepareService(files)
            app.runtime = FixedLibraryRuntime(app, service)
            initializeRuntimeDependencies(app)
            val controller =
                Robolectric
                    .buildActivity(MainActivity::class.java)
                    .create()
                    .start()
                    .resume()
            val activity = controller.get()
            val model = activity.librarySettingsViewModelForTest()
            await { model.uiState.value.isLoaded }
            val folder = repository.state().folders.single()
            val before = bookmark(folder.id)

            files.blockSelection = true
            service.sync()
            await { model.uiState.value.snapshotBusy }
            activity.rememberLibraryRelinkTarget(folder)
            activity.handleLibraryFolderPicked(Uri.parse("/Music"))
            assertFalse("a busy scan must not swallow the selection", changed(folder, before))

            files.blockSelection = false
            files.selectionGate.complete(Unit)
            service.waitForSync()
            await { changed(folder, before) }
            controller.pause().stop().destroy()
            Unit
        }

    @Test
    fun U_SET_05_activity_picker_result_survives_recreation() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication() as ScanTestApplication
            val service = prepareService()
            val folder = repository.state().folders.single()
            val before = bookmark(folder.id)
            val runtime = GatedLibraryRuntime(app, service)
            app.runtime = runtime
            initializeRuntimeDependencies(app)

            val first =
                Robolectric
                    .buildActivity(MainActivity::class.java)
                    .create()
                    .start()
                    .resume()
            first.get().rememberLibraryRelinkTarget(folder)
            val state = Bundle()
            first
                .saveInstanceState(state)
                .pause()
                .stop()
                .destroy()

            val recreated =
                Robolectric
                    .buildActivity(MainActivity::class.java)
                    .create(state)
                    .start()
                    .resume()
            recreated.get().handleLibraryFolderPicked(Uri.parse("/Music"))
            assertFalse(changed(folder, before))
            runtime.open()
            await { changed(folder, before) }
            recreated.pause().stop().destroy()
            Unit
        }

    private fun initializeRuntimeDependencies(app: ScanTestApplication) {
        AndroidPlaybackRuntime.initialize(app, app)
    }

    private suspend fun prepareService(files: GatedLibraryFiles = GatedLibraryFiles()): LibraryService {
        files.delegate.set("/Music", listOf(ScanFile("/Music/one.mp3", 1, 1)))
        val extractor = FakeExtractor()
        extractor.rawArtists["/Music/one.mp3"] = "Artist"
        val service =
            LibraryService(
                repository = repository,
                files = files,
                extractor = extractor,
                artwork = FakeArtwork(),
                clock = TestLibraryClock(),
                scheduling = ScanScheduling.None,
                foregroundOwner = ForegroundScanOwner.Direct,
            )
        services += service
        service.start()
        service.addFolder("/Music")
        service.waitForSync()
        return service
    }

    private fun bookmark(id: String): ByteArray? =
        storage.database.openHelper.readableDatabase
            .query(
                "SELECT bookmark_data FROM watched_folders WHERE id = ?",
                arrayOf<Any?>(id),
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getBlob(0) else null }

    private fun changed(
        folder: WatchedFolder,
        before: ByteArray?,
    ): Boolean = bookmark(folder.id)?.contentEquals(before) == false

    private suspend fun await(condition: () -> Boolean) =
        awaitConditionSuspend(
            timeoutMs = 10_000,
            message = "condition did not become true",
            pumpMain = false,
            pollMs = 10,
            condition = condition,
        )

    private class GatedLibraryRuntime(
        context: Context,
        private val scanner: LibraryService,
    ) : AndroidLibraryRuntime(context) {
        private val ready = CompletableDeferred<Unit>()

        override val service: LibraryService?
            get() = if (ready.isCompleted) scanner else null

        override suspend fun awaitService(): LibraryService {
            ready.await()
            return scanner
        }

        fun open() {
            ready.complete(Unit)
        }
    }

    private class GatedLibraryFiles(
        val delegate: FakeLibraryFiles = FakeLibraryFiles(),
    ) : LibraryFiles {
        val selectionGate = CompletableDeferred<Unit>()

        @Volatile var blockSelection = false

        override suspend fun select(locator: String): AccessibleFolder {
            if (blockSelection) selectionGate.await()
            return delegate.select(locator)
        }

        override suspend fun scan(folder: AccessibleFolder): FolderScan = delegate.scan(folder)

        override suspend fun <T> open(
            file: ScanFile,
            operation: suspend (ScanFile) -> T,
        ): T = delegate.open(file, operation)

        override suspend fun refreshedBookmark(folder: AccessibleFolder): ByteArray? = delegate.refreshedBookmark(folder)

        override suspend fun artistImage(
            folder: AccessibleFolder,
            directory: String,
        ): ByteArray? = delegate.artistImage(folder, directory)
    }
}
