package me.misa198.airmedy.ui.screens

import me.misa198.airmedy.ui.components.SelectableTrackList
import me.misa198.airmedy.ui.components.TrackContextArtist
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import me.misa198.airmedy.R
import me.misa198.airmedy.player.PlaybackQueueSnapshot
import me.misa198.airmedy.sync.LibraryAlbum
import me.misa198.airmedy.ui.components.ArtworkHeroBackdrop
import me.misa198.airmedy.ui.components.DetailHero
import me.misa198.airmedy.ui.components.HeroCard
import me.misa198.airmedy.ui.components.MaterialSymbols
import androidx.compose.ui.platform.testTag
import me.misa198.airmedy.ui.components.InsetListDivider
import me.misa198.airmedy.ui.components.GenreContextMenu
import me.misa198.airmedy.ui.components.TrackContextBottomSheetRequest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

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
    onPlayGroup: (List<String>, Boolean) -> Unit = { _, _ -> },
    onAlbumAddToFavorites: (List<String>) -> Unit = {},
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
    val tracksByAlbum = remember(uiState.tracks) { uiState.tracks.groupBy { it.albumId } }
    val groupActions = AlbumGroupActions(
        playbackQueue, hazeState, onPlayGroup, onPlayNext, onAddToQueue, onAlbumAddToFavorites, onTrackContextBottomSheet,
    )
    // Selection covers every row that offers Select: album tracks and the albumless section.
    SelectableTrackList("genre:${genre.id}", uiState.tracks) {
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
                        subtitle = stringResource(
                            R.string.genre_details_summary,
                            pluralStringResource(R.plurals.genre_details_album_count, uiState.albums.size, uiState.albums.size),
                            pluralStringResource(R.plurals.genre_details_track_count, uiState.tracks.size, uiState.tracks.size),
                        ),
                        metadata = formatAlbumTotalDuration(
                            albumTotalDurationSeconds(uiState.tracks),
                            LocalConfiguration.current.locales[0],
                        ),
                        playLabel = stringResource(R.string.player_play),
                        shuffleLabel = stringResource(R.string.player_shuffle),
                        moreLabel = stringResource(R.string.genre_row_more_options),
                        modifier = Modifier.fillMaxWidth().padding(
                            start = 24.dp,
                            top = contentPadding.calculateTopPadding() - 8.dp,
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
            uiState.albums.forEachIndexed { index, album ->
                item(key = album.id, contentType = "genre_album_row") {
                    if (index == 0) InsetListDivider(Modifier.testTag(GenreAlbumDividerTag))
                    AlbumGroupHeader(
                        key = album.id,
                        title = album.title,
                        artist = album.artist.ifBlank { stringResource(R.string.album_unknown_artist) },
                        artworkPath = album.artworkPath,
                        tracks = tracksByAlbum[album.id].orEmpty(),
                        actions = groupActions,
                        onClick = { onAlbumClick(album) },
                    )
                    InsetListDivider(Modifier.testTag(GenreAlbumDividerTag))
                }
                // Desktop lists each album's tracks under it, in disc and track order.
                albumlessTrackRows(
                    tracks = tracksByAlbum[album.id].orEmpty(),
                    playbackQueue = playbackQueue,
                    onTrackClick = onTrackClick,
                    onPlayNext = onPlayNext,
                    onAddToQueue = onAddToQueue,
                    onBottomSheetRequested = onTrackContextBottomSheet,
                    onFavoriteChange = onTrackFavoriteToggle,
                    onGoToArtist = onTrackArtistClick,
                )
            }
            if (uiState.albumlessTracks.isNotEmpty()) {
                item(key = "albumless-header", contentType = "albumless_header") {
                    AlbumGroupHeader(
                        key = "albumless",
                        title = stringResource(R.string.album_unknown_title),
                        artist = "",
                        artworkPath = null,
                        tracks = uiState.albumlessTracks,
                        actions = groupActions,
                        onClick = null,
                    )
                    InsetListDivider()
                }
            }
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
