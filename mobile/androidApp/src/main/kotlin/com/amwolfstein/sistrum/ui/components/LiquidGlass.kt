package com.amwolfstein.sistrum.ui.components

import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.ui.theme.SistrumColors
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur

/** The shared backdrop treatment for the persistent navigation and page header. */
fun Modifier.liquidGlassBackground(
    hazeState: HazeState?,
    colors: SistrumColors,
    hazeBlurRadius: Dp = 16.dp,
    glassTint: Color? = null,
): Modifier =
    if (hazeState == null) {
        background(colors.glassOpaque)
    } else {
        hazeBlur(
            input = HazeInput.Sources(hazeState),
            style =
                HazeBlurStyle {
                    blurRadius(hazeBlurRadius)
                    colorEffects(listOf(HazeColorEffect.tint(glassTint ?: colors.glass)))
                },
            // Downsampling makes small glass surfaces look pixelated after upscaling.
            performanceMode = HazePerformanceMode.Quality,
        ).background(glassTint ?: colors.glass)
    }
