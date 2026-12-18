package com.amwolfstein.sistrum.library.metadata

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.amwolfstein.sistrum.domain.ArtworkCache
import com.amwolfstein.sistrum.domain.ArtworkSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * Port of `Airmedy/Infrastructure/Library/DiskArtworkCache.swift`.
 *
 * Originals are `{sha256}.{jpg|png|webp}`; resized JPEG variants are
 * `{sha256}_sm.jpg` (64 px) and `{sha256}_md.jpg` (640 px). Every write goes to
 * a sibling temp file first, so a crash never leaves a readable partial entry.
 */
internal class DiskArtworkCache(
    private val directory: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val beforeRename: (File) -> Unit = {},
) : ArtworkCache {
    private val mutex = Mutex()
    private var pendingRegistrations = 0
    private var registrationRevision = 0

    override suspend fun save(data: ByteArray): String {
        val publication = publish(data)
        try {
            return publication.key
        } finally {
            publication.release()
        }
    }

    /**
     * Saves [data] and keeps the cache registration open until the caller
     * commits the returned key to the database. Artwork cleanup returns early
     * while any registration is open, so a key that is about to become active
     * cannot be deleted from a snapshot taken just before that commit.
     *
     * Callers must invoke [ArtworkPublication.release] in a finally block.
     */
    suspend fun publish(data: ByteArray): ArtworkPublication {
        var publication: ArtworkPublication? = null
        try {
            return withContext(ioDispatcher) {
                val suffix = inspect(data)
                // The desktop refuses a source whose small variant cannot be created,
                // so a header-only or truncated image never gets a cache key.
                val small =
                    resizedJpeg(data, ArtworkSize.Small)
                        ?: throw IllegalArgumentException("Artwork cannot be decoded")
                val hash = sha256(data)
                mutex.withLock {
                    pendingRegistrations++
                    registrationRevision++
                    try {
                        val original = File(directory, hash + suffix)
                        if (!original.isFile) writeAtomically(original, data)
                        val smallVariant = variantFile(hash, ArtworkSize.Small)
                        if (!smallVariant.isFile) {
                            // Best effort, exactly like the desktop: a failed variant is
                            // regenerated when it is next requested.
                            runCatching { writeAtomically(smallVariant, small) }
                        }
                        val mediumVariant = variantFile(hash, ArtworkSize.Medium)
                        if (!mediumVariant.isFile) {
                            resizedJpeg(data, ArtworkSize.Medium)?.let { jpeg ->
                                runCatching { writeAtomically(mediumVariant, jpeg) }
                            }
                        }
                        ArtworkPublication(hash + suffix, this@DiskArtworkCache).also { publication = it }
                    } catch (failure: Throwable) {
                        pendingRegistrations--
                        throw failure
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            // A cancellation observed while returning from withContext discards
            // the value, so release the lease here or cleanup would stay blocked.
            publication?.let { withContext(NonCancellable) { it.release() } }
            throw cancelled
        }
    }

    private suspend fun releaseRegistration() {
        mutex.withLock { pendingRegistrations-- }
    }

    /** A saved cache key whose registration stays open until [release]. */
    internal inner class ArtworkPublication(
        val key: String,
        private val cache: DiskArtworkCache,
    ) {
        private val released =
            java.util.concurrent.atomic
                .AtomicBoolean()

        suspend fun release() {
            // The mutex may be held by a slow save. A cancellation while
            // waiting for it must not leave the registration counter raised.
            withContext(NonCancellable) {
                if (released.compareAndSet(false, true)) cache.releaseRegistration()
            }
        }
    }

    override suspend fun original(key: String): ByteArray? =
        withContext(ioDispatcher) {
            if (hashOfKey(key) == null) return@withContext null
            read(File(directory, key))
        }

    override suspend fun artwork(
        key: String,
        size: ArtworkSize,
    ): ByteArray? =
        withContext(ioDispatcher) {
            val hash = hashOfKey(key) ?: return@withContext null
            val variant = variantFile(hash, size)
            read(variant)?.let { cached ->
                if (ImageCompleteness.isComplete(cached)) return@withContext cached
            }
            // An entry saved before variants existed is backfilled from its original.
            val source = read(File(directory, key)) ?: return@withContext null
            val jpeg = resizedJpeg(source, size) ?: return@withContext null
            runCatching { writeAtomically(variant, jpeg) }
            jpeg
        }

    /**
     * Imported cover files follow desktop `readCover`: JPEG or PNG only and at
     * most 32 MiB, then the generic `validatedSource` side limit of 32768 px.
     */
    suspend fun importCover(data: ByteArray): String {
        validateCover(data)
        return save(data)
    }

    /**
     * Playlist cover publication keeps the registration open through the
     * database commit. The pinned desktop `readCover` accepts JPEG or PNG only;
     * the generic WebP-capable cache validation must not be used here.
     */
    suspend fun publishCover(data: ByteArray): ArtworkPublication {
        validateCover(data)
        return publish(data)
    }

    private fun validateCover(data: ByteArray) {
        if (data.isEmpty() || data.size > MaxCacheBytes) {
            throw IllegalArgumentException("Cover exceeds 32 MiB or is empty")
        }
        val format = ImageCompleteness.formatOf(data)
        if (format != ArtworkFormat.Jpeg && format != ArtworkFormat.Png) {
            throw IllegalArgumentException("Cover is not JPEG or PNG")
        }
    }

    /**
     * Fetched artist images follow the desktop `registerArtistArtwork` path:
     * the generic `validatedSource` rules (JPEG/PNG/WebP, 32 MiB, 32768 px)
     * plus a real small-variant decode. The original source wins over the
     * stricter wording of the audit row, as recorded in `corrections.md`.
     */
    suspend fun registerArtistArtwork(data: ByteArray): Boolean =
        try {
            save(data)
            true
        } catch (_: IllegalArgumentException) {
            false
        }

    /** Desktop `validateArtistArtwork`: the generic source rules, no cache write. */
    suspend fun validateArtistArtwork(data: ByteArray): Unit =
        withContext(ioDispatcher) {
            inspect(data)
        }

    override suspend fun cleanup(activeKeys: suspend () -> Set<String>) =
        withContext(ioDispatcher) {
            val snapshot =
                mutex.withLock {
                    if (pendingRegistrations != 0) return@withContext
                    registrationRevision
                }
            val keys = activeKeys()
            mutex.withLock {
                if (registrationRevision != snapshot) return@withLock
                val activeHashes = keys.mapNotNull(::hashOfKey).toSet()
                directory.listFiles().orEmpty().forEach { file ->
                    val name = file.name
                    val keep = hashOfVariant(name)?.let { it in activeHashes } ?: (name in keys)
                    if (!keep) file.delete()
                }
            }
        }

    private fun inspect(data: ByteArray): String {
        if (data.isEmpty() || data.size > MaxCacheBytes) throw IllegalArgumentException("Artwork exceeds 32 MiB or is empty")
        val suffix =
            when (ImageCompleteness.formatOf(data)) {
                ArtworkFormat.Png -> ".png"
                ArtworkFormat.Jpeg -> ".jpg"
                ArtworkFormat.Webp -> ".webp"
                null -> throw IllegalArgumentException("Artwork is not JPEG, PNG or WebP")
            }
        if (!ImageCompleteness.isComplete(data)) throw IllegalArgumentException("Artwork is incomplete")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IllegalArgumentException("Artwork cannot be decoded")
        if (bounds.outWidth > MaxCacheSide || bounds.outHeight > MaxCacheSide) {
            throw IllegalArgumentException("Artwork exceeds 32768 px per side")
        }
        return suffix
    }

    private fun resizedJpeg(
        data: ByteArray,
        size: ArtworkSize,
    ): ByteArray? {
        // Backfill reads an existing original; never encode a partial file.
        if (!ImageCompleteness.isComplete(data)) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val box = maxPixelSize(size)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= box) sample *= 2
        var decoded =
            BitmapFactory.decodeByteArray(
                data,
                0,
                data.size,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            ) ?: return null
        // ImageIO applies the EXIF transform; BitmapFactory does not, so the
        // cache does it here for both the small and medium variant paths.
        decoded = ExifOrientation.apply(decoded, ExifOrientation.of(data))
        val longest = maxOf(decoded.width, decoded.height)
        val scaled =
            if (longest > box && longest > 0) {
                val ratio = box.toFloat() / longest
                val width = (decoded.width * ratio).toInt().coerceIn(1, box)
                val height = (decoded.height * ratio).toInt().coerceIn(1, box)
                Bitmap.createScaledBitmap(decoded, width, height, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }
        return try {
            ByteArrayOutputStream().use { out ->
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)) return null
                out.toByteArray()
            }
        } finally {
            scaled.recycle()
        }
    }

    private fun writeAtomically(
        target: File,
        data: ByteArray,
    ) {
        val folder = target.parentFile ?: throw IOException("Artwork cache has no parent directory")
        if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) {
            throw IOException("Cannot create artwork cache ${folder.path}")
        }
        val temporary = File.createTempFile(".${target.name}.", ".tmp", folder)
        try {
            FileOutputStream(temporary).use { out ->
                out.write(data)
                out.fd.sync()
            }
            beforeRename(temporary)
            if (!temporary.renameTo(target)) throw IOException("Cannot move ${temporary.name} into the cache")
        } finally {
            temporary.delete()
        }
    }

    private fun read(file: File): ByteArray? {
        val size = file.length()
        if (!file.isFile || size <= 0 || size > MaxCacheBytes) return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    /** Local file for a content key, preferring the requested resized variant. */
    fun artworkFile(
        key: String,
        size: ArtworkSize? = null,
    ): File? {
        val hash = hashOfKey(key) ?: return null
        if (size != null) {
            val variant = variantFile(hash, size)
            if (variant.isFile) return variant
        }
        return File(directory, key).takeIf(File::isFile)
    }

    private fun variantFile(
        hash: String,
        size: ArtworkSize,
    ) = File(directory, "${hash}_${size.rawValue}.jpg")

    private fun maxPixelSize(size: ArtworkSize): Int =
        when (size) {
            ArtworkSize.Small -> 64
            ArtworkSize.Medium -> 640
        }

    private fun hashOfKey(key: String): String? {
        val parts = key.split('.')
        if (parts.size != 2) return null
        if (parts[1] !in setOf("jpg", "png", "webp")) return null
        return parts[0].takeIf(::isHash)
    }

    private fun hashOfVariant(name: String): String? {
        for (size in ArtworkSize.values()) {
            val suffix = "_${size.rawValue}.jpg"
            if (name.endsWith(suffix) && isHash(name.dropLast(suffix.length))) return name.dropLast(suffix.length)
        }
        return null
    }

    private fun isHash(value: String): Boolean = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

    private fun sha256(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        val hex = CharArray(digest.size * 2)
        val alphabet = "0123456789abcdef"
        digest.forEachIndexed { index, byte ->
            val value = byte.toInt() and 0xff
            hex[index * 2] = alphabet[value ushr 4]
            hex[index * 2 + 1] = alphabet[value and 0x0f]
        }
        return String(hex)
    }

    private companion object {
        const val MaxCacheBytes = 32 * 1024 * 1024
        const val MaxCacheSide = 32_768
    }
}
