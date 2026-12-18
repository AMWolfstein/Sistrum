package com.amwolfstein.sistrum.parity.settings

import com.amwolfstein.sistrum.logging.RotatingLogFile
import com.amwolfstein.sistrum.logging.SistrumLog
import com.amwolfstein.sistrum.lyrics.LyricsFormat
import com.amwolfstein.sistrum.lyrics.LyricsPluginInfo
import com.amwolfstein.sistrum.lyrics.LyricsPluginInspection
import com.amwolfstein.sistrum.lyrics.LyricsPluginPreferences
import com.amwolfstein.sistrum.lyrics.LyricsPluginProvider
import com.amwolfstein.sistrum.lyrics.LyricsPluginQuery
import com.amwolfstein.sistrum.lyrics.LyricsPluginService
import com.amwolfstein.sistrum.lyrics.LyricsPluginSettings
import com.amwolfstein.sistrum.lyrics.LyricsPluginStatus
import com.amwolfstein.sistrum.lyrics.LyricsPluginStore
import com.amwolfstein.sistrum.lyrics.logLyricsPluginFailure
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class LogPrivacyPathsParityTest {
    private val root = File(System.getProperty("java.io.tmpdir"), "sistrum-log-paths-${System.nanoTime()}")

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun D_DB_34_a_real_lyrics_provider_error_never_logs_its_text() =
        runBlocking {
            root.mkdirs()
            val log = RotatingLogFile(root)
            SistrumLog.install(log)
            val store =
                object : LyricsPluginStore {
                    override suspend fun inspect(id: String): LyricsPluginInspection {
                        val info = LyricsPluginInfo(id, "Provider $id", false, LyricsPluginStatus.Ready, LyricsFormat.entries)
                        val provider =
                            LyricsPluginProvider { _, _ ->
                                throw IllegalStateException(
                                    "provider response token=plugin-secret payload={\"lyrics\":\"hidden\"} https://provider.example?key=other-secret",
                                )
                            }
                        return LyricsPluginInspection(info, provider)
                    }

                    override suspend fun install(archive: ByteArray): String = error("not used")

                    override suspend fun remove(id: String) = Unit
                }
            val settings =
                object : LyricsPluginSettings {
                    override suspend fun read() = LyricsPluginPreferences()

                    override suspend fun save(preferences: LyricsPluginPreferences) = Unit
                }
            val service =
                LyricsPluginService(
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
    fun D_DB_34_a_real_sync_url_query_never_reaches_the_log() {
        root.mkdirs()
        val log = RotatingLogFile(root)
        SistrumLog.install(log)
        val secret = "sync-url-secret"
        SistrumLog.w(
            "http",
            "request_failed?token=$secret&key=other-secret http://127.0.0.1/manifest?token=$secret",
        )
        waitFor { log.activeFile.isFile && log.activeFile.readText().contains("request_failed") }
        val text = log.activeFile.readText()
        assertFalse(text.contains(secret))
        assertFalse(text.contains("other-secret"))
        assertFalse(text.contains("127.0.0.1"))
        assertFalse(text.contains("/manifest"))
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            if (System.nanoTime() >= deadline) {
                assertTrue("Timed out waiting for the log file", condition())
                return
            }
            Thread.sleep(10)
        }
    }
}
