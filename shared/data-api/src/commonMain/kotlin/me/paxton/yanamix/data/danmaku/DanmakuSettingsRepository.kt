package me.paxton.yanamix.data.danmaku

import kotlinx.coroutines.flow.Flow
import me.paxton.yanamix.danmaku.api.DanmakuConfig

interface DanmakuSettingsRepository {
    /** 读取当前弹幕配置；缺少初始配置返回默认值，解码失败、存储失败与取消均显式传播且不写回。 */
    suspend fun getConfig(): DanmakuConfig
    suspend fun setConfig(config: DanmakuConfig)
    /** 在同一写入锁内读取最新值、变换并持久化；读取失败必须传播，不得用展示默认值覆盖原件。 */
    suspend fun updateConfig(transform: (DanmakuConfig) -> DanmakuConfig): DanmakuConfig
    fun observeConfig(): Flow<DanmakuConfig>

    suspend fun getSources(): List<DanmakuSourceEntry>
    suspend fun setSources(sources: List<DanmakuSourceEntry>)
    suspend fun updateSources(transform: (List<DanmakuSourceEntry>) -> List<DanmakuSourceEntry>): List<DanmakuSourceEntry>
    fun observeSources(): Flow<List<DanmakuSourceEntry>>

    suspend fun isProviderEnabled(providerId: String): Boolean

    suspend fun getBlocklist(): List<BlocklistEntry>
    suspend fun setBlocklist(blocklist: List<BlocklistEntry>)
    suspend fun updateBlocklist(transform: (List<BlocklistEntry>) -> List<BlocklistEntry>): List<BlocklistEntry>
    fun observeBlocklist(): Flow<List<BlocklistEntry>>

    // 已导入弹幕字体列表（ADR-0035）。导入字体文件拷贝到 app 私有 fonts 目录，元数据（id/显示名/文件名）持久化。
    // DanmakuConfig.fontId 指向其中某条；resolve 失败时渲染层回退默认字体。
    suspend fun getFonts(): List<DanmakuFontEntry>
    suspend fun setFonts(fonts: List<DanmakuFontEntry>)
    suspend fun updateFonts(transform: (List<DanmakuFontEntry>) -> List<DanmakuFontEntry>): List<DanmakuFontEntry>
    fun observeFonts(): Flow<List<DanmakuFontEntry>>

    suspend fun getBinding(serverId: String, mediaId: String): String?
    suspend fun setBinding(serverId: String, mediaId: String, episodeId: String)

    companion object {
        // 内置弹弹play官方源条目（ADR-0032）：固定 providerId，无 address（用官方 baseUrl）。
        const val BUILTIN_DANDANPLAY_PROVIDER_ID = "dandanplay"
    }
}

data class DanmakuSourceEntry(
    val providerId: String,
    val name: String,
    val enabled: Boolean = true,
    val address: String? = null,
)

/**
 * 一个已导入的弹幕字体（ADR-0035）。
 *
 * - [id]：稳定唯一 id，用作 [me.paxton.yanamix.danmaku.api.DanmakuConfig.fontId] 引用与字体文件名前缀。
 * - [displayName]：在字体选择器中显示的名称（导入时从字体 name table 解析的 family name，读不到回退文件名）。
 * - [fileName]：字体文件在 app 私有 fonts 目录内的相对文件名（`$id.<原扩展名>`），由 RealDanmakuSettingsRepository
 *   连同 [DanmakuFontStore] 的文件拷贝一起写入/删除。
 */
data class DanmakuFontEntry(
    val id: String,
    val displayName: String,
    val fileName: String,
)

data class BlocklistEntry(
    val pattern: String,
    val isRegex: Boolean = false,
    val enabled: Boolean = true,
)
