package com.amwolfstein.sistrum.parity.standalone

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.artwork.PlaylistCover
import com.amwolfstein.sistrum.domain.ArtworkSize
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.listening.ListeningSnapshotData
import com.amwolfstein.sistrum.library.listening.ListeningValidation
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.playlists.FavoritesPlaylistID
import com.amwolfstein.sistrum.library.playlists.LocalPlaylistRepository
import com.amwolfstein.sistrum.library.playlists.Playlist
import com.amwolfstein.sistrum.library.playlists.PlaylistException
import com.amwolfstein.sistrum.library.playlists.PlaylistOrdering
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.library.storage.StoragePaths
import com.amwolfstein.sistrum.library.storage.StorageStatus
import com.amwolfstein.sistrum.lyrics.FilesystemLocalLyricsFiles
import com.amwolfstein.sistrum.lyrics.LyricsLibraryService
import com.amwolfstein.sistrum.lyrics.checkPluginUri
import com.amwolfstein.sistrum.parity.storage.Version13Database
import com.amwolfstein.sistrum.parity.support.repoRoot
import com.amwolfstein.sistrum.parity.support.sha256
import com.amwolfstein.sistrum.player.DailyPlaybackAttemptStat
import com.amwolfstein.sistrum.player.LocalPlaybackLibrary
import com.amwolfstein.sistrum.player.PlaybackQueue
import com.amwolfstein.sistrum.player.PlaybackRequest
import com.amwolfstein.sistrum.smart.SmartPlaylistConfig
import com.amwolfstein.sistrum.smart.SmartPlaylistJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipFile
import javax.imageio.ImageIO
import javax.xml.parsers.DocumentBuilderFactory

/**
 * T023 standalone authority checks: legacy sync data converts into the local
 * database, sync/pairing/MQTT/camera/QR code and permissions are gone from the
 * built app, only approved network hosts remain, and the standalone UI keeps
 * local playlist/library authority.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class StandaloneParityTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private val approvedHosts =
        setOf(
            "api.github.com",
            "commons.wikimedia.org",
            "github.com",
            "lrclib.net",
            "lrc.red",
            "music.apple.com",
            "musicbrainz.org",
            "raw.githubusercontent.com",
            "www.wikidata.org",
        )

    private val forbiddenPermissions =
        setOf(
            "android.permission.CAMERA",
            "android.permission.ACCESS_LOCAL_NETWORK",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.CHANGE_WIFI_MULTICAST_STATE",
            "android.permission.RECORD_AUDIO",
            "android.permission.READ_CONTACTS",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.ACCESS_BACKGROUND_LOCATION",
        )

    private val forbiddenClassNames =
        listOf(
            "SyncContent",
            "SyncScannerContent",
            "SyncViewModel",
            "LocalNetworkAccess",
            "SyncedLyricsRepository",
            "SyncDatabase",
            "LibrarySyncService",
            "PairingPreferences",
            "TrustedDesktopDiscovery",
            "AndroidPairingPlatform",
            "HiveMq",
            "AndroidLibrarySyncPuller",
            "AndroidPlaylistReconciliation",
            "PlaylistArtworkStorage",
        )

    @Test
    fun D_DOM_31_D_DB_21_D_TST_23_D_SYN_22_D_SYN_23_D_SYN_24_D_SYN_26_D_SYN_28_D_SYN_30_D_SYN_31_D_SYN_32_D_SYN_33_D_SYN_34_legacy_data_migrates_to_local_authority() {
        val folder = tempDir("standalone-upgrade")
        Version13Database.create(StoragePaths.databaseFile(folder, development = false))
        SQLiteDatabase
            .openDatabase(
                StoragePaths.databaseFile(folder, development = false).path,
                null,
                SQLiteDatabase.OPEN_READWRITE,
            ).use { database ->
                database.execSQL(
                    "INSERT INTO sync_playlists (planId, playlistId, name, trackIdsJson, rawJson) VALUES " +
                        "('plan-1','favorites','Favorites','[\"track-2\"]','{\"playlist\":{\"id\":\"favorites\",\"name\":\"Favorites\",\"is_smart\":false}}')",
                )
                database.execSQL(
                    "INSERT INTO sync_playlists (planId, playlistId, name, trackIdsJson, rawJson) VALUES " +
                        "('plan-1','pl1','Road Trip','[\"track-1\",\"track-2\"]','{\"playlist\":{\"id\":\"pl1\",\"name\":\"Road Trip\",\"is_smart\":false}}')",
                )
                database.execSQL(
                    "DELETE FROM playlist_mutations WHERE mutationId='mutation-1'",
                )
                database.execSQL(
                    "INSERT INTO playlist_mutations (mutationId, playlistId, operation, updatedAt, payloadJson, state) VALUES " +
                        "('mutation-1','favorites','SET_FAVORITE',1,'{\"track_id\":\"track-1\",\"is_favorite\":true}','pending')",
                )
                database.execSQL(
                    "UPDATE provider_lyrics SET content='[00:01.00]legacy', source='lrclib', format='LRC', credit='Legacy' WHERE trackId='track-1'",
                )
                database.execSQL(
                    "INSERT INTO sync_documents (planId, kind, documentKey, rawJson) VALUES ('plan-1','lyric','track-2'," +
                        "'{\"content\":\"[00:02.00]desktop\",\"source\":\"desktop\",\"format\":\"LRC\",\"meta\":{\"credit\":\"desk\"}}')",
                )
                database.execSQL(
                    "UPDATE sync_tracks SET rawJson = '{\"title\":\"One\",\"artists\":[{\"name\":\"Artist\"}],\"album\":{\"title\":\"Album\"},\"is_favorite\":false,\"track_number\":1,\"duration\":200}' WHERE trackId='track-1'",
                )
            }

        val storage = SistrumStorage(app, folder, development = false, ioDispatcher = Dispatchers.IO)
        try {
            runBlocking { storage.start() }
            assertEquals(StorageStatus.Ready, storage.status.value)
            val database = storage.database.openHelper.readableDatabase

            assertEquals(16, database.int("PRAGMA user_version"))
            assertEquals(
                0,
                database.int(
                    "SELECT count(*) FROM sqlite_master WHERE type='table' AND (" +
                        "name LIKE 'sync_%' OR name IN ('playlist_mutations','local_playlists','provider_lyrics','playlist_artwork_staging') " +
                        "OR name LIKE 'library_search_fts%')",
                ),
            )

            // Synced tracks/assets became local tracks with stable IDs and paths.
            assertEquals(
                listOf("track-1", "track-2"),
                database.strings("SELECT id FROM tracks ORDER BY id"),
            )
            val onePath = database.string("SELECT path FROM tracks WHERE id='track-1'")
            assertTrue("legacy audio asset path is kept: $onePath", onePath.endsWith("audio/one.flac"))
            assertEquals(2, database.int("SELECT play_count FROM tracks WHERE id='track-1'"))

            // Favorites and playlists survive, including pending local mutations.
            assertEquals(
                listOf("track-1", "track-2"),
                database.strings("SELECT id FROM tracks WHERE is_favorite = 1 ORDER BY id"),
            )
            assertEquals(
                setOf("favorites", "local-1", "playlist-1", "pl1"),
                database.strings("SELECT id FROM playlists").toSet(),
            )
            assertEquals("Road Trip", database.string("SELECT name FROM playlists WHERE id='pl1'"))
            assertEquals(
                listOf("track-1", "track-2"),
                database.strings("SELECT track_id FROM playlist_tracks WHERE playlist_id='pl1' ORDER BY position"),
            )
            assertEquals("Local", database.string("SELECT name FROM playlists WHERE id='local-1'"))

            // Cached mobile provider lyric and desktop lyric document both survive.
            assertEquals("[00:01.00]legacy", database.string("SELECT content FROM lyrics WHERE track_id='track-1'"))
            assertEquals("Legacy", database.string("SELECT credit FROM lyrics WHERE track_id='track-1'"))
            assertEquals("[00:02.00]desktop", database.string("SELECT content FROM lyrics WHERE track_id='track-2'"))
            assertEquals("desk", database.string("SELECT credit FROM lyrics WHERE track_id='track-2'"))

            // History stays in the same local tables.
            assertEquals(1, database.int("SELECT count(*) FROM listening_sessions WHERE id='session-1'"))
            assertEquals(1, database.int("SELECT count(*) FROM playback_attempts WHERE id='attempt-1'"))
            assertEquals(
                1,
                database.int("SELECT listenedSeconds FROM daily_track_listening_stats WHERE trackId='track-1'"),
            )
            assertEquals(
                1,
                database.int("SELECT playCount FROM daily_track_listening_stats WHERE trackId='track-1'"),
            )
            assertEquals(1, database.int("SELECT completed FROM daily_playback_attempt_stats"))

            // Local listening validation keeps the exact diagnostic without an upload path.
            val invalid =
                ListeningSnapshotData(
                    reconciliationId = "r",
                    dailyAttempts = listOf(DailyPlaybackAttemptStat("m", "2027-01-15", 1, 1, 1, 0, 3)),
                )
            assertEquals(
                "daily_attempt[0] 2027-01-15: more ended than attempts 1, completed 1, skipped 1, stopped 0, listened_seconds 3",
                ListeningValidation.validationFailure(invalid, 1_800_000_000_000L),
            )
            assertNull(ListeningValidation.validationFailure(ListeningSnapshotData("r"), 1_800_000_000_000L))

            // D-SYN-28: local writes now live in local tables, not a desktop mutation queue.
            val repository = LocalLibraryRepository(storage.database)
            runBlocking {
                repository.saveLyrics(
                    com.amwolfstein.sistrum.lyrics
                        .Lyric("[00:03.00]local", "manual", com.amwolfstein.sistrum.lyrics.LyricsFormat.LRC),
                    "track-1",
                    manual = true,
                )
                assertEquals("[00:03.00]local", repository.lyrics("track-1").provider?.content)
            }
            assertFalse(database.tableExists("playlist_mutations"))
            assertFalse(database.tableExists("sync_documents"))
        } finally {
            storage.close()
            folder.deleteRecursively()
        }
    }

    @Test
    fun legacy_upgrade_preserves_distinct_tracks_sharing_one_audio_file() {
        val folder = tempDir("standalone-shared-audio")
        val relativePath = "library-sync/assets/shared-${System.nanoTime()}"
        val audio = "shared audio bytes".toByteArray()
        val audioFile =
            File(app.filesDir, relativePath).apply {
                parentFile?.mkdirs()
                writeBytes(audio)
            }
        Version13Database.create(StoragePaths.databaseFile(folder, development = false))
        SQLiteDatabase
            .openDatabase(
                StoragePaths.databaseFile(folder, development = false).path,
                null,
                SQLiteDatabase.OPEN_READWRITE,
            ).use { database ->
                database.execSQL(
                    "UPDATE sync_assets SET sha256 = ?, size = ?, relativePath = ? WHERE planId = 'plan-1' AND assetId = 'audio:track-1'",
                    arrayOf<Any?>(sha256(audio), audio.size.toLong(), relativePath),
                )
                database.execSQL(
                    "INSERT INTO sync_assets (planId, assetId, kind, sha256, size, relativePath) VALUES ('plan-1','audio:track-2','audio',?,?,?)",
                    arrayOf<Any?>(sha256(audio), audio.size.toLong(), relativePath),
                )
                database.execSQL(
                    "INSERT INTO sync_playlists (planId, playlistId, name, trackIdsJson, rawJson) VALUES " +
                        "('plan-1','favorites','Favorites','[\"track-1\",\"track-2\"]','{\"playlist\":{\"id\":\"favorites\",\"name\":\"Favorites\",\"is_smart\":false}}')",
                )
                database.execSQL(
                    "INSERT INTO sync_playlists (planId, playlistId, name, trackIdsJson, rawJson) VALUES " +
                        "('plan-1','pl-shared','Shared Files','[\"track-1\",\"track-2\"]','{\"playlist\":{\"id\":\"pl-shared\",\"name\":\"Shared Files\",\"is_smart\":false}}')",
                )
                database.execSQL(
                    "UPDATE sync_tracks SET rawJson = '{\"title\":\"One\",\"artists\":[{\"name\":\"Artist\"}],\"album\":{\"title\":\"Album\"},\"is_favorite\":false,\"track_number\":1,\"duration\":200}' WHERE trackId = 'track-1'",
                )
                database.execSQL(
                    "UPDATE sync_tracks SET rawJson = '{\"title\":\"Two\",\"artists\":[{\"name\":\"Artist\"}],\"album\":{\"title\":\"Album\"},\"is_favorite\":false,\"track_number\":2,\"duration\":200}' WHERE trackId = 'track-2'",
                )
            }

        val storage = SistrumStorage(app, folder, development = false, ioDispatcher = Dispatchers.IO)
        try {
            runBlocking { storage.start() }
            assertEquals(StorageStatus.Ready, storage.status.value)
            val database = storage.database.openHelper.readableDatabase

            assertEquals(listOf("track-1", "track-2"), database.strings("SELECT id FROM tracks ORDER BY id"))
            assertEquals(
                listOf("track-1", "track-2"),
                database.strings("SELECT id FROM tracks WHERE is_favorite = 1 ORDER BY id"),
            )
            assertEquals(
                listOf("track-1", "track-2"),
                database.strings("SELECT track_id FROM playlist_tracks WHERE playlist_id = 'pl-shared' ORDER BY position"),
            )
            val firstPath = database.string("SELECT path FROM tracks WHERE id = 'track-1'")
            val secondPath = database.string("SELECT path FROM tracks WHERE id = 'track-2'")
            assertTrue("first shared-file track path must exist: $firstPath", File(firstPath).isFile)
            assertTrue("second shared-file track path must exist: $secondPath", File(secondPath).isFile)
            assertArrayEquals(audio, File(firstPath).readBytes())
            assertArrayEquals(audio, File(secondPath).readBytes())
        } finally {
            storage.close()
            folder.deleteRecursively()
            audioFile.delete()
        }
    }

    @Test
    fun legacy_upgrade_applies_only_pending_and_awaiting_playlist_mutations() {
        val folder = tempDir("standalone-mutation-status")
        Version13Database.create(StoragePaths.databaseFile(folder, development = false))
        SQLiteDatabase
            .openDatabase(
                StoragePaths.databaseFile(folder, development = false).path,
                null,
                SQLiteDatabase.OPEN_READWRITE,
            ).use { database ->
                database.execSQL(
                    "INSERT INTO sync_playlists (planId, playlistId, name, trackIdsJson, rawJson) VALUES " +
                        "('plan-1','favorites','Favorites','[\"track-1\"]','{\"playlist\":{\"id\":\"favorites\",\"name\":\"Favorites\",\"is_smart\":false}}')",
                )
                database.execSQL(
                    "UPDATE sync_tracks SET rawJson = '{\"title\":\"One\",\"artists\":[{\"name\":\"Artist\"}],\"album\":{\"title\":\"Album\"},\"is_favorite\":false,\"track_number\":1,\"duration\":200}' WHERE trackId = 'track-1'",
                )
                database.execSQL(
                    "UPDATE sync_tracks SET rawJson = '{\"title\":\"Two\",\"artists\":[{\"name\":\"Artist\"}],\"album\":{\"title\":\"Album\"},\"is_favorite\":false,\"track_number\":2,\"duration\":200}' WHERE trackId = 'track-2'",
                )
                database.execSQL("DELETE FROM playlist_mutations")
                database.execSQL(
                    "INSERT INTO playlist_mutations (mutationId, playlistId, operation, updatedAt, payloadJson, state) VALUES " +
                        "('pending-fav','favorites','SET_FAVORITE',10,'{\"track_id\":\"track-2\",\"is_favorite\":true}','pending')",
                )
                database.execSQL(
                    "INSERT INTO playlist_mutations (mutationId, playlistId, operation, updatedAt, payloadJson, state) VALUES " +
                        "('awaiting-rename','playlist-1','UPDATE',20,'{\"name\":\"Road Trip Renamed\"}','awaiting_sync')",
                )
                database.execSQL(
                    "INSERT INTO playlist_mutations (mutationId, playlistId, operation, updatedAt, payloadJson, state) VALUES " +
                        "('rejected-favorite','favorites','SET_FAVORITE',30,'{\"track_id\":\"track-1\",\"is_favorite\":false}','acknowledged')",
                )
                database.execSQL(
                    "INSERT INTO playlist_mutations (mutationId, playlistId, operation, updatedAt, payloadJson, state) VALUES " +
                        "('rejected-rename','playlist-1','UPDATE',40,'{\"name\":\"Rejected Name\"}','acknowledged')",
                )
            }

        val storage = SistrumStorage(app, folder, development = false, ioDispatcher = Dispatchers.IO)
        try {
            runBlocking { storage.start() }
            assertEquals(StorageStatus.Ready, storage.status.value)
            val database = storage.database.openHelper.readableDatabase

            assertEquals(
                listOf("track-1", "track-2"),
                database.strings("SELECT id FROM tracks WHERE is_favorite = 1 ORDER BY id"),
            )
            assertEquals(
                "Road Trip Renamed",
                database.string("SELECT name FROM playlists WHERE id = 'playlist-1'"),
            )
        } finally {
            storage.close()
            folder.deleteRecursively()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun legacy_upgrade_moves_custom_playlist_artwork_into_cache_with_loadable_key() {
        val folder = tempDir("standalone-playlist-artwork")
        val bytes = testJpeg()
        val digest = sha256(bytes)
        val relativePath = "playlist-artwork/$digest.jpg"
        val stagedFile =
            File(app.filesDir, relativePath).apply {
                parentFile?.mkdirs()
                writeBytes(bytes)
            }
        Version13Database.create(StoragePaths.databaseFile(folder, development = false))
        SQLiteDatabase
            .openDatabase(
                StoragePaths.databaseFile(folder, development = false).path,
                null,
                SQLiteDatabase.OPEN_READWRITE,
            ).use { database ->
                database.execSQL("DELETE FROM playlist_mutations")
                database.execSQL("DELETE FROM local_playlists")
                database.execSQL(
                    "INSERT INTO local_playlists (playlistId, name, mutationId, syncState, artworkSha256) VALUES " +
                        "('local-1','Phone Mix','create-1','pending',?)",
                    arrayOf<Any?>(digest),
                )
                database.execSQL(
                    "INSERT INTO playlist_mutations (mutationId, playlistId, operation, updatedAt, payloadJson, state) VALUES " +
                        "('create-1','local-1','CREATE',1,'{\"name\":\"Phone Mix\"}','pending')",
                )
                database.execSQL(
                    "INSERT INTO playlist_mutations (mutationId, playlistId, operation, updatedAt, payloadJson, state) VALUES " +
                        "('artwork-1','local-1','SET_ARTWORK',2,?,'pending')",
                    arrayOf<Any?>("{\"artwork_sha256\":\"$digest\"}"),
                )
                database.execSQL(
                    "INSERT INTO playlist_artwork_staging (sha256, mime, size, relativePath) VALUES (?,?,?,?)",
                    arrayOf<Any?>(digest, "image/jpeg", bytes.size.toLong(), relativePath),
                )
            }

        val storage = SistrumStorage(app, folder, development = false, ioDispatcher = Dispatchers.IO)
        try {
            runBlocking { storage.start() }
            assertEquals(StorageStatus.Ready, storage.status.value)
            val database = storage.database.openHelper.readableDatabase

            val artworkKey = database.string("SELECT artwork_key FROM playlists WHERE id = 'local-1'")
            assertEquals("$digest.jpg", artworkKey)
            assertEquals(0, database.int("SELECT count(*) FROM sqlite_master WHERE name = 'playlist_artwork_staging'"))
            val cache = DiskArtworkCache(File(folder, "amwolfstein.sistrum/artwork"))
            val cacheFile = cache.artworkFile(artworkKey, ArtworkSize.Medium)
            assertNotNull("migrated artwork must resolve in the local cache", cacheFile)
            assertArrayEquals(bytes, cacheFile!!.readBytes())
            val loaded = runBlocking { cache.artwork(artworkKey, ArtworkSize.Small) }
            assertNotNull("migrated playlist artwork must decode from the local cache", loaded)
        } finally {
            storage.close()
            folder.deleteRecursively()
            stagedFile.delete()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun legacy_upgrade_opens_library_when_artwork_cache_blocked_and_copies_artwork_later() {
        val folder = tempDir("standalone-artwork-retry")
        val bytes = testJpeg()
        val digest = sha256(bytes)
        val relativePath = "playlist-artwork/$digest.jpg"
        val stagedFile =
            File(app.filesDir, relativePath).apply {
                parentFile?.mkdirs()
                writeBytes(bytes)
            }
        val artworkDir = File(folder, "amwolfstein.sistrum/artwork")
        try {
            Version13Database.create(StoragePaths.databaseFile(folder, development = false))
            SQLiteDatabase
                .openDatabase(
                    StoragePaths.databaseFile(folder, development = false).path,
                    null,
                    SQLiteDatabase.OPEN_READWRITE,
                ).use { database ->
                    database.execSQL("DELETE FROM playlist_mutations")
                    database.execSQL("DELETE FROM local_playlists")
                    database.execSQL(
                        "INSERT INTO local_playlists (playlistId, name, mutationId, syncState, artworkSha256) VALUES " +
                            "('local-1','Phone Mix','create-1','pending',?)",
                        arrayOf<Any?>(digest),
                    )
                    database.execSQL(
                        "INSERT INTO playlist_mutations (mutationId, playlistId, operation, updatedAt, payloadJson, state) VALUES " +
                            "('create-1','local-1','CREATE',1,'{\"name\":\"Phone Mix\"}','pending')",
                    )
                    database.execSQL(
                        "INSERT INTO playlist_mutations (mutationId, playlistId, operation, updatedAt, payloadJson, state) VALUES " +
                            "('artwork-1','local-1','SET_ARTWORK',2,?,'pending')",
                        arrayOf<Any?>("{\"artwork_sha256\":\"$digest\"}"),
                    )
                    database.execSQL(
                        "INSERT INTO playlist_artwork_staging (sha256, mime, size, relativePath) VALUES (?,?,?,?)",
                        arrayOf<Any?>(digest, "image/jpeg", bytes.size.toLong(), relativePath),
                    )
                }
            artworkDir.writeText("blocked")
            // A directory where the old side file used to live must not matter:
            // the deferred record lives in the database.
            File(artworkDir.parentFile, "legacy-artwork-pending.tsv").mkdirs()

            val blocked = SistrumStorage(app, folder, development = false, ioDispatcher = Dispatchers.IO)
            try {
                runBlocking { blocked.start() }
                assertEquals(
                    "library must open even while the artwork cache is blocked: ${blocked.status.value}",
                    StorageStatus.Ready,
                    blocked.status.value,
                )
                val database = blocked.database.openHelper.readableDatabase
                assertEquals("$digest.jpg", database.string("SELECT artwork_key FROM playlists WHERE id = 'local-1'"))
            } finally {
                blocked.close()
            }

            assertTrue("failed cache blocker must be removable", artworkDir.delete())
            val retry = SistrumStorage(app, folder, development = false, ioDispatcher = Dispatchers.IO)
            try {
                runBlocking { retry.start() }
                assertEquals(StorageStatus.Ready, retry.status.value)
                val database = retry.database.openHelper.readableDatabase
                assertEquals("$digest.jpg", database.string("SELECT artwork_key FROM playlists WHERE id = 'local-1'"))
                assertEquals(0, database.int("SELECT count(*) FROM sqlite_master WHERE name = 'playlist_artwork_staging'"))
                val cache = DiskArtworkCache(File(folder, "amwolfstein.sistrum/artwork"))
                val cacheFile = cache.artworkFile("$digest.jpg", ArtworkSize.Medium)
                assertNotNull("deferred artwork must resolve in the local cache once writable", cacheFile)
                assertArrayEquals(bytes, cacheFile!!.readBytes())
                assertNotNull(runBlocking { cache.artwork("$digest.jpg", ArtworkSize.Small) })
            } finally {
                retry.close()
            }
        } finally {
            if (artworkDir.isFile) artworkDir.delete()
            folder.deleteRecursively()
            stagedFile.delete()
        }
    }

    @Test
    fun legacy_upgrade_replaces_partial_or_corrupt_shared_audio_alias() {
        val folder = tempDir("standalone-partial-alias")
        val unique = "shared-${System.nanoTime()}"
        val relativeDir = "library-sync/assets/$unique"
        val sourceDir = File(app.filesDir, relativeDir).apply { mkdirs() }
        val audio = "complete shared audio bytes".toByteArray()
        val relativePath = "$relativeDir/audio"
        val audioFile = File(app.filesDir, relativePath)
        val track2Alias = File(sourceDir, "audio.${sha256("track-2".toByteArray())}")
        val track3Alias = File(sourceDir, "audio.${sha256("track-3".toByteArray())}")
        try {
            audioFile.writeBytes(audio)
            track2Alias.writeBytes(audio.copyOf(4))
            track3Alias.writeBytes(ByteArray(audio.size) { 0x7F })
            Version13Database.create(StoragePaths.databaseFile(folder, development = false))
            SQLiteDatabase
                .openDatabase(
                    StoragePaths.databaseFile(folder, development = false).path,
                    null,
                    SQLiteDatabase.OPEN_READWRITE,
                ).use { database ->
                    database.execSQL(
                        "UPDATE sync_assets SET sha256 = ?, size = ?, relativePath = ? WHERE planId = 'plan-1' AND assetId = 'audio:track-1'",
                        arrayOf<Any?>(sha256(audio), audio.size.toLong(), relativePath),
                    )
                    database.execSQL(
                        "INSERT INTO sync_assets (planId, assetId, kind, sha256, size, relativePath) VALUES ('plan-1','audio:track-2','audio',?,?,?)",
                        arrayOf<Any?>(sha256(audio), audio.size.toLong(), relativePath),
                    )
                    database.execSQL(
                        "INSERT INTO sync_assets (planId, assetId, kind, sha256, size, relativePath) VALUES ('plan-1','audio:track-3','audio',?,?,?)",
                        arrayOf<Any?>(sha256(audio), audio.size.toLong(), relativePath),
                    )
                    database.execSQL(
                        "INSERT INTO sync_tracks (planId, trackId, title, artists, album, albumId, artworkKey, playCount, createdAt, discNumber, trackNumber, syncOrder, rawJson) " +
                            "VALUES ('plan-1','track-3','Three','Artist','Album','album-1',NULL,0,'2026-01-03',1,3,2," +
                            "'{\"title\":\"Three\",\"artists\":[{\"name\":\"Artist\"}],\"album\":{\"title\":\"Album\"},\"is_favorite\":false,\"track_number\":3,\"duration\":200}')",
                    )
                }

            val storage = SistrumStorage(app, folder, development = false, ioDispatcher = Dispatchers.IO)
            try {
                runBlocking { storage.start() }
                assertEquals(StorageStatus.Ready, storage.status.value)
                val database = storage.database.openHelper.readableDatabase
                assertEquals(
                    listOf("track-1", "track-2", "track-3"),
                    database.strings("SELECT id FROM tracks ORDER BY id"),
                )
                assertEquals(track2Alias.path, database.string("SELECT path FROM tracks WHERE id = 'track-2'"))
                assertEquals(track3Alias.path, database.string("SELECT path FROM tracks WHERE id = 'track-3'"))
                assertTrue(track2Alias.isFile)
                assertTrue(track3Alias.isFile)
                assertArrayEquals(audio, track2Alias.readBytes())
                assertArrayEquals(audio, track3Alias.readBytes())
                assertTrue(
                    "failed/temporary alias files must not remain",
                    sourceDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") },
                )
            } finally {
                storage.close()
            }
        } finally {
            folder.deleteRecursively()
            sourceDir.deleteRecursively()
        }
    }

    @Test
    fun legacy_upgrade_failed_audio_alias_rolls_back_without_registering_bad_path_then_retries() {
        val folder = tempDir("standalone-failed-alias")
        val unique = "shared-${System.nanoTime()}"
        val relativeDir = "library-sync/assets/$unique"
        val sourceDir = File(app.filesDir, relativeDir).apply { mkdirs() }
        val audio = "complete shared audio bytes".toByteArray()
        val relativePath = "$relativeDir/audio"
        val audioFile = File(app.filesDir, relativePath)
        val track2Alias = File(sourceDir, "audio.${sha256("track-2".toByteArray())}")
        try {
            audioFile.writeBytes(audio)
            assertTrue("alias obstruction directory must be created", track2Alias.mkdirs())
            Version13Database.create(StoragePaths.databaseFile(folder, development = false))
            SQLiteDatabase
                .openDatabase(
                    StoragePaths.databaseFile(folder, development = false).path,
                    null,
                    SQLiteDatabase.OPEN_READWRITE,
                ).use { database ->
                    database.execSQL(
                        "UPDATE sync_assets SET sha256 = ?, size = ?, relativePath = ? WHERE planId = 'plan-1' AND assetId = 'audio:track-1'",
                        arrayOf<Any?>(sha256(audio), audio.size.toLong(), relativePath),
                    )
                    database.execSQL(
                        "INSERT INTO sync_assets (planId, assetId, kind, sha256, size, relativePath) VALUES ('plan-1','audio:track-2','audio',?,?,?)",
                        arrayOf<Any?>(sha256(audio), audio.size.toLong(), relativePath),
                    )
                }

            val failing = SistrumStorage(app, folder, development = false, ioDispatcher = Dispatchers.IO)
            try {
                runBlocking { failing.start() }
                assertTrue(
                    "failed audio alias must roll back the upgrade: ${failing.status.value}",
                    failing.status.value is StorageStatus.Failed,
                )
            } finally {
                failing.close()
            }
            assertTrue(
                "failed alias must not leave temporary files",
                sourceDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") },
            )
            val databaseFile = StoragePaths.databaseFile(folder, development = false)
            SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                assertEquals(
                    13,
                    database.rawQuery("PRAGMA user_version", null).use {
                        it.moveToFirst()
                        it.getInt(0)
                    },
                )
                assertEquals(
                    0,
                    database
                        .rawQuery("SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = 'tracks'", null)
                        .use {
                            it.moveToFirst()
                            it.getInt(0)
                        },
                )
                assertEquals(
                    2,
                    database.rawQuery("SELECT count(*) FROM sync_tracks", null).use {
                        it.moveToFirst()
                        it.getInt(0)
                    },
                )
            }

            assertTrue("alias obstruction directory must be removable", track2Alias.delete())
            val retry = SistrumStorage(app, folder, development = false, ioDispatcher = Dispatchers.IO)
            try {
                runBlocking { retry.start() }
                assertEquals(StorageStatus.Ready, retry.status.value)
                val database = retry.database.openHelper.readableDatabase
                assertEquals(listOf("track-1", "track-2"), database.strings("SELECT id FROM tracks ORDER BY id"))
                assertEquals(track2Alias.path, database.string("SELECT path FROM tracks WHERE id = 'track-2'"))
                assertTrue(track2Alias.isFile)
                assertArrayEquals(audio, track2Alias.readBytes())
                assertTrue(
                    "retry must not leave temporary alias files",
                    sourceDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") },
                )
            } finally {
                retry.close()
            }
        } finally {
            folder.deleteRecursively()
            sourceDir.deleteRecursively()
        }
    }

    @Test
    fun D_SYN_01_D_SYN_02_D_SYN_03_D_SYN_04_D_SYN_05_D_SYN_06_D_SYN_07_D_SYN_08_D_SYN_09_D_SYN_10_D_SYN_11_D_SYN_12_D_SYN_13_D_SYN_14_D_SYN_15_D_SYN_16_D_SYN_17_sync_pairing_protocol_is_removed() {
        val productionFiles = productionKotlinFiles()
        assertTrue(productionFiles.isNotEmpty())
        val forbiddenPackages = listOf("com.amwolfstein.sistrum.sync", "com.amwolfstein.sistrum.pairing")
        val forbiddenTokens =
            listOf(
                "LibrarySyncProtocol",
                "MobilePairingUseCase",
                "HiveMqPairingTransport",
                "HiveMqSyncSession",
                "MQTTSyncBroker",
                "SyncContent",
                "SyncScannerContent",
                "SyncViewModel",
                "LibrarySyncService",
                "SyncDatabase",
                "AndroidLibrarySyncStore",
                "LocalNetworkAccess",
                "SyncedLyricsRepository",
                "TrustedDesktopDiscovery",
                "PairingPreferences",
                "PairingBroadcastResolver",
            )
        for (file in productionFiles) {
            val text = file.readText()
            for (forbidden in forbiddenPackages) {
                assertFalse("${file.name} imports $forbidden", text.contains("import $forbidden") || text.contains("package $forbidden"))
            }
            for (token in forbiddenTokens) {
                assertFalse("${file.name} still mentions $token", text.contains(token))
            }
        }
        for (relative in listOf(
            "mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/sync",
            "mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/pairing",
            "mobile/sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/sync",
            "mobile/sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/pairing",
            "mobile/androidApp/src/test/kotlin/com/amwolfstein/sistrum/sync",
            "mobile/androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/sync",
        )) {
            assertFalse(relative, File(repoRoot(), relative).exists())
        }
        val testSources =
            listOf(
                File(moduleDir(), "src/test/kotlin"),
                File(moduleDir(), "src/androidTest/kotlin"),
            ).flatMap { root ->
                if (root.isDirectory) root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() else emptyList()
            }
        assertTrue("test sources must exist", testSources.isNotEmpty())
        assertTrue(
            "test source still declares the removed sync package",
            testSources.none { file ->
                file.useLines { lines -> lines.firstOrNull { it.startsWith("package ") } } == "package com.amwolfstein.sistrum.sync"
            },
        )
        val classes = productionClassNames()
        assertTrue("compiled production classes must exist", classes.isNotEmpty())
        assertTrue(
            "sync/pairing compiled classes still present: ${classes.filter { it.contains("/sync/") || it.contains("/pairing/") }.take(5)}",
            classes.none { it.contains("/sync/") || it.contains("/pairing/") },
        )
        for (name in forbiddenClassNames) {
            assertTrue("$name still compiled", classes.none { it.substringAfterLast('/').startsWith("$name") })
        }
    }

    @Test
    fun D_SYN_18_D_SYN_19_D_SYN_20_D_SYN_21_D_SYN_25_D_SYN_27_D_SYN_29_D_DEP_08_D_DEP_10_D_DEP_20_D_DEP_21_D_DEP_24_removed_sync_dependencies_and_manifest_permissions() {
        val sourceManifest = File(moduleDir(), "src/main/AndroidManifest.xml")
        val document = parseXml(sourceManifest)
        val activePermissions = manifestPermissions(document).filter { it.second != "remove" }.map { it.first }
        assertEquals(
            setOf(
                "android.permission.INTERNET",
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
                "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.WAKE_LOCK",
            ),
            activePermissions.toSet(),
        )
        assertTrue(
            "ACCESS_NETWORK_STATE must be explicitly removed from the merged manifest",
            manifestPermissions(document).any { it.first == "android.permission.ACCESS_NETWORK_STATE" && it.second == "remove" },
        )
        assertManifestHasNoSyncSurfaces(document)
        val merged = mergedMainManifests()
        assertTrue("expected a built merged manifest", merged.isNotEmpty())
        for (file in merged) {
            val parsed = parseXml(file)
            val permissions = manifestPermissions(parsed).map { it.first }.toSet()
            val leaked = permissions.intersect(forbiddenPermissions)
            assertTrue("${file.path} still has $leaked", leaked.isEmpty())
            assertManifestHasNoSyncSurfaces(parsed)
        }

        val gradleFiles =
            listOf(
                File(repoRoot(), "mobile/androidApp/build.gradle.kts"),
                File(repoRoot(), "mobile/sharedLogic/build.gradle.kts"),
                File(repoRoot(), "mobile/gradle/libs.versions.toml"),
            ).joinToString("\n") { it.readText().lowercase() }
        listOf("camerax", "camera-", "mlkit", "hivemq", "eddsa", "zxing", "bouncycastle", "mqtt").forEach { forbidden ->
            assertFalse("dependency catalog still contains $forbidden", gradleFiles.contains(forbidden))
        }
        val production = productionKotlinFiles().joinToString("\n") { it.readText() }
        listOf(
            "insufficient_storage",
            "_sistrum-pair._tcp",
            "sistrum://pair",
            "/mobile-sync/",
            "MQTT",
            "MQTTSyncBroker",
            "Ed25519",
            "Curve25519",
            "NsdManager",
            "HiveMq",
            "ACCESS_LOCAL_NETWORK",
            "CHANGE_WIFI_MULTICAST_STATE",
        ).forEach { token ->
            assertFalse("production source still has $token", production.contains(token))
        }
        val dex = auditApkDexes()
        assertFalse(dex.contains("Lcom/amwolfstein/sistrum/sync/"))
        assertFalse(dex.contains("Lcom/amwolfstein/sistrum/pairing/"))
        listOf("LibrarySyncService", "SyncViewModel", "SyncContent", "HiveMq", "MQTT").forEach { token ->
            assertFalse("dex still contains $token", dex.contains(token))
        }
    }

    @Test
    fun U_SET_16_U_SET_17_U_DLG_03_G_30_D_14_D_15_standalone_ui_has_no_sync_pairing_disposition() {
        val destination = File(moduleDir(), "src/main/kotlin/com/amwolfstein/sistrum/AppDestination.kt").readText()
        assertFalse(destination.contains("SettingsSync"))
        assertFalse(destination.contains("SettingsSyncScanner"))
        val settings = File(moduleDir(), "src/main/kotlin/com/amwolfstein/sistrum/ui/screens/SettingsContent.kt").readText()
        assertFalse(settings.contains("settings_sync"))
        assertFalse(settings.contains("onSyncSelected"))
        val allProduction = productionKotlinFiles().joinToString("\n") { it.readText() }
        listOf(
            "R.string.settings_sync",
            "R.string.sync_title",
            "R.string.sync_add_device",
            "SyncContent(",
            "SyncScannerContent(",
            "PairingRequestModal",
            "MobileDevicesSettingsView",
            "MobileLibrarySyncView",
            "sync_empty_title",
            "sync_scan_title",
        ).forEach { token -> assertFalse("standalone UI still references $token", allProduction.contains(token)) }
        val classes = productionClassNames()
        listOf("SyncContent", "SyncScannerContent", "PairingRequestModal", "MobileDevicesSettingsView", "MobileLibrarySyncView")
            .forEach { name ->
                assertTrue("$name still compiled", classes.none { it.substringAfterLast('/').startsWith(name) })
            }
        // The removed sync settings row is replaced by the local library scan entry.
        val librarySettings = File(moduleDir(), "src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibrarySettingsContent.kt").readText()
        assertTrue(librarySettings.contains("onSync"))
        assertTrue(librarySettings.contains("library_sync_library"))

        val stringFiles =
            File(moduleDir(), "src/main/res")
                .listFiles()
                .orEmpty()
                .filter { it.name.startsWith("values") }
                .map { File(it, "strings.xml") }
                .filter { it.isFile }
        assertTrue("localized string resources must exist", stringFiles.isNotEmpty())
        for (file in stringFiles) {
            val text = file.readText()
            val label = file.parentFile?.name ?: file.name
            assertFalse("$label still has removed sync strings", text.contains("name=\"sync_"))
            assertFalse("$label still has settings_sync", text.contains("name=\"settings_sync\""))
            assertFalse("$label still has playlist_sync_failed", text.contains("name=\"playlist_sync_failed\""))
        }
    }

    @Test
    fun D_SYN_36_D_DEP_13_D_DEP_22_D_DEP_27_standalone_network_audit_has_only_approved_hosts_and_permissions() {
        val hosts = linkedMapOf<String, MutableSet<String>>()
        for (file in productionKotlinFiles()) {
            val text = file.readText()
            Regex("""https?://([A-Za-z0-9.-]+)""").findAll(text).forEach { match ->
                hosts.getOrPut(match.groupValues[1].lowercase()) { mutableSetOf() }.add(file.name)
            }
        }
        // XML namespace identifiers in the lyrics parsers are not contacted hosts.
        val xmlNamespaces = setOf("www.w3.org", "www.example.com")
        val unexpected = hosts.keys - approvedHosts - xmlNamespaces
        assertTrue("unexpected network hosts: $unexpected", unexpected.isEmpty())
        assertTrue(hosts.keys.containsAll(setOf("musicbrainz.org")))
        val production = productionKotlinFiles().joinToString("\n") { it.readText() }
        listOf(
            "telemetry",
            "firebase",
            "crashlytics",
            "sentry",
            "amplitude",
            "mixpanel",
            "appsflyer",
            "admob",
            "play-services-ads",
            "mobile-sync",
            "_sistrum-pair",
            "account.sistrum",
            "sync.sistrum",
        ).forEach { token ->
            assertFalse("production source still has $token", production.contains(token, ignoreCase = true))
        }
        val gradle =
            listOf(
                File(repoRoot(), "mobile/androidApp/build.gradle.kts"),
                File(repoRoot(), "mobile/sharedLogic/build.gradle.kts"),
                File(repoRoot(), "mobile/gradle/libs.versions.toml"),
            ).joinToString("\n") { it.readText().lowercase() }
        listOf(
            "firebase",
            "crashlytics",
            "sentry",
            "amplitude",
            "mixpanel",
            "appsflyer",
            "admob",
            "play-services-ads",
            "telemetry",
        ).forEach { token -> assertFalse("telemetry/ads dependency present: $token", gradle.contains(token)) }

        // Plugins can only reach their manifest allowlist; redirect handling stays bounded.
        checkPluginUri("https://lrclib.net/api/get", setOf("lrclib.net"), requireHttps = true)
        checkPluginUri("https://lrc.red/lyrics", setOf("lrc.red"), requireHttps = true)
        checkPluginUri("https://www.wikidata.org/wiki/Q1", setOf("www.wikidata.org"), requireHttps = true)
        assertThrowsIllegalArgument { checkPluginUri("https://evil.example/steal", setOf("lrclib.net"), requireHttps = true) }
        assertThrowsIllegalArgument { checkPluginUri("http://lrclib.net/api/get", setOf("lrclib.net"), requireHttps = true) }
        assertThrowsIllegalArgument { checkPluginUri("https://lrclib.net:8443/api/get", setOf("lrclib.net"), requireHttps = true) }
        val lrclib = File(repoRoot(), "plugins/LyricsPlugins.bundle/lrclib/plugin.json").readText()
        assertTrue(lrclib.contains("\"allowed_hosts\": [\"lrclib.net\"]"))
        val lrcRed = File(repoRoot(), "plugins/LyricsPlugins.bundle/lrc-red/plugin.json").readText()
        assertTrue(lrcRed.contains("\"allowed_hosts\": [\"lrc.red\"]"))
        val wikimedia = File(repoRoot(), "plugins/ArtistArtworkPlugins.bundle/wikimedia/plugin.json").readText()
        assertTrue(wikimedia.contains("\"allowed_hosts\": [\"www.wikidata.org\", \"commons.wikimedia.org\"]"))
        val lyricsHttp = File(moduleDir(), "src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPluginHttp.kt").readText()
        assertTrue(lyricsHttp.contains("require(redirects < 4)"))
        val artworkHttp =
            File(moduleDir(), "src/main/kotlin/com/amwolfstein/sistrum/artistartwork/ArtistArtworkPluginService.kt").readText()
        assertTrue(artworkHttp.contains("require(redirects < 4)"))

        val manifests = listOf(File(moduleDir(), "src/main/AndroidManifest.xml")) + mergedMainManifests()
        assertTrue(manifests.isNotEmpty())
        for (manifest in manifests) {
            val permissions = manifestPermissions(parseXml(manifest)).filter { it.second != "remove" }.map { it.first }.toSet()
            assertTrue(
                "${manifest.path} still has camera/microphone/location: $permissions",
                permissions.intersect(forbiddenPermissions).isEmpty(),
            )
        }
    }

    // Replacements for the removed LocalNetworkAccessTest (T023 removes the LAN permission gate).
    @Test
    fun localNetworkAccessPermissionIsNotDeclaredOrUsedByStandaloneApp() {
        val manifest = parseXml(File(moduleDir(), "src/main/AndroidManifest.xml"))
        val active = manifestPermissions(manifest).filter { it.second != "remove" }.map { it.first }
        assertFalse(active.contains("android.permission.ACCESS_LOCAL_NETWORK"))
        assertFalse(active.contains("android.permission.CHANGE_WIFI_MULTICAST_STATE"))
        val sources = productionKotlinFiles().joinToString("\n") { it.readText() }
        assertFalse(sources.contains("LocalNetworkAccess"))
        assertFalse(sources.contains("localNetworkAccessState"))
    }

    @Test
    fun initialRequestAndRetryableDenialOfferThePermissionDialogReplacedByLocalScan() {
        val production = productionKotlinFiles()
        assertTrue(production.none { it.name == "SyncScannerContent.kt" })
        assertTrue(production.none { it.name == "SyncContent.kt" })
        val sources = production.joinToString("\n") { it.readText() }
        assertFalse(sources.contains("sync_local_network_allow"))
        assertFalse(sources.contains("sync_scan_title"))
        val librarySettings = File(moduleDir(), "src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibrarySettingsContent.kt").readText()
        assertTrue(librarySettings.contains("library_sync_library"))
    }

    @Test
    fun permanentDenialOffersSettingsInsteadOfRequestingAgainReplacedByNoPermissionGate() {
        val settings = File(moduleDir(), "src/main/kotlin/com/amwolfstein/sistrum/ui/screens/SettingsContent.kt").readText()
        assertFalse(settings.contains("sync_local_network_settings"))
        assertFalse(settings.contains("settings_sync"))
        val sources = productionKotlinFiles().joinToString("\n") { it.readText() }
        assertFalse(sources.contains("LocalNetworkAccess.Required"))
        assertFalse(sources.contains("LocalNetworkAccess.Settings"))
    }

    // Replacements for the removed PlaylistReconciliationHostTest (local playlists are authoritative).
    @Test
    fun localPlaylistArtworkFallbackTracksCurrentMembershipOrder() =
        withStorage { storage ->
            val library = LocalLibraryRepository(storage.database)
            val repository = LocalPlaylistRepository(storage.database, library)
            runBlocking {
                insertTracks(storage.database, "a", "b", "c")
                repository
                    .create(
                        Playlist("p", "P", createdAt = "2026-01-01T00:00:00.000Z", updatedAt = "2026-01-01T00:00:00.000Z"),
                        listOf("a", "b", "c"),
                    )
                repository.setArtwork("p", "cover-key")
                assertEquals("cover-key", repository.playlist("p")?.artworkKey)
                assertEquals(listOf("a", "b", "c", "d"), PlaylistCover.fallbackKeys(listOf("a", "b", "c", "d", "e")))
                assertEquals(listOf("a"), PlaylistCover.fallbackKeys(listOf("a", "a", "b", "c")))
            }
        }

    @Test
    fun localPlaylistRemoveTrackProjectsImmediately() =
        withStorage { storage ->
            val library = LocalLibraryRepository(storage.database)
            val repository = LocalPlaylistRepository(storage.database, library)
            runBlocking {
                insertTracks(storage.database, "a", "b", "c")
                repository
                    .create(
                        Playlist("p", "Original", createdAt = "2026-01-01T00:00:00.000Z", updatedAt = "2026-01-01T00:00:00.000Z"),
                        listOf("a", "b", "c"),
                    )
                repository.removeTracks("p", listOf("b"))
                assertEquals(listOf("a", "c"), repository.trackIDs("p"))
            }
        }

    @Test
    fun localPlaylistEditArtworkAndDeleteCommitImmediately() =
        withStorage { storage ->
            val library = LocalLibraryRepository(storage.database)
            val repository = LocalPlaylistRepository(storage.database, library)
            runBlocking {
                insertTracks(storage.database, "a")
                repository
                    .create(
                        Playlist("p", "Original", createdAt = "2026-01-01T00:00:00.000Z", updatedAt = "2026-01-01T00:00:00.000Z"),
                        listOf("a"),
                    )
                repository.updateDetails("p", "Edited", "Description")
                repository.setArtwork("p", "a".repeat(64))
                val edited = repository.playlist("p")
                assertEquals("Edited", edited?.name)
                assertEquals("a".repeat(64), edited?.artworkKey)
                repository.deletePlaylist("p")
                assertNull(repository.playlist("p"))
            }
        }

    @Test
    fun localPlaylistChangesPersistWithoutReconciliationQueue() =
        withStorage { storage ->
            val library = LocalLibraryRepository(storage.database)
            val repository = LocalPlaylistRepository(storage.database, library)
            runBlocking {
                insertTracks(storage.database, "a", "b")
                repository
                    .create(
                        Playlist("p", "Keep", createdAt = "2026-01-01T00:00:00.000Z", updatedAt = "2026-01-01T00:00:00.000Z"),
                        listOf("a"),
                    )
                repository.updateDetails("p", "Kept", "")
                val reopened = LocalPlaylistRepository(storage.database, LocalLibraryRepository(storage.database))
                assertEquals("Kept", reopened.playlist("p")?.name)
                assertEquals(listOf("a"), reopened.trackIDs("p"))
                assertFalse(
                    storage.database.openHelper.readableDatabase
                        .tableExists("playlist_mutations"),
                )
            }
        }

    @Test
    fun localPlaylistMoveMergesInOrderAndHonorsScope() =
        withStorage { storage ->
            val library = LocalLibraryRepository(storage.database)
            val repository = LocalPlaylistRepository(storage.database, library)
            runBlocking {
                insertTracks(storage.database, "a", "b", "c", "d", "x", "y")
                repository
                    .create(
                        Playlist("p", "P", createdAt = "2026-01-01T00:00:00.000Z", updatedAt = "2026-01-01T00:00:00.000Z"),
                        listOf("a", "b", "c"),
                    )
                repository
                    .create(
                        Playlist("q", "Q", createdAt = "2026-01-01T00:00:00.000Z", updatedAt = "2026-01-01T00:00:00.000Z"),
                        listOf("x", "y"),
                    )
                repository.appendTracks("p", listOf("d"))
                repository.moveTrack("p", "d", after = "a", before = "c")
                assertEquals(listOf("a", "b", "d", "c"), repository.trackIDs("p"))
                assertEquals(listOf("x", "y"), repository.trackIDs("q"))
            }
        }

    @Test
    fun stagedArtworkRejectsMissingAndCorruptFilesReplacedByLocalArtworkChecks() =
        withStorage { storage ->
            val library = LocalLibraryRepository(storage.database)
            val repository = LocalPlaylistRepository(storage.database, library)
            runBlocking {
                insertTracks(storage.database, "a")
                repository
                    .create(Playlist("p", "P", createdAt = "2026-01-01T00:00:00.000Z", updatedAt = "2026-01-01T00:00:00.000Z"), listOf("a"))
                try {
                    repository.setArtwork("missing", "key")
                    fail("missing playlist must be rejected")
                } catch (error: PlaylistException) {
                    assertEquals("notFound", error.error.raw)
                }
                assertEquals(emptyList<String>(), PlaylistCover.fallbackKeys(listOf("", "")))
                assertEquals(listOf("a"), PlaylistCover.fallbackKeys(listOf("a", "b", "c")))
            }
        }

    @Test
    fun artworkUploadsBeforeSetArtworkMutationBatchReplacedByLocalArtworkWrite() =
        withStorage { storage ->
            val library = LocalLibraryRepository(storage.database)
            val repository = LocalPlaylistRepository(storage.database, library)
            runBlocking {
                insertTracks(storage.database, "a", "b")
                repository
                    .create(
                        Playlist("favs", "Favorites", createdAt = "2026-01-01T00:00:00.000Z", updatedAt = "2026-01-01T00:00:00.000Z"),
                        listOf("a"),
                    )
                repository
                    .create(
                        Playlist("p", "P", createdAt = "2026-01-01T00:00:00.000Z", updatedAt = "2026-01-01T00:00:00.000Z"),
                        listOf("a", "b"),
                    )
                storage.database.openHelper.writableDatabase
                    .execSQL("UPDATE tracks SET is_favorite=1 WHERE id='a'")
                assertEquals(listOf("a"), repository.trackIDs(FavoritesPlaylistID))
                val ranks = PlaylistOrdering.appended(null, 2)
                assertEquals(2, ranks.size)
                assertTrue(ranks[0] < ranks[1])
                repository.setArtwork("p", "custom-cover")
                assertEquals("custom-cover", repository.playlist("p")?.artworkKey)
            }
        }

    @Test
    fun offline_local_library_lyrics_and_playback_work_from_local_files_only() =
        withStorage { storage ->
            val music = tempDir("standalone-offline")
            try {
                val audio = File(music, "Song.flac").apply { writeBytes("fLaC-local-file".toByteArray()) }
                File(music, "Song.lrc").writeText("[00:01.00]offline line")
                val library = LocalLibraryRepository(storage.database)
                library.addFolder(WatchedFolder("offline-music", music.path), "grant".toByteArray())
                storage.database.openHelper.writableDatabase.execSQL(
                    "INSERT INTO tracks (id,path,title,sort_title,mtime,created_at,updated_at) VALUES (?,?,?,?,0,'2026-01-01','2026-01-01')",
                    arrayOf<Any?>("offline", audio.path, "Song", "song"),
                )

                val playbackLibrary = LocalPlaybackLibrary(app, library, DiskArtworkCache(File(music, "artwork")))
                val item = runBlocking { playbackLibrary.item("offline") }
                assertNotNull("local track resolves for playback", item)
                assertEquals(audio.absolutePath, item!!.audioPath)
                assertTrue("local audio file exists", File(item.audioPath).isFile)

                val queue = PlaybackQueue()
                queue.play(PlaybackRequest(listOf(item.trackId)))
                assertEquals("offline", queue.snapshot().currentTrackId)

                val lyric = runBlocking { LyricsLibraryService(library, FilesystemLocalLyricsFiles()).resolve("offline") }
                assertNotNull("local sidecar lyrics resolve without plugins", lyric)
                assertEquals("[00:01.00]offline line", lyric!!.content)
                assertEquals("local-lrc", lyric.source)
            } finally {
                music.deleteRecursively()
            }
        }

    @Test
    fun localSmartPlaylistRulesRoundTripAndValidate() {
        val config = SmartPlaylistConfig.Favorites
        config.validate()
        val decoded = SmartPlaylistJson.decode(SmartPlaylistJson.encode(config))
        assertEquals(true, decoded.liveUpdating)
        assertEquals(config.root.ruleCount, decoded.root.ruleCount)
        assertTrue(decoded.dependsOnFavorites)
        try {
            SmartPlaylistConfig(
                root =
                    com.amwolfstein.sistrum.smart
                        .SmartRuleGroup(),
            ).validate()
            fail("empty rules must be rejected")
        } catch (error: com.amwolfstein.sistrum.smart.SmartPlaylistException) {
            assertEquals("noRules", error.error.raw)
        }
    }

    private fun <T> withStorage(block: suspend (SistrumStorage) -> T): T =
        runBlocking {
            val folder = tempDir("standalone-local")
            val storage = SistrumStorage(app, folder, development = false, ioDispatcher = Dispatchers.IO)
            try {
                storage.start()
                assertEquals(StorageStatus.Ready, storage.status.value)
                block(storage)
            } finally {
                storage.close()
                folder.deleteRecursively()
            }
        }

    private suspend fun insertTracks(
        db: com.amwolfstein.sistrum.library.storage.SistrumDatabase,
        vararg ids: String,
    ) {
        val writable = db.openHelper.writableDatabase
        for (id in ids) {
            writable.execSQL(
                "INSERT OR IGNORE INTO tracks (id,path,title,sort_title,mtime,created_at,updated_at) VALUES (?,?,?,?,0,'2026-01-01','2026-01-01')",
                arrayOf<Any?>(id, "/Music/$id.flac", id, id),
            )
        }
    }

    private fun tempDir(prefix: String): File =
        File(System.getProperty("java.io.tmpdir"), "$prefix-${System.nanoTime()}").apply { mkdirs() }

    private fun testJpeg(): ByteArray {
        val image = BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        graphics.color = java.awt.Color(80, 140, 200)
        graphics.fillRect(0, 0, 40, 30)
        graphics.dispose()
        return ByteArrayOutputStream().use { output ->
            assertTrue(ImageIO.write(image, "jpg", output))
            output.toByteArray()
        }
    }

    private fun moduleDir(): File = File(repoRoot(), "mobile/androidApp")

    private fun productionKotlinFiles(): List<File> {
        val roots =
            listOf(
                File(moduleDir(), "src/main/kotlin"),
                File(repoRoot(), "mobile/sharedLogic/src/main/kotlin"),
            )
        return roots.flatMap { root ->
            root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        }
    }

    private fun productionClassNames(): List<String> {
        val base = File(moduleDir(), "build/intermediates/built_in_kotlinc")
        if (!base.isDirectory) return emptyList()
        val roots =
            base
                .walkTopDown()
                .filter {
                    it.isDirectory && it.name == "classes" && it.parentFile?.name?.matches(Regex("compile(Dev|Prod)DebugKotlin")) == true
                }.toList()
        return roots.flatMap { root ->
            root
                .walkTopDown()
                .filter { it.isFile && it.name.endsWith(".class") }
                .map { file ->
                    root
                        .toPath()
                        .relativize(file.toPath())
                        .toString()
                        .replace(File.separatorChar, '/')
                }.toList()
        }
    }

    private fun auditApkDexes(): String {
        val apk = File(moduleDir(), "build/outputs/apk/dev/debug/androidApp-dev-debug.apk")
        assertTrue("built dev debug APK is required for the dex audit: ${apk.path}", apk.isFile)
        val strings = StringBuilder()
        ZipFile(apk).use { zip ->
            val dexEntries =
                zip
                    .entries()
                    .asSequence()
                    .filter { it.name.matches(Regex("classes\\d*\\.dex")) }
                    .toList()
            assertTrue("APK has no dex files", dexEntries.isNotEmpty())
            for (entry in dexEntries) {
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                strings.append(String(bytes, Charsets.ISO_8859_1))
            }
        }
        return strings.toString()
    }

    private fun parseXml(file: File) =
        DocumentBuilderFactory
            .newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(file)

    private fun manifestPermissions(document: org.w3c.dom.Document): List<Pair<String, String?>> {
        val android = "http://schemas.android.com/apk/res/android"
        val tools = "http://schemas.android.com/tools"
        val nodes = document.getElementsByTagName("uses-permission")
        return buildList {
            for (index in 0 until nodes.length) {
                val element = nodes.item(index) as org.w3c.dom.Element
                val name = element.getAttributeNS(android, "name")
                val node = element.getAttributeNS(tools, "node").takeIf { it.isNotBlank() }
                if (name.isNotBlank()) add(name to node)
            }
        }
    }

    private fun mergedMainManifests(): List<File> {
        val intermediates = File(moduleDir(), "build/intermediates")
        if (!intermediates.isDirectory) return emptyList()
        return intermediates
            .walkTopDown()
            .filter { file ->
                file.isFile && file.name == "AndroidManifest.xml" &&
                    (
                        file.path.contains("/merged_manifest/devDebug/") || file.path.contains("/merged_manifest/prodDebug/") ||
                            file.path.contains("/merged_manifests/devDebug/") || file.path.contains("/merged_manifests/prodDebug/")
                    )
            }.toList()
    }

    private fun assertManifestHasNoSyncSurfaces(document: org.w3c.dom.Document) {
        val android = "http://schemas.android.com/apk/res/android"
        for (tag in listOf("activity", "service", "receiver", "provider")) {
            val nodes = document.getElementsByTagName(tag)
            for (index in 0 until nodes.length) {
                val element = nodes.item(index) as org.w3c.dom.Element
                val name = element.getAttributeNS(android, "name")
                assertFalse(
                    "$tag still declares sync/pairing component: $name",
                    name.contains(".sync.") || name.contains(".pairing.") || name.endsWith("LibrarySyncService"),
                )
            }
        }
        val dataNodes = document.getElementsByTagName("data")
        for (index in 0 until dataNodes.length) {
            val element = dataNodes.item(index) as org.w3c.dom.Element
            val scheme = element.getAttributeNS(android, "scheme")
            val host = element.getAttributeNS(android, "host")
            assertFalse("pairing URI filter remains: $scheme://$host", scheme == "sistrum" && (host == "pair" || host.startsWith("pair/")))
        }
    }

    private fun assertThrowsIllegalArgument(block: () -> Unit) {
        try {
            block()
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    private fun SupportSQLiteDatabase.int(sql: String): Int =
        query(sql).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    private fun SupportSQLiteDatabase.string(sql: String): String =
        query(sql).use { cursor ->
            cursor.moveToFirst()
            if (cursor.isNull(0)) "" else cursor.getString(0).orEmpty()
        }

    private fun SupportSQLiteDatabase.strings(sql: String): List<String> =
        query(sql).use { cursor ->
            buildList { while (cursor.moveToNext()) add(if (cursor.isNull(0)) "" else cursor.getString(0).orEmpty()) }
        }

    private fun SupportSQLiteDatabase.tableExists(name: String): Boolean =
        query("SELECT 1 FROM sqlite_master WHERE type='table' AND name=? LIMIT 1", arrayOf<Any?>(name)).use { it.moveToFirst() }
}
