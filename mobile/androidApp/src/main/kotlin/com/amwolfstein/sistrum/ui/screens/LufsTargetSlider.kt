package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors
import kotlin.math.roundToInt

/** Desktop `PlaybackNormalizationSection` slider range and marks. */
internal val LufsTargetRange = -24f..-6f

internal val LufsTargetMarks =
    listOf(
        -20f to R.string.normalization_mark_quiet,
        -14f to R.string.normalization_mark_balanced,
        -10f to R.string.normalization_mark_loud,
        -8f to R.string.normalization_mark_very_loud,
    )

/** Desktop displays `min(-6, max(-24, target))`. */
internal fun lufsSliderValue(target: Float): Float = minOf(-6f, maxOf(-24f, target))

/** Theme-aware one-dB slider for the desktop target LUFS range -24...-6 with its marks. */
@Composable
internal fun LufsTargetSlider(
    targetLufs: Float,
    enabled: Boolean,
    onTargetChanged: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSistrumColors.current
    val range = LufsTargetRange
    val value = lufsSliderValue(targetLufs)
    val label = stringResource(R.string.normalization_target_lufs)
    // pointerInput outlives recomposition. Keep the newest edit callback so a
    // second gesture cannot replay a lambda captured before another control
    // changed the stored settings.
    val currentOnTargetChanged by rememberUpdatedState(onTargetChanged)

    fun updateAt(
        x: Float,
        width: Float,
    ) {
        if (enabled &&
            width > 0f
        ) {
            currentOnTargetChanged(
                (range.start + (range.endInclusive - range.start) * (x / width).coerceIn(0f, 1f)).roundToInt().toFloat(),
            )
        }
    }
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("-24", modifier = Modifier.padding(top = 16.dp), style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("normalization.target")
                        .semantics {
                            contentDescription = label
                            progressBarRangeInfo = ProgressBarRangeInfo(value, range, 17)
                            if (enabled) {
                                setProgress { requested ->
                                    currentOnTargetChanged(requested.roundToInt().toFloat().coerceIn(range.start, range.endInclusive))
                                    true
                                }
                            } else {
                                disabled()
                            }
                        }.pointerInput(enabled) {
                            if (!enabled) return@pointerInput
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                updateAt(down.position.x, size.width.toFloat())
                                horizontalDrag(down.id) { change ->
                                    change.consume()
                                    updateAt(change.position.x, size.width.toFloat())
                                }
                            }
                        },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxWidth().height(48.dp)) {
                    val fraction = (value - range.start) / (range.endInclusive - range.start)
                    val height = 6.dp.toPx()
                    val centerY = 24.dp.toPx()
                    val radius = height / 2f
                    val active = if (enabled) colors.primary else colors.textMuted
                    drawRoundRect(
                        colors.buttonSecondary,
                        Offset(0f, centerY - radius),
                        Size(size.width, height),
                        CornerRadius(radius, radius),
                    )
                    val thumbX = size.width * fraction
                    drawRoundRect(active, Offset(0f, centerY - radius), Size(thumbX, height), CornerRadius(radius, radius))
                    drawCircle(active, radius = 10.dp.toPx(), center = Offset(thumbX, centerY))
                }
            }
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Canvas(Modifier.fillMaxWidth().height(6.dp).clearAndSetSemantics {}) {
                    LufsTargetMarks.forEach { (mark, _) ->
                        val fraction = (mark - range.start) / (range.endInclusive - range.start)
                        val center = 9.dp.toPx() + (size.width - 18.dp.toPx()) * fraction
                        drawLine(
                            color = colors.textMain.copy(alpha = 0.2f),
                            start = Offset(center, 0f),
                            end = Offset(center, size.height),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }
                }
                // The four mark names cannot sit on their slider positions on a
                // narrow phone screen without overlapping, so they wrap below
                // the aligned tick marks while keeping the slider's reading order.
                FlowRow(
                    modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
                    maxItemsInEachRow = 2,
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    LufsTargetMarks.forEach { (markValue, mark) ->
                        Text(
                            text = stringResource(mark),
                            modifier = Modifier.testTag("normalization.mark.${markValue.toInt()}"),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
        Text("-6", modifier = Modifier.padding(top = 16.dp), style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
    }
}
