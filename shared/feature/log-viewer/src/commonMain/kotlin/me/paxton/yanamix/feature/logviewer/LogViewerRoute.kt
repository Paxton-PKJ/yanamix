package me.paxton.yanamix.feature.logviewer

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText

@Composable
fun LogViewerRoute(
    holder: LogViewerStateHolder,
    trailingActions: @Composable () -> Unit,
) {
    val state by holder.state.collectAsState()
    val scope = rememberCoroutineScope()

    // 首次加载已移至 Holder init 块，避免切换标签回到页面时因组合重入触发额外加载。
    // 暂停后切走再回来应保持静止画面，不应有任何加载闪烁。

    LogViewerScreen(
        state = state,
        onFilterLevelSelected = { level ->
            scope.launch {
                holder.filterByLevel(level)
            }
        },
        onClearLogs = {
            scope.launch {
                holder.clearLogs()
            }
        },
        trailingActions = trailingActions,
    )
}

@Composable
fun LogViewerTrailingActions(
    autoRefreshEnabled: Boolean,
    onToggleAutoRefresh: () -> Unit,
    onFilterLevelSelected: (LogLevel?) -> Unit,
    onClearLogs: () -> Unit,
    // 弹出为独立窗口（桌面独占）。null=当前端无此能力（Android / TV），按钮整体不显示，
    // 镜像「播放器后端子页」按能力显隐的既有口径。
    onDetachToWindow: (() -> Unit)? = null,
) {
    var showFilterMenu by remember { mutableStateOf(false) }

    Row {
        // 弹出独立窗口：置于首位，与「暂停 / 筛选 / 清空」这些页内操作区分开。
        if (onDetachToWindow != null) {
            IconButton(onClick = onDetachToWindow) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = localizedAppText(
                        simplifiedChinese = "弹出为独立窗口",
                        english = "Open in separate window",
                    ),
                )
            }
        }

        // 自动刷新暂停/启动按钮：开启时显示暂停图标（点击暂停），暂停时显示播放图标（点击恢复）。
        IconButton(onClick = onToggleAutoRefresh) {
            Icon(
                imageVector = if (autoRefreshEnabled) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (autoRefreshEnabled) {
                    localizedAppText("暂停自动刷新", "Pause auto-refresh")
                } else {
                    localizedAppText("开启自动刷新", "Resume auto-refresh")
                },
            )
        }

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
        IconButton(onClick = onClearLogs) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = "清空日志",
            )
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

private val LogLevel.icon: androidx.compose.ui.graphics.vector.ImageVector
    @Composable get() = when (this) {
        LogLevel.Verbose -> me.paxton.yanamix.ui.foundation.icon.MingCuteIcons.InformationLine
        LogLevel.Debug -> me.paxton.yanamix.ui.foundation.icon.MingCuteIcons.BugLine
        LogLevel.Info -> Icons.Default.Info
        LogLevel.Warning -> Icons.Default.Warning
        LogLevel.Error -> Icons.Default.Error
    }

private val LogLevel.color: androidx.compose.ui.graphics.Color
    @Composable get() = when (this) {
        LogLevel.Verbose -> androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
        LogLevel.Debug -> androidx.compose.material3.MaterialTheme.colorScheme.primary
        LogLevel.Info -> androidx.compose.material3.MaterialTheme.colorScheme.tertiary
        LogLevel.Warning -> androidx.compose.ui.graphics.Color(0xFFFFA726) // Orange
        LogLevel.Error -> androidx.compose.material3.MaterialTheme.colorScheme.error
    }
