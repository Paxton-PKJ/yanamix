package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.settings.MediaImageQuality
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel

// UiState 就近定义在 StateHolder 文件（对齐 AppearanceStateHolder 的就近声明范式）。
data class MediaLibrarySettingsUiState(
    val quality: MediaImageQuality = MediaImageQuality.Default,
    val writeError: String? = null,
)

class MediaLibrarySettingsStateHolder(
    private val repository: SettingsRepository,
    private val scope: CoroutineScope,
    private val logger: AppLogger? = null,
) {
    private val _state = MutableStateFlow(
        MediaLibrarySettingsUiState(
            quality = repository.mediaImageQuality.value,
        ),
    )
    val state: StateFlow<MediaLibrarySettingsUiState> = _state.asStateFlow()

    init {
        scope.launch {
            repository.mediaImageQuality.collect { quality ->
                _state.value = _state.value.copy(quality = quality)
            }
        }
    }

    fun setMediaImageQuality(quality: MediaImageQuality) {
        scope.launch {
            persist(
                settingKey = "media_image_quality",
                settingValue = quality.name,
            ) { repository.setMediaImageQuality(quality) }
        }
    }

    fun clearWriteError() {
        _state.value = _state.value.copy(writeError = null)
    }

    private suspend fun persist(
        settingKey: String,
        settingValue: String,
        write: suspend () -> Unit,
    ) {
        try {
            write()
            _state.value = _state.value.copy(writeError = null)
            logger?.log(
                level = LogLevel.Info,
                tag = LogTag,
                message = "Updated setting $settingKey=$settingValue",
                cause = null,
                context = LogContext(
                    domain = LogDomain.Library,
                    operation = "settings_updated",
                    extras = mapOf(
                        LogContext.EXTRA_SETTING_KEY to settingKey,
                        LogContext.EXTRA_SETTING_VALUE to settingValue,
                    ),
                ),
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            _state.value = _state.value.copy(writeError = error.message ?: error.toString())
        }
    }

    private companion object {
        const val LogTag = "MediaLibrarySettingsStateHolder"
    }
}
