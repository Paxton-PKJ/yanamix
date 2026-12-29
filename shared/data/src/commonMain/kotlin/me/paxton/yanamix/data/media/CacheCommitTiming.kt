package me.paxton.yanamix.data.media

import me.paxton.yanamix.platform.api.logging.LogContext
import kotlin.time.TimeSource

/**
 * 一次 `commitRefresh` 调用的分段耗时记录（CT.1，ADR-0075）。
 *
 * 计量单位：**一次 `commitRefresh` 调用 = 一次提交尝试**。不是一次 HTTP 请求、不是一次完整页面刷新、
 * 也不是某个 `CacheIdentity` 的全部生命周期。`commitRefresh` 之前的取数与之后的页面刷新都不在
 * [CommitTimingPhase.Total] 之内。
 *
 * 归属方式：**显式传递**。`commitRefresh` 入口创建本对象，经 write lambda 传给被测函数；不属于本次
 * 尝试的调用（`materializeEpisodeSummaryFromCachedSeries` 那条 `PendingOperationStore` 旁路）不传，
 * 也不因「仓库里有一个当前测量对象」而被卷进来。故本类不含任何全局注册表或仓库级状态，
 * 不同尝试、不同仓库实例之间不共享可变测量状态。
 *
 * 本类只做四件事：单调计时、阶段状态与累计、层级算术校验、生成汇总字段。它不依赖 SQLDelight 驱动，
 * 也不感知事务——事务层级由调用方按 §3.3 显式告知（[beginTransactionEnter] 的返回值）。
 *
 * ## 三种阶段状态
 *
 * 1. **未进入**：[snapshot] 不产生该键。**不是 0**——0 是一个测得的零耗时，未进入不是零耗时。
 * 2. **已进入并正常结束**：写耗时，可以为 0。
 * 3. **已进入但被异常或取消打断**：写下截至退出的耗时，并在 `cache.timing.interrupted` 里列名。
 *    收尾走 `finally` 或等价结构，所以「等锁时被取消」「BEGIN 失败」「COMMIT 失败」都不会丢值。
 *
 * ## 测量自身的失败
 *
 * 本类的每个公开方法都**不会抛异常**：取时或记录出错只会记下 `measurement_invalid` 与原因，
 * 业务结果不受影响。这里连 `CancellationException` 也一并吞掉——时钟抛出的取消不是业务取消，
 * 放它逃出去会把「测量坏了」伪装成「业务被取消」。
 */
internal class CacheCommitTiming private constructor(
    private val nanoTime: () -> Long,
    val path: CommitWritePath,
    val kindName: String,
    val intentName: String,
) {
    /** 每个阶段已进入过的次数；>1 表示同一尝试内重复子阶段，耗时按累计处理。 */
    private val entries = mutableMapOf<CommitTimingPhase, Int>()

    /** 每个阶段的累计耗时（ns）。重复阶段累加，不覆盖前一次。 */
    private val totals = mutableMapOf<CommitTimingPhase, Long>()

    /** 当前仍打开的阶段的起始读数。同一阶段不允许同时打开两次。 */
    private val openSince = mutableMapOf<CommitTimingPhase, Long>()

    private val interruptedPhases = linkedSetOf<CommitTimingPhase>()

    /** 事务插桩深度：>0 表示当前位于某个已插桩事务体内部。与真实 SQLite 连接状态无关。 */
    private var txDepth = 0

    /** 实际取时次数（含收尾），用于估算测量自身开销的量级。 */
    private var clockReads = 0
    private var totalStartNs: Long? = null
    private var totalEndNs: Long? = null
    private var invalidReason: String? = null
    private var lastPhase: CommitTimingPhase? = null

    private var itemsWriteCalls = 0

    // --- 数据规模（只记调用方已有的内存值；未计算到的集合由调用方选择不写） ---

    private val sizes = mutableMapOf<String, Long>()

    companion object {
        /**
         * 记录版本，写入 `cache.timing.version`。消费方据此判断缺键是「未插桩」还是「未进入」。
         *
         * CT.1a（2026-09-27）起从 `ct1` 升到 `ct1a`：`*_size` 由**覆盖**改为**同一尝试内累计**，
         * 并新增 [LogContext.CACHE_TIMING_LEFT_OPEN]。两类记录的字段语义不同，消费方必须能区分。
         */
        const val VERSION = "ct1a"

        fun begin(
            nanoTime: () -> Long,
            path: CommitWritePath,
            kindName: String,
            intentName: String,
        ): CacheCommitTiming = CacheCommitTiming(nanoTime, path, kindName, intentName).also { it.startTotal() }
    }

    // --- 计时原语 ---

    private fun read(): Long? = try {
        clockReads++
        nanoTime()
    } catch (error: Throwable) {
        noteInvalid("clock_error:" + error::class.simpleName)
        null
    }

    private fun startTotal() {
        val now = read() ?: return
        totalStartNs = now
    }

    /** 打开一个阶段。已在打开状态时**不覆盖**原起点：那属于测量缺陷，记 invalid 并按第一次的起点收尾。 */
    internal fun open(phase: CommitTimingPhase) {
        if (openSince.containsKey(phase)) {
            noteInvalid("phase_reopened:" + phase.suffix)
            return
        }
        val now = read() ?: return
        openSince[phase] = now
        lastPhase = phase
    }

    /** 关闭一个阶段并累计耗时。未处于打开状态时记 invalid（调用点写错了）。 */
    fun close(phase: CommitTimingPhase, interrupted: Boolean = false) {
        if (!openSince.containsKey(phase)) {
            noteInvalid("phase_not_open:" + phase.suffix)
            return
        }
        closeOpen(phase, interrupted)
    }

    /** 关闭一个阶段；未处于打开状态时**静默跳过**。供 `finally` 里的补偿收尾使用。 */
    internal fun closeIfOpen(phase: CommitTimingPhase, interrupted: Boolean = false) {
        if (!openSince.containsKey(phase)) return
        closeOpen(phase, interrupted)
    }

    private fun closeOpen(phase: CommitTimingPhase, interrupted: Boolean) {
        // 先取时再摘除：取时失败时保持打开状态，交给 snapshot 用固定终点收尾或明确报成未收尾，
        // 而不是让这个阶段凭空「从未进入」——已进入是既成事实，不能因为时钟坏了就抹掉。
        val now = read() ?: return
        closeOpenAt(phase, now, interrupted)
    }

    /**
     * 用一个**已知终点**收尾，不再取时。
     *
     * 为什么需要它：同一父子组内的子项与父项必须在**同一个终点**收尾。各自取时会让后收尾的一方终点
     * 更晚，子项因此可能越出父项区间、把该层余项算成负数——那是测量缺陷，不是真实耗时。
     * 共用终点后「子不越出父」不再依赖两次读数的先后，也不依赖时钟单调。
     */
    private fun closeOpenAt(phase: CommitTimingPhase, endNs: Long, interrupted: Boolean) {
        val start = openSince.remove(phase) ?: return
        totals[phase] = (totals[phase] ?: 0L) + (endNs - start)
        entries[phase] = (entries[phase] ?: 0) + 1
        if (interrupted) interruptedPhases += phase
    }

    /**
     * 测一段区间；异常退出时照常记下截至退出的耗时并标 interrupted。
     *
     * `inline` 是必需的：会话检查那一段内含挂起调用（读会话），非内联的 lambda 装不下它。
     */
    internal inline fun <T> measure(phase: CommitTimingPhase, block: () -> T): T {
        open(phase)
        var completed = false
        try {
            val value = block()
            completed = true
            return value
        } finally {
            closeIfOpen(phase, interrupted = !completed)
        }
    }

    // --- 事务层级 ---

    /**
     * 进入一次最外层 `cache.transaction` 调用。返回 `true` 表示**本次调用拥有第二层记录**
     * （此前不在已插桩事务体内），返回 `false` 表示这是嵌套调用，其时间归入外层事务体。
     *
     * 深度只用来判断「第二层归谁」，**不冒充任意 SQLite 连接的真实嵌套状态**：真实事务层级由
     * SQLDelight 自己维护，本计数只覆盖进入过本对象的调用链。
     */
    fun beginTransactionEnter(): Boolean {
        val ownsLayer = txDepth == 0
        txDepth++
        if (ownsLayer) open(CommitTimingPhase.TxEnter)
        return ownsLayer
    }

    /** 事务 lambda 开始：收口 tx_enter 并打开 tx_body。只有拥有第二层的调用才记。 */
    fun enterTransactionBody(ownsLayer: Boolean) {
        if (!ownsLayer) return
        closeIfOpen(CommitTimingPhase.TxEnter)
        open(CommitTimingPhase.TxBody)
    }

    /**
     * 事务 lambda 退出（含异常退出）。
     *
     * [bodyCompleted] 为假时 `tx_body` 记成 interrupted，并补偿收尾仍在打开状态的体内部阶段
     * ——体内部那个用开/关而非 `measure` 记录的前缀阶段（body_rows）不能因为异常退出就丢值。
     * 只有最外层（深度归零）才收口 `tx_body`；内层嵌套调用只减深度。
     *
     * **收尾方案：父子共用同一个终点**（退出这一刻的唯一一次读数）。父项与子项各自取时会让后收尾的
     * 一方终点更晚，`body_rows` 会越出 `tx_body`、`body_other` 会变成负数。没有任何阶段需要收尾时
     * 不取时，正常路径的取时次数因此与插桩前一致。
     */
    fun leaveTransactionBody(bodyCompleted: Boolean) {
        txDepth--
        if (txDepth > 0) return
        txDepth = 0
        val txBodyOpen = openSince.containsKey(CommitTimingPhase.TxBody)
        val leftoverBodyPhases = CommitTimingPhase.bodyPhases.filter { openSince.containsKey(it) }
        if (!txBodyOpen && leftoverBodyPhases.isEmpty()) return
        val end = read() ?: return
        leftoverBodyPhases.forEach { closeOpenAt(it, end, interrupted = true) }
        if (txBodyOpen) closeOpenAt(CommitTimingPhase.TxBody, end, interrupted = !bodyCompleted)
    }

    /**
     * 事务 lambda 退出的那一刻打开 `tx_exit`。
     *
     * 起点必须在**事务 lambda 内部**，这样 `tx_exit` 才覆盖「lambda 退出到 `transaction` 返回」那一段
     * （成功路径的 `COMMIT`、失败路径的回滚与清理、驱动锁释放、SQLDelight 通知与 afterCommit hook）。
     * 放在 `transaction` 返回之后开就只剩 ~0，等于没测。
     */
    fun openTransactionExit(ownsLayer: Boolean) {
        if (ownsLayer) open(CommitTimingPhase.TxExit)
    }

    /** `transaction` 已返回或已抛异常：收口 `tx_exit`。异常路径由调用方的 `finally` 传 interrupted。 */
    fun closeTransactionExit(ownsLayer: Boolean, interrupted: Boolean) {
        if (ownsLayer) closeIfOpen(CommitTimingPhase.TxExit, interrupted = interrupted)
    }

    /**
     * 事务**进入失败**（连接/BEGIN 抛错，lambda 从未执行）：收口仍打开的 `tx_enter` 并还原插桩深度。
     *
     * 少了这一步，`tx_enter` 会以「打开状态」留到收尾，被当成收尾遗漏（`phase_left_open`）而不是
     * 「已进入但被打断」——两者在记录里必须可区分，且前者的耗时会被算到收尾那一刻，明显偏大。
     */
    fun abandonTransactionEnter(ownsLayer: Boolean) {
        if (txDepth > 0) txDepth--
        if (ownsLayer) closeIfOpen(CommitTimingPhase.TxEnter, interrupted = true)
    }

    // --- 规模字段 ---

    /**
     * 记录一个规模字段。[logKey] 取 `LogContext.CACHE_TIMING_*_SIZE` 常量原文（已含前缀）。
     *
     * **同一尝试内同一个键累计求和**：`writeCachedItems` 可能被调用多次（membership 路径先写详情
     * 再写条目），于是「本次尝试写入的条目数」必须是**累计输入**而不是最后一次的规模。累加在转成
     * Long 之后做，避免 Int 相加先溢出。不同键互不影响；显式记录 0 的键会存在且为 0，
     * 与「没记录过」（不写键）不同；不同尝试各有各的累计值。
     */
    fun recordSize(logKey: String, value: Int) {
        try {
            sizes[logKey] = (sizes[logKey] ?: 0L) + value.toLong()
        } catch (error: Throwable) {
            noteInvalid("size_error:" + error::class.simpleName)
        }
    }

    fun countItemsWrite() {
        itemsWriteCalls++
    }

    // --- 收尾 ---

    /**
     * 结束一次尝试并产出可写进 extras 的快照。
     *
     * **只读一次时钟**：这一次读数既是 `total_ns` 的终点，也是仍在打开状态的阶段的**补收尾终点**。
     * 处理顺序固定：固定终点 → 记下未收尾阶段 → 用该终点补收尾 → 从最终累计值生成阶段值 → 再算各层余项。
     * 顺序不可交换：先算余项再补收尾会让阶段值与余项出自两套数据。
     *
     * 终点读数失败时**不重试、不伪造**，也不为尚未结束的片段增加虚构耗时。未收尾阶段按三种情况处理：
     * **从未进入**的不输出；**此前完成过片段、只是最后一段未收尾**的输出已完成部分的累计（它不是完整
     * 累计，由 [CacheCommitTimingSnapshot.leftOpen] 标明）；**只有未收尾片段**的不输出值。两种未收尾
     * 都不补 0、也不进入 `interrupted`（那里只列**有耗时**的中断阶段）；`total` 与依赖它的余项都不输出；
     * 未收尾名单写进 [CacheCommitTimingSnapshot.leftOpen]，使 `clock_error` 之外的必要上下文不因
     * 「只保留首个原因」丢失。
     */
    fun snapshot(outcome: CommitAttemptOutcome, errorKind: String?): CacheCommitTimingSnapshot {
        val end = read()
        val needsCompensation = openSince.keys.toList()
        if (needsCompensation.isNotEmpty()) {
            // 快照时仍有打开的阶段是收尾遗漏：即使下面补收尾成功，这条记录也不是正常样本。
            noteInvalid("phase_left_open:" + needsCompensation.joinToString(",") { it.suffix })
        }
        val leftOpen: List<CommitTimingPhase>
        if (end == null) {
            leftOpen = needsCompensation
        } else {
            totalEndNs = end
            // 父子阶段收在同一个终点：子项因此不可能越出父项。
            needsCompensation.forEach { closeOpenAt(it, end, interrupted = true) }
            leftOpen = emptyList()
        }

        val values = linkedMapOf<CommitTimingPhase, Long>()
        CommitTimingPhase.loggedOrder.forEach { phase ->
            if (entries.containsKey(phase)) values[phase] = totals[phase] ?: 0L
        }

        val total = totalStartNs?.let { start -> totalEndNs?.let { it - start } }
        if (total == null) {
            noteInvalid("total_unavailable")
        } else {
            values[CommitTimingPhase.Total] = total
        }

        val remainderErrors = mutableListOf<String>()
        val derived = mutableMapOf<DerivedTimingKey, Long>()
        val unsettled = leftOpen.toSet()

        // 生成一层余项。父项没有值就不生成；**父项自身或该层任一直接子项未收尾**时也不生成——按 0 补齐
        // 缺失片段算出来的余项会冒充完整；父项在名单里时，它的累计还可能来自上一轮，与子项根本不同源。
        // （`Total` 不会出现在 unsettled 里：它的终点就是这次失败的读数，已由 total == null 处理。）
        fun derive(parent: CommitTimingPhase, children: List<CommitTimingPhase>, key: DerivedTimingKey) {
            val value = values[parent] ?: return
            if (parent in unsettled || children.any { it in unsettled }) return
            derived[key] = residual(value, children, values, key, remainderErrors)
        }

        derive(CommitTimingPhase.Total, CommitTimingPhase.attemptChildren, DerivedTimingKey.Unaccounted)
        derive(CommitTimingPhase.Write, CommitTimingPhase.writeChildren, DerivedTimingKey.WriteOther)
        derive(CommitTimingPhase.TxBody, CommitTimingPhase.bodyChildren, DerivedTimingKey.BodyOther)
        derive(CommitTimingPhase.GcScopeTotal, CommitTimingPhase.gcChildren, DerivedTimingKey.GcScopeOther)

        if (remainderErrors.isNotEmpty()) noteInvalid(remainderErrors.joinToString(";"))

        return CacheCommitTimingSnapshot(
            version = VERSION,
            path = path,
            kindName = kindName,
            intentName = intentName,
            outcome = outcome,
            phaseValues = values,
            derivedValues = derived,
            coverage = coverageOf(values),
            interrupted = interruptedPhases.toList(),
            invalidReason = invalidReason,
            errorKind = errorKind,
            lastPhase = lastPhase,
            itemsWriteCalls = itemsWriteCalls,
            sizes = sizes.toMap(),
            clockReads = clockReads,
            leftOpen = leftOpen,
        )
    }

    /**
     * 父项减去该层已进入的直接子项之和。**不做 `coerceAtLeast(0)`**：负余项是测量缺陷，
     * 必须暴露成 invalid，而不是被抹平成 0 后冒充正常样本。也不为凑等式去调已测得的阶段值。
     */
    private fun residual(
        parent: Long,
        children: List<CommitTimingPhase>,
        values: Map<CommitTimingPhase, Long>,
        key: DerivedTimingKey,
        errors: MutableList<String>,
    ): Long {
        var sum = 0L
        children.forEach { child -> values[child]?.let { sum += it } }
        val remainder = parent - sum
        if (remainder < 0) errors += "negative_remainder:" + key.keySuffix
        return remainder
    }

    private fun coverageOf(values: Map<CommitTimingPhase, Long>): String = when {
        !values.containsKey(CommitTimingPhase.TxBody) -> LogContext.CACHE_TIMING_COVERAGE_NONE
        path == CommitWritePath.Items -> LogContext.CACHE_TIMING_COVERAGE_ITEMS_BODY
        path == CommitWritePath.Membership -> LogContext.CACHE_TIMING_COVERAGE_MEMBERSHIP_BODY
        else -> LogContext.CACHE_TIMING_COVERAGE_TX_ONLY
    }

    private fun noteInvalid(reason: String) {
        // 只保留首个原因：后续原因多是首因的连锁反应，全列反而掩盖根因。
        if (invalidReason == null) invalidReason = reason
    }
}

/**
 * 在**可空**记录上测一段区间，记录为空时**照常执行 [block]**。
 *
 * 为什么必须有这个包装：`timing?.measure(phase) { ... }` 在 `timing == null` 时会连 lambda 一起跳过，
 * 把被测函数里真实的写入悄悄变成空操作——materializer 旁路（`timing == null`）会因此不再 reproject、
 * 不再清理 GC、不再写 metadata。所有「包裹既有语句」的取时都必须走这里，绝不能写成 `?.measure`。
 */
internal inline fun <T> CacheCommitTiming?.measureOrRun(phase: CommitTimingPhase, block: () -> T): T {
    val timing = this
    return if (timing == null) block() else timing.measure(phase, block)
}

/** 一次提交尝试的实际写入路径。拒绝发生在写入前时由调用方显式提供。 */
internal enum class CommitWritePath(val logValue: String) {
    Items("items"),
    Libraries("libraries"),
    Genres("genres"),
    People("people"),
    Membership("membership"),
}

/** 调用级结果。**不是物理提交结果**：`failed` / `cancelled` 不必然表示数据库没有提交。 */
internal enum class CommitAttemptOutcome(val logValue: String) {
    Completed("completed"),
    RejectedGeneration("rejected_generation"),
    RejectedSession("rejected_session"),
    Failed("failed"),
    Cancelled("cancelled"),
}

/**
 * 被测量的阶段。后缀即 extras 键在 `cache.timing.` 之后的剩余部分。
 *
 * 声明顺序 [loggedOrder] 是**日志里的输出顺序**（父项在子项之前），与层级无关；层级关系见
 * [attemptChildren] / [writeChildren] / [bodyChildren] / [gcChildren]。
 */
internal enum class CommitTimingPhase(val suffix: String) {
    Total("total_ns"),
    CoordinatorEnter("coordinator_enter_ns"),
    SessionCheck("session_check_ns"),
    BusinessLockWait("business_lock_wait_ns"),
    Write("write_ns"),
    Unaccounted("unaccounted_ns"),
    TxEnter("tx_enter_ns"),
    TxBody("tx_body_ns"),
    TxExit("tx_exit_ns"),
    WriteOther("write_other_ns"),
    BodyRows("body_rows_ns"),
    BodyReproject("body_reproject_ns"),
    BodyRetireVersions("body_retire_versions_ns"),
    GcScopeTotal("gc_scope_total_ns"),
    GcCommits("gc_commits_ns"),
    BodyMetadata("body_metadata_ns"),
    BodyOther("body_other_ns"),
    GcContribution("gc_contribution_ns"),
    GcMediaItem("gc_media_item_ns"),
    GcUserState("gc_user_state_ns"),
    GcImage("gc_image_ns"),
    GcScopeOther("gc_scope_other_ns"),
    ;

    companion object {
        /** 输出顺序：第一层 → 第二层 → 第三层 → 第四层，每层父项在其直接子项之前。 */
        val loggedOrder: List<CommitTimingPhase> = listOf(
            Total,
            CoordinatorEnter,
            SessionCheck,
            BusinessLockWait,
            Write,
            Unaccounted,
            TxEnter,
            TxBody,
            TxExit,
            WriteOther,
            BodyRows,
            BodyReproject,
            BodyRetireVersions,
            GcScopeTotal,
            GcCommits,
            BodyMetadata,
            BodyOther,
            GcContribution,
            GcMediaItem,
            GcUserState,
            GcImage,
            GcScopeOther,
        )

        /** 第一层的直接子项（父项 = total_ns）。 */
        val attemptChildren: List<CommitTimingPhase> =
            listOf(CoordinatorEnter, SessionCheck, BusinessLockWait, Write)

        /** 第二层的直接子项（父项 = write_ns）。 */
        val writeChildren: List<CommitTimingPhase> = listOf(TxEnter, TxBody, TxExit)

        /** 第三层的直接子项（父项 = tx_body_ns）。 */
        val bodyChildren: List<CommitTimingPhase> =
            listOf(BodyRows, BodyReproject, BodyRetireVersions, GcScopeTotal, GcCommits, BodyMetadata)

        /** 第四层的直接子项（父项 = gc_scope_total_ns）。 */
        val gcChildren: List<CommitTimingPhase> = listOf(GcContribution, GcMediaItem, GcUserState, GcImage)

        /** 用开/关而非 `measure` 记录的体内部阶段，需要在事务体退出时补偿收尾。 */
        val bodyPhases: List<CommitTimingPhase> = listOf(BodyRows)
    }
}

/** 派生（非直接测得）的余项键。 */
internal enum class DerivedTimingKey(val keySuffix: String) {
    Unaccounted("unaccounted_ns"),
    WriteOther("write_other_ns"),
    BodyOther("body_other_ns"),
    GcScopeOther("gc_scope_other_ns"),
}

/** 一次尝试收尾后的不可变快照：所有字段在同一条汇总记录里，不需要事后按日志相邻关系拼接。 */
internal data class CacheCommitTimingSnapshot(
    val version: String,
    val path: CommitWritePath,
    val kindName: String,
    val intentName: String,
    val outcome: CommitAttemptOutcome,
    /** 已测得阶段 → 累计纳秒。未进入的阶段**不在** map 里（区别于值为 0）。 */
    val phaseValues: Map<CommitTimingPhase, Long>,
    /** 余项键 → 纳秒。可为负——负值同时会把 `measurementInvalid` 置上。 */
    val derivedValues: Map<DerivedTimingKey, Long>,
    val coverage: String,
    val interrupted: List<CommitTimingPhase>,
    val invalidReason: String?,
    val errorKind: String?,
    val lastPhase: CommitTimingPhase?,
    val itemsWriteCalls: Int,
    val sizes: Map<String, Long>,
    /** 本次尝试取时的次数（含收尾），用于估算测量自身开销的量级。 */
    val clockReads: Int,
    /**
     * 快照时仍打开、且**未能收尾**的阶段（最后一段的耗时不可得，也不在 [interrupted] 里）。
     *
     * 只有终点读数失败才可能非空——终点可用时这些阶段会收在同一终点上。名单里的阶段分两种：
     * **此前完成过片段**的（[phaseValues] 里是**已完成部分的累计**，不是完整累计）与**只有未收尾
     * 片段、从未完成过**的（[phaseValues] 里没有该键）。两种都不补 0，且它们所在的父子组都不生成
     * 余项——父阶段自身在这个名单里时同样不生成。
     */
    val leftOpen: List<CommitTimingPhase> = emptyList(),
) {
    val measurementInvalid: Boolean get() = invalidReason != null

    /** 毫秒摘要：只在 message 里显示；所有差值都先用纳秒算完再走这一步，不做先取整再求余。 */
    val totalMs: Long get() = (phaseValues[CommitTimingPhase.Total] ?: 0L) / 1_000_000L

    /**
     * 转为日志 extras。键名统一加 `cache.timing.` 前缀；`_ns` 后缀的键值一律是纳秒整数字符串。
     */
    fun toExtras(): Map<String, String> = buildMap {
        put(LogContext.CACHE_TIMING_VERSION, version)
        put(LogContext.CACHE_TIMING_PATH, path.logValue)
        put(LogContext.CACHE_TIMING_OUTCOME, outcome.logValue)
        put(LogContext.CACHE_TIMING_COVERAGE, coverage)
        CommitTimingPhase.loggedOrder.forEach { phase ->
            phaseValues[phase]?.let { put(LogContext.CACHE_TIMING_PREFIX + phase.suffix, it.toString()) }
        }
        DerivedTimingKey.entries.forEach { key ->
            derivedValues[key]?.let { put(LogContext.CACHE_TIMING_PREFIX + key.keySuffix, it.toString()) }
        }
        if (interrupted.isNotEmpty()) {
            put(LogContext.CACHE_TIMING_INTERRUPTED, interrupted.joinToString(",") { it.suffix })
        }
        if (leftOpen.isNotEmpty()) {
            put(LogContext.CACHE_TIMING_LEFT_OPEN, leftOpen.joinToString(",") { it.suffix })
        }
        invalidReason?.let {
            put(LogContext.CACHE_TIMING_MEASUREMENT_INVALID, "true")
            put(LogContext.CACHE_TIMING_INVALID_REASON, it)
        }
        errorKind?.let { put(LogContext.CACHE_TIMING_ERROR_KIND, it) }
        lastPhase?.let { put(LogContext.CACHE_TIMING_LAST_PHASE, it.suffix) }
        if (itemsWriteCalls > 0) {
            put(LogContext.CACHE_TIMING_ITEMS_WRITE_CALLS, itemsWriteCalls.toString())
        }
        sizes.forEach { (key, value) -> put(key, value.toString()) }
    }
}

/**
 * 单调时间源：只用于测量差值。业务时间戳继续走既有的 epoch clock（`clock`），两者不复用。
 *
 * `TimeSource.Monotonic` 保证单调不回退，适合算差值；它的原点与 epoch 无关，因此**不得**把它当
 * 业务时间戳使用，也不得把两者相减。
 */
private val monotonicOrigin = TimeSource.Monotonic.markNow()

internal fun currentMonotonicNanos(): Long = monotonicOrigin.elapsedNow().inWholeNanoseconds
