package com.amwolfstein.sistrum.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.InspectableValue
import com.amwolfstein.sistrum.ui.theme.SistrumColors
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import org.junit.Assert.assertEquals
import org.junit.Test

class LiquidGlassTest {
    @Test
    fun backdropSamplesTheProvidedHazeSource() {
        val colors =
            SistrumColors(
                background = Color.Unspecified,
                playerBackdrop = Color.Unspecified,
                card = Color.Unspecified,
                glass = Color.White.copy(alpha = 0.4f),
                glassOpaque = Color.White,
                glassElevated = Color.Unspecified,
                sliderInactive = Color.Unspecified,
                buttonSecondary = Color.Unspecified,
                textFieldClear = Color.Unspecified,
                borderGlass = Color.Unspecified,
                textMain = Color.Unspecified,
                textMuted = Color.Unspecified,
                primary = Color.Unspecified,
                onPrimary = Color.Unspecified,
                foregroundSubtle = Color.Unspecified,
                success = Color.Unspecified,
                navigationActive = Color.Unspecified,
            )
        val hazeState = HazeState()
        val inputs =
            Modifier
                .liquidGlassBackground(hazeState, colors)
                .foldIn(emptyList<HazeInput>()) { inputs, element ->
                    val input =
                        (element as? InspectableValue)
                            ?.inspectableElements
                            ?.firstOrNull { it.name == "input" }
                            ?.value as? HazeInput
                    if (input == null) inputs else inputs + input
                }
        assertEquals(HazeInput.Sources(hazeState), inputs.single())
    }
}
