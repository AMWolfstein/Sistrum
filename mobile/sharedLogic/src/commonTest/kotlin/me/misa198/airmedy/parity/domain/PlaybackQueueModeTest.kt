package me.misa198.airmedy.parity.domain

import me.misa198.airmedy.player.PlaybackQueue
import me.misa198.airmedy.player.PlaybackQueueSnapshot
import me.misa198.airmedy.player.PlaybackRequest
import me.misa198.airmedy.player.QueueRulesMode
import me.misa198.airmedy.player.QueueTransition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The Android service keeps the 573ae10 retained-track cursor until T008. The
 * default mode must not expose desktop exhaustion behavior to that service.
 */
class PlaybackQueueModeTest {
    private fun queue(mode: QueueRulesMode = QueueRulesMode.Android573ae10) =
        PlaybackQueue(rulesMode = mode)

    @Test
    fun `default mode keeps the retained track at repeat off exhaustion`() {
        val android = queue()
        android.play(PlaybackRequest(listOf("a", "b"), 1))
        assertEquals(QueueTransition.StopAtCurrent, android.next())
        assertEquals(1, android.snapshot().currentIndex)
        assertEquals("b", android.snapshot().currentTrackId)
        assertEquals(QueueTransition.Play("a"), android.previous())

        val desktop = queue(QueueRulesMode.Desktop)
        desktop.play(PlaybackRequest(listOf("a", "b"), 1))
        assertEquals(QueueTransition.StopAtCurrent, desktop.next())
        assertEquals(2, desktop.snapshot().currentIndex)
        assertNull(desktop.snapshot().currentTrackId)
        assertEquals(QueueTransition.Play("b"), desktop.previous())
    }

    @Test
    fun `default restore keeps the 573ae10 first-item fallback for a past-end snapshot`() {
        val snapshot = PlaybackQueueSnapshot(
            originalTrackIds = listOf("a", "b"),
            activeTrackIds = listOf("a", "b"),
            currentIndex = 2,
        )
        val android = queue()
        android.restore(snapshot)
        assertEquals(0, android.snapshot().currentIndex)
        assertEquals("a", android.snapshot().currentTrackId)

        val desktop = queue(QueueRulesMode.Desktop)
        desktop.restore(snapshot)
        assertEquals(2, desktop.snapshot().currentIndex)
        assertNull(desktop.snapshot().currentTrackId)
    }

    @Test
    fun `default append and play next keep the 573ae10 service order and selection`() {
        val appended = queue()
        appended.play(PlaybackRequest(listOf("a", "b", "c"), 1))
        appended.append(listOf("d"))
        assertEquals(listOf("a", "b", "c", "d"), appended.snapshot().activeTrackIds)
        assertEquals("b", appended.snapshot().currentTrackId)

        val queued = queue()
        queued.play(PlaybackRequest(listOf("a", "b", "c"), 0))
        queued.append(listOf("b"))
        assertEquals(listOf("a", "c", "b"), queued.snapshot().activeTrackIds)
        assertEquals("a", queued.snapshot().currentTrackId)

        val moved = queue()
        moved.play(PlaybackRequest(listOf("a", "b", "c"), 1))
        moved.playNext(listOf("a"))
        assertEquals(listOf("b", "a", "c"), moved.snapshot().activeTrackIds)
        assertEquals("b", moved.snapshot().currentTrackId)

        val inserted = queue()
        inserted.play(PlaybackRequest(listOf("a", "b", "c"), 1))
        inserted.playNext(listOf("d"))
        assertEquals(listOf("a", "b", "d", "c"), inserted.snapshot().activeTrackIds)
        assertEquals("b", inserted.snapshot().currentTrackId)

        val shuffledSource = queue()
        shuffledSource.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("a", "b", "c"),
                activeTrackIds = listOf("c", "a", "b"),
                currentIndex = 0,
                shuffle = true,
            ),
        )
        shuffledSource.playNext(listOf("d"))
        shuffledSource.setShuffle(false)
        assertEquals(listOf("a", "b", "c", "d"), shuffledSource.snapshot().activeTrackIds)

        val unselected = queue()
        unselected.play(PlaybackRequest(listOf("a", "b"), 1))
        unselected.removeFromQueue("b")
        unselected.playNext(listOf("d"))
        assertEquals(listOf("a", "d"), unselected.snapshot().activeTrackIds)
        assertEquals(-1, unselected.snapshot().currentIndex)
    }

    @Test
    fun `default play clamps an over-capacity start index to the last retained item`() {
        val ids = (0..1_000).map { "t$it" }
        val queue = queue()

        assertEquals(QueueTransition.Play("t999"), queue.play(PlaybackRequest(ids, 1_000)))
        assertEquals(1_000, queue.snapshot().activeTrackIds.size)
        assertEquals("t999", queue.snapshot().activeTrackIds.last())
        assertEquals("t999", queue.snapshot().currentTrackId)
    }

    @Test
    fun `default mode clears the selection when removing or pruning the current last item`() {
        val removed = queue()
        removed.play(PlaybackRequest(listOf("a", "b"), 1))
        assertEquals(QueueTransition.Stop, removed.removeFromQueue("b"))
        assertEquals(-1, removed.snapshot().currentIndex)

        val pruned = queue()
        pruned.play(PlaybackRequest(listOf("a", "b"), 1))
        assertEquals(QueueTransition.Stop, pruned.retainAvailable(setOf("a")))
        assertEquals(-1, pruned.snapshot().currentIndex)

        val desktop = queue(QueueRulesMode.Desktop)
        desktop.play(PlaybackRequest(listOf("a", "b"), 1))
        assertEquals(QueueTransition.Stop, desktop.removeFromQueue("b"))
        assertEquals(1, desktop.snapshot().currentIndex)
        assertEquals(QueueTransition.Play("a"), desktop.previous())
    }

    @Test
    fun `default reorder keeps the saved source order while desktop reorder updates it`() {
        val android = queue()
        android.play(PlaybackRequest(listOf("a", "b", "c"), 1))
        android.reorderQueue(listOf("c", "b", "a"))
        assertEquals(listOf("a", "b", "c"), android.snapshot().originalTrackIds)
        val restored = queue()
        restored.restore(android.snapshot())
        assertEquals(listOf("c", "b", "a"), restored.snapshot().activeTrackIds)
        assertEquals("b", restored.snapshot().currentTrackId)

        val desktop = queue(QueueRulesMode.Desktop)
        desktop.play(PlaybackRequest(listOf("a", "b", "c"), 1))
        desktop.reorderQueue(listOf("c", "b", "a"))
        assertEquals(listOf("c", "b", "a"), desktop.snapshot().originalTrackIds)
    }

    @Test
    fun `default shuffle with no selection selects first while desktop stays unselected`() {
        val android = queue()
        android.play(PlaybackRequest(listOf("a", "b"), 1))
        android.removeFromQueue("b")
        android.setShuffle(true)
        assertEquals(0, android.snapshot().currentIndex)
        assertEquals("a", android.snapshot().currentTrackId)

        val desktop = queue(QueueRulesMode.Desktop)
        desktop.play(PlaybackRequest(listOf("a", "b"), 0))
        desktop.next()
        assertEquals(QueueTransition.StopAtCurrent, desktop.next())
        desktop.setShuffle(true)
        assertEquals(-1, desktop.snapshot().currentIndex)
        assertNull(desktop.snapshot().currentTrackId)
    }

    @Test
    fun `default next from no selection selects first while desktop stops past end`() {
        val android = queue()
        android.play(PlaybackRequest(listOf("a", "b"), 1))
        android.removeFromQueue("b")
        assertEquals(QueueTransition.Play("a"), android.next())

        val desktop = queue(QueueRulesMode.Desktop)
        desktop.play(PlaybackRequest(listOf("a", "b"), 0))
        desktop.next()
        assertEquals(QueueTransition.StopAtCurrent, desktop.next())
        assertEquals(QueueTransition.StopAtCurrent, desktop.next())
        assertEquals(2, desktop.snapshot().currentIndex)
    }
}
