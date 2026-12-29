package me.paxton.yanamix.domain.aggregation

import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile

class ServerPartitionedTest {
    @Test
    fun refreshSkeletonUsesCurrentOrderAndRetainsOnlyMatchingServers() {
        val a = server("a")
        val b = server("b")
        val previous = listOf(
            ServerPartition(a, listOf("old-a"), PartitionStatus.Success),
            ServerPartition(b, listOf("old-b"), PartitionStatus.Success),
            ServerPartition(server("removed"), listOf("gone"), PartitionStatus.Success),
        )
        val loading = ServerPartition(b, emptyList<String>(), PartitionStatus.Loading)
        val added = ServerPartition(server("new"), emptyList<String>(), PartitionStatus.Loading)
        val ready = ServerPartition(a, emptyList<String>(), PartitionStatus.Success)
        val skeleton = ServerPartitioned(listOf(loading, added, ready))

        assertEquals(
            listOf(loading.copy(items = listOf("old-b")), added, ready),
            skeleton.preserveItemsFrom(previous).partitions,
        )
    }

    @Test
    fun refreshPrefersPartialResultsAndDoesNotChangePlainReplacement() {
        val old = ServerPartition(server("a"), listOf("old"), PartitionStatus.Success)
        val original = ServerPartitioned(listOf(old))
        val loading = old.copy(items = emptyList(), status = PartitionStatus.Loading)
        val partial = old.copy(items = listOf("new"), status = PartitionStatus.Degraded(DomainError.ExternalFailure("partial")))

        assertEquals(old.copy(status = PartitionStatus.Loading), original.replacePartitionKeepingItems(loading).partitions.single())
        assertEquals(partial, original.replacePartitionKeepingItems(partial).partitions.single())
        assertEquals(loading, original.replacePartition(loading).partitions.single())
        assertEquals(original, original.replacePartitionKeepingItems(loading.copy(server = server("unknown"))))
    }

    @Test
    fun replacePartitionKeepsPersistentServerOrder() {
        val first = server("first")
        val second = server("second")
        val original = ServerPartitioned(
            listOf(
                ServerPartition(first, emptyList<String>(), PartitionStatus.Loading),
                ServerPartition(second, emptyList(), PartitionStatus.Loading),
            ),
        )

        val updated = original.replacePartition(
            ServerPartition(second, listOf("ready"), PartitionStatus.Success),
        )

        assertEquals(listOf(first.id, second.id), updated.partitions.map { it.server.id })
        assertEquals(emptyList(), updated.partitions.first().items)
        assertEquals(listOf("ready"), updated.partitions.last().items)
    }

    @Test
    fun replacePartitionDoesNotAppendUnknownServer() {
        val known = server("known")
        val original = ServerPartitioned(
            listOf(ServerPartition(known, emptyList<String>(), PartitionStatus.Loading)),
        )

        val updated = original.replacePartition(
            ServerPartition(server("unknown"), listOf("unexpected"), PartitionStatus.Success),
        )

        assertEquals(original, updated)
    }

    private fun server(value: String) = ServerProfile(
        id = ServerId(value),
        name = value,
        baseUrl = "https://$value.example.test",
        participatesInAggregation = true,
    )
}
