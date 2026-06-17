package me.paxton.yanamix.feature.servermanagement

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import me.paxton.yanamix.domain.server.ServerProfile

@Composable
fun ServerManagementRoute(
    holder: ServerManagementStateHolder,
    onServerActivated: (ServerProfile) -> Unit,
) {
    val state by holder.state.collectAsState()

    ServerManagementScreen(
        state = state,
        onRetry = { holder.retry() },
        onTestConnection = { url -> holder.testConnection(url) },
        onLogin = { url, username, password ->
            holder.login(url, username, password, onServerActivated)
        },
        onLogout = { server -> holder.logout(server) },
        onServerActivated = { server -> holder.activateServer(server, onServerActivated) },
    )
}
