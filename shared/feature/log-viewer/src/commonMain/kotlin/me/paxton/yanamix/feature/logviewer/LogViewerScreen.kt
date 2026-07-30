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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.icon.MingCuteIcons

@Composable
fun LogViewerScreen(
    state: LogViewerUiState,
    onFilterLevelSelected: (LogLevel?) -> Unit,
    onClearLogs: () -> Unit,
    trailingActions: @Composable () -> Unit,
) {
    var showClearDialog by remember { mutableStateOf(false) }

    // 渲染顶栏按钮
    trailingActions()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
    ) {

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

                if (state.nodes.isEmpty()) {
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
                    // 展开态按稳定 id 记忆（traceId / requestId），跨重组与列表刷新保留。
                    val expandedOperations = remember { mutableStateMapOf<String, Boolean>() }
                    val expandedRequests = remember { mutableStateMapOf<String, Boolean>() }

                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            items = state.nodes,
                            key = { node ->
                                when (node) {
                                    is LogNode.Operation -> "op-${node.traceId}"
                                    is LogNode.Standalone -> "sa-${node.entry.traceId}-${node.entry.requestId}-${node.entry.timestamp}-${node.entry.message.hashCode()}"
                                }
                            },
                        ) { node ->
                            when (node) {
                                is LogNode.Operation -> OperationCard(
                                    node = node,
                                    expanded = expandedOperations[node.traceId] ?: false,
                                    onToggle = {
                                        expandedOperations[node.traceId] =
                                            !(expandedOperations[node.traceId] ?: false)
                                    },
                                    isRequestExpanded = { expandedRequests[it] ?: false },
                                    onToggleRequest = { rid ->
                                        expandedRequests[rid] = !(expandedRequests[rid] ?: false)
                                    },
                                )
                                is LogNode.Standalone -> LogEntryCard(node.entry)
                            }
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

/** 操作父节点卡片：可展开查看自身业务日志与其触发的 HTTP 请求（含重定向链）。 */
@Composable
private fun OperationCard(
    node: LogNode.Operation,
    expanded: Boolean,
    onToggle: () -> Unit,
    isRequestExpanded: (String) -> Boolean,
    onToggleRequest: (String) -> Unit,
) {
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
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 操作头部：两行。第一行 展开箭头 + 等级点 + 操作标题 + 时间（靠右）；
            // 第二行（缩进对齐标题）component + HTTP 标签/状态码 + 服务器名 + 计数。
            // 展开态不改变头部结构（本轮只优化折叠态可读性），展开内容仍在下方 if (expanded) 段。
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // 第一行：箭头 + 等级点 + 标题 + 时间
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (expanded) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = if (expanded) "收起" else "展开",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(node.maxLevel.color, CircleShape),
                    )
                    Text(
                        text = node.title,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = formatTimestamp(node.sortTimestamp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // 第二行：缩进对齐标题（箭头 20dp + 间距 8dp + 等级点 10dp + 间距 8dp = 46dp）。
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 46.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    node.component?.let { component ->
                        Text(
                            text = component,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }

                    // HTTP 标签 + 最终状态码：仅当操作含网络请求（finalHttpStatus 非空）时显示。
                    // 状态码着色规则复用 LogEntryCard：2xx 绿、3xx 橙、4xx/5xx 错误色。
                    node.finalHttpStatus?.let { statusText ->
                        val statusCode = statusText.toIntOrNull()
                        val statusColor = when {
                            statusCode == null -> MaterialTheme.colorScheme.onSurfaceVariant
                            statusCode in 200..299 -> Color(0xFF2E7D32) // Green
                            statusCode in 300..399 -> Color(0xFFFFA726) // Orange
                            else -> MaterialTheme.colorScheme.error
                        }
                        Text(
                            text = "HTTP $statusText",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = statusColor,
                            modifier = Modifier
                                .background(
                                    color = statusColor.copy(alpha = 0.15f),
                                    shape = RoundedCornerShape(4.dp),
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }

                    // 缓存标签（chip）：由缓存层 CachingMediaRepository 写入 extras[EXTRA_CACHE_RESULT]，
                    // 冒泡到操作节点。放在服务器名之前；折叠态即可见（本 Row 在 if (expanded) 之前），使用户
                    // 无需展开就能区分「命中缓存（新鲜/陈旧）」与「回源联网」。命中用中性柔和色（tertiary），
                    // 回源用强调色（primary）——回源不是错误，故不用错误色。不走缓存的操作 cacheResult 为 null，不显示。
                    node.cacheResult?.let { cacheResult ->
                        val (cacheLabel, cacheColor) = when (cacheResult) {
                            LogContext.CACHE_RESULT_HIT_FRESH ->
                                localizedAppText("命中缓存", "Cached") to MaterialTheme.colorScheme.tertiary
                            LogContext.CACHE_RESULT_HIT_STALE ->
                                localizedAppText("陈旧缓存·刷新中", "Stale · refreshing") to MaterialTheme.colorScheme.tertiary
                            LogContext.CACHE_RESULT_REFRESHED ->
                                localizedAppText("缓存已刷新", "Refreshed") to MaterialTheme.colorScheme.tertiary
                            else ->
                                localizedAppText("回源", "Network") to MaterialTheme.colorScheme.primary
                        }
                        Text(
                            text = cacheLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = cacheColor,
                            modifier = Modifier
                                .background(
                                    color = cacheColor.copy(alpha = 0.15f),
                                    shape = RoundedCornerShape(4.dp),
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }

                    // 服务器名：仅当拿得到（数据源层 session.serverInfo.serverName 非空）时显示。
                    node.serverName?.let { serverName ->
                        Text(
                            text = serverName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier
                                .background(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = RoundedCornerShape(4.dp),
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }

                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "${node.entryCount} 条",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (expanded) {
                node.children.forEach { child ->
                    when (child) {
                        is OperationChild.Log -> LogEntryCard(
                            log = child.entry,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                        is OperationChild.Request -> RequestGroupCard(
                            group = child.group,
                            expanded = isRequestExpanded(child.group.requestId),
                            onToggle = { onToggleRequest(child.group.requestId) },
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 请求子节点卡片：一次逻辑 HTTP 请求，可展开查看重定向跳转与最终响应（同一 requestId 的多条）。 */
@Composable
private fun RequestGroupCard(
    group: RequestGroup,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = if (expanded) "收起" else "展开",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(group.maxLevel.color, CircleShape),
                )
                Text(
                    text = "请求",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier
                        .background(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(4.dp),
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
                Text(
                    text = group.summary,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = if (expanded) Int.MAX_VALUE else 1,
                    modifier = Modifier.weight(1f),
                )
                if (group.entries.size > 1) {
                    Text(
                        text = "${group.entries.size} 跳",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (expanded) {
                group.entries.forEach { entry ->
                    LogEntryCard(
                        log = entry,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun LogEntryCard(log: LogEntry, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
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

                // HTTP 状态码标签（chip）：由 HttpSend 拦截器写入 extras[EXTRA_HTTP_STATUS]，
                // 与操作标签同层展示。按状态类别着色：2xx 成功、3xx 重定向、4xx/5xx 错误。
                log.context?.extras?.get(LogContext.EXTRA_HTTP_STATUS)?.let { statusText ->
                    val statusCode = statusText.toIntOrNull()
                    val statusColor = when {
                        statusCode == null -> MaterialTheme.colorScheme.onSurfaceVariant
                        statusCode in 200..299 -> Color(0xFF2E7D32) // Green
                        statusCode in 300..399 -> Color(0xFFFFA726) // Orange
                        else -> MaterialTheme.colorScheme.error
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = statusColor,
                        modifier = Modifier
                            .background(
                                color = statusColor.copy(alpha = 0.15f),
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
