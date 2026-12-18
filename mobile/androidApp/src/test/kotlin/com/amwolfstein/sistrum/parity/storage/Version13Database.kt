package com.amwolfstein.sistrum.parity.storage

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.library.storage.StoragePaths
import java.io.File

/**
 * Literal version-13 schema from the committed `573ae10` Room database. It is
 * recreated in tests so the upgrade path never depends on the new migration
 * code creating its own starting point.
 *
 * The CREATE statements and the Room identity hash are copied from the
 * generated Room open delegate for that schema. Do not regenerate them from
 * the current database class.
 */
internal object Version13Database {
    const val IdentityHash = "d6b7a979dcd3c8fa83aa4ced1784f2da"

    private val statements =
        listOf(
            "CREATE TABLE IF NOT EXISTS `sync_plans` (`planId` TEXT NOT NULL, `desktopId` TEXT NOT NULL, `manifestJson` TEXT NOT NULL, `state` TEXT NOT NULL, `active` INTEGER NOT NULL, PRIMARY KEY(`planId`))",
            "CREATE TABLE IF NOT EXISTS `sync_assets` (`planId` TEXT NOT NULL, `assetId` TEXT NOT NULL, `kind` TEXT NOT NULL, `sha256` TEXT NOT NULL, `size` INTEGER NOT NULL, `relativePath` TEXT, PRIMARY KEY(`planId`, `assetId`))",
            "CREATE TABLE IF NOT EXISTS `sync_tracks` (`planId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `title` TEXT NOT NULL, `artists` TEXT NOT NULL, `album` TEXT NOT NULL, `albumId` TEXT NOT NULL, `artworkKey` TEXT, `playCount` INTEGER NOT NULL, `createdAt` TEXT NOT NULL, `discNumber` INTEGER NOT NULL, `trackNumber` INTEGER NOT NULL, `syncOrder` INTEGER NOT NULL, `rawJson` TEXT NOT NULL, PRIMARY KEY(`planId`, `trackId`))",
            "CREATE TABLE IF NOT EXISTS `sync_playlists` (`planId` TEXT NOT NULL, `playlistId` TEXT NOT NULL, `name` TEXT NOT NULL, `trackIdsJson` TEXT NOT NULL, `rawJson` TEXT NOT NULL, PRIMARY KEY(`planId`, `playlistId`))",
            "CREATE VIRTUAL TABLE IF NOT EXISTS `library_search_fts` USING FTS4(`planId` TEXT NOT NULL, `entityType` TEXT NOT NULL, `entityId` TEXT NOT NULL, `content` TEXT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS `playlist_mutations` (`mutationId` TEXT NOT NULL, `playlistId` TEXT NOT NULL, `operation` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `payloadJson` TEXT NOT NULL, `state` TEXT NOT NULL, PRIMARY KEY(`mutationId`))",
            "CREATE TABLE IF NOT EXISTS `local_playlists` (`playlistId` TEXT NOT NULL, `name` TEXT NOT NULL, `mutationId` TEXT NOT NULL, `syncState` TEXT NOT NULL, `artworkSha256` TEXT, PRIMARY KEY(`playlistId`))",
            "CREATE TABLE IF NOT EXISTS `playlist_artwork_staging` (`sha256` TEXT NOT NULL, `mime` TEXT NOT NULL, `size` INTEGER NOT NULL, `relativePath` TEXT NOT NULL, PRIMARY KEY(`sha256`))",
            "CREATE TABLE IF NOT EXISTS `sync_documents` (`planId` TEXT NOT NULL, `kind` TEXT NOT NULL, `documentKey` TEXT NOT NULL, `rawJson` TEXT NOT NULL, PRIMARY KEY(`planId`, `kind`, `documentKey`))",
            "CREATE TABLE IF NOT EXISTS `provider_lyrics` (`trackId` TEXT NOT NULL, `content` TEXT NOT NULL, `source` TEXT NOT NULL, `format` TEXT, `credit` TEXT, PRIMARY KEY(`trackId`))",
            "CREATE TABLE IF NOT EXISTS `listening_sessions` (`id` TEXT NOT NULL, `sourceDeviceId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `startedAt` INTEGER NOT NULL, `endedAt` INTEGER NOT NULL, `listenedSeconds` INTEGER NOT NULL, `qualifiedPlay` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `playback_attempts` (`id` TEXT NOT NULL, `sourceDeviceId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `startedAt` INTEGER NOT NULL, `endedAt` INTEGER NOT NULL, `startPositionMs` INTEGER NOT NULL, `listenedSeconds` INTEGER NOT NULL, `endReason` TEXT, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `daily_track_listening_stats` (`sourceDeviceId` TEXT NOT NULL, `localDate` TEXT NOT NULL, `trackId` TEXT NOT NULL, `listenedSeconds` INTEGER NOT NULL, `playCount` INTEGER NOT NULL, PRIMARY KEY(`sourceDeviceId`, `localDate`, `trackId`))",
            "CREATE TABLE IF NOT EXISTS `daily_playback_attempt_stats` (`sourceDeviceId` TEXT NOT NULL, `localDate` TEXT NOT NULL, `attempts` INTEGER NOT NULL, `completed` INTEGER NOT NULL, `skipped` INTEGER NOT NULL, `stopped` INTEGER NOT NULL, `listenedSeconds` INTEGER NOT NULL, PRIMARY KEY(`sourceDeviceId`, `localDate`))",
            "CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)",
            "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES(42, '$IdentityHash')",
        )

    val expectedCounts =
        mapOf(
            "sync_plans" to 1,
            "sync_assets" to 1,
            "sync_tracks" to 2,
            "sync_playlists" to 1,
            "playlist_mutations" to 1,
            "local_playlists" to 1,
            "sync_documents" to 1,
            "provider_lyrics" to 1,
            "listening_sessions" to 1,
            "playback_attempts" to 1,
            "daily_track_listening_stats" to 1,
            "daily_playback_attempt_stats" to 1,
            "library_search_fts" to 1,
        )

    fun create(file: File) {
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.beginTransaction()
            try {
                statements.forEach(db::execSQL)
                seed(db)
                db.execSQL("PRAGMA user_version = 13")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    private fun seed(db: SQLiteDatabase) {
        db.execSQL(
            "INSERT INTO sync_plans (planId, desktopId, manifestJson, state, active) VALUES ('plan-1', 'desktop-1', '{}', 'active', 1)",
        )
        db.execSQL(
            "INSERT INTO sync_assets (planId, assetId, kind, sha256, size, relativePath) VALUES ('plan-1', 'audio:track-1', 'audio', '${"a".repeat(64)}', 10, 'audio/one.flac')",
        )
        db.execSQL(
            "INSERT INTO sync_tracks (planId, trackId, title, artists, album, albumId, artworkKey, playCount, createdAt, discNumber, trackNumber, syncOrder, rawJson) " +
                "VALUES ('plan-1', 'track-1', 'One', 'Artist', 'Album', 'album-1', NULL, 2, '2026-01-01', 1, 1, 0, '{}')",
        )
        db.execSQL(
            "INSERT INTO sync_tracks (planId, trackId, title, artists, album, albumId, artworkKey, playCount, createdAt, discNumber, trackNumber, syncOrder, rawJson) " +
                "VALUES ('plan-1', 'track-2', 'Two', 'Artist', 'Album', 'album-1', NULL, 0, '2026-01-02', 1, 2, 1, '{}')",
        )
        db.execSQL(
            "INSERT INTO sync_playlists (planId, playlistId, name, trackIdsJson, rawJson) VALUES ('plan-1', 'playlist-1', 'Favorites', '[]', '{}')",
        )
        db
            .execSQL(
                "INSERT INTO library_search_fts (planId, entityType, entityId, content) VALUES ('plan-1', 'track', 'track-1', 'One Artist Album')",
            )
        db.execSQL(
            "INSERT INTO playlist_mutations (mutationId, playlistId, operation, updatedAt, payloadJson, state) VALUES ('mutation-1', 'playlist-1', 'SET_FAVORITE', 1, '{}', 'pending')",
        )
        db.execSQL(
            "INSERT INTO local_playlists (playlistId, name, mutationId, syncState, artworkSha256) VALUES ('local-1', 'Local', 'mutation-1', 'pending', NULL)",
        )
        db.execSQL(
            "INSERT INTO sync_documents (planId, kind, documentKey, rawJson) VALUES ('plan-1', 'lyric', 'track-1', '{}')",
        )
        db.execSQL(
            "INSERT INTO provider_lyrics (trackId, content, source, format, credit) VALUES ('track-1', 'lyric', 'fixture', 'LRC', NULL)",
        )
        db.execSQL(
            "INSERT INTO listening_sessions (id, sourceDeviceId, trackId, startedAt, endedAt, listenedSeconds, qualifiedPlay) VALUES ('session-1', 'phone', 'track-1', 1, 2, 1, 1)",
        )
        db.execSQL(
            "INSERT INTO playback_attempts (id, sourceDeviceId, trackId, startedAt, endedAt, startPositionMs, listenedSeconds, endReason) VALUES ('attempt-1', 'phone', 'track-1', 1, 2, 0, 1, 'completed')",
        )
        db.execSQL(
            "INSERT INTO daily_track_listening_stats (sourceDeviceId, localDate, trackId, listenedSeconds, playCount) VALUES ('phone', '2026-01-01', 'track-1', 1, 1)",
        )
        db.execSQL(
            "INSERT INTO daily_playback_attempt_stats (sourceDeviceId, localDate, attempts, completed, skipped, stopped, listenedSeconds) VALUES ('phone', '2026-01-01', 1, 1, 0, 0, 1)",
        )
    }
}

/**
 * Creates the legacy `databases/library-sync.db` with committed rows still in
 * a real `-wal` file. The WAL is copied while the writer is open, so closing
 * the source never checkpoints the copy. Opening the copy recovers the rows.
 */
internal object LegacyWalFixture {
    fun create(
        legacy: File,
        extraRows: Int = 2,
    ) {
        legacy.parentFile?.mkdirs()
        val workspace = File(legacy.parentFile, "wal-source-${System.nanoTime()}").apply { mkdirs() }
        val source = File(workspace, "library-sync.db")
        Version13Database.create(source)
        val database = SQLiteDatabase.openDatabase(source.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            check(database.enableWriteAheadLogging()) { "WAL is unavailable" }
            for (index in 0 until extraRows) {
                database.execSQL(
                    "INSERT INTO sync_tracks (planId, trackId, title, artists, album, albumId, artworkKey, playCount, createdAt, discNumber, trackNumber, syncOrder, rawJson) " +
                        "VALUES ('plan-1', 'wal-track-$index', 'WAL $index', 'Artist', 'Album', 'album-1', NULL, 0, '2026-01-01', 1, 1, ${100 + index}, '{}')",
                )
            }
            val wal = File(source.path + "-wal")
            val shm = File(source.path + "-shm")
            check(wal.exists() && wal.length() > 0) { "The fixture has no uncheckpointed WAL" }
            check(shm.exists()) { "The WAL fixture has no shared-memory file" }
            source.copyTo(legacy, overwrite = true)
            wal.copyTo(File(legacy.path + "-wal"), overwrite = true)
            shm.copyTo(File(legacy.path + "-shm"), overwrite = true)
        } finally {
            database.close()
            workspace.deleteRecursively()
        }
    }
}

internal fun createUnmarkedDatabase(
    file: File,
    sql: String,
) {
    file.parentFile?.mkdirs()
    SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
        db.beginTransaction()
        try {
            sql
                .split(';')
                .map(String::trim)
                .filter(String::isNotEmpty)
                .forEach(db::execSQL)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}

internal fun SQLiteDatabase.count(table: String): Int =
    rawQuery("SELECT count(*) FROM $table", null).use { cursor ->
        if (cursor.moveToFirst()) cursor.getInt(0) else -1
    }

internal fun SQLiteDatabase.intPragma(name: String): Int =
    rawQuery("PRAGMA $name", null).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else -1 }

internal fun SQLiteDatabase.textPragma(name: String): String =
    rawQuery("PRAGMA $name", null).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else "" }

internal fun SupportSQLiteDatabase.count(table: String): Int =
    query("SELECT count(*) FROM $table").use { cursor ->
        if (cursor.moveToFirst()) cursor.getInt(0) else -1
    }

internal fun SupportSQLiteDatabase.intPragma(name: String): Int =
    query("PRAGMA $name").use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else -1 }

internal fun SupportSQLiteDatabase.textPragma(name: String): String =
    query("PRAGMA $name").use { cursor -> if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else "" }

internal fun SQLiteDatabase.query(sql: String): android.database.Cursor = rawQuery(sql, null)

internal fun SQLiteDatabase.query(
    sql: String,
    args: Array<String>,
): android.database.Cursor = rawQuery(sql, args)
