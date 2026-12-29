package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * R4（A5）：空轨以**明确空闲语义**表示，支持负有效入场时间。
 *
 * 有效入场时间 = playTime + 确定性错峰 + `globalOffsetMs`，三者都可产生负值（负全局偏移、起始错峰、seek
 * 历史回补）。[TrackAllocator] 原先把空轨 tail 记为 `0`，`entryTimeMs >= tail` 便把负有效入场（如 -500）
 * 误判「轨道不空闲」而丢弃整条（见 implementation-audit.md A5）。本步把空轨表示为哨兵
 * [TrackAllocator.FREE]（`Long.MIN_VALUE`），**不改变**任何 tail 判据（仍 `entry >= tail`）、不钳制 offset
 * 或错峰：等边界复用、正时间、`book`/`reset`、三 location 语义全部保持。
 *
 * 断言只证明离线状态/分配行为（可见集合、轨道、入场时间），不证明真实帧节奏或用户观感。
 */
class TrackAllocatorNegativeTimeTest {

    private val allLocations = listOf(
        DanmakuLocation.ROLLING,
        DanmakuLocation.TOP,
        DanmakuLocation.BOTTOM,
    )

    private fun top(id: String, time: Long) = Danmaku(
        id = id, providerId = "r4", playTimeMs = time,
        color = 0xFFFFFF, text = id, location = DanmakuLocation.TOP,
    )

    // ---- TrackAllocator 单元：三 location 负有效入场 ----

    @Test
    fun negativeEntry_onEmptyTracks_isAllocatable_acrossAllLocations() {
        for (location in allLocations) {
            val allocator = TrackAllocator(3)
            // 空轨明确空闲：负有效入场看到最低空闲轨，且可分配（不被 0 误拒）。
            assertEquals(0, allocator.findAvailableTrack(location, entryTimeMs = -500L), "$location 空轨对负入场空闲")
            assertEquals(0, allocator.allocate(location, entryTimeMs = -500L, durationMs = 5000L))
            // 同轨占用登记为 entry+duration：-500+5000=4500；-1 早于它 → 次低轨仍空闲（负入场可见）。
            assertEquals(1, allocator.findAvailableTrack(location, entryTimeMs = -1L))
            assertEquals(1, allocator.allocate(location, entryTimeMs = -100L, durationMs = 5000L))
            // 到 tail 边界（entry >= tail）即可复用最低轨。
            assertEquals(0, allocator.allocate(location, entryTimeMs = 4500L, durationMs = 1000L))
        }
    }

    @Test
    fun findAvailableTrack_treatsNegativeEntryAsFreeUntilBooked() {
        for (location in allLocations) {
            val allocator = TrackAllocator(1)
            assertEquals(0, allocator.findAvailableTrack(location, entryTimeMs = -500L))
            // 预订一条负有效入场的占用：tail = -500 + 2000 = 1500。
            allocator.book(location, track = 0, entryTimeMs = -500L, durationMs = 2000L)
            assertEquals(-1, allocator.findAvailableTrack(location, entryTimeMs = -400L), "$location 负 tail 已登记 → 该轨不空闲")
            assertEquals(0, allocator.findAvailableTrack(location, entryTimeMs = 1500L), "$location 到 tail 边界可复用")
        }
    }

    @Test
    fun book_negativeTail_isHonored_andNeverShortenedByEarlierBooking() {
        // 真正的负 tail：entry + duration < 0（-5000 + 2000 = -3000）。
        val negative = TrackAllocator(1)
        negative.book(DanmakuLocation.ROLLING, track = 0, entryTimeMs = -5000L, durationMs = 2000L)
        assertEquals(0, negative.findAvailableTrack(DanmakuLocation.ROLLING, entryTimeMs = -2000L), "负 tail(-3000) 使 -2000 可复用该轨")
        assertEquals(-1, negative.findAvailableTrack(DanmakuLocation.ROLLING, entryTimeMs = -4000L), "-4000 早于负 tail(-3000) → 不空闲")

        // 取较大 tail：更早的 book 不缩短已登记的更晚 tail。
        val allocator = TrackAllocator(1)
        allocator.book(DanmakuLocation.ROLLING, track = 0, entryTimeMs = -500L, durationMs = 5000L) // tail = 4500
        allocator.book(DanmakuLocation.ROLLING, track = 0, entryTimeMs = -5000L, durationMs = 100L) // tail = -4900 → keep 4500
        assertEquals(-1, allocator.findAvailableTrack(DanmakuLocation.ROLLING, entryTimeMs = 4000L), "更早的 book 不应缩短已登记的更晚 tail")
        assertEquals(0, allocator.findAvailableTrack(DanmakuLocation.ROLLING, entryTimeMs = 4500L))
    }

    @Test
    fun reset_returnsTracksToExplicitFree_forNegativeEntries() {
        for (location in allLocations) {
            val allocator = TrackAllocator(2)
            allocator.allocate(location, entryTimeMs = -500L, durationMs = 5000L)
            allocator.allocate(location, entryTimeMs = -400L, durationMs = 5000L)
            assertEquals(-1, allocator.findAvailableTrack(location, entryTimeMs = 0L))
            allocator.reset()
            // reset 后重新回到「明确空闲」：负有效入场再次可用。
            assertEquals(0, allocator.findAvailableTrack(location, entryTimeMs = -500L))
            assertEquals(0, allocator.allocate(location, entryTimeMs = -500L, durationMs = 1000L))
        }
    }

    @Test
    fun equalTailBoundary_andOrdinaryPositiveTime_areUnchanged() {
        // 正时间对照：语义与负时间一致（tail 等边界可复用），证明哨兵只影响「空轨」而不改判据。
        val allocator = TrackAllocator(2)
        allocator.allocate(DanmakuLocation.TOP, entryTimeMs = 1000L, durationMs = 2000L) // tail 3000
        assertEquals(1, allocator.allocate(DanmakuLocation.TOP, entryTimeMs = 2000L, durationMs = 1000L))
        assertEquals(0, allocator.allocate(DanmakuLocation.TOP, entryTimeMs = 3000L, durationMs = 1000L), "tail 等边界（entry==tail）可复用")
    }

    // ---- Host 层：globalOffsetMs = -1000、TOP playTime 500、seek 到 0 的实际反例 ----

    private fun state(): DanmakuHostState = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
        setWidthMeasurer { 120f }
        setHostSize(1920f, 1080f, 1f)
    }

    private fun DanmakuHostState.at(ms: Long) = tick(1_000_000_000L + ms * 1_000_000L)

    @Test
    fun seekBackfill_negativeEffectiveEntry_isEmitted() {
        val s = state()
        s.updateConfig(s.config.copy(globalOffsetMs = -1000L))
        // seek 历史回补（enterFromRightEdge=false）：TOP 500 − offset 1000 = 有效入场 -500，仍在 dwell 内。
        s.repopulate(listOf(top("neg", 500L)), 0L)
        s.setPaused(false)
        s.at(0)
        assertEquals(listOf("neg"), s.visibleDanmaku.map { it.danmaku.id }, "负有效入场应被发射，而非被空轨 0 误拒")
        assertEquals(-500L, s.visibleDanmaku.single().entryTimeMs, "有效入场 = playTime + offset = 500 - 1000")
    }

    @Test
    fun enterFromRightEdge_stillSkipsPastNegativeEntry() {
        val s = state()
        s.updateConfig(s.config.copy(globalOffsetMs = -1000L))
        // 首次装载语义：从右缘进场时，有效入场 < 当前位置（-500 < 0）的条目仍被跳过，不回补过去。
        s.repopulate(listOf(top("neg", 500L)), 0L, enterFromRightEdge = true)
        s.setPaused(false)
        s.at(0)
        assertTrue(s.visibleDanmaku.isEmpty(), "enterFromRightEdge 不回补过去条目：负有效入场同样被跳过")
    }
}
