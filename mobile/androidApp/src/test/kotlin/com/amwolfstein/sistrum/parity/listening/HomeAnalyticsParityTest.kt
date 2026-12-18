package com.amwolfstein.sistrum.parity.listening

import android.app.Application
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.library.listening.AnalyticsQuality
import com.amwolfstein.sistrum.library.listening.ListeningRange
import com.amwolfstein.sistrum.library.listening.ListeningTrackSnapshots
import com.amwolfstein.sistrum.library.listening.LocalAnalyticsRepository
import com.amwolfstein.sistrum.library.listening.PlaybackEndReason
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.ui.screens.HomeInsightsLoad
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class HomeAnalyticsParityTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var analytics: LocalAnalyticsRepository

    @Before
    fun setUp() =
        runBlocking {
            root = File(System.getProperty("java.io.tmpdir"), "sistrum-home-analytics-${System.nanoTime()}").apply { mkdirs() }
            storage =
                SistrumStorage(
                    RuntimeEnvironment.getApplication(),
                    root,
                    development = false,
                    ioDispatcher = Dispatchers.IO,
                )
            storage.start()
            analytics = LocalAnalyticsRepository(storage.database, LocalLibraryRepository(storage.database))
        }

    @After
    fun tearDown() {
        storage.close()
        root.deleteRecursively()
    }

    @Test
    fun D_LST_11_library_growth_counts_existing_tracks_and_gaps_separately_from_audio_quality() =
        runBlocking {
            addTrack("old", format = "MP3", at = localDate(2023, 6, 1))
            addTrack("baseline", format = "m4a", codec = "", at = localDate(2025, 1, 1))
            addTrack("first", format = "m4a", codec = "ALAC", at = localDate(2025, 1, 4))
            addTrack("today", format = "flac", bitDepth = 24, at = localDate(2025, 1, 10))
            addTrack("dsd", format = "DFF", at = localDate(2025, 1, 10))

            val now = localDate(2025, 1, 10)
            val week = analytics.libraryInsights(ListeningRange.SEVEN_DAYS, now)
            assertEquals(listOf(3, 3, 3, 3, 3, 3, 5), week.growth.map { it.value })
            assertEquals(5, week.tracks)
            assertEquals(500L, week.bytes)
            assertEquals(0, week.playlists)
            assertEquals(
                mapOf(
                    AnalyticsQuality.Lossy to 1,
                    AnalyticsQuality.Lossless to 1,
                    AnalyticsQuality.HiRes to 1,
                    AnalyticsQuality.Dsd to 1,
                    AnalyticsQuality.Unknown to 1,
                ),
                week.quality,
            )

            val month = analytics.libraryInsights(ListeningRange.THIRTY_DAYS, now)
            assertEquals(30, month.growth.size)
            assertEquals(1, month.growth.first().value)
            assertEquals(5, month.growth.last().value)
            val all = analytics.libraryInsights(ListeningRange.ALL, now)
            assertEquals(listOf(1, 1, 5), all.growth.map { it.value })
        }

    @Test
    fun D_LST_09_D_LST_10_D_LST_12_D_LST_13_listening_separates_devices_ranges_and_finalized_attempts() =
        runBlocking {
            val now = localDate(2025, 3, 12)
            for (id in listOf("a", "b", "c")) addTrack(id, at = now)
            addListening("a", "desktop", "2025-03-12", 120, 3)
            addListening("b", "desktop", "2025-03-11", 240, 1)
            addListening("b", "desktop", "2025-03-10", 80, 1)
            addListening("a", "desktop", "2025-03-05", 220, 1)
            addListening("c", "mobile", "2025-03-12", 130, 3)
            addListening("a", "mobile", "2025-02-25", 70, 1)
            db().execSQL(
                """
            INSERT INTO daily_playback_attempt_stats
                (sourceDeviceId,localDate,attempts,completed,skipped,stopped,listenedSeconds)
            VALUES ('desktop','2025-03-12',6,1,1,1,240), ('mobile','2025-03-12',1,1,0,0,90)
            """.trimIndent(),
            )

            val week = analytics.listeningInsights(ListeningRange.SEVEN_DAYS, setOf("desktop"), now)
            assertEquals(440, week.seconds)
            assertEquals(5, week.plays)
            assertEquals(1.0, week.change!!, 0.0)
            assertEquals(3, week.streak)
            assertEquals(listOf(0, 0, 0, 0, 80, 240, 120), week.activity.map { it.value })
            assertEquals(
                mapOf(PlaybackEndReason.COMPLETED to 1, PlaybackEndReason.SKIPPED to 1, PlaybackEndReason.STOPPED to 1),
                week.outcomes,
            )
            assertEquals(80, week.averageSessionSeconds)
            assertEquals(listOf("a", "b"), week.topTracks.map { it.track.id })
            assertEquals(listOf(3, 2), week.topTracks.map { it.plays })
            assertEquals(listOf(120, 320), week.topTracks.map { it.seconds })

            val allDevices = analytics.listeningInsights(ListeningRange.SEVEN_DAYS, null, now)
            assertEquals(listOf("c", "a", "b"), allDevices.topTracks.map { it.track.id })
            assertEquals(82, allDevices.averageSessionSeconds)
            val thirtyDays = analytics.listeningInsights(ListeningRange.THIRTY_DAYS, setOf("mobile"), now)
            assertEquals(200, thirtyDays.seconds)
            val all = analytics.listeningInsights(ListeningRange.ALL, null, now)
            assertEquals(listOf(70, 790), all.activity.map { it.value })
            assertEquals(week.streak, all.streak)
            assertNull(all.change)

            val yesterday = analytics.listeningInsights(ListeningRange.SEVEN_DAYS, setOf("desktop"), localDate(2025, 3, 13))
            assertEquals(3, yesterday.streak)
            val broken = analytics.listeningInsights(ListeningRange.SEVEN_DAYS, setOf("desktop"), localDate(2025, 3, 14))
            assertEquals(0, broken.streak)
        }

    @Test
    fun D_LST_14_rankings_are_bounded_and_other_genre_stays_last() =
        runBlocking {
            val now = localDate(2025, 1, 10)
            for (index in 1..51) {
                val id = "track-$index"
                addTrack(id, at = now)
                addListening(id, "desktop", "2025-01-10", 52 - index, 1)
                db().execSQL(
                    "INSERT INTO artists (id,name,sort_name,normalization_key,created_at,updated_at) VALUES (?,?,?,?,'2026-01-01','2026-01-01')",
                    arrayOf<Any?>(id, id, id, id),
                )
                db().execSQL("INSERT INTO track_artists (track_id,artist_id,position) VALUES (?,?,0)", arrayOf<Any?>(id, id))
                if (index <= 7) {
                    db().execSQL(
                        "INSERT INTO genres (id,name,normalization_key) VALUES (?,?,?)",
                        arrayOf<Any?>(id, id, id),
                    )
                    db().execSQL("INSERT INTO track_genres (track_id,genre_id,position) VALUES (?,?,0)", arrayOf<Any?>(id, id))
                }
            }
            val insights = analytics.listeningInsights(ListeningRange.ALL, null, now)
            assertEquals(50, insights.topTracks.size)
            assertEquals(50, insights.topArtists.size)
            assertEquals(
                "track-1",
                insights.topTracks
                    .first()
                    .track.artists
                    .first()
                    .name,
            )
            assertEquals(
                "track-1",
                insights.topTracks
                    .first()
                    .track.title,
            )
            assertEquals("track-50", insights.topArtists.last().id)
            assertEquals(listOf(51, 50, 49, 48, 47, 91), insights.genres.map { it.seconds })
            assertNull(insights.genres.last().id)
            assertNull(insights.averageSessionSeconds)
        }

    @Test
    fun D_LST_17_analytics_are_computed_from_local_tables_only() =
        runBlocking {
            val now = localDate(2025, 3, 12)
            addTrack("local", at = now)
            addListening("local", "phone", "2025-03-12", 61, 1)
            val insights = analytics.listeningInsights(ListeningRange.SEVEN_DAYS, setOf("phone"), now)
            assertEquals(61, insights.seconds)
            assertEquals(1, insights.plays)
            assertEquals(listOf("local"), insights.topTracks.map { it.track.id })
        }

    @Test
    fun D_LST_09_D_LST_17_migrated_sync_track_keeps_top_lists_and_sources_stay_separate() =
        runBlocking {
            val now = localDate(2025, 3, 12)
            db().execSQL(
                "INSERT INTO albums (id,title,sort_title,normalization_key,artwork_key,created_at,updated_at) " +
                    "VALUES ('album-sync','Sync Album','Sync Album','album-sync','sync.jpg','2026-01-01','2026-01-01')",
            )
            db().execSQL(
                "INSERT INTO artists (id,name,sort_name,normalization_key,created_at,updated_at) VALUES " +
                    "('sync-artist','Sync Artist','Sync Artist','sync-artist','2026-01-01','2026-01-01')," +
                    "('phone','phone','phone','phone','2026-01-01','2026-01-01')",
            )
            db().execSQL("INSERT INTO genres (id,name,normalization_key) VALUES ('sync-genre','Sync Genre','sync-genre')")
            db().execSQL(
                "INSERT INTO tracks (id,path,title,sort_title,album_id,artwork_key,file_size,mtime,created_at,updated_at,duration) " +
                    "VALUES ('sync-track','/Music/sync-track.mp3','Sync Song','Sync Song','album-sync','sync.jpg',100,0,'2026-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z',200), " +
                    "('phone','/Music/phone.mp3','phone','phone',NULL,'',100,0,'2026-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z',200)",
            )
            db().execSQL("INSERT INTO track_artists (track_id,artist_id,position) VALUES ('sync-track','sync-artist',0)")
            db().execSQL("INSERT INTO track_genres (track_id,genre_id,position) VALUES ('sync-track','sync-genre',0)")
            addListening("sync-track", "desktop", "2025-03-12", 120, 2)
            addListening("phone", "other-phone", "2025-03-12", 60, 1)
            ListeningTrackSnapshots.refreshForHistory(db())

            val insights = analytics.listeningInsights(ListeningRange.ALL, null, now)
            assertEquals(listOf("sync-track", "phone"), insights.topTracks.map { it.track.id })
            assertEquals(
                "Sync Song",
                insights.topTracks
                    .first()
                    .track.title,
            )
            assertEquals("Sync Artist", insights.topArtists.single { it.id == "sync-artist" }.name)
            assertEquals("Sync Genre", insights.genres.single { it.id == "sync-genre" }.name)

            val desktopOnly = analytics.listeningInsights(ListeningRange.ALL, setOf("desktop"), now)
            assertEquals(listOf("sync-track"), desktopOnly.topTracks.map { it.track.id })
            val otherPhoneOnly = analytics.listeningInsights(ListeningRange.ALL, setOf("other-phone"), now)
            assertEquals(listOf("phone"), otherPhoneOnly.topTracks.map { it.track.id })
        }

    @Test
    fun D_LST_11_section_failures_and_cancelled_or_superseded_loads() =
        runBlocking {
            val library = HomeInsightsLoad<Int, Int>()
            val listening = HomeInsightsLoad<Int, Int>()

            library.load(1, 7) { 7 }
            runCatching { listening.load(2, 7) { throw IllegalStateException("storage closed") } }
            assertTrue(listening.hasFailed(7))
            assertEquals(7, library.snapshot?.second)

            runCatching { library.load(3, 30) { throw IllegalStateException("storage closed") } }
            assertEquals(7, library.snapshot?.second)
            assertEquals(7, library.snapshot?.first)
            assertTrue(library.hasFailed(30))

            listening.load(4, 7) { 7 }
            val old = CompletableDeferred<Int>()
            val started = CompletableDeferred<Unit>()
            val older =
                launch {
                    listening.load(5, 0) {
                        started.complete(Unit)
                        old.await()
                    }
                }
            started.await()
            assertTrue(listening.loading)
            assertEquals(7, listening.snapshot?.second)
            assertEquals(7, listening.snapshot?.first)

            listening.load(6, 30) { 30 }
            old.complete(100)
            older.join()
            assertEquals(30, listening.snapshot?.second)
            assertEquals(30, listening.snapshot?.first)

            launch {
                listening.load(7, 0) {
                    currentCoroutineContext()[Job]?.cancel()
                    99
                }
            }.join()
            assertFalse(listening.hasFailed(0))
            assertEquals(30, listening.snapshot?.second)
            assertEquals(30, listening.snapshot?.first)
        }

    private fun addTrack(
        id: String,
        format: String = "mp3",
        codec: String = "",
        bitDepth: Int = 16,
        at: Long,
    ) {
        val stamp = stamp(at)
        db().execSQL(
            """
            INSERT INTO tracks (id,path,title,sort_title,format,codec,bit_depth,file_size,mtime,created_at,updated_at)
            VALUES (?,?,?,?,?,?,?,100,0,?,?)
            """.trimIndent(),
            arrayOf<Any?>(id, "/fixture/$id", id, id, format, codec, bitDepth, stamp, stamp),
        )
    }

    private fun addListening(
        track: String,
        source: String,
        day: String,
        seconds: Int,
        plays: Int,
    ) {
        db().execSQL(
            """
            INSERT INTO daily_track_listening_stats (sourceDeviceId,localDate,trackId,listenedSeconds,playCount)
            VALUES (?,?,?,?,?)
            """.trimIndent(),
            arrayOf<Any?>(source, day, track, seconds, plays),
        )
    }

    private fun db(): SupportSQLiteDatabase = storage.database.openHelper.writableDatabase

    private fun localDate(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atTime(12, 0)
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

    private fun stamp(epochMs: Long): String =
        java.time.Instant
            .ofEpochMilli(epochMs)
            .toString()
}
