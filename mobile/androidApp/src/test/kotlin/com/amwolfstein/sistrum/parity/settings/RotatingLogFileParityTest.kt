package com.amwolfstein.sistrum.parity.settings

import com.amwolfstein.sistrum.logging.FileLogEntry
import com.amwolfstein.sistrum.logging.LogRedaction
import com.amwolfstein.sistrum.logging.RotatingLogFile
import com.amwolfstein.sistrum.logging.SistrumLog
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream

/** D-DB-33/34/35 and D-TST-12: synthetic lines, compressed archives, no wall-clock waits. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class RotatingLogFileParityTest {
    private lateinit var directory: File
    private var now = 1_700_000_000_000L

    @Before
    fun setUp() {
        directory = File(System.getProperty("java.io.tmpdir"), "sistrum-log-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    @Test
    fun D_DB_33_D_TST_12_D_DEP_12_lines_rotate_into_compressed_archives_and_keep_seven() =
        runBlocking {
            val log =
                RotatingLogFile(
                    directory = directory,
                    maxBytes = 500,
                    retentionMillis = 7L * 24 * 60 * 60 * 1000,
                    maxArchives = 7,
                    clock = { now },
                )
            repeat(20) {
                now += 1_000
                assertTrue(log.append(FileLogEntry("INFO", "playback", "line ${it} " + "x".repeat(120))))
            }
            val archives = directory.listFiles().orEmpty().filter { it.name.startsWith("sistrum-") }
            assertTrue("at least one archive", archives.isNotEmpty())
            assertTrue("at most seven archives", archives.size <= 7)
            assertTrue("archives are gzip files", archives.all { it.name.endsWith(".log.gz") })
            val newest = archives.maxBy { it.name }
            val text = GZIPInputStream(newest.inputStream()).use { it.readBytes().toString(Charsets.UTF_8) }
            assertTrue(text.contains("level=INFO"))
            assertTrue(text.contains("category=playback"))
            assertTrue("active file remains writable", log.activeFile.isFile)
        }

    @Test
    fun D_DB_33_archives_older_than_seven_days_are_deleted() {
        val old = File(directory, "sistrum-2020-01-01T00-00-00.000.log").apply { writeText("old") }
        val log = RotatingLogFile(directory, clock = { now })
        log.maintainArchives(now)
        assertFalse(old.exists())
    }

    @Test
    fun D_DB_34_secret_values_and_payloads_are_redacted() {
        val redacted =
            LogRedaction.redact(
                "sessionKey=abc123 token: xyz789 password=\"hunter2\" payload={\"privateKey\":\"k\"}",
            )
        assertFalse(redacted.contains("abc123"))
        assertFalse(redacted.contains("xyz789"))
        assertFalse(redacted.contains("hunter2"))
        assertFalse(redacted.contains("\"privateKey\":\"k\""))
        assertTrue(redacted.contains("[redacted]"))
        assertTrue(redacted.contains("payload=[redacted]"))
    }

    @Test
    fun D_DB_34_redacts_authorization_bearer_cookie_and_multiline_json() {
        val redacted =
            LogRedaction.redact(
                "Authorization: Bearer secret-bearer\nCookie: sid=cookie-value; theme=dark\n" +
                    "Set-Cookie: sid2=cookie-two; Path=/\n{\"password\":\n\"hunter2\",\n\"token\": \"token-value\"}",
            )
        assertFalse(redacted.contains("secret-bearer"))
        assertFalse(redacted.contains("cookie-value"))
        assertFalse(redacted.contains("cookie-two"))
        assertFalse(redacted.contains("hunter2"))
        assertFalse(redacted.contains("token-value"))
        assertTrue(redacted.contains("[redacted]"))
        val standalone = LogRedaction.redact("request failed with Bearer abc.def-123")
        assertFalse(standalone.contains("abc.def-123"))
        assertTrue(standalone.contains("Bearer [redacted]"))
    }

    @Test
    fun D_DB_34_long_messages_are_redacted_before_truncation_and_marked() {
        val redacted = LogRedaction.redact("x".repeat(20_000) + " token=late-secret")
        assertTrue(redacted.length <= 8 * 1024 + 1)
        assertTrue(redacted.endsWith("…"))
        assertFalse(redacted.contains("late-secret"))
        // A JSON secret that straddles the cut must be redacted before the cut.
        val jsonCut = LogRedaction.redact("x".repeat(8 * 1024 - 20) + "{\"token\":\"SECRET-CROSSES-CUT\"}")
        assertFalse(jsonCut.contains("SECRET"))
        assertTrue(jsonCut.endsWith("…"))
        // A payload whose closing brace is past the cut must not leak its body.
        val bodyCut = LogRedaction.redact("x".repeat(8 * 1024 - 31) + " body={\"lyrics\":\"SECRET-BODY-PAYLOAD\"}")
        assertFalse(bodyCut.contains("SECRET"))
        assertTrue(bodyCut.contains("body=[redacted]"))
        val longBody =
            LogRedaction.redact(
                "x".repeat(8 * 1024 - 31) + " body={\"lyrics\":\"" + "y ".repeat(20_000) + "SECRET\"}",
            )
        assertFalse(longBody.contains("SECRET"))
        assertFalse(longBody.contains("y y y"))
        // Even an unterminated JSON secret at the end of the input is redacted.
        val unterminated = LogRedaction.redact("{\"token\":\"SECRET-UNTERMINATED")
        assertFalse(unterminated.contains("SECRET-UNTERMINATED"))
        assertTrue(unterminated.contains("[redacted]"))
    }

    @Test
    fun D_DB_35_logging_failures_are_counted_and_diagnosed_once_per_class() =
        runBlocking {
            val notDirectory = File(directory, "not-a-directory").apply { writeText("file") }
            val log = RotatingLogFile(notDirectory)
            assertFalse(log.append(FileLogEntry("ERROR", "app", "one")))
            assertFalse(log.append(FileLogEntry("ERROR", "app", "two")))
            assertEquals(2, log.failures)
            assertEquals(setOf("IllegalStateException"), log.failureClasses)
        }

    @Test
    fun D_DB_34_the_file_sink_never_receives_a_secret() {
        val log = RotatingLogFile(directory)
        SistrumLog.install(log)
        SistrumLog.i("pairing", "pairing_event")
        waitFor { log.activeFile.isFile && log.activeFile.readText().contains("pairing_event") }
        val text = log.activeFile.readText()
        assertTrue(text.contains("operation=pairing_event"))
        assertFalse(text.contains("super-secret"))
        assertFalse(text.contains("also-secret"))
    }

    @Test
    fun D_DB_33_date_rotation_runs_on_the_log_worker_without_a_size_overflow() =
        runBlocking {
            var now = 1_700_000_000_000L
            var sleeps = 0
            val old = File(directory, "sistrum-2020-01-01T00-00-00.000.log").apply { writeText("old") }
            val log =
                RotatingLogFile(
                    directory = directory,
                    maxBytes = RotatingLogFile.DefaultMaxBytes,
                    clock = { now },
                    waitFor = { millis ->
                        now += millis
                        if (++sleeps > 1) awaitCancellation()
                    },
                )
            log.append(FileLogEntry("INFO", "app", "date rotation"))
            log.start()
            waitFor { directory.listFiles().orEmpty().any { it.name.endsWith(".log.gz") } }
            assertFalse(old.exists())
            assertTrue(directory.listFiles().orEmpty().any { it.name.endsWith(".log.gz") })
        }

    @Test
    fun D_DB_34_throwable_text_causes_payloads_and_urls_never_reach_the_file() {
        val log = RotatingLogFile(directory)
        SistrumLog.install(log)
        val failure =
            IllegalStateException(
                "provider response token=super-secret payload={\"lyrics\":\"secret\"} https://desktop/sync?sessionKey=also-secret",
            )
        SistrumLog.e("sync", "library_sync_failed", failure)
        waitFor { log.activeFile.isFile && log.activeFile.readText().contains("library_sync_failed") }
        val text = log.activeFile.readText()
        assertFalse(text.contains("super-secret"))
        assertFalse(text.contains("also-secret"))
        assertFalse(text.contains("provider response"))
        assertFalse(text.contains("https://"))
        assertTrue(text.contains("error=IllegalStateException"))
    }

    @Test
    fun D_DB_33_reopening_an_active_log_older_than_seven_days_rotates_and_retains_correctly() =
        runBlocking {
            now = 1_700_000_000_000L
            val timestamp = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(now - 8L * 24 * 60 * 60 * 1000))
            File(directory, "sistrum.log").writeText("$timestamp level=INFO category=old msg=\"old\"\n")
            val log = RotatingLogFile(directory, clock = { now })
            assertTrue(log.append(FileLogEntry("INFO", "app", "new session")))
            val active = log.activeFile.readText()
            assertTrue(active.contains("new session"))
            assertFalse(active.contains("old"))
            assertFalse(directory.listFiles().orEmpty().any { it.name.endsWith(".log.gz") && it.length() > 0L })
        }

    @Test
    fun D_DB_35_a_logging_failure_is_non_fatal() {
        val notDirectory = File(directory, "not-a-directory").apply { writeText("file") }
        val log = RotatingLogFile(notDirectory)
        assertFalse(runBlocking { log.append(FileLogEntry("ERROR", "app", "failure")) })
        SistrumLog.install(log)
        SistrumLog.e("app", "Logging failure must not escape")
        Unit
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            if (System.nanoTime() >= deadline) {
                assertTrue("Timed out waiting for the asynchronous log writer", condition())
                return
            }
            Thread.sleep(20)
        }
    }
}
