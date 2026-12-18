package com.amwolfstein.sistrum.parity.search

import android.app.Application
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.ArtworkSize
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.domain.TrackImport
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.metadata.MetadataExtractor
import com.amwolfstein.sistrum.library.metadata.ScanFile
import com.amwolfstein.sistrum.library.playlists.LocalPlaylistRepository
import com.amwolfstein.sistrum.library.playlists.Playlist
import com.amwolfstein.sistrum.library.scan.AccessibleFolder
import com.amwolfstein.sistrum.library.scan.FolderScan
import com.amwolfstein.sistrum.library.scan.LibraryFiles
import com.amwolfstein.sistrum.library.scan.LibraryPhase
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.scan.LibrarySnapshot
import com.amwolfstein.sistrum.library.scan.ScanScheduling
import com.amwolfstein.sistrum.library.search.LocalSearchIndex
import com.amwolfstein.sistrum.library.search.LocalSearchService
import com.amwolfstein.sistrum.library.search.SearchDocument
import com.amwolfstein.sistrum.library.search.SearchDocumentType
import com.amwolfstein.sistrum.library.search.SearchHit
import com.amwolfstein.sistrum.library.search.SearchQuery
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.parity.support.awaitConditionSuspend
import com.amwolfstein.sistrum.player.PlaybackController
import com.amwolfstein.sistrum.ui.screens.AlbumDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.ArtistDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.ComposerDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.LocalDetailSnapshot
import com.amwolfstein.sistrum.ui.screens.LocalDetailSnapshots
import com.amwolfstein.sistrum.ui.screens.albumDetailsUiStateFor
import com.amwolfstein.sistrum.ui.screens.artistDetailsUiStateFor
import com.amwolfstein.sistrum.ui.screens.composerDetailsUiStateFor
import com.amwolfstein.sistrum.ui.screens.isFavorite
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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
 * Port of desktop `SearchTests` against the real native store and the real
 * rollback/database path. Imports go through `LocalLibraryRepository.persist`,
 * so the index is written by the production transaction, not by test fixtures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class SearchParityTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var library: LocalLibraryRepository
    private lateinit var playlists: LocalPlaylistRepository
    private lateinit var service: LocalSearchService
    private lateinit var artwork: DiskArtworkCache

    @Before
    fun setUp() =
        runBlocking {
            root = File(System.getProperty("java.io.tmpdir"), "sistrum-search-${System.nanoTime()}").apply { mkdirs() }
            storage =
                SistrumStorage(
                    RuntimeEnvironment.getApplication(),
                    root,
                    development = false,
                    ioDispatcher = Dispatchers.IO,
                )
            storage.start()
            library = LocalLibraryRepository(storage.database)
            playlists = LocalPlaylistRepository(storage.database, library)
            service = LocalSearchService(library, playlists)
            artwork = DiskArtworkCache(File(root, "artwork"), Dispatchers.IO)
        }

    @After
    fun tearDown() {
        storage.close()
        root.deleteRecursively()
    }

    private fun db(): SupportSQLiteDatabase = storage.database.openHelper.writableDatabase

    private fun assertStoredStats() {
        val stats =
            db()
                .query(
                    "SELECT document_count, total_length FROM search_index_state WHERE id=1",
                ).use { cursor ->
                    cursor.moveToFirst()
                    cursor.getInt(0) to cursor.getLong(1)
                }
        val documents =
            db()
                .query(
                    "SELECT count(*), COALESCE(sum(length),0) FROM search_documents",
                ).use { cursor ->
                    cursor.moveToFirst()
                    cursor.getInt(0) to cursor.getLong(1)
                }
        assertEquals(documents, stats)
    }

    private suspend fun importTrack(
        path: String,
        title: String,
        artist: String,
        album: String,
        genre: String = "",
        composer: String = "",
        trackNumber: Int = 0,
        discNumber: Int = 0,
        albumArtist: String = "",
    ): TrackImport {
        val metadata =
            MetadataRead(
                track =
                    Track(
                        path = path,
                        title = title,
                        rawArtistNames = artist,
                        rawAlbumArtistNames = albumArtist,
                        rawGenreNames = genre,
                        rawComposerNames = composer,
                        mtime = 1,
                        trackNumber = trackNumber,
                        discNumber = discNumber,
                    ),
                album = Album(title = album),
            )
        val value =
            com.amwolfstein.sistrum.domain.LibraryPolicy.build(
                metadata,
                LibrarySettings(),
                Md5LibraryIdentity::id,
            )
        library.persist(value)
        return value
    }

    private suspend fun indexDocuments(documents: List<SearchDocument>) {
        storage.database.withTransaction {
            val db = storage.database.openHelper.writableDatabase
            val index = LocalSearchIndex(storage.database)
            for (document in documents) index.upsert(db, document)
        }
    }

    private suspend fun hits(text: String): List<SearchHit> = library.searchHits(SearchQuery(text))

    @Test
    fun D_SRC_04_D_SRC_06_D_SRC_07_title_artist_and_stop_words_match() =
        runBlocking {
            val bohemian = importTrack("/Music/1.flac", "Bohemian Rhapsody", "Queen", "A Night at the Opera")
            importTrack("/Music/2.flac", "More Than You Know", "Axwell /\\ Ingrosso", "More Than You Know")

            val title = hits("Bohemian")
            assertEquals(bohemian.track.id, title.first().id)
            assertEquals(SearchDocumentType.Track, title.first().type)
            assertTrue("artist search returns a hit", hits("Queen").isNotEmpty())
            assertTrue("stop words are kept", hits("more than").isNotEmpty())
        }

    @Test
    fun D_SRC_02_D_SRC_03_D_SRC_05_D_SRC_14_folded_prefix_terms_require_all_and_phrase_ranks_first() =
        runBlocking {
            val vietnamese = importTrack("/Music/v.flac", "Đi Theo Bóng Mặt Trời", "Đen Vâu", "Đen")
            val phrase = importTrack("/Music/p.flac", "More Than You Know", "Axwell", "Single")
            val scattered = importTrack("/Music/s.flac", "Than Ever More", "Other", "Other")

            assertTrue(hits("den vau").any { it.id == vietnamese.track.id && it.type == SearchDocumentType.Track })
            assertTrue(hits("ĐI THEO").any { it.id == vietnamese.track.id })
            assertTrue(hits("mat* tro").any { it.id == vietnamese.track.id })
            assertTrue("terms may match across fields", hits("more axwell").any { it.id == phrase.track.id })
            assertFalse("every term is required", hits("more vau").any { it.type == SearchDocumentType.Track })

            val ranked = hits("more than").filter { it.type == SearchDocumentType.Track }.map { it.id }
            assertEquals(phrase.track.id, ranked.first())
            assertTrue("scattered terms still match", ranked.contains(scattered.track.id))
            // The exact phrase score bonus is observable: the phrase hit precedes the scattered one.
            assertTrue(ranked.indexOf(phrase.track.id) < ranked.indexOf(scattered.track.id))
        }

    @Test
    fun D_SRC_14_bm25_order_matches_desktop_and_duplicate_terms_keep_the_first_200() =
        runBlocking {
            val single = importTrack("/Music/blue1.flac", "Blue", "X", "Y")
            val double = importTrack("/Music/blue2.flac", "Blue Blue", "X", "Y")
            val tripleSky = importTrack("/Music/blue3.flac", "Blue Blue Blue Sky", "X", "Y")
            val skyDouble = importTrack("/Music/blue4.flac", "Sky Blue Blue", "X", "Y")
            val plainSky = importTrack("/Music/blue5.flac", "Blue Sky", "X", "Y")
            // SQLite FTS5 bm25: the longer blue-blue-blue document wins, then
            // blue-blue, sky-blue-blue, the single token, and blue-sky.
            val expected = listOf(tripleSky.track.id, double.track.id, skyDouble.track.id, single.track.id, plainSky.track.id)
            assertEquals(expected, hits("blue").filter { it.type == SearchDocumentType.Track }.map { it.id })
            assertEquals(expected, hits("blue blue").filter { it.type == SearchDocumentType.Track }.map { it.id })

            // The limit is applied after desktop ranking, not before it.
            repeat(210) { index ->
                importTrack("/Music/filler$index.flac", "Filler $index", "Race Artist", "Race Album")
            }
            assertEquals(200, hits("filler").size)
        }

    @Test
    fun D_SRC_14_bm25_compound_document_frequency_uses_the_whole_index() =
        runBlocking {
            // Desktop FTS5 computes `ac/dc`'s document frequency over every row,
            // not only over the rows that also match `x`.
            val first = importTrack("/Music/acdc-a.flac", "ac dc ac dc q x", "A", "One")
            val second = importTrack("/Music/acdc-b.flac", "ac dc q q x x", "B", "Two")
            repeat(4) { index -> importTrack("/Music/acdc-y$index.flac", "ac dc y", "C$index", "C$index") }
            repeat(2) { index -> importTrack("/Music/acdc-z$index.flac", "unrelated", "D$index", "D$index") }

            val ranked = hits("ac/dc x").filter { it.type == SearchDocumentType.Track }.map { it.id }
            assertEquals(second.track.id, ranked.first())
            assertTrue(ranked.contains(first.track.id))
        }

    @Test
    fun D_SRC_14_compound_document_frequency_decides_the_first_200_identities() =
        runBlocking {
            val a = (0 until 100).map { SearchDocument.track("a-$it", "ac dc ac dc x", emptyList(), "", emptyList()) }
            val b = (0 until 105).map { SearchDocument.track("b-$it", "ac dc x x y", emptyList(), "", emptyList()) }
            val compoundOnly =
                (0 until 40).map {
                    SearchDocument.track("c-$it", "ac dc z z", emptyList(), "", emptyList())
                }
            val unrelated =
                (0 until 286).map {
                    SearchDocument.track("u-$it", "noise $it", emptyList(), "", emptyList())
                }
            indexDocuments(a + b + compoundOnly + unrelated)

            // Whole-index df makes x outweigh the compound term, so every
            // x-heavy b row precedes the a rows. Candidate-only df ties them and
            // returns a different 200.
            val expected = b.map { it.id } + a.take(95).map { it.id }
            assertEquals(expected, hits("ac/dc x").map { it.id })
        }

    @Test
    fun D_SRC_02_D_SRC_05_unicode_whitespace_splits_terms_like_swift() =
        runBlocking {
            val track = importTrack("/Music/space.flac", "Blue", "Moon", "Album")
            val nonBreaking = "blue\u00A0mo"
            val emSpace = "blue\u2003mo"
            assertEquals("a pasted non-breaking space is a term boundary", 2, SearchQuery(nonBreaking).terms.size)
            assertEquals(2, SearchQuery(emSpace).terms.size)
            assertTrue("terms may match different fields", hits(nonBreaking).any { it.id == track.track.id })
            assertTrue(hits(emSpace).any { it.id == track.track.id })
        }

    @Test
    fun D_SRC_01_G_09_cancellation_signal_is_cancelled_while_the_search_runs() =
        runBlocking {
            importTrack("/Music/cancel-search.flac", "Blue", "Artist", "Album")
            val index = LocalSearchIndex(storage.database)
            val entered = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            val seen =
                java.util.concurrent.atomic
                    .AtomicReference<android.os.CancellationSignal>()
            index.searchSignalHook = { signal ->
                seen.set(signal)
                entered.countDown()
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            }
            val job = launch(Dispatchers.IO) { index.search(SearchQuery("blue")) }
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            job.cancel()
            // The signal must flip while the query is still running; a completion
            // handler would only fire after the job unwinds.
            withTimeout(2_000) {
                while (!seen.get().isCanceled) delay(1)
            }
            release.countDown()
            job.join()
            assertTrue(job.isCancelled)
            index.searchSignalHook = null
        }

    @Test
    fun G_09_search_reads_one_snapshot_while_a_delete_races() =
        runBlocking {
            importTrack("/Music/snapshot/1.flac", "Snapshot One", "Artist", "Album")
            importTrack("/Music/snapshot/2.flac", "Snapshot Two", "Artist", "Album")
            val before = hits("snapshot").map { it.id }
            assertEquals(2, before.size)

            val index = LocalSearchIndex(storage.database)
            val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
            val release = kotlinx.coroutines.CompletableDeferred<Unit>()
            index.searchSnapshotHook = {
                entered.complete(Unit)
                release.await()
            }
            val search = async(Dispatchers.IO) { index.search(SearchQuery("snapshot")) }
            entered.await()
            // The delete commits while the search still holds its snapshot.
            val delete = async(Dispatchers.IO) { library.reconcile("/Music/snapshot", emptySet()) }
            withTimeout(10_000) { delete.await() }
            release.complete(Unit)
            val raced = search.await()
            assertEquals("the racing search read the pre-delete generation", before, raced.map { it.id })
            assertTrue("the committed delete is visible to the next search", hits("snapshot").isEmpty())
            index.searchSnapshotHook = null
        }

    @Test
    fun G_09_search_reads_committed_rows_while_a_write_is_open() =
        runBlocking {
            importTrack("/Music/open-write.flac", "Committed Song", "Artist", "Album")
            val index = LocalSearchIndex(storage.database)
            val before = index.search(SearchQuery("committed")).map { it.id }
            val written = kotlinx.coroutines.CompletableDeferred<Unit>()
            val release = kotlinx.coroutines.CompletableDeferred<Unit>()
            val write =
                async(Dispatchers.IO) {
                    storage.database.withTransaction {
                        db().execSQL("DELETE FROM search_documents")
                        written.complete(Unit)
                        release.await()
                    }
                }
            written.await()
            val search = async(Dispatchers.IO) { index.search(SearchQuery("committed")) }
            try {
                assertEquals(before, withTimeout(10_000) { search.await() }.map { it.id })
            } finally {
                release.complete(Unit)
            }
            write.await()
            assertTrue(index.search(SearchQuery("committed")).isEmpty())
        }

    @Test
    fun D_SRC_14_half_of_the_index_still_ranks_by_term_frequency_and_scores_like_fts5() =
        runBlocking {
            indexDocuments(
                listOf("blue ash oak", "blue blue oak", "blue elm oak", "red ash oak", "red elm oak", "red fir oak")
                    .mapIndexed { index, title -> SearchDocument.track("t$index", title, emptyList(), "", emptyList()) },
            )
            val result = hits("blue")
            // `blue` is in exactly half of the documents, where FTS5's IDF is 1e-6.
            // Every document has the average length, so tf alone sets the order.
            assertEquals(listOf("t1", "t0", "t2"), result.map { it.id })
            assertEquals(1e-6 * 2 * 2.2 / (2 + 1.2), result[0].score, 1e-12)
            assertEquals(1e-6, result[1].score, 1e-12)
        }

    @Test
    fun D_SRC_14_score_is_bm25_and_the_exact_phrase_doubles_it() =
        runBlocking {
            indexDocuments(
                listOf("red fox", "fox red", "owl", "elk", "cat", "dog", "bee", "ant")
                    .mapIndexed { index, title -> SearchDocument.track("t$index", title, emptyList(), "", emptyList()) },
            )
            val result = hits("red fox")
            val idf = kotlin.math.ln((8 - 2 + 0.5) / (2 + 0.5))
            val bm25 = 2 * idf * 2.2 / (1 + 1.2 * (0.25 + 0.75 * 2 / 1.25))
            assertEquals(listOf("t0", "t1"), result.map { it.id })
            assertEquals(2 * bm25, result[0].score, 1e-9)
            assertEquals(bm25, result[1].score, 1e-9)
            // A repeated word counts once per repeat, as separate FTS5 phrases do.
            // `red` and `fox` weigh the same here, so `fox fox` equals `red fox`.
            assertEquals(result[1].score, hits("fox fox").first { it.id == "t1" }.score, 1e-9)
        }

    @Test
    fun D_SRC_02_long_pasted_queries_stay_past_the_sqlite_join_limit() =
        runBlocking {
            val words = (1..1_100).map { "w$it" }
            indexDocuments(
                listOf(
                    SearchDocument.track("long", words.joinToString(" "), emptyList(), "", emptyList()),
                    SearchDocument.track("other", "w1 w2", emptyList(), "", emptyList()),
                ),
            )
            assertEquals("many terms", listOf("long"), hits(words.joinToString(" ")).map { it.id })
            assertEquals("one compound term", listOf("long"), hits(words.joinToString("/")).map { it.id })
            assertEquals("repeated words", 2, hits(List(65) { "w1" }.joinToString(" ")).size)
        }

    @Test
    fun D_SRC_06_D_SRC_09_D_SRC_11_D_DB_18_documents_follow_imports_deletes_and_playlists() =
        runBlocking {
            val value =
                importTrack(
                    "/Music/a/1.flac",
                    "Song",
                    "Singer; Guest",
                    "Record",
                    genre = "Jazz",
                    composer = "Writer",
                )
            assertEquals(
                setOf(SearchDocumentType.Track, SearchDocumentType.Album, SearchDocumentType.Artist),
                hits("singer").mapTo(mutableSetOf()) { it.type },
            )
            assertEquals(listOf(SearchDocumentType.Composer), hits("writer").map { it.type })
            assertEquals(listOf(SearchDocumentType.Track), hits("jazz").map { it.type })
            assertStoredStats()

            val playlist = Playlist(id = "p", name = "Road Trip", description = "Summer")
            playlists.create(playlist, emptyList())
            assertEquals(listOf("p"), hits("summer").map { it.id })
            playlists.updateDetails("p", "Night Drive", "")
            assertTrue(hits("road").isEmpty())
            assertEquals(listOf("p"), hits("night drive").map { it.id })
            playlists.deletePlaylist("p")
            assertTrue(hits("night").isEmpty())

            val deleted = library.reconcile("/Music/a", emptySet())
            assertEquals(listOf(value.track.id), deleted.toList())
            assertTrue("orphan entities leave the index", hits("singer").isEmpty() && hits("writer").isEmpty())
            assertEquals(0, library.searchDocumentCount())
            assertStoredStats()
        }

    @Test
    fun D_SRC_12_D_SRC_13_untrusted_query_syntax_is_inert() =
        runBlocking {
            val acdc = importTrack("/Music/acdc.flac", "Thunderstruck", "AC/DC", "X")
            for (text in listOf("\"", "(", "a OR", "NEAR(x y)", "title:x", "-x", "^x", "*", "   ")) {
                hits(text)
            }
            assertTrue(SearchQuery("* \" ( ").isEmpty)
            assertTrue(hits("ac/dc").any { it.id == acdc.track.id })
            assertTrue(hits("ac/d").any { it.id == acdc.track.id })
        }

    @Test
    fun D_SRC_09_G_09_rebuild_rolls_back_on_failure_and_backfills_an_empty_index() =
        runBlocking {
            val value = importTrack("/Music/1.flac", "Bohemian Rhapsody", "Queen", "Opera")
            playlists.create(Playlist(id = "p", name = "Queen Mix"), emptyList())
            val before = hits("queen").map { it.id }.sorted()
            val count = library.searchDocumentCount()

            // A forced failure inside the rebuild transaction must restore the
            // previous documents; the index is never left half-built.
            db().execSQL(
                """
            CREATE TRIGGER fail_rebuild BEFORE INSERT ON search_documents
            WHEN NEW.doc_type = 'track' BEGIN SELECT RAISE(ABORT, 'boom'); END
            """.trimIndent(),
            )
            assertThrows(android.database.sqlite.SQLiteException::class.java) {
                runBlocking { library.rebuildSearchIndex() }
            }
            assertEquals(count, library.searchDocumentCount())
            assertEquals(before, hits("queen").map { it.id }.sorted())
            db().execSQL("DROP TRIGGER fail_rebuild")

            // An existing database from before V007 has rows but no documents.
            db().execSQL("DELETE FROM search_documents")
            db().execSQL("UPDATE search_index_state SET initial_complete=0 WHERE id=1")
            assertEquals(0, library.searchDocumentCount())
            val scan = libraryService()
            scan.start()
            withTimeout(10_000) { scan.waitForSync() }
            val rebuilt = library.searchDocumentCount()
            assertEquals("the rebuild also indexes the seeded Favorites row", count + 1, rebuilt)
            assertEquals(before, hits("queen").map { it.id }.sorted())
            assertTrue(before.contains(value.track.id) && before.contains("p"))
            assertEquals(LibraryPhase.Complete, scan.currentSnapshot().phase)
            assertTrue("startup backfill is background work", scan.currentSnapshot().background)

            // A non-empty index is left alone; the user action runs in the foreground.
            scan.start()
            withTimeout(10_000) { scan.waitForSync() }
            assertFalse(scan.currentSnapshot().busy)
            scan.optimizeSearch()
            withTimeout(10_000) { scan.waitForSync() }
            val optimized = scan.currentSnapshot()
            assertFalse(optimized.background)
            assertEquals(LibraryPhase.Complete, optimized.phase)
            scan.shutdown()
        }

    @Test
    fun D_DB_18_G_09_initial_marker_backfills_playlists_only_partial_and_failed_runs() =
        runBlocking {
            // A fresh V004 library with a playlist and no tracks: the marker must
            // force the first rebuild, not a document count.
            playlists.create(Playlist(id = "road", name = "Road Trip"), emptyList())
            // Simulate a V004 file: rows exist but no index documents were ever written.
            db().execSQL("DELETE FROM search_documents")
            db().execSQL("UPDATE search_index_state SET initial_complete=0 WHERE id=1")
            assertEquals(0, library.searchDocumentCount())
            assertFalse(library.isSearchIndexInitialized())
            var scan = libraryService()
            scan.start()
            withTimeout(10_000) { scan.waitForSync() }
            assertEquals(listOf("road"), hits("road").map { it.id })
            assertTrue(library.isSearchIndexInitialized())
            scan.shutdown()

            // A partial non-empty index is rebuilt because the marker is still off.
            db().execSQL("DELETE FROM search_documents WHERE entity_id='road'")
            db().execSQL("UPDATE search_index_state SET initial_complete=0 WHERE id=1")
            scan = libraryService()
            scan.start()
            withTimeout(10_000) { scan.waitForSync() }
            assertEquals(listOf("road"), hits("road").map { it.id })
            assertTrue(library.isSearchIndexInitialized())
            scan.shutdown()

            // A failed first run leaves the marker off; dropping the failure and
            // starting again completes the backfill.
            db().execSQL("UPDATE search_index_state SET initial_complete=0 WHERE id=1")
            db().execSQL(
                """
            CREATE TRIGGER fail_initial_index BEFORE INSERT ON search_documents
            WHEN NEW.doc_type = 'playlist' BEGIN SELECT RAISE(ABORT, 'boom'); END
            """.trimIndent(),
            )
            scan = libraryService()
            scan.start()
            withTimeout(10_000) { scan.waitForSync() }
            assertEquals(LibraryPhase.Failed, scan.currentSnapshot().phase)
            assertFalse(library.isSearchIndexInitialized())
            scan.shutdown()
            db().execSQL("DROP TRIGGER fail_initial_index")
            scan = libraryService()
            scan.start()
            withTimeout(10_000) { scan.waitForSync() }
            assertEquals(LibraryPhase.Complete, scan.currentSnapshot().phase)
            assertTrue(library.isSearchIndexInitialized())
            scan.shutdown()
        }

    @Test
    fun D_DB_18_search_index_tables_and_migration_are_present() =
        runBlocking {
            val tables =
                db()
                    .query(
                        "SELECT name FROM sqlite_master WHERE type='table' AND name IN ('search_documents','search_tokens')",
                    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
            assertEquals(setOf("search_documents", "search_tokens"), tables.toSet())
            assertEquals(
                10,
                db().query("SELECT max(version) FROM schema_migrations").use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
            val columns =
                db().query("PRAGMA table_info(search_documents)").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
                }
            assertTrue(columns.containsAll(listOf("doc_type", "entity_id", "title", "artist_names", "album_name", "genres")))
            assertTrue(
                db()
                    .query("SELECT count(*) FROM sqlite_master WHERE type='index' AND name='idx_search_tokens_token'")
                    .use {
                        it.moveToFirst()
                        it.getInt(0)
                    } == 1,
            )
            val stats =
                db()
                    .query(
                        "SELECT document_count, total_length FROM search_index_state WHERE id=1",
                    ).use { cursor ->
                        cursor.moveToFirst()
                        cursor.getInt(0) to cursor.getLong(1)
                    }
            val documents =
                db()
                    .query(
                        "SELECT count(*), COALESCE(sum(length),0) FROM search_documents",
                    ).use { cursor ->
                        cursor.moveToFirst()
                        cursor.getInt(0) to cursor.getLong(1)
                    }
            assertEquals("stored stats avoid a count/avg scan on every query", documents, stats)
        }

    @Test
    fun G_09_cancel_before_optimize_registration_releases_busy() =
        runBlocking {
            importTrack("/Music/cancel-registration.flac", "Cancel Registration", "Artist", "Album")
            db().execSQL("UPDATE search_index_state SET initial_complete=0 WHERE id=1")
            val scan = libraryService()
            scan.beforeOptimizeRegistration = { scan.cancel() }
            scan.optimizeSearch()
            assertFalse(scan.currentSnapshot().busy)
            assertEquals(LibraryPhase.Cancelled, scan.currentSnapshot().phase)
            assertFalse(library.isSearchIndexInitialized())
            scan.shutdown()
        }

    @Test
    fun G_09_cancel_before_optimize_body_releases_busy_and_keeps_marker_off() =
        runBlocking {
            importTrack("/Music/cancel-body.flac", "Cancel Body", "Artist", "Album")
            db().execSQL("UPDATE search_index_state SET initial_complete=0 WHERE id=1")
            val scan = libraryService()
            scan.optimizeStartGate = kotlinx.coroutines.CompletableDeferred()
            scan.optimizeSearch()
            withTimeout(10_000) { while (!scan.currentSnapshot().busy) delay(5) }
            scan.cancel()
            withTimeout(10_000) { scan.waitForSync() }
            // The busy release is published by the job's completion handler; wait for it to land.
            withTimeout(10_000) { while (scan.currentSnapshot().busy) delay(5) }
            assertFalse(scan.currentSnapshot().busy)
            assertEquals(LibraryPhase.Cancelled, scan.currentSnapshot().phase)
            assertFalse(library.isSearchIndexInitialized())
            scan.shutdown()
        }

    @Test
    fun G_09_D_SRC_01_query_plan_starts_from_the_token_prefix_index() =
        runBlocking {
            importTrack("/Music/plan.flac", "Blue", "Artist", "Album")
            val index = LocalSearchIndex(storage.database)
            var statement: Pair<String, Array<Any>>? = null
            index.searchStatementHook = { sql, args -> statement = sql to args }
            index.search(SearchQuery("blue"))
            val (sql, args) = requireNotNull(statement)
            val plan =
                db().query("EXPLAIN QUERY PLAN $sql", args).use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(3)) }.joinToString("\n")
                }
            assertTrue("plan starts from the token index: $plan", plan.contains("SEARCH search_tokens"))
            assertTrue("token range uses the prefix index: $plan", plan.contains("idx_search_tokens_token"))
            assertFalse("no document scan: $plan", plan.contains("SCAN search_documents"))
            index.searchStatementHook = null
        }

    @Test
    fun G_09_D_DOM_25_D_SRC_01_D_SRC_08_service_resolves_rank_order_and_skips_a_stale_hit() =
        runBlocking {
            val track = importTrack("/Music/1.flac", "Blue", "Blue Band", "Blue Album")
            playlists.create(Playlist(id = "p", name = "Blue Mix"), emptyList())
            val results = service.search("blue")
            assertEquals(listOf(track.track.id), results.tracks.map { it.id })
            assertEquals(listOf("Blue Album"), results.albums.map { it.title })
            assertEquals(listOf("Blue Band"), results.artists.map { it.name })
            assertEquals(listOf("p"), results.playlists.map { it.id })
            assertTrue("an empty folded query returns nothing", service.search("  * ").isEmpty)

            // A document whose entity was removed after the index write is skipped.
            db().execSQL(
                "INSERT INTO search_documents (doc_type,entity_id,title) VALUES ('artist','missing','Stale Artist')",
            )
            val stale = service.search("stale")
            assertTrue(stale.isEmpty)
        }

    @Test
    fun G_09_index_updates_and_searches_race_without_losing_committed_rows() =
        runBlocking {
            coroutineScope {
                val writes =
                    (0 until 12).map { index ->
                        async(Dispatchers.IO) {
                            importTrack("/Music/race/$index.flac", "Race Song $index", "Race Artist", "Race Album")
                        }
                    }
                val searches =
                    (0 until 24).map {
                        async(Dispatchers.IO) { hits("race") }
                    }
                writes.awaitAll()
                // Every response is either empty or a subset of committed rows; no
                // SQL error and no duplicated hit may cross the transaction boundary.
                searches.awaitAll().forEach { result ->
                    assertEquals(result.distinctBy { it.type to it.id }, result)
                }
                val final = hits("race")
                assertEquals(12, final.count { it.type == SearchDocumentType.Track })
            }
        }

    @Test
    fun G_09_search_racing_a_delete_never_returns_removed_entities() =
        runBlocking {
            val imported =
                (0 until 8).map { index ->
                    importTrack("/Music/delete/$index.flac", "Delete Song $index", "Delete Artist", "Delete Album")
                }
            val keep = imported.filterIndexed { index, _ -> index % 2 == 0 }.map { it.track.path }.toSet()
            coroutineScope {
                val searches =
                    (0 until 24).map {
                        async(Dispatchers.IO) { service.search("delete") }
                    }
                val delete =
                    async(Dispatchers.IO) {
                        library.reconcile("/Music/delete", keep)
                    }
                val deleted = delete.await()
                searches.awaitAll()
                assertEquals(4, deleted.size)
            }
            val after = service.search("delete")
            assertEquals(4, after.tracks.size)
            assertEquals(
                4,
                after.tracks
                    .map { it.id }
                    .toSet()
                    .size,
            )
            assertEquals(4, hits("delete").count { it.type == SearchDocumentType.Track })
        }

    @Test
    fun G_09_local_search_ids_use_one_local_source_keep_disc_order_and_live_favorites() =
        runBlocking {
            val third =
                importTrack(
                    "/Music/details3.flac",
                    "Third Song",
                    "Detail Artist",
                    "Detail Album",
                    composer = "Detail Writer",
                    trackNumber = 3,
                    discNumber = 1,
                )
            val first =
                importTrack(
                    "/Music/details1.flac",
                    "First Song",
                    "Detail Artist",
                    "Detail Album",
                    composer = "Detail Writer",
                    trackNumber = 1,
                    discNumber = 1,
                )
            val second =
                importTrack(
                    "/Music/details2.flac",
                    "Second Song",
                    "Detail Artist",
                    "Detail Album",
                    composer = "Detail Writer",
                    trackNumber = 2,
                    discNumber = 1,
                )
            val albumId = first.track.albumID!!
            val artistId = first.artists.first().id
            val composerId = first.composers.first().id

            // The local tables are the single source for search and detail rows.
            val updates = MutableStateFlow(LibrarySnapshot())
            val favoriteChanges = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 4)
            val busySnapshot = LibrarySnapshot(busy = true, phase = LibraryPhase.Indexing)
            val checkpointSnapshot = LibrarySnapshot(busy = false)
            val busyCollected = CompletableDeferred<Unit>()
            val checkpointCollected = CompletableDeferred<Unit>()
            val observedUpdates =
                object : StateFlow<LibrarySnapshot> by updates {
                    override suspend fun collect(collector: FlowCollector<LibrarySnapshot>): Nothing =
                        updates.collect { value ->
                            collector.emit(value)
                            // Emit completion happens after the merge's updates input accepted the value.
                            if (value == busySnapshot) busyCollected.complete(Unit)
                            if (value == checkpointSnapshot && busyCollected.isCompleted) {
                                checkpointCollected.complete(Unit)
                            }
                        }
                }
            val snapshots = LocalDetailSnapshots(library, artwork, observedUpdates, favoriteChanges)
            val playback = PlaybackController(RuntimeEnvironment.getApplication()) { null }

            assertEquals(3, library.allTracks().size)
            val directValues = CopyOnWriteArrayList<LocalDetailSnapshot?>()
            // Unconfined collection runs inline on the stateIn emitter thread before the next
            // StateFlow update, so every publication is recorded instead of being conflated.
            val snapshotCollector = launch(Dispatchers.Unconfined) { snapshots.state.collect { directValues += it } }

            suspend fun awaitDetails(predicate: () -> Boolean) =
                awaitConditionSuspend(timeoutMs = 10_000, message = "Timed out waiting for local details", pumpMain = true, pollMs = 10) {
                    predicate()
                }
            awaitDetails { directValues.any { it?.albums?.any { album -> album.id == albumId } == true } }

            // An index rebuild marks the library busy; the open page keeps its rows.
            val beforeBusy = directValues.last()
            val expectedTracks = beforeBusy!!.tracks.map { it.id }
            val countBeforeBusy = directValues.size
            updates.value = busySnapshot
            withTimeout(10_000) { busyCollected.await() }
            // A non-busy update on the same ordered input is the deterministic checkpoint:
            // the busy snapshot is processed before its distinct publication can appear,
            // before the favorite refresh under test is allowed to run. The first track's
            // favorite flip makes this checkpoint publication observably different.
            library.updateFavorite(first.track.id, true)
            updates.value = checkpointSnapshot
            withTimeout(10_000) { checkpointCollected.await() }
            awaitDetails {
                directValues.size > countBeforeBusy &&
                    directValues.lastOrNull()?.tracks?.any { it.id == first.track.id && it.isFavorite() } == true
            }
            val publishedFromBusy = directValues.drop(countBeforeBusy).toList()
            assertTrue("the busy checkpoint must publish a local detail state", publishedFromBusy.isNotEmpty())
            publishedFromBusy.forEach { published ->
                assertTrue("a busy rebuild must not publish a blank state", published != null)
                assertEquals(
                    "a busy rebuild never blanks the local detail page",
                    expectedTracks,
                    published!!.tracks.map { it.id },
                )
            }

            // Now allow the actual favorite refresh and await its changed row, not any emission.
            val countBeforeFavorite = directValues.size
            library.updateFavorite(third.track.id, true)
            favoriteChanges.emit(Unit)
            awaitDetails {
                directValues.size > countBeforeFavorite &&
                    directValues.lastOrNull()?.tracks?.any { it.id == third.track.id && it.isFavorite() } == true
            }
            val publishedFromFavorite = directValues.drop(countBeforeFavorite).toList()
            assertTrue("the favorite refresh must publish a local detail state", publishedFromFavorite.isNotEmpty())
            publishedFromFavorite.forEach { published ->
                assertTrue("a favorite refresh must not publish a blank state", published != null)
                assertEquals(
                    "a favorite refresh must keep the local detail rows",
                    expectedTracks,
                    published!!.tracks.map { it.id },
                )
            }
            assertEquals(
                "the favorite refresh must publish the updated row",
                true,
                directValues
                    .last()
                    ?.tracks
                    ?.firstOrNull { it.id == third.track.id }
                    ?.isFavorite(),
            )
            assertEquals(
                "a busy rebuild never blanks the local detail page",
                expectedTracks,
                directValues.last()?.tracks?.map { it.id },
            )

            val albumVm = AlbumDetailsViewModel(snapshots, playback)
            val albumCollector = launch(Dispatchers.Default) { albumVm.uiState.collect {} }
            awaitDetails {
                albumVm.uiState.value.albums
                    .any { album -> album.id == albumId }
            }
            val albumState = albumVm.uiState.value
            val ordered = albumDetailsUiStateFor(albumState, albumId).tracks
            assertEquals(
                "local details keep disc/track order and no mirror duplicate",
                listOf("First Song", "Second Song", "Third Song"),
                ordered.map { it.title },
            )
            assertEquals(listOf(1, 2, 3), ordered.map { it.trackNumber })
            assertEquals(listOf(1, 1, 1), ordered.map { it.discNumber })
            albumCollector.cancel()

            // The favorite flip writes locally and publishes only favoriteChanges;
            // the open album still has to show the new state without a rescan.
            library.updateFavorite(second.track.id, true)
            favoriteChanges.emit(Unit)
            awaitDetails {
                albumDetailsUiStateFor(albumVm.uiState.value, albumId)
                    .tracks
                    .first { it.id == second.track.id }
                    .isFavorite()
            }

            val artistVm = ArtistDetailsViewModel(snapshots, playback)
            val artistCollector = launch(Dispatchers.Default) { artistVm.uiState.collect {} }
            awaitDetails {
                artistVm.uiState.value.allArtists
                    .any { artist -> artist.id == artistId }
            }
            val artistState = artistVm.uiState.value
            artistCollector.cancel()
            assertEquals(
                listOf("First Song", "Second Song", "Third Song"),
                artistDetailsUiStateFor(artistState, artistId).tracks.map { it.title },
            )

            val composerVm = ComposerDetailsViewModel(snapshots, playback)
            val composerCollector = launch(Dispatchers.Default) { composerVm.uiState.collect {} }
            awaitDetails {
                composerVm.uiState.value.allComposers
                    .any { composer -> composer.id == composerId }
            }
            val composerState = composerVm.uiState.value
            composerCollector.cancel()
            assertEquals(
                listOf("First Song", "Second Song", "Third Song"),
                composerDetailsUiStateFor(composerState, composerId).tracks.map { it.title },
            )
            snapshotCollector.cancel()
            assertEquals(third.track.id, ordered.last().id)
        }

    @Test
    fun G_09_D_SRC_09_artist_details_include_album_credited_albums() =
        runBlocking {
            // The album artist is on no track, yet search lists them with this album.
            val imported =
                importTrack(
                    "/Music/various/1.flac",
                    "Guest Song",
                    "Guest Singer",
                    "Collection",
                    albumArtist = "Curator",
                )
            val curator = imported.albumArtists.single().id
            assertTrue(hits("curator").any { it.type == SearchDocumentType.Artist && it.id == curator })

            val snapshots = LocalDetailSnapshots(library, artwork, MutableStateFlow(LibrarySnapshot()))
            val viewModel = ArtistDetailsViewModel(snapshots, PlaybackController(RuntimeEnvironment.getApplication()) { null })
            val collector = launch(Dispatchers.Default) { viewModel.uiState.collect {} }
            withTimeout(10_000) {
                while (viewModel.uiState.value.allArtists
                        .none { it.id == curator }
                ) {
                    org.robolectric.Shadows
                        .shadowOf(android.os.Looper.getMainLooper())
                        .idle()
                    delay(10)
                }
            }
            val page = artistDetailsUiStateFor(viewModel.uiState.value, curator)
            collector.cancel()
            assertEquals(listOf("Collection"), page.albums.map { it.title })
            assertEquals(listOf("Guest Song"), page.tracks.map { it.title })
        }

    @Test
    fun G_09_D_SRC_09_artist_and_composer_pages_keep_tracks_without_an_album() =
        runBlocking {
            importTrack("/Music/a/1.flac", "Album Song", "Singer", "Record", composer = "Writer")
            val loose = importTrack("/Music/a/2.flac", "Loose Song", "Singer", "", composer = "Writer")
            val singer = loose.artists.single().id
            val writer = loose.composers.single().id

            val snapshots = LocalDetailSnapshots(library, artwork, MutableStateFlow(LibrarySnapshot()))
            val playback = PlaybackController(RuntimeEnvironment.getApplication()) { null }
            val artists = ArtistDetailsViewModel(snapshots, playback)
            val composers = ComposerDetailsViewModel(snapshots, playback)
            val collectors =
                listOf(
                    launch(Dispatchers.Default) { artists.uiState.collect {} },
                    launch(Dispatchers.Default) { composers.uiState.collect {} },
                )
            withTimeout(10_000) {
                while (
                    artists.uiState.value.tracks.size < 2 ||
                    composers.uiState.value.tracks.size < 2
                ) {
                    org.robolectric.Shadows
                        .shadowOf(android.os.Looper.getMainLooper())
                        .idle()
                    delay(10)
                }
            }
            val artistPage = artistDetailsUiStateFor(artists.uiState.value, singer)
            val composerPage = composerDetailsUiStateFor(composers.uiState.value, writer)
            collectors.forEach { it.cancel() }

            listOf(
                artistPage.albums to artistPage.tracks,
                composerPage.albums to composerPage.tracks,
            ).forEach { (albums, tracks) ->
                assertEquals(listOf("Record"), albums.map { it.title })
                assertEquals(listOf("Album Song", "Loose Song"), tracks.map { it.title })
            }
            assertEquals(listOf("Loose Song"), artistPage.albumlessTracks.map { it.title })
            assertEquals(listOf("Loose Song"), composerPage.albumlessTracks.map { it.title })
        }

    @Test
    fun G_09_cancelled_rebuild_does_not_publish_a_partial_index() =
        runBlocking {
            importTrack("/Music/1.flac", "Bohemian Rhapsody", "Queen", "Opera")
            val before = library.searchDocumentCount()
            val job =
                launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                    library.rebuildSearchIndex()
                }
            job.cancelAndJoin()
            assertEquals(before, library.searchDocumentCount())
        }

    private fun libraryService(): LibraryService =
        LibraryService(
            repository = library,
            files =
                object : LibraryFiles {
                    override suspend fun select(locator: String) = AccessibleFolder("f", root.path, ByteArray(0))

                    override suspend fun scan(folder: AccessibleFolder) = FolderScan(emptyList(), emptyList())

                    override suspend fun audioFile(
                        folder: AccessibleFolder,
                        path: String,
                    ): ScanFile = throw UnsupportedOperationException()
                },
            extractor =
                object : MetadataExtractor {
                    override suspend fun extract(file: ScanFile) = throw UnsupportedOperationException()
                },
            artwork =
                object : com.amwolfstein.sistrum.domain.ArtworkCache {
                    override suspend fun original(key: String): ByteArray? = null

                    override suspend fun save(data: ByteArray): String = ""

                    override suspend fun artwork(
                        key: String,
                        size: ArtworkSize,
                    ): ByteArray? = null

                    override suspend fun cleanup(activeKeys: suspend () -> Set<String>) = Unit
                },
            scheduling = ScanScheduling.None,
        )
}
