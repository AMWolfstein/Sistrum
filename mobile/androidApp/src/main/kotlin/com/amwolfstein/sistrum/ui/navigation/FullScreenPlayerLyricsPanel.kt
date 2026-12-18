package com.amwolfstein.sistrum.ui.navigation

import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.lyrics.LyricsAuxiliaryChoices
import com.amwolfstein.sistrum.lyrics.LyricsAuxiliaryTrackId
import com.amwolfstein.sistrum.lyrics.LyricsAuxiliaryTracks
import com.amwolfstein.sistrum.lyrics.LyricsPlaybackContent
import com.amwolfstein.sistrum.lyrics.LyricsTimeline
import com.amwolfstein.sistrum.lyrics.PrepareLyrics
import com.amwolfstein.sistrum.ui.components.AnchoredPopupMenu
import com.amwolfstein.sistrum.ui.components.ContextActionMenu
import com.amwolfstein.sistrum.ui.components.ContextActionMenuEntry
import com.amwolfstein.sistrum.ui.components.LyricsCreditText
import com.amwolfstein.sistrum.ui.components.MaterialSymbol
import com.amwolfstein.sistrum.ui.components.MaterialSymbols
import com.amwolfstein.sistrum.ui.components.SistrumIconButton
import com.amwolfstein.sistrum.ui.components.SistrumIconButtonVariant
import com.amwolfstein.sistrum.ui.components.sliderFilledTrackColor
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import com.amwolfstein.sistrum.logging.SistrumLog as Log

/** Larger backward moves are real seeks and apply immediately. */
private const val LyricsClockBackwardToleranceMs = 250.0
internal const val LyricsResumeFollowingMs = 3_000L
internal const val LyricsLineSeekHoldNanos = 1_000_000_000L

/** Distance from the panel top to the active row, just below the top edge fade. */
private val LyricsFollowOffset = 40.dp
private val SquareLyricsFollowOffset = 24.dp

/** Edge fades like the macOS fullscreen lyrics mask, so rows dissolve instead of being sliced. */
private val LyricsBottomFade = 96.dp

internal fun Modifier.lyricsEdgeFade(topFade: Dp): Modifier =
    this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val top = (topFade.toPx() / size.height).coerceIn(0f, 0.5f)
            val bottom = (1f - LyricsBottomFade.toPx() / size.height).coerceIn(0.5f, 1f)
            drawRect(
                Brush.verticalGradient(0f to Color.Transparent, top to Color.Black, bottom to Color.Black, 1f to Color.Transparent),
                blendMode = BlendMode.DstIn,
            )
        }

internal enum class LyricsFollowState { Following, Browsing, Resuming }

/** macOS `LyricsFollowState.animatesScroll`. */
internal fun lyricsAnimatesScroll(
    state: LyricsFollowState,
    previous: LyricsTimeline.Row?,
    current: LyricsTimeline.Row,
    visibleRows: Set<LyricsTimeline.Row>,
): Boolean = state == LyricsFollowState.Resuming || (previous != current && (previous ?: current) in visibleRows)

/** Keeps the lyrics clock from stepping back when a sample lands slightly behind the extrapolated time. */
internal class LyricsPresentationClock {
    private var latest: Double? = null

    fun milliseconds(sampled: Double): Double {
        val previous = latest
        if (previous != null && sampled < previous && previous - sampled <= LyricsClockBackwardToleranceMs) return previous
        latest = sampled
        return sampled
    }
}

private sealed interface PreparedLyrics {
    data object Loading : PreparedLyrics

    data object Invalid : PreparedLyrics

    data class Ready(
        val content: LyricsPlaybackContent,
    ) : PreparedLyrics
}

internal fun LyricsTimeline.Row.key(): String =
    when (this) {
        is LyricsTimeline.Row.Group -> "group-$index"
        is LyricsTimeline.Row.Interlude -> "interlude-${gap.nextGroupIndex}"
    }

internal const val CreditRowKey = "credit"

@Composable
internal fun FullScreenPlayerLyricsPanel(
    trackId: String,
    lyric: Lyric?,
    loading: Boolean = false,
    failed: Boolean = false,
    visible: Boolean = true,
    glowEnabled: Boolean = false,
    auxiliaryChoices: LyricsAuxiliaryChoices = LyricsAuxiliaryChoices(),
    onAuxiliaryChoicesChange: (LyricsAuxiliaryChoices) -> Unit = {},
    currentPositionMs: Long,
    isPlaying: Boolean = false,
    pendingSeekPositionMs: Long? = null,
    seekRequestId: Long = 0L,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    useLargeText: Boolean = false,
    compactFollow: Boolean = false,
    textScale: Float = 1f,
    showControlsButton: Boolean = false,
    onShowControls: () -> Unit = {},
    hazeState: HazeState? = null,
) {
    val prepared by produceState<PreparedLyrics>(PreparedLyrics.Loading, lyric) {
        value =
            if (lyric == null || lyric.content.isBlank()) {
                PreparedLyrics.Invalid
            } else {
                withContext(Dispatchers.Default) {
                    try {
                        PreparedLyrics.Ready(PrepareLyrics(lyric))
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        // Never log lyric text, the parse error or its cause.
                        Log.w("SistrumLyrics", "lyrics_parse_failed", error)
                        PreparedLyrics.Invalid
                    }
                }
            }
    }
    val content = (prepared as? PreparedLyrics.Ready)?.content
    var animateLayoutChanges by remember(trackId, visible, loading) { mutableStateOf(false) }
    val auxiliary = (content as? LyricsPlaybackContent.Timed)?.auxiliary?.takeUnless(LyricsAuxiliaryTracks::isEmpty)
    val cornerButtons = (if (auxiliary != null) 1 else 0) + (if (showControlsButton) 1 else 0)
    val typography = MaterialTheme.typography
    val mainStyle =
        if (useLargeText) {
            typography.headlineSmall.copy(fontSize = 28.sp * textScale, lineHeight = 38.sp * textScale, fontWeight = FontWeight.SemiBold)
        } else {
            typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold)
        }
    val styles = LyricTextStyles(mainStyle)
    Box(modifier = modifier.padding(top = 8.dp)) {
        when {
            loading -> {
                LyricsLoadingState(Modifier.fillMaxSize())
            }

            lyric == null || lyric.content.isBlank() -> {
                LyricsMessage(
                    stringResource(if (failed) R.string.player_lyrics_invalid else R.string.player_lyrics_not_available),
                    Modifier.fillMaxSize(),
                )
            }

            prepared == PreparedLyrics.Loading -> {
                LyricsLoadingState(Modifier.fillMaxSize())
            }

            prepared == PreparedLyrics.Invalid -> {
                LyricsMessage(stringResource(R.string.player_lyrics_invalid), Modifier.fillMaxSize().testTag("lyrics_invalid"))
            }

            content is LyricsPlaybackContent.Plain -> {
                PlainLyricsList(
                    content.text,
                    lyric.credit,
                    styles,
                    Modifier.fillMaxSize(),
                )
            }

            content is LyricsPlaybackContent.Timed -> {
                TimedLyricsList(
                    trackId = trackId,
                    timeline = content.timeline,
                    auxiliary = content.auxiliary,
                    credit = lyric.credit,
                    choices = auxiliaryChoices,
                    styles = styles,
                    currentPositionMs = currentPositionMs,
                    isPlaying = isPlaying,
                    pendingSeekPositionMs = pendingSeekPositionMs,
                    seekRequestId = seekRequestId,
                    visible = visible,
                    glowEnabled = glowEnabled,
                    animateLayoutChanges = animateLayoutChanges,
                    preferredFollowOffset = if (compactFollow) SquareLyricsFollowOffset else LyricsFollowOffset,
                    bottomInset =
                        if (cornerButtons >
                            0
                        ) {
                            LyricsCornerButtonSize * cornerButtons + LyricsCornerButtonGap * (cornerButtons - 1) + 24.dp
                        } else {
                            0.dp
                        },
                    onSeek = onSeek,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        // The language picker sits above the show-controls button with a small gap.
        Column(Modifier.align(Alignment.BottomEnd), horizontalAlignment = Alignment.End) {
            if (auxiliary != null) {
                LyricsAuxiliaryMenuButton(auxiliary, auxiliaryChoices, hazeState) {
                    animateLayoutChanges = visible
                    onAuxiliaryChoicesChange(it)
                }
            }
            AnimatedVisibility(
                visible = showControlsButton,
                enter =
                    expandVertically(tween(QueueReorderTransitionDurationMs, easing = FastOutSlowInEasing), expandFrom = Alignment.Top) +
                        fadeIn(tween(QueueReorderControlsFadeDurationMs)),
                exit =
                    shrinkVertically(tween(QueueReorderTransitionDurationMs, easing = FastOutSlowInEasing), shrinkTowards = Alignment.Top) +
                        fadeOut(tween(QueueReorderControlsFadeDurationMs)),
            ) {
                LyricsShowControlsButton(
                    onClick = onShowControls,
                    modifier = Modifier.padding(top = if (auxiliary != null) LyricsCornerButtonGap else 0.dp),
                )
            }
        }
    }
}
