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
}
