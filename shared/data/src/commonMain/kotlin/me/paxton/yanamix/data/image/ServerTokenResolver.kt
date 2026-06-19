package me.paxton.yanamix.data.image

import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.data.server.RealServerRepository
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

data class ServerImageAuth(
    val serverId: ServerId,
    val baseUrl: String,
    val token: String,
)

class ServerTokenResolver(
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun resolveAll(): List<ServerImageAuth> {
        val raw = settingsStore.readString(SERVERS_KEY) ?: return emptyList()
        val records = json.decodeFromString(ServerRecordsDto.serializer(), raw).servers
        return records.mapNotNull { record ->
            val token = tokenStore.read(RealServerRepository.tokenKey(ServerId(record.id))) ?: return@mapNotNull null
            ServerImageAuth(
                serverId = ServerId(record.id),
                baseUrl = record.baseUrl.trimEnd('/'),
                token = token,
            )
        }
    }

    suspend fun tokenForUrl(url: String): String? {
        val servers = resolveAll()
        return servers.find { url.startsWith(it.baseUrl) }?.token
    }

    suspend fun serverIdForUrl(url: String): ServerId? {
        val servers = resolveAll()
        return servers.find { url.startsWith(it.baseUrl) }?.serverId
    }

    private companion object {
        const val SERVERS_KEY = "emby.servers"
    }
}

@Serializable
private data class ServerRecordsDto(
    @SerialName("servers") val servers: List<ServerRecordDto> = emptyList(),
)

@Serializable
private data class ServerRecordDto(
    @SerialName("id") val id: String,
    @SerialName("baseUrl") val baseUrl: String,
    @SerialName("session") val session: SessionDto? = null,
)

@Serializable
private data class SessionDto(
    @SerialName("sessionId") val sessionId: String = "",
)
