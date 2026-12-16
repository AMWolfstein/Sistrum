package com.amwolfstein.sistrum.parity.listening

import android.app.Application
import android.os.Looper
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import com.amwolfstein.sistrum.library.listening.AnalyticsRepository
import com.amwolfstein.sistrum.library.listening.AnalyticsService
import com.amwolfstein.sistrum.library.listening.LibraryInsights
import com.amwolfstein.sistrum.library.listening.ListeningInsights
import com.amwolfstein.sistrum.library.listening.ListeningRange
import com.amwolfstein.sistrum.library.listening.LocalListeningRepository
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.playlists.LocalPlaylistRepository
import com.amwolfstein.sistrum.library.playlists.PlaylistArtworkStore
import com.amwolfstein.sistrum.library.playlists.PlaylistFiles
import com.amwolfstein.sistrum.library.playlists.PlaylistService
import com.amwolfstein.sistrum.library.storage.AirmedyStorage
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.player.PlaybackController
import com.amwolfstein.sistrum.ui.screens.InsightPeriod
import com.amwolfstein.sistrum.ui.screens.InsightSourceFilter
import com.amwolfstein.sistrum.ui.screens.InsightViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class InsightRefreshPathTest {
    private lateinit var root: File
    private lateinit var storage: AirmedyStorage
    private lateinit var listening: LocalListeningRepository
    private lateinit var artwork: DiskArtworkCache
    private lateinit var analytics: FakeAnalytics
    private lateinit var service: PlaylistService
    private val mainDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = runBlocking {
        Dispatchers.setMain(mainDispatcher)
        root = File(System.getProperty("java.io.tmpdir"), "airmedy-insight-path-${System.nanoTime()}").apply { mkdirs() }
        storage = AirmedyStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
        storage.start()
        listening = LocalListeningRepository(storage.database, sourceDeviceId = { "phone" })
        artwork = DiskArtworkCache(File(root, "artwork"), Dispatchers.IO)
        analytics = FakeAnalytics()
        val library = LocalLibraryRepository(storage.database)
        service = PlaylistService(
            LocalPlaylistRepository(storage.database, library),
            object : PlaylistFiles {
                override suspend fun read(location: String) = error("not used")
                override suspend fun write(name: String, tracks: List<com.amwolfstein.sistrum.domain.Track>, location: String) = Unit
            },
            object : PlaylistArtworkStore {
                override suspend fun importCover(data: ByteArray) = error("not used")
            },
        )
        db().execSQL(
            "INSERT INTO daily_track_listening_stats (sourceDeviceId,localDate,trackId,listenedSeconds,playCount) VALUES ('phone','2025-03-12','local',60,1)",
        )
        db().execSQL(
            "INSERT INTO daily_track_listening_stats (sourceDeviceId,localDate,trackId,listenedSeconds,playCount) VALUES ('desktop','2025-03-12','remote',120,1)",
        )
        db().execSQL(
            "INSERT INTO daily_track_listening_stats (sourceDeviceId,localDate,trackId,listenedSeconds,playCount) VALUES ('other-phone','2025-03-12','remote-2',30,1)",
        )
        db().execSQL(
            "INSERT INTO daily_track_listening_stats (sourceDeviceId,localDate,trackId,listenedSeconds,playCount) VALUES ('old-tablet','2025-03-12','remote-3',15,1)",
        )
    }

    @After
    fun tearDown() {
        storage.close()
        root.deleteRecursively()
        Dispatchers.resetMain()
    }

    @Test
    fun D_LST_11_playlist_create_and_delete_refresh_home_metrics() = runBlocking {
        val viewModel = viewModel()
        awaitState { viewModel.uiState.value.library.tracks == 3 }
        val before = analytics.libraryCalls.get()

        val playlist = service.create("Mix")
        awaitState { analytics.libraryCalls.get() > before }
        val afterCreate = analytics.libraryCalls.get()
        service.delete(playlist.id)
        awaitState { analytics.libraryCalls.get() > afterCreate }
    }

    @Test
    fun D_LST_11_failed_section_exposes_error_and_retry_recovers() = runBlocking {
        val viewModel = viewModel()
        awaitState { viewModel.uiState.value.listening.listenedSeconds == 100 }
        analytics.failListening = true
        viewModel.setListeningPeriod(InsightPeriod.ThirtyDays)
        awaitState { viewModel.uiState.value.listeningFailed }
        assertTrue(viewModel.uiState.value.failed)
        assertEquals("last good data stays visible", 100, viewModel.uiState.value.listening.listenedSeconds)
        assertEquals(InsightPeriod.ThirtyDays, viewModel.uiState.value.listeningPeriod)
        assertEquals(InsightPeriod.SevenDays, viewModel.uiState.value.listeningResultPeriod)

        analytics.failListening = false
        viewModel.retry()
        awaitState { !viewModel.uiState.value.listeningFailed && viewModel.uiState.value.listening.listenedSeconds == 100 }
        assertEquals(InsightPeriod.ThirtyDays, viewModel.uiState.value.listeningResultPeriod)
    }

    @Test
    fun D_LST_11_source_read_failure_shows_error_and_retry_recovers() = runBlocking {
        var failSource = false
        val flaky = LocalListeningRepository(
            storage.database,
            sourceDeviceId = { if (failSource) error("source unavailable") else "phone" },
        )
        val viewModel = viewModel(flaky)
        awaitState { viewModel.uiState.value.listening.listenedSeconds == 100 }
        failSource = true
        viewModel.setListeningPeriod(InsightPeriod.ThirtyDays)
        awaitState { viewModel.uiState.value.sourceFailed }
        assertTrue(viewModel.uiState.value.failed)
        assertEquals(100, viewModel.uiState.value.listening.listenedSeconds)
        failSource = false
        viewModel.retry()
        awaitState { !viewModel.uiState.value.failed && viewModel.uiState.value.listening.listenedSeconds == 100 }
    }

    @Test
    fun D_LST_09_D_LST_11_figures_kept_after_a_failed_source_change_name_their_source() = runBlocking {
        val viewModel = viewModel()
        awaitState { viewModel.uiState.value.listening.listenedSeconds == 100 }
        val shown = viewModel.uiState.value.sourceFilter
        assertEquals(shown, viewModel.uiState.value.listeningResultSource)

        analytics.failListening = true
        viewModel.setSourceFilter(InsightSourceFilter.Device("other-phone"))
        awaitState { viewModel.uiState.value.listeningFailed }
        assertEquals(InsightSourceFilter.Device("other-phone"), viewModel.uiState.value.sourceFilter)
        assertEquals("the figures still belong to the earlier source", shown, viewModel.uiState.value.listeningResultSource)
    }

    @Test
    fun D_LST_09_an_overtaken_source_read_does_not_reset_the_chosen_source() = runBlocking {
        val gate = AtomicReference<CompletableDeferred<Unit>?>()
        val held = LocalListeningRepository(
            storage.database,
            sourceDeviceId = {
                gate.getAndSet(null)?.let { waiting -> withContext(NonCancellable) { waiting.await() } }
                "phone"
            },
        )
        val chosen = InsightSourceFilter.Device("other-phone")
        val viewModel = viewModel(held)
        awaitState { viewModel.uiState.value.listening.listenedSeconds == 100 }
        viewModel.setSourceFilter(chosen)
        awaitState { viewModel.uiState.value.listeningResultSource == chosen }

        val release = CompletableDeferred<Unit>()
        gate.set(release)
        viewModel.setLibraryPeriod(InsightPeriod.ThirtyDays)
        awaitState { gate.get() == null }
        viewModel.setListeningPeriod(InsightPeriod.ThirtyDays)
        awaitState { viewModel.uiState.value.listeningResultPeriod == InsightPeriod.ThirtyDays }
        // The held read now sees a list without the source the newer read offered.
        db().execSQL("DELETE FROM daily_track_listening_stats WHERE sourceDeviceId = 'other-phone'")
        release.complete(Unit)
        repeat(30) {
            mainDispatcher.scheduler.advanceUntilIdle()
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        assertEquals(chosen, viewModel.uiState.value.sourceFilter)
    }

    @Test
    fun D_LST_09_a_stale_source_read_does_not_override_the_newer_choice() = runBlocking {
        val libraryGate = CompletableDeferred<Unit>()
        val listeningGate = CompletableDeferred<Unit>()
        analytics.blockFirstLibrary = libraryGate
        analytics.blockFirstListening = listeningGate
        val viewModel = viewModel()
        awaitState { analytics.libraryCalls.get() == 1 }
        viewModel.setSourceFilter(InsightSourceFilter.Device("other-phone"))
        awaitState { analytics.listeningCalls.get() == 1 }
        libraryGate.complete(Unit)
        delay(200)
        listeningGate.complete(Unit)
        awaitState { viewModel.uiState.value.listening.listenedSeconds == 100 }
        assertEquals(InsightSourceFilter.Device("other-phone"), viewModel.uiState.value.sourceFilter)
        assertEquals(InsightPeriod.SevenDays, viewModel.uiState.value.listeningResultPeriod)
        assertTrue(viewModel.uiState.value.sourceOptions.any { it.filter == InsightSourceFilter.Device("other-phone") })
        assertTrue(viewModel.uiState.value.sourceOptions.any { it.filter == InsightSourceFilter.Device("other-phone") })
        assertTrue(viewModel.uiState.value.sourceOptions.any { it.filter == InsightSourceFilter.Device("old-tablet") })
    }

    private fun viewModel(listeningRepository: LocalListeningRepository = listening): InsightViewModel = InsightViewModel(
        analytics = AnalyticsService(analytics, now = { 1_700_000_000_000L }),
        listening = listeningRepository,
        playbackController = PlaybackController(RuntimeEnvironment.getApplication()) { null },
        artwork = artwork,
        libraryUpdates = flowOf(Unit),
        playlistChanges = service.changes().let { changes -> kotlinx.coroutines.flow.flow { changes.collect { emit(Unit) } } },
    )

    private suspend fun awaitState(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition()) {
            if (System.nanoTime() > deadline) fail("Timed out waiting for insight state")
            mainDispatcher.scheduler.advanceUntilIdle()
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun db() = storage.database.openHelper.writableDatabase

    private class FakeAnalytics : AnalyticsRepository {
        val libraryCalls = AtomicInteger()
        val listeningCalls = AtomicInteger()
        @Volatile var failListening = false
        @Volatile var blockFirstLibrary: CompletableDeferred<Unit>? = null
        @Volatile var blockFirstListening: CompletableDeferred<Unit>? = null

        override suspend fun libraryInsights(range: ListeningRange, now: Long): LibraryInsights {
            libraryCalls.incrementAndGet()
            blockFirstLibrary?.let { gate ->
                blockFirstLibrary = null
                // A blocking SQLite read finishes even when its coroutine is cancelled.
                withContext(NonCancellable) { gate.await() }
            }
            return LibraryInsights(
                tracks = 3,
                albums = 1,
                artists = 1,
                playlists = 0,
                bytes = 300,
                growth = emptyList(),
                quality = emptyMap(),
            )
        }

        override suspend fun listeningInsights(range: ListeningRange, sourceIds: Set<String>?, now: Long): ListeningInsights {
            listeningCalls.incrementAndGet()
            blockFirstListening?.let { gate ->
                blockFirstListening = null
                withContext(NonCancellable) { gate.await() }
            }
            if (failListening) error("insight load failed")
            return ListeningInsights(
                seconds = 100,
                plays = 1,
                streak = 1,
                change = null,
                activity = emptyList(),
                outcomes = emptyMap(),
                averageSessionSeconds = null,
                genres = emptyList(),
                topArtists = emptyList(),
                topTracks = emptyList(),
            )
        }
    }
}
