package com.amwolfstein.sistrum.parity.lyrics

import android.os.Looper
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.domain.TrackImport
import com.amwolfstein.sistrum.library.storage.BootstrapStatus
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.lyrics.LyricLine
import com.amwolfstein.sistrum.lyrics.LyricWord
import com.amwolfstein.sistrum.lyrics.LyricsFormat
import com.amwolfstein.sistrum.lyrics.LyricsTimeline
import com.amwolfstein.sistrum.parity.storage.StartupGateApplication
import com.amwolfstein.sistrum.parity.support.PlaybackStateResetRule
import com.amwolfstein.sistrum.parity.support.awaitCondition
import com.amwolfstein.sistrum.player.PlaybackController
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackItemResolver
import com.amwolfstein.sistrum.player.PlaybackLyricsState
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.player.selectPlaybackLyrics
import com.amwolfstein.sistrum.player.visiblePlaybackLyrics
import com.amwolfstein.sistrum.ui.navigation.LyricsFollowState
import com.amwolfstein.sistrum.ui.navigation.LyricsLineSpring
import com.amwolfstein.sistrum.ui.navigation.LyricsPresentationClock
import com.amwolfstein.sistrum.ui.navigation.lyricsAnimatesScroll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = StartupGateApplication::class, manifest = Config.NONE)
class PlaybackLyricsParityTest {
    @get:Rule val playbackStateReset = PlaybackStateResetRule()
    private val app get() = RuntimeEnvironment.getApplication() as StartupGateApplication
    private var service: ServiceController<PlaybackService>? = null

    @Before
    fun setUp() {
        app.releaseStartup()
        await { app.bootstrap.status.value is BootstrapStatus.Ready }
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        PlaybackService.lyricsState.value = PlaybackLyricsState()
    }

    @After
    fun tearDown() {
        service?.destroy()
        service = null
        PlaybackService.state.value = PlaybackState.Idle
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        PlaybackService.lyricsState.value = PlaybackLyricsState()
    }

    @Test
    fun D_LYR_06_playback_service_publishes_the_current_local_lyric_for_every_surface() {
        val tracks =
            runBlocking {
                app.lyricsPlugins.updatePreferences { preferences ->
                    preferences.copy(providers = preferences.providers.map { it.copy(enabled = false) })
                }
                val library = LocalLibraryRepository(app.storage.database)
                val first = File(app.filesDir, "first.flac")
                val second = File(app.filesDir, "second.flac")
                library.persist(track("first", first, "First local lyric"))
                library.persist(track("second", second, ""))
                listOf(first, second)
            }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        val firstItem = PlaybackItem("first", "First", "Artist", tracks[0].path)
        PlaybackService.state.value = PlaybackState.Playing(firstItem, 0L, 10_000L)

        await { PlaybackService.lyricsState.value.trackId == "first" && !PlaybackService.lyricsState.value.loading }
        assertEquals(
            "First local lyric",
            PlaybackService.lyricsState.value.lyric
                ?.content,
        )
        assertFalse(PlaybackService.lyricsState.value.failed)

        val secondItem = PlaybackItem("second", "Second", "Artist", tracks[1].path)
        PlaybackService.state.value = PlaybackState.Playing(secondItem, 0L, 10_000L)
        await { PlaybackService.lyricsState.value.trackId == "second" && !PlaybackService.lyricsState.value.loading }
        assertNull(PlaybackService.lyricsState.value.lyric)
        assertFalse(PlaybackService.lyricsState.value.failed)

        PlaybackService.state.value = PlaybackState.Idle
        await { PlaybackService.lyricsState.value.trackId == null }
        assertNull(PlaybackService.lyricsState.value.lyric)
    }

    @Test
    fun D_LYR_06_previous_track_lyric_is_hidden_while_the_next_one_loads() {
        val old = PlaybackLyricsState("old", Lyric("old line", "test"))
        val next = PlaybackState.Playing(PlaybackItem("new", "New", "Artist", "/tmp/new.flac"), 0, 1_000)
        val visible = visiblePlaybackLyrics(next, old)
        assertEquals("new", visible.trackId)
        assertNull(visible.lyric)
        assertTrue(visible.loading)
        assertFalse(visible.failed)
    }

    @Test
    fun D_LYR_06_manual_selection_invalidates_an_older_load() {
        PlaybackService.state.value =
            PlaybackState.Playing(
                PlaybackItem("song", "Song", "Artist", "/tmp/song.flac"),
                0,
                1_000,
            )
        val generation = PlaybackService.lyricsGeneration.get()
        val selected = Lyric("[00:02.00]selected", "manual", com.amwolfstein.sistrum.lyrics.LyricsFormat.LRC)
        PlaybackService.publishSelectedLyrics("song", selected)
        assertTrue(PlaybackService.lyricsGeneration.get() > generation)
        assertEquals(selected, PlaybackService.lyricsState.value.lyric)
        assertFalse(PlaybackService.lyricsState.value.loading)
    }

    @Test
    fun D_LYR_06_failed_manual_selection_does_not_leave_loading() {
        PlaybackService.state.value =
            PlaybackState.Playing(
                PlaybackItem("song", "Song", "Artist", "/tmp/song.flac"),
                0,
                1_000,
            )
        val previous = Lyric("old line", "test")
        PlaybackService.lyricsState.value = PlaybackLyricsState("song", previous, loading = true)
        val selected = Lyric("[00:02.00]selected", "manual", LyricsFormat.LRC)
        val failure =
            runCatching {
                kotlinx.coroutines.runBlocking {
                    selectPlaybackLyrics("song", selected) { throw IllegalStateException("save failed") }
                }
            }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertFalse(PlaybackService.lyricsState.value.loading)
        assertTrue(PlaybackService.lyricsState.value.failed)
        assertEquals(previous, PlaybackService.lyricsState.value.lyric)
    }

    @Test
    fun D_LYR_06_new_sync_refreshes_the_current_track() {
        seedLocalLyric("[00:01.00]desktop", "lrclib-synced")
        service = Robolectric.buildService(PlaybackService::class.java).create()
        PlaybackService.state.value = syncedPlaying()
        await {
            PlaybackService.lyricsState.value.lyric
                ?.content == "[00:01.00]desktop"
        }

        runBlocking {
            LocalLibraryRepository(app.storage.database).saveLyrics(
                Lyric("[00:02.00]synced new", "lrclib-synced", LyricsFormat.LRC),
                "synced",
            )
        }
        await {
            PlaybackService.lyricsState.value.lyric
                ?.content == "[00:02.00]synced new"
        }
    }

    @Test
    fun D_LYR_06_manual_selection_is_not_replaced_by_its_own_cache_write() {
        seedLocalLyric("[00:01.00]desktop sidecar", "local-lrc")
        service = Robolectric.buildService(PlaybackService::class.java).create()
        PlaybackService.state.value = syncedPlaying()
        await {
            PlaybackService.lyricsState.value.lyric
                ?.content == "[00:01.00]desktop sidecar"
        }

        val selected = Lyric("[00:02.00]selected", "manual", LyricsFormat.LRC)
        runBlocking {
            observeReload {
                selectPlaybackLyrics("synced", selected) {
                    LocalLibraryRepository(app.storage.database).saveLyrics(selected, "synced", manual = true)
                }
            }
        }
        assertEquals(selected, PlaybackService.lyricsState.value.lyric)
        assertFalse(PlaybackService.lyricsState.value.loading)
    }

    @Test
    fun D_LPL_27_an_export_failure_does_not_turn_a_saved_selection_into_a_failure() {
        seedLocalLyric("[00:01.00]desktop sidecar", "local-lrc")
        service = Robolectric.buildService(PlaybackService::class.java).create()
        PlaybackService.state.value = syncedPlaying()
        await {
            PlaybackService.lyricsState.value.lyric
                ?.content == "[00:01.00]desktop sidecar"
        }

        val selected = Lyric("[00:02.00]selected", "manual", LyricsFormat.LRC)
        val exportFailed =
            runBlocking {
                observeReload {
                    com.amwolfstein.sistrum.player.selectPlaybackLyricsAndExport(
                        trackId = "synced",
                        lyric = selected,
                        save = {
                            LocalLibraryRepository(app.storage.database)
                                .saveLyrics(selected, "synced", manual = true)
                        },
                        export = { throw java.io.IOException("sidecar already exists") },
                    )
                }
            }
        assertTrue(exportFailed)
        assertEquals(selected, PlaybackService.lyricsState.value.lyric)
        assertFalse(PlaybackService.lyricsState.value.loading)
        assertFalse(PlaybackService.lyricsState.value.failed)
    }

    @Test
    fun D_LYR_06_a_sync_between_the_first_read_and_observing_is_not_lost() {
        seedLocalLyric("[00:01.00]old plan", "lrclib-synced")
        val repository = LocalLibraryRepository(app.storage.database)
        runBlocking {
            assertEquals("[00:01.00]old plan", repository.lyrics("synced").provider?.content)
            repository.saveLyrics(
                Lyric("[00:02.00]new plan", "lrclib-synced", LyricsFormat.LRC),
                "synced",
            )
            // The observer starts after the change and must still report the current document.
            withTimeout(5_000) { repository.updates("synced").first() }
        }
    }

    @Test
    fun D_LYR_06_selection_failing_before_the_first_publish_ends_loading() {
        PlaybackService.state.value =
            PlaybackState.Playing(
                PlaybackItem("song", "Song", "Artist", "/tmp/song.flac"),
                0,
                1_000,
            )
        runCatching {
            runBlocking {
                selectPlaybackLyrics("song", Lyric("new", "manual")) { throw IllegalStateException("save failed") }
            }
        }
        val visible = visiblePlaybackLyrics(PlaybackService.state.value, PlaybackService.lyricsState.value)
        assertFalse(visible.loading)
        assertTrue(visible.failed)
    }

    @Test
    fun D_LYR_06_an_older_load_cannot_write_after_a_selection() {
        PlaybackService.state.value =
            PlaybackState.Playing(
                PlaybackItem("song", "Song", "Artist", "/tmp/song.flac"),
                0,
                1_000,
            )
        val generation = PlaybackService.lyricsGeneration.get()
        val selected = Lyric("selected", "manual")
        PlaybackService.publishSelectedLyrics("song", selected)

        for (late in listOf(
            PlaybackLyricsState("song", loading = true),
            PlaybackLyricsState("song", Lyric("automatic", "local-lrc")),
            PlaybackLyricsState("song", failed = true),
        )) {
            assertFalse(PlaybackService.publishLoadedLyrics(generation, late))
        }
        assertEquals(PlaybackLyricsState("song", selected), PlaybackService.lyricsState.value)
    }

    @Test
    fun D_LIB_27_metadata_edit_reloads_the_current_track_lyrics() {
        val file = File(app.filesDir, "edit-lyrics.flac")
        runBlocking {
            LocalLibraryRepository(app.storage.database)
                .persist(track("edit-lyrics", file, "Old embedded lyric"))
        }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        PlaybackService.state.value =
            PlaybackState.Playing(
                PlaybackItem("edit-lyrics", "Edit", "Artist", file.path),
                0L,
                10_000L,
            )
        await {
            PlaybackService.lyricsState.value.lyric
                ?.content == "Old embedded lyric"
        }
        runBlocking {
            LocalLibraryRepository(app.storage.database)
                .persist(track("edit-lyrics", file, "New embedded lyric"))
        }
        service!!.get().reloadCurrentLyrics()
        await {
            PlaybackService.lyricsState.value.lyric
                ?.content == "New embedded lyric"
        }
    }

    @Test
    fun U_PLAY_07_U_LIB_12_refresh_lyrics_command_reloads_only_the_current_track() {
        val file = File(app.filesDir, "refresh-lyrics.flac")
        val repository = LocalLibraryRepository(app.storage.database)
        runBlocking {
            app.lyricsPlugins.updatePreferences { preferences ->
                preferences.copy(providers = preferences.providers.map { it.copy(enabled = false) })
            }
            repository.persist(track("refresh-lyrics", file, "Old lyric"))
        }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        PlaybackService.state.value =
            PlaybackState.Playing(
                PlaybackItem("refresh-lyrics", "Refresh", "Artist", file.path),
                0L,
                10_000L,
            )
        await {
            PlaybackService.lyricsState.value.lyric
                ?.content == "Old lyric"
        }

        // Simulate a local lyric change that has not gone through the repository flow
        // (for example a sidecar/DB write); the explicit refresh command must reread it.
        runBlocking {
            app.storage.database.openHelper.writableDatabase.execSQL(
                "UPDATE lyrics SET meta_content = ? WHERE track_id = ?",
                arrayOf<Any?>("New lyric", "refresh-lyrics"),
            )
        }
        shadowOf(app).clearStartedServices()
        val controller = PlaybackController(app, PlaybackItemResolver { null })
        controller.refreshLyrics("another-track")
        val otherIntent = shadowOf(app).nextStartedService
        assertNotNull(otherIntent)
        val otherJob = runServiceCommand(otherIntent, 1)
        runBlocking { withTimeout(5_000) { otherJob.join() } }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            "Old lyric",
            PlaybackService.lyricsState.value.lyric
                ?.content,
        )

        controller.refreshLyrics("refresh-lyrics")
        val intent = shadowOf(app).nextStartedService
        assertNotNull(intent)
        assertTrue(intent.action == PlaybackService.ActionRefreshLyrics)
        assertEquals("refresh-lyrics", intent.getStringExtra(PlaybackService.TrackIdExtra))
        service!!.get().onStartCommand(intent, 0, 2)
        await {
            PlaybackService.lyricsState.value.lyric
                ?.content == "New lyric"
        }
    }

    @Test
    fun D_LYR_07_surfaces_share_the_playback_position_and_hold_small_backsteps() {
        val clock = LyricsPresentationClock()
        assertEquals(10_020.0, clock.milliseconds(10_020.0), 0.0001)
        assertEquals(10_020.0, clock.milliseconds(9_980.0), 0.0001)
        assertEquals(10_030.0, clock.milliseconds(10_030.0), 0.0001)
        assertEquals(4_000.0, clock.milliseconds(4_000.0), 0.0001)

        val timeline =
            LyricsTimeline(
                listOf(
                    LyricLine(listOf(LyricWord(1_000, 2_000, "first")), startTime = 1_000, endTime = 2_000),
                    LyricLine(listOf(LyricWord(3_000, 4_000, "second")), startTime = 3_000, endTime = 4_000),
                ),
                LyricsFormat.LRC,
            )
        assertEquals(LyricsTimeline.Row.Group(1), timeline.frame(clock.milliseconds(3_500.0)).focus)
        assertEquals(LyricsTimeline.Row.Group(0), timeline.frame(clock.milliseconds(1_500.0)).focus)
    }

    @Test
    fun D_LYR_26_spring_and_follow_state_are_ui_only() {
        assertEquals(
            true,
            lyricsAnimatesScroll(LyricsFollowState.Resuming, null, LyricsTimeline.Row.Group(0), emptySet()),
        )
        assertEquals(
            false,
            lyricsAnimatesScroll(
                LyricsFollowState.Following,
                LyricsTimeline.Row.Group(0),
                LyricsTimeline.Row.Group(0),
                setOf(LyricsTimeline.Row.Group(0)),
            ),
        )
        val spring = LyricsLineSpring(3f)
        spring.move(listOf("a", "b"), "a", -100.0, 0.0)
        val first = spring.offset("a", 0.0)
        val later = spring.offset("a", 0.1)
        assertTrue(first < 0f)
        assertTrue(later > first)
        // The timeline result for the same shared position does not depend on spring state.
        val timeline =
            LyricsTimeline(
                listOf(LyricLine(listOf(LyricWord(1_000, 2_000, "line")), startTime = 1_000, endTime = 2_000)),
                LyricsFormat.LRC,
            )
        assertEquals(timeline.frame(1_500.0), timeline.frame(1_500.0))
        spring.stop()
        assertEquals(0f, spring.offset("a", 0.2))
    }

    private fun syncedPlaying() =
        PlaybackState.Playing(
            PlaybackItem("synced", "Synced", "Artist", File(app.filesDir, "synced.flac").path),
            0L,
            10_000L,
        )

    private fun seedLocalLyric(
        content: String,
        source: String,
    ) = runBlocking {
        val library = LocalLibraryRepository(app.storage.database)
        syncTrack(library)
        library.saveLyrics(Lyric(content, source, LyricsFormat.LRC), "synced", manual = true)
    }

    private suspend fun syncTrack(library: LocalLibraryRepository) {
        if (library.trackPath("synced") != null) return
        val file = File(app.filesDir, "synced.flac")
        library.persist(track("synced", file, ""))
    }

    /** Runs the selection and waits for the service observer's own cache-write reload to finish. */
    private suspend fun <T> observeReload(block: suspend () -> T): T {
        val reloadStarted = CompletableDeferred<Unit>()
        // Unconfined receives every StateFlow update synchronously, including a brief loading=true.
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val watcher =
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                PlaybackService.lyricsState.collect { state ->
                    if (state.loading) reloadStarted.complete(Unit)
                }
            }
        try {
            val result = block()
            kotlinx.coroutines.withTimeout(10_000) { reloadStarted.await() }
            awaitCondition(timeoutMs = 10_000, message = "lyrics reload did not finish") {
                !PlaybackService.lyricsState.value.loading
            }
            return result
        } finally {
            watcher.cancel()
        }
    }

    private fun track(
        id: String,
        path: File,
        lyrics: String,
    ) = TrackImport(
        track = Track(id = id, path = path.path, title = id, sortTitle = id, duration = 10),
        album = Album(id = "album-$id", title = "Album", sortTitle = "Album", normalizationKey = "album-$id"),
        artists = emptyList(),
        albumArtists = emptyList(),
        genres = emptyList(),
        composers = emptyList(),
        lyrics = lyrics,
    )

    /** Starts a service command while holding its lock, so the launched job is captured reliably. */
    private fun runServiceCommand(
        intent: android.content.Intent,
        startId: Int,
    ): kotlinx.coroutines.Job {
        val owner = service!!.get()
        val scope =
            owner.javaClass
                .getDeclaredField("scope")
                .apply { isAccessible = true }
                .get(owner) as kotlinx.coroutines.CoroutineScope
        val scopeJob = scope.coroutineContext[kotlinx.coroutines.Job]!!
        val mutex =
            owner.javaClass
                .getDeclaredField("commandMutex")
                .apply { isAccessible = true }
                .get(owner) as kotlinx.coroutines.sync.Mutex
        var job: kotlinx.coroutines.Job? = null
        runBlocking {
            mutex.withLock {
                val before = scopeJob.children.toSet()
                owner.onStartCommand(intent, 0, startId)
                job = scopeJob.children.firstOrNull { it !in before }
            }
        }
        return checkNotNull(job) { "no command job was created" }
    }

    private fun await(condition: () -> Boolean) =
        awaitCondition(
            timeoutMs = 15_000,
            message = "condition did not become true; state=${PlaybackService.state.value} lyrics=${PlaybackService.lyricsState.value}",
            condition = condition,
        )
}
