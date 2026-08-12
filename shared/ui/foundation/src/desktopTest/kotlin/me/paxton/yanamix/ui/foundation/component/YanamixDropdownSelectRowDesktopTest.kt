package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * [YanamixDropdownSelectRow] 的折叠 / 展开 / 选择闭环。
 *
 * 为什么值得测：折叠形态下**未展开时其余档位不在组合树里**，这既是它的价值（一行装下 N 档），
 * 也是它的风险——若菜单锚定或 expanded 状态写错，行会变成"点了没反应"的死行，而截图与
 * 布局断言都看不出来（行本身照常渲染）。故断言按「点击前档位不可见 → 点击后可见 → 选中回调
 * 带回正确档位 → 菜单收起」的完整闭环走。
 */
class YanamixDropdownSelectRowDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val options = listOf("64 MB", "128 MB", "256 MB")

    @Test
    fun collapsedRowShowsOnlyTheCurrentValueUntilClicked() {
        setContent()

        // 折叠态：当前值随行显示，其余档位尚未进入组合树。
        composeRule.onNodeWithText("64 MB").assertIsDisplayed()
        assertEquals(0, nodeCount("256 MB"))

        composeRule.onNodeWithText("缓冲大小").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("256 MB").assertIsDisplayed()
    }

    @Test
    fun pickingAnOptionReportsItAndClosesTheMenu() {
        var selected: String? = null
        setContent(onSelected = { selected = it })

        composeRule.onNodeWithText("缓冲大小").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("256 MB").performClick()
        composeRule.waitForIdle()

        assertEquals("256 MB", selected)
        // 菜单收起：选中的 256 MB 现在只作为行右侧当前值出现一次，不再有菜单项那一份。
        assertEquals(1, nodeCount("256 MB"))
    }

    @Test
    fun optionSummaryMarksTheDefaultChoice() {
        setContent()

        composeRule.onNodeWithText("缓冲大小").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("默认").assertIsDisplayed()
    }

    @Test
    fun menuOpensNextToTheTrailingValueNotAtTheRowsLeftEdge() {
        // M3 的 DropdownMenuPositionProvider 优先让菜单左边缘对齐**锚点**左边缘。若锚点是整行
        // （全宽），菜单会固定从行最左端弹出，与用户点的那个数值隔着整行宽度——视觉上就是
        // "值在右边、菜单在左边"。故锚点必须是右侧那一小块当前值。
        //
        // 断言用行宽中点做判据：正确锚定时菜单落在右半边，锚错整行时落在最左端（远小于中点）。
        // 不写死像素偏移——那会把 M3 内部的 padding / 边距实现细节焊进测试。
        setContent()
        val rowBounds = composeRule.onNodeWithTag(RowTag, useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val rowMidX = (rowBounds.left + rowBounds.right) / 2

        composeRule.onNodeWithText("缓冲大小").performClick()
        composeRule.waitForIdle()

        // 菜单项 256 MB 此刻只存在于弹出的菜单里（折叠态当前值是 64 MB），可直接定位。
        val menuItemBounds = composeRule.onNodeWithText("256 MB").getUnclippedBoundsInRoot()
        assertTrue(
            menuItemBounds.left > rowMidX,
            "dropdown opened at the row's left edge (menu left=${menuItemBounds.left}, " +
                "row midpoint=$rowMidX); it must be anchored to the trailing value on the right",
        )
    }

    /** 同一文案的节点数：菜单收起后会从 2（行右侧当前值 + 菜单项）回落到 1。 */
    private fun nodeCount(text: String): Int =
        composeRule.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun setContent(onSelected: (String) -> Unit = {}) {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 480.dp, height = 320.dp)) {
                    var value by remember { mutableStateOf(options.first()) }
                    YanamixDropdownSelectRow(
                        title = "缓冲大小",
                        options = options,
                        selected = value,
                        label = { it },
                        onSelected = {
                            value = it
                            onSelected(it)
                        },
                        // 只有 128 MB 带副标题：断言"默认"标注确实来自 optionSummary 而非其他文案。
                        optionSummary = { option -> "默认".takeIf { option == "128 MB" } },
                        modifier = Modifier.testTag(RowTag),
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }
}

private const val RowTag = "dropdown-select-row"
