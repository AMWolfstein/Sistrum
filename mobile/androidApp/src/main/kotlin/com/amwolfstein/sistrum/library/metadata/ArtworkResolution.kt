package com.amwolfstein.sistrum.library.metadata

/**
 * Track and album artwork are separate keys on desktop. A track's own embedded
 * or folder artwork wins; otherwise the album key is shared with every track
 * that has none. When both are empty the UI draws its generated placeholder,
 * so no file key exists.
 */
internal object ArtworkResolution {
    fun key(
        trackArtworkKey: String,
        albumArtworkKey: String,
    ): String? = trackArtworkKey.ifBlank { albumArtworkKey }.ifBlank { null }
}
