package me.paxton.yanamix.feature.servermanagement

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.ServerLoginRequest
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.AuthenticatedUser
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType

class ServerManagementStateHolderTest {
    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun iconPresentationIsPersistedAndRestored() = runTest {
        val serverRepository = MemoryServerRepository()
        var persistedBackground: Boolean? = null

        fun newHolder(): ServerManagementStateHolder = ServerManagementStateHolder(
            serverRepo = serverRepository,
            scope = this,
            readIconPresentation = {
                if (persistedBackground == true) {
                    ServerIconPresentation.Background
                } else {
                    ServerIconPresentation.Leading
                }
            },
            writeIconPresentation = { presentation ->
                persistedBackground = presentation == ServerIconPresentation.Background
            },
        )

        val holder = newHolder()
        advanceUntilIdle()

        assertEquals(
            ServerIconPresentation.Leading,
            assertIs<ServerManagementUiState.Content>(holder.state.value).iconPresentation,
        )

        holder.setIconPresentation(ServerIconPresentation.Background)
        advanceUntilIdle()

        val restoredHolder = newHolder()
        advanceUntilIdle()

        assertEquals(
            ServerIconPresentation.Background,
            assertIs<ServerManagementUiState.Content>(restoredHolder.state.value).iconPresentation,
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun reorderServersUpdatesUiAndPersistsOrder() = runTest {
        val first = server("s1", "第一台")
        val second = server("s2", "第二台")
        val third = server("s3", "第三台")
        val serverRepository = MemoryServerRepository(listOf(first, second, third))
        val holder = ServerManagementStateHolder(
            serverRepo = serverRepository,
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
        )
        advanceUntilIdle()

        holder.reorderServers(listOf(third.id, first.id, second.id))
        advanceUntilIdle()

        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertEquals(listOf(third.id, first.id, second.id), content.servers.map { it.id })
        assertEquals(listOf(third.id, first.id, second.id), serverRepository.persistedOrder)
    }

    private fun server(id: String, name: String): ServerProfile = ServerProfile(
        id = ServerId(id),
        name = name,
        baseUrl = "https://$id.example.test",
        type = ServerType.Emby,
    )

    private class MemoryServerRepository(
        initialServers: List<ServerProfile> = emptyList(),
    ) : ServerRepository {
        private var storedServers = initialServers
        var persistedOrder: List<ServerId> = initialServers.map { it.id }
            private set

        override suspend fun servers(): DomainResult<List<ServerProfile>> = DomainResult.Success(storedServers)

        override suspend fun server(id: ServerId): DomainResult<ServerProfile> = unsupported()

        override suspend fun activeServer(): DomainResult<ServerProfile?> = unsupported()

        override suspend fun activateServer(serverId: ServerId): DomainResult<Unit> = unsupported()

        override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> = unsupported()

        override suspend fun testConnection(serverUrl: String): DomainResult<Unit> = unsupported()

        override suspend fun login(request: ServerLoginRequest): DomainResult<AuthenticatedUser> = unsupported()

        override suspend fun logout(serverId: ServerId): DomainResult<Unit> = unsupported()

        override suspend fun deleteServer(serverId: ServerId): DomainResult<Unit> = unsupported()

        override suspend fun reorderServers(serverIds: List<ServerId>): DomainResult<Unit> {
            val serversById = storedServers.associateBy { it.id }
            storedServers = serverIds.map { id -> serversById.getValue(id) }
            persistedOrder = serverIds
            return DomainResult.Success(Unit)
        }

        override suspend fun updateServerCustomIcon(
            serverId: ServerId,
            icon: ServerCustomIcon?,
        ): DomainResult<Unit> = unsupported()

        private fun unsupported(): Nothing = error("not needed for this test")
    }
}
