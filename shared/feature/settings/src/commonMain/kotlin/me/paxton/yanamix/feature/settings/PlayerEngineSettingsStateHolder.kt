package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

class PlayerEngineSettingsStateHolder(
    private val repository: PlayerEngineSettingsRepository,
    private val scope: CoroutineScope,
    private val writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
) {
    private val _settings = MutableStateFlow(PlayerEngineSettings())
    val settings: StateFlow<PlayerEngineSettings> = _settings.asStateFlow()

    init {
        scope.launch { _settings.value = repository.getSettings() }
    }

    fun setEnhancementMode(mode: VideoEnhancementMode) = update { it.copy(videoEnhancementMode = mode) }

    fun setMpvOptionsText(text: String) = update { it.copy(mpvOptionsText = text) }

    private fun update(transform: (PlayerEngineSettings) -> PlayerEngineSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        scope.launchSettingsWrite(writeErrors, "PlayerEngineSettingsStateHolder", "setSettings") {
            repository.setSettings(next)
        }
    }
}
