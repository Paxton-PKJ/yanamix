package me.paxton.yanamix.feature.logviewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.file.canRevealDirectory
import me.paxton.yanamix.platform.api.file.revealDirectory
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import org.koin.compose.koinInject
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * 独立日志窗口的页面内容（ADR-0049）。
 *
 * 与主窗口内的 [LogViewerRoute] 共用同一份页面主体（含日志源切换器）与 [LogViewerTrailingActions]，
 * 差异只在窗口语义的外壳：这里没有「返回设置」（独立窗口无导航栈），改为自带标题行 + 置顶开关；
 * 窗口关闭由平台侧的原生关闭按钮处理，不在内容里放关闭按钮。
 *
 * 该窗口用的是**独立** Holder（弹出时主窗口的日志页条目已出栈、其 Holder 已释放），故暂停/筛选/源选择
 * 均与主窗口内页面互不影响。
 */
@Composable
fun DetachedLogViewerContent(
    holder: LogViewerStateHolder,
    alwaysOnTop: Boolean,
    onToggleAlwaysOnTop: () -> Unit,
    // null＝当前端无 mpv 日志源，窗口内不显示源切换器（与主窗口内页面同一口径）。
    mpvHolder: MpvLogViewerStateHolder? = null,
    onExportLogs: (() -> Unit)? = null,
    exportInProgress: Boolean = false,
    activeCaptureMinLevel: LogLevel? = null,
) {
    val autoRefreshEnabled by holder.autoRefreshEnabled.collectAsState()
    val mpvAutoRefreshEnabled by (mpvHolder?.autoRefreshEnabled ?: holder.autoRefreshEnabled)
        .collectAsState()
    val scope = rememberCoroutineScope()
    val snackbarManager = LocalAppSnackbarManager.current
    val gatedFilterToast = activeCaptureMinLevel?.let { minLevel ->
        val minLevelLabel = when (minLevel) {
            LogLevel.Verbose -> appStringResource(AppStrings.log_viewer_level_verbose)
            LogLevel.Debug -> appStringResource(AppStrings.log_viewer_level_debug)
            LogLevel.Info -> appStringResource(AppStrings.log_viewer_level_info)
            LogLevel.Warning -> appStringResource(AppStrings.log_viewer_level_warning)
            LogLevel.Error -> appStringResource(AppStrings.log_viewer_level_error)
        }
        appStringResource(AppStrings.log_viewer_filter_gated_toast, minLevelLabel)
    }
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    // 独立窗口自己记住源选择：它与主窗口内页面是两个 Holder、两套状态（见类注释），源选择同理不共享。
    var source by remember { mutableStateOf(LogViewerSource.App) }

    // 按源门控可见性：未选中的源停止重建视图（采集不受影响，始终在采）。
    // 窗口整体的开/关由壳层驱动；这里只在窗口存活期间按源细分，并在窗口关闭（内容离开组合）时兜底置否，
    // 否则被切走的那个源会保持 visible=true，在窗口关闭后继续跟着日志重建。
    LaunchedEffect(source, mpvHolder) {
        holder.setVisible(source == LogViewerSource.App)
        mpvHolder?.setVisible(source == LogViewerSource.Mpv)
    }
    DisposableEffect(mpvHolder) {
        onDispose {
            holder.setVisible(false)
            mpvHolder?.setVisible(false)
        }
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = appStringResource(AppStrings.log_viewer_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onToggleAlwaysOnTop) {
                        Icon(
                            imageVector = Icons.Default.PushPin,
                            contentDescription = appStringResource(
                                if (alwaysOnTop) {
                                    AppStrings.log_viewer_unpin_window
                                } else {
                                    AppStrings.log_viewer_pin_window
                                },
                            ),
                            tint = if (alwaysOnTop) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    // 顶栏操作按当前源分发：暂停/清空作用于正在看的那一路日志。
                    val mpvSelected = source == LogViewerSource.Mpv && mpvHolder != null
                    val onRevealLogDirectory: (() -> Unit)? = if (canRevealDirectory) {
                        val platformServices = koinInject<PlatformServices>()
                        val action: () -> Unit = {
                            scope.launch(Dispatchers.IO) {
                                revealDirectory(platformServices.fileSystem.directories.logs)
                            }
                        }
                        action
                    } else {
                        null
                    }
                    LogViewerTrailingActions(
                        autoRefreshEnabled = if (mpvSelected) mpvAutoRefreshEnabled else autoRefreshEnabled,
                        onToggleAutoRefresh = {
                            if (mpvSelected) mpvHolder!!.toggleAutoRefresh() else holder.toggleAutoRefresh()
                        },
                        onFilterLevelSelected = { level ->
                            scope.launch {
                                holder.filterByLevel(level)
                                if (level != null && activeCaptureMinLevel != null && level < activeCaptureMinLevel && gatedFilterToast != null) {
                                    snackbarManager?.show(
                                        AppSnackbarMessage(
                                            text = gatedFilterToast,
                                            severity = AppSnackbarSeverity.Info,
                                            dedupeKey = "log-viewer-capture-gated",
                                        ),
                                    )
                                }
                            }
                        },
                        onClearLogs = {
                            scope.launch {
                                if (mpvSelected) mpvHolder!!.clearLogs() else holder.clearLogs()
                            }
                        },
                        onCopyLogs = {
                            val text = if (mpvSelected) {
                                (mpvHolder?.state?.value as? MpvLogViewerUiState.Content)
                                    ?.let(::formatVisibleMpvLogsForClipboard)
                                    .orEmpty()
                            } else {
                                (holder.state.value as? LogViewerUiState.Content)
                                    ?.let(::formatVisibleAppLogsForClipboard)
                                    .orEmpty()
                            }
                            if (text.isNotEmpty()) {
                                clipboardManager.setText(AnnotatedString(text))
                            }
                        },
                        onExportLogs = onExportLogs,
                        exportInProgress = exportInProgress,
                        onRevealLogDirectory = onRevealLogDirectory,
                        showLevelFilter = !mpvSelected,
                        activeCaptureMinLevel = activeCaptureMinLevel,
                    )
                }
            }

            HorizontalDivider()

            // weight(1f) 而非 fillMaxSize()：Column 对非加权子项按**传入的**最大高度测量，不是剩余高度。
            // 用 fillMaxSize() 会让这个 Box 索要整窗高度，而它起始于标题行 + 分隔线之下（约 65dp），
            // 于是列表底部被顶到窗口之外——最后几行看不到也滚不出来，窗口越矮（下限 320dp）占比越大。
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                LogViewerRoute(
                    holder = holder,
                    trailingActions = {},
                    mpvHolder = mpvHolder,
                    source = source,
                    onSourceSelected = { source = it },
                    activeCaptureMinLevel = activeCaptureMinLevel,
                )
            }
        }
    }
}
