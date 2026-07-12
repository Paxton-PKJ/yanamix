package me.paxton.yanamix.data.image

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

data class ServerImageAuth(
    val serverId: ServerId,
    val userId: UserId,
    val baseUrl: String,
    val token: String,
)

sealed interface ServerImageRequestResolution {
    data class Authenticated(val auth: ServerImageAuth) : ServerImageRequestResolution

    data object Public : ServerImageRequestResolution

    data class Unavailable(
        val serverId: ServerId,
        val userId: UserId?,
    ) : ServerImageRequestResolution
}

class ServerTokenResolver(
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun resolveAll(): List<ServerImageAuth> {
        val records = readRecords()
        return records.mapNotNull { record ->
            val userId = record.session?.userId?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val token = tokenStore.read(RealServerRepository.tokenKey(ServerId(record.id))) ?: return@mapNotNull null
            ServerImageAuth(
                serverId = ServerId(record.id),
                userId = UserId(userId),
                baseUrl = record.normalizedBaseUrl(),
                token = token,
            )
        }
    }

    suspend fun resolveRequest(url: String): ServerImageRequestResolution {
        val record = readRecords()
            .filter { url.belongsTo(it.normalizedBaseUrl()) }
            .maxByOrNull { it.normalizedBaseUrl().length }
            ?: return ServerImageRequestResolution.Public
        val serverId = ServerId(record.id)
        val userId = record.session?.userId?.takeIf(String::isNotBlank)?.let(::UserId)
        val token = tokenStore.read(RealServerRepository.tokenKey(serverId))
        if (userId == null || token == null) {
            return ServerImageRequestResolution.Unavailable(
                serverId = serverId,
                userId = userId,
            )
        }
        return ServerImageRequestResolution.Authenticated(
            ServerImageAuth(
                serverId = serverId,
                userId = userId,
                baseUrl = record.normalizedBaseUrl(),
                token = token,
            ),
        )
    }

    suspend fun tokenForUrl(url: String): String? =
        (resolveRequest(url) as? ServerImageRequestResolution.Authenticated)?.auth?.token

    suspend fun serverIdForUrl(url: String): ServerId? = when (val resolution = resolveRequest(url)) {
        is ServerImageRequestResolution.Authenticated -> resolution.auth.serverId
        is ServerImageRequestResolution.Unavailable -> resolution.serverId
        ServerImageRequestResolution.Public -> null
    }

    private suspend fun readRecords(): List<ServerRecordDto> {
        val raw = settingsStore.readString(SERVERS_KEY) ?: return emptyList()
        return json.decodeFromString(ServerRecordsDto.serializer(), raw).servers
    }

    private fun ServerRecordDto.normalizedBaseUrl(): String = baseUrl.trimEnd('/')

    private fun String.belongsTo(baseUrl: String): Boolean =
        this == baseUrl || startsWith("$baseUrl/") || startsWith("$baseUrl?")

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
    @SerialName("userId") val userId: String = "",
)
