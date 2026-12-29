package me.paxton.yanamix.feature.servermanagement

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.platform.api.storage.SettingsStore

/**
 * 基于 SettingsStore 的服务器卡片详情缓存实现。
 *
 * 每个服务器独立存储一个 JSON，key 为 `server_card_details_cache_{serverId}`。
 */
class ServerCardDetailsCacheStoreImpl(
    private val settingsStore: SettingsStore,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : ServerCardDetailsCacheStore {
    override suspend fun read(serverId: ServerId): ServerCardDetailsCache? {
        val key = cacheKey(serverId)
        val jsonString = settingsStore.readString(key) ?: return null
        return try {
            json.decodeFromString(jsonString)
        } catch (e: Exception) {
            // 反序列化失败视为缓存无效，删除并返回 null
            settingsStore.writeString(key, null)
            null
        }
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
        "server_card_details_cache_${serverId.value}"
}
