package com.amwolfstein.sistrum.ui.navigation

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

internal const val VinylArtworkTestTag = "vinyl_artwork"
private const val VinylPlayingSpeed = 360f / 12f
private const val VinylAcceleration = VinylPlayingSpeed * 1.5f
private const val VinylDeceleration = VinylPlayingSpeed / 1.5f

/** Desktop `VinylRotation`: one turn every 12 s, with a short spin-up and a longer spin-down. */
internal data class VinylRotation(
    val angle: Float = 0f,
    val speed: Float = 0f,
) {
    fun advance(
        seconds: Float,
        playing: Boolean,
    ): VinylRotation {
        val target = if (playing) VinylPlayingSpeed else 0f
        val acceleration = if (playing) VinylAcceleration else -VinylDeceleration
        val ramp = minOf(seconds, kotlin.math.abs((target - speed) / acceleration))
        val turned = angle + speed * ramp + acceleration * ramp * ramp / 2f + target * (seconds - ramp)
        return VinylRotation(turned % 360f, (speed + acceleration * ramp).coerceIn(0f, VinylPlayingSpeed))
    }
}

/** Clockwise degrees of the tonearm: parked while not playing, tracking inward with progress. */
internal fun vinylArmDegrees(
    playing: Boolean,
    progress: Float,
): Float = if (playing) 2f + 20f * progress.coerceIn(0f, 1f) else -9f

/** A record with the cover as its label. [label] draws the cover (or placeholder) and spins with the disc. */
@Composable
internal fun VinylArtwork(
    playing: Boolean,
    progress: Float,
    modifier: Modifier = Modifier,
    label: @Composable BoxScope.() -> Unit,
) {
    val rotation = remember { mutableFloatStateOf(0f) }
    val speed = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(playing) {
        // The system "remove animations" setting keeps the record still.
        if (coroutineContext[MotionDurationScale]?.scaleFactor == 0f) {
            rotation.floatValue = 0f
            speed.floatValue = 0f
            return@LaunchedEffect
        }
        var last = withFrameNanos { it }
        while (playing || speed.floatValue > 0f) {
            val now = withFrameNanos { it }
            val next = VinylRotation(rotation.floatValue, speed.floatValue).advance((now - last) / 1e9f, playing)
            rotation.floatValue = next.angle
            speed.floatValue = next.speed
            last = now
        }
    }
    val arm by animateFloatAsState(
        targetValue = vinylArmDegrees(playing, progress),
        animationSpec = tween(if (playing) 250 else 700, easing = FastOutSlowInEasing),
        label = "vinyl-tonearm",
    )
    BoxWithConstraints(modifier.testTag(VinylArtworkTestTag), contentAlignment = Alignment.Center) {
        val diameter = minOf(maxWidth, maxHeight)
        Box(Modifier.size(diameter), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(diameter)) {
                drawCircle(Brush.sweepGradient(listOf(Color.Black, Color(0xFF383838), Color.Black, Color(0xFF2E2E2E), Color.Black)))
                for (ring in 1..10) {
                    drawCircle(
                        Color.White.copy(alpha = 0.09f),
                        radius = size.minDimension / 2f - size.minDimension * ring * 0.0153f,
                        style = Stroke(0.7.dp.toPx()),
                    )
                }
            }
            Box(
                Modifier.size(diameter * 0.66f).graphicsLayer { rotationZ = rotation.floatValue }.clip(CircleShape),
                contentAlignment = Alignment.Center,
                content = label,
            )
            VinylTonearm(
                Modifier
                    .align(Alignment.TopStart)
                    .offset(x = diameter * 0.88f)
                    .size(diameter * 0.16f, diameter * 0.55f)
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(0.5f, 0.2f)
                        rotationZ = arm
                    },
            )
        }
    }
}

/** Desktop's 16 by 55 tonearm drawing: counterweight, bearing, tube and headshell. */
@Composable
private fun VinylTonearm(modifier: Modifier) {
    Canvas(modifier) {
        scale(size.width / 16f, size.height / 55f, pivot = Offset.Zero) {
            val metal =
                Brush.linearGradient(
                    listOf(Color(0xFF474747), Color(0xFFD6D6D6), Color(0xFF6B6B6B)),
                    start = Offset(5f, 10f),
                    end = Offset(11f, 10f),
                )
            val tube =
                Path().apply {
                    moveTo(8f, 3f)
                    lineTo(8f, 36f)
                    quadraticTo(8f, 39f, 10.5f, 41f)
                    quadraticTo(12.5f, 43f, 11f, 46f)
                }
            drawPath(tube, Color(0xFF424242), style = Stroke(1.25f, cap = StrokeCap.Round))
            drawPath(tube, Color(0xFFD1D1D1), style = Stroke(0.52f))
            drawRoundRect(metal, Offset(5.8f, 1f), Size(4.4f, 6f), CornerRadius(0.65f))
            drawCircle(metal, radius = 3.2f, center = Offset(8f, 11f))
            drawCircle(Color(0xFF2B2B2B), radius = 1.8f, center = Offset(8f, 11f))
            rotate(18f, pivot = Offset(11.2f, 45f)) {
                drawRoundRect(Color(0xFF333333), Offset(9.9f, 45f), Size(2.6f, 6.3f), CornerRadius(0.55f))
                drawRoundRect(Color(0xFF858585), Offset(9.9f, 45f), Size(2.6f, 6.3f), CornerRadius(0.55f), style = Stroke(0.22f))
                drawLine(Color(0xFFC7C7C7), Offset(12.2f, 47f), Offset(14.6f, 46.3f), strokeWidth = 0.48f)
            }
        }
    }
}
