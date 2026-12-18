package com.amwolfstein.sistrum.library.playlists

import android.content.ContentResolver
import android.net.Uri
import com.amwolfstein.sistrum.domain.Track
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Desktop `PlaylistFiles`: preview a file and write an atomic export. */
internal interface PlaylistFiles {
    suspend fun read(location: String): M3U8Playlist

    suspend fun write(
        name: String,
        tracks: List<Track>,
        location: String,
    )
}

/**
 * Filesystem implementation used by host tests and plain file paths.
 *
 * Export writes a sibling temp file, syncs it, checks cancellation and only
 * then replaces the destination with an atomic move. If the filesystem cannot
 * provide an atomic move the export fails and the previous destination stays
 * byte-for-byte intact; there is no non-atomic fallback.
 */
internal class FilePlaylistFiles(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val beforeReplace: suspend () -> Unit = {},
) : PlaylistFiles {
    override suspend fun read(location: String): M3U8Playlist =
        withContext(ioDispatcher) {
            val file = File(location)
            if (!file.isFile) throw PlaylistFileException(PlaylistFileError.Corrupt, "Not a regular file")
            val data = file.inputStream().use { it.readBounded() }
            M3U8Codec.parse(data)
        }

    override suspend fun write(
        name: String,
        tracks: List<Track>,
        location: String,
    ) {
        withContext(ioDispatcher) {
            val target = File(location)
            if (!target.name.lowercase().endsWith(".m3u8")) {
                throw PlaylistFileException(PlaylistFileError.InvalidFileName)
            }
            val data = M3U8Codec.write(name, tracks)
            val directory =
                target.absoluteFile.parentFile
                    ?: throw PlaylistFileException(PlaylistFileError.WriteFailed)
            if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
                throw PlaylistFileException(PlaylistFileError.WriteFailed)
            }
            val temporary = File.createTempFile(".${target.name}.", ".tmp", directory)
            try {
                FileOutputStream(temporary).use { output ->
                    output.write(data)
                    output.fd.sync()
                }
                currentCoroutineContext().ensureActive()
                beforeReplace()
                currentCoroutineContext().ensureActive()
                try {
                    Files.move(
                        temporary.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE,
                    )
                } catch (failure: AtomicMoveNotSupportedException) {
                    throw PlaylistFileException(
                        PlaylistFileError.WriteFailed,
                        "The destination filesystem cannot replace atomically",
                    )
                } catch (failure: IOException) {
                    throw PlaylistFileException(
                        PlaylistFileError.WriteFailed,
                        failure.message ?: "Could not replace the destination",
                    )
                }
            } finally {
                temporary.delete()
            }
        }
    }
}

/**
 * SAF-aware implementation. The document picker returns `content://` URIs;
 * plain paths delegate to [FilePlaylistFiles].
 *
 * A generic document provider cannot replace a document atomically. Android
 * therefore refuses to overwrite a destination that already contains bytes
 * and only writes a document that is new or still empty. The full byte buffer
 * is encoded before the provider stream is opened, and cancellation is checked
 * first so an existing document is never truncated.
 */
internal class AndroidPlaylistFiles(
    private val resolver: ContentResolver,
    private val files: FilePlaylistFiles = FilePlaylistFiles(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PlaylistFiles {
    override suspend fun read(location: String): M3U8Playlist {
        if (!location.startsWith("content://")) return files.read(location)
        return withContext(ioDispatcher) {
            val uri = Uri.parse(location)
            val data =
                resolver.openInputStream(uri)?.use { it.readBounded() }
                    ?: throw PlaylistFileException(PlaylistFileError.Corrupt, "Cannot open $location")
            M3U8Codec.parse(data)
        }
    }

    override suspend fun write(
        name: String,
        tracks: List<Track>,
        location: String,
    ) {
        if (!location.startsWith("content://")) {
            files.write(name, tracks, location)
            return
        }
        withContext(ioDispatcher) {
            val data = M3U8Codec.write(name, tracks)
            currentCoroutineContext().ensureActive()
            val uri = Uri.parse(location)
            if (contentHasBytes(uri)) {
                throw PlaylistFileException(
                    PlaylistFileError.WriteFailed,
                    "This provider cannot replace an existing document atomically",
                )
            }
            currentCoroutineContext().ensureActive()
            val output =
                resolver.openOutputStream(uri, "wt")
                    ?: throw PlaylistFileException(PlaylistFileError.WriteFailed, "Cannot open $location")
            output.use {
                it.write(data)
                it.flush()
            }
        }
    }

    /**
     * True when the provider document already contains bytes. An unreadable or
     * unavailable destination is unverifiable and is refused: a create-picker
     * URI is not proof that the document is safe to truncate.
     */
    private fun contentHasBytes(uri: Uri): Boolean {
        val input =
            try {
                resolver.openInputStream(uri)
            } catch (failure: Throwable) {
                throw PlaylistFileException(
                    PlaylistFileError.WriteFailed,
                    failure.message ?: "Cannot verify the destination before writing",
                )
            } ?: throw PlaylistFileException(PlaylistFileError.WriteFailed, "Cannot verify the destination before writing")
        return input.use {
            try {
                it.read() >= 0
            } catch (failure: Throwable) {
                throw PlaylistFileException(
                    PlaylistFileError.WriteFailed,
                    failure.message ?: "Cannot verify the destination before writing",
                )
            }
        }
    }
}

private fun InputStream.readBounded(): ByteArray {
    val limit = M3U8Codec.MaxBytes
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        output.write(buffer, 0, read)
        if (output.size() > limit) throw PlaylistFileException(PlaylistFileError.TooLarge)
    }
    return output.toByteArray()
}
