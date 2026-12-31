package me.paxton.yanamix.data.player

import kotlinx.coroutines.flow.Flow
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings

interface PlayerEngineSettingsRepository {
    suspend fun getSettings(): PlayerEngineSettings
    suspend fun setSettings(settings: PlayerEngineSettings)
    fun observeSettings(): Flow<PlayerEngineSettings>
}
