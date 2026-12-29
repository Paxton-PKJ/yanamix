package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * R7 复审：**无真实几何**（Host 尚未画过第一帧，hostWidth<=0）时的历史回补。
 *
 * 旧实现把「无几何」直接当作「无回补」并声称「正常事件顺序下 draw 早于 SeekCompleted，故该分支不在生产
 * 路径上」。新 API（`seek` 在已装载数据上换位置）允许 seek/repopulate 早于首次布局——该假设不成立，静默按
 * 「无回补」处理会**丢掉仍应在屏的历史弹幕**。
 *
 * 修正设计：无几何时**推迟**历史回补（记 pending），拿到有效尺寸后的**下一 tick**按当前时钟实际位置执行一次；
 * 此前不预测量、不占轨、不消耗游标伪装完成；`setHostSize` 只更新几何、不修改可见集合。再次 seek 或新数据
 * 装载替换/清除旧 pending；首次 `enterFromRightEdge` 仍不回补过去条目。
 *
 * 断言只证明离线状态行为（可见集合 / 测宽次数 / 索引实例身份），不证明真实帧节奏或用户观感。文本宽度由确定性
 * 测量器注入（合成宽度），不调用真实字体栅格。
 */
class DanmakuSeekDeferredBackfillTest {

    private val wideText = "a-very-wide-danmaku"

    /** 合成宽度：超长条目 7200px，其余按每字符 12px。 */
    private fun widthOf(text: String): Float = if (text == wideText) 7200f else text.length * 12f

    private fun rolling(id: String, time: Long, text: String = id) = Danmaku(
        id = id, providerId = "r7r", playTimeMs = time,
        color = 0xFFFFFF, text = text, location = DanmakuLocation.ROLLING,
    )

    private fun fixed(id: String, time: Long, location: DanmakuLocation = DanmakuLocation.TOP) = Danmaku(
        id = id, providerId = "r7r", playTimeMs = time,
        color = 0xFFFFFF, text = id, location = location,
    )

    /** 只注入测量器、**不**调 setHostSize：hostWidth 保持 0，模拟「首次布局前」。 */
    private fun stateBeforeFirstLayout(): DanmakuHostState =
        DanmakuHostState(DanmakuMotionMode.BOTH).apply { setWidthMeasurer(::widthOf) }

    private fun DanmakuHostState.at(ms: Long) = tick(1_000_000_000L + ms * 1_000_000L)

    private fun DanmakuHostState.ids(): List<String> = visibleDanmaku.map { it.danmaku.id }

    @Test
    fun seekBeforeFirstLayout_defersBackfill_untilGeometryArrives() {
        var measurements = 0
        val state = stateBeforeFirstLayout().apply { setWidthMeasurer { text -> measurements++; widthOf(text) } }
        val wide = rolling("wide", 0L, wideText) // 有效入场 ≈ 0ms，宽 7200 → 1920 宽 host 上整条过屏约 38s

        state.repopulate(listOf(wide), 0L)
        state.seek(25_000L) // 首次布局前的 seek：必须推迟回补，而不是静默不回补
        state.setPaused(false)
        state.at(25_000L) // 仍无几何：不发射、不回补

        assertTrue(state.visibleDanmaku.isEmpty(), "尚无几何时不发射、不回补（不消耗游标伪装完成）")
        assertEquals(0, measurements, "尚无几何时不预测量过往文本")

        state.setHostSize(1920f, 1080f, 1f)
        assertTrue(state.visibleDanmaku.isEmpty(), "setHostSize 只更新几何，不修改可见集合、不做全量回补")

        state.at(25_000L) // 几何就绪后的下一 tick：按当前时钟位置执行一次回补
        assertEquals(
            listOf("wide"),
            state.ids(),
            "拿到有效尺寸后的下一 tick 应回补仍应在屏内的超长历史滚动弹幕",
        )
        assertTrue(measurements > 0, "回补按真实宽度测量在途判定")
    }

    @Test
    fun pausedAfterGeometryReady_staysFrozen_thenBackfillsOnResumeAtCurrentAnchor() {
        val state = stateBeforeFirstLayout() // 默认 paused = true
        val wide = rolling("wide", 0L, wideText)
        state.repopulate(listOf(wide), 0L)
        state.seek(25_000L) // pending（无几何），保持暂停
        state.setHostSize(1920f, 1080f, 1f) // 尺寸就绪，但仍暂停

        state.at(25_000L)
        assertTrue(state.visibleDanmaku.isEmpty(), "尺寸就绪但暂停时仍冻结，不回补")

        state.setPaused(false)
        state.at(25_000L)
        assertEquals(listOf("wide"), state.ids(), "恢复后按当前锚点回补历史")
    }

    @Test
    fun secondSeekBeforeLayout_replacesThePendingBackfillPosition() {
        val state = stateBeforeFirstLayout()
        val data = listOf(fixed("early", 1_000L), fixed("late", 30_000L))
        state.repopulate(data, 0L)
        state.seek(40_000L) // pending @40000：此处两条 fixed 均已过 dwell
        state.seek(2_000L) // 第二次 seek 替换 pending：@2000 时 early 仍在 dwell 内
        state.setHostSize(1920f, 1080f, 1f)
        state.setPaused(false)
        state.at(2_000L)

        assertEquals(
            listOf("early"),
            state.ids(),
            "第二次 seek 的 pending 应取代第一次：按 2000 回补仍在 dwell 内的 fixed，而不是沿用 40000（应为空）",
        )
    }

    @Test
    fun newDataLoadBeforeLayout_replacesThePendingBackfillData() {
        val state = stateBeforeFirstLayout()
        state.repopulate(listOf(fixed("first", 1_000L)), 0L)
        state.seek(2_000L) // pending（数据 = first）
        state.repopulate(listOf(fixed("second", 39_000L)), 40_000L) // 换数据：pending 与数据一并被替换
        state.setHostSize(1920f, 1080f, 1f)
        state.setPaused(false)
        state.at(40_000L)

        assertEquals(listOf("second"), state.ids(), "新数据装载取代旧 pending 与旧数据：按 40000 回补 second")
    }

    @Test
    fun enterFromRightEdge_clearsPending_neverBackfillsHistory_evenWhenGeometryArrivesLate() {
        val state = stateBeforeFirstLayout()
        val data = listOf(rolling("past", 2_000L, "past-text"), fixed("future", 30_000L))
        state.repopulate(data, 0L)
        state.seek(25_000L) // 先制造一个 pending
        state.repopulate(data, 25_000L, enterFromRightEdge = true) // 首次从右缘：清除 pending、不回补过去
        state.setHostSize(1920f, 1080f, 1f)
        state.setPaused(false)
        state.at(25_000L)

        assertTrue(
            state.visibleDanmaku.isEmpty(),
            "首次从右缘装载清除旧 pending：几何迟到也不回补当前位置之前的条目",
        )
    }

    @Test
    fun seekAfterGeometry_stillReusesTheTimelineIndex_acrossRepeatedSeeks() {
        val state = stateBeforeFirstLayout().apply { setHostSize(1920f, 1080f, 1f) }
        state.repopulate(listOf(rolling("a", 5_000L, "alpha"), fixed("b", 25_000L)), 0L)
        val index = state.timelineIndex

        state.seek(10_000L)
        state.seek(25_000L)
        assertSame(index, state.timelineIndex, "有几何时的 seek（含二次 seek）仍复用装载期索引，不重建")
    }
}
