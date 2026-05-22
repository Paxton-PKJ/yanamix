package me.paxton.yanamix.domain.repository

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.AuthenticatedUser
import me.paxton.yanamix.domain.server.ServerProfile

interface ServerRepository {
    suspend fun servers(): DomainResult<List<ServerProfile>>

    suspend fun server(id: ServerId): DomainResult<ServerProfile>

    suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?>
}
