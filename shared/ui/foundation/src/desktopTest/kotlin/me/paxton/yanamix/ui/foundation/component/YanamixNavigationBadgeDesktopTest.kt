package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import org.junit.Rule
import org.junit.Test

/**
 * 导航项 badge 的渲染与聚合。
 *
 * 为什么要**真渲染**：badge 的三档、`null` 不渲染、以及「角标不改变项几何」这三件事都是
 * 布局/语义层的事实，纯逻辑单测只能复述实现，证伪不了「badge 槽恒空却仍然绿」这类失效。
 *
 * 两处测试写法上的坑（与 `NestedControlHighlightClaimDesktopTest` 记的是同一个）：
 * - **定位必须 `useUnmergedTree = true`**：导航项（`Surface(onClick)`）与悬浮图标按钮都是
 *   clickable，会建立合并语义节点，把角标的 `testTag` 吸收进去，默认合并树里查不到。
 *   更危险的是反过来的用法：`assertDoesNotExist` 若查的是合并树，**角标存在也会查不到**，
 *   于是「不渲染」的断言会假绿——故本文件里 badge 的每一种存在性断言都显式走 unmerged tree。
 * - 三档 tag 是档位相关的（`navigation-badge-Notice` 等），不是「有角标 / 没角标」两态：
 *   只断「有一个角标」抓不住「三档塌成一档」。
 */
class YanamixNavigationBadgeDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun badgeRendersEachSeverityWithItsOwnTagAndCount() {
        setScaffoldContent(
            layout = YanamixNavigationLayout.Side,
            items = listOf(
                navItem("notice", "通知项", Bottom, badge = badge(Notice, 3)),
                navItem("failure", "失败项", Bottom, badge = badge(Failure, 7)),
                navItem("critical", "阻塞项", Bottom, badge = badge(Critical, 12)),
            ),
        )

        assertBadge(tag = "navigation-badge-Notice", count = "3")
        assertBadge(tag = "navigation-badge-Failure", count = "7")
        assertBadge(tag = "navigation-badge-Critical", count = "12")
    }

    @Test
    fun nullBadgeRendersNothing() {
        setScaffoldContent(
            layout = YanamixNavigationLayout.Side,
            items = listOf(navItem("plain", "无角标项", Bottom)),
        )

        composeRule.onNodeWithTag("navigation-badge-Notice", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("navigation-badge-Failure", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("navigation-badge-Critical", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun zeroCountBadgeRendersNothing() {
        // 数字 0 没有语义：与 null 同效，不渲染角标（而不是渲染一个写着 0 的角标）。
        setScaffoldContent(
            layout = YanamixNavigationLayout.Side,
            items = listOf(navItem("zero", "零项", Bottom, badge = badge(Notice, 0))),
        )

        composeRule.onNodeWithTag("navigation-badge-Notice", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun bottomNavigationAlsoRendersBadge() {
        // 第二条渲染路径：竖屏底部栏（BottomNavigation 的 NavigationBarItem 图标槽）。
        setScaffoldContent(
            layout = YanamixNavigationLayout.Bottom,
            items = emptyList(),
            compactItems = listOf(navItem("compact", "底栏项", Bottom, badge = badge(Notice, 5))),
        )

        assertBadge(tag = "navigation-badge-Notice", count = "5")
    }

    @Test
    fun portraitActionShowsHighestSeverityAmongBottomItems() {
        setScaffoldContent(
            layout = YanamixNavigationLayout.Bottom,
            items = listOf(
                navItem("notice", "通知项", Bottom, badge = badge(Notice, 2)),
                navItem("failure", "失败项", Bottom, badge = badge(Failure, 3)),
                // Main 区项不参与聚合（ADR-0072 决策 G-5），且它的档位**高于** Bottom 区各项——
                // 这两点必须同时成立才测得准：若 Main 区的档位低于 Bottom 区最高档，那么「漏掉
                // placement 过滤」与「正确过滤」会算出同一个结果，断言恒绿、测不出过滤是否存在。
                navItem("main-critical", "主区阻塞项", Main, badge = badge(Critical, 9)),
            ),
        )

        // Bottom 区最高档 = Failure。
        assertBadge(tag = "portrait-navigation-badge-Failure", count = "3")
        composeRule.onNodeWithTag("portrait-navigation-badge-Notice", useUnmergedTree = true)
            .assertDoesNotExist()
        // Main 区更高的 Critical(9) 不得被聚合进来。
        composeRule.onNodeWithTag("portrait-navigation-badge-Critical", useUnmergedTree = true)
            .assertDoesNotExist()
    }

    /**
     * 角标**不改变项的几何与选中态**——「与现有侧边栏视觉 / 间距 / 选中态一致」的机械化落法。
     *
     * 分两半：
     * - **几何**：带角标与不带角标的项，边界逐字相等，且高度等于侧边栏项高（56.dp，
     *   `YanamixNavigationScaffold.kt:216`）。这一半在当前实现下是**约束编码**：项的外层几何被
     *   `padding(horizontal).fillMaxWidth().height(itemHeight)` 钉死（`:1603-1605`），角标结构上
     *   动不了它；它的作用是「一旦有人把项的定尺拆掉、改由内容撑开」立刻变红。
     * - **选中态**：本仓侧边栏项**没有 Selected 语义**——`SideNavigationActionSurface` 用的是
     *   `Surface(onClick = ...)`（`:1599`，M3 的 clickable 版，走 `Modifier.clickable`），
     *   只带 `OnClick`，`selected` 参数只影响自绘容器色与 contentColor（`:1579-1617`），不进语义树。
     *   故 `assertIsSelected()` 在这里不成立，改用**像素探针**：选中项带角标与不带角标，其容器像素
     *   必须逐字相等；同时断言「选中项与未选中项的容器像素不同」，证明该探针确实能区分选中态（非空转）。
     */
    @Test
    fun badgeDoesNotChangeItemBoundsOrSelection() {
        setScaffoldContent(
            layout = YanamixNavigationLayout.Side,
            items = listOf(
                navItem("selected-plain", "选中无角标", Bottom, selected = true),
                navItem("selected-badged", "选中带角标", Bottom, selected = true, badge = badge(Notice, 2)),
                navItem("plain", "未选中无角标", Bottom),
                navItem("badged", "未选中带角标", Bottom, badge = badge(Failure, 1)),
            ),
        )

        val selectedPlain = itemBounds("选中无角标")
        val selectedBadged = itemBounds("选中带角标")
        val plain = itemBounds("未选中无角标")
        val badged = itemBounds("未选中带角标")

        // 存在性前提：不上这一条，本用例在「角标根本没渲染」时也会全绿——那时「角标不改变几何」
        // 是空话（没有角标当然不改变），几何断言就退化成一条恒真式。
        assertBadge(tag = "navigation-badge-Notice", count = "2")
        assertBadge(tag = "navigation-badge-Failure", count = "1")

        // 几何：带 / 不带角标逐字相等。四项纵向堆叠，故比较**尺寸 + 同一条左边线**，
        // 而不是绝对 DpRect——绝对 top 本就随行序不同，比它只能测出行序。
        assertEquals(selectedPlain.size(), selectedBadged.size(), "选中项带角标不应改变项尺寸")
        assertEquals(plain.size(), badged.size(), "未选中项带角标不应改变项尺寸")
        assertEquals(selectedPlain.left, selectedBadged.left, "选中项带角标不应改变左边距")
        assertEquals(plain.left, badged.left, "未选中项带角标不应改变左边距")
        // 绝对钉：项高 = SideNavigationItemHeight。
        assertEquals(56.dp, plain.size().height, "侧边栏项高应与既有常量一致")

        // 选中态：容器像素不受角标影响。**两对都要比**——只比选中对的话，「未选中 + 带角标」
        // 那一项的选中态被角标改掉（例如 selected 写成 `item.selected || item.badge != null`）
        // 不会有任何断言变红。
        val selectedPlainPixel = containerPixel("选中无角标")
        val selectedBadgedPixel = containerPixel("选中带角标")
        val plainPixel = containerPixel("未选中无角标")
        val badgedPixel = containerPixel("未选中带角标")
        assertEquals(
            selectedPlainPixel,
            selectedBadgedPixel,
            "选中项加角标后容器像素不应变化（选中态不受角标影响）",
        )
        assertEquals(
            plainPixel,
            badgedPixel,
            "未选中项加角标后容器像素不应变化（角标不得让项看起来被选中）",
        )
        assertNotEquals(
            selectedPlainPixel,
            plainPixel,
            "探针须能区分选中态：选中项与未选中项的容器像素本应不同（否则上两条断言空转）",
        )
    }

    /** 项节点的边界；角标 / 图标 / 标签都在项的合并语义节点内，故这里取到的就是项本身的几何。 */
    private fun itemBounds(label: String) =
        composeRule.onNodeWithContentDescription(label).getUnclippedBoundsInRoot()

    /** `DpRect` 无 width/height 属性，按边界相减取尺寸。 */
    private fun DpRect.size() = DpSize(right - left, bottom - top)

    /**
     * 在项内部取一个**只落在容器上**的相对点采样：水平 3/4 处已越过标签盒（标签盒右缘在项宽的
     * 约 88% 处仍是空白文字区，文字靠 start 对齐）、垂直取中线（避开圆角）。用相对比例而非绝对像素，
     * 使断言不依赖节点边界取的是外层 padding 还是内层 fillMaxWidth。
     */
    private fun containerPixel(label: String): Int {
        val image = composeRule.onNodeWithContentDescription(label).captureToImage().toAwtImage()
        return image.getRGB(image.width * 3 / 4, image.height / 2)
    }

    private fun setScaffoldContent(
        layout: YanamixNavigationLayout,
        items: List<YanamixNavigationItem>,
        compactItems: List<YanamixNavigationItem> = emptyList(),
    ) {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 800.dp, height = 600.dp)) {
                    YanamixNavigationScaffold(
                        layout = layout,
                        items = items,
                        compactItems = compactItems,
                        onItemSelected = {},
                    ) { padding ->
                        Box(Modifier.fillMaxSize()) {
                            // 读一下 padding，避免「内容没用 padding」被优化掉导致的行为差异。
                            padding.calculateTopPadding()
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    /** 角标 tag 存在**且**其下挂着对应数字。两条分开断，失败信息才分得清「没渲染」与「数字不对」。 */
    private fun assertBadge(tag: String, count: String) {
        composeRule.onNodeWithTag(tag, useUnmergedTree = true)
            .assertExists("角标 $tag 应存在")
        composeRule.onNode(
            hasTestTag(tag) and hasAnyDescendant(hasText(count)),
            useUnmergedTree = true,
        ).assertExists("角标 $tag 应显示数字 $count")
    }

    private companion object {
        val Notice = YanamixNavigationBadgeSeverity.Notice
        val Failure = YanamixNavigationBadgeSeverity.Failure
        val Critical = YanamixNavigationBadgeSeverity.Critical
        val Main = YanamixNavigationPlacement.Main
        val Bottom = YanamixNavigationPlacement.Bottom

        fun badge(severity: YanamixNavigationBadgeSeverity, count: Int) =
            YanamixNavigationBadge(severity = severity, count = count)

        fun navItem(
            id: String,
            label: String,
            placement: YanamixNavigationPlacement,
            selected: Boolean = false,
            badge: YanamixNavigationBadge? = null,
        ) = YanamixNavigationItem(
            id = id,
            label = label,
            icon = Icons.Filled.Settings,
            selected = selected,
            placement = placement,
            badge = badge,
        )
    }
}
