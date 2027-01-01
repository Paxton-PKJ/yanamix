package me.paxton.yanamix.feature.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.foundation.theme.focusRingColor

@OptIn(ExperimentalTestApi::class)
class DetailsFocusRingDesktopTest {

    @Test
    fun focusingCornerButtonShowsCircularRingAndSuppressesParentCardRing() = runComposeUiTest {
        setContent {
            YanamixTheme(colorScheme = DarkColorScheme) {
                val returnRequester = remember { FocusRequester() }
                Box(
                    modifier = Modifier
                        .size(220.dp)
                        .background(DarkColorScheme.background),
                    contentAlignment = Alignment.Center,
                ) {
                    YanamixHighlightableCard(
                        onClick = {},
                        modifier = Modifier
                            .size(160.dp, 120.dp)
                            .focusRequester(returnRequester)
                            .testTag("seasonCard"),
                        allowNestedHighlightClaim = true,
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            DetailsCardCornerButton(
                                onClick = {},
                                focusReturnRequester = returnRequester,
                                contentDescription = "Favorite Season",
                                icon = Icons.Filled.FavoriteBorder,
                                tint = Color.White,
                                modifier = Modifier.align(Alignment.TopEnd),
                            )
                        }
                    }
                }
            }
        }

        val cornerButton = onNodeWithContentDescription("Favorite Season", useUnmergedTree = true)
        cornerButton.requestFocus()
        waitForIdle()
        cornerButton.assertIsFocused()

        val buttonImage = cornerButton.captureToImage().toAwtImage()
        assertTrue(
            countMatchingPixels(buttonImage, DarkColorScheme.focusRingColor) > 0,
            "聚焦 DetailsCardCornerButton 应渲染圆形焦点环",
        )

        val cardImage = onNodeWithTag("seasonCard", useUnmergedTree = true).captureToImage().toAwtImage()
        val cardOuterRingPixels = countBorderMatchingPixels(
            image = cardImage,
            target = DarkColorScheme.focusRingColor,
            borderThicknessPx = 4,
        )
        assertEquals(
            0,
            cardOuterRingPixels,
            "聚焦角标按钮时父卡片焦点环应被抑制",
        )
    }

    @Test
    fun focusingDetailsGenreLabelDrawsFocusRing() = runComposeUiTest {
        setContent {
            YanamixTheme(colorScheme = DarkColorScheme) {
                Box(
                    modifier = Modifier
                        .size(180.dp, 80.dp)
                        .background(DarkColorScheme.background)
                        .padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    DetailsGenreLabel(
                        name = "Sci-Fi",
                        onClick = {},
                        modifier = Modifier.testTag("genreLabel"),
                    )
                }
            }
        }

        val rootBefore = onRoot().captureToImage().toAwtImage()
        assertEquals(
            0,
            countMatchingPixels(rootBefore, DarkColorScheme.focusRingColor),
            "未聚焦 DetailsGenreLabel 不应渲染焦点环",
        )

        val genreNode = onNodeWithTag("genreLabel", useUnmergedTree = true)
        genreNode.requestFocus()
        waitForIdle()
        genreNode.assertIsFocused()

        val rootAfter = onRoot().captureToImage().toAwtImage()
        assertTrue(
            countMatchingPixels(rootAfter, DarkColorScheme.focusRingColor) > 0,
            "聚焦 DetailsGenreLabel 应渲染焦点环",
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

    private fun countBorderMatchingPixels(
        image: BufferedImage,
        target: Color,
        borderThicknessPx: Int,
        tolerance: Int = 18,
    ): Int {
        val targetArgb = target.toArgb()
        val tr = (targetArgb shr 16) and 0xFF
        val tg = (targetArgb shr 8) and 0xFF
        val tb = targetArgb and 0xFF
        var matches = 0
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val onBorder = x < borderThicknessPx ||
                    x >= image.width - borderThicknessPx ||
                    y < borderThicknessPx ||
                    y >= image.height - borderThicknessPx
                if (!onBorder) continue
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
