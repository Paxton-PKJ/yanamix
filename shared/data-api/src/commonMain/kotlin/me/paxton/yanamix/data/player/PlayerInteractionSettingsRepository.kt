package me.paxton.yanamix.data.player

import kotlinx.coroutines.flow.Flow

/**
 * 播放器交互与界面配置的读写/观察契约。实现负责持久化（见 [RealPlayerInteractionSettingsRepository]）。
 * 契约与 [me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository] 的 config 部分同构：
 * [observeConfig] 首次发射当前值，之后每次 [setConfig] 触发重新发射。
 */
interface PlayerInteractionSettingsRepository {
    /** 读取当前播放器交互配置；缺少初始配置返回默认值，解码失败、存储失败与取消均显式传播且不写回。 */
    suspend fun getConfig(): PlayerInteractionConfig
    suspend fun setConfig(config: PlayerInteractionConfig)
    /** 在同一写入锁内读取最新值、变换并持久化；读取失败必须传播，不得用展示默认值覆盖原件。 */
    suspend fun updateConfig(transform: (PlayerInteractionConfig) -> PlayerInteractionConfig): PlayerInteractionConfig
    fun observeConfig(): Flow<PlayerInteractionConfig>
}
