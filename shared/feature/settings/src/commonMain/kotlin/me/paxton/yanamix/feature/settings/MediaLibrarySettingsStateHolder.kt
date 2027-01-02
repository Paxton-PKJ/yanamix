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
import me.paxton.yanamix.ui.foundation.i18n.OperationalErrorCode
import me.paxton.yanamix.ui.foundation.i18n.presentOperationalError

// UiState 就近定义在 StateHolder 文件（对齐 AppearanceStateHolder 的就近声明范式）。
data class MediaLibrarySettingsUiState(
    val quality: MediaImageQuality = MediaImageQuality.Default,
    val writeError: String? = null,
)

class MediaLibrarySettingsStateHolder(
    private val repository: SettingsRepository,
    private val scope: CoroutineScope,
    private val writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
) {
    constructor(
        repository: SettingsRepository,
        scope: CoroutineScope,
        logger: AppLogger?,
    ) : this(
        repository = repository,
        scope = scope,
        writeErrors = SettingsWriteErrors(logger = logger),
    )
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
                operation = "setMediaImageQuality",
                settingKey = "media_image_quality",
                settingValue = quality.name,
            ) { repository.setMediaImageQuality(quality) }
        }
    }

    fun clearWriteError() {
        _state.value = _state.value.copy(writeError = null)
    }

    private suspend fun persist(
        operation: String,
        settingKey: String,
        settingValue: String,
        write: suspend () -> Unit,
    ) {
        try {
            write()
            _state.value = _state.value.copy(writeError = null)
            writeErrors.reportInfo(
                tag = LogTag,
                operation = "settings_updated",
                message = "Updated setting $settingKey=$settingValue",
                domain = LogDomain.Library,
                extras = mapOf(
                    LogContext.EXTRA_SETTING_KEY to settingKey,
                    LogContext.EXTRA_SETTING_VALUE to settingValue,
                ),
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            writeErrors.logSanitizedWrite(LogTag, operation, error)
            _state.value = _state.value.copy(
                writeError = presentOperationalError(OperationalErrorCode.SettingsSaveFailed),
            )
        }
    }

    private companion object {
        const val LogTag = "MediaLibrarySettingsStateHolder"
    }
}
