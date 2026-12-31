package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.withPageScope

/**
 * 壳层会话恢复触发器：
 * 1. 活动服务器已登录时触发 [ServerRepository.currentUser]，让 RealServerRepository 执行
 *    restoreSession；成功写回后由 DataModule 的 onSessionUpdated 解除同步队列阻塞并启动
 *    MediaCacheMembership 同步（冷启动直接进入媒体库、不打开服务器管理页时依赖此入口）。
 * 2. 聚合模式开启时，为所有参与聚合且已登录的服务器逐一触发 [ServerRepository.currentUser]。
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
                        result.value
                            .filter { it.participatesInAggregation && it.loggedIn }
                            .forEach { server ->
                                serverRepo.currentUser(server.id)
                            }
                    }
                    is DomainResult.Failure -> Unit
                }
            }
        }
    }
}
