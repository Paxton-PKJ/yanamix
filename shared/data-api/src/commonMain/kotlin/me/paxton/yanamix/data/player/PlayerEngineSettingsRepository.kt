package me.paxton.yanamix.data.player

import kotlinx.coroutines.flow.Flow
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings

interface PlayerEngineSettingsRepository {
    suspend fun getSettings(): PlayerEngineSettings
    suspend fun setSettings(settings: PlayerEngineSettings)
    /** 在同一写入锁内读取最新值、变换并持久化；读取失败必须传播，不得用默认值覆盖原件。 */
    suspend fun updateSettings(transform: (PlayerEngineSettings) -> PlayerEngineSettings): PlayerEngineSettings
    fun observeSettings(): Flow<PlayerEngineSettings>
}
