package com.amwolfstein.sistrum.library.playlists

import com.amwolfstein.sistrum.artwork.PlaylistCover

/**
 * Port of desktop `PlaylistCoverRequest`: a custom key bypasses every revision,
 * a fallback cover depends on library and membership revisions, and a
 * favorites-driven playlist also depends on the favorites revision. Live smart
 * playlist dependency arrives with T012.
 */
internal data class PlaylistCoverRequest(
    val id: String,
    val customKey: String?,
    val libraryRevision: String?,
    val favoritesRevision: Int,
    val membershipRevision: Int,
) {
    companion object {
        fun of(
            playlist: Playlist,
            libraryRevision: String?,
            favoritesRevision: Int,
            membershipRevision: Int,
            dependsOnFavorites: Boolean = playlist.isFavorites,
        ): PlaylistCoverRequest {
            val custom = playlist.artworkKey?.takeIf { it.isNotEmpty() }
            return PlaylistCoverRequest(
                id = playlist.id,
                customKey = custom,
                libraryRevision = if (custom == null) libraryRevision else null,
                favoritesRevision = if (custom == null && dependsOnFavorites) favoritesRevision else 0,
                membershipRevision = if (custom == null) membershipRevision else 0,
            )
        }
    }

    fun fallbackKeys(artworkKeys: List<String>): List<String> = PlaylistCover.fallbackKeys(artworkKeys)
}
