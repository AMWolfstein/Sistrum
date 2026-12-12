package me.misa198.airmedy.parity.playlists

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import me.misa198.airmedy.domain.ArtworkSize
import me.misa198.airmedy.domain.Track
import me.misa198.airmedy.domain.WatchedFolder
import me.misa198.airmedy.library.metadata.DiskArtworkCache
import me.misa198.airmedy.library.metadata.MetadataExtractor
import me.misa198.airmedy.library.metadata.ScanFile
import me.misa198.airmedy.library.playlists.FavoritesPlaylistID
import me.misa198.airmedy.library.playlists.FilePlaylistFiles
import me.misa198.airmedy.library.playlists.LegacyPlaylistSnapshot
import me.misa198.airmedy.library.playlists.LocalPlaylistRepository
import me.misa198.airmedy.library.playlists.M3U8Entry
import me.misa198.airmedy.library.playlists.M3U8Playlist
import me.misa198.airmedy.library.playlists.PlaylistLegacyBridge
import me.misa198.airmedy.library.playlists.PlaylistService
import me.misa198.airmedy.library.playlists.PlaylistEntryResolver
import me.misa198.airmedy.library.scan.AccessibleFolder
import me.misa198.airmedy.library.scan.FavoriteChange
import me.misa198.airmedy.library.scan.FolderScan
import me.misa198.airmedy.library.scan.LibraryFiles
import me.misa198.airmedy.library.scan.LibraryService
import me.misa198.airmedy.library.scan.LibrarySnapshot
import me.misa198.airmedy.library.scan.ScanScheduling
import me.misa198.airmedy.library.storage.AirmedyStorage
import me.misa198.airmedy.library.storage.LocalLibraryRepository
import me.misa198.airmedy.player.PlaybackController
import me.misa198.airmedy.player.PlaybackItemResolver
import me.misa198.airmedy.player.SyncMirrorPlaybackLibrary
import me.misa198.airmedy.player.PlaybackLibraryEvents
import me.misa198.airmedy.ui.screens.LibraryPlaylistsViewModel
import me.misa198.airmedy.ui.screens.PlaylistDetailsViewModel
import me.misa198.airmedy.ui.screens.PlaylistListItem
import me.misa198.airmedy.ui.screens.playlistDetailsUiStateFor
import me.misa198.airmedy.ui.screens.playlistSections
import me.misa198.airmedy.ui.screens.isFavorite
import me.misa198.airmedy.smart.SmartPlaylistConfig
import me.misa198.airmedy.smart.SmartRule
import me.misa198.airmedy.smart.SmartRuleField
import me.misa198.airmedy.smart.SmartRuleGroup
import me.misa198.airmedy.smart.SmartRuleOperator
import me.misa198.airmedy.smart.SmartRuleValue
import me.misa198.airmedy.sync.LibraryPlaylist
import me.misa198.airmedy.sync.LibraryTrack
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaylistScreenParityTest {
    private lateinit var root: File
    private lateinit var storage: AirmedyStorage
    private lateinit var library: LocalLibraryRepository
    private lateinit var repository: LocalPlaylistRepository
    private lateinit var files: FilePlaylistFiles
    private lateinit var service: PlaylistService
    private lateinit var artwork: DiskArtworkCache
    private lateinit var favoriteChanges: MutableSharedFlow<FavoriteChange>
    private lateinit var libraryUpdates: MutableStateFlow<LibrarySnapshot>
    private val scheduler = TestCoroutineScheduler()

    @Before
    fun setUp() = runBlocking {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        root = File(System.getProperty("java.io.tmpdir"), "airmedy-playlist-screen-${System.nanoTime()}").apply { mkdirs() }
        storage = AirmedyStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
        storage.start()
        library = LocalLibraryRepository(storage.database)
        repository = LocalPlaylistRepository(storage.database, library)
        files = FilePlaylistFiles()
        artwork = DiskArtworkCache(File(root, "artwork"), Dispatchers.IO)
        var nextID = 0
        service = PlaylistService(
            repository = repository,
            files = me.misa198.airmedy.library.playlists.AndroidPlaylistFiles(
                RuntimeEnvironment.getApplication().contentResolver,
                files,
            ),
            artwork = { data -> artwork.publishCover(data) },
            makeID = { "p${nextID++}" },
        )
        favoriteChanges = MutableSharedFlow(extraBufferCapacity = 16)
        libraryUpdates = MutableStateFlow(LibrarySnapshot())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        storage.close()
        root.deleteRecursively()
    }

    private fun db(): SupportSQLiteDatabase = storage.database.openHelper.writableDatabase

    private fun insertTrack(
        id: String,
        title: String = id,
        favorite: Boolean = false,
        artworkKey: String = "",
        sortTitle: String = title,
    ) {
        db().execSQL(
            """
            INSERT INTO tracks
                (id,path,title,sort_title,artwork_key,is_favorite,mtime,created_at,updated_at)
            VALUES (?,?,?,?,?,?,0,'2026-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')
            """.trimIndent(),
            arrayOf<Any?>(id, "/Music/$id.mp3", title, sortTitle, artworkKey, if (favorite) 1 else 0),
        )
    }

    private suspend fun artworkKey(base64: String): String = artworkKey(Base64.getDecoder().decode(base64))

    private suspend fun artworkKey(bytes: ByteArray): String {
        val publication = artwork.publish(bytes)
        try {
            return publication.key
        } finally {
            publication.release()
        }
    }

    private fun pngBytes(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return try {
            ByteArrayOutputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun webpBytes(): ByteArray {
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(AndroidColor.rgb(20, 40, 60))
        return try {
            ByteArrayOutputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 100, out))
                out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun viewModel(
        bridge: PlaylistLegacyBridge? = null,
        resolve: (suspend (List<M3U8Entry>) -> List<String>)? = null,
        playlistService: PlaylistService = service,
    ): LibraryPlaylistsViewModel = LibraryPlaylistsViewModel(
        context = RuntimeEnvironment.getApplication(),
        service = playlistService,
        library = library,
        artwork = artwork,
        libraryService = { null },
        favoriteChanges = favoriteChanges,
        libraryUpdates = libraryUpdates,
        legacyBridge = bridge,
        resolveEntries = resolve,
    )

    private fun detailsViewModel(bridge: PlaylistLegacyBridge? = null): PlaylistDetailsViewModel =
        PlaylistDetailsViewModel(
            service = service,
            library = library,
            artwork = artwork,
            playbackController = PlaybackController(RuntimeEnvironment.getApplication()) { null },
            favoriteChanges = favoriteChanges,
            libraryUpdates = libraryUpdates,
            legacyBridge = bridge,
        )

    private suspend fun await(condition: () -> Boolean) = withTimeout(10_000) {
        while (!condition()) {
            scheduler.advanceUntilIdle()
            delay(5)
        }
    }

    @Test
    fun D_ART_06_D_PLN_27_favorites_order_uses_title_not_id_and_a_flip_changes_the_cover() = runBlocking {
        val red = artworkKey(pngBytes(AndroidColor.RED))
        val blue = artworkKey(pngBytes(AndroidColor.BLUE))
        val green = artworkKey(pngBytes(AndroidColor.GREEN))
        // IDs sort in the opposite order from titles, so an ID-ordered
        // implementation cannot pass the membership assertion.
        insertTrack("z", title = "A", favorite = true, artworkKey = red)
        insertTrack("y", title = "B", favorite = true, artworkKey = red)
        insertTrack("x", title = "C", favorite = true, artworkKey = blue)
        insertTrack("w", title = "D", favorite = true, artworkKey = blue)
        insertTrack("v", title = "0", favorite = false, artworkKey = green)
        val playlist = service.create("Mix", trackIDs = listOf("z", "y"))

        val model = viewModel()
        await { model.uiState.value.isLoaded && model.uiState.value.playlists.isNotEmpty() }
        val favorites = model.uiState.value.playlists.first { it.isFavorite }
        assertEquals(listOf("z", "y", "x", "w"), favorites.trackIds)
        assertEquals(artwork.artworkFile(red, ArtworkSize.Medium)!!.absolutePath, favorites.artworkPaths.single())

        val mix = model.uiState.value.playlists.first { it.id == playlist.id }
        val mixCover = mix.artworkPaths.single()

        // Remove an unrelated row behind both view models' backs. A full
        // reload would drop it; a favorite event must refresh Favorites only.
        val other = service.create("Other")
        val details = detailsViewModel()
        await { model.uiState.value.allPlaylists.any { it.id == other.id } }
        await { details.uiState.value.playlists.any { it.id == other.id } }
        db().execSQL("DELETE FROM playlists WHERE id=?", arrayOf(other.id))

        library.updateFavorite("v", true)
        favoriteChanges.emit(FavoriteChange("v", true))
        await { model.uiState.value.allPlaylists.first { it.isFavorite }.trackIds.first() == "v" }
        val refreshed = model.uiState.value.allPlaylists.first { it.isFavorite }
        assertEquals(listOf("v", "z", "y", "x", "w"), refreshed.trackIds)
        // The flip moves v (green) into the first four, so the fallback is now
        // the first unique key: green.
        assertEquals(artwork.artworkFile(green, ArtworkSize.Medium)!!.absolutePath, refreshed.artworkPaths.single())
        assertEquals(mixCover, model.uiState.value.allPlaylists.first { it.id == playlist.id }.artworkPaths.single())
        assertTrue("unrelated playlist stays without a full reload", model.uiState.value.allPlaylists.any { it.id == other.id })

        await { details.uiState.value.playlists.first { it.isFavorite }.trackIds.firstOrNull() == "v" }
        val detailsFavorites = playlistDetailsUiStateFor(details.uiState.value, FavoritesPlaylistID)
        assertEquals(listOf("v", "z", "y", "x", "w"), detailsFavorites.tracks.map { it.id })
        assertEquals(artwork.artworkFile(green, ArtworkSize.Medium)!!.absolutePath, detailsFavorites.artworkPaths.first())
        assertTrue("details keeps the unrelated playlist without a full reload", details.uiState.value.playlists.any { it.id == other.id })
        val detailsMix = playlistDetailsUiStateFor(details.uiState.value, playlist.id)
        assertEquals(mixCover, detailsMix.artworkPaths.single())
    }

    @Test
    fun D_PLN_14_G_11_live_favorite_dependent_playlists_refresh_every_screen_and_frozen_stays() = runBlocking {
        val red = artworkKey(pngBytes(AndroidColor.RED))
        val blue = artworkKey(pngBytes(AndroidColor.BLUE))
        val green = artworkKey(pngBytes(AndroidColor.GREEN))
        insertTrack("z", title = "A", favorite = true, artworkKey = red)
        insertTrack("y", title = "B", favorite = true, artworkKey = red)
        insertTrack("x", title = "C", favorite = true, artworkKey = blue)
        insertTrack("v", title = "0", favorite = false, artworkKey = green)
        val favoriteRule = SmartRule(SmartRuleField.IsFavorite, SmartRuleOperator.Is, SmartRuleValue.Bool(true))
        val live = service.createSmart(
            "Live favorites",
            config = SmartPlaylistConfig(root = SmartRuleGroup(rules = listOf(favoriteRule)), liveUpdating = true),
        )
        val frozen = service.createSmart(
            "Frozen favorites",
            config = SmartPlaylistConfig(root = SmartRuleGroup(rules = listOf(favoriteRule)), liveUpdating = false),
        )
        val model = viewModel()
        val details = detailsViewModel()
        await { model.uiState.value.allPlaylists.any { it.id == live.id } }
        await { details.uiState.value.playlists.any { it.id == live.id } }
        val liveBefore = model.uiState.value.allPlaylists.first { it.id == live.id }
        val frozenBefore = model.uiState.value.allPlaylists.first { it.id == frozen.id }
        val liveCoverBefore = liveBefore.artworkPaths.single()

        library.updateFavorite("v", true)
        favoriteChanges.emit(FavoriteChange("v", true))

        await {
            model.uiState.value.allPlaylists.first { it.id == live.id }.trackIds == listOf("v", "z", "y", "x")
        }
        val liveAfter = model.uiState.value.allPlaylists.first { it.id == live.id }
        val frozenAfter = model.uiState.value.allPlaylists.first { it.id == frozen.id }
        assertEquals(listOf("z", "y", "x"), frozenAfter.trackIds)
        assertNotEquals(liveCoverBefore, liveAfter.artworkPaths.single())

        await {
            playlistDetailsUiStateFor(details.uiState.value, live.id).tracks.map { it.id } == listOf("v", "z", "y", "x")
        }
        val liveDetails = playlistDetailsUiStateFor(details.uiState.value, live.id)
        val frozenDetails = playlistDetailsUiStateFor(details.uiState.value, frozen.id)
        assertNotEquals(liveCoverBefore, liveDetails.artworkPaths.first())
        assertEquals(listOf("z", "y", "x"), frozenDetails.tracks.map { it.id })
        // Play and Shuffle take exactly this list, so both now play the new favorite.
        assertEquals(listOf("v", "z", "y", "x"), liveDetails.tracks.map { it.id })
        assertEquals(
            frozenBefore.artworkPaths.single(),
            model.uiState.value.allPlaylists.first { it.id == frozen.id }.artworkPaths.single(),
        )
    }

    @Test
    fun D_PLN_14_details_reload_cannot_overwrite_a_newer_favorite_patch() = runBlocking {
        insertTrack("v", title = "0", favorite = false)
        insertTrack("a", title = "A", favorite = true)
        val favoriteRule = SmartRule(SmartRuleField.IsFavorite, SmartRuleOperator.Is, SmartRuleValue.Bool(true))
        val live = service.createSmart(
            "Live favorites",
            config = SmartPlaylistConfig(root = SmartRuleGroup(rules = listOf(favoriteRule)), liveUpdating = true),
        )
        val other = service.create("Other")
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        var blockOnce = false
        var liveReadBeforePatch = false
        val details = PlaylistDetailsViewModel(
            service = service,
            library = library,
            artwork = artwork,
            playbackController = PlaybackController(RuntimeEnvironment.getApplication()) { null },
            favoriteChanges = favoriteChanges,
            libraryUpdates = libraryUpdates,
            trackIds = { id ->
                if (id == live.id) liveReadBeforePatch = true
                if (id == other.id && blockOnce) {
                    blockOnce = false
                    entered.complete(Unit)
                    release.await()
                }
                service.trackIDs(id)
            },
        )
        await { details.uiState.value.playlists.any { it.id == live.id } }
        assertEquals(listOf("a"), playlistDetailsUiStateFor(details.uiState.value, live.id).tracks.map { it.id })

        // A full reload reads the live membership, then stalls on a later row.
        blockOnce = true
        service.create("Reload trigger")
        await { entered.isCompleted }
        assertTrue("the live row was read before the stall", liveReadBeforePatch)

        library.updateFavorite("v", true)
        favoriteChanges.emit(FavoriteChange("v", true))
        scheduler.advanceUntilIdle()

        release.complete(Unit)
        await {
            playlistDetailsUiStateFor(details.uiState.value, live.id).tracks.map { it.id } == listOf("v", "a")
        }
    }

    @Test
    fun D_PLN_08_D_PLN_27_filter_keeps_picker_and_pin_order_and_rename_preserves_description() = runBlocking {
        val alpha = service.create("Alpha", description = "Keep this description")
        val hidden = service.create("Nope", description = "B")
        val charlie = service.create("Charlie", description = "C")
        val delta = service.create("Delta", description = "D")
        val model = viewModel()
        await { model.uiState.value.allPlaylists.size == 5 }
        assertEquals(false, model.uiState.value.allPlaylists.first { it.id == alpha.id }.isPinned)
        val sections = playlistSections(model.uiState.value.playlists)
        assertNotNull(sections.favorites)
        assertFalse(sections.pinned.any { it.isFavorite })

        for (id in listOf(alpha.id, hidden.id, charlie.id, delta.id)) {
            model.togglePinned(id)
            await { model.uiState.value.allPlaylists.first { it.id == id }.isPinned }
        }
        // Move the later-named hidden row between Alpha and Charlie before
        // filtering, so it is not simply appended after the visible rows.
        model.movePinned(hidden.id, charlie.id)
        await {
            model.uiState.value.allPlaylists
                .filterNot { it.id == FavoritesPlaylistID }
                .map { it.id }
                .take(4) == listOf(alpha.id, hidden.id, charlie.id, delta.id)
        }

        model.setFilterQuery("l")
        await { model.uiState.value.playlists.size == 3 }
        val filteredIds = model.uiState.value.playlists.map { it.id }
        assertFalse(filteredIds.contains(hidden.id))
        assertEquals(5, model.uiState.value.allPlaylists.size)
        assertTrue(model.uiState.value.allPlaylists.any { it.id == hidden.id })

        // Moving Delta before Charlie while Bravo is hidden must preserve
        // Bravo's position in the full saved order.
        model.movePinned(delta.id, charlie.id)
        await {
            model.uiState.value.allPlaylists
                .filterNot { it.id == FavoritesPlaylistID }
                .map { it.id }
                .take(4) == listOf(alpha.id, hidden.id, delta.id, charlie.id)
        }
        model.setFilterQuery("")
        await { model.uiState.value.playlists.size == 5 }
        assertEquals(
            listOf(alpha.id, hidden.id, delta.id, charlie.id),
            model.uiState.value.playlists.map { it.id }.filterNot { it == FavoritesPlaylistID }.take(4),
        )

        model.updatePlaylist(alpha.id, "Renamed Mix")
        await { model.uiState.value.allPlaylists.any { it.id == alpha.id && it.name == "Renamed Mix" } }
        assertEquals("Keep this description", service.playlist(alpha.id).description)
    }

    @Test
    fun D_PLN_25_import_owns_one_job_and_cancel_stops_after_resolution_started() = runBlocking {
        insertTrack("a", title = "A")
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        var resolutions = 0
        val model = viewModel(
            resolve = { entries ->
                resolutions++
                entered.complete(Unit)
                release.await()
                entries.map { "a" }
            },
        )
        val uri = Uri.parse("content://me.misa198.airmedy.test/import.m3u8")
        val content = "#EXTM3U\n#PLAYLIST:Imported\n#EXTINF:0,A\n/Music/a.mp3\n".toByteArray()
        Shadows.shadowOf(RuntimeEnvironment.getApplication().contentResolver)
            .registerInputStreamSupplier(uri) { ByteArrayInputStream(content) }
        model.previewImport(uri)
        await { model.uiState.value.importPreviewName == "Imported" }

        model.confirmImport("Imported")
        await { entered.isCompleted }
        model.confirmImport("Imported")
        scheduler.runCurrent()
        assertEquals(1, resolutions)

        model.cancelImport()
        release.complete(Unit)
        scheduler.advanceUntilIdle()
        assertFalse(model.uiState.value.importRunning)
        assertTrue(service.playlists().none { it.name == "Imported" })
    }

    @Test
    fun D_PLN_25_preview_is_owned_by_one_job_and_stale_results_are_dropped() = runBlocking {
        val gated = GatedPlaylistFiles()
        gated.expect("content://test/one")
        gated.expect("content://test/two")
        gated.expect("content://test/three")
        val gatedService = PlaylistService(
            repository = repository,
            files = gated,
            artwork = { data -> artwork.publishCover(data) },
            makeID = { "g${System.nanoTime()}" },
        )
        val model = viewModel(playlistService = gatedService)
        model.previewImport(Uri.parse("content://test/one"))
        await { gated.started.containsKey("content://test/one") }
        model.previewImport(Uri.parse("content://test/two"))
        await { gated.started.containsKey("content://test/two") }

        // The first preview finishes after the second was selected and must
        // not replace it or reopen the sheet.
        gated.finish("content://test/one", M3U8Playlist(name = "One"))
        scheduler.advanceUntilIdle()
        assertNull(model.uiState.value.importPreviewName)
        gated.finish("content://test/two", M3U8Playlist(name = "Two"))
        await { model.uiState.value.importPreviewName == "Two" }

        // A dismissed preview cannot report a late failure into the next one.
        model.previewImport(Uri.parse("content://test/three"))
        await { gated.started.containsKey("content://test/three") }
        model.cancelImport()
        gated.fail("content://test/three", IllegalStateException("late failure"))
        scheduler.advanceUntilIdle()
        assertNull(model.uiState.value.importPreviewName)
        assertNull(model.uiState.value.error)
    }

    @Test
    fun D_PLN_25_settings_cancel_stops_the_real_import_admission() = runBlocking {
        val music = File(root, "Music").apply { mkdirs() }
        val song = File(music, "song.flac").apply { writeText("x") }
        val folder = AccessibleFolder("folder", music.path, "grant".toByteArray())
        library.addFolder(WatchedFolder(folder.id, folder.path), folder.bookmark)
        val gatedFiles = object : LibraryFiles {
            val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
            val release = kotlinx.coroutines.CompletableDeferred<Unit>()
            override suspend fun select(locator: String) = folder
            override suspend fun scan(folder: AccessibleFolder) = FolderScan(emptyList(), emptyList())
            override suspend fun audioFile(folder: AccessibleFolder, path: String): ScanFile {
                entered.complete(Unit)
                release.await()
                return ScanFile(song.path, song.length(), 0)
            }
        }
        val scan = LibraryService(
            repository = library,
            files = gatedFiles,
            extractor = object : MetadataExtractor {
                override suspend fun extract(file: ScanFile) = me.misa198.airmedy.domain.MetadataRead(
                    track = Track(path = file.path, title = "Song"),
                    album = me.misa198.airmedy.domain.Album(),
                )
            },
            artwork = artwork,
            scheduling = ScanScheduling.None,
        )
        val import = async {
            service.importM3U8(
                M3U8Playlist(entries = listOf(M3U8Entry(path = song.path, title = "Song"))),
                "Settings Cancel",
                PlaylistEntryResolver { entries -> scan.resolvePlaylistEntries(entries) },
            )
        }
        gatedFiles.entered.await()
        scan.cancel()
        gatedFiles.release.complete(Unit)
        assertTrue(runCatching { import.await() }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertTrue(service.playlists().none { it.name == "Settings Cancel" })
        scan.shutdown()
    }

    @Test
    fun D_PLN_25_cancelled_import_keeps_the_admission_until_its_job_exits() = runBlocking {
        val gate = Gate()
        val (scan, entries) = importScan(audioFileGate = gate)
        val import = async { importEntries(scan, entries, "Held") }
        gate.entered.await()
        scan.cancel()

        val busy = scan.snapshot.value.busy
        val second = runCatching { scan.resolvePlaylistEntries(entries) }.exceptionOrNull()
        // Release before asserting: a failed assert must not leave the held import waiting forever.
        gate.release.complete(Unit)
        val outcome = runCatching { import.await() }.exceptionOrNull()

        assertTrue("the running import still owns the library", busy)
        assertTrue("no second job: $second", second is me.misa198.airmedy.domain.LibraryException)
        assertTrue(outcome is kotlinx.coroutines.CancellationException)
        assertFalse(scan.snapshot.value.busy)
        assertTrue(service.playlists().none { it.name == "Held" })
        scan.shutdown()
    }

    @Test
    fun D_PLN_25_cancel_during_the_final_refresh_creates_no_playlist() = runBlocking {
        val gate = Gate()
        val (scan, entries) = importScan(changedGate = gate)
        val import = async { importEntries(scan, entries, "Late Cancel") }
        gate.entered.await()
        scan.cancel()
        gate.release.complete(Unit)

        assertTrue(runCatching { import.await() }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertFalse(scan.snapshot.value.busy)
        assertTrue(service.playlists().none { it.name == "Late Cancel" })
        scan.shutdown()
    }

    private class Gate {
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()

        /** Models work that cannot stop at once when cancelled. */
        suspend fun pass() = withContext(kotlinx.coroutines.NonCancellable) {
            // Only the first caller is held, so a wrongly admitted second job fails the test instead of hanging it.
            if (entered.complete(Unit)) release.await()
        }
    }

    private suspend fun importScan(
        audioFileGate: Gate? = null,
        changedGate: Gate? = null,
    ): Pair<LibraryService, List<M3U8Entry>> {
        val music = File(root, "Music").apply { mkdirs() }
        val song = File(music, "song.flac").apply { writeText("x") }
        val folder = AccessibleFolder("folder", music.path, "grant".toByteArray())
        library.addFolder(WatchedFolder(folder.id, folder.path), folder.bookmark)
        val scan = LibraryService(
            repository = library,
            files = object : LibraryFiles {
                override suspend fun select(locator: String) = folder
                override suspend fun scan(folder: AccessibleFolder) = FolderScan(emptyList(), emptyList())
                override suspend fun audioFile(folder: AccessibleFolder, path: String): ScanFile {
                    audioFileGate?.pass()
                    return ScanFile(song.path, song.length(), 0)
                }
            },
            extractor = object : MetadataExtractor {
                override suspend fun extract(file: ScanFile) = me.misa198.airmedy.domain.MetadataRead(
                    track = Track(path = file.path, title = "Song"),
                    album = me.misa198.airmedy.domain.Album(),
                )
            },
            artwork = artwork,
            scheduling = ScanScheduling.None,
            onChanged = { changedGate?.pass() },
        )
        return scan to listOf(M3U8Entry(path = song.path, title = "Song"))
    }

    private suspend fun importEntries(scan: LibraryService, entries: List<M3U8Entry>, name: String) =
        service.importM3U8(
            M3U8Playlist(entries = entries),
            name,
            PlaylistEntryResolver { scan.resolvePlaylistEntries(it) },
        )

    @Test
    fun G_12_open_picker_follows_committed_membership() = runBlocking {
        insertTrack("local")
        val target = service.create("Target")
        val model = viewModel(FakeLegacyBridge(LegacyPlaylistSnapshot()))
        await { model.uiState.value.allPlaylists.any { it.id == target.id } }
        var offered = emptyList<LibraryPlaylist>()
        val collector = launch(Dispatchers.Unconfined) {
            model.compatiblePlaylistUpdates(listOf("local")).collect { offered = it }
        }
        fun checked() = offered.firstOrNull { it.id == target.id }?.trackIds

        await { checked() == emptyList<String>() }
        model.changePlaylistMembership(target.id, listOf("local"), true)
        await { checked() == listOf("local") }
        model.changePlaylistMembership(target.id, listOf("local"), false)
        await { checked() == emptyList<String>() }
        collector.cancel()
    }

    @Test
    fun G_12_synced_smart_playlist_is_neither_offered_nor_written() = runBlocking {
        val dao = storage.database.syncDao()
        dao.insertPlan(me.misa198.airmedy.sync.SyncPlanEntity("plan", "desktop", "{}", "active", true))
        fun document(id: String, smart: Boolean) = me.misa198.airmedy.sync.SyncPlaylistEntity(
            "plan",
            id,
            id,
            "[]",
            """{"id":"$id","name":"$id","is_smart":$smart}""",
        )
        dao.insertPlaylists(listOf(document("smart", true), document("manual", false)))
        val store = me.misa198.airmedy.sync.AndroidLibrarySyncStore(storage.database, root)
        val mirrored = store.playlists.first().associateBy { it.id }
        assertTrue(mirrored.getValue("smart").isSmart)
        assertFalse(mirrored.getValue("manual").isSmart)

        val legacy = FakeLegacyBridge(
            LegacyPlaylistSnapshot(
                playlists = mirrored.values.toList(),
                tracks = listOf(LibraryTrack(id = "sync1", title = "Sync", artists = "A")),
            ),
        )
        val model = viewModel(legacy)
        await { model.uiState.value.allPlaylists.any { it.id == "smart" } }
        assertEquals(listOf("manual"), model.compatiblePlaylists(listOf("sync1")).map { it.id })
        val errors = mutableListOf<String>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { model.actionErrors.collect { errors += it } }
        model.changePlaylistMembership("smart", listOf("sync1"), true)
        await { errors.isNotEmpty() }
        assertTrue(legacy.memberships.isEmpty())
        collector.cancel()
    }

    @Test
    fun G_13_player_menus_show_the_flag_that_a_favorite_write_changes() = runBlocking {
        insertTrack("local", favorite = false)
        val mirror = listOf(
            LibraryTrack(id = "local", title = "Local", artists = "A", metadataJson = """{"is_favorite":false,"genre":"x"}"""),
            LibraryTrack(id = "sync1", title = "Sync", artists = "A", metadataJson = """{"is_favorite":true}"""),
        )
        var flags = emptyMap<String, Boolean>()
        val (scan, _) = importScan()
        val collector = launch(Dispatchers.Default) {
            me.misa198.airmedy.library.playlists.localFavoritesFlow(library, scan).collect { flags = it }
        }
        await { flags["local"] == false }

        scan.updateFavorite("local", true)
        await { flags["local"] == true }
        val shown = me.misa198.airmedy.library.playlists.overlayLocalFavorites(mirror, flags)
        assertTrue("local authority wins over the stale mirror", shown[0].isFavorite())
        assertTrue(shown[0].metadataJson.contains("genre"))
        assertTrue("sync-only tracks keep the mirror flag", shown[1].isFavorite())
        collector.cancel()
        scan.shutdown()
    }

    @Test
    fun U_PLAY_12_a_newly_imported_local_track_offers_mood_radio_and_a_mirror_only_track_does_not() = runBlocking {
        insertTrack("local")
        var flags = emptyMap<String, Boolean>()
        val (scan, entries) = importScan()
        val collector = launch(Dispatchers.Default) {
            me.misa198.airmedy.library.playlists.localFavoritesFlow(library, scan).collect { flags = it }
        }
        fun offered(enabled: Boolean) = me.misa198.airmedy.ui.components.moodRadioActionTrackIds(flags, enabled)
        await { offered(true) == setOf("local") }

        // No analysis result exists for the imported track.
        val added = scan.resolvePlaylistEntries(entries).single()
        await { added in offered(true) }
        assertEquals("sync-only mirror ids are never offered", setOf("local", added), offered(true))
        assertTrue(offered(false).isEmpty())
        collector.cancel()
        scan.shutdown()
    }

    private class GatedPlaylistFiles : me.misa198.airmedy.library.playlists.PlaylistFiles {
        val started = mutableMapOf<String, kotlinx.coroutines.CompletableDeferred<Unit>>()
        private val gates = mutableMapOf<String, kotlinx.coroutines.CompletableDeferred<Result<M3U8Playlist>>>()

        fun expect(location: String) {
            gates[location] = kotlinx.coroutines.CompletableDeferred()
            started[location] = kotlinx.coroutines.CompletableDeferred()
        }

        fun finish(location: String, playlist: M3U8Playlist) {
            gates.getValue(location).complete(Result.success(playlist))
        }

        fun fail(location: String, error: Throwable) {
            gates.getValue(location).complete(Result.failure(error))
        }

        override suspend fun read(location: String): M3U8Playlist {
            started.getValue(location).complete(Unit)
            return gates.getValue(location).await().getOrThrow()
        }

        override suspend fun write(name: String, tracks: List<Track>, location: String) = Unit
    }

    @Test
    fun G_12_export_failure_is_kept_until_a_screen_shows_and_dismisses_it() = runBlocking {
        val playlist = service.create("Mix")
        // A restored activity: the playlists page never opened and nothing collects yet.
        val model = viewModel()
        // A destination the storage provider refuses: a directory cannot be opened for writing.
        val refused = File(root, "refused.m3u8").apply { mkdirs() }

        model.exportPlaylist(playlist.id, Uri.parse(refused.path))
        await { model.exportError.value != null }

        assertNull("not confined to the playlists page", model.uiState.value.error)
        model.clearExportError()
        assertNull(model.exportError.value)
    }

    @Test
    fun G_13_sync_mirror_playback_item_keeps_the_favorite_flag_for_the_heart() = runBlocking {
        val audio = File(root, "sync-item.mp3").apply { writeText("x") }
        val track = LibraryTrack(
            id = "sync1",
            title = "Sync",
            artists = "A",
            audioPath = audio.absolutePath,
            metadataJson = """{"is_favorite":true}""",
        )
        val playback = SyncMirrorPlaybackLibrary(root, { listOf(track) }) { null }
        assertTrue(playback.item("sync1")!!.isFavorite)

        val events = mutableListOf<Pair<String, Boolean>>()
        val collector = CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            PlaybackLibraryEvents.events.collect { event ->
                if (event is me.misa198.airmedy.player.PlaybackLibraryEvent.FavoriteChanged) {
                    events += event.trackId to event.isFavorite
                }
            }
        }
        val updates = me.misa198.airmedy.library.playlists.FavoriteUpdates(
            localTrackIds = { emptySet() },
            updateLocal = { _, _ -> error("not local") },
            updateLegacy = { _, _ -> },
            onLegacyUpdated = { id, favorite -> PlaybackLibraryEvents.favoriteChanged(id, favorite) },
        )
        updates.set("sync1", false)
        await { events.any { it == ("sync1" to false) } }
        collector.cancel()
    }

    @Test
    fun G_12_bridge_only_offers_targets_that_can_write_the_whole_batch() = runBlocking {
        insertTrack("local")
        val localTarget = service.create("Local Target")
        val legacy = FakeLegacyBridge(
            LegacyPlaylistSnapshot(
                playlists = listOf(LibraryPlaylist("legacy", "Desktop Mix", listOf("sync1"), "{}")),
                tracks = listOf(LibraryTrack(id = "sync1", title = "Sync", artists = "A")),
            ),
        )
        val model = viewModel(legacy)
        await { model.uiState.value.allPlaylists.any { it.id == "legacy" } }
        assertEquals(listOf("legacy"), model.compatiblePlaylists(listOf("sync1")).map { it.id })
        assertEquals(listOf(localTarget.id), model.compatiblePlaylists(listOf("local")).map { it.id })
        assertTrue(model.compatiblePlaylists(listOf("local", "sync1")).isEmpty())

        val errors = mutableListOf<String>()
        val collector = launch { model.actionErrors.collect { errors += it } }
        model.changePlaylistMembership(localTarget.id, listOf("sync1"), true)
        await { errors.isNotEmpty() }
        assertTrue(service.trackIDs(localTarget.id).isEmpty())

        model.changePlaylistMembership("legacy", listOf("unknown"), true)
        await { errors.size == 2 }
        assertTrue(legacy.memberships.isEmpty())

        model.createPlaylist("Mixed", initialTrackIds = listOf("local", "sync1"))
        await { errors.size == 3 }
        assertTrue(service.playlists().none { it.name == "Mixed" })
        assertTrue(legacy.created.isEmpty())

        model.createPlaylist("Legacy", initialTrackIds = listOf("sync1"))
        await { legacy.created.isNotEmpty() }
        assertEquals(listOf("sync1"), legacy.created.single().second)
        collector.cancel()
    }

    @Test
    fun G_12_G_13_screen_bridge_keeps_legacy_playlists_and_favorites_visible_and_uses_old_path() = runBlocking {
        // A track that exists locally is authoritative even if the legacy
        // mirror still marks it as a favorite.
        insertTrack("local", title = "Local", favorite = false)
        val legacy = FakeLegacyBridge(
            LegacyPlaylistSnapshot(
                playlists = listOf(
                    LibraryPlaylist("legacy", "Desktop Mix", listOf("local", "sync1"), "{}"),
                    LibraryPlaylist(
                        "favorites",
                        "Favorites",
                        emptyList(),
                        """{"playlist":{"artwork_key":"legacy-cover"}}""",
                    ),
                ),
                tracks = listOf(
                    LibraryTrack(
                        id = "sync1",
                        title = "Sync",
                        artists = "A",
                        artworkKey = "sync-cover",
                        artworkPath = "sync-thumb.jpg",
                        metadataJson = """{"is_favorite":true}""",
                    ),
                    LibraryTrack(
                        id = "local",
                        title = "Local",
                        artists = "A",
                        metadataJson = """{"is_favorite":true}""",
                    ),
                ),
                artworkPaths = mapOf("legacy-cover" to "legacy-favorites.jpg", "sync-cover" to "sync-thumb.jpg"),
            ),
        )
        val model = viewModel(legacy)
        await { model.uiState.value.playlists.any { it.id == "legacy" } }
        val favorites = model.uiState.value.playlists.first { it.isFavorite }
        assertEquals(listOf("sync1"), favorites.trackIds)
        assertEquals("legacy-favorites.jpg", favorites.customArtworkPath)
        assertEquals("the row draws the custom cover", listOf("legacy-favorites.jpg"), favorites.artworkPaths)
        val legacyItem = model.uiState.value.playlists.first { it.id == "legacy" }
        assertTrue(legacyItem.isLegacySync)
        assertEquals(listOf("local", "sync1"), legacyItem.trackIds)
        assertTrue("sync items keep their mirror thumbnail", legacyItem.artworkPaths.contains("sync-thumb.jpg"))
        assertFalse(playlistSections(model.uiState.value.playlists).pinned.any { it.isLegacySync })

        model.changePlaylistMembership("legacy", listOf("sync1"), true)
        await { legacy.memberships.isNotEmpty() }
        assertEquals(listOf("sync1"), legacy.memberships.single().second)
        assertTrue(legacy.memberships.single().third)

        model.updatePlaylist("legacy", "Renamed", null, false)
        await { legacy.updates.isNotEmpty() }
        assertEquals("Renamed", legacy.updates.single())

        model.deletePlaylist("legacy")
        await { legacy.deleted.isNotEmpty() }
        assertEquals(listOf("legacy"), legacy.deleted)

        model.createPlaylist("From Desktop", artworkUri = null, initialTrackIds = listOf("sync1"))
        await { legacy.created.isNotEmpty() }
        assertEquals("From Desktop", legacy.created.single().first)
        assertEquals(listOf("sync1"), legacy.created.single().second)

        val details = detailsViewModel(legacy)
        await { details.uiState.value.playlists.any { it.id == "legacy" } }
        val detailsLegacy = playlistDetailsUiStateFor(details.uiState.value, "legacy")
        assertEquals(listOf("local", "sync1"), detailsLegacy.tracks.map { it.id })
        assertEquals("legacy-favorites.jpg", playlistDetailsUiStateFor(details.uiState.value, FavoritesPlaylistID).customArtworkPath)

        // A local cover wins until the user clears it; clearing also clears the
        // legacy Favorites cover so it cannot resurface as a fallback.
        service.setArtwork("favorites", pngBytes(AndroidColor.RED))
        await { model.uiState.value.playlists.first { it.isFavorite }.customArtworkPath != "legacy-favorites.jpg" }
        model.uiState.value.playlists.first { it.isFavorite }.let {
            assertEquals(listOf(it.customArtworkPath), it.artworkPaths)
        }
        model.updatePlaylist(FavoritesPlaylistID, "Favorites", clearArtwork = true)
        await { legacy.artworkRemovals.isNotEmpty() }
        await { model.uiState.value.playlists.first { it.isFavorite }.customArtworkPath == null }
        await { playlistDetailsUiStateFor(details.uiState.value, FavoritesPlaylistID).customArtworkPath == null }
        assertEquals(null, playlistDetailsUiStateFor(details.uiState.value, FavoritesPlaylistID).customArtworkPath)
        await { model.uiState.value.playlists.first { it.isFavorite }.artworkPaths == listOf("sync-thumb.jpg") }

        details.removeTrack("legacy", "sync1")
        details.moveTrack("legacy", "sync1", null, null)
        await { legacy.removed.isNotEmpty() && legacy.moved.isNotEmpty() }
        assertEquals("legacy" to "sync1", legacy.removed.single())
        assertEquals("legacy" to "sync1", legacy.moved.single())

        // The read-only bridge never offers a pin command.
        model.togglePinned("legacy")
        scheduler.advanceUntilIdle()
        assertEquals(0, repository.playlists().count { it.name == "Renamed" })
    }

    private class FakeLegacyBridge(initial: LegacyPlaylistSnapshot) : PlaylistLegacyBridge {
        private val state = MutableStateFlow(initial)
        override val snapshot = state
        val memberships = mutableListOf<Triple<String, List<String>, Boolean>>()
        val updates = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        val created = mutableListOf<Pair<String, List<String>>>()
        val removed = mutableListOf<Pair<String, String>>()
        val moved = mutableListOf<Pair<String, String>>()
        val artworkRemovals = mutableListOf<String>()

        override suspend fun create(name: String, artworkUri: Uri?, trackIds: List<String>): String {
            created += name to trackIds
            return "legacy-created"
        }

        override suspend fun changeMembership(playlistId: String, trackIds: List<String>, add: Boolean) {
            memberships += Triple(playlistId, trackIds, add)
        }

        override suspend fun update(playlistId: String, name: String, artworkUri: Uri?, clearArtwork: Boolean) {
            updates += name
        }

        override suspend fun removeArtwork(playlistId: String) {
            artworkRemovals += playlistId
            val current = state.value
            state.value = current.copy(
                playlists = current.playlists.map {
                    if (it.id == playlistId) it.copy(metadataJson = "{}") else it
                },
            )
        }

        override suspend fun delete(playlistId: String) {
            deleted += playlistId
        }

        override suspend fun removeTrack(playlistId: String, trackId: String) {
            removed += playlistId to trackId
        }

        override suspend fun moveTrack(playlistId: String, trackId: String, previousTrackId: String?, nextTrackId: String?) {
            moved += playlistId to trackId
        }
    }

    @Test
    fun G_13_favorites_route_local_track_ids_to_the_library_and_sync_only_ids_to_the_legacy_path() = runBlocking {
        insertTrack("local")
        val scan = libraryService()
        val changes = mutableListOf<FavoriteChange>()
        val collector = CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            scan.favoriteChanges().collect { changes += it }
        }
        val legacyCalls = mutableListOf<Pair<String, Boolean>>()
        val updates = me.misa198.airmedy.library.playlists.FavoriteUpdates(
            localTrackIds = { ids -> library.availablePlaybackTrackIDs(ids) },
            updateLocal = { id, favorite -> scan.updateFavorite(id, favorite) },
            updateLegacy = { id, favorite -> legacyCalls += id to favorite },
        )
        updates.set("local", true)
        await { changes.any { it.trackID == "local" && it.isFavorite } }
        assertTrue(library.playbackTracks(listOf("local")).single().isFavorite)
        assertEquals(emptyList<Pair<String, Boolean>>(), legacyCalls)

        updates.set("sync-only", true)
        await { legacyCalls.isNotEmpty() }
        assertEquals(listOf("sync-only" to true), legacyCalls)

        updates.setAll(listOf("local", "sync-only"), false)
        await { legacyCalls.size == 2 }
        assertFalse(library.playbackTracks(listOf("local")).single().isFavorite)
        assertEquals("sync-only" to false, legacyCalls.last())
        collector.cancel()
    }

    @Test
    fun D_PLN_28_cancelled_lease_release_does_not_disable_cleanup_and_cover_is_jpeg_png_only() = runBlocking {
        val entered = java.util.concurrent.CountDownLatch(1)
        val blocked = java.util.concurrent.CountDownLatch(1)
        var blockNext = false
        val cache = DiskArtworkCache(File(root, "lease-artwork"), Dispatchers.IO) {
            if (blockNext) {
                entered.countDown()
                blocked.await(5, TimeUnit.SECONDS)
            }
        }
        val publication = cache.publish(pngBytes(AndroidColor.RED))
        blockNext = true
        val blocker = async(Dispatchers.IO) { cache.publish(pngBytes(AndroidColor.BLUE)) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val release = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { publication.release() }
        release.cancelAndJoin()
        blocked.countDown()
        val second = blocker.await()
        second.release()

        var activeKeysCalled = false
        cache.cleanup {
            activeKeysCalled = true
            emptySet()
        }
        assertTrue("a cancelled release must not starve cleanup", activeKeysCalled)

        val before = service.playlist(FavoritesPlaylistID).artworkKey
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { service.setArtwork(FavoritesPlaylistID, webpBytes()) }
        }
        assertEquals(before, service.playlist(FavoritesPlaylistID).artworkKey)
    }

    private fun libraryService(): LibraryService = LibraryService(
        repository = library,
        files = object : LibraryFiles {
            override suspend fun select(locator: String) = AccessibleFolder("f", root.path, ByteArray(0))
            override suspend fun scan(folder: AccessibleFolder) = FolderScan(emptyList(), emptyList())
        },
        extractor = object : MetadataExtractor {
            override suspend fun extract(file: ScanFile) = throw UnsupportedOperationException()
        },
        artwork = artwork,
        scheduling = ScanScheduling.None,
    )
}
