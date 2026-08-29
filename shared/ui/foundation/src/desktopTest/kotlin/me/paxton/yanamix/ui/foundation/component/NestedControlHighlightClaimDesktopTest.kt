package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 「内嵌控件独占聚焦」机制的真实指针验证（集卡片收藏 / 已看角标按钮的诉求）。
 *
 * 为什么必须真渲染 + 真移动鼠标：本机制要解决的正是 Compose 的 hover **沿命中路径同时给到父与子**
 * 这一行为——没有 CSS 那种「最内层胜出」语义。纯逻辑单测无法复现「指针在子控件上时父卡片的
 * hover 仍为 true」这个前提，因此也就证伪不了机制是否真的生效。
 *
 * 三条断言分别钉住：
 * 1. 悬停卡片空白处 → 卡片高亮（既有行为不能被破坏）
 * 2. 悬停角标按钮 → 按钮放大且卡片**退回非高亮**（本次诉求）
 * 3. 指针离开按钮回到卡片空白处 → 卡片高亮恢复（认领必须归还，不能粘住）
 *
 * 两处测试写法上的坑（首轮三条全红即由此而来，非机制问题）：
 * - 定位必须 `useUnmergedTree = true`：卡片的 `clickable` 会建立合并语义节点，把子节点的 `testTag`
 *   吸收进去，默认的合并树里查不到按钮自己的 tag。
 * - 落点必须取**明确在内部**的坐标，不能用 `bottomRight` 之类的角点——角点落在边界上不命中，
 *   hover 不会注册。
 */
@OptIn(ExperimentalTestApi::class)
class NestedControlHighlightClaimDesktopTest {
    private val cardSizeDp = 200f
    private val buttonSizeDp = 28f

    /** 记录当前帧的卡片高亮态与按钮缩放，供断言读取。 */
    private class Probe {
        var cardHighlighted = false
        var buttonScale = 1f
    }

    private fun content(probe: Probe): @Composable () -> Unit = {
        YanamixHighlightableCard(
            onClick = {},
            modifier = Modifier.size(cardSizeDp.dp).testTag("card"),
            allowNestedHighlightClaim = true,
        ) {
            probe.cardHighlighted = LocalCardHighlighted.current
            Box(Modifier.size(cardSizeDp.dp)) {
                val interactionSource = remember { MutableInteractionSource() }
                probe.buttonScale = rememberNestedControlScale(interactionSource)
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .size(buttonSizeDp.dp)
                        .hoverable(interactionSource)
                        .testTag("button"),
                )
            }
        }
    }

    /** 卡片内远离左上角按钮的空白点（按钮仅 28dp，(150,150) 稳定落在其外）。 */
    private val cardBlankSpot = Offset(150f, 150f)

    @Test
    fun hoveringCardBodyHighlightsCard() = runComposeUiTest {
        val probe = Probe()
        setContent(content(probe))

        onNodeWithTag("card", useUnmergedTree = true)
            .performMouseInput { moveTo(cardBlankSpot) }
        waitForIdle()

        assertTrue(probe.cardHighlighted, "悬停卡片空白处时卡片应高亮")
    }

    @Test
    fun hoveringNestedButtonScalesButtonAndYieldsCardHighlight() = runComposeUiTest {
        val probe = Probe()
        setContent(content(probe))

        onNodeWithTag("button", useUnmergedTree = true)
            .performMouseInput { moveTo(center) }
        // 缩放走 spring 动画，推进到稳定态再断言。
        waitForIdle()
        mainClock.advanceTimeBy(1_000)
        waitForIdle()

        assertTrue(probe.buttonScale > 1f, "悬停角标按钮时按钮应放大，实际 ${probe.buttonScale}")
        assertEquals(false, probe.cardHighlighted, "角标按钮被悬停时其所属卡片应退回非高亮态")
    }

    @Test
    fun leavingNestedButtonRestoresCardHighlight() = runComposeUiTest {
        val probe = Probe()
        setContent(content(probe))

        onNodeWithTag("button", useUnmergedTree = true)
            .performMouseInput { moveTo(center) }
        waitForIdle()
        assertEquals(false, probe.cardHighlighted, "前提：悬停按钮时卡片应非高亮")

        // 指针移到卡片空白处（仍在卡片内、已离开按钮）：认领应归还，卡片恢复高亮。
        onNodeWithTag("card", useUnmergedTree = true)
            .performMouseInput { moveTo(cardBlankSpot) }
        waitForIdle()
        mainClock.advanceTimeBy(1_000)
        waitForIdle()

        assertTrue(probe.cardHighlighted, "指针离开角标按钮后卡片高亮应恢复，认领不得粘住")
    }
}
