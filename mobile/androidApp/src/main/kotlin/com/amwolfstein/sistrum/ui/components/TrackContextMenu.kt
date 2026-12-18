package com.amwolfstein.sistrum.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.model.LibraryPlaylist
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.library.model.isSmartDocument
import com.amwolfstein.sistrum.library.model.metadataObject
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.ui.screens.isFavorite
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors
import dev.chrisbanes.haze.HazeState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Per-host visibility policy for the reusable track overflow sheet. */
data class TrackContextMenuActions(
    val removeFromQueue: Boolean = false,
    val playNext: Boolean = true,
    val addToQueue: Boolean = true,
    val trackInfo: Boolean = true,
    val findLyrics: Boolean = true,
    val favorite: Boolean = true,
    val addToPlaylist: Boolean = true,
    val goToAlbum: Boolean = true,
    val goToArtists: Boolean = true,
    val removeFromPlaylist: Boolean = false,
    val moodRadio: Boolean = false,
    /** Desktop `showsRefreshLyrics` / queue menus: offer Refresh Lyrics for the current row. */
    val refreshLyrics: Boolean = false,
)

/**
 * Desktop offers Mood Radio for every local track while library analysis is
 * enabled, without waiting for that track's own analysis. The service accepts
 * only local seeds, so the ids come from the local library, never the mirror.
 */
internal fun moodRadioActionTrackIds(
    localFavorites: Map<String, Boolean>,
    analysisEnabled: Boolean,
): Set<String> = if (!analysisEnabled) emptySet() else localFavorites.keys

data class MoodRadioMenuActions(
    val eligibleTrackIds: Set<String> = emptySet(),
    val onStart: (String) -> Unit = {},
)

val LocalMoodRadioMenuActions = staticCompositionLocalOf { MoodRadioMenuActions() }

data class TrackContextArtist(
    val id: String,
    val name: String,
)

internal fun trackContextFavoriteSymbol(favorite: Boolean): String = if (favorite) MaterialSymbols.StarMinus else MaterialSymbols.Star

/** Queue-derived availability mirrors the desktop track context menu. */
internal data class TrackContextQueueAvailability(
    val showPlayNext: Boolean,
    val showAddToQueue: Boolean,
    val addToQueueEnabled: Boolean,
)

internal fun trackContextQueueAvailability(
    trackId: String,
    queue: PlaybackQueueSnapshot,
): TrackContextQueueAvailability =
    TrackContextQueueAvailability(
        showPlayNext = trackId != queue.currentTrackId,
        showAddToQueue = trackId != queue.currentTrackId,
        addToQueueEnabled = trackId != queue.currentTrackId && trackId !in queue.activeTrackIds,
    )

internal fun trackContextArtists(track: LibraryTrack): List<TrackContextArtist> {
    val root = track.metadataObject() ?: return emptyList()
    return (root["artists"] as? JsonArray)
        .orEmpty()
        .mapNotNull { value ->
            val artist = value as? JsonObject ?: return@mapNotNull null
            val id = (artist["id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val name = (artist["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            TrackContextArtist(id, name).takeIf { it.id.isNotBlank() && it.name.isNotBlank() }
        }.distinctBy(TrackContextArtist::id)
}

sealed interface TrackContextBottomSheetRequest {
    data class Info(
        val track: LibraryTrack,
    ) : TrackContextBottomSheetRequest

    data class FindLyrics(
        val track: LibraryTrack,
    ) : TrackContextBottomSheetRequest

    data class Playlist(
        val trackIds: List<String>,
        val addOnly: Boolean = false,
    ) : TrackContextBottomSheetRequest

    data class Artists(
        val artists: List<TrackContextArtist>,
    ) : TrackContextBottomSheetRequest
}

private sealed interface TrackContextSheet {
    data class Root(
        val request: TrackContextBottomSheetRequest,
        val lyricsState: FindLyricsSearchState? =
            (request as? TrackContextBottomSheetRequest.FindLyrics)?.let {
                FindLyricsSearchState(it.track)
            },
    ) : TrackContextSheet

    data class LyricsPreview(
        val track: LibraryTrack,
        val lyric: com.amwolfstein.sistrum.lyrics.LyricsSearchResult,
    ) : TrackContextSheet
}

@Composable
fun TrackContextMenu(
    track: LibraryTrack,
    expanded: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    actions: TrackContextMenuActions = TrackContextMenuActions(),
    hazeState: HazeState? = null,
    playbackQueue: PlaybackQueueSnapshot = PlaybackQueueSnapshot(),
    onRemoveFromQueue: (LibraryTrack) -> Unit = {},
    onPlayNext: (LibraryTrack) -> Unit = {},
    onAddToQueue: (LibraryTrack) -> Unit = {},
    onStartMoodRadio: (LibraryTrack) -> Unit = {},
    onFavoriteChange: (LibraryTrack, Boolean) -> Unit = { _, _ -> },
    onRemoveFromPlaylist: (LibraryTrack) -> Unit = {},
    onGoToAlbum: (LibraryTrack) -> Unit = {},
    onGoToArtist: (TrackContextArtist) -> Unit = {},
    onBottomSheetRequested: ((TrackContextBottomSheetRequest) -> Unit)? = null,
    onCloseFullscreenThen: ((() -> Unit) -> Unit) = { action -> action() },
    onRefreshLyrics: (LibraryTrack) -> Unit = {},
    canRefreshLyrics: Boolean = true,
    playlists: List<LibraryPlaylist> = emptyList(),
    onPlaylistMembershipChange: (playlistId: String, trackIds: List<String>, add: Boolean) -> Unit = { _, _, _ -> },
    onCreatePlaylistRequested: (trackIds: List<String>) -> Unit = {},
    anchor: @Composable () -> Unit,
) {
    val hapticFeedback = LocalHapticFeedback.current
    var detailSheet by remember(track.id) { mutableStateOf<TrackContextBottomSheetRequest?>(null) }
    val artists = remember(track.metadataJson) { trackContextArtists(track) }
    val hasAlbum = track.albumId.isNotBlank() && track.album.isNotBlank()
    val hasArtists = track.artists.isNotBlank() && artists.isNotEmpty()
    val hasNavigationActions = actions.goToAlbum && hasAlbum || actions.goToArtists && hasArtists
    val queueAvailability =
        remember(track.id, playbackQueue) {
            trackContextQueueAvailability(track.id, playbackQueue)
        }
    val showPlayNext = actions.playNext && queueAvailability.showPlayNext
    val showAddToQueue = actions.addToQueue && queueAvailability.showAddToQueue
    val selectionHost = LocalTrackSelectionHost.current
    val selectionList = LocalTrackSelectionList.current
    val showSelect = selectionHost != null && selectionList != null
    val favorite = track.isFavorite()
    val moodRadio = LocalMoodRadioMenuActions.current
    val showMoodRadio = actions.moodRadio || track.id in moodRadio.eligibleTrackIds
    val dismissAll = {
        detailSheet = null
        onDismiss()
    }
    val closeAfter: ((() -> Unit) -> Unit) = { action ->
        action()
        dismissAll()
    }
    val presentAfterFullscreenCloses: ((() -> Unit) -> Unit) = { action ->
        dismissAll()
        onCloseFullscreenThen(action)
    }
    val requestBottomSheet: (TrackContextBottomSheetRequest) -> Unit = { request ->
        if (onBottomSheetRequested == null) {
            presentAfterFullscreenCloses { detailSheet = request }
        } else {
            dismissAll()
            onBottomSheetRequested(request)
        }
    }

    // The anchor must remain in composition while a sheet is open. In a LazyColumn,
    // replacing it with the Dialog would make the row measure to zero and disappear.
    AnchoredPopupMenu(
        expanded = expanded && detailSheet == null,
        onDismissRequest = dismissAll,
        modifier = modifier,
        width = 272.dp,
        offset = DpOffset(x = (-8).dp, y = 8.dp),
        hazeState = hazeState,
        anchor = { SelectableTrackRow(track, anchor) },
    ) {
        val labels =
            TrackContextMenuLabels(
                removeFromQueue = stringResource(R.string.track_context_remove_from_queue),
                playNext = stringResource(R.string.track_context_play_next),
                addToQueue = stringResource(R.string.track_context_add_to_queue),
                trackInfo = stringResource(R.string.track_context_track_info),
                findLyrics = stringResource(R.string.track_context_find_lyrics),
                startMoodRadio = stringResource(R.string.track_context_start_mood_radio),
                removeFromFavorites = stringResource(R.string.track_context_remove_from_favorites),
                addToFavorites = stringResource(R.string.track_context_add_to_favorites),
                addToPlaylist = stringResource(R.string.track_context_add_to_playlist),
                goToAlbum = stringResource(R.string.track_context_go_to_album),
                goToArtist = stringResource(R.string.track_context_go_to_artist),
                goToArtists = stringResource(R.string.track_context_go_to_artists),
                removeFromPlaylist = stringResource(R.string.track_context_remove_from_playlist),
                alreadyInQueue = stringResource(R.string.track_context_already_in_queue),
                select = stringResource(R.string.selection_start),
                refreshLyrics = stringResource(R.string.track_context_refresh_lyrics),
            )
        val callbacks =
            TrackContextMenuCallbacks(
                removeFromQueue = { closeAfter { onRemoveFromQueue(track) } },
                playNext = { closeAfter { onPlayNext(track) } },
                addToQueue = { closeAfter { onAddToQueue(track) } },
                trackInfo = { requestBottomSheet(TrackContextBottomSheetRequest.Info(track)) },
                findLyrics = { requestBottomSheet(TrackContextBottomSheetRequest.FindLyrics(track)) },
                startMoodRadio = {
                    closeAfter { if (actions.moodRadio) onStartMoodRadio(track) else moodRadio.onStart(track.id) }
                },
                toggleFavorite = {
                    closeAfter {
                        if (!favorite) hapticFeedback.performHapticFeedback(HapticFeedbackType.Confirm)
                        onFavoriteChange(track, !favorite)
                    }
                },
                addToPlaylist = { requestBottomSheet(TrackContextBottomSheetRequest.Playlist(listOf(track.id))) },
                goToAlbum = { presentAfterFullscreenCloses { onGoToAlbum(track) } },
                goToArtist = { presentAfterFullscreenCloses { onGoToArtist(artists.single()) } },
                goToArtists = { requestBottomSheet(TrackContextBottomSheetRequest.Artists(artists)) },
                removeFromPlaylist = { closeAfter { onRemoveFromPlaylist(track) } },
                select = {
                    closeAfter {
                        selectionList?.let { list -> selectionHost?.let { it.selection = it.selection.toggle(list.key, track.id) } }
                    }
                },
                refreshLyrics = { closeAfter { onRefreshLyrics(track) } },
            )
        val isCurrentTrack = track.id == playbackQueue.currentTrackId
        ContextActionMenu(
            trackContextMenuEntries(
                actions = actions,
                favorite = favorite,
                showPlayNext = showPlayNext,
                showAddToQueue = showAddToQueue,
                showMoodRadio = showMoodRadio,
                hasNavigationActions = hasNavigationActions,
                hasAlbum = hasAlbum,
                hasArtists = hasArtists,
                artistCount = artists.size,
                labels = labels,
                callbacks = callbacks,
                addToQueueEnabled = queueAvailability.addToQueueEnabled,
                showSelect = showSelect,
                refreshLyricsEnabled = canRefreshLyrics && isCurrentTrack,
            ),
        )
    }
    detailSheet?.let { request ->
        // The anchor can carry parent-data modifiers (for example RowScope.weight
        // in Library Home's recent-track grid). A Dialog must not inherit those
        // constraints, or its sheet can be measured at the top of the window.
        TrackContextBottomSheet(
            request = request,
            onDismiss = dismissAll,
            onArtistSelected = { artist -> presentAfterFullscreenCloses { onGoToArtist(artist) } },
            playlists = playlists,
            onPlaylistMembershipChange = onPlaylistMembershipChange,
            onCreatePlaylistRequested = onCreatePlaylistRequested,
        )
    }
}

@Composable
internal fun TrackContextBottomSheet(
    request: TrackContextBottomSheetRequest,
    onDismiss: () -> Unit,
    onArtistSelected: (TrackContextArtist) -> Unit,
    onSearchLyrics: suspend (
        LibraryTrack,
        String,
        String,
    ) -> List<com.amwolfstein.sistrum.lyrics.LyricsSearchResult> = { _, _, _ -> emptyList() },
    onLyricsSelected: suspend (String, com.amwolfstein.sistrum.lyrics.LyricsSearchResult, Boolean) -> Boolean = { _, _, _ -> false },
    onEditMetadata: ((LibraryTrack) -> Unit)? = null,
    onOpenFile: ((LibraryTrack) -> Unit)? = null,
    onShareFile: ((LibraryTrack) -> Unit)? = null,
    modifier: Modifier = Modifier,
    playlists: List<LibraryPlaylist> = emptyList(),
    onPlaylistMembershipChange: (playlistId: String, trackIds: List<String>, add: Boolean) -> Unit = { _, _, _ -> },
    onCreatePlaylistRequested: (trackIds: List<String>) -> Unit = {},
) {
    val root: TrackContextSheet = remember(request) { TrackContextSheet.Root(request) }
    val stack = rememberSistrumBottomSheetStack(root)
    SistrumBottomSheetStack(
        stack = stack,
        onDismiss = onDismiss,
        modifier = modifier,
        title = { sheet ->
            TrackContextSheetTitle(
                when (sheet) {
                    is TrackContextSheet.Root -> {
                        when (sheet.request) {
                            is TrackContextBottomSheetRequest.Info -> R.string.track_context_track_info_title
                            is TrackContextBottomSheetRequest.FindLyrics -> R.string.track_context_find_lyrics_title
                            is TrackContextBottomSheetRequest.Playlist -> R.string.track_context_playlist_picker_title
                            is TrackContextBottomSheetRequest.Artists -> R.string.track_context_artist_picker_title
                        }
                    }

                    is TrackContextSheet.LyricsPreview -> {
                        R.string.find_lyrics_preview
                    }
                },
            )
        },
        content = { sheet ->
            when (sheet) {
                is TrackContextSheet.Root -> {
                    when (val rootRequest = sheet.request) {
                        is TrackContextBottomSheetRequest.Info -> {
                            TrackInfoContent(
                                track = rootRequest.track,
                                onEditMetadata =
                                    onEditMetadata?.let { callback ->
                                        { callback(rootRequest.track) }
                                    },
                                onOpenFile = onOpenFile?.let { callback -> { callback(rootRequest.track) } },
                                onShareFile = onShareFile?.let { callback -> { callback(rootRequest.track) } },
                            )
                        }

                        is TrackContextBottomSheetRequest.FindLyrics -> {
                            FindLyricsContent(
                                track = rootRequest.track,
                                state = requireNotNull(sheet.lyricsState),
                                onSearch = onSearchLyrics,
                                onPreview = { lyric -> stack.push(TrackContextSheet.LyricsPreview(rootRequest.track, lyric)) },
                            )
                        }

                        is TrackContextBottomSheetRequest.Playlist -> {
                            PlaylistPickerContent(
                                trackIds = rootRequest.trackIds,
                                addOnly = rootRequest.addOnly,
                                playlists = playlists,
                                onPlaylistMembershipChange = onPlaylistMembershipChange,
                                onCreatePlaylistRequested = onCreatePlaylistRequested,
                            )
                        }

                        is TrackContextBottomSheetRequest.Artists -> {
                            ContextActionMenu(
                                rootRequest.artists.map { artist ->
                                    ContextActionMenuEntry.Action(artist.name, MaterialSymbols.Person) { onArtistSelected(artist) }
                                },
                            )
                        }
                    }
                }

                is TrackContextSheet.LyricsPreview -> {
                    FindLyricsPreviewContent(
                        track = sheet.track,
                        lyric = sheet.lyric,
                        onSelected = onLyricsSelected,
                        onDismiss = onDismiss,
                    )
                }
            }
        },
    )
}

@Composable private fun TrackContextSheetTitle(title: Int) =
    Text(stringResource(title), style = MaterialTheme.typography.titleMedium, color = LocalSistrumColors.current.textMain)

@Composable
private fun PlaylistPickerContent(
    trackIds: List<String>,
    addOnly: Boolean,
    playlists: List<LibraryPlaylist>,
    onPlaylistMembershipChange: (playlistId: String, trackIds: List<String>, add: Boolean) -> Unit,
    onCreatePlaylistRequested: (trackIds: List<String>) -> Unit,
) {
    val colors = LocalSistrumColors.current
    val editable = remember(playlists) { playlists.filter(::playlistIsEditable) }
    val singleTrack = trackIds.distinct().singleOrNull()
    var locallyAddedPlaylistIds by remember(trackIds, addOnly) { mutableStateOf<Set<String>>(emptySet()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable { onCreatePlaylistRequested(trackIds) }
                    .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                MaterialSymbol(MaterialSymbols.Add, null, size = 18.dp, tint = colors.primary)
            }
            Text(
                stringResource(R.string.track_context_create_playlist),
                modifier = Modifier.padding(start = 12.dp),
                color = colors.textMain,
            )
        }
        if (editable.isEmpty()) {
            Text(
                stringResource(R.string.track_context_no_editable_playlists),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 16.dp),
                color = colors.textMuted,
            )
        } else {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                items(editable, key = LibraryPlaylist::id) { playlist ->
                    // Genre-scope adds deliberately skip membership inspection. The
                    // mutation/projection layer deduplicates playlist track IDs, so
                    // checking every selected track here only adds query/work cost.
                    val checked =
                        if (addOnly) {
                            playlist.id in locallyAddedPlaylistIds
                        } else if (singleTrack != null) {
                            singleTrack in playlist.trackIds
                        } else {
                            trackIds.isNotEmpty() && trackIds.all { it in playlist.trackIds }
                        }
                    val add = addOnly || !checked
                    val targetIds =
                        when {
                            addOnly -> if (checked) emptyList() else trackIds
                            singleTrack != null -> listOf(singleTrack)
                            add -> trackIds.filter { it !in playlist.trackIds }
                            else -> trackIds
                        }
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .clickable {
                                    if (targetIds.isNotEmpty()) {
                                        if (addOnly) locallyAddedPlaylistIds += playlist.id
                                        onPlaylistMembershipChange(playlist.id, targetIds, add)
                                    }
                                }.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlaylistPickerCheckbox(
                            checked = checked,
                            modifier = Modifier.size(24.dp),
                        )
                        Text(playlist.name, modifier = Modifier.padding(start = 12.dp), color = colors.textMain)
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistPickerCheckbox(
    checked: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSistrumColors.current
    val shape = RoundedCornerShape(9.dp)
    Box(
        modifier =
            modifier
                .clip(shape)
                .background(if (checked) colors.primary else colors.glassElevated)
                .border(1.dp, if (checked) colors.primary else colors.borderGlass, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) MaterialSymbol(MaterialSymbols.Check, null, size = 14.dp, tint = colors.onPrimary)
    }
}

internal fun playlistIsEditable(playlist: LibraryPlaylist): Boolean =
    playlist.id != "favorites" && !playlist.isSmart && !isSmartDocument(playlist.metadataJson)
