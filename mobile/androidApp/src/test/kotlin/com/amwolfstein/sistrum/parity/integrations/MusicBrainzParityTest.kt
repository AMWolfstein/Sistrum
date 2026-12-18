package com.amwolfstein.sistrum.parity.integrations

import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.musicbrainz.LocalMusicBrainzCache
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzArtist
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzArtistQuery
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzCache
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzClock
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzHttpClient
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzHttpResponse
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzMatch
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzRecording
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzRecordingQuery
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzRequest
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzService
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzTransport
import com.amwolfstein.sistrum.musicbrainz.musicBrainzNormalized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class MusicBrainzParityTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var server: FakeHttpServer
    private val artistId = "00000000-0000-4000-8000-000000000001"
    private val recordingId = "00000000-0000-4000-8000-000000000002"

    @Before
    fun setUp() =
        runBlocking {
            root = File(System.getProperty("java.io.tmpdir"), "sistrum-musicbrainz-${System.nanoTime()}").apply { mkdirs() }
            storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
            storage.start()
            server = FakeHttpServer()
        }

    @After
    fun tearDown() {
        storage.close()
        server.close()
        root.deleteRecursively()
    }

    @Test
    @Config(application = com.amwolfstein.sistrum.SistrumApplication::class)
    fun D_DEP_16_application_exposes_one_musicbrainz_service() {
        val app = RuntimeEnvironment.getApplication() as com.amwolfstein.sistrum.SistrumApplication
        assertSame(app.musicBrainz, app.musicBrainz)
        runBlocking { app.musicBrainz.shutdown() }
    }

    @Test
    fun D_DB_23_D_DEP_16_cache_is_keyed_by_request_and_creation_makes_no_request() =
        runBlocking {
            server.responder = { FakeHttpServer.Response(body = artistJson()) }
            val cache = LocalMusicBrainzCache(storage.database)
            val service = MusicBrainzService(cache, MusicBrainzHttpClient(), baseUrl = server.baseUrl, now = { 1_700_000_000_000 })
            awaitStartupCleanup(service)
            assertTrue("creating the service must not request", server.requests.isEmpty())
            val query = MusicBrainzArtistQuery(artistId = artistId)
            assertTrue(service.matchArtist(query) is MusicBrainzMatch.Matched)
            assertEquals(1, server.requests.size)
            assertTrue(service.matchArtist(query) is MusicBrainzMatch.Matched)
            assertEquals("second read comes from the cache", 1, server.requests.size)
            service.shutdown()

            val restarted =
                MusicBrainzService(
                    LocalMusicBrainzCache(storage.database),
                    MusicBrainzHttpClient(),
                    baseUrl = server.baseUrl,
                    now = { 1_700_000_000_000 },
                )
            assertTrue(restarted.matchArtist(query) is MusicBrainzMatch.Matched)
            assertEquals("the cache survives a service restart", 1, server.requests.size)
            restarted.shutdown()
        }

    @Test
    fun D_DB_25_expired_cache_rows_are_deleted_and_negative_cache_expires() =
        runBlocking {
            var now = 1_700_000_000_000L
            val cache = LocalMusicBrainzCache(storage.database)
            val service = MusicBrainzService(cache, MusicBrainzHttpClient(), baseUrl = server.baseUrl, now = { now })
            server.responder = { FakeHttpServer.Response(status = 404, body = "") }
            assertTrue(service.matchArtist(MusicBrainzArtistQuery(artistId = artistId)) is MusicBrainzMatch.NotFound)
            assertEquals(1, server.requests.size)
            service.purgeExpiredCache()
            assertEquals(1, server.requests.size)

            now += 86_400_001
            service.purgeExpiredCache()
            assertEquals(0, cacheRowCount())
            assertTrue(service.matchArtist(MusicBrainzArtistQuery(artistId = artistId)) is MusicBrainzMatch.NotFound)
            assertEquals("the expired miss is fetched again", 2, server.requests.size)
            service.shutdown()
        }

    @Test
    fun D_DEP_16_shared_pool_retries_rate_limits_and_shares_one_request() =
        runBlocking {
            val transport = GatedTransport()
            var clockNow = 0L
            val sleeps = mutableListOf<Long>()
            val clock =
                MusicBrainzClock({ clockNow }, { delay ->
                    clockNow += delay
                    sleeps += delay
                })
            val service =
                MusicBrainzService(
                    MemoryCache(),
                    transport,
                    baseUrl = server.baseUrl,
                    clock = clock,
                    now = { 1_700_000_000_000 },
                )
            val query = MusicBrainzArtistQuery(artistId = artistId)
            coroutineScope {
                val first = async { service.matchArtist(query) }
                withTimeout(5_000) { while (!transport.started.isCompleted) delay(10) }
                val second = async { service.matchArtist(query) }
                transport.release.complete(Unit)
                assertTrue(first.await() is MusicBrainzMatch.Matched)
                assertTrue(second.await() is MusicBrainzMatch.Matched)
            }
            assertEquals("one shared HTTP request", 1, transport.urls.size)
            service.matchArtist(MusicBrainzArtistQuery(artistId = "00000000-0000-4000-8000-000000000099"))
            assertEquals("the pool spaces requests by 1.1s", 1_100L, sleeps.last())
            service.shutdown()
        }

    @Test
    fun D_DEP_16_transient_retry_and_unicode_queries_are_encoded() =
        runBlocking {
            val transport =
                SequenceTransport(
                    listOf(
                        MusicBrainzHttpResponse(503, ByteArray(0), "2"),
                        MusicBrainzHttpResponse(200, "{\"count\":1,\"artists\":[${artistJson()}]}".toByteArray()),
                    ),
                )
            var clockNow = 0L
            val sleeps = mutableListOf<Long>()
            val clock =
                MusicBrainzClock({ clockNow }, { delay ->
                    clockNow += delay
                    sleeps += delay
                })
            val service =
                MusicBrainzService(
                    MemoryCache(),
                    transport,
                    baseUrl = server.baseUrl,
                    clock = clock,
                    now = { 1_700_000_000_000 },
                )
            val arabic = "فرقة موسيقية + Ünïcode"
            val result = service.matchArtist(MusicBrainzArtistQuery(name = arabic))
            assertTrue(result is MusicBrainzMatch.Candidates)
            assertEquals(2, transport.urls.size)
            assertTrue(transport.urls.first().contains("%D9%81%D8%B1%D9%82%D8%A9"))
            assertEquals(2_000L, sleeps.last())
            service.shutdown()
        }

    @Test
    fun D_DOM_29_recording_match_uses_isrc_title_credit_and_duration() =
        runBlocking {
            val studio = recordingJson(recordingId, "Song", 180_000, "Band")
            val liveId = "00000000-0000-4000-8000-000000000003"
            val live = recordingJson(liveId, "Song (Live)", 240_000, "Band")
            val transport =
                SequenceTransport(
                    listOf(
                        MusicBrainzHttpResponse(200, "{\"count\":2,\"recordings\":[$live,$studio]}".toByteArray()),
                    ),
                )
            val service = MusicBrainzService(MemoryCache(), transport, baseUrl = server.baseUrl, now = { 1_700_000_000_000 })
            val query =
                MusicBrainzRecordingQuery(
                    isrc = "US-AAA-24-00001",
                    title = "song",
                    artistNames = listOf("Band"),
                    durationSeconds = 180,
                )
            val result = service.matchRecording(query)
            assertTrue(result is MusicBrainzMatch.Candidates)
            val candidates = (result as MusicBrainzMatch.Candidates).values
            assertEquals(recordingId, candidates.first().id)
            service.shutdown()
        }

    /** Waits for the service's init-time cache cleanup job so the assertions/seed order is deterministic. */
    private suspend fun awaitStartupCleanup(service: MusicBrainzService) {
        val job =
            service.javaClass
                .getDeclaredField("serviceJob")
                .apply { isAccessible = true }
                .get(service) as Job
        withTimeout(5_000) {
            job.children.toList().forEach { it.join() }
        }
    }

    private fun cacheRowCount(): Int =
        storage.database.openHelper.writableDatabase.query("SELECT count(*) FROM musicbrainz_cache").use {
            it.moveToFirst()
            it.getInt(0)
        }

    @Test
    fun D_DB_25_cleanup_runs_during_lookup_and_corrupt_cache_refetches() =
        runBlocking {
            val cache = LocalMusicBrainzCache(storage.database)
            server.responder = { FakeHttpServer.Response(body = artistJson()) }
            val service = MusicBrainzService(cache, MusicBrainzHttpClient(), baseUrl = server.baseUrl, now = { 1_700_000_000_000 })
            awaitStartupCleanup(service)
            val key = MusicBrainzRequest.lookup(MusicBrainzRequest.Entity.Artist, artistId, base = server.baseUrl).key
            cache.save("expired-key", ByteArray(0), 1_700_000_000_000, 1_699_999_999_000)
            cache.save(key, "not json".toByteArray(), 1_700_000_000_000, null)
            assertTrue(service.matchArtist(MusicBrainzArtistQuery(artistId = artistId)) is MusicBrainzMatch.Matched)
            assertEquals("expired rows are deleted during use", 1, server.requests.size)
            assertEquals(
                0,
                storage.database.openHelper.writableDatabase
                    .query(
                        "SELECT count(*) FROM musicbrainz_cache WHERE request_key='expired-key'",
                    ).use {
                        it.moveToFirst()
                        it.getInt(0)
                    },
            )
            val repaired = cache.payload(key, 1_700_000_000_000)
            assertNotNull(repaired)
            assertTrue(repaired!!.toString(Charsets.UTF_8).contains("\"name\":\"Band\""))
            service.shutdown()
        }

    @Test
    fun D_DEP_16_date_retry_after_uses_wall_clock_not_service_uptime() =
        runBlocking {
            val wall = 1_700_000_000_000L
            val formatter =
                SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                }
            val retryAt = formatter.format(java.util.Date(wall + 10_000))
            val transport =
                SequenceTransport(
                    listOf(
                        MusicBrainzHttpResponse(429, ByteArray(0), retryAt),
                        MusicBrainzHttpResponse(200, "{\"count\":1,\"artists\":[${artistJson()}]}".toByteArray()),
                    ),
                )
            var clockNow = 0L
            val sleeps = mutableListOf<Long>()
            val clock =
                MusicBrainzClock(
                    { clockNow },
                    { delay ->
                        clockNow += delay
                        sleeps += delay
                    },
                    wallNowMillis = { wall },
                )
            val service = MusicBrainzService(MemoryCache(), transport, baseUrl = server.baseUrl, clock = clock, now = { wall })
            assertTrue(service.matchArtist(MusicBrainzArtistQuery(name = "Band")) is MusicBrainzMatch.Candidates)
            assertTrue("date Retry-After must be about ten seconds, not decades: ${sleeps.last()}", sleeps.last() in 9_000..11_000)
            service.shutdown()
        }

    @Test
    fun D_DEP_16_close_cancels_active_lookup_and_stores_nothing() =
        runBlocking {
            val transport = GatedTransport()
            val cache = MemoryCache()
            val service = MusicBrainzService(cache, transport, baseUrl = server.baseUrl, now = { 1_700_000_000_000 })
            val caller =
                this.async(kotlinx.coroutines.Dispatchers.Default) {
                    service.matchArtist(MusicBrainzArtistQuery(artistId = artistId))
                }
            withTimeout(5_000) { while (!transport.started.isCompleted) delay(10) }
            service.shutdown()
            var cancelled = false
            try {
                caller.await()
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertTrue(cancelled)
            assertEquals(0, cache.size)
            val afterClose = runCatching { service.matchArtist(MusicBrainzArtistQuery(artistId = artistId)) }.exceptionOrNull()
            assertTrue("no request may be accepted after close", afterClose is CancellationException)
        }

    @Test
    fun D_DEP_16_explicit_purge_after_close_writes_nothing() =
        runBlocking {
            val cache = MemoryCache()
            val service = MusicBrainzService(cache, GatedTransport(), baseUrl = server.baseUrl, now = { 1_700_000_000_000 })
            service.shutdown()
            // Added after close, so only a late purge could remove it.
            cache.save("expired", ByteArray(0), 0, 1)
            service.purgeExpiredCache()
            assertEquals(1, cache.size)
        }

    @Test
    fun D_DOM_29_u0085_next_line_is_whitespace_for_matching() =
        runBlocking {
            val transport =
                SequenceTransport(
                    listOf(MusicBrainzHttpResponse(200, "{\"count\":1,\"artists\":[${artistJson()}]}".toByteArray())),
                )
            val service = MusicBrainzService(MemoryCache(), transport, baseUrl = server.baseUrl, now = { 1_700_000_000_000 })
            val result = service.matchArtist(MusicBrainzArtistQuery(name = "Band\u0085Guest"))
            assertTrue(result is MusicBrainzMatch.Candidates)
            assertFalse("U+0085 must be split away: ${transport.urls.single()}", transport.urls.single().contains("%C2%85"))
            service.shutdown()
        }

    @Test
    fun D_DOM_29_nbsp_inside_artist_name_is_split_as_whitespace() =
        runBlocking {
            val transport =
                SequenceTransport(
                    listOf(MusicBrainzHttpResponse(200, "{\"count\":1,\"artists\":[${artistJson()}]}".toByteArray())),
                )
            val service = MusicBrainzService(MemoryCache(), transport, baseUrl = server.baseUrl, now = { 1_700_000_000_000 })
            val result = service.matchArtist(MusicBrainzArtistQuery(name = "Band\u00A0Guest"))
            assertTrue(result is MusicBrainzMatch.Candidates)
            assertFalse(
                "non-breaking space must be normalized away: ${transport.urls.single()}",
                transport.urls.single().contains("%C2%A0"),
            )
            service.shutdown()
        }

    @Test
    fun D_DOM_29_artist_names_are_compared_with_case_folding() =
        runBlocking {
            val transport =
                SequenceTransport(
                    listOf(MusicBrainzHttpResponse(200, artistJson().replace("\"Band\"", "\"Stra\u00DFe\"").toByteArray())),
                )
            val service = MusicBrainzService(MemoryCache(), transport, baseUrl = server.baseUrl, now = { 1_700_000_000_000 })
            val result = service.matchArtist(MusicBrainzArtistQuery(artistId = artistId, name = "STRASSE"))
            assertTrue("expected a match, got $result", result is MusicBrainzMatch.Matched)
            service.shutdown()
        }

    @Test
    fun D_DOM_29_only_case_width_and_canonical_form_are_ignored() {
        fun same(
            a: String,
            b: String,
        ) = musicBrainzNormalized(a) == musicBrainzNormalized(b)
        assertTrue(same("\uFF21\uFF22\uFF23 \uFF11", "abc 1"))
        assertTrue(same("\uFF76\uFF9E", "\u30AC"))
        assertTrue(same("Beyonce\u0301", "BEYONC\u00C9"))
        assertTrue(same("\u1E9E", "ss"))
        assertFalse(same("Artist \u2460", "Artist 1"))
        assertFalse(same("x\u00B2", "x2"))
        assertFalse(same("\u0131", "i"))
    }

    @Test
    fun D_DEP_16_truncated_musicbrainz_body_resumes_with_an_error() =
        runBlocking {
            server.responder = { FakeHttpServer.Response(body = artistJson(), truncate = true) }
            val error =
                runCatching {
                    withTimeout(5_000) {
                        MusicBrainzHttpClient().send("${server.baseUrl}/ws/2/artist/$artistId?fmt=json")
                    }
                }.exceptionOrNull()
            assertNotNull(error)
            assertFalse("body failure must not look like a timeout", error is kotlinx.coroutines.TimeoutCancellationException)
        }

    private class MemoryCache : MusicBrainzCache {
        private val values = mutableMapOf<String, Pair<ByteArray, Long?>>()
        val size: Int get() = values.size

        override suspend fun payload(
            key: String,
            nowMillis: Long,
        ): ByteArray? = values[key]?.takeIf { it.second == null || it.second!! > nowMillis }?.first

        override suspend fun save(
            key: String,
            payload: ByteArray,
            nowMillis: Long,
            expiresAtMillis: Long?,
        ) {
            values[key] = payload to expiresAtMillis
        }

        override suspend fun deleteExpired(nowMillis: Long) {
            values.entries.removeAll { it.value.second != null && it.value.second!! <= nowMillis }
        }

        override suspend fun delete(key: String) {
            values.remove(key)
        }
    }

    private inner class GatedTransport : MusicBrainzTransport {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val urls = CopyOnWriteArrayList<String>()

        override suspend fun send(url: String): MusicBrainzHttpResponse {
            urls += url
            started.complete(Unit)
            release.await()
            return MusicBrainzHttpResponse(200, artistJson().toByteArray())
        }
    }

    private class SequenceTransport(
        private val responses: List<MusicBrainzHttpResponse>,
    ) : MusicBrainzTransport {
        val urls = CopyOnWriteArrayList<String>()

        override suspend fun send(url: String): MusicBrainzHttpResponse {
            urls += url
            return responses[(urls.size - 1).coerceAtMost(responses.lastIndex)]
        }
    }

    private fun artistJson() =
        """
        {"id":"$artistId","name":"Band","aliases":[{"name":"Alias"}],"disambiguation":"group"}
    """.trimIndent()

    private fun recordingJson(
        id: String,
        title: String,
        length: Int,
        artist: String,
    ) = """
        {"id":"$id","title":"$title","length":$length,"artist-credit":[
          {"artist":{"id":"$artistId","name":"$artist"},"name":"$artist","joinphrase":""}
        ]}
    """.trimIndent()
}
