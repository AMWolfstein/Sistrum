package me.misa198.airmedy.library.metadata

import java.io.File

/** A file as discovered by the library scanner, before any tag is read. */
internal data class ScanFile(
    val path: String,
    val size: Long,
    val mtime: Long,
)

internal class MetadataReadException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The one JNI entry point for the pinned NativeTagLib shim. The native side
 * returns UTF-8 JSON properties plus the first embedded picture as raw bytes.
 */
internal object NativeTagLib {
    private const val HostProperty = "airmedy.tags.hostLibrary"

    @Volatile private var loaded = false

    @Synchronized
    fun ensureLoaded() {
        if (loaded) return
        val configured = System.getProperty(HostProperty)?.takeIf { it.isNotBlank() }
        if (configured != null) {
            System.load(configured)
        } else {
            val fallback = File("build/host-jni/libairmedy_tags.so")
            if (fallback.isFile) System.load(fallback.absolutePath) else System.loadLibrary("airmedy_tags")
        }
        loaded = true
    }

    /** `[json, artwork?, mime?]`, or an IOException from the bridge. */
    external fun nativeRead(path: ByteArray): Array<Any?>?
}
