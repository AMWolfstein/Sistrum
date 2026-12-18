package com.amwolfstein.sistrum.parity.search

import android.app.Application
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.domain.TrackImport
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.playlists.LocalPlaylistRepository
import com.amwolfstein.sistrum.library.playlists.Playlist
import com.amwolfstein.sistrum.library.playlists.PlaylistArtworkStore
import com.amwolfstein.sistrum.library.playlists.PlaylistFiles
import com.amwolfstein.sistrum.library.playlists.PlaylistService
import com.amwolfstein.sistrum.library.scan.LibrarySnapshot
import com.amwolfstein.sistrum.library.search.LocalSearchResults
import com.amwolfstein.sistrum.library.search.LocalSearchService
import com.amwolfstein.sistrum.library.search.PlaylistPreviewProvider
import com.amwolfstein.sistrum.library.search.SearchProvider
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.parity.support.awaitConditionSuspend
import com.amwolfstein.sistrum.smart.SmartPlaylistConfig
import com.amwolfstein.sistrum.ui.screens.LibrarySearchViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class SearchScreenStateTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var library: LocalLibraryRepository
    private lateinit var playlists: LocalPlaylistRepository
    private lateinit var artwork: DiskArtworkCache

    @Before
    fun setUp() =
        runBlocking {
            Dispatchers.setMain(Dispatchers.Unconfined)
            root = File(System.getProperty("java.io.tmpdir"), "sistrum-search-screen-${System.nanoTime()}").apply { mkdirs() }
            storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
            storage.start()
            library = LocalLibraryRepository(storage.database)
            playlists = LocalPlaylistRepository(storage.database, library)
            artwork = DiskArtworkCache(File(root, "artwork"), Dispatchers.IO)
        }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        storage.close()
        root.deleteRecursively()
    }

    private fun viewModel(
        provider: SearchProvider,
        playlistChanges: kotlinx.coroutines.flow.Flow<Unit> = emptyFlow(),
        favoriteChanges: kotlinx.coroutines.flow.Flow<Unit> = emptyFlow(),
    ) = LibrarySearchViewModel(
        searchService = provider,
        library = library,
        playlistPreviews = PlaylistPreviewProvider { id, limit -> playlists.playlistTracks(id, limit) },
        artwork = artwork,
        libraryUpdates = MutableStateFlow(LibrarySnapshot()),
        playlistChanges = playlistChanges,
        favoriteChanges = favoriteChanges,
    )

    private suspend fun awaitState(
        vm: LibrarySearchViewModel,
        predicate: () -> Boolean,
    ) = awaitConditionSuspend(timeoutMs = 5_000, message = "Timed out waiting for search state", pumpMain = false, pollMs = 5) {
        predicate()
    }

    private suspend fun importTrack(
        path: String,
        title: String,
        album: String,
        trackNumber: Int = 0,
        discNumber: Int = 0,
        albumArtist: String = "",
    ): TrackImport {
        val value =
            com.amwolfstein.sistrum.domain.LibraryPolicy.build(
                MetadataRead(
                    track =
                        Track(
                            path = path,
                            title = title,
                            rawArtistNames = "Artist",
                            rawAlbumArtistNames = albumArtist,
                            mtime = 1,
                            trackNumber = trackNumber,
                            discNumber = discNumber,
                        ),
                    album = Album(title = album),
                ),
                LibrarySettings(),
                Md5LibraryIdentity::id,
            )
        library.persist(value)
        return value
    }

    @Test
    fun G_09_local_results_keep_albums_lazy_and_playlist_previews_in_order() =
        runBlocking {
            val third =
                importTrack(
                    "/Music/blue-a.flac",
                    "Blue Three",
                    "Blue Album",
                    trackNumber = 3,
                    albumArtist = "Blue Band",
                )
            importTrack("/Music/blue-b.flac", "Other Two", "Blue Album", trackNumber = 2, albumArtist = "Blue Band")
            val first =
                importTrack(
                    "/Music/blue-c.flac",
                    "Blue One",
                    "Blue Album",
                    trackNumber = 1,
                    albumArtist = "Blue Band",
                )
            val albumId = first.track.albumID!!
            val trackIds = library.allTracks().map { it.id }
            playlists.create(Playlist(id = "mix", name = "Blue Band Mix"), trackIds.take(1))
            val vm =
                LibrarySearchViewModel(
                    searchService = LocalSearchService(library, playlists),
                    library = library,
                    playlistPreviews = PlaylistPreviewProvider { id, limit -> playlists.playlistTracks(id, limit) },
                    artwork = artwork,
                    libraryUpdates = MutableStateFlow(LibrarySnapshot()),
                    playlistChanges = emptyFlow(),
                    favoriteChanges = emptyFlow(),
                )
            vm.setQuery("blue band")
            awaitState(vm) { vm.uiState.value.resultsQuery == "blue band" && !vm.uiState.value.loading }
            val state = vm.uiState.value
            assertEquals(1, state.albums.size)
            assertEquals("Blue Album", state.albums.single().title)
            assertEquals("album tracks are not expanded until an action asks", 0, state.tracks.size)

            val loaded = CompletableDeferred<List<com.amwolfstein.sistrum.domain.Track>>()
            vm.loadAlbumTracks(albumId) { loaded.complete(it) }
            val albumTracks = withTimeout(5_000) { loaded.await() }
            assertEquals(
                "the action sees the whole album in disc/track order",
                listOf("Blue One", "Other Two", "Blue Three"),
                albumTracks.map { it.title },
            )
            assertEquals(third.track.id, albumTracks.last().id)

            val playlist = state.playlists.single { it.id == "mix" }
            assertEquals(listOf(trackIds.first()), playlist.trackIds)
        }

    @Test
    fun G_09_playlist_preview_uses_live_smart_evaluation_first_four_in_order() =
        runBlocking {
            val titles = listOf("Echo", "Alpha", "Delta", "Bravo", "Charlie", "Foxtrot")
            val ids =
                titles.mapIndexed { index, title ->
                    val imported = importTrack("/Music/smart-$index.flac", title, "Smart Album")
                    library.updateFavorite(imported.track.id, true)
                    imported.track.id
                }
            val service =
                PlaylistService(
                    repository = playlists,
                    files =
                        object : PlaylistFiles {
                            override suspend fun read(location: String) = throw UnsupportedOperationException()

                            override suspend fun write(
                                name: String,
                                tracks: List<Track>,
                                location: String,
                            ) = throw UnsupportedOperationException()
                        },
                    artwork = PlaylistArtworkStore { throw UnsupportedOperationException() },
                )
            val live = service.createSmart("Smart Mix", config = SmartPlaylistConfig.Favorites)
            val vm =
                LibrarySearchViewModel(
                    searchService = LocalSearchService(library, playlists),
                    library = library,
                    playlistPreviews = service,
                    artwork = artwork,
                    libraryUpdates = MutableStateFlow(LibrarySnapshot()),
                    playlistChanges = emptyFlow(),
                    favoriteChanges = emptyFlow(),
                )
            vm.setQuery("smart")
            awaitState(vm) { vm.uiState.value.resultsQuery == "smart" && !vm.uiState.value.loading }
            val playlist =
                vm.uiState.value.playlists
                    .single { it.id == live.id }
            val expected = service.previewTracks(live.id, 4).map { it.id }
            assertEquals("previewTracks keeps the live evaluation order", expected, playlist.trackIds)
            assertEquals("exactly four preview covers", 4, expected.size)
            assertTrue("the preview rows come from the live matches", expected.all { it in ids })
            assertTrue("live smart membership is not stored", playlists.trackIDs(live.id).isEmpty())
        }

    @Test
    fun D_SRC_01_new_input_cancels_and_never_labels_a_stale_result() =
        runBlocking {
            val oldEntered = CompletableDeferred<Unit>()
            val releaseOld = CompletableDeferred<Unit>()
            val oldFinished = CompletableDeferred<Unit>()
            val provider =
                object : SearchProvider {
                    override suspend fun search(text: String): LocalSearchResults {
                        if (text == "old") {
                            oldEntered.complete(Unit)
                            try {
                                releaseOld.await()
                            } finally {
                                oldFinished.complete(Unit)
                            }
                        }
                        return LocalSearchResults()
                    }
                }
            val vm = viewModel(provider)
            vm.setQuery("old")
            oldEntered.await()
            vm.setQuery("new")
            assertNull("old rows are not kept under the new query", vm.uiState.value.resultsQuery)
            assertTrue(vm.uiState.value.loading)
            awaitState(vm) { vm.uiState.value.resultsQuery == "new" && !vm.uiState.value.loading }
            releaseOld.complete(Unit)
            withTimeout(5_000) { oldFinished.await() }
            assertEquals("new", vm.uiState.value.resultsQuery)
            assertEquals("new", vm.uiState.value.query)
        }

    @Test
    fun G_09_playlist_and_favorite_events_refresh_the_visible_query() =
        runBlocking {
            var calls = 0
            val provider =
                object : SearchProvider {
                    override suspend fun search(text: String): LocalSearchResults {
                        calls++
                        return LocalSearchResults()
                    }
                }
            val playlistChanges = kotlinx.coroutines.flow.MutableSharedFlow<Unit>()
            val favoriteChanges = kotlinx.coroutines.flow.MutableSharedFlow<Unit>()
            val vm = viewModel(provider, playlistChanges, favoriteChanges)
            vm.setQuery("mix")
            awaitState(vm) { calls == 1 && vm.uiState.value.resultsQuery == "mix" }
            playlistChanges.emit(Unit)
            awaitState(vm) { calls == 2 }
            assertEquals("mix", vm.uiState.value.resultsQuery)
            favoriteChanges.emit(Unit)
            awaitState(vm) { calls == 3 }
            assertEquals("mix", vm.uiState.value.resultsQuery)
        }

    @Test
    fun D_SRC_01_failed_search_shows_retry_and_recovers() =
        runBlocking {
            var fail = true
            val provider =
                object : SearchProvider {
                    override suspend fun search(text: String): LocalSearchResults {
                        if (fail) error("index unavailable")
                        return LocalSearchResults()
                    }
                }
            val vm = viewModel(provider)
            vm.setQuery("broken")
            awaitState(vm) { vm.uiState.value.failed }
            assertTrue(vm.uiState.value.failed)
            assertNull(vm.uiState.value.resultsQuery)
            fail = false
            vm.retry()
            awaitState(vm) { !vm.uiState.value.failed && vm.uiState.value.resultsQuery == "broken" }
            assertFalse(vm.uiState.value.loading)
        }
}
