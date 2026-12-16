package com.amwolfstein.sistrum.library.storage

import android.content.Context
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import com.amwolfstein.sistrum.library.listening.LocalListeningDao
import com.amwolfstein.sistrum.library.playlists.LocalPlaylistDao

/**
 * The one app-scoped database. Local tables are created by the native schema
 * ledger (`AirmedyLocalSchema`); Room owns the file lifecycle, migrations and
 * transactions. Version 15 removes the desktop sync mirror after converting
 * its rows into local library data.
 */
@Entity(tableName = "airmedy_database_anchor")
internal data class AirmedyDatabaseAnchorEntity(
    @PrimaryKey val id: Int,
)

@Database(
    entities = [AirmedyDatabaseAnchorEntity::class],
    version = 15,
    exportSchema = false,
)
internal abstract class AirmedyDatabase : RoomDatabase() {
    abstract fun localLibraryDao(): LocalLibraryDao
    abstract fun localPlaylistDao(): LocalPlaylistDao
    abstract fun localListeningDao(): LocalListeningDao

    companion object {
        fun create(
            context: Context,
            databaseFile: File,
            beforeOpen: () -> Unit = {},
            checkCancelled: () -> Unit = {},
            beforeCommit: (SupportSQLiteDatabase) -> Unit = { checkCancelled() },
            admit: (SupportSQLiteDatabase) -> Unit = {},
            onRejected: (Throwable) -> Unit = {},
        ): AirmedyDatabase = Room.databaseBuilder(context, AirmedyDatabase::class.java, databaseFile.absolutePath)
            // Room's AUTOMATIC choice enables the Android WAL connection pool,
            // whose readers do not carry the desktop PRAGMAs. TRUNCATE keeps the
            // framework on one connection; the database itself is switched to
            // WAL by PRAGMA in AirmedyDatabaseIdentity.configure.
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .addMigrations(
                Migration2To3, Migration3To4, Migration4To5, Migration5To6, Migration6To7, Migration7To8, Migration8To9,
                Migration9To10, Migration10To11, Migration11To12, Migration12To13, migration13To14(checkCancelled),
                migration14To15(context.filesDir, File(databaseFile.parentFile, "artwork")),
            )
            .openHelperFactory(
                AirmedyOpenHelperFactory(beforeOpen, beforeCommit, admit, onRejected),
            )
            .addCallback(AirmedyNativeStorageCallback(checkCancelled))
            .build()

        /**
         * Adds the authoritative local schema to the existing sync mirror. The
         * Room upgrade transaction wraps the native migration engine, so either
         * every table and ledger row is committed or none is.
         */
        internal fun migration13To14(checkCancelled: () -> Unit = {}): Migration = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                LocalSchemaMigrator.apply(db, AirmedyLocalSchema.migrations, checkCancelled = checkCancelled)
                AirmedyDatabaseIdentity.adoptApplicationId(db)
            }
        }

        /**
         * Converts the active synced library to local library data and drops
         * the sync-only mirror tables. History and local rows already in the
         * local tables are kept untouched.
         */
        internal fun migration14To15(
            filesDir: File? = null,
            artworkDir: File? = null,
            checkCancelled: () -> Unit = {},
        ): Migration = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                checkCancelled()
                db.execSQL("CREATE TABLE IF NOT EXISTS airmedy_database_anchor (id INTEGER NOT NULL, PRIMARY KEY(id))")
                LegacySyncConversion.migrate(db, filesDir, artworkDir)
                checkCancelled()
                AirmedyDatabaseIdentity.adoptApplicationId(db)
            }
        }

        /** Default no-check instance for tests that open a version-13/14 file directly. */
        internal val Migration13To14: Migration = migration13To14()
        internal val Migration14To15: Migration = migration14To15()

        private class AirmedyNativeStorageCallback(
            private val checkCancelled: () -> Unit,
        ) : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                LocalSchemaMigrator.apply(db, AirmedyLocalSchema.migrations, checkCancelled = checkCancelled)
                AirmedyDatabaseIdentity.adoptApplicationId(db)
            }
        }

        private val Migration2To3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE sync_tracks ADD COLUMN discNumber INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE sync_tracks ADD COLUMN trackNumber INTEGER NOT NULL DEFAULT 0")
            }
        }
        private val Migration3To4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE sync_tracks ADD COLUMN albumId TEXT NOT NULL DEFAULT ''")
            }
        }
        private val Migration4To5 = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE sync_tracks ADD COLUMN syncOrder INTEGER NOT NULL DEFAULT 0")
            }
        }
        private val Migration5To6 = object : Migration(5, 6) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("CREATE TABLE IF NOT EXISTS playlist_mutations (mutationId TEXT NOT NULL, playlistId TEXT NOT NULL, operation TEXT NOT NULL, updatedAt INTEGER NOT NULL, payloadJson TEXT NOT NULL, state TEXT NOT NULL, PRIMARY KEY(mutationId))")
            }
        }
        private val Migration6To7 = object : Migration(6, 7) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("CREATE TABLE IF NOT EXISTS playlist_artwork_staging (sha256 TEXT NOT NULL, mime TEXT NOT NULL, size INTEGER NOT NULL, relativePath TEXT NOT NULL, PRIMARY KEY(sha256))")
            }
        }
        private val Migration7To8 = object : Migration(7, 8) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("CREATE TABLE IF NOT EXISTS local_playlists (playlistId TEXT NOT NULL, name TEXT NOT NULL, mutationId TEXT NOT NULL, syncState TEXT NOT NULL, PRIMARY KEY(playlistId))")
            }
        }
        private val Migration8To9 = object : Migration(8, 9) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE local_playlists ADD COLUMN artworkSha256 TEXT")
            }
        }
        private val Migration9To10 = object : Migration(9, 10) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("CREATE TABLE IF NOT EXISTS listening_sessions (id TEXT NOT NULL PRIMARY KEY, sourceDeviceId TEXT NOT NULL, trackId TEXT NOT NULL, startedAt INTEGER NOT NULL, endedAt INTEGER NOT NULL, listenedSeconds INTEGER NOT NULL, qualifiedPlay INTEGER NOT NULL)")
                database.execSQL("CREATE TABLE IF NOT EXISTS playback_attempts (id TEXT NOT NULL PRIMARY KEY, sourceDeviceId TEXT NOT NULL, trackId TEXT NOT NULL, startedAt INTEGER NOT NULL, endedAt INTEGER NOT NULL, startPositionMs INTEGER NOT NULL, listenedSeconds INTEGER NOT NULL, endReason TEXT)")
                database.execSQL("CREATE TABLE IF NOT EXISTS daily_track_listening_stats (sourceDeviceId TEXT NOT NULL, localDate TEXT NOT NULL, trackId TEXT NOT NULL, listenedSeconds INTEGER NOT NULL, playCount INTEGER NOT NULL, PRIMARY KEY(sourceDeviceId,localDate,trackId))")
                database.execSQL("CREATE TABLE IF NOT EXISTS daily_playback_attempt_stats (sourceDeviceId TEXT NOT NULL, localDate TEXT NOT NULL, attempts INTEGER NOT NULL, completed INTEGER NOT NULL, skipped INTEGER NOT NULL, stopped INTEGER NOT NULL, listenedSeconds INTEGER NOT NULL, PRIMARY KEY(sourceDeviceId,localDate))")
            }
        }
        private val Migration10To11 = object : Migration(10, 11) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS library_search_fts USING fts4(planId, entityType, entityId, content)")
            }
        }
        private val Migration11To12 = object : Migration(11, 12) {
            override fun migrate(database: SupportSQLiteDatabase) { database.execSQL("CREATE TABLE IF NOT EXISTS provider_lyrics (trackId TEXT NOT NULL PRIMARY KEY, content TEXT NOT NULL, source TEXT NOT NULL)") }
        }
        internal val Migration12To13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE provider_lyrics ADD COLUMN format TEXT")
                db.execSQL("ALTER TABLE provider_lyrics ADD COLUMN credit TEXT")
            }
        }
    }
}
