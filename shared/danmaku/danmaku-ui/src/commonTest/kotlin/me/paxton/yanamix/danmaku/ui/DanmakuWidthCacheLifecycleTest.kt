package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * R9（缓存生命周期）：实测宽度缓存（[DanmakuHostState] 的 baseWidthCache）随**数据世代**失效。
 *
 * - 装载新一批数据（[DanmakuHostState.repopulate]）时释放上一批的实测宽度，同一文本不能被当成「已在缓存里」而
 *   跳过测量——否则同一个 State 切多集只会不断累积旧集文本宽度（见 implementation-audit.md P2 的持有生命周期）；
 * - 在同一份数据上换位置（[DanmakuHostState.seek]）保留缓存，不重复测宽；
 * - 清缓存是**懒失效**：装载本身不预先重测整集，只有后续真正访问到的文本才重测（不要求字体/配置不变时重复测全量）。
 *
 * 断言只统计注入测量器的**真实调用次数**，不测帧耗时；不引入任何容量/年龄/周期阈值。
 */
class DanmakuWidthCacheLifecycleTest {

    private fun top(id: String, time: Long, text: String) = Danmaku(
        id = id, providerId = "r9", playTimeMs = time,
        color = 0xFFFFFF, text = text, location = DanmakuLocation.TOP,
    )

    private fun state(onMeasure: () -> Unit): DanmakuHostState =
        DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer { text -> onMeasure(); text.length * 12f }
            setHostSize(1920f, 1080f, 1f)
        }

    private fun DanmakuHostState.at(ms: Long) = tick(1_000_000_000L + ms * 1_000_000L)

    @Test
    fun loadingNewData_releasesThePreviousBatchMeasuredWidths() {
        var measurements = 0
        val state = state { measurements++ }
        // 两批数据含**同一文本**：若新数据复用上一批的宽度缓存，第二次发射就不会再测。
        val batchA = listOf(top("a", 0L, "shared-text"))
        val batchB = listOf(top("b", 0L, "shared-text"))

        state.repopulate(batchA, 0L)
        state.setPaused(false)
        state.at(0L)
        assertEquals(1, measurements, "首次装载后发射该文本一次")

        state.repopulate(batchB, 0L)
        assertEquals(1, measurements, "装载本身不预测量（懒失效），故此处不新增测量")

        state.at(0L)
        assertEquals(2, measurements, "新一批数据不得复用上一批数据的实测宽度")
    }

    @Test
    fun seekingWithinTheSameData_reusesTheMeasuredWidths() {
        var measurements = 0
        val state = state { measurements++ }
        val batch = listOf(top("a", 0L, "shared-text"))
        state.repopulate(batch, 0L)
        state.setPaused(false)
        state.at(0L)
        assertEquals(1, measurements)

        // 同一份数据换位置：可见集合清空并重新回补，但宽度缓存保留 → 命中缓存、不重测。
        state.seek(3_000L)
        state.at(3_000L)
        assertEquals(1, measurements, "seek 应复用同一份数据已测得的宽度")
        assertEquals(listOf("a"), state.visibleDanmaku.map { it.danmaku.id })
    }
}
