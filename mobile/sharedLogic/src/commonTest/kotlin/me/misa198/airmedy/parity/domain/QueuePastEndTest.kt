package me.misa198.airmedy.parity.domain

import me.misa198.airmedy.player.PlaybackQueue
import me.misa198.airmedy.player.QueueRulesMode
import me.misa198.airmedy.player.PlaybackRequest
import me.misa198.airmedy.player.QueueTransition
import me.misa198.airmedy.player.RepeatMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sweep of every PlaybackQueue.swift cursor operation from the repeat-off
 * past-end state. Expected values follow PlaybackQueue.swift:33-164; the
 * `a,b,c,d` inputs are the T001 queue vector's track IDs.
 */
class QueuePastEndTest {
    private fun exhausted(vararg ids: String): PlaybackQueue {
        val queue = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        queue.play(PlaybackRequest(ids.toList(), 0))
        repeat(ids.size - 1) { assertTrue(queue.next() is QueueTransition.Play) }
        assertEquals(QueueTransition.StopAtCurrent, queue.next())
        assertEquals(ids.size, queue.snapshot().currentIndex)
        assertNull(queue.snapshot().currentTrackId)
        return queue
    }

    @Test
    fun D_DOM_15_remove_before_the_past_end_shifts_the_cursor_and_previous_plays_the_final_track() {
        val queue = exhausted("a", "b", "c")

        assertEquals(QueueTransition.Unchanged, queue.removeFromQueue("b"))
        assertEquals(listOf("a", "c"), queue.snapshot().activeTrackIds)
        assertEquals(2, queue.snapshot().currentIndex)
        assertNull(queue.snapshot().currentTrackId)
        assertEquals(QueueTransition.Play("c"), queue.previous())
    }

    @Test
    fun `remove a leading track keeps the past end and remove the final track keeps the new end`() {
        val leading = exhausted("a", "b", "c")
        leading.removeFromQueue("a")
        assertEquals(listOf("b", "c"), leading.snapshot().activeTrackIds)
        assertEquals(2, leading.snapshot().currentIndex)
        assertEquals(QueueTransition.Play("c"), leading.previous())

        val trailing = exhausted("a", "b", "c")
        trailing.removeFromQueue("c")
        assertEquals(listOf("a", "b"), trailing.snapshot().activeTrackIds)
        assertEquals(2, trailing.snapshot().currentIndex)
        assertEquals(QueueTransition.Play("b"), trailing.previous())
    }

    @Test
    fun `remove current follows the successor or stops at the new end`() {
        val middle = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        middle.play(PlaybackRequest(listOf("a", "b", "c"), 1))
        assertEquals(QueueTransition.Play("c"), middle.removeFromQueue("b"))
        assertEquals("c", middle.snapshot().currentTrackId)
        assertEquals(1, middle.snapshot().currentIndex)

        val last = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        last.play(PlaybackRequest(listOf("a", "b", "c"), 2))
        assertEquals(QueueTransition.Stop, last.removeFromQueue("c"))
        assertNull(last.snapshot().currentTrackId)
        assertEquals(2, last.snapshot().currentIndex)
        assertEquals(QueueTransition.Play("b"), last.previous())
    }

    @Test
    fun `removing every entry stops and resets the cursor`() {
        val queue = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        queue.play(PlaybackRequest(listOf("a", "b", "c"), 0))

        assertEquals(QueueTransition.Play("b"), queue.removeFromQueue("a"))
        assertEquals(QueueTransition.Play("c"), queue.removeFromQueue("b"))
        assertEquals(QueueTransition.Stop, queue.removeFromQueue("c"))
        assertEquals(emptyList(), queue.snapshot().activeTrackIds)
        assertEquals(-1, queue.snapshot().currentIndex)
    }

    @Test
    fun `repeat all selects the first successor when the current final track is removed`() {
        val queue = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        queue.play(PlaybackRequest(listOf("a", "b", "c"), 2))
        queue.setRepeatMode(RepeatMode.All)

        assertEquals(QueueTransition.Play("a"), queue.removeFromQueue("c"))
        assertEquals(0, queue.snapshot().currentIndex)
    }

    @Test
    fun `reorder at the past end clears the selection and establishes the new source order`() {
        val queue = exhausted("a", "b", "c")

        assertEquals(QueueTransition.Unchanged, queue.reorderQueue(listOf("c", "b", "a")))
        assertEquals(listOf("c", "b", "a"), queue.snapshot().activeTrackIds)
        assertEquals(listOf("c", "b", "a"), queue.snapshot().originalTrackIds)
        assertEquals(-1, queue.snapshot().currentIndex)
        assertNull(queue.snapshot().currentTrackId)
        // Swift previous from -1 goes to index 0, which is the new source order.
        assertEquals(QueueTransition.Play("c"), queue.previous())
    }

    @Test
    fun `append at the past end keeps the current slot rule and selects the first new track`() {
        val queue = exhausted("a", "b")

        assertEquals(QueueTransition.Unchanged, queue.append(listOf("c")))
        assertEquals(listOf("a", "b", "c"), queue.snapshot().activeTrackIds)
        assertEquals("c", queue.snapshot().currentTrackId)
        assertEquals(2, queue.snapshot().currentIndex)
    }

    @Test
    fun `play next at the past end inserts after the end and selects the inserted track`() {
        val queue = exhausted("a", "b")

        assertEquals(QueueTransition.Unchanged, queue.playNext(listOf("d")))
        assertEquals(listOf("a", "b", "d"), queue.snapshot().activeTrackIds)
        assertEquals("d", queue.snapshot().currentTrackId)
        assertEquals(2, queue.snapshot().currentIndex)
    }

    @Test
    fun `trimming at the past end removes history first and keeps the cursor past the new end`() {
        val queue = exhausted("a", "b", "c")

        queue.setMaxSize(2)
        assertEquals(listOf("b", "c"), queue.snapshot().activeTrackIds)
        assertEquals(2, queue.snapshot().currentIndex)
        assertNull(queue.snapshot().currentTrackId)
        assertEquals(QueueTransition.Play("c"), queue.previous())
    }

    @Test
    fun `shuffle on and off at the past end leave the queue unselected`() {
        val queue = exhausted("a", "b")

        assertEquals(QueueTransition.Unchanged, queue.setShuffle(true))
        assertEquals(-1, queue.snapshot().currentIndex)
        assertNull(queue.snapshot().currentTrackId)
        assertEquals(setOf("a", "b"), queue.snapshot().activeTrackIds.toSet())
        assertTrue(queue.snapshot().shuffle)

        assertEquals(QueueTransition.Unchanged, queue.setShuffle(false))
        assertEquals(listOf("a", "b"), queue.snapshot().activeTrackIds)
        assertEquals(-1, queue.snapshot().currentIndex)
    }

    @Test
    fun `select replaces a past-end cursor with the tapped item`() {
        val queue = exhausted("a", "b", "c")

        assertEquals(QueueTransition.Play("b"), queue.select("b"))
        assertEquals("b", queue.snapshot().currentTrackId)
        assertEquals(1, queue.snapshot().currentIndex)
    }

    @Test
    fun `replace resets a past-end cursor to the requested start`() {
        val queue = exhausted("a", "b", "c")

        assertEquals(QueueTransition.Play("e"), queue.play(PlaybackRequest(listOf("d", "e"), 1)))
        assertEquals(listOf("d", "e"), queue.snapshot().activeTrackIds)
        assertEquals("e", queue.snapshot().currentTrackId)
        assertEquals(1, queue.snapshot().currentIndex)
    }

    @Test
    fun D_DOM_15_library_pruning_keeps_a_past_end_cursor_past_the_filtered_end() {
        val queue = exhausted("a", "b", "c")

        assertEquals(QueueTransition.Unchanged, queue.retainAvailable(setOf("a", "c")))
        assertEquals(listOf("a", "c"), queue.snapshot().activeTrackIds)
        assertEquals(2, queue.snapshot().currentIndex)
        assertNull(queue.snapshot().currentTrackId)
        assertEquals(QueueTransition.Play("c"), queue.previous())
    }

    @Test
    fun D_DOM_16_repeat_changes_do_not_move_a_past_end_cursor() {
        val queue = exhausted("a", "b")

        queue.setRepeatMode(RepeatMode.One)
        assertEquals(2, queue.snapshot().currentIndex)
        assertEquals(QueueTransition.Play("b"), queue.next())

        queue.setRepeatMode(RepeatMode.Off)
        assertEquals(QueueTransition.StopAtCurrent, queue.next())
        queue.setRepeatMode(RepeatMode.All)
        assertEquals(2, queue.snapshot().currentIndex)
        assertEquals("a", queue.peekNext())
        assertEquals(QueueTransition.Play("a"), queue.next())
    }
}
