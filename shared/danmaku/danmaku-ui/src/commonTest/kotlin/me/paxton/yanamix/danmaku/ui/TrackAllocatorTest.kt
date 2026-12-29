package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals

class TrackAllocatorTest {

    @Test
    fun allocate_returns_first_available_track() {
        val allocator = TrackAllocator(4)
        val track = allocator.allocate(DanmakuLocation.ROLLING, entryTimeMs = 0L, durationMs = 1000L)
        assertEquals(0, track)
    }

    @Test
    fun allocate_avoids_occupied_track() {
        val allocator = TrackAllocator(4)
        allocator.allocate(DanmakuLocation.ROLLING, entryTimeMs = 0L, durationMs = 1000L)
        val second = allocator.allocate(DanmakuLocation.ROLLING, entryTimeMs = 500L, durationMs = 1000L)
        assertEquals(1, second)
    }

    @Test
    fun allocate_reuses_track_after_expiry() {
        val allocator = TrackAllocator(4)
        allocator.allocate(DanmakuLocation.ROLLING, entryTimeMs = 0L, durationMs = 1000L)
        val reused = allocator.allocate(DanmakuLocation.ROLLING, entryTimeMs = 1000L, durationMs = 500L)
        assertEquals(0, reused)
    }

    @Test
    fun allocate_returns_negative_when_full() {
        val allocator = TrackAllocator(2)
        allocator.allocate(DanmakuLocation.ROLLING, entryTimeMs = 0L, durationMs = 5000L)
        allocator.allocate(DanmakuLocation.ROLLING, entryTimeMs = 0L, durationMs = 5000L)
        val overflow = allocator.allocate(DanmakuLocation.ROLLING, entryTimeMs = 1000L, durationMs = 5000L)
        assertEquals(-1, overflow)
    }

    @Test
    fun allocate_tracks_independent_per_location() {
        val allocator = TrackAllocator(2)
        allocator.allocate(DanmakuLocation.ROLLING, entryTimeMs = 0L, durationMs = 5000L)
        allocator.allocate(DanmakuLocation.ROLLING, entryTimeMs = 0L, durationMs = 5000L)

        val topTrack = allocator.allocate(DanmakuLocation.TOP, entryTimeMs = 0L, durationMs = 3000L)
        assertEquals(0, topTrack)

        val bottomTrack = allocator.allocate(DanmakuLocation.BOTTOM, entryTimeMs = 0L, durationMs = 3000L)
        assertEquals(0, bottomTrack)
    }

    @Test
    fun reset_clears_all_tails() {
        val allocator = TrackAllocator(2)
        allocator.allocate(DanmakuLocation.ROLLING, entryTimeMs = 0L, durationMs = 10000L)
        allocator.allocate(DanmakuLocation.ROLLING, entryTimeMs = 0L, durationMs = 10000L)
        allocator.allocate(DanmakuLocation.TOP, entryTimeMs = 0L, durationMs = 10000L)

        allocator.reset()

        val track = allocator.allocate(DanmakuLocation.ROLLING, entryTimeMs = 0L, durationMs = 1000L)
        assertEquals(0, track)
        val topTrack = allocator.allocate(DanmakuLocation.TOP, entryTimeMs = 0L, durationMs = 1000L)
        assertEquals(0, topTrack)
    }

    // ---- Task 3：findAvailableTrack 只读预检 ----
    // 保持性用例：查询不占用、正式分配顺序仍从低轨起、满轨-1、到 tail 边界可复用、book/reset 生效、
    // location 相互独立。这些断言在实现后即通过（不依赖发射管线接入），属语义保持守卫。

    private val allLocations = listOf(
        DanmakuLocation.ROLLING,
        DanmakuLocation.TOP,
        DanmakuLocation.BOTTOM,
    )

    @Test
    fun findAvailableTrack_reportsFirstFreePerLocation_withoutOccupying() {
        for (location in allLocations) {
            val allocator = TrackAllocator(3)
            // 连续查询都返回首个空轨，且不预订。
            assertEquals(0, allocator.findAvailableTrack(location, entryTimeMs = 0L))
            assertEquals(0, allocator.findAvailableTrack(location, entryTimeMs = 0L))
            // 正式分配顺序不受查询影响：仍从 0、1 起。
            assertEquals(0, allocator.allocate(location, entryTimeMs = 0L, durationMs = 1000L))
            assertEquals(1, allocator.allocate(location, entryTimeMs = 0L, durationMs = 1000L))
            // 已占两轨（tail=1000）：entry=0 → 第 3 轨；entry=1000（到 tail 边界）→ 复用第 0 轨。
            assertEquals(2, allocator.findAvailableTrack(location, entryTimeMs = 0L))
            assertEquals(0, allocator.findAvailableTrack(location, entryTimeMs = 1000L))
        }
    }

    @Test
    fun findAvailableTrack_returnsNegativeWhenFull() {
        val allocator = TrackAllocator(2)
        allocator.allocate(DanmakuLocation.TOP, entryTimeMs = 0L, durationMs = 5000L)
        allocator.allocate(DanmakuLocation.TOP, entryTimeMs = 0L, durationMs = 5000L)
        assertEquals(-1, allocator.findAvailableTrack(DanmakuLocation.TOP, entryTimeMs = 1000L))
        // 到 tail 边界（entryTimeMs >= tail）即可复用。
        assertEquals(0, allocator.findAvailableTrack(DanmakuLocation.TOP, entryTimeMs = 5000L))
    }

    @Test
    fun findAvailableTrack_tracksIndependentPerLocation() {
        val allocator = TrackAllocator(2)
        allocator.allocate(DanmakuLocation.ROLLING, entryTimeMs = 0L, durationMs = 5000L)
        allocator.allocate(DanmakuLocation.ROLLING, entryTimeMs = 0L, durationMs = 5000L)
        // ROLLING 满，但 TOP/BOTTOM 仍空。
        assertEquals(-1, allocator.findAvailableTrack(DanmakuLocation.ROLLING, entryTimeMs = 0L))
        assertEquals(0, allocator.findAvailableTrack(DanmakuLocation.TOP, entryTimeMs = 0L))
        assertEquals(0, allocator.findAvailableTrack(DanmakuLocation.BOTTOM, entryTimeMs = 0L))
    }

    @Test
    fun findAvailableTrack_seesBookedTail_andKeepsLaterTail() {
        val allocator = TrackAllocator(3)
        // book 更晚 tail 后再 book 更早：取较大者，不覆盖更晚占用。
        allocator.book(DanmakuLocation.ROLLING, track = 0, entryTimeMs = 0L, durationMs = 5000L)
        allocator.book(DanmakuLocation.ROLLING, track = 0, entryTimeMs = 0L, durationMs = 2000L)
        // 原轨道被占到 5000：entry=4000 时第 0 轨不可用 → 返回第 1 轨。
        assertEquals(1, allocator.findAvailableTrack(DanmakuLocation.ROLLING, entryTimeMs = 4000L))
        assertEquals(0, allocator.findAvailableTrack(DanmakuLocation.ROLLING, entryTimeMs = 5000L))
        // 越界 track 的 book 不产生占用。
        allocator.book(DanmakuLocation.ROLLING, track = 5, entryTimeMs = 0L, durationMs = 99999L)
        assertEquals(1, allocator.findAvailableTrack(DanmakuLocation.ROLLING, entryTimeMs = 4000L))
    }

    @Test
    fun findAvailableTrack_reflectsReset() {
        val allocator = TrackAllocator(2)
        allocator.allocate(DanmakuLocation.BOTTOM, entryTimeMs = 0L, durationMs = 10000L)
        allocator.allocate(DanmakuLocation.BOTTOM, entryTimeMs = 0L, durationMs = 10000L)
        assertEquals(-1, allocator.findAvailableTrack(DanmakuLocation.BOTTOM, entryTimeMs = 0L))
        allocator.reset()
        assertEquals(0, allocator.findAvailableTrack(DanmakuLocation.BOTTOM, entryTimeMs = 0L))
    }
}
