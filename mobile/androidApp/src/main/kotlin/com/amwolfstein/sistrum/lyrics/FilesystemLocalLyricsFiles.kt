package com.amwolfstein.sistrum.lyrics

import com.amwolfstein.sistrum.domain.LibraryPolicy
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

/**
 * Desktop `FileLocalLyricsStore` over a real filesystem. Production Android uses
 * [SafLocalLyricsFiles]; this implementation is the host-test and desktop-path twin.
 */
internal class FilesystemLocalLyricsFiles : LocalLyricsFiles {
    override suspend fun read(
        path: String,
        libraryFolder: LyricsFolder?,
        settings: LocalLyricsSettings,
        formats: List<LyricsFormat>,
    ): Lyric? {
        currentCoroutineContext().ensureActive()
        if (!path.startsWith("/") || path.contains('\u0000')) return null
        val audio = File(path)
        val directory = audio.parentFile ?: return null
        val basename = audio.nameWithoutExtension
        val candidates = completedLyricsFormats(formats)

        if (libraryFolder != null && LibraryPolicy.contains(libraryFolder.path, path)) {
            val local =
                ignoreLyricsFileFailure {
                    besideTrack(directory, basename, libraryFolder.path, settings, candidates)
                }
            currentCoroutineContext().ensureActive()
            if (local != null) return local
        }
        if (settings.folderEnabled) {
            val folder = settings.folder ?: return null
            return ignoreLyricsFileFailure { readDirectory(File(folder.path), basename, candidates) }
        }
        return null
    }

    override suspend fun writeSidecar(
        lyric: Lyric,
        path: String,
        libraryFolder: LyricsFolder,
        format: LyricsFormat,
    ) {
        currentCoroutineContext().ensureActive()
        if (!path.startsWith("/") || path.contains('\u0000')) {
            throw IllegalArgumentException("Invalid audio path")
        }
        if (!LibraryPolicy.contains(libraryFolder.path, path)) {
            throw IllegalArgumentException("The track is outside the library folder")
        }
        val audio = File(path)
        val directory = audio.parentFile?.canonicalFile ?: throw IllegalArgumentException("No parent directory")
        if (!LibraryPolicy.contains(libraryFolder.path, directory.path)) {
            throw IllegalArgumentException("The track is outside the library folder")
        }
        val values = audio.toPath()
        if (!Files.isRegularFile(values, LinkOption.NOFOLLOW_LINKS)) {
            throw IllegalArgumentException("The track is not a regular file")
        }
        val content = lyric.content
        if (content.isBlank() || content.encodeToByteArray().size > PrepareLyrics.MAX_LYRIC_BYTES) {
            throw InvalidLyricsException("empty or oversized lyrics")
        }
        val destination = File(directory, audio.nameWithoutExtension + "." + format.sidecarExtension)
        if (destination.exists()) throw IllegalArgumentException("The sidecar already exists")
        val staging = File.createTempFile(".sistrum-lyrics", ".tmp", directory)
        try {
            staging.writeText(content, Charsets.UTF_8)
            currentCoroutineContext().ensureActive()
            Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            staging.delete()
        }
    }

    private fun besideTrack(
        directory: File,
        basename: String,
        root: String,
        settings: LocalLyricsSettings,
        candidates: List<LyricsFormat>,
    ): Lyric? {
        val resolved = directory.canonicalFile
        if (!LibraryPolicy.contains(root, resolved.path)) return null
        readDirectory(resolved, basename, candidates)?.let { return it }
        if (!settings.subfolderEnabled || !LocalLyricsSettings.validSubfolder(settings.subfolderName)) return null
        val exact = File(resolved, settings.subfolderName)
        if (exact.isDirectory && !Files.isSymbolicLink(exact.toPath())) {
            return readDirectory(exact, basename, candidates)
        }
        val matching =
            resolved
                .listFiles()
                .orEmpty()
                .filter { it.isDirectory && !Files.isSymbolicLink(it.toPath()) }
                .sortedBy { it.name }
                .firstOrNull { it.name.equals(settings.subfolderName, ignoreCase = true) }
        return matching?.let { readDirectory(it, basename, candidates) }
    }

    private fun readDirectory(
        directory: File,
        basename: String,
        candidates: List<LyricsFormat>,
    ): Lyric? {
        if (!directory.isDirectory) return null
        val entries = directory.listFiles().orEmpty()
        for (format in candidates) {
            val extension = format.sidecarExtension
            val wanted = "$basename.$extension"
            val file =
                entries.firstOrNull { it.name == wanted }
                    ?: entries.filter { it.isFile }.sortedBy { it.name }.firstOrNull {
                        it.name.substringBeforeLast('.', "").equals(basename, ignoreCase = true) &&
                            it.extension.equals(extension, ignoreCase = true) &&
                            it.name.contains('.')
                    }
                    ?: continue
            if (!file.isFile || Files.isSymbolicLink(file.toPath())) continue
            val length = file.length()
            if (length <= 0L || length > PrepareLyrics.MAX_LYRIC_BYTES) continue
            val bytes =
                ignoreLyricsFileFailure {
                    file.inputStream().use { input -> input.readAtMost(PrepareLyrics.MAX_LYRIC_BYTES) }
                } ?: continue
            if (bytes.size > PrepareLyrics.MAX_LYRIC_BYTES) continue
            var content = bytes.toString(Charsets.UTF_8)
            if (content.startsWith('\uFEFF')) content = content.removePrefix("\uFEFF")
            if (content.isBlank()) continue
            return Lyric(content, "local-$extension", format)
        }
        return null
    }
}
