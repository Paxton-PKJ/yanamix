package me.paxton.yanamix.feature.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * 聚合搜索页手动刷新（forceRefresh，ADR-0043）单元测试。
 *
 * 与 Details 模式一致的三条：
 * 1. 刷新进行中 Content 保留、isRefreshing 置真、不闪 Loading，成功后清 isRefreshing。
 * 2. 重读失败保留旧分区结果、仅清 isRefreshing（ADR-0041 §4.5），不覆盖为 Error。
 * 3. 非 Content 态（Idle/Error）退化为整页 load，可从 Error 恢复到 Content。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AggregateSearchStateTest {
    private val serverA = ServerProfile(id = ServerId("server-a"), name = "Server A", baseUrl = "http://a")
    private val serverB = ServerProfile(id = ServerId("server-b"), name = "Server B", baseUrl = "http://b")

    @Test
    fun forceRefreshShowsRefreshingWhileReloadingThenClearsOnSuccess() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val useCase = MutableAggregateContentUseCase(partitioned())
        val holder = AggregateSearchStateHolder(aggregateContentUseCase = useCase, scope = scope)
        // 先提交搜索进入 Content 态（Content 才走 isRefreshing 覆盖层）。
        holder.updateQuery("bad")
        holder.search()
        scope.advanceUntilIdle()
        assertIs<AggregateSearchUiState.Content>(holder.state.value)
        val callsBefore = useCase.searchCount

        // 门闩挂住重读，观察刷新进行中：Content 保留、isRefreshing 置真、不闪 Loading。
        val gate = CompletableDeferred<Unit>()
        useCase.gate = gate
        holder.forceRefresh()
        scope.advanceUntilIdle()

        val mid = assertIs<AggregateSearchUiState.Content>(holder.state.value)
        assertTrue(mid.isRefreshing)
        assertEquals(callsBefore + 1, useCase.searchCount)

        gate.complete(Unit)
        scope.advanceUntilIdle()

        val done = assertIs<AggregateSearchUiState.Content>(holder.state.value)
        assertFalse(done.isRefreshing)
    }

    @Test
    fun forceRefreshFailureKeepsOldContentAndClearsRefreshing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val useCase = MutableAggregateContentUseCase(partitioned())
        val holder = AggregateSearchStateHolder(aggregateContentUseCase = useCase, scope = scope)
        holder.updateQuery("bad")
        holder.search()
        scope.advanceUntilIdle()
        val before = assertIs<AggregateSearchUiState.Content>(holder.state.value)

        // ADR-0041 §4.5：重读失败保留旧分区结果、仅清 isRefreshing，不覆盖为 Error、不伪造成功。
        useCase.failNext = true
        holder.forceRefresh()
        scope.advanceUntilIdle()

        val after = assertIs<AggregateSearchUiState.Content>(holder.state.value)
        assertFalse(after.isRefreshing)
        assertEquals(before.partitions.size, after.partitions.size)
        assertEquals(before.query, after.query)
    }

    @Test
    fun forceRefreshFromErrorStateFallsBackToFullLoad() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val useCase = MutableAggregateContentUseCase(partitioned(), failFirstLoad = true)
        val holder = AggregateSearchStateHolder(aggregateContentUseCase = useCase, scope = scope)
        holder.updateQuery("bad")
        holder.search()
        scope.advanceUntilIdle()
        assertIs<AggregateSearchUiState.Error>(holder.state.value)

        // 非 Content 态（Error）退化为整页 load，可从错误恢复到 Content。
        useCase.failNext = false
        holder.forceRefresh()
        scope.advanceUntilIdle()

        assertIs<AggregateSearchUiState.Content>(holder.state.value)
    }

    private fun partitioned(): ServerPartitioned<SearchResult> = ServerPartitioned(
        partitions = listOf(
            ServerPartition(
                server = serverA,
                items = listOf(mediaResult(serverA.id, "a1", "Breaking Bad")),
                status = PartitionStatus.Success,
            ),
            ServerPartition(
                server = serverB,
                items = listOf(mediaResult(serverB.id, "b1", "Better Call Saul")),
                status = PartitionStatus.Success,
            ),
        ),
    )

    private fun mediaResult(serverId: ServerId, id: String, title: String): SearchResult =
        SearchResult.Media(
            MediaItem(
                ref = MediaRef(serverId, MediaId(id)),
                title = title,
                type = MediaType.Series,
            ),
        )

    /**
     * 可门闩 / 可失败的聚合内容用例：用于 forceRefresh 手动刷新测试。
     * - [gate] 非空时 search 会挂起等待，暴露刷新进行中的中间态（isRefreshing==true）。
     * - [failNext] 为真时下一次 search 返回失败，验证「保留旧结果、仅清刷新态」（ADR-0041 §4.5）。
     * - [searchCount] 记录重读实际发生的次数。
     */
    private class MutableAggregateContentUseCase(
        private val result: ServerPartitioned<SearchResult>,
        failFirstLoad: Boolean = false,
    ) : AggregateContentUseCase {
        var failNext: Boolean = failFirstLoad
        var gate: CompletableDeferred<Unit>? = null
        var searchCount: Int = 0

        override suspend fun search(
            keyword: String,
            mediaTypes: Set<MediaType>,
            includePeople: Boolean,
        ): DomainResult<ServerPartitioned<SearchResult>> {
            searchCount++
            gate?.await()
            return if (failNext) {
                DomainResult.Failure(DomainError.ExternalFailure("refresh failed"))
            } else {
                DomainResult.Success(result)
            }
        }

        override suspend fun favorites(
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
        ): DomainResult<ServerPartitioned<SearchResult>> = DomainResult.Success(result)

        override suspend fun continueWatching(): DomainResult<ServerPartitioned<MediaItem>> =
            DomainResult.Success(ServerPartitioned(emptyList()))
    }
}
