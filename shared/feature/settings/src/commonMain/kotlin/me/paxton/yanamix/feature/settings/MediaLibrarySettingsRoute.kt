package me.paxton.yanamix.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

@Composable
fun MediaLibrarySettingsRoute(holder: MediaLibrarySettingsStateHolder) {
    val state by holder.state.collectAsState()
    MediaLibrarySettingsScreen(
        state = state,
        onQualitySelected = holder::setMediaImageQuality,
        onDismissError = holder::clearWriteError,
    )
}
