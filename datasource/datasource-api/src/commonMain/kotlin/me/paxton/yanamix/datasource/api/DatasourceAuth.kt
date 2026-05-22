package me.paxton.yanamix.datasource.api

import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

data class DatasourceAuthRequest(
    val serverId: ServerId,
    val serverUrl: String,
    val username: String,
    val password: String,
)

data class DatasourceAuthSession(
    val sessionId: String,
    val serverId: ServerId,
    val user: DatasourceUser,
    val authState: DatasourceAuthState,
)

data class DatasourceUser(
    val id: UserId,
    val displayName: String,
)

enum class DatasourceAuthState {
    Anonymous,
    Authenticated,
    Expired,
}
