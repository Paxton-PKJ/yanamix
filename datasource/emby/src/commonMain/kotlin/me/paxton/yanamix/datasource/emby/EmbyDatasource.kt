package me.paxton.yanamix.datasource.emby

import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.emby.dto.EmbyAuthenticateByNameRequestDto
import me.paxton.yanamix.datasource.emby.dto.EmbyAuthenticationResultDto
import me.paxton.yanamix.datasource.emby.dto.EmbyPublicSystemInfoDto
import me.paxton.yanamix.datasource.emby.dto.EmbySystemInfoDto
import me.paxton.yanamix.datasource.emby.http.EmbyAuthContext
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyEndpoint
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.EmbyRequest
import me.paxton.yanamix.datasource.emby.http.EmbyUnauthorizedStrategy
import me.paxton.yanamix.datasource.emby.http.get
import me.paxton.yanamix.datasource.emby.http.post
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.datasource.api.PlaybackCapability
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.platform.api.logging.AppLogger

internal class EmbyDatasource(
    private val clientProfile: EmbyClientProfile = EmbyClientProfile(
        deviceId = "yanamix-device",
        version = "0.1.0",
    ),
    private val logger: AppLogger? = null,
    private val clientFactory: (String, EmbyClientProfile, AppLogger?) -> EmbyHttpClient = { baseUrl, profile, appLogger ->
        EmbyHttpClient(
            rawBaseUrl = baseUrl,
            clientProfile = profile,
            ktorClient = EmbyHttpClient.createDefaultKtorClient(appLogger),
        )
    },
) : MediaDatasource {
    override val identity: DatasourceIdentity = DatasourceIdentity(
        id = DatasourceId("emby"),
        kind = DatasourceKind.MediaServer,
        displayName = "Emby",
    )

    override val capabilities: DatasourceCapabilities = DatasourceCapabilities(
        supportsConnectionTest = true,
        supportsSessionRestore = true,
        supportsSearch = false,
        supportsPlayback = PlaybackCapability.None,
        supportsPlaybackReporting = false,
    )

    override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> {
        val client = clientFactory(request.serverUrl, clientProfile, logger)
        return when (val result = client.send<EmbyPublicSystemInfoDto>(EmbyRequest.get(EmbyEndpoint.publicSystemInfo))) {
            is DatasourceResult.Success -> DatasourceResult.Success(Unit)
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

    override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> {
        val client = clientFactory(request.serverUrl, clientProfile, logger)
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
            is DatasourceResult.Success -> result.value.toSession(request.serverId, request.serverUrl)
            is DatasourceResult.Failure -> result
        }
    }

    override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> {
        val token = session.accessToken
            ?: return DatasourceResult.Failure(DatasourceError.InvalidSession("Missing Emby access token."))
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        val result = client.send<EmbySystemInfoDto>(
            request = EmbyRequest.get(EmbyEndpoint.systemInfo),
            authContext = EmbyAuthContext(
                userId = session.user.id,
                accessToken = token,
            ),
        )
        return when (result) {
            is DatasourceResult.Success -> DatasourceResult.Success(session.copy(authState = DatasourceAuthState.Authenticated))
            is DatasourceResult.Failure -> result
        }
    }

    override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> {
        val token = session.accessToken
            ?: return DatasourceResult.Success(Unit)
        val client = clientFactory(session.serverUrl, clientProfile, logger)
        return client.sendUnit(
            request = EmbyRequest.post(EmbyEndpoint.sessionsLogout),
            authContext = EmbyAuthContext(
                userId = session.user.id,
                accessToken = token,
            ),
        )
    }

    override suspend fun libraries(query: LibraryQuery): DatasourceResult<List<LibrarySummary>> =
        unsupported()

    override suspend fun latest(query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> =
        unsupported()

    override suspend fun browse(query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> =
        unsupported()

    override suspend fun search(query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> =
        unsupported()

    override suspend fun details(ref: MediaRef): DatasourceResult<MediaDetail> =
        unsupported()

    override suspend fun playback(ref: MediaRef): DatasourceResult<DatasourcePlayback> =
        unsupported()

    override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null

    private fun unsupported(): DatasourceResult.Failure =
        DatasourceResult.Failure(DatasourceError.Unsupported("Emby datasource is a placeholder and is not implemented yet."))

    private fun EmbyAuthenticationResultDto.toSession(
        serverId: ServerId,
        serverUrl: String,
    ): DatasourceResult<DatasourceAuthSession> {
        val token = accessToken
            ?: return DatasourceResult.Failure(DatasourceError.ResponseFailure("Emby authentication response is missing AccessToken."))
        val userId = user?.id
            ?: sessionInfo?.userId
            ?: return DatasourceResult.Failure(DatasourceError.ResponseFailure("Emby authentication response is missing user id."))
        val sessionId = sessionInfo?.id ?: token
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
