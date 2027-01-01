package me.paxton.yanamix.data.retry

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.aggregation.ServerPartitionUpdate
import me.paxton.yanamix.data.aggregation.ServerResourceUpdate
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.retry.RetrySpec
import me.paxton.yanamix.domain.server.ServerProfile

@OptIn(ExperimentalCoroutinesApi::class)
class AggregatePartitionCoordinatorTest {
    private val serverA = ServerProfile(ServerId("server-a"), "Server A", "https://a.invalid")
    private val serverB = ServerProfile(ServerId("server-b"), "Server B", "https://b.invalid")
    private val loadedAt = Instant.fromEpochMilliseconds(1_700_000_000_000L)

    @Test
    fun toPartitionDistinguishesInitialLoadingEmptySuccessAndDegradedWithCachedItems() {
        val initialLoading = resource(
            value = null,
            lastLoadedAt = null,
            isRevalidating = true,
            lastFailure = null,
        ).toPartition(serverA)
        assertEquals(PartitionStatus.Loading, initialLoading.status)
        assertEquals(emptyList(), initialLoading.items)

        val emptySuccess = resource(
            value = emptyList(),
            lastLoadedAt = loadedAt,
            isRevalidating = false,
            lastFailure = null,
        ).toPartition(serverA)
        assertEquals(PartitionStatus.Success, emptySuccess.status)
        assertEquals(emptyList(), emptySuccess.items)

        val failure = DomainError.NetworkFailure("offline")
        val degradedWithCached = resource(
            value = listOf("cached-item"),
            lastLoadedAt = loadedAt,
            isRevalidating = false,
            lastFailure = failure,
        ).toPartition(serverA)
        assertEquals(PartitionStatus.Degraded(failure), degradedWithCached.status)
        assertEquals(listOf("cached-item"), degradedWithCached.items)
    }

    @Test
    fun staleGenerationStreamAndRetryResultsAreRejected() = runTest {
        val coordinator = AggregatePartitionCoordinator<String, String>(
            scope = backgroundScope,
            retryDelay = {},
        )
        val stream1 = MutableSharedFlow<DomainResult<ServerResourceUpdate<String>>>()
        val stream2 = MutableSharedFlow<DomainResult<ServerResourceUpdate<String>>>()
        val retryGate = CompletableDeferred<ServerPartition<String>>()
        var snapshot: ServerPartitioned<String>? = null

        val gen1 = coordinator.observeResourceStream(
            cachePolicy = CachePolicy.Default,
            retryKey = { it.id.value },
            currentPartitions = { snapshot?.partitions },
            onSnapshot = { next, _ -> snapshot = next },
            onFailure = {},
            fetchPartition = { retryGate.await() },
            stream = { stream1 },
        )
        runCurrent()

        stream1.emit(DomainResult.Success(ServerResourceUpdate.Initialized(listOf(serverA))))
        stream1.emit(
            DomainResult.Success(
                ServerResourceUpdate.Updated(
                    server = serverA,
                    resource = resource(
                        value = null,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = DomainError.NetworkFailure("transient"),
                    ),
                ),
            ),
        )
        runCurrent()

        val gen2 = coordinator.observeResourceStream(
            cachePolicy = CachePolicy.Default,
            retryKey = { it.id.value },
            currentPartitions = { snapshot?.partitions },
            onSnapshot = { next, _ -> snapshot = next },
            onFailure = {},
            fetchPartition = { ServerPartition(it, listOf("gen2-retry"), PartitionStatus.Success) },
            stream = { stream2 },
        )
        runCurrent()
        assertTrue(gen2 > gen1)

        stream2.emit(DomainResult.Success(ServerResourceUpdate.Initialized(listOf(serverA))))
        stream2.emit(
            DomainResult.Success(
                ServerResourceUpdate.Updated(
                    server = serverA,
                    resource = resource(
                        value = listOf("gen2-item"),
                        lastLoadedAt = loadedAt,
                        isRevalidating = false,
                        lastFailure = null,
                    ),
                ),
            ),
        )
        runCurrent()

        // Complete the old retry and attempt stale generation commit
        retryGate.complete(ServerPartition(serverA, listOf("gen1-retry"), PartitionStatus.Success))
        coordinator.replacePartitionIfCurrent(
            generation = gen1,
            partition = ServerPartition(serverA, listOf("gen1-stale"), PartitionStatus.Success),
            currentPartitions = { snapshot?.partitions },
            onSnapshot = { next, _ -> snapshot = next },
        )
        runCurrent()

        val currentPartition = snapshot!!.partitions.single()
        assertEquals(PartitionStatus.Success, currentPartition.status)
        assertEquals(listOf("gen2-item"), currentPartition.items)
    }

    @Test
    fun invalidateActiveRequestsCancelsAutomaticRetry() = runTest {
        val delayEntered = CompletableDeferred<Unit>()
        val delayGate = CompletableDeferred<Unit>()
        var retryFetchCalls = 0
        val coordinator = AggregatePartitionCoordinator<String, String>(
            scope = backgroundScope,
            retryDelay = {
                delayEntered.complete(Unit)
                delayGate.await()
            },
        )
        val stream = MutableSharedFlow<DomainResult<ServerResourceUpdate<String>>>()
        var snapshot: ServerPartitioned<String>? = null

        coordinator.observeResourceStream(
            cachePolicy = CachePolicy.Default,
            retryKey = { it.id.value },
            currentPartitions = { snapshot?.partitions },
            onSnapshot = { next, _ -> snapshot = next },
            onFailure = {},
            fetchPartition = {
                retryFetchCalls++
                ServerPartition(it, listOf("recovered"), PartitionStatus.Success)
            },
            stream = { stream },
        )
        runCurrent()

        stream.emit(DomainResult.Success(ServerResourceUpdate.Initialized(listOf(serverA))))
        stream.emit(
            DomainResult.Success(
                ServerResourceUpdate.Updated(
                    server = serverA,
                    resource = resource(
                        value = null,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = DomainError.NetworkFailure("offline"),
                    ),
                ),
            ),
        )
        runCurrent()
        assertTrue(delayEntered.isCompleted)
        assertEquals(PartitionStatus.Loading, snapshot!!.partitions.single().status)

        coordinator.invalidateActiveRequests()
        delayGate.complete(Unit)
        runCurrent()

        assertEquals(0, retryFetchCalls)
        assertFalse(coordinator.isUserRefreshStillPending())
    }

    @Test
    fun degradedWithCachedItemsPreservesItemsAndRespectsCachePolicyForAutoRetry() = runTest {
        val coordinator = AggregatePartitionCoordinator<String, String>(
            scope = backgroundScope,
            retryDelay = {},
        )
        val defaultStream = MutableSharedFlow<DomainResult<ServerResourceUpdate<String>>>()
        var snapshot: ServerPartitioned<String>? = null
        var retryCalls = 0

        // Under CachePolicy.Default, cached items + background revalidation failure -> Degraded, no auto-retry
        coordinator.observeResourceStream(
            cachePolicy = CachePolicy.Default,
            retryKey = { it.id.value },
            currentPartitions = { snapshot?.partitions },
            onSnapshot = { next, _ -> snapshot = next },
            onFailure = {},
            fetchPartition = {
                retryCalls++
                ServerPartition(it, listOf("fresh"), PartitionStatus.Success)
            },
            stream = { defaultStream },
        )
        runCurrent()

        val failure = DomainError.NetworkFailure("offline")
        defaultStream.emit(DomainResult.Success(ServerResourceUpdate.Initialized(listOf(serverA))))
        defaultStream.emit(
            DomainResult.Success(
                ServerResourceUpdate.Updated(
                    server = serverA,
                    resource = resource(
                        value = listOf("cached-1"),
                        lastLoadedAt = loadedAt,
                        isRevalidating = false,
                        lastFailure = failure,
                    ),
                ),
            ),
        )
        runCurrent()

        assertEquals(0, retryCalls)
        assertEquals(PartitionStatus.Degraded(failure), snapshot!!.partitions.single().status)
        assertEquals(listOf("cached-1"), snapshot!!.partitions.single().items)

        // Under CachePolicy.ForceRefresh, cached items + retryable failure triggers auto-retry and keeps cached items if exhausted
        val forceStream = MutableSharedFlow<DomainResult<ServerResourceUpdate<String>>>()
        coordinator.observeResourceStream(
            cachePolicy = CachePolicy.ForceRefresh,
            preservePartitions = snapshot!!.partitions,
            retryKey = { it.id.value },
            currentPartitions = { snapshot?.partitions },
            onSnapshot = { next, _ -> snapshot = next },
            onFailure = {},
            fetchPartition = {
                retryCalls++
                ServerPartition(it, emptyList(), PartitionStatus.Degraded(failure))
            },
            stream = { forceStream },
        )
        runCurrent()

        forceStream.emit(DomainResult.Success(ServerResourceUpdate.Initialized(listOf(serverA))))
        forceStream.emit(
            DomainResult.Success(
                ServerResourceUpdate.Updated(
                    server = serverA,
                    resource = resource(
                        value = listOf("cached-1"),
                        lastLoadedAt = loadedAt,
                        isRevalidating = false,
                        lastFailure = failure,
                    ),
                ),
            ),
        )
        runCurrent()

        assertEquals(RetrySpec.maxRetries - 1, retryCalls)
        val finalPartition = snapshot.partitions.single()
        assertIs<PartitionStatus.Degraded>(finalPartition.status)
        assertEquals(listOf("cached-1"), finalPartition.items)
    }

    @Test
    fun refreshIndicatorClearsOnlyAfterAllServersFinishRevalidating() = runTest {
        val coordinator = AggregatePartitionCoordinator<String, String>(
            scope = backgroundScope,
            retryDelay = {},
        )
        val stream = MutableSharedFlow<DomainResult<ServerResourceUpdate<String>>>()
        var snapshot: ServerPartitioned<String>? = null
        var isRefreshing = true
        val previous = listOf(
            ServerPartition(serverA, listOf("old-a"), PartitionStatus.Success),
            ServerPartition(serverB, listOf("old-b"), PartitionStatus.Success),
        )

        coordinator.observeResourceStream(
            cachePolicy = CachePolicy.ForceRefresh,
            preservePartitions = previous,
            retryKey = { it.id.value },
            currentPartitions = { snapshot?.partitions },
            onSnapshot = { next, refreshing ->
                snapshot = next
                isRefreshing = refreshing
            },
            onFailure = {},
            fetchPartition = { ServerPartition(it, emptyList(), PartitionStatus.Success) },
            stream = { stream },
        )
        runCurrent()

        stream.emit(DomainResult.Success(ServerResourceUpdate.Initialized(listOf(serverA, serverB))))
        runCurrent()
        assertTrue(isRefreshing)
        assertEquals(listOf("old-a"), snapshot!!.partitions[0].items)
        assertEquals(listOf("old-b"), snapshot.partitions[1].items)

        // Cached snapshot arrives while still revalidating -> indicator stays active
        stream.emit(
            DomainResult.Success(
                ServerResourceUpdate.Updated(
                    server = serverA,
                    resource = resource(
                        value = listOf("old-a"),
                        lastLoadedAt = loadedAt,
                        isRevalidating = true,
                        lastFailure = null,
                    ),
                ),
            ),
        )
        runCurrent()
        assertTrue(isRefreshing)

        // Server A finishes revalidating -> Server B still pending
        stream.emit(
            DomainResult.Success(
                ServerResourceUpdate.Updated(
                    server = serverA,
                    resource = resource(
                        value = listOf("new-a"),
                        lastLoadedAt = loadedAt,
                        isRevalidating = false,
                        lastFailure = null,
                        origin = Resource.Origin.Server,
                    ),
                ),
            ),
        )
        runCurrent()
        assertTrue(isRefreshing)

        // Server B finishes revalidating -> indicator clears
        stream.emit(
            DomainResult.Success(
                ServerResourceUpdate.Updated(
                    server = serverB,
                    resource = resource(
                        value = listOf("new-b"),
                        lastLoadedAt = loadedAt,
                        isRevalidating = false,
                        lastFailure = null,
                        origin = Resource.Origin.Server,
                    ),
                ),
            ),
        )
        runCurrent()
        assertFalse(isRefreshing)
        assertFalse(coordinator.isUserRefreshStillPending())
        assertEquals(listOf("new-a"), snapshot.partitions[0].items)
        assertEquals(listOf("new-b"), snapshot.partitions[1].items)
    }

    @Test
    fun observePartitionStreamAutoRetriesRetryableFailureAndSkipsDeterministicFailure() = runTest {
        val coordinator = AggregatePartitionCoordinator<String, String>(
            scope = backgroundScope,
            retryDelay = {},
        )
        val stream = MutableSharedFlow<DomainResult<ServerPartitionUpdate<String>>>()
        var snapshot: ServerPartitioned<String>? = null
        val retriedServers = mutableListOf<ServerId>()

        coordinator.observePartitionStream(
            preservePartitions = listOf(
                ServerPartition(serverA, listOf("prev-a"), PartitionStatus.Success),
            ),
            retryKey = { it.id.value },
            currentPartitions = { snapshot?.partitions },
            onSnapshot = { next, _ -> snapshot = next },
            onFailure = {},
            fetchPartition = { server ->
                retriedServers += server.id
                ServerPartition(server, listOf("retried-${server.id.value}"), PartitionStatus.Success)
            },
            stream = { stream },
        )
        runCurrent()

        stream.emit(
            DomainResult.Success(
                ServerPartitionUpdate.Initialized(
                    ServerPartitioned(
                        listOf(
                            ServerPartition(serverA, emptyList(), PartitionStatus.Loading),
                            ServerPartition(serverB, emptyList(), PartitionStatus.Loading),
                        ),
                    ),
                ),
            ),
        )
        runCurrent()
        assertEquals(listOf("prev-a"), snapshot!!.partitions[0].items)

        // Retryable network failure on serverA -> auto-retried and recovered
        stream.emit(
            DomainResult.Success(
                ServerPartitionUpdate.Updated(
                    ServerPartition(serverA, emptyList(), PartitionStatus.Degraded(DomainError.NetworkFailure("timeout"))),
                ),
            ),
        )
        // Deterministic 401 on serverB -> not auto-retried
        stream.emit(
            DomainResult.Success(
                ServerPartitionUpdate.Updated(
                    ServerPartition(serverB, emptyList(), PartitionStatus.Degraded(DomainError.Unauthorized("401"))),
                ),
            ),
        )
        runCurrent()

        assertEquals(listOf(serverA.id), retriedServers)
        assertEquals(PartitionStatus.Success, snapshot.partitions[0].status)
        assertEquals(listOf("retried-server-a"), snapshot.partitions[0].items)
        assertIs<PartitionStatus.Degraded>(snapshot.partitions[1].status)
    }

    @Test
    fun manualRetryPartitionUsesFullBudgetAndRespectsCurrentContext() = runTest {
        val coordinator = AggregatePartitionCoordinator<String, String>(
            scope = backgroundScope,
            retryDelay = {},
        )
        var snapshot = ServerPartitioned(
            listOf(
                ServerPartition(
                    server = serverA,
                    items = listOf("cached-a"),
                    status = PartitionStatus.Degraded(DomainError.NetworkFailure("down")),
                ),
            ),
        )
        var attempts = 0

        coordinator.retryPartition(
            server = serverA,
            key = serverA.id.value,
            currentPartitions = { snapshot.partitions },
            onSnapshot = { next, _ -> snapshot = next },
            fetchPartition = {
                attempts++
                if (attempts < RetrySpec.maxRetries) {
                    ServerPartition(serverA, emptyList(), PartitionStatus.Degraded(DomainError.NetworkFailure("still down")))
                } else {
                    ServerPartition(serverA, listOf("fresh-a"), PartitionStatus.Success)
                }
            },
        )
        runCurrent()

        assertEquals(RetrySpec.maxRetries, attempts)
        assertEquals(PartitionStatus.Success, snapshot.partitions.single().status)
        assertEquals(listOf("fresh-a"), snapshot.partitions.single().items)
    }

    private fun resource(
        value: List<String>?,
        lastLoadedAt: Instant?,
        isRevalidating: Boolean,
        lastFailure: DomainError?,
        origin: Resource.Origin = if (value == null) Resource.Origin.None else Resource.Origin.Cache,
    ): Resource<List<String>> = Resource(
        value = value,
        origin = origin,
        lastLoadedAt = lastLoadedAt,
        isRevalidating = isRevalidating,
        lastFailure = lastFailure,
    )
}
