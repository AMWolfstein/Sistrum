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

internal fun activePlan(db: SupportSQLiteDatabase): String? {
    if (!tableExists(db, "sync_plans")) return null
    return db.query("SELECT planId FROM sync_plans WHERE active = 1 ORDER BY rowid DESC LIMIT 1").use { cursor ->
        if (cursor.moveToFirst()) cursor.string(0) else null
    }
}

internal fun ensureArtist(
    db: SupportSQLiteDatabase,
    artist: Artist,
    known: MutableMap<String, String>,
    now: String,
): Artist? {
    val existing = known[artist.normalizationKey]
    if (existing != null) return artist.copy(id = existing)
    db.execSQL(
        "INSERT OR IGNORE INTO artists (id, name, sort_name, normalization_key, created_at, updated_at) VALUES (?,?,?,?,?,?)",
        arrayOf<Any?>(artist.id, artist.name, artist.sortName, artist.normalizationKey, now, now),
    )
    val storedId =
        db.query("SELECT id FROM artists WHERE normalization_key = ? LIMIT 1", arrayOf<Any?>(artist.normalizationKey)).use { c ->
            if (c.moveToFirst()) c.string(0) else artist.id
        }
    known[artist.normalizationKey] = storedId
    return artist.copy(id = storedId)
}

internal fun ensureGenre(
    db: SupportSQLiteDatabase,
    genre: Genre,
    known: MutableMap<String, String>,
): Genre? {
    val existing = known[genre.normalizationKey]
    if (existing != null) return genre.copy(id = existing)
    db.execSQL(
        "INSERT OR IGNORE INTO genres (id, name, normalization_key) VALUES (?,?,?)",
        arrayOf<Any?>(genre.id, genre.name, genre.normalizationKey),
    )
    val storedId =
        db.query("SELECT id FROM genres WHERE normalization_key = ? LIMIT 1", arrayOf<Any?>(genre.normalizationKey)).use { c ->
            if (c.moveToFirst()) c.string(0) else genre.id
        }
    known[genre.normalizationKey] = storedId
    return genre.copy(id = storedId)
}

internal fun ensureComposer(
    db: SupportSQLiteDatabase,
    composer: Composer,
    known: MutableMap<String, String>,
): Composer? {
    val existing = known[composer.normalizationKey]
    if (existing != null) return composer.copy(id = existing)
    db.execSQL(
        "INSERT OR IGNORE INTO composers (id, name, normalization_key) VALUES (?,?,?)",
        arrayOf<Any?>(composer.id, composer.name, composer.normalizationKey),
    )
    val storedId =
        db.query("SELECT id FROM composers WHERE normalization_key = ? LIMIT 1", arrayOf<Any?>(composer.normalizationKey)).use { c ->
            if (c.moveToFirst()) c.string(0) else composer.id
        }
    known[composer.normalizationKey] = storedId
    return composer.copy(id = storedId)
}

internal fun insertLyric(
    db: SupportSQLiteDatabase,
    trackId: String,
    lyric: Lyric,
    now: String,
) {
    if (tableExists(db, "lyrics").not()) return
    val existing =
        db.query("SELECT meta_content, content FROM lyrics WHERE track_id = ? LIMIT 1", arrayOf<Any?>(trackId)).use { c ->
            if (c.moveToFirst()) c.string(0) to c.string(1) else null
        }
    if (lyric.source == "embedded") {
        if (existing == null) {
            db.execSQL(
                "INSERT INTO lyrics (track_id, meta_content, created_at, updated_at) VALUES (?,?,?,?)",
                arrayOf<Any?>(trackId, lyric.content, now, now),
            )
        } else if (existing.first.isEmpty()) {
            db.execSQL("UPDATE lyrics SET meta_content = ?, updated_at = ? WHERE track_id = ?", arrayOf<Any?>(lyric.content, now, trackId))
        }
        return
    }
    if (existing?.second?.isNotEmpty() == true) return
    val meta = creditJson(lyric.credit)
    db.execSQL(
        "INSERT INTO lyrics (track_id, meta_content, content, source, format, meta, credit, manual, created_at, updated_at) " +
            "VALUES (?, '', ?, ?, ?, ?, ?, 1, ?, ?) " +
            "ON CONFLICT(track_id) DO UPDATE SET content=excluded.content, source=excluded.source, format=excluded.format, " +
            "meta=excluded.meta, credit=excluded.credit, manual=1, updated_at=excluded.updated_at",
        arrayOf<Any?>(trackId, lyric.content, lyric.source, lyric.format?.name.orEmpty(), meta, lyric.credit, now, now),
    )
}

internal fun creditJson(credit: String): String =
    if (credit.isEmpty()) "{}" else JsonObject(mapOf("credit" to JsonPrimitive(credit))).toString()

internal fun tableExists(
    db: SupportSQLiteDatabase,
    name: String,
): Boolean =
    db
        .query("SELECT 1 FROM sqlite_master WHERE type IN ('table','view') AND name = ? LIMIT 1", arrayOf<Any?>(name))
        .use { it.moveToFirst() }

internal fun Cursor.string(index: Int): String = if (isNull(index)) "" else getString(index).orEmpty()

internal fun Cursor.long(index: Int): Long = if (isNull(index)) 0L else getLong(index)

internal fun Cursor.int(index: Int): Int = if (isNull(index)) 0 else getInt(index)

internal fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.int(name: String): Int? = (this[name] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

internal fun JsonObject.long(name: String): Long? = (this[name] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()

internal fun JsonObject.boolean(name: String): Boolean? =
    when (val value = this[name]) {
        is JsonPrimitive -> value.contentOrNull?.toBooleanStrictOrNull()
        else -> null
    }

internal fun JsonObject.arrayNames(
    name: String,
    separator: String,
): String =
    ((this[name] as? JsonArray).orEmpty())
        .mapNotNull { element ->
            when (element) {
                is JsonObject -> element.string("name")?.trim()?.takeIf { it.isNotEmpty() }
                is JsonPrimitive -> element.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                else -> null
            }
        }.joinToString(separator)
