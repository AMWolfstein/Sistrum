package com.amwolfstein.sistrum.logging

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import android.util.Log as AndroidLog

internal data class FileLogEntry(
    val level: String,
    val category: String,
    val message: String,
)

/**
 * Port of desktop `RotatingLogFile` (D-DB-33): `logs/sistrum.log`, rotated at
 * 10 MiB, archives gzip-compressed and retained for 7 days or at most 7 files.
 * Writes are serialized off the caller's thread; a failed write is swallowed so
 * logging can never fail playback or the UI (D-DB-35).
 */
internal class RotatingLogFile(
    private val directory: File,
    private val maxBytes: Long = DefaultMaxBytes,
    private val retentionMillis: Long = DefaultRetentionMillis,
    private val maxArchives: Int = DefaultMaxArchives,
    private val clock: () -> Long = System::currentTimeMillis,
    private val dayMillis: Long = DefaultDayMillis,
    private val waitFor: suspend (Long) -> Unit = { delay(it) },
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val mutex = Mutex()
    private val entries = Channel<FileLogEntry>(capacity = 1024, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val failureCount = AtomicInteger()
    private val warnedFailureClasses = ConcurrentHashMap.newKeySet<String>()

    @Volatile private var started = false

    val activeFile: File get() = File(directory, ActiveName)

    /** Bounded count of swallowed file-logging failures; diagnostics stay in logcat. */
    internal val failures: Int get() = failureCount.get()
    internal val failureClasses: Set<String> get() = warnedFailureClasses.toSet()

    @Synchronized
    fun start() {
        if (started) return
        started = true
        scope.launch {
            try {
                mutex.withLock {
                    rotateStaleActive(clock())
                    maintainArchives(clock())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                recordFailure("startup", error)
            }
            for (entry in entries) writeSafely(entry)
        }
        // Desktop also rotates at midnight and re-applies the 7-day retention
        // even when no line reaches the size threshold.
        scope.launch {
            while (true) {
                try {
                    val now = clock()
                    val boundary = ((now / dayMillis) + 1) * dayMillis
                    waitFor((boundary - now).coerceAtLeast(1L))
                    mutex.withLock {
                        rotate(clock())
                        maintainArchives(clock())
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    recordFailure("rotation", error)
                }
            }
        }
    }

    /** Non-blocking producer used by app logging. Drops nothing while the channel is open. */
    fun enqueue(entry: FileLogEntry) {
        if (!started) return
        entries.trySend(entry)
    }

    /** Test seam and blocking logger: returns false instead of throwing on any disk failure. */
    suspend fun append(entry: FileLogEntry): Boolean =
        withContext(Dispatchers.IO) {
            writeSafely(entry)
        }

    private suspend fun writeSafely(entry: FileLogEntry): Boolean =
        try {
            mutex.withLock { write(entry) }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            recordFailure("write", error)
            false
        }

    private fun recordFailure(
        operation: String,
        error: Exception,
    ) {
        failureCount.updateAndGet { current -> if (current < MaxFailureCount) current + 1 else current }
        val kind = error::class.java.simpleName.ifBlank { "Exception" }
        if (warnedFailureClasses.add(kind)) {
            AndroidLog.w(LogTag, "log_${operation}_failed error=$kind")
        }
    }

    private fun write(entry: FileLogEntry) {
        if (!directory.exists() && !directory.mkdirs()) error("Could not create the log directory")
        if (!directory.isDirectory) error("The log directory is not a regular directory")
        val timestamp = clock()
        rotateStaleActive(timestamp)
        val line = buildLine(timestamp, entry)
        val bytes = line.toByteArray(Charsets.UTF_8)
        if (bytes.size > maxBytes) error("Log line exceeds the rotation limit")
        val active = activeFile
        if (active.length() > 0 && active.length() + bytes.size > maxBytes) {
            rotate(timestamp)
        }
        FileOutputStream(active, true).use { output ->
            output.write(bytes)
        }
    }

    /**
     * A log reopened after several days must not inherit the current day's
     * age. Rotate it under its original timestamp so retention can remove it.
     */
    private fun rotateStaleActive(now: Long) {
        val active = activeFile
        if (!active.isFile || active.length() == 0L) return
        val firstTimestamp =
            try {
                active.inputStream().bufferedReader().use { reader ->
                    val first = reader.readLine() ?: return@use null
                    Instant.parse(first.substringBefore(' ')).toEpochMilli()
                }
            } catch (error: Exception) {
                recordFailure("read", error)
                null
            } ?: active.lastModified().takeIf { it > 0L } ?: now
        if (firstTimestamp / dayMillis < now / dayMillis) {
            rotate(firstTimestamp)
            maintainArchives(now)
        }
    }

    private fun buildLine(
        timestamp: Long,
        entry: FileLogEntry,
    ): String {
        val instant = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(timestamp))
        val category = entry.category.replace('\n', ' ').take(64)
        val message = entry.message.replace("\r", "").replace("\n", "\\n")
        return "$instant level=${entry.level} category=$category msg=${message.quote()}\n"
    }

    private fun rotate(timestamp: Long) {
        val active = activeFile
        if (!active.isFile || active.length() == 0L) return
        var stamp = timestamp
        var archive: File
        do {
            archive = File(directory, "sistrum-${ArchiveFormatter.format(Instant.ofEpochMilli(stamp))}.log")
            stamp += 1
        } while (archive.exists() || File(archive.path + ".gz").exists())
        if (!active.renameTo(archive)) error("Could not move the active log")
        try {
            compress(archive)
        } catch (error: Exception) {
            // Leave the plain archive in place; maintainArchives retries compression later.
            recordFailure("compress", error)
        }
        maintainArchives(timestamp)
    }

    private fun compress(source: File) {
        val destination = File(source.path + ".gz")
        val temporary = File(source.path + ".gz.tmp")
        temporary.delete()
        try {
            GZIPOutputStream(FileOutputStream(temporary)).use { gzip ->
                source.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        gzip.write(buffer, 0, count)
                    }
                }
            }
            check(temporary.renameTo(destination)) { "Could not publish the compressed log" }
            source.delete()
        } catch (error: Exception) {
            temporary.delete()
            throw error
        }
    }

    /** Drops archives past seven days or past the newest seven; gzips any remaining plain archive. */
    internal fun maintainArchives(now: Long = clock()) {
        val files = directory.listFiles().orEmpty()
        val archives =
            files
                .mapNotNull { file ->
                    val timestamp =
                        ArchiveName.matchEntire(file.name)?.groupValues?.get(1)?.let { value ->
                            try {
                                ArchiveFormatter
                                    .parse(value, LocalDateTime::from)
                                    .toInstant(ZoneOffset.UTC)
                                    .toEpochMilli()
                            } catch (_: Exception) {
                                null
                            }
                        } ?: return@mapNotNull null
                    if (!file.isFile) return@mapNotNull null
                    file to timestamp
                }.sortedByDescending { it.second }
        archives.forEachIndexed { index, (file, timestamp) ->
            if (index >= maxArchives || timestamp < now - retentionMillis) {
                file.delete()
            } else if (file.name.endsWith(".log")) {
                try {
                    compress(file)
                } catch (error: Exception) {
                    recordFailure("compress", error)
                }
            }
        }
        files.filter { it.name.endsWith(".gz.tmp") }.forEach { it.delete() }
    }

    private fun String.quote(): String = "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    companion object {
        const val DefaultMaxBytes = 10L * 1024 * 1024
        const val DefaultRetentionMillis = 7L * 24 * 60 * 60 * 1000
        const val DefaultMaxArchives = 7
        const val DefaultDayMillis = 24L * 60 * 60 * 1000
        private const val MaxFailureCount = 1_000
        private const val LogTag = "SistrumLog"
        private const val ActiveName = "sistrum.log"
        private val ArchiveFormatter =
            DateTimeFormatter
                .ofPattern("yyyy-MM-dd'T'HH-mm-ss.SSS")
                .withZone(ZoneOffset.UTC)
        private val ArchiveName = Regex("""sistrum-(.+)\.log(?:\.gz)?""")
    }
}
