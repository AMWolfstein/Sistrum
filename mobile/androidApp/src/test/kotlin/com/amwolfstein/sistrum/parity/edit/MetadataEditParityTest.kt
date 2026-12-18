package com.amwolfstein.sistrum.parity.edit

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.MetadataEditError
import com.amwolfstein.sistrum.domain.MetadataEditException
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.MetadataUpdate
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.domain.TrackImport
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.metadata.ExportTarget
import com.amwolfstein.sistrum.library.metadata.MetadataEditService
import com.amwolfstein.sistrum.library.metadata.MetadataEditTransaction
import com.amwolfstein.sistrum.library.metadata.MetadataPlayback
import com.amwolfstein.sistrum.library.metadata.MetadataRestoreFailure
import com.amwolfstein.sistrum.library.metadata.MetadataSaveFailure
import com.amwolfstein.sistrum.library.metadata.MetadataWriter
import com.amwolfstein.sistrum.library.metadata.NativeTagLib
import com.amwolfstein.sistrum.library.metadata.TagLibMetadataExtractor
import com.amwolfstein.sistrum.library.metadata.TagLibMetadataWriter
import com.amwolfstein.sistrum.library.scan.AccessibleFolder
import com.amwolfstein.sistrum.library.scan.DocumentHandle
import com.amwolfstein.sistrum.library.scan.FolderScan
import com.amwolfstein.sistrum.library.scan.LibraryFiles
import com.amwolfstein.sistrum.library.scan.SafFolderFiles
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.parity.support.TestReference
import com.amwolfstein.sistrum.parity.support.repoRoot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MetadataEditParityTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var repository: LocalLibraryRepository
    private lateinit var files: TestFiles
    private lateinit var writer: TagLibMetadataWriter
    private lateinit var cache: DiskArtworkCache

    @Before
    fun setUp() =
        runBlocking {
            root = File(System.getProperty("java.io.tmpdir"), "sistrum-metadata-${System.nanoTime()}").apply { mkdirs() }
            storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false)
            storage.start()
            repository = LocalLibraryRepository(storage.database)
            files = TestFiles()
            writer = TagLibMetadataWriter(files, MetadataEditTransaction(files, File(root, "metadata-edits")))
            cache = DiskArtworkCache(File(root, "artwork"))
        }

    @After
    fun tearDown() {
        storage.close()
        root.deleteRecursively()
    }

    @Test
    fun D_LIB_22_D_LIB_23_round_trip_keeps_unedited_tags_and_clears_date_aliases() =
        runBlocking {
            NativeTagLib.ensureLoaded()
            val directory = File(root, "roundtrip").apply { mkdirs() }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            for (ext in WRITABLE_FORMATS + "dff") {
                val target = File(directory, "sample.$ext")
                fixture("sample.$ext").copyTo(target)
                val seeded =
                    NativeTagLib.nativeWrite(
                        target.path.encodeToByteArray(),
                        NativeTagLib.fileType(target.path),
                        arrayOf(
                            "COPYRIGHT".encodeToByteArray(),
                            "COMMENT".encodeToByteArray(),
                            "CUSTOMTAG".encodeToByteArray(),
                            "DATE".encodeToByteArray(),
                            "RELEASEDATE".encodeToByteArray(),
                            "ORIGINALDATE".encodeToByteArray(),
                        ),
                        arrayOf(
                            "Keep copyright".encodeToByteArray(),
                            "Keep comment".encodeToByteArray(),
                            "Keep custom".encodeToByteArray(),
                            "2001".encodeToByteArray(),
                            "2002".encodeToByteArray(),
                            "1970".encodeToByteArray(),
                        ),
                        null,
                        null,
                        false,
                    )
                assertTrue("seed $ext", seeded)
                val before = writer.read(folder, target.path)
                var fields = MetadataUpdate(before)
                fields.title = "Edited title 🎵"
                fields.artist = "Artist A; Artist B"
                fields.albumArtist = "Album Artist"
                fields.albumTitle = "Edited album"
                fields.genre = "Jazz"
                fields.composer = "Composer"
                fields.releaseDate = "2024-02-29"
                fields.originalDate = "1998-05"
                fields.trackNumber = 3
                fields.totalTracks = 12
                fields.discNumber = 1
                fields.totalDiscs = 2
                fields.bpm = 123
                fields.label = "Label"
                fields.isrc = "ISRC123"
                fields.lyrics = "[00:01.00]Updated lyrics"
                val originalBytes = target.readBytes()
                try {
                    writer.write(folder, target.path, fields)
                } catch (error: MetadataEditException) {
                    assertEquals("DFF without an ID3 chunk is not writable", MetadataEditError.UnsupportedWrite, error.error)
                    assertEquals("unsupported write leaves original bytes", ext, "dff")
                    assertArrayEquals(originalBytes, target.readBytes())
                    continue
                }
                val after = writer.read(folder, target.path)
                assertEquals("$ext values", fields.copy(artwork = null, removeArtwork = false), MetadataUpdate(after))
                val oldTags = before.track.otherMetadata
                val newTags = after.track.otherMetadata
                for (key in listOf("COPYRIGHT", "COMMENT", "CUSTOMTAG")) {
                    assertTrue("$ext keeps $key", newTags.contains("\"$key\""))
                    assertTrue("$ext keeps $key value", newTags.contains(oldTags.substringAfter("\"$key\"").substringBefore("],")))
                }
                fields.releaseDate = ""
                fields.originalDate = ""
                fields.lyrics = ""
                writer.write(folder, target.path, fields)
                val cleared = writer.read(folder, target.path)
                assertEquals("$ext release clear", "", cleared.track.releaseDate)
                assertEquals("$ext original clear", "", cleared.track.originalDate)
                assertEquals("$ext lyrics clear", "", cleared.lyrics)
            }
            assertFalse(directory.listFiles().orEmpty().any { it.name.startsWith(".sistrum-metadata-") })
        }

    @Test
    fun D_LIB_22_a_title_only_edit_keeps_raw_multi_value_tags(): Unit =
        runBlocking {
            val directory = File(root, "partial").apply { mkdirs() }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            val target = File(directory, "multi.flac").apply { fixture("multi.flac").copyTo(this) }
            val before = writer.read(folder, target.path)
            val beforeTags =
                kotlinx.serialization.json.Json
                    .parseToJsonElement(before.track.otherMetadata)
                    .jsonObject["ARTIST"]
                    ?.jsonArray
                    ?.map { it.jsonPrimitive.content }
            val fields = MetadataUpdate(before).apply { title = "Only the title" }
            writer.write(folder, target.path, fields)
            val after = writer.read(folder, target.path)
            val afterTags =
                kotlinx.serialization.json.Json
                    .parseToJsonElement(after.track.otherMetadata)
                    .jsonObject["ARTIST"]
                    ?.jsonArray
                    ?.map { it.jsonPrimitive.content }
            assertEquals(beforeTags, afterTags)
            assertEquals(before.track.rawArtistNames, after.track.rawArtistNames)

            val artistEdit = MetadataUpdate(after).apply { artist = "Solo Artist" }
            writer.write(folder, target.path, artistEdit)
            assertEquals("Solo Artist", writer.read(folder, target.path).track.rawArtistNames)
        }

    @Test
    fun D_LIB_24_artwork_preserves_replaces_removes_and_failures_leave_original_bytes() =
        runBlocking {
            val directory = File(root, "artwork").apply { mkdirs() }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            val cover = File(directory, "cover.mp3").apply { fixture("cover.mp3").copyTo(this) }
            val other = File(directory, "multi.flac").apply { fixture("multi.flac").copyTo(this) }
            val coverBefore = writer.read(folder, cover.path)
            val image = assertNotNull(coverBefore.artwork).let { coverBefore.artwork!! }
            var retained = MetadataUpdate(coverBefore)
            retained.title = "Cover retained"
            writer.write(folder, cover.path, retained)
            assertArrayEquals(image, writer.read(folder, cover.path).artwork)

            var replacement = MetadataUpdate(writer.read(folder, other.path))
            replacement.artwork = image
            writer.write(folder, other.path, replacement)
            assertArrayEquals(image, writer.read(folder, other.path).artwork)

            val bytes = cover.readBytes()
            var invalid = MetadataUpdate(writer.read(folder, cover.path))
            invalid.artwork = "invalid image".toByteArray()
            assertThrows(MetadataEditException::class.java) { runBlocking { writer.write(folder, cover.path, invalid) } }
            assertArrayEquals(bytes, cover.readBytes())

            invalid = MetadataUpdate(writer.read(folder, cover.path))
            invalid.releaseDate = "2023-02-29"
            assertThrows(MetadataEditException::class.java) { runBlocking { writer.write(folder, cover.path, invalid) } }
            assertArrayEquals(bytes, cover.readBytes())

            invalid = MetadataUpdate(writer.read(folder, cover.path))
            invalid.removeArtwork = true
            writer.write(folder, cover.path, invalid)
            assertNull(writer.read(folder, cover.path).artwork)
        }

    @Test
    fun D_LIB_25_D_LIB_26_D_LIB_27_D_SRC_10_D_NTV_05_save_reconciles_relationships_search_lyrics_and_retries_after_database_failure() =
        runBlocking {
            val directory = File(root, "library").apply { mkdirs() }
            val target = File(directory, "sample.flac").apply { fixture("sample.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            repository.addFolder(WatchedFolder("folder", directory.path), byteArrayOf(1, 2))
            val before = writer.read(folder, target.path)
            val imported = LibraryPolicy.build(before, LibrarySettings(), Md5LibraryIdentity::id)
            repository.persist(imported)
            val id = imported.track.id
            storage.database.openHelper.writableDatabase.execSQL(
                "UPDATE tracks SET is_favorite=1, play_count=9, created_at='original' WHERE id=?",
                arrayOf(id),
            )
            val oldAlbums = repository.allAlbums().map { it.id }.toSet()
            val playback = RecordingPlayback()
            val service = MetadataEditService(repository, files, cache, writer, playback)

            val fields = MetadataUpdate(service.metadataForEditing(id))
            fields.title = "UniqueEditedTitle"
            fields.albumTitle = "New album"
            fields.artist = "New artist"
            fields.albumArtist = "New album artist"
            fields.lyrics = ""
            fields.releaseDate = "2024-06"
            fields.originalDate = "1998"
            service.saveMetadata(id, fields)

            val track = repository.playbackTracks(listOf(id)).single()
            assertEquals("UniqueEditedTitle", track.title)
            assertEquals("2024-06", track.releaseDate)
            assertEquals("1998", track.originalDate)
            assertEquals(listOf("New artist"), track.artists.map { it.name })
            assertTrue(track.isFavorite)
            assertEquals(9, track.playCount)
            assertNull(repository.lyrics(id).embedded)
            assertTrue(repository.allAlbums().none { it.id in oldAlbums })
            assertTrue(
                repository
                    .searchHits(
                        com.amwolfstein.sistrum.library.search
                            .SearchQuery("UniqueEditedTitle"),
                    ).any { it.id == id },
            )
            val created =
                storage.database.openHelper.readableDatabase
                    .query(
                        "SELECT created_at FROM tracks WHERE id=?",
                        arrayOf(id),
                    ).use {
                        it.moveToFirst()
                        it.getString(0)
                    }
            assertEquals("original", created)
            assertEquals(1, playback.prepared)
            assertEquals(1, playback.finished)
            assertEquals("a normal save refreshes through finishMetadataEdit", 0, playback.refreshed)

            // A database failure after the file commit is a refresh failure; the file holds the edit.
            val retry = MetadataUpdate(service.metadataForEditing(id))
            retry.title = "Committed file"
            storage.database.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER reject_edit BEFORE UPDATE ON tracks BEGIN SELECT RAISE(ABORT,'fixture failure'); END;",
            )
            val failure = assertThrows(MetadataSaveFailure::class.java) { runBlocking { service.saveMetadata(id, retry) } }
            assertEquals(MetadataSaveFailure.Stage.Refresh, failure.stage)
            assertEquals("Committed file", service.metadataForEditing(id).track.title)
            assertFalse("Committed file" == repository.playbackTracks(listOf(id)).single().title)
            storage.database.openHelper.writableDatabase
                .execSQL("DROP TRIGGER reject_edit")
            service.saveMetadata(id, retry)
            assertEquals("Committed file", repository.playbackTracks(listOf(id)).single().title)
            assertEquals("the database retry refreshes playback without rewriting", 1, playback.refreshed)
        }

    @Test
    fun D_LIB_25_concurrent_saves_are_rejected_and_writer_failure_restores_playback() =
        runBlocking {
            val directory = File(root, "concurrent").apply { mkdirs() }
            val target = File(directory, "sample.flac").apply { fixture("sample.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            repository.addFolder(WatchedFolder("folder", directory.path), byteArrayOf(1, 2))
            val before = writer.read(folder, target.path)
            val imported = LibraryPolicy.build(before, LibrarySettings(), Md5LibraryIdentity::id)
            repository.persist(imported)
            val id = imported.track.id
            val held = HeldWriter(writer)
            val playback = RecordingPlayback()
            val service = MetadataEditService(repository, files, cache, held, playback)
            val fields = MetadataUpdate(service.metadataForEditing(id))
            val save = async { service.saveMetadata(id, fields) }
            withTimeout(5_000) { held.entered.await() }
            val busy = runCatching { service.saveMetadata(id, fields) }.exceptionOrNull()
            assertTrue(busy is LibraryException && busy.error == LibraryError.Busy)
            held.release.complete(Unit)
            save.await()
            assertEquals(1, playback.prepared)
            assertEquals(1, playback.finished)

            val failing =
                object : MetadataWriter {
                    override suspend fun read(
                        folder: AccessibleFolder,
                        path: String,
                    ) = writer.read(folder, path)

                    override suspend fun write(
                        folder: AccessibleFolder,
                        path: String,
                        fields: MetadataUpdate,
                        baseline: MetadataUpdate?,
                    ): com.amwolfstein.sistrum.library.metadata.MetadataWriteStamp =
                        throw MetadataEditException(MetadataEditError.UnsupportedWrite)
                }
            val restorePlayback = RecordingPlayback()
            val failingService = MetadataEditService(repository, files, cache, failing, restorePlayback)
            assertThrows(MetadataSaveFailure::class.java) {
                runBlocking { failingService.saveMetadata(id, fields) }
            }
            assertEquals(1, restorePlayback.prepared)
            assertEquals(1, restorePlayback.finished)
        }

    @Test
    fun D_LIB_22_D_LIB_24_D_11_D_17_saf_write_goes_through_a_real_documents_provider_and_restores_on_failure() =
        runBlocking {
            val directory = File(root, "saf").apply { mkdirs() }
            val target = File(directory, "Song.flac").apply { fixture("sample.flac").copyTo(this) }
            val provider = Robolectric.buildContentProvider(WritableDocumentsProvider::class.java).create(AUTHORITY).get()
            provider.file = target
            val context = RuntimeEnvironment.getApplication()
            val tree = android.net.Uri.parse("content://$AUTHORITY/tree/root")
            runCatching {
                val shadow = org.robolectric.Shadows.shadowOf(context.contentResolver)
                val method =
                    shadow.javaClass.getDeclaredMethod(
                        "takePersistableUriPermission",
                        Uri::class.java,
                        Int::class.javaPrimitiveType,
                    )
                method.isAccessible = true
                method.invoke(
                    shadow,
                    tree,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            val saf =
                SafFolderFiles(
                    context,
                    primaryRoot = "/storage/emulated/0",
                    temporaryDirectory = File(root, "cache").apply { mkdirs() },
                    requirePersistedGrant = false,
                )
            val folder = AccessibleFolder("folder", directory.path, tree.toString().encodeToByteArray())
            val safWriter =
                TagLibMetadataWriter(
                    saf,
                    MetadataEditTransaction(saf, File(root, "saf-edits")),
                    TagLibMetadataExtractor(),
                )
            val resolved = saf.audioFile(folder, target.path)
            assertNotNull("fileUri=${saf.fileUri(folder, target.path)}", resolved)
            val fields = MetadataUpdate(safWriter.read(folder, target.path))
            fields.title = "SAF edited title"
            val original = target.readBytes()
            safWriter.write(folder, target.path, fields)
            assertEquals("SAF edited title", safWriter.read(folder, target.path).track.title)
            assertTrue(target.readBytes() != original)
            val afterSuccess = target.readBytes()

            provider.failWrites = true
            val retry = fields.copy()
            retry.title = "SAF failed title"
            assertThrows(Exception::class.java) {
                runBlocking { safWriter.write(folder, target.path, retry) }
            }
            assertArrayEquals(afterSuccess, target.readBytes())
        }

    @Test
    fun D_LIB_27_D_SRC_10_an_edit_epoch_blocks_an_older_scan_read() =
        runBlocking {
            val path = File(root, "epoch-track.flac").path
            val registry =
                com.amwolfstein.sistrum.library.metadata
                    .MetadataEditRegistry()
            val epoch = registry.beginRead(path)
            registry.startEdit(path)
            try {
                assertNull(registry.publish(path, epoch) { "published" })
            } finally {
                registry.finishEdit(path)
            }
            assertNull(registry.publish(path, epoch) { "published" })
            assertEquals(
                "published",
                registry.publish(path, registry.beginRead(path)) { "published" },
            )
        }

    @Test
    fun D_LIB_27_registry_evicts_idle_epochs_without_letting_a_stale_read_publish() =
        runBlocking {
            val registry =
                com.amwolfstein.sistrum.library.metadata
                    .MetadataEditRegistry(maxEntries = 2)
            val a = File(root, "evict-a.flac").path
            val staleRead = registry.beginRead(a)
            registry.startEdit(a)
            registry.finishEdit(a)
            // The active read keeps /a from being evicted while the bound is exceeded.
            for (path in listOf("evict-b.flac", "evict-c.flac", "evict-d.flac").map { File(root, it).path }) {
                registry.startEdit(path)
                registry.finishEdit(path)
            }
            assertNull(registry.publish(a, staleRead) { "stale" })
            // After the stale read ends, the next edit can evict it safely; a fresh read publishes.
            val e = File(root, "evict-e.flac").path
            registry.startEdit(e)
            registry.finishEdit(e)
            val freshRead = registry.beginRead(a)
            assertEquals("fresh", registry.publish(a, freshRead) { "fresh" })
        }

    @Test
    fun D_LIB_27_the_scan_check_and_publish_are_one_critical_section() =
        runBlocking {
            val registry =
                com.amwolfstein.sistrum.library.metadata
                    .MetadataEditRegistry()
            val path = File(root, "epoch-lock-track.flac").path
            val epoch = registry.beginRead(path)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val publishing =
                async {
                    registry.publish(path, epoch) {
                        entered.complete(Unit)
                        release.await()
                    }
                }
            try {
                withTimeout(5_000) { entered.await() }
                // Start the edit immediately so it is suspended on the registry lock before the assertion.
                val editing = async(start = CoroutineStart.UNDISPATCHED) { registry.startEdit(path) }
                try {
                    // The edit cannot slip between the scan's epoch check and its database write.
                    assertFalse(editing.isCompleted)
                    release.complete(Unit)
                    publishing.await()
                    editing.await()
                } finally {
                    release.complete(Unit)
                }
            } finally {
                registry.finishEdit(path)
            }
            Unit
        }

    @Test
    fun D_LIB_24_D_LIB_25_recovery_only_restores_a_proven_torn_write_and_reports_a_conflict() =
        runBlocking {
            val directory = File(root, "recovery-conflict").apply { mkdirs() }
            val target = File(directory, "sample.flac").apply { fixture("sample.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            val partial = PartialFiles()
            val journalRoot = File(root, "conflict-journal")
            val transaction = MetadataEditTransaction(partial, journalRoot)
            val partialWriter = TagLibMetadataWriter(partial, transaction, TagLibMetadataExtractor())
            val before = target.readBytes()
            val fields = MetadataUpdate(partialWriter.read(folder, target.path)).apply { title = "Torn write" }
            assertThrows(MetadataRestoreFailure::class.java) {
                runBlocking { partialWriter.write(folder, target.path, fields) }
            }
            val journal = journalRoot.listFiles().orEmpty().single { it.name.endsWith(".json") }
            val backup = journalRoot.listFiles().orEmpty().single { it.name.endsWith(".backup") }
            // The user restored a valid newer copy under the same name before the app restarted.
            val newer = fixture("multi.flac").readBytes()
            target.writeBytes(newer)
            partial.failWrites = false
            val problems = transaction.recover()
            assertTrue(problems.isNotEmpty())
            assertTrue(transaction.recoveryProblems.value.any { it.path == target.path })
            assertArrayEquals("a newer file is never overwritten", newer, target.readBytes())
            assertTrue("the backup is kept", backup.isFile)
            assertTrue("the journal is kept", journal.isFile)
            assertThrows(MetadataEditException::class.java) {
                runBlocking { partialWriter.write(folder, target.path, fields) }
            }.also { assertEquals(MetadataEditError.RecoveryConflict, it.error) }
            assertArrayEquals(newer, target.readBytes())
        }

    @Test
    fun D_LIB_24_recovery_restores_an_empty_or_original_prefix_and_verifies_the_backup() =
        runBlocking {
            suspend fun failedWrite(name: String): Triple<File, MetadataEditTransaction, ByteArray> {
                val directory = File(root, name).apply { mkdirs() }
                val target = File(directory, "sample.flac").apply { fixture("sample.flac").copyTo(this) }
                val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
                val partial = PartialFiles()
                val journalRoot = File(root, "$name-journal")
                val transaction = MetadataEditTransaction(partial, journalRoot)
                val writer = TagLibMetadataWriter(partial, transaction, TagLibMetadataExtractor())
                val before = target.readBytes()
                val fields = MetadataUpdate(writer.read(folder, target.path)).apply { title = "Interrupted $name" }
                assertThrows(MetadataRestoreFailure::class.java) {
                    runBlocking { writer.write(folder, target.path, fields) }
                }
                partial.failWrites = false
                return Triple(target, transaction, before)
            }

            val (emptyTarget, emptyTransaction, emptyBefore) = failedWrite("empty-torn")
            emptyTarget.writeBytes(ByteArray(0))
            assertTrue(emptyTransaction.recover().isEmpty())
            assertArrayEquals("an empty target is our torn write", emptyBefore, emptyTarget.readBytes())

            val (prefixTarget, prefixTransaction, prefixBefore) = failedWrite("original-prefix")
            prefixTarget.writeBytes(prefixBefore.copyOf(64))
            assertTrue(prefixTransaction.recover().isEmpty())
            assertArrayEquals("a prefix of the original backup is our torn restore", prefixBefore, prefixTarget.readBytes())

            val (corruptTarget, corruptTransaction, _) = failedWrite("corrupt-backup")
            val corruptBackup =
                File(root, "corrupt-backup-journal")
                    .listFiles()
                    .orEmpty()
                    .single { it.name.endsWith(".backup") }
            corruptBackup.writeBytes(byteArrayOf(1, 2, 3))
            val tornBytes = corruptTarget.readBytes()
            assertTrue(corruptTransaction.recover().isNotEmpty())
            assertArrayEquals("a corrupt backup never authorizes a write", tornBytes, corruptTarget.readBytes())
            assertTrue(corruptBackup.isFile)
        }

    @Test
    fun D_LIB_24_a_failed_probe_never_writes_but_a_recovered_probe_can_retry() =
        runBlocking {
            val directory = File(root, "probe").apply { mkdirs() }
            val target = File(directory, "sample.flac").apply { fixture("sample.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            val partial = PartialFiles()
            val journalRoot = File(root, "probe-journal")
            val writer =
                TagLibMetadataWriter(
                    partial,
                    MetadataEditTransaction(partial, journalRoot),
                    TagLibMetadataExtractor(),
                )
            val before = target.readBytes()
            val fields = MetadataUpdate(writer.read(folder, target.path)).apply { title = "Probe failed" }
            assertThrows(MetadataRestoreFailure::class.java) {
                runBlocking { writer.write(folder, target.path, fields) }
            }
            partial.failWrites = false
            val torn = target.readBytes()
            val hiding = HidingFiles()
            val hiddenTransaction = MetadataEditTransaction(hiding, journalRoot)
            hiding.hidden = true
            assertTrue(hiddenTransaction.recover().isNotEmpty())
            assertArrayEquals("a failed probe leaves the target alone", torn, target.readBytes())
            assertTrue(journalRoot.listFiles().orEmpty().any { it.name.endsWith(".backup") })
            hiding.hidden = false
            assertTrue(hiddenTransaction.recover().isEmpty())
            assertArrayEquals(before, target.readBytes())
        }

    @Test
    fun D_LIB_24_staging_cleanup_and_space_checks_leave_no_large_orphans() =
        runBlocking {
            val directory = File(root, "staging").apply { mkdirs() }
            val target = File(directory, "sample.flac").apply { fixture("sample.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            val noSpaceRoot = File(root, "no-space-journal")
            val noSpace = MetadataEditTransaction(TestFiles(), noSpaceRoot, availableSpace = { 0L })
            val noSpaceWriter = TagLibMetadataWriter(TestFiles(), noSpace, TagLibMetadataExtractor())
            val fields = MetadataUpdate(noSpaceWriter.read(folder, target.path)).apply { title = "No space" }
            val error =
                assertThrows(MetadataEditException::class.java) {
                    runBlocking { noSpaceWriter.write(folder, target.path, fields) }
                }
            assertEquals(MetadataEditError.InsufficientSpace, error.error)
            assertFalse(noSpaceRoot.listFiles().orEmpty().any { !it.name.endsWith(".json") })

            val failingReadRoot = File(root, "failing-read-journal")
            val failingRead = MetadataEditTransaction(FailingReadFiles(), failingReadRoot)
            val failingWriter = TagLibMetadataWriter(FailingReadFiles(), failingRead, TagLibMetadataExtractor())
            assertThrows(Exception::class.java) {
                runBlocking { failingWriter.write(folder, target.path, fields) }
            }
            assertFalse(failingReadRoot.listFiles().orEmpty().any { !it.name.endsWith(".json") })

            val orphanRoot = File(root, "orphan-journal").apply { mkdirs() }
            File(orphanRoot, "orphan.backup").writeBytes(ByteArray(8))
            File(orphanRoot, "orphan.flac").writeBytes(ByteArray(8))
            File(orphanRoot, "orphan.json.tmp").writeBytes(ByteArray(8))
            assertTrue(MetadataEditTransaction(TestFiles(), orphanRoot).recover().isEmpty())
            assertFalse(orphanRoot.listFiles().orEmpty().any { it.name != "" })
        }

    @Test
    fun D_LIB_24_a_conflicted_document_blocks_only_itself() =
        runBlocking {
            val directory = File(root, "per-document").apply { mkdirs() }
            val first = File(directory, "first.flac").apply { fixture("sample.flac").copyTo(this) }
            val second = File(directory, "second.flac").apply { fixture("multi.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            repository.addFolder(WatchedFolder("folder", directory.path), byteArrayOf(1, 2))
            val firstImport = LibraryPolicy.build(writer.read(folder, first.path), LibrarySettings(), Md5LibraryIdentity::id)
            val secondImport = LibraryPolicy.build(writer.read(folder, second.path), LibrarySettings(), Md5LibraryIdentity::id)
            repository.persist(firstImport)
            repository.persist(secondImport)
            val journalRoot = File(root, "per-document-journal")
            val partial = PartialFiles()
            val partialWriter =
                TagLibMetadataWriter(
                    partial,
                    MetadataEditTransaction(partial, journalRoot),
                    TagLibMetadataExtractor(),
                )
            val failing = MetadataUpdate(partialWriter.read(folder, first.path)).apply { title = "Interrupted" }
            assertThrows(MetadataRestoreFailure::class.java) {
                runBlocking { partialWriter.write(folder, first.path, failing) }
            }
            partial.failWrites = false
            first.writeBytes(fixture("cover.mp3").readBytes())
            val conflictedBytes = first.readBytes()
            val service =
                MetadataEditService(
                    repository,
                    TestFiles(),
                    cache,
                    TagLibMetadataWriter(TestFiles(), MetadataEditTransaction(TestFiles(), journalRoot)),
                )
            // Opening another document runs startup recovery but is not blocked by the conflict.
            assertNotNull(service.metadataForEditing(secondImport.track.id))
            val edit = MetadataUpdate(service.metadataForEditing(secondImport.track.id)).apply { title = "Second edit" }
            service.saveMetadata(secondImport.track.id, edit)
            assertEquals("Second edit", repository.playbackTracks(listOf(secondImport.track.id)).single().title)
            assertThrows(MetadataEditException::class.java) {
                runBlocking { service.metadataForEditing(firstImport.track.id) }
            }.also { assertEquals(MetadataEditError.RecoveryConflict, it.error) }
            assertArrayEquals(conflictedBytes, first.readBytes())
        }

    @Test
    fun D_LIB_25_a_failed_save_releases_the_lock_for_the_next_attempt() =
        runBlocking {
            val directory = File(root, "lock-release").apply { mkdirs() }
            val target = File(directory, "sample.flac").apply { fixture("sample.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            val watched = WatchedFolder("folder", directory.path)
            repository.addFolder(watched, byteArrayOf(1, 2))
            val imported = LibraryPolicy.build(writer.read(folder, target.path), LibrarySettings(), Md5LibraryIdentity::id)
            repository.persist(imported)
            val id = imported.track.id
            val service = MetadataEditService(repository, files, cache, writer)
            val fields = MetadataUpdate(service.metadataForEditing(id)).apply { title = "After lock failure" }
            repository.removeFolder(watched)
            assertThrows(LibraryException::class.java) {
                runBlocking { service.saveMetadata(id, fields) }
            }
            repository.addFolder(watched, byteArrayOf(1, 2))
            val restored = LibraryPolicy.build(writer.read(folder, target.path), LibrarySettings(), Md5LibraryIdentity::id)
            repository.persist(restored)
            service.saveMetadata(id, fields)
            assertEquals("After lock failure", repository.playbackTracks(listOf(id)).single().title)
        }

    @Test
    fun D_LIB_22_an_edit_only_writes_fields_changed_since_the_editor_loaded() =
        runBlocking {
            val directory = File(root, "stale-fields").apply { mkdirs() }
            val target = File(directory, "sample.flac").apply { fixture("sample.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            repository.addFolder(WatchedFolder("folder", directory.path), byteArrayOf(1, 2))
            val imported = LibraryPolicy.build(writer.read(folder, target.path), LibrarySettings(), Md5LibraryIdentity::id)
            repository.persist(imported)
            val id = imported.track.id
            val service = MetadataEditService(repository, files, cache, writer)
            val baseline = MetadataUpdate(service.metadataForEditing(id))
            val draft = baseline.copy().apply { title = "Only my title" }
            // Another app changes the artist while the editor is open.
            val external = MetadataUpdate(writer.read(folder, target.path)).apply { artist = "External Artist" }
            writer.write(folder, target.path, external)
            service.saveMetadata(id, draft, baseline)
            val after = writer.read(folder, target.path)
            assertEquals("Only my title", after.track.title)
            assertEquals("External Artist", after.track.rawArtistNames)
            assertEquals(
                "External Artist",
                repository
                    .playbackTracks(listOf(id))
                    .single()
                    .artists
                    .single()
                    .name,
            )
        }

    @Test
    fun D_LIB_24_removing_the_only_album_cover_clears_inherited_track_keys() =
        runBlocking {
            val directory = File(root, "album-inherited").apply { mkdirs() }
            val first = File(directory, "first.mp3").apply { fixture("cover.mp3").copyTo(this) }
            val second = File(directory, "second.flac").apply { fixture("multi.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            repository.addFolder(WatchedFolder("folder", directory.path), byteArrayOf(1, 2))
            val firstMetadata = writer.read(folder, first.path)
            val key = cache.save(firstMetadata.artwork!!)
            firstMetadata.track.artworkKey = key
            firstMetadata.album.artworkKey = key
            val firstImport = LibraryPolicy.build(firstMetadata, LibrarySettings(), Md5LibraryIdentity::id)
            repository.persist(firstImport)
            val secondImport = LibraryPolicy.build(writer.read(folder, second.path), LibrarySettings(), Md5LibraryIdentity::id)
            repository.persist(secondImport)
            val firstId = firstImport.track.id
            val secondId = secondImport.track.id
            val albumId = firstImport.track.albumID!!
            assertEquals(key, repository.trackArtworkKey(secondId))

            val service = MetadataEditService(repository, files, cache, writer)
            val removal = MetadataUpdate(service.metadataForEditing(firstId)).apply { removeArtwork = true }
            service.saveMetadata(firstId, removal)
            assertNull(repository.trackArtworkKey(firstId))
            assertNull("an inherited cover must not survive", repository.trackArtworkKey(secondId))
            assertTrue((repository.albumArtworkKey(albumId) ?: "").isEmpty())
        }

    @Test
    fun D_LIB_24_album_artwork_can_move_to_another_tracks_own_cover() =
        runBlocking {
            val directory = File(root, "album-replacement").apply { mkdirs() }
            val first = File(directory, "first.mp3").apply { fixture("cover.mp3").copyTo(this) }
            val second = File(directory, "second.flac").apply { fixture("multi.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            repository.addFolder(WatchedFolder("folder", directory.path), byteArrayOf(1, 2))
            val firstMetadata = writer.read(folder, first.path)
            val firstKey = cache.save(firstMetadata.artwork!!)
            firstMetadata.track.artworkKey = firstKey
            firstMetadata.album.artworkKey = firstKey
            val firstImport = LibraryPolicy.build(firstMetadata, LibrarySettings(), Md5LibraryIdentity::id)
            repository.persist(firstImport)
            val secondMetadata = writer.read(folder, second.path)
            val secondKey =
                cache.save(
                    java.io
                        .ByteArrayOutputStream()
                        .also { output ->
                            android.graphics.Bitmap
                                .createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
                                .compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, output)
                        }.toByteArray(),
                )
            secondMetadata.track.artworkKey = secondKey
            secondMetadata.album.artworkKey = secondKey
            val secondImport = LibraryPolicy.build(secondMetadata, LibrarySettings(), Md5LibraryIdentity::id)
            repository.persist(secondImport)
            val albumId = secondImport.track.albumID!!
            assertEquals(secondKey, repository.albumArtworkKey(albumId))

            val service = MetadataEditService(repository, files, cache, writer)
            val removal = MetadataUpdate(service.metadataForEditing(firstImport.track.id)).apply { removeArtwork = true }
            service.saveMetadata(firstImport.track.id, removal)
            assertEquals("the independent cover replaces the removed one", secondKey, repository.albumArtworkKey(albumId))
            assertEquals(secondKey, repository.trackArtworkKey(secondImport.track.id))
        }

    @Test
    fun D_LIB_24_removing_an_inherited_cover_does_not_clear_the_album() =
        runBlocking {
            val directory = File(root, "album-inherited-remove").apply { mkdirs() }
            val first = File(directory, "first.mp3").apply { fixture("cover.mp3").copyTo(this) }
            val second = File(directory, "second.flac").apply { fixture("multi.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            repository.addFolder(WatchedFolder("folder", directory.path), byteArrayOf(1, 2))
            val firstMetadata = writer.read(folder, first.path)
            val key = cache.save(firstMetadata.artwork!!)
            firstMetadata.track.artworkKey = key
            firstMetadata.album.artworkKey = key
            val firstImport = LibraryPolicy.build(firstMetadata, LibrarySettings(), Md5LibraryIdentity::id)
            repository.persist(firstImport)
            val secondImport = LibraryPolicy.build(writer.read(folder, second.path), LibrarySettings(), Md5LibraryIdentity::id)
            repository.persist(secondImport)
            val albumId = firstImport.track.albumID!!
            val secondKey = repository.trackArtworkKey(secondImport.track.id)
            assertEquals(key, secondKey)

            val service = MetadataEditService(repository, files, cache, writer)
            val removal = MetadataUpdate(service.metadataForEditing(secondImport.track.id)).apply { removeArtwork = true }
            service.saveMetadata(secondImport.track.id, removal)
            assertEquals("an inherited cover is not this track's own artwork", key, repository.albumArtworkKey(albumId))
            assertEquals(key, repository.trackArtworkKey(secondImport.track.id))
        }

    @Test
    fun D_LIB_24_D_LIB_27_removing_the_only_album_cover_clears_album_artwork() =
        runBlocking {
            val directory = File(root, "album-art").apply { mkdirs() }
            val target = File(directory, "cover.mp3").apply { fixture("cover.mp3").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            repository.addFolder(WatchedFolder("folder", directory.path), byteArrayOf(1, 2))
            val metadata = writer.read(folder, target.path)
            val coverKey = cache.save(metadata.artwork!!)
            metadata.track.artworkKey = coverKey
            metadata.album.artworkKey = coverKey
            val imported = LibraryPolicy.build(metadata, LibrarySettings(), Md5LibraryIdentity::id)
            repository.persist(imported)
            val id = imported.track.id
            val albumId = imported.track.albumID!!
            assertTrue((repository.albumArtworkKey(albumId) ?: "").isNotEmpty())

            val service = MetadataEditService(repository, files, cache, writer)
            val fields = MetadataUpdate(service.metadataForEditing(id)).apply { removeArtwork = true }
            service.saveMetadata(id, fields)
            assertNull(repository.trackArtworkKey(id))
            assertTrue((repository.albumArtworkKey(albumId) ?: "").isEmpty())
            assertNull(service.originalArtwork(id))
        }

    @Test
    fun D_LIB_26_retry_after_database_failure_does_not_rewrite_the_file() =
        runBlocking {
            val directory = File(root, "retry-no-write").apply { mkdirs() }
            val target = File(directory, "sample.flac").apply { fixture("sample.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            repository.addFolder(WatchedFolder("folder", directory.path), byteArrayOf(1, 2))
            val imported = LibraryPolicy.build(writer.read(folder, target.path), LibrarySettings(), Md5LibraryIdentity::id)
            repository.persist(imported)
            val id = imported.track.id
            val service = MetadataEditService(repository, files, cache, writer)
            val fields = MetadataUpdate(service.metadataForEditing(id)).apply { title = "Retry stable" }
            storage.database.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER reject_edit BEFORE UPDATE ON tracks BEGIN SELECT RAISE(ABORT,'fixture failure'); END;",
            )
            assertThrows(MetadataSaveFailure::class.java) { runBlocking { service.saveMetadata(id, fields) } }
            val savedBytes = target.readBytes()
            val savedModified = target.lastModified()
            storage.database.openHelper.writableDatabase
                .execSQL("DROP TRIGGER reject_edit")
            service.saveMetadata(id, fields)
            assertArrayEquals(savedBytes, target.readBytes())
            assertEquals(savedModified, target.lastModified())
            assertEquals("Retry stable", repository.playbackTracks(listOf(id)).single().title)
        }

    @Test
    fun D_LIB_24_D_LIB_25_partial_replace_keeps_a_journal_and_recovers_the_original() =
        runBlocking {
            val directory = File(root, "partial-replace").apply { mkdirs() }
            val target = File(directory, "sample.flac").apply { fixture("sample.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            val partial = PartialFiles()
            val journalRoot = File(root, "partial-journal")
            val transaction = MetadataEditTransaction(partial, journalRoot)
            val partialWriter = TagLibMetadataWriter(partial, transaction, TagLibMetadataExtractor())
            val before = target.readBytes()
            val fields = MetadataUpdate(partialWriter.read(folder, target.path)).apply { title = "Partial write" }
            assertThrows(MetadataRestoreFailure::class.java) {
                runBlocking { partialWriter.write(folder, target.path, fields) }
            }
            assertTrue(journalRoot.listFiles().orEmpty().any { it.name.endsWith(".json") })
            partial.failWrites = false
            assertTrue(transaction.recover().isEmpty())
            assertArrayEquals(before, target.readBytes())
            assertTrue(journalRoot.listFiles().orEmpty().none { it.name.endsWith(".json") })
        }

    @Test
    fun D_TST_03_metadata_edit_reference_inventory_and_port_suites_cover_the_desktop_cases() {
        val root = repoRoot()
        val original = TestReference.text("AirmedyTests/MetadataEditTests.swift")
        val desktopCases =
            Regex("""func (test[A-Za-z0-9_]+)\(""")
                .findAll(original)
                .map { it.groupValues[1] }
                .toList()
        assertEquals("the pinned desktop reference keeps its eleven cases", 11, desktopCases.size)
        assertEquals(
            setOf(
                "testDatesAndNumbersValidateWithoutYearField",
                "testRoundTripFormatsRetainsUneditedTagsAndClearsDateAliases",
                "testArtworkPreservationReplacementAndFailedWritesLeaveOriginalBytes",
                "testSaveUpdatesRelationshipsSearchAndClearsLyricsPreservingUserData",
                "testDatabaseFailureReportsCommittedFileAndRetryReconciles",
                "testConcurrentSaveIsRejectedAndWriterFailureRestoresPlayback",
                "testPlaybackRestoresStatesAndClampsPositionToUpdatedDuration",
                "testNewPlaybackSelectionWinsAndEditedPreloadStaysClosed",
                "testNativeDecoderReopensFileAfterMetadataReplacement",
                "testFormLoadsRawTagsAndRejectsInvalidInputWithoutWriting",
                "testDismissingLoadErrorKeepsRetryAvailableUntilLoadSucceeds",
            ),
            desktopCases.toSet(),
        )
        val portDirectory = File(root, "mobile/androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/edit")
        val expectedPorts =
            mapOf(
                "MetadataEditParityTest.kt" to
                    listOf(
                        "D_LIB_21_validation_and_local_editor_numbers_reject_before_any_write",
                        "D_LIB_22_D_LIB_23_round_trip_keeps_unedited_tags_and_clears_date_aliases",
                        "D_LIB_24_artwork_preserves_replaces_removes_and_failures_leave_original_bytes",
                        "D_LIB_25_concurrent_saves_are_rejected_and_writer_failure_restores_playback",
                        "D_LIB_25_D_LIB_26_D_LIB_27_D_SRC_10_D_NTV_05_save_reconciles_relationships_search_lyrics_and_retries_after_database_failure",
                        "D_LIB_26_retry_after_database_failure_does_not_rewrite_the_file",
                    ),
                "MetadataEditViewModelTest.kt" to
                    listOf(
                        "D_LIB_21_form_loads_raw_tags_and_rejects_invalid_input_without_writing",
                        "D_LIB_21_dismissing_a_load_error_keeps_retry_available_until_load_succeeds",
                        "G_26_a_slow_older_artwork_read_cannot_replace_a_newer_choice",
                        "D_LIB_24_the_editor_offers_the_original_copy_and_reopens_after_a_conflict",
                    ),
                "MetadataPlaybackParityTest.kt" to
                    listOf(
                        "D_LIB_28_D_LIB_29_metadata_edit_keeps_the_track_and_reopens_its_decoder",
                        "D_LIB_25_an_edit_waits_for_a_cancelled_preload_to_let_go_of_the_file",
                        "D_LIB_25_D_LIB_28_a_gapless_promotion_during_prepare_leaves_the_file_closed",
                        "D_LIB_28_selecting_the_reserved_track_after_stop_plays_it_after_release",
                    ),
            )
        for ((file, names) in expectedPorts) {
            val source = File(portDirectory, file).readText()
            assertTrue("$file has no tests", source.contains("@Test"))
            for (name in names) assertTrue("$file missing ported test $name", source.contains("fun $name("))
        }
    }

    private class TornEdit(
        val folder: AccessibleFolder,
        val target: File,
        val files: PartialFiles,
        val transaction: MetadataEditTransaction,
        val writer: TagLibMetadataWriter,
        val journalRoot: File,
        val original: ByteArray,
        val fields: MetadataUpdate,
    )

    /** An edit interrupted mid-write; [PartialFiles.failWrites] stays on until the test clears it. */
    private suspend fun tornEdit(name: String): TornEdit {
        val directory = File(root, name).apply { mkdirs() }
        val target = File(directory, "sample.flac").apply { fixture("sample.flac").copyTo(this) }
        val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
        val partial = PartialFiles()
        val journalRoot = File(root, "$name-journal")
        val transaction = MetadataEditTransaction(partial, journalRoot)
        val torn = TagLibMetadataWriter(partial, transaction, TagLibMetadataExtractor())
        val original = target.readBytes()
        val fields = MetadataUpdate(torn.read(folder, target.path)).apply { title = "Torn $name" }
        assertThrows(MetadataRestoreFailure::class.java) {
            runBlocking { torn.write(folder, target.path, fields) }
        }
        return TornEdit(folder, target, partial, transaction, torn, journalRoot, original, fields)
    }

    private fun replaceByRename(
        target: File,
        bytes: ByteArray,
    ) {
        val incoming = File(target.parentFile, "incoming").apply { writeBytes(bytes) }
        assertTrue(incoming.renameTo(target))
    }

    @Test
    fun D_LIB_24_D_LIB_25_a_file_that_takes_over_the_name_mid_recovery_is_never_overwritten() =
        runBlocking {
            val torn = tornEdit("swap-recovery")
            val newer = fixture("multi.flac").readBytes()
            torn.files.failWrites = false
            torn.files.beforeReplace = { replaceByRename(torn.target, newer) }
            torn.transaction.recover()
            assertNull("the swap happened", torn.files.beforeReplace)
            assertArrayEquals(newer, torn.target.readBytes())
            assertKeptForLater(torn)
        }

    @Test
    fun D_LIB_24_D_LIB_25_a_file_moved_away_mid_recovery_keeps_its_backup() =
        runBlocking {
            val torn = tornEdit("moved-recovery")
            torn.files.failWrites = false
            val moved = File(torn.target.parentFile, "moved.flac")
            torn.files.beforeReplace = { assertTrue(torn.target.renameTo(moved)) }
            torn.transaction.recover()
            assertFalse(torn.target.exists())
            assertKeptForLater(torn)
        }

    @Test
    fun D_LIB_24_D_LIB_25_bytes_written_while_recovery_judges_the_file_are_kept() =
        runBlocking {
            val torn = tornEdit("late-write")
            val newer = fixture("multi.flac").readBytes()
            torn.target.writeBytes(ByteArray(0))
            torn.files.failWrites = false
            // The second read is the judgement that follows the digest of the empty file.
            var reads = 0
            torn.files.beforeRead = { if (++reads == 2) torn.target.writeBytes(newer) }
            torn.transaction.recover()
            assertArrayEquals(newer, torn.target.readBytes())
            assertKeptForLater(torn)
        }

    @Test
    fun D_LIB_24_a_file_that_is_still_torn_is_refused_to_every_reader() =
        runBlocking {
            val torn = tornEdit("refused")
            val path = torn.target.path
            val gated =
                com.amwolfstein.sistrum.library.scan
                    .RecoveryGatedFiles(torn.files) { torn.transaction.awaitRecovery(it) }
            repeat(2) {
                assertThrows(MetadataEditException::class.java) { runBlocking { torn.transaction.awaitRecovery(path) } }
            }
            assertThrows(MetadataEditException::class.java) {
                runBlocking { gated.openTrack(torn.folder, path) { fail("analysis opened a torn file") } }
            }
            assertThrows(MetadataEditException::class.java) {
                runBlocking {
                    gated.open(
                        com.amwolfstein.sistrum.library.metadata
                            .ScanFile(path, torn.target.length(), 0L),
                    ) {
                        fail("scan opened a torn file")
                    }
                }
            }
            torn.files.failWrites = false
            gated.openTrack(torn.folder, path) { assertArrayEquals(torn.original, torn.target.readBytes()) }
            assertFalse(torn.transaction.needsRecovery(path))
        }

    @Test
    fun D_LIB_24_a_write_after_the_judgement_is_caught_before_truncating() =
        runBlocking {
            val torn = tornEdit("before-truncate")
            val newer = fixture("multi.flac").readBytes()
            torn.files.failWrites = false
            // Digest, prefix comparison, then the check made under the lock right before truncating.
            var reads = 0
            torn.files.beforeRead = { if (++reads == 3) torn.target.writeBytes(newer) }
            torn.transaction.recover()
            assertEquals(3, reads)
            assertArrayEquals(newer, torn.target.readBytes())
            assertKeptForLater(torn)
        }

    @Test
    fun D_LIB_24_a_write_after_the_save_check_is_caught_before_truncating() =
        runBlocking {
            val directory = File(root, "save-boundary").apply { mkdirs() }
            val target = File(directory, "sample.flac").apply { fixture("sample.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            val files = PartialFiles().apply { failWrites = false }
            val racing =
                TagLibMetadataWriter(
                    files,
                    MetadataEditTransaction(files, File(root, "save-boundary-journal")),
                    TagLibMetadataExtractor(),
                )
            val fields = MetadataUpdate(racing.read(folder, target.path)).apply { title = "Mine" }
            val newer = fixture("multi.flac").readBytes()
            var reads = 0
            files.beforeRead = { if (++reads == 2) target.writeBytes(newer) }
            assertThrows(Exception::class.java) { runBlocking { racing.write(folder, target.path, fields) } }
            assertEquals(2, reads)
            assertArrayEquals(newer, target.readBytes())
        }

    @Test
    fun D_LIB_24_recovery_leaves_a_locked_file_alone_until_it_is_free() =
        runBlocking {
            val torn = tornEdit("locked")
            val partial = torn.target.readBytes()
            torn.files.failWrites = false
            java.io.RandomAccessFile(torn.target, "rw").use { other ->
                other.channel.lock().use {
                    torn.transaction.recover()
                    assertKeptForLater(torn)
                }
            }
            assertArrayEquals(partial, torn.target.readBytes())
            torn.transaction.recover()
            assertArrayEquals(torn.original, torn.target.readBytes())
        }

    @Test
    fun D_LIB_24_a_lock_that_fails_refuses_both_restore_and_save() =
        runBlocking {
            val torn = tornEdit("lock-error")
            val partial = torn.target.readBytes()
            torn.files.failWrites = false
            torn.files.failLocking = true
            torn.transaction.recover()
            assertArrayEquals(partial, torn.target.readBytes())
            assertKeptForLater(torn)
            torn.files.failLocking = false
            torn.transaction.recover()
            assertArrayEquals(torn.original, torn.target.readBytes())

            val directory = File(root, "lock-error-save").apply { mkdirs() }
            val target = File(directory, "sample.flac").apply { fixture("sample.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            val files = PartialFiles().apply { failWrites = false }
            val transaction = MetadataEditTransaction(files, File(root, "lock-error-journal"))
            val writer = TagLibMetadataWriter(files, transaction, TagLibMetadataExtractor())
            val fields = MetadataUpdate(writer.read(folder, target.path)).apply { title = "Mine" }
            val original = target.readBytes()
            files.failLocking = true
            assertThrows(Exception::class.java) { runBlocking { writer.write(folder, target.path, fields) } }
            assertArrayEquals(original, target.readBytes())
            assertFalse("nothing was truncated, so nothing is left to recover", transaction.needsRecovery(target.path))
        }

    private fun assertKeptForLater(torn: TornEdit) {
        assertTrue(torn.transaction.needsRecovery(torn.target.path))
        assertTrue(
            "the original is still backed up",
            torn.journalRoot.walk().any {
                it.isFile && it.length() == torn.original.size.toLong() && it.readBytes().contentEquals(torn.original)
            },
        )
    }

    @Test
    fun D_LIB_24_D_LIB_25_a_file_that_takes_over_the_name_mid_save_is_never_overwritten() =
        runBlocking {
            val directory = File(root, "swap-save").apply { mkdirs() }
            val target = File(directory, "sample.flac").apply { fixture("sample.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            val files = PartialFiles().apply { failWrites = false }
            val swapping =
                TagLibMetadataWriter(
                    files,
                    MetadataEditTransaction(files, File(root, "swap-save-journal")),
                    TagLibMetadataExtractor(),
                )
            val fields = MetadataUpdate(swapping.read(folder, target.path)).apply { title = "Mine" }
            val newer = fixture("multi.flac").readBytes()
            files.beforeReplace = { replaceByRename(target, newer) }
            assertThrows(Exception::class.java) { runBlocking { swapping.write(folder, target.path, fields) } }
            assertArrayEquals(newer, target.readBytes())
        }

    @Test
    fun D_LIB_25_recovery_waits_for_a_save_in_progress_and_keeps_its_staging() =
        runBlocking {
            val directory = File(root, "exclusive").apply { mkdirs() }
            val target = File(directory, "sample.flac").apply { fixture("sample.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            val transaction = MetadataEditTransaction(files, File(root, "exclusive-journal"))
            val prepared = transaction.prepare(folder, target.path)
            // UNDISPATCHED starts recover until it suspends on the edit mutex held by prepare.
            val recovery = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { transaction.recover() }
            assertFalse(recovery.isCompleted)
            assertTrue(prepared.temporary.isFile)
            prepared.abort()
            assertTrue(withTimeout(5_000) { recovery.await() }.isEmpty())
        }

    @Test
    fun D_LIB_24_a_conflict_is_checked_again_once_the_file_can_be_restored() =
        runBlocking {
            val torn = tornEdit("recheck")
            assertThrows(MetadataEditException::class.java) {
                runBlocking { torn.writer.read(torn.folder, torn.target.path) }
            }
            torn.files.failWrites = false
            torn.writer.read(torn.folder, torn.target.path)
            assertArrayEquals(torn.original, torn.target.readBytes())
        }

    @Test
    fun D_LIB_24_saving_the_original_copy_ends_a_conflict_and_keeps_both_files() =
        runBlocking {
            val torn = tornEdit("way-out")
            val newer = fixture("sample.flac").readBytes() + byteArrayOf(0, 0, 0, 0)
            torn.target.writeBytes(newer)
            torn.files.failWrites = false
            val copy = File(root, "way-out-copy.flac")
            torn.writer.saveOriginalCopy(
                torn.target.path,
                object : ExportTarget {
                    override fun output() = copy.outputStream()

                    override fun input() = copy.inputStream()

                    override fun delete() {
                        copy.delete()
                    }
                },
            )
            assertArrayEquals(torn.original, copy.readBytes())
            assertArrayEquals(newer, torn.target.readBytes())
            assertTrue(
                torn.journalRoot
                    .listFiles()
                    .orEmpty()
                    .isEmpty(),
            )
            assertTrue(
                torn.transaction.recoveryProblems.value
                    .isEmpty(),
            )
            torn.writer.write(torn.folder, torn.target.path, torn.fields)
            assertEquals(
                "Torn way-out",
                torn.writer
                    .read(torn.folder, torn.target.path)
                    .track.title,
            )
        }

    @Test
    fun D_LIB_22_each_half_of_a_paired_tag_is_merged_on_its_own() =
        runBlocking {
            val directory = File(root, "pairs").apply { mkdirs() }
            val target = File(directory, "sample.flac").apply { fixture("sample.flac").copyTo(this) }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            val baseline = MetadataUpdate(writer.read(folder, target.path))
            val external =
                baseline.copy().apply {
                    trackNumber = 7
                    discNumber = 2
                    releaseDate = "2001-02-03"
                }
            writer.write(folder, target.path, external)
            val draft =
                baseline.copy().apply {
                    totalTracks = 20
                    totalDiscs = 4
                    originalDate = "1999"
                }
            writer.write(folder, target.path, draft, baseline)
            val after = MetadataUpdate(writer.read(folder, target.path))
            assertEquals(listOf(7, 20, 2, 4), listOf(after.trackNumber, after.totalTracks, after.discNumber, after.totalDiscs))
            assertEquals("2001-02-03", after.releaseDate)
            assertEquals("1999", after.originalDate)
        }

    @Test
    fun D_LIB_24_removing_one_cover_keeps_an_album_mates_identical_embedded_cover() =
        runBlocking {
            val directory = File(root, "twins").apply { mkdirs() }
            val folder = AccessibleFolder("folder", directory.path, ByteArray(0))
            repository.addFolder(WatchedFolder("folder", directory.path), byteArrayOf(1, 2))
            val imports =
                listOf("first.mp3", "second.mp3").map { name ->
                    val file = File(directory, name).apply { fixture("cover.mp3").copyTo(this) }
                    val metadata = writer.read(folder, file.path)
                    val key = cache.save(metadata.artwork!!)
                    metadata.track.artworkKey = key
                    metadata.album.artworkKey = key
                    LibraryPolicy.build(metadata, LibrarySettings(), Md5LibraryIdentity::id).also { repository.persist(it) }
                }
            val (first, second) = imports.map { it.track.id }
            val albumId = imports[0].track.albumID!!
            val key = repository.trackArtworkKey(second)!!

            val service = MetadataEditService(repository, files, cache, writer)
            val removal = MetadataUpdate(service.metadataForEditing(first)).apply { removeArtwork = true }
            service.saveMetadata(first, removal)
            assertNull(repository.trackArtworkKey(first))
            assertEquals(key, repository.trackArtworkKey(second))
            assertEquals(key, repository.albumArtworkKey(albumId))
        }

    @Test
    fun D_LIB_21_validation_and_local_editor_numbers_reject_before_any_write() {
        val fields = MetadataUpdate()
        for (date in listOf("", "1998", "2024-02", "2024-02-29")) {
            fields.releaseDate = date
            fields.originalDate = "1970-12"
            fields.validate()
        }
        for (date in listOf("0000", "2023-02-29", "2024-13", "24", "2024-1", "2024-01-32", "2024-01-01T12:00:00Z")) {
            fields.releaseDate = date
            assertThrows(MetadataEditException::class.java) { fields.validate() }
        }
        fields.releaseDate = ""
        fields.originalDate = "bad"
        assertThrows(MetadataEditException::class.java) { fields.validate() }
        fields.originalDate = ""
        fields.bpm = -1
        assertThrows(MetadataEditException::class.java) { fields.validate() }
        fields.bpm = 0
        fields.title = "bad\u0000title"
        assertThrows(LibraryException::class.java) { fields.validate() }
    }

    private fun fixture(name: String): File =
        File(repoRoot(), "SistrumTests/LibraryFixtures.bundle/$name").also { assertTrue("$name missing", it.isFile) }

    class WritableDocumentsProvider : ContentProvider() {
        lateinit var file: File

        @Volatile var failWrites = false

        override fun onCreate() = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val columns =
                projection ?: arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                )
            val values: Array<Any?> =
                columns
                    .map { column: String ->
                        when (column) {
                            DocumentsContract.Document.COLUMN_DOCUMENT_ID -> DocumentsContract.getDocumentId(uri) as Any?
                            DocumentsContract.Document.COLUMN_SIZE -> file.length() as Any?
                            DocumentsContract.Document.COLUMN_LAST_MODIFIED -> file.lastModified() as Any?
                            DocumentsContract.Document.COLUMN_MIME_TYPE -> "audio/flac" as Any?
                            else -> null
                        }
                    }.toTypedArray()
            return MatrixCursor(columns).apply { addRow(values) }
        }

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor {
            if (failWrites && mode != "r") throw java.io.FileNotFoundException("write rejected")
            // "rw" must not truncate, as on a real provider.
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
        }

        override fun getType(uri: Uri): String = "audio/flac"

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    private class TestFiles : LibraryFiles {
        override suspend fun select(locator: String) = AccessibleFolder("folder", locator, ByteArray(0))

        override suspend fun scan(folder: AccessibleFolder): FolderScan = error("not used")
    }

    private class HidingFiles(
        private val delegate: LibraryFiles = TestFiles(),
    ) : LibraryFiles by delegate {
        @Volatile var hidden = false

        override suspend fun audioFile(
            folder: AccessibleFolder,
            path: String,
        ): com.amwolfstein.sistrum.library.metadata.ScanFile? = if (hidden) null else delegate.audioFile(folder, path)
    }

    private class FailingReadFiles : LibraryFiles by TestFiles() {
        override suspend fun <T> readStream(
            folder: AccessibleFolder,
            path: String,
            block: (java.io.InputStream) -> T,
        ): T = throw java.io.IOException("read failed")
    }

    private class PartialFiles : LibraryFiles {
        @Volatile var failWrites = true

        /** Runs after the document was judged and before it is overwritten. */
        @Volatile var beforeReplace: (() -> Unit)? = null

        @Volatile var beforeRead: (() -> Unit)? = null

        @Volatile var failLocking = false

        override suspend fun select(locator: String) = AccessibleFolder("folder", locator, ByteArray(0))

        override suspend fun scan(folder: AccessibleFolder): FolderScan = error("not used")

        override suspend fun <T> editInPlace(
            folder: AccessibleFolder,
            path: String,
            block: (DocumentHandle) -> T,
        ): T =
            java.io.RandomAccessFile(path, "rw").use { file ->
                block(
                    object : DocumentHandle(file.channel, file.channel) {
                        override fun tryLock(): java.nio.channels.FileLock? {
                            if (failLocking) throw java.io.IOException("lock refused")
                            return super.tryLock()
                        }

                        override fun input(): java.io.InputStream {
                            beforeRead?.invoke()
                            return super.input()
                        }

                        override fun replace(source: java.io.InputStream) {
                            beforeReplace?.also { beforeReplace = null }?.invoke()
                            if (!failWrites) return super.replace(source)
                            super.replace(source.readNBytes(16).inputStream())
                            throw java.io.IOException("partial write")
                        }
                    },
                )
            }
    }

    private class RecordingPlayback : MetadataPlayback {
        var prepared = 0
        var finished = 0
        var refreshed = 0

        override suspend fun prepareMetadataEdit(trackId: String): Any {
            prepared++
            return trackId
        }

        override suspend fun finishMetadataEdit(
            trackId: String,
            session: Any,
        ) {
            finished++
        }

        override suspend fun refreshMetadataEdit(trackId: String) {
            refreshed++
        }
    }

    private class HeldWriter(
        private val delegate: MetadataWriter,
    ) : MetadataWriter {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        override suspend fun read(
            folder: AccessibleFolder,
            path: String,
        ) = delegate.read(folder, path)

        override suspend fun write(
            folder: AccessibleFolder,
            path: String,
            fields: MetadataUpdate,
            baseline: MetadataUpdate?,
        ): com.amwolfstein.sistrum.library.metadata.MetadataWriteStamp {
            entered.complete(Unit)
            release.await()
            return delegate.write(folder, path, fields, baseline)
        }
    }

    private companion object {
        const val AUTHORITY = "com.android.externalstorage.documents"
        val WRITABLE_FORMATS = listOf("mp3", "flac", "m4a", "wav", "ogg", "opus", "aiff", "aif", "ape", "wv", "dsf")
    }
}
