package com.amwolfstein.sistrum.lyrics

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumDatabase
import com.amwolfstein.sistrum.lyrics.AndroidLyricsService
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.lyrics.LyricsFormat
import com.amwolfstein.sistrum.lyrics.LyricsPluginInfo
import com.amwolfstein.sistrum.lyrics.LyricsPluginInspection
import com.amwolfstein.sistrum.lyrics.LyricsPluginPreferences
import com.amwolfstein.sistrum.lyrics.LyricsPluginService
import com.amwolfstein.sistrum.lyrics.LyricsPluginSettings
import com.amwolfstein.sistrum.lyrics.LyricsPluginStatus
import com.amwolfstein.sistrum.lyrics.LyricsPluginStore
import com.amwolfstein.sistrum.lyrics.RawPluginLyric
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ProviderLyricsStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun opensV12AndPreservesLegacyLyrics() {
        val name = "lyrics-migration-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            database.execSQL(
                "CREATE TABLE sync_plans (planId TEXT NOT NULL, desktopId TEXT NOT NULL, manifestJson TEXT NOT NULL, " +
                    "state TEXT NOT NULL, active INTEGER NOT NULL, PRIMARY KEY(planId))",
            )
            database.execSQL(
                "CREATE TABLE sync_tracks (planId TEXT NOT NULL, trackId TEXT NOT NULL, title TEXT NOT NULL, artists TEXT NOT NULL, " +
                    "album TEXT NOT NULL, albumId TEXT NOT NULL, artworkKey TEXT, playCount INTEGER NOT NULL, createdAt TEXT NOT NULL, " +
                    "discNumber INTEGER NOT NULL, trackNumber INTEGER NOT NULL, syncOrder INTEGER NOT NULL, rawJson TEXT NOT NULL, " +
                    "PRIMARY KEY(planId, trackId))",
            )
            database
                .execSQL("CREATE TABLE provider_lyrics (trackId TEXT NOT NULL PRIMARY KEY, content TEXT NOT NULL, source TEXT NOT NULL)")
            database.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            database.execSQL("INSERT INTO room_master_table (id, identity_hash) VALUES (42, 'legacy-v12')")
            database.execSQL("INSERT INTO sync_plans VALUES ('plan','desktop','{}','active',1)")
            database.execSQL(
                "INSERT INTO sync_tracks VALUES ('plan','track-1','Song','Artist','Album','','',0,'2026-01-01',0,0,0,'{}')",
            )
            database.execSQL("INSERT INTO provider_lyrics VALUES ('track-1','Old lyrics','lrclib-plain')")
            database.version = 12
        }
        try {
            Room
                .databaseBuilder(context, SistrumDatabase::class.java, name)
                .addMigrations(
                    SistrumDatabase.Migration12To13,
                    SistrumDatabase.Migration13To14,
                    SistrumDatabase.Migration14To15,
                ).build()
                .useDatabase { room ->
                    runBlocking {
                        val library = LocalLibraryRepository(room)
                        assertEquals(Lyric("Old lyrics", "lrclib-plain"), library.lyrics("track-1").provider)
                    }
                }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun lookupCancellationAndManualSelectionProtectTheCache() =
        runBlocking {
            val file = File(context.cacheDir, "lyrics-cache-${UUID.randomUUID()}.sqlite")
            val database = SistrumDatabase.create(context, file)
            try {
                database.openHelper.writableDatabase.execSQL(
                    "INSERT INTO tracks (id,path,title,sort_title,file_size,mtime,created_at,updated_at) " +
                        "VALUES ('track','/Music/track.flac','Song','Song',1,0,'2026-01-01','2026-01-01')",
                )
                val library = LocalLibraryRepository(database)
                val manual =
                    Lyric(
                        """<tt><body><div><p begin="1s" end="2s">Chosen</p></div></body></tt>""",
                        "lrc-red-ttml",
                        LyricsFormat.TTML,
                        "[lrc.red](https://lrc.red)",
                    )
                var started = CompletableDeferred<Unit>()
                var finish = CompletableDeferred<Unit>()
                val store =
                    object : LyricsPluginStore {
                        override suspend fun inspect(id: String) =
                            LyricsPluginInspection(
                                LyricsPluginInfo(id, id, true, LyricsPluginStatus.Ready, listOf(LyricsFormat.PLAIN_TEXT)),
                            ) { _, _ ->
                                started.complete(Unit)
                                finish.await()
                                listOf(RawPluginLyric(LyricsFormat.PLAIN_TEXT, id, "Song", "Artist", 0, "Automatic lyrics"))
                            }

                        override suspend fun install(archive: ByteArray): String = error("Unexpected install")

                        override suspend fun remove(id: String) = error("Unexpected remove")
                    }
                val settings =
                    object : LyricsPluginSettings {
                        override suspend fun read() =
                            LyricsPluginPreferences().let { defaults ->
                                defaults.copy(providers = defaults.providers.map { it.copy(enabled = it.id == "lrclib") })
                            }

                        override suspend fun save(preferences: LyricsPluginPreferences) = error("Unexpected settings write")
                    }
                val service = AndroidLyricsService(library, LyricsPluginService(store, settings))

                val cancelled = async { service.fetch("track") }
                withTimeout(5_000) { started.await() }
                cancelled.cancelAndJoin()
                assertNull(runBlocking { library.lyrics("track").provider })

                started = CompletableDeferred()
                finish = CompletableDeferred()
                val inFlight = async { service.fetch("track") }
                withTimeout(5_000) { started.await() }
                library.saveLyrics(manual, "track", manual = true)
                finish.complete(Unit)
                inFlight.await()
                assertEquals(manual, runBlocking { library.lyrics("track").provider })

                assertNull(runBlocking { library.lyrics("removed").provider })
            } finally {
                database.close()
                file.delete()
                File(file.path + "-wal").delete()
                File(file.path + "-shm").delete()
            }
        }

    private inline fun SistrumDatabase.useDatabase(block: (SistrumDatabase) -> Unit) {
        try {
            block(this)
        } finally {
            close()
        }
    }
}
