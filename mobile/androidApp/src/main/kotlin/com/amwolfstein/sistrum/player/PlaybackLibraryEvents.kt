package com.amwolfstein.sistrum.player

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Local-library mutations playback must reconcile while it is alive. */
internal sealed interface PlaybackLibraryEvent {
    data class TracksDeleted(
        val trackIds: Set<String>,
    ) : PlaybackLibraryEvent

    data class FavoriteChanged(
        val trackId: String,
        val isFavorite: Boolean,
    ) : PlaybackLibraryEvent
}

/**
 * Process-wide handoff from the scanner to the playback service. If the service
 * is not running the event is dropped; the next restore reads the database
 * again, so no consumer is required for correctness.
 */
internal object PlaybackLibraryEvents {
    private val _events = MutableSharedFlow<PlaybackLibraryEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<PlaybackLibraryEvent> = _events.asSharedFlow()
    internal val subscriberCount get() = _events.subscriptionCount

    fun tracksDeleted(trackIds: Set<String>) {
        if (trackIds.isNotEmpty()) _events.tryEmit(PlaybackLibraryEvent.TracksDeleted(trackIds))
    }

    fun favoriteChanged(
        trackId: String,
        isFavorite: Boolean,
    ) {
        _events.tryEmit(PlaybackLibraryEvent.FavoriteChanged(trackId, isFavorite))
    }
}
