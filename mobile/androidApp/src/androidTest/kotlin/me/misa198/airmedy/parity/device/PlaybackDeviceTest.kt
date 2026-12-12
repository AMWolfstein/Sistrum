package me.misa198.airmedy.parity.device

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import me.misa198.airmedy.player.AndroidPlaybackRuntime
import me.misa198.airmedy.player.AndroidPlaybackSession
import me.misa198.airmedy.player.PlaybackItem
import me.misa198.airmedy.player.PlaybackService
import me.misa198.airmedy.player.PlaybackState
import me.misa198.airmedy.player.shouldHoldPlaybackWakeLock
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Device-level smoke checks for T008 rows that need a real transport surface.
 * The full playback run belongs to T022/T024; these compile and run with the
 * connected dev suite when a phone is attached.
 */
class PlaybackDeviceTest {
    private fun item(id: String) = PlaybackItem(
        trackId = id,
        title = id,
        artist = id,
        audioPath = "/storage/emulated/0/Music/$id.flac",
    )

    @Test
    fun D_PLAY_12_the_application_exposes_one_playback_state_flow() {
        val first = AndroidPlaybackRuntime.controller()
        val second = AndroidPlaybackRuntime.controller()
        assertSame(first.state, second.state)
        assertSame(first.queue, second.queue)
    }

    @Test
    fun D_PLAY_34_sleep_inhibition_follows_playing_state_and_the_setting() {
        assertTrue(shouldHoldPlaybackWakeLock(PlaybackState.Playing(item("a"), 0, 1), preventSleep = true))
        assertFalse(shouldHoldPlaybackWakeLock(PlaybackState.Paused(item("a"), 0, 1), preventSleep = true))
        assertFalse(shouldHoldPlaybackWakeLock(PlaybackState.Playing(item("a"), 0, 1), preventSleep = false))
    }

    @Test
    fun D_PLAY_35_service_publishes_a_media_session_token() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AndroidPlaybackSession.clear()
        context.startForegroundService(PlaybackService.intent(context, PlaybackService.ActionStop))
        val deadline = System.currentTimeMillis() + 10_000L
        while (AndroidPlaybackSession.tokenOrNull() == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(50L)
        }
        assertNotNull("The playback service did not publish a MediaSession token", AndroidPlaybackSession.tokenOrNull())
        context.stopService(Intent(context, PlaybackService::class.java))
    }
}
