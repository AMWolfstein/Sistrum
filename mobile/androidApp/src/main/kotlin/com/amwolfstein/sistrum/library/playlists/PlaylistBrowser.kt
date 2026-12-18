package com.amwolfstein.sistrum.library.playlists

import com.amwolfstein.sistrum.domain.LibraryPolicy
import java.text.Collator
import java.util.Locale

/**
 * Port of desktop `PlaylistBrowserFilter` plus `Playlist.displayName`.
 * Favorites is localized, always first, and duplicate names are broken by ID.
 */
internal object PlaylistBrowser {
    fun displayName(
        playlist: Playlist,
        favoritesLabel: String,
        playlistLabel: String,
    ): String = if (playlist.isFavorites) favoritesLabel else playlist.name.ifEmpty { playlistLabel }

    fun apply(
        playlists: List<Playlist>,
        query: String,
        locale: Locale,
        favoritesLabel: String,
        playlistLabel: String,
    ): List<Playlist> {
        val needle = LibraryPolicy.fold(query).lowercase()
        val collator = Collator.getInstance(locale)
        return playlists
            .filter { needle.isEmpty() || LibraryPolicy.fold(displayName(it, favoritesLabel, playlistLabel)).lowercase().contains(needle) }
            .sortedWith { left, right ->
                if (left.isFavorites != right.isFavorites) return@sortedWith if (left.isFavorites) -1 else 1
                val order = collator.compare(left.name, right.name)
                if (order != 0) order else left.id.compareTo(right.id)
            }
    }
}
