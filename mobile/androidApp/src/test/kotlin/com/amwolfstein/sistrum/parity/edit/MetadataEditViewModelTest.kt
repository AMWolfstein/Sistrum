package com.amwolfstein.sistrum.parity.edit

import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.MetadataUpdate
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.metadata.MetadataEditService
import com.amwolfstein.sistrum.library.metadata.MetadataEditTransaction
import com.amwolfstein.sistrum.library.metadata.TagLibMetadataExtractor
import com.amwolfstein.sistrum.library.metadata.TagLibMetadataWriter
import com.amwolfstein.sistrum.library.scan.AccessibleFolder
import com.amwolfstein.sistrum.library.scan.FolderScan
import com.amwolfstein.sistrum.library.scan.LibraryFiles
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.parity.support.awaitTestScheduler
import com.amwolfstein.sistrum.parity.support.repoRoot
import com.amwolfstein.sistrum.ui.screens.MetadataEditUiError
import com.amwolfstein.sistrum.ui.screens.MetadataEditUiState
import com.amwolfstein.sistrum.ui.screens.MetadataEditViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MetadataEditViewModelTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var repository: LocalLibraryRepository
    private lateinit var files: TestFiles
    private lateinit var writer: TagLibMetadataWriter
    private lateinit var service: MetadataEditService
    private lateinit var viewModel: MetadataEditViewModel
    private lateinit var target: File
    private lateinit var folder: AccessibleFolder
    private lateinit var id: String

    @Before
    fun setUp() =
        runBlocking {
            root = File(System.getProperty("java.io.tmpdir"), "sistrum-metadata-vm-${System.nanoTime()}").apply { mkdirs() }
            storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false)
            storage.start()
            repository = LocalLibraryRepository(storage.database)
            files = TestFiles()
            writer = TagLibMetadataWriter(files, MetadataEditTransaction(files, File(root, "metadata-edits")))
            val directory = File(root, "library").apply { mkdirs() }
            target =
                File(directory, "sample.flac").apply {
                    File(repoRoot(), "SistrumTests/LibraryFixtures.bundle/sample.flac").copyTo(this)
                }
            folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            repository.addFolder(
                com.amwolfstein.sistrum.domain
                    .WatchedFolder("folder", directory.path),
                byteArrayOf(1),
            )
            val imported = LibraryPolicy.build(writer.read(folder, target.path), LibrarySettings(), Md5LibraryIdentity::id)
            repository.persist(imported)
            id = imported.track.id
            service = MetadataEditService(repository, files, DiskArtworkCache(File(root, "artwork")), writer)
            viewModel = MetadataEditViewModel(service)
        }

    @After
    fun tearDown() {
        storage.close()
        root.deleteRecursively()
    }

    @Test
    fun D_LIB_21_form_loads_raw_tags_and_rejects_invalid_input_without_writing() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val bytes = target.readBytes()
                viewModel.load(id, null)
                await(testScheduler) { viewModel.uiState.value.ready }
                val loaded = viewModel.uiState.value
                assertTrue(loaded.draft.artist.isNotBlank() || loaded.draft.title.isNotBlank())
                assertNotNull(loaded.draft)
                viewModel.setNumber(MetadataEditUiState.NumberField.Bpm, "12x")
                viewModel.save()
                await(testScheduler) { viewModel.uiState.value.error != null }
                assertEquals(MetadataEditUiError.InvalidNumber, viewModel.uiState.value.error)
                assertTrue(bytes.contentEquals(target.readBytes()))

                viewModel.setNumber(MetadataEditUiState.NumberField.Bpm, "0")
                viewModel.update { it.releaseDate = "2023-02-29" }
                viewModel.save()
                assertEquals(MetadataEditUiError.InvalidDate, viewModel.uiState.value.error)
                assertTrue(bytes.contentEquals(target.readBytes()))
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun D_LIB_21_dismissing_a_load_error_keeps_retry_available_until_load_succeeds() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val moved = File(target.parentFile, "held.flac")
                target.renameTo(moved)
                viewModel.load(id, null)
                await(testScheduler) { viewModel.uiState.value.loadFailed }
                assertFalse(viewModel.uiState.value.ready)
                moved.renameTo(target)
                viewModel.load(id, null)
                await(testScheduler) { viewModel.uiState.value.ready }
                assertNotNull(viewModel.uiState.value.draft)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun G_26_artwork_pick_stays_bound_to_the_editor_that_opened_it() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                viewModel.load(id, null)
                await(testScheduler) { viewModel.uiState.value.ready }
                val oldToken = viewModel.beginArtworkPick()
                viewModel.load(id, null)
                await(testScheduler) { viewModel.uiState.value.ready }
                val bitmap = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
                val jpeg =
                    java.io
                        .ByteArrayOutputStream()
                        .also {
                            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)
                        }.toByteArray()
                viewModel.chooseArtwork(jpeg, oldToken)
                assertNull(viewModel.uiState.value.preview)
                assertNull(viewModel.uiState.value.draft.artwork)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun D_APP_14_cancelled_load_never_presents_later() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                viewModel.load(id, null)
                viewModel.reset()
                await(testScheduler) { !viewModel.uiState.value.ready }
                assertFalse(viewModel.uiState.value.ready)
                assertTrue(viewModel.uiState.value.trackId == null)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun G_07_G_26_editor_chooses_replaces_and_removes_artwork_and_rejects_invalid_dates() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                viewModel.load(id, null)
                await(testScheduler) { viewModel.uiState.value.ready }
                val bitmap = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
                val jpeg =
                    java.io
                        .ByteArrayOutputStream()
                        .also {
                            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)
                        }.toByteArray()
                viewModel.chooseArtwork(jpeg)
                await(testScheduler) { viewModel.uiState.value.preview != null }
                assertNotNull(viewModel.uiState.value.preview)
                assertTrue(
                    viewModel.uiState.value.draft.artwork!!
                        .contentEquals(jpeg),
                )
                viewModel.removeArtwork()
                assertTrue(viewModel.uiState.value.draft.removeArtwork)
                viewModel.update { it.releaseDate = "2024-13" }
                viewModel.save()
                await(testScheduler) { viewModel.uiState.value.error != null }
                assertEquals(MetadataEditUiError.InvalidDate, viewModel.uiState.value.error)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun D_LIB_22_a_second_app_edit_to_an_unedited_field_survives_a_save() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                viewModel.load(id, null)
                await(testScheduler) { viewModel.uiState.value.ready }
                // The editor baseline is captured now. Another app changes the artist.
                val external =
                    MetadataUpdate(writer.read(folder, target.path)).apply {
                        artist = "External Artist"
                    }
                writer.write(folder, target.path, external)
                viewModel.update { it.title = "Edited in Sistrum" }
                viewModel.save()
                await(testScheduler) { viewModel.uiState.value.saved }
                val after = writer.read(folder, target.path)
                assertEquals("Edited in Sistrum", after.track.title)
                assertEquals("External Artist", after.track.rawArtistNames)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun G_26_picker_and_export_requests_survive_activity_recreation() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                viewModel.load(id, null)
                await(testScheduler) { viewModel.uiState.value.ready }
                val bitmap = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
                val jpeg =
                    java.io
                        .ByteArrayOutputStream()
                        .also {
                            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)
                        }.toByteArray()
                // The picker was opened by this editor. A recreated Activity delivers the
                // result through the ViewModel, so the token can never point at a newer editor.
                viewModel.beginArtworkPick()
                viewModel.load(id, null)
                await(testScheduler) { viewModel.uiState.value.ready }
                viewModel.completeArtworkPick { jpeg }
                assertNull(viewModel.uiState.value.preview)
                viewModel.beginArtworkPick()
                viewModel.completeArtworkPick { jpeg }
                await(testScheduler) { viewModel.uiState.value.preview != null }
                assertNotNull(viewModel.uiState.value.preview)

                val data = viewModel.beginArtworkExport()
                assertNull("the sample has no embedded cover", data)
                val cover =
                    File(target.parentFile, "cover.mp3").apply {
                        File(repoRoot(), "SistrumTests/LibraryFixtures.bundle/cover.mp3").copyTo(this)
                    }
                val coverImport = LibraryPolicy.build(writer.read(folder, cover.path), LibrarySettings(), Md5LibraryIdentity::id)
                repository.persist(coverImport)
                viewModel.load(coverImport.track.id)
                await(testScheduler) { viewModel.uiState.value.ready }
                val artwork = viewModel.beginArtworkExport()
                assertNotNull(artwork)
                val exported = FileTarget(File(root, "exported.jpg"))
                viewModel.completeArtworkExport(exported)
                await(testScheduler) { exported.file.length() == artwork!!.size.toLong() }
                assertArrayEquals(artwork, exported.file.readBytes())
                val repeated = FileTarget(File(root, "repeated.jpg").apply { createNewFile() })
                viewModel.completeArtworkExport(repeated)
                await(testScheduler) { viewModel.uiState.value.exportFailed }
                assertFalse("one result per request, and no empty file is left", repeated.file.exists())
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun G_26_an_export_finishes_after_the_editor_is_destroyed() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val data = loadCover(testScheduler)
                val started = java.util.concurrent.CountDownLatch(1)
                val release = java.util.concurrent.CountDownLatch(1)
                val target =
                    object : FileTarget(File(root, "late.jpg")) {
                        override fun output(): java.io.OutputStream {
                            started.countDown()
                            release.await()
                            return super.output()
                        }
                    }
                val store = androidx.lifecycle.ViewModelStore().apply { put("editor", viewModel) }
                viewModel.beginArtworkExport()
                viewModel.completeArtworkExport(target)
                await(testScheduler) { started.count == 0L }
                store.clear()
                release.countDown()
                await(testScheduler) { target.file.length() == data.size.toLong() }
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun G_26_a_slow_older_artwork_read_cannot_replace_a_newer_choice() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                viewModel.load(id, null)
                await(testScheduler) { viewModel.uiState.value.ready }
                val older = jpeg(8)
                val newer = jpeg(16)
                val release = CompletableDeferred<Unit>()
                val olderStarted = CompletableDeferred<Unit>()
                val scopeJob = viewModel.viewModelScope.coroutineContext[Job]!!
                val beforeLaunch = scopeJob.children.toSet()
                viewModel.beginArtworkPick()
                viewModel.completeArtworkPick {
                    olderStarted.complete(Unit)
                    release.await()
                    older
                }
                val olderJob =
                    scopeJob.children.firstOrNull { it !in beforeLaunch }
                        ?: error("the older artwork request did not launch")
                await(testScheduler) { olderStarted.isCompleted }
                viewModel.beginArtworkPick()
                viewModel.completeArtworkPick { newer }
                await(testScheduler) { viewModel.uiState.value.draft.artwork != null }
                assertFalse("the older request is still held before release", olderJob.isCompleted)
                release.complete(Unit)
                // This specific request's completion means its stale-choice check has run.
                await(testScheduler) { olderJob.isCompleted }
                assertArrayEquals(newer, viewModel.uiState.value.draft.artwork)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun D_LIB_24_the_editor_offers_the_original_copy_and_reopens_after_a_conflict() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val original = target.readBytes()
                viewModel.load(id, null)
                await(testScheduler) { viewModel.uiState.value.ready }
                files.tear = true
                viewModel.update { it.title = "Torn" }
                viewModel.save()
                await(testScheduler) { viewModel.uiState.value.error != null }
                assertEquals(MetadataEditUiError.RecoveryConflict, viewModel.uiState.value.error)
                val newer = original + byteArrayOf(0, 0, 0, 0)
                target.writeBytes(newer)
                files.tear = false
                assertTrue(viewModel.beginOriginalExport())
                val copy = FileTarget(File(root, "original.flac"))
                viewModel.completeOriginalExport(copy)
                await(testScheduler) { viewModel.uiState.value.ready && viewModel.uiState.value.error == null }
                assertArrayEquals(original, copy.file.readBytes())
                assertArrayEquals(newer, target.readBytes())
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun D_LIB_24_the_original_stays_exportable_after_the_track_leaves_the_library() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val original = target.readBytes()
                viewModel.load(id, null)
                await(testScheduler) { viewModel.uiState.value.ready }
                files.tear = true
                viewModel.update { it.title = "Torn" }
                viewModel.save()
                await(testScheduler) { viewModel.uiState.value.error != null }
                files.tear = false
                assertTrue(target.renameTo(File(target.parentFile, "moved.flac")))
                runBlocking {
                    repository.removeFolder(
                        com.amwolfstein.sistrum.domain
                            .WatchedFolder("folder", folder.path),
                    )
                }
                val transaction = MetadataEditTransaction(files, File(root, "metadata-edits"))
                runBlocking { transaction.recover() }
                val listed =
                    transaction.recoveryProblems.value
                        .single()
                        .path!!
                assertEquals(target.path, listed)

                viewModel.beginRecoveryExport(listed)
                val copy = FileTarget(File(root, "original.flac"))
                viewModel.completeRecoveryExport(copy)
                val journals = File(root, "metadata-edits")
                await(testScheduler) { journals.listFiles().orEmpty().isEmpty() }
                assertArrayEquals(original, copy.file.readBytes())
                assertEquals(false, viewModel.recoveryExportFailed.value)
            } finally {
                Dispatchers.resetMain()
            }
        }

    private fun jpeg(size: Int): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io
            .ByteArrayOutputStream()
            .also {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)
            }.toByteArray()
    }

    private suspend fun loadCover(scheduler: kotlinx.coroutines.test.TestCoroutineScheduler): ByteArray {
        val cover = File(target.parentFile, "cover.mp3")
        File(repoRoot(), "SistrumTests/LibraryFixtures.bundle/cover.mp3").copyTo(cover)
        val imported = LibraryPolicy.build(writer.read(folder, cover.path), LibrarySettings(), Md5LibraryIdentity::id)
        repository.persist(imported)
        viewModel.load(imported.track.id)
        await(scheduler) { viewModel.uiState.value.ready }
        return viewModel.uiState.value.originalArtwork!!
    }

    private open class FileTarget(
        val file: File,
    ) : com.amwolfstein.sistrum.library.metadata.ExportTarget {
        override fun output(): java.io.OutputStream = file.outputStream()

        override fun input(): java.io.InputStream = file.inputStream()

        override fun delete() {
            file.delete()
        }
    }

    private fun await(
        scheduler: kotlinx.coroutines.test.TestCoroutineScheduler,
        condition: () -> Boolean,
    ) = awaitTestScheduler(scheduler, timeoutMs = 10_000, message = "Timed out; state=${viewModel.uiState.value}", condition = condition)

    private class TestFiles : LibraryFiles {
        /** Every write stops after 16 bytes while set. */
        @Volatile var tear = false

        override suspend fun <T> editInPlace(
            folder: AccessibleFolder,
            path: String,
            block: (com.amwolfstein.sistrum.library.scan.DocumentHandle) -> T,
        ): T =
            java.io.RandomAccessFile(path, "rw").use { file ->
                block(
                    object : com.amwolfstein.sistrum.library.scan.DocumentHandle(file.channel, file.channel) {
                        override fun replace(source: java.io.InputStream) {
                            if (!tear) return super.replace(source)
                            super.replace(source.readNBytes(16).inputStream())
                            throw java.io.IOException("partial write")
                        }
                    },
                )
            }

        override suspend fun select(locator: String) = AccessibleFolder("folder", locator, ByteArray(0))

        override suspend fun scan(folder: AccessibleFolder): FolderScan = error("not used")
    }
}
