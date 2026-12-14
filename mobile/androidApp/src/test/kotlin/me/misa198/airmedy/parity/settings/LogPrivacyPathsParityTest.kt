package me.misa198.airmedy.parity.settings

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import me.misa198.airmedy.logging.AirmedyLog
import me.misa198.airmedy.logging.RotatingLogFile
import me.misa198.airmedy.lyrics.LyricsFormat
import me.misa198.airmedy.lyrics.LyricsPluginInfo
import me.misa198.airmedy.lyrics.LyricsPluginInspection
import me.misa198.airmedy.lyrics.LyricsPluginPreferences
import me.misa198.airmedy.lyrics.LyricsPluginProvider
import me.misa198.airmedy.lyrics.LyricsPluginQuery
import me.misa198.airmedy.lyrics.LyricsPluginService
import me.misa198.airmedy.lyrics.LyricsPluginSettings
import me.misa198.airmedy.lyrics.LyricsPluginStatus
import me.misa198.airmedy.lyrics.LyricsPluginStore
import me.misa198.airmedy.lyrics.logLyricsPluginFailure
import me.misa198.airmedy.pairing.MobileIdentity
import me.misa198.airmedy.pairing.MobilePlatform
import me.misa198.airmedy.pairing.PairingIdentityProvider
import me.misa198.airmedy.sync.AndroidLibrarySyncPuller
import me.misa198.airmedy.sync.LibrarySyncRequest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class LogPrivacyPathsParityTest {
    private val root = File(System.getProperty("java.io.tmpdir"), "airmedy-log-paths-${System.nanoTime()}")
    private var server: HttpServer? = null

    @After
    fun tearDown() {
        server?.stop(0)
        root.deleteRecursively()
    }

    @Test
    fun D_DB_34_a_real_lyrics_provider_error_never_logs_its_text() = runBlocking {
        root.mkdirs()
        val log = RotatingLogFile(root)
        AirmedyLog.install(log)
        val store = object : LyricsPluginStore {
            override suspend fun inspect(id: String): LyricsPluginInspection {
                val info = LyricsPluginInfo(id, "Provider $id", false, LyricsPluginStatus.Ready, LyricsFormat.entries)
                val provider = LyricsPluginProvider { _, _ ->
                    throw IllegalStateException("provider response token=plugin-secret payload={\"lyrics\":\"hidden\"} https://provider.example?key=other-secret")
                }
                return LyricsPluginInspection(info, provider)
            }
            override suspend fun install(archive: ByteArray): String = error("not used")
            override suspend fun remove(id: String) = Unit
        }
        val settings = object : LyricsPluginSettings {
            override suspend fun read() = LyricsPluginPreferences()
            override suspend fun save(preferences: LyricsPluginPreferences) = Unit
        }
        val service = LyricsPluginService(
            store = store,
            settings = settings,
            budgetMillis = 2_000,
            providerTimeoutMillis = 500,
            report = { message, _ -> logLyricsPluginFailure(message) },
        )
        runCatching { service.fetch(LyricsPluginQuery(title = "Title", artist = "Artist")) }
        waitFor { log.activeFile.isFile && log.activeFile.readText().contains("lyrics provider") }
        val text = log.activeFile.readText()
        assertFalse(text.contains("plugin-secret"))
        assertFalse(text.contains("other-secret"))
        assertFalse(text.contains("provider response"))
        assertFalse(text.contains("provider.example"))
        assertTrue(text.contains("operation=lyrics provider"))
    }

    @Test
    fun D_DB_34_a_real_sync_url_query_never_reaches_the_log() = runBlocking {
        root.mkdirs()
        val log = RotatingLogFile(root)
        AirmedyLog.install(log)
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/manifest") { exchange ->
                val body = "[]".toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }
        server = http
        val identity = object : PairingIdentityProvider {
            override suspend fun identity() = MobileIdentity("mobile", "Phone", MobilePlatform.Android, byteArrayOf(1))
            override suspend fun randomBytes(size: Int) = ByteArray(size)
            override suspend fun sign(input: ByteArray) = ByteArray(32)
            override suspend fun verify(publicKey: ByteArray, input: ByteArray, signature: ByteArray) = true
        }
        val secret = "sync-url-secret"
        val request = LibrarySyncRequest(
            version = 1,
            type = "plan",
            planId = "plan",
            desktopId = "desktop",
            mobileId = "mobile",
            manifestUrl = "http://127.0.0.1:${http.address.port}/manifest?token=$secret&key=other-secret",
            manifestHash = "",
            issuedAt = 0,
            signature = "",
        )
        AndroidLibrarySyncPuller(identity, root).manifest(request)
        waitFor { log.activeFile.isFile && log.activeFile.readText().contains("sync_manifest_loaded") }
        val text = log.activeFile.readText()
        assertFalse(text.contains(secret))
        assertFalse(text.contains("other-secret"))
        assertFalse(text.contains("127.0.0.1"))
        assertFalse(text.contains("/manifest"))
    }

    private fun waitFor(condition: () -> Boolean) {
        repeat(200) {
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue("Timed out waiting for the log file", condition())
    }
}
