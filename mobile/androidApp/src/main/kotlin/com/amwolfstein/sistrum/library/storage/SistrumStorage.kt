package com.amwolfstein.sistrum.library.storage

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.library.listening.ListeningTrackSnapshots
import com.amwolfstein.sistrum.library.storage.SistrumDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

internal sealed interface StorageStatus {
    data object Loading : StorageStatus

    data object Ready : StorageStatus

    data class Failed(
        val message: String,
        val cause: Throwable? = null,
    ) : StorageStatus
}

/**
 * The one app-scoped database. Constructing it is cheap and does no I/O: the
 * file is opened on the first query, always on the caller's background thread.
 * [start] performs that first open and publishes [status].
 */
internal interface LibraryStorage {
    val status: StateFlow<StorageStatus>
    val database: SistrumDatabase

    suspend fun start()

    fun close()
}

/**
 * The live state of one startup attempt. Room migrations are synchronous, so
 * the check reads the attempt's own job: a coroutine cancellation flips
 * [Job.isActive] immediately, before the migration could commit. [beforeCommit]
 * exists so the host test can cancel at the final pre-commit check, which runs
 * after Room has finished the whole create or upgrade.
 */
internal class StorageOpenAttempt {
    @Volatile internal var job: Job? = null

    @Volatile internal var beforeCommit: ((SupportSQLiteDatabase) -> Unit)? = null

    fun check() {
        if (job?.isActive == false) throw CancellationException("Storage startup was cancelled")
    }

    fun checkBeforeCommit(database: SupportSQLiteDatabase) {
        beforeCommit?.invoke(database)
        check()
    }
}

/**
 * Owns the one Room database for the process. The instance exists before any
 * I/O, so every service can obtain the store immediately and simply query it;
 * the query itself waits for the first open on a background thread.
 *
 * The legacy move and identity validation run inside [SistrumOpenHelperFactory]
 * before the framework helper opens the new file. The native ledger and PRAGMAs
 * are checked on the opened handle before any caller receives it, and that
 * verdict publishes Ready or Failed. [start] triggers the open. The same
 * instance is retried after a failure: no second database is ever built.
 */
internal class SistrumStorage(
    context: Context,
    private val filesDir: File,
    private val development: Boolean,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val legacyRename: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
    internal val openAttempt: StorageOpenAttempt = StorageOpenAttempt(),
) : LibraryStorage {
    private val appContext = context.applicationContext
    private val file = StoragePaths.databaseFile(filesDir, development)
    private val legacyFile = appContext.getDatabasePath(StoragePaths.LegacyRoomDatabaseName)
    private val _status = MutableStateFlow<StorageStatus>(StorageStatus.Loading)
    private val startMutex = Mutex()

    private val databaseInstance =
        SistrumDatabase.create(
            context = appContext,
            databaseFile = file,
            beforeOpen = { prepareDatabase(openAttempt) },
            checkCancelled = openAttempt::check,
            beforeCommit = openAttempt::checkBeforeCommit,
            admit = ::admit,
            onRejected = { failure -> _status.value = StorageStatus.Failed(failure.storageMessage(), failure) },
        )

    override val status: StateFlow<StorageStatus> = _status.asStateFlow()
    override val database: SistrumDatabase get() = databaseInstance

    override suspend fun start() {
        startMutex.withLock {
            if (_status.value is StorageStatus.Ready) return
            // A service query may have opened the database in the meantime.
            _status.update { if (it is StorageStatus.Ready) it else StorageStatus.Loading }
            openAttempt.job = coroutineContext[Job]
            try {
                withContext(ioDispatcher) {
                    databaseInstance.openHelper.writableDatabase
                    openAttempt.check()
                }
            } catch (failure: Throwable) {
                // An accepted database stays usable even if this caller left.
                _status.update {
                    if (it is StorageStatus.Ready) it else StorageStatus.Failed(failure.storageMessage(), failure)
                }
                if (failure is CancellationException) throw failure
            } finally {
                // A later open must not inherit this attempt's cancellation.
                openAttempt.job = null
            }
        }
    }

    /**
     * The verdict on a newly opened handle. A version-14 file opens without
     * Room's migration, so newer native migrations are applied to a valid
     * prefix ledger and the native history is then validated explicitly.
     */
    private fun admit(db: SupportSQLiteDatabase) {
        LocalSchemaMigrator.upgrade(db, SistrumLocalSchema.migrations, openAttempt::check)
        LocalSchemaMigrator.validate(db, SistrumLocalSchema.migrations)
        // Sync tracks can arrive after V006 ran; keep their display metadata
        // available to history even if the local file is never imported.
        ListeningTrackSnapshots.refreshForHistory(db)
        validatePragmas(db)
        runCatching { LegacySyncConversion.retryPendingArtwork(db, File(file.parentFile, "artwork")) }
        _status.value = StorageStatus.Ready
    }

    /**
     * Runs once, inside the helper's first open, before the framework creates
     * or touches the new database file. It is deliberately synchronous: Room
     * opens on a background thread and this is part of that open.
     */
    private fun prepareDatabase(attempt: StorageOpenAttempt) {
        attempt.check()
        StoragePaths.moveLegacyStorage(filesDir, development)
        StoragePaths.migrateLegacyRoomDatabase(legacyFile, file, legacyRename)
        StoragePaths.prepareDatabaseDirectory(file)
        attempt.check()
        val inspection = SistrumDatabaseIdentity.inspect(file)
        when (inspection.kind) {
            SistrumDatabaseIdentity.Kind.Foreign -> {
                throw SchemaHistoryException(
                    "This is not a Sistrum native database; desktop import is not supported",
                )
            }

            SistrumDatabaseIdentity.Kind.Unreadable -> {
                throw inspection.failure
                    ?: SchemaHistoryException("The database file cannot be read")
            }

            SistrumDatabaseIdentity.Kind.New -> {
                Unit
            }

            SistrumDatabaseIdentity.Kind.Native,
            SistrumDatabaseIdentity.Kind.LegacyAndroid,
            -> {
                if (inspection.userVersion < 2) {
                    throw SchemaHistoryException(
                        "Native schema migration from version ${inspection.userVersion} is not available; the database was not changed",
                    )
                }
                if (inspection.userVersion > SistrumDatabaseIdentity.CurrentRoomSchemaVersion) {
                    throw SchemaHistoryException(
                        "Database schema version ${inspection.userVersion} is newer than this app supports; the database was not changed",
                    )
                }
                validateExistingNativeLedger(file, inspection)
            }
        }
        attempt.check()
    }

    /**
     * Reject a damaged native ledger before Room gets a chance to run a schema
     * migration on an existing file. A valid shorter prefix is allowed: the
     * native migrator applies its remaining versions after Room opens.
     */
    private fun validateExistingNativeLedger(
        file: File,
        inspection: SistrumDatabaseIdentity.Inspection,
    ) {
        if (inspection.kind != SistrumDatabaseIdentity.Kind.Native &&
            inspection.kind != SistrumDatabaseIdentity.Kind.LegacyAndroid
        ) {
            return
        }
        val database =
            android.database.sqlite.SQLiteDatabase.openDatabase(
                file.path,
                null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY,
                SistrumDatabaseIdentity.NoDeleteOnCorruption,
            )
        try {
            val hasLedger =
                database
                    .rawQuery(
                        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'schema_migrations' LIMIT 1",
                        null,
                    ).use { it.moveToFirst() }
            if (!hasLedger) return
            val applied =
                database.rawQuery("SELECT version FROM schema_migrations ORDER BY version", null).use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
                }
            val migrations = SistrumLocalSchema.migrations
            val expected = migrations.take(applied.size).map { it.version }
            if (applied != expected) {
                throw SchemaHistoryException("Unsupported or inconsistent native schema history")
            }
        } finally {
            database.close()
        }
    }

    override fun close() {
        runCatching { databaseInstance.close() }
        _status.value = StorageStatus.Loading
    }

    private fun validatePragmas(db: SupportSQLiteDatabase) {
        val busy = intPragma(db, "PRAGMA busy_timeout")
        if (busy != 5000) throw SchemaHistoryException("Busy timeout is $busy ms, expected 5000")
        if (intPragma(db, "PRAGMA foreign_keys") != 1) {
            throw SchemaHistoryException("Foreign keys are not enabled")
        }
        val journal = textPragma(db, "PRAGMA journal_mode")
        if (!journal.equals("wal", ignoreCase = true)) {
            throw SchemaHistoryException("Database journal mode is $journal, expected WAL")
        }
        if (intPragma(db, "PRAGMA synchronous") != 1) {
            throw SchemaHistoryException("Synchronous mode is not NORMAL")
        }
        if (intPragma(db, "PRAGMA application_id") != SistrumDatabaseIdentity.ApplicationId) {
            throw SchemaHistoryException("Native database identity was not adopted")
        }
        val version = intPragma(db, "PRAGMA user_version")
        if (version != SistrumDatabaseIdentity.CurrentRoomSchemaVersion) {
            throw SchemaHistoryException("Unexpected database schema version $version")
        }
    }

    private fun intPragma(
        db: SupportSQLiteDatabase,
        sql: String,
    ): Int = db.query(sql).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else -1 }

    private fun textPragma(
        db: SupportSQLiteDatabase,
        sql: String,
    ): String = db.query(sql).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else "" }
}

private fun Throwable.storageMessage(): String {
    val detail = message?.takeIf { it.isNotBlank() } ?: this::class.java.simpleName
    return "Storage could not open: $detail"
}
