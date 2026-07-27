package me.paxton.yanamix.feature.logviewer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.icon.MingCuteIcons

@Composable
fun LogViewerScreen(
    state: LogViewerUiState,
    onFilterLevelSelected: (LogLevel?) -> Unit,
    onClearLogs: () -> Unit,
) {
    var showFilterMenu by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
    ) {
        // 顶部工具栏
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "日志查看器",
                style = MaterialTheme.typography.headlineMedium,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // 筛选按钮
                Box {
                    IconButton(onClick = { showFilterMenu = true }) {
                        Icon(
                            imageVector = Icons.Default.FilterList,
                            contentDescription = "筛选日志等级",
                        )
                    }

                    DropdownMenu(
                        expanded = showFilterMenu,
                        onDismissRequest = { showFilterMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("全部") },
                            onClick = {
                                onFilterLevelSelected(null)
                                showFilterMenu = false
                            },
                        )
                        LogLevel.entries.forEach { level ->
                            DropdownMenuItem(
                                text = { Text(level.displayName) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = level.icon,
                                        contentDescription = null,
                                        tint = level.color,
                                    )
                                },
                                onClick = {
                                    onFilterLevelSelected(level)
                                    showFilterMenu = false
                                },
                            )
                        }
                    }
                }

                // 清空按钮
                IconButton(onClick = { showClearDialog = true }) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "清空日志",
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // 内容区域
        when (state) {
            is LogViewerUiState.Loading -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            is LogViewerUiState.Content -> {
                Text(
                    text = "共 ${state.totalCount} 条日志" +
                            (state.filterLevel?.let { " · 筛选：${it.displayName}" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(8.dp))

                if (state.logs.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "暂无日志",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(state.logs, key = { index, log -> "log-$index-${log.timestamp}" }) { _, log ->
                            LogEntryCard(log)
                        }
                    }
                }
            }

            is LogViewerUiState.Error -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Error,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.error,
                        )
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }

    if (showClearDialog) {
        YanamixDialog(
            onDismissRequest = { showClearDialog = false },
            title = "清空日志",
            confirmButton = {
                YanamixDialogActions(
                    primaryText = "确认清空",
                    onPrimaryClick = {
                        showClearDialog = false
                        onClearLogs()
                    },
                    dismissText = "取消",
                    onDismissClick = { showClearDialog = false },
                )
            },
        ) {
            Text("确定要清空所有日志吗？此操作不可撤销。")
        }
    }
}

@Composable
private fun LogEntryCard(log: LogEntry) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // 第一行：等级图标 + 时间
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .background(log.level.color.copy(alpha = 0.2f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = log.level.icon,
                            contentDescription = null,
                            tint = log.level.color,
                            modifier = Modifier.size(16.dp),
                        )
                    }

                    Text(
                        text = log.level.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = log.level.color,
                    )
                }

                Text(
                    text = formatTimestamp(log.timestamp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 第二行：所属模块 + 操作目的
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 所属模块
                log.context?.component?.let { component ->
                    Text(
                        text = component,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .background(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(4.dp),
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }

                // 操作目的
                log.context?.operation?.let { operation ->
                    Text(
                        text = operation,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier
                            .background(
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                shape = RoundedCornerShape(4.dp),
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }

                // Tag (兜底显示,如果没有 context)
                if (log.context == null) {
                    Text(
                        text = log.tag,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .background(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(4.dp),
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }

            // 第三行：消息内容
            Text(
                text = log.message,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface,
            )

            // 异常信息（如果有）
            log.throwableMessage?.let { throwable ->
                Text(
                    text = throwable,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

private val LogLevel.displayName: String
    get() = when (this) {
        LogLevel.Verbose -> "详细"
        LogLevel.Debug -> "调试"
        LogLevel.Info -> "信息"
        LogLevel.Warning -> "警告"
        LogLevel.Error -> "错误"
    }

private val LogLevel.icon: ImageVector
    get() = when (this) {
        LogLevel.Verbose -> MingCuteIcons.InformationLine
        LogLevel.Debug -> MingCuteIcons.BugLine
        LogLevel.Info -> Icons.Default.Info
        LogLevel.Warning -> Icons.Default.Warning
        LogLevel.Error -> Icons.Default.Error
    }

private val LogLevel.color: Color
    @Composable get() = when (this) {
        LogLevel.Verbose -> MaterialTheme.colorScheme.onSurfaceVariant
        LogLevel.Debug -> MaterialTheme.colorScheme.primary
        LogLevel.Info -> MaterialTheme.colorScheme.tertiary
        LogLevel.Warning -> Color(0xFFFFA726) // Orange
        LogLevel.Error -> MaterialTheme.colorScheme.error
    }

private fun formatTimestamp(timestamp: Long): String {
    // 使用简单的时间格式化，避免依赖 Java 平台特定 API
    val seconds = timestamp / 1000
    val millis = timestamp % 1000
    val hours = (seconds / 3600) % 24
    val minutes = (seconds / 60) % 60
    val secs = seconds % 60
    return String.format("%02d:%02d:%02d.%03d", hours, minutes, secs, millis)
}
