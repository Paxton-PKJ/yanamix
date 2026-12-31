package me.paxton.yanamix.data.player

import kotlinx.coroutines.flow.Flow

/**
 * 播放器交互与界面配置的读写/观察契约。实现负责持久化（见 [RealPlayerInteractionSettingsRepository]）。
 * 契约与 [me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository] 的 config 部分同构：
 * [observeConfig] 首次发射当前值，之后每次 [setConfig] 触发重新发射。
 */
interface PlayerInteractionSettingsRepository {
    suspend fun getConfig(): PlayerInteractionConfig
    suspend fun setConfig(config: PlayerInteractionConfig)
    fun observeConfig(): Flow<PlayerInteractionConfig>
}
