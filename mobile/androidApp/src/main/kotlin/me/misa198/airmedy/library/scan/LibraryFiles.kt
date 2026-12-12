package me.misa198.airmedy.library.scan

import me.misa198.airmedy.domain.LibraryError
import me.misa198.airmedy.domain.LibraryException
import me.misa198.airmedy.library.metadata.ScanFile

/**
 * Port of desktop `LibraryFiles`. [locator] is a tree URI on Android and a
 * filesystem path in host tests.
 */
internal interface LibraryFiles {
    suspend fun select(locator: String): AccessibleFolder

    suspend fun scan(folder: AccessibleFolder): FolderScan

    /**
     * Releases what [select] acquired for a pick that was then rejected.
     * [keeping] are the folders still watched; anything one of them owns stays.
     */
    suspend fun discard(selected: AccessibleFolder, keeping: List<AccessibleFolder>) {}

    suspend fun <T> withAccess(folder: AccessibleFolder, operation: suspend () -> T): T = operation()

    /**
     * Opens [file] long enough for a native reader. SAF implementations expose
     * an already open descriptor as `/proc/self/fd/N` and close it afterwards;
     * filesystem implementations simply pass the path through.
     */
    suspend fun <T> open(file: ScanFile, operation: suspend (ScanFile) -> T): T = operation(file)

    /**
     * Desktop `withAccess(folder) { analyzer.analyze(path:) }`: runs
     * [operation] with a path a native reader can open for the track at
     * [path] inside [folder]. SAF implementations open the document and pass
     * `/proc/self/fd/N`; filesystem implementations pass [path] through.
     */
    suspend fun <T> openTrack(folder: AccessibleFolder, path: String, operation: suspend (String) -> T): T =
        withAccess(folder) { operation(path) }

    suspend fun refreshedBookmark(folder: AccessibleFolder): ByteArray? = null

    suspend fun artistImage(folder: AccessibleFolder, directory: String): ByteArray? = null

    /**
     * Desktop `NativeLibraryFiles.audioFile`: an existing readable regular
     * audio file at [path] inside [folder], with its size and second-precision
     * modification time. Null when the entry does not resolve.
     */
    suspend fun audioFile(folder: AccessibleFolder, path: String): ScanFile? {
        if (!path.startsWith("/") || path.contains('\u0000')) return null
        if (!me.misa198.airmedy.domain.LibraryPolicy.contains(folder.path, path) || path == folder.path) return null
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

internal fun unavailableFolder(): Nothing =
    throw LibraryException(LibraryError.UnavailableFolder)
