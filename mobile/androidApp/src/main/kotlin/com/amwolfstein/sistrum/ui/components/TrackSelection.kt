package com.amwolfstein.sistrum.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.library.model.LibraryPlaylist
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors

/** Which rows of one track list are picked. An empty pick means selection mode is off. */
internal data class TrackSelection(
    val listKey: String = "",
    val ids: Set<String> = emptySet(),
) {
    fun selecting(key: String): Boolean = listKey == key && ids.isNotEmpty()

    fun toggle(
        key: String,
        id: String,
    ): TrackSelection {
        val current = if (listKey == key) ids else emptySet()
        val next = if (id in current) current - id else current + id
        return if (next.isEmpty()) TrackSelection() else TrackSelection(key, next)
    }

    fun leave(key: String): TrackSelection = if (listKey == key) TrackSelection() else this
}

internal val TrackSelectionSaver: Saver<TrackSelection, Any> =
    listSaver(
        save = { listOf(it.listKey) + it.ids },
        restore = { TrackSelection(it.firstOrNull().orEmpty(), it.drop(1).toSet()) },
    )

/**
 * Keeps selection inside the rows that still offer Select. A filter or a
 * deleted row removes its picks; when nothing picked is left the selection
 * closes so row taps and a visible way out are restored.
 */
internal fun reconcileSelection(
    selection: TrackSelection,
    key: String,
    visibleTrackIds: Collection<String>,
): TrackSelection {
    if (selection.listKey != key) return selection
    val remaining = selection.ids.filterTo(linkedSetOf()) { it in visibleTrackIds }
    return when {
        remaining.isEmpty() -> TrackSelection()
        remaining.size == selection.ids.size -> selection
        else -> TrackSelection(key, remaining)
    }
}

/** A list that supports selection. [playlist] is set when the rows are that playlist's members. */
internal data class TrackSelectionList(
    val key: String,
    val tracks: List<LibraryTrack>,
    val playlist: LibraryPlaylist? = null,
) {
    /** The picked tracks in list order, which is the order batch actions use. */
    fun selected(selection: TrackSelection): List<LibraryTrack> =
        if (selection.listKey != key) emptyList() else tracks.filter { it.id in selection.ids }
}

internal class TrackSelectionHost(
    state: MutableState<TrackSelection>,
) {
    var selection by state
    val lists = mutableStateMapOf<String, TrackSelectionList>()
    val activeList: TrackSelectionList? get() = lists[selection.listKey]

    fun clear() {
        selection = TrackSelection()
    }
}

internal val LocalTrackSelectionHost = staticCompositionLocalOf<TrackSelectionHost?> { null }
internal val LocalTrackSelectionList = staticCompositionLocalOf<TrackSelectionList?> { null }

/** Gives the track menus inside [content] a "Select" action; leaving the list ends its selection. */
@Composable
internal fun SelectableTrackList(
    key: String,
    tracks: List<LibraryTrack>,
    playlist: LibraryPlaylist? = null,
    content: @Composable () -> Unit,
) {
    val host = LocalTrackSelectionHost.current
    val list = remember(key, tracks, playlist) { TrackSelectionList(key, tracks, playlist) }
    val visibleIds = remember(tracks) { tracks.mapTo(HashSet()) { it.id } }
    if (host != null) {
        DisposableEffect(host, list) {
            host.lists[key] = list
            onDispose { if (host.lists[key] === list) host.lists.remove(key) }
        }
        DisposableEffect(host, key) {
            onDispose { host.selection = host.selection.leave(key) }
        }
        SideEffect {
            val reconciled = reconcileSelection(host.selection, key, visibleIds)
            if (reconciled != host.selection) host.selection = reconciled
        }
    }
    CompositionLocalProvider(LocalTrackSelectionList provides list, content = content)
}

/** Covers a row while its list is selecting, so a tap picks it instead of playing it. */
@Composable
internal fun SelectableTrackRow(
    track: LibraryTrack,
    row: @Composable () -> Unit,
) {
    val host = LocalTrackSelectionHost.current
    val list = LocalTrackSelectionList.current
    if (host == null || list == null) {
        row()
        return
    }
    val colors = LocalSistrumColors.current
    Box(propagateMinConstraints = true) {
        row()
        if (host.selection.selecting(list.key)) {
            val selected = track.id in host.selection.ids
            Box(
                Modifier
                    .matchParentSize()
                    .background(if (selected) colors.primary.copy(alpha = 0.14f) else androidx.compose.ui.graphics.Color.Transparent)
                    .toggleable(value = selected, role = Role.Checkbox) {
                        host.selection = host.selection.toggle(list.key, track.id)
                    }.semantics { contentDescription = track.title }
                    .testTag("track.selection.row.${track.id}"),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(
                    Modifier
                        .padding(end = 14.dp)
                        .size(24.dp)
                        .background(if (selected) colors.primary else colors.glassElevated, CircleShape)
                        .border(1.dp, if (selected) colors.primary else colors.textMuted, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) MaterialSymbol(MaterialSymbols.Check, null, size = 16.dp, tint = colors.onPrimary)
                }
            }
        }
    }
}
