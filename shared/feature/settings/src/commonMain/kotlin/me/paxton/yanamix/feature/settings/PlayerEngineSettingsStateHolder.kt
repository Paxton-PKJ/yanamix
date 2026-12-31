package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

class PlayerEngineSettingsStateHolder(
    private val repository: PlayerEngineSettingsRepository,
    scope: CoroutineScope,
    writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
) {
    private val holder = SerializedSettingsStateHolder(
        initialValue = PlayerEngineSettings(),
        scope = scope,
        writeErrors = writeErrors,
        tag = "PlayerEngineSettingsStateHolder",
        readOperation = "getSettings",
        load = repository::getSettings,
        persist = repository::updateSettings,
    )
    val settings: StateFlow<PlayerEngineSettings> get() = holder.state

    fun setEnhancementMode(mode: VideoEnhancementMode) = update { it.copy(videoEnhancementMode = mode) }

    fun setMpvOptionsText(text: String) = update { it.copy(mpvOptionsText = text) }

    private fun update(transform: (PlayerEngineSettings) -> PlayerEngineSettings) {
        holder.update("setSettings", transform)
    }
}
