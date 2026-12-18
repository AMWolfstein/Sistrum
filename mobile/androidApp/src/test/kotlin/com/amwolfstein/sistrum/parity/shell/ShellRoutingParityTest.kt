package com.amwolfstein.sistrum.parity.shell

import android.app.Application
import android.view.KeyEvent
import com.amwolfstein.sistrum.parity.support.PlaybackStateResetRule
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackLibrary
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.ui.shell.PlaybackShortcutTarget
import com.amwolfstein.sistrum.ui.shell.PlayerShortcut
import com.amwolfstein.sistrum.ui.shell.handlePlayerShortcutKey
import com.amwolfstein.sistrum.ui.shell.matchPlayerShortcut
import com.amwolfstein.sistrum.ui.shell.run
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** Command routing of the hardware-keyboard shortcuts into the one playback service. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class ShellRoutingParityTest {
    @get:Rule val playbackStateReset = PlaybackStateResetRule()
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val volumeSteps = mutableListOf<Int>()
    private var searches = 0

    @Before
    fun setUp() {
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        PlaybackService.mutedState.value = false
        AndroidPlaybackRuntime.initialize(app, EmptyLibrary)
    }

    @After
    fun tearDown() {
        PlaybackService.queueState.value = PlaybackQueueSnapshot()
        PlaybackService.mutedState.value = false
    }

    private fun target() =
        PlaybackShortcutTarget(
            AndroidPlaybackRuntime.controller(),
            stepSystemVolume = { volumeSteps += it },
            openSearch = { searches++ },
        )

    private fun commands(): List<String> =
        generateSequence { shadowOf(app).nextStartedService }
            .map { it.action.orEmpty().substringAfterLast('.') }
            .toList()

    private fun withQueue() {
        PlaybackService.queueState.value = PlaybackQueueSnapshot(activeTrackIds = listOf("a", "b"), currentIndex = 0)
    }

    private fun key(
        code: Int,
        meta: Int = 0,
        action: Int = KeyEvent.ACTION_DOWN,
        repeat: Int = 0,
    ) = KeyEvent(0L, 0L, action, code, repeat, meta)

    private val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
    private val alt = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON

    @Test
    fun D_05_U_SHELL_09_every_desktop_key_has_the_same_meaning() {
        fun match(
            code: Int,
            character: Char? = null,
            command: Boolean = true,
            option: Boolean = false,
        ) = matchPlayerShortcut(code, character, command, option, shift = false)
        assertEquals(PlayerShortcut.TogglePlayPause, match(KeyEvent.KEYCODE_SPACE, command = false))
        assertEquals(PlayerShortcut.Next, match(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(PlayerShortcut.Previous, match(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(PlayerShortcut.VolumeUp, match(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(PlayerShortcut.VolumeDown, match(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(PlayerShortcut.FastForward, match(KeyEvent.KEYCODE_DPAD_RIGHT, option = true))
        assertEquals(PlayerShortcut.Rewind, match(KeyEvent.KEYCODE_DPAD_LEFT, option = true))
        assertEquals(PlayerShortcut.ToggleMute, match(KeyEvent.KEYCODE_DPAD_DOWN, option = true))
        assertEquals(PlayerShortcut.ToggleShuffle, match(KeyEvent.KEYCODE_S, 's'))
        assertEquals(PlayerShortcut.CycleRepeat, match(KeyEvent.KEYCODE_R, 'r'))
        assertEquals(PlayerShortcut.Search, match(KeyEvent.KEYCODE_F, 'f'))
        assertNull(match(KeyEvent.KEYCODE_S, 's', command = false))
        assertNull(match(KeyEvent.KEYCODE_DPAD_RIGHT, command = false))
    }

    @Test
    fun D_APP_21_U_SHELL_10_menu_commands_send_the_playback_service_commands() {
        withQueue()
        val target = target()
        listOf(
            PlayerShortcut.TogglePlayPause,
            PlayerShortcut.Next,
            PlayerShortcut.Previous,
            PlayerShortcut.FastForward,
            PlayerShortcut.Rewind,
            PlayerShortcut.ToggleMute,
            PlayerShortcut.ToggleShuffle,
            PlayerShortcut.CycleRepeat,
            PlayerShortcut.Search,
        ).forEach(target::run)
        assertEquals(
            listOf("TOGGLE_PLAY_PAUSE", "NEXT", "PREVIOUS", "SEEK_BY", "SEEK_BY", "TOGGLE_MUTE", "TOGGLE_SHUFFLE", "CYCLE_REPEAT"),
            commands(),
        )
        assertEquals(1, searches)
    }

    @Test
    fun D_05_seek_steps_ten_seconds_each_way() {
        withQueue()
        val target = target()
        target.run(PlayerShortcut.FastForward)
        target.run(PlayerShortcut.Rewind)
        val offsets =
            generateSequence { shadowOf(app).nextStartedService }
                .map { it.getLongExtra(PlaybackService.PositionMsExtra, 0L) }
                .toList()
        assertEquals(listOf(10_000L, -10_000L), offsets)
    }

    @Test
    fun D_05_transport_keys_do_nothing_with_an_empty_queue() {
        val target = target()
        listOf(PlayerShortcut.Next, PlayerShortcut.Previous, PlayerShortcut.FastForward, PlayerShortcut.Rewind)
            .forEach(target::run)
        assertTrue(commands().isEmpty())
    }

    @Test
    fun D_05_stepping_the_volume_unmutes_first() {
        PlaybackService.mutedState.value = true
        target().run(PlayerShortcut.VolumeUp)
        assertEquals(listOf(1), volumeSteps)
        assertEquals(listOf("SET_MUTED"), commands())
    }

    @Test
    fun D_05_U_SHELL_09_a_focused_text_editor_keeps_every_key() {
        withQueue()
        val target = target()
        assertFalse(handlePlayerShortcutKey(key(KeyEvent.KEYCODE_SPACE), textEditorFocused = true, target))
        assertFalse(handlePlayerShortcutKey(key(KeyEvent.KEYCODE_DPAD_RIGHT, ctrl), textEditorFocused = true, target))
        assertTrue(commands().isEmpty())
    }

    @Test
    fun D_05_held_keys_repeat_only_where_desktop_repeats_and_releases_are_swallowed() {
        withQueue()
        val target = target()
        assertTrue(handlePlayerShortcutKey(key(KeyEvent.KEYCODE_SPACE, repeat = 1), false, target))
        assertTrue(handlePlayerShortcutKey(key(KeyEvent.KEYCODE_SPACE, action = KeyEvent.ACTION_UP), false, target))
        assertTrue(commands().isEmpty())
        assertTrue(handlePlayerShortcutKey(key(KeyEvent.KEYCODE_DPAD_RIGHT, ctrl or alt, repeat = 1), false, target))
        assertEquals(listOf("SEEK_BY"), commands())
    }

    private object EmptyLibrary : PlaybackLibrary {
        override suspend fun item(trackId: String): PlaybackItem? = null

        override suspend fun items(trackIds: List<String>): List<PlaybackItem> = emptyList()

        override suspend fun availableTrackIds(trackIds: Collection<String>): Set<String> = emptySet()

        override suspend fun libraryItems(
            offset: Int,
            limit: Int,
        ): List<PlaybackItem> = emptyList()

        override suspend fun albumItems(albumId: String): List<PlaybackItem> = emptyList()

        override suspend fun artistItems(artistId: String): List<PlaybackItem> = emptyList()

        override suspend fun genreItems(genreId: String): List<PlaybackItem> = emptyList()

        override suspend fun composerItems(composerId: String): List<PlaybackItem> = emptyList()

        override suspend fun sampleItems(limit: Int): List<PlaybackItem> = emptyList()
    }
}
