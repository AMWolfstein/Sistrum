package com.amwolfstein.sistrum.library.scan

import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.library.metadata.ScanFile

/**
 * Port of desktop `LibraryFiles`. [locator] is a tree URI on Android and a
 * filesystem path in host tests.
 */

/** An open audio file. [reader] and [writer] share one file descriptor. */
internal open class DocumentHandle(
    private val reader: java.nio.channels.FileChannel,
    private val writer: java.nio.channels.FileChannel,
) {
    /** The current bytes from the start, to their real end. Closing it keeps the handle open. */
    open fun input(): java.io.InputStream {
        reader.position(0)
        return object : java.io.FilterInputStream(
            java.nio.channels.Channels
                .newInputStream(reader),
        ) {
            override fun close() = Unit
        }
    }

    /**
     * Replaces the content only if [unchanged] still holds under an exclusive file lock, checked
     * immediately before truncating. Writers that honor locks are shut out. The storage framework
     * offers no conditional replace, so one that ignores them keeps the instant between the check
     * and the truncate.
     */
    fun replaceIf(
        source: java.io.InputStream,
        unchanged: () -> Boolean,
    ): Boolean {
        // No lock, no write: held elsewhere (null), held here, or unobtainable for any other reason.
        val lock =
            try {
                tryLock() ?: return false
            } catch (held: java.nio.channels.OverlappingFileLockException) {
                return false
            } catch (failed: java.io.IOException) {
                return false
            }
        try {
            if (!unchanged()) return false
            replace(source)
            return true
        } finally {
            lock.release()
        }
    }

    open fun tryLock(): java.nio.channels.FileLock? = writer.tryLock()

    /** Truncates, writes [source] through the same descriptor and syncs. */
    open fun replace(source: java.io.InputStream) {
        writer.truncate(0)
        writer.position(0)
        val output =
            java.nio.channels.Channels
                .newOutputStream(writer)
        source.copyTo(output, 64 * 1024)
        writer.force(true)
    }
}

internal interface LibraryFiles {
    suspend fun select(locator: String): AccessibleFolder

    suspend fun scan(folder: AccessibleFolder): FolderScan

    /**
     * Releases what [select] acquired for a pick that was then rejected.
     * [keeping] are the folders still watched; anything one of them owns stays.
     */
    suspend fun discard(
        selected: AccessibleFolder,
        keeping: List<AccessibleFolder>,
    ) {}

    suspend fun <T> withAccess(
        folder: AccessibleFolder,
        operation: suspend () -> T,
    ): T = operation()

    /**
     * Opens [file] long enough for a native reader. SAF implementations expose
     * an already open descriptor as `/proc/self/fd/N` and close it afterwards;
     * filesystem implementations simply pass the path through.
     */
    suspend fun <T> open(
        file: ScanFile,
        operation: suspend (ScanFile) -> T,
    ): T = operation(file)

    /**
     * Desktop `withAccess(folder) { analyzer.analyze(path:) }`: runs
     * [operation] with a path a native reader can open for the track at
     * [path] inside [folder]. SAF implementations open the document and pass
     * `/proc/self/fd/N`; filesystem implementations pass [path] through.
     */
    suspend fun <T> openTrack(
        folder: AccessibleFolder,
        path: String,
        operation: suspend (String) -> T,
    ): T = withAccess(folder) { operation(path) }

    /** A shareable document URI for [path], or null on a filesystem-only host. */
    suspend fun fileUri(
        folder: AccessibleFolder,
        path: String,
    ): android.net.Uri? = null

    /** Streams the current bytes, never materialising the whole file. */
    suspend fun <T> readStream(
        folder: AccessibleFolder,
        path: String,
        block: (java.io.InputStream) -> T,
    ): T =
        withAccess(folder) {
            java.io
                .File(path)
                .inputStream()
                .use(block)
        }

    /**
     * Opens [path] once for reading and writing. Every call on the handle acts on that same file,
     * so a replacement that takes over its name after the open is never touched.
     */
    suspend fun <T> editInPlace(
        folder: AccessibleFolder,
        path: String,
        block: (DocumentHandle) -> T,
    ): T =
        withAccess(folder) {
            java.io.RandomAccessFile(path, "rw").use { block(DocumentHandle(it.channel, it.channel)) }
        }

    suspend fun refreshedBookmark(folder: AccessibleFolder): ByteArray? = null

    suspend fun artistImage(
        folder: AccessibleFolder,
        directory: String,
    ): ByteArray? = null

    /**
     * Desktop `NativeLibraryFiles.audioFile`: an existing readable regular
     * audio file at [path] inside [folder], with its size and second-precision
     * modification time. Null when the entry does not resolve.
     */
    suspend fun audioFile(
        folder: AccessibleFolder,
        path: String,
    ): ScanFile? {
        if (!path.startsWith("/") || path.contains('\u0000')) return null
        if (!com.amwolfstein.sistrum.domain.LibraryPolicy
                .contains(folder.path, path) || path == folder.path
        ) {
            return null
        }
        if (!LibraryWalk.isAudio(path)) return null
        return try {
            val file = java.io.File(path)
            if (!file.isFile || !file.canRead()) return null
            if (file.canonicalPath != path) return null
            ScanFile(path = path, size = file.length(), mtime = file.lastModified() / 1_000)
        } catch (_: java.io.IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}

internal fun unavailableFolder(): Nothing = throw LibraryException(LibraryError.UnavailableFolder)
