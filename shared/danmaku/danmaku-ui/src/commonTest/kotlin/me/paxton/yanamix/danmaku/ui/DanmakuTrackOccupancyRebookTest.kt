package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.TraditionalToSimplified
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * R5（A2/A3/A4）：统一使**占用表与当前幸存可见项一致**。
 *
 * 任何改变占用时长/宽度/轨数/幸存集合的变更（速度、宽高比、字号/区域、字体/繁简测量口径、类型与屏蔽过滤），
 * 都从**空表**按幸存条目**原轨道**重新登记占用，使后续新发射弹幕的 `allocate` 读到正确净空。幸存条目不被
 * 重新 allocate（不换轨、不跳位）。
 *
 * 断言只证明离线状态/分配行为（可见集合、轨道、入场时间），不证明真实帧节奏、真实窗口 resize 事件或用户观感。
 * 真实图形测试（Canvas 绘制）不在本轮运行范围内。
 */
class DanmakuTrackOccupancyRebookTest {

    private fun top(id: String, time: Long) = Danmaku(
        id = id, providerId = "r5", playTimeMs = time,
        color = 0xFFFFFF, text = id, location = DanmakuLocation.TOP,
    )

    private fun rolling(id: String, time: Long, text: String = id) = Danmaku(
        id = id, providerId = "r5", playTimeMs = time,
        color = 0xFFFFFF, text = text, location = DanmakuLocation.ROLLING,
    )

    private fun DanmakuHostState.at(ms: Long) = tick(1_000_000_000L + ms * 1_000_000L)

    private fun DanmakuHostState.ids(): List<String> = visibleDanmaku.map { it.danmaku.id }

    private fun DanmakuHostState.trackOf(id: String): Int = visibleDanmaku.first { it.danmaku.id == id }.track

    private fun state(measurerWidth: Float = 120f, hostWidth: Float = 1920f): DanmakuHostState =
        DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer { measurerWidth }
            setHostSize(hostWidth, 1080f, 1f)
        }

    // ---- A2：速度变化改固定 dwell，占用 tail 随之变化 ----

    @Test
    fun speedDowngrade_rebooksOccupancy_newItemAvoidsCollision() {
        val s = state()
        s.repopulate(listOf(top("old", 0L), top("new", 6000L)), 0L)
        s.setPaused(false)
        s.at(0)
        assertEquals(listOf("old"), s.ids())
        // 减速 1→0.5：固定 dwell 5000→10000，old 应占用 track0 到 10000。
        s.updateConfig(s.config.copy(speed = 0.5f))
        s.at(6000)
        assertEquals(listOf("old", "new"), s.ids())
        assertEquals(1, s.trackOf("new"), "减速后 old 的净空延长，new 不应继续挤占同轨")
    }

    @Test
    fun speedUpgrade_releasesStaleTail_newItemNotWronglyRejected() {
        val s = state()
        s.repopulate(listOf(top("old", 0L), top("new", 3000L)), 0L)
        s.setPaused(false)
        s.at(0)
        assertEquals(listOf("old"), s.ids())
        // 提速 1→2：dwell 5000→2500，old 在 3000 前已过期；其占用 tail 也应缩短，否则 new 被旧 tail 误拒。
        s.updateConfig(s.config.copy(speed = 2f))
        s.at(3000)
        assertEquals(listOf("new"), s.ids(), "old 已过期，new 应被发射（不被陈旧 tail 拒绝）")
        assertEquals(0, s.trackOf("new"), "提速缩短旧占用，new 应可用原轨")
    }

    // ---- A3：宽高比（P 空间 hostWidth）变化改滚动净空 ----

    @Test
    fun aspectRatioNarrowing_rebooksRollingClearance_newItemUsesFreeTrack() {
        // 大宽度使净空差异显著；两条 rolling 的有效入场差落在「变窄前可同轨、变窄后必须分轨」的窗口。
        val s = state(measurerWidth = 1200f)
        s.repopulate(listOf(rolling("old", 0L), rolling("new", 8000L)), 0L)
        s.setPaused(false)
        s.at(0)
        s.at(2000) // old 已入场（有效入场落在 [-1000,1000)），new（>=7000）尚未
        assertEquals(listOf("old"), s.ids())
        assertEquals(0, s.trackOf("old"))
        // 1920×1080 → 960×1080：P 空间高不变（=1080），宽减半 → pxPerSec 减半 → 滚动净空时长加倍。
        s.setHostSize(960f, 1080f, 1f)
        s.at(9050)
        assertEquals(listOf("old", "new"), s.ids())
        assertEquals(1, s.trackOf("new"), "变窄后 old 的右缘净空变长，new 应改用空闲轨（否则重叠）")
    }

    // ---- A4：屏蔽 / 类型过滤移除条目后释放其轨道占用 ----

    @Test
    fun blockPredicateRemoval_releasesTrack_newItemUsesReleasedTrack() {
        val s = state()
        s.repopulate(listOf(top("old", 0L), top("new", 1000L)), 0L)
        s.setPaused(false)
        s.at(0)
        assertEquals(listOf("old"), s.ids())
        s.setBlockPredicate { it.id == "old" }
        assertTrue(s.visibleDanmaku.isEmpty(), "命中屏蔽的已显示条目立即移除")
        s.at(1000)
        assertEquals(listOf("new"), s.ids())
        assertEquals(0, s.trackOf("new"), "被移除条目的轨道占用应立即释放，而非留作幽灵预订")
    }

    @Test
    fun disablingType_releasesRemovedOccupancy_soReenabledItemUsesTrack0() {
        val s = state()
        s.repopulate(listOf(top("a", 0L), top("b", 1000L)), 0L)
        s.setPaused(false)
        s.at(0)
        assertEquals(listOf("a"), s.ids())
        s.updateConfig(s.config.copy(allowTop = false))
        assertTrue(s.visibleDanmaku.isEmpty())
        s.updateConfig(s.config.copy(allowTop = true))
        s.at(1000)
        assertEquals(listOf("b"), s.ids())
        assertEquals(0, s.trackOf("b"), "被移除类型的占用在同一次重登记中释放")
    }

    // ---- 保持性：重建按原轨重订，不重新分配、保留未来预订 ----

    @Test
    fun rebook_keepsSurvivingTracks_neverReallocates() {
        val s = state()
        s.repopulate(listOf(top("a", 0L), top("b", 100L), top("c", 200L)), 0L)
        s.setPaused(false)
        s.at(0)
        s.at(200)
        assertEquals(listOf("a", "b", "c"), s.ids())
        assertEquals(listOf(0, 1, 2), s.visibleDanmaku.map { it.track })
        s.updateConfig(s.config.copy(speed = 0.5f)) // 触发重建
        assertEquals(listOf("a", "b", "c"), s.ids())
        assertEquals(listOf(0, 1, 2), s.visibleDanmaku.map { it.track }, "重建按原轨重订，不重新分配、不跳轨")
    }

    @Test
    fun rebook_preservesLookAheadFutureBookings() {
        // fut 在 look-ahead 内被「预告」发射（entry 1000 > 当前位置 950，尚未到入场点），其占用仍是未来预订。
        val s = state()
        s.repopulate(listOf(top("fut", 1000L), top("later", 1500L)), 0L)
        s.setPaused(false)
        s.at(0) // 锚定帧（首个 tick 只建 wall 锚点、位置停在复锚点 0）
        s.at(950)
        assertEquals(listOf("fut"), s.ids())
        assertEquals(1000L, s.visibleDanmaku.single().entryTimeMs)
        s.updateConfig(s.config.copy(speed = 0.5f)) // 重建：fut 的未到入场预订不得被丢弃
        s.at(1450)
        assertEquals(listOf("fut", "later"), s.ids())
        assertEquals(1, s.trackOf("later"), "重建保留 fut 的未来预订 → later 到次轨")
    }

    @Test
    fun fontScaleChange_rebuildsTrackCount_andPreservesSurvivors() {
        val s = state()
        s.repopulate(listOf(top("a", 0L)), 0L)
        s.setPaused(false)
        s.at(0)
        val before = s.visibleDanmaku.single()
        assertEquals(0, before.track)
        // 字号 ×2：trackHeight (24×2+4) → 轨数变少；幸存者按原轨重订，不换轨、不换实例。
        s.updateConfig(s.config.copy(fontScale = 2f))
        assertSame(before, s.visibleDanmaku.single(), "字号变化不重分配（同一 ActiveDanmaku 实例）")
        assertEquals(0, s.visibleDanmaku.single().track)
        assertEquals(0L, s.visibleDanmaku.single().entryTimeMs)
    }

    // ---- 宽度测量口径变化（字体/粗体经新 measurer；繁简经 displayText）改滚动净空 ----

    @Test
    fun widthMeasurerChange_rebooksRollingOccupancy() {
        val s = state(measurerWidth = 120f)
        s.repopulate(listOf(rolling("old", 0L), rolling("new", 4000L)), 0L)
        s.setPaused(false)
        s.at(0)
        s.at(2000)
        assertEquals(listOf("old"), s.ids())
        assertEquals(0, s.trackOf("old"))
        // 模拟字体/粗体变更后重建的测量闭包：宽度 120→5000 → 滚动净空 (width+gap)/pxPerSec 变长。
        s.setWidthMeasurer { 5000f }
        s.at(5050)
        assertEquals(listOf("old", "new"), s.ids())
        assertEquals(1, s.trackOf("new"), "新测量口径下 old 净空更长，new 应改用空闲轨")
    }

    @Test
    fun convertToSimplifiedChange_rebooksRollingOccupancy() {
        val raw = "彈彈彈"
        val simplified = TraditionalToSimplified.convert(raw)
        assertTrue(simplified != raw, "夹具要求该文本可繁转简，否则测宽不变化")
        val s = DanmakuHostState(DanmakuMotionMode.BOTH)
        // 测宽按实际绘制文本：繁体 120，简体 5000（放大滚动净空差异）。
        s.setWidthMeasurer { text -> if (text == simplified) 5000f else 120f }
        s.setHostSize(1920f, 1080f, 1f)
        s.repopulate(listOf(rolling("old", 0L, raw), rolling("new", 4000L, raw)), 0L)
        s.setPaused(false)
        s.at(0)
        s.at(2000)
        assertEquals(listOf("old"), s.ids())
        // 开启繁转简：测量文本由繁转简 → 净空变长 → 占用须按新口径重登记。
        s.updateConfig(s.config.copy(convertToSimplified = true))
        s.at(5050)
        assertEquals(listOf("old", "new"), s.ids())
        assertEquals(1, s.trackOf("new"), "繁简测量口径变化后 old 净空更长，new 应改用空闲轨")
    }
}
