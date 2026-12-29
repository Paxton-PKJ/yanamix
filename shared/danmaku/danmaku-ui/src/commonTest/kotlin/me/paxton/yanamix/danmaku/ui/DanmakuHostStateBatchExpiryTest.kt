package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.snapshots.Snapshot
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * R2：过期回收的批量提交。
 *
 * [DanmakuHostState.expireOldDanmaku] 只在实际存在过期项时才建立待移除集合，并用集合成员版
 * `removeAll(elements)` 一次提交；不再用逐项 predicate `removeAll`（后者对每条命中的弹幕各走一次快照写路径）。
 * 本文件的断言只统计 [DanmakuHostState.visibleDanmaku] 自身收到的 write 通知数——**不是**重新组合次数、
 * GPU 提交数、分配次数或帧耗时；同帧 N 条过期从 N 次写到 1 次写，且可见列表结果与逐项回收等价（顺序保持）。
 *
 * 发射/回收顺序在本步**不变**（仍先发射后回收；顺序调整属 R3）。
 */
class DanmakuHostStateBatchExpiryTest {

    private fun top(id: String, time: Long) = Danmaku(
        id = id, providerId = "r2", playTimeMs = time,
        color = 0xFFFFFF, text = id, location = DanmakuLocation.TOP,
    )

    private fun state(): DanmakuHostState = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
        setWidthMeasurer { 120f }
        setHostSize(1920f, 1080f, 1f)
    }

    private fun DanmakuHostState.at(ms: Long) = tick(1_000_000_000L + ms * 1_000_000L)

    private fun DanmakuHostState.ids(): List<String> = visibleDanmaku.map { it.danmaku.id }

    /** 只统计本 state 的 `visibleDanmaku` 列表收到的 writeObserver 通知数。 */
    private fun DanmakuHostState.visibleListWrites(block: () -> Unit): Int {
        var writes = 0
        Snapshot.observe(writeObserver = { if (it === visibleDanmaku) writes++ }) { block() }
        return writes
    }

    @Test
    fun simultaneousExpiryOfManyItems_isCommittedOnce() {
        val s = state()
        val count = 30 // 夹具规模，非生产阈值。
        s.repopulate((0 until count).map { top("t$it", 0L) }, 0L)
        s.setPaused(false)
        s.at(0) // 同帧发射全部 30 条（entry=0），此后无新发射
        assertEquals(count, s.visibleDanmaku.size)

        // pos=6001 > dwell(5000) → 30 条同帧过期。此帧无新发射。
        val writes = s.visibleListWrites { s.at(6001) }
        assertEquals(0, s.visibleDanmaku.size)
        assertEquals(1, writes, "30 条同帧过期应合并为一次列表写通知，实际 $writes")
    }

    @Test
    fun stableFrameWithoutExpiry_performsNoListWrite() {
        val s = state()
        s.repopulate((0 until 30).map { top("t$it", 0L) }, 0L)
        s.setPaused(false)
        s.at(0)
        assertEquals(30, s.visibleDanmaku.size)

        // pos=100：均未过期、也无新发射 → 不应有任何列表写。
        val writes = s.visibleListWrites { s.at(100) }
        assertEquals(30, s.visibleDanmaku.size)
        assertEquals(0, writes, "无过期的稳定帧不应产生列表写通知，实际 $writes")
    }

    @Test
    fun partialExpiry_batchesOneWriteAndPreservesSurvivorOrder() {
        val s = state()
        // a/b 在 pos>5000 过期；c(entry4000)/d(entry4100) 在 pos=6000 仍在寿命内。
        s.repopulate(listOf(top("a", 0L), top("b", 0L), top("c", 4000L), top("d", 4100L)), 0L)
        s.setPaused(false)
        s.at(0) // 发射 a、b
        s.at(4100) // 发射 c、d；此时无过期
        assertEquals(listOf("a", "b", "c", "d"), s.ids())

        // pos=6000：a、b 过期，c、d 幸存 → 2 条同帧删除应为 1 次写，且幸存者保持原顺序。
        val writes = s.visibleListWrites { s.at(6000) }
        assertEquals(listOf("c", "d"), s.ids(), "仅过期项被移除且幸存者顺序不变")
        assertEquals(1, writes, "两条同帧过期应合并为一次列表写通知，实际 $writes")
    }
}
