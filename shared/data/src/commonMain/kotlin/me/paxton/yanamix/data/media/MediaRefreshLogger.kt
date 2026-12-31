package me.paxton.yanamix.data.media

import me.paxton.yanamix.data.cache.CacheRead
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel

internal class MediaRefreshLogger(
    private val logger: AppLogger?,
    private val readSession: suspend (ServerId) -> DatasourceAuthSession?,
) {
    // 记一条缓存结果日志：level=Debug（缓存命中高频，避免刷屏 Info；与数据源业务日志同级）；
    // operation 与下游 datasource 的业务操作同名，使未命中回源时二者在同一操作节点内标题自洽；
    // 服务器名沿用会话记录写入 extras，与 EmbyDatasource.embyLogContext 一致，折叠态一并展示。
    internal suspend fun logCacheResult(
        operation: String,
        serverId: ServerId,
        cacheResult: String,
        forceRefresh: Boolean = false,
        // 非空表示这次「未命中」其实是「快照损坏、按未命中处理」。只进日志，不改控制流。
        corruptReason: String? = null,
    ) {
        val appLogger = logger ?: return
        val serverName = readSession(serverId)?.serverInfo?.serverName?.takeIf { it.isNotBlank() }
        val message = when (cacheResult) {
            LogContext.CACHE_RESULT_HIT_FRESH -> "$operation：命中缓存（数据新鲜，未发起网络请求）"
            LogContext.CACHE_RESULT_HIT_STALE -> "$operation：命中陈旧缓存（数据已过期，后台刷新中）"
            else -> when {
                forceRefresh -> "$operation：强制刷新，回源联网"
                corruptReason != null -> "$operation：缓存快照损坏，丢弃并回源联网（$corruptReason）"
                else -> "$operation：未命中缓存，回源联网"
            }
        }
        appLogger.log(
            LogLevel.Debug,
            tag = cacheLogTag,
            message = message,
            // domain 为 Library：本仓库缓存的全是媒体库内容读取（见 ADR-0048 词表）。发出方类名不再进
            // context，它已在 LogEntry.tag（cacheLogTag）里。日志查看器按 EXTRA_CACHE_RESULT 存在
            // 派生出「缓存」层标签，故此处无需另标层次。
            context = LogContext(
                domain = LogDomain.Library,
                operation = operation,
                extras = buildMap {
                    put(LogContext.EXTRA_CACHE_RESULT, cacheResult)
                    serverName?.let { put(LogContext.EXTRA_SERVER_NAME, it) }
                },
            ),
        )
    }

    internal fun logBackgroundRefreshResult(operation: String, result: DomainResult<*>) {
        when (result) {
            is DomainResult.Success -> logger?.log(
                LogLevel.Debug,
                tag = cacheLogTag,
                message = "后台刷新成功，缓存已更新: $operation",
                context = LogContext(
                    domain = LogDomain.Library,
                    operation = null,
                    extras = mapOf(
                        LogContext.EXTRA_REFRESH_STATUS to LogContext.REFRESH_STATUS_SUCCESS,
                    ),
                ),
            )
            is DomainResult.Failure -> logger?.log(
                LogLevel.Warning,
                tag = cacheLogTag,
                message = "后台刷新失败，继续使用陈旧数据: $operation, ${result.error}",
                context = LogContext(
                    domain = LogDomain.Library,
                    operation = null,
                    extras = mapOf(
                        LogContext.EXTRA_REFRESH_STATUS to LogContext.REFRESH_STATUS_FAILED,
                        LogContext.EXTRA_REFRESH_ERROR to result.error.toString(),
                    ),
                ),
            )
        }
    }

    /**
     * 记一条「后台刷新被取消」：发起方停止订阅（页面已离开）或作用域被取消，刷新没跑完就没了结果。
     *
     * **必须是非 suspend 函数**：调用点位于**已取消**的协程内，任何挂起点都会立刻再抛 CancellationException，
     * 日志根本写不出去。
     */
    internal fun logBackgroundRefreshCancelled(operation: String) {
        logger?.log(
            LogLevel.Debug,
            tag = cacheLogTag,
            message = "后台刷新已取消，陈旧数据保持不变: $operation",
            context = LogContext(
                domain = LogDomain.Library,
                // 与 success / failed 同形：operation 置 null，标题由同 trace 内的业务日志（陈旧命中那条）提供。
                operation = null,
                extras = mapOf(
                    LogContext.EXTRA_REFRESH_STATUS to LogContext.REFRESH_STATUS_CANCELLED,
                ),
            ),
        )
    }

    /**
     * 记一条「后台刷新被一个代码没预料到的异常终止」。
     *
     * **必须是非 suspend 函数**：同 [logBackgroundRefreshCancelled]，调用点在异常路径上。
     * 调用方**必须原样重抛**。
     */
    internal fun logBackgroundRefreshCrashed(operation: String, error: Throwable) {
        val reason = "${error::class.simpleName}: ${error.message}"
        logger?.log(
            LogLevel.Error,
            tag = cacheLogTag,
            // 文案经当前应用展示语言分支提供（同 membershipSyncMessage 的既有范式）：新增文案一律走这个
            // 唯一入口，为后续多语言解锁预留，不硬编码单一语言。
            message = when (AppLanguageSettings.lockedDisplayLanguage) {
                AppDisplayLanguage.SimplifiedChinese -> "后台刷新异常终止，继续使用陈旧数据: $operation, $reason"
                else -> "Background refresh aborted by an unexpected error; continuing with stale data: $operation, $reason"
            },
            cause = error,
            context = LogContext(
                domain = LogDomain.Library,
                // 与 success / failed / cancelled 同形：operation 置 null，标题由同 trace 内的业务日志提供。
                operation = null,
                extras = mapOf(
                    LogContext.EXTRA_REFRESH_STATUS to LogContext.REFRESH_STATUS_FAILED,
                    LogContext.EXTRA_REFRESH_ERROR to reason,
                ),
            ),
        )
    }

    /**
     * 记一条「回源成功、但把结果读回来时不是 [CacheRead.Hit]」。
     */
    internal fun logPostRefreshReadNotHit(operation: String, read: CacheRead<*>) {
        val reason = when (read) {
            is CacheRead.Corrupt -> read.reason
            CacheRead.Miss -> "Cache read returned Miss right after a committed refresh."
            is CacheRead.Hit -> return
        }
        logger?.log(
            LogLevel.Warning,
            tag = cacheLogTag,
            message = "$operation：回源成功但读回缓存不可用，页面将没有可显示的数据（$reason）",
            context = LogContext(
                domain = LogDomain.Library,
                operation = operation,
                extras = mapOf(LogContext.EXTRA_CACHE_RESULT to LogContext.CACHE_RESULT_MISS),
            ),
        )
    }
}
