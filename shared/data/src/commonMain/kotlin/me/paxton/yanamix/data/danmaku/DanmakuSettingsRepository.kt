package me.paxton.yanamix.data.danmaku

import kotlinx.coroutines.flow.Flow
import me.paxton.yanamix.danmaku.api.DanmakuConfig

interface DanmakuSettingsRepository {
    suspend fun getConfig(): DanmakuConfig
    suspend fun setConfig(config: DanmakuConfig)
    fun observeConfig(): Flow<DanmakuConfig>

    suspend fun getSources(): List<DanmakuSourceEntry>
    suspend fun setSources(sources: List<DanmakuSourceEntry>)
    fun observeSources(): Flow<List<DanmakuSourceEntry>>

    suspend fun isProviderEnabled(providerId: String): Boolean

    suspend fun getBlocklist(): List<BlocklistEntry>
    suspend fun setBlocklist(blocklist: List<BlocklistEntry>)
    fun observeBlocklist(): Flow<List<BlocklistEntry>>

    suspend fun getBinding(serverId: String, mediaId: String): String?
    suspend fun setBinding(serverId: String, mediaId: String, episodeId: String)
}

data class DanmakuSourceEntry(
    val providerId: String,
    val name: String,
    val enabled: Boolean = true,
    val address: String? = null,
)

data class BlocklistEntry(
    val pattern: String,
    val isRegex: Boolean = false,
    val enabled: Boolean = true,
)
