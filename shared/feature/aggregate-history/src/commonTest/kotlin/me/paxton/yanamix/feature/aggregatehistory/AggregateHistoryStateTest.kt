package me.paxton.yanamix.feature.aggregatehistory

import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.aggregation.AggregateContentUseCase
import me.paxton.yanamix.data.aggregation.ServerPartitionUpdate
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.CachedContentKind
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * 聚合历史页手动刷新（forceRefresh，ADR-0043）单元测试。
 *
 * 与 Details / 聚合搜索模式一致的三条：
 * 1. 刷新进行中 Content 保留、isRefreshing 置真、不闪 Loading，成功后清 isRefreshing。
 * 2. 重读失败保留旧分区结果、仅清 isRefreshing（ADR-0041 §4.5），不覆盖为 Error。
 * 3. 非 Content 态（Error）退化为整页 load，可从 Error 恢复到 Content。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AggregateHistoryStateTest {
    private val serverA = ServerProfile(id = ServerId("server-a"), name = "Server A", baseUrl = "http://a")
    private val serverB = ServerProfile(id = ServerId("server-b"), name = "Server B", baseUrl = "http://b")

    @Test
    fun forceRefreshShowsRefreshingWhileReloadingThenClearsOnSuccess() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        val callsBefore = useCase.continueWatchingCount

        // 门闩挂住重读，观察刷新进行中：Content 保留、isRefreshing 置真、不闪 Loading。
        val gate = CompletableDeferred<Unit>()
        useCase.gate = gate
        holder.forceRefresh()
        scope.advanceUntilIdle()
        holder.forceRefresh()
        scope.runCurrent()

        val mid = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertTrue(mid.isRefreshing)
        assertEquals(callsBefore + 1, useCase.continueWatchingCount)

        gate.complete(Unit)
        scope.advanceUntilIdle()

        val done = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertFalse(done.isRefreshing)
    }

    @Test
    fun forceRefreshFailureKeepsOldContentAndClearsRefreshing() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        val before = assertIs<AggregateHistoryUiState.Content>(holder.state.value)

        // ADR-0041 §4.5：重读失败保留旧分区结果、仅清 isRefreshing，不覆盖为 Error、不伪造成功。
        useCase.failNext = true
        holder.forceRefresh()
        scope.advanceUntilIdle()

        val after = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertFalse(after.isRefreshing)
        assertEquals(before.partitions.size, after.partitions.size)
    }

    @Test
    fun degradedPartitionRetainsCachedItemsWhileExposingFailure() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val cached = partitioned()
        val useCase = DegradedAfterInitializedHistoryUseCase(cached)
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()

        val state = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        val degraded = state.partitions.first { it.server.id == serverB.id }
        assertIs<PartitionStatus.Degraded>(degraded.status)
        assertEquals(1, degraded.items.size)
    }

    @Test
    fun forceRefreshFromErrorStateFallsBackToFullLoad() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned(), failFirstLoad = true)
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertIs<AggregateHistoryUiState.Error>(holder.state.value)

        // 非 Content 态（Error）退化为整页 load，可从错误恢复到 Content。
        useCase.failNext = false
        holder.forceRefresh()
        scope.advanceUntilIdle()

        assertIs<AggregateHistoryUiState.Content>(holder.state.value)
    }

    @Test
    fun externalFailureRetriesOnlyItsServerWhileOtherPartitionStaysAvailable() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = RetryingHistoryUseCase(partitioned())
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.runCurrent()

        val partial = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertEquals(PartitionStatus.Success, partial.partitions[0].status)
        assertEquals(PartitionStatus.Loading, partial.partitions[1].status)
        assertEquals(0, useCase.partitionCalls)

        scope.advanceUntilIdle()

        val complete = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertEquals(listOf(PartitionStatus.Success, PartitionStatus.Success), complete.partitions.map { it.status })
        assertEquals(1, useCase.partitionCalls)
    }

    @Test
    fun retryExhaustionBecomesDegradedThenManualRetryTouchesOnlyTargetServer() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = RetryingHistoryUseCase(partitioned()).apply { partitionSucceeds = false }
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()

        val exhausted = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertEquals(PartitionStatus.Success, exhausted.partitions[0].status)
        assertIs<PartitionStatus.Degraded>(exhausted.partitions[1].status)
        assertEquals(2, useCase.partitionCalls)

        useCase.partitionSucceeds = true
        holder.retryPartition(serverB)
        scope.advanceUntilIdle()

        val recovered = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertEquals(PartitionStatus.Success, recovered.partitions[0].status)
        assertEquals(PartitionStatus.Success, recovered.partitions[1].status)
        assertEquals(3, useCase.partitionCalls)
        assertEquals(listOf(serverB.id, serverB.id, serverB.id), useCase.requestedServerIds)
    }

    @Test
    fun cancellationResistantOldRetryCannotOverwriteNewerRetryResult() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = CancellationResistantHistoryUseCase(partitioned())
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.runCurrent()

        holder.retryPartition(serverB)
        scope.runCurrent()
        holder.retryPartition(serverB)
        scope.runCurrent()

        val newer = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertEquals(PartitionStatus.Success, newer.partitions[1].status)

        useCase.completeOldFailure()
        scope.advanceUntilIdle()

        val afterOldCompletion = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertEquals(PartitionStatus.Success, afterOldCompletion.partitions[1].status)
        assertEquals(2, useCase.partitionCalls)
    }

    // region ADR-0054 继续观看已是缓存端点后的首屏 / 静默重读 / 刷新语义

    @Test
    fun firstLoadReadsCacheFirstWhileEveryRefreshPathDemandsServerTruth() = runTest {
        // ADR-0054：继续观看自 ADR-0052 起是缓存端点，但当时没有把 CachePolicy 透传到聚合链路，
        // 于是本页的页级手动刷新与每分区刷新都会立刻拿回同一份本地快照——用户点了刷新看不出任何变化，
        // 等于拿缓存冒充刷新成功（违反 ADR-0043）。本例把三条路径的策略钉住。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertEquals(
            listOf<CachePolicy>(CachePolicy.Default),
            useCase.continueWatchingPolicies,
            "首屏必须 cache-first，否则又要等一次网络往返",
        )

        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertEquals<CachePolicy>(CachePolicy.ForceRefresh, useCase.continueWatchingPolicies.last())

        holder.retryPartition(serverB)
        scope.advanceUntilIdle()
        assertEquals<Pair<ServerId, CachePolicy>>(serverB.id to CachePolicy.ForceRefresh, useCase.partitionPolicies.last())
    }

    @Test
    fun dirtyVisibilityRereadDemandsServerTruthSoTheFlagIsOnlyClearedByIt() = runTest {
        // 脏位由「已看 / 播放进度变更」置起，其契约是「只有成功取得服务器真值才清」。
        // 若这里走 Default 就会拿本地快照清脏，那条契约就破了。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val bus = TestDataChangeBus()
        val holder = AggregateHistoryStateHolder(useCase, scope, bus)
        scope.advanceUntilIdle()

        bus.emit(DataChangeEvent.WatchedChanged(MediaRef(serverA.id, MediaId("a1")), watched = true))
        scope.advanceUntilIdle()
        holder.onVisible()
        scope.advanceUntilIdle()

        assertEquals<CachePolicy>(CachePolicy.ForceRefresh, useCase.continueWatchingPolicies.last())
    }

    @Test
    fun cachedContentRefreshedSilentlyReplacesOnlyThatServersPartition() = runTest {
        // ADR-0054 Decision 3：后台刷新落库后广播 CachedContentRefreshed(WatchHistory)，本页收到即以
        // CacheOnly 静默重读**该服务器那一个分区**。这是主诉后半句「刷新完成后更新页面」——
        // 在它接上之前，本页那个分支是 `Unit`，注释还写着「观看历史是实时端点」。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val bus = TestDataChangeBus()
        val holder = AggregateHistoryStateHolder(useCase, scope, bus)
        scope.advanceUntilIdle()
        val before = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertEquals(listOf("Movie A"), before.partitions[0].items.map { it.title })

        useCase.cachedPartitionOverride = ServerPartition(
            server = serverA,
            items = listOf(movie(serverA.id, "a2", "Refreshed A")),
            status = PartitionStatus.Success,
        )
        bus.emit(DataChangeEvent.CachedContentRefreshed(serverA.id, CachedContentKind.WatchHistory))
        scope.advanceUntilIdle()

        val after = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertFalse(after.isRefreshing, "静默重读不得点亮刷新指示")
        assertEquals(listOf("Refreshed A"), after.partitions[0].items.map { it.title })
        assertEquals(listOf("Movie B"), after.partitions[1].items.map { it.title }, "只换事件所属服务器的分区")
        assertEquals(
            listOf<Pair<ServerId, CachePolicy>>(serverA.id to CachePolicy.CacheOnly),
            useCase.partitionPolicies,
            "静默重读必须零网络，且只碰那一个分区",
        )
    }

    @Test
    fun silentRereadThatMissesTheCacheKeepsTheOldPartitionInsteadOfDegradingIt() = runTest {
        // ADR-0041 §4.5：静默重读失败（含 CacheOnly 未命中）不得把已显示的分区换成错误提示——
        // 那不是用户发起的操作，用户没做任何事却看到一行红字。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val bus = TestDataChangeBus()
        val holder = AggregateHistoryStateHolder(useCase, scope, bus)
        scope.advanceUntilIdle()

        useCase.cacheOnlyMisses = true
        bus.emit(DataChangeEvent.CachedContentRefreshed(serverA.id, CachedContentKind.WatchHistory))
        scope.advanceUntilIdle()

        val after = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertEquals(PartitionStatus.Success, after.partitions[0].status)
        assertEquals(listOf("Movie A"), after.partitions[0].items.map { it.title })
    }

    @Test
    fun favoritesRefreshEventDoesNotTouchTheHistoryPage() = runTest {
        // kind 判定必须精确：收藏那一类（ADR-0054 新增）与继续观看无关。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val bus = TestDataChangeBus()
        AggregateHistoryStateHolder(useCase, scope, bus)
        scope.advanceUntilIdle()

        bus.emit(DataChangeEvent.CachedContentRefreshed(serverA.id, CachedContentKind.Favorites))
        scope.advanceUntilIdle()

        assertTrue(useCase.partitionPolicies.isEmpty())
    }

    // endregion

    private fun partitioned(): ServerPartitioned<MediaItem> = ServerPartitioned(        partitions = listOf(
            ServerPartition(
                server = serverA,
                items = listOf(movie(serverA.id, "a1", "Movie A")),
                status = PartitionStatus.Success,
            ),
            ServerPartition(
                server = serverB,
                items = listOf(movie(serverB.id, "b1", "Movie B")),
                status = PartitionStatus.Success,
            ),
        ),
    )

    private fun movie(serverId: ServerId, id: String, title: String): MediaItem =
        MediaItem(
            ref = MediaRef(serverId, MediaId(id)),
            title = title,
            type = MediaType.Movie,
        )

    /**
     * 可门闩 / 可失败的聚合内容用例：用于 forceRefresh 手动刷新测试。
     * - [gate] 非空时 continueWatching 会挂起等待，暴露刷新进行中的中间态（isRefreshing==true）。
     * - [failNext] 为真时下一次 continueWatching 返回失败，验证「保留旧结果、仅清刷新态」（ADR-0041 §4.5）。
     * - [continueWatchingCount] 记录重读实际发生的次数。
     */
    private open class MutableAggregateContentUseCase(
        private val result: ServerPartitioned<MediaItem>,
        failFirstLoad: Boolean = false,
    ) : AggregateContentUseCase {
        var failNext: Boolean = failFirstLoad
        var gate: CompletableDeferred<Unit>? = null
        var continueWatchingCount: Int = 0

        // ADR-0054：三条路径的 CachePolicy 各不相同（首屏 Default / 手动刷新与脏读 ForceRefresh /
        // 静默重读 CacheOnly），全部记下来供断言。
        val continueWatchingPolicies = mutableListOf<CachePolicy>()
        val partitionPolicies = mutableListOf<Pair<ServerId, CachePolicy>>()

        /** 静默重读要读回的分区；null 表示按 [result] 原样返回。 */
        var cachedPartitionOverride: ServerPartition<MediaItem>? = null

        /** 为真时 CacheOnly 读返回 Degraded，模拟「本地没有这份快照」。 */
        var cacheOnlyMisses: Boolean = false

        override fun continueWatching(cachePolicy: CachePolicy): Flow<DomainResult<ServerPartitionUpdate<MediaItem>>> = flow {
            continueWatchingCount++
            continueWatchingPolicies += cachePolicy
            gate?.await()
            if (failNext) {
                emit(DomainResult.Failure(DomainError.ExternalFailure("refresh failed")))
            } else {
                emit(DomainResult.Success(ServerPartitionUpdate.Initialized(result)))
            }
        }

        override suspend fun continueWatchingPartition(server: ServerProfile, cachePolicy: CachePolicy): ServerPartition<MediaItem> {
            partitionPolicies += server.id to cachePolicy
            if (cachePolicy == CachePolicy.CacheOnly) {
                if (cacheOnlyMisses) {
                    return ServerPartition(
                        server = server,
                        items = emptyList(),
                        status = PartitionStatus.Degraded(DomainError.NotFound("Not found")),
                    )
                }
                cachedPartitionOverride?.let { override -> return override }
            }
            return result.partitions.first { it.server.id == server.id }
        }

        override fun search(
            keyword: String,
            mediaTypes: Set<MediaType>,
            includePeople: Boolean,
        ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>> = flow {
            emit(DomainResult.Success(ServerPartitionUpdate.Initialized(ServerPartitioned(emptyList()))))
        }

        override suspend fun searchPartition(
            server: ServerProfile,
            keyword: String,
            mediaTypes: Set<MediaType>,
            includePeople: Boolean,
        ): ServerPartition<SearchResult> = error("Not used")

        override fun favorites(
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>> = flow {
            emit(DomainResult.Success(ServerPartitionUpdate.Initialized(ServerPartitioned(emptyList()))))
        }

        override suspend fun favoritesPartition(
            server: ServerProfile,
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): ServerPartition<SearchResult> = error("Not used")
    }

    @Test
    fun cachedRefreshFiltersByServerUserAndAcceptsLegacyNullUserId() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val bus = TestDataChangeBus()
        AggregateHistoryStateHolder(
            useCase,
            scope,
            bus,
            currentUserIdForServer = { serverId ->
                mapOf(serverA.id to UserId("user-a"), serverB.id to UserId("user-b"))[serverId]
            },
        )
        scope.advanceUntilIdle()

        bus.emit(DataChangeEvent.CachedContentRefreshed(serverA.id, CachedContentKind.WatchHistory, UserId("user-b")))
        scope.advanceUntilIdle()
        assertTrue(useCase.partitionPolicies.isEmpty(), "其他用户的观看历史刷新事件不得触发分区重读")

        bus.emit(DataChangeEvent.CachedContentRefreshed(serverA.id, CachedContentKind.WatchHistory, UserId("user-a")))
        scope.advanceUntilIdle()
        assertEquals<List<Pair<ServerId, CachePolicy>>>(listOf(serverA.id to CachePolicy.CacheOnly), useCase.partitionPolicies)

        useCase.partitionPolicies.clear()
        bus.emit(DataChangeEvent.CachedContentRefreshed(serverB.id, CachedContentKind.WatchHistory))
        scope.advanceUntilIdle()
        assertEquals<List<Pair<ServerId, CachePolicy>>>(listOf(serverB.id to CachePolicy.CacheOnly), useCase.partitionPolicies)
    }

    private class DegradedAfterInitializedHistoryUseCase(
        private val result: ServerPartitioned<MediaItem>,
    ) : MutableAggregateContentUseCase(result) {
        override fun continueWatching(cachePolicy: CachePolicy): Flow<DomainResult<ServerPartitionUpdate<MediaItem>>> = flow {
            emit(DomainResult.Success(ServerPartitionUpdate.Initialized(result)))
            emit(
                DomainResult.Success(
                    ServerPartitionUpdate.Updated(
                        result.partitions.last().copy(
                            items = emptyList(),
                            status = PartitionStatus.Degraded(DomainError.NotFound("offline")),
                        ),
                    ),
                ),
            )
        }
    }

    private class RetryingHistoryUseCase(
        private val result: ServerPartitioned<MediaItem>,
    ) : AggregateContentUseCase {
        var partitionCalls = 0
        var partitionSucceeds = true
        val requestedServerIds = mutableListOf<ServerId>()

        override fun continueWatching(cachePolicy: CachePolicy): Flow<DomainResult<ServerPartitionUpdate<MediaItem>>> = flow {
            emit(
                DomainResult.Success(
                    ServerPartitionUpdate.Initialized(
                        ServerPartitioned(
                            result.partitions.map { it.copy(items = emptyList(), status = PartitionStatus.Loading) },
                        ),
                    ),
                ),
            )
            emit(DomainResult.Success(ServerPartitionUpdate.Updated(result.partitions[0])))
            emit(
                DomainResult.Success(
                    ServerPartitionUpdate.Updated(
                        result.partitions[1].copy(
                            items = emptyList(),
                            status = PartitionStatus.Degraded(DomainError.ExternalFailure("offline")),
                        ),
                    ),
                ),
            )
        }

        override suspend fun continueWatchingPartition(server: ServerProfile, cachePolicy: CachePolicy): ServerPartition<MediaItem> {
            partitionCalls++
            requestedServerIds += server.id
            val partition = result.partitions.first { it.server.id == server.id }
            return if (partitionSucceeds) {
                partition
            } else {
                partition.copy(
                    items = emptyList(),
                    status = PartitionStatus.Degraded(DomainError.ExternalFailure("still offline")),
                )
            }
        }

        override fun search(
            keyword: String,
            mediaTypes: Set<MediaType>,
            includePeople: Boolean,
        ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>> = flow {
            emit(DomainResult.Success(ServerPartitionUpdate.Initialized(ServerPartitioned(emptyList()))))
        }

        override suspend fun searchPartition(
            server: ServerProfile,
            keyword: String,
            mediaTypes: Set<MediaType>,
            includePeople: Boolean,
        ): ServerPartition<SearchResult> = error("Not used")

        override fun favorites(
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>> = flow {
            emit(DomainResult.Success(ServerPartitionUpdate.Initialized(ServerPartitioned(emptyList()))))
        }

        override suspend fun favoritesPartition(
            server: ServerProfile,
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): ServerPartition<SearchResult> = error("Not used")
    }

    private class CancellationResistantHistoryUseCase(
        private val result: ServerPartitioned<MediaItem>,
    ) : AggregateContentUseCase {
        var partitionCalls = 0
        private var oldContinuation: Continuation<ServerPartition<MediaItem>>? = null

        override fun continueWatching(cachePolicy: CachePolicy): Flow<DomainResult<ServerPartitionUpdate<MediaItem>>> = flow {
            emit(
                DomainResult.Success(
                    ServerPartitionUpdate.Initialized(
                        ServerPartitioned(
                            listOf(
                                result.partitions[0],
                                result.partitions[1].copy(
                                    items = emptyList(),
                                    status = PartitionStatus.Degraded(DomainError.Validation("initial failure")),
                                ),
                            ),
                        ),
                    ),
                ),
            )
        }

        override suspend fun continueWatchingPartition(server: ServerProfile, cachePolicy: CachePolicy): ServerPartition<MediaItem> {
            partitionCalls++
            if (partitionCalls == 1) {
                return suspendCoroutine { continuation -> oldContinuation = continuation }
            }
            return result.partitions.first { it.server.id == server.id }
        }

        fun completeOldFailure() {
            oldContinuation?.resume(
                result.partitions[1].copy(
                    items = emptyList(),
                    status = PartitionStatus.Degraded(DomainError.Validation("stale failure")),
                ),
            )
        }

        override fun search(
            keyword: String,
            mediaTypes: Set<MediaType>,
            includePeople: Boolean,
        ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>> = flow {
            emit(DomainResult.Success(ServerPartitionUpdate.Initialized(ServerPartitioned(emptyList()))))
        }

        override suspend fun searchPartition(
            server: ServerProfile,
            keyword: String,
            mediaTypes: Set<MediaType>,
            includePeople: Boolean,
        ): ServerPartition<SearchResult> = error("Not used")

        override fun favorites(
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>> = flow {
            emit(DomainResult.Success(ServerPartitionUpdate.Initialized(ServerPartitioned(emptyList()))))
        }

        override suspend fun favoritesPartition(
            server: ServerProfile,
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): ServerPartition<SearchResult> = error("Not used")
    }

    /** 测试用数据变更总线：本套用例不发事件，仅满足 Holder 构造依赖。 */
    private class TestDataChangeBus : DataChangeBus {
        // extraBufferCapacity 必须 > 0：replay=0 且无额外缓冲时 `tryEmit` 会在订阅者尚未就绪时
        // **静默返回 false 丢掉事件**，任何依赖投递的用例都会假绿（与 LibraryStateHolderTest 同一处修正）。
        private val _events = MutableSharedFlow<DataChangeEvent>(extraBufferCapacity = 1)
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }
}
