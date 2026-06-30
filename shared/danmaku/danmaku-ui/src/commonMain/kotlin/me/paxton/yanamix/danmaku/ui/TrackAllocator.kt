package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.DanmakuLocation

internal class TrackAllocator(val trackCount: Int) {

    private val rollingTails = LongArray(trackCount) { 0L }
    private val topTails = LongArray(trackCount) { 0L }
    private val bottomTails = LongArray(trackCount) { 0L }

    fun allocate(location: DanmakuLocation, entryTimeMs: Long, durationMs: Long): Int {
        val tails = when (location) {
            DanmakuLocation.ROLLING -> rollingTails
            DanmakuLocation.TOP -> topTails
            DanmakuLocation.BOTTOM -> bottomTails
        }
        for (i in tails.indices) {
            if (entryTimeMs >= tails[i]) {
                tails[i] = entryTimeMs + durationMs
                return i
            }
        }
        return -1
    }

    fun reset() {
        rollingTails.fill(0L)
        topTails.fill(0L)
        bottomTails.fill(0L)
    }
}
