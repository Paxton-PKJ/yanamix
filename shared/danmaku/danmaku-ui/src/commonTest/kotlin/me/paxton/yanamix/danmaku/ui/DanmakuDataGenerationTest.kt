package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * R9（数据世代）：[DanmakuHostState.dataGeneration] 是「这还是一批数据吗」的可观察量，**只在装载新数据
 * （[DanmakuHostState.repopulate]）时递增，换位置（[DanmakuHostState.seek]）不增**。[DanmakuHost] 把它作为
 * 渲染布局缓存 `remember` key 的一部分，使切集/重新匹配释放上一批数据的布局缓存，而拖进度条保留缓存。
 *
 * 它不是容量/年龄/周期阈值：只表达数据批次身份，不触发任何主动回收策略。
 *
 * 本文件引用的 `dataGeneration` 由 R9 引入，故在引入前的基线上只能编译失败（编译红不计行为红）；本步的行为红
 * 由 `DanmakuWidthCacheLifecycleTest.loadingNewData_releasesThePreviousBatchMeasuredWidths` 承担。
 */
class DanmakuDataGenerationTest {

    private fun top(id: String, time: Long) = Danmaku(
        id = id, providerId = "r9", playTimeMs = time,
        color = 0xFFFFFF, text = id, location = DanmakuLocation.TOP,
    )

    private fun state(): DanmakuHostState = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
        setWidthMeasurer { text -> text.length * 12f }
        setHostSize(1920f, 1080f, 1f)
    }

    @Test
    fun dataGeneration_advancesOnDataInstallOnly() {
        val state = state()
        val initial = state.dataGeneration

        state.repopulate(listOf(top("a", 0L)), 0L)
        val afterFirstInstall = state.dataGeneration
        assertTrue(afterFirstInstall > initial, "装载数据应递增数据世代")

        state.seek(1_000L)
        state.seek(0L)
        assertEquals(afterFirstInstall, state.dataGeneration, "seek 只换位置，不递增数据世代")

        state.repopulate(listOf(top("b", 1_000L)), 0L)
        assertTrue(state.dataGeneration > afterFirstInstall, "再次装载（含切集/重新匹配）应递增数据世代")
    }

    @Test
    fun dataGeneration_advancesEvenForTheEmptyInstallUsedWhenClearingOnLoad() {
        // Loading 路径用 repopulate(emptyList(), 0) 清场：它同样是一次数据安装，故同样开新世代。
        val state = state()
        state.repopulate(listOf(top("a", 0L)), 0L)
        val afterData = state.dataGeneration
        state.repopulate(emptyList(), 0L)
        assertTrue(state.dataGeneration > afterData, "清场装载也递增数据世代")
        assertEquals(0, state.timelineIndex.size)
    }
}
