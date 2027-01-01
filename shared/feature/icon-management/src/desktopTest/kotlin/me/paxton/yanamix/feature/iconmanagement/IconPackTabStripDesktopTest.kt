package me.paxton.yanamix.feature.iconmanagement

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.icon.IconPack
import me.paxton.yanamix.domain.icon.IconPackId
import org.junit.Rule
import org.junit.Test

class IconPackTabStripDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var stealPointer = false

    @Test
    fun unselectedTabShowsPageBackgroundInsteadOfItsOwnColorLayer() {
        setContent()

        val unselected = composeRule.onNodeWithTag(iconPackTabTestTag(UnselectedPackId))
            .captureToImage()
            .toAwtImage()

        // 取标签左缘一列像素（远离选中标签的抬升阴影）：未选中标签不铺任何底色，应当逐点等于页面背景色。
        listOf(2, unselected.height / 2, unselected.height - 3).forEach { y ->
            assertEquals(
                PageBackground.toArgb(),
                unselected.getRGB(2, y),
                "未选中标签 (2, $y) 应透出页面背景色，不应自造一层底色",
            )
        }
    }

    @Test
    fun selectedTabKeepsItsOwnSurfaceColor() {
        setContent()

        val selected = composeRule.onNodeWithTag(iconPackTabTestTag(SelectedPackId))
            .captureToImage()
            .toAwtImage()

        // 选中标签底部两侧圆角为直角，取其底部左右角确认它确实铺了自己的底色（与上一条构成两面断言）。
        assertEquals(
            TabSurface.toArgb(),
            selected.getRGB(2, selected.height - 2),
            "选中标签应铺 surfaceContainerHigh 底色",
        )
    }

    @Test
    fun selectedPackIndicatorSitsInsideTabWithGapsToBottomAndSides() {
        setContent()

        val selected = composeRule.onNodeWithTag(iconPackTabTestTag(SelectedPackId))
            .captureToImage()
            .toAwtImage()
        val centerX = selected.width / 2
        val indicatorY = selected.height - with(composeRule.density) { 7.dp.roundToPx() }

        assertEquals(
            Indicator.toArgb(),
            selected.getRGB(centerX, indicatorY),
            "指示条应画在标签内部底部（距底边 6dp 处）",
        )
        assertEquals(
            TabSurface.toArgb(),
            selected.getRGB(centerX, selected.height - 2),
            "指示条与标签底边之间必须留空隙，底边处应仍是标签底色",
        )
        assertEquals(
            TabSurface.toArgb(),
            selected.getRGB(2, indicatorY),
            "指示条左侧必须留空隙，标签左缘处应仍是标签底色",
        )
        assertEquals(
            TabSurface.toArgb(),
            selected.getRGB(selected.width - 3, indicatorY),
            "指示条右侧必须留空隙，标签右缘处应仍是标签底色",
        )
    }

    @Test
    fun edgeTabKeepsRoomInsideTheStripForItsElevationShadow() {
        setContent()

        val strip = composeRule.onNodeWithTag(IconPackTabStripTestTag).getUnclippedBoundsInRoot()
        val firstTab = composeRule.onNodeWithTag(iconPackTabTestTag(UnselectedPackId))
            .getUnclippedBoundsInRoot()

        // LazyRow 裁掉越界绘制，所以首个标签必须与标签条左边界、上边界留出阴影余量，
        // 否则边缘标签的抬升阴影会被裁成单边。末尾余量由同一处 contentPadding 的 end 提供。
        assertTrue(
            firstTab.left - strip.left >= 4.dp,
            "首个标签需与标签条左边界留出阴影余量：strip=$strip tab=$firstTab",
        )
        assertTrue(
            firstTab.top - strip.top >= 4.dp,
            "标签上方需留出阴影余量：strip=$strip tab=$firstTab",
        )
    }

    /**
     * 长按拖动标签后取消，不得提交顺序。修复前 onDragStopped 无条件 `onReorderPacks(orderedPacks)`，
     * 库在取消时同样调用它，已换位的本地顺序被写进存储。
     *
     * 桌面测试的 `cancel()` 不派发事件（SkikoInputDispatcher.enqueueCancel 为空实现），故由祖先在
     * Initial 阶段吞掉后续事件触发 onDragCancel，与上层抢走手势时的生产路径相同。
     */
    @Test
    fun cancelledTabDragDoesNotReorderPacks() {
        val commits = mutableListOf<List<IconPackId>>()
        setContent(onReorderPacks = { commits += it })

        dragFirstTabRight {
            val dragged = composeRule.onNodeWithTag(iconPackTabTestTag(UnselectedPackId)).getUnclippedBoundsInRoot().left
            val passed = composeRule.onNodeWithTag(iconPackTabTestTag(SelectedPackId)).getUnclippedBoundsInRoot().left
            assertTrue(passed < dragged, "拖拽中应已越过第二个标签：dragged=$dragged passed=$passed")
            stealPointer = true
            composeRule.onNodeWithTag(iconPackTabTestTag(UnselectedPackId)).performTouchInput { moveBy(Offset(12f, 0f)) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(iconPackTabTestTag(UnselectedPackId)).performTouchInput { up() }
            stealPointer = false
        }

        assertEquals(emptyList(), commits, "取消的拖拽不应提交顺序")
        val first = composeRule.onNodeWithTag(iconPackTabTestTag(UnselectedPackId)).getUnclippedBoundsInRoot().left
        val second = composeRule.onNodeWithTag(iconPackTabTestTag(SelectedPackId)).getUnclippedBoundsInRoot().left
        assertTrue(first < second, "取消后应恢复原顺序：甲=$first 乙=$second")
    }

    @Test
    fun finishedTabDragReordersPacksOnce() {
        val commits = mutableListOf<List<IconPackId>>()
        setContent(onReorderPacks = { commits += it })

        dragFirstTabRight {
            composeRule.onNodeWithTag(iconPackTabTestTag(UnselectedPackId)).performTouchInput { up() }
        }

        assertEquals(listOf(listOf(IconPackId(SelectedPackId), IconPackId(UnselectedPackId))), commits)
    }

    /**
     * 长按首个标签后向右拖过第二个标签，再执行 [finish]。分段注入、段间 waitForIdle：库的拖拽开始与
     * 换位都在协程里执行，一次注入完会让换位落在结束之后，与生产（每个指针事件各占一帧）不符。
     */
    private fun dragFirstTabRight(finish: () -> Unit) {
        val tab = composeRule.onNodeWithTag(iconPackTabTestTag(UnselectedPackId))
        tab.performTouchInput {
            down(center)
            repeat(40) { moveTo(center) }
            moveBy(Offset(12f, 0f))
        }
        composeRule.waitForIdle()
        repeat(6) {
            tab.performTouchInput { repeat(5) { moveBy(Offset(12f, 0f)) } }
            composeRule.waitForIdle()
        }
        finish()
        composeRule.waitForIdle()
    }

    @Test
    fun pageOptionsButtonLivesInTopBarActionsNotInPageContent() {
        setContent()

        composeRule.onNodeWithContentDescription(PageOptions).assertDoesNotExist()
    }

    @Test
    fun topBarActionsExposeAddAndUpdateAllEntries() {
        composeRule.setContent {
            MaterialTheme(colorScheme = TestColorScheme) {
                IconManagementTopBarActions(
                    state = contentState(),
                    onImportPack = {},
                    onUpdateAll = {},
                    tint = Color.Black,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(PageOptions).performClick()
        composeRule.onNodeWithText(AddPack).assertExists()
        composeRule.onNodeWithText(UpdateAllPacks).assertExists()
    }

    @Test
    fun packActionsMenuMovesTabsWithBoundaryDisablingKeepsMenuOpenAndExposesCustomActions() {
        val packA = iconPack("pack-a", "包甲")
        val packB = iconPack("pack-b", "包乙")
        val packC = iconPack("pack-c", "包丙")
        val commits = mutableListOf<List<IconPackId>>()
        val uiState = mutableStateOf(
            IconManagementUiState.Content(
                packs = listOf(packA, packB, packC),
                selectedPackId = packA.id.value,
            ),
        )

        composeRule.setContent {
            MaterialTheme(colorScheme = TestColorScheme) {
                Box(Modifier.width(500.dp).height(480.dp).background(PageBackground)) {
                    IconManagementScreen(
                        mode = IconManagementMode.ManageOnly,
                        state = uiState.value,
                        onRetry = {},
                        onBack = {},
                        onUpdatePack = {},
                        onDeleteSelectedPack = {},
                        onSelectPack = {},
                        onReorderPacks = { ids ->
                            commits += ids
                            val byId = uiState.value.packs.associateBy { it.id }
                            uiState.value = uiState.value.copy(packs = ids.mapNotNull(byId::get))
                        },
                        onQueryChange = {},
                        onPickIcon = {},
                        onVisibleIconsChanged = { _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Custom accessibility actions on first and middle tabs.
        assertEquals(
            listOf(MoveRight),
            composeRule.onNodeWithText("包甲").fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label },
        )
        assertEquals(
            listOf(MoveLeft, MoveRight),
            composeRule.onNodeWithText("包乙").fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label },
        )

        // Open PackActionsMenu on first tab (packA): Move left disabled, Move right enabled.
        composeRule.onAllNodesWithContentDescription(PackOptions)[0].performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(MoveLeft).assertIsNotEnabled()
        composeRule.onNodeWithText(MoveRight).assertIsEnabled()

        // Move packA right twice while menu stays open.
        composeRule.onNodeWithText(MoveRight).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(UpdatePack).assertExists()
        composeRule.onNodeWithText(MoveLeft).assertIsEnabled()
        composeRule.onNodeWithText(MoveRight).assertIsEnabled()
        assertEquals(listOf(packB.id, packA.id, packC.id), commits.last())

        // New first tab (packB) remains visible inside the viewport after index 0 <-> 1 swap.
        val firstTabBounds = composeRule.onNodeWithTag(iconPackTabTestTag(packB.id.value)).getUnclippedBoundsInRoot()
        assertTrue(firstTabBounds.left >= 0.dp, "交换首项后新首个标签应留在视口内: $firstTabBounds")

        composeRule.onNodeWithText(MoveRight).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(UpdatePack).assertExists()
        composeRule.onNodeWithText(MoveLeft).assertIsEnabled()
        composeRule.onNodeWithText(MoveRight).assertIsNotEnabled()
        assertEquals(listOf(packB.id, packC.id, packA.id), commits.last())

        // Invoke custom accessibility action Move left on packA (now last).
        val actions = composeRule.onNodeWithText("包甲").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf(MoveLeft), actions.map { it.label })
        composeRule.runOnIdle { actions.single().action() }
        composeRule.waitForIdle()
        assertEquals(listOf(packB.id, packA.id, packC.id), commits.last())
    }

    @Test
    fun tabExposesTabRoleSelectedStateAndMoveActionsOnSameNode() {
        val packA = iconPack("pack-a", "包甲")
        val packB = iconPack("pack-b", "包乙")
        val selectedIds = mutableListOf<String>()
        val commits = mutableListOf<List<IconPackId>>()
        val uiState = mutableStateOf(
            IconManagementUiState.Content(
                packs = listOf(packA, packB),
                selectedPackId = packA.id.value,
            ),
        )

        composeRule.setContent {
            MaterialTheme(colorScheme = TestColorScheme) {
                Box(Modifier.width(500.dp).height(480.dp).background(PageBackground)) {
                    IconManagementScreen(
                        mode = IconManagementMode.ManageOnly,
                        state = uiState.value,
                        onRetry = {},
                        onBack = {},
                        onUpdatePack = {},
                        onDeleteSelectedPack = {},
                        onSelectPack = { pack ->
                            selectedIds += pack.id.value
                            uiState.value = uiState.value.copy(selectedPackId = pack.id.value)
                        },
                        onReorderPacks = { ids ->
                            commits += ids
                            val byId = uiState.value.packs.associateBy { it.id }
                            uiState.value = uiState.value.copy(packs = ids.mapNotNull(byId::get))
                        },
                        onQueryChange = {},
                        onPickIcon = {},
                        onVisibleIconsChanged = { _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val selectedTabNode = composeRule.onNodeWithText("包甲").fetchSemanticsNode()
        assertEquals(Role.Tab, selectedTabNode.config[SemanticsProperties.Role])
        assertEquals(true, selectedTabNode.config[SemanticsProperties.Selected])
        assertEquals(listOf(MoveRight), selectedTabNode.config[SemanticsActions.CustomActions].map { it.label })

        val unselectedTabNode = composeRule.onNodeWithText("包乙").fetchSemanticsNode()
        assertEquals(Role.Tab, unselectedTabNode.config[SemanticsProperties.Role])
        assertEquals(false, unselectedTabNode.config[SemanticsProperties.Selected])
        assertEquals(listOf(MoveLeft), unselectedTabNode.config[SemanticsActions.CustomActions].map { it.label })

        // Same tab node can both be clicked to select and moved via its custom accessibility action.
        composeRule.onNodeWithText("包乙").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(packB.id.value), selectedIds)
        assertEquals(true, composeRule.onNodeWithText("包乙").fetchSemanticsNode().config[SemanticsProperties.Selected])

        val moveLeftAction = composeRule.onNodeWithText("包乙").fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
            .single { it.label == MoveLeft }
        composeRule.runOnIdle { moveLeftAction.action() }
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(packB.id, packA.id)), commits)
    }

    private fun setContent(onReorderPacks: (List<IconPackId>) -> Unit = {}) {
        composeRule.setContent {
            MaterialTheme(colorScheme = TestColorScheme) {
                Box(
                    modifier = Modifier
                        .width(640.dp)
                        .height(480.dp)
                        .background(PageBackground)
                        .pointerInput(Unit) {
                            // 取消用例：置 stealPointer 后在 Initial 阶段吞掉事件，子级拖拽走 onDragCancel。
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    if (stealPointer) event.changes.forEach { it.consume() }
                                }
                            }
                        },
                ) {
                    IconManagementScreen(
                        mode = IconManagementMode.ManageOnly,
                        state = contentState(),
                        onRetry = {},
                        onBack = {},
                        onUpdatePack = {},
                        onDeleteSelectedPack = {},
                        onSelectPack = {},
                        onReorderPacks = onReorderPacks,
                        onQueryChange = {},
                        onPickIcon = {},
                        onVisibleIconsChanged = { _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun contentState(): IconManagementUiState.Content = IconManagementUiState.Content(
        packs = listOf(
            iconPack(UnselectedPackId, "包甲"),
            iconPack(SelectedPackId, "包乙"),
        ),
        selectedPackId = SelectedPackId,
    )

    // 图标留空：本测试只看标签条的底色与指示条，不引入任何图片加载。
    private fun iconPack(id: String, name: String): IconPack = IconPack(
        id = IconPackId(id),
        sourceUrl = "https://example.test/$id.json",
        name = name,
        description = null,
        icons = emptyList(),
    )

    private companion object {
        const val UnselectedPackId = "pack-a"
        const val SelectedPackId = "pack-b"
        const val PageOptions = "图标管理选项"
        const val PackOptions = "图标包选项"
        const val MoveLeft = "左移"
        const val MoveRight = "右移"
        const val UpdatePack = "更新"
        const val AddPack = "添加图标包"
        const val UpdateAllPacks = "更新所有图标包"

        val PageBackground = Color(0xFFFF00FF)
        val TabSurface = Color(0xFF0000FF)
        val Indicator = Color(0xFFFF0000)
        val TestColorScheme = lightColorScheme(
            primary = Indicator,
            surfaceContainerHigh = TabSurface,
        )
    }
}
