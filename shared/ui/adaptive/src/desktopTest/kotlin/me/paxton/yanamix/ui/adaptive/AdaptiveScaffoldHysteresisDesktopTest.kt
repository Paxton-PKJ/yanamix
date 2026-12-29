package me.paxton.yanamix.ui.adaptive

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * [AdaptiveScaffold] 的形态判定在断点附近有迟滞（docs/architecture/adaptive-ui.md §3、§9 验收项）。
 *
 * 修复前每次测量都按同一阈值重新计算：宽度在 600dp 两侧来回时，导航形态随之在竖屏 / 横屏之间
 * 每次都切换，下面第一条用例会记录到多次往返。
 */
class AdaptiveScaffoldHysteresisDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var width by mutableStateOf(0.dp)

    private fun observe(): MutableList<OrientationUi> {
        val seen = mutableListOf<OrientationUi>()
        composeRule.setContent {
            Box(Modifier.width(width).height(400.dp)) {
                AdaptiveScaffold {
                    val orientation = LocalOrientationUi.current
                    if (seen.lastOrNull() != orientation) seen += orientation
                }
            }
        }
        composeRule.waitForIdle()
        return seen
    }

    private fun resize(to: Dp) {
        width = to
        composeRule.waitForIdle()
    }

    @Test
    fun wobblingAroundTheBreakpointDoesNotFlipNavigationPosture() {
        width = 610.dp
        val seen = observe()
        repeat(3) {
            resize(590.dp)
            resize(610.dp)
        }

        assertEquals(listOf(OrientationUi.LandscapeUi), seen, "进入横屏后在 600dp 附近来回不应切回竖屏")
    }

    @Test
    fun narrowingPastTheHysteresisBandLeavesAndWideningAtTheThresholdEnters() {
        width = 610.dp
        val seen = observe()

        resize(553.dp)
        assertEquals(listOf(OrientationUi.LandscapeUi), seen, "仍在 48dp 迟滞区内")

        resize(551.dp)
        assertEquals(listOf(OrientationUi.LandscapeUi, OrientationUi.PortraitUi), seen, "低于 552dp 应退出横屏")

        resize(599.dp)
        assertEquals(2, seen.size, "从竖屏变宽未到 600dp 不应进入横屏")

        resize(600.dp)
        assertEquals(
            listOf(OrientationUi.LandscapeUi, OrientationUi.PortraitUi, OrientationUi.LandscapeUi),
            seen,
            "进入阈值仍是 600dp（桌面「进播放器先放宽到 600dp」依赖它）",
        )
    }
}
