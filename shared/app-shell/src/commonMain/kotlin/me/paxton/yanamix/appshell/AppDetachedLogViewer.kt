package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.CoroutineScope
import me.paxton.yanamix.feature.logviewer.DetachedLogViewerContent
import me.paxton.yanamix.feature.logviewer.LogViewerStateHolder
import me.paxton.yanamix.feature.logviewer.MpvLogViewerStateHolder
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevelController
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.ui.adaptive.AdaptiveScaffold
import me.paxton.yanamix.ui.adaptive.LocalInputMode
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore

/**
 * 日志查看器一处入口所需的两个数据源 Holder。
 *
 * 打包成一个对象是因为 `entryHolder` 按路由键唯一（一个条目只能存一个 Holder），而这两者本就同生命周期
 * ——同一条目作用域创建、随本页出栈一并释放。独立日志窗口沿用同一形态。
 *
 * [mpv] 为 null＝当前端没有 mpv 日志源（Android / TV，或宿主未接入采集），页面退化为纯应用日志视图。
 */
internal class LogViewerHolders(
    val app: LogViewerStateHolder,
    val mpv: MpvLogViewerStateHolder?,
)

internal class AppDetachedLogViewerState(
    val detachedState: MutableState<Boolean>,
    val focusRequestState: MutableState<Int>,
    val alwaysOnTopState: MutableState<Boolean>,
    val holder: Lazy<LogViewerHolders>?,
)

@Composable
internal fun rememberAppDetachedLogViewerState(
    appScope: CoroutineScope,
    logStorage: LogStorage?,
    mpvLogStore: MpvLogStore?,
    detachedWindowRenderer: DetachedWindowRenderer?,
    onFailure: (String, Throwable) -> Unit,
    appLogger: AppLogger? = null,
): AppDetachedLogViewerState {
    // 日志查看器「弹出为独立窗口」状态（ADR-0049）。仅在平台提供 detachedWindowRenderer 时可进入。
    //
    // 状态留在壳层而非平台层：壳层最多渲染一个独立日志窗口，故「单实例」由此天然成立，平台侧无需维护
    // 窗口注册表，也不会出现两处状态不一致。
    // - detached=true 时日志页不在主窗口栈内（弹出时已 goBack 回设置页），设置页入口改为「聚焦已有窗口」。
    // - 用户关闭独立窗口 = 收回：detached 置回 false，下次从设置进入又是主窗口内页面。
    val logViewerDetachedState = remember { mutableStateOf(false) }
    val logViewerDetached by logViewerDetachedState
    // 聚焦请求计数：设置页在已弹出时点日志查看器 → 自增 → 平台侧置前取焦（一次性动作，故用计数不用布尔）。
    val logViewerFocusRequestState = remember { mutableStateOf(0) }
    // 独立日志窗口置顶开关（窗口内可切换）。默认置顶——弹出独立窗口的核心诉求是「边操作应用边看日志」，
    // 不置顶会被主窗口盖住，等于没弹出。
    val logViewerAlwaysOnTopState = remember { mutableStateOf(true) }
    // 独立窗口内日志查看器的 Holder：独立于 nav.entryHolder（弹出时主窗口条目已出栈、其 Holder 被释放），
    // 故挂在 appScope 的子作用域上并显式并入页面归属，与 entryHolder 对其它页的处理一致（ADR-0048 决策 15）。
    //
    // 惰性创建：仅在**真正弹出过**窗口后才建。Holder 的 init 会立刻 load()（读 2000 条 + 建整棵树）并启动
    // 常驻订阅协程；无条件创建会让从未打开日志窗口的用户（以及根本没有该能力的 Android / TV）白付这份代价。
    // 一旦创建就保留（不随收回销毁），使反复弹出/收回不重复加载。
    //
    // SupervisorJob 而非直接复用 appScope 的 Job：与 entryHolder 同口径。若不隔离，此 Holder 内任一协程
    // 失败会顺着 appScope 取消**所有**页面 Holder，把局部故障放大成整个应用无响应。
    val detachedLogViewerScope = rememberHolderScope(
        appScope,
        "LogViewer",
        logStorage,
        mpvLogStore,
        detachedWindowRenderer,
        onFailure = onFailure,
    )
    val detachedLogViewerHolder = remember(detachedLogViewerScope) {
        if (logStorage == null || detachedWindowRenderer == null) {
            null
        } else {
            lazy {
                LogViewerHolders(
                    app = LogViewerStateHolder(
                        logStorage = logStorage,
                        scope = detachedLogViewerScope,
                        logger = appLogger,
                    ),
                    mpv = mpvLogStore?.let { store ->
                        MpvLogViewerStateHolder(
                            store = store,
                            scope = detachedLogViewerScope,
                            logger = appLogger,
                        )
                    },
                )
            }
        }
    }
    // 独立窗口存在期间即为可见（窗口自身就是它的可见性边界），与主窗口 currentRoute 无关——
    // 这样主窗口离开日志页不会连带停掉独立窗口的实时刷新。
    // 只在已弹出过（lazy 已初始化）时触碰，避免这个 effect 反倒把惰性创建变成饥饿创建。
    //
    // 窗口内的**按源**细分由 DetachedLogViewerContent 自己负责（源选择是它的内部状态）：这里只管
    // 「窗口开着没有」这一层，关窗时把两路都置否兜底。
    LaunchedEffect(logViewerDetached, detachedLogViewerHolder) {
        if (logViewerDetached || detachedLogViewerHolder?.isInitialized() == true) {
            detachedLogViewerHolder?.value?.app?.setVisible(logViewerDetached)
            if (!logViewerDetached) {
                detachedLogViewerHolder?.value?.mpv?.setVisible(false)
            }
        }
    }
    return AppDetachedLogViewerState(
        detachedState = logViewerDetachedState,
        focusRequestState = logViewerFocusRequestState,
        alwaysOnTopState = logViewerAlwaysOnTopState,
        holder = detachedLogViewerHolder,
    )
}

@Composable
internal fun AppDetachedLogViewerHost(
    state: AppDetachedLogViewerState,
    detachedWindowRenderer: DetachedWindowRenderer?,
    globalTheme: AppGlobalTheme,
    uiFormFactor: UiFormFactor,
    platformServices: PlatformServices? = null,
    platformDiagnosticsConfig: PlatformDiagnosticsConfig? = null,
    dataDiagnosticsConfig: DataDiagnosticsConfig? = null,
    networkState: NetworkState? = null,
    logStorage: LogStorage? = null,
    mpvLogStore: MpvLogStore? = null,
    logLevelController: LogLevelController? = null,
) {
    var logViewerDetached by state.detachedState
    val logViewerFocusRequest by state.focusRequestState
    var logViewerAlwaysOnTop by state.alwaysOnTopState
    val detachedLogViewerHolder = state.holder
    // 独立日志窗口始终使用全局色源，避免场景 seed 扩散到第二窗口（ADR-0049）。
    val globalScheme = globalTheme.colorScheme
    if (logViewerDetached && detachedWindowRenderer != null && detachedLogViewerHolder != null) {
        val detachedHolder = detachedLogViewerHolder.value
        val detachedTitle = appStringResource(AppStrings.app_shell_log_viewer_window_title)
        // remember 住 spec：DetachedWindowSpec 是 data class，同一份状态下重组产生相等实例即可让平台渲染器
        // 跳过重组。主题过渡期间 AppShell 会按帧重组，若不跳过，第二个窗口整棵内容树跟着每帧重建。
        //
        // 关键：key 用**派生 globalScheme 的那几个输入**，不能直接用 globalScheme 本身。
        // `ColorScheme` 未声明 equals（identity 比较）；即使当前按输入记忆，也继续以解析输入表达窗口主题
        // 的依赖，避免对象重建影响 spec 的保留语义。
        // 这几个输入都是稳定值（枚举 / 布尔 / Color value class），故同一主题状态下 key 集恒定。
        val detachedSpec = remember(
            detachedTitle,
            logViewerAlwaysOnTop,
            logViewerFocusRequest,
            detachedHolder,
            globalTheme.themeMode,
            globalTheme.systemInDark,
            globalTheme.seed,
            globalTheme.amoledBlack,
            uiFormFactor,
            logLevelController,
        ) {
            DetachedWindowSpec(
                title = detachedTitle,
                alwaysOnTop = logViewerAlwaysOnTop,
                focusRequest = logViewerFocusRequest,
                // 关闭独立窗口 = 收回。不自动跳回日志页：用户关窗的意图是「看完了」，
                // 而非「把它放回主窗口继续看」；下次从设置进入仍是主窗口内页面。
                onCloseRequest = { logViewerDetached = false },
            ) {
                YanamixTheme(colorScheme = globalScheme) {
                    val detachedSnackbarManager = remember { AppSnackbarManager() }
                    CompositionLocalProvider(LocalAppSnackbarManager provides detachedSnackbarManager) {
                        AdaptiveScaffold(
                            inputMode = LocalInputMode.current,
                            uiFormFactor = uiFormFactor,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .onKeyEvent { event ->
                                        event.type == KeyEventType.KeyDown &&
                                            event.key == Key.Escape &&
                                            detachedSnackbarManager.tryDismissCurrent()
                                    },
                            ) {
                                val exportController = if (
                                    platformServices != null &&
                                    platformDiagnosticsConfig != null &&
                                    dataDiagnosticsConfig != null &&
                                    networkState != null
                                ) {
                                    rememberDiagnosticBundleExportController(
                                        platformServices = platformServices,
                                        platformDiagnosticsConfig = platformDiagnosticsConfig,
                                        dataDiagnosticsConfig = dataDiagnosticsConfig,
                                        networkState = networkState,
                                        logStorage = logStorage,
                                        mpvLogStore = mpvLogStore,
                                        snackbarManager = detachedSnackbarManager,
                                    )
                                } else {
                                    null
                                }
                                val activeCaptureMinLevel = logLevelController?.minLevel?.collectAsState()?.value
                                DetachedLogViewerContent(
                                    holder = detachedHolder.app,
                                    alwaysOnTop = logViewerAlwaysOnTop,
                                    onToggleAlwaysOnTop = { logViewerAlwaysOnTop = !logViewerAlwaysOnTop },
                                    mpvHolder = detachedHolder.mpv,
                                    onExportLogs = if (exportController?.canExport == true) {
                                        exportController.export
                                    } else {
                                        null
                                    },
                                    exportInProgress = exportController?.exportInProgress == true,
                                    activeCaptureMinLevel = activeCaptureMinLevel,
                                )
                                if (exportController != null) {
                                    DiagnosticExportSavedDialogHost(exportController)
                                }
                                AppSnackbarHost(
                                    manager = detachedSnackbarManager,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(horizontal = spacingM, vertical = spacingM),
                                )
                            }
                        }
                    }
                }
            }
        }
        detachedWindowRenderer(detachedSpec)
    }
}
