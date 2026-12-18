package com.amwolfstein.sistrum.parity.plugins

import com.amwolfstein.sistrum.artistartwork.AndroidArtistArtworkPluginStore
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkCandidate
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkImageDownload
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkManifest
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPlugin
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginService
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginSettings
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginStatus
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginStore
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkProvider
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkProviderPreference
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkQuery
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkSource
import com.amwolfstein.sistrum.artistartwork.LuaArtistArtworkRuntime
import com.amwolfstein.sistrum.artistartwork.MaxArtistManifestBytes
import com.amwolfstein.sistrum.artistartwork.OkHttpArtistArtworkDownload
import com.amwolfstein.sistrum.artistartwork.WikimediaPluginId
import com.amwolfstein.sistrum.artistartwork.validArtistHomepage
import com.amwolfstein.sistrum.library.artwork.ArtistArtworkKeys
import com.amwolfstein.sistrum.lyrics.LyricsPluginException
import com.amwolfstein.sistrum.lyrics.PluginHttp
import com.amwolfstein.sistrum.lyrics.PluginHttpResponse
import com.amwolfstein.sistrum.lyrics.readBounded
import com.amwolfstein.sistrum.lyrics.readPluginArchive
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzCache
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzHttpResponse
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzService
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzTransport
import com.amwolfstein.sistrum.parity.support.requireHostLyricsLibrary
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

class ArtistArtworkParityTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun D_ART_18_D_ART_23_manifest_type_hosts_and_wikimedia_contract() {
        val bundle = File(checkNotNull(System.getProperty("sistrum.artistArtwork.bundle")))
        val manifest =
            ArtistArtworkManifest.read(
                File(bundle, "wikimedia/plugin.json").readBytes(),
                WikimediaPluginId,
            )
        assertEquals(WikimediaPluginId, manifest.id)
        assertEquals("Wikimedia", manifest.name)
        assertTrue(manifest.requiresMusicBrainz)
        assertEquals(listOf("www.wikidata.org", "commons.wikimedia.org"), manifest.allowedHosts)
        assertEquals(listOf("upload.wikimedia.org", "thumb.wikimedia.org"), manifest.imageHosts)

        assertThrows(IllegalArgumentException::class.java) {
            ArtistArtworkManifest.read(
                File(bundle, "wikimedia/plugin.json").readBytes().copyOf().let {
                    it.decodeToString().replace("artist_artwork_provider", "lyrics_provider").encodeToByteArray()
                },
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ArtistArtworkManifest.read(ByteArray(MaxArtistManifestBytes + 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ArtistArtworkManifest.read(
                File(bundle, "wikimedia/plugin.json")
                    .readBytes()
                    .decodeToString()
                    .replace("\"min_interval_ms\": 1000", "\"min_interval_ms\": 0")
                    .replace("upload.wikimedia.org", "bad host")
                    .encodeToByteArray(),
            )
        }
        assertEquals(null, validArtistHomepage("file:///tmp/x"))
        assertEquals("https://example.com/x", validArtistHomepage("https://example.com/x"))
    }

    @Test
    fun D_ART_19_D_ART_20_search_caps_candidates_and_image_hosts_are_explicit(): Unit =
        runBlocking {
            val imageHosts = listOf("upload.wikimedia.org")
            val provider =
                object : ArtistArtworkProvider {
                    override val name = "custom"
                    override val requiresMusicBrainz = false
                    override val imageHosts = imageHosts
                    override val allowedHosts = listOf("example.com")
                    override val rateLimits = emptyMap<String, Long>()

                    override suspend fun search(query: ArtistArtworkQuery): List<ArtistArtworkCandidate> =
                        (1..60).map {
                            ArtistArtworkCandidate(
                                artistName = "Artist",
                                externalID = "id$it",
                                imageURL = "https://upload.wikimedia.org/$it.jpg",
                                sourceURL = "https://example.com/$it",
                            )
                        }
                }
            val service =
                service(
                    listOf(provider),
                    ArtistArtworkMemorySettings(ArtistArtworkProviderPreference("custom", true)),
                )
            val result = service.searchArtwork("Artist")
            assertTrue(result.hasEnabledProviders)
            assertEquals(50, result.results.size)
            assertEquals(imageHosts, result.results.first().imageHosts)
            assertTrue(result.results.all { it.candidate.imageURL.startsWith("https://upload.wikimedia.org/") })
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking {
                    OkHttpArtistArtworkDownload().download("https://evil.example/a.jpg", imageHosts)
                }
            }
        }

    @Test
    fun D_ART_21_install_appends_a_new_provider_and_remove_compacts_the_order() =
        runBlocking {
            val store =
                object : ArtistArtworkPluginStore {
                    var installed = false

                    override suspend fun inspect(id: String) =
                        ArtistArtworkPlugin(
                            id,
                            if (id == "custom") "custom" else id,
                            status =
                                if (id == "custom" &&
                                    installed
                                ) {
                                    ArtistArtworkPluginStatus.Ready
                                } else {
                                    ArtistArtworkPluginStatus.Missing
                                },
                        )

                    override suspend fun provider(id: String): ArtistArtworkProvider = error("not used")

                    override suspend fun install(archive: ByteArray): String {
                        installed = true
                        return "custom"
                    }

                    override suspend fun remove(id: String) { }
                }
            val settings = ArtistArtworkMemorySettings()
            val service =
                ArtistArtworkPluginService(
                    store,
                    settings,
                    fakeMusicBrainz(),
                    ArtistArtworkImageDownload { _, _ -> byteArrayOf(1) },
                )
            service.install(byteArrayOf(1))
            assertEquals(listOf(WikimediaPluginId, "custom"), settings.providers.map { it.id })
            service.remove("custom")
            assertEquals(listOf(WikimediaPluginId), settings.providers.map { it.id })
        }

    @Test
    fun D_ART_21_D_DB_22_management_is_serialized_and_failed_install_save_rolls_back(): Unit =
        runBlocking {
            val initial =
                listOf(
                    ArtistArtworkProviderPreference("custom", true),
                    ArtistArtworkProviderPreference(WikimediaPluginId, true),
                )
            val settings = SlowArtistArtworkSettings(initial)
            val service =
                ArtistArtworkPluginService(
                    FakeArtistStore(),
                    settings,
                    fakeMusicBrainz(),
                    ArtistArtworkImageDownload { _, _ -> byteArrayOf(1) },
                )
            val first =
                async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    service.setEnabled("custom", false)
                }
            withTimeout(5_000) { settings.entered.await() }
            val second =
                async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    service.setEnabled(WikimediaPluginId, false)
                }
            settings.release.complete(Unit)
            listOf(first, second).awaitAll()
            assertEquals(listOf(false, false), settings.providers.map { it.enabled })

            val removed = CopyOnWriteArrayList<String>()
            val failingSettings =
                object : ArtistArtworkPluginSettings {
                    var providers = mutableListOf<ArtistArtworkProviderPreference>()

                    override suspend fun automaticFetchEnabled() = false

                    override suspend fun setAutomaticFetchEnabled(enabled: Boolean) = Unit

                    override suspend fun providerPreferences() = providers.toList()

                    override suspend fun saveProviderPreferences(providers: List<ArtistArtworkProviderPreference>): Unit =
                        throw IllegalStateException("settings unavailable")
                }
            val installingStore =
                object : ArtistArtworkPluginStore {
                    override suspend fun inspect(id: String) = ArtistArtworkPlugin(id, id)

                    override suspend fun provider(id: String): ArtistArtworkProvider = error("not used")

                    override suspend fun install(archive: ByteArray) = "custom"

                    override suspend fun remove(id: String) {
                        removed += id
                    }
                }
            val installing =
                ArtistArtworkPluginService(
                    installingStore,
                    failingSettings,
                    fakeMusicBrainz(),
                    ArtistArtworkImageDownload { _, _ -> byteArrayOf(1) },
                )
            assertThrows(IllegalStateException::class.java) { runBlocking { installing.install(byteArrayOf(1)) } }
            assertEquals(listOf("custom"), removed)
        }

    @Test
    fun D_ART_21_D_ART_22_G_24_order_install_remove_enable_and_manual_wins(): Unit =
        runBlocking {
            val provider =
                object : ArtistArtworkProvider {
                    override val name = "custom"
                    override val requiresMusicBrainz = false
                    override val imageHosts = listOf("img.example.com")
                    override val allowedHosts = listOf("example.com")
                    override val rateLimits = emptyMap<String, Long>()

                    override suspend fun search(query: ArtistArtworkQuery) =
                        listOf(ArtistArtworkCandidate("Artist", "id", "https://img.example.com/a.jpg", "https://example.com/a"))
                }
            val store = FakeArtistStore(provider)
            val settings =
                ArtistArtworkMemorySettings(
                    ArtistArtworkProviderPreference("custom", true),
                    ArtistArtworkProviderPreference(WikimediaPluginId, true),
                )
            val service =
                ArtistArtworkPluginService(
                    store,
                    settings,
                    fakeMusicBrainz(),
                    ArtistArtworkImageDownload { _, _ -> byteArrayOf(1) },
                )
            assertEquals(listOf("custom", "wikimedia"), service.list().map { it.id })
            service.setEnabled("custom", false)
            assertEquals(listOf("custom", "wikimedia"), service.list().map { it.id })
            assertFalse(service.list().first { it.id == "custom" }.enabled)
            service.move("wikimedia", 0)
            assertEquals(listOf(WikimediaPluginId, "custom"), settings.providers.map { it.id })
            // Automatic lookup is off until enabled; a manual key always wins over online.
            assertTrue(
                service.resolveArtwork("Artist", "artist-1") { _, _ -> true } ==
                    ArtistArtworkPluginService.ArtworkResolution.Disabled,
            )
            service.setEnabled("custom", true)
            service.setAutomaticFetchEnabled(true)
            var source: ArtistArtworkSource? = null
            assertEquals(
                ArtistArtworkPluginService.ArtworkResolution.Registered,
                service.resolveArtwork("Artist", "artist-1") { _, value ->
                    source = value
                    true
                },
            )
            assertEquals("custom", source?.providerID)
            assertEquals("https://example.com/a", source?.url)
            assertEquals("manual", ArtistArtworkKeys.resolve("manual", "local", "online"))
            assertEquals("local", ArtistArtworkKeys.resolve(null, "local", "online"))
            assertEquals("online", ArtistArtworkKeys.resolve(null, null, "online"))
            service.remove("custom")
            assertEquals(listOf(WikimediaPluginId), settings.providers.map { it.id })
        }

    @Test
    fun D_ART_23_wikimedia_prefers_the_preferred_p18_image_and_returns_attribution() =
        runBlocking {
            requireHostLyricsLibrary()
            val bundle = File(checkNotNull(System.getProperty("sistrum.artistArtwork.bundle")))
            val manifest = ArtistArtworkManifest.read(File(bundle, "wikimedia/plugin.json").readBytes(), WikimediaPluginId)
            val script = File(bundle, "wikimedia/main.lua").readBytes()
            val requests = CopyOnWriteArrayList<String>()
            val runtime =
                LuaArtistArtworkRuntime(
                    PluginHttp { _, uri, _, _, _, _ ->
                        requests += uri.toString()
                        val body =
                            when (uri.host) {
                                "www.wikidata.org" -> """{"claims":{"P18":[{"rank":"preferred","mainsnak":{"datavalue":{"value":"File:First.jpg"}}},{"rank":"normal","mainsnak":{"datavalue":{"value":"File:Second.jpg"}}}]}}"""
                                "commons.wikimedia.org" -> """{"query":{"pages":[{"imageinfo":[{"thumburl":"https://upload.wikimedia.org/first.jpg","descriptionurl":"https://commons.wikimedia.org/wiki/File:First.jpg"}]}]}}"""
                                else -> error("unexpected ${uri.host}")
                            }
                        PluginHttpResponse(200, body.encodeToByteArray())
                    },
                )
            val candidate =
                runtime
                    .search(
                        manifest,
                        script,
                        "11111111-1111-4111-8111-111111111111",
                        ArtistArtworkQuery(
                            artistName = "Artist",
                            musicBrainzArtistID = "11111111-1111-4111-8111-111111111111",
                            wikidataID = "Q1",
                        ),
                    ).single()
            assertEquals("Artist", candidate.artistName)
            assertEquals("Q1", candidate.externalID)
            assertEquals("https://upload.wikimedia.org/first.jpg", candidate.imageURL)
            assertEquals("https://commons.wikimedia.org/wiki/File:First.jpg", candidate.sourceURL)
            assertTrue(requests.any { it.contains("www.wikidata.org") })
            assertTrue(requests.any { it.contains("commons.wikimedia.org") })
        }

    @Test
    fun D_ART_24_candidate_fields_and_lua_host_policy(): Unit =
        runBlocking {
            requireHostLyricsLibrary()
            val manifest =
                ArtistArtworkManifest.read(
                    """{"api_version":1,"type":"artist_artwork_provider","id":"test","name":"Test","entry":"main.lua","allowed_hosts":["example.com"],"image_hosts":["img.example.com"]}"""
                        .encodeToByteArray(),
                    "test",
                )
            val runtime = LuaArtistArtworkRuntime(PluginHttp { _, _, _, _, _, _ -> PluginHttpResponse(200, byteArrayOf()) })
            val script =
                "return {search=function(query) return {{artist_name=query.artist_name, external_id='id', image_url='https://img.example.com/a.jpg', source_url='https://example.com/a', musicbrainz_artist_id='11111111-1111-4111-8111-111111111111', disambiguation='detail'}} end}"
                    .encodeToByteArray()
            val candidate =
                runtime
                    .search(
                        manifest,
                        script,
                        "11111111-1111-4111-8111-111111111111",
                        ArtistArtworkQuery(artistName = "Artist"),
                    ).single()
            assertEquals("Artist", candidate.artistName)
            assertEquals("id", candidate.externalID)
            assertEquals("https://img.example.com/a.jpg", candidate.imageURL)
            assertEquals("https://example.com/a", candidate.sourceURL)
            assertEquals("11111111-1111-4111-8111-111111111111", candidate.musicBrainzArtistID)
            assertEquals("detail", candidate.disambiguation)

            val insecure = "return {search=function() host.request('GET','http://example.com/',nil,{}) return {} end}".encodeToByteArray()
            assertThrows(Exception::class.java) {
                runBlocking { runtime.search(manifest, insecure, "id", ArtistArtworkQuery(artistName = "Artist")) }
            }
        }

    @Test
    fun D_ART_19_D_ART_20_image_download_follows_a_redirect_chain_with_one_cancel_handler(): Unit =
        runBlocking {
            val requested = CopyOnWriteArrayList<String>()
            val download =
                OkHttpArtistArtworkDownload(
                    newCall = { _, request ->
                        requested += request.url.toString()
                        FakeCall(request) { value ->
                            when (value.url.encodedPath) {
                                "/start" -> fakeResponse(value, 302, "", "https://upload.wikimedia.org/next")
                                "/next" -> fakeResponse(value, 200, "jpeg-bytes", null)
                                else -> fakeResponse(value, 404, "", null)
                            }
                        }
                    },
                )
            val bytes = download.download("https://upload.wikimedia.org/start", listOf("upload.wikimedia.org"))
            assertEquals("jpeg-bytes", bytes.decodeToString())
            assertEquals(
                listOf("https://upload.wikimedia.org/start", "https://upload.wikimedia.org/next"),
                requested,
            )

            val rejected =
                OkHttpArtistArtworkDownload(
                    newCall = { _, request ->
                        FakeCall(request) { value ->
                            fakeResponse(value, 302, "", "https://evil.example/next")
                        }
                    },
                )
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { rejected.download("https://upload.wikimedia.org/start", listOf("upload.wikimedia.org")) }
            }

            val oversized =
                OkHttpArtistArtworkDownload(
                    newCall = { _, request ->
                        FakeCall(request) { value ->
                            fakeResponse(value, 200, "", null, contentLength = (8 shl 20) + 1L)
                        }
                    },
                )
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { oversized.download("https://upload.wikimedia.org/big", listOf("upload.wikimedia.org")) }
            }
        }

    @Test
    fun D_ART_20_cancelling_while_the_body_is_read_aborts_the_call(): Unit =
        runBlocking {
            val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
            val headersSent = java.util.concurrent.CountDownLatch(1)
            val bodyStarted = java.util.concurrent.CountDownLatch(1)
            var peer: java.net.Socket? = null
            val serving =
                Thread {
                    runCatching {
                        peer =
                            server.accept().also { socket ->
                                socket.getInputStream().read(ByteArray(4096))
                                socket.getOutputStream().apply {
                                    write("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\npartial".encodeToByteArray())
                                    flush()
                                }
                                headersSent.countDown()
                            }
                    }
                }.apply {
                    isDaemon = true
                    start()
                }
            try {
                var call: okhttp3.Call? = null
                val download =
                    OkHttpArtistArtworkDownload(
                        newCall = { client, request ->
                            val listening =
                                client
                                    .newBuilder()
                                    .eventListener(
                                        object : okhttp3.EventListener() {
                                            override fun responseBodyStart(call: okhttp3.Call) {
                                                bodyStarted.countDown()
                                            }
                                        },
                                    ).build()
                            listening
                                .newCall(request.newBuilder().url("http://127.0.0.1:${server.localPort}/").build())
                                .also { call = it }
                        },
                    )
                val job =
                    async(kotlinx.coroutines.Dispatchers.IO) {
                        download.download("https://upload.wikimedia.org/a.jpg", listOf("upload.wikimedia.org"))
                    }
                assertTrue(headersSent.await(5, java.util.concurrent.TimeUnit.SECONDS))
                assertTrue("body read must start before cancel", bodyStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
                job.cancel()
                job.join()
                assertTrue(checkNotNull(call).isCanceled())
            } finally {
                peer?.close()
                server.close()
                serving.join(1_000)
            }
        }

    @Test
    fun D_ART_20_D_LYR_18_image_and_lyric_bodies_are_bounded() {
        assertThrows(IllegalArgumentException::class.java) {
            ByteArrayInputStream(ByteArray((8 shl 20) + 1)).readBounded(8 shl 20)
        }
        assertEquals(8 shl 20, ByteArrayInputStream(ByteArray(8 shl 20)).readBounded(8 shl 20).size)
    }

    private fun fakeResponse(
        request: okhttp3.Request,
        code: Int,
        body: String,
        location: String?,
        contentLength: Long? = null,
    ): okhttp3.Response =
        okhttp3.Response
            .Builder()
            .request(request)
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(code)
            .message("test")
            .apply { if (location != null) header("Location", location) }
            .body(
                if (contentLength == null) {
                    body.toByteArray().toResponseBody(null)
                } else {
                    object : okhttp3.ResponseBody() {
                        override fun contentType() = null

                        override fun contentLength() = contentLength

                        override fun source() = okio.Buffer()
                    }
                },
            ).build()

    private class FakeCall(
        private val value: okhttp3.Request,
        private val respond: (okhttp3.Request) -> okhttp3.Response,
    ) : okhttp3.Call {
        private val cancelled =
            java.util.concurrent.atomic
                .AtomicBoolean()

        override fun request() = value

        override fun execute(): okhttp3.Response = respond(value)

        override fun enqueue(responseCallback: okhttp3.Callback) {
            try {
                responseCallback.onResponse(this, respond(value))
            } catch (error: java.io.IOException) {
                responseCallback.onFailure(this, error)
            }
        }

        override fun cancel() {
            cancelled.set(true)
        }

        override fun isCanceled() = cancelled.get()

        override fun isExecuted() = false

        override fun timeout() = okio.Timeout.NONE

        override fun clone(): okhttp3.Call = FakeCall(value, respond)

        override fun addEventListener(eventListener: okhttp3.EventListener) = Unit

        override fun <T : Any> tag(type: kotlin.reflect.KClass<T>): T? = null

        override fun <T : Any> tag(
            type: kotlin.reflect.KClass<T>,
            computeIfAbsent: () -> T,
        ): T = computeIfAbsent()

        override fun <T> tag(type: Class<out T>): T? = null

        override fun <T : Any> tag(
            type: Class<T>,
            computeIfAbsent: () -> T,
        ): T = computeIfAbsent()
    }

    private fun service(
        providers: List<ArtistArtworkProvider>,
        settings: ArtistArtworkPluginSettings,
    ): ArtistArtworkPluginService {
        val store = FakeArtistStore(*providers.toTypedArray())
        return ArtistArtworkPluginService(
            store,
            settings,
            fakeMusicBrainz(),
            ArtistArtworkImageDownload { _, _ -> byteArrayOf(1) },
        )
    }

    private fun fakeMusicBrainz(): MusicBrainzService {
        val cache =
            object : MusicBrainzCache {
                override suspend fun payload(
                    key: String,
                    nowMillis: Long,
                ): ByteArray? = null

                override suspend fun save(
                    key: String,
                    payload: ByteArray,
                    nowMillis: Long,
                    expiresAtMillis: Long?,
                ) = Unit

                override suspend fun deleteExpired(nowMillis: Long) = Unit

                override suspend fun delete(key: String) = Unit
            }
        val transport =
            object : MusicBrainzTransport {
                override suspend fun send(url: String): MusicBrainzHttpResponse = error("Unexpected MusicBrainz request")
            }
        return MusicBrainzService(cache, transport)
    }

    private class FakeArtistStore(
        vararg providers: ArtistArtworkProvider,
    ) : ArtistArtworkPluginStore {
        private val byId = providers.associateBy { it.name.lowercase() }

        override suspend fun inspect(id: String): ArtistArtworkPlugin {
            val provider = byId[id] ?: return ArtistArtworkPlugin(id, id, status = ArtistArtworkPluginStatus.Missing)
            return ArtistArtworkPlugin(id, provider.name, status = ArtistArtworkPluginStatus.Ready)
        }

        override suspend fun provider(id: String): ArtistArtworkProvider = byId[id] ?: throw IllegalStateException("missing")

        override suspend fun install(archive: ByteArray): String = "custom"

        override suspend fun remove(id: String) = Unit
    }

    private class SlowArtistArtworkSettings(
        initial: List<ArtistArtworkProviderPreference>,
    ) : ArtistArtworkPluginSettings {
        var providers = initial.toMutableList()
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        private val firstRead =
            java.util.concurrent.atomic
                .AtomicBoolean(true)

        override suspend fun automaticFetchEnabled() = false

        override suspend fun setAutomaticFetchEnabled(enabled: Boolean) = Unit

        override suspend fun providerPreferences(): List<ArtistArtworkProviderPreference> {
            val snapshot = providers.toList()
            if (firstRead.compareAndSet(true, false)) {
                entered.complete(Unit)
                release.await()
            }
            return snapshot
        }

        override suspend fun saveProviderPreferences(providers: List<ArtistArtworkProviderPreference>) {
            this.providers = providers.toMutableList()
        }
    }

    private class ArtistArtworkMemorySettings(
        vararg providers: ArtistArtworkProviderPreference,
    ) : ArtistArtworkPluginSettings {
        var providers = providers.toMutableList()
        var automatic = false

        override suspend fun automaticFetchEnabled() = automatic

        override suspend fun setAutomaticFetchEnabled(enabled: Boolean) {
            automatic = enabled
        }

        override suspend fun providerPreferences() = providers.toList()

        override suspend fun saveProviderPreferences(providers: List<ArtistArtworkProviderPreference>) {
            this.providers = providers.toMutableList()
        }
    }
}
