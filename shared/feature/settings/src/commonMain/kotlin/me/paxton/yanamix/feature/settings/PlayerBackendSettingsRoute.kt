package me.paxton.yanamix.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import me.paxton.yanamix.data.player.PlayerBackendSettingsRepository

@Composable
fun PlayerBackendSettingsRoute(
    repository: PlayerBackendSettingsRepository,
) {
    val scope = rememberCoroutineScope()
    val holder = remember(repository) { PlayerBackendSettingsStateHolder(repository, scope) }
    val backend by holder.backend.collectAsState()
    PlayerBackendSettingsScreen(
        backend = backend,
        onBackendSelected = holder::select,
    )
}
