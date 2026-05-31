package me.paxton.yanamix.feature.servermanagement

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.ServerProfile

@Composable
fun ServerManagementRoute(
    serverRepo: ServerRepository,
    onServerActivated: (ServerProfile) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val holder = remember(serverRepo) {
        ServerManagementStateHolder(serverRepo, scope)
    }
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
