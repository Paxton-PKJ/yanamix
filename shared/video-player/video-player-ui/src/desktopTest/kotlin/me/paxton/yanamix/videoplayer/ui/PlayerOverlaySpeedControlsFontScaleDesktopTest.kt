package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed

@OptIn(ExperimentalTestApi::class)
class PlayerOverlaySpeedControlsFontScaleDesktopTest {

    @Test
    fun playerSpeedColumnPreservesBaselineGeometryAt1xFontScale() = runComposeUiTest {
        setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.0f)) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Box(
                        modifier = Modifier
                            .size(width = 300.dp, height = 320.dp)
                            .background(Color.Black)
                            .padding(16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        PlayerSpeedColumn(
                            currentSpeed = PlaybackSpeed(4.0f),
                            expanded = true,
                            onExpandedChange = {},
                            onSpeedSelected = {},
                            onTransitioningChange = {},
                            strings = playerOverlayStrings(),
                            contentColor = Color.White,
                            alpha = 1f,
                        )
                    }
                }
            }
        }
        waitForIdle()

        val capsule = onNodeWithTag(PlaybackSpeedCapsuleTestTag).getUnclippedBoundsInRoot()
        val highlight = onNodeWithTag(PlaybackSpeedHighlightTestTag).getUnclippedBoundsInRoot()
        assertEquals(PlaybackSpeedControlWidth, capsule.right - capsule.left)
        assertEquals(PlaybackSpeedTickHeight * 5, capsule.bottom - capsule.top)
        assertEquals(PlaybackSpeedTickHeight, highlight.bottom - highlight.top)
    }

    @Test
    fun playerSpeedColumnAndWheelScaleWithoutClipping400xAt2xFontScale() = runComposeUiTest {
        setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Box(
                        modifier = Modifier
                            .size(width = 360.dp, height = 520.dp)
                            .background(Color.Black)
                            .padding(16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        PlayerSpeedColumn(
                            currentSpeed = PlaybackSpeed(4.0f),
                            expanded = true,
                            onExpandedChange = {},
                            onSpeedSelected = {},
                            onTransitioningChange = {},
                            strings = playerOverlayStrings(),
                            contentColor = Color.White,
                            alpha = 1f,
                        )
                    }
                }
            }
        }
        waitForIdle()

        val capsule = onNodeWithTag(PlaybackSpeedCapsuleTestTag).getUnclippedBoundsInRoot()
        val highlight = onNodeWithTag(PlaybackSpeedHighlightTestTag).getUnclippedBoundsInRoot()
        val label4x = onNodeWithText("4.00×", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        assertEquals(PlaybackSpeedControlWidth * 2f, capsule.right - capsule.left)
        assertEquals(PlaybackSpeedTickHeight * 2f, highlight.bottom - highlight.top)
        assertEquals(PlaybackSpeedTickHeight * 2f * 5, capsule.bottom - capsule.top)
        assertTrue(
            label4x.left >= capsule.left && label4x.right <= capsule.right,
            "4.00× label must fit horizontally inside scaled capsule: capsule=$capsule label=$label4x",
        )
        assertTrue(
            label4x.top >= highlight.top && label4x.bottom <= highlight.bottom,
            "4.00× label must fit vertically inside scaled center highlight bar: highlight=$highlight label=$label4x",
        )
        val highlightCenterY = (highlight.top.value + highlight.bottom.value) / 2f
        val labelCenterY = (label4x.top.value + label4x.bottom.value) / 2f
        assertTrue(
            abs(highlightCenterY - labelCenterY) <= 2f,
            "4.00× label must stay centered in highlight bar: highlightCenterY=$highlightCenterY labelCenterY=$labelCenterY",
        )

        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR")
        if (dir != null) {
            val image = onRoot().captureToImage().toAwtImage()
            val output = File(dir, "player-speed-wheel-font-scale-2x.png")
            output.parentFile?.mkdirs()
            assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
        }
    }
}
