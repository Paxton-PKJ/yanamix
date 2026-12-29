package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * [PlayerOverlayChromeLayout] 的**几何**契约——App.kt 实际消费的那个布局宿主，不是另写的等价组件：
 * 锁定时播放区必须从客户区 (0,0) 起铺满（不留标题栏 / 返回 / 导航让位），解锁时才恢复内容区 padding
 * 与窗口态返回避让。
 *
 * 只测布尔策略守不住这条：`showNavigation=false` 与「padding 真的归零」是两回事，几何必须实测。
 */
@OptIn(ExperimentalTestApi::class)
class PlayerOverlayChromeLayoutTest {
    private val contentPadding = PaddingValues(start = 12.dp, top = 40.dp, end = 16.dp, bottom = 20.dp)
    private val backAvoidanceTop = 24.dp

    @Test
    fun lockedLayoutFillsTheClientAreaWithoutAnyChromeInset() = runComposeUiTest {
        setContent { Harness(locked = true) }

        val bounds = onNodeWithTag(MarkerTag).getUnclippedBoundsInRoot()
        assertDp(0f, bounds.left, "锁定态左边界必须贴客户区")
        assertDp(0f, bounds.top, "锁定态顶部必须无任何让位（标题栏 / 返回 / 导航）")
        assertDp(800f, bounds.right - bounds.left, "锁定态宽度必须铺满客户区")
        assertDp(600f, bounds.bottom - bounds.top, "锁定态高度必须铺满客户区")
    }

    @Test
    fun unlockedWindowedLayoutRestoresPaddingAndBackAvoidance() = runComposeUiTest {
        setContent { Harness(locked = false) }

        val bounds = onNodeWithTag(MarkerTag).getUnclippedBoundsInRoot()
        assertDp(12f, bounds.left, "解锁态恢复内容区 start padding")
        assertDp(40f + 24f, bounds.top, "解锁态恢复内容区 top padding + 返回避让")
        assertDp(800f - 12f - 16f, bounds.right - bounds.left, "解锁态恢复内容区水平 padding")
        assertDp(600f - 40f - 24f - 20f, bounds.bottom - bounds.top, "解锁态恢复内容区垂直 padding + 返回避让")
    }

    @Test
    fun unlockedFullscreenLayoutKeepsPaddingButDropsBackAvoidance() = runComposeUiTest {
        setContent {
            Box(Modifier.size(width = 800.dp, height = 600.dp)) {
                PlayerOverlayChromeLayout(
                    locked = false,
                    fullscreenActive = true,
                    contentPadding = contentPadding,
                    backAvoidanceTop = backAvoidanceTop,
                    pageColor = Color.Black,
                    playerContentPresent = true,
                ) {
                    Box(Modifier.fillMaxSize().testTag(MarkerTag))
                }
            }
        }

        val bounds = onNodeWithTag(MarkerTag).getUnclippedBoundsInRoot()
        assertDp(40f, bounds.top, "全屏态不再叠加返回避让（既有行为不变）")
    }

    @androidx.compose.runtime.Composable
    private fun Harness(locked: Boolean) {
        Box(Modifier.size(width = 800.dp, height = 600.dp)) {
            PlayerOverlayChromeLayout(
                locked = locked,
                fullscreenActive = false,
                contentPadding = contentPadding,
                backAvoidanceTop = backAvoidanceTop,
                pageColor = Color.Black,
                playerContentPresent = true,
            ) {
                Box(Modifier.fillMaxSize().testTag(MarkerTag))
            }
        }
    }

    private fun assertDp(expected: Float, actual: Dp, message: String) {
        assertTrue(abs(expected - actual.value) <= 0.5f, "$message（期望≈$expected dp，实际=${actual.value} dp）")
    }

    private companion object {
        const val MarkerTag = "player-overlay-marker"
    }
}
