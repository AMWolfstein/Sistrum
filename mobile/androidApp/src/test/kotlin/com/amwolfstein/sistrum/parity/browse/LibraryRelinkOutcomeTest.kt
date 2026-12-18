package com.amwolfstein.sistrum.parity.browse

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.UriPermission
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.metadata.ScanFile
import com.amwolfstein.sistrum.library.scan.AccessibleFolder
import com.amwolfstein.sistrum.library.scan.FolderScan
import com.amwolfstein.sistrum.library.scan.ForegroundScanOwner
import com.amwolfstein.sistrum.library.scan.ForegroundScanRequest
import com.amwolfstein.sistrum.library.scan.LibraryFiles
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.scan.SafFolderFiles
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
import com.amwolfstein.sistrum.ui.screens.LibrarySettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Production relink goes through the foreground service: the owner only starts
 * it and the work runs later. A pick is cleared by the real outcome, and a
 * rejected pick keeps no platform grant.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ScanTestApplication::class, manifest = Config.NONE)
class LibraryRelinkOutcomeTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var repository: LocalLibraryRepository
    private val services = mutableListOf<LibraryService>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        root =
            File(System.getProperty("java.io.tmpdir"), "sistrum-relink-outcome-${System.nanoTime()}")
                .apply { mkdirs() }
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
    fun U_SET_05_relink_stays_queued_until_the_bookmark_is_written() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication() as ScanTestApplication
            val files = RecordingFiles()
            val owner = DeferredOwner()
            val service = serviceWithFolder(files, owner)
            val folder = repository.state().folders.single()
            val before = bookmark(folder.id)
            app.runtime = FixedLibraryRuntime(app, service)
            val saved = SavedStateHandle()
            val model = LibrarySettingsViewModel(app, saved)
            await { model.uiState.value.isLoaded }

            model.restoreAccess(folder, "/Music")
            await { owner.requests.isNotEmpty() }
            // The service was only asked to start. Nothing is validated or written,
            // so the saved pick must still be there for a restarted process.
            assertTrue(saved.contains("pending_relink_locator"))
            assertFalse(bookmark(folder.id)?.contentEquals(before) == false)

            owner.runNext(service)
            await { !saved.contains("pending_relink_locator") }
            assertTrue(bookmark(folder.id)?.contentEquals(before) == false)
            assertNull(model.uiState.value.error)
            assertTrue("an accepted relink keeps its grant", files.discarded.isEmpty())
        }

    @Test
    fun U_SET_05_rejected_relink_surfaces_the_reason_and_releases_its_grant() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication() as ScanTestApplication
            val files = RecordingFiles()
            val owner = DeferredOwner()
            val service = serviceWithFolder(files, owner)
            val folder = repository.state().folders.single()
            val before = bookmark(folder.id)
            app.runtime = FixedLibraryRuntime(app, service)
            val saved = SavedStateHandle()
            val model = LibrarySettingsViewModel(app, saved)
            await { model.uiState.value.isLoaded }

            // The user picked a different folder than the one being relinked.
            model.restoreAccess(folder, "/Elsewhere")
            await { owner.requests.isNotEmpty() }
            assertTrue(saved.contains("pending_relink_locator"))
            owner.runNext(service)

            await { model.uiState.value.error != null }
            assertFalse(saved.contains("pending_relink_locator"))
            assertTrue("a rejected pick never replaces the bookmark", bookmark(folder.id)?.contentEquals(before) == true)
            assertEquals(listOf("/Elsewhere"), files.discarded.map { it.path })
            assertEquals("the watched folder's own grant is kept", listOf("/Music"), files.kept.single().map { it.path })
        }

    @Test
    fun U_SET_05_rejected_add_releases_its_grant() =
        runBlocking {
            val files = RecordingFiles()
            val service = serviceWithFolder(files, ForegroundScanOwner.Direct)
            // The same folder again is a duplicate and must not keep a second grant.
            val failure = runCatching { service.addFolder("/Music") }.exceptionOrNull()
            assertNotNull(failure)
            assertEquals(listOf("/Music"), files.discarded.map { it.path })
        }

    @Test
    fun U_SET_05_saf_discard_releases_only_a_grant_no_watched_folder_owns() =
        runBlocking {
            val resolver = RecordingResolver(RuntimeEnvironment.getApplication())
            val context =
                object : ContextWrapper(RuntimeEnvironment.getApplication()) {
                    override fun getApplicationContext(): Context = this

                    override fun getContentResolver(): ContentResolver = resolver
                }
            val saf = SafFolderFiles(context, primaryRoot = "/storage/emulated/0")
            val picked = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
            val owned = AccessibleFolder("1", "/storage/emulated/0/Music", picked.toByteArray())
            val rejected = AccessibleFolder("2", "/storage/emulated/0/Music", picked.toByteArray())
            val other =
                AccessibleFolder(
                    "3",
                    "/storage/emulated/0/Other",
                    "content://com.android.externalstorage.documents/tree/primary%3AOther".toByteArray(),
                )

            saf.discard(rejected, listOf(owned))
            assertTrue("a grant another watched folder owns is kept", resolver.released.isEmpty())

            saf.discard(rejected, listOf(other))
            assertEquals(listOf(Uri.parse(picked)), resolver.released)
        }

    @Test
    fun U_SET_05_saf_selection_rolls_back_a_new_grant_when_the_provider_fails() =
        runBlocking {
            val authority = "com.android.externalstorage.documents"
            org.robolectric.Robolectric
                .buildContentProvider(GoneProvider::class.java)
                .create(authority)
            val app = RuntimeEnvironment.getApplication()
            val picked = "content://$authority/tree/primary%3AMusic"
            val uri = Uri.parse(picked)
            val saf = SafFolderFiles(app, primaryRoot = "/storage/emulated/0")
            for (alreadyPersisted in listOf(false, true)) {
                if (alreadyPersisted) {
                    app.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val failure = runCatching { saf.select(picked) }.exceptionOrNull()
                assertNotNull("a provider failure must reject the selection", failure)
                assertEquals(
                    "a grant taken by the failed selection is released, a pre-existing one is kept",
                    alreadyPersisted,
                    app.contentResolver.persistedUriPermissions.any { it.uri == uri },
                )
            }
        }

    class GoneProvider : android.content.ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): android.database.Cursor? = throw IllegalStateException("provider gone")

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: android.content.ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: android.content.ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    private suspend fun serviceWithFolder(
        files: RecordingFiles,
        owner: ForegroundScanOwner,
    ): LibraryService {
        files.delegate.set("/Music", listOf(ScanFile("/Music/one.mp3", 1, 1)))
        val extractor = FakeExtractor()
        extractor.rawArtists["/Music/one.mp3"] = "Artist"
        val first =
            LibraryService(
                repository = repository,
                files = files,
                extractor = extractor,
                artwork = FakeArtwork(),
                clock = TestLibraryClock(),
                scheduling = ScanScheduling.None,
                foregroundOwner = ForegroundScanOwner.Direct,
            )
        services += first
        first.start()
        first.addFolder("/Music")
        first.waitForSync()
        if (owner === ForegroundScanOwner.Direct) {
            files.discarded.clear()
            files.kept.clear()
            return first
        }
        val second =
            LibraryService(
                repository = repository,
                files = files,
                extractor = extractor,
                artwork = FakeArtwork(),
                clock = TestLibraryClock(),
                scheduling = ScanScheduling.None,
                foregroundOwner = owner,
            )
        services += second
        second.start()
        files.discarded.clear()
        files.kept.clear()
        return second
    }

    private fun bookmark(id: String): ByteArray? =
        storage.database.openHelper.readableDatabase
            .query(
                "SELECT bookmark_data FROM watched_folders WHERE id = ?",
                arrayOf<Any?>(id),
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getBlob(0) else null }

    private suspend fun await(condition: () -> Boolean) =
        awaitConditionSuspend(
            timeoutMs = 10_000,
            message = "condition did not become true",
            pumpMain = false,
            pollMs = 10,
            condition = condition,
        )

    /** Behaves like the Service owner: accepts the request and runs it later. */
    private class DeferredOwner : ForegroundScanOwner {
        val requests = CopyOnWriteArrayList<ForegroundScanRequest>()
        override val ownsScans: Boolean = true

        override fun request(request: ForegroundScanRequest): Boolean {
            requests += request
            return true
        }

        suspend fun runNext(service: LibraryService) {
            val request = requests.removeAt(0) as ForegroundScanRequest.RestoreAccess
            runCatching { service.restoreAccessAdmitted(request.folder, request.locator, request.admission) }
        }
    }

    private class RecordingFiles(
        val delegate: FakeLibraryFiles = FakeLibraryFiles(),
    ) : LibraryFiles {
        val discarded = CopyOnWriteArrayList<AccessibleFolder>()
        val kept = CopyOnWriteArrayList<List<AccessibleFolder>>()

        override suspend fun select(locator: String): AccessibleFolder = delegate.select(locator)

        override suspend fun scan(folder: AccessibleFolder): FolderScan = delegate.scan(folder)

        override suspend fun discard(
            selected: AccessibleFolder,
            keeping: List<AccessibleFolder>,
        ) {
            discarded += selected
            kept += keeping
        }

        override suspend fun <T> open(
            file: ScanFile,
            operation: suspend (ScanFile) -> T,
        ): T = delegate.open(file, operation)
    }

    private class RecordingResolver(
        context: Context,
    ) : ContentResolver(context) {
        val released = CopyOnWriteArrayList<Uri>()

        override fun releasePersistableUriPermission(
            uri: Uri,
            modeFlags: Int,
        ) {
            released += uri
        }

        override fun getPersistedUriPermissions(): MutableList<UriPermission> = mutableListOf()
    }
}
