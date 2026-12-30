package me.paxton.yanamix.data.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel

internal class MediaCacheCommitPipeline(
    private val sqlCacheLifecycle: SqlCacheLifecycle,
    private val inFlightCoordinator: CacheInFlightCoordinator,
    private val monotonicClock: () -> Long,
    private val logger: AppLogger?,
    private val readSession: suspend (ServerId) -> DatasourceAuthSession?,
) {
    // A YanamixCache instance owns one SqlDriver. Different cache identities may fetch in parallel,
    // but SQLite/JDBC rejects overlapping transactions on that shared driver. Sharing
    // SqlCacheLifecycle.writeMutex also serializes all cache writes against lifecycle table clears.
    private val cacheWriteMutex: Mutex get() = sqlCacheLifecycle.writeMutex
    /**
     * [cacheWriteMutex] 的观测标识（CT.4，ADR-0075）：**每个仓储实例各有一个**，使不同实例的记录
     * 不会被误并成同一把锁。取值与业务无关，不标识请求、操作或用户，也不参与任何业务判断。
     */
    private val cacheWriteLockId: String = newCacheWriteLockId()
    /**
     * 包裹一次**协调器参与**（CT.1b，ADR-0075）：创建本次调用独立的记录、按到达顺序取边界读数、
     * 在 `execute` 返回或抛出之后固定 t3 并尝试发一条汇总。
     *
     * 只做这几件事，别的一律不做：不改协调器、不改调度、不增挂起点、不新增超时或阈值。
     * 包装层**不改变** `execute` 实际返回或抛出的内容——正常路径返回同一个 `DomainResult` 对象，
     * 异常路径原样重抛同一个异常对象（外层既有的 `withStorageErrorMapping` / `Flow.catch` 等
     * 仍按各自原规则映射，本层不参与）。
     *
     * **观测与业务严格分离（CT.1b.1 §3）**：五个观测步骤——① 建记录、② t1、③ t2（提交段的 c1/c2 由
     * `commitRefresh` 经同一条记录写入）、④ 固定 t3 与生成快照、⑤ extras 与汇总发送——各自走
     * [runParticipationObservation]。任何一步失败都只让这条**记录**作废：业务照常执行一次，
     * 原返回值与原异常原样对外。业务 lambda（`execute` / `produce` / `commitRefreshBody`）
     * **从不进入**任何吞异常块。
     */
    internal suspend fun <T> measuredExecute(
        site: CacheParticipationSite,
        identity: CacheIdentity,
        intent: CacheRefreshIntent,
        produce: suspend (CacheCommitIfCurrent, CacheParticipationTiming?) -> DomainResult<T>,
    ): DomainResult<T> {
        // 观测 1/5：创建记录。失败 ⇒ 本次没有参与记录，业务照常执行一次。
        var participation: CacheParticipationTiming? = null
        runParticipationObservation {
            participation = CacheParticipationTiming.begin(
                nanoTime = monotonicClock,
                site = site,
                identity = identity,
                intentName = intent.name,
            )
        }

        // 观测 2/5、3/5：t1 与 t2。步骤自身失败 ⇒ 记录处在未知状态，**放弃整条观测**（不再发汇总），
        // 而不是带着缺失步骤继续输出一条看似正常的记录。业务不受影响。
        fun observe(action: (CacheParticipationTiming) -> Unit) {
            val active = participation ?: return
            if (!runParticipationObservation { action(active) }) participation = null
        }

        val result = try {
            inFlightCoordinator.execute(identity, intent) { commitIfCurrent ->
                observe { it.enterProduce() }
                var produceCompleted = false
                try {
                    produce(commitIfCurrent, participation).also { produceCompleted = true }
                } finally {
                    observe { it.exitProduce(completed = produceCompleted) }
                }
            }
        } catch (error: Throwable) {
            emitParticipationSummary(
                participation = participation,
                outcome = if (error is CancellationException) {
                    ParticipationOutcome.Cancelled
                } else {
                    ParticipationOutcome.Failed
                },
                result = null,
                errorKind = error::class.simpleName,
            )
            throw error
        }
        emitParticipationSummary(
            participation = participation,
            outcome = ParticipationOutcome.Returned,
            result = if (result is DomainResult.Success) {
                ParticipationResult.Success
            } else {
                ParticipationResult.Failure
            },
            errorKind = null,
        )
        return result
    }

    /**
     * 观测 4/5 与 5/5（CT.1b.1 §3）：固定 t3、生成快照、尝试发一条汇总。
     *
     * 任何一步失败都只意味着**没有这条汇总**：原返回值与原异常不受影响，不递归、不补发。
     * 记录已在前面被放弃（某一步观测失败）时直接返回，绝不把不完整的样本当成正常记录发出去。
     */
    private fun emitParticipationSummary(
        participation: CacheParticipationTiming?,
        outcome: ParticipationOutcome,
        result: ParticipationResult?,
        errorKind: String?,
    ) {
        val active = participation ?: return
        var snapshot: CacheParticipationSnapshot? = null
        runParticipationObservation { snapshot = active.finish(outcome, result, errorKind) }
        logParticipationSummary(snapshot ?: return)
    }

    /**
     * 一条参与汇总（CT.1b，ADR-0075）。每次 `execute` 调用**恰好一条**，成功、失败、取消都发。
     *
     * 发出位置在 t3 固定之后、返回到原调用点之前：因此它早于原调用点的终态日志（如陈旧刷新的
     * `refresh.status`），但**不改变**既有日志彼此的相对顺序（`.12` → CT.1 汇总 → 本记录 → 终态）。
     *
     * 这里不写 [LogContext.EXTRA_REFRESH_STATUS] / [EXTRA_CACHE_RESULT] / [EXTRA_CACHE_COMMIT] /
     * [EXTRA_CACHE_COMMIT_REJECTION]：四者都会驱动日志查看器的状态，本记录复用它们会把
     * 「测到了什么」混进「业务结果是什么」。
     *
     * 观测基础设施自身失败时**允许没有这一条**（不递归重试、不补发、不覆盖业务结果或原异常），
     * 故「每次调用恰好一条」只在 logger 存在且观测链正常时成立。
     */
    private fun logParticipationSummary(snapshot: CacheParticipationSnapshot) {
        try {
            val totalMs = snapshot.totalNs?.let { it / 1_000_000L }
            logger?.log(
                LogLevel.Verbose,
                tag = cacheLogTag,
                message = when (AppLanguageSettings.currentDisplayLanguage) {
                    AppDisplayLanguage.SimplifiedChinese -> when (totalMs) {
                        // total 不可得时显式说明，不显示 0ms——0 是一个真的测到的零耗时。
                        null -> "缓存协调器参与耗时：${snapshot.kindName} ${snapshot.outcome.logValue}（${snapshot.intentName}），耗时不可得"
                        else -> "缓存协调器参与耗时：${snapshot.kindName} ${snapshot.outcome.logValue}（${snapshot.intentName}），共 ${totalMs}ms"
                    }
                    else -> when (totalMs) {
                        null ->
                            "Cache coordinator participation timing: ${snapshot.kindName} ${snapshot.outcome.logValue} " +
                                "(${snapshot.intentName}), duration unavailable"
                        else ->
                            "Cache coordinator participation timing: ${snapshot.kindName} ${snapshot.outcome.logValue} " +
                                "(${snapshot.intentName}), ${totalMs}ms total"
                    }
                },
                context = LogContext(
                    // operation 留空：参与记录不引入新的操作身份，与同 trace 内既有业务操作节点共处。
                    domain = LogDomain.Library,
                    operation = null,
                    extras = snapshot.toExtras(),
                ),
            )
        } catch (_: Throwable) {
            // 快照 extras 构造或 logger 自身抛异常：不递归用同一 logger 重试、不覆盖业务结果或原异常。
        }
    }

    private suspend fun commitRefresh(
        context: CacheRefreshContext,
        path: CommitWritePath,
        canCommit: () -> Boolean = { true },
        write: suspend (CacheCommitTiming) -> Unit,
    ): Boolean {
        // CT.1b（ADR-0075）：c1/c2 只包住原函数体，**不改**它内部的任何异常处理与返回路径。
        // 拒绝（返回 false）是正常返回，不因此标 commit interrupted；只有抛出才算被打断。
        // CT.1b.1：这两个边界观测同样走观测保护。它们失败时**不丢掉记录**——记录会以
        // 「进入过提交却没有退出观测」的形态被标成 `phase_unclosed:commit`，比一条看似完整的
        // 样本更诚实；而业务控制流一个字节都不受影响。
        val participation = context.participationTiming
        if (participation != null) runParticipationObservation { participation.enterCommit() }
        var bodyCompleted = false
        // CT.4：本次提交尝试的业务写锁记录由函数体在**协调器回调内**采集边界，回到本层（回调之外、
        // 且 `cacheWriteMutex` 已释放）才发出。发出放在 c2 观测**之后**，故它不进 `commit_ns` 的区间。
        val writeLock = WriteLockObservation()
        try {
            val committed = commitRefreshBody(context, path, canCommit, write, writeLock)
            bodyCompleted = true
            return committed
        } finally {
            if (participation != null) {
                runParticipationObservation { participation.exitCommit(completed = bodyCompleted) }
            }
            emitCacheWriteLockAttempt(writeLock.attempt)
        }
    }

    /**
     * [commitRefresh] 的原函数体（CT.1 的 `.12` 面包屑、分段计时、汇总日志、业务写入都在这里）。
     *
     * 拆成独立函数的唯一原因是让 CT.1b 的两个边界（c1/c2）包住**整段**原逻辑而不改动它的缩进与
     * 控制流：包装层不新增挂起点、不改变异常传播，也不调整任何既有日志的触发条件与相对顺序。
     */
    private suspend fun commitRefreshBody(
        context: CacheRefreshContext,
        path: CommitWritePath,
        canCommit: () -> Boolean,
        write: suspend (CacheCommitTiming) -> Unit,
        writeLock: WriteLockObservation,
    ): Boolean {
        // 提交阶段记录：陈旧刷新此前只可能在「拿到服务器数据之前」留痕，提交阶段一旦卡住或抛异常
        // 就与「从未回源」在日志里不可区分。这条记录把陈旧刷新分成「停在提交前 / 已进提交」两段。
        // **只在陈旧刷新时记**，避免每个回源盒子都多一行（`DefaultMiss` / `ForceRefresh` 不记）。
        //
        // DB.3 起它由**临时诊断埋点转为正式记录**（ADR-0048 决策 28j 修订）：长期保留，用于提交阶段的
        // 可观测性。它**不是**终态，也不能单独判定结果——
        //
        // - 与「可明确关联的终态」之间的时间**不是纯排队时间**：这段路径上还夹着会话校验、协调器或业务锁
        //   等待、驱动写锁等待、SQL 执行与 GC、提交本身以及路径上的后续处理。因此它既不等于纯业务锁等待，
        //   也不等于纯驱动排队或纯 SQL 执行时间；
        // - 看见它**不等于**最终成功提交：提交仍可能被拒绝（`commit rejected`）或在写入时失败，必须结合
        //   终态与提交拒绝信息一起读；
        // - 驱动持锁日志只测驱动写锁那一段，**不能替代**这条记录；
        // - 若某种失败或取消发生在进入提交之前，就不存在也不会存在对应的这一条（那是它的语义，不是缺陷）。
        //
        // 新增的三个 extras 是**分类**字段（哪个缓存对象的哪一类刷新进了提交），不是唯一配对键：
        // `CacheIdentity` 标识的是逻辑缓存对象（同一对象可被多次刷新），`traceId` 标识业务操作
        // （嵌套操作可复用），`requestId` 标识单次 HTTP 逻辑请求——三者都不是「单次刷新编号」。
        // 关联一次具体刷新尝试时，要在能明确区分它的现有操作上下文里结合 trace、操作、日志顺序与终态判断；
        // 多次刷新或上下文缺失导致关联不明确时，应报告歧义，不得按相同 identity 强行配对并计算耗时。
        if (context.intent == CacheRefreshIntent.StaleRevalidate) {
            logger?.log(
                LogLevel.Verbose,
                tag = cacheLogTag,
                // 同 logBackgroundRefreshCrashed：新文案经当前应用展示语言分支，不硬编码单一语言。
                message = when (AppLanguageSettings.currentDisplayLanguage) {
                    AppDisplayLanguage.SimplifiedChinese ->
                        "后台刷新已取得服务器数据，进入缓存提交: ${context.kind.name}"
                    else -> "Background refresh obtained server data; entering cache commit: ${context.kind.name}"
                },
                context = LogContext(
                    domain = LogDomain.Library,
                    operation = null,
                    extras = mapOf(
                        // identity 与 `commit rejected` 同一算法同一取值，不新增请求 ID、计数器或关联表。
                        LogContext.EXTRA_CACHE_IDENTITY to CacheIdentity(
                            context.snapshot.scope.serverId.value,
                            context.snapshot.scope.userId.value,
                            context.kind.name,
                            context.cacheKey,
                        ).stableLogId(),
                        LogContext.EXTRA_CACHE_KIND to context.kind.name,
                        LogContext.EXTRA_CACHE_INTENT to context.intent.name,
                    ),
                ),
            )
        }
        val timing = CacheCommitTiming.begin(
            nanoTime = monotonicClock,
            path = path,
            kindName = context.kind.name,
            intentName = context.intent.name,
        )
        // 计时归属是**显式参数**，不是仓库级「当前尝试」字段：writeCachedItems 还会从
        // PendingOperationStore 的 episodeSummaryMaterializer 旁路进入（不经 cacheWriteMutex、
        // 也不经本方法），若靠共享字段推断归属，那条旁路会被误记进另一次尝试。
        var rejectionOutcome: CommitAttemptOutcome? = null
        fun logCommitRejected(message: String, rejectionReason: String) {
            logger?.log(
                LogLevel.Warning,
                tag = cacheLogTag,
                message = message,
                context = LogContext(
                    domain = LogDomain.Library,
                    extras = mapOf(
                        LogContext.EXTRA_CACHE_IDENTITY to CacheIdentity(
                            context.snapshot.scope.serverId.value,
                            context.snapshot.scope.userId.value,
                            context.kind.name,
                            context.cacheKey,
                        ).stableLogId(),
                        LogContext.EXTRA_CACHE_KIND to context.kind.name,
                        LogContext.EXTRA_CACHE_INTENT to context.intent.name,
                        LogContext.EXTRA_CACHE_COMMIT to "rejected",
                        LogContext.EXTRA_CACHE_COMMIT_REJECTION to rejectionReason,
                    ),
                ),
            )
        }
        timing.open(CommitTimingPhase.CoordinatorEnter)
        val committed = try {
            context.commitIfCurrent {
                // 回调开始即收口 coordinator_enter；拒绝路径不经过这里，由下面的收口补上。
                timing.closeIfOpen(CommitTimingPhase.CoordinatorEnter)
                if (!canCommit()) {
                    return@commitIfCurrent false
                }
                val fingerprintMatches = timing.measure(CommitTimingPhase.SessionCheck) {
                    readSession(context.snapshot.scope.serverId)?.fingerprint() == context.snapshot.fingerprint
                }
                if (!fingerprintMatches) {
                    rejectionOutcome = CommitAttemptOutcome.RejectedSession
                    logCommitRejected("缓存刷新提交被拒绝：会话身份已变化", "session_changed")
                    return@commitIfCurrent false
                }
                if (!sqlCacheLifecycle.isCurrentWriteEpoch(context.snapshot.scope, context.writeEpoch)) {
                    rejectionOutcome = CommitAttemptOutcome.RejectedGeneration
                    logCommitRejected("缓存刷新提交被拒绝：缓存代际已失效", "generation_changed")
                    return@commitIfCurrent false
                }
                timing.open(CommitTimingPhase.BusinessLockWait)
                val committedInLock = try {
                    // CT.4：与 CT.1 的 business_lock_wait 是**两次独立观测**——本记录的 wait_start 在进入
                    // 取锁动作之前，两者互不替代，也**不移动** CT.1 的任何计时起止。
                    val attempt = beginCacheWriteLockAttempt(CacheWriteLockOperation.CommitRefresh, path)
                    writeLock.attempt = attempt
                    runObservedCacheWriteLock(attempt) {
                        // 进入 withLock 的 lambda 即已持有锁：Mutex.lock() 要么 tryLock 成功、
                        // 要么挂起等待，挂起中被取消时根本不会执行 lambda。
                        timing.close(CommitTimingPhase.BusinessLockWait)
                        if (!canCommit()) {
                            return@runObservedCacheWriteLock false
                        }
                        // Authoritative re-check inside writeMutex: invalidation or session revocation
                        // may have occurred while waiting to acquire the write lock.
                        if (!sqlCacheLifecycle.isCurrentWriteEpoch(context.snapshot.scope, context.writeEpoch)) {
                            rejectionOutcome = CommitAttemptOutcome.RejectedGeneration
                            logCommitRejected("缓存刷新提交被拒绝：缓存代际已失效", "generation_changed")
                            return@runObservedCacheWriteLock false
                        }
                        if (readSession(context.snapshot.scope.serverId)?.fingerprint() != context.snapshot.fingerprint) {
                            rejectionOutcome = CommitAttemptOutcome.RejectedSession
                            logCommitRejected("缓存刷新提交被拒绝：会话身份已变化", "session_changed")
                            return@runObservedCacheWriteLock false
                        }
                        timing.open(CommitTimingPhase.Write)
                        var writeCompleted = false
                        try {
                            write(timing)
                            writeCompleted = true
                        } finally {
                            timing.closeIfOpen(CommitTimingPhase.Write, interrupted = !writeCompleted)
                        }
                        true
                    }
                } finally {
                    // 未拿到锁就退出（等锁时被取消 / 等锁时失败）时补收 business_lock_wait：
                    // 已正常关闭时这里是空操作。
                    timing.closeIfOpen(CommitTimingPhase.BusinessLockWait, interrupted = true)
                }
                committedInLock
            }
        } catch (error: Throwable) {
            timing.closeIfOpen(CommitTimingPhase.CoordinatorEnter, interrupted = true)
            // 失败与取消路径同样出汇总：测量失败不被包装成业务失败，原异常原样重抛。
            logCommitTimingSummary(
                timing,
                context,
                if (error is CancellationException) {
                    CommitAttemptOutcome.Cancelled
                } else {
                    CommitAttemptOutcome.Failed
                },
                errorKind = error::class.simpleName,
            )
            throw error
        }
        timing.closeIfOpen(CommitTimingPhase.CoordinatorEnter)
        logCommitTimingSummary(
            timing,
            context,
            when {
                committed -> CommitAttemptOutcome.Completed
                rejectionOutcome != null -> rejectionOutcome!!
                else -> CommitAttemptOutcome.RejectedGeneration
            },
            errorKind = null,
        )
        return committed
    }

    /**
     * 一条提交尝试的分段耗时汇总（CT.1，ADR-0075）。**每次 `commitRefresh` 恰好一条**，
     * 成功、拒绝、失败、取消都发；不按 outcome 分叉补发，也不与别的记录配对。
     *
     * 发出位置在业务锁与协调器临界区**退出之后**：不在事务内逐段发日志，不增加挂起点、不新起协程。
     * 总耗时终点已在 `timing.snapshot()` 里固定，本方法的格式化与 [AppLogger.log] 都在它之后。
     *
     * 这里不写 [LogContext.EXTRA_REFRESH_STATUS] / [EXTRA_CACHE_RESULT] / [EXTRA_CACHE_COMMIT]：
     * 三者都会驱动日志查看器的状态（刷新终态、缓存标签、提交拒绝），耗时记录复用它会把
     * 「测到了什么」混进「业务结果是什么」。
     *
     * 观测基础设施自身失败时**允许没有这一条**（不递归重试、不覆盖业务结果、不补发），
     * 故「每次尝试恰好一条」只在 logger 正常时成立。
     */
    private fun logCommitTimingSummary(
        timing: CacheCommitTiming,
        context: CacheRefreshContext,
        outcome: CommitAttemptOutcome,
        errorKind: String?,
    ) {
        val snapshot = try {
            timing.snapshot(outcome, errorKind)
        } catch (_: Throwable) {
            // 快照自身出错：没有可信数据可发，但也绝不能让测量把业务结果带偏。
            return
        }
        try {
            logger?.log(
                LogLevel.Verbose,
                tag = cacheLogTag,
                message = when (AppLanguageSettings.currentDisplayLanguage) {
                    AppDisplayLanguage.SimplifiedChinese ->
                        "缓存提交阶段耗时：${context.kind.name} ${outcome.logValue}（${context.intent.name}），共 ${snapshot.totalMs}ms"
                    else ->
                        "Cache commit phase timing: ${context.kind.name} ${outcome.logValue} (${context.intent.name}), ${snapshot.totalMs}ms total"
                },
                context = LogContext(
                    // operation 留空：耗时记录不引入新的操作身份，与同 trace 内既有业务操作节点共处。
                    domain = LogDomain.Library,
                    operation = null,
                    extras = buildMap {
                        put(
                            LogContext.EXTRA_CACHE_IDENTITY,
                            CacheIdentity(
                                context.snapshot.scope.serverId.value,
                                context.snapshot.scope.userId.value,
                                context.kind.name,
                                context.cacheKey,
                            ).stableLogId(),
                        )
                        put(LogContext.EXTRA_CACHE_KIND, context.kind.name)
                        put(LogContext.EXTRA_CACHE_INTENT, context.intent.name)
                        putAll(snapshot.toExtras())
                    },
                ),
            )
        } catch (_: Throwable) {
            // logger 自身抛异常：不递归用同一个 logger 重试、不覆盖业务结果或原异常。
        }
    }

    /**
     * 创建一次业务写锁尝试的观测记录（CT.4，ADR-0075）。返回 `null` 表示**观测不可用**（标识生成或
     * 建记录步骤失败）：业务照常执行，只是没有这条记录——不伪造、不降级成别的形状、不补发。
     */
    internal fun beginCacheWriteLockAttempt(
        operation: CacheWriteLockOperation,
        path: CommitWritePath? = null,
    ): CacheWriteLockAttempt? {
        var attempt: CacheWriteLockAttempt? = null
        return if (
            runParticipationObservation {
                attempt = CacheWriteLockAttempt.begin(
                    nanoTime = monotonicClock,
                    lockId = cacheWriteLockId,
                    operation = operation,
                    path = path,
                )
            }
        ) {
            attempt
        } else {
            null
        }
    }

    /**
     * 每一步观测都走观测保护块（CT.1b.1 §3 的既有约定）：某一步失败时**作废整条记录**，不让它带着
     * 缺失步骤冒充正常样本。业务控制流与异常传播一个字节都不受影响。
     */
    private inline fun observeWriteLock(attempt: CacheWriteLockAttempt, action: (CacheWriteLockAttempt) -> Unit) {
        if (!runParticipationObservation { action(attempt) }) attempt.abandon()
    }

    /**
     * 取锁 + 执行原锁内业务块 + 解锁，并在三处采集边界（CT.4）。**本方法不发日志**：发送由调用方在
     * 解锁之后、且在它选定的位置（`commit_refresh` 是协调器回调之外）调用 [emitCacheWriteLockAttempt]。
     *
     * 除观测外与原 `cacheWriteMutex.withLock { body() }` **严格等价**：同一个锁对象、同一段临界区、
     * 不移动 SQL / 事务 / 会话检查 / 返回点，不新增挂起点；记录为 `null` 时退化成原来的调用。
     *
     * 原异常原样重抛同一个对象：观测步骤失败只作废记录，不替换、不包装、不吞掉业务异常。
     */
    internal suspend fun <T> runObservedCacheWriteLock(
        attempt: CacheWriteLockAttempt?,
        body: suspend () -> T,
    ): T {
        if (attempt == null) return cacheWriteMutex.withLock { body() }
        observeWriteLock(attempt) { it.waitStart() }
        val value = try {
            cacheWriteMutex.withLock {
                observeWriteLock(attempt) { it.bodyEnter() }
                var completed = false
                try {
                    body().also { completed = true }
                } finally {
                    observeWriteLock(attempt) { it.bodyExit(completed) }
                }
            }
        } catch (error: Throwable) {
            observeWriteLock(attempt) { it.callEnd(CacheWriteLockOutcome.of(error), error::class.simpleName) }
            throw error
        }
        observeWriteLock(attempt) { it.callEnd(CacheWriteLockOutcome.Returned, null) }
        return value
    }

    /**
     * 构建并发送一条业务写锁记录（CT.4）。**必须在解锁之后调用**：本方法只做快照与日志发送，
     * 不接触锁、不接触协调器、不取时、不重试。
     *
     * 观测基础设施自身失败（快照或 logger 抛异常、记录已被作废）时**允许没有这一条**，故
     * 「每次锁尝试恰好一条」只在 logger 存在且观测链正常时成立。
     */
    internal fun emitCacheWriteLockAttempt(attempt: CacheWriteLockAttempt?) {
        val active = attempt ?: return
        if (active.isAbandoned) return
        var snapshot: CacheWriteLockSnapshot? = null
        runParticipationObservation { snapshot = active.snapshot() }
        logCacheWriteLockAttempt(snapshot ?: return)
    }

    /**
     * 一条业务写锁记录（CT.4，ADR-0075）。成功、失败、取消都发；不按 outcome 分叉补发，也不与
     * 别的记录配对。发出位置由调用方保证在解锁之后（见 [emitCacheWriteLockAttempt]）。
     *
     * 这里不写 [LogContext.EXTRA_REFRESH_STATUS] / [EXTRA_CACHE_RESULT] / [EXTRA_CACHE_COMMIT] /
     * [EXTRA_CACHE_COMMIT_REJECTION]：四者都会驱动日志查看器的状态，本记录复用它们会把
     * 「测到了什么」混进「业务结果是什么」。
     */
    private fun logCacheWriteLockAttempt(snapshot: CacheWriteLockSnapshot) {
        // 时间不可得时显式说明，不显示 0ms——0 是一个真的测到的零耗时。
        fun millis(interval: CacheWriteLockInterval): String? =
            snapshot.nanosOf(interval)?.let { "${it / 1_000_000L}ms" }
        val waited = millis(CacheWriteLockInterval.Wait)
        val inLock = millis(CacheWriteLockInterval.Body)
        val attempt = millis(CacheWriteLockInterval.Total)
        try {
            logger?.log(
                LogLevel.Verbose,
                tag = cacheLogTag,
                message = when (AppLanguageSettings.currentDisplayLanguage) {
                    AppDisplayLanguage.SimplifiedChinese -> if (snapshot.entered) {
                        "缓存业务写锁：${snapshot.operation.logValue}，等待 ${waited ?: "不可得"}，锁内 ${inLock ?: "不可得"}"
                    } else {
                        // 未进入锁内时不存在「获取锁前区间」的终点：只报整次尝试（等待到取消/失败）。
                        "缓存业务写锁：${snapshot.operation.logValue}（未进入锁内），本次尝试 ${attempt ?: "不可得"}"
                    }
                    else -> if (snapshot.entered) {
                        "Cache write lock: ${snapshot.operation.logValue}, waited ${waited ?: "unavailable"}, " +
                            "in lock ${inLock ?: "unavailable"}"
                    } else {
                        "Cache write lock: ${snapshot.operation.logValue} (lock not entered), " +
                            "attempt ${attempt ?: "unavailable"}"
                    }
                },
                context = LogContext(
                    // operation 留空：耗时记录不引入新的操作身份，与同 trace 内既有业务操作节点共处。
                    domain = LogDomain.Library,
                    operation = null,
                    extras = snapshot.toExtras(),
                ),
            )
        } catch (_: Throwable) {
            // extras 构造或 logger 自身抛异常：不递归用同一 logger 重试、不覆盖业务结果或原异常。
        }
    }

    internal suspend fun <T> commitOrReject(
        context: CacheRefreshContext,
        path: CommitWritePath,
        value: T,
        canCommit: () -> Boolean = { true },
        write: suspend (CacheCommitTiming) -> Unit,
    ): DomainResult<T> = if (commitRefresh(context, path, canCommit, write)) {
        DomainResult.Success(value)
    } else {
        DomainResult.Failure(
            DomainError.ExternalFailure(
                message = "Cache refresh result was superseded before commit.",
                superseded = true,
            ),
        )
    }

    /**
     * CT.4：把协调器回调内采集到的锁尝试记录带到回调之外再发出。
     *
     * **不是**共享的「当前尝试」表：一个实例只属于一次 `commitRefresh` 调用，回调与发出都在同一条
     * 协程里，别的尝试各有各的实例，故不存在把 A 的读数记到 B 头上的路径。
     */
    private class WriteLockObservation {
        var attempt: CacheWriteLockAttempt? = null
    }

}
