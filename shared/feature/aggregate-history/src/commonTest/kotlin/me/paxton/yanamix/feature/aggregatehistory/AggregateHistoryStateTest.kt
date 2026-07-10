package me.paxton.yanamix.feature.aggregatehistory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.aggregation.AggregateContentUseCase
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

    private fun partitioned(): ServerPartitioned<MediaItem> = ServerPartitioned(
        partitions = listOf(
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
    private class MutableAggregateContentUseCase(
        private val result: ServerPartitioned<MediaItem>,
        failFirstLoad: Boolean = false,
    ) : AggregateContentUseCase {
        var failNext: Boolean = failFirstLoad
        var gate: CompletableDeferred<Unit>? = null
        var continueWatchingCount: Int = 0

        override suspend fun continueWatching(): DomainResult<ServerPartitioned<MediaItem>> {
            continueWatchingCount++
            gate?.await()
            return if (failNext) {
                DomainResult.Failure(DomainError.ExternalFailure("refresh failed"))
            } else {
                DomainResult.Success(result)
            }
        }

        override suspend fun search(
            keyword: String,
            mediaTypes: Set<MediaType>,
            includePeople: Boolean,
        ): DomainResult<ServerPartitioned<SearchResult>> = DomainResult.Success(ServerPartitioned(emptyList()))

        override suspend fun favorites(
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
        ): DomainResult<ServerPartitioned<SearchResult>> = DomainResult.Success(ServerPartitioned(emptyList()))
    }

    /** 测试用数据变更总线：本套用例不发事件，仅满足 Holder 构造依赖。 */
    private class TestDataChangeBus : DataChangeBus {
        private val _events = MutableSharedFlow<DataChangeEvent>()
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }
}
