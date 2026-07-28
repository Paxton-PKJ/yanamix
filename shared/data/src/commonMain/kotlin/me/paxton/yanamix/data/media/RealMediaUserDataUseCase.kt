package me.paxton.yanamix.data.media

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.toDomainError
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceServerInfo
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.WatchStateReport
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class RealMediaUserDataUseCase(
    private val datasource: MediaDatasource,
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
    private val dataChangeBus: DataChangeBus,
) : MediaUserDataUseCase {
    override suspend fun markWatched(ref: MediaRef): DomainResult<Unit> = writeWatchState(ref, WatchStatus.Watched)

    override suspend fun markUnwatched(ref: MediaRef): DomainResult<Unit> = writeWatchState(ref, WatchStatus.Unwatched)

    private suspend fun writeWatchState(
        ref: MediaRef,
        status: WatchStatus,
    ): DomainResult<Unit> = withStorageErrorMapping {
        val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        val reporter = datasource.playbackReporter(session)
            ?: return@withStorageErrorMapping DomainResult.Failure(
                DomainError.Unsupported("Datasource does not support manual watched state writes."),
            )
        when (
            val result = reporter.reportWatchState(
                WatchStateReport(
                    serverId = ref.serverId,
                    userId = session.user.id,
                    mediaId = ref.mediaId,
                    status = status,
                )
            )
        ) {
            is DatasourceResult.Success -> {
                // Notify off-screen pages (library continue-watching, favorites) after the write
                // succeeds so they re-read on next visible. Only the ref identity is published.
                dataChangeBus.emit(
                    DataChangeEvent.WatchedChanged(ref = ref, watched = status == WatchStatus.Watched),
                )
                DomainResult.Success(Unit)
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    private suspend fun readSession(serverId: ServerId): DatasourceAuthSession? {
        val raw = settingsStore.readString(serversKey) ?: return null
        val record = json.decodeFromString(UserDataServerRecordsDto.serializer(), raw).servers.find { it.id == serverId.value } ?: return null
        val session = record.session ?: return null
        val token = tokenStore.read(RealServerRepository.tokenKey(serverId)) ?: return null
        return DatasourceAuthSession(
            sessionId = session.sessionId,
            serverId = serverId,
            serverUrl = record.baseUrl,
            user = DatasourceUser(
                id = UserId(session.userId),
                displayName = session.userName,
            ),
            authState = DatasourceAuthState.Authenticated,
            accessToken = token,
            // 本地服务器记录的名称（含用户自定义名）与版本随 session 下传，供数据源层写入服务器名 extras
            // （日志查看器操作节点折叠态展示）。与其它 readSession 副本保持同样填充。
            serverInfo = DatasourceServerInfo(
                serverName = record.name,
                version = record.serverVersion,
            ),
        )
    }

    private suspend inline fun <T> withStorageErrorMapping(block: suspend () -> DomainResult<T>): DomainResult<T> = try {
        block()
    } catch (error: Throwable) {
        DomainResult.Failure(DomainError.ExternalFailure("Media user data storage failure.", error.message))
    }

    private fun <T> unauthorized(serverId: ServerId): DomainResult<T> = DomainResult.Failure(
        DomainError.Unauthorized("No active Emby session for server: ${serverId.value}"),
    )

    private companion object {
        const val serversKey = "emby.servers"

        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }
    }
}

@Serializable
private data class UserDataServerRecordsDto(
    @SerialName("servers") val servers: List<UserDataServerRecordDto> = emptyList(),
)

@Serializable
private data class UserDataServerRecordDto(
    @SerialName("id") val id: String,
    @SerialName("baseUrl") val baseUrl: String,
    @SerialName("name") val name: String? = null,
    @SerialName("serverVersion") val serverVersion: String? = null,
    @SerialName("session") val session: UserDataSessionRecordDto? = null,
)

@Serializable
private data class UserDataSessionRecordDto(
    @SerialName("sessionId") val sessionId: String,
    @SerialName("userId") val userId: String,
    @SerialName("userName") val userName: String,
)