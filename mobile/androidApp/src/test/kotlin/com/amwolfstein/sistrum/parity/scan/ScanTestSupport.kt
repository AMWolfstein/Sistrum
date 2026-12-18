package com.amwolfstein.sistrum.parity.scan

import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.ArtworkCache
import com.amwolfstein.sistrum.domain.ArtworkSize
import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.metadata.MetadataExtractor
import com.amwolfstein.sistrum.library.metadata.ScanFile
import com.amwolfstein.sistrum.library.scan.AccessibleFolder
import com.amwolfstein.sistrum.library.scan.FolderScan
import com.amwolfstein.sistrum.library.scan.FolderTree
import com.amwolfstein.sistrum.library.scan.LibraryClock
import com.amwolfstein.sistrum.library.scan.LibraryFiles
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.scan.ScanScheduling
import com.amwolfstein.sistrum.parity.support.awaitConditionSuspend
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.time.Duration

internal class FakeLibraryFiles : LibraryFiles {
    val scans = ConcurrentHashMap<String, FolderScan>()
    val failures = ConcurrentHashMap.newKeySet<String>()
    val partialFailures = ConcurrentHashMap.newKeySet<String>()
    val unverifiedEmpty = ConcurrentHashMap.newKeySet<String>()
    val artistImageFailures = ConcurrentHashMap.newKeySet<String>()
    val artistImages = ConcurrentHashMap<String, ByteArray>()
    val scansPerformed = AtomicInteger()

    @Volatile var selecting = false

    @Volatile var delaySelection = false
    val opened = ConcurrentHashMap.newKeySet<String>()

    fun set(
        root: String,
        files: List<ScanFile>,
        images: List<String> = emptyList(),
    ) {
        scans[root] = FolderScan(files, images)
    }

    fun fail(root: String) {
        failures.add(root)
    }

    fun recover(root: String) {
        failures.remove(root)
    }

    override suspend fun select(locator: String): AccessibleFolder {
        selecting = true
        try {
            if (delaySelection) delay(30)
            val path = locator.removeSuffix("/")
            return AccessibleFolder(
                id =
                    java.util.UUID
                        .randomUUID()
                        .toString(),
                path = path,
                bookmark = "grant:$locator:${java.util.UUID.randomUUID()}".toByteArray(),
            )
        } finally {
            selecting = false
        }
    }

    override suspend fun scan(folder: AccessibleFolder): FolderScan {
        scansPerformed.incrementAndGet()
        if (folder.path in failures) throw LibraryException(LibraryError.UnavailableFolder)
        if (folder.path in partialFailures) {
            throw com.amwolfstein.sistrum.library.scan.PartialFolderScanException(
                folder.path,
                java.io.IOException("Denied subdirectory"),
            )
        }
        val scan = scans[folder.path] ?: FolderScan(emptyList(), emptyList())
        val ambiguous =
            unverifiedEmpty
                .filter {
                    com.amwolfstein.sistrum.domain.LibraryPolicy
                        .contains(folder.path, it)
                }.toSet()
        return if (ambiguous.isEmpty()) {
            scan
        } else {
            scan.copy(
                unverifiedDirectories = scan.unverifiedDirectories + ambiguous,
            )
        }
    }

    override suspend fun <T> open(
        file: ScanFile,
        operation: suspend (ScanFile) -> T,
    ): T {
        opened.add(file.path)
        return operation(file.copy(accessPath = "opened:${file.path}"))
    }

    override suspend fun artistImage(
        folder: AccessibleFolder,
        directory: String,
    ): ByteArray? {
        if (directory in artistImageFailures) throw java.io.IOException("Cannot read $directory")
        return artistImages[directory]
    }
}

internal open class FakeExtractor : MetadataExtractor {
    val calls = AtomicInteger()
    val active = AtomicInteger()
    val maximum = AtomicInteger()
    val failing = ConcurrentHashMap.newKeySet<String>()
    val rawArtists = ConcurrentHashMap<String, String>()
    val rawAlbumArtists = ConcurrentHashMap<String, String>()
    val rawGenres = ConcurrentHashMap<String, String>()
    val rawComposers = ConcurrentHashMap<String, String>()
    val albumTitles = ConcurrentHashMap<String, String>()
    val withArtwork = ConcurrentHashMap.newKeySet<String>()

    @Volatile var blocked = false

    @Volatile var delayMillis = 0L

    override suspend fun extract(file: ScanFile): MetadataRead {
        calls.incrementAndGet()
        val running = active.incrementAndGet()
        maximum.accumulateAndGet(running) { left, right -> maxOf(left, right) }
        try {
            while (blocked) delay(1)
            if (delayMillis > 0) delay(delayMillis)
            if (file.path in failing) throw java.io.IOException("Corrupt ${file.path}")
            val track =
                Track(
                    path = file.path,
                    title = "Song",
                    rawArtistNames = rawArtists[file.path] ?: "Artist A|Artist B",
                    rawAlbumArtistNames = rawAlbumArtists[file.path] ?: "",
                    rawGenreNames = rawGenres[file.path] ?: "",
                    rawComposerNames = rawComposers[file.path] ?: "",
                    fileSize = file.size,
                    mtime = file.mtime,
                    format = file.path.substringAfterLast('.', ""),
                )
            return MetadataRead(
                track = track,
                album = Album(title = albumTitles[file.path] ?: ""),
                artwork = if (file.path in withArtwork) byteArrayOf(1, 2, 3) else null,
            )
        } finally {
            active.decrementAndGet()
        }
    }
}

internal class FakeArtwork : ArtworkCache {
    val saved = AtomicInteger()
    val cleanups = AtomicInteger()

    @Volatile var activeKeys: Set<String> = emptySet()

    @Volatile var failSaves = false

    override suspend fun save(data: ByteArray): String {
        if (failSaves) throw java.io.IOException("Artwork cache unavailable")
        saved.incrementAndGet()
        return "art.jpg"
    }

    override suspend fun original(key: String): ByteArray? = null

    override suspend fun artwork(
        key: String,
        size: ArtworkSize,
    ): ByteArray? = null

    override suspend fun cleanup(activeKeys: suspend () -> Set<String>) {
        this.activeKeys = activeKeys()
        cleanups.incrementAndGet()
    }
}

internal class FakeScheduling : ScanScheduling {
    val applied = mutableListOf<String>()

    override fun apply(settings: com.amwolfstein.sistrum.domain.LibrarySettings) {
        applied.add(settings.interval)
    }
}

internal class PausedDispatcher : kotlinx.coroutines.CoroutineDispatcher() {
    private val queued = mutableListOf<Runnable>()

    override fun dispatch(
        context: kotlin.coroutines.CoroutineContext,
        block: Runnable,
    ) {
        synchronized(queued) { queued.add(block) }
    }

    fun runAll() {
        while (true) {
            val next = synchronized(queued) { queued.removeFirstOrNull() } ?: return
            next.run()
        }
    }
}

internal class FakeForegroundScanOwner : com.amwolfstein.sistrum.library.scan.ForegroundScanOwner {
    val requests = mutableListOf<com.amwolfstein.sistrum.library.scan.ForegroundScanRequest>()

    override val ownsScans: Boolean = true

    /** False simulates Android refusing a background foreground start (WorkManager fallback). */
    @Volatile var accept: Boolean = true

    override fun request(request: com.amwolfstein.sistrum.library.scan.ForegroundScanRequest): Boolean {
        requests.add(request)
        return accept
    }
}

internal class TestLibraryClock : LibraryClock {
    private val lock = Any()
    private val waiters = mutableListOf<Waiter>()

    private class Waiter(
        val duration: Duration,
        val continuation: kotlinx.coroutines.CancellableContinuation<Unit>,
    )

    override suspend fun sleep(duration: Duration) {
        suspendCancellableCoroutine { continuation ->
            val waiter = Waiter(duration, continuation)
            synchronized(lock) { waiters.add(waiter) }
            continuation.invokeOnCancellation {
                synchronized(lock) { waiters.remove(waiter) }
            }
        }
    }

    fun pending(): List<Duration> = synchronized(lock) { waiters.map { it.duration } }

    fun advance() {
        val waiter = synchronized(lock) { waiters.removeFirstOrNull() } ?: return
        waiter.continuation.resume(Unit)
    }
}

internal class MapFolderTree(
    private val entries: Map<String, List<com.amwolfstein.sistrum.library.scan.TreeEntry>>,
    private val unverifiedEmpty: Set<String> = emptySet(),
) : FolderTree {
    override suspend fun list(
        directory: com.amwolfstein.sistrum.library.scan.TreeDirectory,
    ): com.amwolfstein.sistrum.library.scan.TreeListing {
        val children =
            entries[directory.path]
                ?: throw java.io.IOException("Cannot list ${directory.path}")
        val complete = children.isNotEmpty() || directory.path !in unverifiedEmpty
        return com.amwolfstein.sistrum.library.scan
            .TreeListing(children, complete)
    }
}

internal suspend fun eventually(
    timeoutMillis: Long = 10_000,
    predicate: suspend () -> Boolean,
) = awaitConditionSuspend(
    timeoutMs = timeoutMillis,
    message = "condition did not become true",
    pumpMain = false,
    pollMs = 2,
    condition = predicate,
)

internal fun scanFile(
    path: String,
    size: Long = 1,
    mtime: Long = 1,
) = ScanFile(path, size, mtime)

internal fun <T> runBlockingOn(block: suspend () -> T): T = kotlinx.coroutines.runBlocking { block() }
