package com.amwolfstein.sistrum.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors

/** One header cell of a horizontally scrolling table. [label] is also its accessible name. */
internal data class TableHeaderColumn<K>(
    val key: K,
    val id: String,
    val label: String,
    val width: Float,
    val sortable: Boolean,
    val movable: Boolean = false,
    val resizable: Boolean = true,
    val minWidth: Float = 48f,
    /** The widest a drag preview may get. */
    val maxWidth: Float = Float.MAX_VALUE,
)

private const val ResizeStep = 24f

/**
 * Sort by tapping a title, resize by dragging its right edge, reorder by
 * long-pressing a title and dragging it over another one. Each gesture also
 * exists as an accessibility action.
 */
@Composable
internal fun <K> ColumnTableHeader(
    columns: List<TableHeaderColumn<K>>,
    scrollState: ScrollState,
    sorted: K?,
    descending: Boolean,
    onSort: (K) -> Unit,
    onResize: (K, Float) -> Unit,
    onMove: (K, K) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val colors = LocalSistrumColors.current
    val density = LocalDensity.current.density
    val current by rememberUpdatedState(columns)
    val latestResize by rememberUpdatedState(onResize)
    // Only a change on screen is saved: a wider saved width may be shown capped.
    val resizeTo = { column: TableHeaderColumn<K>, width: Float ->
        val shown = width.coerceIn(column.minWidth, column.maxWidth)
        if (shown != column.width) latestResize(column.key, shown)
    }
    val moveLeft = stringResource(R.string.track_table_move_left)
    val moveRight = stringResource(R.string.track_table_move_right)
    val widen = stringResource(R.string.track_table_widen)
    val narrow = stringResource(R.string.track_table_narrow)
    val ascendingState = stringResource(R.string.sort_order_asc)
    val descendingState = stringResource(R.string.sort_order_desc)
    Row(modifier.horizontalScroll(scrollState).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        columns.forEachIndexed { index, column ->
            val movableLeft = columns.getOrNull(index - 1)?.takeIf { column.movable && it.movable }
            val movableRight = columns.getOrNull(index + 1)?.takeIf { column.movable && it.movable }
            var dragged by remember { mutableFloatStateOf(0f) }
            var resizing by remember { mutableStateOf<Float?>(null) }
            val latest by rememberUpdatedState(column)
            Box(
                Modifier
                    .width((resizing ?: column.width).dp)
                    .fillMaxHeight()
                    .testTag("column-header-${column.id}")
                    .semantics(mergeDescendants = true) {
                        if (sorted == column.key) stateDescription = if (descending) descendingState else ascendingState
                        customActions =
                            buildList {
                                movableLeft?.let {
                                    add(
                                        CustomAccessibilityAction(moveLeft) {
                                            onMove(column.key, it.key)
                                            true
                                        },
                                    )
                                }
                                movableRight?.let {
                                    add(
                                        CustomAccessibilityAction(moveRight) {
                                            onMove(column.key, it.key)
                                            true
                                        },
                                    )
                                }
                                if (column.resizable) {
                                    add(
                                        CustomAccessibilityAction(widen) {
                                            resizeTo(column, column.width + ResizeStep)
                                            true
                                        },
                                    )
                                    add(
                                        CustomAccessibilityAction(narrow) {
                                            resizeTo(column, column.width - ResizeStep)
                                            true
                                        },
                                    )
                                }
                            }
                    }.then(if (column.sortable) Modifier.clickable { onSort(column.key) } else Modifier)
                    .then(
                        if (!column.movable) {
                            Modifier
                        } else {
                            Modifier.pointerInput(column.key) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { dragged = it.x },
                                    onDrag = { change, amount ->
                                        change.consume()
                                        dragged += amount.x
                                    },
                                    onDragEnd = {
                                        // Positions are relative to this cell's left edge.
                                        val all = current
                                        val from = all.indexOfFirst { it.key == latest.key }
                                        if (from >= 0) {
                                            val x = all.take(from).sumOf { it.width.toDouble() } + dragged / density
                                            var end = 0.0
                                            val target =
                                                all.firstOrNull {
                                                    end += it.width
                                                    x < end
                                                } ?: all.last()
                                            if (target.movable && target.key != latest.key) onMove(latest.key, target.key)
                                        }
                                    },
                                )
                            }
                        },
                    ),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = if (sorted == column.key) "${column.label} ${if (descending) "↓" else "↑"}" else column.label,
                    modifier = Modifier.padding(start = 12.dp, end = 16.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (sorted == column.key) colors.textMain else colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (column.resizable) {
                    Box(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .size(width = 16.dp, height = 48.dp)
                            .testTag("column-resize-${column.id}")
                            .pointerInput(column.key) {
                                var width = 0f
                                detectHorizontalDragGestures(
                                    onDragStart = { width = latest.width },
                                    onDragEnd = {
                                        // The preview ends with the drag: an unchanged saved width
                                        // must not leave the header out of line with its rows.
                                        resizing?.let { resizeTo(latest, it) }
                                        resizing = null
                                    },
                                    onDragCancel = { resizing = null },
                                ) { change, amount ->
                                    change.consume()
                                    width += amount / density
                                    resizing = width.coerceIn(latest.minWidth, latest.maxWidth)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(width = 1.dp, height = 20.dp).background(colors.borderGlass))
                    }
                }
            }
        }
    }
}
