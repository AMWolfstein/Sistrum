package me.misa198.airmedy.library.scan

import me.misa198.airmedy.library.metadata.ScanFile

/** Scan and analysis never read a file that an interrupted edit may have left torn. */
internal class RecoveryGatedFiles(
    private val files: LibraryFiles,
    private val awaitRecovery: suspend (String) -> Unit,
) : LibraryFiles by files {
    override suspend fun <T> open(file: ScanFile, operation: suspend (ScanFile) -> T): T {
        awaitRecovery(file.path)
        return files.open(file, operation)
    }

    override suspend fun <T> openTrack(folder: AccessibleFolder, path: String, operation: suspend (String) -> T): T {
        awaitRecovery(path)
        return files.openTrack(folder, path, operation)
    }
}
