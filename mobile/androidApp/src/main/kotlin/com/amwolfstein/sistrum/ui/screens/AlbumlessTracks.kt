package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.browse.GroupedAlbumTracks
import com.amwolfstein.sistrum.library.model.LibraryAlbum
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.library.model.metadataObject
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackRequest
import com.amwolfstein.sistrum.ui.components.AlbumContextMenu
import com.amwolfstein.sistrum.ui.components.AlbumRow
import com.amwolfstein.sistrum.ui.components.InsetListDivider
import com.amwolfstein.sistrum.ui.components.MaterialSymbol
import com.amwolfstein.sistrum.ui.components.MaterialSymbols
import com.amwolfstein.sistrum.ui.components.TrackContextArtist
import com.amwolfstein.sistrum.ui.components.TrackContextBottomSheetRequest
import com.amwolfstein.sistrum.ui.components.TrackContextMenu
import com.amwolfstein.sistrum.ui.components.TrackContextMenuActions
import com.amwolfstein.sistrum.ui.components.TrackRow
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors
import dev.chrisbanes.haze.HazeState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

/** The album a row belongs to; rows from before the album column only say so in their metadata. */
internal fun LibraryTrack.albumKey(): String? =
    albumId.takeIf(String::isNotBlank)
        ?: metadataObject()
            ?.get("album")
            ?.let { it as? JsonObject }
            ?.get("id")
            ?.let { it as? JsonPrimitive }
            ?.content
            ?.takeIf(String::isNotBlank)

internal data class GroupedEntityPage(
    val albums: List<LibraryAlbum>,
    val tracks: List<LibraryTrack>,
    val albumlessTracks: List<LibraryTrack>,
)

/**
 * The artist, genre and composer pages in desktop `GroupedAlbumTracks` order.
 * The service queues the same grouping from the local library, so what is on
 * screen is what plays.
 */
internal fun groupedEntityPage(
    tracks: List<LibraryTrack>,
    albums: List<LibraryAlbum>,
    locale: Locale = Locale.getDefault(),
): GroupedEntityPage {
    val albumsById = albums.associateBy { it.id }
    val tracksById = tracks.associateBy { it.id }
    val grouped =
        GroupedAlbumTracks.prepare(
            tracks =
                tracks.map { track ->
                    Track(
                        id = track.id,
                        albumID = track.albumKey()?.takeIf(albumsById::containsKey),
                        sortTitle = track.sortTitle,
                        releaseDate = track.releaseDate,
                        discNumber = track.discNumber,
                        trackNumber = track.trackNumber,
                    )
                },
            albums = albums.map { Album(id = it.id, title = it.title, releaseDate = it.releaseDate) },
            locale = locale,
        )
    return GroupedEntityPage(
        albums = grouped.groups.mapNotNull { group -> group.album?.let { albumsById[it.id] } },
        tracks = grouped.trackIDs.mapNotNull(tracksById::get),
        albumlessTracks =
            grouped.groups
                .firstOrNull { it.album == null }
                ?.trackIDs
                .orEmpty()
                .mapNotNull(tracksById::get),
    )
}

/**
 * Desktop `playGroup`: a tapped row queues its own album group (or the section
 * without an album), never the whole artist, genre or composer.
 */
internal fun albumGroupRequest(
    tracks: List<LibraryTrack>,
    albumlessTracks: List<LibraryTrack>,
    trackId: String,
): PlaybackRequest? {
    val albumless = albumlessTracks.mapTo(mutableSetOf()) { it.id }
    val tapped = tracks.firstOrNull { it.id == trackId } ?: return null
    val group =
        if (trackId in albumless) {
            albumlessTracks
        } else {
            tracks.filter { it.albumId == tapped.albumId && it.id !in albumless }
        }
    return albumPlaybackRequestFor(group, trackId)
}

/** Rows for the tracks an artist or composer page cannot reach through an album. */
internal fun LazyListScope.albumlessTrackRows(
    tracks: List<LibraryTrack>,
    playbackQueue: PlaybackQueueSnapshot,
    onTrackClick: (String) -> Unit,
    onPlayNext: (List<String>) -> Unit,
    onAddToQueue: (List<String>) -> Unit,
    onBottomSheetRequested: (TrackContextBottomSheetRequest) -> Unit,
    onFavoriteChange: ((String, Boolean) -> Unit)? = null,
    onGoToArtist: ((TrackContextArtist) -> Unit)? = null,
) {
    items(tracks, key = { "track:${it.id}" }, contentType = { "albumless_track_row" }) { track ->
        var menuExpanded by remember(track.id) { mutableStateOf(false) }
        TrackContextMenu(
            track = track,
            expanded = menuExpanded,
            onDismiss = { menuExpanded = false },
            actions =
                TrackContextMenuActions(
                    favorite = onFavoriteChange != null,
                    goToAlbum = false,
                    goToArtists = onGoToArtist != null,
                ),
            playbackQueue = playbackQueue,
            onPlayNext = { onPlayNext(listOf(it.id)) },
            onAddToQueue = { onAddToQueue(listOf(it.id)) },
            onFavoriteChange = { item, favorite -> onFavoriteChange?.invoke(item.id, favorite) },
            onGoToArtist = { onGoToArtist?.invoke(it) },
            onBottomSheetRequested = onBottomSheetRequested,
        ) {
            TrackRow(
                title = track.title,
                artist = track.artists,
                artworkPath = track.artworkPath,
                onClick = { onTrackClick(track.id) },
                onMoreClick = { menuExpanded = true },
                onLongClick = { menuExpanded = true },
            )
        }
        InsetListDivider()
    }
}
