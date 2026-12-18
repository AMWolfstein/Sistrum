package com.amwolfstein.sistrum.library.playlists

import android.content.Context
import org.json.JSONArray

/** Saved dragged order for pinned playlists; membership ranking stays in SQLite. */
internal class PinnedPlaylistOrderStore(
    context: Context,
) {
    private val preferences =
        context.applicationContext
            .getSharedPreferences("playlist_pins", Context.MODE_PRIVATE)

    fun load(): List<String> {
        val text = preferences.getString(Key, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(text)
            buildList { for (index in 0 until array.length()) add(array.getString(index)) }
        }.getOrDefault(emptyList())
    }

    fun save(ids: List<String>) {
        preferences.edit().putString(Key, JSONArray(ids).toString()).apply()
    }

    private companion object {
        const val Key = "pinned_order"
    }
}
