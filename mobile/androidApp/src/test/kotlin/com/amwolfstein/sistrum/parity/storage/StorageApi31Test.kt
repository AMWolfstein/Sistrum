package com.amwolfstein.sistrum.parity.storage

import com.amwolfstein.sistrum.library.storage.SistrumDatabaseIdentity
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.library.storage.StoragePaths
import com.amwolfstein.sistrum.library.storage.StorageStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * The minimum supported API ships SQLite 3.32, which exposes the catalog as
 * `sqlite_master`. These tests run the same fresh-open and upgrade paths that
 * a device on Android 12 exercises.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = android.app.Application::class, manifest = Config.NONE)
class StorageApi31Test {
    private lateinit var root: File

    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-api31-${System.nanoTime()}").apply { mkdirs() }
        clearLegacy()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
        clearLegacy()
    }

    private fun legacy() = RuntimeEnvironment.getApplication().getDatabasePath(StoragePaths.LegacyRoomDatabaseName)

    private fun clearLegacy() {
        val legacy = RuntimeEnvironment.getApplication().getDatabasePath(StoragePaths.LegacyRoomDatabaseName)
        for (suffix in listOf("", "-wal", "-shm", "-journal")) File(legacy.path + suffix).delete()
    }

    @Test
    fun D_DB_02_fresh_database_opens_on_api_31() {
        val storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
        runBlocking { storage.start() }
        assertEquals(StorageStatus.Ready, storage.status.value)
        val file = StoragePaths.databaseFile(root, development = false)
        assertEquals(
            SistrumDatabaseIdentity.ApplicationId,
            android.database.sqlite.SQLiteDatabase
                .openDatabase(file.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY)
                .use { it.intPragma("application_id") },
        )
        // API 31 framework SQLite keeps the single connection and all four
        // desktop settings; a WAL reader pool would have a size above one.
        val support = supportDatabaseOf(storage)
        assertEquals(5000, pragmaInt(support, "PRAGMA busy_timeout"))
        assertEquals(1, pragmaInt(support, "PRAGMA foreign_keys"))
        assertEquals("wal", pragmaText(support, "PRAGMA journal_mode").lowercase())
        assertEquals(1, pragmaInt(support, "PRAGMA synchronous"))
        assertEquals(1, frameworkConnectionPoolSize(storage))
        storage.close()
    }

    @Test
    fun D_DB_02_version_13_upgrade_opens_on_api_31() {
        LegacyWalFixture.create(legacy())
        val storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
        runBlocking { storage.start() }
        assertEquals(StorageStatus.Ready, storage.status.value)
        val file = StoragePaths.databaseFile(root, development = false)
        android.database.sqlite.SQLiteDatabase.openDatabase(file.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use {
            database ->
            assertTrue(database.count("tracks") >= 4)
            assertTrue(database.count("app_settings") == 1)
            assertTrue(database.count("sqlite_master WHERE name = 'schema_migrations'") == 1)
            assertTrue(database.count("sqlite_master WHERE name = 'sync_tracks'") == 0)
        }
        storage.close()
    }

    @Test
    fun D_DB_02_reopen_keeps_one_configured_connection_on_api_31() {
        val first = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
        runBlocking { first.start() }
        first.close()
        val reopened = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
        runBlocking { reopened.start() }
        assertEquals(StorageStatus.Ready, reopened.status.value)
        val support = supportDatabaseOf(reopened)
        assertEquals(5000, pragmaInt(support, "PRAGMA busy_timeout"))
        assertEquals(1, pragmaInt(support, "PRAGMA foreign_keys"))
        assertEquals("wal", pragmaText(support, "PRAGMA journal_mode").lowercase())
        assertEquals(1, pragmaInt(support, "PRAGMA synchronous"))
        assertEquals(1, frameworkConnectionPoolSize(reopened))
        reopened.close()
    }

    @Test
    fun D_DB_02_production_sources_use_the_sqlite_3_32_catalog_name() {
        val offenders =
            mainSourceFiles().filter { file ->
                val text =
                    file
                        .readText()
                        .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
                        .replace(Regex("//[^\\n]*"), "")
                listOf(
                    "sqlite_schema",
                    "RETURNING ",
                    "STRICT",
                    "NULLS FIRST",
                    "NULLS LAST",
                    "MATERIALIZED",
                    "->>",
                ).any(text::contains)
            }
        assertEquals(emptyList<File>(), offenders)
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
