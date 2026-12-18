package com.amwolfstein.sistrum.library.storage

import java.io.File

/**
 * App-private storage layout, ported from the desktop `SQLiteStore` path rules.
 *
 * Android gives every application its own private directory, so the desktop
 * "Application Support" root maps to [android.content.Context.getFilesDir].
 * The product directory names are preserved so a database copied between the
 * two platforms still follows the same identity convention.
 */
internal object StoragePaths {
    const val ProductDirectory = "amwolfstein.sistrum"
    const val DevelopmentDirectory = "amwolfstein.sistrum-dev"
    const val DatabaseName = "sistrum.sqlite"
    const val LegacyDirectory = "AirmedyNative"
    const val LegacyRoomDatabaseName = "library-sync.db"

    fun databaseFile(
        filesDir: File,
        development: Boolean,
    ): File {
        val directory = if (development) DevelopmentDirectory else ProductDirectory
        return File(File(filesDir, directory), DatabaseName)
    }

    /**
     * The desktop moves the pre-native `AirmedyNative` directory once, on the
     * first non-DEBUG open. Android never shipped that directory, but the rule
     * stays part of the storage contract and keeps legacy data recoverable.
     *
     * The move is skipped for the development directory, and an existing
     * destination is never overwritten.
     */
    fun moveLegacyStorage(
        filesDir: File,
        development: Boolean,
    ): Boolean {
        if (development) return false
        val legacy = File(filesDir, LegacyDirectory)
        if (!legacy.exists()) return false
        val destination = File(filesDir, ProductDirectory)
        if (destination.exists()) {
            throw IllegalStateException("Cannot migrate $LegacyDirectory: $ProductDirectory already exists")
        }
        if (!legacy.renameTo(destination)) {
            throw IllegalStateException("Cannot migrate $LegacyDirectory to $ProductDirectory")
        }
        return true
    }

    /**
     * Existing Android installs keep their Room database at the path Room
     * derives from the relative name `library-sync.db`: the app's
     * `databases/library-sync.db` (`Context.getDatabasePath`), not `filesDir`.
     * Move it and its sidecars once into the product directory.
     *
     * [legacy] is that real source file. Order is part of the crash contract:
     * WAL, shared memory and rollback journal move before the main file. A
     * crash at any point leaves the main file at the old path, so a resumed
     * start only has to finish the sidecars and then move the main file. The
     * main file never appears at the new path without its committed WAL beside
     * it.
     *
     * The [rename] hook exists for interruption tests; production uses
     * [File.renameTo] on the same volume.
     */
    fun migrateLegacyRoomDatabase(
        legacy: File,
        databaseFile: File,
        rename: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
    ): Boolean {
        if (!legacy.exists()) {
            if (!databaseFile.exists()) return false
            // The main file already moved. Finish sidecars left by an older
            // or interrupted move; otherwise there is nothing to do.
            moveLegacyRoomSidecars(legacy, databaseFile, rename)
            return false
        }
        if (databaseFile.exists()) {
            throw IllegalStateException(
                "Both ${legacy.path} and ${databaseFile.path} exist; refusing to overwrite data",
            )
        }
        prepareDatabaseDirectory(databaseFile)
        moveLegacyRoomSidecars(legacy, databaseFile, rename)
        if (!rename(legacy, databaseFile)) {
            throw IllegalStateException("Cannot move ${legacy.path} to ${databaseFile.path}")
        }
        return true
    }

    private fun moveLegacyRoomSidecars(
        legacy: File,
        databaseFile: File,
        rename: (File, File) -> Boolean,
    ) {
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            val source = File(legacy.path + suffix)
            if (!source.exists()) continue
            val destination = File(databaseFile.path + suffix)
            if (destination.exists()) {
                throw IllegalStateException(
                    "Both ${source.name} and ${destination.name} exist; refusing to overwrite data",
                )
            }
            if (!rename(source, destination)) {
                throw IllegalStateException("Cannot move ${source.name}")
            }
        }
    }

    fun prepareDatabaseDirectory(databaseFile: File) {
        val directory = databaseFile.parentFile ?: throw IllegalArgumentException("Database has no parent directory")
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) {
            throw IllegalStateException("Cannot create database directory ${directory.path}")
        }
    }

    /** The directory that holds the database, artwork and plugin caches. */
    fun dataDirectory(
        filesDir: File,
        development: Boolean,
    ): File = File(filesDir, if (development) DevelopmentDirectory else ProductDirectory)
}
