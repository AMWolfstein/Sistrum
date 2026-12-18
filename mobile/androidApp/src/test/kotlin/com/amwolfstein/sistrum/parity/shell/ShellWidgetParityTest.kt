package com.amwolfstein.sistrum.parity.shell

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.amwolfstein.sistrum.MainActivity
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.parity.support.PlaybackStateResetRule
import com.amwolfstein.sistrum.parity.support.awaitJob
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackLibrary
import com.amwolfstein.sistrum.player.PlaybackMediaButtonReceiver
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackSession
import com.amwolfstein.sistrum.player.PlaybackSessionStore
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.player.RepeatMode
import com.amwolfstein.sistrum.widget.PlayerWidget
import com.amwolfstein.sistrum.widget.PlayerWidgetProvider
import com.amwolfstein.sistrum.widget.PlayerWidgetSnapshot
import com.amwolfstein.sistrum.widget.PlayerWidgetStore
import com.amwolfstein.sistrum.widget.PlayerWidgetTheme
import com.amwolfstein.sistrum.widget.playerWidgetPalettes
import com.amwolfstein.sistrum.widget.playerWidgetSnapshot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/** The home-screen player that replaces the desktop menu-bar panel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ShellWidgetParityTest {
    @get:Rule val playbackStateReset = PlaybackStateResetRule()
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private var widgetId = 0
    private val song =
        PlayerWidgetSnapshot(
            trackId = "a",
            title = "Song",
            artist = "Singer",
            favorite = true,
            positionMs = 30_000L,
            durationMs = 200_000L,
            shuffle = true,
            repeat = RepeatMode.One,
        )

    @Before
    fun setUp() {
        PlaybackService.state.value = PlaybackState.Idle
        await(PlayerWidget.setEnabled(app, true))
        await(PlayerWidget.setTheme(app, PlayerWidgetTheme.System))
        shadowOf(AppWidgetManager.getInstance(app)).setAlwaysRecreateViewsDuringUpdate(true)
        widgetId =
            shadowOf(AppWidgetManager.getInstance(app))
                .createWidget(PlayerWidgetProvider::class.java, R.layout.widget_player)
        await(PlayerWidget.publish(app, song))
    }

    @After
    fun tearDown() {
        runBlocking { PlaybackSessionStore(app).clear() }
        PlaybackService.state.value = PlaybackState.Idle
    }

    private fun await(job: kotlinx.coroutines.Job) = awaitJob(job, timeoutMs = 10_000, message = "job did not complete")

    private fun view(id: Int): View = shadowOf(AppWidgetManager.getInstance(app)).getViewFor(widgetId).findViewById(id)

    private fun text(id: Int) = (view(id) as TextView).text.toString()

    private fun tap(id: Int): Intent = tapView(view(id))

    private fun tapView(target: View): Intent {
        while (shadowOf(app).nextStartedService != null) Unit
        while (shadowOf(app).nextStartedActivity != null) Unit
        target.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        return shadowOf(app).nextStartedService ?: shadowOf(app).nextStartedActivity
    }

    @Test
    fun D_03_U_TRAY_02_the_widget_shows_the_track_and_drives_the_same_service() {
        assertEquals("Song", text(R.id.widget_title))
        assertEquals("Singer", text(R.id.widget_artist))
        assertEquals("3:20", text(R.id.widget_duration))
        mapOf(
            R.id.widget_play_pause to PlaybackService.ActionTogglePlayPause,
            R.id.widget_next to PlaybackService.ActionNext,
            R.id.widget_previous to PlaybackService.ActionPrevious,
            R.id.widget_shuffle to PlaybackService.ActionToggleShuffle,
            R.id.widget_repeat to PlaybackService.ActionCycleRepeat,
            R.id.widget_favorite to PlaybackService.ActionToggleFavorite,
        ).forEach { (id, action) ->
            val intent = tap(id)
            assertEquals(action, intent.action)
            assertEquals(ComponentName(app, PlaybackService::class.java), intent.component)
            assertTrue(intent.getBooleanExtra(PlaybackService.RemoteExtra, false))
            if (action == PlaybackService.ActionToggleFavorite) {
                assertEquals("a", intent.getStringExtra(PlaybackService.TrackIdExtra))
            }
        }
        val seek = tap(R.id.widget_seek_10)
        assertEquals(PlaybackService.ActionSeek, seek.action)
        assertEquals(100_000L, seek.getLongExtra(PlaybackService.PositionMsExtra, -1L))
        assertEquals("a", seek.getStringExtra(PlaybackService.TrackIdExtra))
    }

    @Test
    fun D_APP_09_D_APP_18_opening_from_the_widget_returns_to_the_one_main_screen() {
        val open = tap(R.id.widget_title)
        assertEquals(ComponentName(app, MainActivity::class.java), open.component)
        assertTrue(open.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        assertTrue(open.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
        val info = app.packageManager.getActivityInfo(ComponentName(app, MainActivity::class.java), 0)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, info.launchMode)
    }

    @Test
    fun U_SET_04_U_TRAY_03_turning_the_widget_off_leaves_only_a_way_into_the_app_and_is_saved() {
        await(PlayerWidget.setEnabled(app, false))
        assertEquals(app.getString(R.string.widget_off), text(R.id.widget_title))
        assertEquals(ComponentName(app, MainActivity::class.java), tap(R.id.widget_root).component)
        assertFalse(runBlocking { PlayerWidgetStore(app).settings.first() }.enabled)
        await(PlayerWidget.setEnabled(app, true))
        assertEquals("Song", text(R.id.widget_title))
    }

    @Test
    fun U_SET_04_the_theme_is_saved_and_recolours_the_widget() {
        val system = (view(R.id.widget_title) as TextView).currentTextColor
        await(PlayerWidget.setTheme(app, PlayerWidgetTheme.Black))
        assertEquals(PlayerWidgetTheme.Black, runBlocking { PlayerWidgetStore(app).settings.first() }.theme)
        val black = (view(R.id.widget_title) as TextView).currentTextColor
        assertEquals(playerWidgetPalettes(PlayerWidgetTheme.Black).first.title, black)
        assertNotEquals(system, black)
        assertEquals(PlayerWidgetTheme.System, PlayerWidgetTheme.fromStorage("nonsense"))
    }

    @Test
    fun U_TRAY_02_empty_and_untagged_tracks_have_words_instead_of_blanks() {
        await(PlayerWidget.publish(app, PlayerWidgetSnapshot()))
        assertEquals(app.getString(R.string.widget_no_track), text(R.id.widget_title))
        assertFalse(view(R.id.widget_next).isEnabled)
        await(PlayerWidget.publish(app, PlayerWidgetSnapshot(trackId = "b", artworkPath = "/missing.jpg")))
        assertEquals(app.getString(R.string.widget_unknown_track), text(R.id.widget_title))
        assertEquals(app.getString(R.string.widget_unknown_artist), text(R.id.widget_artist))
        assertTrue((view(R.id.widget_artwork) as ImageView).drawable != null)
    }

    private fun saveSessionOn(id: String) =
        runBlocking {
            PlaybackSessionStore(app, localTrackIds = { it.toSet() }).save(
                PlaybackSession(
                    queue = PlaybackQueueSnapshot(activeTrackIds = listOf(id), currentIndex = 0),
                    positionMs = 30_000L,
                    trackId = id,
                ),
            )
        }

    @Test
    fun D_03_U_TRAY_02_refresh_never_keeps_track_actions_for_a_track_that_is_no_longer_saved() {
        saveSessionOn("b")
        await(PlayerWidget.refresh(app))
        assertEquals(app.getString(R.string.widget_no_track), text(R.id.widget_title))
        assertFalse(view(R.id.widget_favorite).isEnabled)
    }

    /** A library holding only [tracks]; [broken] makes every read fail. */
    private fun useLibrary(
        vararg tracks: PlaybackItem,
        broken: Boolean = false,
    ) {
        AndroidPlaybackRuntime.initialize(
            app,
            object : PlaybackLibrary {
                private fun all() = if (broken) error("library unreadable") else tracks.toList()

                override suspend fun item(trackId: String) = all().firstOrNull { it.trackId == trackId }

                override suspend fun items(trackIds: List<String>) = all().filter { it.trackId in trackIds }

                override suspend fun availableTrackIds(trackIds: Collection<String>) =
                    all().map { it.trackId }.filter(trackIds::contains).toSet()

                override suspend fun libraryItems(
                    offset: Int,
                    limit: Int,
                ) = all().drop(offset).take(limit)

                override suspend fun albumItems(albumId: String): List<PlaybackItem> = emptyList()

                override suspend fun artistItems(artistId: String): List<PlaybackItem> = emptyList()

                override suspend fun genreItems(genreId: String): List<PlaybackItem> = emptyList()

                override suspend fun composerItems(composerId: String): List<PlaybackItem> = emptyList()

                override suspend fun sampleItems(limit: Int) = all().take(limit)
            },
        )
    }

    private fun assertNeutralAfterRefresh() {
        await(PlayerWidget.refresh(app))
        assertEquals(app.getString(R.string.widget_no_track), text(R.id.widget_title))
        assertFalse(view(R.id.widget_favorite).isEnabled)
        assertEquals(View.INVISIBLE, view(R.id.widget_seek_row).visibility)
    }

    @Test
    fun D_03_U_TRAY_02_a_saved_track_removed_from_the_library_leaves_no_track_actions() {
        saveSessionOn("a")
        useLibrary()
        assertNeutralAfterRefresh()
    }

    @Test
    fun D_03_U_TRAY_02_an_unreadable_library_leaves_no_track_actions() {
        saveSessionOn("a")
        useLibrary(broken = true)
        assertNeutralAfterRefresh()
    }

    @Test
    fun D_03_after_a_process_restart_the_saved_track_is_shown_as_paused() {
        saveSessionOn("a")
        useLibrary(PlaybackItem("a", "Song", "Singer", "/a.flac", durationMs = 200_000L))
        await(PlayerWidget.publish(app, song.copy(playing = true)))
        // Idle service: nothing is playing, whatever was saved.
        await(PlayerWidget.refresh(app))
        assertEquals("Song", text(R.id.widget_title))
        val label = view(R.id.widget_play_pause).contentDescription.toString()
        assertNotEquals(app.getString(R.string.player_play), label)
        assertNotEquals(app.getString(R.string.player_pause), label)
        assertEquals("Play/Pause", label)
    }

    @Test
    fun D_03_U_TRAY_02_stale_widget_favorite_keeps_its_displayed_track_after_update() {
        val staleFavorite = view(R.id.widget_favorite)
        await(PlayerWidget.publish(app, song.copy(trackId = "b", title = "Next", favorite = false)))
        assertEquals("Next", text(R.id.widget_title))
        val intent = tapView(staleFavorite)
        assertEquals(PlaybackService.ActionToggleFavorite, intent.action)
        assertEquals("a", intent.getStringExtra(PlaybackService.TrackIdExtra))
        assertTrue(intent.getBooleanExtra(PlaybackService.RemoteExtra, false))
    }

    @Test
    fun D_03_U_TRAY_02_stale_widget_seek_keeps_its_displayed_track_after_update() {
        val staleSeek = view(R.id.widget_seek_10)
        await(PlayerWidget.publish(app, song.copy(trackId = "b", title = "Next", durationMs = 400_000L, positionMs = 0L)))
        assertEquals("Next", text(R.id.widget_title))
        val intent = tapView(staleSeek)
        assertEquals(PlaybackService.ActionSeek, intent.action)
        assertEquals("a", intent.getStringExtra(PlaybackService.TrackIdExtra))
        assertEquals(100_000L, intent.getLongExtra(PlaybackService.PositionMsExtra, -1L))
    }

    @Test
    fun D_03_media_button_receiver_is_registered_for_system_resume() {
        val receivers =
            app.packageManager.queryBroadcastReceivers(
                Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(app.packageName),
                0,
            )
        assertTrue(receivers.any { it.activityInfo.name == PlaybackMediaButtonReceiver::class.java.name })
    }

    @Test
    fun D_03_the_widget_keeps_the_last_track_until_the_player_knows_better() {
        val item = PlaybackItem("a", "Song", "Singer", "/a.flac")
        val queued = PlaybackQueueSnapshot(activeTrackIds = listOf("a"), currentIndex = 0)
        val playing = playerWidgetSnapshot(PlaybackState.Playing(item, 1_000L, 9_000L), queued, null)!!
        assertFalse(playerWidgetSnapshot(PlaybackState.Idle, queued, playing)!!.playing)
        assertFalse(playerWidgetSnapshot(PlaybackState.Failed("a", "x"), queued, playing)!!.playing)
        assertNull(playerWidgetSnapshot(PlaybackState.Idle, queued, null))
        assertNull(playerWidgetSnapshot(PlaybackState.Idle, PlaybackQueueSnapshot(), playing)!!.trackId)
        assertTrue(playing.rendersLike(playing.copy(positionMs = 2_000L)))
        assertFalse(playing.rendersLike(playing.copy(positionMs = 20_000L)))
    }
}
