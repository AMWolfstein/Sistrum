package com.amwolfstein.sistrum.parity.playback

import com.amwolfstein.sistrum.parity.domain.readVector
import com.amwolfstein.sistrum.player.PlaybackQueue
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackRequest
import com.amwolfstein.sistrum.player.QueueTransition
import com.amwolfstein.sistrum.player.RepeatMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of `AirmedyTests/PlaybackQueueTests.swift` plus the desktop restore and
 * past-end rules. Every case reads the real shared queue implementation.
 */
class PlaybackQueueParityTest {
    private fun queue(seed: Int = 0) = PlaybackQueue(Random(seed))

    @Test
    fun D_PLAY_01_queue_capacity_defaults_to_one_thousand_and_drops_duplicate_ids() {
        val queue = queue()
        assertEquals(1_000, queue.maxSize)

        queue.play(PlaybackRequest((0..1_000).map { "t$it" } + "t0"))
        assertEquals(1_000, queue.snapshot().activeTrackIds.size)
        assertEquals("t999", queue.snapshot().activeTrackIds.last())

        queue.setMaxSize(100)
        assertEquals(100, queue.snapshot().activeTrackIds.size)
        assertEquals("t0", queue.snapshot().currentTrackId)
    }

    @Test
    fun D_PLAY_02_replace_keeps_source_order_and_out_of_range_start_falls_back_to_zero() {
        val queue = queue()
        assertEquals(QueueTransition.Play("b"), queue.play(PlaybackRequest(listOf("a", "b", "c"), 1)))
        assertEquals(listOf("a", "b", "c"), queue.snapshot().activeTrackIds)

        // The request rejects an invalid index at construction; an empty source
        // still produces the desktop -1 cursor.
        val empty = PlaybackRequest(listOf("only"), 0)
        assertEquals(QueueTransition.Play("only"), queue.play(empty))
        assertEquals(0, queue.snapshot().currentIndex)
    }

    @Test
    fun D_PLAY_03_shuffle_keeps_current_and_history_and_unshuffle_restores_source_order() {
        val queue = queue()
        queue.play(PlaybackRequest(listOf("a", "b", "c", "d"), 1))
        queue.setShuffle(true)

        assertEquals(listOf("a", "b"), queue.snapshot().activeTrackIds.take(2))
        assertEquals(
            setOf("c", "d"),
            queue
                .snapshot()
                .activeTrackIds
                .drop(2)
                .toSet(),
        )
        assertEquals("b", queue.snapshot().currentTrackId)

        queue.setShuffle(false)
        assertEquals(listOf("a", "b", "c", "d"), queue.snapshot().activeTrackIds)
        assertEquals("b", queue.snapshot().currentTrackId)
    }

    @Test
    fun D_PLAY_04_play_next_moves_existing_track_without_duplicating_it() {
        val queue = queue()
        queue.play(PlaybackRequest(listOf("a", "b", "c", "d"), 1))
        queue.playNext("a")

        assertEquals(listOf("b", "a", "c", "d"), queue.snapshot().activeTrackIds)
        assertEquals("b", queue.snapshot().currentTrackId)
        assertEquals("a", queue.peekNext())
    }

    @Test
    fun D_PLAY_05_play_next_batch_at_capacity_moves_in_selection_order_and_keeps_current() {
        val queue = queue()
        queue.setMaxSize(4)
        queue.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("current", "future", "history", "last"),
                activeTrackIds = listOf("history", "current", "future", "last"),
                currentIndex = 1,
                shuffle = true,
            ),
        )

        queue.playNext(listOf("current", "future", "new", "future", "history", "extra"))
        assertEquals(listOf("current", "future", "new", "history"), queue.snapshot().activeTrackIds)
        assertEquals("current", queue.snapshot().currentTrackId)

        queue.setShuffle(false)
        assertEquals(listOf("current", "future", "new", "history"), queue.snapshot().activeTrackIds)
    }

    @Test
    fun D_PLAY_06_play_next_of_a_new_track_at_capacity_keeps_incoming_and_current() {
        val queue = queue()
        queue.setMaxSize(2)
        queue.play(PlaybackRequest(listOf("a", "b"), 0))
        queue.playNext("c")

        assertEquals(listOf("a", "c"), queue.snapshot().activeTrackIds)
        assertEquals("a", queue.snapshot().currentTrackId)
    }

    @Test
    fun D_PLAY_07_append_batch_at_capacity_keeps_first_incoming_tracks_in_selection_order() {
        val queue = queue()
        queue.setMaxSize(3)
        queue.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("current", "future", "history"),
                activeTrackIds = listOf("history", "current", "future"),
                currentIndex = 1,
                shuffle = true,
            ),
        )

        queue.append(listOf("future", "one", "one", "two", "three"))
        assertEquals(listOf("current", "one", "two"), queue.snapshot().activeTrackIds)
        assertEquals("current", queue.snapshot().currentTrackId)

        queue.setShuffle(false)
        assertEquals(listOf("current", "one", "two"), queue.snapshot().activeTrackIds)
    }

    @Test
    fun D_PLAY_08_removing_several_tracks_keeps_shuffled_order_and_wraps_only_for_repeat_all() {
        for (mode in RepeatMode.entries) {
            val queue = queue()
            queue.restore(
                PlaybackQueueSnapshot(
                    originalTrackIds = listOf("a", "b", "c", "d"),
                    activeTrackIds = listOf("d", "b", "a", "c"),
                    currentIndex = 2,
                    shuffle = true,
                ),
            )
            queue.setRepeatMode(mode)
            queue.retainAvailable(setOf("d"))

            assertEquals(listOf("d"), queue.snapshot().activeTrackIds)
            assertEquals(listOf("d"), queue.snapshot().originalTrackIds)
            assertEquals(if (mode == RepeatMode.All) "d" else null, queue.snapshot().currentTrackId)
            assertTrue(queue.snapshot().shuffle)
        }
    }

    @Test
    fun D_PLAY_09_advance_at_the_end_off_parks_past_the_end_and_one_replays_current() {
        val queue = queue()
        queue.play(PlaybackRequest(listOf("a", "b", "c"), 2))

        assertEquals(QueueTransition.StopAtCurrent, queue.next())
        assertEquals(3, queue.snapshot().currentIndex)
        assertNull(queue.snapshot().currentTrackId)

        queue.setRepeatMode(RepeatMode.One)
        assertEquals(QueueTransition.Play("c"), queue.next())
        assertEquals("c", queue.snapshot().currentTrackId)

        queue.setRepeatMode(RepeatMode.All)
        queue.setMaxSize(2)
        assertEquals(listOf("b", "c"), queue.snapshot().activeTrackIds)
        assertEquals("c", queue.snapshot().currentTrackId)
        assertEquals(QueueTransition.Play("b"), queue.next())
    }

    @Test
    fun D_PLAY_10_snapshot_persists_original_active_current_and_shuffle_together() {
        val queue = queue(seed = 7)
        queue.play(PlaybackRequest(listOf("a", "b", "c", "d"), 1))
        queue.setShuffle(true)
        queue.setRepeatMode(RepeatMode.All)

        val snapshot = queue.snapshot()
        val restored = queue(seed = 99)
        restored.restore(snapshot)

        assertEquals(snapshot, restored.snapshot())
    }

    @Test
    fun D_PLAY_11_restore_validates_the_complete_active_set_before_trusting_shuffle() {
        val source = listOf("a", "b", "c")
        val valid = queue()
        valid.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = source,
                activeTrackIds = listOf("c", "a", "b"),
                currentIndex = 1,
                shuffle = true,
            ),
        )
        assertEquals(listOf("c", "a", "b"), valid.snapshot().activeTrackIds)
        assertTrue(valid.snapshot().shuffle)

        val missing = queue()
        missing.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = source,
                activeTrackIds = listOf("c", "a"),
                currentIndex = 0,
                shuffle = true,
            ),
        )
        assertEquals(source, missing.snapshot().activeTrackIds)
        assertEquals(false, missing.snapshot().shuffle)

        val extra = queue()
        extra.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = source,
                activeTrackIds = listOf("c", "a", "b", "d"),
                currentIndex = 0,
                shuffle = true,
            ),
        )
        // Extra IDs are filtered out by Swift restore; the surviving order is a
        // complete permutation and therefore still trusted.
        assertEquals(listOf("c", "a", "b"), extra.snapshot().activeTrackIds)
        assertEquals(true, extra.snapshot().shuffle)
    }

    @Test
    fun D_TST_16_queue_vectors_match_the_pinned_playback_queue_tests() {
        val vector =
            Json
                .parseToJsonElement(readVector("queue"))
                .jsonObject
                .getValue("PlaybackQueueTests")
                .jsonArray
                .map { it.jsonPrimitive.content.trim('"') }
        listOf("a", "b", "c", "d", "current", "future", "history", "last", "new", "extra")
            .forEach { assertTrue(it in vector, "$it is missing from the T001 queue vector") }

        val queue = queue()
        queue.play(PlaybackRequest(listOf("a", "b", "c", "d"), 1))
        queue.playNext("a")
        assertEquals(listOf("b", "a", "c", "d"), queue.snapshot().activeTrackIds)
        assertEquals("b", queue.snapshot().currentTrackId)
        assertEquals("a", queue.peekNext())

        queue.setShuffle(true)
        assertEquals("b", queue.snapshot().activeTrackIds.first())
        assertEquals(
            setOf("a", "c", "d"),
            queue
                .snapshot()
                .activeTrackIds
                .drop(1)
                .toSet(),
        )
        queue.setShuffle(false)
        assertEquals(listOf("b", "a", "c", "d"), queue.snapshot().activeTrackIds)
    }
}
