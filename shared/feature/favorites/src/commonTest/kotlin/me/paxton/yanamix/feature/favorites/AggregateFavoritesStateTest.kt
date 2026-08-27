package me.paxton.yanamix.feature.favorites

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
 * 聚合收藏页手动刷新（forceRefresh，ADR-0043，页级 isRefreshing）单元测试。
 *
 * 与聚合历史一致的三条：
 * 1. 刷新进行中当前标签 Content 保留、页级 isRefreshing 置真、不闪整页 Loading，成功后清 isRefreshing。
 * 2. 重读失败保留旧分区结果、仅清 isRefreshing（ADR-0041 §4.5），不覆盖为 Error。
 * 3. 非 Content 态（Error）退化为整页 load，可从 Error 恢复到 Content。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AggregateFavoritesStateTest {
    private val serverA = ServerProfile(id = ServerId("server-a"), name = "Server A", baseUrl = "http://a")
    private val serverB = ServerProfile(id = ServerId("server-b"), name = "Server B", baseUrl = "http://b")

    @Test
    fun forceRefreshShowsPageRefreshingWhileReloadingThenClearsOnSuccess() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val holder = AggregateFavoritesStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
        val callsBefore = useCase.favoritesCount

        // 门闩挂住重读，观察刷新进行中：Content 保留、页级 isRefreshing 置真、不闪整页 Loading。
        val gate = CompletableDeferred<Unit>()
        useCase.gate = gate
        holder.forceRefresh()
        scope.advanceUntilIdle()
        holder.forceRefresh()
        scope.runCurrent()

        assertTrue(holder.state.value.isRefreshing)
        assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(callsBefore + 1, useCase.favoritesCount)

        gate.complete(Unit)
        scope.advanceUntilIdle()

        assertFalse(holder.state.value.isRefreshing)
        assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
    }

    @Test
    fun forceRefreshFailureKeepsOldContentAndClearsRefreshing() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val holder = AggregateFavoritesStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        val before = assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)

        // ADR-0041 §4.5：重读失败保留旧分区、仅清 isRefreshing，不覆盖为 Error、不伪造成功。
        useCase.failNext = true
        holder.forceRefresh()
        scope.advanceUntilIdle()

        assertFalse(holder.state.value.isRefreshing)
        val after = assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(before.partitions.size, after.partitions.size)
    }

    @Test
    fun degradedPartitionRetainsCachedItemsWhileExposingFailure() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val cached = partitioned()
        val useCase = DegradedAfterInitializedFavoritesUseCase(cached)
        val holder = AggregateFavoritesStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()

        val state = assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
        val degraded = state.partitions.first { it.server.id == serverB.id }
        assertIs<PartitionStatus.Degraded>(degraded.status)
        assertEquals(1, degraded.items.size)
    }

    @Test
    fun forceRefreshFromErrorStateFallsBackToFullLoad() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned(), failFirstLoad = true)
        val holder = AggregateFavoritesStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertIs<AggregateFavoritesTabState.Error>(holder.state.value.currentTabState)

        // 非 Content 态（Error）退化为整页 load，可从错误恢复到 Content。
        useCase.failNext = false
        holder.forceRefresh()
        scope.advanceUntilIdle()

        assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
    }

    @Test
    fun switchingTabsCancelsLateUpdatesFromThePreviousTab() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val moviePartition = ServerPartition(
            serverA,
            listOf(mediaResult(serverA.id, "movie", "Movie result")),
            PartitionStatus.Success,
        )
        val seriesPartition = ServerPartition(
            serverA,
            listOf(mediaResult(serverA.id, "series", "Series result")),
            PartitionStatus.Success,
        )
        val useCase = TabRaceAggregateContentUseCase(moviePartition, seriesPartition)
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

    @Test
    fun categoryPreferenceChangeReloadsOnlyAtVisibleBoundary() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val bus = TestDataChangeBus()
        val holder = AggregateFavoritesStateHolder(useCase, scope, bus)
        scope.advanceUntilIdle()
        val callsBefore = useCase.favoritesCount

        bus.emit(DataChangeEvent.LibraryCategoryPreferenceChanged(serverA.id))
        scope.advanceUntilIdle()
        assertEquals(callsBefore, useCase.favoritesCount)

        holder.onVisible()
        scope.advanceUntilIdle()
        assertEquals(callsBefore + 1, useCase.favoritesCount)
    }

    // region ADR-0054 收藏入缓存后的首屏 / 静默重读 / 刷新语义

    @Test
    fun firstLoadReadsCacheFirstWhileEveryRefreshPathDemandsServerTruth() = runTest {
        // ADR-0054：首屏 Default（cache-first，先画本地快照）；页级手动刷新与每分区刷新必须
        // ForceRefresh，否则媒体收藏成为缓存端点后会立刻回填同一份快照——用户点了刷新看不出变化，
        // 等于拿缓存冒充刷新成功（违反 ADR-0043）。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val holder = AggregateFavoritesStateHolder(useCase, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertEquals(
            listOf<CachePolicy>(CachePolicy.Default),
            useCase.favoritesPolicies,
            "首屏必须 cache-first",
        )

        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertEquals<CachePolicy>(CachePolicy.ForceRefresh, useCase.favoritesPolicies.last())

        holder.retryPartition(serverB)
        scope.advanceUntilIdle()
        assertEquals<Pair<ServerId, CachePolicy>>(serverB.id to CachePolicy.ForceRefresh, useCase.partitionPolicies.last())
    }

    @Test
    fun dirtyRereadDemandsServerTruthSoTheFlagIsOnlyClearedByIt() = runTest {
        // 脏位由收藏 / 已看 / 分类偏好变更置起，契约是「只有取得服务器真值才清」；拿缓存清脏就破了它。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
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
    fun cachedContentRefreshedSilentlyReplacesOnlyThatServersPartition() = runTest {
        // ADR-0054 Decision 3：后台刷新落库后广播 CachedContentRefreshed(Favorites)，本页收到即以
        // CacheOnly 静默重读**该服务器那一个分区**——主诉后半句「刷新完成后更新页面」。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val bus = TestDataChangeBus()
        val holder = AggregateFavoritesStateHolder(useCase, scope, bus)
        scope.advanceUntilIdle()

        useCase.cachedPartitionOverride = ServerPartition(
            server = serverA,
            items = listOf(mediaResult(serverA.id, "a2", "Refreshed A")),
            status = PartitionStatus.Success,
        )
        bus.emit(DataChangeEvent.CachedContentRefreshed(serverA.id, CachedContentKind.Favorites))
        scope.advanceUntilIdle()

        val after = assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
        assertFalse(holder.state.value.isRefreshing, "静默重读不得点亮刷新指示")
        assertEquals(listOf("Refreshed A"), after.partitions[0].items.map { it.titleOrEmpty() })
        assertEquals(listOf("Movie B"), after.partitions[1].items.map { it.titleOrEmpty() }, "只换事件所属服务器的分区")
        assertEquals(
            listOf<Pair<ServerId, CachePolicy>>(serverA.id to CachePolicy.CacheOnly),
            useCase.partitionPolicies,
            "静默重读必须零网络，且只碰那一个分区",
        )
    }

    @Test
    fun silentRereadThatMissesTheCacheKeepsTheOldPartition() = runTest {
        // ADR-0041 §4.5：静默重读失败（含 CacheOnly 未命中）不得把已显示的分区换成错误提示。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val bus = TestDataChangeBus()
        val holder = AggregateFavoritesStateHolder(useCase, scope, bus)
        scope.advanceUntilIdle()

        useCase.cacheOnlyMisses = true
        bus.emit(DataChangeEvent.CachedContentRefreshed(serverA.id, CachedContentKind.Favorites))
        scope.advanceUntilIdle()

        val after = assertIs<AggregateFavoritesTabState.Content>(holder.state.value.currentTabState)
        assertEquals(PartitionStatus.Success, after.partitions[0].status)
        assertEquals(listOf("Movie A"), after.partitions[0].items.map { it.titleOrEmpty() })
    }

    @Test
    fun actorsTabIgnoresMediaFavoritesEventsBecauseTheyAreADifferentCacheIdentity() = runTest {
        // ADR-0059：演员收藏现在也有缓存，但与媒体收藏是两个不同的缓存身份（不同键、不同表），
        // 故 Favorites 事件到达时演员页签仍不该重读——那会去读另一张表。
        // 本例取代旧的 actorsTabIgnoresCacheRefreshEventsBecauseItIsNotCached：行为相同、理由已变。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val bus = TestDataChangeBus()
        val holder = AggregateFavoritesStateHolder(useCase, scope, bus)
        scope.advanceUntilIdle()
        holder.selectTab(FavoritesTab.Actors)
        scope.advanceUntilIdle()

        bus.emit(DataChangeEvent.CachedContentRefreshed(serverA.id, CachedContentKind.Favorites))
        scope.advanceUntilIdle()

        assertTrue(useCase.partitionPolicies.isEmpty(), "演员页签不该响应媒体收藏的刷新事件")
    }

    @Test
    fun actorsTabSilentlyRereadsOnFavoritePeopleRefreshBecauseItIsNowCached() = runTest {
        // ADR-0059 §5：演员收藏入缓存后广播 CachedContentRefreshed(FavoritePeople)，
        // 聚合收藏页收到即以 CacheOnly 静默重读该服务器分区。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val bus = TestDataChangeBus()
        val holder = AggregateFavoritesStateHolder(useCase, scope, bus)
        scope.advanceUntilIdle()
        holder.selectTab(FavoritesTab.Actors)
        scope.advanceUntilIdle()

        bus.emit(DataChangeEvent.CachedContentRefreshed(serverA.id, CachedContentKind.FavoritePeople))
        scope.advanceUntilIdle()

        assertEquals<List<Pair<ServerId, CachePolicy>>>(
            listOf(serverA.id to CachePolicy.CacheOnly),
            useCase.partitionPolicies,
            "演员页签必须响应 FavoritePeople 事件，且静默重读必须零网络",
        )
    }

    // endregion

    private fun SearchResult.titleOrEmpty(): String = when (this) {
        is SearchResult.Media -> item.title
        is SearchResult.Person -> person.name
    }

    private fun partitioned(): ServerPartitioned<SearchResult> = ServerPartitioned(
        partitions = listOf(
            ServerPartition(
                server = serverA,
                items = listOf(mediaResult(serverA.id, "a1", "Movie A")),
                status = PartitionStatus.Success,
            ),
            ServerPartition(
                server = serverB,
                items = listOf(mediaResult(serverB.id, "b1", "Movie B")),
                status = PartitionStatus.Success,
            ),
        ),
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
     * 可门闩 / 可失败的聚合内容用例：用于 forceRefresh 手动刷新测试。
     * - [gate] 非空时 favorites 会挂起等待，暴露刷新进行中的中间态（isRefreshing==true）。
     * - [failNext] 为真时下一次 favorites 返回失败，验证「保留旧结果、仅清刷新态」（ADR-0041 §4.5）。
     * - [favoritesCount] 记录重读实际发生的次数。
     */
    private open class MutableAggregateContentUseCase(
        private val result: ServerPartitioned<SearchResult>,
        failFirstLoad: Boolean = false,
    ) : AggregateContentUseCase {
        var failNext: Boolean = failFirstLoad
        var gate: CompletableDeferred<Unit>? = null
        var favoritesCount: Int = 0

        // ADR-0054：三条路径的 CachePolicy 各不相同（首屏 Default / 手动刷新与脏读 ForceRefresh /
        // 静默重读 CacheOnly），全部记下来供断言。
        val favoritesPolicies = mutableListOf<CachePolicy>()
        val partitionPolicies = mutableListOf<Pair<ServerId, CachePolicy>>()

        /** 静默重读要读回的分区；null 表示按 [result] 原样返回。 */
        var cachedPartitionOverride: ServerPartition<SearchResult>? = null

        /** 为真时 CacheOnly 读返回 Degraded，模拟「本地没有这份快照」。 */
        var cacheOnlyMisses: Boolean = false

        override fun favorites(
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>> = flow {
            favoritesCount++
            favoritesPolicies += cachePolicy
            gate?.await()
            if (failNext) {
                emit(DomainResult.Failure(DomainError.ExternalFailure("refresh failed")))
            } else {
                emit(DomainResult.Success(ServerPartitionUpdate.Initialized(result)))
            }
        }

        override suspend fun favoritesPartition(
            server: ServerProfile,
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): ServerPartition<SearchResult> {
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

        override fun continueWatching(cachePolicy: CachePolicy): Flow<DomainResult<ServerPartitionUpdate<MediaItem>>> = flow {
            emit(DomainResult.Success(ServerPartitionUpdate.Initialized(ServerPartitioned(emptyList()))))
        }

        override suspend fun continueWatchingPartition(server: ServerProfile, cachePolicy: CachePolicy): ServerPartition<MediaItem> =
            error("Not used")
    }

    @Test
    fun cachedRefreshFiltersByServerUserAndAcceptsLegacyNullUserId() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = MutableAggregateContentUseCase(partitioned())
        val bus = TestDataChangeBus()
        val holder = AggregateFavoritesStateHolder(
            useCase,
            scope,
            bus,
            currentUserIdForServer = { serverId ->
                mapOf(serverA.id to UserId("user-a"), serverB.id to UserId("user-b"))[serverId]
            },
        )
        scope.advanceUntilIdle()

        bus.emit(DataChangeEvent.CachedContentRefreshed(serverA.id, CachedContentKind.Favorites, UserId("user-b")))
        scope.advanceUntilIdle()
        assertTrue(useCase.partitionPolicies.isEmpty(), "其他用户的收藏刷新事件不得触发分区重读")

        bus.emit(DataChangeEvent.CachedContentRefreshed(serverA.id, CachedContentKind.Favorites, UserId("user-a")))
        scope.advanceUntilIdle()
        assertEquals<List<Pair<ServerId, CachePolicy>>>(listOf(serverA.id to CachePolicy.CacheOnly), useCase.partitionPolicies)

        useCase.partitionPolicies.clear()
        bus.emit(DataChangeEvent.CachedContentRefreshed(serverB.id, CachedContentKind.Favorites))
        scope.advanceUntilIdle()
        assertEquals<List<Pair<ServerId, CachePolicy>>>(listOf(serverB.id to CachePolicy.CacheOnly), useCase.partitionPolicies)
        holder
    }

    private class DegradedAfterInitializedFavoritesUseCase(
        private val result: ServerPartitioned<SearchResult>,
    ) : MutableAggregateContentUseCase(result) {
        override fun favorites(
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>> = flow {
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

    private class TabRaceAggregateContentUseCase(
        private val moviePartition: ServerPartition<SearchResult>,
        private val seriesPartition: ServerPartition<SearchResult>,
    ) : AggregateContentUseCase {
        private val movieGate = CompletableDeferred<Unit>()

        fun completeMovies() {
            movieGate.complete(Unit)
        }

        override fun favorites(
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>> = flow {
            if (mediaTypes == FavoritesTab.Movies.mediaTypes) {
                emit(
                    DomainResult.Success(
                        ServerPartitionUpdate.Initialized(
                            ServerPartitioned(
                                listOf(moviePartition.copy(items = emptyList(), status = PartitionStatus.Loading)),
                            ),
                        ),
                    ),
                )
                movieGate.await()
                emit(DomainResult.Success(ServerPartitionUpdate.Updated(moviePartition)))
            } else {
                emit(
                    DomainResult.Success(
                        ServerPartitionUpdate.Initialized(ServerPartitioned(listOf(seriesPartition))),
                    ),
                )
            }
        }

        override suspend fun favoritesPartition(
            server: ServerProfile,
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): ServerPartition<SearchResult> =
            if (mediaTypes == FavoritesTab.Movies.mediaTypes) moviePartition else seriesPartition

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

        override fun continueWatching(cachePolicy: CachePolicy): Flow<DomainResult<ServerPartitionUpdate<MediaItem>>> = flow {
            emit(DomainResult.Success(ServerPartitionUpdate.Initialized(ServerPartitioned(emptyList()))))
        }

        override suspend fun continueWatchingPartition(server: ServerProfile, cachePolicy: CachePolicy): ServerPartition<MediaItem> =
            error("Not used")
    }

    /** 测试用数据变更总线：本套用例不发事件，仅满足 Holder 构造依赖。 */
    private class TestDataChangeBus : DataChangeBus {
        private val _events = MutableSharedFlow<DataChangeEvent>(extraBufferCapacity = 1)
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }
}
