package me.paxton.yanamix.domain.repository

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.AuthenticatedUser
import me.paxton.yanamix.domain.server.ServerConnectionLine
import me.paxton.yanamix.domain.server.ServerProfile

data class ServerLoginRequest(
    val serverUrl: String,
    val username: String,
    val password: String,
    val serverName: String? = null,
    val alternateLines: List<ServerConnectionLine> = emptyList(),
)

interface ServerRepository {
    suspend fun servers(): DomainResult<List<ServerProfile>>

    suspend fun server(id: ServerId): DomainResult<ServerProfile>

    suspend fun activeServer(): DomainResult<ServerProfile?>

    suspend fun activateServer(serverId: ServerId): DomainResult<Unit>

    suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?>

    suspend fun testConnection(serverUrl: String): DomainResult<Unit>

    suspend fun login(request: ServerLoginRequest): DomainResult<AuthenticatedUser>

    suspend fun logout(serverId: ServerId): DomainResult<Unit>

    suspend fun deleteServer(serverId: ServerId): DomainResult<Unit>

    suspend fun reorderServers(serverIds: List<ServerId>): DomainResult<Unit>

    suspend fun updateServerCustomIcon(serverId: ServerId, icon: ServerCustomIcon?): DomainResult<Unit>
}
