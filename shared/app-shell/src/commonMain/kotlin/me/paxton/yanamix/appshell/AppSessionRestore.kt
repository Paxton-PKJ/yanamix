package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.withPageScope

/**
 * 聚合模式启动/开启时并发恢复会话的默认上限。
 * 每台服务器恢复会话执行一次 `GET /System/Info`（见 RealServerRepository.currentUser），
 * 与仓储既有并发上限（如 MediaCacheMembership.DEFAULT_SERIES_HYDRATION_CONCURRENCY = 4）保持一致，
 * 在消除单台慢/离线服务器队头阻塞的同时限制冷启动并发扇出。
 */
internal const val DEFAULT_AGGREGATED_SESSION_RESTORE_CONCURRENCY: Int = 4

/**
 * 壳层会话恢复触发器：
 * 1. 活动服务器已登录时立即触发 [ServerRepository.currentUser]，让 RealServerRepository 执行
 *    restoreSession；成功写回后由 DataModule 的 onSessionUpdated 解除同步队列阻塞并启动
 *    MediaCacheMembership 同步（冷启动直接进入媒体库、不打开服务器管理页时依赖此入口）。
 * 2. 聚合模式开启时，为其余参与聚合且已登录的服务器（排除已登录的活动服务器以避免重复恢复）
 *    在 [supervisorScope] 内以有界 [Semaphore] 并发触发 [ServerRepository.currentUser]，
 *    并隔离单台服务器异常，防止慢/离线服务器阻塞或取消同批其它服务器。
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
) {
    val currentActiveServer by rememberUpdatedState(activeServer)

    LaunchedEffect(serverRepo, activeServer?.id, activeServer?.loggedIn) {
        withPageScope(LogEntry.PAGE_SCOPE_SESSION_RESTORE) {
            val server = activeServer
            if (server?.loggedIn == true) {
                serverRepo.currentUser(server.id)
            }
        }
    }

    LaunchedEffect(serverRepo, aggregationEnabled) {
        withPageScope(LogEntry.PAGE_SCOPE_SESSION_RESTORE) {
            if (aggregationEnabled) {
                when (val result = serverRepo.servers()) {
                    is DomainResult.Success -> {
                        val excludedActiveServerId = currentActiveServer?.takeIf { it.loggedIn }?.id
                        val serversToRestore = result.value
                            .filter {
                                it.participatesInAggregation &&
                                    it.loggedIn &&
                                    it.id != excludedActiveServerId
                            }
                        if (serversToRestore.isNotEmpty()) {
                            val semaphore = Semaphore(DEFAULT_AGGREGATED_SESSION_RESTORE_CONCURRENCY)
                            supervisorScope {
                                serversToRestore.forEach { server ->
                                    launch {
                                        semaphore.withPermit {
                                            try {
                                                serverRepo.currentUser(server.id)
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (_: Throwable) {
                                                // 单台服务器恢复异常仅影响自身，不取消同批其它聚合服务器。
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    is DomainResult.Failure -> Unit
                }
            }
        }
    }
}
