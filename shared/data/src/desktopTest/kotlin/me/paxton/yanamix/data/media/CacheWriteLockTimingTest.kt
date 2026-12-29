package me.paxton.yanamix.data.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import me.paxton.yanamix.platform.api.logging.LogContext

/**
 * CT.4.1：锁尝试记录**组件自身**的边界坐标与快照稳定性。
 *
 * 生产路径（真仓储 / 真 Mutex / 真 SQL / 真协调器）上的边界输出与同锁竞争关系由
 * `CachingMediaRepositoryTest` 的 CT.4 用例覆盖；本类只补两条从仓储侧观察不到的组件性质：
 *
 * 1. **快照稳定**：重复读取 [CacheWriteLockAttempt.snapshot] 与重复转换 `toExtras()` 不再取时，
 *    也不改变已保存的边界坐标——日志在 `lock_call_end` 之后才构建，若快照再去读时钟，
 *    「坐标」就变成了「构建日志的时刻」，跨记录比较立刻失真；
 * 2. **缺席形状**：未到达的边界（等锁取消时的 `body_enter` / `body_exit`）在坐标上就是不写键，
 *    既不补 0 也不沿用旧值，而到达的两个端点照常输出。
 */
class CacheWriteLockTimingTest {
    /** 起点非 0、也非步长整数倍的步进时钟：归零或「拿差值当坐标」的实现会立刻对不上。 */
    private class StepClock(private val stepNs: Long = 1_000_000L, private val origin: Long = 3_000_000_017L) :
        () -> Long {
        private var value = origin
        var reads = 0
            private set

        override fun invoke(): Long {
            reads++
            value += stepNs
            return value
        }
    }

    @Test
    fun repeatedSnapshotsDoNotReadTheClockAgainOrMoveTheBoundaries() {
        val clock = StepClock()
        val attempt = CacheWriteLockAttempt.begin(
            nanoTime = clock,
            lockId = "lock-component",
            operation = CacheWriteLockOperation.MediaDetail,
        )
        attempt.waitStart()
        attempt.bodyEnter()
        attempt.bodyExit(completed = true)
        attempt.callEnd(CacheWriteLockOutcome.Returned, errorKind = null)
        assertEquals(4, clock.reads, "四个边界各取时一次")

        val first = attempt.snapshot()
        val second = attempt.snapshot()
        val firstExtras = first.toExtras()
        val secondExtras = second.toExtras()
        val thirdExtras = first.toExtras()

        assertEquals(4, clock.reads, "重复读取快照与转换 extras 都不得再取时")
        assertEquals(4, first.clockReads, "快照里的取时次数不随读取次数增长")
        assertEquals(4, second.clockReads, "$second")
        // 快照是**不可变复制**：同一记录读两次必须给出同一份值（含边界坐标），而不是各自重算。
        assertEquals(first, second, "同一记录重复读取必须给出同一份快照")
        assertEquals(firstExtras, secondExtras, "同一快照两次转换必须完全相同")
        assertEquals(firstExtras, thirdExtras, "同一快照再转换一次也必须完全相同")
        assertEquals(
            mapOf(
                CacheWriteLockBoundary.WaitStart to 3_001_000_017L,
                CacheWriteLockBoundary.BodyEnter to 3_002_000_017L,
                CacheWriteLockBoundary.BodyExit to 3_003_000_017L,
                CacheWriteLockBoundary.LockCallEnd to 3_004_000_017L,
            ),
            first.boundaries,
            "边界坐标就是那四次取时的原值，不归零、不换算",
        )
        // 日志 extras 与快照同源：坐标逐个对上，区间等于坐标之差。
        assertEquals("4", firstExtras[LogContext.CACHE_WRITE_LOCK_CLOCK_READS], "$firstExtras")
        CacheWriteLockBoundary.canonicalOrder.forEach { boundary ->
            assertEquals(
                first.nanosOf(boundary).toString(),
                firstExtras[boundary.logKey],
                "extras 里的坐标必须就是快照里的那一个: $firstExtras",
            )
        }
        assertEquals(
            first.nanosOf(CacheWriteLockBoundary.LockCallEnd)!! - first.nanosOf(CacheWriteLockBoundary.WaitStart)!!,
            first.nanosOf(CacheWriteLockInterval.Total),
            "总项 = lock_call_end − wait_start（同一份读数相减）",
        )
        assertEquals(
            CacheWriteLockBoundary.canonicalOrder.toSet(),
            first.boundaries.keys,
            "四个边界都到达且读数成功，故坐标集必须正好是这四个",
        )
    }

    @Test
    fun attemptThatNeverEnteredTheLockExportsNoLockInteriorCoordinates() {
        val clock = StepClock(stepNs = 5_000_000L, origin = 8_000_000_003L)
        val attempt = CacheWriteLockAttempt.begin(
            nanoTime = clock,
            lockId = "lock-component-cancel",
            operation = CacheWriteLockOperation.CommitRefresh,
            path = CommitWritePath.Libraries,
        )
        attempt.waitStart()
        // 等锁被取消：原 lambda 从未执行，故 bodyEnter/bodyExit 也从未被观测。
        attempt.callEnd(CacheWriteLockOutcome.Cancelled, errorKind = "JobCancellationException")
        assertEquals(2, clock.reads, "未进入锁内只到达两个边界")

        val snapshot = attempt.snapshot()
        val extras = snapshot.toExtras()
        assertFalse(snapshot.entered, "没进过锁就是没进过，与读数成败无关")
        assertEquals(8_005_000_003L, snapshot.nanosOf(CacheWriteLockBoundary.WaitStart))
        assertEquals(8_010_000_003L, snapshot.nanosOf(CacheWriteLockBoundary.LockCallEnd))
        assertNull(snapshot.nanosOf(CacheWriteLockBoundary.BodyEnter), "未到达的边界没有坐标（不是 0）")
        assertNull(snapshot.nanosOf(CacheWriteLockBoundary.BodyExit), "$snapshot")
        assertEquals(5_000_000L, snapshot.nanosOf(CacheWriteLockInterval.Total), "等锁到取消的时长仍可得")
        assertEquals(
            snapshot.nanosOf(CacheWriteLockBoundary.LockCallEnd)!! - snapshot.nanosOf(CacheWriteLockBoundary.WaitStart)!!,
            snapshot.nanosOf(CacheWriteLockInterval.Total),
            "$snapshot",
        )
        assertEquals("8005000003", extras[LogContext.CACHE_WRITE_LOCK_WAIT_START_NS], "$extras")
        assertEquals("8010000003", extras[LogContext.CACHE_WRITE_LOCK_LOCK_CALL_END_NS], "$extras")
        listOf(
            LogContext.CACHE_WRITE_LOCK_BODY_ENTER_NS,
            LogContext.CACHE_WRITE_LOCK_BODY_EXIT_NS,
            "cache.write_lock.wait_ns",
            "cache.write_lock.body_ns",
            "cache.write_lock.call_tail_ns",
        ).forEach { key -> assertFalse(extras.containsKey(key), "没进过锁就不得有 $key: $extras") }
        assertFalse(
            extras.containsKey(LogContext.CACHE_WRITE_LOCK_MISSING_BOUNDARIES),
            "没到达不是读数缺失，不得混写诊断: $extras",
        )
        assertFalse(extras.containsKey(LogContext.CACHE_WRITE_LOCK_MEASUREMENT_INVALID), "$extras")
    }
}
