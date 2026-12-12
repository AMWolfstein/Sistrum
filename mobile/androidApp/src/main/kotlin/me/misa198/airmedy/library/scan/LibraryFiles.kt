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

    suspend fun refreshedBookmark(folder: AccessibleFolder): ByteArray? = null

    suspend fun artistImage(folder: AccessibleFolder, directory: String): ByteArray? = null
}

internal fun unavailableFolder(): Nothing =
    throw LibraryException(LibraryError.UnavailableFolder)
