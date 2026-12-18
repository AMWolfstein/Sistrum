package com.amwolfstein.sistrum.parity.storage

import android.database.sqlite.SQLiteDatabase
import com.amwolfstein.sistrum.library.storage.SistrumDatabaseIdentity
import com.amwolfstein.sistrum.library.storage.SistrumLocalSchema
import java.io.File

/**
 * Literal version-15 Room schema from the build before the rename to Sistrum.
 * The table name and identity hash are copied from the generated Room open
 * delegate for version 15, so the 15-to-16 upgrade test starts from the exact
 * previous schema instead of recreating it with the new migration code.
 *
 * The native local schema is unchanged between versions 15 and 16 and is
 * applied here from the production migration statements.
 */
internal object Version15Database {
    const val IdentityHash = "bdca7a9658013fb2490e60eb9b3fe420"

    fun create(file: File) {
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.beginTransaction()
            try {
                db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                db.execSQL("INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES(42, '$IdentityHash')")
                db.execSQL("CREATE TABLE airmedy_database_anchor (id INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("INSERT INTO airmedy_database_anchor (id) VALUES (1), (7)")
                for (migration in SistrumLocalSchema.migrations) {
                    for (statement in migration.statements) db.execSQL(statement)
                    db.execSQL(
                        "INSERT INTO schema_migrations (version, name) VALUES (?, ?)",
                        arrayOf<Any>(migration.version, migration.name),
                    )
                }
                seed(db)
                db.execSQL("PRAGMA application_id = ${SistrumDatabaseIdentity.ApplicationId}")
                db.execSQL("PRAGMA user_version = 15")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    private fun seed(db: SQLiteDatabase) {
        db.execSQL(
            "INSERT INTO artists (id, name, sort_name, normalization_key, created_at, updated_at) " +
                "VALUES ('artist-v15', 'V15 Artist', 'V15 Artist', 'v15 artist', '2026-01-01', '2026-01-01')",
        )
        db.execSQL(
            "INSERT INTO albums (id, title, sort_title, normalization_key, created_at, updated_at) " +
                "VALUES ('album-v15', 'V15 Album', 'V15 Album', 'v15 album', '2026-01-01', '2026-01-01')",
        )
        db.execSQL(
            "INSERT INTO tracks (id, path, title, sort_title, album_id, raw_artist_names, raw_album_artist_names, " +
                "mtime, play_count, is_favorite, created_at, updated_at) " +
                "VALUES ('track-v15', '/music/v15.flac', 'V15 Track', 'V15 Track', 'album-v15', 'V15 Artist', " +
                "'V15 Artist', 1234, 7, 1, '2026-01-01', '2026-01-01')",
        )
        db.execSQL(
            "INSERT INTO playlists (id, name, description, created_at, updated_at) " +
                "VALUES ('playlist-v15', 'V15 Playlist', 'Survives the rename', '2026-01-01', '2026-01-01')",
        )
        db.execSQL(
            "INSERT INTO playlist_tracks (playlist_id, track_id, position) VALUES ('playlist-v15', 'track-v15', 'a')",
        )
        db.execSQL(
            "INSERT INTO listening_sessions (id, sourceDeviceId, trackId, startedAt, endedAt, listenedSeconds, qualifiedPlay) " +
                "VALUES ('session-v15', 'phone', 'track-v15', 1, 2, 42, 1)",
        )
        db.execSQL("UPDATE app_settings SET library_sync_interval = '30m' WHERE id = 1")
    }
}
