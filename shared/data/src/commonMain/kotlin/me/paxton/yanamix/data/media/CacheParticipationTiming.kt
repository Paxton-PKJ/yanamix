package me.paxton.yanamix.data.media

import me.paxton.yanamix.platform.api.logging.LogContext

/**
 * 一次**协调器参与**（一次 `CacheInFlightCoordinator.execute` 调用）的耗时记录（CT.1b，ADR-0075）。
 *
 * ## 计量单位
 *
 * **一次 `execute` 调用 = 一次参与**。不是一次 HTTP 请求、不是一次页面刷新、不是一次提交尝试、
 * 也不是某个 `CacheIdentity` 的生命周期。同一次参与里可能包含 0 次或 1 次 `commitRefresh`
 * （后者是提交尝试，由 [CacheCommitTiming] 另行计量）。
 *
 * ## 归属方式：每次调用独立记录，经 produce 闭包与上下文显式传递
 *
 * 记录在**调用 `execute` 之前**创建，经 produce 闭包参数与 `CacheRefreshContext.participationTiming`
 * 显式下传。不使用仓库级「当前记录」、全局变量、裸 `ThreadLocal` 或协程上下文元素，因此：
 * 重叠的两次调用各持一份记录；不同仓库实例即使共用同一个协调器也不共享记录；不经 `execute`
 * 的路径（materializer 旁路、详情/人物详情写入）**不产生**任何参与记录，也不会被卷进别的参与。
 *
 * 本类不新增唯一请求 ID、不做跨记录配对表，也不按 identity / trace / 日志相邻关系强行配对。
 *
 * ## 六个边界与两层区间
 *
 * | 边界 | 位置 |
 * |---|---|
 * | t0 | 调用 `execute` 之前 |
 * | t1 | 实际进入 produce 的首个观测点 |
 * | c1 | `commitRefresh` 入口（早于既有 `.12` 面包屑） |
 * | c2 | `commitRefresh` 返回或抛出 |
 * | t2 | produce 返回或抛出 |
 * | t3 | `execute` 返回或抛出之后、汇总格式化之前 |
 *
 * 第一层（父项 [ParticipationInterval.Total]）：`before_produce` / `produce` / `after_produce`；
 * 第二层（父项 [ParticipationInterval.Produce]）：`pre_commit` / `commit` / `post_commit`。
 * **相邻区间复用同一个边界读数**，故结构完整时两个和式恒等成立（整数相减，无舍入）。
 *
 * **两侧外围区间都不是纯锁等待**：`before_produce` 是登记、角色判定、搭车等待、重新竞争与调度恢复
 * 的复合区间；`after_produce` 是结果发布 / 清理、参与计数变化、可能的 registryMutex 等待与调度恢复
 * 的复合区间。本记录**不能**单独识别实际阻塞者。
 *
 * ## 三种事实与读数无关
 *
 * `produced` / `produce_calls` / `commit_entered` / `commit_calls` 由**进入次数**决定，
 * 与时钟是否读取成功无关：读数失败不得把「已进入」抹成「未进入」。
 *
 * `produced = false` **不等于** joined——也可能在登记前/登记中取消，或接收其他生产者的异常。
 *
 * ## 重复进入
 *
 * `produce_calls > 1` 记 `produce_reentered`，只保留 total 与事实字段，不出两层子区间；
 * `produce_calls == 1 && commit_calls > 1` 记 `commit_reentered`，第一层照常，第二层不输出。
 * 重复进入只让**测量**无效，不阻止也不减少任何业务调用。
 *
 * ## 遗漏退出与读数失败是两件事
 *
 * 已**进入**的阶段必须收到对应的退出观测。`finish` 收尾时自检：[enterProduce] 之后没有
 * [exitProduce]、或 [enterCommit] 之后没有 [exitCommit] 时，记 `phase_unclosed:...` 并标无效测量。
 * 它与「退出观测被调用过、但那次取时失败」严格区分：
 *
 * | 情况 | 处置 |
 * |---|---|
 * | 从未进入该阶段 | 沿用既有缺键规则，不标遗漏退出 |
 * | 调用了退出观测、读数失败 | `clock_error:*`，该边界列入 `missing_boundaries` |
 * | 进入过但没有调用退出观测 | `phase_unclosed:*` 结构性无效，**不补读、不伪造端点、不进 `missing_boundaries`** |
 * | 重复进入 | 沿用 `produce_reentered` / `commit_reentered` 规则 |
 *
 * ## 测量自身的失败与本类的保护范围
 *
 * 本类**只**保证：它的取时失败、重复进入、遗漏退出与负区间都被记成诊断，不向外抛异常——
 * 这些都在本类内部用 try/catch 处理，连 `CancellationException` 也一并吞掉（时钟抛出的取消不是
 * 业务取消，放它逃出去会把「测量坏了」伪装成「业务被取消」）。
 *
 * 这**不等于**「所有公开方法在任何情况下都不会抛异常」：类内部的记录结构一旦出现未预期的失败
 * （例如构造期或状态更新期的意外异常），本类不做兜底。仓库侧的调用点用
 * [runParticipationObservation] 包住每一步观测，那才是「观测故障不影响业务」的边界所在。
 */
internal class CacheParticipationTiming private constructor(
    private val nanoTime: () -> Long,
    val site: CacheParticipationSite,
    val identityLogId: String,
    val kindName: String,
    val intentName: String,
) {
    /**
     * 每个边界**只尝试取时一次**，且首次读数一旦记下就不再覆盖。
     *
     * 值缺失（null）与「从未到达」是两件事：前者进 [CacheParticipationSnapshot.missingBoundaries]，
     * 后者根本不在这个 map 里。重复到达同一个边界也不重读——那会让第二个片段冒充第一个的终点。
     */
    private val readings = mutableMapOf<ParticipationBoundary, Long?>()

    private var produceCalls = 0
    private var commitCalls = 0
    private var produceInterrupted = false
    private var commitInterrupted = false

    /**
     * 退出观测**是否被调用过**（与那次读数是否成功无关）。用于把「遗漏退出」与「读数失败」
     * 分开：只有前者才记 `phase_unclosed`。
     */
    private var produceExited = false
    private var commitExited = false

    /** 本参与对象自己的取时次数（含失败的尝试），用于估算测量自身开销的量级。 */
    private var clockReads = 0
    private var invalidReason: String? = null

    companion object {
        /**
         * 记录版本，写进 `cache.participation.version`。消费方据此判断字段语义。
         *
         * `cp1`（CT.1b 初版）：六个边界、两层区间、重复进入与缺失端点的门控规则。
         */
        const val VERSION = "cp1"

        fun begin(
            nanoTime: () -> Long,
            site: CacheParticipationSite,
            identity: CacheIdentity,
            intentName: String,
        ): CacheParticipationTiming = CacheParticipationTiming(
            nanoTime = nanoTime,
            site = site,
            identityLogId = identity.stableLogId(),
            kindName = identity.kind,
            intentName = intentName,
        ).also { it.capture(ParticipationBoundary.T0) }
    }

    /** 进入 produce 的**首个观测点**；重复进入只累加次数，不覆盖首次读数。 */
    fun enterProduce() {
        produceCalls += 1
        if (produceCalls == 1) capture(ParticipationBoundary.T1) else noteInvalid("produce_reentered")
    }

    /** produce 返回或抛出；[completed] 为假表示它是被异常或取消打断的。 */
    fun exitProduce(completed: Boolean) {
        produceExited = true
        if (!completed) produceInterrupted = true
        capture(ParticipationBoundary.T2)
    }

    /** `commitRefresh` 入口，早于既有 `.12` 面包屑。 */
    fun enterCommit() {
        commitCalls += 1
        if (commitCalls == 1) capture(ParticipationBoundary.C1) else noteInvalid("commit_reentered")
    }

    /** `commitRefresh` 返回或抛出；[completed] 为假表示它是被异常或取消打断的。 */
    fun exitCommit(completed: Boolean) {
        commitExited = true
        if (!completed) commitInterrupted = true
        capture(ParticipationBoundary.C2)
    }

    /**
     * 固定 t3 并产出快照。本方法不再取时，故重复读取快照不产生新边界。
     *
     * 结构门控先于端点门控：未进入 produce 时只输出 `total`；重复进入 produce 时两层子区间都不输出；
     * produce 恰好一次但重复进入提交时，第一层照常、第二层不输出。
     */
    fun finish(
        outcome: ParticipationOutcome,
        result: ParticipationResult?,
        errorKind: String?,
    ): CacheParticipationSnapshot {
        capture(ParticipationBoundary.T3)
        // 遗漏退出是**结构**问题，与随后算出的区间无关，故先记诊断（首因规则见 noteUnclosedPhases）。
        noteUnclosedPhases()

        val produced = produceCalls > 0
        val singleProduce = produceCalls == 1
        val singleCommit = singleProduce && commitCalls == 1

        val intervals = linkedMapOf<ParticipationInterval, Long>()
        fun captureInterval(
            key: ParticipationInterval,
            from: ParticipationBoundary,
            to: ParticipationBoundary,
            gated: Boolean = true,
        ) {
            if (!gated) return
            val start = readings[from] ?: return
            val end = readings[to] ?: return
            val value = end - start
            // 不做 coerceAtLeast(0)：负区间是测量缺陷，原始差值必须留着诊断，账不能被抹平。
            if (value < 0) noteInvalid("negative_interval:" + key.suffix)
            intervals[key] = value
        }
        captureInterval(ParticipationInterval.Total, ParticipationBoundary.T0, ParticipationBoundary.T3)
        captureInterval(ParticipationInterval.BeforeProduce, ParticipationBoundary.T0, ParticipationBoundary.T1, singleProduce)
        captureInterval(ParticipationInterval.Produce, ParticipationBoundary.T1, ParticipationBoundary.T2, singleProduce)
        captureInterval(ParticipationInterval.AfterProduce, ParticipationBoundary.T2, ParticipationBoundary.T3, singleProduce)
        captureInterval(ParticipationInterval.PreCommit, ParticipationBoundary.T1, ParticipationBoundary.C1, singleCommit)
        captureInterval(ParticipationInterval.Commit, ParticipationBoundary.C1, ParticipationBoundary.C2, singleCommit)
        captureInterval(ParticipationInterval.PostCommit, ParticipationBoundary.C2, ParticipationBoundary.T2, singleCommit)

        val interrupted = buildList {
            // 只列「因异常或取消退出、且两个端点都可用」的区间：端点缺失时通过 missing_boundaries
            // 诊断，不为它虚构中断耗时。`DomainResult.Failure` 是正常返回，永远不在这里。
            if (produceInterrupted && intervals.containsKey(ParticipationInterval.Produce)) add(ParticipationInterval.Produce)
            if (commitInterrupted && intervals.containsKey(ParticipationInterval.Commit)) add(ParticipationInterval.Commit)
        }

        return CacheParticipationSnapshot(
            version = VERSION,
            site = site,
            identityLogId = identityLogId,
            kindName = kindName,
            intentName = intentName,
            outcome = outcome,
            result = result,
            errorKind = errorKind,
            produced = produced,
            produceCalls = produceCalls,
            commitEntered = produced && commitCalls > 0,
            commitCalls = commitCalls,
            intervals = intervals,
            interrupted = interrupted,
            invalidReason = invalidReason,
            missingBoundaries = ParticipationBoundary.canonicalOrder.filter {
                readings.containsKey(it) && readings[it] == null
            },
            clockReads = clockReads,
        )
    }

    /**
     * 结构性自检（CT.1b.1 §2）：**已进入**的阶段必须收到对应的退出观测。
     *
     * 与「读数失败」严格区分：退出观测被调用过但那次取时失败，留下的是 `clock_error` 与
     * `missing_boundaries`；这里处理的是退出观测**从未被调用**——那不是 0、也不是读数缺失，
     * 而是记录少了一段，故标结构性无效。**不补读、不伪造端点，也不把它塞进 `missing_boundaries`。**
     *
     * 固定顺序 `commit,produce`（本单工单给定的列举顺序）；有多个原因时 [noteInvalid] 只留首因，
     * 故更早的 `clock_error` / `*_reentered` 不会被它顶替。
     */
    private fun noteUnclosedPhases() {
        val unclosed = buildList {
            if (commitCalls > 0 && !commitExited) add("commit")
            if (produceCalls > 0 && !produceExited) add("produce")
        }
        if (unclosed.isNotEmpty()) noteInvalid("phase_unclosed:" + unclosed.joinToString(","))
    }

    /** 到达一个边界：每个边界只尝试一次，失败也记账（不重试、不用旧读数或 0 顶替）。 */
    private fun capture(boundary: ParticipationBoundary) {
        if (readings.containsKey(boundary)) return
        clockReads++
        readings[boundary] = try {
            nanoTime()
        } catch (error: Throwable) {
            // 连 CancellationException 也一并吞掉：时钟抛出的取消属于观测故障，放它逃出去会把
            // 「测量坏了」伪装成「业务被取消」。
            noteInvalid("clock_error:" + error::class.simpleName)
            null
        }
    }

    private fun noteInvalid(reason: String) {
        // 只保留首个原因：后续原因多是首因的连锁反应，全列反而掩盖根因。缺席的信息各自单独成键
        // （missing_boundaries），不因首因存在而被顶掉。
        if (invalidReason == null) invalidReason = reason
    }
}

/**
 * 观测保护块：执行一次**观测动作**，吞掉它抛出的一切（含 `CancellationException`），返回是否成功。
 *
 * 用于两类观测步骤：
 * - CT.1b/CT.1b.1 的参与记录（建记录、四个边界观测、固定终点与快照、汇总的 extras 与发送）；
 * - CT.4 的业务写锁记录（建记录、四个边界观测、快照与发送）。
 *
 * **绝不包裹**业务执行体：`execute` / `produce` / `commitRefreshBody`，以及原 `withLock` 内的业务块
 * ——业务 lambda 抛出的异常必须原样传播，外层既有的 `withStorageErrorMapping` / `Flow.catch`
 * 等映射也继续按原规则生效。
 *
 * 返回 `false` 表示这一步不可信：调用方必须**放弃整条观测**（不再发汇总），而不是带着缺失步骤
 * 继续输出一条看似正常的记录。本函数不做调度、不重试、不接触日志框架。
 */
internal inline fun runParticipationObservation(observation: () -> Unit): Boolean =
    try {
        observation()
        true
    } catch (_: Throwable) {
        // 观测量自己抛出的取消也属于观测故障，不是业务取消；不重试、不补发、不向外传播。
        false
    }

/** 参与发生的调用点。取值即 `cache.participation.site`。 */
internal enum class CacheParticipationSite(val logValue: String) {
    GenresObserve("genres_observe"),
    ResourceObserve("resource_observe"),
    Load("load"),
    Membership("membership"),
}

/**
 * 参与级结果（`cache.participation.outcome`）：**execute 的出口形态**，不是物理提交结果，
 * 也不是业务成功/失败——后者是 [ParticipationResult]。
 */
internal enum class ParticipationOutcome(val logValue: String) {
    /** execute 正常返回了 `DomainResult`。 */
    Returned("returned"),

    /** execute 抛出非 `CancellationException`。 */
    Failed("failed"),

    /** execute 抛出 `CancellationException`。 */
    Cancelled("cancelled"),
}

/** 仅在 [ParticipationOutcome.Returned] 时输出：按 execute 实际返回的 `DomainResult` 分类。 */
internal enum class ParticipationResult(val logValue: String) {
    Success("success"),
    Failure("failure"),
}

/**
 * 参与记录的区间键。父项与子项的关系见 [CacheParticipationTiming] 的类注释。
 *
 * **未进入或重复进入时对应键不输出**（不是 0）；0 是一个测得的零耗时。
 */
internal enum class ParticipationInterval(val suffix: String) {
    Total("total_ns"),
    BeforeProduce("before_produce_ns"),
    Produce("produce_ns"),
    AfterProduce("after_produce_ns"),
    PreCommit("pre_commit_ns"),
    Commit("commit_ns"),
    PostCommit("post_commit_ns"),
    ;

    companion object {
        /** 输出顺序：第一层（父项在其子项之前）→ 第二层。 */
        val loggedOrder: List<ParticipationInterval> = listOf(
            Total,
            BeforeProduce,
            Produce,
            AfterProduce,
            PreCommit,
            Commit,
            PostCommit,
        )
    }
}

/** 参与记录的六个边界。`missing_boundaries` 用 [label] 编码，列出**已到达但读数缺失**的边界。 */
internal enum class ParticipationBoundary(val label: String) {
    T0("t0"),
    T1("t1"),
    C1("c1"),
    C2("c2"),
    T2("t2"),
    T3("t3"),
    ;

    companion object {
        /** 稳定输出顺序。 */
        val canonicalOrder: List<ParticipationBoundary> = listOf(T0, T1, C1, C2, T2, T3)
    }
}

/** 一次参与收尾后的不可变快照：所有字段在同一条汇总记录里，不需要按日志相邻关系拼接。 */
internal data class CacheParticipationSnapshot(
    val version: String,
    val site: CacheParticipationSite,
    val identityLogId: String,
    val kindName: String,
    val intentName: String,
    val outcome: ParticipationOutcome,
    /** 仅 [ParticipationOutcome.Returned] 时非空。 */
    val result: ParticipationResult?,
    /** 仅 execute 抛异常时非空；只记类简单名，不记消息或 payload。 */
    val errorKind: String?,
    /** 是否实际进入过 produce。与读数是否成功无关。 */
    val produced: Boolean,
    val produceCalls: Int,
    val commitEntered: Boolean,
    val commitCalls: Int,
    /** 已测得的区间 → 纳秒。未进入、被结构门控挡住或端点缺失的区间**不在** map 里。 */
    val intervals: Map<ParticipationInterval, Long>,
    /** 因异常或取消退出、且两个端点都可用而被计入的区间，稳定顺序为 produce → commit。 */
    val interrupted: List<ParticipationInterval>,
    val invalidReason: String?,
    val missingBoundaries: List<ParticipationBoundary>,
    val clockReads: Int,
) {
    val measurementInvalid: Boolean get() = invalidReason != null

    /** 本次参与的 total 纳秒数；不可得时为 null（**不是** 0）。 */
    val totalNs: Long? get() = intervals[ParticipationInterval.Total]

    /**
     * 转为日志 extras。键名一律加 `cache.participation.` 前缀；`_ns` 后缀的键值一律是纳秒整数字符串。
     *
     * 分类键沿用既有的 `cache.identity` / `cache.kind` / `cache.intent`，不伪造 HTTP `requestId`，
     * 也不写会驱动查看器状态的 `refresh.status` / `cache.result` / `cache.commit`。
     */
    fun toExtras(): Map<String, String> = buildMap {
        put(LogContext.CACHE_PARTICIPATION_VERSION, version)
        put(LogContext.CACHE_PARTICIPATION_SITE, site.logValue)
        put(LogContext.CACHE_PARTICIPATION_PRODUCED, produced.toString())
        put(LogContext.CACHE_PARTICIPATION_PRODUCE_CALLS, produceCalls.toString())
        if (produced) {
            put(LogContext.CACHE_PARTICIPATION_COMMIT_ENTERED, commitEntered.toString())
            put(LogContext.CACHE_PARTICIPATION_COMMIT_CALLS, commitCalls.toString())
        }
        put(LogContext.CACHE_PARTICIPATION_OUTCOME, outcome.logValue)
        result?.let { put(LogContext.CACHE_PARTICIPATION_RESULT, it.logValue) }
        errorKind?.let { put(LogContext.CACHE_PARTICIPATION_ERROR_KIND, it) }
        ParticipationInterval.loggedOrder.forEach { key ->
            intervals[key]?.let { put(LogContext.CACHE_PARTICIPATION_PREFIX + key.suffix, it.toString()) }
        }
        if (interrupted.isNotEmpty()) {
            put(LogContext.CACHE_PARTICIPATION_INTERRUPTED, interrupted.joinToString(",") { it.suffix })
        }
        invalidReason?.let {
            put(LogContext.CACHE_PARTICIPATION_MEASUREMENT_INVALID, "true")
            put(LogContext.CACHE_PARTICIPATION_INVALID_REASON, it)
        }
        if (missingBoundaries.isNotEmpty()) {
            put(
                LogContext.CACHE_PARTICIPATION_MISSING_BOUNDARIES,
                missingBoundaries.joinToString(",") { it.label },
            )
        }
        put(LogContext.CACHE_PARTICIPATION_CLOCK_READS, clockReads.toString())
        put(LogContext.EXTRA_CACHE_IDENTITY, identityLogId)
        put(LogContext.EXTRA_CACHE_KIND, kindName)
        put(LogContext.EXTRA_CACHE_INTENT, intentName)
    }
}
