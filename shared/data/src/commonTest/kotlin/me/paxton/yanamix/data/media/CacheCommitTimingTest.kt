package me.paxton.yanamix.data.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.paxton.yanamix.platform.api.logging.LogContext

/**
 * [CacheCommitTiming] 的层级算术与三种阶段状态（CT.1，ADR-0075，工单 §8 T2/T3/T9 的组件层部分）。
 *
 * 这里用**手动可控时钟**逐个核对每个阶段键的纳秒区间：每一阶段都取互不相同的值，余项也非零，
 * 因此断言不依赖真实耗时、不 sleep，也不会因为两个阶段恰好等长而互相掩盖。
 *
 * 组件层只证明「给定调用序列，算术与状态正确」；调用序列本身是否与生产一致，由
 * `CachingMediaRepositoryTest` 的集成用例（真实仓储 + 步进时钟）钉住。
 */
class CacheCommitTimingTest {

    /** 手动时钟：测试在每个阶段边界显式推进，读数即断言里的绝对值。 */
    private class ManualClock {
        var now = 0L
        var reads = 0
        var failure: Throwable? = null

        fun read(): Long {
            reads++
            failure?.let { throw it }
            return now
        }
    }

    /**
     * 步长可变的步进时钟：每次取时前进当前 [stepNs]，测试可在关键边界之间改变步长。
     *
     * 为什么必须允许**不等间隔**：父子补偿收尾的缺陷在固定步长下会恰好抵消——各自取时时，后关闭的
     * 子项多走一个步长，而它的起点也比父项晚一个步长，两者相抵，`body_other` 正好落在 0 上。
     * 只有在收尾处把步长放大，才会出现「子项终点晚于父项、余项为负」这种可测的形态。
     */
    private class ScriptedStepClock(var stepNs: Long) : () -> Long {
        var reads = 0
            private set
        private var value = 0L

        override fun invoke(): Long {
            reads++
            value += stepNs
            return value
        }
    }

    private fun timing(clock: ManualClock, path: CommitWritePath = CommitWritePath.Items) =
        CacheCommitTiming.begin(
            nanoTime = clock::read,
            path = path,
            kindName = "Browse",
            intentName = "DefaultMiss",
        )

    private fun timing(clock: ScriptedStepClock, path: CommitWritePath = CommitWritePath.Items) =
        CacheCommitTiming.begin(
            nanoTime = clock,
            path = path,
            kindName = "Browse",
            intentName = "DefaultMiss",
        )

    /**
     * 完整走一遍 items 路径的成功尝试：第一层到第四层每层都有直接子项与余项，且各阶段值互不相同。
     *
     * 数字全部是「手动时钟的读数」，不是耗时估计：断言的是区间边界落在哪里，不是机器快慢。
     */
    @Test
    fun everyLayerExposesMeasuredChildrenAndItsOwnRemainder() {
        val clock = ManualClock()

        clock.now = 0
        val timing = timing(clock)

        clock.now = 1_000
        timing.open(CommitTimingPhase.CoordinatorEnter)
        clock.now = 2_500
        timing.closeIfOpen(CommitTimingPhase.CoordinatorEnter)

        clock.now = 2_500
        timing.measure(CommitTimingPhase.SessionCheck) { clock.now = 5_000 }

        clock.now = 7_000
        timing.open(CommitTimingPhase.BusinessLockWait)
        clock.now = 13_000
        timing.close(CommitTimingPhase.BusinessLockWait)

        clock.now = 13_000
        timing.open(CommitTimingPhase.Write)

        clock.now = 17_000
        val ownsLayer = timing.beginTransactionEnter()
        assertTrue(ownsLayer, "最外层事务应拥有第二层")
        clock.now = 19_000
        timing.enterTransactionBody(ownsLayer)

        clock.now = 23_000
        timing.open(CommitTimingPhase.BodyRows)
        clock.now = 41_000
        timing.close(CommitTimingPhase.BodyRows)

        clock.now = 41_000
        timing.measure(CommitTimingPhase.BodyReproject) { clock.now = 47_000 }
        clock.now = 47_000
        timing.measure(CommitTimingPhase.BodyRetireVersions) { clock.now = 53_000 }

        clock.now = 53_000
        timing.measure(CommitTimingPhase.GcScopeTotal) {
            clock.now = 59_000
            timing.measure(CommitTimingPhase.GcContribution) { clock.now = 67_000 }
            clock.now = 67_000
            timing.measure(CommitTimingPhase.GcMediaItem) { clock.now = 79_000 }
            clock.now = 79_000
            timing.measure(CommitTimingPhase.GcUserState) { clock.now = 83_000 }
            clock.now = 83_000
            timing.measure(CommitTimingPhase.GcImage) { clock.now = 101_000 }
            clock.now = 103_000
        }
        clock.now = 103_000
        timing.measure(CommitTimingPhase.GcCommits) { clock.now = 107_000 }
        clock.now = 107_000
        timing.measure(CommitTimingPhase.BodyMetadata) { clock.now = 109_000 }

        clock.now = 109_000
        timing.leaveTransactionBody(bodyCompleted = true)
        timing.openTransactionExit(ownsLayer)
        clock.now = 113_000
        timing.closeTransactionExit(ownsLayer, interrupted = false)

        clock.now = 113_000
        timing.closeIfOpen(CommitTimingPhase.Write)

        clock.now = 127_000
        val snapshot = timing.snapshot(CommitAttemptOutcome.Completed, errorKind = null)

        assertFalse(snapshot.measurementInvalid, "正常序列不该被判成测量无效: ${snapshot.invalidReason}")

        // --- 第一层：total = coordinator_enter + session_check + business_lock_wait + write + unaccounted ---
        assertEquals(127_000, value(snapshot, CommitTimingPhase.Total))
        assertEquals(1_500, value(snapshot, CommitTimingPhase.CoordinatorEnter))
        assertEquals(2_500, value(snapshot, CommitTimingPhase.SessionCheck))
        assertEquals(6_000, value(snapshot, CommitTimingPhase.BusinessLockWait))
        assertEquals(100_000, value(snapshot, CommitTimingPhase.Write))
        assertEquals(
            value(snapshot, CommitTimingPhase.Total),
            CommitTimingPhase.attemptChildren.mapNotNull { snapshot.phaseValues[it] }.sum() + derived(snapshot, DerivedTimingKey.Unaccounted),
        )
        assertEquals(17_000, derived(snapshot, DerivedTimingKey.Unaccounted))

        // --- 第二层：write = tx_enter + tx_body + tx_exit + write_other ---
        assertEquals(2_000, value(snapshot, CommitTimingPhase.TxEnter))
        assertEquals(90_000, value(snapshot, CommitTimingPhase.TxBody))
        assertEquals(4_000, value(snapshot, CommitTimingPhase.TxExit))
        assertEquals(
            value(snapshot, CommitTimingPhase.Write),
            CommitTimingPhase.writeChildren.mapNotNull { snapshot.phaseValues[it] }.sum() + derived(snapshot, DerivedTimingKey.WriteOther),
        )
        assertEquals(4_000, derived(snapshot, DerivedTimingKey.WriteOther))

        // --- 第三层：tx_body = body_rows + reproject + retire + gc_scope_total + gc_commits + metadata + body_other ---
        assertEquals(18_000, value(snapshot, CommitTimingPhase.BodyRows))
        assertEquals(6_000, value(snapshot, CommitTimingPhase.BodyReproject))
        assertEquals(6_000, value(snapshot, CommitTimingPhase.BodyRetireVersions))
        assertEquals(50_000, value(snapshot, CommitTimingPhase.GcScopeTotal))
        assertEquals(4_000, value(snapshot, CommitTimingPhase.GcCommits))
        assertEquals(2_000, value(snapshot, CommitTimingPhase.BodyMetadata))
        assertEquals(
            value(snapshot, CommitTimingPhase.TxBody),
            CommitTimingPhase.bodyChildren.mapNotNull { snapshot.phaseValues[it] }.sum() + derived(snapshot, DerivedTimingKey.BodyOther),
        )
        assertEquals(4_000, derived(snapshot, DerivedTimingKey.BodyOther))

        // --- 第四层：gc_scope_total = 四项 GC + gc_scope_other ---
        assertEquals(8_000, value(snapshot, CommitTimingPhase.GcContribution))
        assertEquals(12_000, value(snapshot, CommitTimingPhase.GcMediaItem))
        assertEquals(4_000, value(snapshot, CommitTimingPhase.GcUserState))
        assertEquals(18_000, value(snapshot, CommitTimingPhase.GcImage))
        assertEquals(
            value(snapshot, CommitTimingPhase.GcScopeTotal),
            CommitTimingPhase.gcChildren.mapNotNull { snapshot.phaseValues[it] }.sum() + derived(snapshot, DerivedTimingKey.GcScopeOther),
        )
        assertEquals(8_000, derived(snapshot, DerivedTimingKey.GcScopeOther))

        // 同父项可加：第一层的直接子项相加恰好等于 total 减余项。
        // 跨层不可加：把子项与父项一起相加必然大于 total，两者是不同的口径。
        val allKeys = CommitTimingPhase.loggedOrder.filter { snapshot.phaseValues.containsKey(it) }
            .sumOf { value(snapshot, it) }
        assertTrue(
            allKeys > value(snapshot, CommitTimingPhase.Total),
            "父项与其子项一起相加必然重复计数，必须大于 total: all=$allKeys total=${value(snapshot, CommitTimingPhase.Total)}",
        )

        assertEquals(CommitWritePath.Items.logValue, snapshot.path.logValue)
        assertEquals(LogContext.CACHE_TIMING_COVERAGE_ITEMS_BODY, snapshot.coverage)
        assertEquals(emptyList(), snapshot.interrupted)
        assertEquals(127L / 1_000_000L, snapshot.totalMs)
    }

    /**
     * 三种阶段状态：**未进入不写键**（不是 0），已进入正常结束写值，已进入被打断写部分耗时并标名。
     *
     * 这里覆盖拒绝与「等锁被取消」两种形状。
     */
    @Test
    fun enteredInterruptedAndNeverEnteredAreThreeDistinctStates() {
        // 形状 A：协调器 generation 拒绝 —— 回调未执行，只有 coordinator_enter。
        val rejectedClock = ManualClock()
        val rejected = timing(rejectedClock)
        rejectedClock.now = 10
        rejected.open(CommitTimingPhase.CoordinatorEnter)
        rejectedClock.now = 90
        rejected.closeIfOpen(CommitTimingPhase.CoordinatorEnter)
        rejectedClock.now = 100
        val rejectedSnapshot = rejected.snapshot(CommitAttemptOutcome.RejectedGeneration, errorKind = null)

        assertEquals(80, value(rejectedSnapshot, CommitTimingPhase.CoordinatorEnter))
        assertEquals(100, value(rejectedSnapshot, CommitTimingPhase.Total))
        assertNull(rejectedSnapshot.phaseValues[CommitTimingPhase.SessionCheck], "未进入的阶段不能补成 0")
        assertNull(rejectedSnapshot.phaseValues[CommitTimingPhase.BusinessLockWait], "未进入的阶段不能补成 0")
        assertNull(rejectedSnapshot.phaseValues[CommitTimingPhase.Write], "未进入的阶段不能补成 0")
        assertNull(rejectedSnapshot.phaseValues[CommitTimingPhase.TxEnter])
        assertEquals(LogContext.CACHE_TIMING_COVERAGE_NONE, rejectedSnapshot.coverage)
        assertEquals(20, derived(rejectedSnapshot, DerivedTimingKey.Unaccounted))
        assertFalse(rejectedSnapshot.measurementInvalid)

        // 形状 B：等业务锁时被取消 —— 已开始的阶段保留中断耗时，后续阶段不存在。
        val cancelledClock = ManualClock()
        val cancelled = timing(cancelledClock)
        cancelledClock.now = 0
        cancelled.open(CommitTimingPhase.BusinessLockWait)
        cancelledClock.now = 500
        cancelled.closeIfOpen(CommitTimingPhase.BusinessLockWait, interrupted = true)
        cancelledClock.now = 600
        val cancelledSnapshot = cancelled.snapshot(CommitAttemptOutcome.Cancelled, errorKind = "JobCancellationException")

        assertEquals(500, value(cancelledSnapshot, CommitTimingPhase.BusinessLockWait))
        assertEquals(listOf(CommitTimingPhase.BusinessLockWait), cancelledSnapshot.interrupted)
        assertNull(cancelledSnapshot.phaseValues[CommitTimingPhase.Write], "没拿到锁就没有 write 阶段")
        assertEquals("JobCancellationException", cancelledSnapshot.errorKind)

        // 形状 C：已进入、正常结束、耗时恰好为 0 —— 与「未进入」必须区分开。
        val zeroClock = ManualClock()
        val zero = timing(zeroClock)
        zeroClock.now = 42
        zero.open(CommitTimingPhase.CoordinatorEnter)
        zero.closeIfOpen(CommitTimingPhase.CoordinatorEnter)
        val zeroSnapshot = zero.snapshot(CommitAttemptOutcome.RejectedGeneration, errorKind = null)
        assertEquals(0, value(zeroSnapshot, CommitTimingPhase.CoordinatorEnter))
        assertTrue(zeroSnapshot.phaseValues.containsKey(CommitTimingPhase.CoordinatorEnter))
        assertFalse(zeroSnapshot.phaseValues.containsKey(CommitTimingPhase.SessionCheck))
    }

    /**
     * 负余项属于测量缺陷：**不许 `coerceAtLeast(0)` 抹平**，必须留下负值并标记 invalid。
     *
     * 构造方式：把一个直接子项人为拉长到超过父项区间（等价于父子边界写错）。
     */
    @Test
    fun negativeRemainderIsReportedInsteadOfBeingClampedToZero() {
        val clock = ManualClock()
        val timing = timing(clock)
        clock.now = 0
        // write 区间是 [0, 100]，却把一个子项测成 400 —— 父子边界写错。
        timing.open(CommitTimingPhase.Write)
        timing.open(CommitTimingPhase.TxEnter)
        clock.now = 100
        timing.closeIfOpen(CommitTimingPhase.Write)
        clock.now = 400
        timing.closeIfOpen(CommitTimingPhase.TxEnter)
        clock.now = 500

        val snapshot = timing.snapshot(CommitAttemptOutcome.Completed, errorKind = null)

        assertEquals(-300, derived(snapshot, DerivedTimingKey.WriteOther), "负余项必须原样保留")
        assertTrue(snapshot.measurementInvalid, "负余项必须让记录标成测量无效")
        assertEquals("negative_remainder:write_other_ns", snapshot.invalidReason)
    }

    /**
     * 同一阶段被重复打开是测量缺陷：保留第一次的起点、记 invalid，而不是让后一次的起点覆盖它。
     *
     * 这条同时钉住「重复子阶段累计而非覆盖」的反面——**同一瞬间打开两次**与**先后各测一次**不同。
     */
    @Test
    fun reopeningAnOpenPhaseKeepsTheFirstStartAndMarksInvalid() {
        val clock = ManualClock()
        val timing = timing(clock)
        clock.now = 0
        timing.open(CommitTimingPhase.BodyReproject)
        clock.now = 100
        timing.open(CommitTimingPhase.BodyReproject)
        clock.now = 700
        timing.close(CommitTimingPhase.BodyReproject)
        clock.now = 800

        val snapshot = timing.snapshot(CommitAttemptOutcome.Completed, errorKind = null)

        assertEquals(700, value(snapshot, CommitTimingPhase.BodyReproject), "起点应保留第一次的读数")
        assertEquals("phase_reopened:body_reproject_ns", snapshot.invalidReason)
        assertTrue(snapshot.measurementInvalid)
    }

    /** 同一尝试内顺序重复的子阶段必须累计，而不是覆盖：membership 路径下条目写入可能多于一次。 */
    @Test
    fun repeatedSubPhasesAccumulateAcrossCalls() {
        val clock = ManualClock()
        val timing = timing(clock, CommitWritePath.Membership)
        // 先进入一次最外层事务体，否则该尝试根本没碰事务，coverage 只能是 none。
        val owns = timing.beginTransactionEnter()
        timing.enterTransactionBody(owns)
        clock.now = 0
        timing.measure(CommitTimingPhase.BodyMetadata) { clock.now = 30 }
        clock.now = 1_000
        timing.measure(CommitTimingPhase.BodyMetadata) { clock.now = 1_070 }
        clock.now = 2_000
        timing.countItemsWrite()
        timing.countItemsWrite()

        val snapshot = timing.snapshot(CommitAttemptOutcome.Completed, errorKind = null)

        assertEquals(100, value(snapshot, CommitTimingPhase.BodyMetadata), "两次分别 30 与 70，累计应为 100")
        assertEquals(2, snapshot.itemsWriteCalls)
        assertEquals(LogContext.CACHE_TIMING_COVERAGE_MEMBERSHIP_BODY, snapshot.coverage)
    }

    /**
     * 嵌套事务：只有最外层拥有第二层记录，内层只贡献第三/四层子阶段。
     *
     * 这条钉住「不把每次 writeCachedItems 都当成新的物理 BEGIN/COMMIT」。
     */
    @Test
    fun onlyTheOutermostTransactionOwnsTheSecondLayer() {
        val clock = ManualClock()
        val timing = timing(clock, CommitWritePath.Membership)

        clock.now = 0
        val outerOwns = timing.beginTransactionEnter()
        assertTrue(outerOwns)
        clock.now = 10
        timing.enterTransactionBody(outerOwns)

        // 外层事务体里先做未细分的详情写入（不读时钟），再进内层条目写入。
        clock.now = 20
        enterInnerItemsTransaction(timing, clock, rowWorkEndsAt = 30)
        clock.now = 40
        timing.measure(CommitTimingPhase.BodyRetireVersions) { clock.now = 50 }

        clock.now = 60
        timing.leaveTransactionBody(bodyCompleted = true)
        timing.openTransactionExit(outerOwns)
        clock.now = 70
        timing.closeTransactionExit(outerOwns, interrupted = false)
        clock.now = 100

        val snapshot = timing.snapshot(CommitAttemptOutcome.Completed, errorKind = null)

        assertEquals(10, value(snapshot, CommitTimingPhase.TxEnter))
        assertEquals(50, value(snapshot, CommitTimingPhase.TxBody), "外层事务体横跨内外两层调用")
        assertEquals(10, value(snapshot, CommitTimingPhase.TxExit))
        assertEquals(10, value(snapshot, CommitTimingPhase.BodyRows), "内层条目写入的第三层归入外层事务体")
        assertEquals(10, value(snapshot, CommitTimingPhase.BodyRetireVersions))
        assertEquals(
            50,
            CommitTimingPhase.bodyChildren.mapNotNull { snapshot.phaseValues[it] }.sum() + derived(snapshot, DerivedTimingKey.BodyOther),
        )
        assertEquals(30, derived(snapshot, DerivedTimingKey.BodyOther), "详情写入这类未细分部分落在 body_other")
        assertFalse(snapshot.measurementInvalid, "嵌套不该被判成无效: ${snapshot.invalidReason}")
    }

    /** 内层事务调用：不拥有第二层，其 tx_* 键不产生新值（外层仍在计时）。 */
    private fun enterInnerItemsTransaction(timing: CacheCommitTiming, clock: ManualClock, rowWorkEndsAt: Long) {
        val innerOwns = timing.beginTransactionEnter()
        assertFalse(innerOwns, "嵌套调用不该再拥有第二层")
        timing.enterTransactionBody(innerOwns)
        timing.open(CommitTimingPhase.BodyRows)
        clock.now = rowWorkEndsAt
        timing.close(CommitTimingPhase.BodyRows)
        timing.leaveTransactionBody(bodyCompleted = true)
        timing.openTransactionExit(innerOwns)
        timing.closeTransactionExit(innerOwns, interrupted = false)
    }

    /** 线程外阶段留开时必须在收尾补偿关闭，且标 interrupted；不能静默丢值。 */
    @Test
    fun phasesLeftOpenAreClosedAtSnapshotAndFlagged() {
        val clock = ManualClock()
        val timing = timing(clock)
        clock.now = 0
        timing.open(CommitTimingPhase.TxEnter)
        clock.now = 250

        val snapshot = timing.snapshot(CommitAttemptOutcome.Failed, errorKind = "IllegalStateException")

        assertEquals(250, value(snapshot, CommitTimingPhase.TxEnter), "补偿收尾必须保留已耗时长")
        assertEquals(listOf(CommitTimingPhase.TxEnter), snapshot.interrupted)
        assertEquals("phase_left_open:tx_enter_ns", snapshot.invalidReason)
        assertTrue(snapshot.measurementInvalid)
    }

    /** 时钟抛异常时测量自身不得外泄：记 invalid 并继续，快照仍可用（值为空而不是伪造的 0）。 */
    @Test
    fun clockFailureMarksInvalidAndNeverThrows() {
        val clock = ManualClock()
        val timing = timing(clock)
        clock.failure = IllegalStateException("clock down")

        timing.open(CommitTimingPhase.CoordinatorEnter)
        timing.closeIfOpen(CommitTimingPhase.CoordinatorEnter)
        val snapshot = timing.snapshot(CommitAttemptOutcome.Failed, errorKind = "IllegalStateException")

        assertTrue(snapshot.measurementInvalid)
        assertEquals("clock_error:IllegalStateException", snapshot.invalidReason)
        assertFalse(snapshot.phaseValues.containsKey(CommitTimingPhase.CoordinatorEnter))
        assertFalse(snapshot.phaseValues.containsKey(CommitTimingPhase.Total))
    }

    /** 规模字段只写记过的键：没算到的集合不写 0，避免被读成「算出来是 0」。 */
    @Test
    fun onlyRecordedSizeKeysAreEmitted() {
        val clock = ManualClock()
        val timing = timing(clock, CommitWritePath.Libraries)
        timing.recordSize(LogContext.CACHE_TIMING_LIBRARIES_SIZE, 3)
        clock.now = 5
        val snapshot = timing.snapshot(CommitAttemptOutcome.RejectedSession, errorKind = null)

        val extras = snapshot.toExtras()
        assertEquals("3", extras[LogContext.CACHE_TIMING_LIBRARIES_SIZE])
        assertFalse(extras.containsKey(LogContext.CACHE_TIMING_ITEMS_SIZE))
        assertFalse(extras.containsKey(LogContext.CACHE_TIMING_PREVIOUS_MEDIA_IDS_SIZE))
        assertFalse(extras.containsKey(LogContext.CACHE_TIMING_MEASUREMENT_INVALID))
        assertFalse(extras.containsKey(LogContext.CACHE_TIMING_INTERRUPTED))
        assertEquals("rejected_session", extras[LogContext.CACHE_TIMING_OUTCOME])
        assertEquals("libraries", extras[LogContext.CACHE_TIMING_PATH])
        assertEquals(CacheCommitTiming.VERSION, extras[LogContext.CACHE_TIMING_VERSION])
        assertEquals(LogContext.CACHE_TIMING_COVERAGE_NONE, extras[LogContext.CACHE_TIMING_COVERAGE])
    }

    // ------------------------------------------------------------------
    // CT.1a（ADR-0075 修订）：测量正确性修补。
    // A1 收尾共用终点、A2 规模累计、A3 快照固定终点、A4 终点不可得时的保留与不伪造。
    // ------------------------------------------------------------------

    /**
     * A1：事务体异常退出时，`tx_body`（父）与 `body_rows`（子）**共用事务体退出那一刻的唯一一次读数**。
     *
     * 原实现先关父项、再关子项，两次各取一次时：子项终点因此晚于父项终点，`body_rows` 越出
     * `tx_body` 区间、`body_other` 被算成负数——这是测量缺陷，不是真实耗时。
     *
     * 判据刻意用**不等间隔**步长（开头 1_000、收尾 5_000）：固定步长下两处间隔恰好抵消，缺陷不可见。
     */
    @Test
    fun bodyPhaseCompensationSharesOneExitReadingWithItsParent() {
        val clock = ScriptedStepClock(stepNs = 1_000L)
        val timing = timing(clock)

        val ownsLayer = timing.beginTransactionEnter()
        timing.enterTransactionBody(ownsLayer)
        timing.open(CommitTimingPhase.BodyRows)
        // 事务体从这一刻起异常退出：收尾间隔放大。
        clock.stepNs = 5_000L
        timing.leaveTransactionBody(bodyCompleted = false)
        timing.openTransactionExit(ownsLayer)
        timing.closeTransactionExit(ownsLayer, interrupted = true)
        timing.closeIfOpen(CommitTimingPhase.Write, interrupted = true)

        val snapshot = timing.snapshot(CommitAttemptOutcome.Failed, errorKind = "IllegalStateException")

        val txBody = value(snapshot, CommitTimingPhase.TxBody)
        val bodyRows = value(snapshot, CommitTimingPhase.BodyRows)
        assertTrue(bodyRows <= txBody, "子项不得越出父项: body_rows=$bodyRows tx_body=$txBody")
        assertEquals(6_000, txBody, "父项 = 事务体起点到退出那一刻（1_000 + 5_000）")
        assertEquals(5_000, bodyRows, "子项与父项收在同一个终点，不得再多走一次收尾读数")
        assertEquals(1_000, derived(snapshot, DerivedTimingKey.BodyOther), "余项是父子起点之差，必须非负")
        assertTrue(
            snapshot.interrupted.containsAll(
                listOf(CommitTimingPhase.TxBody, CommitTimingPhase.BodyRows),
            ),
            "异常退出的父子阶段都要标成被打断: ${snapshot.interrupted}",
        )
        assertEquals(emptyList(), snapshot.leftOpen, "父子都用补偿终点收尾了，没有未收尾阶段")
        assertFalse(snapshot.measurementInvalid, "业务异常路径不是测量缺陷: ${snapshot.invalidReason}")
        assertEquals(9, clock.reads, "父子共用一次收尾读数；各自取时会是 10 次")
    }

    /**
     * A2：同一尝试内同一个规模键**累计求和**，不同键互不影响；未记录的键不写，显式记录的 0 与
     * 「未记录」必须可区分；两个记录对象不串线。
     */
    @Test
    fun sizeKeysAccumulateWithinOneAttemptAndStayIndependentAcrossAttempts() {
        val timing = timing(ManualClock(), CommitWritePath.Items)
        timing.recordSize(LogContext.CACHE_TIMING_ITEMS_SIZE, 7)
        timing.recordSize(LogContext.CACHE_TIMING_ITEMS_SIZE, 11)
        timing.recordSize(LogContext.CACHE_TIMING_PREVIOUS_MEDIA_IDS_SIZE, 5)
        timing.recordSize(LogContext.CACHE_TIMING_RETIRED_MEDIA_IDS_SIZE, 0)

        val extras = timing.snapshot(CommitAttemptOutcome.Completed, errorKind = null).toExtras()

        assertEquals("18", extras[LogContext.CACHE_TIMING_ITEMS_SIZE], "同一键必须累计而不是覆盖: $extras")
        assertEquals("5", extras[LogContext.CACHE_TIMING_PREVIOUS_MEDIA_IDS_SIZE], "不同键独立")
        assertEquals("0", extras[LogContext.CACHE_TIMING_RETIRED_MEDIA_IDS_SIZE], "显式记录的 0 必须存在")
        assertFalse(
            extras.containsKey(LogContext.CACHE_TIMING_DETAIL_PROTECTED_MEDIA_IDS_SIZE),
            "没记录过的键不得补 0: $extras",
        )

        // 累加在转成 Long 之后做：Int 相加溢出会把累计值变成负数。
        val wide = timing(ManualClock(), CommitWritePath.Items)
        wide.recordSize(LogContext.CACHE_TIMING_ITEMS_SIZE, Int.MAX_VALUE)
        wide.recordSize(LogContext.CACHE_TIMING_ITEMS_SIZE, Int.MAX_VALUE)
        assertEquals(
            (2L * Int.MAX_VALUE).toString(),
            wide.snapshot(CommitAttemptOutcome.Completed, errorKind = null).toExtras()[LogContext.CACHE_TIMING_ITEMS_SIZE],
            "累计必须先转 Long 再相加",
        )

        // 另一次尝试不继承：同一键从 0 重新累计。
        val other = timing(ManualClock(), CommitWritePath.Items)
        other.recordSize(LogContext.CACHE_TIMING_ITEMS_SIZE, 3)
        assertEquals(
            "3",
            other.snapshot(CommitAttemptOutcome.Completed, errorKind = null).toExtras()[LogContext.CACHE_TIMING_ITEMS_SIZE],
            "两次尝试的规模字段互不继承",
        )
    }

    /**
     * A3：快照用**唯一一次读数**同时作 `total` 终点与补收尾终点。
     *
     * 构造：`tx_body`（父）与 `body_rows`（子）在快照时仍打开，事务体内已有一个正常结束的子片段。
     * 断言：只读一次时钟；两个遗留阶段收在同一个终点（子项因此不越出父项）；此前已完成的片段保留；
     * 余项基于**补收尾之后**的阶段值计算；遗留收尾仍是测量缺陷，invalid 保留并点名遗留阶段。
     */
    @Test
    fun snapshotSettlesLeftOpenPhasesAtItsSingleEndpointBeforeComputingRemainders() {
        // 脚本读数（步长 1_000）：tx_body 起点 4_000，body_rows 起点 7_000，快照终点 8_000。
        val txBodyOpenedAt = 4_000L
        val bodyRowsOpenedAt = 7_000L
        val clock = ScriptedStepClock(stepNs = 1_000L)
        val timing = timing(clock)

        val ownsLayer = timing.beginTransactionEnter()
        timing.enterTransactionBody(ownsLayer)
        timing.measure(CommitTimingPhase.BodyReproject) { }
        timing.open(CommitTimingPhase.BodyRows)

        val snapshot = timing.snapshot(CommitAttemptOutcome.Failed, errorKind = "IllegalStateException")

        assertEquals(8, clock.reads, "快照只允许读一次时钟（补收尾不得再取时）: ${snapshot.invalidReason}")
        val txBody = value(snapshot, CommitTimingPhase.TxBody)
        val bodyRows = value(snapshot, CommitTimingPhase.BodyRows)
        assertEquals(
            txBodyOpenedAt + txBody,
            bodyRowsOpenedAt + bodyRows,
            "补收尾的阶段必须收在同一个终点: tx_body=$txBody body_rows=$bodyRows",
        )
        assertEquals(4_000, txBody)
        assertEquals(1_000, bodyRows, "子项不得越出父项")
        assertEquals(1_000, value(snapshot, CommitTimingPhase.BodyReproject), "此前已完成的片段必须保留")
        assertEquals(2_000, derived(snapshot, DerivedTimingKey.BodyOther), "余项必须基于最终阶段值")
        assertEquals(7_000, value(snapshot, CommitTimingPhase.Total), "终点同时也是 total 的终点")
        assertEquals(7_000, derived(snapshot, DerivedTimingKey.Unaccounted))
        assertTrue(snapshot.measurementInvalid, "遗留阶段仍是测量缺陷，不得因为补收尾成功就清掉")
        assertEquals("phase_left_open:tx_body_ns,body_rows_ns", snapshot.invalidReason)
        assertEquals(
            setOf(CommitTimingPhase.TxBody, CommitTimingPhase.BodyRows),
            snapshot.interrupted.toSet(),
        )
        assertEquals(emptyList(), snapshot.leftOpen, "终点可用 ⇒ 遗留阶段已收尾，无一未收尾")
    }

    /**
     * A4：快照的终点读数失败 —— 保留已测得的值、不给未完成片段补耗时、不伪造 total、
     * 不为缺失片段的父子组算看似完整的余项；invalid 诊断保留时钟错误，同时点名未收尾阶段。
     */
    @Test
    fun snapshotEndpointFailureKeepsMeasuredValuesAndNeverFabricatesAnUnsettledSegment() {
        val clock = ManualClock()
        val timing = timing(clock, CommitWritePath.Items)

        clock.now = 10
        val ownsLayer = timing.beginTransactionEnter()
        clock.now = 30
        timing.enterTransactionBody(ownsLayer)
        // 已完成片段 1：body_rows 第一次完整测到。
        clock.now = 90
        timing.open(CommitTimingPhase.BodyRows)
        clock.now = 150
        timing.close(CommitTimingPhase.BodyRows)
        // 已进入但收尾时取时失败：保持打开，不写值。
        clock.now = 200
        timing.open(CommitTimingPhase.BodyReproject)
        clock.failure = IllegalStateException("ct1 clock down")
        timing.closeIfOpen(CommitTimingPhase.BodyReproject)
        clock.failure = null
        // 已完成片段 2：另一个子项。
        clock.now = 230
        timing.measure(CommitTimingPhase.BodyMetadata) { clock.now = 260 }
        clock.now = 300
        timing.leaveTransactionBody(bodyCompleted = true)
        // 同一阶段的第二次片段：先完成一次、后来又打开一次，且这次没能收尾。
        clock.now = 400
        timing.open(CommitTimingPhase.BodyRows)

        clock.now = 500
        clock.failure = IllegalStateException("ct1 clock down")
        val readsBefore = clock.reads
        val snapshot = timing.snapshot(CommitAttemptOutcome.Failed, errorKind = "IllegalStateException")

        assertEquals(readsBefore + 1, clock.reads, "终点不可得时不得重试时钟")
        assertTrue(snapshot.measurementInvalid)
        assertEquals(
            "clock_error:IllegalStateException",
            snapshot.invalidReason,
            "首个原因必须保留时钟错误，不得被遗留阶段顶替",
        )
        // 已完成并实际测得的值照常保留。
        assertEquals(60L, snapshot.phaseValues[CommitTimingPhase.BodyRows], "先完成的那一段必须保留")
        assertEquals(20L, snapshot.phaseValues[CommitTimingPhase.TxEnter])
        assertEquals(270L, snapshot.phaseValues[CommitTimingPhase.TxBody])
        assertEquals(30L, snapshot.phaseValues[CommitTimingPhase.BodyMetadata])
        // 未完成片段既不补值，也不进入 interrupted（那里只列**有耗时**的中断阶段）。
        assertFalse(
            snapshot.phaseValues.containsKey(CommitTimingPhase.BodyReproject),
            "没有已完成片段的阶段不得输出虚构耗时",
        )
        assertEquals(emptyList(), snapshot.interrupted)
        // 终点与依赖终点的余项都不可得。
        assertNull(snapshot.phaseValues[CommitTimingPhase.Total], "不得伪造 total")
        assertNull(snapshot.derivedValues[DerivedTimingKey.Unaccounted], "依赖 total 的余项不得计算")
        assertNull(
            snapshot.derivedValues[DerivedTimingKey.BodyOther],
            "父子组里有片段没收尾时，不得把缺失片段按 0 算成看似完整的余项",
        )
        // 诊断：时钟错误 + 未收尾阶段名单。后者必须单独成键——`invalid_reason` 只保留首个原因，
        // 未收尾信息会被 `clock_error` 顶掉。
        assertEquals(
            listOf(CommitTimingPhase.BodyReproject, CommitTimingPhase.BodyRows),
            snapshot.leftOpen,
            "未收尾阶段必须可诊断，不能被「只保留首个原因」吞掉",
        )
        assertEquals(
            "body_reproject_ns,body_rows_ns",
            snapshot.toExtras()[LogContext.CACHE_TIMING_LEFT_OPEN],
        )
    }

    /**
     * A7（CT.1a.1 §2）：父阶段**自身**未收尾时，该层余项同样不得生成。
     *
     * 成因：门控若只看直接子项，就漏掉了「父阶段此前完成过一次、后来又打开、终点读数失败」这一形状。
     * 此时 `tx_body` 有**前一轮**的累计值、`body_rows` 有**两轮之和**，算出来的余项是
     * 「前一轮父项 − 两轮子项」——既不是这一轮的余项，也不是完整累计的余项，却会冒充完整值。
     *
     * 构造（脚本读数由测试显式设置，故都是区间边界而非机器耗时）：
     * - 第一轮完整跑完：`tx_body` = 150 − 50 = **100**，`body_rows` = 120 − 60 = **60**；
     * - 第二轮再次进入最外层事务、重新打开 `tx_body`，`body_rows` 又完成 620 − 600 = **20**，
     *   事务体未退出即让快照的终点读数失败。
     */
    @Test
    fun remainderIsNotGeneratedWhenTheParentItselfIsUnsettled() {
        val clock = ManualClock()
        val timing = timing(clock, CommitWritePath.Items)

        // 第一轮：完整跑完，tx_body 与 body_rows 各留下一次累计。
        clock.now = 0
        val firstRound = timing.beginTransactionEnter()
        clock.now = 50
        timing.enterTransactionBody(firstRound)
        clock.now = 60
        timing.open(CommitTimingPhase.BodyRows)
        clock.now = 120
        timing.close(CommitTimingPhase.BodyRows)
        clock.now = 150
        timing.leaveTransactionBody(bodyCompleted = true)

        // 第二轮：重新打开 tx_body（此前已正常收尾，故不是 phase_reopened），body_rows 再完成一段。
        clock.now = 400
        val secondRound = timing.beginTransactionEnter()
        clock.now = 500
        timing.enterTransactionBody(secondRound)
        clock.now = 600
        timing.open(CommitTimingPhase.BodyRows)
        clock.now = 620
        timing.close(CommitTimingPhase.BodyRows)

        clock.now = 700
        clock.failure = IllegalStateException("ct1 clock down")
        val snapshot = timing.snapshot(CommitAttemptOutcome.Failed, errorKind = "IllegalStateException")

        assertEquals(100L, snapshot.phaseValues[CommitTimingPhase.TxBody], "已完成片段的累计必须保留")
        assertEquals(80L, snapshot.phaseValues[CommitTimingPhase.BodyRows], "两轮子项累计 = 60 + 20")
        assertEquals(
            listOf(CommitTimingPhase.TxBody),
            snapshot.leftOpen,
            "父阶段自身就是未收尾的那一个",
        )
        assertNull(
            snapshot.derivedValues[DerivedTimingKey.BodyOther],
            "父阶段自身未收尾时不得输出余项（旧门控会给出 100 − 80 = 20）: ${snapshot.derivedValues}",
        )
        assertNull(snapshot.phaseValues[CommitTimingPhase.Total], "不得伪造 total")
        assertNull(snapshot.derivedValues[DerivedTimingKey.Unaccounted], "依赖 total 的余项不得计算")
        assertEquals(
            "clock_error:IllegalStateException",
            snapshot.invalidReason,
            "首个原因必须保留时钟错误，不得被遗留阶段顶替",
        )
        assertEquals("tx_body_ns", snapshot.toExtras()[LogContext.CACHE_TIMING_LEFT_OPEN])
    }

    private fun value(snapshot: CacheCommitTimingSnapshot, phase: CommitTimingPhase): Long =
        requireNotNull(snapshot.phaseValues[phase]) { "阶段未记录: ${phase.suffix}" }

    private fun derived(snapshot: CacheCommitTimingSnapshot, key: DerivedTimingKey): Long =
        requireNotNull(snapshot.derivedValues[key]) { "余项未生成: ${key.keySuffix}" }
}
