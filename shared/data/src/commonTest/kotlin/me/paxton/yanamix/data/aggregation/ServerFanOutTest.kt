package me.paxton.yanamix.data.aggregation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile

@OptIn(ExperimentalCoroutinesApi::class)
class ServerFanOutTest {
    @Test
    fun emitsSkeletonBeforeAnyServerCompletesThenUpdatesByCompletionOrder() = runTest {
        val first = server("first")
        val second = server("second")
        val firstGate = CompletableDeferred<DomainResult<List<String>>>()
        val secondGate = CompletableDeferred<DomainResult<List<String>>>()
        val collection = async {
            fanOutByServer(listOf(first, second)) { server ->
                if (server.id == first.id) firstGate.await() else secondGate.await()
            }.toList()
        }

        runCurrent()
        secondGate.complete(DomainResult.Success(listOf("second-ready")))
        runCurrent()
        firstGate.complete(DomainResult.Success(listOf("first-ready")))

        val updates = collection.await()
        val initialized = assertIs<ServerPartitionUpdate.Initialized<String>>(updates[0])
        assertEquals(listOf(first.id, second.id), initialized.value.partitions.map { it.server.id })
        assertTrue(initialized.value.partitions.all { it.status == PartitionStatus.Loading })
        assertEquals(second.id, assertIs<ServerPartitionUpdate.Updated<String>>(updates[1]).partition.server.id)
        assertEquals(first.id, assertIs<ServerPartitionUpdate.Updated<String>>(updates[2]).partition.server.id)
    }

    @Test
    fun oneFailureOnlyDegradesItsOwnPartition() = runTest {
        val failed = server("failed")
        val ready = server("ready")

        val updates = fanOutByServer(listOf(failed, ready)) { server ->
            if (server.id == failed.id) {
                DomainResult.Failure(DomainError.ExternalFailure("offline"))
            } else {
                DomainResult.Success(listOf("item"))
            }
        }.toList()

        val failedUpdate = updates.filterIsInstance<ServerPartitionUpdate.Updated<String>>()
            .first { it.partition.server.id == failed.id }
        val readyUpdate = updates.filterIsInstance<ServerPartitionUpdate.Updated<String>>()
            .first { it.partition.server.id == ready.id }
        assertIs<PartitionStatus.Degraded>(failedUpdate.partition.status)
        assertEquals(PartitionStatus.Success, readyUpdate.partition.status)
        assertEquals(listOf("item"), readyUpdate.partition.items)
    }

    @Test
    fun cancellingCollectorCancelsOutstandingServerQueries() = runTest {
        val cancelled = CompletableDeferred<Unit>()
        val collection = async {
            fanOutByServer<String>(listOf(server("slow"))) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }.toList()
        }

        runCurrent()
        collection.cancel()
        collection.join()

        assertTrue(cancelled.isCompleted)
    }

    private fun server(value: String) = ServerProfile(
        id = ServerId(value),
        name = value,
        baseUrl = "https://$value.example.test",
        participatesInAggregation = true,
    )
}
