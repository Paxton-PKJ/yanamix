package me.paxton.yanamix.feature.logviewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.theme.semanticColors
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * 日志查看器页面主体。
 *
 * 两个数据源（应用日志 / mpv 后端日志）在同一页面内切换，而不是各开一个页面——它们是同一件事
 * （「看日志」）的两个视角，共用顶栏的暂停/清空/弹出窗口，分成两页会让这些操作重复三份。
 *
 * @param mpvHolder mpv 日志视图的状态持有者。**null＝当前端没有 mpv 后端日志源**（Android / TV，或宿主未
 * 接入采集），此时整个切换器不显示、页面行为与接入前完全一致。
 * @param source 当前选中的源。由调用方持有：顶栏（在本组件之外渲染）也要按它决定操作打向哪个 Holder。
 */
@Composable
fun LogViewerRoute(
    holder: LogViewerStateHolder,
    trailingActions: @Composable () -> Unit,
    mpvHolder: MpvLogViewerStateHolder? = null,
    source: LogViewerSource = LogViewerSource.App,
    onSourceSelected: (LogViewerSource) -> Unit = {},
    activeCaptureMinLevel: LogLevel? = null,
) {
    // 首次加载已移至 Holder init 块，避免切换标签回到页面时因重组重入触发额外加载。
    // 暂停后切走再回来应保持静止画面，不应有任何加载闪烁。

    Column(modifier = Modifier.fillMaxSize()) {
        if (mpvHolder != null) {
            LogViewerSourceTabs(source = source, onSourceSelected = onSourceSelected)
        }
        // weight(1f) 而非 fillMaxSize()：Column 对非加权子项按**传入的**最大高度测量，用 fillMaxSize()
        // 会让内容索要整页高度而它起始于切换器之下，底部被顶到可视区外（DetachedLogViewerContent 里
        // 记录过同一个坑）。
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            when (source) {
                LogViewerSource.App -> AppLogViewerBody(
                    holder = holder,
                    trailingActions = trailingActions,
                    activeCaptureMinLevel = activeCaptureMinLevel,
                )
                LogViewerSource.Mpv -> if (mpvHolder != null) {
                    MpvLogViewerBody(holder = mpvHolder)
                } else {
                    // 理论不可达（无 mpvHolder 时切换器不显示，选中态无从变成 Mpv），但仍回落到应用日志
                    // 而不是抛异常或留空白页：日志查看器是排查工具，它自己先崩溃最没有价值。
                    AppLogViewerBody(
                        holder = holder,
                        trailingActions = trailingActions,
                        activeCaptureMinLevel = activeCaptureMinLevel,
                    )
                }
            }
        }
    }
}

@Composable
private fun AppLogViewerBody(
    holder: LogViewerStateHolder,
    trailingActions: @Composable () -> Unit,
    activeCaptureMinLevel: LogLevel? = null,
) {
    val state by holder.state.collectAsState()
    val scope = rememberCoroutineScope()
    LogViewerScreen(
        state = state,
        onFilterLevelSelected = { level -> scope.launch { holder.filterByLevel(level) } },
        trailingActions = trailingActions,
        onQueryChange = { query -> scope.launch { holder.setQuery(query) } },
        onToggleDomain = { domain -> scope.launch { holder.toggleDomain(domain) } },
        onClearDomainSelection = { scope.launch { holder.clearDomainSelection() } },
        onRetry = { scope.launch { holder.load() } },
        activeCaptureMinLevel = activeCaptureMinLevel,
    )
}

@Composable
private fun MpvLogViewerBody(holder: MpvLogViewerStateHolder) {
    val state by holder.state.collectAsState()
    val scope = rememberCoroutineScope()
    MpvLogViewerScreen(
        state = state,
        onQueryChange = { query -> scope.launch { holder.setQuery(query) } },
        onMinLevelSelected = { level -> scope.launch { holder.setMinLevel(level) } },
        onToggleModule = { prefix -> scope.launch { holder.toggleModule(prefix) } },
        onClearModuleSelection = { scope.launch { holder.clearModuleSelection() } },
        onRetry = { scope.launch { holder.load() } },
    )
}

/**
 * 日志源切换器。
 *
 * 用 [PrimaryTabRow] 而非 chip 或分段按钮：这是「同一屏的两个平级视图」，与项目里 `LibraryBrowserTabRow`、
 * 弹幕面板的用法同构；而 chip 在本页已被用作**筛选**词汇（mpv 侧的等级/模块 chip），源切换若也用 chip
 * 会与筛选混作一谈。用 `PrimaryTabRow` 而非已废弃的 `TabRow`（后者会产生弃用警告）。
 */
@Composable
private fun LogViewerSourceTabs(
    source: LogViewerSource,
    onSourceSelected: (LogViewerSource) -> Unit,
) {
    PrimaryTabRow(selectedTabIndex = LogViewerSource.entries.indexOf(source)) {
        LogViewerSource.entries.forEach { candidate ->
            Tab(
                selected = candidate == source,
                onClick = { onSourceSelected(candidate) },
                text = { Text(candidate.label) },
            )
        }
    }
}

private val LogViewerSource.label: String
    @Composable get() = when (this) {
        LogViewerSource.App -> appStringResource(AppStrings.log_viewer_source_app)
        // 不叫「后端日志」：当前项目里「后端」一词已被「播放器后端选择（mpv / MediaMP）」占用，
        // 直接写 mpv 才能一眼看出这里是哪一路日志。
        LogViewerSource.Mpv -> appStringResource(AppStrings.log_viewer_source_mpv)
    }

/**
 * 顶栏操作。四个控件按当前源分发到对应 Holder（由调用方绑定），故切换源后暂停/清空作用的都是当前视图。
 *
 * 清空不可撤销：点清空按钮先弹确认对话框，确认后才调用 [onClearLogs]。对话框与按钮放在一起，
 * 使主窗口页面与独立日志窗口两个入口都经过同一次确认。
 *
 * @param showLevelFilter 是否显示等级筛选下拉。mpv 源传 false——它的等级筛选与模块筛选同为页内 chip
 * （mpv 只有 5 档实际会到达，一行放得下，比"点开下拉再选"少一次交互），顶栏再放一个下拉会出现两个
 * 语义相同、值却各自独立的入口。
 */
@Composable
fun LogViewerTrailingActions(
    autoRefreshEnabled: Boolean,
    onToggleAutoRefresh: () -> Unit,
    onFilterLevelSelected: (LogLevel?) -> Unit,
    onClearLogs: () -> Unit,
    // 弹出为独立窗口（桌面独占）。null=当前端无此能力（Android / TV），按钮整体不显示，
    // 镜像「播放器后端子页」按能力显隐的既有口径。
    onDetachToWindow: (() -> Unit)? = null,
    onRevealLogDirectory: (() -> Unit)? = null,
    onCopyLogs: (() -> Unit)? = null,
    onExportLogs: (() -> Unit)? = null,
    exportInProgress: Boolean = false,
    showLevelFilter: Boolean = true,
    activeCaptureMinLevel: LogLevel? = null,
) {
    var showFilterMenu by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }

    Row {
        // 弹出独立窗口：置于首位，与「暂停 / 筛选 / 清空」这些页内操作区分开。
        if (onDetachToWindow != null) {
            IconButton(onClick = onDetachToWindow) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = appStringResource(AppStrings.log_viewer_detach_window),
                )
            }
        }

        // 复制当前筛选后的脱敏日志
        if (onCopyLogs != null) {
            IconButton(onClick = onCopyLogs) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = appStringResource(AppStrings.log_viewer_copy_logs),
                )
            }
        }

        // 导出脱敏诊断日志包
        if (onExportLogs != null) {
            IconButton(onClick = onExportLogs, enabled = !exportInProgress) {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = appStringResource(AppStrings.log_viewer_export_bundle),
                )
            }
        }

        // 打开日志目录：页外动作，放在「弹出独立窗口」之后、「暂停自动刷新」之前
        if (onRevealLogDirectory != null) {
            IconButton(onClick = onRevealLogDirectory) {
                Icon(
                    imageVector = Icons.Outlined.FolderOpen,
                    contentDescription = appStringResource(AppStrings.log_viewer_open_folder),
                )
            }
        }

        // 自动刷新暂停/启动按钮：开启时显示暂停图标（点击暂停），暂停时显示播放图标（点击恢复）。
        IconButton(onClick = onToggleAutoRefresh) {
            Icon(
                imageVector = if (autoRefreshEnabled) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = appStringResource(
                    if (autoRefreshEnabled) {
                        AppStrings.log_viewer_pause_refresh
                    } else {
                        AppStrings.log_viewer_resume_refresh
                    },
                ),
            )
        }

        // 筛选按钮
        if (showLevelFilter) {
            Box {
                IconButton(onClick = { showFilterMenu = true }) {
                    Icon(
                        imageVector = Icons.Default.FilterList,
                        contentDescription = appStringResource(AppStrings.log_viewer_filter_level_cd),
                    )
                }

                DropdownMenu(
                    expanded = showFilterMenu,
                    onDismissRequest = { showFilterMenu = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(appStringResource(AppStrings.log_viewer_filter_all)) },
                        onClick = {
                            onFilterLevelSelected(null)
                            showFilterMenu = false
                        },
                    )
                    LogLevel.entries.forEach { level ->
                        val isGated = activeCaptureMinLevel != null && level < activeCaptureMinLevel
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (isGated) {
                                        appStringResource(AppStrings.log_viewer_level_not_captured, level.displayName)
                                    } else {
                                        level.displayName
                                    },
                                )
                            },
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
        }

        // 清空按钮
        IconButton(onClick = { showClearDialog = true }) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = appStringResource(AppStrings.log_viewer_clear_logs),
            )
        }
    }

    if (showClearDialog) {
        YanamixDialog(
            onDismissRequest = { showClearDialog = false },
            title = appStringResource(AppStrings.log_viewer_clear_logs),
            confirmButton = {
                YanamixDialogActions(
                    primaryText = appStringResource(AppStrings.log_viewer_clear_confirm),
                    onPrimaryClick = {
                        showClearDialog = false
                        onClearLogs()
                    },
                    dismissText = appStringResource(AppStrings.common_cancel),
                    onDismissClick = { showClearDialog = false },
                )
            },
        ) {
            Text(appStringResource(AppStrings.log_viewer_clear_message))
        }
    }
}

private val LogLevel.displayName: String
    @Composable get() = when (this) {
        LogLevel.Verbose -> appStringResource(AppStrings.log_viewer_level_verbose)
        LogLevel.Debug -> appStringResource(AppStrings.log_viewer_level_debug)
        LogLevel.Info -> appStringResource(AppStrings.log_viewer_level_info)
        LogLevel.Warning -> appStringResource(AppStrings.log_viewer_level_warning)
        LogLevel.Error -> appStringResource(AppStrings.log_viewer_level_error)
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
        LogLevel.Info -> androidx.compose.material3.MaterialTheme.colorScheme.semanticColors.info
        LogLevel.Warning -> androidx.compose.material3.MaterialTheme.colorScheme.semanticColors.warning
        LogLevel.Error -> androidx.compose.material3.MaterialTheme.colorScheme.semanticColors.error
    }
