package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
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
import com.amwolfstein.sistrum.ui.components.ArtworkHeroBackdrop
import com.amwolfstein.sistrum.ui.components.DetailHero
import com.amwolfstein.sistrum.ui.components.GenreContextMenu
import com.amwolfstein.sistrum.ui.components.HeroCard
import com.amwolfstein.sistrum.ui.components.InsetListDivider
import com.amwolfstein.sistrum.ui.components.MaterialSymbols
import com.amwolfstein.sistrum.ui.components.SelectableTrackList
import com.amwolfstein.sistrum.ui.components.TrackContextArtist
import com.amwolfstein.sistrum.ui.components.TrackContextBottomSheetRequest
import dev.chrisbanes.haze.HazeState

private const val GenreAlbumDividerTag = "genre-detail-album-divider"

@Composable
internal fun GenreDetailsContent(
    uiState: GenreDetailsUiState,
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
    playbackQueue: PlaybackQueueSnapshot = PlaybackQueueSnapshot(),
    onTrackClick: (String) -> Unit = {},
    onTrackFavoriteToggle: ((String, Boolean) -> Unit)? = null,
    onTrackArtistClick: ((TrackContextArtist) -> Unit)? = null,
) {
    val genre = uiState.genre
    if (genre == null) {
        HeroCard(
            symbol = MaterialSymbols.Label,
            title = stringResource(R.string.genre_details_empty_title),
            description = stringResource(R.string.genre_details_empty_description),
            modifier = modifier.fillMaxSize().padding(contentPadding),
        )
        return
    }
    var menuExpanded by remember(genre.id) { mutableStateOf(false) }
    SelectableTrackList("genre:${genre.id}", uiState.albumlessTracks) {
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding()),
        ) {
            item("hero") {
                ArtworkHeroBackdrop(null, Modifier.fillMaxWidth(), onHeroColorChanged) {
                    GenreContextMenu(
                        trackIds = uiState.tracks.map { it.id },
                        expanded = menuExpanded,
                        onDismiss = { menuExpanded = false },
                        onPlayNext = onPlayNext,
                        onAddToQueue = onAddToQueue,
                        onBottomSheetRequested = onTrackContextBottomSheet,
                        hazeState = hazeState,
                        playbackQueue = playbackQueue,
                    ) {
                        DetailHero(
                            title = genre.name,
                            subtitle =
                                stringResource(
                                    R.string.genre_details_summary,
                                    pluralStringResource(R.plurals.genre_details_album_count, uiState.albums.size, uiState.albums.size),
                                    pluralStringResource(R.plurals.genre_details_track_count, uiState.tracks.size, uiState.tracks.size),
                                ),
                            metadata = null,
                            playLabel = stringResource(R.string.player_play),
                            shuffleLabel = stringResource(R.string.player_shuffle),
                            moreLabel = stringResource(R.string.genre_row_more_options),
                            modifier =
                                Modifier.fillMaxWidth().padding(
                                    start = 24.dp,
                                    top = (contentPadding.calculateTopPadding() - 8.dp).coerceAtLeast(0.dp),
                                    end = 24.dp,
                                    bottom = 20.dp,
                                ),
                            showArtwork = false,
                            onPlayClick = onPlay,
                            onShuffleClick = onShuffle,
                            onMoreClick = { menuExpanded = true },
                        )
                    }
                }
            }
            itemsIndexed(uiState.albums, key = { _, album -> album.id }, contentType = { _, _ -> "genre_album_row" }) { index, album ->
                if (index == 0) InsetListDivider(Modifier.testTag(GenreAlbumDividerTag))
                AlbumRow(
                    title = album.title,
                    artist = album.artist.ifBlank { stringResource(R.string.album_unknown_artist) },
                    artworkPath = album.artworkPath,
                    onClick = { onAlbumClick(album) },
                )
                InsetListDivider(Modifier.testTag(GenreAlbumDividerTag))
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
