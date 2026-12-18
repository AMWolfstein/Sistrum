package com.amwolfstein.sistrum.library.metadata

import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.domain.MetadataEditError
import com.amwolfstein.sistrum.domain.MetadataEditException
import com.amwolfstein.sistrum.library.scan.AccessibleFolder
import com.amwolfstein.sistrum.library.scan.DocumentHandle
import com.amwolfstein.sistrum.library.scan.LibraryFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

internal data class MetadataWriteStamp(
    val sha256: String,
    val size: Long,
)

/** A journal entry that could not be resolved without risking a newer or unrelated file. */
internal data class MetadataRecoveryProblem(
    val path: String?,
    val detail: String,
)

/** A restore that could not be verified; the durable journal is kept for startup recovery. */
internal class MetadataRestoreFailure(
    message: String,
    val recoveryDetail: String? = null,
    /** True when the target holds bytes that are not provably this transaction's torn write. */
    val conflict: Boolean = false,
) : Exception(message)

/** Where an export the user picked is written, read back and, when incomplete, removed. */
internal interface ExportTarget {
    fun output(): java.io.OutputStream

    fun input(): java.io.InputStream

    fun delete()
}

/** Holds back a decoder until a torn file at [path] has been restored. */
internal interface MetadataRecoveryGate {
    /** True while a journal names [path], so no reader may open it yet. */
    fun needsRecovery(path: String): Boolean

    /** Returns once [path] is safe to open; throws when its recovery could not finish. */
    suspend fun awaitRecovery(path: String)
}

@Serializable
private data class MetadataJournalEntry(
    val targetPath: String,
    val folderPath: String,
    val folderId: String,
    val bookmark: String,
    val originalSha256: String,
    val originalSize: Long,
    val taggedSha256: String,
    val taggedSize: Long,
    val backupName: String,
    val tempName: String,
)

/**
 * One crash-recoverable streaming replace path for every format and storage backend.
 *
 * The original is copied to app-private durable storage before the target is opened. A journal is
 * fsynced before the target is touched. Recovery never guesses: it writes the backup back only
 * when the target is provably this transaction's own partial write, meaning a prefix (including
 * empty) of the staged new file or of the verified original backup. Any other bytes, a failed
 * probe, or a backup that does not hash to the original leave the target untouched, keep the
 * journal and backup, and block only that document.
 */
internal class MetadataEditTransaction(
    private val files: LibraryFiles,
    private val journalRoot: File,
    private val availableSpace: (File) -> Long = { it.usableSpace },
) {
    private val ioDispatcher = Dispatchers.IO

    /** Held for a whole save (prepare to commit) and for recovery, so neither sees the other's files. */
    private val editMutex = Mutex()

    @Volatile private var recovered = false
    private val conflicts = ConcurrentHashMap.newKeySet<String>()
    private val _recoveryProblems = MutableStateFlow<List<MetadataRecoveryProblem>>(emptyList())
    val recoveryProblems: StateFlow<List<MetadataRecoveryProblem>> = _recoveryProblems.asStateFlow()
    private val json = Json { ignoreUnknownKeys = true }

    /** Rejects a document whose earlier write needs a decision, after checking it once more. */
    suspend fun requireAvailable(path: String) {
        ensureRecovered()
        if (path !in conflicts) return
        editMutex.withLock { recheck(path) }
    }

    fun needsRecovery(path: String): Boolean = journalsFor(path).isNotEmpty()

    /**
     * Returns at once unless a journal names [path]; other files are never held back. A journal that
     * survives recovery means the file may still be torn, so the caller is refused.
     */
    suspend fun awaitRecovery(path: String): Unit =
        withContext(ioDispatcher) {
            if (!needsRecovery(path)) return@withContext
            editMutex.withLock {
                if (needsRecovery(path)) recoverLocked()
                if (needsRecovery(path)) throw MetadataEditException(MetadataEditError.RecoveryConflict)
            }
        }

    /**
     * The user's way out of a conflict: copies the verified original to [target], then drops the
     * journal and backup. The file in the library stays as it is now.
     */
    suspend fun exportOriginal(
        path: String,
        target: ExportTarget,
    ): Unit =
        withContext(ioDispatcher) {
            editMutex.withLock {
                val (journal, entry) =
                    journalsFor(path).firstOrNull()
                        ?: throw MetadataEditException(MetadataEditError.FileChanged)
                val backup = File(journalRoot, entry.backupName)
                check(digest(backup).sha256 == entry.originalSha256) { "The original backup is damaged" }
                target.output().use { output -> backup.inputStream().use { it.copyTo(output, 64 * 1024) } }
                val copied = target.input().use { digest(it) }
                check(copied.sha256 == entry.originalSha256) { "The copy is incomplete" }
                cleanup(journal, entry)
                if (journalsFor(path).isEmpty()) {
                    conflicts -= path
                    _recoveryProblems.value = _recoveryProblems.value.filterNot { it.path == path }
                }
            }
        }

    private suspend fun recheck(path: String) {
        if (path in conflicts) recoverLocked()
        if (path in conflicts) throw MetadataEditException(MetadataEditError.RecoveryConflict)
    }

    private fun journalsFor(path: String): List<Pair<File, MetadataJournalEntry>> =
        journalRoot
            .listFiles()
            .orEmpty()
            .filter { it.name.endsWith(".json") }
            .mapNotNull { journal ->
                runCatching {
                    journal to json.decodeFromString(MetadataJournalEntry.serializer(), journal.readText())
                }.getOrNull()
            }.filter { it.second.targetPath == path }

    /** The returned edit holds the transaction until it is committed or aborted. */
    suspend fun prepare(
        folder: AccessibleFolder,
        path: String,
    ): PreparedEdit {
        editMutex.lock()
        var handedOver = false
        try {
            val prepared = prepareLocked(folder, path)
            handedOver = true
            return prepared
        } finally {
            if (!handedOver) editMutex.unlock()
        }
    }

    private suspend fun prepareLocked(
        folder: AccessibleFolder,
        path: String,
    ): PreparedEdit =
        withContext(ioDispatcher) {
            if (!recovered) recoverLocked()
            recheck(path)
            val original = files.audioFile(folder, path) ?: throw LibraryException(LibraryError.MissingTrack)
            journalRoot.mkdirs()
            val needed = original.size * 2 + 8L * 1024 * 1024
            if (availableSpace(journalRoot) < needed) {
                throw MetadataEditException(MetadataEditError.InsufficientSpace)
            }
            val id =
                java.util.UUID
                    .randomUUID()
                    .toString()
            val backup = File(journalRoot, "$id.backup")
            val temporary = File(journalRoot, "$id.${path.substringAfterLast('.', "tmp")}")
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                var copied = 0L
                files.readStream(folder, path) { input ->
                    FileOutputStream(backup).use { backupOut ->
                        FileOutputStream(temporary).use { tempOut ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                backupOut.write(buffer, 0, count)
                                tempOut.write(buffer, 0, count)
                                digest.update(buffer, 0, count)
                                copied += count
                            }
                            backupOut.fd.sync()
                            tempOut.fd.sync()
                        }
                    }
                }
                val afterCopy = files.audioFile(folder, path)
                if (afterCopy == null || afterCopy.size != original.size ||
                    afterCopy.mtime != original.mtime || copied != original.size
                ) {
                    throw MetadataEditException(MetadataEditError.FileChanged)
                }
                PreparedEdit(
                    folder = folder,
                    targetPath = path,
                    backup = backup,
                    temporary = temporary,
                    originalSha256 = digest.digest().toHex(),
                    originalSize = copied,
                )
            } catch (error: Throwable) {
                // Cancellation, a full disk or a provider failure must not leave a large staging copy.
                backup.delete()
                temporary.delete()
                throw error
            }
        }

    /**
     * Replays durable journals. A conflict is reported per path and never blocks another document.
     */
    suspend fun recover(): List<String> = editMutex.withLock { recoverLocked() }

    private suspend fun recoverLocked(): List<String> =
        withContext(ioDispatcher) {
            journalRoot.mkdirs()
            val all = journalRoot.listFiles().orEmpty()
            val journals = all.filter { it.name.endsWith(".json") }
            val entries = mutableListOf<Pair<File, MetadataJournalEntry>>()
            val problems = mutableListOf<MetadataRecoveryProblem>()
            var invalidJournal = false
            for (journal in journals) {
                val entry =
                    probe {
                        json.decodeFromString(MetadataJournalEntry.serializer(), journal.readText())
                    }.getOrNull()
                if (entry == null) {
                    invalidJournal = true
                    problems += MetadataRecoveryProblem(null, "The recovery journal ${journal.name} is unreadable")
                } else {
                    entries += journal to entry
                }
            }
            // Staging that never reached a replace phase has no journal. A journal is written
            // immediately before the target is opened, so anything unreferenced is safe to drop.
            if (!invalidJournal) {
                val referenced =
                    entries
                        .flatMap { listOf(it.second.backupName, it.second.tempName) }
                        .toSet()
                all
                    .filter { it.name !in referenced && !it.name.endsWith(".json") }
                    .forEach { it.delete() }
            }
            val failures = mutableListOf<String>()
            for ((journal, entry) in entries) {
                val folder = AccessibleFolder(entry.folderId, entry.folderPath, entry.bookmark.encodeToByteArray())
                val result =
                    try {
                        resolve(journal, entry, folder)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        RecoveryOutcome.Conflict(error.message ?: error::class.java.simpleName)
                    }
                if (result is RecoveryOutcome.Conflict) {
                    conflicts += entry.targetPath
                    val detail = result.detail ?: "The file could not be recovered"
                    failures += "${entry.targetPath}: $detail"
                    problems += MetadataRecoveryProblem(entry.targetPath, detail)
                } else {
                    // A later successful recovery must clear an earlier transient conflict.
                    conflicts -= entry.targetPath
                }
            }
            _recoveryProblems.value = problems
            recovered = true
            failures
        }

    private suspend fun resolve(
        journal: File,
        entry: MetadataJournalEntry,
        folder: AccessibleFolder,
    ): RecoveryOutcome =
        when (val state = settle(folder, entry)) {
            TargetState.Original, TargetState.Tagged, TargetState.Restored -> {
                cleanup(journal, entry)
                if (state == TargetState.Restored) RecoveryOutcome.Restored else RecoveryOutcome.Clean
            }

            is TargetState.Conflict -> {
                RecoveryOutcome.Conflict(state.detail)
            }
        }

    /**
     * Decides whether the current target may be restored, without ever guessing. The bytes that are
     * judged and the bytes that are overwritten come from one open descriptor.
     */
    private suspend fun settle(
        folder: AccessibleFolder,
        entry: MetadataJournalEntry,
    ): TargetState {
        probe { files.audioFile(folder, entry.targetPath) }.getOrNull()
            ?: return TargetState.Conflict("The file could not be found or checked")
        // A finished file needs only read access.
        val seen =
            probe { files.readStream(folder, entry.targetPath) { digest(it) } }.getOrNull()
                ?: return TargetState.Conflict("The file could not be read")
        finished(seen, entry)?.let { return it }
        val outcome =
            probe { files.editInPlace(folder, entry.targetPath) { restore(it, entry) } }
                .getOrElse { TargetState.Conflict("The original could not be written back: ${it.message}") }
        if (outcome is TargetState.Conflict) return outcome
        // The open file may have been moved or deleted meanwhile. Only the path itself proves that
        // the library file is whole, and until then the backup stays.
        val now = probe { files.readStream(folder, entry.targetPath) { digest(it) } }.getOrNull()
        return if (now != null && finished(now, entry) != null) {
            outcome
        } else {
            TargetState.Conflict("The file was moved or replaced while it was being restored")
        }
    }

    private fun finished(
        current: MetadataWriteStamp,
        entry: MetadataJournalEntry,
    ): TargetState? =
        when (current) {
            MetadataWriteStamp(entry.originalSha256, entry.originalSize) -> TargetState.Original
            MetadataWriteStamp(entry.taggedSha256, entry.taggedSize) -> TargetState.Tagged
            else -> null
        }

    private fun restore(
        document: DocumentHandle,
        entry: MetadataJournalEntry,
    ): TargetState {
        val current = digest(document.input())
        finished(current, entry)?.let { return it }
        val backup = File(journalRoot, entry.backupName)
        if (!backup.isFile) return TargetState.Conflict("The original backup is missing")
        val original = MetadataWriteStamp(entry.originalSha256, entry.originalSize)
        if (digest(backup) != original) {
            return TargetState.Conflict("The original backup does not match the journal")
        }
        val temporary = File(journalRoot, entry.tempName)
        if (!isPrefix(document, temporary) && !isPrefix(document, backup)) {
            return TargetState.Conflict("The file changed after the edit; it was left untouched")
        }
        val replaced =
            backup.inputStream().use { source ->
                document.replaceIf(source) { digest(document.input()) == current }
            }
        if (!replaced) return TargetState.Conflict("The file is being changed; it was left untouched")
        check(digest(document.input()) == original) { "restored bytes do not match the verified backup" }
        return TargetState.Restored
    }

    private suspend fun ensureRecovered() {
        if (recovered) return
        editMutex.withLock { if (!recovered) recoverLocked() }
    }

    private fun cleanup(
        journal: File,
        entry: MetadataJournalEntry,
    ) {
        File(journalRoot, entry.backupName).delete()
        File(journalRoot, entry.tempName).delete()
        File(journalRoot, journal.name + ".tmp").delete()
        journal.delete()
    }

    private suspend fun hash(
        folder: AccessibleFolder,
        path: String,
    ): String = files.readStream(folder, path) { digest(it) }.sha256

    /**
     * True when everything the document holds right now, read to its real end, starts [candidate].
     * Bytes another writer added after an earlier read are therefore never mistaken for a torn write.
     */
    private fun isPrefix(
        document: DocumentHandle,
        candidate: File,
    ): Boolean {
        if (!candidate.isFile) return false
        val input = document.input()
        return candidate.inputStream().use { expected ->
            val left = ByteArray(64 * 1024)
            val right = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(left)
                if (count < 0) break
                if (!readFully(expected, right, count)) return@use false
                for (index in 0 until count) {
                    if (left[index] != right[index]) return@use false
                }
            }
            true
        }
    }

    private suspend inline fun <T> probe(block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Result.failure(error)
        }

    private fun readFully(
        input: InputStream,
        buffer: ByteArray,
        length: Int,
    ): Boolean {
        var offset = 0
        while (offset < length) {
            val count = input.read(buffer, offset, length - offset)
            if (count < 0) return false
            offset += count
        }
        return true
    }

    private sealed interface RecoveryOutcome {
        data object Clean : RecoveryOutcome

        data object Restored : RecoveryOutcome

        data class Conflict(
            val detail: String?,
        ) : RecoveryOutcome
    }

    private sealed interface TargetState {
        data object Original : TargetState

        data object Tagged : TargetState

        data object Restored : TargetState

        data class Conflict(
            val detail: String?,
        ) : TargetState
    }

    inner class PreparedEdit(
        private val folder: AccessibleFolder,
        private val targetPath: String,
        private val backup: File,
        val temporary: File,
        val originalSha256: String,
        val originalSize: Long,
    ) {
        private var held = true

        private fun release() {
            if (held) {
                held = false
                editMutex.unlock()
            }
        }

        /** Writes tags, verifies the temporary file, journals, then streams it over the target. */
        suspend fun commit(
            writeTags: suspend (String) -> Unit,
            verifyWritten: suspend (String) -> Unit,
        ): MetadataWriteStamp =
            try {
                commitLocked(writeTags, verifyWritten)
            } finally {
                release()
            }

        private suspend fun commitLocked(
            writeTags: suspend (String) -> Unit,
            verifyWritten: suspend (String) -> Unit,
        ): MetadataWriteStamp =
            withContext(ioDispatcher) {
                var keepForRecovery = false
                try {
                    writeTags(temporary.path)
                    verifyWritten(temporary.path)
                    val tagged = digest(temporary)
                    val entry =
                        MetadataJournalEntry(
                            targetPath = targetPath,
                            folderPath = folder.path,
                            folderId = folder.id,
                            bookmark = folder.bookmark.decodeToString(),
                            originalSha256 = originalSha256,
                            originalSize = originalSize,
                            taggedSha256 = tagged.sha256,
                            taggedSize = tagged.size,
                            backupName = backup.name,
                            tempName = temporary.name,
                        )
                    val journal = File(journalRoot, "${temporary.name}.json")
                    files.audioFile(folder, targetPath)
                        ?: throw MetadataEditException(MetadataEditError.FileChanged)
                    val original = MetadataWriteStamp(originalSha256, originalSize)
                    // The journal must be durable before the target can be truncated.
                    writeJournal(journal, entry)
                    var truncating = false
                    try {
                        // Checked and replaced through one descriptor, so a newer file is never clobbered.
                        files.editInPlace(folder, targetPath) { document ->
                            if (digest(document.input()) != original) {
                                throw MetadataEditException(MetadataEditError.FileChanged)
                            }
                            val replaced =
                                temporary.inputStream().use { source ->
                                    document.replaceIf(source) {
                                        (digest(document.input()) == original).also { truncating = it }
                                    }
                                }
                            if (!replaced) throw MetadataEditException(MetadataEditError.FileChanged)
                        }
                        val stored =
                            files.audioFile(folder, targetPath)
                                ?: error("The target disappeared after writing")
                        require(stored.size == tagged.size && hash(folder, targetPath) == tagged.sha256) {
                            "the provider did not store the written bytes"
                        }
                    } catch (failure: Throwable) {
                        if (!truncating) {
                            cleanup(journal, entry)
                            throw failure
                        }
                        // A committed replace must be resolved even if the caller is being cancelled.
                        val state = withContext(NonCancellable) { settle(folder, entry) }
                        when (state) {
                            TargetState.Tagged -> {
                                // The provider stored every byte even if its close or flush threw.
                                cleanup(journal, entry)
                                return@withContext tagged
                            }

                            TargetState.Original, TargetState.Restored -> {
                                cleanup(journal, entry)
                                throw failure
                            }

                            is TargetState.Conflict -> {
                                keepForRecovery = true
                                recovered = false
                                throw MetadataRestoreFailure(
                                    "Metadata write failed and the target was left untouched",
                                    state.detail,
                                    conflict = true,
                                )
                            }
                        }
                    }
                    cleanup(journal, entry)
                    tagged
                } finally {
                    if (!keepForRecovery) {
                        backup.delete()
                        temporary.delete()
                    }
                }
            }

        suspend fun abort() {
            backup.delete()
            temporary.delete()
            release()
        }
    }

    private fun writeJournal(
        journal: File,
        entry: MetadataJournalEntry,
    ) {
        val temporary = File(journalRoot, journal.name + ".tmp")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(json.encodeToString(MetadataJournalEntry.serializer(), entry).encodeToByteArray())
                output.flush()
                output.fd.sync()
            }
            check(temporary.renameTo(journal)) { "Could not publish the metadata journal" }
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        }
    }

    private fun digest(file: File): MetadataWriteStamp = file.inputStream().use { digest(it) }

    /** Hash and length of one read to the end, never a separately queried size. */
    private fun digest(input: InputStream): MetadataWriteStamp {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
            size += count
        }
        return MetadataWriteStamp(digest.digest().toHex(), size)
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
