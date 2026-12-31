package me.paxton.yanamix.data.cache

import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import me.paxton.yanamix.data.media.CacheInFlightCoordinator
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

/** Owns SQLDelight cache-table lifecycle without touching account, token, server, or settings data. */
class SqlCacheLifecycle(
    internal val sqlCache: YanamixCache,
    /**
     * 清理事务所在的调度器。三个清理入口的调用方都是界面侧（切换图片清晰度的 `LaunchedEffect`、
     * 服务器管理页的删除、设置页的清缓存），而 `invalidate` 会在一个事务里删掉十几张表——
     * 那是必须离开界面线程的阻塞 SQL。见 ADR-0051 v1.2。
     *
     * 默认值为 [EmptyCoroutineContext]：与「本参数不存在」等价，既有测试零行为变化。
     * 生产值 `Dispatchers.IO` 由 `DataModule` 显式传入，并由 `DataModuleTest` 钉住。
     */
    private val storageContext: CoroutineContext = EmptyCoroutineContext,
    private val inFlightCoordinator: CacheInFlightCoordinator? = null,
) {
    /**
     * Serializes all SQLite cache table writes and lifecycle table clears on the shared [sqlCache]
     * driver. Lock order is strictly acyclic: `sidebarStorageMutex -> registryMutex -> state.mutex
     * -> writeMutex`.
     */
    internal val writeMutex = Mutex()

    @Volatile
    internal var membershipGeneration: Any = Any()
        private set

    internal val mutationMutex: Mutex get() = writeMutex
    internal var onBeforeWriterAcquireMutationLock: (suspend () -> Unit)? = null
    /**
     * 失效代际与成员投影就绪集合（ADR-0069 §4.7）合存在同一个 [MutableStateFlow] 内：
     *
     * - [observeReadGeneration] 与 [observeMembershipReady] 各自经 `map + distinctUntilChanged`
     *   投影独立字段，因此发布就绪**不会**触发 `observeReadGeneration` 重发（不打断 `flatMapLatest`
     *   或在飞 refresh，严格维持 ADR-0069 §4.7 约束）。
     * - [publishMembershipReady] 与 [invalidate] 经同一次 `lifecycleState.update` CAS 按同一作用域
     *   [WriteEpoch] 原子协调：消除「先判 epoch、再无条件加入 ready」之间的 TOCTOU 窗口。
     */
    private val lifecycleState = MutableStateFlow(LifecycleState())

    internal fun observeReadGeneration(scope: CacheScope): Flow<ReadGeneration> =
        lifecycleState.map { it.invalidations.forScope(scope) }.distinctUntilChanged()

    internal fun currentReadGeneration(scope: CacheScope): ReadGeneration =
        lifecycleState.value.invalidations.forScope(scope)

    internal fun isCurrentReadGeneration(scope: CacheScope, generation: ReadGeneration): Boolean =
        !generation.isClearing && lifecycleState.value.invalidations.forScope(scope) == generation

    internal fun currentWriteEpoch(scope: CacheScope): WriteEpoch =
        WriteEpoch(lifecycleState.value.invalidations.forScope(scope))

    internal fun isCurrentWriteEpoch(scope: CacheScope, epoch: WriteEpoch): Boolean =
        !epoch.isClearing && lifecycleState.value.invalidations.forScope(scope) == epoch.generation

    /** ADR-0069 §4.7：该 scope 的成员投影是否已就绪，供已存活的列表订阅重选 SQL 上游。 */
    internal fun observeMembershipReady(scope: CacheScope): Flow<Boolean> =
        lifecycleState.map { scope in it.membershipReadyScopes }.distinctUntilChanged()

    /**
     * ADR-0069 §4.7：发布该 scope 的投影就绪。
     *
     * **必须在投影可用性备忘录（`CachingMediaRepository.markMembershipProjectionInitialized`）
     * 写入成功之后才调用。早发一格就绪即缺陷原样复现**：订阅收到信号去重选读源时，
     * `isMembershipProjectionInitialized` 仍读到旧备忘录 ⇒ 又选回 legacy 分支，
     * 而此后再没有第二个信号会到来 ⇒ 该订阅永久绑死 legacy。该顺序由测试锁死，不只靠本注释。
     */
    internal fun publishMembershipReady(scope: CacheScope): Boolean =
        publishMembershipReady(scope, currentWriteEpoch(scope))

    /**
     * 按写代际 [epoch] 原子发布 [scope] 的成员投影就绪位：仅当该作用域当前既未处于清除中、
     * 且未经过新的覆盖清除时才加入集合，与 [invalidate] 在同一 [lifecycleState] CAS 上线性化。
     */
    internal fun publishMembershipReady(scope: CacheScope, epoch: WriteEpoch): Boolean {
        var published = false
        lifecycleState.update { state ->
            if (!epoch.isClearing && state.invalidations.forScope(scope) == epoch.generation) {
                published = true
                state.copy(membershipReadyScopes = state.membershipReadyScopes + scope)
            } else {
                published = false
                state
            }
        }
        return published
    }

    internal data class ReadGeneration(
        val all: Any?,
        val server: Any?,
        val user: Any?,
        val isClearing: Boolean,
    )

    internal data class WriteEpoch(
        internal val generation: ReadGeneration,
    ) {
        val isClearing: Boolean get() = generation.isClearing
    }

    private data class LifecycleState(
        val invalidations: Invalidations = Invalidations(),
        val membershipReadyScopes: Set<CacheScope> = emptySet(),
    )
    private data class Invalidations(
        val active: Map<Any, Target> = emptyMap(),
        val completed: Map<Target, Any> = emptyMap(),
    ) {
        fun forScope(scope: CacheScope): ReadGeneration {
            val targets = setOf(Target.All, Target.Server(scope.serverId), Target.User(scope.serverId, scope.userId))
            return ReadGeneration(
                all = completed[Target.All],
                server = completed[Target.Server(scope.serverId)],
                user = completed[Target.User(scope.serverId, scope.userId)],
                isClearing = active.values.any { it in targets },
            )
        }
    }

    /**
     * 三个公开清理入口**一律挂起**：没有同步版本可绕开 [storageContext]。
     * 进入 [storageContext] 后在 [NonCancellable] 下完成在途失效与写锁内删表事务，确保已开始的清理
     * 不会半途残留未关闭的 active 标记；调用方若在进入 [storageContext] 前取消则完全不执行。
     */
    suspend fun invalidateServer(serverId: ServerId) =
        withContext(storageContext) { invalidate(Target.Server(serverId)) }

    suspend fun invalidateUser(serverId: ServerId, userId: UserId) =
        withContext(storageContext) { invalidate(Target.User(serverId, userId)) }

    suspend fun clearAll() = withContext(storageContext) { invalidate(Target.All) }

    private suspend fun invalidate(target: Target) = withContext(NonCancellable) {
        // Fence both existing memos and loads concurrent with deletion. A failed transaction also
        // discards the memo; the next storage-bound read obtains the unchanged persistent state.
        membershipGeneration = Any()
        val clearing = Any()
        // Remember each target, not just the last event: StateFlow may conflate consecutive clears
        // of different scopes. Active tokens also keep overlapping clears paused until both finish
        // and immediately reject in-flight writers checking isCurrentWriteEpoch.
        lifecycleState.update { state ->
            state.copy(
                invalidations = state.invalidations.copy(active = state.invalidations.active + (clearing to target)),
            )
        }
        var finalized = false
        try {
            // Invalidate coordinator BEFORE acquiring writeMutex to preserve acyclic lock order
            // (registryMutex -> state.mutex -> writeMutex).
            when (target) {
                is Target.Server -> inFlightCoordinator?.invalidateServer(target.serverId.value)
                is Target.User -> inFlightCoordinator?.invalidateUser(target.serverId.value, target.userId.value)
                Target.All -> inFlightCoordinator?.invalidateAll()
            }
            writeMutex.withLock {
                try {
                    sqlCache.transaction {
                        when (target) {
                            is Target.Server -> clearServerTables(target.serverId)
                            is Target.User -> clearUserTables(target.serverId, target.userId)
                            Target.All -> clearAllTables()
                        }
                    }
                } finally {
                    finalized = true
                    membershipGeneration = Any()
                    // ADR-0069 §4.7：就绪位的移除与「清除完成」必须是同一次状态转换。清除真的删掉了水位行
                    // （clearServerTables / clearUserTables / clearAllTables 都删 CachedMediaSyncWatermark），
                    // 所以清除后该 scope 确实不再就绪——移除不是回退真相而是恢复真相。若不移除，会留下
                    // 「信号说 ready、而 derivedLastLoadedAt 返回 null ⇒ 恒 CacheRead.Miss」的空列表冒充成功。
                    // 只移除被本次 target 覆盖的 scope，其它已就绪 scope 不受影响。
                    lifecycleState.update { state ->
                        state.copy(
                            invalidations = state.invalidations.copy(
                                active = state.invalidations.active - clearing,
                                completed = state.invalidations.completed + (target to clearing),
                            ),
                            membershipReadyScopes = state.membershipReadyScopes.filterNot { target.covers(it) }.toSet(),
                        )
                    }
                }
            }
        } finally {
            if (!finalized) {
                membershipGeneration = Any()
                lifecycleState.update { state ->
                    state.copy(
                        invalidations = state.invalidations.copy(
                            active = state.invalidations.active - clearing,
                            completed = state.invalidations.completed + (target to clearing),
                        ),
                    )
                }
            }
        }
    }

    private sealed interface Target {
        data class Server(val serverId: ServerId) : Target
        data class User(val serverId: ServerId, val userId: UserId) : Target
        data object All : Target
    }

    private fun Target.covers(scope: CacheScope): Boolean = when (this) {
        is Target.Server -> serverId == scope.serverId
        is Target.User -> serverId == scope.serverId && userId == scope.userId
        Target.All -> true
    }

    private fun clearServerTables(serverId: ServerId) {
        sqlCache.cachedLibraryQueries.deleteByServer(serverId.value)
        sqlCache.cachedGenreQueries.deleteByServer(serverId.value)
        sqlCache.cachedMediaItemQueries.deleteByServer(serverId.value)
        sqlCache.cachedMediaItemContributionQueries.deleteByServer(serverId.value)
        sqlCache.cachedMediaUserStateQueries.deleteByServer(serverId.value)
        sqlCache.cachedMediaImageQueries.deleteByServer(serverId.value)
        sqlCache.cachedQueryResultQueries.deleteByServer(serverId.value)
        sqlCache.cacheMetadataQueries.deleteByServer(serverId.value)
        sqlCache.itemLibraryAttributionQueries.deleteByServer(serverId.value)
        // 详情快照（ADR-0056）。**必须在此清**：它不被任何查询快照引用，故不参与 ADR-0045 §3 的
        // reference-safe cleanup；漏掉这一行，退出服务器后 payload 里的观看进度 / 收藏态会留在磁盘上。
        sqlCache.cachedMediaDetailQueries.deleteByServer(serverId.value)
        sqlCache.cachedMediaDetailRefQueries.deleteByServer(serverId.value)
        // 播放信息文件固有部分（ADR-0057）。同为「不被查询快照引用」的表，必须在此显式清。
        sqlCache.cachedPlaybackTracksQueries.deleteByServer(serverId.value)
        // 人物详情与人物列表快照（ADR-0059）。同类：人物列表的成员在 blob 里、不进
        // CachedQueryResult，故两张表都不参与引用清理，漏了就是退出服务器后人物简介 /
        // 头像 URL 留在磁盘上。
        sqlCache.cachedPersonDetailQueries.deleteByServer(serverId.value)
        sqlCache.cachedPersonDetailRefQueries.deleteByServer(serverId.value)
        sqlCache.cachedPersonListQueries.deleteByServer(serverId.value)
        sqlCache.cachedMediaLibraryMembershipQueries.deleteByServer(serverId.value)
        sqlCache.cachedMediaSyncWatermarkQueries.deleteByServer(serverId.value)
        sqlCache.cachedMediaItemContributionQueries.deleteUnreferencedCommits()
    }

    private fun clearUserTables(serverId: ServerId, userId: UserId) {
        sqlCache.cachedLibraryQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.cachedGenreQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.cachedMediaItemQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.cachedMediaItemContributionQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.cachedMediaUserStateQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.cachedMediaImageQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.cachedQueryResultQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.cacheMetadataQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.itemLibraryAttributionQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.cachedMediaDetailQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.cachedMediaDetailRefQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.cachedPlaybackTracksQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.cachedPersonDetailQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.cachedPersonDetailRefQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.cachedPersonListQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.cachedMediaLibraryMembershipQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.cachedMediaSyncWatermarkQueries.deleteByUser(serverId.value, userId.value)
        sqlCache.cachedMediaItemContributionQueries.deleteUnreferencedCommits()
    }

    private fun clearAllTables() {
        sqlCache.cachedLibraryQueries.deleteAll()
        sqlCache.cachedGenreQueries.deleteAll()
        sqlCache.cachedMediaItemQueries.deleteAll()
        sqlCache.cachedMediaItemContributionQueries.deleteAll()
        sqlCache.cachedMediaUserStateQueries.deleteAll()
        sqlCache.cachedMediaImageQueries.deleteAll()
        sqlCache.cachedQueryResultQueries.deleteAll()
        sqlCache.cacheMetadataQueries.deleteAll()
        sqlCache.itemLibraryAttributionQueries.deleteAll()
        // 详情快照（ADR-0056）。同 invalidateServer：不参与引用清理，必须在此显式清空。
        sqlCache.cachedMediaDetailQueries.deleteAll()
        sqlCache.cachedMediaDetailRefQueries.deleteAll()
        sqlCache.cachedPlaybackTracksQueries.deleteAll()
        // 人物详情与人物列表快照（ADR-0059）。同上。
        sqlCache.cachedPersonDetailQueries.deleteAll()
        sqlCache.cachedPersonDetailRefQueries.deleteAll()
        sqlCache.cachedPersonListQueries.deleteAll()
        sqlCache.cachedMediaLibraryMembershipQueries.deleteAll()
        sqlCache.cachedMediaSyncWatermarkQueries.deleteAll()
        sqlCache.cachedMediaItemContributionQueries.deleteAllCommits()
    }
}
