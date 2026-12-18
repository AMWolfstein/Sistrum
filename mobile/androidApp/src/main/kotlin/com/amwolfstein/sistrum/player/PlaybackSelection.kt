package com.amwolfstein.sistrum.player

import kotlin.random.Random

/**
 * An Intent must stay under the Binder transaction limit, and no queue setting
 * holds more than this.
 */
internal val MaxCommandTracks = PlaybackQueueSizeChoices.max()

/**
 * Cuts a play or shuffle command before it is put into an Intent, keeping what
 * the service would keep: the window around the start item, or a sample of the
 * whole list in source order when shuffling.
 */
internal fun boundedPlayRequest(
    request: PlaybackRequest,
    shuffled: Boolean,
    maxSize: Int = MaxCommandTracks,
    random: Random = Random.Default,
): PlaybackRequest {
    val ids = request.trackIds
    if (ids.size <= maxSize) return request
    if (shuffled) {
        val indexes =
            ids.indices
                .shuffled(random)
                .take(maxSize)
                .toSet()
        return PlaybackRequest(ids.filterIndexed { index, _ -> index in indexes }, 0)
    }
    val offset = (request.startIndex - maxSize + 1).coerceAtLeast(0)
    return PlaybackRequest(ids.subList(offset, offset + maxSize).toList(), request.startIndex - offset)
}

/** A queue selected from a library window, with the start position inside it. */
internal data class PlaybackWindow(
    val trackIds: List<String>,
    val startIndex: Int,
)

internal enum class PlaybackCollectionKind(
    val raw: String,
) {
    Artist("artist"),
    Genre("genre"),
    Composer("composer"),
}

/**
 * Desktop `playTracks`: keep at most `maxSize` items with the selected item
 * centered so it never sits at a page boundary, then start on it.
 */
internal fun playbackWindow(
    items: List<PlaybackItem>,
    selectedTrackId: String?,
    maxSize: Int,
): PlaybackWindow? {
    if (items.isEmpty() || maxSize <= 0) return null
    val selectedIndex =
        selectedTrackId
            ?.let { id -> items.indexOfFirst { it.trackId == id } }
            ?.takeIf { it >= 0 }
            ?: 0
    val offset = maxOf(0, selectedIndex - maxSize + 1)
    val selected = items.drop(offset).take(maxSize)
    if (selected.isEmpty()) return null
    return PlaybackWindow(
        trackIds = selected.map(PlaybackItem::trackId),
        startIndex = (selectedIndex - offset).coerceIn(0, selected.lastIndex),
    )
}

/**
 * Desktop `playSelection`: an unshuffled album starts at its requested item;
 * a shuffled album samples the whole album up to `maxSize` before shuffling,
 * while unshuffle restores the sampled source order.
 */
internal fun albumPlaybackWindow(
    albumTracks: List<PlaybackItem>,
    selectedTrackId: String?,
    maxSize: Int,
    shuffled: Boolean,
    random: Random = Random.Default,
): PlaybackWindow? {
    if (albumTracks.isEmpty() || maxSize <= 0) return null
    if (!shuffled) return playbackWindow(albumTracks, selectedTrackId, maxSize)
    val sample =
        if (albumTracks.size > maxSize) {
            val indexes =
                albumTracks.indices
                    .shuffled(random)
                    .take(maxSize)
                    .toSet()
            albumTracks.filterIndexed { index, _ -> index in indexes }
        } else {
            albumTracks
        }
    return PlaybackWindow(sample.map(PlaybackItem::trackId), 0)
}
