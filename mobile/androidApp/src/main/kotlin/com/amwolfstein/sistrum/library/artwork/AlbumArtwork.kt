package com.amwolfstein.sistrum.library.artwork

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Per-album artwork revisions. A changed album bumps only its own entry, so a
 * view can refresh the affected album covers without invalidating the whole
 * library. [changedSince] returns exactly the albums whose revision differs.
 */
internal class AlbumArtworkRevisions {
    private val _revisions = MutableStateFlow<Map<String, Long>>(emptyMap())
    val revisions: StateFlow<Map<String, Long>> = _revisions.asStateFlow()

    fun revision(albumID: String): Long = _revisions.value[albumID] ?: 0L

    @Synchronized
    fun artworkChanged(albumID: String): Long {
        val next = revision(albumID) + 1
        _revisions.update { it + (albumID to next) }
        return next
    }

    fun changedSince(previous: Map<String, Long>): Set<String> =
        _revisions.value.filter { (albumID, revision) -> previous[albumID] != revision }.keys

    fun snapshot(): Map<String, Long> = _revisions.value
}
