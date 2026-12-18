package com.amwolfstein.sistrum.library.playlists

import com.amwolfstein.sistrum.smart.SmartPlaylistConfig

/** Desktop `Playlist.favoritesID`: a system row whose membership is the track flag. */
internal const val FavoritesPlaylistID = "favorites"

/**
 * Port of the pinned desktop `Domain/Playlists/Playlist.swift`.
 *
 * Timestamps stay in the stored ISO-8601 text form so pin and list ordering
 * compare exactly like the desktop and no time zone is invented on read.
 */
internal data class Playlist(
    val id: String,
    val name: String,
    val description: String = "",
    val artworkKey: String? = null,
    val pinnedAt: String? = null,
    val isSmart: Boolean = false,
    /** Nil for manual playlists, or when stored smart rules are unreadable. */
    val smartConfig: SmartPlaylistConfig? = null,
    val createdAt: String = "",
    val updatedAt: String = "",
) {
    val isFavorites: Boolean get() = id == FavoritesPlaylistID

    /** Manual membership is the only kind a user can hand-edit. */
    val isManual: Boolean get() = !isFavorites && !isSmart
}

/** Desktop `PlaylistError`; equality and names are part of the tested contract. */
internal enum class PlaylistError(
    val raw: String,
) {
    EmptyName("emptyName"),
    NotFound("notFound"),
    NotSmart("notSmart"),
    SmartTracksLocked("smartTracksLocked"),
    SystemPlaylist("systemPlaylist"),
    InvalidRule("invalidRule"),
    NoRules("noRules"),
    TooManyRules("tooManyRules"),
    InvalidLimit("invalidLimit"),
    MissingTrack("missingTrack"),
    InvalidRank("invalidRank"),
}

internal class PlaylistException(
    val error: PlaylistError,
) : Exception(error.raw)

/** Desktop `PlaylistChange`; T012 subscribes to [Rules] as well. */
internal sealed interface PlaylistChange {
    data object Playlists : PlaylistChange

    data class Tracks(
        val playlistID: String,
    ) : PlaylistChange

    data class Rules(
        val playlistID: String,
    ) : PlaylistChange
}
