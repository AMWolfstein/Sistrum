package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors
import java.text.NumberFormat
import kotlin.math.abs
import kotlin.math.roundToInt

/** Integer step slider for Library Analysis concurrent workers, styled like the crossfade slider. */
@Composable
internal fun WorkerCountSlider(
    workers: Int,
    maxWorkers: Int,
    contentDescription: String,
    enabled: Boolean,
    onWorkersChanged: (Int) -> Unit,
    onWorkersCommitted: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSistrumColors.current
    val maximum = maxWorkers.coerceAtLeast(1)
    val selected = workers.coerceIn(1, maximum)
    val range = 1f..maximum.toFloat()
    val fraction = if (maximum > 1) (selected - 1f) / (maximum - 1f) else 0f
    val currentSelected by rememberUpdatedState(selected)
    val currentOnWorkersChanged by rememberUpdatedState(onWorkersChanged)
    val currentOnWorkersCommitted by rememberUpdatedState(onWorkersCommitted)
    val locale = LocalConfiguration.current.locales[0]
    val numberFormat = remember(locale) { NumberFormat.getIntegerInstance(locale) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .padding(horizontal = 10.dp)
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag(WorkerCountSliderTrackTag)
                    .semantics {
                        this.contentDescription = contentDescription
                        progressBarRangeInfo = ProgressBarRangeInfo(selected.toFloat(), range, 0)
                        if (!enabled) disabled()
                        if (enabled) {
                            setProgress { requested ->
                                val next = requested.roundToInt().coerceIn(1, maximum)
                                if (next != currentSelected) currentOnWorkersChanged(next)
                                currentOnWorkersCommitted()
                                true
                            }
                        }
                    }.pointerInput(enabled, maximum) {
                        if (!enabled || maximum <= 1) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val width = size.width.toFloat()
                            var gestureValue = currentSelected
                            var changed = false
                            var dragging = false

                            fun selectAt(x: Float) {
                                if (width <= 0f) return
                                val next =
                                    (1f + (maximum - 1f) * (x / width).coerceIn(0f, 1f))
                                        .roundToInt()
                                        .coerceIn(1, maximum)
                                if (next != gestureValue) {
                                    gestureValue = next
                                    changed = true
                                    currentOnWorkersChanged(next)
                                }
                            }
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (change.isConsumed) break
                                    if (!change.pressed) {
                                        if (!dragging) selectAt(change.position.x)
                                        break
                                    }
                                    val dx = abs(change.position.x - down.position.x)
                                    val dy = abs(change.position.y - down.position.y)
                                    if (!dragging && dx > viewConfiguration.touchSlop && dx > dy) {
                                        dragging = true
                                    }
                                    if (dragging) {
                                        change.consume()
                                        selectAt(change.position.x)
                                    }
                                }
                            } finally {
                                if (changed) currentOnWorkersCommitted()
                            }
                        }
                    },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxWidth().height(48.dp)) {
                drawStepSliderTrack(
                    fraction = fraction,
                    tickCount = maximum,
                    trackColor = colors.buttonSecondary,
                    fillColor = if (enabled) colors.primary else colors.textMuted,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = numberFormat.format(1),
                modifier = Modifier.testTag(WorkerCountSliderMinimumTag),
                style = MaterialTheme.typography.labelSmall,
                color = colors.textMuted,
            )
            Text(
                text = numberFormat.format(maximum),
                modifier = Modifier.testTag(WorkerCountSliderMaximumTag),
                style = MaterialTheme.typography.labelSmall,
                color = colors.textMuted,
            )
        }
    }
}

internal const val WorkerCountSliderTrackTag = "analysis.workers"
internal const val WorkerCountSliderMinimumTag = "analysis.workerMinimum"
internal const val WorkerCountSliderMaximumTag = "analysis.workerMaximum"
