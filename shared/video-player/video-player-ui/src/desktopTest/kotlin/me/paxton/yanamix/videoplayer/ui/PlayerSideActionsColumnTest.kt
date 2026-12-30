package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.ui.foundation.i18n.currentLocalizedAppText
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

/**
 * 锁定 / 截图入口改到播放器**右侧中部**后的几何与交互验证：从真实的 [PlayerOverlayContent] 装配路径进入
 * （不是复制出来的模型），在**窗口宽**（1280×720）与**窄**（640×360）两种尺寸下都断言：
 *
 * - 两个入口在容器**右缘**、整列**垂直居中**、锁定在截图**之上**；
 * - 每个入口在语义树里**唯一**，点击各触发**自己的**回调；
 * - 截图入口禁用时**可见但不可点**；
 * - 锁定时两个入口都**不存在**（整棵 overlay 不组合，历史契约不变）；
 * - 渲染真实 PNG 落盘供目视复核。
 *
 * 状态取 [PlayerState.Paused]：Playing 会触发 overlay 自动隐藏计时，控件 3 秒后消失，几何断言会随之抖动。
 */
@OptIn(ExperimentalTestApi::class)
class PlayerSideActionsColumnTest {
    private val lockLabel = currentLocalizedAppText(simplifiedChinese = "锁定页面", english = "Lock page")
    private val screenshotLabel = currentLocalizedAppText(simplifiedChinese = "截图", english = "Screenshot")

    @Test
    fun bothEntriesSitOnTheRightEdgeVerticallyCenteredAtWideAndNarrowSizes() {
        for ((width, height) in listOf(1280 to 720, 640 to 360)) {
            runComposeUiTest {
                setContent { Harness(width = width, height = height, onRequestLock = {}, onScreenshot = {}) }

                val root = onNodeWithTag(HarnessTag).getUnclippedBoundsInRoot()
                val lock = onNodeWithContentDescription(lockLabel).getUnclippedBoundsInRoot()
                val shot = onNodeWithContentDescription(screenshotLabel).getUnclippedBoundsInRoot()

                // 靠右：入口右缘距容器右缘恰为 Column 的 padding(end = spacingL = 16dp)。
                assertEquals(
                    16f,
                    (root.right - lock.right).value,
                    1f,
                    "[$width x $height] the lock entry's right edge must sit at the container's right padding",
                )
                assertEquals(
                    16f,
                    (root.right - shot.right).value,
                    1f,
                    "[$width x $height] the screenshot entry must share the same right edge as the lock entry",
                )
                // 锁定在截图之上，且两者左缘对齐（同一列）。
                assertTrue(
                    lock.bottom.value <= shot.top.value + 1f,
                    "[$width x $height] the lock entry must be above the screenshot entry",
                )
                assertEquals(
                    lock.left.value,
                    shot.left.value,
                    1f,
                    "[$width x $height] both entries must be left-aligned in the same column",
                )
                // 垂直居中：整列中点贴近容器中点。
                val columnCenterY = (lock.top.value + shot.bottom.value) / 2f
                val rootCenterY = (root.top.value + root.bottom.value) / 2f
                assertEquals(
                    rootCenterY,
                    columnCenterY,
                    4f,
                    "[$width x $height] the column must be vertically centered in the player area",
                )
            }
        }
    }

    @Test
    fun eachEntryIsUniqueAndInvokesItsOwnCallback() {
        var lockRequests = 0
        var screenshots = 0
        runComposeUiTest {
            setContent {
                Harness(onRequestLock = { lockRequests++ }, onScreenshot = { screenshots++ })
            }

            onAllNodesWithContentDescription(lockLabel).assertCountEquals(1)
            onAllNodesWithContentDescription(screenshotLabel).assertCountEquals(1)
            onNodeWithContentDescription(lockLabel).performClick()
            onNodeWithContentDescription(screenshotLabel).performClick()
            waitForIdle()
        }

        assertEquals(1, lockRequests, "the right-side lock entry must request the host lock")
        assertEquals(1, screenshots, "the right-side screenshot entry must start the host screenshot action")
    }

    @Test
    fun disabledScreenshotEntryStaysVisibleButInert() {
        var screenshots = 0
        runComposeUiTest {
            setContent { Harness(onScreenshot = { screenshots++ }, screenshotEnabled = false) }

            val node = onNodeWithContentDescription(screenshotLabel)
            node.assertExists()
            node.assertIsNotEnabled()
            node.performClick()
            waitForIdle()
        }

        assertEquals(0, screenshots, "a disabled entry must not start a screenshot action")
    }

    @Test
    fun lockedOverlayShowsNeitherSideEntry() {
        val locked = PlayerPageLockState().apply { lock() }
        runComposeUiTest {
            setContent { Harness(lockState = locked, onRequestLock = {}, onScreenshot = {}) }

            onNodeWithContentDescription(lockLabel).assertDoesNotExist()
            onNodeWithContentDescription(screenshotLabel).assertDoesNotExist()
        }
    }

    /**
     * 真实渲染落盘 PNG 供主代理目视：窗口宽（1280×720）与窄（640×360）各一张。
     *
     * 只断言「确实渲染出了非纯色内容 + PNG 已落盘」，具体位置由上面的几何用例守。
     */
    @Test
    fun rendersProductionOverlayAtWideAndNarrowSizesForVisualReview() {
        for ((width, height) in listOf(1280 to 720, 640 to 360)) {
            runComposeUiTest {
                setContent { Harness(width = width, height = height, onRequestLock = {}, onScreenshot = {}) }
                waitForIdle()

                val image = onNodeWithTag(HarnessTag).captureToImage().toAwtImage()
                val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
                assertTrue(
                    pixels.toSet().size > 1,
                    "[$width x $height] the production overlay render must contain real content",
                )
                val output = File("build/reports/player-side-actions-${width}x$height.png")
                output.parentFile.mkdirs()
                ImageIO.write(image, "png", output)
                assertTrue(
                    output.isFile && output.length() > 0,
                    "[$width x $height] the rendered overlay must be persisted for visual review",
                )
            }
        }
    }

    /**
     * 锁定按钮与解除按钮必须落在**同一矩形**：解除走同一 `PlayerSideActionColumn` 的上槽、下槽用 Spacer
     * 保位，故「窗口宽」（1280×720）与「窄窗」（640×360）下两者 `getUnclippedBoundsInRoot()` 必须完全相等
     * ——这就是用户「解除应是锁定按钮的一体两态、仅移动位置与外观一致」的几何判据（不是近似居中）。
     */
    @Test
    fun lockEntryAndUnlockEntryOccupyTheExactSameRectangle() {
        val unlockLabel = currentLocalizedAppText(simplifiedChinese = "解除锁定", english = "Unlock")
        for ((width, height) in listOf(1280 to 720, 640 to 360)) {
            var lockBounds: DpRect? = null
            runComposeUiTest {
                setContent { Harness(width = width, height = height, onRequestLock = {}, onScreenshot = {}) }
                lockBounds = onNodeWithContentDescription(lockLabel).getUnclippedBoundsInRoot()
            }

            var unlockBounds: DpRect? = null
            runComposeUiTest {
                setContent {
                    Box(Modifier.background(Color.Black).size(width = width.dp, height = height.dp).testTag(HarnessTag)) {
                        PlayerPageLockOverlay(onUnlock = {}, lockState = PlayerPageLockState().apply { lock() })
                    }
                }
                unlockBounds = onNodeWithContentDescription(unlockLabel).getUnclippedBoundsInRoot()
            }

            assertEquals(
                lockBounds,
                unlockBounds,
                "[$width x $height] the unlock button must occupy the exact rectangle of the lock button",
            )
        }
    }

    /**
     * 高亮形状判据（复现用户「高亮被错误呈现为圆形」）：hover 生产入口按钮，比较修前/修后同灰底的像素。
     *
     * 关键在**角区探针**而不是整体 bbox：圆与圆角矩形的 bbox 都是这个方框，只有「离角点约 13% inset 处」能区分
     * ——圆角矩形在那里是高亮的（落在内缩的圆角内），圆在那里是空的（在圆外）。同时断言直角最角点未被高亮
     * （证明是圆角而非方块）、上边中点被高亮（证明高亮铺到边缘）。修前的圆形高亮会让角区探针失败（red）。
     */
    @Test
    fun hoverHighlightIsClippedToTheRoundedRectangleNotACircle() {
        runComposeUiTest {
            setContent {
                // 放大到 2.5× 便于目视高亮形状（断言的角区探针按比例，密度无关）。
                CompositionLocalProvider(LocalDensity provides Density(2.5f)) {
                    Box(
                        modifier = Modifier.size(160.dp).background(Color(0xFF808080)),
                        contentAlignment = Alignment.Center,
                    ) {
                        PlayerSideActionColumn(
                            top = PlayerSideAction(icon = Icons.Filled.Lock, label = lockLabel, onClick = {}),
                            bottom = null,
                        )
                    }
                }
            }
            waitForIdle()
            // 只截按钮节点本身：hover 会弹出 Tooltip（独立 Popup），截根会把 tooltip 一并算进差异区域、
            // 让「变化像素包围盒」失真；按钮节点的矩形里只有高亮本身。
            val baseline = onNodeWithContentDescription(lockLabel).captureToImage().toAwtImage()

            onNodeWithContentDescription(lockLabel).performMouseInput { moveTo(center) }
            mainClock.advanceTimeBy(500)
            waitForIdle()
            val hovered = onNodeWithContentDescription(lockLabel).captureToImage().toAwtImage()

            // 键盘聚焦态：M3 IconButton 的 focus 状态层同样走按钮自身的 shape clip，必须是同一圆角矩形。
            onNodeWithContentDescription(lockLabel).requestFocus()
            mainClock.advanceTimeBy(500)
            waitForIdle()
            val focused = onNodeWithContentDescription(lockLabel).captureToImage().toAwtImage()

            val dir = File("build/reports").apply { mkdirs() }
            ImageIO.write(baseline, "png", File(dir, "side-action-highlight-baseline.png"))
            ImageIO.write(hovered, "png", File(dir, "side-action-highlight-hover.png"))
            ImageIO.write(focused, "png", File(dir, "side-action-highlight-focus.png"))

            assertRoundedRectangleHighlight(baseline, hovered, "hover")
            assertRoundedRectangleHighlight(baseline, focused, "focus")
        }
    }

    private fun assertRoundedRectangleHighlight(baseline: BufferedImage, highlighted: BufferedImage, state: String) {
        val changed = ArrayList<IntArray>()
        for (y in 0 until baseline.height) {
            for (x in 0 until baseline.width) {
                if (baseline.getRGB(x, y) != highlighted.getRGB(x, y)) changed.add(intArrayOf(x, y))
            }
        }
        assertTrue(changed.isNotEmpty(), "$state must render a visible highlight")

        val minX = changed.minOf { it[0] }
        val maxX = changed.maxOf { it[0] }
        val minY = changed.minOf { it[1] }
        val maxY = changed.maxOf { it[1] }
        val w = maxX - minX + 1
        val h = maxY - minY + 1
        fun highlightedAt(x: Int, y: Int) = baseline.getRGB(x, y) != highlighted.getRGB(x, y)

        // 角区探针：圆角矩形内缩圆角内，圆外。
        val inset = 0.13
        assertTrue(
            highlightedAt(minX + (w * inset).toInt(), minY + (h * inset).toInt()),
            "$state highlight must fill the corner region (a rounded rectangle); a circular highlight leaves it empty",
        )
        // 上边中点：圆与圆角矩形都满足，用来说明高亮确实铺到边缘而非缩小成一个点。
        assertTrue(
            highlightedAt(minX + w / 2, minY + 1),
            "$state highlight must reach the top edge",
        )
        // 直角最角点：圆角裁掉，证明是圆角矩形而不是方块。
        assertFalse(
            highlightedAt(minX + 1, minY + 1),
            "the sharp corner must stay unhighlighted ($state highlight has rounded corners)",
        )
    }

    @Composable
    private fun Harness(
        width: Int = 1280,
        height: Int = 720,
        lockState: PlayerPageLockState = PlayerPageLockState(),
        onRequestLock: (() -> Unit)? = null,
        onScreenshot: (() -> Unit)? = null,
        screenshotEnabled: Boolean = true,
    ) {
        Box(Modifier.background(Color.Black).size(width = width.dp, height = height.dp).testTag(HarnessTag)) {
            PlayerOverlayContent(
                state = PlayerState.Paused,
                positionProvider = { PlayerPosition(position = 10.seconds, duration = 100.seconds) },
                buffering = PlayerBufferingState(isBuffering = false),
                tracks = PlayerTracks(),
                selected = SelectedTrackState(),
                sources = emptyList(),
                commandError = null,
                onPlayPause = {},
                onSeek = {},
                onStop = {},
                onExit = {},
                onVideoSelected = {},
                onAudioSelected = {},
                onSubtitleSelected = {},
                onSourceSelected = {},
                onScreenshot = onScreenshot,
                screenshotEnabled = screenshotEnabled,
                pageLock = lockState,
                onRequestLock = onRequestLock,
            )
        }
    }

    private companion object {
        // onRoot() 在本版 desktop Compose 测试里会因鼠标注入残留一个空的旧根而变得有歧义；
        // 故不用 onRoot()，改为显式标记根节点后按 tag 取。
        const val HarnessTag = "side-actions-root"
    }
}
