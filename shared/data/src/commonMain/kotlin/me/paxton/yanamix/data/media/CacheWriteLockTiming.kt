package me.paxton.yanamix.data.media

import kotlinx.coroutines.CancellationException
import me.paxton.yanamix.platform.api.logging.LogContext
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * 一次**业务写锁尝试**（一次实际尝试获取 `CachingMediaRepository.cacheWriteMutex`）的耗时记录（CT.4，
 * ADR-0075）。
 *
 * ## 计量单位与身份
 *
 * **一次实际尝试获取那把锁 = 一条记录。** 不是一次 HTTP 请求、不是一次页面刷新、不是一次提交尝试，
 * 也不是某次缓存的逻辑身份。四个接入点各带一个**固定分类**（`commit_refresh` /
 * `item_library_attribution` / `media_detail` / `person_detail`）；`commit_refresh` 另附既有路径分类。
 *
 * 每条记录携带锁实例标识与本次尝试标识，**不做**仓库级「当前尝试」、不做全局持锁者表，也不按
 * `ThreadLocal` 或日志相邻关系推断归属：同一次尝试的四个边界由本对象自己持有，并发的两次尝试各持
 * 一份对象，不同仓储实例各有各的锁标识。也不记录令牌、请求 URL、详情载荷或原始用户信息。
 *
 * ## 四个边界与三个区间
 *
 * | 边界 | 位置 |
 * |---|---|
 * | `wait_start` | 进入原锁获取动作**之前** |
 * | `body_enter` | 原 `withLock` lambda 开始（此时已持有锁） |
 * | `body_exit` | 原锁内业务块结束或异常退出 |
 * | `lock_call_end` | 原 `withLock` 调用返回或抛出**之后** |
 *
 * | 区间 | 定义 |
 * |---|---|
 * | `wait_ns` | `body_enter − wait_start`：获取锁前区间 |
 * | `body_ns` | `body_exit − body_enter`：观测到的锁内工作区间 |
 * | `call_tail_ns` | `lock_call_end − body_exit`：业务退出到调用返回 |
 *
 * 四个读数来自**同一个单调时间源**，同一仓储实例内可比较；不存在「每条记录各自的时间零点」。
 * 相邻区间复用同一个边界读数，故结构完整且有效的记录上 `total = wait + body + call_tail` 恒等成立
 * （整数相减，无舍入）。
 *
 * ## 坐标与区间一起输出（CT.4.1）
 *
 * 四个边界读数**原值**也随记录输出（`cache.write_lock.wait_start_ns` / `body_enter_ns` /
 * `body_exit_ns` / `lock_call_end_ns`）：区间是同一份读数相减，坐标是那份读数本身。只有区间时，
 * 同一把锁上的两次尝试各自「等了多久」，但没有共同时间轴位置，无法核对「B 的等待是否落在 A 的
 * 锁内工作区间里」——那正是排队归因要问的问题。
 *
 * 坐标的**不做**清单同样是契约的一部分：不额外取时（坐标就是已采集的那四次读数，本类不新增时钟
 * 读取）、**不为每次尝试归零**（跨记录直接比大小）、**不用日志发送时刻或快照时刻代替**（日志在
 * `lock_call_end` 之后才构建，`commit_refresh` 还要退出协调器回调，用发送时刻倒推端点会把 IO 与
 * 调度延迟算进锁尝试）。基准是单调时间源的坐标，不是 epoch 时间；只宣称**同一锁实例内可比较**，
 * 不宣称可跨进程比较。
 *
 * 有了坐标能做的只有「核对同一把锁上两次尝试的区间是否重叠」；**不能**据此判断持锁者内部是 SQL、
 * 驱动写锁等待还是调度造成了那段锁内时间——坐标给位置，不给归因。
 *
 * 三点必须与记录一起读：
 * - `body_ns` **不是**纯 SQL、纯 CPU 或完整物理持锁时间，只是「进入 lambda 到退出 lambda」；
 * - **`lock_call_end` 不是精确的底层解锁时刻**，`call_tail_ns` 因此不是「解锁耗时」；
 * - 三个子区间与 `total_ns` 都不回答「谁挡住了我」——阻塞者可能是驱动写锁、GC、调度或别的写者。
 *
 * ## 未进入锁内时不伪造
 *
 * 等锁被取消或失败时不执行 lambda，故 `body_enter` / `body_exit` **从未到达**：`entered=false`，
 * 三个子区间都不输出，只留可得的 `total_ns`（即「等待到取消/失败」的时长）。这不是缺陷形状，
 * 是等锁被取消的固有形状。
 *
 * ## 事实与读数分离
 *
 * `entered` 由**是否执行到 lambda**决定，与时钟是否读取成功无关：读数失败不得把「已进入」抹成
 * 「未进入」，也不得把「未进入」美化成一个假的零耗时。
 *
 * ## 缺失端点与结构门控
 *
 * 每个边界**只尝试取时一次**，失败不重试、不用旧读数或 0 / epoch 伪造；未取得时间值时**不补 0**。
 * 区间只依赖它的两个端点：端点缺失时该区间不输出。已**进入**的阶段必须收到对应的退出观测：
 * `body_enter` 之后没有 `body_exit`、或 `wait_start` 之后没有 `lock_call_end` 时，记
 * `phase_unclosed:*` 并标无效测量——它与「退出观测被调用过、但那次取时失败」严格区分（后者留下的是
 * `clock_error:*` 与 `missing_boundaries`）。
 *
 * 边界序列倒退或区间为负时标 `negative_interval:*`，**不** `coerceAtLeast(0)`、不调读数去凑等式。
 * `invalid_reason` 只保留**首个**原因，故未读出的边界单独写在 `missing_boundaries`。
 *
 * ## 本类不做的事
 *
 * 本类不取锁、不解锁、不接触 SQL、事务、会话检查、返回点或任何业务日志，也不增加挂起点、协程、
 * 队列、重试或额外业务查询。它只记录读数并生成一条汇总的字段集合；**日志的构建与发送由调用方在
 * 解锁之后完成**（`commit_refresh` 还在协调器回调之外）。
 *
 * 本类**只**保证：取时失败、重复观测、遗漏退出与负区间都被记成诊断而不向外抛异常——这些都在本类
 * 内部用 try/catch 处理，连 `CancellationException` 也一并吞掉（时钟抛出的取消不是业务取消，放它
 * 逃出去会把「测量坏了」伪装成「业务被取消」）。这**不等于**「所有公开方法在任何情况下都不抛异常」：
 * 记录结构出现未预期的失败时本类不做兜底，仓库侧调用点用 `runParticipationObservation` 包住每一步
 * 观测，那才是「观测故障不影响业务」的边界所在。
 */
internal class CacheWriteLockAttempt private constructor(
    private val nanoTime: () -> Long,
    val lockId: String,
    val attemptId: String,
    val operation: CacheWriteLockOperation,
    val path: CommitWritePath?,
) {
    /**
     * 每个边界只尝试取时一次，首次读数一旦记下就不再覆盖。值缺失（null）与「从未到达」是两件事：
     * 前者进 [CacheWriteLockSnapshot.missingBoundaries]，后者根本不在这个 map 里。
     */
    private val readings = mutableMapOf<CacheWriteLockBoundary, Long?>()

    /** 本记录自己的取时次数（含失败的尝试），用于估算测量自身开销的量级。 */
    private var clockReads = 0
    private var invalidReason: String? = null

    /** 观测步骤失败 ⇒ 整条记录作废：宁可不发，也不发一条缺了步骤却看似正常的样本。 */
    private var abandoned = false

    /** 阶段**是否进入过**（与那次取时是否成功无关）。 */
    private var bodyEntered = false
    private var bodyExited = false
    private var callEnded = false
    private var bodyInterrupted = false
    private var outcome: CacheWriteLockOutcome? = null
    private var errorKind: String? = null

    companion object {
        /**
         * 记录版本，写进 `cache.write_lock.version`。消费方据此判断字段语义。
         *
         * `cwl1`（CT.4 初版）：四个边界、三个子区间与总项、未进入锁内的形状、缺失端点与遗漏退出的
         * 门控规则。**验收前补正（CT.4.1，2026-09-29）**：初版只输出区间差值，四个边界读数留在记录
         * 内部，导致不同尝试没有共同时间轴位置；补上四个**边界坐标键**后契约仍是 `cwl1`——四个边界、
         * 三个区间、未进入不伪造、缺失不补 0 的语义一字未改，只是把已有的读数也输出。
         */
        const val VERSION = "cwl1"

        fun begin(
            nanoTime: () -> Long,
            lockId: String,
            operation: CacheWriteLockOperation,
            path: CommitWritePath? = null,
        ): CacheWriteLockAttempt = CacheWriteLockAttempt(
            nanoTime = nanoTime,
            lockId = lockId,
            attemptId = newCacheWriteLockId(),
            operation = operation,
            path = path,
        )
    }

    /** 进入原锁获取动作**之前**。 */
    fun waitStart() = capture(CacheWriteLockBoundary.WaitStart)

    /** 原 `withLock` lambda 开始执行（此时已成功取得锁）。 */
    fun bodyEnter() {
        bodyEntered = true
        capture(CacheWriteLockBoundary.BodyEnter)
    }

    /** 原锁内业务块结束或异常退出；[completed] 为假表示它是被异常或取消打断的。 */
    fun bodyExit(completed: Boolean) {
        bodyExited = true
        if (!completed) bodyInterrupted = true
        capture(CacheWriteLockBoundary.BodyExit)
    }

    /** 原 `withLock` 调用返回或抛出之后。 */
    fun callEnd(outcome: CacheWriteLockOutcome, errorKind: String?) {
        callEnded = true
        this.outcome = outcome
        this.errorKind = errorKind
        capture(CacheWriteLockBoundary.LockCallEnd)
    }

    /** 观测步骤失败：整条记录作废，不发出。 */
    fun abandon() {
        abandoned = true
    }

    val isAbandoned: Boolean get() = abandoned

    /**
     * 产出不可变快照。本方法**不再取时**（终点就是 `lock_call_end` 那次读数），故重复读取快照不产生
     * 新边界，也不改变任何已记下的值。
     *
     * 已采集的边界读数在这里**不可变复制**进快照（CT.4.1）：坐标与区间出自同一份读数，之后无论
     * 快照被读几次、日志何时发出，坐标都不变。**未到达**与**取时失败**的边界都不进这个 map
     * （前者不在 [readings] 里，后者值为 `null`），故坐标键的缺席只有这两种含义，不是「等于 0」。
     */
    fun snapshot(): CacheWriteLockSnapshot {
        // 遗漏退出是**结构**问题，与随后算出的区间无关，故先记诊断（首因规则见 noteUnclosedPhases）。
        noteUnclosedPhases()

        val boundaries = buildMap {
            CacheWriteLockBoundary.canonicalOrder.forEach { boundary ->
                readings[boundary]?.let { put(boundary, it) }
            }
        }

        val intervals = linkedMapOf<CacheWriteLockInterval, Long>()
        fun interval(
            key: CacheWriteLockInterval,
            from: CacheWriteLockBoundary,
            to: CacheWriteLockBoundary,
            reachable: Boolean = true,
        ) {
            if (!reachable) return
            val start = readings[from] ?: return
            val end = readings[to] ?: return
            val value = end - start
            // 不做 coerceAtLeast(0)：负区间是测量缺陷，原始差值必须留着诊断，账不能被抹平。
            if (value < 0) noteInvalid("negative_interval:" + key.suffix)
            intervals[key] = value
        }
        interval(CacheWriteLockInterval.Total, CacheWriteLockBoundary.WaitStart, CacheWriteLockBoundary.LockCallEnd)
        // 三个子项只在**确实进入过锁内**时可达：等锁被取消时不存在 body_enter，为它编一个端点
        // 就是把「没进过锁」写成「进过锁且很快」。
        interval(CacheWriteLockInterval.Wait, CacheWriteLockBoundary.WaitStart, CacheWriteLockBoundary.BodyEnter, bodyEntered)
        interval(CacheWriteLockInterval.Body, CacheWriteLockBoundary.BodyEnter, CacheWriteLockBoundary.BodyExit, bodyEntered)
        interval(CacheWriteLockInterval.CallTail, CacheWriteLockBoundary.BodyExit, CacheWriteLockBoundary.LockCallEnd, bodyEntered)

        val interrupted = buildList {
            // 只列「因异常或取消退出、且两个端点都可用」的区间：端点缺失时通过 missing_boundaries
            // 诊断，不为它虚构中断耗时。
            if (bodyInterrupted && intervals.containsKey(CacheWriteLockInterval.Body)) {
                add(CacheWriteLockInterval.Body)
            }
        }

        return CacheWriteLockSnapshot(
            version = VERSION,
            lockId = lockId,
            attemptId = attemptId,
            operation = operation,
            path = path,
            entered = bodyEntered,
            outcome = outcome,
            errorKind = errorKind,
            boundaries = boundaries,
            intervals = intervals,
            interrupted = interrupted,
            invalidReason = invalidReason,
            missingBoundaries = CacheWriteLockBoundary.canonicalOrder.filter {
                readings.containsKey(it) && readings[it] == null
            },
            clockReads = clockReads,
        )
    }

    /**
     * 结构性自检：**已进入**的阶段必须收到对应的退出观测。
     *
     * 与「读数失败」严格区分：退出观测被调用过但那次取时失败，留下的是 `clock_error` 与
     * `missing_boundaries`；这里处理的是退出观测**从未被调用**——那不是 0、也不是读数缺失，而是
     * 记录少了一段，故标结构性无效。**不补读、不伪造端点，也不把它塞进 `missing_boundaries`。**
     *
     * 固定顺序 `body,call_end`；有多个原因时 [noteInvalid] 只留首因，故更早的 `clock_error` 不被顶替。
     */
    private fun noteUnclosedPhases() {
        val unclosed = buildList {
            if (bodyEntered && !bodyExited) add("body")
            if (!callEnded) add("call_end")
        }
        if (unclosed.isNotEmpty()) noteInvalid("phase_unclosed:" + unclosed.joinToString(","))
    }

    /** 到达一个边界：每个边界只尝试一次，失败也记账（不重试、不用旧读数或 0 顶替）。 */
    private fun capture(boundary: CacheWriteLockBoundary) {
        if (readings.containsKey(boundary)) {
            // 同一个边界被观测两次说明调用点写错了：第一次的读数仍然有效，但整条记录不再可信。
            noteInvalid(boundary.label + "_reentered")
            return
        }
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
 * 业务写锁的观测标识：沿用项目既有的 UUID 生成能力（`withNewTrace` / `withNewRequest` 同源），
 * 不新增依赖。**每个仓储实例一把锁、一个标识**，每次锁尝试再各有一个尝试标识。
 */
@OptIn(ExperimentalUuidApi::class)
internal fun newCacheWriteLockId(): String = Uuid.random().toString()

/** 锁尝试的固定操作分类，取值即 `cache.write_lock.op`。 */
internal enum class CacheWriteLockOperation(val logValue: String) {
    CommitRefresh(LogContext.CACHE_WRITE_LOCK_OP_COMMIT_REFRESH),
    ItemLibraryAttribution(LogContext.CACHE_WRITE_LOCK_OP_ITEM_LIBRARY_ATTRIBUTION),
    MediaDetail(LogContext.CACHE_WRITE_LOCK_OP_MEDIA_DETAIL),
    PersonDetail(LogContext.CACHE_WRITE_LOCK_OP_PERSON_DETAIL),
}

/**
 * 锁作用域的出口形态（`cache.write_lock.outcome`）：**不是**物理提交结果，也不是业务成功/失败。
 * 锁内业务块的会话拒绝（详情写入的 `Rejected`）是正常返回，仍记 [Returned]。
 */
internal enum class CacheWriteLockOutcome(val logValue: String) {
    Returned(LogContext.CACHE_WRITE_LOCK_OUTCOME_RETURNED),
    Failed(LogContext.CACHE_WRITE_LOCK_OUTCOME_FAILED),
    Cancelled(LogContext.CACHE_WRITE_LOCK_OUTCOME_CANCELLED),
    ;

    companion object {
        /** 按原 `withLock` 调用抛出的异常分类。 */
        fun of(error: Throwable): CacheWriteLockOutcome =
            if (error is CancellationException) Cancelled else Failed
    }
}

/**
 * 锁尝试记录的四个边界。`missing_boundaries` 用 [label] 编码，列出**已到达但读数缺失**的边界；
 * [logKey] 是边界坐标键（CT.4.1），值即那次取时的原值（同一单调基准的坐标，不为每条记录归零）。
 */
internal enum class CacheWriteLockBoundary(val label: String, val logKey: String) {
    WaitStart("wait_start", LogContext.CACHE_WRITE_LOCK_WAIT_START_NS),
    BodyEnter("body_enter", LogContext.CACHE_WRITE_LOCK_BODY_ENTER_NS),
    BodyExit("body_exit", LogContext.CACHE_WRITE_LOCK_BODY_EXIT_NS),
    LockCallEnd("lock_call_end", LogContext.CACHE_WRITE_LOCK_LOCK_CALL_END_NS),
    ;

    companion object {
        /** 稳定输出顺序。 */
        val canonicalOrder: List<CacheWriteLockBoundary> = listOf(WaitStart, BodyEnter, BodyExit, LockCallEnd)
    }
}

/**
 * 锁尝试记录的区间键。父项与子项的关系见 [CacheWriteLockAttempt] 的类注释。
 *
 * **未进入或端点缺失时对应键不输出**（不是 0）；0 是一个测得的零耗时。
 */
internal enum class CacheWriteLockInterval(val suffix: String) {
    Total("total_ns"),
    Wait("wait_ns"),
    Body("body_ns"),
    CallTail("call_tail_ns"),
    ;

    companion object {
        /** 输出顺序：父项在其子项之前。 */
        val loggedOrder: List<CacheWriteLockInterval> = listOf(Total, Wait, Body, CallTail)
    }
}

/** 一次锁尝试收尾后的不可变快照：所有字段在同一条记录里，不需要按日志相邻关系拼接。 */
internal data class CacheWriteLockSnapshot(
    val version: String,
    val lockId: String,
    val attemptId: String,
    val operation: CacheWriteLockOperation,
    /** 仅 `commit_refresh` 非空（沿用既有写入路径分类）。 */
    val path: CommitWritePath?,
    /** 是否实际执行到原 `withLock` lambda。与读数是否成功无关。 */
    val entered: Boolean,
    /** 仅 `lock_call_end` 被观测到时非空。 */
    val outcome: CacheWriteLockOutcome?,
    /** 仅原 `withLock` 调用抛异常时非空；只记类简单名，不记消息或 payload。 */
    val errorKind: String?,
    /**
     * 已采集的边界坐标 → 那次取时的原值（同一单调基准，**不为本记录归零**，CT.4.1）。
     *
     * **未到达**（等锁取消时的 `body_enter` / `body_exit`）与**已到达但取时失败**的边界都**不在**
     * 这个 map 里：前者是没到达，后者是读数缺失（见 [missingBoundaries]），两者都不补 0。
     */
    val boundaries: Map<CacheWriteLockBoundary, Long>,
    /** 已测得的区间 → 纳秒。未进入、端点缺失的区间**不在** map 里。 */
    val intervals: Map<CacheWriteLockInterval, Long>,
    /** 因异常或取消退出、且两个端点都可用而被计入的区间；至多一项 `body_ns`。 */
    val interrupted: List<CacheWriteLockInterval>,
    val invalidReason: String?,
    val missingBoundaries: List<CacheWriteLockBoundary>,
    val clockReads: Int,
) {
    val measurementInvalid: Boolean get() = invalidReason != null

    /** 指定区间的纳秒数；不可得时为 null（**不是** 0）。 */
    fun nanosOf(interval: CacheWriteLockInterval): Long? = intervals[interval]

    /** 指定边界的坐标（那次取时的原值）；未到达或读数缺失时为 null（**不是** 0）。 */
    fun nanosOf(boundary: CacheWriteLockBoundary): Long? = boundaries[boundary]

    /**
     * 转为日志 extras。键名一律加 `cache.write_lock.` 前缀；`_ns` 后缀的键值一律是纳秒整数字符串
     * （**边界坐标**与区间都是这种键，坐标在前、区间在后）。
     *
     * 边界坐标直接写 [boundaries] 里的原值，不做任何换算、不减去 `wait_start`、也不用 `now()` 补齐；
     * 未到达与读数缺失的边界都不写键（键缺席**不是** 0）。
     *
     * 不写会驱动查看器状态的 `refresh.status` / `cache.result` / `cache.commit` /
     * `cache.commit_rejection`，也不伪造 HTTP `requestId`。
     */
    fun toExtras(): Map<String, String> = buildMap {
        put(LogContext.CACHE_WRITE_LOCK_VERSION, version)
        put(LogContext.CACHE_WRITE_LOCK_LOCK_ID, lockId)
        put(LogContext.CACHE_WRITE_LOCK_ATTEMPT_ID, attemptId)
        put(LogContext.CACHE_WRITE_LOCK_OPERATION, operation.logValue)
        path?.let { put(LogContext.CACHE_WRITE_LOCK_PATH, it.logValue) }
        put(LogContext.CACHE_WRITE_LOCK_ENTERED, entered.toString())
        outcome?.let { put(LogContext.CACHE_WRITE_LOCK_OUTCOME, it.logValue) }
        errorKind?.let { put(LogContext.CACHE_WRITE_LOCK_ERROR_KIND, it) }
        // 坐标先写、区间后写：读的人先看到「在哪」，再看到「多久」。
        CacheWriteLockBoundary.canonicalOrder.forEach { boundary ->
            boundaries[boundary]?.let { put(boundary.logKey, it.toString()) }
        }
        CacheWriteLockInterval.loggedOrder.forEach { key ->
            intervals[key]?.let { put(LogContext.CACHE_WRITE_LOCK_PREFIX + key.suffix, it.toString()) }
        }
        if (interrupted.isNotEmpty()) {
            put(LogContext.CACHE_WRITE_LOCK_INTERRUPTED, interrupted.joinToString(",") { it.suffix })
        }
        invalidReason?.let {
            put(LogContext.CACHE_WRITE_LOCK_MEASUREMENT_INVALID, "true")
            put(LogContext.CACHE_WRITE_LOCK_INVALID_REASON, it)
        }
        if (missingBoundaries.isNotEmpty()) {
            put(
                LogContext.CACHE_WRITE_LOCK_MISSING_BOUNDARIES,
                missingBoundaries.joinToString(",") { it.label },
            )
        }
        put(LogContext.CACHE_WRITE_LOCK_CLOCK_READS, clockReads.toString())
    }
}
