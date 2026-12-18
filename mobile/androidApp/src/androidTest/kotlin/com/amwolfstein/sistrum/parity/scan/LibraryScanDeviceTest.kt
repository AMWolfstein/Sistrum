package com.amwolfstein.sistrum.parity.scan

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.library.metadata.ScanFile
import com.amwolfstein.sistrum.library.scan.AccessibleFolder
import com.amwolfstein.sistrum.library.scan.FolderScan
import com.amwolfstein.sistrum.library.scan.FolderTree
import com.amwolfstein.sistrum.library.scan.LibraryFiles
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.scan.LibraryWalk
import com.amwolfstein.sistrum.library.scan.SafFolderFiles
import com.amwolfstein.sistrum.library.scan.SafPaths
import com.amwolfstein.sistrum.library.scan.TreeDirectory
import com.amwolfstein.sistrum.library.scan.TreeEntry
import com.amwolfstein.sistrum.library.scan.scanWorkPolicy
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Device-gated SAF and Android-filesystem coverage. The real photo/music
 * provider grant and permission revocation need the phone run at T022; the
 * canonical path mapping and service side effects are exercised here.
 */
@RunWith(AndroidJUnit4::class)
class LibraryScanDeviceTest {
    private lateinit var context: Context
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var repository: LocalLibraryRepository
    private lateinit var files: DeviceLibraryFiles
    private lateinit var service: LibraryService

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        root = File(context.filesDir, "scan-test-${System.nanoTime()}").apply { mkdirs() }
        // Keep the real installed app database out of this test: only the
        // legacy probe is redirected, never the product file.
        val isolated = IsolatedContext(context, File(root, "databases"))
        storage = SistrumStorage(isolated, root, development = false, ioDispatcher = Dispatchers.IO)
        runBlocking { storage.start() }
        repository = LocalLibraryRepository(storage.database)
        files = DeviceLibraryFiles(root)
        service =
            LibraryService(
                repository = repository,
                files = files,
                extractor = DeviceExtractor(),
                artwork = DeviceArtwork(),
                clock = DeviceClock,
                workers = 2,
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
    fun D_LIB_01_add_parent_replaces_child_and_duplicate_roots_fail() =
        runBlocking {
            files.set("/Music/A", listOf(scanFile("/Music/A/one.mp3")))
            service.addFolder("/Music/A")
            service.waitForSync()
            files.set("/Music", listOf(scanFile("/Music/A/one.mp3")))
            service.addFolder("/Music")
            service.waitForSync()
            assertEquals(listOf("/Music"), repository.state().folders.map { it.path })
            assertEquals(1, repository.state().trackCount)
            try {
                service.addFolder("/Music/A")
                fail("covered root")
            } catch (expected: LibraryException) {
                assertEquals(LibraryError.CoveredFolder, expected.error)
            }
            try {
                service.addFolder("/Music")
                fail("duplicate root")
            } catch (expected: LibraryException) {
                assertEquals(LibraryError.DuplicateFolder, expected.error)
            }
        }

    @Test
    fun D_LIB_03_and_G_02_walk_skips_symlinks_hidden_files_and_sees_every_directory() =
        runBlocking {
            val music = File(root, "Music").apply { mkdirs() }
            File(music, "Album").mkdirs()
            File(music, "Album/song.mp3").writeText("x")
            File(music, ".hidden.flac").writeText("x")
            File(music, "notes.txt").writeText("x")
            runCatching {
                java.nio.file.Files.createSymbolicLink(
                    File(music, "escape.mp3").toPath(),
                    File(music, "Album/song.mp3").toPath(),
                )
            }
            val scan =
                LibraryWalk.scan(
                    AccessibleFolder("device", music.absolutePath, byteArrayOf()),
                    DeviceTree,
                )
            assertTrue(scan.files.any { it.path.endsWith("/Album/song.mp3") })
            assertFalse(scan.files.any { it.path.endsWith(".hidden.flac") })
            assertFalse(scan.files.any { it.path.endsWith("notes.txt") })
            assertFalse(scan.files.any { it.path.endsWith("escape.mp3") })
        }

    @Test
    fun D_LIB_09_unavailable_folder_keeps_tracks_and_does_not_advance_schema() =
        runBlocking {
            files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            service.addFolder("/Music")
            service.waitForSync()
            val before = repository.state()
            files.failing.add("/Music")
            service.sync()
            service.waitForSync()
            assertEquals(1, repository.state().trackCount)
            assertEquals(before.metadataVersion, repository.state().metadataVersion)
            assertEquals(1, service.currentSnapshot().failed)
        }

    @Test
    fun D_DEP_23_saf_tree_document_ids_map_to_canonical_paths() {
        val uri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AMusic")
        assertEquals(
            "/storage/emulated/0/Music",
            SafPaths.canonicalPath(uri, "/storage/emulated/0"),
        )
        assertEquals(
            "/storage/emulated/0/Music/My Folder/song.mp3",
            SafPaths.documentPath("primary:Music/My Folder/song.mp3", "/storage/emulated/0"),
        )
        try {
            SafPaths.canonicalPath(Uri.parse("content://com.example.cloud/tree/root"), "/storage/emulated/0")
            fail("A provider without path identity must be unavailable")
        } catch (expected: LibraryException) {
            assertEquals(LibraryError.UnavailableFolder, expected.error)
        }
    }

    @Test
    fun G_01_multiple_saf_roots_keep_distinct_persisted_grants() =
        runBlocking {
            files.set("/One", listOf(scanFile("/One/a.mp3")))
            files.set("/Two", listOf(scanFile("/Two/b.mp3")))
            service.addFolder("/One")
            service.waitForSync()
            service.addFolder("/Two")
            service.waitForSync()
            assertEquals(2, repository.state().trackCount)
            val grants = repository.folderGrants()
            assertEquals(2, grants.size)
            assertEquals(2, grants.map { it.bookmark.toString(Charsets.UTF_8) }.toSet().size)
        }

    @Test
    fun G_21_revoked_or_missing_saf_grant_is_detected() =
        runBlocking {
            val saf = SafFolderFiles(context)
            try {
                saf.select("content://com.android.externalstorage.documents/tree/primary%3ANotGranted")
                fail("A tree without a persisted grant must not become a root")
            } catch (expected: LibraryException) {
                assertEquals(LibraryError.UnavailableFolder, expected.error)
            }
        }

    @Test
    fun D_12_add_and_remove_watched_folders_has_scoped_side_effects() =
        runBlocking {
            files.set("/One", listOf(scanFile("/One/a.mp3")))
            files.set("/Two", listOf(scanFile("/Two/b.mp3")))
            service.addFolder("/One")
            service.waitForSync()
            service.addFolder("/Two")
            service.waitForSync()
            val one = repository.state().folders.first { it.path == "/One" }
            service.removeFolder(one)
            assertEquals(1, repository.state().trackCount)
            assertEquals(listOf("/Two"), repository.state().folders.map { it.path })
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

    private fun scanFile(path: String) = ScanFile(path, size = 100, mtime = 1_700_000_000)
}

private class IsolatedContext(
    base: Context,
    private val databaseDirectory: File,
) : ContextWrapper(base) {
    override fun getApplicationContext(): Context = this

    override fun getDatabasePath(name: String): File = File(databaseDirectory, name).apply { parentFile?.mkdirs() }
}

private class DeviceLibraryFiles(
    private val root: File,
) : LibraryFiles {
    private val scans = mutableMapOf<String, FolderScan>()
    val failing = mutableSetOf<String>()

    fun set(
        root: String,
        files: List<ScanFile>,
    ) {
        scans[root] = FolderScan(files, emptyList())
    }

    override suspend fun select(locator: String): AccessibleFolder =
        AccessibleFolder(UUID.randomUUID().toString(), locator.trimEnd('/'), "grant:$locator".toByteArray())

    override suspend fun scan(folder: AccessibleFolder): FolderScan {
        if (folder.path in failing) throw LibraryException(LibraryError.UnavailableFolder)
        return scans[folder.path] ?: FolderScan(emptyList(), emptyList())
    }

    override suspend fun <T> withAccess(
        folder: AccessibleFolder,
        operation: suspend () -> T,
    ): T = operation()
}

private class DeviceExtractor : com.amwolfstein.sistrum.library.metadata.MetadataExtractor {
    override suspend fun extract(file: ScanFile) =
        com.amwolfstein.sistrum.domain.MetadataRead(
            track =
                com.amwolfstein.sistrum.domain.Track(
                    path = file.path,
                    title = "Song",
                    rawArtistNames = "Artist A|Artist B",
                    fileSize = file.size,
                    mtime = file.mtime,
                ),
            album =
                com.amwolfstein.sistrum.domain
                    .Album(),
        )
}

private class DeviceArtwork : com.amwolfstein.sistrum.domain.ArtworkCache {
    override suspend fun save(data: ByteArray) = "art.jpg"

    override suspend fun original(key: String): ByteArray? = null

    override suspend fun artwork(
        key: String,
        size: com.amwolfstein.sistrum.domain.ArtworkSize,
    ): ByteArray? = null

    override suspend fun cleanup(activeKeys: suspend () -> Set<String>) {
        activeKeys()
    }
}

private object DeviceClock : com.amwolfstein.sistrum.library.scan.LibraryClock {
    override suspend fun sleep(duration: kotlin.time.Duration) {
        kotlinx.coroutines.delay(duration)
    }
}

private object DeviceTree : FolderTree {
    override suspend fun list(directory: TreeDirectory): com.amwolfstein.sistrum.library.scan.TreeListing {
        val folder = File(directory.path)
        // A null listFiles() is a real error on a filesystem. Unlike a SAF
        // cursor, an empty array here proves the directory is readable and empty.
        val children = folder.listFiles() ?: throw IOException("Cannot list ${directory.path}")
        return com.amwolfstein.sistrum.library.scan.TreeListing(
            children.map { child ->
                TreeEntry(
                    name = child.name,
                    path = child.absolutePath,
                    locator = child.absolutePath,
                    directory = child.isDirectory,
                    symbolicLink =
                        java.nio.file.Files
                            .isSymbolicLink(child.toPath()),
                    size = if (child.isFile) child.length() else null,
                    mtime = if (child.isFile) child.lastModified() / 1_000 else null,
                )
            },
            complete = true,
        )
    }
}
