package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.LightColorScheme
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.foundation.theme.focusRingColor
import me.paxton.yanamix.ui.foundation.theme.focusRingHaloColor

@OptIn(ExperimentalTestApi::class)
class YanamixFocusRingDesktopTest {

    @Test
    fun highlightableCardDrawsFocusRingWithoutChangingLayoutBounds() = runComposeUiTest {
        val requester = FocusRequester()
        setContent {
            YanamixTheme(colorScheme = DarkColorScheme) {
                Box(
                    modifier = Modifier
                        .size(200.dp)
                        .background(DarkColorScheme.background),
                    contentAlignment = Alignment.Center,
                ) {
                    YanamixHighlightableCard(
                        onClick = {},
                        modifier = Modifier
                            .size(120.dp, 80.dp)
                            .focusRequester(requester)
                            .testTag("card"),
                    ) {
                        Text("Card")
                    }
                }
            }
        }

        val cardNode = onNodeWithTag("card", useUnmergedTree = true)
        val boundsBefore = cardNode.getUnclippedBoundsInRoot()
        val unfocusedImage = cardNode.captureToImage().toAwtImage()
        assertEquals(
            0,
            countMatchingPixels(unfocusedImage, DarkColorScheme.focusRingColor),
            "未聚焦卡片不应绘制焦点环",
        )

        runOnIdle { requester.requestFocus() }
        waitForIdle()
        cardNode.assertIsFocused()

        val boundsAfter = cardNode.getUnclippedBoundsInRoot()
        assertEquals(boundsBefore, boundsAfter, "绘制焦点环不得改变卡片布局尺寸")

        val focusedImage = cardNode.captureToImage().toAwtImage()
        assertTrue(
            countMatchingPixels(focusedImage, DarkColorScheme.focusRingColor) > 0,
            "聚焦卡片应绘制主焦点环像素",
        )
        assertTrue(
            countMatchingPixels(focusedImage, DarkColorScheme.focusRingHaloColor) > 0,
            "聚焦卡片应绘制反差 halo 像素",
        )
    }

    @Test
    fun nestedHighlightClaimSuppressesParentCardFocusRing() = runComposeUiTest {
        val nestedRequester = FocusRequester()
        setContent {
            YanamixTheme(colorScheme = DarkColorScheme) {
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
                            .testTag("parentCard"),
                        allowNestedHighlightClaim = true,
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            val nestedInteraction = remember { MutableInteractionSource() }
                            rememberNestedControlScale(nestedInteraction)
                            Box(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .size(32.dp)
                                    .focusRequester(nestedRequester)
                                    .clickable(
                                        interactionSource = nestedInteraction,
                                        indication = null,
                                        onClick = {},
                                    )
                                    .yanamixFocusRing(
                                        focused = true,
                                        shape = CircleShape,
                                    )
                                    .testTag("nestedControl"),
                            )
                        }
                    }
                }
            }
        }

        runOnIdle { nestedRequester.requestFocus() }
        waitForIdle()
        onNodeWithTag("nestedControl", useUnmergedTree = true).assertIsFocused()

        val cardImage = onNodeWithTag("parentCard", useUnmergedTree = true).captureToImage().toAwtImage()
        // 仅检查卡片最外圈 4px 边缘：嵌套控件认领后，父卡片外沿不得出现主焦点环像素。
        val outerEdgeRingPixels = countBorderMatchingPixels(
            image = cardImage,
            target = DarkColorScheme.focusRingColor,
            borderThicknessPx = 4,
        )
        assertEquals(
            0,
            outerEdgeRingPixels,
            "嵌套控件认领焦点时父卡片必须隐藏自身焦点环",
        )
    }

    @Test
    fun clickableSectionHeaderVariantsDrawFocusRingWhenFocused() = runComposeUiTest {
        setContent {
            YanamixTheme(colorScheme = LightColorScheme) {
                Column(
                    modifier = Modifier
                        .size(320.dp, 160.dp)
                        .background(LightColorScheme.background),
                ) {
                    SectionHeader(
                        title = "Movies",
                        titleColor = LightColorScheme.onSurface,
                        onTitleClick = {},
                        showChevron = true,
                    )
                    SectionHeader(
                        title = "Series",
                        titleColor = LightColorScheme.onSurface,
                        onTitleClick = {},
                        showChevron = false,
                    )
                }
            }
        }

        val rootBefore = onRoot().captureToImage().toAwtImage()
        assertEquals(
            0,
            countMatchingPixels(rootBefore, LightColorScheme.focusRingColor),
            "未聚焦 SectionHeader 不应渲染焦点环",
        )

        // 1. 含 chevron 的可点标题行
        val moviesNode = onNodeWithText("Movies")
        moviesNode.requestFocus()
        waitForIdle()
        moviesNode.assertIsFocused()

        val afterChevron = onRoot().captureToImage().toAwtImage()
        assertTrue(
            countMatchingPixels(afterChevron, LightColorScheme.focusRingColor) > 0,
            "聚焦含 chevron 的 SectionHeader 应绘制焦点环",
        )

        // 2. 不含 chevron 的可点标题
        val seriesNode = onNodeWithText("Series")
        seriesNode.requestFocus()
        waitForIdle()
        seriesNode.assertIsFocused()

        val afterPlain = onRoot().captureToImage().toAwtImage()
        assertTrue(
            countMatchingPixels(afterPlain, LightColorScheme.focusRingColor) > 0,
            "聚焦不含 chevron 的 SectionHeader 应绘制焦点环",
        )
    }

    @Test
    fun desktopWindowControlButtonDrawsInsetFocusRingWithoutEdgeClipping() = runComposeUiTest {
        setContent {
            YanamixTheme(colorScheme = DarkColorScheme) {
                Box(
                    modifier = Modifier
                        .size(200.dp, 80.dp)
                        .background(DarkColorScheme.background),
                ) {
                    YanamixDesktopWindowControlsOverlay(
                        isMaximized = false,
                        onMinimize = {},
                        onToggleMaximize = {},
                        onClose = {},
                    )
                }
            }
        }

        // 右上角第 3 个按钮（关闭按钮）紧贴窗口顶边与右边，最易被裁剪。
        val closeButton = onAllNodes(hasClickAction())[2]
        closeButton.requestFocus()
        waitForIdle()
        closeButton.assertIsFocused()

        val closeImage = closeButton.captureToImage().toAwtImage()
        val topStripRing = countRegionMatchingPixels(
            image = closeImage,
            target = DarkColorScheme.focusRingColor,
            xRange = 4 until (closeImage.width - 4),
            yRange = 0 until 4,
        )
        val rightStripRing = countRegionMatchingPixels(
            image = closeImage,
            target = DarkColorScheme.focusRingColor,
            xRange = (closeImage.width - 4) until closeImage.width,
            yRange = 4 until (closeImage.height - 4),
        )
        val bottomStripRing = countRegionMatchingPixels(
            image = closeImage,
            target = DarkColorScheme.focusRingColor,
            xRange = 4 until (closeImage.width - 4),
            yRange = (closeImage.height - 4) until closeImage.height,
        )
        val leftStripRing = countRegionMatchingPixels(
            image = closeImage,
            target = DarkColorScheme.focusRingColor,
            xRange = 0 until 4,
            yRange = 4 until (closeImage.height - 4),
        )
        assertTrue(topStripRing > 0, "窗口控制按钮顶边应完整显示内嵌焦点环，不得被顶边裁剪")
        assertTrue(rightStripRing > 0, "窗口控制按钮右边应完整显示内嵌焦点环，不得被右边裁剪")
        assertTrue(bottomStripRing > 0, "窗口控制按钮底边应完整显示内嵌焦点环")
        assertTrue(leftStripRing > 0, "窗口控制按钮左边应完整显示内嵌焦点环")
    }

    @Test
    fun actionSurfaceDrawsFocusRingForExplicitFocusedParamAndKeyboardFocus() = runComposeUiTest {
        val requester = FocusRequester()
        setContent {
            YanamixTheme(colorScheme = DarkColorScheme) {
                Column(
                    modifier = Modifier
                        .size(240.dp, 180.dp)
                        .background(DarkColorScheme.background)
                        .padding(16.dp),
                ) {
                    YanamixActionSurface(
                        onClick = {},
                        focused = true,
                        modifier = Modifier
                            .size(160.dp, 48.dp)
                            .testTag("explicitFocused"),
                    ) {
                        Text("Focused")
                    }
                    YanamixActionSurface(
                        onClick = {},
                        focused = false,
                        modifier = Modifier
                            .padding(top = 16.dp)
                            .size(160.dp, 48.dp)
                            .focusRequester(requester)
                            .testTag("keyboardFocused"),
                    ) {
                        Text("Keyboard")
                    }
                }
            }
        }

        // 1. focused = true 在无任何交互前即应绘制焦点环
        val explicitImage = onNodeWithTag("explicitFocused", useUnmergedTree = true)
            .captureToImage()
            .toAwtImage()
        assertTrue(
            countMatchingPixels(explicitImage, DarkColorScheme.focusRingColor) > 0,
            "YanamixActionSurface(focused = true) 应在无交互前直接渲染焦点环",
        )

        // 2. focused = false 初始无焦点环，键盘聚焦后渲染焦点环
        val keyboardNode = onNodeWithTag("keyboardFocused", useUnmergedTree = true)
        val beforeImage = keyboardNode.captureToImage().toAwtImage()
        assertEquals(
            0,
            countMatchingPixels(beforeImage, DarkColorScheme.focusRingColor),
            "未聚焦的 YanamixActionSurface 不应绘制焦点环",
        )

        runOnIdle { requester.requestFocus() }
        waitForIdle()
        keyboardNode.assertIsFocused()

        val afterImage = keyboardNode.captureToImage().toAwtImage()
        assertTrue(
            countMatchingPixels(afterImage, DarkColorScheme.focusRingColor) > 0,
            "键盘聚焦后 YanamixActionSurface 应绘制焦点环",
        )
    }

    @Test
    fun focusRingRendersAllShapesCleanlyAcrossDarkAndLightThemes() = runComposeUiTest {
        val screenshotDir = System.getenv("YANAMIX_FOCUS_RING_SCREENSHOT_DIR")
        val schemeState = androidx.compose.runtime.mutableStateOf("dark" to DarkColorScheme)
        setContent {
            val (name, scheme) = schemeState.value
            YanamixTheme(colorScheme = scheme) {
                Column(
                    modifier = Modifier
                        .size(460.dp, 260.dp)
                        .background(scheme.background)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Box(modifier = Modifier.size(428.dp, 36.dp)) {
                        SectionHeader(
                            title = "Movies (${name.uppercase()})",
                            titleColor = scheme.onSurface,
                            onTitleClick = {},
                            showChevron = true,
                        )
                        YanamixDesktopWindowControlsOverlay(
                            isMaximized = false,
                            onMinimize = {},
                            onToggleMaximize = {},
                            onClose = {},
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(120.dp, 140.dp)
                                .background(scheme.surfaceVariant)
                                .yanamixFocusRing(
                                    focused = true,
                                    shape = androidx.compose.material3.MaterialTheme.shapes.medium,
                                    inset = true,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("Card (inset)", color = scheme.onSurface)
                        }
                        YanamixActionSurface(
                            onClick = {},
                            focused = true,
                            modifier = Modifier.size(140.dp, 48.dp),
                        ) {
                            Text("ActionSurface")
                        }
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .yanamixFocusRing(
                                    focused = true,
                                    shape = CircleShape,
                                    inset = false,
                                )
                                .background(Color(0xFF444444), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("O", color = Color.White)
                        }
                        Box(
                            modifier = Modifier
                                .size(48.dp, 32.dp)
                                .background(Color(0xFFC42B1C))
                                .yanamixFocusRing(
                                    focused = true,
                                    shape = RectangleShape,
                                    inset = true,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("X", color = Color.White)
                        }
                    }
                }
            }
        }

        val schemes = listOf("dark" to DarkColorScheme, "light" to LightColorScheme)
        for (entry in schemes) {
            val (name, scheme) = entry
            runOnIdle { schemeState.value = entry }
            waitForIdle()
            val image = onRoot().captureToImage().toAwtImage()
            assertTrue(
                countMatchingPixels(image, scheme.focusRingColor) > 0,
                "$name 主题应渲染主焦点环像素",
            )
            assertTrue(
                countMatchingPixels(image, scheme.focusRingHaloColor) > 0,
                "$name 主题应渲染反差 halo 像素",
            )
            if (!screenshotDir.isNullOrBlank()) {
                val out = File(screenshotDir, "focus-ring-showcase-$name.png")
                out.parentFile?.mkdirs()
                ImageIO.write(image, "png", out)
            }
        }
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

    private fun countRegionMatchingPixels(
        image: BufferedImage,
        target: Color,
        xRange: IntRange,
        yRange: IntRange,
        tolerance: Int = 18,
    ): Int {
        val targetArgb = target.toArgb()
        val tr = (targetArgb shr 16) and 0xFF
        val tg = (targetArgb shr 8) and 0xFF
        val tb = targetArgb and 0xFF
        var matches = 0
        for (y in yRange) {
            if (y !in 0 until image.height) continue
            for (x in xRange) {
                if (x !in 0 until image.width) continue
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
