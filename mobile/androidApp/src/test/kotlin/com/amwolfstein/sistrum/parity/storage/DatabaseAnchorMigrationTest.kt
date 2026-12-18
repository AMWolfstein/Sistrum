package com.amwolfstein.sistrum.parity.storage

import android.database.sqlite.SQLiteDatabase
import com.amwolfstein.sistrum.library.storage.SistrumDatabaseIdentity
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.library.storage.StoragePaths
import com.amwolfstein.sistrum.library.storage.StorageStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class DatabaseAnchorMigrationTest {
    private lateinit var root: File

    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-anchor-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun storage() = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)

    @Test
    fun D_DB_33_v15_anchor_table_migrates_to_sistrum_and_keeps_user_data() {
        val file = StoragePaths.databaseFile(root, development = false)
        Version15Database.create(file)

        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { before ->
            assertEquals(15, before.intPragma("user_version"))
            assertEquals(SistrumDatabaseIdentity.ApplicationId, before.intPragma("application_id"))
            assertEquals(1, before.count("sqlite_master WHERE type = 'table' AND name = 'airmedy_database_anchor'"))
            assertEquals(0, before.count("sqlite_master WHERE type = 'table' AND name = 'sistrum_database_anchor'"))
            assertEquals(2, before.count("airmedy_database_anchor"))
        }

        val storage = storage()
        try {
            runBlocking { storage.start() }
            assertEquals("v15 upgrade must open: ${storage.status.value}", StorageStatus.Ready, storage.status.value)
            val database = storage.database.openHelper.readableDatabase
            assertEquals(16, database.intPragma("user_version"))
            assertEquals(SistrumDatabaseIdentity.ApplicationId, database.intPragma("application_id"))
            assertEquals(1, database.count("sqlite_master WHERE type = 'table' AND name = 'sistrum_database_anchor'"))
            assertEquals(0, database.count("sqlite_master WHERE type = 'table' AND name = 'airmedy_database_anchor'"))
            assertEquals(
                listOf(1, 7),
                database.query("SELECT id FROM sistrum_database_anchor ORDER BY id").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
                },
            )
            assertEquals(
                listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10),
                database.query("SELECT version FROM schema_migrations ORDER BY version").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
                },
            )
            database
                .query(
                    "SELECT title, play_count, is_favorite FROM tracks WHERE id = 'track-v15'",
                ).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("V15 Track", cursor.getString(0))
                    assertEquals(7, cursor.getInt(1))
                    assertEquals(1, cursor.getInt(2))
                }
            assertEquals(
                listOf("V15 Playlist"),
                database.query("SELECT name FROM playlists WHERE id = 'playlist-v15'").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                },
            )
            assertEquals(
                listOf("track-v15"),
                database.query("SELECT track_id FROM playlist_tracks WHERE playlist_id = 'playlist-v15'").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                },
            )
            assertEquals(
                1,
                database.count("listening_sessions WHERE id = 'session-v15' AND listenedSeconds = 42"),
            )
            assertEquals(
                "30m",
                database.query("SELECT library_sync_interval FROM app_settings WHERE id = 1").use { cursor ->
                    cursor.moveToFirst()
                    cursor.getString(0)
                },
            )
            val identityHash =
                database.query("SELECT identity_hash FROM room_master_table WHERE id = 42").use { cursor ->
                    cursor.moveToFirst()
                    cursor.getString(0)
                }
            assertNotEquals(Version15Database.IdentityHash, identityHash)
        } finally {
            storage.close()
        }

        // Reopening the migrated file is idempotent and keeps every row.
        val reopened = storage()
        try {
            runBlocking { reopened.start() }
            assertEquals(StorageStatus.Ready, reopened.status.value)
            val database = reopened.database.openHelper.readableDatabase
            assertEquals(16, database.intPragma("user_version"))
            assertEquals(2, database.count("sistrum_database_anchor"))
            assertEquals(1, database.count("tracks WHERE id = 'track-v15' AND is_favorite = 1"))
            assertEquals(1, database.count("playlist_tracks WHERE playlist_id = 'playlist-v15'"))
        } finally {
            reopened.close()
        }
    }

    @Test
    fun D_DB_33_legacy_native_directory_name_moves_into_sistrum_storage() {
        val legacy = File(root, "AirmedyNative").apply { mkdirs() }
        File(legacy, StoragePaths.DatabaseName).writeText("legacy-db")
        File(legacy, "artwork").mkdirs()
        File(legacy, "artwork/cover.png").writeText("cover")

        assertTrue(StoragePaths.moveLegacyStorage(root, development = false))
        assertFalse(legacy.exists())
        assertEquals("legacy-db", File(root, "${StoragePaths.ProductDirectory}/${StoragePaths.DatabaseName}").readText())
        assertEquals("cover", File(root, "${StoragePaths.ProductDirectory}/artwork/cover.png").readText())
    }
}
