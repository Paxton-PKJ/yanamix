package me.paxton.yanamix.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository

@Composable
fun PlayerInteractionSettingsRoute(
    repository: PlayerInteractionSettingsRepository,
    writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
) {
    val scope = rememberCoroutineScope()
    val holder = remember(repository, writeErrors) {
        PlayerInteractionSettingsStateHolder(repository, scope, writeErrors)
    }
    val config by holder.config.collectAsState()
    PlayerInteractionSettingsScreen(
        config = config,
        onConfigChange = holder::update,
    )
}
