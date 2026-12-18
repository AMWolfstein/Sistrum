package com.amwolfstein.sistrum.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE, qualifiers = "w360dp-h800dp")
class LufsTargetSliderTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun markLabelsDoNotOverlapOnPhoneWidths() {
        var width by mutableStateOf(240.dp)
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Light) {
                Box(Modifier.width(width).testTag("normalization.slider")) {
                    LufsTargetSlider(
                        targetLufs = -14f,
                        enabled = true,
                        onTargetChanged = {},
                    )
                }
            }
        }

        for (testWidth: Dp in listOf(240.dp, 280.dp, 320.dp)) {
            compose.runOnIdle { width = testWidth }
            compose.waitForIdle()
            val container = compose.onNodeWithTag("normalization.slider").fetchSemanticsNode().boundsInRoot
            val track = compose.onNodeWithTag("normalization.target").fetchSemanticsNode().boundsInRoot
            val labels =
                LufsTargetMarks.map { (value, _) ->
                    compose
                        .onNodeWithTag("normalization.mark.${value.toInt()}", useUnmergedTree = true)
                        .fetchSemanticsNode()
                        .boundsInRoot
                }

            labels.forEach { bounds ->
                assertTrue("Mark label starts outside the slider at $testWidth: $bounds", bounds.left >= container.left)
                assertTrue("Mark label ends outside the slider at $testWidth: $bounds", bounds.right <= container.right)
                assertTrue("Mark label must sit below the slider track at $testWidth", bounds.top >= track.bottom)
            }
            for (first in labels.indices) {
                for (second in first + 1 until labels.size) {
                    val a = labels[first]
                    val b = labels[second]
                    val overlaps = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom
                    assertFalse("Mark labels $first and $second overlap at $testWidth: $a vs $b", overlaps)
                }
            }
        }
    }
}
