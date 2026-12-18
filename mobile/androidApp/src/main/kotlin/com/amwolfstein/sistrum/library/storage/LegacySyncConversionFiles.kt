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

internal fun uniqueAudioAliasPath(
    originalPath: String,
    trackId: String,
    usedPaths: Set<String>,
): String {
    val source = File(originalPath)
    val parent = source.parentFile ?: File("/library-sync/audio")
    val digest =
        MessageDigest
            .getInstance("SHA-256")
            .digest(trackId.toByteArray())
            .joinToString("") { "%02x".format(it) }
    var candidate = File(parent, "${source.name}.$digest")
    var counter = 1
    while (candidate.path in usedPaths) {
        candidate = File(parent, "${source.name}.$digest.$counter")
        counter++
    }
    return candidate.path
}

internal fun ensureAudioAlias(
    sourcePath: String,
    aliasPath: String,
): Boolean {
    val source = File(sourcePath)
    // A missing legacy audio file has no bytes to link; keep its metadata
    // identity as before. A present source must produce a complete alias.
    if (!source.isFile) return true
    val alias = File(aliasPath)
    if (audioAliasMatches(source, alias)) return true
    if (alias.isFile) alias.delete()
    val parent = alias.parentFile ?: return false
    if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) return false

    val linkTemp = File(parent, ".${alias.name}.${System.nanoTime()}.link.tmp")
    val linked =
        try {
            Files.createLink(linkTemp.toPath(), source.toPath())
            moveAtomically(linkTemp, alias)
        } catch (_: Throwable) {
            false
        } finally {
            if (linkTemp.exists()) linkTemp.delete()
        }
    if (linked) return alias.isFile

    val symlinkTemp = File(parent, ".${alias.name}.${System.nanoTime()}.symlink.tmp")
    val symlinked =
        try {
            Files.createSymbolicLink(symlinkTemp.toPath(), source.toPath())
            moveAtomically(symlinkTemp, alias)
        } catch (_: Throwable) {
            false
        } finally {
            if (symlinkTemp.exists()) symlinkTemp.delete()
        }
    if (symlinked) return alias.isFile

    var copyTemp: File? = null
    return try {
        copyTemp = File.createTempFile(".${alias.name}.", ".copy.tmp", parent)
        source.inputStream().use { input ->
            copyTemp.outputStream().use { output ->
                input.copyTo(output)
                output.fd.sync()
            }
        }
        if (!audioAliasMatches(source, copyTemp)) {
            false
        } else {
            moveAtomically(copyTemp, alias) && alias.isFile
        }
    } catch (_: Throwable) {
        false
    } finally {
        if (copyTemp != null && copyTemp.exists()) copyTemp.delete()
    }
}

internal fun audioAliasMatches(
    source: File,
    alias: File,
): Boolean {
    if (!alias.isFile) return false
    val size = source.length()
    if (size != alias.length()) return false
    return runCatching { sha256File(source) == sha256File(alias) }.getOrDefault(false)
}

internal fun sha256File(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun moveAtomically(
    source: File,
    target: File,
): Boolean =
    runCatching {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        true
    }.getOrDefault(false)
