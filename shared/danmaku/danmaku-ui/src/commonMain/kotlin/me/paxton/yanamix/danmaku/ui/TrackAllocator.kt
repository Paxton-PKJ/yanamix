package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.DanmakuLocation

internal class TrackAllocator(val trackCount: Int) {

    // 空轨以「明确空闲」哨兵 [FREE]（Long.MIN_VALUE）表示，而**不是** 0：有效入场时间 = playTime + 确定性错峰
    // + globalOffsetMs，三者都可产生负值（负全局偏移、起始错峰、seek 历史回补）。空轨 tail 记为 0 时，负有效
    // 入场（如 -500）会被 `entryTimeMs >= tail` 误判「该轨不空闲」而丢弃整条（见 implementation-audit.md A5）。
    // 哨兵**不改变**任何 tail 判据（仍 `entry >= tail`），故等边界复用、正时间、book/reset 与三 location 语义
    // 全部保持不变，也不钳制 offset 或错峰。
    private val rollingTails = LongArray(trackCount) { FREE }
    private val topTails = LongArray(trackCount) { FREE }
    private val bottomTails = LongArray(trackCount) { FREE }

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
     * 只读查询 [location] 各轨道从低到高**首个可用轨道**（[entryTimeMs] 不早于该轨 tail），无可用返回 -1。
     *
     * 判据与 [allocate] 的「找首条空轨」完全一致（含 `entryTimeMs >= tail` 的等边界视为可用），但**不预订、
     * 不修改任何 tail**：供发射管线在展开/繁转/测宽（昂贵文本处理）之前先判断是否有轨可入，无空轨时可直接
     * 丢弃该条而无需测量其文本。正式占用仍由 [allocate] 在测量之后登记，故本查询不改变占用登记、负时间或
     * 等边界行为。
     */
    fun findAvailableTrack(location: DanmakuLocation, entryTimeMs: Long): Int {
        val tails = when (location) {
            DanmakuLocation.ROLLING -> rollingTails
            DanmakuLocation.TOP -> topTails
            DanmakuLocation.BOTTOM -> bottomTails
        }
        return tails.indexOfFirst { entryTimeMs >= it }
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
        rollingTails.fill(FREE)
        topTails.fill(FREE)
        bottomTails.fill(FREE)
    }

    companion object {
        /** 空轨哨兵：明确「从未被占用」，使任意（含负）有效入场时间都被视为不早于 tail。 */
        const val FREE = Long.MIN_VALUE
    }
}
