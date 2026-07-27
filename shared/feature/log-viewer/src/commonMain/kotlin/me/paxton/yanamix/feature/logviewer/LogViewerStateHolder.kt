package me.paxton.yanamix.feature.logviewer

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogStorage

class LogViewerStateHolder(
    private val logStorage: LogStorage,
) {
    private val _state = MutableStateFlow<LogViewerUiState>(LogViewerUiState.Loading)
    val state: StateFlow<LogViewerUiState> = _state.asStateFlow()

    suspend fun load() {
        _state.value = LogViewerUiState.Loading
        try {
            val logs = logStorage.readRecentLogs(maxCount = 2000, minLevel = null)
            val totalCount = logStorage.getLogCount()
            _state.value = LogViewerUiState.Content(
                logs = logs,
                totalCount = totalCount,
                filterLevel = null,
            )
        } catch (e: Exception) {
            _state.value = LogViewerUiState.Error(e.message ?: "Unknown error")
        }
    }

    suspend fun filterByLevel(level: LogLevel?) {
        val currentState = _state.value as? LogViewerUiState.Content ?: return
        _state.value = currentState.copy(filterLevel = level)

        try {
            val logs = logStorage.readRecentLogs(maxCount = 2000, minLevel = level)
            _state.value = (_state.value as LogViewerUiState.Content).copy(logs = logs)
        } catch (e: Exception) {
            _state.value = LogViewerUiState.Error(e.message ?: "Unknown error")
        }
    }

    suspend fun clearLogs() {
        try {
            logStorage.clearAllLogs()
            load()
        } catch (e: Exception) {
            _state.value = LogViewerUiState.Error("Failed to clear logs: ${e.message}")
        }
    }
}

sealed interface LogViewerUiState {
    data object Loading : LogViewerUiState
    data class Content(
        val logs: List<LogEntry>,
        val totalCount: Long,
        val filterLevel: LogLevel?,
    ) : LogViewerUiState
    data class Error(val message: String) : LogViewerUiState
}
