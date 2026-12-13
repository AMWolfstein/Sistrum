package me.misa198.airmedy.parity.integrations

import android.net.Uri
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.misa198.airmedy.lastfm.InMemoryLastFmSessionStore
import me.misa198.airmedy.lastfm.KeystoreLastFmSessionStore
import me.misa198.airmedy.lastfm.LastFmApi
import me.misa198.airmedy.lastfm.LastFmHttpApi
import me.misa198.airmedy.lastfm.LastFmPlaybackEvent
import me.misa198.airmedy.lastfm.LastFmScrobbleTracker
import me.misa198.airmedy.lastfm.LastFmService
import me.misa198.airmedy.lastfm.LastFmSession
import me.misa198.airmedy.lastfm.LastFmSessionCipher
import me.misa198.airmedy.lastfm.LastFmStatus
import me.misa198.airmedy.library.storage.AirmedyStorage
import me.misa198.airmedy.library.storage.LocalLibraryRepository
import me.misa198.airmedy.lastfm.LastFmTrack
import me.misa198.airmedy.player.qualifiesPlayback
import me.misa198.airmedy.sync.AndroidLibrarySyncStore
import me.misa198.airmedy.lastfm.LastFmCatalog
import me.misa198.airmedy.lastfm.lastFmSignature
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class LastFmParityTest {
    private lateinit var scope: CoroutineScope
    private lateinit var server: FakeHttpServer

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        server = FakeHttpServer()
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.close()
    }

    @Test
    fun D_DOM_29_D_LST_19_D_LST_20_D_LST_21_thresholds_repeat_and_skip() {
        val tracker = LastFmScrobbleTracker().apply { start("short") }
        assertEquals(listOf(LastFmPlaybackEvent.NowPlaying), tracker.update("short", 3_000, 30_000, true))
        assertEquals(emptyList<LastFmPlaybackEvent>(), tracker.update("short", 30_000, 30_000, true))
        assertTrue("the shared history counter keeps its >=30s rule", qualifiesPlayback(30_000, 30_000))

        tracker.start("long")
        assertEquals(emptyList<LastFmPlaybackEvent>(), tracker.update("long", 2_999, 600_000, true))
        assertEquals(listOf(LastFmPlaybackEvent.NowPlaying), tracker.update("long", 3_000, 600_000, true))
        assertEquals(emptyList<LastFmPlaybackEvent>(), tracker.update("long", 239_999, 600_000, true))
        assertEquals(listOf(LastFmPlaybackEvent.Scrobble), tracker.update("long", 240_000, 600_000, true))
        assertTrue(tracker.update("long", 300_000, 600_000, true).isEmpty())

        tracker.start("repeat")
        assertEquals(listOf(LastFmPlaybackEvent.NowPlaying), tracker.update("repeat", 3_000, 100_000, true))
        assertEquals(listOf(LastFmPlaybackEvent.Scrobble), tracker.update("repeat", 50_000, 100_000, true))
        tracker.start("repeat")
        assertEquals(listOf(LastFmPlaybackEvent.NowPlaying), tracker.update("repeat", 3_000, 100_000, true))
        assertEquals(listOf(LastFmPlaybackEvent.Scrobble), tracker.update("repeat", 50_000, 100_000, true))
    }

    @Test
    fun D_LST_22_fifo_of_64_waits_for_session_and_drops_newest_when_full() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val store = object : me.misa198.airmedy.lastfm.LastFmSessionStore {
            override suspend fun load(): LastFmSession {
                gate.await()
                return LastFmSession("listener", "sk")
            }
            override suspend fun save(session: LastFmSession) = Unit
            override suspend fun delete() = Unit
        }
        val api = RecordingApi()
        val service = LastFmService(
            api = api,
            store = store,
            resolveTrack = { id -> LastFmTrack(id, "T$id", "A") },
            scope = scope,
        )
        repeat(70) { index ->
            service.startPlayback("t$index")
            service.reportPlayback(LastFmTrack("t$index", "T$index", "A"), 3_000, 100_000)
        }
        gate.complete(Unit)
        withTimeout(5_000) { while (api.nowPlaying.size < 64) delay(10) }
        delay(100)
        assertEquals(64, api.nowPlaying.size)
        assertEquals("t0", api.nowPlaying.first())
        assertEquals("t63", api.nowPlaying.last())
        service.shutdown()
    }

    @Test
    fun D_LST_23_api_failure_does_not_block_the_next_submission_or_history() = runBlocking {
        val api = RecordingApi(failuresRemaining = 1)
        val service = LastFmService(
            api = api,
            store = InMemoryLastFmSessionStore(LastFmSession("listener", "sk")),
            resolveTrack = { id -> LastFmTrack(id, "T", "A") },
            scope = scope,
        )
        service.startPlayback("one")
        service.reportPlayback(LastFmTrack("one", "T", "A"), 3_000, 100_000)
        service.startPlayback("two")
        service.reportPlayback(LastFmTrack("two", "T", "A"), 3_000, 100_000)
        withTimeout(5_000) { while (api.attempts.get() < 2) delay(10) }
        assertEquals(2, api.attempts.get())
        assertTrue(api.nowPlaying.contains("two"))
        service.shutdown()
    }

    @Test
    fun D_LST_24_favorite_changes_send_love_and_unlove_through_the_queue() = runBlocking {
        val api = RecordingApi()
        val service = LastFmService(
            api = api,
            store = InMemoryLastFmSessionStore(LastFmSession("listener", "sk")),
            resolveTrack = { id -> LastFmTrack(id, "T", "A") },
            scope = scope,
        )
        service.favoriteChanged("track", true)
        service.favoriteChanged("track", false)
        withTimeout(5_000) { while (api.loved.size < 2) delay(10) }
        assertEquals(listOf("love:true", "love:false"), api.loved)
        service.shutdown()
    }

    @Test
    fun D_APP_16_callback_needs_a_pending_connect_and_stores_the_session() = runBlocking {
        val api = RecordingApi()
        val store = InMemoryLastFmSessionStore()
        val service = LastFmService(api, store, { null }, scope = scope)
        withTimeout(5_000) { while (service.status.value.working) delay(10) }
        service.completeAuthorization(Uri.parse("airmedy://auth?token=unexpected"))
        assertEquals("", service.status.value.username)

        assertNotNull(service.authorizationUrl())
        service.completeAuthorization(Uri.parse("airmedy://auth?token=abc123"))
        withTimeout(5_000) { while (!service.status.value.connected) delay(10) }
        assertEquals("listener", service.status.value.username)
        assertEquals("sk", store.load()?.key)
        service.shutdown()
    }

    @Test
    fun D_DEP_15_signed_post_escapes_unicode_and_never_logs_the_session() {
        server.responder = { request ->
            if (request.query.contains("auth.getSession")) {
                FakeHttpServer.Response(body = """{"session":{"name":"listener","key":"sk"}}""")
            } else {
                FakeHttpServer.Response(body = """{"scrobbles":{"@attr":{"ignored":0}}}""")
            }
        }
        runBlocking {
            val api = LastFmHttpApi(
                me.misa198.airmedy.lastfm.LastFmCredentials("key", "secret"),
                apiBase = server.baseUrl + "/2.0/",
                authBase = server.baseUrl + "/auth/",
            )
            val session = api.session("token")
            assertEquals("sk", session.key)
            api.scrobble(
                LastFmTrack("id", "1+1=2 Ünïcode", "AC/DC & Friends", duration = 215),
                startedAtSeconds = 1_700_000_000,
                session = session,
            )
        }
        val auth = server.requests.first { it.query.contains("auth.getSession") }
        assertTrue(auth.query.contains("api_sig="))
        val scrobble = server.requests.first { it.method == "POST" }
        assertTrue(scrobble.body.contains("artist=AC%2FDC%20%26%20Friends"))
        assertTrue(scrobble.body.contains("track=1%2B1%3D2%20%C3%9Cn%C3%AFcode"))
        assertTrue(scrobble.body.contains("timestamp=1700000000"))
        assertFalse(scrobble.body.contains("secret"))
        assertFalse(scrobble.body.contains("token"))
        assertTrue(scrobble.body.contains("api_sig="))
        assertEquals(
            lastFmSignature(
                mapOf("method" to "track.scrobble", "api_key" to "key", "sk" to "sk",
                    "artist" to "AC/DC & Friends", "track" to "1+1=2 Ünïcode", "duration" to "215",
                    "timestamp" to "1700000000"),
                "secret",
            ),
            scrobble.body.split("&").first { it.startsWith("api_sig=") }.substringAfter("="),
        )
    }

    @Test
    fun D_DEP_25_session_store_round_trip_uses_the_injected_cipher() = runBlocking {
        val cipher = FakeCipher()
        val store = KeystoreLastFmSessionStore(RuntimeEnvironment.getApplication(), cipher)
        store.delete()
        store.save(LastFmSession("مستمع", "session-key"))
        assertEquals(1, cipher.encrypts)
        assertEquals(LastFmSession("مستمع", "session-key"), store.load())
        assertEquals(1, cipher.decrypts)
        store.delete()
        assertEquals(null, store.load())
    }

    @Test
    fun D_APP_16_exchange_runs_on_service_scope_survives_recreation_and_reports_bad_token() = runBlocking {
        val api = BlockingSessionApi()
        val store = InMemoryLastFmSessionStore()
        val service = LastFmService(api, store, { null }, scope = scope)
        withTimeout(5_000) { while (service.status.value.working) delay(10) }
        assertNotNull(service.authorizationUrl())
        val caller = Thread.currentThread()
        service.completeAuthorization(Uri.parse("airmedy://auth?token=good"))
        service.completeAuthorization(Uri.parse("airmedy://auth?token=good"))
        withTimeout(5_000) { while (!api.started.isCompleted) delay(10) }
        assertNotEquals(caller, api.thread)
        api.release.complete(Unit)
        withTimeout(5_000) { while (!service.status.value.connected) delay(10) }
        assertEquals(1, api.tokens.size)
        assertFalse(service.status.value.working)

        service.disconnect()
        val malformed = LastFmService(RecordingApi(), InMemoryLastFmSessionStore(), { null }, scope = scope)
        withTimeout(5_000) { while (malformed.status.value.working) delay(10) }
        assertNotNull(malformed.authorizationUrl())
        malformed.completeAuthorization(Uri.parse("airmedy://auth?token=bad token"))
        withTimeout(5_000) { while (malformed.status.value.working) delay(10) }
        assertTrue(malformed.status.value.failed)
        assertFalse(malformed.status.value.connected)
        service.shutdown()
        malformed.shutdown()
    }

    @Test
    fun D_LST_19_D_LST_20_D_LST_24_local_library_track_resolves_without_a_sync_plan() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "airmedy-lastfm-catalog-${System.nanoTime()}").apply { mkdirs() }
        val storage = AirmedyStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
        try {
            storage.start()
            val db = storage.database.openHelper.writableDatabase
            db.execSQL(
                "INSERT INTO tracks (id,path,title,sort_title,file_size,mtime,created_at,updated_at,duration) " +
                    "VALUES ('local','/Music/local.mp3','Local Song','Local Song',0,0,'2026-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z',200)",
            )
            db.execSQL(
                "INSERT INTO artists (id,name,sort_name,normalization_key,created_at,updated_at) " +
                    "VALUES ('artist','Artist','Artist','artist','2026-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')",
            )
            db.execSQL("INSERT INTO track_artists (track_id,artist_id,position) VALUES ('local','artist',0)")
            val catalog = LastFmCatalog(
                LocalLibraryRepository(storage.database),
                AndroidLibrarySyncStore(storage.database, root),
            )
            val track = catalog.resolve("local")
            assertNotNull(track)
            assertEquals("Local Song", track!!.title)
            assertEquals("Artist", track.artist)
        } finally {
            storage.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun D_LST_19_D_LST_21_recovery_does_not_repeat_a_now_playing() = runBlocking {
        val api = RecordingApi()
        val service = LastFmService(
            api,
            InMemoryLastFmSessionStore(LastFmSession("listener", "sk")),
            { id -> LastFmTrack(id, "T", "A", duration = 100) },
            scope = scope,
        )
        withTimeout(5_000) { while (service.status.value.working) delay(10) }
        service.startPlayback("track", 0)
        service.reportPlayback(LastFmTrack("track", "T", "A", duration = 100), 3_000, 100_000)
        withTimeout(5_000) { while (api.nowPlaying.size < 1) delay(10) }
        service.startPlayback("track", 500, newAttempt = false)
        service.reportPlayback(LastFmTrack("track", "T", "A", duration = 100), 3_000, 100_000)
        delay(100)
        assertEquals(1, api.nowPlaying.size)
        service.shutdown()
    }

    @Test
    fun D_LST_19_D_LST_21_restored_position_waits_for_a_confirmed_start() = runBlocking {
        val api = RecordingApi()
        val service = LastFmService(
            api,
            InMemoryLastFmSessionStore(LastFmSession("listener", "sk")),
            { id -> LastFmTrack(id, "T", "A", duration = 100) },
            scope = scope,
        )
        withTimeout(5_000) { while (service.status.value.working) delay(10) }
        service.startPlayback("track", 60_000)
        service.reportPlayback(LastFmTrack("track", "T", "A", duration = 100), 60_000, 100_000)
        delay(100)
        assertEquals(0, api.scrobbles.get())
        assertEquals(0, api.nowPlaying.size)
        service.seek(60_000)
        service.reportPlayback(LastFmTrack("track", "T", "A", duration = 100), 60_000, 100_000)
        withTimeout(5_000) { while (api.scrobbles.get() < 1) delay(10) }
        assertEquals(1, api.nowPlaying.size)
        assertEquals(1, api.scrobbles.get())
        service.shutdown()
    }

    @Test
    fun D_LST_21_seek_to_end_does_not_scrobble_or_repeat_now_playing() = runBlocking {
        val api = RecordingApi()
        val service = LastFmService(
            api,
            InMemoryLastFmSessionStore(LastFmSession("listener", "sk")),
            { id -> LastFmTrack(id, "T", "A", duration = 100) },
            scope = scope,
        )
        withTimeout(5_000) { while (service.status.value.working) delay(10) }
        service.startPlayback("track", 0)
        service.reportPlayback(LastFmTrack("track", "T", "A", duration = 100), 3_000, 100_000)
        withTimeout(5_000) { while (api.nowPlaying.size < 1) delay(10) }
        service.reportPlayback(LastFmTrack("track", "T", "A", duration = 100), 100_000, 100_000)
        delay(100)
        assertEquals(1, api.nowPlaying.size)
        assertEquals(0, api.scrobbles.get())
        service.shutdown()
    }

    @Test
    fun D_LST_24_favorite_update_boundary_sends_love_once_per_source() = runBlocking {
        val api = RecordingApi()
        val service = LastFmService(
            api,
            InMemoryLastFmSessionStore(LastFmSession("listener", "sk")),
            { id -> LastFmTrack(id, "T", "A") },
            scope = scope,
        )
        withTimeout(5_000) { while (service.status.value.working) delay(10) }
        var localWrites = 0
        var legacyWrites = 0
        val updates = me.misa198.airmedy.library.playlists.FavoriteUpdates(
            localTrackIds = { ids -> if ("local" in ids) setOf("local") else emptySet() },
            updateLocal = { id, favorite ->
                localWrites += 1
                service.favoriteChanged(id, favorite)
                true
            },
            updateLegacy = { _, _ -> legacyWrites += 1 },
            onLegacyUpdated = { id, favorite -> service.favoriteChanged(id, favorite) },
        )
        updates.set("local", true)
        updates.set("sync", false)
        withTimeout(5_000) { while (api.loved.size < 2) delay(10) }
        assertEquals(1, localWrites)
        assertEquals(1, legacyWrites)
        assertEquals(listOf("love:true", "love:false"), api.loved)
        service.shutdown()
    }

    @Test
    fun D_LST_22_D_LST_19_disconnect_cancels_and_binds_queue_to_the_old_account() = runBlocking {
        val api = AccountApi()
        val store = InMemoryLastFmSessionStore(LastFmSession("one", "a"))
        val service = LastFmService(api, store, { id -> LastFmTrack(id, "T", "A") }, scope = scope)
        withTimeout(5_000) { while (!service.status.value.connected) delay(10) }
        service.startPlayback("old")
        service.reportPlayback(LastFmTrack("old", "T", "A"), 3_000, 100_000)
        withTimeout(5_000) { while (!api.started.isCompleted) delay(10) }
        service.favoriteChanged("queued", true)
        service.disconnect()
        assertFalse(service.status.value.connected)
        assertNotNull(service.authorizationUrl())
        service.completeAuthorization(Uri.parse("airmedy://auth?token=b"))
        api.release.complete(Unit)
        withTimeout(5_000) { while (!service.status.value.connected) delay(10) }
        delay(100)
        assertTrue("old in-flight item must not reach account b", api.sessions.none { it == "b" })
        service.shutdown()
    }

    @Test
    fun D_LST_22_D_APP_16_disconnect_waits_for_in_flight_connect() = runBlocking {
        val api = BlockingSessionApi()
        val store = InMemoryLastFmSessionStore()
        val service = LastFmService(api, store, { null }, scope = scope)
        withTimeout(5_000) { while (service.status.value.working) delay(10) }
        assertNotNull(service.authorizationUrl())
        service.completeAuthorization(Uri.parse("airmedy://auth?token=good"))
        withTimeout(5_000) { while (!api.started.isCompleted) delay(10) }
        val disconnect = this.async(Dispatchers.Default) { service.disconnect() }
        delay(100)
        assertFalse("disconnect must wait for the token exchange", disconnect.isCompleted)
        api.release.complete(Unit)
        disconnect.await()
        assertFalse(service.status.value.connected)
        assertEquals(null, store.load())
        service.shutdown()
    }

    @Test
    fun D_APP_16_disconnect_is_failure_safe_and_partial_session_is_not_half_connected() = runBlocking {
        val api = RecordingApi()
        val failingDelete = object : me.misa198.airmedy.lastfm.LastFmSessionStore {
            override suspend fun load() = LastFmSession("listener", "sk")
            override suspend fun save(session: LastFmSession) = Unit
            override suspend fun delete() = error("delete failed")
            override suspend fun avatarPath(): String? = error("avatar failed")
        }
        val service = LastFmService(api, failingDelete, { id -> LastFmTrack(id, "T", "A") }, scope = scope)
        withTimeout(5_000) { while (service.status.value.working) delay(10) }
        assertTrue(service.status.value.connected)
        assertEquals("listener", service.status.value.username)
        service.favoriteChanged("track", true)
        withTimeout(5_000) { while (api.loved.isEmpty()) delay(10) }
        service.disconnect()
        assertTrue("the published state must match the session the next launch loads", service.status.value.connected)
        assertEquals("listener", service.status.value.username)
        assertTrue("delete failure is reported, not thrown", service.status.value.failed)
        assertEquals("listener", failingDelete.load()?.username)
        service.shutdown()
    }

    @Test
    fun D_APP_16_truncated_body_and_bad_json_resume_with_an_error() = runBlocking {
        server.responder = { FakeHttpServer.Response(body = "{\"session\":{\"name\":\"listener\",\"key\":\"sk\"}}", truncate = true) }
        val api = LastFmHttpApi(
            me.misa198.airmedy.lastfm.LastFmCredentials("key", "secret"),
            apiBase = server.baseUrl + "/2.0/",
            authBase = server.baseUrl + "/auth/",
        )
        val truncated = runCatching { withTimeout(5_000) { api.session("token") } }.exceptionOrNull()
        assertNotNull(truncated)
        assertFalse("body failure must not look like a timeout", truncated is kotlinx.coroutines.TimeoutCancellationException)

        server.responder = { FakeHttpServer.Response(body = "{\"session\":\"not-an-object\"}") }
        val badShape = runCatching { withTimeout(5_000) { api.session("token") } }.exceptionOrNull()
        assertNotNull(badShape)
        assertFalse(badShape is kotlinx.coroutines.TimeoutCancellationException)
    }

    @Test
    fun D_LST_22_a_second_disconnect_cannot_drop_the_next_authorization() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val deletes = AtomicInteger()
        val memory = InMemoryLastFmSessionStore(LastFmSession("listener", "sk"))
        val store = object : me.misa198.airmedy.lastfm.LastFmSessionStore by memory {
            override suspend fun delete() {
                deletes.incrementAndGet()
                gate.await()
                memory.delete()
            }
        }
        val service = LastFmService(RecordingApi(), store, { null }, scope = scope)
        withTimeout(5_000) { while (!service.status.value.connected) delay(10) }
        service.requestDisconnect()
        service.requestDisconnect()
        withTimeout(5_000) { while (deletes.get() < 1) delay(10) }
        assertTrue("the button is busy while the session is being removed", service.status.value.working)
        gate.complete(Unit)
        withTimeout(5_000) { while (service.status.value.connected) delay(10) }
        assertNotNull(service.authorizationUrl())
        delay(100)
        service.completeAuthorization(Uri.parse("airmedy://auth?token=good"))
        withTimeout(5_000) { while (!service.status.value.connected) delay(10) }
        assertEquals(1, deletes.get())
        service.shutdown()
    }

    @Test
    fun D_LST_23_failed_avatar_save_does_not_escape_the_service() = runBlocking {
        val escaped = CopyOnWriteArrayList<Throwable>()
        val attempted = CompletableDeferred<Unit>()
        val handled = CoroutineScope(
            SupervisorJob() + Dispatchers.IO +
                kotlinx.coroutines.CoroutineExceptionHandler { _, error -> escaped += error },
        )
        val memory = InMemoryLastFmSessionStore(LastFmSession("listener", "sk"))
        val store = object : me.misa198.airmedy.lastfm.LastFmSessionStore by memory {
            override suspend fun setAvatarPath(path: String?) {
                attempted.complete(Unit)
                error("disk full")
            }
        }
        val api = object : LastFmApi by RecordingApi() {
            override suspend fun avatarUrl(username: String) = "https://example.invalid/a.png"
        }
        val downloader = object : me.misa198.airmedy.lastfm.LastFmAvatarDownloader {
            override suspend fun download(url: String): String = "/nonexistent/avatar"
        }
        val service = LastFmService(api, store, { null }, downloader, scope = handled)
        withTimeout(5_000) { attempted.await() }
        delay(200)
        assertEquals(emptyList<Throwable>(), escaped.toList())
        assertTrue(service.status.value.connected)
        service.shutdown()
        handled.cancel()
    }

    @Test
    fun D_APP_16_numeric_session_fields_are_an_invalid_response() = runBlocking {
        server.responder = { FakeHttpServer.Response(body = "{\"session\":{\"name\":123,\"key\":456}}") }
        val api = LastFmHttpApi(
            me.misa198.airmedy.lastfm.LastFmCredentials("key", "secret"),
            apiBase = server.baseUrl + "/2.0/",
            authBase = server.baseUrl + "/auth/",
        )
        val failure = runCatching { api.session("token") }.exceptionOrNull()
        assertTrue("got $failure", failure is me.misa198.airmedy.lastfm.LastFmError)
    }

    private class BlockingSessionApi : LastFmApi {
        val tokens = CopyOnWriteArrayList<String>()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        @Volatile var thread: Thread? = null
        override val isConfigured = true
        override fun authorizationUrl(callback: String) = "https://last.fm/auth?cb=$callback"
        override suspend fun session(token: String): LastFmSession {
            tokens += token
            thread = Thread.currentThread()
            started.complete(Unit)
            release.await()
            return LastFmSession("listener", "sk")
        }
        override suspend fun avatarUrl(username: String): String? = null
        override suspend fun updateNowPlaying(track: LastFmTrack, session: LastFmSession) = Unit
        override suspend fun scrobble(track: LastFmTrack, startedAtSeconds: Long, session: LastFmSession) = Unit
        override suspend fun setLoved(loved: Boolean, track: LastFmTrack, session: LastFmSession) = Unit
    }

    private class AccountApi : LastFmApi {
        val sessions = CopyOnWriteArrayList<String>()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        override val isConfigured = true
        override fun authorizationUrl(callback: String) = "https://last.fm/auth?cb=$callback"
        override suspend fun session(token: String) = LastFmSession(if (token == "b") "two" else "one", token)
        override suspend fun avatarUrl(username: String): String? = null
        override suspend fun updateNowPlaying(track: LastFmTrack, session: LastFmSession) {
            sessions += session.key
            started.complete(Unit)
            release.await()
        }
        override suspend fun scrobble(track: LastFmTrack, startedAtSeconds: Long, session: LastFmSession) = Unit
        override suspend fun setLoved(loved: Boolean, track: LastFmTrack, session: LastFmSession) = Unit
    }

    @Test
    @Config(application = me.misa198.airmedy.AirmedyApplication::class)
    fun D_DEP_16_application_exposes_one_lastfm_and_musicbrainz_service() {
        val app = RuntimeEnvironment.getApplication() as me.misa198.airmedy.AirmedyApplication
        assertSame(app.lastFm, app.lastFm)
        assertSame(app.musicBrainz, app.musicBrainz)
        runBlocking { app.musicBrainz.shutdown() }
        app.lastFm.shutdown()
    }

    private class FakeCipher : LastFmSessionCipher {
        var encrypts = 0
        var decrypts = 0
        override fun encrypt(value: String): ByteArray {
            encrypts += 1
            return value.reversed().toByteArray()
        }
        override fun decrypt(value: ByteArray): String {
            decrypts += 1
            return value.toString(Charsets.UTF_8).reversed()
        }
    }

    private class RecordingApi(
        private val failuresRemaining: Int = 0,
    ) : LastFmApi {
        val nowPlaying = CopyOnWriteArrayList<String>()
        val loved = CopyOnWriteArrayList<String>()
        val scrobbles = AtomicInteger()
        val attempts = AtomicInteger()
        private var failures = failuresRemaining
        override val isConfigured: Boolean = true

        override fun authorizationUrl(callback: String): String = "https://last.fm/auth?cb=$callback"

        override suspend fun session(token: String): LastFmSession = LastFmSession("listener", "sk")

        override suspend fun avatarUrl(username: String): String? = null

        override suspend fun updateNowPlaying(track: LastFmTrack, session: LastFmSession) {
            attempts.incrementAndGet()
            if (failures > 0) {
                failures -= 1
                error("fake failure")
            }
            nowPlaying += track.id
        }

        override suspend fun scrobble(track: LastFmTrack, startedAtSeconds: Long, session: LastFmSession) {
            scrobbles.incrementAndGet()
            attempts.incrementAndGet()
            if (failures > 0) {
                failures -= 1
                error("fake failure")
            }
        }

        override suspend fun setLoved(loved: Boolean, track: LastFmTrack, session: LastFmSession) {
            attempts.incrementAndGet()
            if (failures > 0) {
                failures -= 1
                error("fake failure")
            }
            this.loved += "love:$loved"
        }
    }
}
