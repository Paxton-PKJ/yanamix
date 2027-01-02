package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Dp
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.navigation.LocalAppNavigationEntry
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore
import me.paxton.yanamix.feature.logviewer.LogViewerRoute
import me.paxton.yanamix.feature.logviewer.LogViewerTrailingActions
import me.paxton.yanamix.feature.logviewer.LogViewerSource
import me.paxton.yanamix.feature.logviewer.LogViewerStateHolder
import me.paxton.yanamix.feature.logviewer.LogViewerUiState
import me.paxton.yanamix.feature.logviewer.MpvLogViewerStateHolder
import me.paxton.yanamix.feature.logviewer.MpvLogViewerUiState
import me.paxton.yanamix.feature.logviewer.formatVisibleAppLogsForClipboard
import me.paxton.yanamix.feature.logviewer.formatVisibleMpvLogsForClipboard
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogLevelController
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.platform.api.network.NetworkState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.foundation.component.PageBackAction
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource
import me.paxton.yanamix.platform.api.file.canRevealDirectory
import me.paxton.yanamix.platform.api.file.revealDirectory
import androidx.compose.runtime.MutableState

@Composable
internal fun LogViewerEntryContent(
    logViewerDetachedState: MutableState<Boolean>,
    nav: AppNavigationState,
    padding: PaddingValues,
    navigationLayout: YanamixNavigationLayout,
    windowContentTopPadding: Dp,
    platformServices: PlatformServices,
    platformDiagnosticsConfig: PlatformDiagnosticsConfig,
    dataDiagnosticsConfig: DataDiagnosticsConfig,
    networkState: NetworkState,
    logStorage: LogStorage?,
    mpvLogStore: MpvLogStore?,
    snackbarManager: AppSnackbarManager,
    currentRouteState: State<AppRoute>,
    detachedWindowRenderer: DetachedWindowRenderer?,
    logLevelController: LogLevelController? = null,
    appLogger: AppLogger? = null,
) {
    val currentRoute by currentRouteState
    var logViewerDetached by logViewerDetachedState
    // 两个数据源的 Holder 共用同一条目作用域：entryHolder 按路由键唯一，且两者本就同
    // 生命周期（随本页出栈一并释放），没有理由拆成两个条目。
    val holders = nav.entryHolder(LocalAppNavigationEntry.current) { scope ->
        logStorage?.let { storage ->
            LogViewerHolders(
                app = LogViewerStateHolder(
                    logStorage = storage,
                    scope = scope,
                    logger = appLogger,
                ),
                // mpvLogStore 为 null（Android / TV，或宿主未接入采集）时为 null，页面
                // 退化为纯应用日志视图、不显示源切换器——即"不支持 mpv 的端不受影响"。
                mpv = mpvLogStore?.let { store ->
                    MpvLogViewerStateHolder(store = store, scope = scope, logger = appLogger)
                },
            )
        } ?: throw IllegalStateException("LogStorage not available")
    }
    val holder = holders.app
    val mpvHolder = holders.mpv
    // 当前查看的日志源。留在本层而不是塞进某个 Holder：顶栏（在页面主体之外渲染）也要按
    // 它决定暂停/清空打向哪个 Holder，两处必须读同一个值。
    var logSource by remember { mutableStateOf(LogViewerSource.App) }
    val mpvSelected = mpvHolder != null && logSource == LogViewerSource.Mpv
    // 可见性边界门控（ADR-0041）：日志页为当前路由时置可见，离开时置不可见。
    // Holder 的实时刷新订阅由此门控——仅在"开启 且 可见"时订阅，切走页面后台即停。
    // 修复"暂停点击后切走页面时未生效、仍在后台刷新"的问题（暂停状态与可见性正交）。
    //
    // 再按源细分：未选中的那一路停止重建视图（采集不停，见 MpvLogViewerStateHolder 类注释）。
    // 否则切到 mpv 后应用日志侧仍在每 150ms 重读 2000 条并重建整棵树，白付一份代价。
    LaunchedEffect(currentRoute, logSource, mpvHolder) {
        val onLogPage = currentRoute == AppRoute.LogViewer
        holder.setVisible(onLogPage && logSource == LogViewerSource.App)
        mpvHolder?.setVisible(onLogPage && logSource == LogViewerSource.Mpv)
    }
    val scope = rememberCoroutineScope()
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    val copiedToast = appStringResource(AppStrings.log_viewer_copied_toast)
    val activeCaptureMinLevel = logLevelController?.minLevel?.collectAsState()?.value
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
    val exportController = rememberDiagnosticBundleExportController(
        platformServices = platformServices,
        platformDiagnosticsConfig = platformDiagnosticsConfig,
        dataDiagnosticsConfig = dataDiagnosticsConfig,
        networkState = networkState,
        logStorage = logStorage,
        mpvLogStore = mpvLogStore,
        snackbarManager = snackbarManager,
    )
    // 弹出为独立窗口（ADR-0049）：仅平台提供渲染器时可用（桌面）。弹出后主窗口退回设置页
    // ——同一份日志同时在两处渲染没有意义，且页面留在栈里会让「再点设置入口」的语义变含混。
    val onDetachToWindow: (() -> Unit)? = if (detachedWindowRenderer != null) {
        {
            // 先显式停掉本页 Holder 的订阅，再弹出 + 出栈。
            //
            // 不能只靠上面的 LaunchedEffect(currentRoute)：goBack() 会把本条目弹出，
            // 那个 effect 就在被弹出的组合内、随之取消而不会以新路由重跑，故 _visible 会
            // 留在 true；而 disposeEntry 为了保住 pop 动画又延迟 400ms 才取消其作用域。
            // 期间两个 Holder 各持一份 changes 订阅、各自重读 2000 条重建整棵树——正是
            // 上面注释声称已修掉的那类「离开日志页后仍在后台刷新」。
            holder.setVisible(false)
            mpvHolder?.setVisible(false)
            logViewerDetached = true
            nav.goBack()
        }
    } else {
        null
    }
    PageBackAction(
        backLabel = appStringResource(AppStrings.app_shell_back_to_settings),
        onBack = { nav.goBack() },
        layout = navigationLayout,
        contentPadding = padding,
        contentTopInset = windowContentTopPadding,
        title = appStringResource(AppStrings.app_shell_log_viewer_window_title),
        trailingAction = { buttonTint ->
            val autoRefreshEnabled by holder.autoRefreshEnabled.collectAsState()
            val mpvAutoRefreshEnabled by
                (mpvHolder?.autoRefreshEnabled ?: holder.autoRefreshEnabled)
                    .collectAsState()
            LogViewerTrailingActions(
                autoRefreshEnabled = if (mpvSelected) {
                    mpvAutoRefreshEnabled
                } else {
                    autoRefreshEnabled
                },
                onToggleAutoRefresh = {
                    if (mpvSelected) {
                        mpvHolder?.toggleAutoRefresh()
                    } else {
                        holder.toggleAutoRefresh()
                    }
                },
                onFilterLevelSelected = { level ->
                    scope.launch {
                        holder.filterByLevel(level)
                        if (level != null && activeCaptureMinLevel != null && level < activeCaptureMinLevel && gatedFilterToast != null) {
                            snackbarManager.show(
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
                        if (mpvSelected) mpvHolder?.clearLogs() else holder.clearLogs()
                    }
                },
                onCopyLogs = {
                    val text = if (mpvSelected) {
                        val mpvState = mpvHolder?.state?.value as? MpvLogViewerUiState.Content
                        mpvState?.let(::formatVisibleMpvLogsForClipboard).orEmpty()
                    } else {
                        val appState = holder.state.value as? LogViewerUiState.Content
                        appState?.let(::formatVisibleAppLogsForClipboard).orEmpty()
                    }
                    if (text.isNotEmpty()) {
                        clipboardManager.setText(AnnotatedString(text))
                        scope.launch {
                            snackbarManager.show(
                                AppSnackbarMessage(
                                    text = copiedToast,
                                    severity = AppSnackbarSeverity.Success,
                                    dedupeKey = "log-viewer-copied",
                                ),
                            )
                        }
                    }
                },
                onExportLogs = if (exportController.canExport) {
                    exportController.export
                } else {
                    null
                },
                exportInProgress = exportController.exportInProgress,
                onDetachToWindow = onDetachToWindow,
                onRevealLogDirectory = if (canRevealDirectory) {
                    val action: () -> Unit = {
                        scope.launch(Dispatchers.IO) {
                            revealDirectory(platformServices.fileSystem.directories.logs)
                        }
                    }
                    action
                } else {
                    null
                },
                // mpv 的等级筛选是页内 chip（与模块筛选同形态），顶栏不再重复给一个下拉。
                showLevelFilter = !mpvSelected,
                activeCaptureMinLevel = activeCaptureMinLevel,
            )
        },
    ) { backAwarePadding ->
        Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
            LogViewerRoute(
                holder = holder,
                trailingActions = {},
                mpvHolder = mpvHolder,
                source = logSource,
                onSourceSelected = { logSource = it },
                activeCaptureMinLevel = activeCaptureMinLevel,
            )
            DiagnosticExportSavedDialogHost(exportController)
        }
    }
}
