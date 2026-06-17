package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixCard
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import kotlin.time.Duration.Companion.milliseconds

// Product requirement: short server-management loads should not flash a loading indicator
// during tab switches. This only delays the visual spinner; data loading and errors remain unchanged.
private val ServerManagementLoadingIndicatorDelay = 150.milliseconds

@Composable
fun ServerManagementScreen(
    state: ServerManagementUiState,
    onRetry: () -> Unit,
    onTestConnection: (String) -> Unit,
    onLogin: (String, String, String) -> Unit,
    onLogout: (ServerProfile) -> Unit,
    onServerActivated: (ServerProfile) -> Unit,
) {
    when (state) {
        is ServerManagementUiState.Loading -> LoadingState(
            message = "正在加载服务器…",
            visibilityDelay = ServerManagementLoadingIndicatorDelay,
        )
        is ServerManagementUiState.Error -> ErrorState(
            message = state.message,
            onRetry = onRetry,
        )
        is ServerManagementUiState.Content -> {
            ServerListContent(
                servers = state.servers,
                operation = state.operation,
                message = state.message,
                onTestConnection = onTestConnection,
                onLogin = onLogin,
                onLogout = onLogout,
                onServerActivated = onServerActivated,
            )
        }
    }
}

@Composable
private fun ServerListContent(
    servers: List<ServerProfile>,
    operation: ServerManagementOperation,
    message: String?,
    onTestConnection: (String) -> Unit,
    onLogin: (String, String, String) -> Unit,
    onLogout: (ServerProfile) -> Unit,
    onServerActivated: (ServerProfile) -> Unit,
) {
    var loginTarget by remember { mutableStateOf<ServerProfile?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "服务器管理",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            YanamixButton(
                text = "添加",
                onClick = { showAddDialog = true },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 16.dp),
            )
        }

        message?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        Spacer(Modifier.height(8.dp))

        if (servers.isEmpty()) {
            EmptyState(message = "没有已配置的服务器")
            return@Column
        }

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 16.dp),
        ) {
            items(servers, key = { it.id.value }) { server ->
                YanamixCard {
                    Column(modifier = Modifier.padding(4.dp)) {
                        Text(
                            text = server.name,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = server.baseUrl,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "类型: ${server.type.name}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            TextButton(onClick = { onLogout(server) }) {
                                Text("退出")
                            }
                            TextButton(onClick = { onServerActivated(server) }) {
                                Text("使用")
                            }
                            YanamixButton(
                                text = "登录",
                                onClick = { loginTarget = server },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        ServerLoginDialog(
            title = "添加 Emby 服务器",
            initialServerUrl = "",
            operation = operation,
            onDismiss = { showAddDialog = false },
            onTestConnection = onTestConnection,
            onLogin = { url, username, password ->
                showAddDialog = false
                onLogin(url, username, password)
            },
        )
    }

    loginTarget?.let { server ->
        ServerLoginDialog(
            title = "登录 ${server.name}",
            initialServerUrl = server.baseUrl,
            operation = operation,
            onDismiss = { loginTarget = null },
            onTestConnection = onTestConnection,
            onLogin = { url, username, password ->
                loginTarget = null
                onLogin(url, username, password)
            },
        )
    }
}

@Composable
private fun ServerLoginDialog(
    title: String,
    initialServerUrl: String,
    operation: ServerManagementOperation,
    onDismiss: () -> Unit,
    onTestConnection: (String) -> Unit,
    onLogin: (String, String, String) -> Unit,
) {
    var serverUrl by remember(initialServerUrl) { mutableStateOf(initialServerUrl) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val busy = operation != ServerManagementOperation.Idle

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("服务器地址") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("用户名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("密码") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = { onTestConnection(serverUrl) },
                    enabled = !busy,
                ) {
                    Text("测试连接")
                }
                Button(
                    onClick = { onLogin(serverUrl, username, password) },
                    enabled = !busy,
                ) {
                    Text("登录")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}
