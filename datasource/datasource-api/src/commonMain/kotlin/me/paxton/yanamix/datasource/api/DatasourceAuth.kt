package me.paxton.yanamix.datasource.api

import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

data class DatasourceAuthRequest(
    val serverId: ServerId,
    val serverUrl: String,
    val username: String,
    val password: String,
)

data class DatasourceConnectionRequest(
    val serverId: ServerId,
    val serverUrl: String,
)

data class DatasourceAuthSession(
    val sessionId: String,
    val serverId: ServerId,
    val serverUrl: String = "",
    val user: DatasourceUser,
    val authState: DatasourceAuthState,
    val accessToken: String? = null,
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
