package com.amwolfstein.sistrum.parity.listening

import android.app.Application
import android.os.Looper
import androidx.lifecycle.viewModelScope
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
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.parity.support.awaitConditionSuspend
import com.amwolfstein.sistrum.parity.support.idleMainLooper
import com.amwolfstein.sistrum.player.PlaybackController
import com.amwolfstein.sistrum.ui.screens.InsightPeriod
import com.amwolfstein.sistrum.ui.screens.InsightViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class InsightRefreshPathTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var listening: LocalListeningRepository
    private lateinit var artwork: DiskArtworkCache
    private lateinit var analytics: FakeAnalytics
    private lateinit var service: PlaylistService
    private val mainDispatcher = StandardTestDispatcher()
    private val viewModels = mutableListOf<InsightViewModel>()

    @Before
    fun setUp() =
        runBlocking {
            Dispatchers.setMain(mainDispatcher)
            root = File(System.getProperty("java.io.tmpdir"), "sistrum-insight-path-${System.nanoTime()}").apply { mkdirs() }
            storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false, ioDispatcher = Dispatchers.IO)
            storage.start()
            listening = LocalListeningRepository(storage.database, sourceDeviceId = { "phone" })
            artwork = DiskArtworkCache(File(root, "artwork"), Dispatchers.IO)
            analytics = FakeAnalytics()
            val library = LocalLibraryRepository(storage.database)
            service =
                PlaylistService(
                    LocalPlaylistRepository(storage.database, library),
                    object : PlaylistFiles {
                        override suspend fun read(location: String) = error("not used")

                        override suspend fun write(
                            name: String,
                            tracks: List<com.amwolfstein.sistrum.domain.Track>,
                            location: String,
                        ) = Unit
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
        // Cancel and join the view-model scopes while pumping the Main scheduler, before
        // resetting Main. A join timeout is a visible cleanup failure, never swallowed.
        var cleanupFailure: Throwable? = null
        try {
            viewModels.forEach { viewModel ->
                val scopeJob = viewModel.viewModelScope.coroutineContext[Job]
                scopeJob?.cancel()
                val deadline = System.nanoTime() + 5_000_000_000L
                while (scopeJob != null && !scopeJob.isCompleted) {
                    mainDispatcher.scheduler.advanceUntilIdle()
                    idleMainLooper()
                    if (System.nanoTime() >= deadline) {
                        throw AssertionError("viewModelScope did not finish within 5 s during teardown")
                    }
                    Thread.sleep(5)
                }
            }
        } catch (error: Throwable) {
            cleanupFailure = error
        } finally {
            viewModels.clear()
            mainDispatcher.scheduler.advanceUntilIdle()
            idleMainLooper()
            storage.close()
            root.deleteRecursively()
            Dispatchers.resetMain()
        }
        cleanupFailure?.let { throw it }
    }

    @Test
    fun D_LST_11_playlist_create_and_delete_refresh_home_metrics() =
        runBlocking {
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
    fun D_LST_11_failed_section_exposes_error_and_retry_recovers() =
        runBlocking {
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
    fun D_LST_11_source_read_failure_shows_error_and_retry_recovers() =
        runBlocking {
            var failSource = false
            val flaky =
                LocalListeningRepository(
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
    fun D_LST_09_D_LST_11_figures_kept_after_a_failed_range_change_still_come_from_this_phone() =
        runBlocking {
            val viewModel = viewModel()
            awaitState { viewModel.uiState.value.listening.listenedSeconds == 100 }
            assertEquals(setOf("phone"), analytics.lastSourceIds)
            val shown = viewModel.uiState.value.listeningResultPeriod
            assertEquals(InsightPeriod.SevenDays, shown)

            analytics.failListening = true
            viewModel.setListeningPeriod(InsightPeriod.ThirtyDays)
            awaitState { viewModel.uiState.value.listeningFailed }
            assertEquals(InsightPeriod.ThirtyDays, viewModel.uiState.value.listeningPeriod)
            assertEquals("the figures still belong to the earlier range", shown, viewModel.uiState.value.listeningResultPeriod)
            assertEquals(setOf("phone"), analytics.lastSourceIds)
        }

    @Test
    fun D_LST_09_an_overtaken_source_read_does_not_override_the_newer_request() =
        runBlocking {
            val gate = AtomicReference<CompletableDeferred<Unit>?>()
            val staleFinished = CompletableDeferred<Unit>()
            val held =
                LocalListeningRepository(
                    storage.database,
                    sourceDeviceId = {
                        val waiting = gate.getAndSet(null)
                        if (waiting != null) {
                            // The IO child's parent is this request's own launched coroutine; its
                            // completion means the overtaken refresh has processed its stale check.
                            val requestJob =
                                checkNotNull(currentCoroutineContext()[Job]?.parent) {
                                    "the overtaken request has no parent job"
                                }
                            requestJob.invokeOnCompletion { staleFinished.complete(Unit) }
                            withContext(NonCancellable) { waiting.await() }
                        }
                        "phone"
                    },
                )
            val viewModel = viewModel(held)
            awaitState { viewModel.uiState.value.listening.listenedSeconds == 100 }

            val release = CompletableDeferred<Unit>()
            gate.set(release)
            viewModel.setLibraryPeriod(InsightPeriod.ThirtyDays)
            awaitState { gate.get() == null }
            viewModel.setListeningPeriod(InsightPeriod.ThirtyDays)
            awaitState { viewModel.uiState.value.listeningResultPeriod == InsightPeriod.ThirtyDays }
            assertFalse("the stale request is still blocked before release", staleFinished.isCompleted)
            release.complete(Unit)
            awaitState { staleFinished.isCompleted }

            assertEquals(InsightPeriod.ThirtyDays, viewModel.uiState.value.libraryResultPeriod)
            assertEquals(InsightPeriod.ThirtyDays, viewModel.uiState.value.listeningResultPeriod)
        }

    @Test
    fun D_LST_09_a_stale_source_read_does_not_override_the_newer_choice() =
        runBlocking {
            val libraryGate = CompletableDeferred<Unit>()
            val listeningGate = CompletableDeferred<Unit>()
            val staleFinished = CompletableDeferred<Unit>()
            analytics.blockFirstLibrary = libraryGate
            analytics.holdListeningRange = ListeningRange.THIRTY_DAYS
            analytics.listeningGate = listeningGate
            analytics.onBlockedLibraryRequest = { requestJob ->
                requestJob.invokeOnCompletion { staleFinished.complete(Unit) }
            }
            try {
                val viewModel = viewModel()
                awaitState { analytics.libraryCalls.get() >= 1 }
                viewModel.setListeningPeriod(InsightPeriod.ThirtyDays)
                // Only a ThirtyDays listening read claims this hold, so startup SevenDays refreshes
                // cannot be mistaken for the specific newer request.
                awaitState { analytics.heldListeningCalls.get() >= 1 }
                assertFalse("the stale library request is still blocked before release", staleFinished.isCompleted)
                val stateBeforeStaleRelease = viewModel.uiState.value
                libraryGate.complete(Unit)
                // Wait for the specific older request to resume, build its discarded state and
                // return while the newer ThirtyDays listening read is still held.
                awaitState { staleFinished.isCompleted }
                assertSame(
                    "the stale read must not publish while the newer ThirtyDays read is held",
                    stateBeforeStaleRelease,
                    viewModel.uiState.value,
                )
                listeningGate.complete(Unit)
                awaitState { viewModel.uiState.value.listening.listenedSeconds == 100 }
                assertEquals(InsightPeriod.ThirtyDays, viewModel.uiState.value.listeningPeriod)
                assertEquals(InsightPeriod.ThirtyDays, viewModel.uiState.value.listeningResultPeriod)
                assertEquals(setOf("phone"), analytics.lastSourceIds)
            } finally {
                libraryGate.complete(Unit)
                listeningGate.complete(Unit)
            }
        }

    private fun viewModel(listeningRepository: LocalListeningRepository = listening): InsightViewModel =
        InsightViewModel(
            analytics = AnalyticsService(analytics, now = { 1_700_000_000_000L }),
            listening = listeningRepository,
            playbackController = PlaybackController(RuntimeEnvironment.getApplication()) { null },
            artwork = artwork,
            libraryUpdates = flowOf(Unit),
            playlistChanges = service.changes().let { changes -> kotlinx.coroutines.flow.flow { changes.collect { emit(Unit) } } },
        ).also { viewModels += it }

    private suspend fun awaitState(condition: () -> Boolean) {
        try {
            awaitConditionSuspend(timeoutMs = 5_000, message = "Timed out waiting for insight state", pumpMain = false, pollMs = 10) {
                mainDispatcher.scheduler.advanceUntilIdle()
                idleMainLooper()
                condition()
            }
        } catch (error: AssertionError) {
            throw AssertionError(
                "${error.message}; libraryCalls=${analytics.libraryCalls.get()} listeningCalls=${analytics.listeningCalls.get()} " +
                    "ui=${viewModels.lastOrNull()?.uiState?.value}",
                error,
            )
        }
    }

    private fun db() = storage.database.openHelper.writableDatabase

    private class FakeAnalytics : AnalyticsRepository {
        val libraryCalls = AtomicInteger()
        val listeningCalls = AtomicInteger()

        @Volatile var lastSourceIds: Set<String>? = null

        @Volatile var failListening = false

        @Volatile var blockFirstLibrary: CompletableDeferred<Unit>? = null

        @Volatile var onBlockedLibraryRequest: ((Job) -> Unit)? = null

        @Volatile var holdListeningRange: ListeningRange? = null

        @Volatile var listeningGate: CompletableDeferred<Unit>? = null
        val heldListeningCalls = AtomicInteger()
        private val gateLock = Any()

        override suspend fun libraryInsights(
            range: ListeningRange,
            now: Long,
        ): LibraryInsights {
            // Claim the first-call gate atomically before publishing the call count, so a
            // later request can never steal the block intended for the older one.
            val gate =
                synchronized(gateLock) {
                    blockFirstLibrary?.also { blockFirstLibrary = null }
                }
            libraryCalls.incrementAndGet()
            if (gate != null) {
                currentCoroutineContext()[Job]?.parent?.let { requestJob ->
                    onBlockedLibraryRequest?.invoke(requestJob)
                }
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

        override suspend fun listeningInsights(
            range: ListeningRange,
            sourceIds: Set<String>?,
            now: Long,
        ): ListeningInsights {
            listeningCalls.incrementAndGet()
            lastSourceIds = sourceIds
            val gate = listeningGate
            if (gate != null && holdListeningRange == range) {
                heldListeningCalls.incrementAndGet()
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
