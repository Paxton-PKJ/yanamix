package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.settings.MediaImageQuality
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
            persist("setMediaImageQuality") { repository.setMediaImageQuality(quality) }
        }
    }

    fun clearWriteError() {
        _state.value = _state.value.copy(writeError = null)
    }

    private suspend fun persist(operation: String, write: suspend () -> Unit) {
        try {
            write()
            _state.value = _state.value.copy(writeError = null)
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
