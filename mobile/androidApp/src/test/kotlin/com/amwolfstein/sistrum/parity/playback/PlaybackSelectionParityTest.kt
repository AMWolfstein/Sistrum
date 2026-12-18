package com.amwolfstein.sistrum.parity.playback

import android.app.Application
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.player.albumPlaybackWindow
import com.amwolfstein.sistrum.player.playbackWindow
import com.amwolfstein.sistrum.player.toPlaybackItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
import kotlin.random.Random

/** Local-library queue windows for albums, collections and library-wide shuffle. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class PlaybackSelectionParityTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var db: SupportSQLiteDatabase

    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-playback-${System.nanoTime()}").apply { mkdirs() }
        storage =
            SistrumStorage(
                context = RuntimeEnvironment.getApplication(),
                filesDir = root,
                development = false,
                ioDispatcher = Dispatchers.IO,
            )
        runBlocking { storage.start() }
        db = storage.database.openHelper.writableDatabase
    }

    @After
    fun tearDown() {
        storage.close()
        root.deleteRecursively()
    }

    private fun repository(): LocalLibraryRepository = LocalLibraryRepository(storage.database)

    private fun album(
        id: String,
        title: String,
    ) {
        db.execSQL(
            "INSERT INTO albums (id,title,sort_title,normalization_key,artwork_key,created_at,updated_at) " +
                "VALUES (?,?,?,?,'','2026-01-01','2026-01-01')",
            arrayOf<Any?>(id, title, title, id),
        )
    }

    private fun artist(
        id: String,
        name: String = id,
    ) {
        db.execSQL(
            "INSERT INTO artists (id,name,sort_name,normalization_key,created_at,updated_at) " +
                "VALUES (?,?,?,?,'2026-01-01','2026-01-01')",
            arrayOf<Any?>(id, name, name, id),
        )
    }

    private fun track(
        id: String,
        title: String,
        path: String = "/Music/$id.flac",
        albumId: String? = null,
        disc: Int = 1,
        number: Int = 1,
    ) {
        db.execSQL(
            "INSERT INTO tracks (id,path,title,sort_title,album_id,track_number,disc_number,duration," +
                "artwork_key,file_size,mtime,created_at,updated_at) " +
                "VALUES (?,?,?,?,?,?,?,180000,'',0,0,'2026-01-01','2026-01-01')",
            arrayOf<Any?>(id, path, title, title, albumId, number, disc),
        )
    }

    @Test
    fun D_PLAY_20_album_playback_uses_disc_order_beyond_the_detail_page() =
        runBlocking {
            album("album", "Album")
            track("d2t1", "D2T1", albumId = "album", disc = 2, number = 1)
            track("d1t2", "D1T2", albumId = "album", disc = 1, number = 2)
            track("d1t1", "D1T1", albumId = "album", disc = 1, number = 1)

            val tracks = repository().albumPlaybackTracks("album")
            assertEquals(listOf("d1t1", "d1t2", "d2t1"), tracks.map { it.id })

            val items = tracks.map { it.toPlaybackItem(artworkPath = null, audioUri = null) }
            val window = albumPlaybackWindow(items, selectedTrackId = "d2t1", maxSize = 1000, shuffled = false)
            assertNotNull(window)
            assertEquals(listOf("d1t1", "d1t2", "d2t1"), window!!.trackIds)
            assertEquals(2, window.startIndex)

            // An empty album has no rows; the service falls back to a resolved
            // requested track when one is present.
            val fallback = items.first { it.trackId == "d2t1" }
            assertEquals(
                listOf("d2t1"),
                albumPlaybackWindow(listOf(fallback), selectedTrackId = "d2t1", maxSize = 1000, shuffled = false)?.trackIds,
            )
            assertNull(albumPlaybackWindow(emptyList(), selectedTrackId = null, maxSize = 1000, shuffled = false))
        }

    @Test
    fun D_PLAY_21_shuffled_album_samples_the_whole_album_before_unshuffle_restores_source_order() {
        val items =
            (1..6).map { index ->
                com.amwolfstein.sistrum.player.PlaybackItem(
                    trackId = "t$index",
                    title = "Track $index",
                    artist = "Artist",
                    audioPath = "/Music/t$index.flac",
                )
            }

        val shuffled = albumPlaybackWindow(items, selectedTrackId = null, maxSize = 4, shuffled = true, random = Random(3))
        assertNotNull(shuffled)
        assertEquals(4, shuffled!!.trackIds.size)
        assertEquals(4, shuffled.trackIds.toSet().size)
        assertEquals(shuffled.trackIds.sorted(), shuffled.trackIds.sortedBy { it.removePrefix("t").toInt() })
        assertEquals(0, shuffled.startIndex)

        val ordered = albumPlaybackWindow(items, selectedTrackId = "t5", maxSize = 1000, shuffled = false)
        assertEquals(items.map { it.trackId }, ordered!!.trackIds)
        assertEquals(4, ordered.startIndex)
    }

    @Test
    fun D_PLAY_22_collection_windows_centre_the_selected_track_and_stay_within_capacity() =
        runBlocking {
            artist("artist")
            for (index in 1..6) {
                track("t$index", "Track $index")
                db.execSQL(
                    "INSERT INTO track_artists (track_id,artist_id,position) VALUES (?,?,0)",
                    arrayOf<Any?>("t$index", "artist"),
                )
            }

            val items =
                repository()
                    .artistPlaybackTracks("artist")
                    .map { it.toPlaybackItem(artworkPath = null, audioUri = null) }
            assertEquals(6, items.size)

            val window = playbackWindow(items, selectedTrackId = "t6", maxSize = 3)
            assertEquals(listOf("t4", "t5", "t6"), window!!.trackIds)
            assertEquals(2, window.startIndex)

            val fromStart = playbackWindow(items, selectedTrackId = "t1", maxSize = 3)
            assertEquals(listOf("t1", "t2", "t3"), fromStart!!.trackIds)
            assertEquals(0, fromStart.startIndex)

            assertNull(playbackWindow(items, selectedTrackId = null, maxSize = 0))
        }

    @Test
    fun D_PLAY_23_library_shuffle_samples_up_to_capacity_in_library_order() =
        runBlocking {
            track("c", "C")
            track("a", "A")
            track("e", "E")
            track("b", "B")
            track("d", "D")

            val sample = repository().samplePlaybackTracks(limit = 3)
            assertEquals(3, sample.size)
            assertEquals(3, sample.map { it.id }.toSet().size)
            assertEquals(sample.map { it.sortTitle }, sample.map { it.sortTitle }.sorted())

            assertTrue(repository().samplePlaybackTracks(limit = 10).size == 5)
        }
}
