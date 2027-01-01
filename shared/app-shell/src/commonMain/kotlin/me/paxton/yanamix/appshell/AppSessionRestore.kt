package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withPageScope

/**
 * 聚合模式启动/开启时并发恢复会话的默认上限。
 * 每台服务器恢复会话执行一次 `GET /System/Info`（见 RealServerRepository.currentUser），
 * 与仓储既有并发上限（如 MediaCacheMembership.DEFAULT_SERIES_HYDRATION_CONCURRENCY = 4）保持一致，
 * 在消除单台慢/离线服务器队头阻塞的同时限制冷启动并发扇出。
 */
internal const val DEFAULT_AGGREGATED_SESSION_RESTORE_CONCURRENCY: Int = 4

private const val SessionRestoreLogTag = "AppSessionRestore"

private sealed interface ActiveServerRestoreDecision {
    data object Skip : ActiveServerRestoreDecision
    data object RestoreNow : ActiveServerRestoreDecision
    data class AwaitStartupAggregated(
        val completedWithoutCancellation: CompletableDeferred<Boolean>,
    ) : ActiveServerRestoreDecision
}

private sealed interface AggregatedServerRestoreClaim {
    data object Skip : AggregatedServerRestoreClaim
    data class Run(
        val startupCompletion: CompletableDeferred<Boolean>?,
    ) : AggregatedServerRestoreClaim
}

/**
 * 协调冷启动期间活动服务器与聚合列表两条会话恢复路径，防止实际启动顺序下
 * （`activeServer` 初始为 `null`、`servers()` 先返回、随后 `rememberAppStartupNavigation`
 * 再把 `activeServer` 设为同一台服务器 A）对 A 重复触发 `currentUser(A)`，同时区分
 * 「已排队等待并发许可」「在途恢复中」与「已完成」：
 * - 若 A 尚在并发队列中等待，活动路径可直接接管并立即恢复 A，聚合任务取得许可后再核对是否已被接管；
 * - 若 A 已在聚合分支中开始但尚未完成，活动路径等待其结果；若聚合随后被关闭并确认该请求已取消，
 *   活动路径立即接手执行 `currentUser(A)`；若该请求正常完成，则不重复调用；
 * - 保留其余聚合请求的可取消性，以及后续切服、重新登录和无活动服务器时的正常恢复。
 */
private class SessionRestoreCoordinator {
    private val mutex = Mutex()
    private var initialActiveServerHandled = false
    private var aggregationBatchActive = false
    private val startupAggregatedRestores = mutableMapOf<ServerId, CompletableDeferred<Boolean>>()
    private val activeClaimedInCurrentBatch = mutableSetOf<ServerId>()

    suspend fun claimActiveServerRestore(server: ServerProfile?): ActiveServerRestoreDecision = mutex.withLock {
        if (server == null) {
            return@withLock ActiveServerRestoreDecision.Skip
        }
        val isInitialActiveServer = !initialActiveServerHandled
        initialActiveServerHandled = true
        if (!server.loggedIn) {
            startupAggregatedRestores.clear()
            return@withLock ActiveServerRestoreDecision.Skip
        }
        val startupAggregatedRestore = if (isInitialActiveServer) {
            startupAggregatedRestores[server.id]
        } else {
            null
        }
        startupAggregatedRestores.clear()
        if (startupAggregatedRestore != null) {
            return@withLock ActiveServerRestoreDecision.AwaitStartupAggregated(startupAggregatedRestore)
        }
        if (aggregationBatchActive) {
            activeClaimedInCurrentBatch.add(server.id)
        }
        ActiveServerRestoreDecision.RestoreNow
    }

    suspend fun prepareAggregatedRestoreBatch(
        servers: List<ServerProfile>,
        currentActiveServer: ServerProfile?,
    ): List<ServerProfile> = mutex.withLock {
        val excludedActiveServerId = currentActiveServer?.takeIf { it.loggedIn }?.id
        val serversToRestore = servers.filter {
            it.participatesInAggregation &&
                it.loggedIn &&
                it.id != excludedActiveServerId
        }
        activeClaimedInCurrentBatch.clear()
        startupAggregatedRestores.clear()
        aggregationBatchActive = serversToRestore.isNotEmpty()
        serversToRestore
    }

    suspend fun claimAggregatedServerRestore(
        serverId: ServerId,
        currentActiveServer: ServerProfile?,
    ): AggregatedServerRestoreClaim = mutex.withLock {
        if (serverId in activeClaimedInCurrentBatch) {
            return@withLock AggregatedServerRestoreClaim.Skip
        }
        if (currentActiveServer?.takeIf { it.loggedIn }?.id == serverId) {
            return@withLock AggregatedServerRestoreClaim.Skip
        }
        val startupCompletion = if (!initialActiveServerHandled && currentActiveServer == null) {
            CompletableDeferred<Boolean>().also { startupAggregatedRestores[serverId] = it }
        } else {
            null
        }
        AggregatedServerRestoreClaim.Run(startupCompletion)
    }

    suspend fun onAggregationBatchFinished() = mutex.withLock {
        aggregationBatchActive = false
        activeClaimedInCurrentBatch.clear()
    }

    suspend fun onAggregationDisabled() = mutex.withLock {
        aggregationBatchActive = false
        activeClaimedInCurrentBatch.clear()
        startupAggregatedRestores.clear()
    }
}

/**
 * 壳层会话恢复触发器：
 * 1. 活动服务器已登录时立即触发 [ServerRepository.currentUser]，让 RealServerRepository 执行
 *    restoreSession；成功写回后由 DataModule 的 onSessionUpdated 解除同步队列阻塞并启动
 *    MediaCacheMembership 同步（冷启动直接进入媒体库、不打开服务器管理页时依赖此入口）。
 * 2. 聚合模式开启时，为其余参与聚合且已登录的服务器（排除已登录的活动服务器，并与冷启动
 *    `activeServer: null -> A` 的过渡协调以避免重复恢复）在 [supervisorScope] 内以有界
 *    [Semaphore] 并发触发 [ServerRepository.currentUser]，隔离单台服务器异常并记录可诊断
 *    警告日志，防止慢/离线服务器阻塞或取消同批其它服务器。
 *
 * 壳层的 LaunchedEffect 是组合作用域、拿不到页面归属，故两处均显式标为
 * [LogEntry.PAGE_SCOPE_SESSION_RESTORE]，避免操作节点退回通用「服务器」域，同时不污染
 * RealServerRepository.currentUser 的其它页面调用点（如 ServerManagementStateHolder）。
 */
@Composable
internal fun ObserveAppSessionRestore(
    serverRepo: ServerRepository,
    activeServer: ServerProfile?,
    aggregationEnabled: Boolean,
    logger: AppLogger? = null,
) {
    val currentActiveServer by rememberUpdatedState(activeServer)
    val currentLogger by rememberUpdatedState(logger)
    val coordinator = remember(serverRepo) { SessionRestoreCoordinator() }

    LaunchedEffect(serverRepo, activeServer?.id, activeServer?.loggedIn) {
        withPageScope(LogEntry.PAGE_SCOPE_SESSION_RESTORE) {
            val server = activeServer
            when (val decision = coordinator.claimActiveServerRestore(server)) {
                ActiveServerRestoreDecision.Skip -> Unit
                ActiveServerRestoreDecision.RestoreNow -> {
                    serverRepo.currentUser(requireNotNull(server).id)
                }
                is ActiveServerRestoreDecision.AwaitStartupAggregated -> {
                    val completedWithoutCancellation = decision.completedWithoutCancellation.await()
                    if (!completedWithoutCancellation) {
                        serverRepo.currentUser(requireNotNull(server).id)
                    }
                }
            }
        }
    }

    LaunchedEffect(serverRepo, aggregationEnabled) {
        withPageScope(LogEntry.PAGE_SCOPE_SESSION_RESTORE) {
            if (!aggregationEnabled) {
                coordinator.onAggregationDisabled()
                return@withPageScope
            }
            when (val result = serverRepo.servers()) {
                is DomainResult.Success -> {
                    val serversToRestore = coordinator.prepareAggregatedRestoreBatch(
                        servers = result.value,
                        currentActiveServer = currentActiveServer,
                    )
                    if (serversToRestore.isNotEmpty()) {
                        val semaphore = Semaphore(DEFAULT_AGGREGATED_SESSION_RESTORE_CONCURRENCY)
                        supervisorScope {
                            serversToRestore.forEach { server ->
                                launch {
                                    semaphore.withPermit {
                                        val claim = coordinator.claimAggregatedServerRestore(
                                            serverId = server.id,
                                            currentActiveServer = currentActiveServer,
                                        )
                                        if (claim !is AggregatedServerRestoreClaim.Run) {
                                            return@withPermit
                                        }
                                        var cancelled = false
                                        try {
                                            serverRepo.currentUser(server.id)
                                        } catch (cancelledException: CancellationException) {
                                            cancelled = true
                                            throw cancelledException
                                        } catch (failure: Throwable) {
                                            val errorType = failure::class.simpleName ?: "Throwable"
                                            currentLogger?.log(
                                                level = LogLevel.Warning,
                                                tag = SessionRestoreLogTag,
                                                message = "Aggregated session restore failed for serverId=${server.id.value}: $errorType",
                                                cause = null,
                                                context = LogContext(
                                                    domain = LogDomain.Server,
                                                    extras = server.name.takeIf { it.isNotBlank() }?.let {
                                                        mapOf(LogContext.EXTRA_SERVER_NAME to it)
                                                    },
                                                ),
                                            )
                                        } finally {
                                            claim.startupCompletion?.complete(!cancelled)
                                        }
                                    }
                                }
                            }
                        }
                        coordinator.onAggregationBatchFinished()
                    }
                }
                is DomainResult.Failure -> Unit
            }
        }
    }
}
