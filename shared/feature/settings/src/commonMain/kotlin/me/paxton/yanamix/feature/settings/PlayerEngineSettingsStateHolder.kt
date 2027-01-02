package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

class PlayerEngineSettingsStateHolder(
    private val repository: PlayerEngineSettingsRepository,
    scope: CoroutineScope,
    private val writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
) {
    private val holder = SerializedSettingsStateHolder(
        initialValue = PlayerEngineSettings(),
        scope = scope,
        writeErrors = writeErrors,
        tag = LogTag,
        readOperation = "getSettings",
        load = repository::getSettings,
        persist = repository::updateSettings,
    )
    val settings: StateFlow<PlayerEngineSettings> get() = holder.state

    fun setEnhancementMode(mode: VideoEnhancementMode) =
        update("video_enhancement_mode", mode.name) { it.copy(videoEnhancementMode = mode) }

    fun setMpvOptionsText(text: String) {
        val lineCount = if (text.isEmpty()) 0 else text.lines().size
        update("mpv_options", "lines=$lineCount,chars=${text.length}") { it.copy(mpvOptionsText = text) }
    }

    private fun update(
        settingKey: String,
        settingValue: String,
        transform: (PlayerEngineSettings) -> PlayerEngineSettings,
    ) {
        holder.update("setSettings", transform) {
            writeErrors.reportInfo(
                tag = LogTag,
                operation = "settings_updated",
                message = "Updated setting $settingKey=$settingValue",
                domain = LogDomain.Playback,
                extras = mapOf(
                    LogContext.EXTRA_SETTING_KEY to settingKey,
                    LogContext.EXTRA_SETTING_VALUE to settingValue,
                ),
            )
        }
    }

    private companion object {
        const val LogTag = "PlayerEngineSettingsStateHolder"
    }
}
