package com.amwolfstein.sistrum.parity.device

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.result.ActivityResultLauncher
import androidx.lifecycle.Lifecycle
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.amwolfstein.sistrum.MainActivity
import com.amwolfstein.sistrum.SistrumApplication
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.analysis.AnalysisComponents
import com.amwolfstein.sistrum.library.analysis.NativeAudioAnalyzer
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.metadata.MetadataImporter
import com.amwolfstein.sistrum.library.metadata.ScanFile
import com.amwolfstein.sistrum.library.metadata.TagLibMetadataExtractor
import com.amwolfstein.sistrum.library.playlists.LocalPlaylistRepository
import com.amwolfstein.sistrum.library.playlists.Playlist
import com.amwolfstein.sistrum.library.storage.BootstrapStatus
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumDatabaseIdentity
import com.amwolfstein.sistrum.library.storage.SistrumLocalSchema
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.library.storage.StoragePaths
import com.amwolfstein.sistrum.library.storage.StorageStatus
import com.amwolfstein.sistrum.parity.support.awaitDeviceCondition
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.player.AndroidPlaybackSession
import com.amwolfstein.sistrum.player.LocalPlaybackLibrary
import com.amwolfstein.sistrum.player.PlaybackController
import com.amwolfstein.sistrum.player.PlaybackRequest
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.smart.SmartPlaylistConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID

/**
 * T024 offline acceptance scenarios on the real installed dev app/phone:
 * clean install, v13 legacy data opened through the production upgrade path in
 * an isolated directory, airplane mode with Wi-Fi off and radio restore, real
 * SAF folders and background playback through the real service.
 */
@RunWith(AndroidJUnit4::class)
class DeviceValidationTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private var currentWaitDiagnostics: String = ""

    private fun app(): SistrumApplication = context.applicationContext as SistrumApplication

    private fun waitAppReady(app: SistrumApplication): SupportSQLiteDatabase {
        val status =
            runBlocking {
                withTimeout(45_000L) {
                    app.bootstrap.status.first { it !is BootstrapStatus.Loading }
                }
            }
        assertEquals("app bootstrap must be ready: $status", BootstrapStatus.Ready, status)
        return app.storage.database.openHelper.readableDatabase
    }

    @Test
    fun M001_cleanInstall() {
        assertEquals("com.amwolfstein.sistrum.dev", context.packageName)
        val app = app()
        val database = waitAppReady(app)
        assertEquals(16, database.int("PRAGMA user_version"))
        assertEquals(SistrumDatabaseIdentity.ApplicationId, database.int("PRAGMA application_id"))
        assertEquals(
            SistrumLocalSchema.migrations.map { it.version },
            database.strings("SELECT version FROM schema_migrations ORDER BY version").map { it.toInt() },
        )
        assertEquals(
            0,
            database.int(
                "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND (" +
                    "name LIKE 'sync_%' OR name IN ('playlist_mutations','local_playlists','playlist_artwork_staging') " +
                    "OR name LIKE 'library_search_fts%')",
            ),
        )
        assertFalse("a clean install has no legacy sync database", context.getDatabasePath("library-sync.db").exists())
        assertTrue(File(StoragePaths.databaseFile(context.filesDir, development = true).path).isFile)
        val library = LocalLibraryRepository(app.storage.database)
        val state = runBlocking { library.state() }
        assertTrue(state.settings.interval.isNotBlank())
        assertTrue(state.settings.artists.isNotEmpty())

        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitUntil(20_000L, "MainActivity reaches the ready app shell") {
                    var ready = false
                    scenario.onActivity { activity ->
                        ready = !activity.isFinishing &&
                            (activity.application as SistrumApplication).bootstrap.status.value is BootstrapStatus.Ready
                    }
                    ready
                }
            }
        } finally {
            cleanupPlaybackService()
        }
    }

    @Test
    fun M001_upgradeKeepsData() {
        val root = File(context.cacheDir, "t024-upgrade-${System.nanoTime()}-${UUID.randomUUID()}").apply { mkdirs() }
        val isolated =
            IsolatedStorageContext(
                base = context,
                filesDir = root,
                databaseDirectory = File(root, "databases"),
            )
        val legacyFile = isolated.getDatabasePath("library-sync.db")
        val upgradedFile = StoragePaths.databaseFile(root, development = true)
        val storage = SistrumStorage(isolated, root, development = true, ioDispatcher = Dispatchers.IO)
        try {
            seedLegacyUpgradeData(legacyFile, root)
            assertTrue("legacy v13 fixture exists in the isolated directory", legacyFile.isFile)
            assertFalse("isolated upgraded database starts absent", upgradedFile.exists())

            runBlocking { storage.start() }
            assertEquals(
                "isolated production upgrade must open: ${storage.status.value}",
                StorageStatus.Ready,
                storage.status.value,
            )
            val database = storage.database.openHelper.readableDatabase
            assertEquals(16, database.int("PRAGMA user_version"))
            assertEquals(SistrumDatabaseIdentity.ApplicationId, database.int("PRAGMA application_id"))
            assertFalse("legacy Room file is moved away after upgrade", legacyFile.exists())
            assertTrue("upgraded database lives at the production dev path", upgradedFile.isFile)
            assertEquals(
                0,
                database.int(
                    "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND (" +
                        "name LIKE 'sync_%' OR name IN ('playlist_mutations','local_playlists','provider_lyrics','playlist_artwork_staging') " +
                        "OR name LIKE 'library_search_fts%')",
                ),
            )

            val library = LocalLibraryRepository(storage.database)
            val tracks =
                runBlocking {
                    library.playbackTracks(listOf("t024-upgrade-track-1", "t024-upgrade-track-2"))
                }
            assertEquals("v13 tracks must survive the production upgrade path", 2, tracks.size)
            val one = tracks[0]
            val two = tracks[1]
            assertEquals("T024 Upgrade One", one.title)
            assertEquals("T024 Upgrade Two", two.title)
            assertEquals("T024 Upgrade Artist", one.rawArtistNames)
            assertEquals("T024 Upgrade Album", one.albumTitle)
            assertNotEquals("shared legacy audio gets a distinct alias path", one.path, two.path)
            assertTrue(
                "isolated fixture stays inside the run directory: ${one.path}",
                one.path.startsWith(root.absolutePath + File.separator),
            )
            assertTrue(
                "isolated fixture stays inside the run directory: ${two.path}",
                two.path.startsWith(root.absolutePath + File.separator),
            )
            assertTrue("upgraded track audio file is kept: ${one.path}", File(one.path).isFile)
            assertTrue("upgraded second track audio file is kept: ${two.path}", File(two.path).isFile)
            val audio = File(one.path).readBytes()
            assertTrue(audio.size > 44)
            assertEquals("RIFF", String(audio, 0, 4, Charsets.US_ASCII))
            assertTrue(File(two.path).readBytes().contentEquals(audio))

            val favorites = runBlocking { library.favorites() }
            assertEquals(true, favorites["t024-upgrade-track-1"])
            assertEquals(true, favorites["t024-upgrade-track-2"])

            val playlists = LocalPlaylistRepository(storage.database, library)
            val playlist = runBlocking { playlists.playlist("t024-upgrade-playlist") }
            assertNotNull("v13 playlist must survive", playlist)
            assertEquals("T024 Upgrade Playlist", playlist?.name)
            assertEquals(
                listOf("t024-upgrade-track-1", "t024-upgrade-track-2"),
                runBlocking { playlists.trackIDs("t024-upgrade-playlist") },
            )

            assertEquals(
                1,
                database.int(
                    "SELECT count(*) FROM listening_sessions WHERE id = 't024-upgrade-session' AND trackId = 't024-upgrade-track-1' AND listenedSeconds = 42",
                ),
            )
            assertEquals(
                1,
                database.int(
                    "SELECT count(*) FROM playback_attempts WHERE id = 't024-upgrade-attempt' AND trackId = 't024-upgrade-track-1' AND endReason = 'completed'",
                ),
            )
            assertEquals(
                1,
                database.int(
                    "SELECT count(*) FROM daily_track_listening_stats WHERE sourceDeviceId = 't024-upgrade-phone' " +
                        "AND trackId = 't024-upgrade-track-1' AND listenedSeconds = 42 AND playCount = 1",
                ),
            )
            assertEquals(
                1,
                database.int(
                    "SELECT count(*) FROM daily_playback_attempt_stats WHERE sourceDeviceId = 't024-upgrade-phone' " +
                        "AND attempts = 1 AND completed = 1 AND listenedSeconds = 42",
                ),
            )
        } finally {
            runCatching { storage.close() }
            runCatching { root.deleteRecursively() }
        }
    }

    @Test
    fun M001_airplaneMode() {
        val app = app()
        val initialAirplane = shell("settings get global airplane_mode_on").trim()
        val initialWifi = shell("settings get global wifi_on").trim()
        var fixture: LocalTrackFixture? = null
        var player: PlaybackController? = null
        try {
            waitAppReady(app)
            shell("cmd connectivity airplane-mode enable")
            waitUntil(15_000L, "airplane mode enabled") {
                shell("settings get global airplane_mode_on").trim() == "1"
            }
            assertTrue(shell("cmd connectivity airplane-mode").contains("enabled", ignoreCase = true))

            // Some phones remember "keep Wi-Fi on in airplane mode"; turn it off explicitly.
            shell("svc wifi disable")
            waitUntil(15_000L, "Wi-Fi explicitly disabled in airplane mode") {
                shell("settings get global wifi_on").trim() == "0"
            }
            waitUntil(15_000L, "airplane mode and Wi-Fi off leave no actual connectivity") {
                !hasActualConnectivity()
            }
            assertNoActualConnectivity()

            val database = waitAppReady(app)
            assertTrue(database.int("PRAGMA user_version") == 16)
            val library = LocalLibraryRepository(app.storage.database)
            assertTrue(runBlocking { library.settings().interval.isNotBlank() })

            fixture = createLocalTrack(app, "airplane")
            player = initializeRealPlayback(app)
            startPlayback(player, fixture.id)
            val firstPosition = (PlaybackService.state.value as PlaybackState.Playing).positionMs
            waitUntil(15_000L, "local playback advances offline") {
                (PlaybackService.state.value as? PlaybackState.Playing)?.positionMs?.let { it > firstPosition + 250L } == true
            }
            val later = PlaybackService.state.value as? PlaybackState.Playing
            assertNotNull("local playback keeps running offline: ${PlaybackService.state.value}", later)
            assertTrue("local playback advances offline", later!!.positionMs > firstPosition + 250L)
        } finally {
            runCatching { player?.stop() }
            waitUntilNoThrow(10_000L) { PlaybackService.state.value is PlaybackState.Idle }
            cleanupPlaybackService()
            restoreNetworkState(initialAirplane, initialWifi)
            fixture?.let { cleanupLocalFixture(app, it) }
        }
        assertEquals(initialAirplane, shell("settings get global airplane_mode_on").trim())
        assertEquals(initialWifi, shell("settings get global wifi_on").trim())
    }

    private fun activeDefaultNetwork(): String? =
        Regex("Active default network:\\s*(\\S+)")
            .find(shell("dumpsys connectivity"))
            ?.groupValues
            ?.get(1)

    private fun hasActualConnectivity(): Boolean {
        val network = activeDefaultNetwork() ?: return false
        return !network.equals("none", ignoreCase = true)
    }

    private fun assertNoActualConnectivity() {
        val defaultNetwork = activeDefaultNetwork()
        assertTrue(
            "airplane mode must leave no active default network, got: $defaultNetwork",
            defaultNetwork != null && defaultNetwork.equals("none", ignoreCase = true),
        )
        assertFalse("no actual connectivity", hasActualConnectivity())
        assertEquals("airplane mode setting", "1", shell("settings get global airplane_mode_on").trim())
        assertEquals("Wi-Fi must be off before offline playback", "0", shell("settings get global wifi_on").trim())
        assertFalse(
            "Wi-Fi status reports disabled",
            shell("cmd wifi status").contains("Wifi is enabled", ignoreCase = true),
        )
        assertTrue(
            "connectivity reports airplane mode enabled",
            shell("cmd connectivity airplane-mode").contains("enabled", ignoreCase = true),
        )
    }

    private fun restoreNetworkState(
        initialAirplane: String,
        initialWifi: String,
    ) {
        runCatching {
            if (initialAirplane == "0") {
                shell("cmd connectivity airplane-mode disable")
                waitUntilNoThrow(15_000L) { shell("settings get global airplane_mode_on").trim() == "0" }
            } else if (initialAirplane == "1") {
                shell("cmd connectivity airplane-mode enable")
                waitUntilNoThrow(15_000L) { shell("settings get global airplane_mode_on").trim() == "1" }
            }
        }.onFailure { android.util.Log.e("T024", "airplane restore failed", it) }
        runCatching {
            if (initialWifi == "1") {
                if (shell("settings get global wifi_on").trim() != "1") shell("svc wifi enable")
                waitUntilNoThrow(20_000L) {
                    shell("settings get global wifi_on").trim() == "1" &&
                        (initialAirplane != "0" || hasActualConnectivity())
                }
            } else if (initialWifi == "0") {
                if (shell("settings get global wifi_on").trim() != "0") shell("svc wifi disable")
                waitUntilNoThrow(15_000L) { shell("settings get global wifi_on").trim() == "0" }
            }
        }.onFailure { android.util.Log.e("T024", "Wi-Fi restore failed", it) }
    }

    @Test
    fun M001_realFolders() {
        val runId = "${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}"
        val folderName = "SistrumT024-$runId"
        val folderPath = "/storage/emulated/0/Music/$folderName"
        val relativePath = "${Environment.DIRECTORY_MUSIC}/$folderName"
        val fileName = "T024_Real_Folder_$runId.wav"
        val encodedFolder = Uri.encode(folderName)
        val wav = wavBytes(seconds = 1, sampleRate = 2_000)
        val app = app()
        waitAppReady(app)
        val library = LocalLibraryRepository(app.storage.database)
        val treeUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AMusic%2F$encodedFolder")
        var mediaUri: Uri? = null
        var registeredFolder: WatchedFolder? = null
        try {
            val values =
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            mediaUri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore refused creating the test WAV")
            context.contentResolver.openOutputStream(mediaUri)?.use { it.write(wav) }
                ?: error("Cannot write the test WAV through MediaStore")
            context.contentResolver.update(
                mediaUri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null,
            )
            assertTrue(
                "MediaStore test WAV is readable",
                context.contentResolver
                    .openInputStream(mediaUri)
                    ?.use { it.readBytes() }
                    ?.contentEquals(wav) == true,
            )
            val initialUri =
                Uri.parse(
                    "content://com.android.externalstorage.documents/document/primary%3AMusic%2F$encodedFolder",
                )
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitUntil(30_000L, "MainActivity library settings view model is loaded") {
                    var loaded = false
                    scenario.onActivity {
                        loaded =
                            it
                                .librarySettingsViewModelForTest()
                                .uiState.value.isLoaded
                    }
                    loaded
                }
                scenario.onActivity { activity ->
                    val field = MainActivity::class.java.getDeclaredField("libraryFolderPicker")
                    field.isAccessible = true
                    @Suppress("UNCHECKED_CAST")
                    val launcher = field.get(activity) as ActivityResultLauncher<Uri?>
                    launcher.launch(initialUri)
                }
                waitUntil(20_000L, "DocumentsUI opens $folderName (active=${activeUiTexts()})") {
                    val texts = activeUiTexts()
                    texts.any { it.contains(folderName) } && texts.any { it.contains("USE THIS FOLDER", ignoreCase = true) }
                }
                waitAndClick("USE THIS FOLDER")
                waitAndClick("ALLOW")
                waitUntil(30_000L, "SAF folder is registered after picker result") {
                    var error: String? = null
                    scenario.onActivity {
                        error =
                            it
                                .librarySettingsViewModelForTest()
                                .uiState.value.error
                    }
                    val folders = runBlocking { library.folders() }
                    val done = folders.any { it.path == folderPath }
                    if (!done) currentWaitDiagnostics = "folders=$folders error=$error"
                    done
                }
                registeredFolder = runBlocking { library.folders() }.first { it.path == folderPath }
                waitUntil(60_000L, "SAF folder scan imports the real WAV file") {
                    var error: String? = null
                    scenario.onActivity {
                        error =
                            it
                                .librarySettingsViewModelForTest()
                                .uiState.value.error
                    }
                    val folders = runBlocking { library.folders() }
                    val tracks = runBlocking { library.tracks(folderPath) }
                    val snapshot = app.libraryRuntime.service?.currentSnapshot()
                    val done =
                        folders.any { it.path == folderPath } &&
                            tracks.any { it.track.path.endsWith("/$fileName") }
                    if (!done) {
                        currentWaitDiagnostics = "folders=$folders tracks=${tracks.map { it.track.path }} " +
                            "error=$error snapshot=$snapshot issues=${snapshot?.issues} phase=${snapshot?.phase}"
                    }
                    done
                }
                val folder = registeredFolder
                val grant = runBlocking { library.folderGrants() }.first { it.id == folder.id }
                val bookmark = Uri.parse(grant.bookmark.toString(Charsets.UTF_8))
                assertEquals("com.android.externalstorage.documents", bookmark.authority)
                assertTrue(bookmark.toString().startsWith(treeUri.toString()))
                assertTrue(
                    "SAF grant is persisted for the real folder",
                    context.contentResolver.persistedUriPermissions.any {
                        it.uri == bookmark && it.isReadPermission
                    },
                )
                val track =
                    runBlocking { library.tracks(folderPath) }
                        .first { it.track.path.endsWith("/$fileName") }
                        .track
                assertEquals("$folderPath/$fileName", track.path)
                assertEquals("wav", track.format.lowercase())
                assertEquals(wav.size.toLong(), track.fileSize)
                assertTrue("TagLib read real audio properties", track.sampleRate > 0 && track.duration > 0)
            }
        } finally {
            registeredFolder?.let { folder ->
                runCatching { runBlocking { library.removeFolder(folder) } }
            }
            runCatching {
                context.contentResolver.persistedUriPermissions
                    .filter { it.uri.toString().contains(folderName) || it.uri.toString().contains(encodedFolder) }
                    .forEach { permission ->
                        runCatching {
                            context.contentResolver.releasePersistableUriPermission(
                                permission.uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                            )
                        }
                    }
            }
            runCatching { mediaUri?.let { context.contentResolver.delete(it, null, null) } }
            runCatching { deleteMediaByName(fileName) }
            runCatching {
                val deadline = SystemClock.uptimeMillis() + 10_000L
                while (SystemClock.uptimeMillis() < deadline) {
                    shell("rmdir $folderPath")
                    if (!shell("ls -d $folderPath").contains(folderName)) break
                    Thread.sleep(200L)
                }
            }
            cleanupPlaybackService()
        }
    }

    private fun deleteMediaByName(name: String) {
        val resolver = context.contentResolver
        val projection = arrayOf(MediaStore.MediaColumns._ID)
        resolver
            .query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                arrayOf(name),
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val uri =
                        android.content.ContentUris.withAppendedId(
                            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                            cursor.getLong(0),
                        )
                    resolver.delete(uri, null, null)
                }
            }
    }

    @Test
    fun M001_backgroundPlayback() {
        val app = app()
        waitAppReady(app)
        val fixture = createLocalTrack(app, "background")
        var player: PlaybackController? = null
        try {
            player = initializeRealPlayback(app)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitUntil(20_000L, "MainActivity ready before background playback") {
                    var ready = false
                    scenario.onActivity { activity ->
                        ready = !activity.isFinishing &&
                            (activity.application as SistrumApplication).bootstrap.status.value is BootstrapStatus.Ready
                    }
                    ready
                }
                startPlayback(player, fixture.id)
                val before = (PlaybackService.state.value as PlaybackState.Playing).positionMs
                scenario.moveToState(Lifecycle.State.CREATED)
                waitUntil(15_000L, "background playback position advances") {
                    val current = PlaybackService.state.value
                    current is PlaybackState.Playing && current.item.trackId == fixture.id &&
                        current.positionMs > before + 400L
                }
                val state = PlaybackService.state.value
                val playing = state as? PlaybackState.Playing
                assertNotNull("background playback stays Playing: $state", playing)
                assertEquals(fixture.id, playing!!.item.trackId)
                assertTrue("background playback position advances", playing.positionMs > before + 400L)
                assertNotNull("foreground playback service keeps its MediaSession", AndroidPlaybackSession.tokenOrNull())
                assertTrue(
                    "background playback has a live notification",
                    context
                        .getSystemService(android.app.NotificationManager::class.java)
                        .activeNotifications
                        .any { it.packageName == context.packageName },
                )
            }
        } finally {
            runCatching { player?.stop() }
            waitUntilNoThrow(10_000L) { PlaybackService.state.value is PlaybackState.Idle }
            cleanupPlaybackService()
            cleanupLocalFixture(app, fixture)
        }
    }

    @Test
    fun G_31_local_pipeline_runs_on_device() {
        val app = app()
        waitAppReady(app)
        val root = File(context.cacheDir, "t024-g31-${System.nanoTime()}").apply { mkdirs() }
        try {
            val music = File(root, "Music").apply { mkdirs() }
            val source = File(music, "sample.mp3")
            instrumentation.context.assets.open("sample.mp3").use { input ->
                source.outputStream().use { output -> input.copyTo(output) }
            }
            val storage = SistrumStorage(context, root, development = true, ioDispatcher = Dispatchers.IO)
            try {
                runBlocking { storage.start() }
                assertEquals(com.amwolfstein.sistrum.library.storage.StorageStatus.Ready, storage.status.value)
                val repository = LocalLibraryRepository(storage.database)
                val artwork = DiskArtworkCache(File(root, "artwork"))
                val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                val png =
                    try {
                        bitmap.eraseColor(Color.BLUE)
                        ByteArrayOutputStream().use { output ->
                            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                            output.toByteArray()
                        }
                    } finally {
                        bitmap.recycle()
                    }
                val artworkKey = runBlocking { artwork.save(png) }
                assertTrue(artworkKey.matches(Regex("[0-9a-f]{64}\\.png")))
                assertTrue(runBlocking { artwork.original(artworkKey)?.contentEquals(png) == true })

                val metadata =
                    runBlocking {
                        MetadataImporter(artwork = artwork, extractor = TagLibMetadataExtractor()).read(
                            ScanFile(
                                path = source.absolutePath,
                                size = source.length(),
                                mtime = source.lastModified() / 1_000,
                            ),
                        )
                    }
                val imported = LibraryPolicy.build(metadata, runBlocking { repository.settings() }, Md5LibraryIdentity::id)
                runBlocking {
                    repository.persist(imported)
                    assertTrue(repository.allTracks().any { it.id == imported.track.id })
                    repository.saveSettings(LibrarySettings(artists = listOf("|")))
                    assertEquals(listOf("|"), repository.settings().artists)
                    repository.updateFavorite(imported.track.id, true)
                }
                val playlists = LocalPlaylistRepository(storage.database, repository)
                val config = SmartPlaylistConfig.Favorites
                runBlocking {
                    playlists.create(
                        Playlist(
                            id = "t024-g31-smart",
                            name = "T024 Smart",
                            isSmart = true,
                            smartConfig = config,
                            createdAt = "2026-01-01T00:00:00.000Z",
                            updatedAt = "2026-01-01T00:00:00.000Z",
                        ),
                        emptyList(),
                    )
                    assertEquals(true, playlists.playlist("t024-g31-smart")?.smartConfig?.dependsOnFavorites)
                    assertTrue(playlists.matchingTracks(config).any { it.id == imported.track.id })
                }
                val features =
                    runBlocking {
                        NativeAudioAnalyzer().analyze(source.absolutePath, AnalysisComponents.All)
                    }
                assertTrue("real device analyzer produces finite loudness", features.loudnessLUFS.isFinite())
                assertTrue("real device analyzer produces finite tempo", features.tempo.isFinite())
            } finally {
                storage.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun seedLegacyUpgradeData(
        databaseFile: File,
        filesRoot: File,
    ) {
        val wav = wavBytes(seconds = 1, sampleRate = 8_000)
        val assetFile = File(filesRoot, "library-sync/assets/t024-upgrade.wav")
        assetFile.parentFile?.mkdirs()
        assetFile.writeBytes(wav)
        val digest =
            MessageDigest
                .getInstance("SHA-256")
                .digest(wav)
                .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        val size = wav.size.toLong()

        fun rawJson(
            title: String,
            sortTitle: String,
            trackNumber: Int,
            favorite: Boolean,
        ): String =
            """{"title":"$title","sort_title":"$sortTitle","album_id":"t024-upgrade-album","release_date":"2026","original_date":"2026","track_number":$trackNumber,"total_tracks":2,"disc_number":1,"total_discs":1,"duration":1000,"bitrate":128,"sample_rate":8000,"bit_depth":16,"format":"WAV","codec":"PCM","artwork_key":"","raw_artist_names":"T024 Upgrade Artist","raw_album_artist_names":"T024 Upgrade Artist","raw_genre_names":"","raw_composer_names":"","copyright":"","bpm":0,"label":"","isrc":"","play_count":7,"other_metadata":"{}","file_size":$size,"mtime":1767225600,"is_favorite":$favorite,"created_at":"2026-01-02T03:04:05.000Z","updated_at":"2026-01-02T03:04:05.000Z","artists":[{"name":"T024 Upgrade Artist"}],"album":{"title":"T024 Upgrade Album","sort_title":"t024 upgrade album","release_date":"2026","original_date":"2026","copyright":"","artwork_key":""},"album_artists":[{"name":"T024 Upgrade Artist"}],"genres":[],"composers":[]}"""

        databaseFile.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(databaseFile, null).use { db ->
            db.beginTransaction()
            try {
                legacyV13Statements.forEach(db::execSQL)
                db.execSQL("INSERT INTO sync_plans VALUES ('t024-plan','t024-desktop','{}','active',1)")
                for (trackId in listOf("t024-upgrade-track-1", "t024-upgrade-track-2")) {
                    db.execSQL(
                        "INSERT INTO sync_assets (planId, assetId, kind, sha256, size, relativePath) VALUES (?,?,?,?,?,?)",
                        arrayOf<Any?>(
                            "t024-plan",
                            "audio:$trackId",
                            "audio",
                            digest,
                            size,
                            "library-sync/assets/t024-upgrade.wav",
                        ),
                    )
                }
                val tracks =
                    listOf(
                        Triple("t024-upgrade-track-1", "T024 Upgrade One", rawJson("T024 Upgrade One", "t024 upgrade one", 1, true)),
                        Triple("t024-upgrade-track-2", "T024 Upgrade Two", rawJson("T024 Upgrade Two", "t024 upgrade two", 2, false)),
                    )
                tracks.forEachIndexed { index, (trackId, title, raw) ->
                    db.execSQL(
                        "INSERT INTO sync_tracks (planId, trackId, title, artists, album, albumId, artworkKey, playCount, createdAt, discNumber, trackNumber, syncOrder, rawJson) " +
                            "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        arrayOf<Any?>(
                            "t024-plan",
                            trackId,
                            title,
                            "T024 Upgrade Artist",
                            "T024 Upgrade Album",
                            "t024-upgrade-album",
                            null,
                            if (index == 0) 7 else 0,
                            "2026-01-02T03:04:05.000Z",
                            1,
                            index + 1,
                            index,
                            raw,
                        ),
                    )
                }
                val favoritesDoc =
                    """{"playlist":{"id":"favorites","name":"Favorites","description":"","artwork_key":null,"is_smart":false}}"""
                val playlistDoc =
                    """{"playlist":{"id":"t024-upgrade-playlist","name":"T024 Upgrade Playlist","description":"Survived upgrade","artwork_key":null,"is_smart":false}}"""
                db.execSQL(
                    "INSERT INTO sync_playlists VALUES (?,?,?,?,?)",
                    arrayOf<Any?>(
                        "t024-plan",
                        "favorites",
                        "Favorites",
                        """["t024-upgrade-track-1"]""",
                        favoritesDoc,
                    ),
                )
                db.execSQL(
                    "INSERT INTO sync_playlists VALUES (?,?,?,?,?)",
                    arrayOf<Any?>(
                        "t024-plan",
                        "t024-upgrade-playlist",
                        "T024 Upgrade Playlist",
                        """["t024-upgrade-track-1","t024-upgrade-track-2"]""",
                        playlistDoc,
                    ),
                )
                db.execSQL(
                    "INSERT INTO playlist_mutations VALUES (?,?,?,?,?,?)",
                    arrayOf<Any?>(
                        "t024-mutation-fav",
                        "favorites",
                        "SET_FAVORITE",
                        1767225600000L,
                        """{"track_id":"t024-upgrade-track-2","is_favorite":true}""",
                        "pending",
                    ),
                )
                db.execSQL(
                    "INSERT INTO listening_sessions VALUES (?,?,?,?,?,?,?)",
                    arrayOf<Any?>(
                        "t024-upgrade-session",
                        "t024-upgrade-phone",
                        "t024-upgrade-track-1",
                        1797249600000L,
                        1797249642000L,
                        42,
                        1,
                    ),
                )
                db.execSQL(
                    "INSERT INTO playback_attempts VALUES (?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(
                        "t024-upgrade-attempt",
                        "t024-upgrade-phone",
                        "t024-upgrade-track-1",
                        1797249600000L,
                        1797249642000L,
                        0,
                        42,
                        "completed",
                    ),
                )
                db.execSQL(
                    "INSERT INTO daily_track_listening_stats VALUES (?,?,?,?,?)",
                    arrayOf<Any?>("t024-upgrade-phone", "2026-12-14", "t024-upgrade-track-1", 42, 1),
                )
                db.execSQL(
                    "INSERT INTO daily_playback_attempt_stats VALUES (?,?,?,?,?,?,?)",
                    arrayOf<Any?>("t024-upgrade-phone", "2026-12-14", 1, 1, 0, 0, 42),
                )
                db.execSQL(
                    "INSERT INTO library_search_fts VALUES ('t024-plan','track','t024-upgrade-track-1','T024 Upgrade One')",
                )
                db.execSQL("PRAGMA user_version = 13")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    private val legacyV13Statements =
        listOf(
            "CREATE TABLE IF NOT EXISTS `sync_plans` (`planId` TEXT NOT NULL, `desktopId` TEXT NOT NULL, `manifestJson` TEXT NOT NULL, `state` TEXT NOT NULL, `active` INTEGER NOT NULL, PRIMARY KEY(`planId`))",
            "CREATE TABLE IF NOT EXISTS `sync_assets` (`planId` TEXT NOT NULL, `assetId` TEXT NOT NULL, `kind` TEXT NOT NULL, `sha256` TEXT NOT NULL, `size` INTEGER NOT NULL, `relativePath` TEXT, PRIMARY KEY(`planId`, `assetId`))",
            "CREATE TABLE IF NOT EXISTS `sync_tracks` (`planId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `title` TEXT NOT NULL, `artists` TEXT NOT NULL, `album` TEXT NOT NULL, `albumId` TEXT NOT NULL, `artworkKey` TEXT, `playCount` INTEGER NOT NULL, `createdAt` TEXT NOT NULL, `discNumber` INTEGER NOT NULL, `trackNumber` INTEGER NOT NULL, `syncOrder` INTEGER NOT NULL, `rawJson` TEXT NOT NULL, PRIMARY KEY(`planId`, `trackId`))",
            "CREATE TABLE IF NOT EXISTS `sync_playlists` (`planId` TEXT NOT NULL, `playlistId` TEXT NOT NULL, `name` TEXT NOT NULL, `trackIdsJson` TEXT NOT NULL, `rawJson` TEXT NOT NULL, PRIMARY KEY(`planId`, `playlistId`))",
            "CREATE VIRTUAL TABLE IF NOT EXISTS `library_search_fts` USING FTS4(`planId` TEXT NOT NULL, `entityType` TEXT NOT NULL, `entityId` TEXT NOT NULL, `content` TEXT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS `playlist_mutations` (`mutationId` TEXT NOT NULL, `playlistId` TEXT NOT NULL, `operation` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `payloadJson` TEXT NOT NULL, `state` TEXT NOT NULL, PRIMARY KEY(`mutationId`))",
            "CREATE TABLE IF NOT EXISTS `local_playlists` (`playlistId` TEXT NOT NULL, `name` TEXT NOT NULL, `mutationId` TEXT NOT NULL, `syncState` TEXT NOT NULL, `artworkSha256` TEXT, PRIMARY KEY(`playlistId`))",
            "CREATE TABLE IF NOT EXISTS `playlist_artwork_staging` (`sha256` TEXT NOT NULL, `mime` TEXT NOT NULL, `size` INTEGER NOT NULL, `relativePath` TEXT NOT NULL, PRIMARY KEY(`sha256`))",
            "CREATE TABLE IF NOT EXISTS `sync_documents` (`planId` TEXT NOT NULL, `kind` TEXT NOT NULL, `documentKey` TEXT NOT NULL, `rawJson` TEXT NOT NULL, PRIMARY KEY(`planId`, `kind`, `documentKey`))",
            "CREATE TABLE IF NOT EXISTS `provider_lyrics` (`trackId` TEXT NOT NULL, `content` TEXT NOT NULL, `source` TEXT NOT NULL, `format` TEXT, `credit` TEXT, PRIMARY KEY(`trackId`))",
            "CREATE TABLE IF NOT EXISTS `listening_sessions` (`id` TEXT NOT NULL, `sourceDeviceId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `startedAt` INTEGER NOT NULL, `endedAt` INTEGER NOT NULL, `listenedSeconds` INTEGER NOT NULL, `qualifiedPlay` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `playback_attempts` (`id` TEXT NOT NULL, `sourceDeviceId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `startedAt` INTEGER NOT NULL, `endedAt` INTEGER NOT NULL, `startPositionMs` INTEGER NOT NULL, `listenedSeconds` INTEGER NOT NULL, `endReason` TEXT, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `daily_track_listening_stats` (`sourceDeviceId` TEXT NOT NULL, `localDate` TEXT NOT NULL, `trackId` TEXT NOT NULL, `listenedSeconds` INTEGER NOT NULL, `playCount` INTEGER NOT NULL, PRIMARY KEY(`sourceDeviceId`, `localDate`, `trackId`))",
            "CREATE TABLE IF NOT EXISTS `daily_playback_attempt_stats` (`sourceDeviceId` TEXT NOT NULL, `localDate` TEXT NOT NULL, `attempts` INTEGER NOT NULL, `completed` INTEGER NOT NULL, `skipped` INTEGER NOT NULL, `stopped` INTEGER NOT NULL, `listenedSeconds` INTEGER NOT NULL, PRIMARY KEY(`sourceDeviceId`, `localDate`))",
            "CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)",
            "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES(42, 'd6b7a979dcd3c8fa83aa4ced1784f2da')",
        )

    private class IsolatedStorageContext(
        base: Context,
        private val filesDir: File,
        private val databaseDirectory: File,
    ) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getFilesDir(): File = filesDir

        override fun getDatabasePath(name: String): File =
            (if (File(name).isAbsolute) File(name) else File(databaseDirectory, name)).apply { parentFile?.mkdirs() }
    }

    private data class LocalTrackFixture(
        val id: String,
        val folder: WatchedFolder,
        val file: File,
    )

    private fun createLocalTrack(
        app: SistrumApplication,
        name: String,
    ): LocalTrackFixture {
        val folderDir = File(app.filesDir, "t024-$name-${System.nanoTime()}").apply { mkdirs() }
        val file = File(folderDir, "$name.wav")
        file.writeBytes(wavBytes(seconds = 12, sampleRate = 8_000))
        val folder = WatchedFolder("t024-folder-$name-${System.nanoTime()}", folderDir.absolutePath)
        val repository = LocalLibraryRepository(app.storage.database)
        val imported =
            runBlocking {
                repository.addFolder(folder, "t024-folder".toByteArray())
                val metadata =
                    MetadataRead(
                        track =
                            Track(
                                path = file.absolutePath,
                                title = "T024 $name",
                                albumTitle = "T024 Album",
                                duration = 12_000,
                                sampleRate = 8_000,
                                bitDepth = 16,
                                format = "WAV",
                                codec = "PCM",
                                rawArtistNames = "T024 Artist",
                                fileSize = file.length(),
                                mtime = file.lastModified() / 1_000,
                            ),
                        album = Album(title = "T024 Album"),
                    )
                LibraryPolicy.build(metadata, repository.settings(), Md5LibraryIdentity::id).also {
                    repository.persist(it)
                }
            }
        return LocalTrackFixture(imported.track.id, folder, file)
    }

    private fun cleanupLocalFixture(
        app: SistrumApplication,
        fixture: LocalTrackFixture,
    ) {
        val error =
            runCatching {
                runBlocking { LocalLibraryRepository(app.storage.database).removeFolder(fixture.folder) }
            }.exceptionOrNull()
        if (error != null) {
            android.util.Log.e("T024", "repository fixture cleanup failed", error)
            runCatching {
                val db = app.storage.database.openHelper.writableDatabase
                db.execSQL("DELETE FROM tracks WHERE id = ?", arrayOf<Any?>(fixture.id))
                db.execSQL("DELETE FROM folders WHERE id = ?", arrayOf<Any?>(fixture.folder.id))
            }
        }
        fixture.file.parentFile?.deleteRecursively()
    }

    private fun initializeRealPlayback(app: SistrumApplication): PlaybackController {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
        ) {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName,
                "android.permission.POST_NOTIFICATIONS",
            )
        }
        val artworkDir = File(StoragePaths.dataDirectory(context.filesDir, development = true), "artwork")
        val library =
            LocalPlaybackLibrary(
                context = context,
                repository = LocalLibraryRepository(app.storage.database),
                artwork = DiskArtworkCache(artworkDir),
            )
        AndroidPlaybackSession.clear()
        AndroidPlaybackRuntime.initialize(context, library)
        val player = AndroidPlaybackRuntime.controller()
        if (PlaybackService.state.value !is PlaybackState.Idle) {
            player.stop()
            waitUntil(10_000L, "playback is idle before the scenario starts") {
                PlaybackService.state.value is PlaybackState.Idle
            }
        }
        return player
    }

    private fun startPlayback(
        player: PlaybackController,
        trackId: String,
    ) {
        player.play(PlaybackRequest(listOf(trackId), 0))
        waitUntil(15_000L, "playback starts through the real controller and service") {
            val state = PlaybackService.state.value
            state is PlaybackState.Playing && state.item.trackId == trackId
        }
    }

    private fun cleanupPlaybackService() {
        runCatching { context.stopService(Intent(context, PlaybackService::class.java)) }
        waitUntilNoThrow(10_000L) {
            PlaybackService.state.value is PlaybackState.Idle && AndroidPlaybackSession.tokenOrNull() == null
        }
    }

    private fun shell(command: String): String {
        val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
    }

    private fun activeUiTexts(): List<String> {
        val texts = mutableListOf<String>()
        collectUiTexts(instrumentation.uiAutomation.rootInActiveWindow, texts)
        return texts
    }

    private fun collectUiTexts(
        node: AccessibilityNodeInfo?,
        out: MutableList<String>,
    ) {
        if (node == null || out.size >= 120) return
        node.text
            ?.toString()
            ?.takeIf { it.isNotBlank() }
            ?.let { out += it }
        node.contentDescription
            ?.toString()
            ?.takeIf { it.isNotBlank() }
            ?.let { out += it }
        for (index in 0 until node.childCount) collectUiTexts(node.getChild(index), out)
    }

    private fun findUiNode(
        node: AccessibilityNodeInfo?,
        label: String,
        depth: Int = 0,
    ): AccessibilityNodeInfo? {
        if (node == null || depth > 80) return null
        val target = label.lowercase()
        val text =
            node.text
                ?.toString()
                .orEmpty()
                .lowercase()
        val description =
            node.contentDescription
                ?.toString()
                .orEmpty()
                .lowercase()
        val resource = node.viewIdResourceName.orEmpty()
        if (text == target || description == target || resource == label ||
            resource.endsWith("action_button") && label.equals("USE THIS FOLDER", ignoreCase = true)
        ) {
            return node
        }
        for (index in 0 until node.childCount) {
            val found = findUiNode(node.getChild(index), label, depth + 1)
            if (found != null) return found
        }
        return null
    }

    /** Finds a node that exists and has non-empty screen bounds, so a tap can actually land. */
    private fun actionableUiNode(label: String): AccessibilityNodeInfo? {
        val node = findUiNode(instrumentation.uiAutomation.rootInActiveWindow, label) ?: return null
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        return node.takeIf { bounds.width() > 0 && bounds.height() > 0 }
    }

    private fun clickUiLabel(label: String): Boolean {
        val node = actionableUiNode(label) ?: return false
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val x = bounds.exactCenterX()
        val y = bounds.exactCenterY()
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(downTime, downTime + 60L, MotionEvent.ACTION_UP, x, y, 0)
        val injected =
            try {
                instrumentation.uiAutomation.injectInputEvent(down, true) &&
                    instrumentation.uiAutomation.injectInputEvent(up, true)
            } catch (_: Throwable) {
                false
            } finally {
                down.recycle()
                up.recycle()
            }
        if (!injected) shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
        return true
    }

    /** Waits for an actionable control, taps it once, and fails unless the tap was attempted. */
    private fun waitAndClick(
        label: String,
        timeoutMs: Long = 20_000L,
    ) {
        var tapAttempted = false
        waitUntil(
            timeoutMs,
            "UI control '$label' did not become actionable or the tap was not attempted (active=${activeUiTexts()})",
        ) {
            if (tapAttempted) return@waitUntil true
            if (actionableUiNode(label) == null) return@waitUntil false
            tapAttempted = clickUiLabel(label)
            tapAttempted
        }
    }

    private fun waitUntil(
        timeoutMs: Long,
        message: String,
        condition: () -> Boolean,
    ) {
        currentWaitDiagnostics = ""
        com.amwolfstein.sistrum.parity.support.awaitDeviceConditionReporting(
            timeoutMs,
            pollMs = 100,
            condition = condition,
            message = {
                "Timed out waiting for $message${if (currentWaitDiagnostics.isNotBlank()) " ($currentWaitDiagnostics)" else ""}"
            },
        )
    }

    private fun waitUntilNoThrow(
        timeoutMs: Long,
        condition: () -> Boolean,
    ) {
        com.amwolfstein.sistrum.parity.support
            .awaitDeviceConditionOrNull(timeoutMs, condition, pollMs = 100)
    }

    private fun wavBytes(
        seconds: Int,
        sampleRate: Int,
    ): ByteArray {
        val data = seconds * sampleRate * 2
        val header =
            ByteBuffer
                .allocate(44)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray())
                .putInt(36 + data)
                .put("WAVEfmt ".toByteArray())
                .putInt(16)
                .putShort(1)
                .putShort(1)
                .putInt(sampleRate)
                .putInt(sampleRate * 2)
                .putShort(2)
                .putShort(16)
                .put("data".toByteArray())
                .putInt(data)
        val bytes = ByteArray(44 + data)
        System.arraycopy(header.array(), 0, bytes, 0, 44)
        return bytes
    }

    private fun SupportSQLiteDatabase.int(sql: String): Int =
        query(sql).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    private fun SupportSQLiteDatabase.strings(sql: String): List<String> =
        query(sql).use { cursor ->
            buildList { while (cursor.moveToNext()) add(if (cursor.isNull(0)) "" else cursor.getString(0).orEmpty()) }
        }
}
