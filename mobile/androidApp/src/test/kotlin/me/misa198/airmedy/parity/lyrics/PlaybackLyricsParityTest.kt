package me.misa198.airmedy.parity.lyrics

import android.os.Looper
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.misa198.airmedy.domain.Album
import me.misa198.airmedy.domain.Track
import me.misa198.airmedy.domain.TrackImport
import me.misa198.airmedy.library.storage.BootstrapStatus
import me.misa198.airmedy.library.storage.LocalLibraryRepository
import me.misa198.airmedy.lyrics.Lyric
import me.misa198.airmedy.lyrics.LyricLine
import me.misa198.airmedy.lyrics.LyricWord
import me.misa198.airmedy.lyrics.LyricsFormat
import me.misa198.airmedy.lyrics.LyricsTimeline
import me.misa198.airmedy.lyrics.SyncedLyricsRepository
import me.misa198.airmedy.parity.storage.StartupGateApplication
import me.misa198.airmedy.sync.AndroidLibrarySyncStore
import me.misa198.airmedy.sync.SyncDocumentEntity
import me.misa198.airmedy.sync.SyncPlanEntity
import me.misa198.airmedy.sync.SyncTrackEntity
import me.misa198.airmedy.player.PlaybackController
import me.misa198.airmedy.player.PlaybackItem
import me.misa198.airmedy.player.PlaybackItemResolver
import me.misa198.airmedy.player.PlaybackLyricsState
import me.misa198.airmedy.player.PlaybackQueueSnapshot
import me.misa198.airmedy.player.PlaybackService
import me.misa198.airmedy.player.PlaybackState
import me.misa198.airmedy.player.selectPlaybackLyrics
import me.misa198.airmedy.player.visiblePlaybackLyrics
import me.misa198.airmedy.ui.navigation.LyricsFollowState
import me.misa198.airmedy.ui.navigation.LyricsLineSpring
import me.misa198.airmedy.ui.navigation.LyricsPresentationClock
import me.misa198.airmedy.ui.navigation.lyricsAnimatesScroll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = StartupGateApplication::class, manifest = Config.NONE)
class PlaybackLyricsParityTest {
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
        val tracks = runBlocking {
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
        assertEquals("First local lyric", PlaybackService.lyricsState.value.lyric?.content)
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
        PlaybackService.state.value = PlaybackState.Playing(
            PlaybackItem("song", "Song", "Artist", "/tmp/song.flac"),
            0,
            1_000,
        )
        val generation = PlaybackService.lyricsGeneration.get()
        val selected = Lyric("[00:02.00]selected", "manual", me.misa198.airmedy.lyrics.LyricsFormat.LRC)
        PlaybackService.publishSelectedLyrics("song", selected)
        assertTrue(PlaybackService.lyricsGeneration.get() > generation)
        assertEquals(selected, PlaybackService.lyricsState.value.lyric)
        assertFalse(PlaybackService.lyricsState.value.loading)
    }

    @Test
    fun D_LYR_06_failed_manual_selection_does_not_leave_loading() {
        PlaybackService.state.value = PlaybackState.Playing(
            PlaybackItem("song", "Song", "Artist", "/tmp/song.flac"),
            0,
            1_000,
        )
        val previous = Lyric("old line", "test")
        PlaybackService.lyricsState.value = PlaybackLyricsState("song", previous, loading = true)
        val selected = Lyric("[00:02.00]selected", "manual", LyricsFormat.LRC)
        val failure = runCatching {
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
        runBlocking {
            val dao = app.storage.database.syncDao()
            dao.insertPlan(SyncPlanEntity("plan", "desktop", "{}", "ready", true))
            dao.insertTracks(
                listOf(
                    SyncTrackEntity(
                        planId = "plan",
                        trackId = "synced",
                        title = "Synced",
                        artists = "Artist",
                        artworkKey = null,
                        rawJson = "{}",
                    ),
                ),
            )
            dao.insertDocuments(
                listOf(
                    SyncDocumentEntity(
                        planId = "plan",
                        kind = "lyric",
                        documentKey = "synced",
                        rawJson = """{"content":"[00:01.00]desktop","source":"lrclib-synced","format":"LRC"}""",
                    ),
                ),
            )
        }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        PlaybackService.state.value = PlaybackState.Playing(
            PlaybackItem("synced", "Synced", "Artist", File(app.filesDir, "synced.flac").path),
            0L,
            10_000L,
        )
        await { PlaybackService.lyricsState.value.lyric?.content == "[00:01.00]desktop" }

        syncDocument("plan-2", "[00:02.00]synced new", "lrclib-synced")
        await { PlaybackService.lyricsState.value.lyric?.content == "[00:02.00]synced new" }
    }

    @Test
    fun D_LYR_06_manual_selection_is_not_replaced_by_its_own_cache_write() {
        syncDocument("plan", "[00:01.00]desktop sidecar", "local-lrc")
        service = Robolectric.buildService(PlaybackService::class.java).create()
        PlaybackService.state.value = syncedPlaying()
        await { PlaybackService.lyricsState.value.lyric?.content == "[00:01.00]desktop sidecar" }

        val selected = Lyric("[00:02.00]selected", "manual", LyricsFormat.LRC)
        runBlocking {
            selectPlaybackLyrics("synced", selected) {
                AndroidLibrarySyncStore(app.storage.database, app.filesDir).saveProviderLyrics("synced", selected)
            }
        }
        settle()
        assertEquals(selected, PlaybackService.lyricsState.value.lyric)
        assertFalse(PlaybackService.lyricsState.value.loading)
    }

    @Test
    fun D_LPL_27_an_export_failure_does_not_turn_a_saved_selection_into_a_failure() {
        syncDocument("plan", "[00:01.00]desktop sidecar", "local-lrc")
        service = Robolectric.buildService(PlaybackService::class.java).create()
        PlaybackService.state.value = syncedPlaying()
        await { PlaybackService.lyricsState.value.lyric?.content == "[00:01.00]desktop sidecar" }

        val selected = Lyric("[00:02.00]selected", "manual", LyricsFormat.LRC)
        val exportFailed = runBlocking {
            me.misa198.airmedy.player.selectPlaybackLyricsAndExport(
                trackId = "synced",
                lyric = selected,
                save = {
                    AndroidLibrarySyncStore(app.storage.database, app.filesDir)
                        .saveProviderLyrics("synced", selected)
                },
                export = { throw java.io.IOException("sidecar already exists") },
            )
        }
        settle()
        assertTrue(exportFailed)
        assertEquals(selected, PlaybackService.lyricsState.value.lyric)
        assertFalse(PlaybackService.lyricsState.value.loading)
        assertFalse(PlaybackService.lyricsState.value.failed)
    }

    @Test
    fun D_LYR_06_a_sync_between_the_first_read_and_observing_is_not_lost() {
        syncDocument("plan", "[00:01.00]old plan", "lrclib-synced")
        val repository = SyncedLyricsRepository(
            LocalLibraryRepository(app.storage.database),
            AndroidLibrarySyncStore(app.storage.database, app.filesDir),
        )
        runBlocking {
            assertEquals("[00:01.00]old plan", repository.lyrics("synced").provider?.content)
            syncDocument("plan-2", "[00:02.00]new plan", "lrclib-synced")
            // The observer starts after the change and must still report the current document.
            withTimeout(5_000) { repository.updates("synced").first() }
        }
    }

    @Test
    fun D_LYR_06_selection_failing_before_the_first_publish_ends_loading() {
        PlaybackService.state.value = PlaybackState.Playing(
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
        PlaybackService.state.value = PlaybackState.Playing(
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
        PlaybackService.state.value = PlaybackState.Playing(
            PlaybackItem("edit-lyrics", "Edit", "Artist", file.path),
            0L,
            10_000L,
        )
        await { PlaybackService.lyricsState.value.lyric?.content == "Old embedded lyric" }
        runBlocking {
            LocalLibraryRepository(app.storage.database)
                .persist(track("edit-lyrics", file, "New embedded lyric"))
        }
        service!!.get().reloadCurrentLyrics()
        await { PlaybackService.lyricsState.value.lyric?.content == "New embedded lyric" }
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
        PlaybackService.state.value = PlaybackState.Playing(
            PlaybackItem("refresh-lyrics", "Refresh", "Artist", file.path),
            0L,
            10_000L,
        )
        await { PlaybackService.lyricsState.value.lyric?.content == "Old lyric" }

        runBlocking { repository.persist(track("refresh-lyrics", file, "New lyric")) }
        shadowOf(app).clearStartedServices()
        val controller = PlaybackController(app, PlaybackItemResolver { null })
        controller.refreshLyrics("another-track")
        val otherIntent = shadowOf(app).nextStartedService
        assertNotNull(otherIntent)
        service!!.get().onStartCommand(otherIntent, 0, 1)
        Thread.sleep(100)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Old lyric", PlaybackService.lyricsState.value.lyric?.content)

        controller.refreshLyrics("refresh-lyrics")
        val intent = shadowOf(app).nextStartedService
        assertNotNull(intent)
        assertTrue(intent.action == PlaybackService.ActionRefreshLyrics)
        assertEquals("refresh-lyrics", intent.getStringExtra(PlaybackService.TrackIdExtra))
        service!!.get().onStartCommand(intent, 0, 2)
        await { PlaybackService.lyricsState.value.lyric?.content == "New lyric" }
    }

    @Test
    fun D_LYR_07_surfaces_share_the_playback_position_and_hold_small_backsteps() {
        val clock = LyricsPresentationClock()
        assertEquals(10_020.0, clock.milliseconds(10_020.0), 0.0001)
        assertEquals(10_020.0, clock.milliseconds(9_980.0), 0.0001)
        assertEquals(10_030.0, clock.milliseconds(10_030.0), 0.0001)
        assertEquals(4_000.0, clock.milliseconds(4_000.0), 0.0001)

        val timeline = LyricsTimeline(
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
        val timeline = LyricsTimeline(
            listOf(LyricLine(listOf(LyricWord(1_000, 2_000, "line")), startTime = 1_000, endTime = 2_000)),
            LyricsFormat.LRC,
        )
        assertEquals(timeline.frame(1_500.0), timeline.frame(1_500.0))
        spring.stop()
        assertEquals(0f, spring.offset("a", 0.2))
    }

    private fun syncedPlaying() = PlaybackState.Playing(
        PlaybackItem("synced", "Synced", "Artist", File(app.filesDir, "synced.flac").path),
        0L,
        10_000L,
    )

    /** Activates a new desktop plan carrying one lyric document, as a library sync does. */
    private fun syncDocument(plan: String, content: String, source: String) = runBlocking {
        val database = app.storage.database
        database.openHelper.writableDatabase.execSQL("UPDATE sync_plans SET active = 0")
        val dao = database.syncDao()
        dao.insertPlan(SyncPlanEntity(plan, "desktop", "{}", "ready", true))
        dao.insertTracks(
            listOf(
                SyncTrackEntity(
                    planId = plan,
                    trackId = "synced",
                    title = "Synced",
                    artists = "Artist",
                    artworkKey = null,
                    rawJson = "{}",
                ),
            ),
        )
        dao.insertDocuments(
            listOf(
                SyncDocumentEntity(
                    planId = plan,
                    kind = "lyric",
                    documentKey = "synced",
                    rawJson = """{"content":"$content","source":"$source","format":"LRC"}""",
                ),
            ),
        )
    }

    private fun settle() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun track(id: String, path: File, lyrics: String) = TrackImport(
        track = Track(id = id, path = path.path, title = id, sortTitle = id, duration = 10),
        album = Album(id = "album-$id", title = "Album", sortTitle = "Album", normalizationKey = "album-$id"),
        artists = emptyList(),
        albumArtists = emptyList(),
        genres = emptyList(),
        composers = emptyList(),
        lyrics = lyrics,
    )

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("condition did not become true; state=${PlaybackService.state.value} lyrics=${PlaybackService.lyricsState.value}")
    }
}
