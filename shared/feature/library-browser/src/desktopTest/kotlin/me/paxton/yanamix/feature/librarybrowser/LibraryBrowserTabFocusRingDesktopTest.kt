package me.paxton.yanamix.feature.librarybrowser

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.foundation.theme.focusRingColor
import me.paxton.yanamix.ui.foundation.theme.focusRingHaloColor

@OptIn(ExperimentalTestApi::class)
class LibraryBrowserTabFocusRingDesktopTest {

    @Test
    fun focusingTabLabelDrawsInsetFocusRingWithoutClipping() = runComposeUiTest {
        setContent {
            YanamixTheme(colorScheme = DarkColorScheme) {
                Box(
                    modifier = Modifier
                        .size(260.dp, 80.dp)
                        .background(DarkColorScheme.background)
                        .padding(8.dp),
                ) {
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                        LibraryBrowserTabLabel(
                            label = "Items",
                            selected = false,
                            onClick = {},
                            modifier = Modifier.testTag("tabItems"),
                        )
                    }
                }
            }
        }

        val tabNode = onNodeWithTag("tabItems", useUnmergedTree = true)
        val beforeImage = tabNode.captureToImage().toAwtImage()
        assertEquals(
            0,
            countMatchingPixels(beforeImage, DarkColorScheme.focusRingColor),
            "未聚焦标签不应绘制焦点环",
        )

        tabNode.requestFocus()
        waitForIdle()
        tabNode.assertIsFocused()

        val afterImage = tabNode.captureToImage().toAwtImage()
        assertTrue(
            countMatchingPixels(afterImage, DarkColorScheme.focusRingColor) > 0,
            "聚焦标签应绘制主焦点环",
        )
        assertTrue(
            countMatchingPixels(afterImage, DarkColorScheme.focusRingHaloColor) > 0,
            "聚焦标签应绘制外层反差 halo",
        )
    }

    private fun countMatchingPixels(image: BufferedImage, target: Color, tolerance: Int = 18): Int {
        val targetArgb = target.toArgb()
        val tr = (targetArgb shr 16) and 0xFF
        val tg = (targetArgb shr 8) and 0xFF
        val tb = targetArgb and 0xFF
        var matches = 0
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val rgb = image.getRGB(x, y)
                val r = (rgb shr 16) and 0xFF
                val g = (rgb shr 8) and 0xFF
                val b = rgb and 0xFF
                if (abs(r - tr) <= tolerance && abs(g - tg) <= tolerance && abs(b - tb) <= tolerance) {
                    matches++
                }
            }
        }
        return matches
    }
}
