package me.paxton.yanamix.feature.aggregatehistory

import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.aggregation.AggregateContentUseCase
import me.paxton.yanamix.data.aggregation.ServerResourceUpdate
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * 聚合历史页状态测试。
 *
 * P2d（ADR-0066 §2）后本页每台服务器持有一条长期订阅：分区状态由各自的 [Resource] 投影而来，
 * 后台刷新落库直接发出新值，不再经 `CachedContentRefreshed` 事件重读。手动刷新（ADR-0043）、
 * 分区自动/手动重试与「单台失败不牵连其它分区」的既有契约保持不变。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AggregateHistoryStateTest {
    private val serverA = ServerProfile(id = ServerId("server-a"), name = "Server A", baseUrl = "http://a")
    private val serverB = ServerProfile(id = ServerId("server-b"), name = "Server B", baseUrl = "http://b")

    // region P2d 响应式读边界

    @Test
    fun partitionWriteEmitsThroughTheSameSubscriptionWithoutAnyEvent() = runTest {
        // P2d 的核心：后台刷新落库后，该服务器的订阅自己发出新值。这取代了
        // 「广播粗粒度事件 → 页面回头以 CacheOnly 点查一次」那条通道。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveHistoryUseCase(listOf(serverA, serverB))
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        val before = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertEquals(listOf("Movie A"), before.partitions[0].items.map { it.title })

        useCase.emit(serverA, loaded(listOf(movie(serverA.id, "a2", "Refreshed A"))))
        scope.advanceUntilIdle()

        val after = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertEquals(listOf("Refreshed A"), after.partitions[0].items.map { it.title })
        assertEquals(listOf("Movie B"), after.partitions[1].items.map { it.title }, "只换发生变化的那个分区")
        assertFalse(after.isRefreshing, "数据层发射不是用户手势，不得点亮刷新指示")
        assertTrue(useCase.partitionPolicies.isEmpty(), "订阅自己发新值，不需要任何额外点查")
    }

    @Test
    fun oneServerFailureLeavesEveryOtherPartitionIntact() = runTest {
        // 既有契约（ADR-0042）：单台失败只降级该分区。迁移后不得退化。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveHistoryUseCase(listOf(serverA, serverB))
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()

        useCase.emit(
            serverB,
            Resource(
                value = null,
                origin = Resource.Origin.None,
                lastLoadedAt = null,
                isRevalidating = false,
                lastFailure = DomainError.Unauthorized("token expired"),
            ),
        )
        scope.advanceUntilIdle()

        val state = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertEquals(PartitionStatus.Success, state.partitions[0].status)
        assertEquals(listOf("Movie A"), state.partitions[0].items.map { it.title })
        assertIs<PartitionStatus.Degraded>(state.partitions[1].status)
    }

    @Test
    fun neverLoadedAndLoadedEmptyProduceDifferentPartitionStates() = runTest {
        // ADR-0066 决策 10：`value == null && lastLoadedAt == null` 是「还没读到」⇒ Loading；
        // 已加载的空列表是真实空态 ⇒ Success + 空提示。二者不得共用一个编码。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveHistoryUseCase(
            servers = listOf(serverA, serverB),
            initial = mapOf(
                serverA.id to neverLoaded(),
                serverB.id to loaded(emptyList()),
            ),
        )
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()

        val state = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertEquals(PartitionStatus.Loading, state.partitions[0].status, "从未加载过 ⇒ 仍在加载")
        assertEquals(PartitionStatus.Success, state.partitions[1].status, "加载过且为空 ⇒ 真实空态")
        assertTrue(state.partitions[1].items.isEmpty())
    }

    @Test
    fun backgroundRevalidationUpdatesContentWithoutSettingUserRefreshing() = runTest {
        // 反向红检验的目标（ADR-0066 §2）：数据层 Resource.isRevalidating 与 UI isRefreshing
        // 是两个轴。把前者直接写进后者，本例必须变红。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveHistoryUseCase(listOf(serverA, serverB))
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()

        useCase.emit(
            serverA,
            loaded(listOf(movie(serverA.id, "a1", "Movie A"))).copy(isRevalidating = true),
        )
        scope.advanceUntilIdle()

        val state = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertFalse(state.isRefreshing, "后台重新校验不是用户按下的刷新")
        assertEquals(listOf("Movie A"), state.partitions[0].items.map { it.title })
    }

    @Test
    fun contentWithFailedRevalidationKeepsItemsAndDoesNotRetryOnItsOwn() = runTest {
        // 这条锁住「重试触发条件不得比迁移前更宽」：本地有内容 + 后台重新校验失败，
        // 迁移前陈旧命中返回 Success、后台失败只记日志，一次网络重试都不发。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveHistoryUseCase(listOf(serverA, serverB))
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()

        useCase.emit(
            serverA,
            loaded(listOf(movie(serverA.id, "a1", "Movie A"))).copy(
                lastFailure = DomainError.ExternalFailure("background refresh failed"),
            ),
        )
        scope.advanceUntilIdle()

        val state = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertIs<PartitionStatus.Degraded>(state.partitions[0].status)
        assertEquals(listOf("Movie A"), state.partitions[0].items.map { it.title }, "内容保留 + 轻提示")
        assertTrue(useCase.partitionPolicies.isEmpty(), "陈旧内容上的后台失败不得触发自动重试")
    }

    // 「缓存刷新事件不再触发重读」这条断言随事件类型删除而移到数据层
    // （CachingMediaRepositoryTest 的两处「不得再广播任何事件」），那里才是原发射点。

    // endregion

    // region 手动刷新（ADR-0043）

    @Test
    fun forceRefreshShowsRefreshingWhileReloadingThenClearsOnSuccess() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveHistoryUseCase(listOf(serverA, serverB))
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertIs<AggregateHistoryUiState.Content>(holder.state.value)

        // 刷新后的订阅先给出「本地已有内容 + 正在重新校验」，此时刷新指示应当仍亮着：
        // 响应式路径的第一条发射来自缓存，不是网络答复。
        useCase.nextInitial = { server ->
            loaded(listOf(movie(server.id, "cached", "Cached ${server.name}"))).copy(isRevalidating = true)
        }
        holder.forceRefresh()
        scope.advanceUntilIdle()

        val mid = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertTrue(mid.isRefreshing, "还没拿到服务器答复，刷新指示不得提前熄灭")
        assertEquals<CachePolicy>(CachePolicy.ForceRefresh, useCase.continueWatchingPolicies.last())

        useCase.emit(serverA, loaded(listOf(movie(serverA.id, "a1", "Movie A"))))
        useCase.emit(serverB, loaded(listOf(movie(serverB.id, "b1", "Movie B"))))
        scope.advanceUntilIdle()

        val done = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertFalse(done.isRefreshing)
    }

    @Test
    fun forceRefreshFailureKeepsOldContentAndClearsRefreshing() = runTest {
        // ADR-0041 §4.5：重读失败保留旧分区结果、仅清 isRefreshing，不覆盖为 Error。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveHistoryUseCase(listOf(serverA, serverB))
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        val before = assertIs<AggregateHistoryUiState.Content>(holder.state.value)

        useCase.failServerList = true
        holder.forceRefresh()
        scope.advanceUntilIdle()

        val after = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertFalse(after.isRefreshing)
        assertEquals(before.partitions.size, after.partitions.size)
    }

    @Test
    fun forceRefreshFromErrorStateFallsBackToFullLoad() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveHistoryUseCase(listOf(serverA, serverB)).apply { failServerList = true }
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertIs<AggregateHistoryUiState.Error>(holder.state.value)

        useCase.failServerList = false
        holder.forceRefresh()
        scope.advanceUntilIdle()

        assertIs<AggregateHistoryUiState.Content>(holder.state.value)
    }

    @Test
    fun firstLoadReadsCacheFirstWhileEveryRefreshPathDemandsServerTruth() = runTest {
        // ADR-0054：首屏 cache-first；页级手动刷新与每分区刷新都必须要服务器真值，
        // 否则拿缓存冒充一次刷新成功。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveHistoryUseCase(listOf(serverA, serverB))
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertEquals(listOf<CachePolicy>(CachePolicy.Default), useCase.continueWatchingPolicies)

        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertEquals<CachePolicy>(CachePolicy.ForceRefresh, useCase.continueWatchingPolicies.last())

        holder.retryPartition(serverB)
        scope.advanceUntilIdle()
        assertEquals<Pair<ServerId, CachePolicy>>(
            serverB.id to CachePolicy.ForceRefresh,
            useCase.partitionPolicies.last(),
        )
    }

    @Test
    fun dirtyVisibilityRereadDemandsServerTruthSoTheFlagIsOnlyClearedByIt() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveHistoryUseCase(listOf(serverA, serverB))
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
    fun favoriteChangeDoesNotMarkTheHistoryPageDirty() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveHistoryUseCase(listOf(serverA, serverB))
        val bus = TestDataChangeBus()
        val holder = AggregateHistoryStateHolder(useCase, scope, bus)
        scope.advanceUntilIdle()
        val subscriptionsBefore = useCase.continueWatchingPolicies.size

        bus.emit(DataChangeEvent.FavoriteChanged(MediaRef(serverA.id, MediaId("a1")), favorite = true))
        scope.advanceUntilIdle()
        holder.onVisible()
        scope.advanceUntilIdle()

        assertEquals(subscriptionsBefore, useCase.continueWatchingPolicies.size)
    }

    // endregion

    // region 分区重试

    @Test
    fun externalFailureRetriesOnlyItsServerWhileOtherPartitionStaysAvailable() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveHistoryUseCase(
            servers = listOf(serverA, serverB),
            initial = mapOf(
                serverA.id to loaded(listOf(movie(serverA.id, "a1", "Movie A"))),
                serverB.id to networkFailure(),
            ),
        )
        val holder = AggregateHistoryStateHolder(useCase, scope, TestDataChangeBus())
        scope.runCurrent()

        val partial = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertEquals(PartitionStatus.Success, partial.partitions[0].status)
        assertEquals(PartitionStatus.Loading, partial.partitions[1].status)

        scope.advanceUntilIdle()

        val complete = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        assertEquals(listOf(PartitionStatus.Success, PartitionStatus.Success), complete.partitions.map { it.status })
        assertEquals(1, useCase.partitionCalls)
        assertEquals(listOf(serverB.id), useCase.partitionPolicies.map { it.first })
    }

    @Test
    fun retryExhaustionBecomesDegradedThenManualRetryTouchesOnlyTargetServer() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveHistoryUseCase(
            servers = listOf(serverA, serverB),
            initial = mapOf(
                serverA.id to loaded(listOf(movie(serverA.id, "a1", "Movie A"))),
                serverB.id to networkFailure(),
            ),
        ).apply { partitionSucceeds = false }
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
        assertEquals(listOf(serverB.id, serverB.id, serverB.id), useCase.partitionPolicies.map { it.first })
    }

    @Test
    fun cancellationResistantOldRetryCannotOverwriteNewerRetryResult() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = CancellationResistantHistoryUseCase(listOf(serverA, serverB))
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

    // endregion

    private fun loaded(items: List<MediaItem>): Resource<List<MediaItem>> = Resource(
        value = items,
        origin = Resource.Origin.Cache,
        lastLoadedAt = Instant.fromEpochMilliseconds(1_000),
        isRevalidating = false,
        lastFailure = null,
    )

    private fun neverLoaded(): Resource<List<MediaItem>> = Resource(
        value = null,
        origin = Resource.Origin.None,
        lastLoadedAt = null,
        isRevalidating = true,
        lastFailure = null,
    )

    private fun networkFailure(): Resource<List<MediaItem>> = Resource(
        value = null,
        origin = Resource.Origin.None,
        lastLoadedAt = null,
        isRevalidating = false,
        lastFailure = DomainError.NetworkFailure("offline"),
    )

    private fun movie(serverId: ServerId, id: String, title: String): MediaItem =
        MediaItem(
            ref = MediaRef(serverId, MediaId(id)),
            title = title,
            type = MediaType.Movie,
        )

    /**
     * 响应式聚合内容替身：每台服务器一条可推送的 [MutableStateFlow]，模拟「数据库变化 ⇒ 该服务器
     * 的订阅发出新值」。[emit] 相当于一次落库；[failServerList] 模拟取不到服务器清单的整体失败。
     */
    private open inner class ReactiveHistoryUseCase(
        private val servers: List<ServerProfile>,
        initial: Map<ServerId, Resource<List<MediaItem>>>? = null,
    ) : AggregateContentUseCase {
        val continueWatchingPolicies = mutableListOf<CachePolicy>()
        val partitionPolicies = mutableListOf<Pair<ServerId, CachePolicy>>()
        var partitionCalls = 0
        var partitionSucceeds = true
        var failServerList = false

        /** 下一次建立订阅时每台服务器的首发 Resource；null 表示沿用当前值。 */
        var nextInitial: ((ServerProfile) -> Resource<List<MediaItem>>)? = null

        private val states = servers.associate { server ->
            server.id to MutableStateFlow(
                initial?.get(server.id) ?: loaded(listOf(movie(server.id, "${server.id.value}-1", defaultTitle(server)))),
            )
        }

        fun emit(server: ServerProfile, resource: Resource<List<MediaItem>>) {
            states.getValue(server.id).value = resource
        }

        override fun observeContinueWatching(
            cachePolicy: CachePolicy,
        ): Flow<DomainResult<ServerResourceUpdate<MediaItem>>> = channelFlow {
            continueWatchingPolicies += cachePolicy
            if (failServerList) {
                send(DomainResult.Failure(DomainError.ExternalFailure("server list unavailable")))
                return@channelFlow
            }
            nextInitial?.let { seed ->
                nextInitial = null
                servers.forEach { server -> states.getValue(server.id).value = seed(server) }
            }
            send(DomainResult.Success(ServerResourceUpdate.Initialized(servers)))
            servers.forEach { server ->
                launch {
                    states.getValue(server.id).collect { resource ->
                        send(DomainResult.Success(ServerResourceUpdate.Updated(server, resource)))
                    }
                }
            }
        }

        override suspend fun continueWatchingPartition(
            server: ServerProfile,
            cachePolicy: CachePolicy,
        ): ServerPartition<MediaItem> {
            partitionCalls++
            partitionPolicies += server.id to cachePolicy
            return if (partitionSucceeds) {
                ServerPartition(
                    server = server,
                    items = listOf(movie(server.id, "${server.id.value}-1", defaultTitle(server))),
                    status = PartitionStatus.Success,
                )
            } else {
                ServerPartition(
                    server = server,
                    items = emptyList(),
                    status = PartitionStatus.Degraded(DomainError.NetworkFailure("still offline")),
                )
            }
        }

        private fun defaultTitle(server: ServerProfile): String =
            if (server.id == serverA.id) "Movie A" else "Movie B"

        override fun search(
            keyword: String,
            mediaTypes: Set<MediaType>,
            includePeople: Boolean,
        ): Flow<DomainResult<me.paxton.yanamix.data.aggregation.ServerPartitionUpdate<me.paxton.yanamix.domain.media.SearchResult>>> =
            flow {
                emit(
                    DomainResult.Success(
                        me.paxton.yanamix.data.aggregation.ServerPartitionUpdate.Initialized(
                            ServerPartitioned(emptyList()),
                        ),
                    ),
                )
            }

        override suspend fun searchPartition(
            server: ServerProfile,
            keyword: String,
            mediaTypes: Set<MediaType>,
            includePeople: Boolean,
        ): ServerPartition<me.paxton.yanamix.domain.media.SearchResult> = error("Not used")

        override suspend fun favoritesPartition(
            server: ServerProfile,
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): ServerPartition<me.paxton.yanamix.domain.media.SearchResult> = error("Not used")

    }

    /**
     * 第一次分区重试挂住不返回、被取消也不抛出（模拟 IO 不响应取消）：用于验证陈旧结果不得覆盖
     * 更新的重试结果（request-ownership.md §3）。
     */
    private inner class CancellationResistantHistoryUseCase(
        servers: List<ServerProfile>,
    ) : ReactiveHistoryUseCase(
        servers = servers,
        initial = servers.associate { server ->
            server.id to Resource(
                value = null,
                origin = Resource.Origin.None,
                lastLoadedAt = null,
                isRevalidating = server.id == ServerId("server-a"),
                lastFailure = if (server.id == ServerId("server-b")) {
                    DomainError.Validation("initial failure")
                } else {
                    null
                },
            )
        },
    ) {
        private var oldContinuation: Continuation<ServerPartition<MediaItem>>? = null

        override suspend fun continueWatchingPartition(
            server: ServerProfile,
            cachePolicy: CachePolicy,
        ): ServerPartition<MediaItem> {
            partitionCalls++
            partitionPolicies += server.id to cachePolicy
            if (partitionCalls == 1) {
                return suspendCoroutine { continuation -> oldContinuation = continuation }
            }
            return ServerPartition(
                server = server,
                items = listOf(movie(server.id, "${server.id.value}-1", "Newer")),
                status = PartitionStatus.Success,
            )
        }

        fun completeOldFailure() {
            val continuation = oldContinuation ?: return
            oldContinuation = null
            continuation.resume(
                ServerPartition(
                    server = serverB,
                    items = emptyList(),
                    status = PartitionStatus.Degraded(DomainError.Validation("stale failure")),
                ),
            )
        }
    }

    private class TestDataChangeBus : DataChangeBus {
        private val _events = MutableSharedFlow<DataChangeEvent>(extraBufferCapacity = 16)
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }
}
