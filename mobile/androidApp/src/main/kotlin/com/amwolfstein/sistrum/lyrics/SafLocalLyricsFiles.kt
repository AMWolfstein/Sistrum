package com.amwolfstein.sistrum.lyrics

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.amwolfstein.sistrum.domain.LibraryPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Creates/opens the SAF document and removes it again when the write fails. */
internal fun writeCreatedSidecar(
    created: Uri,
    open: (Uri) -> java.io.OutputStream?,
    delete: (Uri) -> Boolean,
    content: ByteArray,
    failureMessage: String,
) {
    try {
        val output = open(created) ?: throw java.io.IOException(failureMessage)
        output.use { it.write(content) }
    } catch (failure: Throwable) {
        val removed = runCatching { delete(created) }.getOrDefault(false)
        if (!removed && failure is java.io.IOException) {
            throw java.io.IOException("$failureMessage. An incomplete file may remain", failure)
        }
        throw failure
    }
}

/**
 * SAF implementation of [LocalLyricsFiles]. The selected lyrics folder is a persisted tree URI;
 * sibling sidecars use the watched library folder's existing tree grant.
 */
internal class SafLocalLyricsFiles(
    context: Context,
) : LocalLyricsFiles {
    private val resolver: ContentResolver = context.applicationContext.contentResolver

    private class Entry(
        val name: String,
        val documentId: String,
        val isDirectory: Boolean,
        val size: Long?,
    )

    override suspend fun read(
        path: String,
        libraryFolder: LyricsFolder?,
        settings: LocalLyricsSettings,
        formats: List<LyricsFormat>,
    ): Lyric? =
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            if (!path.startsWith("/") || path.contains('\u0000')) return@withContext null
            val candidates = completedLyricsFormats(formats)
            val audio = java.io.File(path)
            val basename = audio.nameWithoutExtension

            if (libraryFolder != null && libraryFolder.uri.isNotEmpty() &&
                LibraryPolicy.contains(libraryFolder.path, path)
            ) {
                val local =
                    try {
                        val tree = Uri.parse(libraryFolder.uri)
                        val directoryId = documentId(tree, relativeDirectory(libraryFolder.path, path))
                        readDirectory(tree, directoryId, basename, candidates)
                            ?: if (settings.subfolderEnabled && LocalLyricsSettings.validSubfolder(settings.subfolderName)) {
                                val subfolder = findDirectory(tree, directoryId, settings.subfolderName)
                                subfolder?.let { readDirectory(tree, it, basename, candidates) }
                            } else {
                                null
                            }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                currentCoroutineContext().ensureActive()
                if (local != null) return@withContext local
            }

            if (settings.folderEnabled) {
                val folder = settings.folder?.takeIf { it.uri.isNotEmpty() } ?: return@withContext null
                return@withContext try {
                    val tree = Uri.parse(folder.uri)
                    readDirectory(tree, DocumentsContract.getTreeDocumentId(tree), basename, candidates)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
            null
        }

    override suspend fun writeSidecar(
        lyric: Lyric,
        path: String,
        libraryFolder: LyricsFolder,
        format: LyricsFormat,
    ) = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        if (!path.startsWith("/") || path.contains('\u0000')) throw IllegalArgumentException("Invalid audio path")
        if (!LibraryPolicy.contains(libraryFolder.path, path)) {
            throw IllegalArgumentException("The track is outside the library folder")
        }
        val content = lyric.content
        if (content.isBlank() || content.encodeToByteArray().size > PrepareLyrics.MAX_LYRIC_BYTES) {
            throw InvalidLyricsException("empty or oversized lyrics")
        }
        val tree = Uri.parse(libraryFolder.uri)
        val directoryId = documentId(tree, relativeDirectory(libraryFolder.path, path))
        val directory = DocumentsContract.buildDocumentUriUsingTree(tree, directoryId)
        val audio = java.io.File(path)
        val name = audio.nameWithoutExtension + "." + format.sidecarExtension
        val existing = listChildren(tree, directoryId).any { it.name.equals(name, ignoreCase = true) }
        if (existing) throw IllegalArgumentException("The sidecar already exists")
        currentCoroutineContext().ensureActive()
        val created =
            DocumentsContract.createDocument(
                resolver,
                directory,
                "application/octet-stream",
                name,
            ) ?: throw java.io.IOException("Could not create $name")
        writeCreatedSidecar(
            created = created,
            open = { resolver.openOutputStream(it) },
            // Documents providers reject ContentResolver.delete.
            delete = { DocumentsContract.deleteDocument(resolver, it) },
            content = content.encodeToByteArray(),
            failureMessage = "Could not write $name",
        )
    }

    private fun relativeDirectory(
        root: String,
        path: String,
    ): String = path.removePrefix(root).trimStart('/').substringBeforeLast('/', "")

    private fun documentId(
        tree: Uri,
        relative: String,
    ): String {
        val root = DocumentsContract.getTreeDocumentId(tree)
        if (relative.isEmpty()) return root
        val separator = if (root.endsWith(':')) "" else "/"
        return "$root$separator$relative"
    }

    private fun readDirectory(
        tree: Uri,
        directoryId: String,
        basename: String,
        candidates: List<LyricsFormat>,
    ): Lyric? {
        val entries = listChildren(tree, directoryId)
        for (format in candidates) {
            val extension = format.sidecarExtension
            val wanted = "$basename.$extension"
            val entry =
                entries.firstOrNull { it.name == wanted && !it.isDirectory }
                    ?: entries.filter { !it.isDirectory }.sortedBy { it.name }.firstOrNull {
                        it.name.substringBeforeLast('.', "").equals(basename, ignoreCase = true) &&
                            it.name.substringAfterLast('.', "").equals(extension, ignoreCase = true) &&
                            it.name.contains('.')
                    }
                    ?: continue
            val size = entry.size
            // A documents provider may leave COLUMN_SIZE unknown while still allowing a read.
            // The capped reader enforces the limit, so only a known invalid size is rejected.
            if (size != null && (size <= 0L || size > PrepareLyrics.MAX_LYRIC_BYTES)) continue
            val bytes =
                try {
                    resolver
                        .openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, entry.documentId))
                        ?.use { it.readAtMost(PrepareLyrics.MAX_LYRIC_BYTES) }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } ?: continue
            if (bytes.size > PrepareLyrics.MAX_LYRIC_BYTES) continue
            var content = bytes.toString(Charsets.UTF_8)
            if (content.startsWith('\uFEFF')) content = content.removePrefix("\uFEFF")
            if (content.isBlank()) continue
            return Lyric(content, "local-$extension", format)
        }
        return null
    }

    private fun findDirectory(
        tree: Uri,
        parentId: String,
        name: String,
    ): String? {
        val entries = listChildren(tree, parentId)
        return entries.firstOrNull { it.isDirectory && it.name == name }?.documentId
            ?: entries
                .filter { it.isDirectory }
                .sortedBy { it.name }
                .firstOrNull { it.name.equals(name, ignoreCase = true) }
                ?.documentId
    }

    private fun listChildren(
        tree: Uri,
        directoryId: String,
    ): List<Entry> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, directoryId)
        return resolver
            .query(
                uri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                ),
                null as android.os.Bundle?,
                null,
            )?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(1) ?: continue
                        add(
                            Entry(
                                name = name,
                                documentId = cursor.getString(0),
                                isDirectory = cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR,
                                size = if (cursor.isNull(3)) null else cursor.getLong(3),
                            ),
                        )
                    }
                }
            }.orEmpty()
    }
}
