package com.amwolfstein.sistrum.library.storage

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.driver.SupportSQLiteConnection
import androidx.sqlite.execSQL

internal class SchemaHistoryException(
    message: String,
) : IllegalStateException(message)

/**
 * Applies native migrations in one SQLite transaction and records exactly one
 * `schema_migrations` row per version. The same engine runs inside Room's
 * version-13 upgrade, in Room's `onCreate` callback and in host tests.
 *
 * Room 2.8 drives migrations through `SQLiteConnection`; the
 * `SupportSQLiteDatabase` overload wraps it for the legacy callback path.
 */
internal object LocalSchemaMigrator {
    fun validatePlan(migrations: List<LocalMigration>) {
        if (migrations.isEmpty()) throw SchemaHistoryException("Migrations must not be empty")
        val versions = migrations.map { it.version }
        if (versions != (1..migrations.size).toList()) {
            throw SchemaHistoryException("Migrations must be consecutive and start at version 1")
        }
        if (migrations.map { it.name }.any { it.isBlank() }) {
            throw SchemaHistoryException("Every migration needs a name")
        }
    }

    fun appliedVersions(connection: SQLiteConnection): List<Int> {
        if (!tableExists(connection, "schema_migrations")) return emptyList()
        return connection.prepare("SELECT version FROM schema_migrations ORDER BY version").useStatement { statement ->
            buildList { while (statement.step()) add(statement.getInt(0)) }
        }
    }

    fun appliedVersions(db: SupportSQLiteDatabase): List<Int> = appliedVersions(SupportSQLiteConnection(db))

    /**
     * Checks that an already-open database carries the complete native
     * history. A version-14 Room file opens without running Migration13To14,
     * so the production open path calls this after Room is open; a removed,
     * gapped or future ledger must stop startup instead of reaching Ready.
     */
    fun validate(
        connection: SQLiteConnection,
        migrations: List<LocalMigration> = SistrumLocalSchema.migrations,
    ) {
        validatePlan(migrations)
        val applied = appliedVersions(connection)
        if (applied != migrations.take(applied.size).map { it.version }) {
            throw SchemaHistoryException("Unsupported or inconsistent native schema history")
        }
        if (applied.size != migrations.size) {
            throw SchemaHistoryException("Native schema history is incomplete")
        }
    }

    fun validate(
        db: SupportSQLiteDatabase,
        migrations: List<LocalMigration> = SistrumLocalSchema.migrations,
    ) = validate(SupportSQLiteConnection(db), migrations)

    /**
     * The desktop `SQLiteMigrations.apply` runs every newer native migration
     * when a store opens. Room's version stays 14, so an already-open file
     * whose ledger is an exact prefix of at least V001-V002 (the history every
     * shipped Android version-14 file carries) receives the later migrations
     * here, in one transaction. A removed, gapped, future or missing ledger is
     * left untouched for [validate] to reject.
     */
    fun upgrade(
        db: SupportSQLiteDatabase,
        migrations: List<LocalMigration> = SistrumLocalSchema.migrations,
        checkCancelled: () -> Unit = {},
    ) {
        validatePlan(migrations)
        val applied = appliedVersions(db)
        if (applied.size < 2 || applied.size >= migrations.size) return
        if (applied != migrations.take(applied.size).map { it.version }) return
        apply(db, migrations, checkCancelled = checkCancelled)
    }

    /**
     * Same check for Room's pooled connection API (the transaction wrapper
     * Room hands to `useWriterConnection` is a [androidx.room.PooledConnection],
     * not a raw `SQLiteConnection`).
     */
    suspend fun validate(
        connection: androidx.room.PooledConnection,
        migrations: List<LocalMigration> = SistrumLocalSchema.migrations,
    ) {
        validatePlan(migrations)
        val applied =
            connection.usePrepared("SELECT version FROM schema_migrations ORDER BY version") { statement ->
                buildList { while (statement.step()) add(statement.getInt(0)) }
            }
        if (applied != migrations.take(applied.size).map { it.version }) {
            throw SchemaHistoryException("Unsupported or inconsistent native schema history")
        }
        if (applied.size != migrations.size) {
            throw SchemaHistoryException("Native schema history is incomplete")
        }
    }

    /**
     * @param ownsTransaction `null` detects the caller's transaction. A Room
     * migration or `onCreate` callback supplies its own transaction; host tests
     * run this method directly and get an explicit `BEGIN IMMEDIATE`.
     */
    fun apply(
        connection: SQLiteConnection,
        migrations: List<LocalMigration> = SistrumLocalSchema.migrations,
        ownsTransaction: Boolean? = null,
        checkCancelled: () -> Unit = {},
        checkBeforeCommit: () -> Unit = checkCancelled,
    ) {
        validatePlan(migrations)
        val applied = appliedVersions(connection)
        if (applied != migrations.take(applied.size).map { it.version }) {
            throw SchemaHistoryException("Unsupported or inconsistent native schema history")
        }
        val pending = migrations.drop(applied.size)
        if (pending.isEmpty()) {
            checkCancelled()
            return
        }

        val ownTransaction = ownsTransaction ?: !connection.inTransaction()
        if (ownTransaction) connection.execSQL("BEGIN IMMEDIATE")
        try {
            for (migration in pending) {
                checkCancelled()
                for (statement in migration.statements) connection.execSQL(statement)
                connection.prepare("INSERT INTO schema_migrations (version, name) VALUES (?, ?)").useStatement { statement ->
                    statement.bindLong(1, migration.version.toLong())
                    statement.bindText(2, migration.name)
                    statement.step()
                }
            }
            connection.prepare("PRAGMA foreign_key_check").useStatement { statement ->
                if (statement.step()) throw SchemaHistoryException("Foreign key validation failed")
            }
            // The last statement this callback controls before Room commits.
            checkBeforeCommit()
            if (ownTransaction) connection.execSQL("COMMIT")
        } catch (failure: Throwable) {
            if (ownTransaction) runCatching { connection.execSQL("ROLLBACK") }
            throw failure
        }
    }

    fun apply(
        db: SupportSQLiteDatabase,
        migrations: List<LocalMigration> = SistrumLocalSchema.migrations,
        ownsTransaction: Boolean? = null,
        checkCancelled: () -> Unit = {},
        checkBeforeCommit: () -> Unit = checkCancelled,
    ) = apply(SupportSQLiteConnection(db), migrations, ownsTransaction, checkCancelled, checkBeforeCommit)

    fun tableExists(
        connection: SQLiteConnection,
        name: String,
    ): Boolean =
        connection.prepare("SELECT 1 FROM sqlite_master WHERE type IN ('table','view') AND name = ? LIMIT 1").useStatement { statement ->
            statement.bindText(1, name)
            statement.step()
        }

    fun tableExists(
        db: SupportSQLiteDatabase,
        name: String,
    ): Boolean = tableExists(SupportSQLiteConnection(db), name)

    private inline fun <T> SQLiteStatement.useStatement(block: (SQLiteStatement) -> T): T =
        try {
            block(this)
        } finally {
            close()
        }
}
