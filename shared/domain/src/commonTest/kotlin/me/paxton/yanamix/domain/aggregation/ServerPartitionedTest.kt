package me.paxton.yanamix.domain.aggregation

import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile

class ServerPartitionedTest {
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
