package me.paxton.yanamix.data.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.platform.api.logging.LogContext

/**
 * [CacheParticipationTiming] 的边界、两层区间、重复进入与缺失端点规则（CT.1b，ADR-0075）。
 *
 * 这里用**逐次读数由测试给定的脚本时钟**：每个边界取时几次、每次读多少，全部由 [ScriptedParticipationClock]
 * 的计划决定。计划读完即抛异常，因此「多读了一次」不会被掩盖成 0；计划里写 null 表示该次读数失败。
 *
 * 组件层只证明「给定调用序列，算术与状态正确」；调用序列本身是否与生产一致，由
 * `CachingMediaRepositoryTest` 的集成用例（真实仓储 + 可控时钟）钉住。
 */
class CacheParticipationTimingTest {

    /**
     * 脚本时钟：第 N 次取时的读数由 `plan[N-1]` 给出，`null` 表示这一次读数**抛异常**。
     *
     * 计划用尽后再取时会抛异常而不是返回 0——重复取时、或在快照/格式化里偷偷补取时，都会因此暴露，
     * 而不是被一个恒定读数掩盖。
     */
    private class ScriptedParticipationClock(private val plan: List<Long?>) : () -> Long {
        var reads = 0
            private set

        override fun invoke(): Long {
            reads++
            check(reads <= plan.size) { "第 $reads 次取时没有计划（计划共 ${plan.size} 次）" }
            return plan[reads - 1] ?: throw IllegalStateException("第 $reads 次取时按计划失败")
        }
    }

    private fun participation(clock: () -> Long) = CacheParticipationTiming.begin(
        nanoTime = clock,
        site = CacheParticipationSite.Load,
        identity = CacheIdentity(
            serverId = "server-1",
            userId = "user-1",
            kind = "Libraries",
            cacheKey = "libraries:key",
            sessionScope = SessionCoordinationKey.of(
                SessionFingerprint(
                    sessionId = "session-1",
                    userId = "user-1",
                    accessToken = "token-1",
                    serverUrl = "https://example.com",
                    authState = DatasourceAuthState.Authenticated,
                ),
            ),
            writeEpoch = null,
        ),
        intentName = CacheRefreshIntent.DefaultMiss.name,
    )

    private fun Map<String, String>.ns(suffix: String): Long? =
        this["cache.participation." + suffix]?.toLong()

    private fun Map<String, String>.has(suffix: String): Boolean =
        containsKey("cache.participation." + suffix)

    /** P1：单一生产者成功路径的六个边界，两层区间与和式恒等。 */
    @Test
    fun singleProducerSuccessSplitsBothLayersOnSharedBoundaries() {
        val clock = ScriptedParticipationClock(listOf(0L, 10L, 30L, 70L, 90L, 120L))
        val record = participation(clock)

        record.enterProduce()
        record.enterCommit()
        record.exitCommit(completed = true)
        record.exitProduce(completed = true)
        val snapshot = record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, errorKind = null)

        assertEquals(6, clock.reads, "六个边界应各尝试取时一次")
        assertEquals(6, snapshot.clockReads)

        val extras = snapshot.toExtras()
        assertEquals("cp1", extras["cache.participation.version"])
        assertEquals("load", extras["cache.participation.site"])
        assertEquals("true", extras["cache.participation.produced"])
        assertEquals("1", extras["cache.participation.produce_calls"])
        assertEquals("true", extras["cache.participation.commit_entered"])
        assertEquals("1", extras["cache.participation.commit_calls"])
        assertEquals("returned", extras["cache.participation.outcome"])
        assertEquals("success", extras["cache.participation.result"])
        assertFalse(extras.has("error_kind"), "正常返回不带 error_kind: $extras")
        assertFalse(extras.has("measurement_invalid"), "完整有效的记录不得标 invalid: $extras")
        assertFalse(extras.has("interrupted"))
        assertFalse(extras.has("missing_boundaries"))

        // 第一层：before = t1-t0、produce = t2-t1、after = t3-t2，相邻区间共用边界读数。
        assertEquals(10L, extras.ns("before_produce_ns"))
        assertEquals(80L, extras.ns("produce_ns"))
        assertEquals(30L, extras.ns("after_produce_ns"))
        assertEquals(120L, extras.ns("total_ns"))

        // 第二层：pre = c1-t1、commit = c2-c1、post = t2-c2。
        assertEquals(20L, extras.ns("pre_commit_ns"))
        assertEquals(40L, extras.ns("commit_ns"))
        assertEquals(20L, extras.ns("post_commit_ns"))

        // 两个和式精确相等（只对结构完整且有效的记录要求成立）。
        assertEquals(
            extras.ns("total_ns"),
            extras.ns("before_produce_ns")!! + extras.ns("produce_ns")!! + extras.ns("after_produce_ns")!!,
        )
        assertEquals(
            extras.ns("produce_ns"),
            extras.ns("pre_commit_ns")!! + extras.ns("commit_ns")!! + extras.ns("post_commit_ns")!!,
        )

        // 快照与格式化**不取时**：再读两次 extras，读数次数不变（计划用尽后取时会抛异常）。
        assertEquals(6, clock.reads)
        assertEquals(extras, snapshot.toExtras())
        assertEquals(6, clock.reads, "格式化与快照不得新增边界读数")
    }

    /** P2（组件层）：回源失败、从未提交——第一层在、第二层三个字段全部不输出。 */
    @Test
    fun produceWithoutCommitOmitsTheSecondLayer() {
        val clock = ScriptedParticipationClock(listOf(0L, 5L, 25L, 30L))
        val record = participation(clock)

        record.enterProduce()
        record.exitProduce(completed = true)
        val snapshot = record.finish(ParticipationOutcome.Returned, ParticipationResult.Failure, errorKind = null)

        assertEquals(4, clock.reads, "produce 一次、无提交：t0/t1/t2/t3 各一次")
        val extras = snapshot.toExtras()
        assertEquals("true", extras["cache.participation.produced"])
        assertEquals("1", extras["cache.participation.produce_calls"])
        assertEquals("false", extras["cache.participation.commit_entered"])
        assertEquals("0", extras["cache.participation.commit_calls"])
        assertEquals("returned", extras["cache.participation.outcome"])
        assertEquals("failure", extras["cache.participation.result"])
        assertFalse(extras.has("interrupted"), "DomainResult.Failure 是正常返回，不是中断: $extras")

        assertEquals(5L, extras.ns("before_produce_ns"))
        assertEquals(20L, extras.ns("produce_ns"))
        assertEquals(5L, extras.ns("after_produce_ns"))
        assertEquals(30L, extras.ns("total_ns"))
        assertFalse(extras.has("pre_commit_ns"), "未进入 commitRefresh 时第二层三个键都不输出: $extras")
        assertFalse(extras.has("commit_ns"))
        assertFalse(extras.has("post_commit_ns"))
    }

    /** P3（组件层）：未进入 produce 时只测 total，不输出第一层子项，不补 0。 */
    @Test
    fun withoutProduceOnlyTheTotalIsReported() {
        val clock = ScriptedParticipationClock(listOf(0L, 40L))
        val record = participation(clock)

        val snapshot = record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, errorKind = null)

        assertEquals(2, clock.reads, "未进入 produce 时正常只取 t0 与 t3")
        val extras = snapshot.toExtras()
        assertEquals("false", extras["cache.participation.produced"])
        assertEquals("0", extras["cache.participation.produce_calls"])
        assertEquals(40L, extras.ns("total_ns"))
        listOf(
            "before_produce_ns", "produce_ns", "after_produce_ns",
            "pre_commit_ns", "commit_ns", "post_commit_ns",
        ).forEach { suffix ->
            assertFalse(extras.has(suffix), "未进入 produce 时不得输出 $suffix（不补 0）: $extras")
        }
        assertFalse(extras.has("commit_entered"), "produced=false 时不输出提交相关事实: $extras")
        assertFalse(extras.has("commit_calls"))
    }

    /** P8：重复进入 commitRefresh —— 第一层照常，第二层不输出，次数如实记录。 */
    @Test
    fun reenteredCommitKeepsTheFirstLayerAndDropsTheSecond() {
        val clock = ScriptedParticipationClock(listOf(0L, 10L, 20L, 40L, 50L, 60L))
        val record = participation(clock)

        record.enterProduce()
        record.enterCommit()
        record.exitCommit(completed = true)
        // 第二次进入提交：只累加次数，不覆盖首次读数、也不再取时。
        record.enterCommit()
        record.exitCommit(completed = true)
        record.exitProduce(completed = true)
        val snapshot = record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, errorKind = null)

        assertEquals(6, clock.reads, "重复进入不得重取边界（六个边界各一次）")
        val extras = snapshot.toExtras()
        assertEquals("2", extras["cache.participation.commit_calls"])
        assertEquals("true", extras["cache.participation.commit_entered"])
        assertEquals(10L, extras.ns("before_produce_ns"))
        assertEquals(40L, extras.ns("produce_ns"))
        assertEquals(60L, extras.ns("total_ns"))
        listOf("pre_commit_ns", "commit_ns", "post_commit_ns").forEach { suffix ->
            assertFalse(extras.has(suffix), "重复提交时第二层不得输出：$suffix: $extras")
        }
        assertEquals("true", extras["cache.participation.measurement_invalid"])
        assertTrue(
            extras["cache.participation.invalid_reason"]!!.contains("commit_reentered"),
            "重复进入提交必须可诊断: $extras",
        )
    }

    /** P8：重复进入 produce —— 只保留可得的 total 与事实/诊断字段，两层子区间都不输出。 */
    @Test
    fun reenteredProduceKeepsOnlyTotalAndFacts() {
        val clock = ScriptedParticipationClock(listOf(0L, 10L, 30L, 60L))
        val record = participation(clock)

        record.enterProduce()
        record.exitProduce(completed = true)
        record.enterProduce()
        record.exitProduce(completed = true)
        val snapshot = record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, errorKind = null)

        val extras = snapshot.toExtras()
        assertEquals("2", extras["cache.participation.produce_calls"])
        assertEquals("true", extras["cache.participation.produced"])
        assertEquals(60L, extras.ns("total_ns"))
        listOf(
            "before_produce_ns", "produce_ns", "after_produce_ns",
            "pre_commit_ns", "commit_ns", "post_commit_ns",
        ).forEach { suffix ->
            assertFalse(extras.has(suffix), "重复进入 produce 时不得输出子区间 $suffix: $extras")
        }
        assertEquals("true", extras["cache.participation.measurement_invalid"])
        assertTrue(
            extras["cache.participation.invalid_reason"]!!.contains("produce_reentered"),
            "重复进入 produce 必须可诊断: $extras",
        )
    }

    /** P8：produce 内的异常或取消 —— 区间端点可用时列入 interrupted，且耗时照常保留。 */
    @Test
    fun interruptedProduceAndCommitAreListedWhileTheirDurationsSurvive() {
        val clock = ScriptedParticipationClock(listOf(0L, 10L, 30L, 60L, 80L, 90L))
        val record = participation(clock)

        record.enterProduce()
        record.enterCommit()
        record.exitCommit(completed = false)
        record.exitProduce(completed = false)
        val snapshot = record.finish(ParticipationOutcome.Failed, result = null, errorKind = "SQLException")

        val extras = snapshot.toExtras()
        assertEquals("failed", extras["cache.participation.outcome"])
        assertFalse(extras.has("result"), "异常出口没有 result: $extras")
        assertEquals("SQLException", extras["cache.participation.error_kind"])
        assertEquals(20L, extras.ns("pre_commit_ns"))
        assertEquals(30L, extras.ns("commit_ns"))
        assertEquals(20L, extras.ns("post_commit_ns"))
        assertEquals("produce_ns,commit_ns", extras["cache.participation.interrupted"])
        assertFalse(extras.has("measurement_invalid"), "中断是正常业务路径，不是测量缺陷: $extras")
    }

    /** P8：execute 的后续清理失败不倒推 produce/commit 中断；取消按 cancelled 归类。 */
    @Test
    fun laterCleanupFailureDoesNotRetroactivelyInterruptProduce() {
        val clock = ScriptedParticipationClock(listOf(0L, 10L, 20L, 30L, 40L, 50L))
        val record = participation(clock)

        record.enterProduce()
        record.enterCommit()
        record.exitCommit(completed = true)
        record.exitProduce(completed = true)
        val snapshot = record.finish(ParticipationOutcome.Cancelled, result = null, errorKind = "JobCancellationException")

        val extras = snapshot.toExtras()
        assertEquals("cancelled", extras["cache.participation.outcome"])
        assertFalse(extras.has("interrupted"), "已正常结束的区间不得因后续清理失败被标成中断: $extras")
        assertEquals(30L, extras.ns("produce_ns"))
        assertEquals(10L, extras.ns("commit_ns"))
    }

    /**
     * P8：逐个令 t0 / t1 / c1 / c2 / t2 / t3 读数失败，逐项验证缺失端点规则。
     *
     * 每个边界的位置固定如下：1=t0、2=t1、3=c1、4=c2、5=t2、6=t3。
     */
    @Test
    fun eachMissingEndpointSuppressesExactlyItsDependentIntervals() {
        // 缺失读数 → 不得输出的区间（§4.7）。其余实际测得的区间必须保留。
        val expectations = mapOf(
            1 to setOf("total_ns", "before_produce_ns"),
            2 to setOf("before_produce_ns", "produce_ns", "pre_commit_ns"),
            3 to setOf("pre_commit_ns", "commit_ns"),
            4 to setOf("commit_ns", "post_commit_ns"),
            5 to setOf("produce_ns", "after_produce_ns", "post_commit_ns"),
            6 to setOf("total_ns", "after_produce_ns"),
        )
        val boundaries = mapOf(1 to "t0", 2 to "t1", 3 to "c1", 4 to "c2", 5 to "t2", 6 to "t3")

        expectations.forEach { (failOn, suppressed) ->
            val plan = listOf<Long?>(
                0L, 10L, 30L, 70L, 90L, 120L,
            ).toMutableList().also { it[failOn - 1] = null }
            val clock = ScriptedParticipationClock(plan)
            val record = participation(clock)

            record.enterProduce()
            record.enterCommit()
            record.exitCommit(completed = true)
            record.exitProduce(completed = true)
            val snapshot = record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, null)
            val extras = snapshot.toExtras()

            // 时刻表按缺失位置推导：t0=0,t1=10,c1=30,c2=70,t2=90,t3=120。
            val readings = listOf(0L, 10L, 30L, 70L, 90L, 120L)
            fun interval(from: Int, to: Int): Long? =
                if (from == failOn || to == failOn) null else readings[to - 1] - readings[from - 1]

            val all = linkedMapOf(
                "total_ns" to interval(1, 6),
                "before_produce_ns" to interval(1, 2),
                "produce_ns" to interval(2, 5),
                "after_produce_ns" to interval(5, 6),
                "pre_commit_ns" to interval(2, 3),
                "commit_ns" to interval(3, 4),
                "post_commit_ns" to interval(4, 5),
            )
            all.forEach { (suffix, expected) ->
                assertTrue(
                    suffix !in suppressed || expected == null,
                    "用例自身的期望表不自洽: $suffix",
                )
                assertEquals(
                    expected,
                    extras.ns(suffix),
                    "缺失 $boundaries[$failOn] 时 $suffix 的输出不符合 §4.7: $extras",
                )
            }
            // 已到达但读数缺失的边界必须可诊断；未进入的边界不在名单里。
            assertEquals(boundaries[failOn], extras["cache.participation.missing_boundaries"], "$extras")
            assertEquals("true", extras["cache.participation.measurement_invalid"])
            assertTrue(
                extras["cache.participation.invalid_reason"]!!.startsWith("clock_error:"),
                "读数失败必须标 clock_error 为首因: $extras",
            )
            // 结构事实与读数无关：读数失败不得把「已进入」抹成「未进入」。
            assertEquals("true", extras["cache.participation.produced"], "$extras")
            assertEquals("true", extras["cache.participation.commit_entered"], "$extras")
            assertEquals("1", extras["cache.participation.produce_calls"])
            assertEquals("1", extras["cache.participation.commit_calls"])
        }
    }

    /** P8：每个边界只尝试取时一次 —— 读数失败也不补读，后续真实边界照常尝试。 */
    @Test
    fun failedReadsAreNotRetriedAndLaterBoundariesStillRead() {
        val clock = ScriptedParticipationClock(listOf(null, 10L, 30L, 70L, 90L, 120L))
        val record = participation(clock)

        record.enterProduce()
        record.enterCommit()
        record.exitCommit(completed = true)
        record.exitProduce(completed = true)
        val snapshot = record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, null)

        assertEquals(6, clock.reads, "六个边界各尝试一次，失败的 t0 不重试")
        assertEquals(6, snapshot.clockReads)
        val extras = snapshot.toExtras()
        assertFalse(extras.has("total_ns"), "t0 缺失 ⇒ total 不可算: $extras")
        assertFalse(extras.has("before_produce_ns"))
        assertEquals("t0", extras["cache.participation.missing_boundaries"])
        assertEquals(20L, extras.ns("pre_commit_ns"), "t0 失败不影响只依赖 t1/c1 的区间: $extras")
        assertEquals(40L, extras.ns("commit_ns"))
        assertEquals(20L, extras.ns("post_commit_ns"))
    }

    /** P8：时钟倒退 —— 标 invalid，保留原始负差值，不截断、不凑等式。 */
    @Test
    fun backwardsClockIsFlaggedInsteadOfBeingClamped() {
        // 只有 pre_commit 是负的（c1 < t1），其余区间仍为正：负值必须原样保留，正值不受影响。
        val clock = ScriptedParticipationClock(listOf(0L, 50L, 40L, 70L, 90L, 120L))
        val record = participation(clock)

        record.enterProduce()
        record.enterCommit()
        record.exitCommit(completed = true)
        record.exitProduce(completed = true)
        val snapshot = record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, null)
        val extras = snapshot.toExtras()

        assertEquals("true", extras["cache.participation.measurement_invalid"])
        assertTrue(
            extras["cache.participation.invalid_reason"]!!.contains("negative_interval"),
            "倒退必须标负区间: $extras",
        )
        assertEquals(-10L, extras.ns("pre_commit_ns"), "原始负差值必须保留用于诊断，不得截断成 0")
        assertEquals(120L, extras.ns("total_ns"), "不因一处负值丢弃其余已测得的区间")
        assertEquals(30L, extras.ns("commit_ns"))
    }

    /** P11（组件层）：时钟抛普通异常与取消 —— 不抛出、标 invalid、业务侧看不到异常。 */
    @Test
    fun clockFailureNeverThrowsAndIsFlagged() {
        val clock = ScriptedParticipationClock(listOf(null, 10L, null, 40L, 50L, 60L))
        val record = participation(clock)

        // 在**时钟故障**这一形状下，记录侧的每一步（进入、退出、收尾）都不把它抛给调用方。
        // 这**不**等于「本类在任何情况下都不抛异常」——那一层由仓库调用点的
        // runParticipationObservation 负责（CT.1b.1 §3），边界见类 KDoc。
        record.enterProduce()
        record.enterCommit()
        record.exitCommit(completed = true)
        record.exitProduce(completed = true)
        val snapshot = record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, null)

        assertEquals("true", snapshot.toExtras()["cache.participation.measurement_invalid"])
        assertTrue(snapshot.measurementInvalid)
        assertEquals("t0,c1", snapshot.toExtras()["cache.participation.missing_boundaries"])
        assertNull(snapshot.totalNs, "t0 缺失时 total 不可得（null，不是 0）")
    }

    /**
     * 时钟把 `CancellationException` 也抛出来时同样只是观测故障：记录侧吞掉它，
     * 不让「测量坏了」伪装成「业务被取消」。
     */
    @Test
    fun clockCancellationIsSwallowedAsAnObservationFailure() {
        val clock = CancellingParticipationClock()
        val record = participation(clock)

        record.enterProduce()
        record.exitProduce(completed = true)
        val snapshot = record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, null)

        assertTrue(snapshot.measurementInvalid)
        assertTrue(
            snapshot.invalidReason!!.startsWith("clock_error:"),
            "时钟抛的取消属于观测故障，标 clock_error 而不是把业务标成取消: ${snapshot.invalidReason}",
        )
        assertEquals("returned", snapshot.toExtras()["cache.participation.outcome"])
    }

    // ------------------------------------------------------------------
    // CT.1b.1 §2：**已进入的阶段必须收到对应的退出观测**。遗漏退出是测量自检缺口，
    // 不是「读数失败」——两者必须可区分，且都不能把未调用的退出观测塞进 missing_boundaries。
    // ------------------------------------------------------------------

    /** A1：遗漏 `exitCommit()` —— commit 段标为未收尾，但**不**伪造 c2、不补读。 */
    @Test
    fun missingCommitExitIsFlaggedAsUnclosedWithoutFakingEndpoints() {
        // t0=0、t1=10、c1=30、t2=90、t3=120；c2 从未被读取（因为没有调用退出观测）。
        val clock = ScriptedParticipationClock(listOf(0L, 10L, 30L, 90L, 120L))
        val record = participation(clock)

        record.enterProduce()
        record.enterCommit()
        // 故意不调用 exitCommit()
        record.exitProduce(completed = true)
        val snapshot = record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, errorKind = null)

        assertEquals(5, clock.reads, "已到达的边界仍各只取时一次，不补读 c2")
        val extras = snapshot.toExtras()
        assertEquals("true", extras["cache.participation.produced"])
        assertEquals("true", extras["cache.participation.commit_entered"])
        assertEquals(120L, extras.ns("total_ns"))
        assertEquals(10L, extras.ns("before_produce_ns"))
        assertEquals(80L, extras.ns("produce_ns"))
        assertEquals(30L, extras.ns("after_produce_ns"))
        assertEquals(20L, extras.ns("pre_commit_ns"), "端点完整的区间必须保留")
        assertFalse(extras.has("commit_ns"), "c2 没有读数 ⇒ commit_ns 不存在（不补 0、不补读）: $extras")
        assertFalse(extras.has("post_commit_ns"))
        assertEquals("true", extras["cache.participation.measurement_invalid"])
        assertEquals(
            "phase_unclosed:commit",
            extras["cache.participation.invalid_reason"],
            "遗漏退出必须可诊断: $extras",
        )
        assertFalse(extras.has("missing_boundaries"), "未调用的退出观测不是「读数缺失」: $extras")
        assertFalse(extras.has("interrupted"), "遗漏退出不是中断: $extras")
    }

    /** A2：遗漏 `exitProduce()` —— produce 段标为未收尾，t2 不进 missing_boundaries。 */
    @Test
    fun missingProduceExitIsFlaggedAsUnclosedWithoutFakingEndpoints() {
        val clock = ScriptedParticipationClock(listOf(0L, 10L, 120L))
        val record = participation(clock)

        record.enterProduce()
        // 故意不调用 exitProduce()
        val snapshot = record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, errorKind = null)

        assertEquals(3, clock.reads, "t0/t1/t3 各一次，不补读 t2")
        val extras = snapshot.toExtras()
        assertEquals("true", extras["cache.participation.produced"])
        assertEquals("false", extras["cache.participation.commit_entered"])
        assertEquals(120L, extras.ns("total_ns"))
        assertEquals(10L, extras.ns("before_produce_ns"))
        assertFalse(extras.has("produce_ns"), "$extras")
        assertFalse(extras.has("after_produce_ns"), "$extras")
        listOf("pre_commit_ns", "commit_ns", "post_commit_ns").forEach { suffix ->
            assertFalse(extras.has(suffix), "未进入提交时第二层不输出 $suffix: $extras")
        }
        assertEquals("true", extras["cache.participation.measurement_invalid"])
        assertEquals("phase_unclosed:produce", extras["cache.participation.invalid_reason"], "$extras")
        assertFalse(extras.has("missing_boundaries"), "t2 从未到达，不得列进读数缺失名单: $extras")
    }

    /** A3：produce 与 commit 同时遗漏 —— 用固定顺序列出，且顺序稳定。 */
    @Test
    fun bothMissingExitsAreListedInAFixedOrder() {
        val clock = ScriptedParticipationClock(listOf(0L, 10L, 30L, 120L))
        val record = participation(clock)

        record.enterProduce()
        record.enterCommit()
        val snapshot = record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, errorKind = null)

        val extras = snapshot.toExtras()
        assertEquals(
            "phase_unclosed:commit,produce",
            extras["cache.participation.invalid_reason"],
            "同时遗漏时按固定顺序列出: $extras",
        )
        assertEquals("true", extras["cache.participation.measurement_invalid"])
        assertEquals(120L, extras.ns("total_ns"), "端点完整的区间仍保留")
        assertEquals(20L, extras.ns("pre_commit_ns"), "端点完整的区间仍保留")
        assertFalse(extras.has("produce_ns"), "$extras")
        assertFalse(extras.has("commit_ns"), "$extras")
        assertFalse(extras.has("missing_boundaries"), "$extras")
    }

    /** A3：退出观测**被调用过**但读数失败 —— 那是 `clock_error`，不得误报成「退出未调用」。 */
    @Test
    fun failedExitReadingIsNotReportedAsAnUnclosedExit() {
        // 第 4 次取时（c2）失败。
        val clock = ScriptedParticipationClock(listOf(0L, 10L, 30L, null, 90L, 120L))
        val record = participation(clock)

        record.enterProduce()
        record.enterCommit()
        record.exitCommit(completed = true)
        record.exitProduce(completed = true)
        val snapshot = record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, errorKind = null)

        assertEquals(6, clock.reads)
        val extras = snapshot.toExtras()
        assertEquals("c2", extras["cache.participation.missing_boundaries"], "$extras")
        assertTrue(
            extras["cache.participation.invalid_reason"]!!.startsWith("clock_error:"),
            "读数失败才是 clock_error: $extras",
        )
        assertFalse(
            extras["cache.participation.invalid_reason"]!!.contains("phase_unclosed"),
            "调用过退出观测就不是遗漏退出: $extras",
        )
        assertFalse(extras.has("commit_ns"), "$extras")
        assertFalse(extras.has("post_commit_ns"), "$extras")
    }

    /** A3：较早的 `clock_error` 与后续遗漏退出并存 —— 保留首因，记录仍 invalid，已完成区间不丢。 */
    @Test
    fun earlierClockErrorSurvivesAlongsideAnUnclosedExit() {
        // 取时顺序：t0=0、t1 失败、c1=30、t2=90、t3=120；进入提交但**不调用** exitCommit。
        val clock = ScriptedParticipationClock(listOf(0L, null, 30L, 90L, 120L))
        val record = participation(clock)

        record.enterProduce()
        record.enterCommit()
        record.exitProduce(completed = true)
        val snapshot = record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, errorKind = null)

        assertEquals(5, clock.reads)
        val extras = snapshot.toExtras()
        assertEquals("true", extras["cache.participation.measurement_invalid"])
        assertTrue(
            extras["cache.participation.invalid_reason"]!!.startsWith("clock_error:"),
            "首因必须保留，不被后续的遗漏退出顶替: $extras",
        )
        assertEquals("t1", extras["cache.participation.missing_boundaries"], "$extras")
        assertEquals(120L, extras.ns("total_ns"), "已完成区间不得丢失")
        assertEquals("true", extras["cache.participation.commit_entered"], "进入事实与读数无关")
    }

    /** A3：正常路径不误报 —— 未进入 produce、或 produce 一次但未提交，都不是「遗漏退出」。 */
    @Test
    fun normalPathsWithoutProduceOrWithoutCommitAreNotFlagged() {
        val untouched = participation(ScriptedParticipationClock(listOf(0L, 40L))).let { record ->
            record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, errorKind = null)
        }
        val untouchedExtras = untouched.toExtras()
        assertFalse(untouchedExtras.has("measurement_invalid"), "从未进入任何阶段不得报遗漏退出: $untouchedExtras")

        val produceOnly = participation(ScriptedParticipationClock(listOf(0L, 10L, 25L, 30L))).let { record ->
            record.enterProduce()
            record.exitProduce(completed = true)
            record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, errorKind = null)
        }
        val produceOnlyExtras = produceOnly.toExtras()
        assertFalse(
            produceOnlyExtras.has("measurement_invalid"),
            "produce 一次且正常收尾不得报遗漏退出: $produceOnlyExtras",
        )
        assertEquals("false", produceOnlyExtras["cache.participation.commit_entered"])
    }

    // ------------------------------------------------------------------
    // CT.1b.1 §3：观测保护边界。测试打的是**生产实际使用**的那个 helper，
    // 不是测试里另写的 try/catch。
    // ------------------------------------------------------------------

    /** A4：观测动作抛普通异常或 `CancellationException` 都不外泄，且不递归、不重试。 */
    @Test
    fun observationGuardKeepsFailuresInsideAndDoesNotRetry() {
        var ordinaryRuns = 0
        val ordinary = runParticipationObservation {
            ordinaryRuns += 1
            throw IllegalStateException("observation exploded")
        }
        assertFalse(ordinary, "观测失败必须报告为失败，而不是抛出")
        assertEquals(1, ordinaryRuns, "只执行一次，不重试")

        var cancellationRuns = 0
        val cancelled = runParticipationObservation {
            cancellationRuns += 1
            throw kotlinx.coroutines.CancellationException("observation cancelled")
        }
        assertFalse(cancelled, "观测自身的取消属于观测故障，不得外泄")
        assertEquals(1, cancellationRuns)

        var successRuns = 0
        val succeeded = runParticipationObservation { successRuns += 1 }
        assertTrue(succeeded, "正常观测必须报告成功")
        assertEquals(1, successRuns)
    }

    /**
     * A4：保护块**只**执行观测 lambda —— 失败时调用方仍继续往下走，故紧随其后的「业务」语句
     * 照常执行一次。这条是 `measuredExecute` 里「先建记录、再执行 produce」顺序的组件级镜像；
     * 生产调用点上「建记录失败仍执行一次业务」由 §报告的保护范围清单 + 静态核对覆盖。
     */
    @Test
    fun failedObservationDoesNotConsumeTheFollowingBusinessStep() {
        var record: CacheParticipationTiming? = null
        var businessRuns = 0

        val created = runParticipationObservation {
            // 与生产调用点同一形状：失败时记录保持为空。
            throw IllegalStateException("begin exploded")
        }
        if (created) {
            record = participation(ScriptedParticipationClock(listOf(0L)))
        }
        businessRuns += 1

        assertFalse(created)
        assertNull(record, "创建观测失败 ⇒ 本次没有参与记录")
        assertEquals(1, businessRuns, "业务步骤仍执行一次（不是零次、不是两次）")
    }

    /**
     * 键名契约：本文件其余断言与 `log-viewer` 的保持性用例都用**字面量**钉键名，这里把
     * `LogContext` 常量逐条钉到同一批字面量上——常量一旦漂移（改名、改前缀、复制粘贴漏改）即红。
     */
    @Test
    fun participationKeysAreTheRegisteredLogContextConstants() {
        assertEquals("cache.participation.", LogContext.CACHE_PARTICIPATION_PREFIX)
        assertEquals("cache.participation.version", LogContext.CACHE_PARTICIPATION_VERSION)
        assertEquals("cache.participation.site", LogContext.CACHE_PARTICIPATION_SITE)
        assertEquals("cache.participation.produced", LogContext.CACHE_PARTICIPATION_PRODUCED)
        assertEquals("cache.participation.produce_calls", LogContext.CACHE_PARTICIPATION_PRODUCE_CALLS)
        assertEquals("cache.participation.commit_entered", LogContext.CACHE_PARTICIPATION_COMMIT_ENTERED)
        assertEquals("cache.participation.commit_calls", LogContext.CACHE_PARTICIPATION_COMMIT_CALLS)
        assertEquals("cache.participation.outcome", LogContext.CACHE_PARTICIPATION_OUTCOME)
        assertEquals("cache.participation.result", LogContext.CACHE_PARTICIPATION_RESULT)
        assertEquals("cache.participation.error_kind", LogContext.CACHE_PARTICIPATION_ERROR_KIND)
        assertEquals("cache.participation.interrupted", LogContext.CACHE_PARTICIPATION_INTERRUPTED)
        assertEquals("cache.participation.measurement_invalid", LogContext.CACHE_PARTICIPATION_MEASUREMENT_INVALID)
        assertEquals("cache.participation.invalid_reason", LogContext.CACHE_PARTICIPATION_INVALID_REASON)
        assertEquals("cache.participation.missing_boundaries", LogContext.CACHE_PARTICIPATION_MISSING_BOUNDARIES)
        assertEquals("cache.participation.clock_reads", LogContext.CACHE_PARTICIPATION_CLOCK_READS)
        assertEquals(ParticipationInterval.loggedOrder.size, ParticipationInterval.loggedOrder.distinct().size)

        // 取值也必须与 ADR 固定的一致（消费方按这些串判断，不是按常量名）。
        assertEquals("cp1", CacheParticipationTiming.VERSION)
        assertEquals(
            listOf("genres_observe", "resource_observe", "load", "membership"),
            CacheParticipationSite.entries.map { it.logValue },
        )
        assertEquals(listOf("returned", "failed", "cancelled"), ParticipationOutcome.entries.map { it.logValue })
        assertEquals(listOf("success", "failure"), ParticipationResult.entries.map { it.logValue })
        assertEquals(
            listOf(
                "total_ns", "before_produce_ns", "produce_ns", "after_produce_ns",
                "pre_commit_ns", "commit_ns", "post_commit_ns",
            ),
            ParticipationInterval.loggedOrder.map { it.suffix },
        )
        assertEquals(
            listOf("t0", "t1", "c1", "c2", "t2", "t3"),
            ParticipationBoundary.canonicalOrder.map { it.label },
        )
        // 分类键沿用 CT.1 已有的三个，不新造操作身份。
        assertEquals("cache.identity", LogContext.EXTRA_CACHE_IDENTITY)
        assertEquals("cache.kind", LogContext.EXTRA_CACHE_KIND)
        assertEquals("cache.intent", LogContext.EXTRA_CACHE_INTENT)
    }

    /** 一次记录里出现的 `cache.participation.*` 键，全部来自常量或「前缀 + 区间后缀」。 */
    @Test
    fun participationExtraKeysAreExactlyTheRegisteredOnes() {
        val registered = setOf(
            LogContext.CACHE_PARTICIPATION_VERSION,
            LogContext.CACHE_PARTICIPATION_SITE,
            LogContext.CACHE_PARTICIPATION_PRODUCED,
            LogContext.CACHE_PARTICIPATION_PRODUCE_CALLS,
            LogContext.CACHE_PARTICIPATION_COMMIT_ENTERED,
            LogContext.CACHE_PARTICIPATION_COMMIT_CALLS,
            LogContext.CACHE_PARTICIPATION_OUTCOME,
            LogContext.CACHE_PARTICIPATION_RESULT,
            LogContext.CACHE_PARTICIPATION_ERROR_KIND,
            LogContext.CACHE_PARTICIPATION_INTERRUPTED,
            LogContext.CACHE_PARTICIPATION_MEASUREMENT_INVALID,
            LogContext.CACHE_PARTICIPATION_INVALID_REASON,
            LogContext.CACHE_PARTICIPATION_MISSING_BOUNDARIES,
            LogContext.CACHE_PARTICIPATION_CLOCK_READS,
        ) + ParticipationInterval.loggedOrder.map { LogContext.CACHE_PARTICIPATION_PREFIX + it.suffix }

        // 成功样本：带 result、commit_entered 与全部七个区间。
        val ok = participation(ScriptedParticipationClock(listOf(0L, 10L, 30L, 70L, 90L, 120L))).let { record ->
            record.enterProduce()
            record.enterCommit()
            record.exitCommit(completed = true)
            record.exitProduce(completed = true)
            record.finish(ParticipationOutcome.Returned, ParticipationResult.Success, null)
        }
        // 退化样本：失败出口（无 result）+ 中断 + 负区间 + 缺失边界。
        val degraded = participation(ScriptedParticipationClock(listOf(0L, 10L, 5L, 20L, 30L, null))).let { record ->
            record.enterProduce()
            record.enterCommit()
            record.exitCommit(completed = false)
            record.exitProduce(completed = false)
            record.finish(ParticipationOutcome.Failed, result = null, errorKind = "IllegalStateException")
        }

        listOf(ok, degraded).forEach { snapshot ->
            val keys = snapshot.toExtras().keys.filter { it.startsWith(LogContext.CACHE_PARTICIPATION_PREFIX) }
            assertEquals(emptyList(), keys.filterNot { it in registered }, "$keys 里有未登记的键")
        }
        assertEquals(
            registered,
            (ok.toExtras().keys + degraded.toExtras().keys)
                .filter { it.startsWith(LogContext.CACHE_PARTICIPATION_PREFIX) }
                .toSet(),
            "两个样本合起来必须覆盖全部已登记键（新增键要同步登记）",
        )
    }

    private class CancellingParticipationClock : () -> Long {
        override fun invoke(): Long = throw kotlinx.coroutines.CancellationException("clock cancelled")
    }
}
