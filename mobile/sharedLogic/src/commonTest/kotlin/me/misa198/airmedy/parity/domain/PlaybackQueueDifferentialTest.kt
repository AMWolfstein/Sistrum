package me.misa198.airmedy.parity.domain

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import me.misa198.airmedy.player.LegacyPlaybackQueue573ae10
import me.misa198.airmedy.player.PlaybackQueue
import me.misa198.airmedy.player.PlaybackQueueSnapshot
import me.misa198.airmedy.player.PlaybackRequest
import me.misa198.airmedy.player.QueueRulesMode
import me.misa198.airmedy.player.QueueTransition
import me.misa198.airmedy.player.RepeatMode

/**
 * Differential oracle: the default mode must match the verbatim 573ae10 queue
 * for every public operation, including save/restore and oversized inputs.
 */
class PlaybackQueueDifferentialTest {
    private val idPool = (0..1_100).map { "t$it" } + listOf("", "unknown", "\u00E9", "e\u0301")
    private val repeatModes = RepeatMode.entries

    @Test
    fun `default mode matches 573ae10 across long seeded operation sequences`() {
        for (seed in 0 until 5) {
            val legacy = LegacyPlaybackQueue573ae10(Random(seed))
            val current = PlaybackQueue(random = Random(seed), rulesMode = QueueRulesMode.Android573ae10)
            val operations = Random(seed * 1_001 + 17)
            repeat(500) { step ->
                val (name, legacyResult, currentResult) = applyRandomOperation(operations, legacy, current)
                assertEquals(
                    legacyResult,
                    currentResult,
                    "return mismatch seed=$seed step=$step op=$name",
                )
                assertEquals(
                    legacy.peekNext(),
                    current.peekNext(),
                    "peek mismatch seed=$seed step=$step op=$name",
                )
                assertEquals(
                    legacy.snapshot(),
                    current.snapshot(),
                    "snapshot mismatch seed=$seed step=$step op=$name",
                )
            }
        }
    }

    private fun applyRandomOperation(
        operations: Random,
        legacy: LegacyPlaybackQueue573ae10,
        current: PlaybackQueue,
    ): Triple<String, QueueTransition?, QueueTransition?> {
        fun ids(max: Int = 6): List<String> = when (operations.nextInt(5)) {
            0 -> emptyList()
            1 -> List(1 + operations.nextInt(max)) { idPool[operations.nextInt(idPool.size)] }
            2 -> listOf(idPool[operations.nextInt(idPool.size)], idPool[operations.nextInt(idPool.size)])
            3 -> idPool.take(1_001)
            else -> idPool.shuffled(operations).take(operations.nextInt(1_100))
        }

        fun oneId(): String = idPool[operations.nextInt(idPool.size)]

        return when (operations.nextInt(19)) {
            0 -> {
                val requestIds = ids().ifEmpty { listOf(oneId()) }.take(1_100)
                val request = PlaybackRequest(requestIds, operations.nextInt(requestIds.size))
                Triple("play", legacy.play(request), current.play(request))
            }
            1 -> {
                val requestIds = ids().ifEmpty { listOf(oneId()) }.take(1_100)
                val request = PlaybackRequest(requestIds, operations.nextInt(requestIds.size))
                Triple("playShuffled", legacy.playShuffled(request), current.playShuffled(request))
            }
            2 -> {
                val replacement = ids()
                Triple("replaceKeepingCurrent", legacy.replaceKeepingCurrent(replacement), current.replaceKeepingCurrent(replacement))
            }
            3 -> {
                val enabled = operations.nextBoolean()
                Triple("setShuffle", legacy.setShuffle(enabled), current.setShuffle(enabled))
            }
            4 -> {
                val mode = repeatModes[operations.nextInt(repeatModes.size)]
                legacy.setRepeatMode(mode)
                current.setRepeatMode(mode)
                Triple("setRepeatMode", null, null)
            }
            5 -> {
                val id = oneId()
                Triple("select", legacy.select(id), current.select(id))
            }
            6 -> Triple("clear", legacy.clear(), current.clear())
            7 -> Triple("next", legacy.next(), current.next())
            8 -> Triple("previous", legacy.previous(), current.previous())
            9 -> Triple("restart", legacy.restart(), current.restart())
            10 -> {
                val id = oneId()
                Triple("playNext", legacy.playNext(id), current.playNext(id))
            }
            11 -> {
                val list = ids()
                Triple("playNextBatch", legacy.playNext(list), current.playNext(list))
            }
            12 -> {
                val id = oneId()
                Triple("append", legacy.append(listOf(id)), current.append(listOf(id)))
            }
            13 -> {
                val list = ids()
                Triple("appendBatch", legacy.append(list), current.append(list))
            }
            14 -> {
                val id = oneId()
                Triple("removeFromQueue", legacy.removeFromQueue(id), current.removeFromQueue(id))
            }
            15 -> {
                val available = ids().toSet()
                Triple("retainAvailable", legacy.retainAvailable(available), current.retainAvailable(available))
            }
            16 -> {
                val order = legacy.snapshot().activeTrackIds.shuffled(operations).ifEmpty { ids() }
                Triple("reorderQueue", legacy.reorderQueue(order), current.reorderQueue(order))
            }
            else -> {
                val original = ids()
                val active = ids()
                val snapshot = PlaybackQueueSnapshot(
                    originalTrackIds = original,
                    activeTrackIds = active,
                    currentIndex = operations.nextInt(active.size + 3) - 1,
                    shuffle = operations.nextBoolean(),
                    repeatMode = repeatModes[operations.nextInt(repeatModes.size)],
                )
                legacy.restore(snapshot)
                current.restore(snapshot)
                Triple("restore", null, null)
            }
        }
    }
}
