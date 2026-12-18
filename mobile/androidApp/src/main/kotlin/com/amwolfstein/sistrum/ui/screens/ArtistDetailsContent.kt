package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.model.LibraryAlbum
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.ui.components.AlbumRow
import com.amwolfstein.sistrum.ui.components.ArtistContextMenu
import com.amwolfstein.sistrum.ui.components.ArtworkHeroBackdrop
import com.amwolfstein.sistrum.ui.components.DetailHero
import com.amwolfstein.sistrum.ui.components.DetailHeroArtworkShape
import com.amwolfstein.sistrum.ui.components.HeroCard
import com.amwolfstein.sistrum.ui.components.InsetListDivider
import com.amwolfstein.sistrum.ui.components.MaterialSymbols
import com.amwolfstein.sistrum.ui.components.SelectableTrackList
import com.amwolfstein.sistrum.ui.components.TrackContextArtist
import com.amwolfstein.sistrum.ui.components.TrackContextBottomSheetRequest
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors
import dev.chrisbanes.haze.HazeState

private const val ArtistAlbumDividerTag = "artist-detail-album-divider"

@Composable
internal fun ArtistDetailsContent(
    uiState: ArtistDetailsUiState,
    modifier: Modifier = Modifier,
    listState: LazyListState,
    contentPadding: PaddingValues = PaddingValues(),
    hazeState: HazeState? = null,
    onHeroColorChanged: (Color) -> Unit = {},
    onPlay: () -> Unit = {},
    onShuffle: () -> Unit = {},
    onPlayNext: (List<String>) -> Unit = {},
    onAddToQueue: (List<String>) -> Unit = {},
    onTrackContextBottomSheet: (TrackContextBottomSheetRequest) -> Unit = {},
    onAlbumClick: (LibraryAlbum) -> Unit = {},
    onTrackClick: (String) -> Unit = {},
    onEditArtwork: () -> Unit = {},
    playbackQueue: PlaybackQueueSnapshot = PlaybackQueueSnapshot(),
    onTrackFavoriteToggle: ((String, Boolean) -> Unit)? = null,
    onTrackArtistClick: ((TrackContextArtist) -> Unit)? = null,
) {
    val artist = uiState.artist
    if (artist == null) {
        HeroCard(
            symbol = MaterialSymbols.Person,
            title = stringResource(R.string.artist_details_empty_title),
            description = stringResource(R.string.artist_details_empty_description),
            modifier = modifier.fillMaxSize().padding(contentPadding),
        )
        return
    }
    var menuExpanded by remember(artist.id) { mutableStateOf(false) }
    SelectableTrackList("artist:${artist.id}", uiState.albumlessTracks) {
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding()),
        ) {
            item("hero") {
                ArtworkHeroBackdrop(artist.artworkPath, Modifier.fillMaxWidth(), onHeroColorChanged) {
                    ArtistContextMenu(
                        trackIds = uiState.tracks.map { it.id },
                        expanded = menuExpanded,
                        onDismiss = { menuExpanded = false },
                        onPlayNext = onPlayNext,
                        onAddToQueue = onAddToQueue,
                        onBottomSheetRequested = onTrackContextBottomSheet,
                        addToPlaylistOnly = true,
                        onEditArtwork = if (canEditArtistArtwork(uiState, artist.id)) onEditArtwork else null,
                        hazeState = hazeState,
                        playbackQueue = playbackQueue,
                    ) {
                        DetailHero(
                            title = artist.name,
                            subtitle =
                                stringResource(
                                    R.string.artist_details_summary,
                                    pluralStringResource(R.plurals.artist_details_album_count, uiState.albums.size, uiState.albums.size),
                                    pluralStringResource(R.plurals.artist_details_track_count, uiState.tracks.size, uiState.tracks.size),
                                ),
                            metadata = null,
                            playLabel = stringResource(R.string.player_play),
                            shuffleLabel = stringResource(R.string.player_shuffle),
                            moreLabel = stringResource(R.string.artist_row_more_options),
                            modifier =
                                Modifier.fillMaxWidth().padding(
                                    start = 24.dp,
                                    top = contentPadding.calculateTopPadding(),
                                    end = 24.dp,
                                    bottom = 20.dp,
                                ),
                            artworkPath = artist.artworkPath,
                            artworkShape = DetailHeroArtworkShape.Circle,
                            artworkSize = 144.dp,
                            fallbackSymbol = MaterialSymbols.Person,
                            onPlayClick = onPlay,
                            onShuffleClick = onShuffle,
                            onMoreClick = { menuExpanded = true },
                        )
                    }
                }
            }
            if (!canEditArtistArtwork(uiState, artist.id)) {
                item("artwork_sync_only") {
                    Text(
                        stringResource(R.string.artist_artwork_sync_only),
                        modifier =
                            Modifier
                                .padding(start = 24.dp, end = 24.dp, bottom = 16.dp)
                                .testTag("artistArtwork.syncOnly"),
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalSistrumColors.current.textMuted,
                    )
                }
            }
            itemsIndexed(uiState.albums, key = { _, album -> album.id }, contentType = { _, _ -> "artist_album_row" }) { index, album ->
                if (index == 0) InsetListDivider(Modifier.testTag(ArtistAlbumDividerTag))
                AlbumRow(
                    title = album.title,
                    artist = album.artist.ifBlank { stringResource(R.string.album_unknown_artist) },
                    artworkPath = album.artworkPath,
                    onClick = { onAlbumClick(album) },
                )
                InsetListDivider(Modifier.testTag(ArtistAlbumDividerTag))
            }
            if (uiState.albumlessTracks.isNotEmpty()) {
                albumlessTrackRows(
                    tracks = uiState.albumlessTracks,
                    playbackQueue = playbackQueue,
                    onTrackClick = onTrackClick,
                    onPlayNext = onPlayNext,
                    onAddToQueue = onAddToQueue,
                    onBottomSheetRequested = onTrackContextBottomSheet,
                    onFavoriteChange = onTrackFavoriteToggle,
                    onGoToArtist = onTrackArtistClick,
                )
            }
        }
    }
}
