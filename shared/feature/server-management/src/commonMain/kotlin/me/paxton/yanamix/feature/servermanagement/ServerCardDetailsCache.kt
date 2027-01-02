package me.paxton.yanamix.feature.servermanagement

import kotlinx.serialization.Serializable
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * 服务器卡片详情缓存模型。
 *
 * 每个服务器独立缓存其用户名、版本号、媒体数量与最后观看时间，避免每次进入页面都重新请求。
 * 缓存有效期为 1 天；发现过期时自动触发刷新。手动刷新立即更新并重置缓存时间戳。
 */
@Serializable
data class ServerCardDetailsCache(
    val serverId: String,
    val userId: String? = null,
    val username: String? = null,
    val serverVersion: String? = null,
    val movieCount: Int? = null,
    val seriesCount: Int? = null,
    val lastPlayedDate: Long? = null, // Instant.toEpochMilliseconds()
    val cachedAt: Long, // Instant.toEpochMilliseconds()
) {
    companion object {
        val CacheExpiration = 1.days

        fun isExpired(cachedAt: Instant, now: Instant): Boolean {
            return now - cachedAt >= CacheExpiration
        }
    }
}

/**
 * 服务器卡片详情缓存存储接口。
 *
 * 由 app-shell 注入具体实现（基于 SettingsStore 或专用 KV 存储）。
 */
interface ServerCardDetailsCacheStore {
    suspend fun read(serverId: ServerId, expectedUserId: UserId): ServerCardDetailsCache?
    suspend fun write(cache: ServerCardDetailsCache)
    suspend fun delete(serverId: ServerId)
}
