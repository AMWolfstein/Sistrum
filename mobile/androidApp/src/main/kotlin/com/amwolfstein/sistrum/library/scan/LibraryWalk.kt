package com.amwolfstein.sistrum.library.scan

import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.library.metadata.ScanFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A platform folder root plus the grant needed to read it again later. */
internal data class AccessibleFolder(
    val id: String,
    val path: String,
    val bookmark: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is AccessibleFolder && id == other.id && path == other.path && bookmark.contentEquals(other.bookmark)

    override fun hashCode(): Int = 31 * (31 * id.hashCode() + path.hashCode()) + bookmark.contentHashCode()
}

internal data class FolderScan(
    val files: List<ScanFile>,
    val imageDirectories: List<String>,
    /**
     * Directories whose empty listing the platform could not prove. Android's
     * stock storage provider converts a failed `listFiles()` into an empty
     * cursor, so an empty cursor is not evidence that the directory is empty.
     */
    val unverifiedDirectories: Set<String> = emptySet(),
)

/** One directory as the walker sees it. [locator] is opaque to the walker. */
internal data class TreeDirectory(
    val path: String,
    val locator: String,
)

/**
 * Children of one directory plus whether the provider could prove the list is
 * complete. An empty SAF child cursor is ambiguous: the stock provider turns a
 * null `listFiles()` result into an empty cursor, indistinguishable from a
 * genuinely empty directory. Non-empty listings and direct filesystem walks
 * are complete.
 */
internal data class TreeListing(
    val entries: List<TreeEntry>,
    val complete: Boolean = true,
)

/**
 * One child of a directory. [path] is the canonical library path built from the
 * root and the provider's document id, never from the display name alone.
 */
internal data class TreeEntry(
    val name: String,
    val path: String,
    val locator: String,
    val directory: Boolean,
    val symbolicLink: Boolean = false,
    val size: Long? = null,
    val mtime: Long? = null,
)

/**
 * The platform-specific half of a scan. SAF and the host tests implement this;
 * every exclusion, extension and cancellation rule stays in [LibraryWalk].
 */
internal interface FolderTree {
    suspend fun list(directory: TreeDirectory): TreeListing
}

/** A subdirectory failed after the root was readable; the partial result is discarded. */
internal class PartialFolderScanException(
    val directory: String,
    cause: Throwable,
) : Exception("Cannot read $directory: ${cause.message ?: cause::class.java.simpleName}", cause)

internal class MetadataFolderFilesException(
    message: String,
) : Exception(message)

/**
 * Port of the directory-walk half of desktop `NativeLibraryFiles.scan`.
 *
 * Directories are always descended, including directories whose own name is
 * hidden, exactly as `FileManager.enumerator` visits them. A hidden *file* is
 * skipped. Symlinked entries are skipped and never followed. If any directory
 * after the root or any audio file's stamp cannot be read, the whole folder
 * result is discarded so a partially listable tree can never delete tracks.
 */
internal object LibraryWalk {
    val extensions: Set<String> =
        setOf(
            "mp3",
            "flac",
            "m4a",
            "wav",
            "ogg",
            "opus",
            "aiff",
            "aif",
            "ape",
            "wv",
            "dsf",
            "dff",
        )

    private val artistImageNames = setOf("artist.jpg", "artist.jpeg", "artist.png")

    fun isAudio(path: String): Boolean = path.substringAfterLast('.', "").lowercase() in extensions

    suspend fun scan(
        folder: AccessibleFolder,
        tree: FolderTree,
    ): FolderScan {
        val files = mutableListOf<ScanFile>()
        val imageDirectories = sortedSetOf<String>()
        val unverifiedDirectories = sortedSetOf<String>()
        val pending = ArrayDeque<TreeDirectory>()
        val visitedDirectories = mutableSetOf(folder.path)
        var failure: Throwable? = null

        var directory = TreeDirectory(folder.path, folder.path)
        var listing =
            try {
                tree.list(directory)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                throw LibraryException(LibraryError.UnavailableFolder)
            }
        while (true) {
            currentCoroutineContext().ensureActive()
            // An incomplete listing cannot authorize deletion. The service
            // compares this with the tracks it already knows so a genuinely
            // empty subdirectory with no tracks stays harmless.
            if (!listing.complete) {
                unverifiedDirectories.add(directory.path)
            }
            for (entry in listing.entries) {
                currentCoroutineContext().ensureActive()
                if (!LibraryPolicy.contains(folder.path, entry.path)) {
                    if (failure == null) {
                        failure = MetadataFolderFilesException("${entry.path} escapes the selected root")
                    }
                    continue
                }
                if (entry.symbolicLink) continue
                if (entry.directory) {
                    // A provider that reports an ancestor as a child must not
                    // make the walk loop forever.
                    if (visitedDirectories.add(entry.path)) {
                        pending.add(TreeDirectory(entry.path, entry.locator))
                    }
                    continue
                }
                val name = entry.name
                if (name.startsWith(".")) continue
                if (name.lowercase() in artistImageNames) {
                    val directory = entry.path.substringBeforeLast('/', "")
                    imageDirectories.add(if (directory.isEmpty()) "/" else directory)
                }
                if (!isAudio(name)) continue
                val size = entry.size
                val mtime = entry.mtime
                if (size == null || mtime == null) {
                    if (failure == null) {
                        failure = MetadataFolderFilesException("${entry.path} has no usable file stamp")
                    }
                    continue
                }
                files.add(
                    ScanFile(
                        path = entry.path,
                        size = size,
                        mtime = mtime,
                        locator = entry.locator,
                    ),
                )
            }
            if (pending.isEmpty()) break
            directory = pending.removeFirst()
            listing =
                try {
                    tree.list(directory)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    if (failure == null) failure = error
                    TreeListing(emptyList())
                }
        }
        failure?.let { throw PartialFolderScanException(folder.path, it) }
        return FolderScan(
            files = files.sortedBy { it.path },
            imageDirectories = imageDirectories.toList(),
            unverifiedDirectories = unverifiedDirectories,
        )
    }
}
