package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * R7：长滚动弹幕的 seek 回补按**真实寿命**判定，而不是固定回看窗口。
 *
 * 历史实现把「回补窗口」写成 `maxLifetimeMs()` = 屏宽两倍宽度换算的时长（1920 宽 / 240px·s⁻¹ 下 24s）。
 * 但一条滚动弹幕的实际过屏时长 = `(hostWidth + **该条实测宽**) / pxPerSec`，输入文本宽度没有上界，故任何
 * 「两倍屏宽」常数都会漏掉更长的条目（见 implementation-audit.md A7）；同一固定窗口还会把**已经过期**的历史
 * 条目重新登记进分配器，占住轨道 tail 与密度名额。
 *
 * 本文件只做两件事：
 * 1. 仍应在途的历史条目必须回补（含超长滚动条目）；
 * 2. 已过期的历史条目必须**不**回补、不占轨道、不占密度。
 *
 * 断言只证明离线状态行为（可见集合 / 轨道 / 入场时间 / 测宽次数），不证明真实帧节奏、真实字体字形或用户观感。
 * 文本宽度由确定性测量器注入（合成宽度，代表算法层输入），不调用真实字体栅格。
 *
 * 用 `repopulate(..., enterFromRightEdge = false)`（默认）驱动回补路径：它与 `seek` 共用同一段回补语义，
 * 区别只在数据来源（见 [DanmakuHostState.seek]）。
 */
class DanmakuSeekBackfillTest {

    private val wideText = "a-very-wide-danmaku"

    /** 合成宽度：超长条目 7200px，其余按每字符 12px。 */
    private fun widthOf(text: String): Float = if (text == wideText) 7200f else text.length * 12f

    private fun rolling(id: String, time: Long, text: String = id) = Danmaku(
        id = id, providerId = "r7", playTimeMs = time,
        color = 0xFFFFFF, text = text, location = DanmakuLocation.ROLLING,
    )

    private fun fixed(id: String, time: Long, location: DanmakuLocation = DanmakuLocation.TOP) = Danmaku(
        id = id, providerId = "r7", playTimeMs = time,
        color = 0xFFFFFF, text = id, location = location,
    )

    private fun state(trackHostHeight: Float = 1080f): DanmakuHostState =
        DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(::widthOf)
            setHostSize(1920f, trackHostHeight, 1f)
        }

    /** 单轨 host（高 28 = 一条轨道），用于观察「历史条目是否占住了轨道」。 */
    private fun singleTrackState(): DanmakuHostState = state(trackHostHeight = 28f)

    private fun DanmakuHostState.at(ms: Long) = tick(1_000_000_000L + ms * 1_000_000L)

    private fun DanmakuHostState.ids(): List<String> = visibleDanmaku.map { it.danmaku.id }

    @Test
    fun wideRollingDanmaku_outlivesTheOldFixedWindow_isBackfilledWhenSeekingBack() {
        // 7200px 文本在 1920 宽 host 上以 240px/s 需要 (1920+7200)/240 = 38s 才整条离屏；25s 时仍在屏内。
        val state = state()
        val wide = rolling("wide", 0L, wideText)
        state.repopulate(listOf(wide), 0L)
        state.setPaused(false)
        state.at(0L) // 锚定帧：pos 0
        state.at(1_000L) // 入场后不久的正常发射帧（有效入场落在 [-1000,1000)）
        assertEquals(listOf("wide"), state.ids(), "超长滚动弹幕应在入场后正常发射")
        state.at(25_000L)
        assertEquals(listOf("wide"), state.ids(), "连续播放 25s 时超长滚动弹幕仍在屏内（整条过屏约 38s）")

        // seek 回同一位置：旧的「两倍屏宽」（24s）固定回看窗口把入场约 0ms 的超长条目排除在游标之外 →
        // 回补不到；按真实宽度判定则应回补到屏幕中段。
        state.repopulate(listOf(wide), 25_000L)
        state.at(25_000L)
        assertEquals(listOf("wide"), state.ids(), "seek 到同位置应按真实宽度回补仍应在屏内的超长滚动弹幕")
    }

    @Test
    fun backfillScan_isNotFooledByAnExpiredNarrowItemInFrontOfALongInFlightOne() {
        // 过去前缀里「更新的窄条已过期、更早的超长条仍在屏内」。任何「按固定时长往回看」或「遇到第一个过期就停」
        // 的扫描都会漏掉后者——把宽度上界换成任意更大的常数也修不好（窄条过期只是因为它自己的宽度小）。
        // 只有按**每条自己的真实宽度**扫过整个过去前缀才能同时得到：超长条回补 + 窄条不回补。
        val state = state()
        val wide = rolling("wide", 0L, wideText) // 有效入场 ≈ 0ms，宽 7200 → 整条过屏约 38s
        val narrow = rolling("narrow", 10_000L, "narrow") // 有效入场 ≈ 10s，宽 72 → 整条过屏约 8.3s
        state.repopulate(listOf(wide, narrow), 25_000L)
        state.setPaused(false)
        state.at(25_000L)
        assertEquals(
            listOf("wide"),
            state.ids(),
            "更早的超长条目仍在屏内时必须回补，即使其后还有一条已过期的窄条",
        )
    }

    @Test
    fun expiredPastFixedDanmaku_isNotBackfilled_soTheTrackIsFreeForTheCurrentItem() {
        // stale 有效入场 2000、dwell 5000 → pos 25000 时早已过期；fresh 有效入场 25000 本帧入场。
        val state = singleTrackState()
        state.repopulate(listOf(fixed("stale", 2_000L), fixed("fresh", 25_000L)), 25_000L)
        state.setPaused(false)
        state.at(25_000L)
        assertEquals(listOf("fresh"), state.ids(), "已过期的历史固定弹幕不应被回补（否则它会占住唯一轨道）")
        assertEquals(0, state.visibleDanmaku.single().track)
    }

    @Test
    fun expiredPastRollingDanmaku_doesNotConsumeTheDensitySlot() {
        // stale 入场落在 [2000,4000)（playTime 3000 ± 确定性错峰），pos 26000 时按真实宽度早已整条离屏
        // （宽 120 → 过屏 8.5s）；fresh 入场落在 [24000,26000) 且必 <= 26050 → 本帧必被发射。
        val state = state().apply { updateConfig(config.copy(densityLimit = 1)) }
        state.repopulate(
            listOf(rolling("stale", 3_000L, "stale-text"), rolling("fresh", 25_000L, "fresh-text")),
            26_000L,
        )
        state.setPaused(false)
        state.at(26_000L)
        assertEquals(listOf("fresh"), state.ids(), "已过期的历史滚动弹幕不应回补并占用本帧的密度名额")
    }

    @Test
    fun pastFixedDanmaku_backfillRange_isHalfOpen_likeItsVisibilityAndTrackEndpoints() {
        // 可见/占用/回收统一为半开区间 [entry, entry+dwell)（R6），回补判定必须用同一端点。
        val item = fixed("top", 1_000L)

        val beforeEndpoint = singleTrackState()
        beforeEndpoint.repopulate(listOf(item), 5_999L) // dwell 端点前 1ms：仍在途 → 回补
        beforeEndpoint.setPaused(false)
        beforeEndpoint.at(5_999L)
        assertEquals(listOf("top"), beforeEndpoint.ids(), "dwell 端点之前的固定弹幕应回补")

        val atEndpoint = singleTrackState()
        atEndpoint.repopulate(listOf(item), 6_000L) // 恰 dwell：半开端点已回收 → 不回补
        atEndpoint.setPaused(false)
        atEndpoint.at(6_000L)
        assertTrue(atEndpoint.visibleDanmaku.isEmpty(), "恰 dwell（半开区间端点）的固定弹幕不应被回补")
    }

    @Test
    fun seekBackfill_measuresInFlightAgainstTheOffsetShiftedEntryTime() {
        // globalOffsetMs=2000 把有效入场从 1000 推到 3000 → 半开可见区间 [3000, 8000)。
        val item = fixed("top", 1_000L)

        val beforeEndpoint = singleTrackState().apply { updateConfig(config.copy(globalOffsetMs = 2_000L)) }
        beforeEndpoint.repopulate(listOf(item), 7_999L) // elapsed 4999 < dwell → 在途 → 回补
        beforeEndpoint.setPaused(false)
        beforeEndpoint.at(7_999L)
        assertEquals(listOf("top"), beforeEndpoint.ids(), "offset 平移后的仍在途条目应回补")
        assertEquals(3_000L, beforeEndpoint.visibleDanmaku.single().entryTimeMs)

        val atEndpoint = singleTrackState().apply { updateConfig(config.copy(globalOffsetMs = 2_000L)) }
        atEndpoint.repopulate(listOf(item), 8_000L) // elapsed 恰 dwell → 半开端点 → 不回补
        atEndpoint.setPaused(false)
        atEndpoint.at(8_000L)
        assertTrue(atEndpoint.visibleDanmaku.isEmpty(), "offset 平移后的恰 dwell 端点同样不回补")
    }

    @Test
    fun firstLoadFromRightEdge_doesNotBackfillNorMeasurePastText() {
        var measurements = 0
        val state = state().apply { setWidthMeasurer { text -> measurements++; widthOf(text) } }
        state.repopulate(
            listOf(rolling("past", 2_000L, "past-text"), fixed("future", 30_000L)),
            25_000L,
            enterFromRightEdge = true,
        )
        state.setPaused(false)
        state.at(25_000L)
        assertEquals(0, measurements, "首次从右缘装载不扫描历史候选，因此不为过往文本测宽")
        assertTrue(state.visibleDanmaku.isEmpty(), "首次装载不回补当前位置之前的条目")

        // 稳定推进到 future 进入前视窗口：只有真正被发射的那一条被测宽，过往文本始终不参与。
        state.at(29_950L) // 前视窗口末端 30000 ≥ 入场 30000
        assertEquals(listOf("future"), state.ids(), "到达入场时刻的条目照常从右缘发射")
        assertEquals(1, measurements, "稳定播放只测真正进入发射窗口的条目，不新增对过往/未到文本的测量")
    }

    @Test
    fun repeatedSeeksToTheSamePosition_fromEitherDirection_produceTheSameTimelineState() {
        val list = listOf(
            rolling("a", 5_000L, "alpha"),
            fixed("b", 9_000L),
            rolling("c", 20_000L, "gamma"),
            fixed("d", 25_000L),
        )
        val fresh = state().apply {
            repopulate(list, 25_000L)
            setPaused(false)
            at(25_000L)
        }
        val travelled = state().apply {
            repopulate(list, 25_000L)
            setPaused(false)
            at(25_000L)
        }
        assertEquals(fresh.ids(), travelled.ids())

        // 反向 seek 到 0 再回到 25_000：结果应与直接落在同一位置一致（含轨道与入场时间）。
        travelled.repopulate(list, 0L)
        travelled.at(0L)
        travelled.repopulate(list, 25_000L)
        travelled.at(25_000L)
        assertEquals(fresh.ids(), travelled.ids(), "同一位置的前后 seek 应得到同一时间轴状态")
        assertEquals(
            fresh.visibleDanmaku.map { it.track },
            travelled.visibleDanmaku.map { it.track },
            "同一位置的轨道分配应稳定",
        )
        assertEquals(
            fresh.visibleDanmaku.map { it.entryTimeMs },
            travelled.visibleDanmaku.map { it.entryTimeMs },
            "同一位置的入场时间应稳定",
        )
    }
}
