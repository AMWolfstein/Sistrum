package com.amwolfstein.sistrum.ui.components

/** Labels resolved in composition so the menu plan itself stays testable. */
internal data class TrackContextMenuLabels(
    val removeFromQueue: String,
    val playNext: String,
    val addToQueue: String,
    val trackInfo: String,
    val findLyrics: String,
    val startMoodRadio: String,
    val removeFromFavorites: String,
    val addToFavorites: String,
    val addToPlaylist: String,
    val goToAlbum: String,
    val goToArtist: String,
    val goToArtists: String,
    val removeFromPlaylist: String,
    val alreadyInQueue: String = "",
    val select: String = "",
    val refreshLyrics: String = "",
)

internal data class TrackContextMenuCallbacks(
    val removeFromQueue: () -> Unit,
    val playNext: () -> Unit,
    val addToQueue: () -> Unit,
    val trackInfo: () -> Unit,
    val findLyrics: () -> Unit,
    val startMoodRadio: () -> Unit,
    val toggleFavorite: () -> Unit,
    val addToPlaylist: () -> Unit,
    val goToAlbum: () -> Unit,
    val goToArtist: () -> Unit,
    val goToArtists: () -> Unit,
    val removeFromPlaylist: () -> Unit,
    val select: () -> Unit = {},
    val refreshLyrics: () -> Unit = {},
)

/**
 * One builder for the track context menu. Kept outside composition so the
 * destructive "Remove from playlist" entry and its position can be asserted
 * directly, not through the playlist model flag.
 */
internal fun trackContextMenuEntries(
    actions: TrackContextMenuActions,
    favorite: Boolean,
    showPlayNext: Boolean,
    showAddToQueue: Boolean,
    showMoodRadio: Boolean,
    hasNavigationActions: Boolean,
    hasAlbum: Boolean,
    hasArtists: Boolean,
    artistCount: Int,
    labels: TrackContextMenuLabels,
    callbacks: TrackContextMenuCallbacks,
    addToQueueEnabled: Boolean = true,
    showSelect: Boolean = false,
    refreshLyricsEnabled: Boolean = false,
): List<ContextActionMenuEntry> =
    buildList {
        if (showSelect) add(ContextActionMenuEntry.Action(labels.select, MaterialSymbols.Check, onClick = callbacks.select))
        if (actions.removeFromQueue) {
            add(
                ContextActionMenuEntry
                    .Action(
                        labels.removeFromQueue,
                        MaterialSymbols.RemoveFromQueue,
                        destructive = true,
                        onClick = callbacks.removeFromQueue,
                    ),
            )
            add(ContextActionMenuEntry.Divider)
        }
        if (showPlayNext) add(ContextActionMenuEntry.Action(labels.playNext, MaterialSymbols.QueuePlayNext, onClick = callbacks.playNext))
        if (showAddToQueue) {
            add(
                ContextActionMenuEntry.Action(
                    if (addToQueueEnabled) labels.addToQueue else labels.alreadyInQueue,
                    MaterialSymbols.AddToQueue,
                    enabled = addToQueueEnabled,
                    onClick = callbacks.addToQueue,
                ),
            )
        }
        if (actions.trackInfo) add(ContextActionMenuEntry.Action(labels.trackInfo, MaterialSymbols.Info, onClick = callbacks.trackInfo))
        // Desktop shows Refresh Lyrics for the current track (and, disabled for
        // other rows, throughout the queue menu).
        if (actions.refreshLyrics) {
            add(
                ContextActionMenuEntry.Action(
                    labels.refreshLyrics,
                    MaterialSymbols.Refresh,
                    enabled = refreshLyricsEnabled,
                    onClick = callbacks.refreshLyrics,
                ),
            )
        }
        if (actions.findLyrics) {
            add(
                ContextActionMenuEntry.Action(labels.findLyrics, MaterialSymbols.Search, onClick = callbacks.findLyrics),
            )
        }
        val hasInfoOrLyrics = actions.trackInfo || actions.refreshLyrics || actions.findLyrics
        if (showMoodRadio && (showPlayNext || showAddToQueue || hasInfoOrLyrics)) add(ContextActionMenuEntry.Divider)
        if (showMoodRadio) {
            add(
                ContextActionMenuEntry.Action(labels.startMoodRadio, MaterialSymbols.Sensors, onClick = callbacks.startMoodRadio),
            )
        }
        if (showMoodRadio &&
            (actions.favorite || actions.addToPlaylist || hasNavigationActions || actions.removeFromPlaylist)
        ) {
            add(ContextActionMenuEntry.Divider)
        }
        if (!showMoodRadio && (showPlayNext || showAddToQueue || hasInfoOrLyrics)) add(ContextActionMenuEntry.Divider)
        if (actions.favorite) {
            add(
                ContextActionMenuEntry.Action(
                    if (favorite) labels.removeFromFavorites else labels.addToFavorites,
                    trackContextFavoriteSymbol(favorite),
                    onClick = callbacks.toggleFavorite,
                ),
            )
        }
        if (actions.addToPlaylist) {
            add(
                ContextActionMenuEntry.Action(labels.addToPlaylist, MaterialSymbols.PlaylistAdd, onClick = callbacks.addToPlaylist),
            )
        }
        if ((actions.favorite || actions.addToPlaylist) && (hasNavigationActions || actions.removeFromPlaylist)) {
            add(ContextActionMenuEntry.Divider)
        }
        if (actions.goToAlbum &&
            hasAlbum
        ) {
            add(ContextActionMenuEntry.Action(labels.goToAlbum, MaterialSymbols.Album, onClick = callbacks.goToAlbum))
        }
        if (actions.goToArtists && hasArtists && artistCount == 1) {
            add(ContextActionMenuEntry.Action(labels.goToArtist, MaterialSymbols.Person, onClick = callbacks.goToArtist))
        }
        if (actions.goToArtists && hasArtists && artistCount > 1) {
            add(ContextActionMenuEntry.Action(labels.goToArtists, MaterialSymbols.People, onClick = callbacks.goToArtists))
        }
        if (actions.removeFromPlaylist) {
            if (hasNavigationActions) add(ContextActionMenuEntry.Divider)
            add(
                ContextActionMenuEntry.Action(
                    labels.removeFromPlaylist,
                    MaterialSymbols.PlaylistRemove,
                    destructive = true,
                    onClick = callbacks.removeFromPlaylist,
                ),
            )
        }
    }
