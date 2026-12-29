package me.paxton.yanamix.feature.aggregatehistory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.aggregation.AggregateContentUseCase
import me.paxton.yanamix.data.aggregation.ServerPartitionUpdate
import me.paxton.yanamix.data.aggregation.ServerResourceUpdate
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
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
 * 钉住聚合历史页**每台服务器的订阅建立次数**有上界，并钉住「某服务器一次 `Updated` 都不发时
 * 该分区停在 Loading」这条已确认行为（沿用 `LibrarySubscriptionRebuildTest` 的范式）。
 *
 * ## 为什么这条路径需要这类断言
 *
 * 扇出经 `ServerFanOut.fanOutResourceByServer`：每台服务器在 `channelFlow` 内 `launch` 一条
 * 独立订阅。这个形状本身是对的（订阅不嵌在会被反复取消重跑的 lambda 内），但页面侧有
 * **三个重建入口**——`retry` / `forceRefresh` / `onVisible`（脏位重读），每个都经
 * `invalidateActiveRequests()` 取消旧 `loadJob` 后整体重建全部服务器订阅。
 * 那是「一次用户操作 = 一轮订阅」的有界形状；本测试断言上游反复发射时它不增长。
 *
 * ## 第二条断言记录的是一个真实缺口，不是期望行为
 *
 * `Initialized` 建骨架后每台服务器都是 `PartitionStatus.Loading`，此后**只有**该服务器的
 * `Updated` 能改变它（`handlePartitionUpdate:267`）。若某台服务器的订阅一次都不发射，
 * 该分区就**永久停在 Loading**：`shouldAutoRetry` 收不到 Resource 因而不可能触发，
 * 页面也没有任何超时或兜底（AGENTS.md 禁止无依据的时间阈值，故**不应**加）。
 * 这与目视症状 3「聚合历史页部分媒体库持续转圈」形状一致。
 *
 * 第二条用例把该行为钉成**当前事实**，使它不再是「没人知道会怎样」。它不断言这是正确的
 * 产品行为；真正的收敛应在数据层保证每条订阅必有首帧发射，属独立范围。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AggregateHistorySubscriptionCountTest {
    private val serverA = server("server-a", "Server A")
    private val serverB = server("server-b", "Server B")

    @Test
    fun repeatedPartitionEmissionsDoNotRebuildServerSubscriptions() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = CountingHistoryUseCase(listOf(serverA, serverB))

        AggregateHistoryStateHolder(useCase, scope, NoopBus())
        scope.advanceUntilIdle()

        // 每台服务器恰好 1 次订阅：一次加载 = 一轮扇出，本路径没有预读那一路
        // （对比 `LibraryStateHolder` 的常量 2——那里 `load()` 另有一次 `awaitObserved` 预读）。
        val afterFirstLoad = useCase.subscriptions.toMap()
        assertEquals(
            mapOf(serverA.id to 1, serverB.id to 1),
            afterFirstLoad,
            "首次加载每台服务器应只建立 1 次订阅",
        )

        // 反复发射：真实环境里这由后台刷新落库 ⇒ 表级 listener 触发。
        repeat(3) { index ->
            useCase.emit(serverA, loaded(listOf(movie(serverA.id, "a-$index"))))
            useCase.emit(serverB, loaded(listOf(movie(serverB.id, "b-$index"))))
            scope.advanceUntilIdle()
        }

        assertEquals(
            afterFirstLoad,
            useCase.subscriptions.toMap(),
            "上游反复发射不得重建服务器订阅（增长即说明出现了 LibraryStateHolder 那类重订阅环）",
        )
    }

    @Test
    fun forceRefreshRebuildsSubscriptionsOncePerUserAction() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val useCase = CountingHistoryUseCase(listOf(serverA, serverB))

        val holder = AggregateHistoryStateHolder(useCase, scope, NoopBus())
        scope.advanceUntilIdle()
        useCase.emit(serverA, loaded(listOf(movie(serverA.id, "a-1"))))
        useCase.emit(serverB, loaded(listOf(movie(serverB.id, "b-1"))))
        scope.advanceUntilIdle()
        assertEquals(mapOf(serverA.id to 1, serverB.id to 1), useCase.subscriptions.toMap())

        // 手动刷新取消旧 loadJob 并整体重建一轮 ⇒ 每台 +1。这是既有设计（走 ForceRefresh，
        // ADR-0054），有界：由用户操作次数决定。
        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertEquals(
            mapOf(serverA.id to 2, serverB.id to 2),
            useCase.subscriptions.toMap(),
            "一次手动刷新应恰好重建一轮订阅",
        )

        // 刷新后的反复发射不得继续增长——这一段才是区分「有界重建」与「无界环」的地方。
        repeat(3) {
            useCase.emit(serverA, loaded(listOf(movie(serverA.id, "a-refresh-$it"))))
            scope.advanceUntilIdle()
        }
        assertEquals(
            mapOf(serverA.id to 2, serverB.id to 2),
            useCase.subscriptions.toMap(),
            "刷新后的反复发射不得重建订阅",
        )
    }

    @Test
    fun aServerThatNeverEmitsLeavesItsPartitionLoadingForever() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        // serverB 的订阅建立后一次都不发射（silentServers）。
        val useCase = CountingHistoryUseCase(listOf(serverA, serverB), silentServers = setOf(serverB.id))

        val holder = AggregateHistoryStateHolder(useCase, scope, NoopBus())
        scope.advanceUntilIdle()
        useCase.emit(serverA, loaded(listOf(movie(serverA.id, "a-1"))))
        scope.advanceUntilIdle()

        // 订阅确实建立了 —— 不是「没订阅」，而是「订阅了但没有首帧」。
        assertEquals(
            mapOf(serverA.id to 1, serverB.id to 1),
            useCase.subscriptions.toMap(),
            "静默服务器的订阅仍然建立，问题不在订阅次数上",
        )

        val content = assertIs<AggregateHistoryUiState.Content>(holder.state.value)
        val silent = content.partitions.first { it.server.id == serverB.id }
        assertEquals(
            PartitionStatus.Loading,
            silent.status,
            "一次 Updated 都不发的服务器永久停在 Loading：自动重试收不到 Resource 因而不可能触发。" +
                "这与目视症状 3「部分媒体库持续转圈」形状一致，此处钉成当前事实。",
        )
        // 另一台正常服务器不受牵连（单台静默不影响其它分区）。
        val healthy = content.partitions.first { it.server.id == serverA.id }
        assertEquals(PartitionStatus.Success, healthy.status, "单台静默不得牵连其它分区")
    }

    // ── 测试替身 ──

    /**
     * 记录每台服务器 `observe` 的**订阅建立次数**（不是发射次数）。
     *
     * [silentServers] 内的服务器订阅建立后永不发射，用于复现「分区永久 Loading」。
     */
    private inner class CountingHistoryUseCase(
        private val servers: List<ServerProfile>,
        private val silentServers: Set<ServerId> = emptySet(),
    ) : AggregateContentUseCase {
        val subscriptions = mutableMapOf<ServerId, Int>()
        var partitionCalls = 0
            private set

        private val states = servers.associate { server ->
            server.id to MutableStateFlow(neverLoaded())
        }

        fun emit(server: ServerProfile, resource: Resource<List<MediaItem>>) {
            states.getValue(server.id).value = resource
        }

        override fun observeContinueWatching(
            cachePolicy: CachePolicy,
        ): Flow<DomainResult<ServerResourceUpdate<MediaItem>>> = channelFlow {
            send(DomainResult.Success(ServerResourceUpdate.Initialized(servers)))
            servers.forEach { server ->
                launch {
                    val source = states.getValue(server.id).onSubscription {
                        subscriptions[server.id] = (subscriptions[server.id] ?: 0) + 1
                    }
                    source.collect { resource ->
                        // 静默服务器：订阅已建立（计数已加），但一条 Updated 都不往上送。
                        if (server.id in silentServers) return@collect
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
            return ServerPartition(
                server = server,
                items = listOf(movie(server.id, "${server.id.value}-retry")),
                status = PartitionStatus.Success,
            )
        }

        override fun search(
            keyword: String,
            mediaTypes: Set<MediaType>,
            includePeople: Boolean,
        ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>> =
            flowOf(DomainResult.Success(ServerPartitionUpdate.Initialized(ServerPartitioned(emptyList()))))

        override suspend fun searchPartition(
            server: ServerProfile,
            keyword: String,
            mediaTypes: Set<MediaType>,
            includePeople: Boolean,
        ): ServerPartition<SearchResult> = error("Not used")

        override suspend fun favoritesPartition(
            server: ServerProfile,
            mediaTypes: Set<MediaType>,
            favoritePeople: Boolean,
            cachePolicy: CachePolicy,
        ): ServerPartition<SearchResult> = error("Not used")
    }

    private fun server(id: String, name: String) = ServerProfile(
        id = ServerId(id),
        name = name,
        baseUrl = "http://$id",
        participatesInAggregation = true,
    )

    private fun movie(serverId: ServerId, id: String) = MediaItem(
        ref = MediaRef(serverId, MediaId(id)),
        title = id,
        type = MediaType.Movie,
    )

    private fun loaded(value: List<MediaItem>) = Resource(
        value = value,
        origin = Resource.Origin.Cache,
        lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
        isRevalidating = false,
        lastFailure = null,
    )

    /** 本套用例不发事件，仅满足 Holder 构造依赖。缓冲容量与生产一致（ADR-0041 §2）。 */
    private class NoopBus : DataChangeBus {
        private val _events = MutableSharedFlow<DataChangeEvent>(extraBufferCapacity = 64)
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }
}

private fun neverLoaded() = Resource<List<MediaItem>>(
    value = null,
    origin = Resource.Origin.None,
    lastLoadedAt = null,
    isRevalidating = true,
    lastFailure = null,
)
