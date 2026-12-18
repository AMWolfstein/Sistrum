package com.amwolfstein.sistrum.library.metadata

import java.io.File

/**
 * A file as discovered by the library scanner, before any tag is read.
 *
 * [path] is always the canonical library path used for identity. [locator] is
 * the platform handle the scanner found it through (a content URI on Android
 * SAF), and [accessPath] is what a native reader can open right now. The
 * scanner rewrites only [accessPath] for a descriptor-backed read; metadata and
 * yielded track identity keep [path].
 */
internal data class ScanFile(
    val path: String,
    val size: Long,
    val mtime: Long,
    val locator: String = path,
    val accessPath: String = path,
)

internal class MetadataReadException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * The one JNI entry point for the pinned NativeTagLib shim. The native side
 * returns UTF-8 JSON properties plus the first embedded picture as raw bytes.
 */
internal object NativeTagLib {
    private const val HostProperty = "sistrum.tags.hostLibrary"

    @Volatile private var loaded = false

    @Synchronized
    fun ensureLoaded() {
        if (loaded) return
        val configured = System.getProperty(HostProperty)?.takeIf { it.isNotBlank() }
        if (configured != null) {
            System.load(configured)
        } else {
            val fallback = File("build/host-jni/libsistrum_tags.so")
            if (fallback.isFile) System.load(fallback.absolutePath) else System.loadLibrary("sistrum_tags")
        }
        loaded = true
    }

    /** `[json, artwork?, mime?]`, or an IOException from the bridge. */
    external fun nativeRead(path: ByteArray): Array<Any?>?

    /**
     * Same payload with an explicit pinned TagLib type. SAF exposes an open
     * descriptor as `/proc/self/fd/N`, which has no extension; the type keeps
     * every extension in the supported set readable (DSDIFF content detection
     * is the one that otherwise fails).
     */
    external fun nativeReadTyped(
        path: ByteArray,
        type: Int,
    ): Array<Any?>?

    /**
     * Writes canonical tags to [path]. Empty values remove their property. `artwork` replaces the
     * first embedded picture; `removeArtwork` removes all pictures. Returns false on a TagLib save
     * failure; JNI throws IOException when the file cannot be opened or a picture cannot be set.
     */
    external fun nativeWrite(
        path: ByteArray,
        type: Int,
        keys: Array<ByteArray>,
        values: Array<ByteArray>,
        artwork: ByteArray?,
        mime: String?,
        removeArtwork: Boolean,
    ): Boolean

    /** Values from the pinned TagLib 2.3.2 `TagLib_File_Type` enum. */
    fun fileType(path: String): Int =
        when (path.substringAfterLast('.', "").lowercase()) {
            "mp3" -> 0 // TagLib_File_MPEG
            "ogg" -> 1 // TagLib_File_OggVorbis
            "flac" -> 2 // TagLib_File_FLAC
            "wv" -> 5 // TagLib_File_WavPack
            "m4a" -> 8 // TagLib_File_MP4
            "aiff", "aif" -> 10 // TagLib_File_AIFF
            "wav" -> 11 // TagLib_File_WAV
            "ape" -> 12 // TagLib_File_APE
            "opus" -> 17 // TagLib_File_Opus
            "dsf" -> 18 // TagLib_File_DSF
            "dff" -> 19 // TagLib_File_DSDIFF
            else -> -1 // content detection, matching taglib_file_new
        }
}
