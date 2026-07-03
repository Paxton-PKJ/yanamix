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

    /**
     * 在指定 [track] 上登记占用至 `entryTimeMs + durationMs`（取与既有 tail 的较大者，避免覆盖同轨更晚的占用）。
     * 供轨道数变化后把已显示弹幕**按原轨道**重新登记进新分配器（见 DanmakuHostState.rebookVisibleIntoAllocator），
     * 使后续新发射弹幕的 allocate 尊重已显示弹幕占用、不重叠；不改变弹幕自身轨道（区别于 allocate 的「找首条空轨并分配」）。
     */
    fun book(location: DanmakuLocation, track: Int, entryTimeMs: Long, durationMs: Long) {
        val tails = when (location) {
            DanmakuLocation.ROLLING -> rollingTails
            DanmakuLocation.TOP -> topTails
            DanmakuLocation.BOTTOM -> bottomTails
        }
        if (track in tails.indices) {
            tails[track] = maxOf(tails[track], entryTimeMs + durationMs)
        }
    }

    fun reset() {
        rollingTails.fill(0L)
        topTails.fill(0L)
        bottomTails.fill(0L)
    }
}
