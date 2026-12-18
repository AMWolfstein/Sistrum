package com.amwolfstein.sistrum.player

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlin.random.Random

/** Maximum number of distinct tracks retained by an active playback queue. */
const val MaxPlaybackQueueSize = 1_000

/** The queue capacity choices offered by the desktop playback settings. */
val PlaybackQueueSizeChoices = setOf(100, 500, 1_000, 2_000, 3_000)

/** Platform-neutral queue and repeat rules shared by Android and future iOS adapters. */
@Serializable(with = RepeatModeSerializer::class)
enum class RepeatMode {
    Off,
    One,
    All,
    ;

    /** Desktop raw value, persisted on the wire. */
    val raw: String get() = name.lowercase()

    /** Repeat control cycles off -> all -> one -> off. */
    fun next(): RepeatMode =
        when (this) {
            Off -> All
            All -> One
            One -> Off
        }
}

/** Encodes desktop lowercase values and still accepts the legacy Kotlin names. */
object RepeatModeSerializer : KSerializer<RepeatMode> {
    override val descriptor = PrimitiveSerialDescriptor("RepeatMode", PrimitiveKind.STRING)

    override fun serialize(
        encoder: Encoder,
        value: RepeatMode,
    ) = encoder.encodeString(value.raw)

    override fun deserialize(decoder: Decoder): RepeatMode {
        val text = decoder.decodeString()
        return RepeatMode.entries.firstOrNull { it.raw == text || it.name == text }
            ?: throw SerializationException("unknown repeat mode: $text")
    }
}

@Serializable
data class PlaybackRequest(
    val trackIds: List<String>,
    val startIndex: Int = 0,
) {
    init {
        require(trackIds.isNotEmpty()) { "A playback request needs at least one track" }
        require(startIndex in trackIds.indices) { "Start index is outside the queue" }
    }
}

@Serializable
data class PlaybackQueueSnapshot(
    val originalTrackIds: List<String> = emptyList(),
    val activeTrackIds: List<String> = emptyList(),
    val currentIndex: Int = -1,
    val shuffle: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.Off,
) {
    val currentTrackId: String? get() = activeTrackIds.getOrNull(currentIndex)
}

sealed interface QueueTransition {
    data class Play(
        val trackId: String,
    ) : QueueTransition

    /** Playback reached the final item with repeat disabled; the cursor moves one past the end. */
    data object StopAtCurrent : QueueTransition

    data object Stop : QueueTransition

    data object Unchanged : QueueTransition
}

/**
 * Stateful, UI-free implementation of the queue contract in the player catalog.
 * Ported from `Airmedy/Domain/Playback/PlaybackQueue.swift`. Callers serialize
 * mutations; the class deliberately has no Android/iOS dependencies.
 */
class PlaybackQueue(
    private val random: Random = Random.Default,
) {
    private var original = mutableListOf<String>()
    private var active = mutableListOf<String>()
    private var currentIndex = -1
    private var shuffle = false
    private var repeatMode = RepeatMode.Off
    var maxSize = MaxPlaybackQueueSize
        private set

    fun snapshot(): PlaybackQueueSnapshot =
        PlaybackQueueSnapshot(
            originalTrackIds = original.toList(),
            activeTrackIds = active.toList(),
            currentIndex = currentIndex,
            shuffle = shuffle,
            repeatMode = repeatMode,
        )

    fun setMaxSize(size: Int) {
        maxSize = size
        trimToMax()
    }

    /** Read-only: the item that would follow the current one after [setMaxSize]. */
    fun peekNextAtMaxSize(size: Int): String? =
        PlaybackQueue()
            .also { copy ->
                copy.original = original.toMutableList()
                copy.active = active.toMutableList()
                copy.currentIndex = currentIndex
                copy.repeatMode = repeatMode
                copy.setMaxSize(size)
            }.peekNext()

    fun restore(snapshot: PlaybackQueueSnapshot) {
        val source = distinct(snapshot.originalTrackIds).take(maxSize)
        val selected = source.toSet()
        // Swift filters the entire saved active order, not a max-size prefix,
        // then only keeps it when it is a complete shuffled permutation.
        val valid = distinct(snapshot.activeTrackIds).filter(selected::contains)
        val restoredShuffle = snapshot.shuffle && valid.toSet() == selected
        original = source.toMutableList()
        active = (if (restoredShuffle) valid else source).toMutableList()
        shuffle = restoredShuffle
        repeatMode = snapshot.repeatMode
        // An explicit past-end marker is index == active.size. A missing or
        // ordinary unselected ID follows Swift and stays at -1.
        val savedPastEnd =
            snapshot.activeTrackIds.isNotEmpty() &&
                snapshot.currentIndex == snapshot.activeTrackIds.size && active.isNotEmpty()
        currentIndex =
            when {
                snapshot.currentTrackId != null -> active.indexOf(snapshot.currentTrackId).takeIf { it >= 0 } ?: -1
                savedPastEnd -> active.size
                else -> -1
            }
    }

    fun play(request: PlaybackRequest): QueueTransition {
        val selected = distinct(request.trackIds).take(maxSize)
        original = selected.toMutableList()
        active = selected.toMutableList()
        shuffle = false
        currentIndex =
            when {
                active.isEmpty() -> -1
                request.startIndex in active.indices -> request.startIndex
                else -> 0
            }
        return active.getOrNull(currentIndex)?.let { QueueTransition.Play(it) } ?: QueueTransition.Stop
    }

    fun playShuffled(request: PlaybackRequest): QueueTransition {
        // Swift samples after the max-size cut (first `maxSize` input items).
        val selected = distinct(request.trackIds).take(maxSize)
        original = selected.toMutableList()
        active = selected.shuffled(random).toMutableList()
        shuffle = true
        currentIndex = if (active.isEmpty()) -1 else 0
        return active.firstOrNull()?.let { QueueTransition.Play(it) } ?: QueueTransition.Stop
    }

    /** Swaps the queue without replaying its already-loaded current track. */
    fun replaceKeepingCurrent(trackIds: List<String>): QueueTransition {
        val current = currentTrackId() ?: return QueueTransition.Unchanged
        val replacement = distinct(trackIds).take(maxSize)
        val index = replacement.indexOf(current)
        if (index < 0) return QueueTransition.Unchanged
        original = replacement.toMutableList()
        active = replacement.toMutableList()
        shuffle = false
        currentIndex = index
        return QueueTransition.Unchanged
    }

    fun setShuffle(enabled: Boolean): QueueTransition {
        if (enabled == shuffle) return QueueTransition.Unchanged
        val current = snapshot().currentTrackId
        if (enabled) {
            // Swift keeps played history only when a current item exists; a
            // past-the-end cursor shuffles the whole order and stays unselected.
            val kept = if (currentIndex in active.indices) active.take(currentIndex + 1) else emptyList()
            active = (kept + active.drop(kept.size).shuffled(random)).toMutableList()
        } else {
            active = original.toMutableList()
        }
        shuffle = enabled
        currentIndex = current?.let(active::indexOf) ?: -1
        return QueueTransition.Unchanged
    }

    fun setRepeatMode(mode: RepeatMode) {
        repeatMode = mode
    }

    /** Selects an entry already present in the active playback order. */
    fun select(trackId: String): QueueTransition {
        val selectedIndex = active.indexOf(trackId)
        if (selectedIndex < 0) return QueueTransition.Unchanged
        currentIndex = selectedIndex
        return QueueTransition.Play(trackId)
    }

    /** Removes all queue entries and resets queue-specific playback options. */
    fun clear(): QueueTransition {
        original.clear()
        active.clear()
        currentIndex = -1
        shuffle = false
        repeatMode = RepeatMode.Off
        return QueueTransition.Stop
    }

    fun next(): QueueTransition {
        if (active.isEmpty()) return QueueTransition.Stop
        if (repeatMode == RepeatMode.One) {
            // After repeat-off exhaustion the desktop cursor sits one past the
            // end; repeat-one re-anchors it on the final item.
            if (currentTrackId() == null) currentIndex = currentIndex.coerceIn(0, active.lastIndex)
            return QueueTransition.Play(active[currentIndex])
        }
        val nextIndex = currentIndex + 1
        if (nextIndex in active.indices) {
            currentIndex = nextIndex
            return QueueTransition.Play(active[currentIndex])
        }
        return if (repeatMode == RepeatMode.All) {
            currentIndex = 0
            QueueTransition.Play(active.first())
        } else {
            // Swift `advance` leaves index == order.count, so Previous returns
            // to the final track instead of rewinding to the first one.
            currentIndex = active.size
            QueueTransition.StopAtCurrent
        }
    }

    /** Starts the active playback order again without changing shuffle or repeat settings. */
    fun restart(): QueueTransition = selectFirstOrStop()

    /** Read-only next-item look-ahead for native gapless preloading. */
    fun peekNext(): String? {
        if (active.isEmpty()) return null
        if (repeatMode == RepeatMode.One) return currentTrackId()
        val nextIndex = currentIndex + 1
        return if (nextIndex in active.indices) {
            active[nextIndex]
        } else if (repeatMode == RepeatMode.All) {
            active.first()
        } else {
            null
        }
    }

    /**
     * D-PLAY-25: moves past a track that failed to load, in the direction the
     * queue was being walked and skipping the [failed] ones. Unlike [next],
     * repeat-one does not hold the cursor on the broken track; it wraps like
     * repeat-all. [QueueTransition.StopAtCurrent] leaves the cursor in place.
     */
    fun skipUnplayable(
        failed: Set<String>,
        backwards: Boolean,
    ): QueueTransition {
        val step = if (backwards) -1 else 1
        for (offset in 1..active.size) {
            var index = currentIndex + step * offset
            if (index !in active.indices) {
                if (repeatMode == RepeatMode.Off) break
                index = index.mod(active.size)
            }
            if (active[index] !in failed) {
                currentIndex = index
                return QueueTransition.Play(active[index])
            }
        }
        return QueueTransition.StopAtCurrent
    }

    fun previous(): QueueTransition {
        if (active.isEmpty()) return QueueTransition.Stop
        // Mirrors Swift `previous`: at index 0, repeat-all wraps to the end and
        // repeat-off replays the first item. A past-the-end cursor steps back
        // onto the final track.
        currentIndex =
            when {
                currentIndex > 0 -> currentIndex - 1
                repeatMode == RepeatMode.All -> active.lastIndex
                else -> 0
            }
        return QueueTransition.Play(active[currentIndex])
    }

    fun playNext(trackId: String): QueueTransition = playNext(listOf(trackId))

    fun playNext(trackIds: List<String>): QueueTransition {
        val incoming = distinct(trackIds.filter { it != currentTrackId() }).take(incomingCapacity())
        if (incoming.isEmpty()) return QueueTransition.Unchanged
        removeAllQueued(incoming.toSet())
        val at = (currentIndex + 1).coerceIn(0, active.size)
        active.addAll(at, incoming)
        original.addAll(at, incoming)
        trimToMax()
        return QueueTransition.Unchanged
    }

    fun append(trackIds: List<String>): QueueTransition {
        // Swift excludes IDs already in the active order before trimming. It
        // must not remove and re-add them, because trimming can then evict a
        // different in-flight track.
        val seen = active.toMutableSet()
        val incoming = trackIds.filter { seen.add(it) }.take(incomingCapacity())
        if (incoming.isEmpty()) return QueueTransition.Unchanged
        if (maxSize > 0) trimTo(maxSize - incoming.size)
        active.addAll(incoming)
        original.addAll(incoming)
        return QueueTransition.Unchanged
    }

    fun removeFromQueue(trackId: String): QueueTransition {
        val wasCurrent = trackId == currentTrackId()
        if (active.indexOf(trackId) < 0) return QueueTransition.Unchanged
        removeAllQueued(setOf(trackId))
        if (!wasCurrent) return QueueTransition.Unchanged
        if (active.isEmpty()) return QueueTransition.Stop
        return currentTrackId()?.let { QueueTransition.Play(it) } ?: QueueTransition.Stop
    }

    /**
     * Drops entries that left the library. The rest of the queue survives,
     * including a past-the-end cursor shifted by removed predecessors. When the
     * displayed item disappears the result selects its successor (`Play`) or
     * stops without a current item (`Stop`); it never keeps the removed ID.
     */
    fun retainAvailable(availableTrackIds: Set<String>): QueueTransition {
        val previouslyCurrent = currentTrackId()
        if (original.all(availableTrackIds::contains) && active.all(availableTrackIds::contains)) {
            return QueueTransition.Unchanged
        }
        val removed = (original + active).filterNot(availableTrackIds::contains).toSet()
        if (removed.isEmpty()) return QueueTransition.Unchanged
        removeAllQueued(removed)
        if (active.isEmpty()) return QueueTransition.Stop
        val current = currentTrackId()
        return when {
            current != null -> if (current != previouslyCurrent) QueueTransition.Play(current) else QueueTransition.Unchanged
            previouslyCurrent != null -> QueueTransition.StopAtCurrent
            else -> QueueTransition.Unchanged
        }
    }

    fun reorderQueue(trackIds: List<String>): QueueTransition {
        if (trackIds.size != active.size || trackIds.toSet().size != trackIds.size || trackIds.toSet() != active.toSet()) {
            return QueueTransition.Unchanged
        }
        val current = currentTrackId()
        active = trackIds.toMutableList()
        // Swift reorder updates the source order whenever shuffle is off.
        if (!shuffle) original = trackIds.toMutableList()
        currentIndex = current?.let(active::indexOf) ?: -1
        return QueueTransition.Unchanged
    }

    private fun currentTrackId(): String? = active.getOrNull(currentIndex)

    private fun selectFirstOrStop(): QueueTransition =
        active.firstOrNull()?.let {
            currentIndex = 0
            QueueTransition.Play(it)
        } ?: QueueTransition.Stop

    /** Desktop `incomingCapacity`: reserve the current slot unless there is none. */
    private fun incomingCapacity(): Int = if (maxSize > 0) maxSize - (if (currentTrackId() == null) 0 else 1) else Int.MAX_VALUE

    private fun trimToMax() {
        if (maxSize > 0) trimTo(maxSize)
    }

    /** Desktop `trim`: drop history first, then future items, never the current item. */
    private fun trimTo(limit: Int) {
        val excess = active.size - limit
        if (excess <= 0) return
        val historyCount = minOf(excess, maxOf(0, currentIndex))
        val futureCount = excess - historyCount
        val removed = active.take(historyCount).toSet() + active.takeLast(futureCount)
        if (historyCount > 0) active.subList(0, historyCount).clear()
        if (futureCount > 0) active.subList(active.size - futureCount, active.size).clear()
        original.removeAll(removed::contains)
        currentIndex -= historyCount
    }

    /** Desktop `removeAll`: shifts the cursor by removed prefix entries and wraps only for repeat-all. */
    private fun removeAllQueued(ids: Set<String>) {
        val removesCurrent = currentTrackId()?.let(ids::contains) ?: false
        var index = currentIndex
        index -= active.take(maxOf(index, 0)).count(ids::contains)
        active.removeAll(ids::contains)
        original.removeAll(ids::contains)
        if (removesCurrent && index >= active.size) {
            index =
                if (active.isEmpty()) {
                    -1
                } else if (repeatMode == RepeatMode.All) {
                    0
                } else {
                    active.size
                }
        }
        currentIndex = index
    }

    private fun distinct(ids: List<String>): List<String> = ids.distinct()
}
