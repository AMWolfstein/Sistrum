package com.amwolfstein.sistrum.library.storage

import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory

/**
 * Opens the one app-scoped database without Android's WAL pool.
 *
 * The framework helper is left on its default open flags, so SQLite uses a
 * single connection. `onConfigure` then applies WAL, the busy timeout, foreign
 * keys and synchronous mode to that connection with PRAGMAs. [beforeOpen] runs
 * before the framework helper touches the file, so the legacy move and identity
 * checks still happen first.
 *
 * No caller receives a handle before [admit] accepted it, so a query from any
 * service waits for the same verdict as startup. A rejected handle is closed.
 * [beforeCommit] runs after Room's whole create or upgrade callback (migrations,
 * schema validation and identity update), while the framework transaction can
 * still roll back.
 *
 * `SupportSQLiteOpenHelper.Callback.onCorruption` normally deletes the file;
 * [NoDeleteCallback] keeps every byte for repair.
 */
internal class SistrumOpenHelperFactory(
    private val beforeOpen: () -> Unit = {},
    private val beforeCommit: (SupportSQLiteDatabase) -> Unit = {},
    private val admit: (SupportSQLiteDatabase) -> Unit = {},
    private val onRejected: (Throwable) -> Unit = {},
) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val wrapped =
            SupportSQLiteOpenHelper.Configuration
                .builder(configuration.context)
                .name(configuration.name)
                .callback(ConfigureCallback(NoDeleteCallback(configuration.callback), beforeCommit))
                .noBackupDirectory(configuration.useNoBackupDirectory)
                .allowDataLossOnRecovery(configuration.allowDataLossOnRecovery)
                .build()
        return PreparedOpenHelper(
            FrameworkSQLiteOpenHelperFactory().create(wrapped),
            beforeOpen,
            admit,
            onRejected,
        )
    }
}

private class PreparedOpenHelper(
    private val delegate: SupportSQLiteOpenHelper,
    private val beforeOpen: () -> Unit,
    private val admit: (SupportSQLiteDatabase) -> Unit,
    private val onRejected: (Throwable) -> Unit,
) : SupportSQLiteOpenHelper {
    private val opening = Any()
    private var prepared = false
    private var admitted: SupportSQLiteDatabase? = null

    override val databaseName: String? get() = delegate.databaseName

    override fun setWriteAheadLoggingEnabled(enabled: Boolean) = delegate.setWriteAheadLoggingEnabled(enabled)

    override val writableDatabase: SupportSQLiteDatabase
        get() = open { delegate.writableDatabase }

    override val readableDatabase: SupportSQLiteDatabase
        get() = open { delegate.readableDatabase }

    override fun close() =
        synchronized(opening) {
            admitted = null
            prepared = false
            delegate.close()
        }

    private fun open(handle: () -> SupportSQLiteDatabase): SupportSQLiteDatabase =
        synchronized(opening) {
            try {
                if (!prepared) {
                    beforeOpen()
                    prepared = true
                }
                val database = handle()
                if (database !== admitted) {
                    admit(database)
                    admitted = database
                }
                database
            } catch (failure: Throwable) {
                admitted = null
                // The file can be replaced before the retry, so check it again.
                prepared = false
                runCatching { delegate.close() }
                onRejected(failure)
                throw failure
            }
        }
}

internal class NoDeleteCallback(
    private val delegate: SupportSQLiteOpenHelper.Callback,
) : SupportSQLiteOpenHelper.Callback(delegate.version) {
    override fun onConfigure(db: SupportSQLiteDatabase) = delegate.onConfigure(db)

    override fun onCreate(db: SupportSQLiteDatabase) = delegate.onCreate(db)

    override fun onUpgrade(
        db: SupportSQLiteDatabase,
        oldVersion: Int,
        newVersion: Int,
    ) = delegate.onUpgrade(db, oldVersion, newVersion)

    override fun onDowngrade(
        db: SupportSQLiteDatabase,
        oldVersion: Int,
        newVersion: Int,
    ) = delegate.onDowngrade(db, oldVersion, newVersion)

    override fun onOpen(db: SupportSQLiteDatabase) = delegate.onOpen(db)

    override fun onCorruption(db: SupportSQLiteDatabase): Unit = throw SQLiteDatabaseCorruptException("The database file is corrupt")
}

private class ConfigureCallback(
    private val delegate: SupportSQLiteOpenHelper.Callback,
    private val beforeCommit: (SupportSQLiteDatabase) -> Unit,
) : SupportSQLiteOpenHelper.Callback(delegate.version) {
    override fun onConfigure(db: SupportSQLiteDatabase) {
        delegate.onConfigure(db)
        SistrumDatabaseIdentity.configure(db)
    }

    override fun onCreate(db: SupportSQLiteDatabase) {
        delegate.onCreate(db)
        beforeCommit(db)
    }

    override fun onUpgrade(
        db: SupportSQLiteDatabase,
        oldVersion: Int,
        newVersion: Int,
    ) {
        delegate.onUpgrade(db, oldVersion, newVersion)
        beforeCommit(db)
    }

    override fun onDowngrade(
        db: SupportSQLiteDatabase,
        oldVersion: Int,
        newVersion: Int,
    ) = delegate.onDowngrade(db, oldVersion, newVersion)

    override fun onOpen(db: SupportSQLiteDatabase) = delegate.onOpen(db)

    override fun onCorruption(db: SupportSQLiteDatabase): Unit = throw SQLiteDatabaseCorruptException("The database file is corrupt")
}
