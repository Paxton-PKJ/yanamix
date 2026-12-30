package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.domain.settings.CrossServerComparisonCriterion
import me.paxton.yanamix.domain.settings.CrossServerRecommendationMode
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import org.junit.Rule
import org.junit.Test

/**
 * 聚合详细排序的拖拽：取消不提交，正常结束提交一次。
 *
 * 修复前 onDragStopped 无条件 `onDetailedOrderChanged(orderedCriteria)`，而 reorderable 在取消时同样
 * 调用它，取消的拖拽会把已换位的顺序写进偏好。桌面测试的 `cancel()` 不派发事件（SkikoInputDispatcher
 * 的 enqueueCancel 为空实现），故由祖先在 Initial 阶段吞掉后续事件触发 onDragCancel。
 */
class AggregationDetailedOrderDragDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var stealPointer = false
    private val strings = runBlocking { resolveAggregationSettingsStrings() }
    private val order = CrossServerComparisonCriterion.entries.toList()

    @Test
    fun cancelledDragCommitsNothing() {
        val commits = mutableListOf<List<CrossServerComparisonCriterion>>()
        setScreen(onDetailedOrderChanged = { commits += it })

        dragFirstDown {
            assertTrue(top(order[1]) < top(order[0]), "拖拽中应已换位：${top(order[0])} / ${top(order[1])}")
            stealPointer = true
            handle().performTouchInput { moveBy(Offset(0f, 8f)) }
            composeRule.waitForIdle()
            handle().performTouchInput { up() }
            stealPointer = false
        }

        assertEquals(emptyList(), commits, "取消的拖拽不应提交顺序")
        assertTrue(top(order[0]) < top(order[1]), "取消后应恢复原顺序")
    }

    @Test
    fun finishedDragCommitsTheMovedOrderOnce() {
        val commits = mutableListOf<List<CrossServerComparisonCriterion>>()
        setScreen(onDetailedOrderChanged = { commits += it })

        dragFirstDown { handle().performTouchInput { up() } }

        assertEquals(1, commits.size, "正常结束应提交一次：$commits")
        assertTrue(commits.single().indexOf(order[0]) > 0, "提交的应是移动后的顺序：$commits")
    }

    private fun handle() = composeRule.onAllNodesWithContentDescription(strings.dragHandle, useUnmergedTree = true)[0]

    private fun top(criterion: CrossServerComparisonCriterion) =
        composeRule.onNodeWithText(strings.criterion(criterion)).getUnclippedBoundsInRoot().top

    /** 分段注入、段间 waitForIdle：库的拖拽开始与换位都在协程里执行（见 ReorderDragCancelDesktopTest）。 */
    private fun dragFirstDown(finish: () -> Unit) {
        handle().performScrollTo()
        composeRule.waitForIdle()
        handle().performTouchInput {
            down(center)
            moveBy(Offset(0f, 12f))
        }
        composeRule.waitForIdle()
        repeat(4) {
            handle().performTouchInput { repeat(5) { moveBy(Offset(0f, 8f)) } }
            composeRule.waitForIdle()
        }
        finish()
        composeRule.waitForIdle()
    }

    private fun setScreen(onDetailedOrderChanged: (List<CrossServerComparisonCriterion>) -> Unit) {
        val state = AggregationSettingsUiState(
            aggregationEnabled = true,
            preferences = CrossServerRecommendationPreferences(
                mode = CrossServerRecommendationMode.Detailed,
                detailedOrder = order,
            ),
        )
        composeRule.setContent {
            MaterialTheme {
                Box(
                    Modifier.fillMaxSize().pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (stealPointer) event.changes.forEach { it.consume() }
                            }
                        }
                    },
                ) {
                    AggregationSettingsScreen(
                        state = state,
                        onAggregationEnabledChange = {},
                        onAutomaticRecommendationEnabledChange = {},
                        onModeSelected = {},
                        onPresetSelected = {},
                        onDetailedOrderChanged = onDetailedOrderChanged,
                        onMoveCriterion = { _, _ -> },
                        onResetDetailedOrder = {},
                        onHdrOrderChanged = {},
                        onAudioCodecOrderChanged = {},
                        onDismissError = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }
}
