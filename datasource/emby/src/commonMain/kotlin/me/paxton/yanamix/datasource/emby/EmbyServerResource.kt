package me.paxton.yanamix.datasource.emby

import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.emby.dto.EmbyAuthenticateByNameRequestDto
import me.paxton.yanamix.datasource.emby.dto.EmbyAuthenticationResultDto
import me.paxton.yanamix.datasource.emby.dto.EmbyPublicSystemInfoDto
import me.paxton.yanamix.datasource.emby.dto.EmbySystemInfoDto
import me.paxton.yanamix.datasource.emby.http.EmbyAuthContext
import me.paxton.yanamix.datasource.emby.http.EmbyEndpoint
import me.paxton.yanamix.datasource.emby.http.EmbyRequest
import me.paxton.yanamix.datasource.emby.http.EmbyUnauthorizedStrategy
import me.paxton.yanamix.datasource.emby.http.get
import me.paxton.yanamix.datasource.emby.http.post
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogRedactor

internal class EmbyServerResource(private val runtime: EmbyDatasourceRuntime) {
    suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> {
        val client = runtime.client(request.serverUrl)
        runtime.logger?.log(
            LogLevel.Info,
            tag = embyLogTag,
            message = "测试连接: serverUrl=${LogRedactor.redactUrl(request.serverUrl)}",
            context = embyLogContext(LogDomain.Server, "测试连接", null),
        )
        return when (val result = client.send<EmbyPublicSystemInfoDto>(EmbyRequest.get(EmbyEndpoint.publicSystemInfo))) {
            is DatasourceResult.Success -> {
                runtime.logger?.log(
                    LogLevel.Info,
                    tag = embyLogTag,
                    message = "连接成功: serverName=${result.value.serverName}",
                    context = embyLogContext(LogDomain.Server, "测试连接", null),
                )
                DatasourceResult.Success(Unit)
            }
            is DatasourceResult.Failure -> when (result.error) {
                is DatasourceError.InvalidSession,
                is DatasourceError.AuthenticationFailed -> DatasourceResult.Failure(
                    DatasourceError.AuthenticationFailed(
                        "Emby server responded but requires authentication for public system info.",
                    ),
                )
                else -> result
            }
        }
    }

    suspend fun resolveServerName(
        request: me.paxton.yanamix.datasource.api.DatasourceServerNameRequest,
    ): DatasourceResult<String?> = when (val result = resolveServerInfo(request)) {
        is DatasourceResult.Success -> DatasourceResult.Success(result.value?.serverName)
        is DatasourceResult.Failure -> result
    }

    suspend fun resolveServerInfo(
        request: me.paxton.yanamix.datasource.api.DatasourceServerNameRequest,
    ): DatasourceResult<me.paxton.yanamix.datasource.api.DatasourceServerInfo?> {
        val client = runtime.client(request.serverUrl)
        runtime.logger?.log(
            LogLevel.Debug,
            tag = embyLogTag,
            message = "解析服务器信息: serverUrl=${LogRedactor.redactUrl(request.serverUrl)}",
            context = embyLogContext(LogDomain.Server, "解析服务器信息", null),
        )
        val publicInfo = when (
            val publicResult = client.send<EmbyPublicSystemInfoDto>(EmbyRequest.get(EmbyEndpoint.publicSystemInfo))
        ) {
            is DatasourceResult.Success -> publicResult.value.toDatasourceServerInfo()
            is DatasourceResult.Failure -> null
        }
        if (publicInfo?.serverName != null && publicInfo.version != null) {
            return DatasourceResult.Success(publicInfo)
        }

        val token = request.accessToken?.takeIf { it.isNotBlank() }
            ?: return DatasourceResult.Success(publicInfo)
        val userId = request.userId
            ?: return DatasourceResult.Success(publicInfo)
        val authenticatedInfo = when (
            val systemResult = client.send<EmbySystemInfoDto>(
                request = EmbyRequest.get(EmbyEndpoint.systemInfo),
                authContext = EmbyAuthContext(userId = userId, accessToken = token),
            )
        ) {
            is DatasourceResult.Success -> systemResult.value.toDatasourceServerInfo()
            is DatasourceResult.Failure -> null
        }
        val merged = me.paxton.yanamix.datasource.api.DatasourceServerInfo(
            serverName = publicInfo?.serverName ?: authenticatedInfo?.serverName,
            version = publicInfo?.version ?: authenticatedInfo?.version,
        )
        return DatasourceResult.Success(
            merged.takeIf { it.serverName != null || it.version != null },
        )
    }

    private fun EmbyPublicSystemInfoDto.toDatasourceServerInfo() =
        me.paxton.yanamix.datasource.api.DatasourceServerInfo(
            serverName = serverName?.trim()?.takeIf { it.isNotBlank() },
            version = version?.trim()?.takeIf { it.isNotBlank() },
        )

    private fun EmbySystemInfoDto.toDatasourceServerInfo() =
        me.paxton.yanamix.datasource.api.DatasourceServerInfo(
            serverName = serverName?.trim()?.takeIf { it.isNotBlank() },
            version = version?.trim()?.takeIf { it.isNotBlank() },
        )

    suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> {
        val client = runtime.client(request.serverUrl)
        val maskedUsername = request.username.take(3) + "***"
        runtime.logger?.log(
            LogLevel.Info,
            tag = embyLogTag,
            message = "用户认证请求: username=${maskedUsername}, serverUrl=${LogRedactor.redactUrl(request.serverUrl)}",
            context = embyLogContext(LogDomain.Server, "用户认证", null),
        )
        val result = client.send<EmbyAuthenticateByNameRequestDto, EmbyAuthenticationResultDto>(
            request = EmbyRequest.post(
                endpoint = EmbyEndpoint.authenticateByName,
                unauthorizedStrategy = EmbyUnauthorizedStrategy.AuthenticationFailed,
            ),
            body = EmbyAuthenticateByNameRequestDto(
                username = request.username,
                password = request.password,
            ),
        )
        return when (result) {
            is DatasourceResult.Success -> {
                runtime.logger?.log(
                    LogLevel.Info,
                    tag = embyLogTag,
                    message = "认证成功: username=${maskedUsername}, userId=${LogRedactor.maskIdentifier(result.value.user?.id)}",
                    context = embyLogContext(LogDomain.Server, "用户认证", null),
                )
                result.value.toSession(request.serverId, request.serverUrl)
            }
            is DatasourceResult.Failure -> result
        }
    }

    suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> {
        val token = session.accessToken
            ?: return DatasourceResult.Failure(DatasourceError.InvalidSession("Missing Emby access token."))
        val client = runtime.client(session.serverUrl)
        runtime.logger?.log(
            LogLevel.Info,
            tag = embyLogTag,
            message = "恢复会话: userId=${LogRedactor.maskIdentifier(session.user.id.value)}, serverUrl=${LogRedactor.redactUrl(session.serverUrl)}",
            context = embyLogContext(LogDomain.Server, "恢复会话", session),
        )
        val result = client.send<EmbySystemInfoDto>(
            request = EmbyRequest.get(EmbyEndpoint.systemInfo),
            authContext = EmbyAuthContext(
                userId = session.user.id,
                accessToken = token,
            ),
        )
        return when (result) {
            is DatasourceResult.Success -> {
                runtime.logger?.log(
                    LogLevel.Info,
                    tag = embyLogTag,
                    message = "会话恢复成功: serverName=${result.value.serverName}",
                    context = embyLogContext(LogDomain.Server, "恢复会话", session),
                )
                DatasourceResult.Success(
                    session.copy(
                        authState = DatasourceAuthState.Authenticated,
                        serverInfo = result.value.toDatasourceServerInfo(),
                    ),
                )
            }
            is DatasourceResult.Failure -> result
        }
    }

    suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> {
        val token = session.accessToken
            ?: return DatasourceResult.Success(Unit)
        val client = runtime.client(session.serverUrl)
        runtime.logger?.log(
            LogLevel.Info,
            tag = embyLogTag,
            message = "用户登出: userId=${LogRedactor.maskIdentifier(session.user.id.value)}",
            context = embyLogContext(LogDomain.Server, "用户登出", session),
        )
        return client.sendUnit(
            request = EmbyRequest.post(EmbyEndpoint.sessionsLogout),
            authContext = EmbyAuthContext(
                userId = session.user.id,
                accessToken = token,
            ),
        )
    }

    private fun EmbyAuthenticationResultDto.toSession(
        serverId: ServerId,
        serverUrl: String,
    ): DatasourceResult<DatasourceAuthSession> {
        val token = accessToken
            ?: return DatasourceResult.Failure(DatasourceError.ResponseFailure("Emby authentication response is missing AccessToken."))
        val userId = user?.id
            ?: sessionInfo?.userId
            ?: return DatasourceResult.Failure(DatasourceError.ResponseFailure("Emby authentication response is missing user id."))
        // 缺 SessionInfo.Id 时如实为缺失；不以 token 冒充（它会随服务器记录写进普通设置）。
        val sessionId = sessionInfo?.id
        val displayName = user?.name ?: userId
        return DatasourceResult.Success(
            DatasourceAuthSession(
                sessionId = sessionId,
                serverId = serverId,
                serverUrl = serverUrl,
                user = DatasourceUser(
                    id = UserId(userId),
                    displayName = displayName,
                ),
                authState = DatasourceAuthState.Authenticated,
                accessToken = token,
            ),
        )
    }
}
