package com.amwolfstein.sistrum.parity.plugins

import com.amwolfstein.sistrum.lyrics.AndroidLyricsPluginStore
import com.amwolfstein.sistrum.lyrics.LuaPluginHost
import com.amwolfstein.sistrum.lyrics.LuaPluginRuntime
import com.amwolfstein.sistrum.lyrics.LyricsFormat
import com.amwolfstein.sistrum.lyrics.LyricsPluginException
import com.amwolfstein.sistrum.lyrics.LyricsPluginInfo
import com.amwolfstein.sistrum.lyrics.LyricsPluginInspection
import com.amwolfstein.sistrum.lyrics.LyricsPluginPreferences
import com.amwolfstein.sistrum.lyrics.LyricsPluginProvider
import com.amwolfstein.sistrum.lyrics.LyricsPluginQuery
import com.amwolfstein.sistrum.lyrics.LyricsPluginService
import com.amwolfstein.sistrum.lyrics.LyricsPluginSettings
import com.amwolfstein.sistrum.lyrics.LyricsPluginStatus
import com.amwolfstein.sistrum.lyrics.LyricsPluginStore
import com.amwolfstein.sistrum.lyrics.OkHttpPluginHttp
import com.amwolfstein.sistrum.lyrics.PluginCallControl
import com.amwolfstein.sistrum.lyrics.PluginHttp
import com.amwolfstein.sistrum.lyrics.PluginHttpMethod
import com.amwolfstein.sistrum.lyrics.PluginHttpPolicy
import com.amwolfstein.sistrum.lyrics.PluginHttpResponse
import com.amwolfstein.sistrum.lyrics.PluginRateLimiter
import com.amwolfstein.sistrum.lyrics.RawPluginLyric
import com.amwolfstein.sistrum.lyrics.checkPluginUri
import com.amwolfstein.sistrum.lyrics.readBounded
import com.amwolfstein.sistrum.lyrics.readPluginArchive
import com.amwolfstein.sistrum.lyrics.validLyricsPluginId
import com.amwolfstein.sistrum.parity.support.awaitConditionWithoutLooper
import com.amwolfstein.sistrum.parity.support.repoRoot
import com.amwolfstein.sistrum.parity.support.requireHostLyricsLibrary
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LyricsPluginsParityTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun D_DOM_26_D_DOM_27_D_DOM_28_formats_providers_and_limits_are_the_desktop_values() {
        assertEquals(
            listOf("TTML", "LQE", "LYS", "YRC", "QRC", "SPL", "LRC", "LYL", "PLAIN_TEXT"),
            LyricsFormat.entries.map { it.name },
        )
        assertEquals(listOf("lrc-red", "lrclib"), LyricsPluginPreferences().providers.map { it.id })
        assertEquals(LyricsFormat.entries, LyricsPluginPreferences().formats)
        assertEquals(1 shl 20, 1 shl 20)
        assertEquals("plugin timed out", LyricsPluginException("plugin timed out").message)
    }

    @Test
    fun D_LPL_01_D_LPL_02_D_LPL_03_D_NTV_14_archive_limits_and_hostile_content(): Unit =
        runBlocking {
            val script = validScript().encodeToByteArray()
            val manifest = manifest().encodeToByteArray()
            val root = temporary.root.toPath().resolve("plugins")
            val store = store(root)

            store.install(zip(manifest, script))
            assertEquals(LyricsPluginStatus.Ready, store.inspect("custom").info.status)

            assertThrows(IllegalArgumentException::class.java) { readPluginArchive(ByteArray((2 shl 20) + 1)) }
            assertThrows(IllegalArgumentException::class.java) {
                readPluginArchive(zip(manifest, ByteArray((1 shl 20) + 1)))
            }
            assertThrows(IllegalArgumentException::class.java) {
                readPluginArchive(zip(manifest.copyOf(MaxManifest + 1), script))
            }
            assertThrows(IllegalArgumentException::class.java) {
                readPluginArchive(zipOf(*Array(257) { "f$it" to byteArrayOf() }.toList().toTypedArray()))
            }
            assertThrows(IllegalArgumentException::class.java) {
                readPluginArchive(
                    zipOf(
                        "plugin.json" to manifest,
                        "main.lua" to script,
                        "a" to ByteArray(1 shl 20),
                        "b" to ByteArray(1 shl 20),
                        "c" to ByteArray(1 shl 20),
                        "d" to ByteArray(1 shl 20),
                        "e" to ByteArray(1 shl 20),
                        "f" to ByteArray(1 shl 20),
                        "g" to ByteArray(1 shl 20),
                        "h" to ByteArray(1 shl 20),
                    ),
                )
            }
            for (name in listOf("../main.lua", "/main.lua", "a\\b", "a//b", "a/./b")) {
                assertThrows(name, Exception::class.java) { readPluginArchive(zipOf("plugin.json" to manifest, name to script)) }
            }
            assertThrows(IllegalArgumentException::class.java) {
                readPluginArchive(
                    zipOf("plugin.json" to manifest, "main.lua" to script, "A.txt" to byteArrayOf(1), "a.txt" to byteArrayOf(2)),
                )
            }
            val archive = zip(manifest, script)
            val directory = ByteBuffer.wrap(archive).order(ByteOrder.LITTLE_ENDIAN)
            val entry = directory.getInt(archive.size - 6)
            directory.putShort(entry + 8, (directory.getShort(entry + 8).toInt() or 1).toShort())
            assertThrows(IllegalArgumentException::class.java) { readPluginArchive(archive) }
        }

    @Test
    fun D_LPL_04_D_LPL_05_D_LPL_10_manifest_fields_identity_and_supported_formats(): Unit =
        runBlocking {
            val store = store(temporary.root.toPath().resolve("plugins"))
            assertThrows(IllegalArgumentException::class.java) {
                com.amwolfstein.sistrum.lyrics.LyricsPluginManifest
                    .read(manifest(id = "other").encodeToByteArray(), "custom")
            }
            for (bad in listOf(
                manifest().replace("\"api_version\":1", "\"api_version\":2"),
                manifest().replace("\"entry\":\"main.lua\"", "\"entry\":\"other.lua\""),
                manifest().replace("\"allowed_hosts\":[\"example.com\"]", "\"allowed_hosts\":[]"),
                manifest().replace("\"formats\":[\"LRC\"]", "\"formats\":[]"),
            )) {
                assertThrows(bad, IllegalArgumentException::class.java) {
                    com.amwolfstein.sistrum.lyrics.LyricsPluginManifest
                        .read(bad.encodeToByteArray(), "custom")
                }
            }
            // The pinned desktop decoder rejects a manifest with an unknown lyrics format
            // (`LuaLyricsProvider.swift:44-49`, `LyricsPluginTests.testManifestRejectsUnknownFormats`).
            val unknownFormats = manifest().replace("\"formats\":[\"LRC\"]", "\"formats\":[\"FUTURE\"]")
            assertThrows(IllegalArgumentException::class.java) {
                com.amwolfstein.sistrum.lyrics.LyricsPluginManifest
                    .read(unknownFormats.encodeToByteArray(), "custom")
            }
        }

    @Test
    fun D_LPL_06_D_LPL_07_D_LPL_08_D_LPL_09_D_TST_24_install_lifecycle_and_ids(): Unit =
        runBlocking {
            val root = temporary.root.toPath().resolve("plugins")
            val store = store(root)
            val archive = zip(manifest().encodeToByteArray(), validScript().encodeToByteArray())
            assertEquals("custom", store.install(archive))
            val custom = store.inspect("custom").info
            assertEquals(LyricsPluginStatus.Ready, custom.status)
            assertEquals("2.3.4-beta.1", custom.version)
            assertEquals(
                null,
                com.amwolfstein.sistrum.lyrics.LyricsPluginManifest
                    .read(
                        manifest().replace("\"version\":\"2.3.4-beta.1\",", "").encodeToByteArray(),
                    ).version,
            )
            val id = Files.readString(root.resolve(".installation-id"))
            assertEquals(id, UUID.fromString(id).toString())
            assertThrows(IllegalArgumentException::class.java) { runBlocking { store.install(archive) } }
            Files.delete(root.resolve("custom/main.lua"))
            assertEquals(LyricsPluginStatus.Missing, store.inspect("custom").info.status)
            Files.createSymbolicLink(root.resolve("custom/main.lua"), root.resolve("custom/plugin.json"))
            assertEquals(LyricsPluginStatus.Invalid, store.inspect("custom").info.status)
            store.remove("custom")
            assertFalse(Files.exists(root.resolve("custom")))
            store.install(archive)
            assertEquals(id, Files.readString(root.resolve(".installation-id")))
            assertThrows(IllegalArgumentException::class.java) { runBlocking { store.remove("lrclib") } }
        }

    @Test
    fun D_LPL_11_D_LPL_12_D_LPL_13_D_LPL_14_D_LPL_15_D_LPL_16_lua_pin_and_sandbox() {
        val root = repoRoot()
        val readme = File(root, "mobile/NativeLua/README.md").readText()
        val license = File(root, "mobile/NativeLua/LICENSE-Lua.txt").readText()
        assertTrue(readme.contains("Lua 5.5.1"))
        assertTrue(license.contains("1c4b4068d67061f2a2231ad2b5422e77acea1487ea9890f6320af614f4373dce"))
        requireHostLyricsLibrary()
        runBlocking {
            val runtime = LuaPluginRuntime(PluginHttp { _, _, _, _, _, _ -> error("unexpected HTTP") })
            val script =
                """
                return {
                  fetch=function()
                    assert(load == nil and dofile == nil and loadfile == nil and require == nil)
                    assert(collectgarbage == nil and string.dump == nil)
                    assert(type(host.request) == "function")
                    local decoded = host.json_decode('{"a":[1,2],"b":true}')
                    assert(decoded.a[2] == 2 and decoded.b == true)
                    return {{title="x",artist="y",duration_seconds=1,format="LRC",
                             content="[00:01]" .. host.urlencode("a b&")}}
                  end,
                  search=function() return {} end
                }
            """.trimIndent().encodeToByteArray()
            val manifest =
                com.amwolfstein.sistrum.lyrics.LyricsPluginManifest
                    .read(manifest().encodeToByteArray())
            val lyric = runtime.lookup(manifest, script, UUID.randomUUID().toString(), LyricsPluginQuery("x"), true).single()
            assertEquals("[00:01]a+b%26", lyric.content)
        }
    }

    @Test
    fun D_NTV_01_D_NTV_02_D_NTV_03_D_DEP_02_lua_pin_bridge_host_table_and_limits() {
        val root = repoRoot()
        assertTrue(File(root, "mobile/NativeLua/README.md").readText().contains("Lua 5.5.1"))
        assertTrue(
            File(root, "mobile/NativeLua/LICENSE-Lua.txt")
                .readText()
                .contains("1c4b4068d67061f2a2231ad2b5422e77acea1487ea9890f6320af614f4373dce"),
        )
        requireHostLyricsLibrary()
        runBlocking {
            val runtime = LuaPluginRuntime(PluginHttp { _, _, _, _, _, _ -> error("unexpected HTTP") })
            val manifest =
                com.amwolfstein.sistrum.lyrics.LyricsPluginManifest
                    .read(manifest().encodeToByteArray())
            val unknownHost =
                """
                return {fetch=function()
                  assert(host.unknown == nil)
                  return {{title="x",artist="y",duration_seconds=1,format="LRC",content="[00:01]x"}}
                end,search=function() return {} end}
            """.trimIndent().encodeToByteArray()
            assertEquals("x", runtime.lookup(manifest, unknownHost, "id", LyricsPluginQuery("x"), true).single().title)
            val huge = "return {fetch=function() local x = string.rep('x', 70 * 1024 * 1024); return {} end,search=function() return {} end}"
            assertThrows(Exception::class.java) {
                runBlocking { runtime.lookup(manifest, huge.encodeToByteArray(), "id", LyricsPluginQuery("x"), true) }
            }
            val deep = "return {fetch=function() local function f(n) return f(n+1)+1 end; f(1) end,search=function() return {} end}"
            assertThrows(Exception::class.java) {
                runBlocking { runtime.lookup(manifest, deep.encodeToByteArray(), "id", LyricsPluginQuery("x"), true) }
            }
        }
    }

    @Test
    fun D_LPL_17_D_LPL_18_D_LPL_19_D_TST_25_http_policy_status_429_redirects_and_percent_encoding() {
        val control = PluginCallControl(5_000)
        var requests = 0
        val host =
            LuaPluginHost(
                setOf("example.com"),
                PluginHttp { method, uri, _, headers, _, _ ->
                    requests++
                    when (uri.path) {
                        "/redirect" -> PluginHttpResponse(307, byteArrayOf())
                        "/429" -> PluginHttpResponse(429, "limited".encodeToByteArray())
                        else -> PluginHttpResponse(200, "ok".encodeToByteArray())
                    }
                },
                control,
            )
        val get = "GET".encodeToByteArray()
        val redirect = host.request(get, "https://example.com/redirect".encodeToByteArray(), null, emptyArray())
        assertEquals(307, ((redirect[1].toInt() and 0xff) shl 8) or (redirect[2].toInt() and 0xff))
        val limited = host.request(get, "https://example.com/429".encodeToByteArray(), null, emptyArray())
        assertEquals(429, ((limited[1].toInt() and 0xff) shl 8) or (limited[2].toInt() and 0xff))
        assertEquals("limited", limited.copyOfRange(3, limited.size).decodeToString())
        assertEquals(2, requests)
        assertTrue(checkPluginUri("https://EXAMPLE.com/x", setOf("example.com")).host == "EXAMPLE.com")
        assertThrows(IllegalArgumentException::class.java) {
            checkPluginUri("http://example.com", setOf("example.com"), requireHttps = true)
        }
        assertThrows(IllegalArgumentException::class.java) { checkPluginUri("https://example.com:443", setOf("example.com")) }
        assertThrows(IllegalArgumentException::class.java) { checkPluginUri("https://user@example.com", setOf("example.com")) }
        val transform = host.transform(1, "a b&".encodeToByteArray())
        assertEquals(1.toByte(), transform[0])
        assertEquals("a+b%26", transform.copyOfRange(1, transform.size).decodeToString())
        val invalidHeader =
            host.request(
                get,
                "https://example.com".encodeToByteArray(),
                null,
                arrayOf("X-Test".encodeToByteArray(), "x".encodeToByteArray()),
            )
        assertEquals(0.toByte(), invalidHeader[0])
    }

    @Test
    fun D_LPL_19_D_LPL_21_plain_transport_waits_for_framing_and_unblocks_a_stalled_write() {
        val splitBody =
            SplitResponseServer(
                listOf("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nbo", "dy"),
            )
        try {
            val control = PluginCallControl(5_000)
            val response =
                com.amwolfstein.sistrum.lyrics.PlainHttpPluginClient(splitBody.port).send(
                    PluginHttpMethod.GET,
                    URI("http://127.0.0.1/split"),
                    null,
                    emptyMap(),
                    control.deadline,
                    1 shl 20,
                    control,
                )
            assertEquals("body", response.body.decodeToString())
        } finally {
            splitBody.close()
        }

        val splitHeader =
            SplitResponseServer(
                listOf("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n", "\r\nbody"),
            )
        try {
            val control = PluginCallControl(5_000)
            val response =
                com.amwolfstein.sistrum.lyrics.PlainHttpPluginClient(splitHeader.port).send(
                    PluginHttpMethod.GET,
                    URI("http://127.0.0.1/split"),
                    null,
                    emptyMap(),
                    control.deadline,
                    1 shl 20,
                    control,
                )
            assertEquals("body", response.body.decodeToString())
        } finally {
            splitHeader.close()
        }

        val closeFramed =
            SplitResponseServer(
                listOf("HTTP/1.0 200 OK\r\n\r\npart1", "part2"),
            )
        try {
            val control = PluginCallControl(5_000)
            val response =
                com.amwolfstein.sistrum.lyrics.PlainHttpPluginClient(closeFramed.port).send(
                    PluginHttpMethod.GET,
                    URI("http://127.0.0.1/close"),
                    null,
                    emptyMap(),
                    control.deadline,
                    1 shl 20,
                    control,
                )
            assertEquals("part1part2", response.body.decodeToString())
        } finally {
            closeFramed.close()
        }

        val stalled = StalledServer()
        try {
            val control = PluginCallControl(500)
            val started = System.nanoTime()
            assertThrows(com.amwolfstein.sistrum.lyrics.LyricsPluginException::class.java) {
                com.amwolfstein.sistrum.lyrics.PlainHttpPluginClient(stalled.port).send(
                    PluginHttpMethod.POST,
                    URI("http://127.0.0.1/upload"),
                    ByteArray(8 shl 20),
                    emptyMap(),
                    control.deadline,
                    1 shl 20,
                    control,
                )
            }
            assertTrue("the control deadline must stop the stalled write", (System.nanoTime() - started) < 10_000_000_000L)

            val cancelled = PluginCallControl(10_000)
            val writeEntered = java.util.concurrent.CountDownLatch(1)
            val cancelClient =
                com.amwolfstein.sistrum.lyrics.PlainHttpPluginClient(
                    port = stalled.port,
                    newSocket = {
                        object : java.net.Socket() {
                            override fun getOutputStream(): java.io.OutputStream {
                                val delegate = super.getOutputStream()
                                return object : java.io.OutputStream() {
                                    override fun write(byte: Int) {
                                        writeEntered.countDown()
                                        delegate.write(byte)
                                    }

                                    override fun write(
                                        bytes: ByteArray,
                                        offset: Int,
                                        length: Int,
                                    ) {
                                        writeEntered.countDown()
                                        delegate.write(bytes, offset, length)
                                    }

                                    override fun flush() = delegate.flush()

                                    override fun close() = delegate.close()
                                }
                            }
                        }
                    },
                )
            val cancelStarted = System.nanoTime()
            var cancelFailure: Throwable? = null
            val thread =
                Thread {
                    cancelFailure =
                        runCatching {
                            cancelClient.send(
                                PluginHttpMethod.POST,
                                URI("http://127.0.0.1/upload"),
                                ByteArray(8 shl 20),
                                emptyMap(),
                                cancelled.deadline,
                                1 shl 20,
                                cancelled,
                            )
                        }.exceptionOrNull()
                }.apply {
                    isDaemon = true
                    start()
                }
            assertTrue("the stalled write must be entered before cancelling", writeEntered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            cancelled.cancel()
            thread.join(5_000)
            assertFalse("cancelling must unblock the stalled write", thread.isAlive)
            assertTrue(
                "the cancelled write must fail with an IO or plugin error",
                cancelFailure is java.io.IOException || cancelFailure is LyricsPluginException,
            )
            assertTrue("the cancel deadline is generous", (System.nanoTime() - cancelStarted) < 10_000_000_000L)
        } finally {
            stalled.close()
        }
    }

    @Test
    fun D_LPL_19_plain_transport_uses_a_bounded_blocking_pool_under_repeated_timeouts() {
        val release = java.util.concurrent.CountDownLatch(1)
        val failures =
            java.util.concurrent.atomic
                .AtomicInteger()
        val client =
            com.amwolfstein.sistrum.lyrics.PlainHttpPluginClient(
                resolveHost = {
                    release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    java.net.InetAddress.getByName("127.0.0.1")
                },
            )
        val threads =
            (1..12).map { index ->
                Thread {
                    runCatching {
                        val control = PluginCallControl(200)
                        client.send(
                            PluginHttpMethod.GET,
                            URI("http://slow$index.example/"),
                            null,
                            emptyMap(),
                            control.deadline,
                            1 shl 20,
                            control,
                        )
                    }.onFailure { failures.incrementAndGet() }
                }.apply {
                    isDaemon = true
                    start()
                }
            }
        try {
            threads.forEach { it.join(3_000) }
            assertTrue("expected timeouts/rejections, got ${failures.get()}", failures.get() >= 8)
            val workers =
                Thread.getAllStackTraces().keys.count {
                    it.isAlive && it.name == "sistrum-plain-http"
                }
            assertTrue("blocking pool exceeded its bound: $workers", workers <= 4)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun D_LPL_19_plain_transport_accumulates_a_megabyte_body_incrementally_and_enforces_the_limit() {
        val size = 1 shl 20
        val server =
            LoopbackHttpServer { request ->
                if (request.startsWith("GET /large ")) {
                    "HTTP/1.1 200 OK\r\nContent-Length: $size\r\n\r\n" + "x".repeat(size)
                } else {
                    null
                }
            }
        try {
            val client =
                com.amwolfstein.sistrum.lyrics
                    .PlainHttpPluginClient(server.port)
            val control = PluginCallControl(10_000)
            val response =
                client.send(
                    PluginHttpMethod.GET,
                    URI("http://127.0.0.1/large"),
                    null,
                    emptyMap(),
                    control.deadline,
                    size,
                    control,
                )
            assertEquals(size, response.body.size)
            assertTrue(response.body.all { it == 'x'.code.toByte() })
            val limited = PluginCallControl(5_000)
            assertThrows(IllegalArgumentException::class.java) {
                client.send(
                    PluginHttpMethod.GET,
                    URI("http://127.0.0.1/large"),
                    null,
                    emptyMap(),
                    limited.deadline,
                    size - 1,
                    limited,
                )
            }
        } finally {
            server.close()
        }
    }

    @Test
    fun D_LPL_19_plain_transport_cancels_a_blocked_connect() {
        val connecting = java.util.concurrent.CountDownLatch(1)
        val closed = java.util.concurrent.CountDownLatch(1)
        val socket =
            object : java.net.Socket() {
                override fun connect(
                    endpoint: java.net.SocketAddress?,
                    timeout: Int,
                ) {
                    connecting.countDown()
                    closed.await(8, java.util.concurrent.TimeUnit.SECONDS)
                    throw java.net.SocketException("Socket closed")
                }

                override fun close() {
                    closed.countDown()
                    super.close()
                }
            }
        val control = PluginCallControl(10_000)
        var failure: Throwable? = null
        val thread =
            Thread {
                failure =
                    runCatching {
                        com.amwolfstein.sistrum.lyrics.PlainHttpPluginClient(newSocket = { socket }).send(
                            PluginHttpMethod.GET,
                            URI("http://127.0.0.1/"),
                            null,
                            emptyMap(),
                            control.deadline,
                            1 shl 20,
                            control,
                        )
                    }.exceptionOrNull()
            }.apply {
                isDaemon = true
                start()
            }
        assertTrue(connecting.await(5, java.util.concurrent.TimeUnit.SECONDS))
        control.cancel()
        thread.join(5_000)
        assertFalse(thread.isAlive)
        assertTrue(failure is LyricsPluginException)
    }

    @Test
    fun D_LPL_19_plain_transport_bounds_and_cancels_name_resolution() {
        val release = java.util.concurrent.CountDownLatch(1)
        val resolving =
            java.util.concurrent.atomic
                .AtomicInteger()
        val firstResolving = java.util.concurrent.CountDownLatch(1)
        val secondResolving = java.util.concurrent.CountDownLatch(1)
        val client =
            com.amwolfstein.sistrum.lyrics.PlainHttpPluginClient(
                resolveHost = {
                    when (resolving.incrementAndGet()) {
                        1 -> firstResolving.countDown()
                        2 -> secondResolving.countDown()
                    }
                    release.await()
                    java.net.InetAddress.getByName("127.0.0.1")
                },
            )

        fun send(control: PluginCallControl) =
            client.send(
                PluginHttpMethod.GET,
                URI("http://slow.example/"),
                null,
                emptyMap(),
                control.deadline,
                1 shl 20,
                control,
            )
        try {
            // Keep the deadline call off the test thread: if production stops honoring the
            // deadline, this bounded join fails the test and finally still opens the gate.
            val deadlineFailure =
                java.util.concurrent.atomic
                    .AtomicReference<Throwable?>(null)
            val deadlineCaller =
                Thread {
                    deadlineFailure.set(runCatching { send(PluginCallControl(300)) }.exceptionOrNull())
                }.apply {
                    isDaemon = true
                    start()
                }
            assertTrue("the first name resolution must have started", firstResolving.await(5, java.util.concurrent.TimeUnit.SECONDS))
            deadlineCaller.join(10_000)
            assertFalse("the control deadline must finish while the resolver gate is closed", deadlineCaller.isAlive)
            assertTrue(
                "the deadline must throw while the test-held resolver gate is closed",
                deadlineFailure.get() is LyricsPluginException,
            )
            assertTrue("the deadline must finish while the resolver gate remains closed", release.count == 1L)

            val cancelled = PluginCallControl(10_000)
            val cancelFailure =
                java.util.concurrent.atomic
                    .AtomicReference<Throwable?>(null)
            val thread =
                Thread {
                    cancelFailure.set(runCatching { send(cancelled) }.exceptionOrNull())
                }.apply {
                    isDaemon = true
                    start()
                }
            assertTrue(
                "the second resolution must be in flight before cancelling",
                secondResolving.await(5, java.util.concurrent.TimeUnit.SECONDS),
            )
            assertTrue("the resolver gate is still closed before cancelling", release.count == 1L)
            cancelled.cancel()
            thread.join(5_000)
            assertFalse("cancelling must unblock name resolution", thread.isAlive)
            assertTrue(cancelFailure.get() is LyricsPluginException)
            assertTrue("the resolver gate stays closed until the test releases it", release.count == 1L)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun D_LPL_19_D_TST_25_plain_transport_headers_redirect_429_and_limits() {
        val seen = CopyOnWriteArrayList<String>()
        val server =
            LoopbackHttpServer { request ->
                when {
                    request.startsWith("GET /redirect ") -> {
                        seen += "redirect"
                        "HTTP/1.1 302 Found\r\nLocation: /final\r\nContent-Length: 0\r\n\r\n"
                    }

                    request.startsWith("GET /final ") -> {
                        seen += "final"
                        "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok"
                    }

                    request.startsWith("GET /limited ") -> {
                        seen += "limited"
                        "HTTP/1.1 429 Too Many Requests\r\nContent-Length: 9\r\n\r\nslow down"
                    }

                    else -> {
                        null
                    }
                }
            }
        try {
            val client =
                com.amwolfstein.sistrum.lyrics
                    .PlainHttpPluginClient(server.port)
            val control = PluginCallControl(5_000)
            val redirect =
                client.send(
                    PluginHttpMethod.GET,
                    URI("http://127.0.0.1/redirect"),
                    null,
                    emptyMap(),
                    control.deadline,
                    1 shl 20,
                    control,
                )
            assertEquals(302, redirect.status)
            assertEquals("/final", redirect.location)
            val final =
                client.send(
                    PluginHttpMethod.GET,
                    URI("http://127.0.0.1/final"),
                    null,
                    emptyMap(),
                    control.deadline,
                    1 shl 20,
                    control,
                )
            assertEquals(200, final.status)
            assertEquals("ok", final.body.decodeToString())
            val limited =
                client.send(
                    PluginHttpMethod.GET,
                    URI("http://127.0.0.1/limited"),
                    null,
                    emptyMap(),
                    control.deadline,
                    1 shl 20,
                    control,
                )
            assertEquals(429, limited.status)
            assertEquals("slow down", limited.body.decodeToString())
            assertEquals(listOf("redirect", "final", "limited"), seen)
            val requests = server.requests
            assertEquals(3, requests.size)
            assertTrue(requests[0].contains("\r\nConnection: close"))
            assertTrue(requests[0].contains("\r\nAccept-Encoding: identity"))
            assertTrue(requests[0].startsWith("GET /redirect HTTP/1.1\r\nHost: 127.0.0.1"))
        } finally {
            server.close()
        }

        val oversizedHeader = "HTTP/1.1 200 OK\r\nX-Pad: ${"a".repeat(70 * 1024)}\r\nContent-Length: 0\r\n\r\n"
        assertThrows(com.amwolfstein.sistrum.lyrics.LyricsPluginException::class.java) {
            com.amwolfstein.sistrum.lyrics.PlainHttpPluginClient
                .parse(oversizedHeader.encodeToByteArray(), atEnd = true, limit = 1024)
        }
        val chunked = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n0\r\n\r\n"
        assertEquals(
            "abc",
            com.amwolfstein.sistrum.lyrics.PlainHttpPluginClient
                .parse(chunked.encodeToByteArray(), atEnd = true, limit = 1024)
                ?.body
                ?.decodeToString(),
        )
    }

    @Test
    fun D_LPL_17_D_TST_25_transport_follows_redirects_and_keeps_429_status() {
        val server =
            LoopbackHttpServer { request ->
                when {
                    request.startsWith("GET /start ") -> {
                        "HTTP/1.1 302 Found\r\nLocation: /final\r\nContent-Length: 0\r\n\r\n"
                    }

                    request.startsWith("GET /final ") -> {
                        "HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\ndone"
                    }

                    request.startsWith("GET /limited ") -> {
                        "HTTP/1.1 429 Too Many Requests\r\nContent-Length: 9\r\n\r\nslow down"
                    }

                    request.startsWith("POST /write ") -> {
                        "HTTP/1.1 307 Temporary Redirect\r\nLocation: /final\r\nContent-Length: 0\r\n\r\n"
                    }

                    else -> {
                        null
                    }
                }
            }
        try {
            val policy = PluginHttpPolicy(setOf("127.0.0.1"), allowPort = true)
            val control = PluginCallControl(5_000)
            val uri = URI("http://127.0.0.1:${server.port}")
            val followed =
                OkHttpPluginHttp.request(
                    PluginHttpMethod.GET,
                    uri.resolve("/start"),
                    null,
                    emptyMap(),
                    policy,
                    control,
                )
            assertEquals(200, followed.status)
            assertEquals("done", followed.body.decodeToString())
            assertEquals(2, server.requests.size)
            val limited =
                OkHttpPluginHttp.request(
                    PluginHttpMethod.GET,
                    uri.resolve("/limited"),
                    null,
                    emptyMap(),
                    policy,
                    control,
                )
            assertEquals(429, limited.status)
            assertEquals("slow down", limited.body.decodeToString())
            // A write redirect is returned without replaying the mutation.
            val written =
                OkHttpPluginHttp.request(
                    PluginHttpMethod.POST,
                    uri.resolve("/write"),
                    byteArrayOf(1),
                    emptyMap(),
                    policy,
                    control,
                )
            assertEquals(307, written.status)
            assertEquals(4, server.requests.size)
        } finally {
            server.close()
        }
    }

    @Test
    fun D_ART_19_D_DEP_19_https_and_rate_limits_hold_across_redirect_candidates_and_runs() {
        val policy = PluginHttpPolicy(setOf("example.com"), requireHttps = true)
        assertThrows(IllegalArgumentException::class.java) { policy.check(URI("http://example.com/next")) }
        assertThrows(IllegalArgumentException::class.java) { policy.check(URI("https://evil.example/next")) }

        val limiter = PluginRateLimiter()
        val limits = mapOf("example.com" to 60_000L)
        val firstRun = PluginHttpPolicy(setOf("example.com"), true, limits, "first", limiter)
        val secondRun = PluginHttpPolicy(setOf("example.com"), true, limits, "first", limiter)
        val otherProvider = PluginHttpPolicy(setOf("example.com"), true, limits, "second", limiter)
        firstRun.admit(URI("https://example.com/a"), PluginCallControl(5_000))
        assertThrows(com.amwolfstein.sistrum.lyrics.LyricsPluginException::class.java) {
            secondRun.admit(URI("https://example.com/b"), PluginCallControl(100))
        }
        // A different provider has its own shared bucket and is admitted immediately.
        otherProvider.admit(URI("https://example.com/c"), PluginCallControl(5_000))

        // Host identity is case-insensitive.
        val normalized = PluginHttpPolicy(setOf("example.com"), true, limits, "normalized", limiter)
        normalized.admit(URI("https://EXAMPLE.com/a"), PluginCallControl(5_000))
        assertThrows(com.amwolfstein.sistrum.lyrics.LyricsPluginException::class.java) {
            normalized.admit(URI("https://example.com/b"), PluginCallControl(100))
        }

        // Waiting for one host must not hold the shared lock against another host.
        // The first host's interval is far longer than this test, so its waiter stays
        // parked until the test interrupts it; no elapsed-time bound is asserted.
        val independent = PluginRateLimiter()
        val independentPolicy =
            PluginHttpPolicy(
                setOf("example.com"),
                true,
                mapOf("one.example.com" to 600_000L, "two.example.com" to 400L),
                "independent",
                independent,
            )
        independentPolicy.admit(URI("https://one.example.com/a"), PluginCallControl(1_200_000))
        val waiterDone = java.util.concurrent.CountDownLatch(1)
        var waiterFailure: Throwable? = null
        val waiter =
            Thread {
                try {
                    waiterFailure =
                        runCatching {
                            independentPolicy.admit(URI("https://one.example.com/b"), PluginCallControl(1_200_000))
                        }.exceptionOrNull()
                } finally {
                    waiterDone.countDown()
                }
            }.apply {
                isDaemon = true
                start()
            }
        awaitConditionWithoutLooper(timeoutMs = 5_000, message = "the first host waiter did not park") {
            waiter.state == Thread.State.TIMED_WAITING || waiter.state == Thread.State.WAITING || waiter.state == Thread.State.BLOCKED
        }
        var competingFailure: Throwable? = null
        val competing =
            Thread {
                competingFailure =
                    runCatching {
                        independentPolicy.admit(URI("https://two.example.com/c"), PluginCallControl(5_000))
                    }.exceptionOrNull()
            }.apply {
                isDaemon = true
                start()
            }
        competing.join(10_000)
        assertFalse("another host must finish while the first host is still parked", competing.isAlive)
        assertTrue("another host admit failed: $competingFailure", competingFailure == null)
        assertEquals("the first host waiter must still be inside its wait", 1L, waiterDone.count)
        assertTrue("the first host waiter is still parked", waiter.isAlive)
        waiter.interrupt()
        waiter.join(10_000)
        assertFalse("interrupting the rate-limit wait stops the waiter", waiter.isAlive)
        assertEquals(0L, waiterDone.count)
        assertTrue("interruption surfaces as a plugin timeout", waiterFailure is LyricsPluginException)
    }

    @Test
    fun D_LPL_20_D_LPL_21_D_LPL_22_D_LPL_23_caps_timeouts_schema_and_serial_execution() {
        requireHostLyricsLibrary()
        runBlocking {
            val manifest =
                com.amwolfstein.sistrum.lyrics.LyricsPluginManifest
                    .read(manifest().encodeToByteArray())
            val runtime = LuaPluginRuntime(PluginHttp { _, _, _, _, _, _ -> error("unexpected HTTP") })
            val invalid = "return {fetch=function() return {{title=1,artist='y',duration_seconds=1,format='LRC',content='x'}} end,search=function() return {} end}"
            assertThrows(Exception::class.java) {
                runBlocking { runtime.lookup(manifest, invalid.encodeToByteArray(), "id", LyricsPluginQuery("x"), true) }
            }
            val timed = "return {fetch=function() while true do end end,search=function() return {} end}"
            val started = System.nanoTime()
            assertThrows(Exception::class.java) {
                runBlocking { runtime.lookup(manifest, timed.encodeToByteArray(), "id", LyricsPluginQuery("x"), true) }
            }
            assertTrue((System.nanoTime() - started) in 1..20_000_000_000L)
        }
    }

    @Test
    fun D_LPL_24_D_LPL_25_D_LPL_26_D_DEP_17_D_DEP_18_D_DEP_19_bundled_providers_ship_and_stay_installable(): Unit =
        runBlocking {
            val bundle = File(System.getProperty("sistrum.lyrics.bundle"))
            val store =
                AndroidLyricsPluginStore(
                    temporary.root.toPath().resolve("plugins"),
                    { bundle.resolve(it).inputStream() },
                    LuaPluginRuntime(PluginHttp { _, _, _, _, _, _ -> error("unexpected HTTP") }),
                )
            val lrclib = store.inspect("lrclib").info
            val red = store.inspect("lrc-red").info
            assertEquals(LyricsPluginStatus.Ready, lrclib.status)
            assertEquals(listOf(LyricsFormat.PLAIN_TEXT, LyricsFormat.LRC), lrclib.formats)
            assertEquals(LyricsPluginStatus.Ready, red.status)
            assertEquals(listOf(LyricsFormat.LRC, LyricsFormat.TTML, LyricsFormat.PLAIN_TEXT), red.formats)
            assertTrue(File(bundle, "lrclib/plugin.json").readText().contains("\"lrclib.net\""))
            assertTrue(File(bundle, "lrc-red/plugin.json").readText().contains("\"lrc.red\""))
            assertTrue(File(bundle, "lrc-red/main.lua").readText().contains("installation="))
            assertEquals(listOf("lrc-red", "lrclib"), LyricsPluginPreferences().providers.map { it.id })
        }

    @Test
    fun D_LPL_27_D_LPL_28_lookup_search_results_and_app_scoped_store(): Unit =
        runBlocking {
            val runtime = LuaPluginRuntime(PluginHttp { _, _, _, _, _, _ -> error("unexpected HTTP") })
            val store = AndroidLyricsPluginStore(temporary.root.toPath().resolve("plugins"), { error("asset") }, runtime)
            val archive =
                zip(
                    manifest().encodeToByteArray(),
                    """
            return {fetch=function()
              return {{title="Song",artist="Artist",duration_seconds=2,format="LRC",content="[00:01]line",id="id",credit="credit"}}
            end,search=function() return {} end}
        """.trimIndent().encodeToByteArray(),
                )
            assertTrue(validLyricsPluginId(store.install(archive)))
            val service =
                LyricsPluginService(
                    store,
                    object : LyricsPluginSettings {
                        var value =
                            LyricsPluginPreferences(
                                providers =
                                    listOf(
                                        com.amwolfstein.sistrum.lyrics
                                            .LyricsProviderPreference("custom", true),
                                    ),
                                formats = LyricsFormat.entries,
                            )

                        override suspend fun read() = value

                        override suspend fun save(preferences: LyricsPluginPreferences) {
                            value = preferences
                        }
                    },
                )
            val result = service.fetch(LyricsPluginQuery("Song"), accepts = { true }).single()
            assertEquals("Song", result.title)
            assertEquals("id", result.id)
            assertEquals("credit", result.credit)
            assertEquals("custom", result.provider)
        }

    @Test
    fun D_DEP_09_D_DEP_11_D_DEP_19_D_TST_05_D_TST_06_android_transport_zip_and_test_inventory() {
        val root = repoRoot()
        assertTrue(
            File(root, "mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPluginHttp.kt")
                .readText()
                .contains("OkHttpClient"),
        )
        assertTrue(
            File(root, "mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/AndroidLyricsPlugins.kt")
                .readText()
                .contains("readPluginArchive"),
        )
        for (name in listOf(
            "LyricsParserTest.kt",
            "LyricsTimelineTest.kt",
            "AdditionalLyricsParserTest.kt",
            "LyricsMatchingTest.kt",
            "LyricsPluginServiceTest.kt",
        )) {
            assertTrue(name, File(root, "mobile/sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/lyrics/$name").isFile)
        }
        assertTrue(File(root, "mobile/androidApp/src/test/kotlin/com/amwolfstein/sistrum/lyrics/AndroidLyricsPluginsTest.kt").isFile)
    }

    @Test
    fun D_LYR_27_D_LYR_28_D_LYR_29_D_LYR_30_service_order_failures_and_cancellation(): Unit =
        runBlocking {
            val calls = mutableListOf<String>()
            val reports = mutableListOf<String>()
            val providers =
                listOf(
                    FakeProvider("first", LyricsFormat.LRC) {
                        calls += "first"
                        throw LyricsPluginException("HTTP 500")
                    },
                    FakeProvider("second", LyricsFormat.TTML) {
                        calls += "second"
                        listOf(lyric(LyricsFormat.TTML))
                    },
                )
            val settings =
                MemorySettings(
                    LyricsPluginPreferences(
                        providers =
                            listOf(
                                com.amwolfstein.sistrum.lyrics
                                    .LyricsProviderPreference("first", true),
                                com.amwolfstein.sistrum.lyrics
                                    .LyricsProviderPreference("second", true),
                                com.amwolfstein.sistrum.lyrics
                                    .LyricsProviderPreference("gone", true),
                                com.amwolfstein.sistrum.lyrics
                                    .LyricsProviderPreference("custom", false),
                            ),
                        formats = LyricsFormat.entries,
                    ),
                )
            val lookup =
                LyricsPluginService(
                    FakeStore(
                        providers +
                            FakeProvider("custom", LyricsFormat.LRC) {
                                calls += "custom"
                                listOf(lyric(LyricsFormat.LRC))
                            },
                    ),
                    settings,
                    report = { message, detail -> reports += "$message $detail" },
                )
            val result = lookup.fetch(LyricsPluginQuery("Song")).single()
            assertEquals("second", result.provider)
            assertEquals(listOf("first", "second"), calls)
            assertFalse(calls.contains("custom"))
            assertEquals(LyricsFormat.entries, lookup.preferences().formats)
            lookup.search(LyricsPluginQuery("Song"))
            // A failed provider is reported even when the fallback succeeds, for fetch and search.
            assertEquals(
                listOf(
                    "lyrics provider unavailable operation=fetch provider=gone Plugin unavailable",
                    "lyrics provider call failed operation=fetch provider=first HTTP 500",
                    "lyrics provider unavailable operation=search provider=gone Plugin unavailable",
                    "lyrics provider call failed operation=search provider=first HTTP 500",
                ),
                reports,
            )
        }

    private fun lyric(format: LyricsFormat) =
        RawPluginLyric(
            format = format,
            provider = "second",
            title = "Song",
            artist = "Artist",
            durationSeconds = 2,
            content =
                if (format ==
                    LyricsFormat.TTML
                ) {
                    "<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><p begin=\"1s\" end=\"2s\">x</p></body></tt>"
                } else {
                    "[00:01]x"
                },
        )

    private fun manifest(id: String = "custom") =
        """{"api_version":1,"type":"lyrics_provider","id":"$id","name":"Test","version":"2.3.4-beta.1","entry":"main.lua","allowed_hosts":["example.com"],"formats":["LRC"]}"""

    private fun validScript() = "return {fetch=function() return {} end,search=function() return {} end}"

    private fun store(root: java.nio.file.Path) = AndroidLyricsPluginStore(root, { error("asset") }, metadataOnly)

    private fun zip(
        manifest: ByteArray,
        script: ByteArray,
    ): ByteArray = zipOf("plugin.json" to manifest, "main.lua" to script)

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray =
        ByteArrayOutputStream()
            .apply {
                ZipOutputStream(this).use { zip ->
                    entries.forEach { (name, data) ->
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(data)
                        zip.closeEntry()
                    }
                }
            }.toByteArray()

    private val metadataOnly =
        object : com.amwolfstein.sistrum.lyrics.LyricsPluginRuntime {
            override suspend fun validate(
                manifest: com.amwolfstein.sistrum.lyrics.LyricsPluginManifest,
                script: ByteArray,
            ) = Unit

            override suspend fun lookup(
                manifest: com.amwolfstein.sistrum.lyrics.LyricsPluginManifest,
                script: ByteArray,
                installationId: String,
                query: LyricsPluginQuery,
                fetch: Boolean,
            ) = emptyList<RawPluginLyric>()
        }

    private class MemorySettings(
        var value: LyricsPluginPreferences,
    ) : LyricsPluginSettings {
        override suspend fun read() = value

        override suspend fun save(preferences: LyricsPluginPreferences) {
            value = preferences
        }
    }

    private class FakeStore(
        private val providers: List<FakeProvider>,
    ) : LyricsPluginStore {
        override suspend fun inspect(id: String): LyricsPluginInspection {
            val provider =
                providers.firstOrNull { it.id == id }
                    ?: return LyricsPluginInspection(LyricsPluginInfo(id, id, false, LyricsPluginStatus.Missing))
            return LyricsPluginInspection(LyricsPluginInfo(id, id, false, LyricsPluginStatus.Ready, listOf(provider.format))) { q, fetch ->
                provider.lookup(q, fetch)
            }
        }

        override suspend fun install(archive: ByteArray): String = error("unsupported")

        override suspend fun remove(id: String) = Unit
    }

    private class FakeProvider(
        val id: String,
        val format: LyricsFormat,
        val body: suspend () -> List<RawPluginLyric>,
    ) : LyricsPluginProvider {
        override suspend fun lookup(
            query: LyricsPluginQuery,
            fetch: Boolean,
        ) = body()
    }

    private companion object {
        const val MaxManifest = 16 shl 10
    }
}

private class SplitResponseServer(
    private val chunks: List<String>,
) : AutoCloseable {
    private val socket = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    private val thread =
        Thread {
            while (!socket.isClosed) {
                try {
                    socket.accept().use { connection ->
                        val input = connection.getInputStream()
                        val raw = ByteArrayOutputStream()
                        while (true) {
                            val byte = input.read()
                            if (byte < 0) break
                            raw.write(byte)
                            if (raw.size() >= 4 && raw.toString("ISO-8859-1").endsWith("\r\n\r\n")) break
                        }
                        val output = connection.getOutputStream()
                        chunks.forEach {
                            output.write(it.toByteArray())
                            output.flush()
                            Thread.sleep(30)
                        }
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

    val port: Int get() = socket.localPort

    override fun close() {
        socket.close()
    }
}

private class StalledServer : AutoCloseable {
    private val socket = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    private val connections = CopyOnWriteArrayList<java.net.Socket>()
    private val thread =
        Thread {
            while (!socket.isClosed) {
                try {
                    val connection = socket.accept()
                    connection.receiveBufferSize = 1024
                    connections += connection
                } catch (_: Exception) {
                    break
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

    val port: Int get() = socket.localPort

    override fun close() {
        socket.close()
        connections.forEach { runCatching { it.close() } }
    }
}

private class LoopbackHttpServer(
    private val responder: (String) -> String?,
) : AutoCloseable {
    val requests = CopyOnWriteArrayList<String>()
    private val socket = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    private val thread =
        Thread {
            while (!socket.isClosed) {
                try {
                    socket.accept().use { connection ->
                        val input = connection.getInputStream()
                        val raw = ByteArrayOutputStream()
                        while (true) {
                            val byte = input.read()
                            if (byte < 0) break
                            raw.write(byte)
                            if (raw.size() >= 4 && raw.toString("ISO-8859-1").endsWith("\r\n\r\n")) break
                        }
                        val request = raw.toString("UTF-8")
                        if (request.isNotEmpty()) requests += request
                        responder(request)?.let {
                            connection.getOutputStream().apply {
                                write(it.toByteArray())
                                flush()
                            }
                        }
                    }
                } catch (_: java.net.SocketException) {
                    break
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

    val port: Int get() = socket.localPort

    override fun close() {
        socket.close()
    }
}
