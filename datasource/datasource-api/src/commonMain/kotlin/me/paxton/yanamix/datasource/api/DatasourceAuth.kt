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

/**
 * 解析服务器名称时使用的请求。当用户未填写服务器名称时，data 层用它向数据源询问服务器自报名称。
 * [accessToken] / [userId] 为可选鉴权信息：数据源应先尝试无鉴权的公共信息端点，再在有 token 时尝试鉴权端点。
 */
data class DatasourceServerNameRequest(
    val serverUrl: String,
    val accessToken: String? = null,
    val userId: UserId? = null,
)

data class DatasourceServerInfo(
    val serverName: String? = null,
    val version: String? = null,
)

data class DatasourceAuthSession(
    /**
     * 服务器会话标识；服务器未返回时为 null，不得用 [accessToken] 冒充——会话元数据会写进普通设置，
     * token 只能进 TokenStore（docs/architecture/server-authentication.md「分层与秘密数据」）。
     */
    val sessionId: String?,
    val serverId: ServerId,
    val serverUrl: String = "",
    val user: DatasourceUser,
    val authState: DatasourceAuthState,
    val accessToken: String? = null,
    val serverInfo: DatasourceServerInfo? = null,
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
