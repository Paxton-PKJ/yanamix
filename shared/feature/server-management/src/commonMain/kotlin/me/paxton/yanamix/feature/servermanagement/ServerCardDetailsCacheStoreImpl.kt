package me.paxton.yanamix.feature.servermanagement

import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.server.serverCardDetailsCacheKey
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore

/**
 * 基于 SettingsStore 的服务器卡片详情缓存实现。
 *
 * 每个服务器独立存储一个 JSON，key 为 `server_card_details_cache_{serverId}`。
 */
class ServerCardDetailsCacheStoreImpl(
    private val settingsStore: SettingsStore,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val logger: AppLogger? = null,
) : ServerCardDetailsCacheStore {
    override suspend fun read(serverId: ServerId, expectedUserId: UserId): ServerCardDetailsCache? {
        val key = cacheKey(serverId)
        val jsonString = settingsStore.readString(key) ?: return null
        val decoded = try {
            json.decodeFromString<ServerCardDetailsCache>(jsonString)
        } catch (e: SerializationException) {
            // 仅对反序列化失败记录告警并清理损坏缓存；协程取消与存储 I/O 异常向上传播，避免误删有效缓存。
            logger?.log(
                LogLevel.Warning,
                TAG,
                "服务器卡片缓存解码失败，已清理损坏条目: serverId=${serverId.value}",
                cause = e,
                context = LogContext(domain = LogDomain.Server),
            )
            settingsStore.writeString(key, null)
            return null
        }
        return decoded.takeIf { it.userId != null && it.userId == expectedUserId.value }
    }

    override suspend fun write(cache: ServerCardDetailsCache) {
        val key = cacheKey(ServerId(cache.serverId))
        val jsonString = json.encodeToString(cache)
        settingsStore.writeString(key, jsonString)
    }

    override suspend fun delete(serverId: ServerId) {
        settingsStore.writeString(cacheKey(serverId), null)
    }

    suspend fun measureBytes(serverIds: Iterable<ServerId>): Long = serverIds.sumOf { serverId ->
        settingsStore.readString(cacheKey(serverId))?.encodeToByteArray()?.size?.toLong() ?: 0L
    }

    private fun cacheKey(serverId: ServerId): String =
        serverCardDetailsCacheKey(serverId)

    private companion object {
        const val TAG = "ServerCardDetailsCacheStoreImpl"
    }
}
