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
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.repository.DataChangeBus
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
    private class MutableAggregateContentUseCase(
        private val result: ServerPartitioned<SearchResult>,
        failFirstLoad: Boolean = false,
    ) : AggregateContentUseCase {
        var failNext: Boolean = failFirstLoad
        var gate: CompletableDeferred<Unit>? = null
        var favoritesCount: Int = 0

        override fun favorites(
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
        ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>> = flow {
            favoritesCount++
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
        ): ServerPartition<SearchResult> = result.partitions.first { it.server.id == server.id }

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

        override fun continueWatching(): Flow<DomainResult<ServerPartitionUpdate<MediaItem>>> = flow {
            emit(DomainResult.Success(ServerPartitionUpdate.Initialized(ServerPartitioned(emptyList()))))
        }

        override suspend fun continueWatchingPartition(server: ServerProfile): ServerPartition<MediaItem> =
            error("Not used")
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

        override fun continueWatching(): Flow<DomainResult<ServerPartitionUpdate<MediaItem>>> = flow {
            emit(DomainResult.Success(ServerPartitionUpdate.Initialized(ServerPartitioned(emptyList()))))
        }

        override suspend fun continueWatchingPartition(server: ServerProfile): ServerPartition<MediaItem> =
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
