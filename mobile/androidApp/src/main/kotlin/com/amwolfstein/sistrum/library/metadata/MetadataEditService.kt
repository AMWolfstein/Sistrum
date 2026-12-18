package com.amwolfstein.sistrum.library.metadata

import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.domain.MetadataEditError
import com.amwolfstein.sistrum.domain.MetadataEditException
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.MetadataUpdate
import com.amwolfstein.sistrum.library.scan.AccessibleFolder
import com.amwolfstein.sistrum.library.scan.LibraryFiles
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** The playback side of a metadata edit, kept small so the write path is testable. */
internal interface MetadataPlayback {
    suspend fun prepareMetadataEdit(trackId: String): Any

    suspend fun finishMetadataEdit(
        trackId: String,
        session: Any,
    )

    /** Refreshes the displayed item and lyrics without reopening the audio file. */
    suspend fun refreshMetadataEdit(trackId: String) {}
}

internal class MetadataSaveFailure(
    val stage: Stage,
    val detail: String,
    var recoveryDetail: String? = null,
    val kind: MetadataEditError? = null,
) : Exception(detail) {
    enum class Stage { Write, Refresh, Playback }
}

/** Scan/edit generations owned by one library graph: a scan may not publish a read older than an edit. */
internal class MetadataEditRegistry(
    private val maxEntries: Int = 1024,
) {
    private val editing = HashSet<String>()
    private val epochs = LinkedHashMap<String, Long>(16, 0.75f, true)
    private val activeReads = HashMap<String, Int>()
    private val mutex = Mutex()

    fun beginRead(path: String): Long =
        synchronized(this) {
            activeReads[path] = (activeReads[path] ?: 0) + 1
            epochs[path] ?: 0L
        }

    fun endRead(path: String) =
        synchronized(this) {
            val remaining = (activeReads[path] ?: 0) - 1
            if (remaining > 0) activeReads[path] = remaining else activeReads.remove(path)
            evictIfNeeded()
        }

    suspend fun startEdit(path: String) =
        mutex.withLock {
            synchronized(this) {
                editing += path
                epochs[path] = epochs[path] ?: 0L
            }
        }

    suspend fun finishEdit(path: String) =
        mutex.withLock {
            synchronized(this) {
                editing -= path
                epochs[path] = (epochs[path] ?: 0L) + 1
                evictIfNeeded()
            }
        }

    /**
     * The epoch check and the database publish are one critical section. A scan that started
     * before an edit therefore cannot begin its transaction after the edit has committed.
     */
    suspend fun <T> publish(
        path: String,
        epoch: Long,
        block: suspend () -> T,
    ): T? {
        try {
            return mutex.withLock {
                val allowed =
                    synchronized(this) {
                        path !in editing && (epochs[path] ?: 0L) == epoch
                    }
                if (!allowed) return@withLock null
                block()
            }
        } finally {
            endRead(path)
        }
    }

    private fun evictIfNeeded() {
        if (epochs.size <= maxEntries) return
        val iterator = epochs.entries.iterator()
        while (epochs.size > maxEntries && iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in editing && activeReads[entry.key].orZero() == 0) iterator.remove()
        }
    }
}

private fun Int?.orZero(): Int = this ?: 0

/**
 * Port of the pinned `LibraryService.metadataForEditing/saveMetadata`, with Android's durable
 * journaling writer. A retry after a database failure reconciles the already saved file instead of
 * rewriting it, and the editor can send only the fields the user actually changed.
 */
internal class MetadataEditService(
    private val repository: LocalLibraryRepository,
    private val files: LibraryFiles,
    private val artwork: DiskArtworkCache,
    private val writer: MetadataWriter,
    private val playback: MetadataPlayback? = null,
    private val onChanged: suspend () -> Unit = {},
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
    private val registry: MetadataEditRegistry = MetadataEditRegistry(),
) {
    private data class Pending(
        val path: String,
        val stamp: MetadataWriteStamp,
        val fields: MetadataUpdate,
        val artworkRemoved: Boolean,
    )

    private val busy = Mutex()
    private val pending = ConcurrentHashMap<String, Pending>()

    suspend fun metadataForEditing(trackId: String): MetadataRead =
        withContext(ioDispatcher) {
            val (path, folder) = location(trackId)
            writer.read(folder, path)
        }

    suspend fun originalArtwork(trackId: String): ByteArray? =
        withContext(ioDispatcher) {
            val (_, folder) = location(trackId)
            val key = repository.trackArtworkKey(trackId) ?: return@withContext null
            artwork.original(key)
        }

    suspend fun fileName(trackId: String): String? = withContext(ioDispatcher) { repository.trackPath(trackId)?.substringAfterLast('/') }

    suspend fun saveOriginalCopy(
        trackId: String,
        target: ExportTarget,
    ) = withContext(ioDispatcher) {
        val (path, _) = location(trackId)
        writer.saveOriginalCopy(path, target)
    }

    /** The way out that needs no library row: the journal alone names the file. */
    suspend fun saveRecoveredOriginal(
        path: String,
        target: ExportTarget,
    ) = withContext(ioDispatcher) {
        writer.saveOriginalCopy(path, target)
    }

    suspend fun saveMetadata(
        trackId: String,
        fields: MetadataUpdate,
        baseline: MetadataUpdate? = null,
    ) = withContext(ioDispatcher) {
        if (!busy.tryLock()) throw LibraryException(LibraryError.Busy)
        var path: String? = null
        var editStarted = false
        try {
            val (locatedPath, folder) = location(trackId)
            path = locatedPath
            registry.startEdit(locatedPath)
            editStarted = true
            fields.validate()
            val retry = pending[trackId]
            val sameRetry = retry != null && retry.path == locatedPath && sameFields(retry.fields, fields)
            if (sameRetry && !fileMatches(folder, locatedPath, retry!!.stamp)) {
                pending.remove(trackId)
                throw MetadataEditException(MetadataEditError.FileChanged)
            }
            if (retry != null && !sameRetry) pending.remove(trackId)
            var session: Any? = null
            var failure: MetadataSaveFailure? = null
            var cancellation: CancellationException? = null
            var wroteFile = sameRetry
            var removedEmbeddedArtwork = sameRetry && retry?.artworkRemoved == true
            try {
                if (!sameRetry) {
                    // Removing covers is only meaningful when this track really embeds one.
                    // An inherited album key in the track row is not the track's own artwork.
                    if (fields.removeArtwork) {
                        removedEmbeddedArtwork = writer.read(folder, locatedPath).artwork != null
                    }
                    session = playback?.prepareMetadataEdit(trackId)
                    currentCoroutineContext().ensureActive()
                    val stamp = writer.write(folder, locatedPath, fields, baseline)
                    pending[trackId] = Pending(locatedPath, stamp, fields.copy(), removedEmbeddedArtwork)
                    wroteFile = true
                }
                withContext(NonCancellable) {
                    val metadata = writer.read(folder, locatedPath)
                    val publication = metadata.artwork?.let { artwork.publish(it) }
                    try {
                        if (publication != null) {
                            metadata.track.artworkKey = publication.key
                            metadata.album.artworkKey = publication.key
                        }
                        val value = repository.importForEdit(metadata)
                        val removed = fields.removeArtwork && removedEmbeddedArtwork
                        repository.persistMetadataEdit(
                            value,
                            artworkRemoved = removed,
                            coverStillEmbedded = removed && anotherTrackEmbedsCover(trackId, value.track.albumID),
                        )
                        onChanged()
                    } finally {
                        publication?.release()
                    }
                }
                if (sameRetry) {
                    withContext(NonCancellable) {
                        playback?.refreshMetadataEdit(trackId)
                    }
                }
                currentCoroutineContext().ensureActive()
                pending.remove(trackId)
            } catch (left: CancellationException) {
                cancellation = left
            } catch (error: Throwable) {
                failure =
                    MetadataSaveFailure(
                        stage = if (wroteFile) MetadataSaveFailure.Stage.Refresh else MetadataSaveFailure.Stage.Write,
                        detail = error.message ?: error::class.java.simpleName,
                        recoveryDetail = (error as? MetadataRestoreFailure)?.recoveryDetail,
                        kind =
                            (error as? MetadataEditException)?.error
                                ?: (error as? MetadataRestoreFailure)?.takeIf { it.conflict }?.let {
                                    MetadataEditError.RecoveryConflict
                                },
                    )
            }
            if (session != null) {
                withContext(NonCancellable) {
                    try {
                        playback?.finishMetadataEdit(trackId, session)
                    } catch (error: Throwable) {
                        if (failure != null) {
                            failure.recoveryDetail = error.message ?: error::class.java.simpleName
                        } else {
                            failure =
                                MetadataSaveFailure(
                                    MetadataSaveFailure.Stage.Playback,
                                    error.message ?: error::class.java.simpleName,
                                )
                        }
                    }
                }
            }
            cancellation?.let { throw it }
            failure?.let { throw it }
        } finally {
            try {
                if (editStarted && path != null) {
                    withContext(NonCancellable) { registry.finishEdit(path) }
                }
            } finally {
                busy.unlock()
            }
        }
    }

    /**
     * The library stores only a cover key, so an album mate with the same key may own that picture
     * or only inherit it. Its file decides; one that cannot be read keeps the cover.
     */
    private suspend fun anotherTrackEmbedsCover(
        trackId: String,
        albumId: String?,
    ): Boolean {
        val key = repository.trackArtworkKey(trackId) ?: return false
        if (albumId == null) return false
        return repository.albumTrackPathsWithArtwork(albumId, trackId, key).any { path ->
            val folder = repository.folderForPath(path) ?: return@any true
            try {
                writer.read(folder, path).artwork != null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                true
            }
        }
    }

    private fun sameFields(
        left: MetadataUpdate,
        right: MetadataUpdate,
    ): Boolean {
        val leftArt = left.artwork
        val rightArt = right.artwork
        return left.copy(artwork = null) == right.copy(artwork = null) &&
            when {
                leftArt == null && rightArt == null -> true
                leftArt != null && rightArt != null -> leftArt.contentEquals(rightArt)
                else -> false
            }
    }

    private suspend fun fileMatches(
        folder: AccessibleFolder,
        path: String,
        stamp: MetadataWriteStamp,
    ): Boolean {
        val info = files.audioFile(folder, path) ?: return false
        if (info.size != stamp.size) return false
        val digest = MessageDigest.getInstance("SHA-256")
        files.readStream(folder, path) { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == stamp.sha256
    }

    private suspend fun location(trackId: String): Pair<String, AccessibleFolder> {
        val path = repository.trackPath(trackId) ?: throw LibraryException(LibraryError.MissingTrack)
        val folder = repository.folderForPath(path) ?: throw LibraryException(LibraryError.UnavailableFolder)
        return path to folder
    }
}
