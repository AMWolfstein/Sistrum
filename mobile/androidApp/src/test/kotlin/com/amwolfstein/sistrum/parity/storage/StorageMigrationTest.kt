package com.amwolfstein.sistrum.parity.storage

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.LocalMigration
import com.amwolfstein.sistrum.library.storage.LocalSchemaMigrator
import com.amwolfstein.sistrum.library.storage.SchemaHistoryException
import com.amwolfstein.sistrum.library.storage.SistrumDatabase
import com.amwolfstein.sistrum.library.storage.SistrumDatabaseIdentity
import com.amwolfstein.sistrum.library.storage.SistrumLocalSchema
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.library.storage.StoragePaths
import com.amwolfstein.sistrum.library.storage.StorageStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class StorageMigrationTest {
    private lateinit var root: File

    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-storage-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun storage(): SistrumStorage =
        SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)

    private fun open(storage: SistrumStorage) {
        runBlocking { storage.start() }
    }

    private fun <T> db(
        storage: SistrumStorage,
        block: (android.database.sqlite.SQLiteDatabase) -> T,
    ): T = dbAt(root, block)

    private fun <T> dbAt(
        folder: File,
        block: (android.database.sqlite.SQLiteDatabase) -> T,
    ): T =
        runBlocking(Dispatchers.IO) {
            val file = StoragePaths.databaseFile(folder, development = false)
            val raw =
                android.database.sqlite.SQLiteDatabase.openDatabase(
                    file.path,
                    null,
                    android.database.sqlite.SQLiteDatabase.OPEN_READWRITE,
                )
            try {
                raw.execSQL("PRAGMA foreign_keys = ON")
                block(raw)
            } finally {
                raw.close()
            }
        }

    private fun repository(storage: SistrumStorage) = LocalLibraryRepository(storage.database)

    @Test
    fun D_DB_01_single_app_scoped_database_instance() {
        val storage = storage()
        val file = StoragePaths.databaseFile(root, development = false)
        // The instance is obtainable synchronously and without I/O.
        assertSame(storage.database, storage.database)
        assertFalse("constructing storage must not create the database file", file.exists())
        open(storage)
        assertEquals(StorageStatus.Ready, storage.status.value)
        assertSame(storage.database, storage.database)
        assertTrue(file.exists())
        val sources = mainSourceFiles().filter { it.readText().contains("Room.databaseBuilder") }
        assertEquals(listOf("SistrumDatabase.kt"), sources.map(File::getName).distinct())
        storage.close()
    }

    @Test
    fun D_DB_02_required_pragmas() {
        val storage = storage()
        open(storage)
        val pragmas = writerPragmas(storage)
        assertEquals(5000, pragmas[0])
        assertEquals(1, pragmas[1])
        assertEquals("wal", (pragmas[2] as String).lowercase())
        assertEquals(1, pragmas[3])
        assertEquals(SistrumDatabaseIdentity.ApplicationId, pragmas[4])
        assertEquals(16, pragmas[5])
        storage.close()
    }

    @Test
    fun D_DB_03_unmarked_database_is_rejected_without_changes() {
        val ledger = supportDatabase(File(root, "ledger.db"))
        LocalSchemaMigrator.apply(ledger, SistrumLocalSchema.migrations)
        ledger.execSQL("INSERT INTO schema_migrations (version, name) VALUES (11, 'future')")
        try {
            LocalSchemaMigrator.apply(ledger, SistrumLocalSchema.migrations)
            fail("A future ledger version must be rejected")
        } catch (_: SchemaHistoryException) {
        }
        ledger.execSQL("DELETE FROM schema_migrations WHERE version = 1")
        try {
            LocalSchemaMigrator.apply(ledger, SistrumLocalSchema.migrations)
            fail("A gapped ledger must be rejected")
        } catch (_: SchemaHistoryException) {
        }
        ledger.close()

        val file = StoragePaths.databaseFile(root, development = false)
        createUnmarkedDatabase(
            file,
            "CREATE TABLE tracks (id TEXT PRIMARY KEY); INSERT INTO tracks VALUES ('keep');",
        )
        val before = file.readBytes()
        val storage = storage()
        open(storage)
        assertTrue(storage.status.value is StorageStatus.Failed)
        assertTrue(file.readBytes().contentEquals(before))
        val database = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            assertEquals(0, database.intPragma("application_id"))
            assertEquals(1, database.count("tracks"))
        } finally {
            database.close()
        }
    }

    @Test
    fun D_DB_04_legacy_room_file_moves_to_the_product_directory() {
        val legacy = RuntimeEnvironment.getApplication().getDatabasePath(StoragePaths.LegacyRoomDatabaseName)
        LegacyWalFixture.create(legacy)
        val storage = storage()
        open(storage)
        assertEquals(StorageStatus.Ready, storage.status.value)
        assertTrue(!legacy.exists())
        assertTrue(StoragePaths.databaseFile(root, development = false).exists())
        db(storage) { database ->
            assertEquals(4, database.count("tracks"))
            assertEquals(0, database.count("sqlite_master WHERE name = 'sync_tracks'"))
            assertEquals(1, database.count("app_settings"))
        }
        storage.close()
        for (suffix in listOf("", "-wal", "-shm", "-journal")) File(legacy.path + suffix).delete()
    }

    @Test
    fun D_DB_06_existing_product_database_wins_over_a_legacy_file() {
        val legacy = RuntimeEnvironment.getApplication().getDatabasePath(StoragePaths.LegacyRoomDatabaseName)
        Version13Database.create(legacy)
        val product = StoragePaths.databaseFile(root, development = false)
        product.parentFile?.mkdirs()
        product.writeText("already here")
        val storage = storage()
        open(storage)
        assertTrue(storage.status.value is StorageStatus.Failed)
        assertEquals("already here", product.readText())
        assertTrue(legacy.exists())
        storage.close()
        legacy.delete()
    }

    @Test
    fun D_DB_07_corrupt_file_is_not_reset_and_can_be_repaired() {
        val file = StoragePaths.databaseFile(root, development = false)
        file.parentFile?.mkdirs()
        val bytes = "This is not SQLite".toByteArray()
        file.writeBytes(bytes)
        val storage = storage()
        open(storage)
        assertTrue(storage.status.value is StorageStatus.Failed)
        assertTrue(file.readBytes().contentEquals(bytes))

        file.delete()
        open(storage)
        assertEquals(StorageStatus.Ready, storage.status.value)
        db(storage) { database ->
            assertEquals(
                listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10),
                database.query("SELECT version FROM schema_migrations ORDER BY version").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
                },
            )
        }
        storage.close()
    }

    @Test
    fun D_DB_07_damaged_page_after_header_probe_is_not_deleted() {
        val folder = File(root, "corrupt-page").apply { mkdirs() }
        val file = StoragePaths.databaseFile(folder, development = false)
        val storage = SistrumStorage(RuntimeEnvironment.getApplication(), folder, development = false, ioDispatcher = Dispatchers.IO)
        open(storage)
        runBlocking(Dispatchers.IO) {
            storage.database.localLibraryDao().upsertArtist("a", "A", "A", "a", "x")
        }
        storage.close()
        var pageSize = 0
        var rootPage = 0L
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
            database.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).close()
            pageSize =
                database.rawQuery("PRAGMA page_size", null).use {
                    it.moveToFirst()
                    it.getInt(0)
                }
            rootPage =
                database.rawQuery("SELECT rootpage FROM sqlite_master WHERE name = 'room_master_table'", null).use {
                    it.moveToFirst()
                    it.getLong(0)
                }
        }
        corruptPage(file, rootPage, pageSize)
        val before = file.readBytes()
        val reopened = SistrumStorage(RuntimeEnvironment.getApplication(), folder, development = false, ioDispatcher = Dispatchers.IO)
        open(reopened)
        assertTrue(reopened.status.value is StorageStatus.Failed)
        assertTrue("the corrupt library must survive", file.exists())
        assertTrue("the corrupt library must survive byte-for-byte", file.readBytes().contentEquals(before))
        reopened.close()
    }

    @Test
    fun D_DB_07_open_helper_corruption_callback_rethrows_without_deleting() {
        val file = File(root, "callback-corrupt.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).close()
        val helper =
            androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
                androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration
                    .builder(RuntimeEnvironment.getApplication())
                    .name(file.absolutePath)
                    .callback(
                        object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(1) {
                            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit

                            override fun onUpgrade(
                                db: androidx.sqlite.db.SupportSQLiteDatabase,
                                oldVersion: Int,
                                newVersion: Int,
                            ) = Unit
                        },
                    ).build(),
            )
        val database = helper.writableDatabase
        val callback =
            com.amwolfstein.sistrum.library.storage.NoDeleteCallback(
                object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit

                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                },
            )
        assertThrows(android.database.sqlite.SQLiteDatabaseCorruptException::class.java) {
            callback.onCorruption(database)
        }
        assertTrue("the production corruption callback must not delete the file", file.exists())
        helper.close()
        val syncSource = mainSourceFiles().first { it.name == "SistrumDatabase.kt" }.readText()
        assertTrue("the production builder must install the non-deleting helper factory", syncSource.contains("openHelperFactory("))
    }

    @Test
    fun D_DB_08_future_gapped_and_disordered_history_is_rejected() {
        assertRejected(listOf(LocalMigration(1, "one", listOf("SELECT 1")))) // valid single
        try {
            LocalSchemaMigrator.validatePlan(listOf(LocalMigration(1, "one", emptyList()), LocalMigration(3, "gap", emptyList())))
            fail("A gap must be rejected")
        } catch (_: SchemaHistoryException) {
        }
        try {
            LocalSchemaMigrator.validatePlan(listOf(LocalMigration(2, "two", emptyList()), LocalMigration(1, "one", emptyList())))
            fail("Out-of-order migrations must be rejected")
        } catch (_: SchemaHistoryException) {
        }

        val ledger = supportDatabase(File(root, "ledger.db"))
        LocalSchemaMigrator.apply(ledger, SistrumLocalSchema.migrations)
        ledger.execSQL("INSERT INTO schema_migrations (version, name) VALUES (11, 'future')")
        try {
            LocalSchemaMigrator.apply(ledger, SistrumLocalSchema.migrations)
            fail("A future ledger version must be rejected")
        } catch (_: SchemaHistoryException) {
        }
        ledger.execSQL("DELETE FROM schema_migrations WHERE version = 1")
        try {
            LocalSchemaMigrator.apply(ledger, SistrumLocalSchema.migrations)
            fail("A gapped ledger must be rejected")
        } catch (_: SchemaHistoryException) {
        }
        ledger.close()

        val file = StoragePaths.databaseFile(root, development = false)
        createUnmarkedDatabase(
            file,
            """
            CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, name TEXT NOT NULL, applied_at TEXT NOT NULL DEFAULT '');
            INSERT INTO schema_migrations (version, name) VALUES (1, 'one'), (9, 'future');
            PRAGMA application_id = ${SistrumDatabaseIdentity.ApplicationId};
            PRAGMA user_version = 14;
            """.trimIndent(),
        )
        val storage = storage()
        open(storage)
        assertTrue(storage.status.value is StorageStatus.Failed)
        // A future ledger is not repaired by deleting the database.
        val database = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            assertEquals(2, database.count("schema_migrations"))
        } finally {
            database.close()
        }
    }

    private fun assertRejected(migrations: List<LocalMigration>) {
        LocalSchemaMigrator.validatePlan(migrations)
    }

    @Test
    fun D_DB_08_bad_native_ledger_on_a_complete_v14_file_never_reaches_ready() {
        for ((label, statement) in listOf(
            "removed" to "DELETE FROM schema_migrations WHERE version = 2",
            "gapped" to "DELETE FROM schema_migrations WHERE version = 1",
            "future" to "INSERT INTO schema_migrations (version, name) VALUES (11, 'future')",
        )) {
            val folder = File(root, "ledger-$label").apply { mkdirs() }
            val storage = SistrumStorage(RuntimeEnvironment.getApplication(), folder, development = false, ioDispatcher = Dispatchers.IO)
            open(storage)
            assertEquals(StorageStatus.Ready, storage.status.value)
            storage.close()
            val file = StoragePaths.databaseFile(folder, development = false)
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                database.execSQL("PRAGMA foreign_keys = ON")
                database.execSQL(statement)
            }
            val reopened = SistrumStorage(RuntimeEnvironment.getApplication(), folder, development = false, ioDispatcher = Dispatchers.IO)
            open(reopened)
            assertTrue("$label ledger must fail startup", reopened.status.value is StorageStatus.Failed)
            assertTrue(
                "$label: no caller may receive a rejected database",
                runCatching { reopened.database.openHelper.writableDatabase }.isFailure,
            )
            val direct = SistrumStorage(RuntimeEnvironment.getApplication(), folder, development = false, ioDispatcher = Dispatchers.IO)
            assertTrue(
                "$label: a query before start() is refused too",
                runCatching { direct.database.openHelper.writableDatabase }.isFailure,
            )
            assertTrue(direct.status.value is StorageStatus.Failed)
            direct.close()
            assertSame("the same one instance is retried", reopened.database, reopened.database)
            reopened.close()
        }
    }

    @Test
    fun D_DB_07_retry_after_a_rejected_open_checks_the_file_identity_again() {
        val folder = File(root, "replaced").apply { mkdirs() }
        val first = SistrumStorage(RuntimeEnvironment.getApplication(), folder, development = false, ioDispatcher = Dispatchers.IO)
        open(first)
        first.close()
        val file = StoragePaths.databaseFile(folder, development = false)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("DELETE FROM schema_migrations WHERE version = 2")
        }
        val storage = SistrumStorage(RuntimeEnvironment.getApplication(), folder, development = false, ioDispatcher = Dispatchers.IO)
        open(storage)
        assertTrue(storage.status.value is StorageStatus.Failed)

        // Replaced during repair with somebody else's database.
        SQLiteDatabase.deleteDatabase(file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { it.execSQL("CREATE TABLE somebody_else (id INTEGER)") }
        open(storage)
        assertTrue("${storage.status.value}", storage.status.value is StorageStatus.Failed)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
            assertEquals(0, database.intPragma("application_id"))
            assertEquals(0, database.intPragma("user_version"))
            assertEquals(0, database.count("sqlite_master WHERE name IN ('schema_migrations', 'sync_tracks')"))
        }
        storage.close()
    }

    @Test
    fun D_DB_08_android_metadata_only_v0_file_is_retryable() {
        val file = StoragePaths.databaseFile(root, development = false)
        file.parentFile?.mkdirs()
        // Opening through Android's framework creates android_metadata before
        // Room's onCreate; a process death here leaves exactly this file.
        SQLiteDatabase.openOrCreateDatabase(file, null).close()
        val storage = storage()
        open(storage)
        assertEquals(StorageStatus.Ready, storage.status.value)
        db(storage) { database ->
            assertEquals(
                listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10),
                database.query("SELECT version FROM schema_migrations ORDER BY version").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
                },
            )
        }
        storage.close()
    }

    @Test
    fun D_DB_11_D_TST_26_cancelling_during_the_real_migration_then_retrying_keeps_the_v13_rows() {
        val folder = File(root, "cancelled-open").apply { mkdirs() }
        val file = StoragePaths.databaseFile(folder, development = false)
        Version13Database.create(file)
        val attempt =
            com.amwolfstein.sistrum.library.storage
                .StorageOpenAttempt()
        // Versions 13 and 14 share one Room hash, so plant a stale one: only
        // Room's own post-migration identity update replaces it.
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
            database.execSQL("UPDATE room_master_table SET identity_hash = 'stale'")
        }
        var hashAtCancel: String? = null
        attempt.beforeCommit = { database ->
            attempt.beforeCommit = null
            // Room has already validated and recorded the new schema here.
            hashAtCancel =
                database.query("SELECT identity_hash FROM room_master_table").use {
                    it.moveToFirst()
                    it.getString(0)
                }
            attempt.job?.cancel()
        }
        val storage =
            SistrumStorage(
                RuntimeEnvironment.getApplication(),
                folder,
                development = false,
                ioDispatcher = Dispatchers.IO,
                openAttempt = attempt,
            )
        val bootstrap =
            com.amwolfstein.sistrum.library.storage
                .LibraryBootstrap(storage)
        runBlocking { bootstrap.start().join() }
        assertTrue("cancel must be injected after Room's work", hashAtCancel != null && hashAtCancel != "stale")
        val failed = bootstrap.status.value
        assertTrue(
            "cancelled attempt must publish a terminal state: $failed",
            failed is com.amwolfstein.sistrum.library.storage.BootstrapStatus.Failed,
        )
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
            assertEquals(13, database.intPragma("user_version"))
            assertEquals(0, database.intPragma("application_id"))
            assertEquals(
                0,
                database.query("SELECT count(*) FROM sqlite_master WHERE name = 'schema_migrations'").use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
            assertEquals(2, database.count("sync_tracks"))
        }
        // Retry on the same owner finishes the upgrade and keeps the rows.
        runBlocking { bootstrap.retry().join() }
        assertEquals(com.amwolfstein.sistrum.library.storage.BootstrapStatus.Ready, bootstrap.status.value)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
            assertEquals(16, database.intPragma("user_version"))
            assertEquals(
                listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10),
                database.query("SELECT version FROM schema_migrations ORDER BY version").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
                },
            )
            assertEquals(2, database.count("tracks"))
            assertEquals(0, database.count("sqlite_master WHERE name = 'sync_tracks'"))
        }
        bootstrap.close()
        storage.close()
    }

    @Test
    fun D_DB_09_pending_migrations_commit_together_with_one_row_per_version() {
        val atomic = supportDatabase(File(root, "atomic.db"))
        val migrations =
            listOf(
                LocalMigration(
                    1,
                    "parent",
                    listOf(
                        "CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, name TEXT NOT NULL, applied_at TEXT NOT NULL DEFAULT '')",
                        "CREATE TABLE parent (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)",
                    ),
                ),
                LocalMigration(
                    2,
                    "child",
                    listOf("CREATE TABLE child (id INTEGER PRIMARY KEY, parent_id INTEGER NOT NULL REFERENCES parent(id))"),
                ),
            )
        LocalSchemaMigrator.apply(atomic, migrations)
        assertEquals(
            listOf(1, 2),
            atomic.query("SELECT version FROM schema_migrations ORDER BY version").use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
            },
        )
        // A later broken migration does not disturb the committed versions.
        try {
            LocalSchemaMigrator.apply(
                atomic,
                migrations + LocalMigration(3, "broken", listOf("CREATE TABLE partial (id INTEGER)", "INVALID SQL")),
            )
            fail("The broken migration must roll back")
        } catch (_: Throwable) {
        }
        assertEquals(
            listOf(1, 2),
            atomic.query("SELECT version FROM schema_migrations ORDER BY version").use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
            },
        )
        assertEquals(0, atomic.count("sqlite_schema WHERE name = 'partial'"))
        atomic.close()

        val upgrade = StoragePaths.databaseFile(root, development = false)
        Version13Database.create(upgrade)
        val storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
        open(storage)
        assertEquals(StorageStatus.Ready, storage.status.value)
        db(storage) { database ->
            assertEquals(16, database.intPragma("user_version"))
            assertEquals(SistrumDatabaseIdentity.ApplicationId, database.intPragma("application_id"))
            assertEquals(
                listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10),
                database.query("SELECT version FROM schema_migrations ORDER BY version").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
                },
            )
            assertEquals(
                2,
                database.query("SELECT count(*) FROM tracks").use { cursor ->
                    cursor.moveToFirst()
                    cursor.getInt(0)
                },
            )
            assertEquals(
                3,
                database.query("SELECT count(*) FROM playlists").use { cursor ->
                    cursor.moveToFirst()
                    cursor.getInt(0)
                },
            )
            assertEquals(
                1,
                database.query("SELECT count(*) FROM listening_sessions").use { cursor ->
                    cursor.moveToFirst()
                    cursor.getInt(0)
                },
            )
            assertEquals(
                0,
                database.query("SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name LIKE 'sync_%'").use { cursor ->
                    cursor.moveToFirst()
                    cursor.getInt(0)
                },
            )
            assertEquals(
                1,
                database.query("SELECT count(*) FROM app_settings").use { cursor ->
                    cursor.moveToFirst()
                    cursor.getInt(0)
                },
            )
        }
        storage.close()

        // Re-opening an upgraded file is idempotent.
        val reopened = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
        open(reopened)
        assertEquals(StorageStatus.Ready, reopened.status.value)
        reopened.close()
    }

    @Test
    fun D_DB_10_failed_first_migration_leaves_database_unclaimed() {
        val file = File(root, "first.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            var failed = false
            try {
                val engine = LocalSchemaMigrator
                val migration = LocalMigration(1, "broken", listOf("INVALID SQL"))
                // execute the same transaction discipline through a SupportSQLiteDatabase
                val support =
                    androidx.sqlite.db.framework
                        .FrameworkSQLiteOpenHelperFactory()
                val helper =
                    support.create(
                        androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration
                            .builder(RuntimeEnvironment.getApplication())
                            .name(file.absolutePath)
                            .callback(
                                object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(1) {
                                    override fun onCreate(db: SupportSQLiteDatabase) = Unit

                                    override fun onUpgrade(
                                        db: SupportSQLiteDatabase,
                                        oldVersion: Int,
                                        newVersion: Int,
                                    ) = Unit
                                },
                            ).build(),
                    )
                val opened = helper.writableDatabase
                try {
                    engine.apply(opened, listOf(migration))
                    fail("The broken migration must throw")
                } catch (_: Throwable) {
                    failed = true
                }
                assertEquals(0, opened.intPragma("application_id"))
                assertEquals(
                    0,
                    opened.query("SELECT count(*) FROM sqlite_schema WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'").use {
                        it.moveToFirst()
                        it.getInt(0)
                    },
                )
                engine.apply(opened, SistrumLocalSchema.migrations)
                assertEquals(
                    listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10),
                    opened.query("SELECT version FROM schema_migrations ORDER BY version").use { cursor ->
                        buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
                    },
                )
                helper.close()
            } finally {
                assertTrue(failed)
            }
        }
    }

    @Test
    fun D_DB_11_cancellation_before_commit_rolls_back() {
        val file = File(root, "cancel.db")
        val helper =
            androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
                androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration
                    .builder(RuntimeEnvironment.getApplication())
                    .name(file.absolutePath)
                    .callback(
                        object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(1) {
                            override fun onCreate(db: SupportSQLiteDatabase) = Unit

                            override fun onUpgrade(
                                db: SupportSQLiteDatabase,
                                oldVersion: Int,
                                newVersion: Int,
                            ) = Unit
                        },
                    ).build(),
            )
        val database = helper.writableDatabase
        var calls = 0
        try {
            LocalSchemaMigrator.apply(
                database,
                SistrumLocalSchema.migrations,
                checkCancelled = {
                    calls++
                    if (calls == 2) throw kotlinx.coroutines.CancellationException("cancelled")
                },
            )
            fail("Cancellation must stop the migration")
        } catch (_: kotlinx.coroutines.CancellationException) {
        }
        assertEquals(
            0,
            database.query("SELECT count(*) FROM sqlite_schema WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'").use {
                it.moveToFirst()
                it.getInt(0)
            },
        )
        // A later attempt starts from a clean file.
        LocalSchemaMigrator.apply(database, SistrumLocalSchema.migrations)
        assertEquals(
            listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10),
            database.query("SELECT version FROM schema_migrations ORDER BY version").use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
            },
        )
        helper.close()
    }

    @Test
    fun D_DB_12_v001_v002_tables_and_columns_exist() {
        withDatabase { database ->
            val expected =
                mapOf(
                    "schema_migrations" to listOf("version", "name", "applied_at"),
                    "artists" to listOf("id", "name", "sort_name", "normalization_key", "artwork_key_manual", "created_at", "updated_at"),
                    "albums" to listOf("id", "title", "sort_title", "normalization_key", "release_date", "artwork_key"),
                    "genres" to listOf("id", "name", "normalization_key"),
                    "composers" to listOf("id", "name", "normalization_key"),
                    "tracks" to listOf("id", "path", "title", "sort_title", "album_id", "is_favorite", "file_size", "mtime"),
                    "watched_folders" to listOf("id", "path", "bookmark_data", "created_at"),
                    "track_artists" to listOf("track_id", "artist_id", "position"),
                    "track_album_artists" to listOf("track_id", "artist_id", "position"),
                    "track_genres" to listOf("track_id", "genre_id", "position"),
                    "track_composers" to listOf("track_id", "composer_id", "position"),
                    "album_artists" to listOf("album_id", "artist_id", "position"),
                    "lyrics" to listOf("track_id", "meta_content"),
                    "app_settings" to
                        listOf(
                            "id",
                            "library_sync_interval",
                            "artist_delimiters",
                            "album_artist_delimiters",
                            "genre_delimiters",
                            "composer_delimiters",
                        ),
                    "library_sync_state" to listOf("id", "delimiters_signature", "metadata_schema_version"),
                )
            for ((table, columns) in expected) {
                val actual =
                    database.query("PRAGMA table_info($table)").use { cursor ->
                        buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
                    }
                assertTrue("$table columns: $actual", actual.containsAll(columns))
            }
            // The ledger records the ten local migrations (V003 analysis through V010 lyrics plugins), one row each.
            assertEquals(
                10,
                database.query("SELECT count(*) FROM schema_migrations").use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
        }
    }

    @Test
    fun D_DB_13_library_import_scan_state_and_folder_identity() {
        val storage = storage()
        open(storage)
        val repository = repository(storage)
        runBlocking(Dispatchers.IO) {
            repository.addFolder(
                com.amwolfstein.sistrum.domain
                    .WatchedFolder("folder-1", "/Music"),
                byteArrayOf(1, 2, 3),
            )
            val folders = repository.folders()
            assertEquals(listOf("/Music"), folders.map { it.path })
        }
        db(storage) { database ->
            assertEquals(
                1,
                database.query("SELECT count(*) FROM watched_folders WHERE hex(bookmark_data) = '010203'").use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
            val trackColumns =
                database.query("PRAGMA table_info(tracks)").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
                }
            assertTrue(trackColumns.containsAll(listOf("path", "file_size", "mtime")))
            val syncColumns =
                database.query("PRAGMA table_info(library_sync_state)").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
                }
            assertTrue(syncColumns.contains("metadata_schema_version"))
        }
        storage.close()
    }

    @Test
    fun D_DB_01_sync_transaction_refreshes_room_observers() {
        val storage = storage()
        open(storage)
        runBlocking(Dispatchers.IO) {
            val repository =
                com.amwolfstein.sistrum.library.listening.LocalListeningRepository(
                    storage.database,
                    sourceDeviceId = { "phone" },
                )
            val subscribed = kotlinx.coroutines.CompletableDeferred<Unit>()
            val emissions =
                async {
                    repository.dailyTrackStats
                        .onEach { subscribed.complete(Unit) }
                        .take(2)
                        .toList()
                }
            // The first emission proves the collector is subscribed and has read the current snapshot.
            kotlinx.coroutines.withTimeout(5_000) { subscribed.await() }
            repository.recordSession(
                com.amwolfstein.sistrum.library.listening.ListeningSession(
                    "session",
                    "track",
                    1_700_000_000_000,
                    1_700_000_020_000,
                    10,
                    qualifiedPlay = true,
                ),
            )
            val seen = kotlinx.coroutines.withTimeout(5_000) { emissions.await() }
            assertEquals(1, seen.last().size)
        }
        storage.close()
    }

    @Test
    fun D_TST_26_provider_lyrics_survive_the_full_v12_to_v14_path() {
        val file = StoragePaths.databaseFile(root, development = false)
        Version13Database.create(file)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
            database.execSQL("DROP TABLE provider_lyrics")
            database
                .execSQL("CREATE TABLE provider_lyrics (trackId TEXT NOT NULL PRIMARY KEY, content TEXT NOT NULL, source TEXT NOT NULL)")
            database.execSQL("INSERT INTO provider_lyrics VALUES ('track-1', 'Old lyrics', 'lrclib-plain')")
            database.execSQL("PRAGMA user_version = 12")
        }
        val storage = storage()
        open(storage)
        assertEquals(StorageStatus.Ready, storage.status.value)
        db(storage) { database ->
            assertEquals(16, database.intPragma("user_version"))
            assertEquals(
                "Old lyrics",
                database.query("SELECT content FROM lyrics WHERE track_id = 'track-1'").use {
                    it.moveToFirst()
                    it.getString(0)
                },
            )
            assertEquals(
                listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10),
                database.query("SELECT version FROM schema_migrations ORDER BY version").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
                },
            )
        }
        storage.close()
    }

    @Test
    fun D_DB_20_v008_migration_keeps_provider_credit_with_a_newline() {
        val ledger = supportDatabase(File(root, "lyrics-credit.db"))
        LocalSchemaMigrator.apply(ledger, SistrumLocalSchema.migrations.take(7))
        ledger.execSQL(
            "INSERT INTO tracks (id,path,title,sort_title,mtime,created_at,updated_at) " +
                "VALUES ('track-1','/Music/One.flac','One','One',0,'now','now')",
        )
        ledger.execSQL(
            "CREATE TABLE provider_lyrics (trackId TEXT NOT NULL PRIMARY KEY, content TEXT NOT NULL, " +
                "source TEXT NOT NULL, format TEXT, credit TEXT)",
        )
        ledger.execSQL(
            "INSERT INTO provider_lyrics VALUES ('track-1','[00:01]old','lrclib-synced','LRC','a' || char(10) || 'b')",
        )
        LocalSchemaMigrator.apply(ledger, SistrumLocalSchema.migrations)
        ledger.query("SELECT credit, meta FROM lyrics WHERE track_id='track-1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("a\nb", cursor.getString(0))
            val meta = Json.parseToJsonElement(cursor.getString(1)).jsonObject
            assertEquals("a\nb", meta["credit"]?.jsonPrimitive?.content)
        }
        ledger.close()
    }

    @Test
    fun D_DB_02_one_connection_has_all_four_pragmas_and_reopen() {
        val storage = storage()
        open(storage)
        assertSingleConnectionWithPragmas(storage)
        runBlocking(Dispatchers.IO) {
            // A read and a write issued together both go through the one
            // connection; the framework pool has no second reader.
            val writer =
                async {
                    storage.database.localLibraryDao().upsertArtist(
                        id = "concurrent",
                        name = "C",
                        sortName = "C",
                        normalizationKey = "concurrent",
                        now = "2026-01-01",
                    )
                }
            val reader = async { storage.database.localLibraryDao().trackCount() }
            writer.await()
            assertEquals(0, reader.await())
        }
        assertSingleConnectionWithPragmas(storage)
        storage.close()

        // The same file reopened keeps the desktop settings on its one connection.
        val reopened =
            SistrumStorage(
                RuntimeEnvironment.getApplication(),
                root,
                development = false,
                ioDispatcher = Dispatchers.IO,
            )
        open(reopened)
        assertSingleConnectionWithPragmas(reopened)
        reopened.close()
    }

    private fun assertSingleConnectionWithPragmas(storage: SistrumStorage) {
        val support = supportDatabaseOf(storage)
        assertEquals(5000, pragmaInt(support, "PRAGMA busy_timeout"))
        assertEquals(1, pragmaInt(support, "PRAGMA foreign_keys"))
        assertEquals("wal", pragmaText(support, "PRAGMA journal_mode").lowercase())
        assertEquals(1, pragmaInt(support, "PRAGMA synchronous"))
        assertEquals(SistrumDatabaseIdentity.ApplicationId, pragmaInt(support, "PRAGMA application_id"))
        assertEquals(16, pragmaInt(support, "PRAGMA user_version"))
        // Room's passthrough pool wraps exactly this support database, and the
        // framework opened it with a one-connection pool.
        assertSame(support, roomSupportDatabase(storage))
        assertEquals(1, frameworkConnectionPoolSize(storage))
    }

    @Test
    fun D_DB_27_settings_single_row_defaults_and_ordered_json() {
        withDatabase { database ->
            assertEquals(
                1,
                database.query("SELECT count(*) FROM app_settings").use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
            assertEquals(
                "[\";\",\"\\\\\\\\\",\",\"]",
                database.query("SELECT artist_delimiters FROM app_settings WHERE id = 1").use { cursor ->
                    cursor.moveToFirst()
                    cursor.getString(0)
                },
            )
            try {
                database.execSQL("INSERT INTO app_settings (id) VALUES (2)")
                fail("The settings table must stay a single row")
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
            }
        }
        val storage = storage()
        open(storage)
        val settings = runBlocking(Dispatchers.IO) { repository(storage).settings() }
        assertEquals(LibrarySettings(), settings)
        storage.close()
    }

    @Test
    fun D_DB_28_invalid_settings_leave_the_previous_row() {
        val storage = storage()
        open(storage)
        val repository = repository(storage)
        runBlocking(Dispatchers.IO) {
            repository.saveSettings(LibrarySettings(interval = "manual", artists = listOf("|")))
            try {
                repository.saveSettings(LibrarySettings(interval = "every-minute"))
                fail("Invalid interval must be rejected")
            } catch (expected: LibraryException) {
                assertEquals(LibraryError.InvalidSettings, expected.error)
            }
            assertEquals("manual", repository.settings().interval)
            assertEquals(listOf("|"), repository.settings().artists)
            try {
                repository.saveSettings(LibrarySettings(interval = "manual", artists = listOf("123456")))
                fail("Too-long delimiter must be rejected")
            } catch (expected: LibraryException) {
                assertEquals(LibraryError.InvalidSettings, expected.error)
            }
            assertEquals(listOf("|"), repository.settings().artists)
        }
        storage.close()
    }

    @Test
    fun D_DB_29_settings_and_relationship_rebuild_are_one_transaction() {
        val storage = storage()
        open(storage)
        db(storage) { database ->
            database.execSQL(
                "INSERT INTO tracks (id,path,title,sort_title,raw_artist_names,raw_album_artist_names,raw_genre_names,raw_composer_names,mtime,created_at,updated_at) " +
                    "VALUES ('track-1','/music/one.flac','One','One','A;B','','','',0,'2026-01-01','2026-01-01')",
            )
            database.execSQL(
                "INSERT INTO artists (id,name,sort_name,normalization_key,created_at,updated_at) VALUES ('conflict-a','Conflicting','Conflicting','a','2026-01-01','2026-01-01')",
            )
        }
        val repository = repository(storage)
        runBlocking(Dispatchers.IO) {
            try {
                repository.saveSettings(LibrarySettings(interval = "manual", artists = listOf(";")))
                fail("The conflicting normalization key must roll the save back")
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
            }
            // The settings write and re-split both rolled back.
            assertEquals("1h", repository.settings().interval)
        }
        db(storage) { database ->
            assertEquals(
                0,
                database.query("SELECT count(*) FROM track_artists").use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
            assertEquals(
                1,
                database.query("SELECT count(*) FROM artists WHERE id = 'conflict-a'").use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
        }

        // Remove the injected conflict and prove a successful save rebuilds the junctions.
        db(storage) { database ->
            database.execSQL("DELETE FROM artists WHERE id = 'conflict-a'")
        }
        runBlocking(Dispatchers.IO) {
            repository.saveSettings(LibrarySettings(interval = "manual", artists = listOf(";")))
            val state = repository.state()
            assertEquals("manual", state.settings.interval)
            // The relationships are rebuilt in the settings transaction, but
            // the applied signature waits for the next scan so the service can
            // report a pending resync exactly like the desktop.
            assertEquals("", state.appliedSignature)
        }
        db(storage) { database ->
            assertEquals(
                2,
                database.query("SELECT count(*) FROM track_artists").use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
        }
        storage.close()
    }

    @Test
    fun D_DB_29_album_only_artist_is_upserted_before_album_credit() {
        val storage = storage()
        open(storage)
        db(storage) { database ->
            database.execSQL(
                "INSERT INTO albums (id,title,sort_title,normalization_key,created_at,updated_at) " +
                    "VALUES ('album-b','B Album','B Album','b album','2026-01-01','2026-01-01')",
            )
            database.execSQL(
                "INSERT INTO tracks (id,path,title,sort_title,album_id,raw_artist_names,raw_album_artist_names,mtime,created_at,updated_at) " +
                    "VALUES ('track-b','/music/b.flac','B Song','B Song','album-b','','B',0,'2026-01-01','2026-01-01')",
            )
        }
        val repository = repository(storage)
        runBlocking(Dispatchers.IO) {
            repository.saveSettings(LibrarySettings(interval = "manual"))
        }
        db(storage) { database ->
            val artists =
                database.query("SELECT name FROM artists ORDER BY name").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                }
            assertEquals(listOf("B"), artists)
            assertEquals(
                1,
                database.query("SELECT count(*) FROM album_artists WHERE artist_id = ?", arrayOf(repositoryArtistId("b"))).use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
        }
        storage.close()
    }

    @Test
    fun D_DB_29_album_regroups_when_the_first_credited_artist_changes() {
        val storage = storage()
        open(storage)
        db(storage) { database ->
            database.execSQL(
                "INSERT INTO albums (id,title,sort_title,normalization_key,created_at,updated_at) " +
                    "VALUES ('shared','Shared','Shared','shared','2026-01-01','2026-01-01')",
            )
            for ((id, name, path) in listOf(
                Triple("track-a", "A", "/music/a.flac"),
                Triple("track-b", "B", "/music/b.flac"),
            )) {
                database.execSQL(
                    "INSERT INTO tracks (id,path,title,sort_title,album_id,raw_artist_names,raw_album_artist_names,mtime,created_at,updated_at) " +
                        "VALUES ('$id','$path','Song','Song','shared','$name','',0,'2026-01-01','2026-01-01')",
                )
            }
        }
        val repository = repository(storage)
        runBlocking(Dispatchers.IO) { repository.saveSettings(LibrarySettings(interval = "manual")) }
        val expectedA = albumId("Shared", repositoryArtistId("a"))
        val expectedB = albumId("Shared", repositoryArtistId("b"))
        db(storage) { database ->
            val albumForA =
                database.query("SELECT album_id FROM tracks WHERE id = 'track-a'").use {
                    it.moveToFirst()
                    it.getString(0)
                }
            val albumForB =
                database.query("SELECT album_id FROM tracks WHERE id = 'track-b'").use {
                    it.moveToFirst()
                    it.getString(0)
                }
            assertEquals(expectedA, albumForA)
            assertEquals(expectedB, albumForB)
            assertEquals(
                0,
                database.query("SELECT count(*) FROM tracks WHERE album_id = 'shared'").use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
            assertEquals(
                0,
                database.query("SELECT count(*) FROM albums WHERE id = 'shared'").use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
            assertEquals(
                1,
                database
                    .query(
                        "SELECT count(*) FROM album_artists WHERE album_id = ? AND artist_id = ?",
                        arrayOf(expectedA, repositoryArtistId("a")),
                    ).use {
                        it.moveToFirst()
                        it.getInt(0)
                    },
            )
            assertEquals(
                1,
                database
                    .query(
                        "SELECT count(*) FROM album_artists WHERE album_id = ? AND artist_id = ?",
                        arrayOf(expectedB, repositoryArtistId("b")),
                    ).use {
                        it.moveToFirst()
                        it.getInt(0)
                    },
            )
        }
        storage.close()
    }

    @Test
    fun D_DB_29_album_merge_keeps_destination_artwork_and_carries_old_album_fields() {
        val storage = storage()
        open(storage)
        val destinationId = albumId("Shared", repositoryArtistId("a"))
        db(storage) { database ->
            database.execSQL(
                "INSERT INTO albums (id,title,sort_title,normalization_key,release_date,copyright,artwork_key,created_at,updated_at) " +
                    "VALUES ('$destinationId','Shared','Shared','shared|a','1999','destination copyright','dest-art','2026-01-01','2026-01-01')",
            )
            database.execSQL(
                "INSERT INTO albums (id,title,sort_title,normalization_key,release_date,copyright,artwork_key,created_at,updated_at) " +
                    "VALUES ('old-album','Shared','Shared','shared|old','2001','old copyright','old-art','2026-01-01','2026-01-01')",
            )
            database.execSQL(
                "INSERT INTO tracks (id,path,title,sort_title,album_id,artwork_key,raw_artist_names,raw_album_artist_names,mtime,created_at,updated_at) " +
                    "VALUES ('track-a','/music/a.flac','Song','Song','old-album','','A','',0,'2026-01-01','2026-01-01')",
            )
        }
        val repository = repository(storage)
        runBlocking(Dispatchers.IO) { repository.saveSettings(LibrarySettings(interval = "manual")) }
        db(storage) { database ->
            database.query("SELECT album_id, artwork_key FROM tracks WHERE id = 'track-a'").use { cursor ->
                cursor.moveToFirst()
                assertEquals(destinationId, cursor.getString(0))
                assertEquals("dest-art", cursor.getString(1))
            }
            database.query("SELECT artwork_key, release_date, copyright FROM albums WHERE id = ?", arrayOf(destinationId)).use { cursor ->
                cursor.moveToFirst()
                assertEquals("dest-art", cursor.getString(0))
                assertEquals("2001", cursor.getString(1))
                assertEquals("old copyright", cursor.getString(2))
            }
        }
        storage.close()
    }

    @Test
    fun D_DB_29_album_artwork_two_keys_table() {
        // SQLiteStore.swift:232-303 keeps the track key and the album key
        // separate. Each row is track art, source album art, destination
        // album state (missing / with art / with empty art), expected track
        // key and expected destination album key.
        val cases =
            listOf(
                ArtworkCase("track art, source art, no destination", "track-art", "source-art", null, "track-art", "source-art"),
                ArtworkCase("track art, source art, destination art", "track-art", "source-art", "dest-art", "track-art", "source-art"),
                ArtworkCase("track art, no source art, destination art", "track-art", "", "dest-art", "track-art", ""),
                ArtworkCase("no track art, source art, no destination", "", "source-art", null, "", "source-art"),
                ArtworkCase("no track art, source art, destination art", "", "source-art", "dest-art", "dest-art", "dest-art"),
                ArtworkCase("no track art, source art, destination empty", "", "source-art", "", "", ""),
                ArtworkCase("no track art, no source art, no destination", "", "", null, "", ""),
                ArtworkCase("no track art, no source art, destination art", "", "", "dest-art", "dest-art", "dest-art"),
                ArtworkCase("no track art, no source art, destination empty", "", "", "", "", ""),
            )
        for ((index, case) in cases.withIndex()) {
            val folder = File(root, "artwork-$index").apply { mkdirs() }
            val storage = SistrumStorage(RuntimeEnvironment.getApplication(), folder, development = false, ioDispatcher = Dispatchers.IO)
            open(storage)
            val destinationId = albumId("Shared", repositoryArtistId("a"))
            dbAt(folder) { database ->
                database.execSQL(
                    "INSERT INTO artists (id,name,sort_name,normalization_key,created_at,updated_at) " +
                        "VALUES ('${repositoryArtistId("a")}','A','A','a','2026-01-01','2026-01-01')",
                )
                database.execSQL(
                    "INSERT INTO albums (id,title,sort_title,normalization_key,release_date,copyright,artwork_key,created_at,updated_at) " +
                        "VALUES ('old-album','Shared','Shared','shared|old','2001','old copyright','${case.sourceAlbumArt}','2026-01-01','2026-01-01')",
                )
                case.destinationArt?.let { destinationArt ->
                    database.execSQL(
                        "INSERT INTO albums (id,title,sort_title,normalization_key,release_date,copyright,artwork_key,created_at,updated_at) " +
                            "VALUES ('$destinationId','Shared','Shared','shared|a','1999','destination copyright','$destinationArt','2026-01-01','2026-01-01')",
                    )
                }
                database.execSQL(
                    "INSERT INTO tracks (id,path,title,sort_title,album_id,artwork_key,raw_artist_names,raw_album_artist_names,mtime,created_at,updated_at) " +
                        "VALUES ('track-a','/music/a.flac','Song','Song','old-album','${case.trackArt}','A','',0,'2026-01-01','2026-01-01')",
                )
            }
            val repository = repository(storage)
            runBlocking(Dispatchers.IO) { repository.saveSettings(LibrarySettings(interval = "manual")) }
            dbAt(folder) { database ->
                database.query("SELECT album_id, artwork_key FROM tracks WHERE id = 'track-a'").use { cursor ->
                    cursor.moveToFirst()
                    assertEquals(case.name, destinationId, cursor.getString(0))
                    assertEquals("${case.name}: track key", case.expectedTrackArt, cursor.getString(1))
                }
                database.query("SELECT artwork_key FROM albums WHERE id = ?", arrayOf(destinationId)).use { cursor ->
                    cursor.moveToFirst()
                    assertEquals("${case.name}: album key", case.expectedAlbumArt, cursor.getString(0))
                }
            }
            storage.close()
        }
    }

    private data class ArtworkCase(
        val name: String,
        val trackArt: String,
        val sourceAlbumArt: String,
        val destinationArt: String?,
        val expectedTrackArt: String,
        val expectedAlbumArt: String,
    )

    private fun repositoryArtistId(name: String): String =
        com.amwolfstein.sistrum.library.Md5LibraryIdentity
            .id(
                com.amwolfstein.sistrum.domain.LibraryPolicy
                    .normalizationKey(name),
            )

    private fun albumId(
        title: String,
        artistId: String,
    ): String =
        com.amwolfstein.sistrum.library.Md5LibraryIdentity.id(
            com.amwolfstein.sistrum.domain.LibraryPolicy
                .normalizationKey(title) + "|" + artistId,
        )

    @Test
    fun D_DB_30_typed_accessors_keep_raw_settings_sql_in_storage() {
        val rootSources = mainSourceFiles()
        val offenders =
            rootSources.filter { file ->
                !file.path.contains("${File.separator}library${File.separator}storage${File.separator}") &&
                    file.readText().contains("app_settings", ignoreCase = false)
            }
        assertEquals(emptyList<File>(), offenders)
        val storage = storage()
        open(storage)
        val repository = repository(storage)
        runBlocking(Dispatchers.IO) {
            repository.saveSettings(LibrarySettings(interval = "manual"))
            assertEquals("manual", repository.settings().interval)
            assertEquals(0, repository.state().trackCount)
        }
        storage.close()
    }

    @Test
    fun D_DB_31_bound_text_preserves_quotes_unicode_and_null() {
        val storage = storage()
        open(storage)
        val name = "nhạc '); DROP TABLE artists; --\u0000end"
        runBlocking(Dispatchers.IO) {
            storage.database.localLibraryDao().upsertArtist(
                id = "bound",
                name = name,
                sortName = "sort",
                normalizationKey = "bound-key",
                now = "2026-01-01",
            )
        }
        val hex = name.toByteArray(Charsets.UTF_8).joinToString("") { "%02X".format(it.toInt() and 0xFF) }
        db(storage) { database ->
            assertEquals(
                1,
                database.query("SELECT count(*) FROM artists WHERE hex(name) = ?", arrayOf(hex)).use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
            assertEquals(
                1,
                database.query("SELECT count(*) FROM artists").use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
        }
        storage.close()
    }

    @Test
    fun D_DB_32_foreign_keys_and_unique_constraints_are_enforced() {
        val storage = storage()
        open(storage)
        db(storage) { database ->
            try {
                database.execSQL("INSERT INTO track_artists (track_id, artist_id, position) VALUES ('missing-track','missing-artist',0)")
                fail("Foreign keys must be enforced")
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
            }
            runBlocking(Dispatchers.IO) {
                try {
                    storage.database.useWriterConnection { connection ->
                        connection
                            .usePrepared(
                                "INSERT INTO track_artists (track_id, artist_id, position) VALUES ('missing-track','missing-artist',0)",
                            ) { it.step() }
                    }
                    fail("Room's writer connection must enforce foreign keys")
                } catch (_: android.database.sqlite.SQLiteConstraintException) {
                }
            }
            database
                .execSQL("INSERT INTO artists (id,name,sort_name,normalization_key,created_at,updated_at) VALUES ('a','A','A','a','x','x')")
            try {
                database
                    .execSQL(
                        "INSERT INTO artists (id,name,sort_name,normalization_key,created_at,updated_at) VALUES ('b','B','B','a','x','x')",
                    )
                fail("Normalization keys must be unique")
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
            }
            // The connection is still usable after statement-level failures.
            database
                .execSQL("INSERT INTO artists (id,name,sort_name,normalization_key,created_at,updated_at) VALUES ('b','B','B','b','x','x')")
            assertEquals(
                2,
                database.query("SELECT count(*) FROM artists").use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )

            database.beginTransaction()
            try {
                database
                    .execSQL(
                        "INSERT INTO artists (id,name,sort_name,normalization_key,created_at,updated_at) VALUES ('c','C','C','c','x','x')",
                    )
                database.execSQL("INSERT INTO track_artists (track_id, artist_id, position) VALUES ('missing-track','c',0)")
                database.setTransactionSuccessful()
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                database.endTransaction()
            }
            assertEquals(
                2,
                database.query("SELECT count(*) FROM artists").use {
                    it.moveToFirst()
                    it.getInt(0)
                },
            )
        }
        storage.close()
    }

    @Test
    fun D_TST_26_migration_row_pragmas_rollback_corrupt_and_legacy_move() {
        val storage = storage()
        open(storage)
        assertEquals(StorageStatus.Ready, storage.status.value)
        val pragmas = writerPragmas(storage)
        assertEquals(5000, pragmas[0])
        assertEquals(1, pragmas[1])
        assertEquals("wal", (pragmas[2] as String).lowercase())
        db(storage) { database ->
            assertEquals(
                listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10),
                database.query("SELECT version FROM schema_migrations ORDER BY version").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
                },
            )
        }
        storage.close()

        // Rollback on failure.
        val rollbackFile = File(root, "rollback.db")
        SQLiteDatabase.openOrCreateDatabase(rollbackFile, null).use { database ->
            database
                .execSQL(
                    "CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, name TEXT NOT NULL, applied_at TEXT NOT NULL DEFAULT '')",
                )
            database.execSQL("INSERT INTO schema_migrations (version, name) VALUES (1, 'one')")
            database.execSQL("CREATE TABLE parent (id INTEGER PRIMARY KEY)")
            database.execSQL("INSERT INTO parent (id) VALUES (1)")
            database.beginTransaction()
            try {
                database.execSQL("CREATE TABLE partial (id INTEGER)")
                database.execSQL("INSERT INTO missing VALUES (1)")
                database.setTransactionSuccessful()
            } catch (_: Throwable) {
            } finally {
                runCatching { database.endTransaction() }
            }
            assertEquals(1, database.count("schema_migrations"))
            assertEquals(1, database.count("parent"))
            assertEquals(0, database.count("sqlite_schema WHERE name = 'partial'"))
        }

        // Corrupt file is not reset.
        val corrupt = StoragePaths.databaseFile(root, development = false)
        corrupt.delete()
        corrupt.writeBytes("not sqlite".toByteArray())
        val broken = storage()
        open(broken)
        assertTrue(broken.status.value is StorageStatus.Failed)
        assertEquals("not sqlite", corrupt.readText())
        broken.close()

        // Legacy directory move preserves the database and artwork.
        val legacyRoot = File(root, "legacy").apply { mkdirs() }
        val legacy = File(legacyRoot, StoragePaths.LegacyDirectory)
        File(legacy, "artwork").mkdirs()
        File(legacy, StoragePaths.DatabaseName).writeText("database")
        File(legacy, "artwork/cover.png").writeText("artwork")
        assertTrue(StoragePaths.moveLegacyStorage(legacyRoot, development = false))
        assertEquals("database", File(legacyRoot, "${StoragePaths.ProductDirectory}/${StoragePaths.DatabaseName}").readText())
        assertEquals("artwork", File(legacyRoot, "${StoragePaths.ProductDirectory}/artwork/cover.png").readText())
        assertTrue(!legacy.exists())

        // Development storage is never migrated into production.
        val splitRoot = File(root, "split").apply { mkdirs() }
        File(splitRoot, StoragePaths.LegacyDirectory).mkdirs()
        File(splitRoot, StoragePaths.DevelopmentDirectory).mkdirs()
        File(splitRoot, "${StoragePaths.LegacyDirectory}/${StoragePaths.DatabaseName}").writeText("product")
        File(splitRoot, "${StoragePaths.DevelopmentDirectory}/${StoragePaths.DatabaseName}").writeText("dev")
        StoragePaths.moveLegacyStorage(splitRoot, development = false)
        assertEquals("product", File(splitRoot, "${StoragePaths.ProductDirectory}/${StoragePaths.DatabaseName}").readText())
        assertEquals("dev", File(splitRoot, "${StoragePaths.DevelopmentDirectory}/${StoragePaths.DatabaseName}").readText())
    }

    @Test
    fun G_05_local_relational_schema() {
        withDatabase { database ->
            val tables =
                database.query("SELECT name FROM sqlite_schema WHERE type = 'table' AND name NOT LIKE 'sqlite_%'").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                }
            assertTrue(
                "core local tables: $tables",
                tables.containsAll(
                    listOf(
                        "tracks",
                        "albums",
                        "artists",
                        "genres",
                        "composers",
                        "track_artists",
                        "track_album_artists",
                        "track_genres",
                        "track_composers",
                        "album_artists",
                        "watched_folders",
                        "app_settings",
                    ),
                ),
            )
            val trackColumns =
                database.query("PRAGMA table_info(tracks)").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
                }
            assertTrue(trackColumns.contains("is_favorite"))
            val foreignKeys =
                database.query("PRAGMA foreign_key_list(track_artists)").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(2)) }
                }
            assertTrue(foreignKeys.containsAll(listOf("tracks", "artists")))
            val uniqueIndexes =
                database.query("PRAGMA index_list(artists)").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(1) to cursor.getInt(2)) }
                }
            assertTrue(uniqueIndexes.any { it.second == 1 })
        }
    }

    private fun corruptPage(
        file: File,
        rootPage: Long = 0L,
        pageSize: Int = 0,
        table: String = "room_master_table",
    ) {
        var page = rootPage
        var size = pageSize
        if (page == 0L || size == 0) {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                database.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).close()
                size =
                    database.rawQuery("PRAGMA page_size", null).use {
                        it.moveToFirst()
                        it.getInt(0)
                    }
                page =
                    database.rawQuery("SELECT rootpage FROM sqlite_master WHERE name = ?", arrayOf(table)).use {
                        it.moveToFirst()
                        it.getLong(0)
                    }
            }
        }
        File(file.path + "-wal").delete()
        File(file.path + "-shm").delete()
        RandomAccessFile(file, "rw").use { random ->
            random.seek((page - 1L) * size)
            random.write(ByteArray(size) { index -> (index * 31 + 7).toByte() })
        }
    }

    private fun writerPragmas(storage: SistrumStorage): List<Any> =
        runBlocking(Dispatchers.IO) {
            storage.database.useWriterConnection { connection ->
                connection.usePrepared("BEGIN IMMEDIATE") { it.step() }
                try {
                    suspend fun readInt(sql: String): Int =
                        connection.usePrepared(sql) { statement ->
                            if (statement.step()) statement.getInt(0) else -1
                        }

                    suspend fun readText(sql: String): String =
                        connection.usePrepared(sql) { statement ->
                            if (statement.step()) statement.getText(0).orEmpty() else ""
                        }
                    listOf(
                        readInt("PRAGMA busy_timeout"),
                        readInt("PRAGMA foreign_keys"),
                        readText("PRAGMA journal_mode"),
                        readInt("PRAGMA synchronous"),
                        readInt("PRAGMA application_id"),
                        readInt("PRAGMA user_version"),
                    )
                } finally {
                    connection.usePrepared("COMMIT") { it.step() }
                }
            }
        }

    private fun supportDatabase(file: File): SupportSQLiteDatabase {
        val helper =
            androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
                androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration
                    .builder(RuntimeEnvironment.getApplication())
                    .name(file.absolutePath)
                    .callback(
                        object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(1) {
                            override fun onCreate(db: SupportSQLiteDatabase) = Unit

                            override fun onUpgrade(
                                db: SupportSQLiteDatabase,
                                oldVersion: Int,
                                newVersion: Int,
                            ) = Unit
                        },
                    ).build(),
            )
        return helper.writableDatabase
    }

    private fun withDatabase(block: (android.database.sqlite.SQLiteDatabase) -> Unit) {
        val storage = storage()
        open(storage)
        try {
            db(storage, block)
        } finally {
            storage.close()
        }
    }

    private fun mainSourceFiles(): List<File> {
        val candidates =
            listOf(
                File("src/main/kotlin/com/amwolfstein/sistrum"),
                File("androidApp/src/main/kotlin/com/amwolfstein/sistrum"),
            )
        return candidates
            .firstOrNull { it.isDirectory }
            ?.walkTopDown()
            ?.filter { it.isFile && it.extension == "kt" }
            ?.toList()
            ?: emptyList()
    }
}
