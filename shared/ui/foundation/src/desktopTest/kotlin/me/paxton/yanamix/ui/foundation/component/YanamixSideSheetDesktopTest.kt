package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import java.awt.image.BufferedImage
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString

/**
 * 通用左侧覆盖层 [YanamixSideSheet] 的渲染与关闭。
 *
 * 为什么要真渲染：本组件是**覆盖层**，它的三条关键性质都只在渲染期成立——面板确实铺满窗口纵轴、
 * 遮罩确实盖住整窗且点击能关闭、关闭后节点确实从树里消失。这三条都曾被写错过（例如把
 * `AnimatedVisibility` 的退出态当成「还在树上」），故不靠读代码判断。
 *
 * 宿主固定 800×600：面板宽 360.dp 时，遮罩节点（整窗）的中心 x = 400 落在面板右缘之外，
 * 故对遮罩 `performClick()` 命中的是遮罩本身而不是面板——这是本用例能成立的前提，不是巧合。
 */
class YanamixSideSheetDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sideSheetOpensWithContentAndScrimDismisses() {
        var dismissCount = 0
        setSheetContent(open = true, onDismissRequest = { dismissCount++ })

        composeRule.onNodeWithTag(SheetContentTag).assertExists("打开时内容 slot 应渲染")
        composeRule.onNodeWithContentDescription(ScrimLabel).assertExists("打开时遮罩应存在")

        composeRule.onNodeWithContentDescription(ScrimLabel).performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissCount, "点击遮罩应恰好触发一次 onDismissRequest")
    }

    @Test
    fun sideSheetClosedRendersNothing() {
        var open by mutableStateOf(true)
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 800.dp, height = 600.dp)) {
                    YanamixSideSheet(
                        open = open,
                        onDismissRequest = {},
                        scrimContentDescription = ScrimLabel,
                    ) {
                        Box(Modifier.fillMaxSize().testTag(SheetContentTag))
                    }
                }
            }
        }
        composeRule.waitForIdle()
        // 前提：先确认打开态确实渲染了，否则「关掉后没有」可能只是「从来就没渲染过」。
        composeRule.onNodeWithTag(SheetContentTag).assertExists("前提：打开态应渲染内容")

        open = false
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SheetContentTag).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(ScrimLabel).assertDoesNotExist()
    }

    @Test
    fun sideSheetWidthIsSideSheetWidth() {
        setSheetContent(open = true, onDismissRequest = {})

        // 断言用**字面量**而不是 `SideSheetWidth`：后者是同一个常量，拿它做期望值等于
        // 「实现改成多少都自洽」，测不出宽度被改。360.dp 是 ADR-0072 决策 E 定死的值
        // （「宽度不随形态变化」），故在这里钉成契约。
        composeRule.onNodeWithTag(SideSheetPanelTestTag)
            .assertWidthIsEqualTo(360.dp)
            .assertHeightIsEqualTo(HostHeight)
    }

    /**
     * 非毛玻璃态：面板必须是**不透明**的抬升面，且与改动前那条 `Surface(tonalElevation = 1.dp)`
     * 逐字同色。
     *
     * 两半各有分工：
     * - **不透明**由「同一像素在面板打开前后的对比」证明：内容区左四分之一是纯红、其余是纯绿，
     *   打开前面板所在位置读到的分别是红 / 绿，打开后两处都变成面板色 ⇒ 面板确实盖住了内容。
     * - **同色**由**对照面**证明：就地再画一块同主题、同尺寸的旧式 `Surface(tonalElevation = 1.dp)`，
     *   面板像素必须与它逐字相等。不把期望值写成常量——常量只能证明「等于我以为的值」，
     *   对照面才能证明「等于改动前的实现」（本单把底色从 `Surface(color = surface, tonalElevation)
     *   改成了 `navigationOverlaySurface` 手绘，这条是「非毛玻璃观感不变」的唯一机械依据）。
     */
    @Test
    fun panelIsOpaqueSurfaceWhenNotFrosted() {
        val open = mutableStateOf(false)
        setFrostedScaffoldContent(frosted = false, open = open)

        // 前提：面板未打开时，面板区域内两点分别是内容区的红与绿（否则「面板盖住了内容」无从谈起）。
        val before = hostPixels()
        assertTrue(isRedDominant(before.pixelAt(UnderPanelLeftX, MidY)), "前提：面板左半下应是红内容")
        assertTrue(isGreenDominant(before.pixelAt(UnderPanelRightX, MidY)), "前提：面板右半下应是绿内容")

        open.value = true
        composeRule.mainClock.advanceTimeBy(SettleMs)
        composeRule.waitForIdle()

        val after = hostPixels()
        val legacyPixel = after.pixelAt(LegacyCenterX, LegacyCenterY)
        val leftPixel = after.pixelAt(UnderPanelLeftX, MidY)
        val rightPixel = after.pixelAt(UnderPanelRightX, MidY)

        // 数值落进测试 stdout（XML 的 system-out），供报告直接引用，不必重跑。
        println(
            "[side-sheet-probe] 非毛玻璃：面板左=${argb(leftPixel)} 面板右=${argb(rightPixel)} " +
                "对照面=${argb(legacyPixel)} 打开前左=${argb(before.pixelAt(UnderPanelLeftX, MidY))} " +
                "打开前右=${argb(before.pixelAt(UnderPanelRightX, MidY))}",
        )

        assertEquals(
            legacyPixel,
            leftPixel,
            "非毛玻璃态面板应与改动前的 Surface(tonalElevation = 1.dp) 同色（实测 ${argb(leftPixel)} vs ${argb(legacyPixel)}）",
        )
        assertEquals(legacyPixel, rightPixel, "面板整体同色：右半也不得透出下方内容")
    }

    /**
     * 毛玻璃态：面板必须**跟随侧边栏质感**——不再是那块不透明平面，而是透出下方内容。
     *
     * 「透出」的判据用**内容本身的分区**表达：面板左半下方是红、右半下方是绿，毛玻璃面板在这两点
     * 必须分别偏红与偏绿。若面板仍是不透明 Surface，两点会同色且与对照面相等（这正是本用例要证的否定面）。
     *
     * 遮蔽关系不写死数值：面板 = `background @ sidebarScrimAlpha` 叠在「面板自己的整窗遮罩叠在内容」
     * 之上，精确色值依赖主题与遮罩强度，写死等于把实现抄进测试。故只断言**通道主导关系**。
     */
    @Test
    fun panelFollowsSidebarGlassWhenFrosted() {
        val open = mutableStateOf(true)
        setFrostedScaffoldContent(frosted = true, open = open)
        // 220ms 的 frostedAlpha 补间（`YanamixNavigationScaffold.kt:506-510`）+ sheet 滑入，一并推过。
        composeRule.mainClock.advanceTimeBy(SettleMs)
        composeRule.waitForIdle()

        val host = hostPixels()
        val legacyPixel = host.pixelAt(LegacyCenterX, LegacyCenterY)
        val leftPixel = host.pixelAt(UnderPanelLeftX, MidY)
        val rightPixel = host.pixelAt(UnderPanelRightX, MidY)

        println(
            "[side-sheet-probe] 毛玻璃：面板左=${argb(leftPixel)} 面板右=${argb(rightPixel)} " +
                "对照面(非毛玻璃面板色)=${argb(legacyPixel)}",
        )

        assertNotEquals(legacyPixel, leftPixel, "毛玻璃态面板不得仍是不透明抬升面")
        assertTrue(
            isRedDominant(leftPixel),
            "面板左半应透出下方的红内容（实测 ${argb(leftPixel)}）",
        )
        assertTrue(
            isGreenDominant(rightPixel),
            "面板右半应透出下方的绿内容（实测 ${argb(rightPixel)}）",
        )
    }

    /**
     * 覆盖层槽位必须在**竖屏 Drawer 之上**。
     *
     * 用像素判 z 序而不是 `isDisplayed`：后者只回答「在窗口边界内」，被盖住也照样为真。
     * 采样点取 Drawer 覆盖的横坐标（100dp）——槽位若被放到 `when (layout)` 之前，那个点会是
     * Scaffold 的不透明容器底色而不是槽位画的蓝。正反两条前提分别钉住「Drawer 确实展开过」与
     * 「未展开时没有它的遮罩节点」，否则本用例在 Drawer 根本没打开时也会绿。
     */
    @Test
    fun overlaySlotRendersAboveDrawer() {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 800.dp, height = HostHeight).testTag(HostTag)) {
                    YanamixNavigationScaffold(
                        layout = YanamixNavigationLayout.Bottom,
                        items = listOf(navItem()),
                        compactItems = listOf(navItem()),
                        onItemSelected = {},
                        // 只铺左半：全屏覆盖会让「Drawer 区域」与「Drawer 之外」同色，区分不出 z 序。
                        overlay = {
                            Box(
                                Modifier
                                    .fillMaxWidth(0.5f)
                                    .fillMaxHeight()
                                    .background(Color.Blue)
                                    .testTag(OverlayTag),
                            )
                        },
                    ) { padding ->
                        Box(Modifier.fillMaxSize().padding(padding).background(Color.Red))
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // 反方向前提：Drawer 未展开时没有它的遮罩节点。
        composeRule.onNodeWithContentDescription(PortraitScrimDescription).assertDoesNotExist()

        composeRule.onAllNodesWithContentDescription(
            OpenNavigationDescription,
            useUnmergedTree = true,
        ).assertCountEquals(1)
        composeRule.onNodeWithContentDescription(OpenNavigationDescription).performClick()
        composeRule.mainClock.advanceTimeBy(SettleMs)
        composeRule.waitForIdle()

        // 正方向前提：Drawer 确实展开了。
        composeRule.onNodeWithContentDescription(PortraitScrimDescription)
            .assertExists("前提：竖屏 Drawer 应已展开")
        composeRule.onNodeWithTag(OverlayTag).assertIsDisplayed()

        assertEquals(
            Color.Blue.toArgb(),
            hostPixels().pixelAt(DrawerAreaX, MidY),
            "覆盖层槽位必须在竖屏 Drawer 之上（该点应是槽位画的蓝）",
        )
    }

    private fun setSheetContent(open: Boolean, onDismissRequest: () -> Unit) {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 800.dp, height = HostHeight)) {
                    YanamixSideSheet(
                        open = open,
                        onDismissRequest = onDismissRequest,
                        scrimContentDescription = ScrimLabel,
                    ) {
                        Box(Modifier.fillMaxSize().testTag(SheetContentTag))
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    /**
     * 质感探针的宿主：导航壳（关掉导航面，内容区因此铺满整窗）+ overlay 槽位里的 [YanamixSideSheet]。
     *
     * 内容区按 1:3 分成红 / 绿两段：面板占左缘 360dp，采样点 100dp 落在红段、300dp 落在绿段，
     * 于是「面板是否透出下方内容」可以用两个通道主导关系分别断言，而不必猜遮罩后的精确色值。
     */
    private fun setFrostedScaffoldContent(
        frosted: Boolean,
        open: MutableState<Boolean>,
    ) {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 800.dp, height = HostHeight).testTag(HostTag)) {
                    Box(Modifier.fillMaxSize()) {
                        YanamixNavigationScaffold(
                            layout = YanamixNavigationLayout.Side,
                            items = emptyList(),
                            compactItems = emptyList(),
                            onItemSelected = {},
                            showNavigation = false,
                            // frostedActive 只看 `frostedBackdropUrl != null`（`:503`），与图片能否解码无关，
                            // 故用与既有探针同一字符串（NavigationScaffoldContentRecompositionProbeTest）。
                            frostedBackdropUrl = if (frosted) FrostedUrl else null,
                            overlay = {
                                YanamixSideSheet(
                                    open = open.value,
                                    onDismissRequest = { open.value = false },
                                    scrimContentDescription = ScrimLabel,
                                ) {
                                    Box(Modifier.fillMaxSize())
                                }
                            },
                        ) { padding ->
                            Row(Modifier.fillMaxSize().padding(padding)) {
                                Box(Modifier.weight(1f).fillMaxHeight().background(Color.Red))
                                Box(Modifier.weight(3f).fillMaxHeight().background(Color.Green))
                            }
                        }
                        // 对照面：改动前那条 Surface(tonalElevation = 1.dp)。画在**导航壳之后**，
                        // 故不受 sheet 遮罩影响（遮罩在壳内），像素可与面板直接比。
                        Surface(
                            modifier = Modifier.size(60.dp).align(Alignment.BottomEnd).testTag(LegacyOpaqueTag),
                            tonalElevation = 1.dp,
                        ) {}
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun hostPixels(): HostPixels =
        HostPixels(composeRule.onNodeWithTag(HostTag).captureToImage().toAwtImage())

    /**
     * 按**相对坐标**采样。绝对像素会随测试机缩放整体偏移（`.2` 的角标探针同样用相对比例），
     * 而本文件里的宿主尺寸（800×600）与各采样点是按 dp 定的，比例才是稳定量。
     */
    private class HostPixels(private val image: BufferedImage) {
        fun pixelAt(fractionX: Float, fractionY: Float): Int = image.getRGB(
            (fractionX * image.width).toInt().coerceIn(0, image.width - 1),
            (fractionY * image.height).toInt().coerceIn(0, image.height - 1),
        )
    }

    private fun isRedDominant(pixel: Int): Boolean {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return r > g && r > b
    }

    private fun isGreenDominant(pixel: Int): Boolean {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return g > r && g > b
    }

    private fun argb(pixel: Int): String = "0x" + (pixel.toLong() and 0xFFFFFFFFL).toString(16).padStart(8, '0')

    private fun navItem() = YanamixNavigationItem(
        id = "library",
        label = "媒体库",
        icon = Icons.Filled.Settings,
        selected = true,
    )

    private companion object {
        val HostHeight = 600.dp
        const val SheetContentTag = "sheet-content"
        const val ScrimLabel = "sync-sheet-scrim"

        /** 面板 / 对照面 / 内容探针的 tag 与采样点。 */
        const val HostTag = "side-sheet-probe-host"
        const val LegacyOpaqueTag = "side-sheet-probe-legacy-opaque"
        const val OverlayTag = "side-sheet-probe-overlay"
        const val FrostedUrl = "https://example.invalid/backdrop.jpg"

        /** 导航壳内部既有的无障碍文案（foundation 自身的本地化文案）。 */
        val PortraitScrimDescription: String
            get() = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.navigation_close)
        val OpenNavigationDescription: String
            get() = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.navigation_open)

        /** 800×600 宿主下的相对采样点：面板在左缘 360dp（=0.45 宽）内。 */
        const val UnderPanelLeftX = 0.125f // 100dp：内容红段 + 面板
        const val UnderPanelRightX = 0.375f // 300dp：内容绿段 + 面板
        const val LegacyCenterX = 0.9625f // 770dp：右下角对照面的中心
        const val LegacyCenterY = 0.95f // 570dp
        const val DrawerAreaX = 0.125f // 100dp：竖屏 Drawer 覆盖范围内
        const val MidY = 0.5f

        /** 推过 sheet 滑入与 220ms 毛玻璃补间所需的测试时钟步进。 */
        const val SettleMs = 2_000L
    }
}
