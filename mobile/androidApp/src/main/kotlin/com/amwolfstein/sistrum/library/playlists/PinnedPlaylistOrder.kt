package com.amwolfstein.sistrum.library.playlists

/**
 * Port of desktop `PinnedPlaylistOrder`: the saved order wins, playlists not
 * named in it keep their incoming order, and an unknown target is a no-op.
 */
internal object PinnedPlaylistOrder {
    fun apply(
        order: List<String>,
        playlists: List<Playlist>,
    ): List<Playlist> {
        val remaining = playlists.associateBy(Playlist::id).toMutableMap()
        val ordered = order.mapNotNull { remaining.remove(it) }
        return ordered + playlists.filter { remaining[it.id] != null }
    }

    fun moving(
        source: String,
        target: String,
        playlists: List<Playlist>,
    ): List<String>? {
        val ids = playlists.map(Playlist::id).toMutableList()
        if (source == target) return null
        val from = ids.indexOf(source)
        val to = ids.indexOf(target)
        if (from < 0 || to < 0) return null
        ids.removeAt(from)
        ids.add(to, source)
        return ids
    }
}
