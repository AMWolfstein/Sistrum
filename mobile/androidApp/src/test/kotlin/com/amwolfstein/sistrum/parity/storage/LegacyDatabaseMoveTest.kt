package com.amwolfstein.sistrum.parity.storage

import android.database.sqlite.SQLiteDatabase
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.library.storage.StoragePaths
import com.amwolfstein.sistrum.library.storage.StorageStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class LegacyDatabaseMoveTest {
    private lateinit var root: File

    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-move-${System.nanoTime()}").apply { mkdirs() }
        clearLegacy()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
        clearLegacy()
    }

    private fun destination() = StoragePaths.databaseFile(root, development = false)

    /** The production source: Room's `Context.getDatabasePath("library-sync.db")`. */
    private fun legacy() = RuntimeEnvironment.getApplication().getDatabasePath(StoragePaths.LegacyRoomDatabaseName)

    private fun clearLegacy() {
        val legacy = RuntimeEnvironment.getApplication().getDatabasePath(StoragePaths.LegacyRoomDatabaseName)
        for (suffix in listOf("", "-wal", "-shm", "-journal")) File(legacy.path + suffix).delete()
    }

    private fun walRows(file: File): Int {
        val database = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE)
        return try {
            val legacy =
                database
                    .rawQuery(
                        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'sync_tracks' LIMIT 1",
                        null,
                    ).use { it.moveToFirst() }
            val sql =
                if (legacy) {
                    "SELECT count(*) FROM sync_tracks WHERE trackId LIKE 'wal-track-%'"
                } else {
                    "SELECT count(*) FROM tracks WHERE id LIKE 'wal-track-%'"
                }
            database.rawQuery(sql, null).use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }
        } finally {
            database.close()
        }
    }

    @Test
    fun D_DB_04_production_upgrade_moves_the_populated_legacy_database_with_wal() {
        // An installed v13 app keeps its database and committed WAL in the
        // app's databases/ directory, not in filesDir.
        LegacyWalFixture.create(legacy())
        val storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
        runBlocking { storage.start() }
        assertEquals(StorageStatus.Ready, storage.status.value)
        assertFalse(legacy().exists())
        assertTrue(destination().exists())
        assertEquals(2, walRows(destination()))
        storage.close()
    }

    @Test
    fun D_DB_06_both_legacy_and_destination_are_kept_on_conflict() {
        LegacyWalFixture.create(legacy())
        val destination = destination()
        destination.parentFile?.mkdirs()
        destination.writeText("new install data")
        val storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
        runBlocking { storage.start() }
        assertTrue(storage.status.value is StorageStatus.Failed)
        assertEquals("new install data", destination.readText())
        assertTrue(legacy().exists())
        assertEquals(2, walRows(legacy()))
        storage.close()
    }

    @Test
    fun D_DB_09_legacy_move_resumes_after_each_rename() {
        for (interruptAfter in 1..3) {
            root.deleteRecursively()
            root.mkdirs()
            clearLegacy()
            LegacyWalFixture.create(legacy())
            val destination = destination()
            val interrupted = InterruptingRename(interruptAfter)
            try {
                StoragePaths.migrateLegacyRoomDatabase(legacy(), destination, interrupted)
                fail("The simulated interruption must stop the move")
            } catch (_: IOException) {
            }

            if (interruptAfter <= 2) {
                assertFalse("The main file must not move before its sidecars", destination.exists())
                assertTrue(File(destination.path + "-wal").exists())
                assertTrue(legacy().exists())
            } else {
                assertTrue(destination.exists())
                assertTrue(File(destination.path + "-wal").exists())
                assertTrue(File(destination.path + "-shm").exists())
                assertFalse(legacy().exists())
            }

            StoragePaths.migrateLegacyRoomDatabase(legacy(), destination)
            assertTrue(destination.exists())
            assertFalse(legacy().exists())
            assertEquals(2, walRows(destination))
        }
    }

    @Test
    fun D_DB_09_legacy_move_resumes_when_only_the_main_file_moved() {
        // Simulates the old order's crash point: main at the destination,
        // committed WAL still beside the legacy main.
        LegacyWalFixture.create(legacy())
        val destination = destination()
        destination.parentFile?.mkdirs()
        assertTrue(legacy().renameTo(destination))
        assertTrue(File(legacy().path + "-wal").exists())

        StoragePaths.migrateLegacyRoomDatabase(legacy(), destination)
        assertTrue(File(destination.path + "-wal").exists())
        assertEquals(2, walRows(destination))
    }

    @Test
    fun D_DB_09_legacy_move_survives_failed_sidecar_and_main_renames() {
        // A sidecar rename fails: the main file must stay at the legacy path.
        LegacyWalFixture.create(legacy())
        val destination = destination()
        try {
            StoragePaths.migrateLegacyRoomDatabase(legacy(), destination) { from, to ->
                if (from.name.endsWith("-wal")) false else from.renameTo(to)
            }
            fail("The failed WAL rename must stop the move")
        } catch (_: IllegalStateException) {
        }
        assertTrue(legacy().exists())
        assertFalse(destination.exists())
        StoragePaths.migrateLegacyRoomDatabase(legacy(), destination)
        assertEquals(2, walRows(destination))

        // A main rename fails after the WAL has moved: the next start must
        // finish the main move and keep the rows.
        root.deleteRecursively()
        root.mkdirs()
        clearLegacy()
        LegacyWalFixture.create(legacy())
        val secondDestination = destination()
        try {
            StoragePaths.migrateLegacyRoomDatabase(legacy(), secondDestination) { from, to ->
                if (from == legacy()) false else from.renameTo(to)
            }
            fail("The failed main rename must stop the move")
        } catch (_: IllegalStateException) {
        }
        assertTrue(legacy().exists())
        assertFalse(secondDestination.exists())
        assertTrue(File(secondDestination.path + "-wal").exists())
        StoragePaths.migrateLegacyRoomDatabase(legacy(), secondDestination)
        assertEquals(2, walRows(secondDestination))
    }

    @Test
    fun D_DB_09_early_database_access_is_safe_during_a_failed_move() {
        LegacyWalFixture.create(legacy())
        val failed =
            SistrumStorage(
                RuntimeEnvironment.getApplication(),
                root,
                development = false,
                ioDispatcher = Dispatchers.IO,
                legacyRename = { _, _ -> false },
            )
        // The instance is available immediately; the first query is what opens
        // the file, and a failed move stops it without creating the new path.
        assertSame(failed.database, failed.database)
        val query =
            runBlocking(Dispatchers.IO) {
                runCatching { failed.database.localLibraryDao().trackCount() }
            }
        assertTrue("the first query must fail with the move", query.isFailure)
        runBlocking { failed.start() }
        assertTrue(failed.status.value is StorageStatus.Failed)
        assertFalse(destination().exists())
        assertTrue(legacy().exists())

        val repaired = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
        runBlocking { repaired.start() }
        assertEquals(StorageStatus.Ready, repaired.status.value)
        assertEquals(2, walRows(destination()))
        repaired.close()
    }

    @Test
    fun D_DB_09_new_database_is_not_created_before_start() {
        val storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
        assertSame(storage.database, storage.database)
        assertFalse("obtaining the instance must not create the file", destination().exists())
        runBlocking { storage.start() }
        assertEquals(StorageStatus.Ready, storage.status.value)
        assertTrue(destination().exists())
        storage.close()
    }

    @Test
    fun D_DB_08_version_one_database_fails_without_being_wiped() {
        val file = destination()
        Version13Database.create(file)
        val database = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            database.execSQL("PRAGMA user_version = 1")
        } finally {
            database.close()
        }
        val before = file.readBytes()
        val storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
        runBlocking { storage.start() }
        val status = storage.status.value
        assertTrue(status is StorageStatus.Failed)
        assertTrue((status as StorageStatus.Failed).message.contains("migration", ignoreCase = true))
        assertTrue(file.readBytes().contentEquals(before))
        assertSame(storage.database, storage.database)
    }

    @Test
    fun D_DB_08_future_room_version_fails_without_being_wiped() {
        val file = destination()
        Version13Database.create(file)
        val database = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            database.execSQL("PRAGMA user_version = 17")
        } finally {
            database.close()
        }
        val before = file.readBytes()
        val storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
        runBlocking { storage.start() }
        val status = storage.status.value
        assertTrue(status is StorageStatus.Failed)
        assertTrue((status as StorageStatus.Failed).message.contains("newer", ignoreCase = true))
        assertTrue(file.readBytes().contentEquals(before))
        assertSame(storage.database, storage.database)
    }

    private class InterruptingRename(
        private val interruptAfter: Int,
    ) : (File, File) -> Boolean {
        private var renames = 0

        override fun invoke(
            from: File,
            to: File,
        ): Boolean {
            if (!from.renameTo(to)) return false
            renames++
            if (renames == interruptAfter) throw IOException("simulated process death")
            return true
        }
    }
}
