package com.amwolfstein.sistrum.library.playlists

import com.amwolfstein.sistrum.domain.Track
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.text.CharacterCodingException

/** Port of desktop `M3U8Playlist`. */
internal data class M3U8Playlist(
    val name: String = "",
    val entries: List<M3U8Entry> = emptyList(),
)

internal data class M3U8Entry(
    val path: String = "",
    val title: String = "",
    val artist: String = "",
)

internal enum class PlaylistFileError(
    val raw: String,
) {
    UnsupportedScheme("unsupportedScheme"),
    Corrupt("corrupt"),
    TooLarge("tooLarge"),
    InvalidFileName("invalidFileName"),
    WriteFailed("writeFailed"),
}

internal class PlaylistFileException(
    val error: PlaylistFileError,
    message: String = error.raw,
) : Exception(message)

/**
 * Byte-exact port of `NativePlaylistFiles.readM3U8` / `writeM3U8`.
 *
 * The desktop format is fixed: `#EXTM3U\n#EXTENC:UTF-8\n`, one
 * `#EXTINF:<seconds>,<artist> - <title>` entry per track in membership order,
 * then the absolute path. Optional album, artist and first-genre lines are
 * written exactly when the desktop writes them.
 *
 * Parsing is linear in the input size, skips blank lines after stripping the
 * desktop CR, and observes coroutine cancellation between lines. The codec is
 * suspend so document reads and writes run on the caller's IO dispatcher, not
 * the UI coroutine.
 */
internal object M3U8Codec {
    const val MaxBytes: Int = 16 * 1024 * 1024
    private const val MaxLineBytes: Int = 64 * 1024
    const val Header: String = "#EXTM3U\n#EXTENC:UTF-8\n"
    private const val ProgressInterval = 256

    suspend fun parse(
        data: ByteArray,
        onProgress: suspend (linesRead: Int) -> Unit = {},
    ): M3U8Playlist {
        if (data.size > MaxBytes) throw PlaylistFileException(PlaylistFileError.TooLarge)
        var name = ""
        val entries = ArrayList<M3U8Entry>()
        var entry = M3U8Entry()
        var hasHeader = false
        var start = 0
        var linesRead = 0
        val context = currentCoroutineContext()
        while (start <= data.size) {
            context.ensureActive()
            val end = indexOfLf(data, start).let { if (it < 0) data.size else it }
            val length = end - start
            if (length >= MaxLineBytes) throw PlaylistFileException(PlaylistFileError.Corrupt)
            var line =
                try {
                    data.decodeToString(start, end, throwOnInvalidSequence = true)
                } catch (_: CharacterCodingException) {
                    throw PlaylistFileException(PlaylistFileError.Corrupt)
                }
            start = end + 1
            // Desktop splits on LF and strips a trailing CR before its blank
            // check, so both LF and CRLF blank lines are skipped, including a
            // leading one.
            if (line.endsWith('\r')) line = line.dropLast(1)
            if (line.isEmpty()) {
                if (end == data.size) break
                continue
            }
            if (!hasHeader) {
                if (line == "#EXTM3U" || line == "\uFEFF#EXTM3U") {
                    hasHeader = true
                    linesRead++
                    if (linesRead % ProgressInterval == 0) onProgress(linesRead)
                    if (end == data.size) break
                    continue
                }
                throw PlaylistFileException(PlaylistFileError.Corrupt, "Missing #EXTM3U header")
            }
            when {
                line.startsWith("#PLAYLIST:") -> {
                    name = line.removePrefix("#PLAYLIST:")
                }

                line.startsWith("#EXTART:") -> {
                    entry = entry.copy(artist = line.removePrefix("#EXTART:"))
                }

                line.startsWith("#EXTINF:") -> {
                    val comma = line.indexOf(',')
                    if (comma >= 0) {
                        val display = line.substring(comma + 1)
                        val separator = display.indexOf(" - ")
                        if (separator >= 0) {
                            val artist = display.substring(0, separator)
                            val title = display.substring(separator + 3)
                            if (entry.artist.isEmpty()) entry = entry.copy(artist = artist)
                            if (entry.title.isEmpty()) entry = entry.copy(title = title)
                        } else if (entry.title.isEmpty()) {
                            entry = entry.copy(title = display)
                        }
                    }
                }

                !line.startsWith("#") -> {
                    entry = entry.copy(path = line)
                    entries.add(entry)
                    entry = M3U8Entry()
                }
            }
            linesRead++
            if (linesRead % ProgressInterval == 0) onProgress(linesRead)
            if (end == data.size) break
        }
        if (!hasHeader) throw PlaylistFileException(PlaylistFileError.Corrupt, "Missing #EXTM3U header")
        return M3U8Playlist(name = name, entries = entries)
    }

    suspend fun write(
        name: String,
        tracks: List<Track>,
    ): ByteArray {
        val context = currentCoroutineContext()
        val builder = StringBuilder()
        builder.append(Header)
        builder.append("#PLAYLIST:").append(singleLine(name)).append('\n')
        for ((index, track) in tracks.withIndex()) {
            if (index % ProgressInterval == 0) context.ensureActive()
            if (!track.path.startsWith("/") || containsNewline(track.path)) {
                throw PlaylistFileException(PlaylistFileError.InvalidFileName)
            }
            val artist = singleLine(track.rawArtistNames)
            val title = singleLine(track.title)
            builder
                .append("#EXTINF:")
                .append(track.duration)
                .append(',')
                .append(if (artist.isEmpty()) title else "$artist - $title")
                .append('\n')
            if (track.albumTitle.isNotEmpty()) {
                builder.append("#EXTALB:").append(singleLine(track.albumTitle)).append('\n')
            }
            if (artist.isNotEmpty()) builder.append("#EXTART:").append(artist).append('\n')
            if (track.rawGenreNames.isNotEmpty()) {
                val genre = track.rawGenreNames.substringBefore(';')
                builder.append("#EXTGENRE:").append(singleLine(genre)).append('\n')
            }
            builder.append(track.path).append('\n')
        }
        context.ensureActive()
        return builder.toString().toByteArray(Charsets.UTF_8)
    }

    private fun indexOfLf(
        data: ByteArray,
        start: Int,
    ): Int {
        for (index in start until data.size) if (data[index] == '\n'.code.toByte()) return index
        return -1
    }

    private fun containsNewline(value: String): Boolean = value.any(::isNewline)

    private fun isNewline(character: Char): Boolean =
        character == '\n' || character == '\r' || character == '\u000B' || character == '\u000C' ||
            character == '\u0085' || character == '\u2028' || character == '\u2029'

    private fun singleLine(value: String): String =
        buildString(value.length) {
            for (character in value) {
                append(if (isNewline(character)) ' ' else character)
            }
        }
}
