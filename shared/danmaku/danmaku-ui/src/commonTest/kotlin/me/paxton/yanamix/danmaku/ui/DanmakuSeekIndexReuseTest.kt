package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * R7：[DanmakuHostState.seek] 与 [DanmakuHostState.repopulate] 的分工——**只有装载数据重建时间索引**，
 * seek 只换位置、复用同一份已排序、已预计算键的索引（不再对同一份数据重复 `sortedBy` / 错峰 hash）。
 *
 * 复用判据是 [DanmakuHostState.timelineIndex] 的**实例身份**：它由 `repopulate` 装载期构建，seek 不触达该
 * 构建点。这里不引入任何「排序次数计数器」替身——断言的是生产代码里真实的索引持有者。
 *
 * 另外验证 `seek` 与「用同一份数据 repopulate 到同一位置」得到同一可见集合/轨道/入场时间，以及 seek 清旧
 * 提示横幅（切 seek 后不留上一次匹配的残留）。
 *
 * 本文件引用的 `seek`/`timelineIndex` 由 R7 引入，故在引入前的基线上只能编译失败（编译红不计行为红）；
 * 行为红由 `DanmakuSeekBackfillTest` 与 `DanmakuTimelineIndexTest` 承担。
 */
class DanmakuSeekIndexReuseTest {

    private fun rolling(id: String, time: Long, text: String = id) = Danmaku(
        id = id, providerId = "r7", playTimeMs = time,
        color = 0xFFFFFF, text = text, location = DanmakuLocation.ROLLING,
    )

    private fun fixed(id: String, time: Long) = Danmaku(
        id = id, providerId = "r7", playTimeMs = time,
        color = 0xFFFFFF, text = id, location = DanmakuLocation.TOP,
    )

    private fun scene(): List<Danmaku> = listOf(
        rolling("a", 5_000L, "alpha"),
        fixed("b", 9_000L),
        rolling("c", 20_000L, "gamma"),
        fixed("d", 25_000L),
    )

    private fun state(): DanmakuHostState = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
        setWidthMeasurer { text -> text.length * 12f }
        setHostSize(1920f, 1080f, 1f)
    }

    private fun DanmakuHostState.at(ms: Long) = tick(1_000_000_000L + ms * 1_000_000L)

    private fun DanmakuHostState.ids(): List<String> = visibleDanmaku.map { it.danmaku.id }

    @Test
    fun seek_reusesTheTimelineIndexBuiltWhenTheDataWasLoaded() {
        val state = state()
        state.repopulate(scene(), 0L)
        val installed = state.timelineIndex
        assertTrue(installed.size == scene().size, "装载后索引应包含全部已装载条目")

        state.seek(25_000L)
        assertSame(installed, state.timelineIndex, "seek 只换位置，复用同一索引实例")
        state.seek(0L)
        state.seek(25_000L)
        assertSame(installed, state.timelineIndex, "反复 seek（含反向）仍复用同一索引实例")
    }

    @Test
    fun repopulate_rebuildsTheTimelineIndex_becauseItInstallsNewData() {
        val state = state()
        state.repopulate(scene(), 0L)
        val first = state.timelineIndex
        state.repopulate(scene(), 0L)
        assertNotSame(first, state.timelineIndex, "装载（换数据）才重建索引；即使内容相同也是新一次装载")
        assertEquals(scene().size, state.timelineIndex.size)
    }

    @Test
    fun seek_matchesRepopulateAtTheSamePosition_onTheSameData() {
        val viaRepopulate = state().apply {
            repopulate(scene(), 25_000L)
            setPaused(false)
            at(25_000L)
        }
        val viaSeek = state().apply {
            repopulate(scene(), 0L)
            setPaused(false)
            at(0L)
            seek(25_000L)
            at(25_000L)
        }
        assertEquals(viaRepopulate.ids(), viaSeek.ids(), "seek 与同位置装载应得到同一可见集合")
        assertEquals(
            viaRepopulate.visibleDanmaku.map { it.track },
            viaSeek.visibleDanmaku.map { it.track },
            "seek 与同位置装载应得到同一轨道分配",
        )
        assertEquals(
            viaRepopulate.visibleDanmaku.map { it.entryTimeMs },
            viaSeek.visibleDanmaku.map { it.entryTimeMs },
            "seek 与同位置装载应得到同一入场时间",
        )
    }

    @Test
    fun seek_clearsTheNoticeLeftByThePreviousMatch() {
        val state = state()
        state.repopulate(scene(), 0L)
        state.showNotice("已装载 4 条弹幕")
        assertEquals("已装载 4 条弹幕", state.notice)

        state.seek(5_000L)
        assertEquals(null, state.notice, "seek 与切集一样清除上一次匹配残留的提示横幅")
    }

    @Test
    fun seek_beforeAnyDataWasLoaded_clearsTheVisibleSetWithoutFailing() {
        // 索引为空（尚未装载 / Loading 已清空）时的 seek 语义等同「清空当前画面」。
        val state = state()
        state.showNotice("已装载 0 条弹幕")
        state.seek(10_000L)
        assertTrue(state.visibleDanmaku.isEmpty(), "未装载数据的 seek 不发射任何条目")
        assertEquals(null, state.notice)
        assertEquals(0, state.timelineIndex.size)
    }
}
