package me.paxton.yanamix.data.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.mapStorageErrors
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.CachedContentKind

internal fun DatasourceAuthSession.fingerprint(): SessionFingerprint = SessionFingerprint(
    sessionId = sessionId,
    userId = user.id.value,
    accessToken = accessToken,
    serverUrl = serverUrl,
    authState = authState,
)

internal data class SessionSnapshot(
    val session: DatasourceAuthSession,
    val scope: CacheScope,
    val fingerprint: SessionFingerprint,
)

internal data class SessionFingerprint(
    val sessionId: String?,
    val userId: String,
    val accessToken: String?,
    val serverUrl: String,
    val authState: DatasourceAuthState,
)

internal data class CacheRefreshContext(
    val snapshot: SessionSnapshot,
    val cacheKey: String,
    val commitIfCurrent: CacheCommitIfCurrent,
    val kind: CachedContentKind,
    val intent: CacheRefreshIntent,
    val writeEpoch: SqlCacheLifecycle.WriteEpoch,
    /**
     * 本次 `execute` 调用的参与记录（CT.1b，ADR-0075）。由调用点**显式**从 produce 闭包传入，
     * 不是一个仓库级「当前记录」字段——同一次提交可能来自四条不同的 produce 路径，靠共享字段
     * 推断归属必然串线。
     *
     * 为空有两种情形（CT.1b.1）：① 该 produce 不属于任何被覆盖的参与；② 本次调用的某个观测步骤
     * 自身失败，整条观测已被放弃（此时 `commitRefresh` 不再写 c1/c2，也就不会有半截记录被发出去）。
     */
    val participationTiming: CacheParticipationTiming? = null,
)

internal data class CachedGenreSnapshotRow(
    val lastLoadedAtEpochMs: Long,
    val genreId: String?,
    val genreName: String?,
    val imageUrl: String?,
    val imageFullSizeUrl: String?,
    val imageKind: String?,
)

internal sealed interface CacheWriteOutcome {
    data class Committed(val committedAtEpochMs: Long) : CacheWriteOutcome
    data object Rejected : CacheWriteOutcome
    data object Failed : CacheWriteOutcome
}

internal enum class DerivedListKind {
    Favorites,
    WatchHistory,
}

/**
 * 每个对外方法的唯一出入口：既做存储错误映射，也把整段工作搬到 [storageDispatcher]。
 * 两件事合并在这里是因为它恰好是本类所有方法的单一收口点；`CancellationException` 仍先重抛
 * （`.trellis/spec/backend/network-retry-cache-governance.md` §3），`withContext` 不改变这一语义。
 */
internal suspend fun <T> withStorageErrorMapping(storageContext: CoroutineContext, block: suspend () -> DomainResult<T>): DomainResult<T> =
    withContext(storageContext) {
        mapStorageErrors({ error ->
            DomainResult.Failure(DomainError.StorageFailure("Media repository storage failure.", error.message))
        }) { block() }
    }

internal fun <T> unauthorized(serverId: ServerId): DomainResult<T> =
    DomainResult.Failure(DomainError.Unauthorized("No active Emby session for server: ${serverId.value}"))

// 缓存结果日志的 tag / component（component 固定此值，与 EmbyDatasource/EmbyPlaybackReporter 同范式）。
internal const val cacheLogTag = "CachingMediaRepository"

// 条目级摘要读的操作名（ADR-0053）。与列表端点的操作名并列出现在日志查看器里，
// 使「详情页首屏用的是本地缓存」这件事可直接读出来。
internal const val cachedSummaryOperation = "读取条目摘要缓存"

// 条目级完整详情读的操作名（ADR-0056）。与摘要读分开命名，使日志能区分「垫了摘要」
// 与「整份详情都来自本地」——两者的首屏完整度差着季 / 集 / 演职人员几栏。
internal const val cachedDetailOperation = "读取条目详情缓存"

// 人物级完整详情读的操作名（ADR-0059）。与条目侧分开命名，理由相同：
// 日志要能区分这次首屏垫的是条目还是人物。
internal const val cachedPersonDetailOperation = "读取人物详情缓存"

internal const val membershipSyncOperation = "同步媒体库成员关系"
