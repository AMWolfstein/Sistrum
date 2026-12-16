package com.amwolfstein.sistrum.artwork

/**
 * Port of desktop `PlaylistCoverRequest.fallbackKeys`: artwork keys come from
 * the first four tracks in membership order, duplicates are skipped, and an
 * incomplete set collapses to the first key. A custom playlist cover bypasses
 * this fallback at the call site.
 */
object PlaylistCover {
    fun fallbackKeys(artworkKeys: List<String>): List<String> {
        val keys = mutableListOf<String>()
        for (key in artworkKeys.take(4)) {
            if (key.isNotEmpty() && key !in keys) keys += key
        }
        return if (keys.size == 4) keys else keys.take(1)
    }
}
