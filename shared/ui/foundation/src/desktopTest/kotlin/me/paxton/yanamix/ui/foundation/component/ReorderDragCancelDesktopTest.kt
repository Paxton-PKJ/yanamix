package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibrarySummary
import org.junit.Rule
import org.junit.Test

/**
 * 拖拽取消不得提交顺序（reorderable 3.1.0 在正常结束与取消时都调用 `onDragStopped`）。
 *
 * 修复前：分类管理在 `onDragStopped` 里无条件 `onOrderChanged`；侧边栏只比较顺序，取消时已换位的
 * 本地顺序照样提交。两条「取消」用例在修复前都会收到一次提交。「正常结束」用例确认修复没有连带
 * 去掉正常提交。
 *
 * 取消的触发方式：桌面测试的 `TouchInjectionScope.cancel()` 不派发任何事件（SkikoInputDispatcher
 * 的 enqueueCancel 为空实现），故改由祖先在 Initial 阶段吞掉后续指针事件——子级拖拽循环读到已消费的
 * 事件即走 onDragCancel，与上层 / 系统抢走手势时的生产路径相同。每条取消用例先断言拖拽中确已换位，
 * 避免「什么都没发生」也能通过。
 */
class ReorderDragCancelDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    /** 置 true 后，祖先在 Initial 阶段吞掉指针事件。只在指针回调里读，无需快照状态。 */
    private var stealPointer = false

    @Test
    fun cancelledCategoryDragRestoresOrderAndCommitsNothing() {
        val commits = mutableListOf<List<LibraryId>>()
        setCategoryManager(onOrderChanged = { commits += it })

        dragDown(categoryHandle(), start = { down(center) }) {
            assertTrue(top("乙") < top("甲"), "拖拽中应已换位：甲=${top("甲")} 乙=${top("乙")}")
            stealAndRelease()
        }

        assertEquals(emptyList(), commits, "取消的拖拽不应提交顺序")
        assertTrue(top("甲") < top("乙") && top("乙") < top("丙"), "取消后应恢复原顺序")
    }

    @Test
    fun finishedCategoryDragCommitsTheMovedOrderOnce() {
        val commits = mutableListOf<List<LibraryId>>()
        setCategoryManager(onOrderChanged = { commits += it })

        dragDown(categoryHandle(), start = { down(center) }) { performUp() }

        assertEquals(1, commits.size, "正常结束应提交一次：$commits")
        assertTrue(commits.single().indexOf(LibraryId("a")) > 0, "提交的应是移动后的顺序：$commits")
    }

    @Test
    fun cancelledSidebarDragCommitsNothing() {
        val commits = mutableListOf<List<String>>()
        setSidebar(onReordered = { commits += it })

        dragDown(sidebarServer("服务器甲"), start = { longPress() }) {
            assertTrue(
                sidebarTop("服务器乙") < sidebarTop("服务器甲"),
                "拖拽中应已换位：甲=${sidebarTop("服务器甲")} 乙=${sidebarTop("服务器乙")}",
            )
            stealAndRelease()
        }

        assertEquals(emptyList(), commits, "取消的侧边栏拖拽不应提交顺序")
        assertTrue(sidebarTop("服务器甲") < sidebarTop("服务器乙"), "取消后应恢复原顺序")
    }

    @Test
    fun finishedSidebarDragCommitsTheMovedOrder() {
        val commits = mutableListOf<List<String>>()
        setSidebar(onReordered = { commits += it })

        dragDown(sidebarServer("服务器甲"), start = { longPress() }) { performUp() }

        assertEquals(1, commits.size, "正常结束应提交一次：$commits")
        assertTrue(commits.single().indexOf("a") > 0, "提交的应是移动后的顺序：$commits")
    }

    private var dragNode: SemanticsNodeInteraction? = null

    private fun TouchInjectionScope.longPress() {
        down(center)
        // 每次 move 推进一个事件周期（16ms），40 次越过长按阈值。
        repeat(40) { moveTo(center) }
    }

    /**
     * 按下、移动、结束分段注入，段间 waitForIdle。库的拖拽开始与换位（onMove）都在协程里执行；
     * 同一个 performTouchInput 里的事件之间不会运行排队的协程，一次注入完会让换位落在结束之后，
     * 与生产（每个指针事件各占一帧）不符。与 ServerDragAutoScrollDesktopTest 的分段方式相同。
     */
    private fun dragDown(
        node: SemanticsNodeInteraction,
        start: TouchInjectionScope.() -> Unit,
        finish: () -> Unit,
    ) {
        dragNode = node
        node.performTouchInput {
            start()
            moveBy(Offset(0f, 12f))
        }
        composeRule.waitForIdle()
        // 向下约 172px，越过下一行（行高远小于此），使库至少换位一次。
        repeat(4) {
            node.performTouchInput { repeat(5) { moveBy(Offset(0f, 8f)) } }
            composeRule.waitForIdle()
        }
        finish()
        composeRule.waitForIdle()
    }

    private fun performUp() {
        dragNode!!.performTouchInput { up() }
    }

    /** 祖先开始吞事件后再移动一次：拖拽循环读到已消费的事件，走 onDragCancel；随后抬起。 */
    private fun stealAndRelease() {
        stealPointer = true
        dragNode!!.performTouchInput { moveBy(Offset(0f, 8f)) }
        composeRule.waitForIdle()
        dragNode!!.performTouchInput { up() }
        stealPointer = false
    }

    private fun categoryHandle(): SemanticsNodeInteraction =
        // 未合并树：行 Surface 合并了子节点语义，合并树里按描述会匹配到整行，按下点落在行中央而非手柄。
        composeRule.onAllNodesWithContentDescription(DragHandle, useUnmergedTree = true)[0]

    private fun sidebarServer(name: String): SemanticsNodeInteraction =
        composeRule.onNodeWithText(name, useUnmergedTree = true)

    private fun top(name: String) = composeRule.onNodeWithText(name).getUnclippedBoundsInRoot().top

    private fun sidebarTop(name: String) = sidebarServer(name).getUnclippedBoundsInRoot().top

    @Composable
    private fun PointerStealingBox(content: @Composable () -> Unit) {
        Box(
            Modifier.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (stealPointer) event.changes.forEach { it.consume() }
                    }
                }
            },
        ) { content() }
    }

    private fun setCategoryManager(onOrderChanged: (List<LibraryId>) -> Unit) {
        val items = listOf("a" to "甲", "b" to "乙", "c" to "丙").map { (id, name) ->
            LibraryCategoryManagerItem(
                library = LibrarySummary(id = LibraryId(id), serverId = ServerId("s"), name = name),
                visible = true,
            )
        }
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 480.dp, height = 480.dp)) {
                    PointerStealingBox {
                        LibraryCategoryManager(
                            items = items,
                            onVisibilityChanged = { _, _ -> },
                            onOrderChanged = onOrderChanged,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun setSidebar(onReordered: (List<String>) -> Unit) {
        val servers = listOf("a" to "服务器甲", "b" to "服务器乙", "c" to "服务器丙").map { (id, name) ->
            YanamixNavigationServerItem(id = id, name = name, icon = null, selected = false)
        }
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 960.dp, height = 640.dp)) {
                    PointerStealingBox {
                        YanamixNavigationScaffold(
                            layout = YanamixNavigationLayout.Side,
                            items = emptyList(),
                            compactItems = emptyList(),
                            onItemSelected = {},
                            sidebarServers = servers,
                            onSidebarServersReordered = onReordered,
                        ) {}
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val DragHandle = "拖动手柄调整顺序"
    }
}
