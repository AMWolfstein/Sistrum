package com.amwolfstein.sistrum.parity.scan

import android.app.Application
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.MetadataUpdate
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.metadata.MetadataEditService
import com.amwolfstein.sistrum.library.metadata.MetadataWriteStamp
import com.amwolfstein.sistrum.library.metadata.MetadataWriter
import com.amwolfstein.sistrum.library.scan.AccessibleFolder
import com.amwolfstein.sistrum.library.scan.FavoriteChange
import com.amwolfstein.sistrum.library.scan.LibraryPhase
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.player.PlaybackQueue
import com.amwolfstein.sistrum.player.PlaybackRequest
import com.amwolfstein.sistrum.player.PlaybackSession
import com.amwolfstein.sistrum.player.QueueTransition
import com.amwolfstein.sistrum.player.decodePlaybackSession
import com.amwolfstein.sistrum.player.encodePlaybackSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class LibraryServiceScanTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var repository: LocalLibraryRepository
    private val editRegistry =
        com.amwolfstein.sistrum.library.metadata
            .MetadataEditRegistry()
    private val services = mutableListOf<LibraryService>()

    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-scan-${System.nanoTime()}").apply { mkdirs() }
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
        services.forEach { service -> runBlocking { runCatching { service.shutdown() } } }
        storage.close()
        root.deleteRecursively()
    }

    private data class Fixture(
        val files: FakeLibraryFiles,
        val extractor: FakeExtractor,
        val artwork: FakeArtwork,
        val clock: TestLibraryClock,
        val scheduling: FakeScheduling,
        val service: LibraryService,
    )

    private fun fixture(
        workers: Int = 2,
        files: FakeLibraryFiles = FakeLibraryFiles(),
        extractor: FakeExtractor = FakeExtractor(),
        artwork: FakeArtwork = FakeArtwork(),
        clock: TestLibraryClock = TestLibraryClock(),
        scheduling: FakeScheduling = FakeScheduling(),
        foregroundOwner: FakeForegroundScanOwner? = null,
        scanDispatcher: kotlinx.coroutines.CoroutineDispatcher? = null,
        onTracksDeleted: suspend (Set<String>) -> Unit = {},
        onFavoriteChanged: suspend (FavoriteChange) -> Unit = {},
    ): Fixture {
        val service =
            LibraryService(
                repository = repository,
                files = files,
                extractor = extractor,
                artwork = artwork,
                clock = clock,
                scheduling = scheduling,
                foregroundOwner = foregroundOwner ?: com.amwolfstein.sistrum.library.scan.ForegroundScanOwner.Direct,
                workers = workers,
                scanDispatcher = scanDispatcher,
                onTracksDeleted = onTracksDeleted,
                onFavoriteChanged = onFavoriteChanged,
                editRegistry = editRegistry,
            )
        services.add(service)
        runBlocking { service.start() }
        return Fixture(files, extractor, artwork, clock, scheduling, service)
    }

    private fun state() = runBlocking { repository.state() }

    private fun intQuery(sql: String): Int =
        storage.database.openHelper.writableDatabase.query(sql).use {
            if (it.moveToFirst()) it.getInt(0) else -1
        }

    private fun exec(sql: String) {
        storage.database.openHelper.writableDatabase
            .execSQL(sql)
    }

    @Test
    fun D_LIB_05_incremental_rescan_skips_unchanged_files_and_deletes_missing_ones() =
        runBlocking {
            val deleted = mutableListOf<Set<String>>()
            val f = fixture(onTracksDeleted = { deleted.add(it) })
            val music = "/Music/A"
            f.files.set(music, listOf(scanFile("$music/one.mp3")))
            f.service.addFolder(music)
            f.service.waitForSync()
            val initial = state()
            assertEquals(1, initial.trackCount)
            assertEquals(initial.settings.signature(), initial.appliedSignature)

            f.service.sync()
            f.service.waitForSync()
            val calls = f.extractor.calls.get()
            f.service.sync()
            f.service.waitForSync()
            assertEquals(calls, f.extractor.calls.get())

            f.files.set(music, listOf(scanFile("$music/one.mp3", size = 2, mtime = 2)))
            f.service.sync()
            f.service.waitForSync()
            assertEquals(calls + 1, f.extractor.calls.get())

            val changed = initial.settings.copy(artists = listOf("|"))
            f.service.saveSettings(changed)
            assertTrue(f.service.currentSnapshot().pendingResync)
            f.service.sync()
            f.service.waitForSync()
            assertEquals(calls + 1, f.extractor.calls.get())
            assertEquals(2, intQuery("SELECT count(*) FROM track_artists"))
            assertFalse(f.service.currentSnapshot().pendingResync)

            val importedID = repository.trackID("$music/one.mp3")!!
            f.files.set(music, emptyList())
            f.service.sync()
            f.service.waitForSync()
            assertEquals(0, state().trackCount)
            assertEquals(0, intQuery("SELECT count(*) FROM artists"))
            assertEquals(listOf(setOf(importedID)), deleted)
        }

    @Test
    fun D_LIB_06_G_02_single_run_bounded_workers_and_cancellation_never_purge() =
        runBlocking {
            val f = fixture(workers = 2)
            val music = "/Music"
            f.files.set(music, listOf(scanFile("$music/existing.mp3")))
            f.service.addFolder(music)
            f.service.waitForSync()
            assertEquals(1, state().trackCount)

            f.extractor.blocked = true
            f.files.set(music, (0 until 20).map { scanFile("$music/$it.mp3") })
            f.service.sync()
            eventually { f.extractor.active.get() == 2 }
            val scans = f.files.scansPerformed.get()
            f.service.sync()
            assertEquals(scans, f.files.scansPerformed.get())
            try {
                f.service.addFolder("/Other")
                fail("A second library run must be rejected as busy")
            } catch (expected: LibraryException) {
                assertEquals(LibraryError.Busy, expected.error)
            }

            f.service.cancel()
            f.service.waitForSync()
            val snapshot = f.service.currentSnapshot()
            assertEquals(LibraryPhase.Cancelled, snapshot.phase)
            assertFalse(snapshot.busy)
            assertEquals(1, state().trackCount)
            assertEquals(2, f.extractor.maximum.get())

            // A cancelled run must release the single-run lock for removal.
            val folder = state().folders.single()
            f.service.removeFolder(WatchedFolder(folder.id, folder.path))
            assertEquals(0, state().trackCount)
        }

    @Test
    fun D_LIB_06_cancellation_after_a_partial_import_keeps_imported_rows_and_never_purges() =
        runBlocking {
            val f = fixture()
            f.files.set("/Music", listOf(scanFile("/Music/existing.mp3")))
            f.service.addFolder("/Music")
            f.service.waitForSync()
            val existing = repository.trackID("/Music/existing.mp3")!!

            f.extractor.delayMillis = 5
            f.files.set("/Music", (0 until 20).map { scanFile("/Music/new-$it.mp3") } + scanFile("/Music/existing.mp3"))
            f.service.sync()
            eventually { state().trackCount > 1 }
            f.service.cancel()
            f.service.waitForSync()

            assertEquals(LibraryPhase.Cancelled, f.service.currentSnapshot().phase)
            val count = state().trackCount
            assertTrue(count in 2..21)
            assertEquals(existing, repository.trackID("/Music/existing.mp3"))
        }

    @Test
    fun D_LIB_06_immediate_cancel_still_releases_busy_and_reports_cancelled() =
        runBlocking {
            val f = fixture()
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            f.service.addFolder("/Music")
            f.service.waitForSync()
            f.extractor.delayMillis = 20
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3", size = 2, mtime = 2)))
            f.service.sync()
            f.service.cancel()
            f.service.waitForSync()
            val snapshot = f.service.currentSnapshot()
            assertFalse(snapshot.busy)
            assertEquals(LibraryPhase.Cancelled, snapshot.phase)
        }

    @Test
    fun D_LIB_07_accepted_add_survives_caller_cancellation() =
        runBlocking {
            val f = fixture()
            f.files.delaySelection = true
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            val caller = launch { f.service.addFolder("/Music") }
            eventually { f.files.selecting }
            caller.cancel()
            caller.join()
            f.service.waitForSync()
            assertEquals(1, state().trackCount)
        }

    @Test
    fun D_LIB_06_cancel_during_folder_admission_keeps_registration_but_never_scans() =
        runBlocking {
            val f = fixture()
            f.files.delaySelection = true
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            val caller = launch { f.service.addFolder("/Music") }
            eventually { f.files.selecting }
            // The scan is cancellable from admission, before the folder has been
            // selected or the library state read. The accepted registration still
            // commits, exactly like the Swift mutate helper.
            f.service.cancel()
            caller.join()
            f.service.waitForSync()

            assertEquals(1, state().folders.size)
            assertEquals(0, state().trackCount)
            assertEquals(0, f.files.scansPerformed.get())
            assertEquals(LibraryPhase.Cancelled, f.service.currentSnapshot().phase)
            assertFalse(f.service.currentSnapshot().busy)
        }

    @Test
    fun D_LIB_06_foreground_owner_runs_add_and_relink_scans() =
        runBlocking {
            val owner = FakeForegroundScanOwner()
            val f = fixture(foregroundOwner = owner)
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3")))

            f.service.addFolder("/Music")
            val add = owner.requests.single() as com.amwolfstein.sistrum.library.scan.ForegroundScanRequest.AddFolder
            assertEquals(0, f.files.scansPerformed.get())
            f.service.addFolderAdmitted(add.locator, add.admission)
            f.service.waitForSync()
            assertEquals(1, state().trackCount)

            val folder = state().folders.single()
            val call = async(Dispatchers.Default) { f.service.restoreAccess(folder, "/Music") }
            withTimeout(10_000) { while (owner.requests.size < 2) delay(5) }
            val relink = owner.requests.last() as com.amwolfstein.sistrum.library.scan.ForegroundScanRequest.RestoreAccess
            assertFalse(call.isCompleted)
            f.service.restoreAccessAdmitted(relink.folder, relink.locator, relink.admission)
            withTimeout(10_000) { call.await() }
            f.service.waitForSync()
            assertEquals(2, f.files.scansPerformed.get())

            f.service.sync(background = false)
            val full = owner.requests.last() as com.amwolfstein.sistrum.library.scan.ForegroundScanRequest.FullSync
            f.service.syncAdmitted(background = false, admission = full.admission)
            f.service.waitForSync()
            assertEquals(3, f.files.scansPerformed.get())
        }

    @Test
    fun D_LIB_06_cancel_before_the_foreground_scan_starts_is_not_lost() =
        runBlocking {
            val owner = FakeForegroundScanOwner()
            val f = fixture(foregroundOwner = owner)
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3")))

            // begin() reserves the run before the Service coroutine is scheduled.
            // A cancel in that window releases Busy and the stale request is
            // dropped without registering a folder or scanning.
            f.service.addFolder("/Music")
            val add = owner.requests.single() as com.amwolfstein.sistrum.library.scan.ForegroundScanRequest.AddFolder
            f.service.cancel()
            assertFalse(f.service.currentSnapshot().busy)
            f.service.addFolderAdmitted(add.locator, add.admission)
            f.service.waitForSync()
            assertEquals(0, state().folders.size)
            assertEquals(0, f.files.scansPerformed.get())
            assertEquals(LibraryPhase.Cancelled, f.service.currentSnapshot().phase)

            f.service.sync(background = false)
            val full = owner.requests.last() as com.amwolfstein.sistrum.library.scan.ForegroundScanRequest.FullSync
            f.service.cancel()
            assertFalse(f.service.currentSnapshot().busy)
            f.service.syncAdmitted(background = false, admission = full.admission)
            f.service.waitForSync()
            assertEquals(0, f.files.scansPerformed.get())
            assertEquals(LibraryPhase.Cancelled, f.service.currentSnapshot().phase)
        }

    @Test
    fun D_LIB_06_relink_cancel_before_request_consumed_releases_busy() =
        runBlocking {
            val owner = FakeForegroundScanOwner()
            val f = fixture(foregroundOwner = owner)
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            f.service.addFolder("/Music")
            val add = owner.requests.single() as com.amwolfstein.sistrum.library.scan.ForegroundScanRequest.AddFolder
            f.service.addFolderAdmitted(add.locator, add.admission)
            f.service.waitForSync()

            val folder = state().folders.single()
            val call = async(Dispatchers.Default) { runCatching { f.service.restoreAccess(folder, "/Music") } }
            withTimeout(10_000) { while (owner.requests.size < 2) delay(5) }
            val relink =
                owner.requests.last() as com.amwolfstein.sistrum.library.scan.ForegroundScanRequest.RestoreAccess
            val scans = f.files.scansPerformed.get()
            f.service.cancel()
            assertFalse(f.service.currentSnapshot().busy)
            f.service.restoreAccessAdmitted(relink.folder, relink.locator, relink.admission)
            assertTrue("a cancelled relink must not report success", withTimeout(10_000) { call.await() }.isFailure)
            f.service.waitForSync()
            assertEquals(scans, f.files.scansPerformed.get())
            assertFalse(f.service.currentSnapshot().busy)
            assertEquals(LibraryPhase.Cancelled, f.service.currentSnapshot().phase)
        }

    @Test
    fun D_LIB_06_cancel_after_scan_start_before_the_body_still_releases_busy() =
        runBlocking {
            val paused = PausedDispatcher()
            val f = fixture(scanDispatcher = paused)
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            f.service.addFolder("/Music")
            // The job was started, but its body is still queued. Cancelling now
            // must release Busy through completion, not rely on the body running.
            assertTrue(f.service.currentSnapshot().busy)
            f.service.cancel()
            // Cancellation is delivered through the queued dispatcher before the
            // scan body can execute.
            paused.runAll()
            eventually { !f.service.currentSnapshot().busy }
            assertEquals(LibraryPhase.Cancelled, f.service.currentSnapshot().phase)
            assertEquals(0, f.files.scansPerformed.get())
        }

    @Test
    fun D_LIB_08_per_file_failure_does_not_abort_the_folder() =
        runBlocking {
            val f = fixture()
            for (music in listOf("/One", "/Two")) {
                f.files.set(music, listOf(scanFile("$music/one.mp3")))
                f.service.addFolder(music)
                f.service.waitForSync()
            }
            val calls = f.extractor.calls.get()
            f.service.sync()
            f.service.waitForSync()
            assertEquals(calls + 2, f.extractor.calls.get())
            assertEquals(1, state().metadataVersion)

            f.files.set(
                "/One",
                listOf(scanFile("/One/one.mp3", size = 2, mtime = 2), scanFile("/One/new.mp3")),
            )
            f.extractor.failing.add("/One/one.mp3")
            f.service.sync()
            f.service.waitForSync()
            assertEquals(3, state().trackCount)
            val tracks = repository.tracks(root = "/One")
            assertEquals(1L, tracks.first { it.track.path == "/One/one.mp3" }.track.fileSize)
            assertEquals(f.service.currentSnapshot().toString(), 1, f.service.currentSnapshot().failed)
        }

    @Test
    fun D_LIB_08_artwork_failure_keeps_metadata_and_reports() =
        runBlocking {
            val f = fixture()
            f.extractor.withArtwork.add("/Music/one.mp3")
            f.artwork.failSaves = true
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            f.service.addFolder("/Music")
            f.service.waitForSync()
            assertEquals(1, state().trackCount)
            assertEquals(f.service.currentSnapshot().toString(), 1, f.service.currentSnapshot().failed)
            assertEquals(
                "",
                repository
                    .tracks(root = "/Music")
                    .single()
                    .track.artworkKey,
            )
        }

    @Test
    fun D_LIB_08_database_failure_for_one_file_does_not_abort_the_folder() =
        runBlocking {
            exec(
                "INSERT INTO artists (id,name,sort_name,normalization_key,created_at,updated_at) " +
                    "VALUES ('taken','Taken','Taken','conflict','2026-01-01','2026-01-01')",
            )
            val f = fixture()
            f.extractor.rawArtists["/Music/a.mp3"] = "Conflict"
            f.extractor.rawArtists["/Music/b.mp3"] = "Fine"
            f.files.set(
                "/Music",
                listOf(scanFile("/Music/a.mp3"), scanFile("/Music/b.mp3"), scanFile("/Music/changed.mp3")),
            )
            f.service.addFolder("/Music")
            f.service.waitForSync()
            assertEquals(2, state().trackCount)
            assertEquals(1, f.service.currentSnapshot().failed)
        }

    @Test
    fun D_LIB_08_local_artist_image_failure_does_not_abort_imported_tracks() =
        runBlocking {
            val f = fixture()
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3")), images = listOf("/Music"))
            f.files.artistImageFailures.add("/Music")
            f.service.addFolder("/Music")
            f.service.waitForSync()
            assertEquals(1, state().trackCount)
            assertEquals(1, f.service.currentSnapshot().failed)
        }

    @Test
    fun D_LIB_09_unavailable_folder_deletes_nothing_and_does_not_advance_the_schema() =
        runBlocking {
            val f = fixture()
            val music = "/Music"
            f.files.set(music, listOf(scanFile("$music/one.mp3")))
            f.service.addFolder(music)
            f.service.waitForSync()
            val before = state()

            f.files.fail(music)
            f.service.sync()
            f.service.waitForSync()
            val after = state()
            assertEquals(1, after.trackCount)
            assertEquals(before.metadataVersion, after.metadataVersion)
            assertEquals(f.service.currentSnapshot().toString(), 1, f.service.currentSnapshot().failed)
            assertEquals(LibraryPhase.Complete, f.service.currentSnapshot().phase)
        }

    @Test
    fun D_LIB_09_one_unavailable_folder_does_not_block_the_other() =
        runBlocking {
            val f = fixture()
            f.files.set("/One", listOf(scanFile("/One/a.mp3")))
            f.files.set("/Two", listOf(scanFile("/Two/b.mp3")))
            f.service.addFolder("/One")
            f.service.waitForSync()
            f.service.addFolder("/Two")
            f.service.waitForSync()
            f.files.fail("/One")
            f.files.set("/Two", listOf(scanFile("/Two/b.mp3"), scanFile("/Two/c.mp3")))
            f.service.sync()
            f.service.waitForSync()
            assertEquals(3, state().trackCount)
            assertEquals(1, f.service.currentSnapshot().failed)
            assertEquals(LibraryPhase.Complete, f.service.currentSnapshot().phase)
        }

    @Test
    fun D_LIB_09_unreadable_directory_returning_an_empty_cursor_never_deletes_or_advances() =
        runBlocking {
            val f = fixture()
            val music = "/Music"
            f.files.set(music, listOf(scanFile("$music/Album/one.mp3")))
            f.service.addFolder(music)
            f.service.waitForSync()
            assertEquals(1, state().trackCount)
            val before = state()

            // The provider can no longer prove the directory is empty: the only
            // signal left is an empty cursor, which the stock SAF provider also
            // returns when listFiles() fails.
            f.files.unverifiedEmpty.add("$music/Album")
            f.files.set(music, emptyList())
            f.service.sync()
            f.service.waitForSync()

            assertEquals(1, state().trackCount)
            assertEquals(before.metadataVersion, state().metadataVersion)
            assertEquals(1, f.service.currentSnapshot().failed)
            assertTrue(
                f.service
                    .currentSnapshot()
                    .issues
                    .single()
                    .message
                    .contains("could not be verified"),
            )

            // The same ambiguity at the selected root (for example an ejected USB
            // volume) must preserve the whole library.
            f.files.unverifiedEmpty.clear()
            f.files.unverifiedEmpty.add(music)
            f.service.sync()
            f.service.waitForSync()
            assertEquals(1, state().trackCount)
            assertEquals(before.metadataVersion, state().metadataVersion)
            assertEquals(1, f.service.currentSnapshot().failed)
        }

    @Test
    fun D_LIB_09_moved_song_imports_and_only_ambiguous_old_album_deletion_is_withheld() =
        runBlocking {
            val deleted = Collections.synchronizedList(mutableListOf<Set<String>>())
            val f = fixture(onTracksDeleted = { deleted.add(it) })
            val music = "/Music"
            f.files.set(
                music,
                listOf(scanFile("$music/Old/one.mp3"), scanFile("$music/Gone/two.mp3")),
            )
            f.service.addFolder(music)
            f.service.waitForSync()
            assertEquals(2, state().trackCount)
            val oldID = repository.trackID("$music/Old/one.mp3")!!
            val goneID = repository.trackID("$music/Gone/two.mp3")!!
            val before = state()

            // The last song moved from Old to New. Old is now an ambiguous empty
            // listing; New and the rest of the root are verified and must update.
            f.files.set(music, listOf(scanFile("$music/New/one.mp3")))
            f.files.unverifiedEmpty.add("$music/Old")
            f.service.sync()
            f.service.waitForSync()

            assertEquals(oldID, repository.trackID("$music/Old/one.mp3"))
            assertNull(repository.trackID("$music/Gone/two.mp3"))
            val newID = repository.trackID("$music/New/one.mp3")
            assertNotEquals(oldID, newID)
            assertEquals(setOf(goneID), deleted.single())
            assertEquals(2, state().trackCount)
            // The ambiguity may hide a deletion, so the schema version stays put.
            assertEquals(before.metadataVersion, state().metadataVersion)
            assertEquals(1, f.service.currentSnapshot().failed)
        }

    @Test
    fun D_LIB_09_unverified_empty_directory_without_tracks_is_harmless() =
        runBlocking {
            val f = fixture()
            val music = "/Music"
            f.files.set(music, listOf(scanFile("$music/one.mp3")))
            f.service.addFolder(music)
            f.service.waitForSync()

            // A genuinely empty album folder the provider cannot distinguish from
            // a failed listing must not fail the library when it holds no tracks.
            f.files.set(music, listOf(scanFile("$music/one.mp3")))
            f.files.unverifiedEmpty.add("$music/Empty Album")
            f.service.sync()
            f.service.waitForSync()
            assertEquals(1, state().trackCount)
            assertEquals(0, f.service.currentSnapshot().failed)
            assertEquals(LibraryPhase.Complete, f.service.currentSnapshot().phase)
        }

    @Test
    fun D_LIB_09_partially_listable_folder_is_discarded_without_deleting_tracks() =
        runBlocking {
            val f = fixture()
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            f.service.addFolder("/Music")
            f.service.waitForSync()
            f.files.partialFailures.add("/Music")
            f.service.sync()
            f.service.waitForSync()
            assertEquals(1, state().trackCount)
            assertEquals(1, f.service.currentSnapshot().failed)
            assertTrue(
                f.service
                    .currentSnapshot()
                    .issues
                    .single()
                    .message
                    .contains("Denied"),
            )
        }

    @Test
    fun D_LIB_11_resplit_does_not_reread_files() =
        runBlocking {
            val f = fixture()
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            f.service.addFolder("/Music")
            f.service.waitForSync()
            f.service.sync()
            f.service.waitForSync()
            val calls = f.extractor.calls.get()
            assertEquals(1, intQuery("SELECT count(*) FROM track_artists"))

            val settings = state().settings.copy(artists = listOf("|"))
            f.service.saveSettings(settings)
            assertTrue(f.service.currentSnapshot().pendingResync)
            f.service.sync()
            f.service.waitForSync()

            assertEquals(calls, f.extractor.calls.get())
            assertEquals(2, intQuery("SELECT count(*) FROM track_artists"))
            assertFalse(f.service.currentSnapshot().pendingResync)
        }

    @Test
    fun D_LIB_12_settings_and_relationship_rebuild_are_one_transaction() =
        runBlocking {
            val f = fixture()
            f.extractor.rawArtists["/Music/one.mp3"] = "A|B"
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            f.service.addFolder("/Music")
            f.service.waitForSync()
            exec(
                "INSERT INTO artists (id,name,sort_name,normalization_key,created_at,updated_at) " +
                    "VALUES ('conflict-a','Conflicting','Conflicting','a','2026-01-01','2026-01-01')",
            )

            try {
                f.service.saveSettings(LibrarySettings(interval = "manual", artists = listOf("|")))
                fail("The conflicting normalization key must roll the settings save back")
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
            }
            val afterFailure = state()
            assertEquals("1h", afterFailure.settings.interval)
            assertEquals(1, intQuery("SELECT count(*) FROM track_artists WHERE artist_id != 'conflict-a'"))

            exec("DELETE FROM artists WHERE id = 'conflict-a'")
            f.service.saveSettings(LibrarySettings(interval = "manual", artists = listOf("|")))
            assertEquals("manual", state().settings.interval)
            assertEquals(2, intQuery("SELECT count(*) FROM track_artists"))
            assertTrue(f.service.currentSnapshot().pendingResync)
        }

    @Test
    fun D_LIB_13_committed_folder_deletion_prunes_the_playback_queue_and_rewrites_the_saved_session() =
        runBlocking {
            val deleted = Collections.synchronizedSet(mutableSetOf<String>())
            val f = fixture(onTracksDeleted = { ids -> deleted += ids })
            val music = "/Music"
            val files = listOf("a", "b", "c", "d").map { scanFile("$music/$it.mp3") }
            f.files.set(music, files)
            f.service.addFolder(music)
            f.service.waitForSync()

            val ids =
                listOf("a", "b", "c", "d").map { name ->
                    repository.trackID("$music/$name.mp3") ?: error("missing track $name")
                }
            assertEquals(4, ids.toSet().size)
            val queue = PlaybackQueue()
            queue.play(PlaybackRequest(ids, 0))
            val saved =
                PlaybackSession(
                    queue = queue.snapshot(),
                    positionMs = 5_000L,
                    trackId = queue.snapshot().currentTrackId,
                )
            assertEquals(saved, decodePlaybackSession(encodePlaybackSession(saved)))

            f.files.set(music, listOf(files[0], files[2], files[3]))
            f.service.sync()
            f.service.waitForSync()
            assertEquals(setOf(ids[1]), deleted)

            val available = repository.availablePlaybackTrackIDs(queue.snapshot().originalTrackIds)
            assertEquals(QueueTransition.Unchanged, queue.retainAvailable(available))
            assertEquals(listOf(ids[0], ids[2], ids[3]), queue.snapshot().activeTrackIds)
            assertEquals(ids[0], queue.snapshot().currentTrackId)
            assertEquals(ids[2], queue.peekNext())
            val rewritten =
                decodePlaybackSession(
                    encodePlaybackSession(PlaybackSession(queue = queue.snapshot(), trackId = queue.snapshot().currentTrackId)),
                )
            assertEquals(listOf(ids[0], ids[2], ids[3]), rewritten.queue.activeTrackIds)
            assertEquals(ids[0], rewritten.trackId)

            val folder = repository.folders().first()
            deleted.clear()
            f.service.removeFolder(folder)
            assertEquals(ids.filterNot { it == ids[1] }.toSet(), deleted.toSet())
            assertEquals(QueueTransition.Stop, queue.retainAvailable(emptySet()))
            assertEquals(emptyList<String>(), queue.snapshot().activeTrackIds)
            val empty =
                decodePlaybackSession(
                    encodePlaybackSession(PlaybackSession(queue = queue.snapshot(), trackId = queue.snapshot().currentTrackId)),
                )
            assertTrue(empty.queue.activeTrackIds.isEmpty())
            assertNull(empty.trackId)
        }

    @Test
    fun D_LIB_14_favorites_notify_only_favorite_listeners_and_survive_rescans() =
        runBlocking {
            val callback = Collections.synchronizedList(mutableListOf<FavoriteChange>())
            val f = fixture(onFavoriteChanged = { callback.add(it) })
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            f.service.addFolder("/Music")
            f.service.waitForSync()
            assertTrue(callback.isEmpty())
            val id =
                repository
                    .tracks(root = "/Music")
                    .single()
                    .track.id
            val received = Collections.synchronizedList(mutableListOf<FavoriteChange>())
            val collector =
                launch {
                    withTimeout(10_000) {
                        f.service.favoriteChanges().collect {
                            received.add(it)
                            if (received.size == 4) throw kotlinx.coroutines.CancellationException("done")
                        }
                    }
                }
            eventually { f.service.favoriteSubscriberCount > 0 }
            val extractions = f.extractor.calls.get()
            val snapshotBefore = f.service.currentSnapshot()

            assertTrue(f.service.toggleFavorite(id))
            assertEquals(snapshotBefore.revision, f.service.currentSnapshot().revision)
            assertFalse(f.service.toggleFavorite(id))
            assertTrue(f.service.updateFavorite(id, setTo = true))
            assertTrue(f.service.updateFavorite(id, setTo = true))
            eventually { received.size == 4 }
            collector.cancel()

            val expected = listOf(true, false, true, true).map { FavoriteChange(id, it) }
            assertEquals(expected, received.toList())
            assertEquals(expected, callback.toList())
            assertTrue(intQuery("SELECT is_favorite FROM tracks WHERE id = '$id'") == 1)
            assertEquals(extractions, f.extractor.calls.get())

            try {
                f.service.toggleFavorite("missing")
                fail("A missing track must fail")
            } catch (expectedError: LibraryException) {
                assertEquals(LibraryError.MissingTrack, expectedError.error)
            }
            assertEquals(4, callback.size)

            exec("UPDATE tracks SET play_count = 7 WHERE id = '$id'")
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3", size = 2, mtime = 2)))
            f.service.sync()
            f.service.waitForSync()
            assertEquals(1, intQuery("SELECT is_favorite FROM tracks WHERE id = '$id'"))
            assertEquals(7, intQuery("SELECT play_count FROM tracks WHERE id = '$id'"))
            assertEquals(id, repository.trackID("/Music/one.mp3"))
        }

    @Test
    fun D_LIB_01_parent_replaces_child_and_duplicates_fail() =
        runBlocking {
            val f = fixture()
            val file = scanFile("/Music/A/one.mp3")
            f.files.set("/Music/A", listOf(file))
            f.service.addFolder("/Music/A")
            f.service.waitForSync()

            f.files.set("/Music", listOf(file))
            f.service.addFolder("/Music")
            f.service.waitForSync()
            val folders = state().folders.map { it.path }
            assertEquals(listOf("/Music"), folders)
            assertEquals(1, state().trackCount)

            try {
                f.service.addFolder("/Music/A")
                fail("A covered root must fail")
            } catch (expected: LibraryException) {
                assertEquals(LibraryError.CoveredFolder, expected.error)
            }
            try {
                f.service.addFolder("/Music")
                fail("A duplicate root must fail")
            } catch (expected: LibraryException) {
                assertEquals(LibraryError.DuplicateFolder, expected.error)
            }
            assertEquals(1, state().trackCount)
        }

    @Test
    fun G_04_stable_identity_duplicate_and_rename_reconciliation() =
        runBlocking {
            val f = fixture()
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            f.service.addFolder("/Music")
            f.service.waitForSync()
            val id = repository.trackID("/Music/one.mp3")
            assertEquals(Md5LibraryIdentity.id("/Music/one.mp3"), id)
            assertTrue(f.service.toggleFavorite(id!!))

            f.service.sync()
            f.service.waitForSync()
            assertEquals(id, repository.trackID("/Music/one.mp3"))

            f.files.set("/Music", listOf(scanFile("/Music/two.mp3")))
            f.service.sync()
            f.service.waitForSync()
            assertNull(repository.trackID("/Music/one.mp3"))
            val renamed = repository.trackID("/Music/two.mp3")
            assertNotEquals(id, renamed)
            // Identity is the path, exactly like the pinned desktop. A rename is a
            // new track and the old row's user data is removed with the old row.
            assertEquals(0, intQuery("SELECT is_favorite FROM tracks WHERE id = '$renamed'"))
        }

    @Test
    fun G_08_delimiter_split_and_all_relationship_tables_rebuild() =
        runBlocking {
            val f = fixture()
            f.extractor.rawArtists["/Music/one.mp3"] = "A|B"
            f.extractor.rawAlbumArtists["/Music/one.mp3"] = "AA|AB"
            f.extractor.rawGenres["/Music/one.mp3"] = "Rock|Pop"
            f.extractor.rawComposers["/Music/one.mp3"] = "C1|C2"
            f.extractor.albumTitles["/Music/one.mp3"] = "Album"
            f.files.set("/Music", listOf(scanFile("/Music/one.mp3")))
            f.service.addFolder("/Music")
            f.service.waitForSync()
            f.service.sync()
            f.service.waitForSync()
            assertEquals(1, intQuery("SELECT count(*) FROM track_artists"))
            assertEquals(1, intQuery("SELECT count(*) FROM track_genres"))
            val calls = f.extractor.calls.get()

            val settings =
                state().settings.copy(
                    artists = listOf("|"),
                    albumArtists = listOf("|"),
                    genres = listOf("|"),
                    composers = listOf("|"),
                )
            f.service.saveSettings(settings)
            f.service.sync()
            f.service.waitForSync()

            assertEquals(calls, f.extractor.calls.get())
            assertEquals(2, intQuery("SELECT count(*) FROM track_artists"))
            assertEquals(2, intQuery("SELECT count(*) FROM album_artists"))
            assertEquals(2, intQuery("SELECT count(*) FROM track_genres"))
            assertEquals(2, intQuery("SELECT count(*) FROM track_composers"))
            assertEquals(4, intQuery("SELECT count(*) FROM artists"))
        }

    @Test
    fun G_20_remove_folder_notifies_only_its_tracks_and_cleans_artwork() =
        runBlocking {
            val deleted = Collections.synchronizedList(mutableListOf<Set<String>>())
            val f = fixture(onTracksDeleted = { deleted.add(it) })
            f.extractor.albumTitles["/One/a.mp3"] = "Only Album"
            f.extractor.rawAlbumArtists["/One/a.mp3"] = "Album Only Artist"
            f.files.set("/One", listOf(scanFile("/One/a.mp3")))
            f.files.set("/Two", listOf(scanFile("/Two/b.mp3")))
            f.service.addFolder("/One")
            f.service.waitForSync()
            f.service.addFolder("/Two")
            f.service.waitForSync()
            val one = repository.trackID("/One/a.mp3")!!
            val two = repository.trackID("/Two/b.mp3")!!
            val folder = state().folders.first { it.path == "/One" }
            val cleanups = f.artwork.cleanups.get()
            // The album-only credit is not used by any track_artists row. Its local
            // artwork key becomes an orphan only after the album row is deleted.
            exec("UPDATE artists SET artwork_key_local = 'orphan-art' WHERE name = 'Album Only Artist'")
            assertEquals(1, intQuery("SELECT count(*) FROM album_artists"))
            assertTrue(repository.artworkKeys().contains("orphan-art"))

            f.service.removeFolder(WatchedFolder(folder.id, folder.path))
            assertEquals(setOf(one), deleted.single())
            assertNull(repository.trackID("/One/a.mp3"))
            assertEquals(two, repository.trackID("/Two/b.mp3"))
            assertEquals(cleanups + 1, f.artwork.cleanups.get())
            assertEquals(1, state().trackCount)
            assertEquals(0, intQuery("SELECT count(*) FROM artists WHERE name = 'Album Only Artist'"))
            assertFalse(repository.artworkKeys().contains("orphan-art"))
            assertEquals(0, intQuery("SELECT count(*) FROM albums WHERE title = 'Only Album'"))
        }

    @Test
    fun D_LIB_27_a_scan_read_cannot_publish_after_a_metadata_edit_commits() =
        runBlocking {
            val gate = GatedExtractor()
            val f = fixture(extractor = gate)
            val music = "/Music/Edit"
            val path = "$music/one.mp3"
            f.files.set(music, listOf(scanFile(path, size = 1, mtime = 1)))
            f.service.addFolder(music)
            f.service.waitForSync()
            val id = repository.trackID(path)!!
            assertEquals("Song", repository.playbackTracks(listOf(id)).single().title)

            // A rescan starts and reads the old tags, then waits before publishing.
            f.files.set(music, listOf(scanFile(path, size = 2, mtime = 2)))
            gate.blockNext = true
            val scanning = launch { f.service.sync() }
            withTimeout(5_000) { gate.entered.await() }

            // The editor commit lands while the scan result is still waiting.
            val edit =
                MetadataEditService(
                    repository = repository,
                    files = f.files,
                    artwork =
                        com.amwolfstein.sistrum.library.metadata
                            .DiskArtworkCache(File(root, "edit-artwork")),
                    writer = StaticEditWriter("Edited title"),
                    registry = editRegistry,
                )
            edit.saveMetadata(
                id,
                com.amwolfstein.sistrum.domain
                    .MetadataUpdate()
                    .apply { title = "Edited title" },
            )

            gate.release.complete(Unit)
            scanning.join()
            assertEquals(
                "the older scan read must not replace the committed edit",
                "Edited title",
                repository.playbackTracks(listOf(id)).single().title,
            )
        }

    @Test
    fun G_20_missing_files_are_removed_but_unavailable_folders_are_kept() =
        runBlocking {
            val f = fixture()
            val music = "/Music"
            f.files.set(music, listOf(scanFile("$music/one.mp3")))
            f.service.addFolder(music)
            f.service.waitForSync()
            val id = repository.trackID("$music/one.mp3")!!
            f.service.updateFavorite(id, true)
            exec("UPDATE tracks SET play_count = 8 WHERE id = '$id'")
            val before = state()

            f.files.fail(music)
            f.service.sync()
            f.service.waitForSync()
            assertEquals(1, state().trackCount)
            assertEquals(before.metadataVersion, state().metadataVersion)
            assertEquals(8, intQuery("SELECT play_count FROM tracks WHERE id = '$id'"))
            assertEquals(1, intQuery("SELECT is_favorite FROM tracks WHERE id = '$id'"))

            f.files.recover(music)
            val folder = state().folders.single()
            f.service.restoreAccess(WatchedFolder(folder.id, folder.path), "$music/")
            f.service.waitForSync()
            assertEquals(id, repository.trackID("$music/one.mp3"))
            assertEquals(1, intQuery("SELECT is_favorite FROM tracks WHERE id = '$id'"))

            try {
                f.service.restoreAccess(WatchedFolder(folder.id, folder.path), "/Other")
                fail("A moved root must not silently remap path identities")
            } catch (expected: LibraryException) {
                assertEquals(LibraryError.UnavailableFolder, expected.error)
            }

            f.files.set(music, emptyList())
            f.service.sync()
            f.service.waitForSync()
            assertEquals(0, state().trackCount)
        }

    private class GatedExtractor : FakeExtractor() {
        @Volatile var blockNext = false
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        override suspend fun extract(file: com.amwolfstein.sistrum.library.metadata.ScanFile): MetadataRead {
            val value = super.extract(file)
            if (blockNext) {
                blockNext = false
                entered.complete(Unit)
                release.await()
            }
            return value
        }
    }

    private class StaticEditWriter(
        private val title: String,
    ) : MetadataWriter {
        override suspend fun read(
            folder: AccessibleFolder,
            path: String,
        ): MetadataRead =
            MetadataRead(
                track =
                    Track(
                        path = path,
                        title = title,
                        rawArtistNames = "Artist A|Artist B",
                        fileSize = 2,
                        mtime = 2,
                        format = path.substringAfterLast('.', ""),
                    ),
                album = Album(title = ""),
            )

        override suspend fun write(
            folder: AccessibleFolder,
            path: String,
            fields: MetadataUpdate,
            baseline: MetadataUpdate?,
        ): MetadataWriteStamp = MetadataWriteStamp("scan-edit", 2)
    }
}
