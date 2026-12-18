package com.amwolfstein.sistrum.library.storage

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.Artist
import com.amwolfstein.sistrum.domain.Composer
import com.amwolfstein.sistrum.domain.Genre
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.listening.ListeningTrackSnapshots
import com.amwolfstein.sistrum.library.playlists.PlaylistOrdering
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.lyrics.desktopLyric
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale

internal data class AssetInfo(
    val relativePath: String?,
    val sha256: String,
    val size: Long,
)

internal data class StagedArtwork(
    val mime: String,
    val relativePath: String,
)

internal fun migrateArtwork(
    key: String?,
    assets: Map<String, AssetInfo>,
    filesDir: File?,
    artworkDir: File?,
): String? {
    if (key.isNullOrBlank()) return null
    val asset = assets["artwork:$key"] ?: assets[key]
    if (asset == null || filesDir == null || artworkDir == null) return key
    val relative = asset.relativePath?.takeIf { it.isNotBlank() } ?: return key
    val source = File(filesDir, relative)
    if (!source.isFile) return key
    return runCatching { writeCachedArtwork(source.readBytes(), artworkDir) }.getOrNull() ?: key
}

/**
 * Converts legacy playlist artwork (including phone-uploaded staging keys,
 * which are bare SHA-256 hashes) into a content-addressed local cache key
 * that [com.amwolfstein.sistrum.library.metadata.DiskArtworkCache] accepts.
 */
internal fun migratePlaylistArtwork(
    db: SupportSQLiteDatabase,
    key: String?,
    staged: Map<String, StagedArtwork>,
    assets: Map<String, AssetInfo>,
    filesDir: File?,
    artworkDir: File?,
): String? {
    if (key.isNullOrBlank()) return null
    val trimmed = key.trim()
    if (artworkDir == null) return trimmed
    if (isCachedArtworkKey(trimmed) && File(artworkDir, trimmed).isFile) return trimmed
    val hashKey = trimmed.substringBefore('.')
    val stagedArtwork = staged[trimmed] ?: staged[hashKey]
    val asset = assets["artwork:$trimmed"] ?: assets[trimmed]
    val relative =
        stagedArtwork?.relativePath?.takeIf { it.isNotBlank() }
            ?: asset?.relativePath?.takeIf { it.isNotBlank() }
    if (filesDir != null && relative != null) {
        val source = if (File(relative).isAbsolute) File(relative) else File(filesDir, relative)
        if (source.isFile) {
            // An unwritable cache must not stop the library from opening.
            // The playlist gets its final key now; the legacy file stays
            // on disk and is copied by retryPendingArtwork once the cache
            // is writable again.
            val bytes = source.readBytes()
            val migrated =
                try {
                    writeCachedArtwork(bytes, artworkDir)
                } catch (_: IOException) {
                    val pendingKey = cachedArtworkKey(bytes)
                    if (pendingKey != null) {
                        recordPendingArtwork(db, pendingKey, source)
                        return pendingKey
                    }
                    null
                }
            if (migrated != null) return migrated
        }
    }
    return if (isCachedArtworkKey(trimmed)) trimmed else null
}

internal fun isCachedArtworkKey(key: String): Boolean {
    val parts = key.split('.')
    if (parts.size != 2) return false
    if (parts[1] !in setOf("jpg", "png", "webp")) return false
    return parts[0].length == 64 && parts[0].all { it in '0'..'9' || it in 'a'..'f' }
}

internal const val PendingArtworkTable = "legacy_artwork_pending"

/** Stored in the database, in the upgrade transaction, so it commits or rolls back with the playlist row. */
internal fun recordPendingArtwork(
    db: SupportSQLiteDatabase,
    key: String,
    source: File,
) {
    db.execSQL("CREATE TABLE IF NOT EXISTS $PendingArtworkTable (artwork_key TEXT NOT NULL PRIMARY KEY, source_path TEXT NOT NULL)")
    db.execSQL(
        "INSERT OR REPLACE INTO $PendingArtworkTable (artwork_key, source_path) VALUES (?,?)",
        arrayOf<Any?>(key, source.absolutePath),
    )
}

internal fun cachedArtworkKey(bytes: ByteArray): String? {
    val ext = artworkExtension(bytes) ?: return null
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    return "$digest.$ext"
}

internal fun artworkExtension(bytes: ByteArray): String? =
    when {
        bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "jpg"

        bytes.size >= 8 &&
            bytes.copyOfRange(0, 8).contentEquals(
                byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
            )
        -> "png"

        bytes.size >= 12 && bytes.copyOfRange(8, 12).decodeToString() == "WEBP" -> "webp"

        else -> null
    }

internal fun writeCachedArtwork(
    bytes: ByteArray,
    artworkDir: File,
): String? {
    val ext =
        when {
            bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "jpg"

            bytes.size >= 8 &&
                bytes.copyOfRange(0, 8).contentEquals(
                    byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
                )
            -> "png"

            bytes.size >= 12 && bytes.copyOfRange(8, 12).decodeToString() == "WEBP" -> "webp"

            else -> return null
        }
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    val key = "$digest.$ext"
    val target = File(artworkDir, key)
    val existingValid =
        target.isFile && target.length() == bytes.size.toLong() &&
            runCatching { target.readBytes().contentEquals(bytes) }.getOrDefault(false)
    if (!existingValid) {
        if (!artworkDir.isDirectory && !artworkDir.mkdirs() && !artworkDir.isDirectory) {
            throw IOException("Cannot create artwork cache ${artworkDir.path}")
        }
        val temp = File.createTempFile(".$digest.", ".tmp", artworkDir)
        try {
            temp.writeBytes(bytes)
            if (!moveAtomically(temp, target) || !target.isFile || !target.readBytes().contentEquals(bytes)) {
                throw IOException("Unable to publish artwork cache entry $key")
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }
    return key
}
