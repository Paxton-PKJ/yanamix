package me.paxton.yanamix.feature.favorites

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import me.paxton.yanamix.data.aggregation.ServerPartitionUpdate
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
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * 聚合收藏页状态测试。
 *
 * P2d（ADR-0066 §2）后当前标签下每台服务器持有一条长期订阅：分区状态由各自的 [Resource] 投影而来，
 * 后台刷新落库直接发出新值，不再经 `CachedContentRefreshed` 事件重读。页级手动刷新（ADR-0043）、
 * 标签切换归属与「单台失败不牵连其它分区」的既有契约保持不变。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AggregateFavoritesStateTest {
    private val serverA = ServerProfile(id = ServerId("server-a"), name = "Server A", baseUrl = "http://a")
    private val serverB = ServerProfile(id = ServerId("server-b"), name = "Server B", baseUrl = "http://b")

    // region P2d 响应式读边界

    @Test
    fun partitionWriteEmitsThroughTheSameSubscriptionWithoutAnyEvent() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveFavoritesUseCase(listOf(serverA, serverB))
        val holder = AggregateFavoritesStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        val before = assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(listOf("Movie A"), before.partitions[0].items.map { it.titleOrEmpty() })

        useCase.emit(serverA, loaded(listOf(mediaResult(serverA.id, "a2", "Refreshed A"))))
        scope.advanceUntilIdle()

        val after = assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(listOf("Refreshed A"), after.partitions[0].items.map { it.titleOrEmpty() })
        assertEquals(listOf("Movie B"), after.partitions[1].items.map { it.titleOrEmpty() }, "只换发生变化的那个分区")
        assertFalse(holder.state.value.isRefreshing, "数据层发射不是用户手势")
        assertTrue(useCase.partitionPolicies.isEmpty(), "订阅自己发新值，不需要任何额外点查")
    }

    @Test
    fun oneServerFailureLeavesEveryOtherPartitionIntact() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveFavoritesUseCase(listOf(serverA, serverB))
        val holder = AggregateFavoritesStateHolder(useCase, scope, TestDataChangeBus())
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

        val state = assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(PartitionStatus.Success, state.partitions[0].status)
        assertEquals(listOf("Movie A"), state.partitions[0].items.map { it.titleOrEmpty() })
        assertIs<PartitionStatus.Degraded>(state.partitions[1].status)
    }

    @Test
    fun neverLoadedAndLoadedEmptyProduceDifferentPartitionStates() = runTest {
        // ADR-0066 决策 10：从未加载 ⇒ 仍在加载；加载过且为空 ⇒ 真实空态。不得共用一个编码。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveFavoritesUseCase(
            servers = listOf(serverA, serverB),
            initial = mapOf(
                serverA.id to neverLoaded(),
                serverB.id to loaded(emptyList()),
            ),
        )
        val holder = AggregateFavoritesStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()

        val state = assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(PartitionStatus.Loading, state.partitions[0].status, "从未加载过 ⇒ 仍在加载")
        assertEquals(PartitionStatus.Success, state.partitions[1].status, "加载过且为空 ⇒ 真实空态")
        assertTrue(state.partitions[1].items.isEmpty())
    }

    @Test
    fun backgroundRevalidationUpdatesContentWithoutSettingUserRefreshing() = runTest {
        // 反向红检验目标（ADR-0066 §2）：Resource.isRevalidating 与 UI isRefreshing 是两个轴。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveFavoritesUseCase(listOf(serverA, serverB))
        val holder = AggregateFavoritesStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()

        useCase.emit(
            serverA,
            loaded(listOf(mediaResult(serverA.id, "a1", "Movie A"))).copy(isRevalidating = true),
        )
        scope.advanceUntilIdle()

        assertFalse(holder.state.value.isRefreshing, "后台重新校验不是用户按下的刷新")
        val state = assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(listOf("Movie A"), state.partitions[0].items.map { it.titleOrEmpty() })
    }

    @Test
    fun contentWithFailedRevalidationKeepsItemsAndDoesNotRetryOnItsOwn() = runTest {
        // 锁住「重试触发条件不得比迁移前更宽」：陈旧内容 + 后台校验失败，迁移前一次网络重试都不发。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveFavoritesUseCase(listOf(serverA, serverB))
        val holder = AggregateFavoritesStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()

        useCase.emit(
            serverA,
            loaded(listOf(mediaResult(serverA.id, "a1", "Movie A"))).copy(
                lastFailure = DomainError.ExternalFailure("background refresh failed"),
            ),
        )
        scope.advanceUntilIdle()

        val state = assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
        assertIs<PartitionStatus.Degraded>(state.partitions[0].status)
        assertEquals(listOf("Movie A"), state.partitions[0].items.map { it.titleOrEmpty() }, "内容保留 + 轻提示")
        assertTrue(useCase.partitionPolicies.isEmpty(), "陈旧内容上的后台失败不得触发自动重试")
    }

    // 「缓存刷新事件不再触发重读」这条断言随事件类型删除而移到数据层
    // （CachingMediaRepositoryTest 的两处「不得再广播任何事件」），那里才是原发射点。

    @Test
    fun actorsTabSubscribesWithItsOwnCacheIdentity() = runTest {
        // 演员收藏与媒体收藏是两个不同的缓存身份（不同键、不同表，ADR-0059）。订阅按当前标签的查询
        // 建立，因此身份区分自然落在 favoritePeople 参数上，不再需要 feature 层比对事件 kind。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveFavoritesUseCase(listOf(serverA, serverB))
        val holder = AggregateFavoritesStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertEquals(listOf(false), useCase.favoritePeopleFlags)

        holder.selectTab(FavoritesTab.Actors)
        scope.advanceUntilIdle()

        assertEquals(listOf(false, true), useCase.favoritePeopleFlags)
    }

    // endregion

    // region 手动刷新（ADR-0043）

    @Test
    fun forceRefreshShowsPageRefreshingWhileReloadingThenClearsOnSuccess() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveFavoritesUseCase(listOf(serverA, serverB))
        val holder = AggregateFavoritesStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)

        // 刷新后的订阅先给出「本地已有内容 + 正在重新校验」：响应式路径的第一条发射来自缓存，
        // 不是网络答复，此时刷新指示不得提前熄灭。
        useCase.nextInitial = { server ->
            loaded(listOf(mediaResult(server.id, "cached", "Cached ${server.name}"))).copy(isRevalidating = true)
        }
        holder.forceRefresh()
        scope.advanceUntilIdle()

        assertTrue(holder.state.value.isRefreshing)
        assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals<CachePolicy>(CachePolicy.ForceRefresh, useCase.favoritesPolicies.last())

        useCase.emit(serverA, loaded(listOf(mediaResult(serverA.id, "a1", "Movie A"))))
        useCase.emit(serverB, loaded(listOf(mediaResult(serverB.id, "b1", "Movie B"))))
        scope.advanceUntilIdle()

        assertFalse(holder.state.value.isRefreshing)
        assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
    }

    @Test
    fun forceRefreshFailureKeepsOldContentAndClearsRefreshing() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveFavoritesUseCase(listOf(serverA, serverB))
        val holder = AggregateFavoritesStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        val before = assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)

        // ADR-0041 §4.5：重读失败保留旧分区、仅清 isRefreshing，不覆盖为 Error、不伪造成功。
        useCase.failServerList = true
        holder.forceRefresh()
        scope.advanceUntilIdle()

        assertFalse(holder.state.value.isRefreshing)
        val after = assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(before.partitions.size, after.partitions.size)
    }

    @Test
    fun forceRefreshFromErrorStateFallsBackToFullLoad() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveFavoritesUseCase(listOf(serverA, serverB)).apply { failServerList = true }
        val holder = AggregateFavoritesStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertIs<AggregateFavoritesTabState.Error>(holder.state.value.currentTabState)

        useCase.failServerList = false
        holder.forceRefresh()
        scope.advanceUntilIdle()

        assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
    }

    @Test
    fun firstLoadReadsCacheFirstWhileEveryRefreshPathDemandsServerTruth() = runTest {
        // ADR-0054：首屏 cache-first；页级手动刷新与每分区刷新必须 ForceRefresh，
        // 否则收藏成为缓存端点后会立刻回填同一份快照，等于拿缓存冒充刷新成功。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveFavoritesUseCase(listOf(serverA, serverB))
        val holder = AggregateFavoritesStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertEquals(listOf<CachePolicy>(CachePolicy.Default), useCase.favoritesPolicies)

        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertEquals<CachePolicy>(CachePolicy.ForceRefresh, useCase.favoritesPolicies.last())

        holder.retryPartition(serverB)
        scope.advanceUntilIdle()
        assertEquals<Pair<ServerId, CachePolicy>>(
            serverB.id to CachePolicy.ForceRefresh,
            useCase.partitionPolicies.last(),
        )
    }

    @Test
    fun dirtyRereadDemandsServerTruthSoTheFlagIsOnlyClearedByIt() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveFavoritesUseCase(listOf(serverA, serverB))
        val bus = TestDataChangeBus()
        val holder = AggregateFavoritesStateHolder(useCase, scope, bus)
        scope.advanceUntilIdle()

        bus.emit(DataChangeEvent.LibraryCategoryPreferenceChanged(serverA.id))
        scope.advanceUntilIdle()
        holder.onVisible()
        scope.advanceUntilIdle()

        assertEquals<CachePolicy>(CachePolicy.ForceRefresh, useCase.favoritesPolicies.last())
    }

    @Test
    fun categoryPreferenceChangeReloadsOnlyAtVisibleBoundary() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = ReactiveFavoritesUseCase(listOf(serverA, serverB))
        val bus = TestDataChangeBus()
        val holder = AggregateFavoritesStateHolder(useCase, scope, bus)
        scope.advanceUntilIdle()
        val callsBefore = useCase.favoritesPolicies.size

        bus.emit(DataChangeEvent.LibraryCategoryPreferenceChanged(serverA.id))
        scope.advanceUntilIdle()
        assertEquals(callsBefore, useCase.favoritesPolicies.size)

        holder.onVisible()
        scope.advanceUntilIdle()
        assertEquals(callsBefore + 1, useCase.favoritesPolicies.size)
    }

    // endregion

    @Test
    fun switchingTabsCancelsLateUpdatesFromThePreviousTab() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = TabRaceFavoritesUseCase(serverA)
        val holder = AggregateFavoritesStateHolder(useCase, scope, TestDataChangeBus())
        scope.runCurrent()

        holder.selectTab(FavoritesTab.Series)
        scope.runCurrent()
        useCase.completeMovies()
        scope.advanceUntilIdle()

        assertEquals(FavoritesTab.Series, holder.state.value.selectedTab)
        val current = assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(
            "Series result",
            (current.partitions.single().items.single() as SearchResult.Media).item.title,
        )
    }

    private fun SearchResult.titleOrEmpty(): String = when (this) {
        is SearchResult.Media -> item.title
        is SearchResult.Person -> person.name
    }

    private fun loaded(items: List<SearchResult>): Resource<List<SearchResult>> = Resource(
        value = items,
        origin = Resource.Origin.Cache,
        lastLoadedAt = Instant.fromEpochMilliseconds(1_000),
        isRevalidating = false,
        lastFailure = null,
    )

    private fun neverLoaded(): Resource<List<SearchResult>> = Resource(
        value = null,
        origin = Resource.Origin.None,
        lastLoadedAt = null,
        isRevalidating = true,
        lastFailure = null,
    )

    private fun mediaResult(serverId: ServerId, id: String, title: String): SearchResult =
        SearchResult.Media(
            MediaItem(
                ref = MediaRef(serverId, MediaId(id)),
                title = title,
                type = MediaType.Movie,
            ),
        )

    /**
     * 响应式聚合收藏替身：每台服务器一条可推送的 [MutableStateFlow]，模拟「数据库变化 ⇒ 该服务器
     * 的订阅发出新值」。[emit] 相当于一次落库；[failServerList] 模拟取不到服务器清单的整体失败。
     */
    private open inner class ReactiveFavoritesUseCase(
        private val servers: List<ServerProfile>,
        initial: Map<ServerId, Resource<List<SearchResult>>>? = null,
    ) : AggregateContentUseCase {
        val favoritesPolicies = mutableListOf<CachePolicy>()
        val favoritePeopleFlags = mutableListOf<Boolean>()
        val partitionPolicies = mutableListOf<Pair<ServerId, CachePolicy>>()
        var failServerList = false

        /** 下一次建立订阅时每台服务器的首发 Resource；null 表示沿用当前值。 */
        var nextInitial: ((ServerProfile) -> Resource<List<SearchResult>>)? = null

        private val states = servers.associate { server ->
            server.id to MutableStateFlow(
                initial?.get(server.id)
                    ?: loaded(listOf(mediaResult(server.id, "${server.id.value}-1", defaultTitle(server)))),
            )
        }

        fun emit(server: ServerProfile, resource: Resource<List<SearchResult>>) {
            states.getValue(server.id).value = resource
        }

        override fun observeFavorites(
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): Flow<DomainResult<ServerResourceUpdate<SearchResult>>> = channelFlow {
            favoritesPolicies += cachePolicy
            favoritePeopleFlags += favoritePeople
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

        override suspend fun favoritesPartition(
            server: ServerProfile,
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): ServerPartition<SearchResult> {
            partitionPolicies += server.id to cachePolicy
            return ServerPartition(
                server = server,
                items = listOf(mediaResult(server.id, "${server.id.value}-1", defaultTitle(server))),
                status = PartitionStatus.Success,
            )
        }

        private fun defaultTitle(server: ServerProfile): String =
            if (server.id == serverA.id) "Movie A" else "Movie B"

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

        override suspend fun continueWatchingPartition(
            server: ServerProfile,
            cachePolicy: CachePolicy,
        ): ServerPartition<MediaItem> = error("Not used")
    }

    /**
     * 电影标签的订阅被门闩挂住，切到剧集标签后再放行：验证陈旧标签的迟到发射不得覆盖当前标签
     * （request-ownership.md §3）。
     */
    private inner class TabRaceFavoritesUseCase(
        private val server: ServerProfile,
    ) : AggregateContentUseCase {
        private val movieGate = CompletableDeferred<Unit>()

        fun completeMovies() {
            movieGate.complete(Unit)
        }

        override fun observeFavorites(
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): Flow<DomainResult<ServerResourceUpdate<SearchResult>>> = flow {
            emit(DomainResult.Success(ServerResourceUpdate.Initialized(listOf(server))))
            if (mediaTypes == FavoritesTab.Movies.mediaTypes) {
                movieGate.await()
                emit(
                    DomainResult.Success(
                        ServerResourceUpdate.Updated(
                            server,
                            loaded(listOf(mediaResult(server.id, "movie", "Movie result"))),
                        ),
                    ),
                )
            } else {
                emit(
                    DomainResult.Success(
                        ServerResourceUpdate.Updated(
                            server,
                            loaded(listOf(mediaResult(server.id, "series", "Series result"))),
                        ),
                    ),
                )
            }
        }

        override suspend fun favoritesPartition(
            server: ServerProfile,
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): ServerPartition<SearchResult> = error("Not used")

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

        override suspend fun continueWatchingPartition(
            server: ServerProfile,
            cachePolicy: CachePolicy,
        ): ServerPartition<MediaItem> = error("Not used")
    }

    private class TestDataChangeBus : DataChangeBus {
        private val _events = MutableSharedFlow<DataChangeEvent>(extraBufferCapacity = 16)
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }
}
