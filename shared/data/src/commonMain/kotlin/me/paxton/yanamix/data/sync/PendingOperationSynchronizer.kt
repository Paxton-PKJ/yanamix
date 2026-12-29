package me.paxton.yanamix.data.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.data.toDomainError
import me.paxton.yanamix.data.media.readStoredSession
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.WatchStateReport
import me.paxton.yanamix.datasource.api.PlaybackProgressReport
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.retry.RetryBackoffSpec
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

/**
 * Replays durable local-first mutations when the network is available.
 *
 * The synchronizer has no polling loop and no attempt/depth/batch/overall-time limit. Network state
 * and enqueue notifications wake it; transient failures schedule the existing exponential backoff
 * curve and then wait for the network gate again. On restart it reschedules backoff wakeups from the
 * persisted `next_attempt_at`, so a backoff window is no longer lost with the process (P5o.5b).
 * `CancellationException` is deliberately rethrown.
 *
 * P5p.5a (ADR-0068 v1.13): a storage failure while committing a single operation's disposition no
 * longer kills the consumer. The per-operation boundary in `PendingOperationStore.drainBucket` wraps
 * such failures in [PendingOperationCommitException]; the bucket stops (same shape as a Retry stop),
 * other buckets continue, the row stays InFlight, and the `recoverInFlight` at the start of every
 * [drainIfOnline] resets it to Pending so the next wakeup resends it (requests are HTTP-idempotent).
 * A loop-level guard logs any remaining drain-path failure (`drain_failed`) and keeps consuming.
 *
 * Authentication failure is a server-wide condition rather than an entity-bucket failure: one 401/403
 * blocks every bucket for that server while other servers continue draining. Rows remain Pending and
 * are resumed only by [onSessionUpdated], which is wired to a successful durable login/session restore;
 * there is intentionally no time-based unblock or retry cap.
 */
class PendingOperationSynchronizer(
    private val store: PendingOperationStore,
    private val datasource: MediaDatasource,
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
    private val networkMonitor: NetworkMonitor,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { kotlin.time.Clock.System.now().toEpochMilliseconds() },
    private val backoffDelay: suspend (Duration) -> Unit = { duration -> delay(duration) },
    private val logger: AppLogger? = null,
) {
    private val wakeups = Channel<Unit>(Channel.UNLIMITED)
    private var worker: Job? = null
    private var blockedServersRestored = false
    private val blockedRestoreMutex = Mutex()
    private val _blockedServers = MutableStateFlow<Set<String>>(emptySet())
    private val sessionGenerations = MutableStateFlow<Map<String, Long>>(emptyMap())

    /** Servers whose authentication failure pauses every pending bucket until a session event arrives. */
    val blockedServers: StateFlow<Set<String>> = _blockedServers.asStateFlow()

    private companion object {
        const val blockedErrorKind = "Blocked"
        const val logTag = "PendingOperationSynchronizer"
    }

    fun start(): Job {
        worker?.let { return it }
        return scope.launch {
            coroutineScope {
                store.recoverInFlight()
                restoreBlockedServers()
                rescheduleDeferredRetries()
                launch {
                    store.enqueueEvents.collect { wakeups.send(Unit) }
                }
                launch {
                    networkMonitor.state.collect { state -> if (state.isOnline) wakeups.send(Unit) }
                }
                // Recover an already persisted queue as soon as the consumer starts.
                wakeups.send(Unit)
                for (ignored in wakeups) {
                    // P5p.5a（ADR-0068 v1.13）：排空层兜底——单条操作边界之外的一切异常
                    // （restoreBlockedServers、读队列、网络门读取等）不得杀死消费循环。
                    try {
                        drainIfOnline()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        logDrainFailed(e)
                    }
                }
            }
        }.also { worker = it }
    }

    fun stop() {
        worker?.cancel()
        worker = null
    }

    fun isBlocked(serverId: ServerId): Boolean = serverId.value in _blockedServers.value

    /** Called only after login/session restoration has durably committed token and server records. */
    suspend fun onSessionUpdated(serverId: ServerId) {
        // Advance synchronously so an old-session 401 already in flight cannot re-block a newly
        // authenticated server after this callback returns.
        sessionGenerations.update { generations ->
            generations + (serverId.value to ((generations[serverId.value] ?: 0L) + 1L))
        }
        store.clearBlockedByServer(serverId.value)
        _blockedServers.update { it - serverId.value }
        wakeups.trySend(Unit)
    }

    /** Deterministic entry point for tests and callers that already own a scope. */
    suspend fun drainOnce() {
        if (worker == null) {
            restoreBlockedServers()
        }
        drainIfOnline()
    }

    private suspend fun drainIfOnline() {
        // P5p.5a（ADR-0068 v1.13）：每次排空前重置上一轮遗留的 InFlight 行。单消费者下
        // （只有本循环与 drainOnce 顺序调用），InFlight 行只可能是上一轮 commit 失败或进程
        // 中断留下的，重置为 Pending 后本次排空即重发；不为此加轮询或定时器。
        store.recoverInFlight()
        val networkState = networkMonitor.currentState
        if (networkState.isOnline) {
            drainReadyBuckets()
            return
        }
        if (logger == null) return
        store.pendingOperations().forEach { operation ->
            logOffline(operation, networkState.isOnline)
        }
    }

    private suspend fun drainReadyBuckets() {
        val operations = store.pendingOperations()
        operations.filter { isBlocked(it.serverId.toServerId()) }.forEach { operation ->
            logBlocked(
                operation = operation,
                status = LogContext.PENDING_OPERATION_STATUS_BLOCKED,
                errorKind = operation.lastErrorKind ?: blockedErrorKind,
                errorDetail = operation.lastErrorDetail
                    ?: "Server authentication is blocked until its session is updated.",
            )
        }
        val buckets = operations
            .asSequence()
            .filterNot { isBlocked(it.serverId.toServerId()) }
            .map { Bucket(it.serverId, it.userId, it.entityId) }
            .distinct()
            .toList()
        coroutineScope {
            buckets.forEach { bucket ->
                launch {
                    try {
                        store.drainBucket(bucket.serverId, bucket.userId, bucket.entityId, ::process)
                    } catch (e: PendingOperationCommitException) {
                        // P5p.5a（ADR-0068 v1.13）：单条操作落库失败——异常已中断该桶的循环
                        // （停桶，与 Retry 停桶同形态，不改 FIFO）；其它桶继续。行保持 InFlight，
                        // 下一次唤醒经 recoverInFlight 重置后重发（HTTP 幂等）。
                        logCommitFailed(e.operation, e.cause ?: e)
                    }
                }
            }
        }
    }

    private suspend fun process(operation: PendingOperationRecord): PendingOperationDisposition {
        if (isBlocked(operation.serverId.toServerId())) {
            val disposition = PendingOperationDisposition.Blocked(
                errorKind = blockedErrorKind,
                errorDetail = "Server authentication is blocked until its session is updated.",
                responseReceivedAtEpochMs = operation.responseReceivedAtEpochMs,
            )
            logBlocked(operation, LogContext.PENDING_OPERATION_STATUS_BLOCKED, disposition.errorKind, disposition.errorDetail)
            return disposition
        }
        if (!networkMonitor.currentState.isOnline) {
            logOffline(operation, networkMonitor.currentState.isOnline)
            return PendingOperationDisposition.Retry(
                nextAttemptAtEpochMs = clock(),
                errorKind = "Offline",
                errorDetail = "NetworkMonitor reported offline before the request was sent.",
            )
        }

        val session = readStoredSession(operation.serverId.toServerId(), settingsStore, tokenStore)
        if (session == null) {
            return block(
                operation,
                "No authenticated session is available for the queued operation.",
                status = LogContext.PENDING_OPERATION_STATUS_SESSION_MISSING,
            )
        }
        if (session.user.id.value != operation.userId) {
            return block(
                operation,
                "Queued operation user does not match the restored session.",
                status = LogContext.PENDING_OPERATION_STATUS_SESSION_USER_MISMATCH,
            )
        }
        val sessionGeneration = sessionGenerations.value[operation.serverId] ?: 0L

        // 上方的四条提前返回（blocked / offline / session_missing / session_user_mismatch）刻意留在下方
        // 作用域之外：它们各自只产生一条日志、不发起任何 HTTP 请求，包 trace 只会生成一个仅含单条子项的
        // 可展开节点——散日志素行才是「一条独立日志」的正确形态（ADR-0048 决策 27d）。同理，桶层的
        // logCommitFailed 与循环层的 logDrainFailed 也不在此作用域内：它们是桶级 / 循环级事件，不属单次发送。
        //
        // 下方发送这一段必须聚为一个操作节点并标出来源：
        // - withNewTrace：开始发送 → 数据源业务日志 → HTTP 收发 → 发送结果同 trace。此前整条补发路径没有
        //   trace 作用域，实测一次收藏补发在查看器里裂成 4 个互不相干的顶层条目（入队素行 / 开始发送素行 /
        //   数据源+HTTP 另成一个节点 / 发送结果素行）。它是「有则复用、无则新建」，故外层若已有 trace
        //   （上层编排或测试）不会被切断，下游 TracingMediaDatasource 也复用本 trace 而非另开节点。
        // - withPageScope：归属标为后台同步。此前该字段为 null，标签退回业务域——与「从收藏页发起」
        //   显示完全一样，用户无从区分「我刚点的」与「它自己在跑」（见 [LogEntry.PAGE_SCOPE_SYNC]）。
        // 嵌套顺序为「来源在外、trace 在内」：来源是整段发送的属性，trace 是段内单次发送的追踪单元。
        return withPageScope(LogEntry.PAGE_SCOPE_SYNC) {
            withNewTrace {
                when (operation.kind) {
                    PendingOperationKind.SetFavorite -> processFavorite(operation, session, sessionGeneration)
                    PendingOperationKind.SetWatched -> processWatched(operation, session, sessionGeneration)
                    PendingOperationKind.SetProgress -> processProgress(operation, session, sessionGeneration)
                }
            }
        }
    }

    private suspend fun processProgress(
        operation: PendingOperationRecord,
        session: DatasourceAuthSession,
        sessionGeneration: Long,
    ): PendingOperationDisposition {
        val payload = try {
            decodePendingProgressPayload(operation.payload)
        } catch (error: SerializationException) {
            return PendingOperationDisposition.Failed(
                errorKind = "Validation",
                errorDetail = "SetProgress payload is not valid JSON: ${error.message}",
                responseReceivedAtEpochMs = clock(),
            )
        }
        if (payload.positionMs == null && payload.durationMs == null && payload.lastPlayedEpochMs == null) {
            return PendingOperationDisposition.Failed(
                errorKind = "Validation",
                errorDetail = "SetProgress payload must contain at least one playback value.",
                responseReceivedAtEpochMs = clock(),
            )
        }
        val reporter = datasource.playbackReporter(session)
            ?: return PendingOperationDisposition.Failed(
                errorKind = "Unsupported",
                errorDetail = "Datasource does not support playback progress writes.",
                responseReceivedAtEpochMs = clock(),
            )
        val positionMs = payload.positionMs
            ?: return PendingOperationDisposition.Failed(
                errorKind = "Validation",
                errorDetail = "SetProgress payload is missing positionMs.",
                responseReceivedAtEpochMs = clock(),
            )
        val lastPlayedEpochMs = payload.lastPlayedEpochMs
            ?: return PendingOperationDisposition.Failed(
                errorKind = "Validation",
                errorDetail = "SetProgress payload is missing lastPlayedEpochMs.",
                responseReceivedAtEpochMs = clock(),
            )
        logRequestStarted(operation)
        val result = try {
            reporter.reportProgress(
                PlaybackProgressReport(
                    serverId = session.serverId,
                    userId = session.user.id,
                    mediaId = me.paxton.yanamix.domain.id.MediaId(operation.entityId),
                    position = positionMs.milliseconds,
                    duration = payload.durationMs?.milliseconds,
                    isPaused = payload.isPaused,
                    playSessionId = payload.playSessionId,
                    mediaSourceId = payload.mediaSourceId,
                ),
            )
        } catch (error: CancellationException) {
            logRequestCancelled(operation, error)
            throw error
        } catch (error: Throwable) {
            val disposition = PendingOperationDisposition.Failed(
                errorKind = "StorageFailure",
                errorDetail = error.message,
                responseReceivedAtEpochMs = clock(),
            )
            logRequestFinished(operation, disposition, error.toString())
            return disposition
        }
        val responseReceivedAtEpochMs = clock()
        val disposition = when (result) {
            is DatasourceResult.Success -> {
                store.completeProgress(
                    id = operation.id,
                    positionMs = positionMs,
                    durationMs = payload.durationMs,
                    lastPlayedEpochMs = lastPlayedEpochMs,
                    responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                )
                PendingOperationDisposition.Completed
            }
            is DatasourceResult.Failure -> {
                val error = result.error.toDomainError()
                if (error.isTransientSyncFailure()) {
                    val delayDuration = RetryBackoffSpec.delayFor(operation.attemptCount)
                    scheduleRetry(delayDuration)
                    PendingOperationDisposition.Retry(
                        nextAttemptAtEpochMs = responseReceivedAtEpochMs + delayDuration.inWholeMilliseconds,
                        errorKind = error.kindName(),
                        errorDetail = error.message,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    )
                } else if (error is DomainError.Unauthorized) {
                    block(operation, error.message, responseReceivedAtEpochMs, sessionGeneration)
                } else {
                    PendingOperationDisposition.Failed(
                        errorKind = error.kindName(),
                        errorDetail = error.message,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    )
                }
            }
        }
        logRequestFinished(
            operation = operation,
            disposition = disposition,
            originalErrorDetail = (result as? DatasourceResult.Failure)?.error?.toString(),
        )
        return disposition
    }

    private suspend fun processFavorite(
        operation: PendingOperationRecord,
        session: DatasourceAuthSession,
        sessionGeneration: Long,
    ): PendingOperationDisposition {
        val favorite = when (operation.payload) {
            "true" -> true
            "false" -> false
            else -> {
                return PendingOperationDisposition.Failed(
                    errorKind = "Validation",
                    errorDetail = "SetFavorite payload is not a Boolean literal.",
                    responseReceivedAtEpochMs = clock(),
                )
            }
        }
        logRequestStarted(operation)
        val result = try {
            datasource.setFavorite(
                session = session,
                ref = me.paxton.yanamix.domain.id.MediaRef(
                    session.serverId,
                    me.paxton.yanamix.domain.id.MediaId(operation.entityId),
                ),
                favorite = favorite,
            )
        } catch (error: CancellationException) {
            logRequestCancelled(operation, error)
            throw error
        } catch (error: Throwable) {
            val disposition = PendingOperationDisposition.Failed(
                errorKind = "StorageFailure",
                errorDetail = error.message,
                responseReceivedAtEpochMs = clock(),
            )
            logRequestFinished(operation, disposition, error.toString())
            return disposition
        }
        val responseReceivedAtEpochMs = clock()
        val disposition = when (result) {
            is DatasourceResult.Success -> {
                store.completeFavorite(operation.id, favorite, responseReceivedAtEpochMs)
                PendingOperationDisposition.Completed
            }
            is DatasourceResult.Failure -> {
                val error = result.error.toDomainError()
                if (error.isTransientSyncFailure()) {
                    val delayDuration = RetryBackoffSpec.delayFor(operation.attemptCount)
                    scheduleRetry(delayDuration)
                    PendingOperationDisposition.Retry(
                        nextAttemptAtEpochMs = responseReceivedAtEpochMs + delayDuration.inWholeMilliseconds,
                        errorKind = error.kindName(),
                        errorDetail = error.message,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    )
                } else {
                    if (error is DomainError.Unauthorized) {
                        block(operation, error.message, responseReceivedAtEpochMs, sessionGeneration)
                    } else {
                        PendingOperationDisposition.Failed(
                            errorKind = error.kindName(),
                            errorDetail = error.message,
                            responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                        )
                    }
                }
            }
        }
        logRequestFinished(
            operation = operation,
            disposition = disposition,
            originalErrorDetail = (result as? DatasourceResult.Failure)?.error?.toString(),
        )
        return disposition
    }

    private suspend fun processWatched(
        operation: PendingOperationRecord,
        session: DatasourceAuthSession,
        sessionGeneration: Long,
    ): PendingOperationDisposition {
        val status = when (operation.payload) {
            WatchStatus.Watched.name -> WatchStatus.Watched
            WatchStatus.Unwatched.name -> WatchStatus.Unwatched
            else -> {
                return PendingOperationDisposition.Failed(
                    errorKind = "Validation",
                    errorDetail = "SetWatched payload is not a supported WatchStatus.",
                    responseReceivedAtEpochMs = clock(),
                )
            }
        }
        val reporter = datasource.playbackReporter(session)
            ?: return PendingOperationDisposition.Failed(
                errorKind = "Unsupported",
                errorDetail = "Datasource does not support manual watched state writes.",
                responseReceivedAtEpochMs = clock(),
            )
        logRequestStarted(operation)
        val result = try {
            reporter.reportWatchState(
                WatchStateReport(
                    serverId = session.serverId,
                    userId = session.user.id,
                    mediaId = me.paxton.yanamix.domain.id.MediaId(operation.entityId),
                    status = status,
                ),
            )
        } catch (error: CancellationException) {
            logRequestCancelled(operation, error)
            throw error
        } catch (error: Throwable) {
            val disposition = PendingOperationDisposition.Failed(
                errorKind = "StorageFailure",
                errorDetail = error.message,
                responseReceivedAtEpochMs = clock(),
            )
            logRequestFinished(operation, disposition, error.toString())
            return disposition
        }
        val responseReceivedAtEpochMs = clock()
        val disposition = when (result) {
            is DatasourceResult.Success -> {
                store.completeWatched(operation.id, status, responseReceivedAtEpochMs)
                PendingOperationDisposition.Completed
            }
            is DatasourceResult.Failure -> {
                val error = result.error.toDomainError()
                if (error.isTransientSyncFailure()) {
                    val delayDuration = RetryBackoffSpec.delayFor(operation.attemptCount)
                    scheduleRetry(delayDuration)
                    PendingOperationDisposition.Retry(
                        nextAttemptAtEpochMs = responseReceivedAtEpochMs + delayDuration.inWholeMilliseconds,
                        errorKind = error.kindName(),
                        errorDetail = error.message,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    )
                } else {
                    if (error is DomainError.Unauthorized) {
                        block(operation, error.message, responseReceivedAtEpochMs, sessionGeneration)
                    } else {
                        PendingOperationDisposition.Failed(
                            errorKind = error.kindName(),
                            errorDetail = error.message,
                            responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                        )
                    }
                }
            }
        }
        logRequestFinished(
            operation = operation,
            disposition = disposition,
            originalErrorDetail = (result as? DatasourceResult.Failure)?.error?.toString(),
        )
        return disposition
    }

    private fun scheduleRetry(delayDuration: Duration) {
        scope.launch {
            backoffDelay(delayDuration)
            wakeups.send(Unit)
        }
    }

    /**
     * 进程重启后恢复被丢弃的内存退避唤醒（P5o.5b，ADR-0069 §4.8.5b）：行里的
     * next_attempt_at 是上次 Retry 持久化的准确时刻，按剩余时长重新排 scheduleRetry。
     * 已到期的行不排（启动那一发 wakeup 会直接排空它们）；同一时刻只排一次（distinct），
     * 避免同桶多行起多个协程。时长完全来自持久化行，不是新阈值。
     */
    private suspend fun rescheduleDeferredRetries() {
        val now = clock()
        store.pendingOperations()
            .mapNotNull { it.nextAttemptAtEpochMs }
            .filter { it > now }
            .distinct()
            .forEach { scheduleRetry((it - now).milliseconds) }
    }

    private fun block(
        operation: PendingOperationRecord,
        detail: String,
        responseReceivedAtEpochMs: Long? = clock(),
        expectedSessionGeneration: Long? = null,
        status: String = LogContext.PENDING_OPERATION_STATUS_BLOCKED,
    ): PendingOperationDisposition {
        if (expectedSessionGeneration != null &&
            (sessionGenerations.value[operation.serverId] ?: 0L) != expectedSessionGeneration
        ) {
            // A successful session update won the race with this old response. The queue store will
            // commit the Pending transition before continuing this bucket, so the next pass reads the
            // new stored credentials without relying on a wakeup that could arrive too early.
            return PendingOperationDisposition.Retry(
                nextAttemptAtEpochMs = clock(),
                errorKind = "SupersededAuthenticationFailure",
                errorDetail = detail,
                responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                continueImmediately = true,
            )
        }
        _blockedServers.update { it + operation.serverId }
        logBlocked(operation, status, blockedErrorKind, detail)
        return PendingOperationDisposition.Blocked(
            errorKind = blockedErrorKind,
            errorDetail = detail,
            responseReceivedAtEpochMs = responseReceivedAtEpochMs,
        )
    }

    private fun logOffline(operation: PendingOperationRecord, isOnline: Boolean) {
        val message = localized(
            simplifiedChinese = "待同步操作未发送：网络判定为离线；kind=${operation.kind.name}; online=$isOnline",
            fallback = "Queued operation was not sent: network was reported offline; kind=${operation.kind.name}; online=$isOnline",
        )
        logger?.log(
            level = LogLevel.Debug,
            tag = logTag,
            message = message,
            context = operationLogContext(
                operation = operation,
                status = LogContext.PENDING_OPERATION_STATUS_SKIPPED_OFFLINE,
                additionalExtras = mapOf(LogContext.EXTRA_PENDING_OPERATION_NETWORK_ONLINE to isOnline.toString()),
            ),
        )
    }

    private fun logBlocked(operation: PendingOperationRecord, status: String, errorKind: String, errorDetail: String?) {
        val message = localized(
            simplifiedChinese = "待同步操作被阻塞：serverId=${operation.serverId}; kind=${operation.kind.name}; reason=$errorDetail",
            fallback = "Queued operation was blocked: serverId=${operation.serverId}; kind=${operation.kind.name}; reason=$errorDetail",
        )
        logger?.log(
            level = LogLevel.Warning,
            tag = logTag,
            message = message,
            context = operationLogContext(operation, status, errorExtras(errorKind, errorDetail)),
        )
    }

    private fun logRequestStarted(operation: PendingOperationRecord) {
        val message = localized(
            simplifiedChinese = "开始发送待同步操作：kind=${operation.kind.name}",
            fallback = "Sending queued operation: kind=${operation.kind.name}",
        )
        logger?.log(LogLevel.Debug, logTag, message, context = operationLogContext(operation, LogContext.PENDING_OPERATION_STATUS_REQUEST_STARTED))
    }

    private fun logRequestFinished(operation: PendingOperationRecord, disposition: PendingOperationDisposition, originalErrorDetail: String?) {
        val result = disposition.resultName()
        val (errorKind, mappedErrorDetail) = disposition.error()
        val errorDetail = originalErrorDetail ?: mappedErrorDetail
        val detailSuffix = if (errorKind == null && errorDetail == null) "" else "; errorKind=$errorKind; errorDetail=$errorDetail"
        val message = localized(
            simplifiedChinese = "待同步操作发送结果：kind=${operation.kind.name}; result=$result$detailSuffix",
            fallback = "Queued operation result: kind=${operation.kind.name}; result=$result$detailSuffix",
        )
        logger?.log(
            level = disposition.logLevel(),
            tag = logTag,
            message = message,
            context = operationLogContext(
                operation,
                LogContext.PENDING_OPERATION_STATUS_REQUEST_FINISHED,
                buildMap {
                    put(LogContext.EXTRA_PENDING_OPERATION_SYNC_RESULT, result)
                    putAll(errorExtras(errorKind, errorDetail))
                },
            ),
        )
    }

    private fun logRequestCancelled(operation: PendingOperationRecord, error: CancellationException) {
        val detail = error.toString()
        val message = localized(
            simplifiedChinese = "待同步操作发送已取消：kind=${operation.kind.name}; errorDetail=$detail",
            fallback = "Queued operation request was cancelled: kind=${operation.kind.name}; errorDetail=$detail",
        )
        logger?.log(
            level = LogLevel.Verbose,
            tag = logTag,
            message = message,
            cause = error,
            context = operationLogContext(
                operation,
                LogContext.PENDING_OPERATION_STATUS_REQUEST_CANCELLED,
                mapOf(
                    LogContext.EXTRA_PENDING_OPERATION_SYNC_RESULT to "Cancelled",
                    LogContext.EXTRA_PENDING_OPERATION_ERROR_KIND to "CancellationException",
                    LogContext.EXTRA_PENDING_OPERATION_ERROR_DETAIL to detail,
                ),
            ),
        )
    }

    /** P5p.5a（ADR-0068 v1.13）：单条操作落库失败——留 Warning 日志（含异常原文，不截断），行保持 InFlight。 */
    private fun logCommitFailed(operation: PendingOperationRecord, cause: Throwable) {
        val detail = cause.toString()
        val message = localized(
            simplifiedChinese = "待同步操作落库失败：kind=${operation.kind.name}; errorDetail=$detail；行保持 InFlight，下次唤醒重试",
            fallback = "Queued operation failed to commit: kind=${operation.kind.name}; errorDetail=$detail; row stays InFlight and retries on next wakeup",
        )
        logger?.log(
            level = LogLevel.Warning,
            tag = logTag,
            message = message,
            context = operationLogContext(
                operation,
                LogContext.PENDING_OPERATION_STATUS_COMMIT_FAILED,
                mapOf(
                    LogContext.EXTRA_PENDING_OPERATION_ERROR_KIND to (cause::class.simpleName ?: "Unknown"),
                    LogContext.EXTRA_PENDING_OPERATION_ERROR_DETAIL to detail,
                ),
            ),
        )
    }

    /**
     * P5p.5a（ADR-0068 v1.13）：排空层异常（单条操作边界之外——恢复阻塞服务器、读队列、
     * 网络门读取等）兜底日志。队列横跨收藏与播放两个域，无单一业务归属，domain 留空
     * （与传输层同口径），状态经 extras 表达。
     */
    private fun logDrainFailed(error: Throwable) {
        val detail = error.toString()
        val message = localized(
            simplifiedChinese = "待同步队列排空失败：errorDetail=$detail；消费循环继续",
            fallback = "Pending queue drain failed: errorDetail=$detail; consume loop continues",
        )
        logger?.log(
            level = LogLevel.Warning,
            tag = logTag,
            message = message,
            context = LogContext(
                extras = mapOf(
                    LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS to LogContext.PENDING_OPERATION_STATUS_DRAIN_FAILED,
                    LogContext.EXTRA_PENDING_OPERATION_ERROR_KIND to (error::class.simpleName ?: "Unknown"),
                    LogContext.EXTRA_PENDING_OPERATION_ERROR_DETAIL to detail,
                ),
            ),
        )
    }

    private fun operationLogContext(operation: PendingOperationRecord, status: String, additionalExtras: Map<String, String> = emptyMap()) =
        LogContext(
            domain = operation.kind.logDomain(),
            operation = operation.kind.operationLabel(),
            extras = buildMap {
                put(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS, status)
                put(LogContext.EXTRA_PENDING_OPERATION_KIND, operation.kind.name)
                put(LogContext.EXTRA_PENDING_OPERATION_SERVER_ID, operation.serverId)
                putAll(additionalExtras)
            },
        )

    private fun errorExtras(errorKind: String?, errorDetail: String?): Map<String, String> = buildMap {
        errorKind?.let { put(LogContext.EXTRA_PENDING_OPERATION_ERROR_KIND, it) }
        errorDetail?.let { put(LogContext.EXTRA_PENDING_OPERATION_ERROR_DETAIL, it) }
    }

    private fun PendingOperationKind.logDomain(): LogDomain = when (this) {
        PendingOperationKind.SetFavorite -> LogDomain.Favorites
        PendingOperationKind.SetWatched, PendingOperationKind.SetProgress -> LogDomain.Playback
    }

    private fun PendingOperationKind.operationLabel(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> when (this) {
            PendingOperationKind.SetFavorite -> "同步收藏队列操作"
            PendingOperationKind.SetWatched -> "同步已看队列操作"
            PendingOperationKind.SetProgress -> "同步播放进度队列操作"
        }
        else -> when (this) {
            PendingOperationKind.SetFavorite -> "Sync queued favorite operation"
            PendingOperationKind.SetWatched -> "Sync queued watched operation"
            PendingOperationKind.SetProgress -> "Sync queued playback progress"
        }
    }

    private fun localized(simplifiedChinese: String, fallback: String) = when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> simplifiedChinese
        else -> fallback
    }

    private suspend fun restoreBlockedServers() {
        blockedRestoreMutex.withLock {
            if (blockedServersRestored) return
            blockedServersRestored = true
            val persisted = store.pendingOperations()
                .asSequence()
                .filter { it.lastErrorKind == blockedErrorKind }
                .map { it.serverId }
                .toSet()
            if (persisted.isNotEmpty()) {
                _blockedServers.update { it + persisted }
            }
        }
    }

    private data class Bucket(
        val serverId: String,
        val userId: String,
        val entityId: String,
    )
}

private fun String.toServerId() = me.paxton.yanamix.domain.id.ServerId(this)

private fun PendingOperationDisposition.resultName(): String = when (this) {
    PendingOperationDisposition.Succeeded -> "Succeeded"
    PendingOperationDisposition.Completed -> "Completed"
    is PendingOperationDisposition.Retry -> "Retry"
    is PendingOperationDisposition.Blocked -> "Blocked"
    is PendingOperationDisposition.Failed -> "Failed"
}

private fun PendingOperationDisposition.error(): Pair<String?, String?> = when (this) {
    PendingOperationDisposition.Succeeded, PendingOperationDisposition.Completed -> null to null
    is PendingOperationDisposition.Retry -> errorKind to errorDetail
    is PendingOperationDisposition.Blocked -> errorKind to errorDetail
    is PendingOperationDisposition.Failed -> errorKind to errorDetail
}

private fun PendingOperationDisposition.logLevel(): LogLevel = when (this) {
    PendingOperationDisposition.Succeeded, PendingOperationDisposition.Completed -> LogLevel.Info
    is PendingOperationDisposition.Retry, is PendingOperationDisposition.Blocked -> LogLevel.Warning
    is PendingOperationDisposition.Failed -> LogLevel.Error
}

private fun DomainError.isTransientSyncFailure(): Boolean = when (this) {
    is DomainError.NetworkFailure -> true
    is DomainError.ResponseFailure -> statusCode != null && statusCode in 500..599
    else -> false
}

private fun DomainError.kindName(): String = when (this) {
    is DomainError.NetworkFailure -> "NetworkFailure"
    is DomainError.ResponseFailure -> "ResponseFailure"
    is DomainError.Unauthorized -> "Unauthorized"
    is DomainError.Validation -> "Validation"
    is DomainError.StorageFailure -> "StorageFailure"
    is DomainError.NotFound -> "NotFound"
    is DomainError.Unsupported -> "Unsupported"
    is DomainError.ExternalFailure -> "ExternalFailure"
    else -> this::class.simpleName ?: "DomainError"
}
