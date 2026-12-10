package me.misa198.airmedy.player

import kotlin.random.Random
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** Maximum number of distinct tracks retained by an active playback queue. */
const val MaxPlaybackQueueSize = 1_000

/**
 * Whole queue rule set. `Android573ae10` is frozen for the live service until
 * T008 switches transport and persistence together; `Desktop` follows
 * `PlaybackQueue.swift` and is used by every T002 parity test.
 */
enum class QueueRulesMode {
    /** Exact 573ae10 Android behavior, including retained cursor and legacy ordering. */
    Android573ae10,
    /** Desktop queue rules, including a past-the-end cursor and Swift restore semantics. */
    Desktop,
}

/** Platform-neutral queue and repeat rules shared by Android and future iOS adapters. */
@Serializable(with = RepeatModeSerializer::class)
enum class RepeatMode {
    Off,
    One,
    All;

    /** Desktop raw value, persisted on the wire. */
    val raw: String get() = name.lowercase()

    /** Repeat control cycles off -> all -> one -> off. */
    fun next(): RepeatMode = when (this) {
        Off -> All
        All -> One
        One -> Off
    }
}

/** Encodes desktop lowercase values and still accepts the legacy Kotlin names. */
object RepeatModeSerializer : KSerializer<RepeatMode> {
    override val descriptor = PrimitiveSerialDescriptor("RepeatMode", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: RepeatMode) = encoder.encodeString(value.raw)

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
    data class Play(val trackId: String) : QueueTransition
    /** Playback reached the final item with repeat disabled; the cursor moves one past the end. */
    data object StopAtCurrent : QueueTransition
    data object Stop : QueueTransition
    data object Unchanged : QueueTransition
}

/**
 * Stateful, UI-free implementation of the queue contract in the player catalog.
 * Callers serialize mutations; the class deliberately has no Android/iOS dependencies.
 */
class PlaybackQueue private constructor(
    private val random: Random,
    val rulesMode: QueueRulesMode,
    @Suppress("UNUSED_PARAMETER") exportMarker: Unit,
) {
    /**
     * Explicit one-argument constructor for the frozen Swift client. Kotlin
     * default arguments are not exported to Swift, so `PlaybackQueue(random:)`
     * must remain a real constructor.
     */
    constructor(random: Random = Random.Default) : this(random, QueueRulesMode.Android573ae10, Unit)

    constructor(rulesMode: QueueRulesMode) : this(Random.Default, rulesMode, Unit)

    constructor(random: Random, rulesMode: QueueRulesMode) : this(random, rulesMode, Unit)

    private val desktopMode: Boolean get() = rulesMode == QueueRulesMode.Desktop
    private var original = mutableListOf<String>()
    private var active = mutableListOf<String>()
    private var currentIndex = -1
    private var shuffle = false
    private var repeatMode = RepeatMode.Off
    var maxSize = MaxPlaybackQueueSize
        private set

    fun snapshot(): PlaybackQueueSnapshot = PlaybackQueueSnapshot(
        originalTrackIds = original.toList(),
        activeTrackIds = active.toList(),
        currentIndex = currentIndex,
        shuffle = shuffle,
        repeatMode = repeatMode,
    )

    fun setMaxSize(size: Int) {
        maxSize = size
        // New T002 setting; the frozen Android mode keeps the 573ae10 cap.
        if (desktopMode) trimToMax()
    }

    fun restore(snapshot: PlaybackQueueSnapshot) {
        if (!desktopMode) {
            // 573ae10 restore: preserve any complete saved active order even
            // when shuffle is off, and fall back to the first item when the
            // saved selection is absent.
            val source = distinct(snapshot.originalTrackIds).take(MaxPlaybackQueueSize)
            val sourceSet = source.toSet()
            original = source.toMutableList()
            val savedActive = snapshot.activeTrackIds.take(MaxPlaybackQueueSize)
            active = savedActive
                .takeIf { it.size == source.size && it.toSet() == sourceSet }
                ?.toMutableList() ?: source.toMutableList()
            shuffle = snapshot.shuffle
            repeatMode = snapshot.repeatMode
            currentIndex = snapshot.currentTrackId?.let(active::indexOf)
                ?: active.indices.firstOrNull()
                ?: -1
            return
        }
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
        val savedPastEnd = snapshot.activeTrackIds.isNotEmpty() &&
            snapshot.currentIndex == snapshot.activeTrackIds.size && active.isNotEmpty()
        currentIndex = when {
            snapshot.currentTrackId != null -> active.indexOf(snapshot.currentTrackId).takeIf { it >= 0 } ?: -1
            savedPastEnd -> active.size
            else -> -1
        }
    }

    fun play(request: PlaybackRequest): QueueTransition {
        if (!desktopMode) {
            // 573ae10: an over-capacity start index clamps to the last kept item.
            original = distinct(request.trackIds).take(MaxPlaybackQueueSize).toMutableList()
            active = original.toMutableList()
            shuffle = false
            currentIndex = request.startIndex.coerceIn(0, active.lastIndex)
            return QueueTransition.Play(active[currentIndex])
        }
        val selected = distinct(request.trackIds).take(maxSize)
        original = selected.toMutableList()
        active = selected.toMutableList()
        shuffle = false
        currentIndex = when {
            active.isEmpty() -> -1
            request.startIndex in active.indices -> request.startIndex
            else -> 0
        }
        return active.getOrNull(currentIndex)?.let { QueueTransition.Play(it) } ?: QueueTransition.Stop
    }

    fun playShuffled(request: PlaybackRequest): QueueTransition {
        if (!desktopMode) {
            // 573ae10: shuffle the whole input, then keep the first 1,000
            // sampled items and their source order in original.
            val selected = distinct(request.trackIds)
            original = selected.take(MaxPlaybackQueueSize).toMutableList()
            active = selected.shuffled(random).take(MaxPlaybackQueueSize).toMutableList()
            original = selected.filter(active::contains).toMutableList()
            shuffle = true
            currentIndex = 0
            return QueueTransition.Play(active.first())
        }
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
        val replacement = distinct(trackIds).take(if (desktopMode) maxSize else MaxPlaybackQueueSize)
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
        if (!desktopMode) {
            // 573ae10 service behavior: with no selection, shuffle selects the
            // first item so the unchanged Android transport can play it.
            if (enabled) {
                if (current == null) {
                    active.shuffle(random)
                    currentIndex = active.indices.firstOrNull() ?: -1
                } else {
                    val history = active.take(currentIndex + 1)
                    val future = active.drop(currentIndex + 1).shuffled(random)
                    active = (history + future).toMutableList()
                }
            } else {
                active = original.toMutableList()
                currentIndex = current?.let(active::indexOf) ?: -1
            }
            shuffle = enabled
            return QueueTransition.Unchanged
        }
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

    fun setRepeatMode(mode: RepeatMode) { repeatMode = mode }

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
        if (!desktopMode) {
            // 573ae10 Android behavior: keep the final track selected so the
            // service can display and replay it.
            val current = currentTrackId() ?: return selectFirstOrStop()
            if (repeatMode == RepeatMode.One) return QueueTransition.Play(current)
            if (currentIndex < active.lastIndex) {
                currentIndex += 1
                return QueueTransition.Play(active[currentIndex])
            }
            return if (repeatMode == RepeatMode.All) {
                currentIndex = 0
                QueueTransition.Play(active.first())
            } else {
                QueueTransition.StopAtCurrent
            }
        }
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
        if (!desktopMode) {
            val current = currentTrackId() ?: return active.firstOrNull()
            return when {
                repeatMode == RepeatMode.One -> current
                currentIndex < active.lastIndex -> active[currentIndex + 1]
                repeatMode == RepeatMode.All -> active.firstOrNull()
                else -> null
            }
        }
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

    fun previous(): QueueTransition {
        if (!desktopMode) {
            // 573ae10 Android behavior, including repeat-one replaying current.
            val current = currentTrackId() ?: return selectFirstOrStop()
            if (repeatMode == RepeatMode.One) return QueueTransition.Play(current)
            if (currentIndex > 0) {
                currentIndex -= 1
                return QueueTransition.Play(active[currentIndex])
            }
            return if (repeatMode == RepeatMode.All && active.isNotEmpty()) {
                currentIndex = active.lastIndex
                QueueTransition.Play(active[currentIndex])
            } else QueueTransition.Play(current)
        }
        if (active.isEmpty()) return QueueTransition.Stop
        // Mirrors Swift `previous`: at index 0, repeat-all wraps to the end and
        // repeat-off replays the first item. A past-the-end cursor steps back
        // onto the final track.
        currentIndex = when {
            currentIndex > 0 -> currentIndex - 1
            repeatMode == RepeatMode.All -> active.lastIndex
            else -> 0
        }
        return QueueTransition.Play(active[currentIndex])
    }

    fun playNext(trackId: String): QueueTransition = playNext(listOf(trackId))

    fun playNext(trackIds: List<String>): QueueTransition {
        if (!desktopMode) {
            // 573ae10: existing tracks move after the current one in source
            // order; with no selection the insertion point is the tail.
            val current = currentTrackId()
            val incoming = distinct(trackIds).filter { it != current }
            if (incoming.isEmpty()) return QueueTransition.Unchanged
            incoming.forEach(::removeId)
            trimFor(incoming.size)
            val accepted = incoming.take((MaxPlaybackQueueSize - active.size).coerceAtLeast(0))
            val activeAt = if (currentIndex >= 0) currentIndex + 1 else active.size
            active.addAll(activeAt, accepted)
            val sourceAt = current?.let(original::indexOf)?.plus(1) ?: original.size
            original.addAll(sourceAt, accepted)
            currentIndex = current?.let(active::indexOf) ?: currentIndex
            return QueueTransition.Unchanged
        }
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
        if (!desktopMode) {
            // 573ae10: an already queued id is moved to the tail, not ignored.
            val current = currentTrackId()
            val incoming = distinct(trackIds).filter { it != current }
            if (incoming.isEmpty()) return QueueTransition.Unchanged
            incoming.forEach(::removeId)
            trimFor(incoming.size)
            val accepted = incoming.take((MaxPlaybackQueueSize - active.size).coerceAtLeast(0))
            original.addAll(accepted)
            active.addAll(accepted)
            currentIndex = current?.let(active::indexOf) ?: currentIndex
            return QueueTransition.Unchanged
        }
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
        if (!desktopMode) {
            // 573ae10 Android behavior: removing the final current item clears
            // the selection instead of parking one past the end.
            val wasCurrent = trackId == currentTrackId()
            val current = currentTrackId()
            val removedIndex = active.indexOf(trackId)
            if (removedIndex < 0) return QueueTransition.Unchanged
            active.removeAt(removedIndex)
            original.remove(trackId)
            if (!wasCurrent) {
                currentIndex = current?.let(active::indexOf) ?: currentIndex.coerceAtMost(active.lastIndex)
                return QueueTransition.Unchanged
            }
            if (active.isEmpty()) { currentIndex = -1; return QueueTransition.Stop }
            if (removedIndex < active.size) { currentIndex = removedIndex; return QueueTransition.Play(active[currentIndex]) }
            return if (repeatMode == RepeatMode.All) {
                currentIndex = 0; QueueTransition.Play(active.first())
            } else {
                currentIndex = -1; QueueTransition.Stop
            }
        }
        val wasCurrent = trackId == currentTrackId()
        if (active.indexOf(trackId) < 0) return QueueTransition.Unchanged
        removeAllQueued(setOf(trackId))
        if (!wasCurrent) return QueueTransition.Unchanged
        if (active.isEmpty()) return QueueTransition.Stop
        return currentTrackId()?.let { QueueTransition.Play(it) } ?: QueueTransition.Stop
    }

    /**
     * Drops entries that left the library. Removing the current entry, or every entry, clears
     * the queue and stops playback; otherwise the current entry and its playback are kept.
     * A past-the-end cursor is shifted by removed predecessors and stays past the new end.
     */
    fun retainAvailable(availableTrackIds: Set<String>): QueueTransition {
        if (original.all(availableTrackIds::contains) && active.all(availableTrackIds::contains)) return QueueTransition.Unchanged
        val current = currentTrackId()
        if ((current != null && current !in availableTrackIds) || active.none(availableTrackIds::contains)) return clear()
        if (!desktopMode) {
            // 573ae10 Android behavior: a missing selection stays -1.
            original.retainAll(availableTrackIds::contains)
            active.retainAll(availableTrackIds::contains)
            currentIndex = current?.let(active::indexOf) ?: -1
            return QueueTransition.Unchanged
        }
        val oldIndex = currentIndex
        val oldSize = active.size
        val surviving = active.filter(availableTrackIds::contains)
        if (surviving.isEmpty()) return clear()
        original.retainAll(availableTrackIds::contains)
        active = surviving.toMutableList()
        currentIndex = when {
            current != null -> active.indexOf(current).takeIf { it >= 0 } ?: -1
            oldIndex >= oldSize -> active.size
            oldIndex > active.size -> active.size
            else -> -1
        }
        return QueueTransition.Unchanged
    }

    fun reorderQueue(trackIds: List<String>): QueueTransition {
        if (trackIds.size != active.size || trackIds.toSet().size != trackIds.size || trackIds.toSet() != active.toSet()) {
            return QueueTransition.Unchanged
        }
        val current = currentTrackId()
        active = trackIds.toMutableList()
        // Swift reorder updates the source order whenever shuffle is off. Keep
        // the 573ae10 saved source order for the unchanged Android service
        // until T008 switches persistence and transport together.
        if (!shuffle && desktopMode) original = trackIds.toMutableList()
        currentIndex = current?.let(active::indexOf) ?: -1
        return QueueTransition.Unchanged
    }

    private fun currentTrackId(): String? = active.getOrNull(currentIndex)
    private fun selectFirstOrStop(): QueueTransition = active.firstOrNull()?.let {
        currentIndex = 0; QueueTransition.Play(it)
    } ?: QueueTransition.Stop

    /** Desktop `incomingCapacity`: reserve the current slot unless there is none. */
    private fun incomingCapacity(): Int =
        if (maxSize > 0) maxSize - (if (currentTrackId() == null) 0 else 1) else Int.MAX_VALUE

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

    /** 573ae10 `trimFor`: remove history first, then the future tail. */
    private fun trimFor(incoming: Int) {
        while (active.size + incoming > MaxPlaybackQueueSize && active.size > 1) {
            val current = currentTrackId()
            val history = active.indices.firstOrNull { it < currentIndex && active[it] != current }
            val future = active.indices.lastOrNull { it > currentIndex && active[it] != current }
            val removeAt = history ?: future ?: break
            removeId(active[removeAt])
        }
    }

    /** 573ae10 single-id removal used by legacy append and playNext. */
    private fun removeId(id: String) {
        val current = currentTrackId()
        active.remove(id)
        original.remove(id)
        currentIndex = current?.let(active::indexOf) ?: -1
    }

    /** Desktop `removeAll`: shifts the cursor by removed prefix entries and wraps only for repeat-all. */
    private fun removeAllQueued(ids: Set<String>) {
        val removesCurrent = currentTrackId()?.let(ids::contains) ?: false
        var index = currentIndex
        index -= active.take(maxOf(index, 0)).count(ids::contains)
        active.removeAll(ids::contains)
        original.removeAll(ids::contains)
        if (removesCurrent && index >= active.size) {
            index = if (active.isEmpty()) -1 else if (repeatMode == RepeatMode.All) 0 else active.size
        }
        currentIndex = index
    }

    private fun distinct(ids: List<String>): List<String> = ids.distinct()

}
