package com.amwolfstein.sistrum.library.artwork

import com.amwolfstein.sistrum.artwork.ArtworkPalette
import com.amwolfstein.sistrum.domain.ThemeColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Port of desktop `ArtworkPaletteExtractor`: nil when a key has no readable artwork. */
internal fun interface ArtworkPaletteExtractor {
    suspend fun palette(artworkKey: String): ThemeColors?
}

/**
 * Port of desktop `ArtworkPaletteReader`. It only reads files from the local
 * content-addressed artwork cache; extraction never performs network I/O. The
 * result is kept in memory per content key and file stamp, so repeated reads of
 * the same artwork (main, mini and fullscreen surfaces) do not decode again.
 */
internal class ArtworkPaletteReader(
    private val directory: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val sampler: (ByteArray, Int) -> ArtworkSampling.Sampled? = ArtworkSampling::sample,
) : ArtworkPaletteExtractor {
    private data class Entry(
        val length: Long,
        val lastModified: Long,
        val colors: ThemeColors,
    )

    /** Content keys and playback file paths have independent path spaces. */
    private val cache = HashMap<String, Entry>()
    private val fileCache = HashMap<String, Entry>()

    override suspend fun palette(artworkKey: String): ThemeColors? =
        withContext(ioDispatcher) {
            if (hashOfKey(artworkKey) == null) return@withContext null
            val file = File(directory, artworkKey)
            val cached = synchronized(cache) { cache[artworkKey] }
            if (cached != null) {
                if (unchanged(cached, file)) return@withContext cached.colors
                // The pinned reader checks existence and size on every call. A
                // cleaned-up or replaced original must not keep serving old colors.
                synchronized(cache) { cache.remove(artworkKey) }
            }
            val length = file.length()
            if (!file.isFile || length <= 0 || length > MaxCacheBytes) return@withContext null
            val lastModified = file.lastModified()
            val colors = decode(file) ?: return@withContext null
            synchronized(cache) {
                cache[artworkKey] = Entry(length, lastModified, colors)
            }
            colors
        }

    /**
     * Extracts from any local image file, used by the live playback artwork
     * source. The stamp-keyed cache is keyed by the file path, so replaying A
     * after B reuses A's palette instead of decoding it again. A missing or
     * changed file invalidates the entry; corrupt data returns null so the
     * publisher keeps the desktop fallback.
     */
    suspend fun paletteForFile(file: File): ThemeColors? =
        withContext(ioDispatcher) {
            val source = file.absolutePath
            val cached = synchronized(fileCache) { fileCache[source] }
            if (cached != null) {
                if (unchanged(cached, file)) return@withContext cached.colors
                synchronized(fileCache) { fileCache.remove(source) }
            }
            val length = file.length()
            if (!file.isFile || length <= 0 || length > MaxCacheBytes) return@withContext null
            val lastModified = file.lastModified()
            val colors =
                try {
                    decode(file)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                } ?: return@withContext null
            synchronized(fileCache) {
                fileCache[source] = Entry(length, lastModified, colors)
            }
            colors
        }

    private fun unchanged(
        entry: Entry,
        file: File,
    ): Boolean = file.isFile && file.length() == entry.length && file.lastModified() == entry.lastModified

    /** The default palette is used when the key is empty, the file is gone or it cannot decode. */
    suspend fun themeOrDefault(artworkKey: String): ThemeColors =
        try {
            if (artworkKey.isBlank()) ThemeColors.fallback else palette(artworkKey) ?: ThemeColors.fallback
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            ThemeColors.fallback
        }

    private fun decode(file: File): ThemeColors? {
        val length = file.length()
        if (!file.isFile || length <= 0 || length > MaxCacheBytes) return null
        val data = runCatching { file.readBytes() }.getOrNull() ?: return null
        val pixels = sampler(data, 64) ?: throw IOException("Artwork ${file.name} cannot be decoded")
        val sample = sampler(data, 24) ?: throw IOException("Artwork ${file.name} cannot be sampled")
        return ArtworkPalette.extract(pixels.pixels, sample.pixels)
    }

    private fun hashOfKey(key: String): String? {
        val parts = key.split('.')
        if (parts.size != 2) return null
        if (parts[1] !in setOf("jpg", "png", "webp")) return null
        return parts[0].takeIf { value ->
            value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
        }
    }

    private companion object {
        const val MaxCacheBytes = 32L * 1024 * 1024
    }
}

/** One atomic palette value; `colors` always has the desktop fallback, never nil. */
internal data class ArtworkPaletteSnapshot(
    val artworkKey: String = "",
    val palette: ThemeColors? = null,
) {
    val colors: ThemeColors get() = palette ?: ThemeColors.fallback
}

/**
 * Publishes the current artwork palette as one snapshot. Every surface collects
 * the same [snapshot] flow, so main, mini and fullscreen switch together. A
 * result is applied only while its key is still current, which drops a late
 * extraction for artwork that changed meanwhile. No I/O happens on the main
 * thread; extraction is delegated to [extractor].
 */
internal class ArtworkPalettePublisher(
    private val extractor: ArtworkPaletteExtractor,
    private val scope: CoroutineScope,
    private val fileExtractor: (suspend (File) -> ThemeColors?)? = null,
) {
    private val _snapshot = MutableStateFlow(ArtworkPaletteSnapshot())
    val snapshot: StateFlow<ArtworkPaletteSnapshot> = _snapshot.asStateFlow()

    private var job: Job? = null

    /** Selects artwork for every surface. Repeating the current key is a no-op. */
    fun select(artworkKey: String) {
        start(artworkKey) { extractor.palette(artworkKey) }
    }

    /** Selects a local image file, used by the current playback snapshot. */
    fun selectFile(file: File?) {
        val source = file?.let { "file:${it.absolutePath}" } ?: ""
        start(source) { file?.let { fileExtractor?.invoke(it) } }
    }

    private fun start(
        source: String,
        load: suspend () -> ThemeColors?,
    ) {
        synchronized(this) {
            if (source == _snapshot.value.artworkKey) return
            job?.cancel()
            job = null
            _snapshot.value = ArtworkPaletteSnapshot(source, null)
            if (source.isBlank()) return
            job =
                scope.launch {
                    val colors =
                        try {
                            load()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Throwable) {
                            null
                        }
                    deliver(source, colors)
                }
        }
    }

    /** Applies a palette only when it still belongs to the selected artwork. */
    @Synchronized
    fun deliver(
        artworkKey: String,
        palette: ThemeColors?,
    ) {
        if (_snapshot.value.artworkKey != artworkKey) return
        val next = ArtworkPaletteSnapshot(artworkKey, palette)
        if (_snapshot.value != next) _snapshot.value = next
    }

    suspend fun awaitIdle() {
        job?.join()
    }
}
