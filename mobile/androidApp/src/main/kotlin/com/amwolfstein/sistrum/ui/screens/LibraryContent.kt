package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.ui.components.ActionList
import com.amwolfstein.sistrum.ui.components.ActionListContainerStyle
import com.amwolfstein.sistrum.ui.components.ActionListItem
import com.amwolfstein.sistrum.ui.components.MaterialSymbols
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors

@Composable
internal fun LibraryContent(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    listState: LazyListState = rememberLazyListState(),
    onSearchSelected: (() -> Unit)? = null,
    onArtistsSelected: (() -> Unit)? = null,
    onAlbumsSelected: (() -> Unit)? = null,
    onTracksSelected: (() -> Unit)? = null,
    onGenresSelected: (() -> Unit)? = null,
    onComposersSelected: (() -> Unit)? = null,
    onPlaylistsSelected: (() -> Unit)? = null,
) {
    val colors = LocalSistrumColors.current
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item {
            ActionList(
                items =
                    listOf(
                        ActionListItem(
                            labelRes = R.string.library_search,
                            leadingSymbol = MaterialSymbols.Search,
                            leadingIconTint = colors.primary,
                            onClick = onSearchSelected,
                        ),
                        ActionListItem(
                            labelRes = R.string.library_artists,
                            leadingSymbol = MaterialSymbols.People,
                            leadingIconTint = colors.primary,
                            onClick = onArtistsSelected,
                        ),
                        ActionListItem(
                            labelRes = R.string.library_albums,
                            leadingSymbol = MaterialSymbols.Album,
                            leadingIconTint = colors.primary,
                            onClick = onAlbumsSelected,
                        ),
                        ActionListItem(
                            labelRes = R.string.library_tracks,
                            leadingSymbol = MaterialSymbols.MusicNote,
                            leadingIconTint = colors.primary,
                            onClick = onTracksSelected,
                        ),
                        ActionListItem(
                            labelRes = R.string.library_genres,
                            leadingSymbol = MaterialSymbols.Label,
                            leadingIconTint = colors.primary,
                            onClick = onGenresSelected,
                        ),
                        ActionListItem(
                            labelRes = R.string.library_composers,
                            leadingSymbol = MaterialSymbols.StylusFountainPen,
                            leadingIconTint = colors.primary,
                            onClick = onComposersSelected,
                        ),
                        ActionListItem(
                            labelRes = R.string.library_playlists,
                            leadingSymbol = MaterialSymbols.QueueMusic,
                            leadingIconTint = colors.primary,
                            onClick = onPlaylistsSelected,
                        ),
                    ),
                containerStyle = ActionListContainerStyle.Plain,
                horizontalContentPadding = 0.dp,
                showTrailingDivider = true,
            )
        }
    }
}
