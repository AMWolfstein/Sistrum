package com.amwolfstein.sistrum.parity.playback

import com.amwolfstein.sistrum.player.PlaybackEndReason
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackQueue
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackRequest
import com.amwolfstein.sistrum.player.PlaybackSession
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.player.QueueTransition
import com.amwolfstein.sistrum.player.RepeatMode
import com.amwolfstein.sistrum.player.clampCrossfadeSeconds
import com.amwolfstein.sistrum.player.decodePlaybackSession
import com.amwolfstein.sistrum.player.encodePlaybackSession
import com.amwolfstein.sistrum.player.outputGain
import com.amwolfstein.sistrum.player.rejectedPreloadHandoff
import com.amwolfstein.sistrum.player.resumePositionMs
import com.amwolfstein.sistrum.player.savedPositionFor
import com.amwolfstein.sistrum.player.shouldApplySeek
import com.amwolfstein.sistrum.player.shouldLoadSelectedOnResume
import com.amwolfstein.sistrum.player.shouldNotifyTrackChange
import com.amwolfstein.sistrum.player.stoppedCurrentPosition
import com.amwolfstein.sistrum.player.trackIdOrNull
import com.amwolfstein.sistrum.player.withFavorite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T008 transport, saved-state and library-reconciliation cases. */
class PlaybackTransportParityTest {
    private fun item(id: String) =
        PlaybackItem(
            trackId = id,
            title = id,
            artist = id,
            audioPath = "/Music/$id.flac",
            isFavorite = false,
        )

    @Test
    fun D_PLAY_13_playback_errors_keep_the_failed_track_and_transport_states_are_distinct() {
        val failed = PlaybackState.Failed("track", "decode failed")
        assertEquals("track", failed.trackId)
        assertEquals("decode failed", failed.reason)

        val preparing = PlaybackState.Preparing(item("track"))
        val playing = PlaybackState.Playing(item("track"), 1_000L, 2_000L)
        val paused = PlaybackState.Paused(item("track"), 1_000L, 2_000L)
        assertEquals("track", preparing.trackIdOrNull())
        assertEquals(2_000L, playing.durationMs)
        assertEquals(1_000L, paused.positionMs)
        assertNull(PlaybackState.Idle.trackIdOrNull())
    }

    @Test
    fun D_PLAY_14_a_rejected_preloaded_handoff_falls_back_to_the_queue_selection() {
        assertTrue(rejectedPreloadHandoff(QueueTransition.Play("b"), incomingId = "c"))
        assertTrue(rejectedPreloadHandoff(QueueTransition.Unchanged, incomingId = "b"))
        assertTrue(rejectedPreloadHandoff(QueueTransition.Play("b"), incomingId = null))
        assertFalse(rejectedPreloadHandoff(QueueTransition.Play("b"), incomingId = "b"))
    }

    @Test
    fun D_PLAY_15_gapless_and_repeat_one_only_notify_for_a_different_track() {
        assertTrue(shouldNotifyTrackChange("a", "b"))
        assertFalse(shouldNotifyTrackChange("a", "a"))
        assertTrue(shouldNotifyTrackChange(null, "a"))
    }

    @Test
    fun D_PLAY_16_a_seek_for_a_replaced_track_is_dropped() {
        assertFalse(shouldApplySeek(requestedTrackId = "old", currentTrackId = "new"))
        assertTrue(shouldApplySeek(requestedTrackId = "new", currentTrackId = "new"))
        assertTrue(shouldApplySeek(requestedTrackId = null, currentTrackId = "new"))
    }

    @Test
    fun D_PLAY_26_volume_is_normalized_mute_does_not_overwrite_it_and_duck_scales_output() {
        assertEquals(0.5f, outputGain(0.5f, muted = false, ducked = false), 0f)
        assertEquals(1f, outputGain(4f, muted = false, ducked = false), 0f)
        assertEquals(0f, outputGain(1f, muted = true, ducked = false), 0f)
        assertEquals(0.2f, outputGain(2f, muted = false, ducked = true), 1e-6f)
    }

    @Test
    fun D_PLAY_32_saved_playback_keeps_queue_current_position_volume_and_options() {
        val session =
            PlaybackSession(
                queue =
                    PlaybackQueueSnapshot(
                        originalTrackIds = listOf("a", "b"),
                        activeTrackIds = listOf("b", "a"),
                        currentIndex = 0,
                        shuffle = true,
                        repeatMode = RepeatMode.All,
                    ),
                positionMs = 42_500L,
                trackId = "b",
                maxQueueSize = 500,
                volume = 0.7f,
                muted = true,
                preventSleep = true,
            )

        assertEquals(session, decodePlaybackSession(encodePlaybackSession(session)))
        assertEquals(500, session.maxQueueSize)
        assertEquals(0.7f, session.volume, 0f)
    }

    @Test
    fun D_DB_15_saved_playback_state_keeps_the_v004_queue_position_and_options() {
        val session =
            PlaybackSession(
                queue =
                    PlaybackQueueSnapshot(
                        originalTrackIds = listOf("a", "b", "c"),
                        activeTrackIds = listOf("c", "b", "a"),
                        currentIndex = 1,
                        shuffle = true,
                        repeatMode = RepeatMode.One,
                    ),
                positionMs = 9_500L,
                trackId = "b",
                maxQueueSize = 2_000,
                volume = 0.35f,
                muted = false,
                preventSleep = true,
            )
        val decoded = decodePlaybackSession(encodePlaybackSession(session))
        assertEquals(listOf("a", "b", "c"), decoded.queue.originalTrackIds)
        assertEquals(listOf("c", "b", "a"), decoded.queue.activeTrackIds)
        assertEquals("b", decoded.queue.currentTrackId)
        assertEquals(true, decoded.queue.shuffle)
        assertEquals(RepeatMode.One, decoded.queue.repeatMode)
        assertEquals(9_500L, decoded.positionMs)
        assertEquals("b", decoded.trackId)
        assertEquals(2_000, decoded.maxQueueSize)
        assertEquals(0.35f, decoded.volume, 0f)
        assertEquals(true, decoded.preventSleep)
        // Crossfade/rate is stored by the typed playback preferences and uses
        // the same 0..12 seconds clamp as the desktop V004 value.
        assertEquals(12, clampCrossfadeSeconds(99))
        assertEquals(0, clampCrossfadeSeconds(-1))
    }

    @Test
    fun D_PLAY_33_pruning_keeps_the_cursor_and_drops_the_displayed_deleted_track() {
        val queue = PlaybackQueue()
        queue.play(PlaybackRequest(listOf("a", "b"), 1))
        assertEquals(QueueTransition.StopAtCurrent, queue.retainAvailable(setOf("a")))
        assertEquals(listOf("a"), queue.snapshot().activeTrackIds)
        assertEquals(1, queue.snapshot().currentIndex)
        assertNull(queue.snapshot().currentTrackId)
        assertEquals(QueueTransition.Play("a"), queue.previous())

        val repeatAll = PlaybackQueue()
        repeatAll.play(PlaybackRequest(listOf("a", "b"), 1))
        repeatAll.setRepeatMode(RepeatMode.All)
        assertEquals(QueueTransition.Play("a"), repeatAll.retainAvailable(setOf("a")))
        assertEquals("a", repeatAll.snapshot().currentTrackId)
    }

    @Test
    fun D_PLAY_33_restore_filters_deleted_tracks_and_keeps_the_saved_position_on_its_track() {
        val queue = PlaybackQueue()
        queue.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("kept"),
                activeTrackIds = listOf("deleted", "kept"),
                currentIndex = 1,
                shuffle = false,
            ),
        )
        assertEquals(listOf("kept"), queue.snapshot().activeTrackIds)
        assertEquals("kept", queue.snapshot().currentTrackId)
        // A missing selected track stays unselected rather than silently
        // selecting the first item.
        val selected = PlaybackQueue()
        selected.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("kept"),
                activeTrackIds = listOf("deleted"),
                currentIndex = 0,
            ),
        )
        assertEquals(-1, selected.snapshot().currentIndex)

        assertEquals(9_000L, savedPositionFor(PlaybackQueueSnapshot(listOf("kept"), listOf("kept"), 0), "kept", 9_000L))
        assertEquals(0L, savedPositionFor(PlaybackQueueSnapshot(listOf("kept"), listOf("kept"), 0), "deleted", 9_000L))
    }

    @Test
    fun D_PLAY_32_play_after_stop_opens_the_selected_item_not_the_stale_decoder() {
        assertTrue(shouldLoadSelectedOnResume(selectedTrackId = "b", stateItemId = "a"))
        assertTrue(shouldLoadSelectedOnResume(selectedTrackId = "b", stateItemId = null))
        assertFalse(shouldLoadSelectedOnResume(selectedTrackId = "b", stateItemId = "b"))
        // Natural completion retained the finished item paused at its end;
        // Play replays that item from the start.
        assertEquals(0L, resumePositionMs(positionMs = 120_000L, durationMs = 120_000L, hasDecoder = false))
        assertEquals(42_000L, resumePositionMs(positionMs = 42_000L, durationMs = 120_000L, hasDecoder = false))
        assertEquals(120_000L, resumePositionMs(positionMs = 120_000L, durationMs = 120_000L, hasDecoder = true))
    }

    @Test
    fun D_PLAY_34_natural_completion_saves_the_restart_position_not_the_duration() {
        // Desktop exhaustion calls stop(), which persists zero even when the
        // decoder reported the full duration at the natural end.
        assertEquals(0L, stoppedCurrentPosition(PlaybackEndReason.COMPLETED, 120_000L))
        assertEquals(0L, stoppedCurrentPosition(PlaybackEndReason.SKIPPED, 120_000L))
    }

    @Test
    fun D_PLAY_33_favorite_patch_keeps_queue_and_transport_untouched() {
        val playing = PlaybackState.Playing(item("a"), 5_000L, 60_000L)
        val patched = playing.withFavorite("a", isFavorite = true)
        assertTrue((patched as PlaybackState.Playing).item.isFavorite)
        assertEquals(5_000L, patched.positionMs)
        assertEquals(60_000L, patched.durationMs)
        assertEquals(playing.item.trackId, patched.item.trackId)

        val other = playing.withFavorite("b", isFavorite = true)
        assertEquals(playing, other)
    }
}
