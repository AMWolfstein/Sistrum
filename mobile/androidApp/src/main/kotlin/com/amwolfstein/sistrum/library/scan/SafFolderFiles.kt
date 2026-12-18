package com.amwolfstein.sistrum.library.scan

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.library.metadata.ScanFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale
import java.util.UUID

/**
 * SAF implementation of [LibraryFiles].
 *
 * A selected tree URI is persisted by the platform. Reads go through
 * `ContentResolver`; for the native tag reader the open descriptor is exposed
 * as `/proc/self/fd/N`, so no file is copied and no direct storage path access
 * is required. The canonical library path still comes from the document ID.
 */
internal class SafFolderFiles(
    context: Context,
    private val primaryRoot: String = SafPaths.externalStorageRoot(),
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
    private val temporaryDirectory: java.io.File = context.applicationContext.cacheDir,
    /** Host tests register a provider without the platform's persisted grant. */
    private val requirePersistedGrant: Boolean = true,
) : LibraryFiles {
    private val resolver: ContentResolver = context.applicationContext.contentResolver

    override suspend fun select(locator: String): AccessibleFolder =
        withContext(ioDispatcher) {
            val uri = runCatching { Uri.parse(locator) }.getOrNull() ?: unavailableFolder()
            val path = SafPaths.canonicalPath(uri, primaryRoot)
            val alreadyPersisted = hasGrant(uri)
            takeGrant(uri)
            try {
                val documentUri =
                    DocumentsContract.buildDocumentUriUsingTree(
                        uri,
                        DocumentsContract.getTreeDocumentId(uri),
                    )
                if (!isDirectory(documentUri)) unavailableFolder()
            } catch (error: Throwable) {
                // Only a grant this call took is rolled back; one that was already persisted stays.
                if (!alreadyPersisted) {
                    runCatching {
                        resolver.releasePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                        )
                    }
                }
                throw error
            }
            AccessibleFolder(
                id = UUID.randomUUID().toString().lowercase(Locale.ROOT),
                path = path,
                bookmark = uri.toString().toByteArray(Charsets.UTF_8),
            )
        }

    override suspend fun discard(
        selected: AccessibleFolder,
        keeping: List<AccessibleFolder>,
    ) {
        withContext(ioDispatcher) {
            val uri = treeUri(selected)
            if (keeping.any { it.bookmark.contentEquals(selected.bookmark) }) return@withContext
            runCatching {
                resolver.releasePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
        }
    }

    override suspend fun scan(folder: AccessibleFolder): FolderScan =
        withContext(ioDispatcher) {
            val uri = treeUri(folder)
            requireGrant(uri)
            if (SafPaths.canonicalPath(uri, primaryRoot) != folder.path) unavailableFolder()
            LibraryWalk.scan(folder, SafFolderTree(uri))
        }

    override suspend fun <T> withAccess(
        folder: AccessibleFolder,
        operation: suspend () -> T,
    ): T {
        requireGrant(treeUri(folder))
        return operation()
    }

    override suspend fun refreshedBookmark(folder: AccessibleFolder): ByteArray? {
        requireGrant(treeUri(folder))
        // SAF persisted grants do not carry a stale flag. A grant that still
        // resolves is current; a revoked one throws above and never changes
        // the path-derived identity.
        return null
    }

    override suspend fun <T> open(
        file: ScanFile,
        operation: suspend (ScanFile) -> T,
    ): T =
        withContext(ioDispatcher) {
            if (!file.locator.startsWith("content://")) return@withContext operation(file)
            val descriptor =
                try {
                    resolver.openFileDescriptor(Uri.parse(file.locator), "r")
                } catch (error: FileNotFoundException) {
                    throw IOException("Cannot open ${file.path}", error)
                } ?: throw IOException("Cannot open ${file.path}")
            descriptor.use {
                operation(file.copy(accessPath = "/proc/self/fd/${it.fd}"))
            }
        }

    override suspend fun <T> openTrack(
        folder: AccessibleFolder,
        path: String,
        operation: suspend (String) -> T,
    ): T {
        val documentUri = documentUri(folder, path)
        val descriptor =
            withContext(ioDispatcher) {
                try {
                    resolver.openFileDescriptor(documentUri, "r")
                } catch (error: FileNotFoundException) {
                    throw IOException("Cannot open $path", error)
                } catch (error: SecurityException) {
                    throw IOException("Cannot open $path", error)
                } ?: throw IOException("Cannot open $path")
            }
        return descriptor.use { operation("/proc/self/fd/${it.fd}") }
    }

    override suspend fun fileUri(
        folder: AccessibleFolder,
        path: String,
    ): android.net.Uri? = withContext(ioDispatcher) { runCatching { documentUri(folder, path) }.getOrNull() }

    override suspend fun <T> readStream(
        folder: AccessibleFolder,
        path: String,
        block: (java.io.InputStream) -> T,
    ): T =
        withContext(ioDispatcher) {
            val uri = documentUri(folder, path)
            val stream = resolver.openInputStream(uri) ?: throw IOException("Cannot read $path")
            stream.use(block)
        }

    override suspend fun <T> editInPlace(
        folder: AccessibleFolder,
        path: String,
        block: (DocumentHandle) -> T,
    ): T =
        withContext(ioDispatcher) {
            val uri = documentUri(folder, path)
            val descriptor = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Cannot write $path")
            descriptor.use {
                val input = java.io.FileInputStream(it.fileDescriptor)
                val output = java.io.FileOutputStream(it.fileDescriptor)
                block(DocumentHandle(input.channel, output.channel))
            }
        }

    override suspend fun audioFile(
        folder: AccessibleFolder,
        path: String,
    ): ScanFile? =
        withContext(ioDispatcher) {
            if (!path.startsWith("/") || path.contains('\u0000')) return@withContext null
            if (!LibraryPolicy.contains(folder.path, path) || path == folder.path) return@withContext null
            if (!LibraryWalk.isAudio(path)) return@withContext null
            val uri =
                try {
                    documentUri(folder, path)
                } catch (_: IOException) {
                    return@withContext null
                }
            val columns =
                arrayOf(
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                )
            val values =
                try {
                    resolver.query(uri, columns, null, null, null)?.use { cursor ->
                        if (!cursor.moveToFirst()) return@withContext null
                        val size = if (cursor.isNull(0)) null else cursor.getLong(0)
                        val modified = if (cursor.isNull(1)) null else cursor.getLong(1) / 1_000
                        if (size == null || modified == null) null else ScanFile(path, size, modified, locator = uri.toString())
                    }
                } catch (_: SecurityException) {
                    null
                } catch (_: FileNotFoundException) {
                    null
                }
            values
        }

    private suspend fun documentUri(
        folder: AccessibleFolder,
        path: String,
    ): android.net.Uri {
        val uri = treeUri(folder)
        requireGrant(uri)
        if (!LibraryPolicy.contains(folder.path, path) || path == folder.path) {
            throw IOException("$path is outside the selected root")
        }
        val relative = path.removePrefix(folder.path).trimStart('/')
        val treeDocumentId = DocumentsContract.getTreeDocumentId(uri)
        val separator = if (treeDocumentId.endsWith(':')) "" else "/"
        return DocumentsContract.buildDocumentUriUsingTree(uri, "$treeDocumentId$separator$relative")
    }

    override suspend fun artistImage(
        folder: AccessibleFolder,
        directory: String,
    ): ByteArray? =
        withContext(ioDispatcher) {
            val uri = treeUri(folder)
            requireGrant(uri)
            if (!LibraryPolicy.contains(folder.path, directory)) {
                throw IOException("$directory is outside the selected root")
            }
            val relative = directory.removePrefix(folder.path).trimStart('/')
            val treeDocumentId = DocumentsContract.getTreeDocumentId(uri)
            val parentId = if (relative.isEmpty()) treeDocumentId else "$treeDocumentId/$relative"
            val entries = listChildren(uri, parentId).entries
            val selected =
                listOf("artist.jpg", "artist.jpeg", "artist.png").firstNotNullOfOrNull { wanted ->
                    entries.firstOrNull { it.name.lowercase(Locale.ROOT) == wanted }
                } ?: return@withContext null
            if (!LibraryPolicy.contains(directory, selected.path)) {
                throw IOException("${selected.path} is outside $directory")
            }
            val size = selected.size ?: throw IOException("${selected.path} has no size")
            if (size > ArtistImageCap) {
                throw IOException("${selected.path} exceeds 32 MiB")
            }
            val stream =
                resolver.openInputStream(Uri.parse(selected.locator))
                    ?: throw IOException("Cannot read ${selected.path}")
            stream.use { input ->
                val data = input.readBytes()
                if (data.size > ArtistImageCap) throw IOException("${selected.path} exceeds 32 MiB")
                data
            }
        }

    private fun treeUri(folder: AccessibleFolder): Uri =
        runCatching { Uri.parse(folder.bookmark.toString(Charsets.UTF_8)) }.getOrNull()
            ?: unavailableFolder()

    private fun hasGrant(uri: Uri): Boolean = resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }

    private fun requireGrant(uri: Uri) {
        if (uri.authority != SafPaths.ExternalStorageAuthority ||
            (requirePersistedGrant && !hasGrant(uri))
        ) {
            unavailableFolder()
        }
    }

    private fun takeGrant(uri: Uri) {
        val readWrite = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            resolver.takePersistableUriPermission(uri, readWrite)
        } catch (_: Exception) {
            try {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
                unavailableFolder()
            }
        }
    }

    private fun isDirectory(documentUri: Uri): Boolean {
        val cursor =
            try {
                resolver.query(documentUri, arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)
            } catch (_: Exception) {
                unavailableFolder()
            } ?: unavailableFolder()
        return cursor.use {
            it.moveToFirst() && it.getString(0) == DocumentsContract.Document.MIME_TYPE_DIR
        }
    }

    private fun listChildren(
        treeUri: Uri,
        parentDocumentId: String,
    ): TreeListing {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        val projection =
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
        val cursor =
            resolver.query(childrenUri, projection, null, null, null)
                ?: throw IOException("Cannot list $parentDocumentId")
        return cursor.use { values ->
            val entries = mutableListOf<TreeEntry>()
            while (values.moveToNext()) {
                val documentId = values.getString(0) ?: continue
                val displayName = values.getString(1) ?: documentId.substringAfterLast('/')
                val mime = values.getString(2)
                entries.add(
                    TreeEntry(
                        name = displayName,
                        path = SafPaths.documentPath(documentId, primaryRoot),
                        locator = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId).toString(),
                        directory = mime == DocumentsContract.Document.MIME_TYPE_DIR,
                        size = if (values.isNull(3)) null else values.getLong(3),
                        mtime = if (values.isNull(4)) null else values.getLong(4) / 1_000,
                    ),
                )
            }
            // The stock external-storage provider maps a failed directory read
            // to an empty cursor (FileUtils.listFilesOrEmpty). Only a non-empty
            // result proves the directory could be read, so an empty cursor is
            // reported as unverified and can never authorize deletion alone.
            TreeListing(entries, complete = entries.isNotEmpty())
        }
    }

    private inner class SafFolderTree(
        private val treeUri: Uri,
    ) : FolderTree {
        private val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
        private val rootPath = SafPaths.documentPath(treeDocumentId, primaryRoot)

        override suspend fun list(directory: TreeDirectory): TreeListing {
            val parentId =
                if (directory.path == rootPath) {
                    treeDocumentId
                } else {
                    DocumentsContract.getDocumentId(Uri.parse(directory.locator))
                }
            val listing = listChildren(treeUri, parentId)
            // A provider that lists the tree root as its own child must not make
            // the walker loop forever. Filtering the self entry cannot make a
            // readable non-empty listing ambiguous.
            return listing.copy(entries = listing.entries.filter { it.path != rootPath })
        }
    }

    private companion object {
        const val ArtistImageCap = 32L * 1024L * 1024L
    }
}
