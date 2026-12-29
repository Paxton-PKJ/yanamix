package me.paxton.yanamix.appshell

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import me.paxton.yanamix.ui.foundation.component.LocalNavigationWorkObserver
import me.paxton.yanamix.ui.foundation.component.NavigationWorkStage
import me.paxton.yanamix.ui.foundation.component.ObserveNavigationComposition
import me.paxton.yanamix.ui.foundation.component.observeNavigationWork
import me.paxton.yanamix.appshell.image.AppImageRuntimeInput
import me.paxton.yanamix.appshell.image.appImageRuntimeOrSplash
import me.paxton.yanamix.appshell.image.rememberAppImageRuntimeOwner
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.navigation.AppNavigationEntry
import me.paxton.yanamix.appshell.navigation.appNavigationEntry
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.appshell.theme.AnimatedSceneTheme
import me.paxton.yanamix.data.image.ServerImageRequestResolution
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.domain.image.ImageRequestPolicy
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.data.sync.PendingOperationSynchronizer
import me.paxton.yanamix.data.sync.SyncQueueObserver
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.data.player.PlayerBackendSettingsRepository
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.data.playback.CachedPlaybackTracksSource
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.SeekPreviewProvider
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.IconPackRepository
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.data.aggregation.AggregateContentUseCase
import me.paxton.yanamix.data.aggregation.EvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.FindSameMediaAcrossServersUseCase
import me.paxton.yanamix.appshell.diagnostics.LibraryStartupProbe
import me.paxton.yanamix.feature.library.LibraryWorkloadDiagnostics
import me.paxton.yanamix.feature.player.LocalPlayerDiagnosticScenario
import me.paxton.yanamix.feature.player.PlayerRoute
import me.paxton.yanamix.videoplayer.ui.PlayerPageLockState
import me.paxton.yanamix.feature.servermanagement.ServerLoginDialog
import me.paxton.yanamix.feature.servermanagement.ServerManagementUiState
import me.paxton.yanamix.feature.servermanagement.ServerCardDetailsCacheStoreImpl
import me.paxton.yanamix.feature.settings.SettingsWriteErrors
import me.paxton.yanamix.feature.settings.launchSettingsWrite
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore
import me.paxton.yanamix.feature.logviewer.DetachedLogViewerContent
import me.paxton.yanamix.feature.logviewer.LogViewerStateHolder
import me.paxton.yanamix.feature.logviewer.MpvLogViewerStateHolder
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.platform.api.logging.pageScopeContextElement
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.data.cache.CacheCleaner
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.feature.synccenter.PendingOperationStoreSyncQueueActions
import me.paxton.yanamix.feature.synccenter.SyncCenterContent
import me.paxton.yanamix.feature.synccenter.SyncCenterStateHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path.Companion.toPath
import me.paxton.yanamix.ui.adaptive.AdaptiveScaffold
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalInputMode
import me.paxton.yanamix.ui.adaptive.LocalAdaptiveLayoutSize
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.adaptive.LocalIsTv
import me.paxton.yanamix.ui.adaptive.LocalLayoutProfile
import me.paxton.yanamix.ui.adaptive.LocalOrientationUi
import me.paxton.yanamix.ui.adaptive.LocalUiFormFactor
import me.paxton.yanamix.ui.adaptive.LocalWindowSizeClass
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationScaffold
import me.paxton.yanamix.ui.foundation.component.YanamixSideSheet
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationServerItem
import me.paxton.yanamix.ui.foundation.component.serverCardIconSource
import me.paxton.yanamix.ui.foundation.component.PageBackButton
import me.paxton.yanamix.ui.foundation.component.pageBackAvoidanceTop
import me.paxton.yanamix.ui.foundation.component.PortraitNavigationActionSize
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.image.FailedImageRegistry
import me.paxton.yanamix.ui.foundation.image.ImageLogScope
import me.paxton.yanamix.ui.foundation.image.ImageSourceIdentity
import me.paxton.yanamix.ui.foundation.image.ImageSourceIdentityResolver
import me.paxton.yanamix.ui.foundation.image.ImageSourceResolution
import me.paxton.yanamix.ui.foundation.image.ImageSourceResolutionCache
import me.paxton.yanamix.ui.foundation.image.LocalFailedImageRegistry
import me.paxton.yanamix.ui.foundation.image.LocalImageIdentityRevision
import me.paxton.yanamix.ui.foundation.image.LocalImagePageScope
import me.paxton.yanamix.ui.foundation.image.LocalImagePageVisit
import me.paxton.yanamix.ui.foundation.image.LocalImageLoader
import me.paxton.yanamix.ui.foundation.image.LocalImageSourceIdentityResolver
import me.paxton.yanamix.ui.foundation.image.LocalImageSourceResolutionCache
import me.paxton.yanamix.ui.foundation.image.nextImagePageVisitToken
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry
import me.paxton.yanamix.ui.foundation.transition.Register
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import org.koin.compose.getKoin
import org.koin.compose.koinInject
import org.koin.core.module.Module

@Composable
fun YanamixApp(
    platformModule: Module,
    dataModule: Module,
    datasourceModule: Module?,
    playerBackendModule: Module,
    playerBackendDiagnosticsConfig: PlayerBackendDiagnosticsConfig,
    platformDiagnosticsConfig: PlatformDiagnosticsConfig,
    inputMode: InputMode = InputMode.Touch,
    uiFormFactor: UiFormFactor = UiFormFactor.Handheld,
    windowOverlay: (@Composable () -> Unit)? = null,
    windowContentTopPadding: Dp = 0.dp,
    onPortraitPlayerNavigationRequested: () -> Unit = {},
    systemBackHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit = { _, _ -> },
    onPlayerFullscreenChanged: (Boolean) -> Unit = {},
    // 后端注入的播放器视频画布 Composable（Compose 画布渲染路径，如 MediaMP Render API）。
    // 与 playerBackendModule 在同一装配点（应用入口）下发，保持后端选择的单一事实源；
    // null=当前后端使用平台原生 surface，播放器 UI 走既有路径（零回归）。
    playerVideoSurface: (@Composable (me.paxton.yanamix.videoplayer.api.MediaPlayer, androidx.compose.ui.Modifier) -> Unit)? = null,
    // ComposeCanvas 随 Compose 退出动画一起移动，可以保留播放器内容；native HWND 路径保持 false。
    retainPlayerContentOnExit: Boolean = false,
    // 独立窗口渲染器（ADR-0049）：平台把内容承载到第二个原生窗口。null=当前端无此能力
    // （Android / TV），日志查看器的「弹出独立窗口」入口整行不显示。
    detachedWindowRenderer: DetachedWindowRenderer? = null,
    // mpv 后端日志的进程内缓冲。由应用入口创建并**同时**交给 MediaMP 工厂（采集端）与此处（展示端），
    // 保证两端是同一个实例。null=当前端没有 mpv 后端日志源（Android / TV，或该端未接入），日志查看器
    // 不显示源切换器，行为与接入前一致。
    //
    // 走形参而不是 Koin：采集端在应用入口（`main.kt` 装配 MediaMP 工厂处），展示端在壳层，两处都在
    // Koin 容器**之外**或之上；而 mpv 的日志 handler 本身就是进程级单槽，实例唯一性由此天然成立。
    // 这也沿用了本函数既有的插槽范式（`detachedWindowRenderer` / `playerVideoSurface`）。
    mpvLogStore: MpvLogStore? = null,
    // 平台实际配置给播放器的磁盘缓存目录。null 表示当前后端未配置 disk-backed cache。
    playerDiskCacheDirectoryPath: String? = null,
    // 启动工作负载探针（Task 1）：默认 null = 生产关闭，不启动帧采样 effect、不加 Coil interceptor、
    // Holder 不接收诊断接缝。非空时由应用入口创建并在退出后一次性导出。
    startupProbe: LibraryStartupProbe? = null,
    // Platform entry owns the process container; previews/tests may omit it.
    application: org.koin.core.KoinApplication? = null,
) {
    val dataDiagnosticsConfig = if (datasourceModule != null) {
        DataDiagnosticsConfig.emby(playerBackendDiagnosticsConfig)
    } else {
        DataDiagnosticsConfig.fake(playerBackendDiagnosticsConfig)
    }
    YanamixApplicationContext(application, createApplication = {
        createYanamixApplication(
            platformModule = platformModule,
            dataModule = dataModule,
            datasourceModule = datasourceModule,
            playerBackendModule = playerBackendModule,
            uiFormFactor = uiFormFactor,
        )
    }) {
        ResolvedYanamixTheme { globalTheme ->
            AdaptiveScaffold(
                inputMode = inputMode,
                uiFormFactor = uiFormFactor,
            ) {
                AppShell(
                    globalTheme = globalTheme,
                    platformDiagnosticsConfig = platformDiagnosticsConfig,
                    dataDiagnosticsConfig = dataDiagnosticsConfig,
                    windowOverlay = windowOverlay,
                    windowContentTopPadding = windowContentTopPadding,
                    onPortraitPlayerNavigationRequested = onPortraitPlayerNavigationRequested,
                    systemBackHandler = systemBackHandler,
                    onPlayerFullscreenChanged = onPlayerFullscreenChanged,
                    playerVideoSurface = playerVideoSurface,
                    retainPlayerContentOnExit = retainPlayerContentOnExit,
                    detachedWindowRenderer = detachedWindowRenderer,
                    mpvLogStore = mpvLogStore,
                    playerDiskCacheDirectoryPath = playerDiskCacheDirectoryPath,
                    hasRealDataSource = datasourceModule != null,
                    startupProbe = startupProbe,
                )
            }
        }
    }
}

@OptIn(coil3.annotation.ExperimentalCoilApi::class)
@Composable
private fun AppShell(
    globalTheme: AppGlobalTheme,
    platformDiagnosticsConfig: PlatformDiagnosticsConfig,
    dataDiagnosticsConfig: DataDiagnosticsConfig,
    windowOverlay: (@Composable () -> Unit)?,
    windowContentTopPadding: Dp,
    onPortraitPlayerNavigationRequested: () -> Unit,
    systemBackHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit,
    onPlayerFullscreenChanged: (Boolean) -> Unit,
    playerVideoSurface: (@Composable (me.paxton.yanamix.videoplayer.api.MediaPlayer, androidx.compose.ui.Modifier) -> Unit)?,
    retainPlayerContentOnExit: Boolean,
    detachedWindowRenderer: DetachedWindowRenderer?,
    mpvLogStore: MpvLogStore?,
    playerDiskCacheDirectoryPath: String?,
    hasRealDataSource: Boolean,
    startupProbe: LibraryStartupProbe?,
) {
    val compositionScope = rememberCoroutineScope()
    val snackbarManager = remember { AppSnackbarManager() }
    val appLogger = getKoin().getOrNull<AppLogger>()
    val reportScopeFailure = remember(appLogger, snackbarManager, compositionScope) {
        { page: String, failure: Throwable ->
            appLogger?.log(
                level = me.paxton.yanamix.platform.api.logging.LogLevel.Error,
                tag = "AppShell",
                message = "Uncaught coroutine failure in $page",
                cause = failure,
            )
            compositionScope.launch {
                snackbarManager.show(
                    AppSnackbarMessage(
                        text = appShellStrings().pageFailed(failure.message ?: failure.toString()),
                        severity = me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity.Error,
                    ),
                )
            }
            Unit
        }
    }
    val appScope = remember(compositionScope, reportScopeFailure) {
        OwnedAppScope(compositionScope, "AppShell", cancelOnFailure = false, onFailure = reportScopeFailure)
    }
    // 启动探针与 feature 层共用同一原点/时钟；关闭时整个对象为 null，不构成任何记录路径。
    val libraryWorkloadDiagnostics = remember(startupProbe) {
        startupProbe?.let { probe ->
            LibraryWorkloadDiagnostics(clock = probe::nowNanos, sink = probe::recordSpan)
        }
    }
    // 帧采样：仅探针启用时进入。持续到组合结束/取消，不设截止时间、阈值或“自动判稳”。
    // withFrameNanos 的时间戳是帧回调时间，不是 GPU present；探针同时保留自己取到的时刻。
    if (startupProbe != null) {
        SideEffect { startupProbe.marker("app.shell.commit") }
        LaunchedEffect(startupProbe) {
            while (true) {
                withFrameNanos { frameTimeNanos -> startupProbe.recordFrame(frameTimeNanos) }
            }
        }
    }
    val nav = remember(appScope) { AppNavigationState(holderScope = appScope) }
    val currentRouteState = nav.currentRoute.collectAsState()
    val currentRoute by currentRouteState
    val activeTab by nav.activeTab.collectAsState()
    // 顶层 tab fade 的单一 Transition 权威（ADR-0033 v1.6）：同一实例既驱动后方 AnimatedContent，
    // 也为场景主题目标协调提供真实 running/idle 状态。currentState != targetState 覆盖 target 已改变、
    // child animation 尚在本次 composition 后段注册的边界；不使用 delay、超时或轮询推测动画结束。
    val tabTransition = updateTransition(targetState = activeTab, label = "tab-switch")
    val tabTransitionRunning = tabTransition.isRunning ||
        tabTransition.currentState != tabTransition.targetState
    // 页面过渡动画登记表：整窗毛玻璃背景据此把换图推迟到过渡结束（两张全窗模糊图的 crossfade 与页面
    // 滑动 / 淡入淡出同时跑会掉帧）。此处登记顶层标签淡入淡出；栈内横向滑动由各条目在 entryProvider 里
    // 就地登记自身 enter/exit Transition（壳层拿不到 NavDisplay 内部那个 Transition）。
    // 本函数体只在主题目标门控一处读 registry（running + registrationEpoch，见下方 targetFor 调用）：
    // 读它会让整棵 App 在每次过渡起止各重组一次，这笔开销只为门控值得——换掉的是整段滑动里
    // 每帧 47 个色板字段 × 两棵 live 页面树的重组。其余消费方（背景层）一律就近自己读，不上提到此处。
    val pageTransitions = remember { PageTransitionRegistry() }
    pageTransitions.Register(tabTransitionRunning)
    val activeServerState = nav.activeServer.collectAsState()
    val activeServer by activeServerState
    val serverRepo = koinInject<ServerRepository>()
    var activeServerUserId by remember { mutableStateOf<UserId?>(null) }
    LaunchedEffect(serverRepo, activeServer?.id, activeServer?.loggedIn) {
        // 壳层的 LaunchedEffect / rememberCoroutineScope 是组合作用域、拿不到页面归属（本仓既有教训），
        // 故这段会话解析显式标为「会话恢复」来源；否则其「恢复会话」操作节点在查看器里退回业务域
        // 「服务器」，与其它服务器操作无从区分（实测一次会话 11 个这样的节点全部无归属）。
        // 只在此处填、不在 RealServerRepository.currentUser 里填：后者是通用方法，另一个调用点
        // （ServerManagementStateHolder）跑在 serverManagementPageScope 上，无条件覆盖会把它错标。
        withPageScope(LogEntry.PAGE_SCOPE_SESSION_RESTORE) {
            val server = activeServer
            activeServerUserId = if (server?.loggedIn == true) {
                when (val result = serverRepo.currentUser(server.id)) {
                    is DomainResult.Success -> result.value?.profile?.id
                    is DomainResult.Failure -> null
                }
            } else {
                null
            }
        }
    }
    val mediaRepo = koinInject<MediaRepository>()
    // 条目级本地缓存读（ADR-0053）：详情页首屏先画本地摘要。两个 data module 都绑定了它
    // （真实实现即 CachingMediaRepository 自身，fake 分支恒返回 NotFound）。
    val cachedMediaSummarySource = koinInject<CachedMediaSummarySource>()
    // 播放信息文件固有部分的本地缓存读（ADR-0057）：详情页选轨胶囊 / 媒体信息栏首帧就位。
    // 两个 data module 都绑定了它（真实实现即 RealPlaybackUseCase 自身，fake 分支恒返回 NotFound）。
    val cachedPlaybackTracksSource = koinInject<CachedPlaybackTracksSource>()
    val libraryCategoryPreferenceRepo = koinInject<LibraryCategoryPreferenceRepository>()
    val iconPackRepo = koinInject<IconPackRepository>()
    val playbackUseCase = koinInject<PlaybackUseCase>()
    val playerFactory = koinInject<MediaPlayerFactory>()
    val trackSelectionRepository = koinInject<TrackSelectionRepository>()
    val danmakuUseCase = koinInject<DanmakuUseCase>()
    val danmakuSettingsRepository = koinInject<DanmakuSettingsRepository>()
    val playerInteractionSettingsRepository = koinInject<PlayerInteractionSettingsRepository>()
    val seekPreviewProvider = koinInject<SeekPreviewProvider>()
    val playerBackendSettingsRepository = koinInject<PlayerBackendSettingsRepository>()
    val playerEngineSettingsRepository = koinInject<PlayerEngineSettingsRepository>()
    val playerCacheSettingsRepository = koinInject<PlayerCacheSettingsRepository>()
    // 平台档位表由应用入口按平台注册：Android 的内存档位与默认值低于桌面（移动端堆有硬上限）。
    val playerCacheOptions = koinInject<PlayerCacheOptions>()
    val danmakuFontStore = koinInject<DanmakuFontStore>()
    val tokenStore = koinInject<TokenStore>()
    val logStorage = getKoin().getOrNull<LogStorage>()
    // 设置写入失败的统一出口（记日志 + Snackbar）。设置类 Holder 与壳层直接写设置的两处都经它上报，
    // 避免异常抛进 appScope、且用户看得到失败。文案沿用设置页既有的「设置保存失败」。
    val settingsWriteErrors = remember(snackbarManager, appLogger) {
        SettingsWriteErrors(logger = appLogger) { error ->
            appScope.launch {
                snackbarManager.show(
                    AppSnackbarMessage(
                        text = appShellStrings().settingsSaveFailed(error.message ?: error.toString()),
                        severity = me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity.Error,
                    ),
                )
            }
        }
    }

    // 日志查看器「弹出为独立窗口」状态（ADR-0049）。仅在平台提供 detachedWindowRenderer 时可进入。
    //
    // 状态留在壳层而非平台层：壳层最多渲染一个独立日志窗口，故「单实例」由此天然成立，平台侧无需维护
    // 窗口注册表，也不会出现两处状态不一致。
    // - detached=true 时日志页不在主窗口栈内（弹出时已 goBack 回设置页），设置页入口改为「聚焦已有窗口」。
    // - 用户关闭独立窗口 = 收回：detached 置回 false，下次从设置进入又是主窗口内页面。
    val logViewerDetachedState = remember { mutableStateOf(false) }
    var logViewerDetached by logViewerDetachedState
    // 聚焦请求计数：设置页在已弹出时点日志查看器 → 自增 → 平台侧置前取焦（一次性动作，故用计数不用布尔）。
    val logViewerFocusRequestState = remember { mutableStateOf(0) }
    var logViewerFocusRequest by logViewerFocusRequestState
    // 独立日志窗口置顶开关（窗口内可切换）。默认置顶——弹出独立窗口的核心诉求是「边操作应用边看日志」，
    // 不置顶会被主窗口盖住，等于没弹出。
    var logViewerAlwaysOnTop by remember { mutableStateOf(true) }
    // 独立窗口内日志查看器的 Holder：独立于 nav.entryHolder（弹出时主窗口条目已出栈、其 Holder 被释放），
    // 故挂在 appScope 的子作用域上并显式并入页面归属，与 entryHolder 对其它页的处理一致（ADR-0048 决策 15）。
    //
    // 惰性创建：仅在**真正弹出过**窗口后才建。Holder 的 init 会立刻 load()（读 2000 条 + 建整棵树）并启动
    // 常驻订阅协程；无条件创建会让从未打开日志窗口的用户（以及根本没有该能力的 Android / TV）白付这份代价。
    // 一旦创建就保留（不随收回销毁），使反复弹出/收回不重复加载。
    //
    // SupervisorJob 而非直接复用 appScope 的 Job：与 entryHolder 同口径。若不隔离，此 Holder 内任一协程
    // 失败会顺着 appScope 取消**所有**页面 Holder，把局部故障放大成整个应用无响应。
    val detachedLogViewerHolder = remember(logStorage, mpvLogStore) {
        if (logStorage == null || detachedWindowRenderer == null) {
            null
        } else {
            val scope = CoroutineScope(
                appScope.coroutineContext +
                    SupervisorJob(appScope.coroutineContext[Job]) +
                    pageScopeContextElement("LogViewer"),
            )
            lazy {
                LogViewerHolders(
                    app = LogViewerStateHolder(logStorage = logStorage, scope = scope),
                    mpv = mpvLogStore?.let { store ->
                        MpvLogViewerStateHolder(store = store, scope = scope)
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
    val resolvePlaybackTargetUseCase = koinInject<ResolvePlaybackTargetUseCase>()
    val mediaUserDataUseCase = koinInject<MediaUserDataUseCase>()
    val pendingOperationStore = if (hasRealDataSource) {
        koinInject<PendingOperationStore>()
    } else {
        null
    }
    val pendingOperationSynchronizer = if (hasRealDataSource) {
        koinInject<PendingOperationSynchronizer>()
    } else {
        null
    }
    // 同步中心的唯一状态源（ADR-0072 决策 C）。与 store / synchronizer 同档可空：无真实数据源时
    // 队列本身不存在，导航项与 sheet 也就没有可显示的积压。
    val syncQueueObserver = if (hasRealDataSource) {
        koinInject<SyncQueueObserver>()
    } else {
        null
    }
    val dataChangeBus = koinInject<DataChangeBus>()
    val aggregateContentUseCase = koinInject<AggregateContentUseCase>()
    val evaluateCrossServerEpisodeCopiesUseCase = koinInject<EvaluateCrossServerEpisodeCopiesUseCase>()
    val findSameMediaAcrossServersUseCase = koinInject<FindSameMediaAcrossServersUseCase>()
    val settingsStore = koinInject<SettingsStore>()
    val settingsRepository = koinInject<SettingsRepository>()
    val platformServices = koinInject<PlatformServices>()
    val networkState by platformServices.networkMonitor.state.collectAsState()
    val blockedSyncServers = pendingOperationSynchronizer?.blockedServers?.collectAsState()?.value ?: emptySet()
    // 同步中心的队列快照。直接收 observer.state（`replay = 1` 的 SharedFlow）：**首次发射之前没有值**，
    // 故初值给 null —— 它对应 .3 的 Loading（「未读到」），不是「队列为空」（ADR-0072 决策 C 同一考虑）。
    //
    // 但壳层**不再读整份快照**：它只需要「同步项角标 + 失败行 id 集合」两样（[SyncQueueShellUiState]），
    // 于是没有壳层 UI 意义的原字段变化（标题 / attemptCount / 摘要…）不再让 AppShell 重新执行。
    // 业务上报、SyncQueueObserver 与 SyncCenterStateHolder 的订阅、快照形状**均不变**；源仍是同一个 observer。
    val syncShellUiState: SyncQueueShellUiState? = rememberSyncQueueShellUiState(syncQueueObserver?.state).value
    // 同步中心内容 holder：在壳层记住**一次**（切标签不重建，同聚合历史 holder 的策略）——holder 内部对
    // 队列的订阅只建一次，若随标签重建，「订阅建立次数」就会随切换标签增长（.3 的 SubscriptionCount 判据）。
    val syncCenterHolder = remember(syncQueueObserver, pendingOperationStore, serverRepo) {
        if (syncQueueObserver != null && pendingOperationStore != null) {
            SyncCenterStateHolder(
                queue = syncQueueObserver.state,
                actions = PendingOperationStoreSyncQueueActions(pendingOperationStore),
                serverRepository = serverRepo,
                scope = appScope,
            )
        } else {
            null
        }
    }

    val libraryDynamicThemeEnabled by settingsRepository.libraryDynamicThemeEnabled.collectAsState()
    val detailDynamicThemeEnabled by settingsRepository.detailDynamicThemeEnabled.collectAsState()
    // 媒体库 / 详情整页毛玻璃背景（外观设置开关；关闭后两页用纯色底）。
    val frostedPageBackgroundEnabled by settingsRepository.frostedPageBackgroundEnabled.collectAsState()
    // 毛玻璃遮罩强度（外观设置，仅毛玻璃开启时生效）：主内容区与侧边栏两路独立不透明度，下发导航壳。
    val frostedContentScrimAlpha by settingsRepository.frostedContentScrimAlpha.collectAsState()
    val frostedSidebarScrimAlpha by settingsRepository.frostedSidebarScrimAlpha.collectAsState()
    // 背景模糊半径（外观设置，仅毛玻璃开启时生效）：用户可调模糊强度，下发导航壳。
    val frostedBackdropBlurDp by settingsRepository.frostedBackdropBlurDp.collectAsState()
    // 聚合模式全局开关（ADR-0042）：驱动聚合历史顶层入口显隐，及关闭时清空其独立回退栈。
    val aggregationEnabled by settingsRepository.aggregationEnabled.collectAsState()
    val aggregateUserIds = remember { mutableStateMapOf<ServerId, UserId>() }
    LaunchedEffect(serverRepo, aggregationEnabled) {
        // 同上：聚合模式的逐服务器会话解析同属壳层会话恢复，标为「会话恢复」来源。
        withPageScope(LogEntry.PAGE_SCOPE_SESSION_RESTORE) {
            if (!aggregationEnabled) {
                aggregateUserIds.clear()
            } else {
                when (val result = serverRepo.servers()) {
                    is DomainResult.Success -> {
                        val resolved = buildMap {
                            result.value.filter { it.participatesInAggregation && it.loggedIn }.forEach { server ->
                                when (val user = serverRepo.currentUser(server.id)) {
                                    is DomainResult.Success -> user.value?.profile?.id?.let { put(server.id, it) }
                                    is DomainResult.Failure -> Unit
                                }
                            }
                        }
                        aggregateUserIds.clear()
                        aggregateUserIds.putAll(resolved)
                    }
                    is DomainResult.Failure -> aggregateUserIds.clear()
                }
            }
        }
    }

    // 全局主题由 ResolvedYanamixTheme 解析，场景主题只处理当前页面的取色与过渡。
    val sceneTheme = rememberAppSceneTheme(
        currentRoute, globalTheme, libraryDynamicThemeEnabled, detailDynamicThemeEnabled,
        frostedPageBackgroundEnabled, pageTransitions, tabTransitionRunning,
    )
    val sceneTarget = sceneTheme.sceneTarget
    val playerColorScheme = sceneTheme.playerColorScheme
    val effectiveFrostedBackdropUrl = sceneTheme.effectiveFrostedBackdropUrl
    val onSceneSeedChange = sceneTheme.onSceneSeedChange
    val onPageBackdropChange = sceneTheme.onPageBackdropChange
    val frostedPreviewActiveState = sceneTheme.frostedPreviewActiveState
    val frostedPreviewExitSignalState = sceneTheme.frostedPreviewExitSignalState
    // 独立日志窗口始终使用全局色源，避免场景 seed 扩散到第二窗口（ADR-0049）。
    val globalScheme = globalTheme.colorScheme

    val tokenResolver = koinInject<ServerTokenResolver>()
    val imageRequestPolicy = koinInject<ImageRequestPolicy>()
    val imageSourceResolutionCache = remember { ImageSourceResolutionCache() }
    val imageSourceIdentityResolver = remember(tokenResolver, imageRequestPolicy) {
        ImageSourceIdentityResolver { url ->
            when (val resolution = tokenResolver.resolveRequest(url)) {
                is ServerImageRequestResolution.Authenticated -> {
                    val auth = resolution.auth
                    ImageSourceResolution.Ready(
                        source = ImageSourceIdentity.Authenticated(
                            url = url,
                            serverId = auth.serverId.value,
                            userId = auth.userId.value,
                        ),
                        httpHeaders = imageRequestPolicy.authenticationHeaders(auth.token),
                        // 服务器显示名只走这条日志通道，不进 source（后者是 remember/key 的 key，
                        // 见 ImageSourceResolution.Ready.logServerName 的说明）。
                        logServerName = auth.serverName,
                    )
                }
                ServerImageRequestResolution.Public -> ImageSourceResolution.Ready(
                    source = ImageSourceIdentity.Public(url = url, contentKey = url),
                )
                is ServerImageRequestResolution.Unavailable -> ImageSourceResolution.Unavailable()
            }
        }
    }
    val appDirectories = platformServices.fileSystem.directories
    val cacheDir = appDirectories.cache.value
    val imagePlatformContext = coil3.compose.LocalPlatformContext.current
    val failedImageRegistry = remember { FailedImageRegistry() }
    val imageRuntimeOwner = rememberAppImageRuntimeOwner(
        AppImageRuntimeInput(imagePlatformContext, cacheDir, tokenResolver, appLogger, startupProbe, imageRequestPolicy),
    )

    // 诊断自动播放场景（仅桌面统一采集显式提供）：离开 Splash 后在当前活动服务器上直接打开指定条目并全屏。
    val diagnosticScenario = LocalDiagnosticPlaybackScenario.current
    val playerDiagnosticScenario = remember(diagnosticScenario) { diagnosticScenario?.toPlayerScenario() }
    val startupNavigation = rememberAppStartupNavigation(
        nav, settingsStore, serverRepo, imageRuntimeOwner, diagnosticScenario, startupProbe,
    )
    var sideNavigationExpandedPreference by startupNavigation.sideNavigationExpandedPreferenceState
    val sideNavigationExpandedPreferenceReady = startupNavigation.sideNavigationExpandedPreferenceReady
    val navigationWorkObserver = startupNavigation.navigationWorkObserver
    // 未就绪时不组合任何图片消费者或预热路径，避免 null LocalImageLoader 创建默认 loader。
    val imageRuntime = appImageRuntimeOrSplash(imageRuntimeOwner, splash = { SplashContent() }) ?: return
    val imageLoader = imageRuntime.imageLoader
    val imageDiskCache = imageRuntime.diskCache
    // appImageRuntimeOrSplash registers this exact loader before composing any Coil consumer.
    val sqlCacheLifecycle = koinInject<SqlCacheLifecycle>()
    val serverCardDetailsCacheStore = remember(settingsStore) { ServerCardDetailsCacheStoreImpl(settingsStore) }
    val cacheCleaner = remember(
        sqlCacheLifecycle,
        imageDiskCache,
        imageLoader,
        failedImageRegistry,
        appDirectories,
        playerDiskCacheDirectoryPath,
        serverCardDetailsCacheStore,
        serverRepo,
    ) {
        CacheCleaner(
            sqlCacheLifecycle = sqlCacheLifecycle,
            sqlCacheSizeBytes = { sqlDatabaseSizeBytes(FileSystem.SYSTEM, appDirectories) },
            imageDiskCacheSizeBytes = { imageDiskCache.size },
            playerDiskCacheSizeBytes = {
                directorySizeBytes(FileSystem.SYSTEM, playerDiskCacheDirectoryPath?.toPath())
            },
            serverCardDetailsCacheSizeBytes = {
                val servers = when (val result = serverRepo.servers()) {
                    is DomainResult.Success -> result.value
                    is DomainResult.Failure -> throw IllegalStateException(result.error.message)
                }
                serverCardDetailsCacheStore.measureBytes(servers.map { it.id })
            },
            danmakuFontSizeBytes = {
                directorySizeBytes(FileSystem.SYSTEM, appDirectories.fonts.value.toPath())
            },
            iconPackSizeBytes = {
                directorySizeBytes(FileSystem.SYSTEM, "$cacheDir/icon-packs".toPath())
            },
            clearImageMemoryCache = { imageLoader.memoryCache?.clear() },
            clearImageDiskCache = { imageDiskCache.clear() },
            clearFailedImageState = { failedImageRegistry.clearAll() },
        )
    }

    // 图片质量档位切换 → URL 尺寸参数变化。已渲染的 domain model 里 URL 是拉数时算好的死字符串（ADR-0030 v1.10），
    // 故切档后须清 SQL 媒体列表缓存 + 图片内存缓存，使下次进页按新档位重拉/重解码；不清则要等 12h TTL 才生效。
    // 跳过首次发射（初始档位不触发清理）；仅在用户真正改档时清。图片磁盘缓存不清——URL 变化天然产生新 disk key，
    // 旧字节由 Coil LRU 自然淘汰，无需主动删（避免重复下载已缓存的其它档位）。
    LaunchedEffect(settingsRepository, sqlCacheLifecycle, imageLoader) {
        settingsRepository.mediaImageQuality
            .drop(1)
            .distinctUntilChanged()
            .collect {
                sqlCacheLifecycle.clearAll()
                imageLoader.memoryCache?.clear()
            }
    }

    val windowSizeClass = LocalWindowSizeClass.current
    val layoutProfile = LocalLayoutProfile.current
    val inputProfile = LocalInputProfile.current
    val adaptiveLayoutSize = LocalAdaptiveLayoutSize.current
    val uiFormFactor = LocalUiFormFactor.current
    val isTv = LocalIsTv.current
    val orientationUi = LocalOrientationUi.current

    val rootPageHolders = rememberAppRootPageHolders(
        appScope = appScope,
        reportScopeFailure = reportScopeFailure,
        serverRepo = serverRepo,
        mediaRepo = mediaRepo,
        libraryCategoryPreferenceRepo = libraryCategoryPreferenceRepo,
        settingsStore = settingsStore,
        serverCardDetailsCacheStore = serverCardDetailsCacheStore,
        snackbarManager = snackbarManager,
        activeServer = activeServer,
        dataChangeBus = dataChangeBus,
        libraryWorkloadDiagnostics = libraryWorkloadDiagnostics,
        aggregateContentUseCase = aggregateContentUseCase,
        aggregationEnabled = aggregationEnabled,
        settingsRepository = settingsRepository,
        cacheCleaner = cacheCleaner,
        settingsWriteErrors = settingsWriteErrors,
    )
    val serverManagementHolder = rootPageHolders.serverManagementHolder
    val libraryHolder = rootPageHolders.libraryHolder
    val favoritesHolder by rootPageHolders.favoritesHolder
    val aggregateHistoryHolder = rootPageHolders.aggregateHistoryHolder
    val aggregateSearchHolder = rootPageHolders.aggregateSearchHolder
    val aggregateFavoritesHolder = rootPageHolders.aggregateFavoritesHolder
    val settingsHolder by rootPageHolders.settingsHolder
    val serverManagementState by serverManagementHolder.state.collectAsState()

    // 可见性边界重读派发（ADR-0041 §4）：根标签 Holder（媒体库 / 收藏）常驻壳层 appScope，切标签 / 从子页
    // 返回其根 route 时不重建，故由 currentRoute 变为该根 route 作为「重新可见」信号触发 onVisible()。
    // onVisible 内部仅当该页被外部数据变更标脏才重读，否则不产生任何请求（未标脏即无副作用）。
    LaunchedEffect(currentRoute) {
        when (currentRoute) {
            is AppRoute.Library -> libraryHolder?.onVisible()
            is AppRoute.Favorites -> {
                // 聚合模式开启时收藏页由 aggregateFavoritesHolder 承载，否则单服务器 favoritesHolder。
                if (aggregationEnabled) aggregateFavoritesHolder?.onVisible() else favoritesHolder?.onVisible()
            }
            is AppRoute.AggregateHistory -> aggregateHistoryHolder?.onVisible()
            else -> Unit
        }
    }

    // 聚合模式关闭时（ADR-0042 §6）：隐藏聚合历史顶层入口，并清空其独立回退栈；若当前正处该标签，
    // 切回媒体库。开关变 false 即触发，是显式的用户设置结果（非静默降级），符合 Q15 的确认。
    LaunchedEffect(aggregationEnabled) {
        if (!aggregationEnabled) {
            nav.clearAggregateHistory()
        }
    }

    // 播放器为覆盖在标签 scaffold 之上的全屏层（ADR-0032 §5 / ADR-0033 §6）。全屏状态由 app-shell 持有、
    // 不持久化：退出播放器路由时复位；TV 进入播放器即自动全屏。（try-mpv-overlay 播放器全屏能力并入 Nav3 壳。）
    val activePlayerRoute = currentRoute as? AppRoute.Player
    // 播放页全页锁态：**页面会话**状态。壳层持有唯一实例并下发给 PlayerRoute——换集与全屏切换保留，
    // 退出播放页复位、重进默认解锁（见下方 LaunchedEffect(playerActive)）。不用 rememberSaveable：
    // 锁态是会话内即时状态，进程重建后默认解锁即可。
    val playerLockState = remember { PlayerPageLockState() }
    val playerExitPresentation = remember { PlayerExitPresentationState() }
    val playerRoute = playerExitPresentation.presentedRoute(activePlayerRoute)
    val playerActive = playerRoute != null
    val playerExitInProgress = activePlayerRoute == null && playerExitPresentation.isRetainingRoute
    // 退出播放页（含退出滑动动画结束）即复位锁态；重进默认解锁。换集时 playerActive 恒真，故锁态保留。
    LaunchedEffect(playerActive) {
        if (!playerActive) playerLockState.unlock()
    }
    val playerOverlayVisibility = remember { MutableTransitionState(false) }
    playerOverlayVisibility.targetState = activePlayerRoute != null
    LaunchedEffect(playerOverlayVisibility.isIdle, playerOverlayVisibility.currentState) {
        if (playerOverlayVisibility.isIdle && !playerOverlayVisibility.currentState) {
            playerExitPresentation.finishExit()
        }
    }
    val requestPlayerExit: (AppRoute.Player) -> Unit = { route ->
        playerExitPresentation.beginExit(route, retainPlayerContentOnExit)
        if (!nav.goBack()) {
            playerExitPresentation.finishExit()
        }
    }
    var playerFullscreen by remember { mutableStateOf(false) }
    LaunchedEffect(playerActive, isTv) {
        playerFullscreen = when {
            !playerActive -> false
            isTv -> true
            // 诊断场景复现用户的全屏播放；场景只打开一个播放页。
            diagnosticScenario != null -> true
            else -> playerFullscreen
        }
    }
    val fullscreenActive = playerActive && playerFullscreen
    // 全屏状态上提给平台入口：桌面移动窗口铺满显示器、Android 沉浸式隐藏系统栏并锁横屏。
    LaunchedEffect(fullscreenActive) {
        onPlayerFullscreenChanged(fullscreenActive)
    }

    // 标签栏显隐：Splash 前置态（activeTab==null）隐藏；播放器全屏时也隐藏导航骨架与窗口标题栏；
    // 播放页锁定后壳层一切 chrome 同样不呈现（只留播放画面与播放器内的解除按钮）。
    val shellChrome = playerPageShellChrome(
        locked = playerLockState.isLocked,
        fullscreenActive = fullscreenActive,
        hasActiveTab = activeTab != null,
        windowContentTopPadding = windowContentTopPadding,
    )
    val showNavigation = shellChrome.navigation
    val navigationItems = appNavigationItemsWithSyncBadge(activeTab, aggregationEnabled, syncShellUiState?.badge)
    val compactItems = compactNavigationItems(navigationItems)
    // side sheet 的**单一**开合状态（ADR-0072 决策 E：横竖屏共用一份，不做两份）。rememberSaveable：
    // Android 旋转屏幕后 sheet 不应自己关掉。
    var syncSheetOpen by rememberSaveable { mutableStateOf(false) }
    // 导航切换自动关闭（ADR-0072 决策 E）：切标签、进任何页面都关掉 sheet——它不是目的地，
    // 用户离开原页面后它不该还悬在那里。首次组合时本 effect 也会跑一次（false → false，无副作用）。
    LaunchedEffect(activeTab, currentRoute) {
        syncSheetOpen = false
    }
    // 锁定播放页时立即收起 sync sheet：navigation=false 已使它不呈现，这里再显式关一次状态位，
    // 避免解锁后它又自己弹回去（锁定期间不应有应用弹窗「挂起等解锁」）。
    LaunchedEffect(playerLockState.isLocked) {
        if (playerLockState.isLocked) syncSheetOpen = false
    }
    val navigationLayout = navigationLayoutFor(
        orientationUi = orientationUi,
        adaptiveLayoutSize = adaptiveLayoutSize,
    )
    // 竖屏左上角有悬浮导航按钮时，媒体库页服务器标识需紧贴按钮右侧；横屏顶层 Library
    // 无悬浮按钮，贴左上角即可。该值作为内容左上避让偏移传入 LibraryRoute。
    val libraryTopStartInset = if (navigationLayout == YanamixNavigationLayout.Bottom) {
        spacingS + PortraitNavigationActionSize + spacingS
    } else {
        0.dp
    }
    // 竖屏悬浮导航按钮顶部相对内容区原点的偏移：statusBar + spacingS（无状态栏时为 spacingS）。
    // 用于把媒体库页服务器标识的顶部对齐到按钮顶部，使两者视觉同行。
    val libraryNavButtonTopAnchor = if (navigationLayout == YanamixNavigationLayout.Bottom) {
        WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + spacingS
    } else {
        0.dp
    }
    val strings = appShellStrings()
    val backLabel = currentRoute.backLabel(strings)

    // 侧边栏服务器由仓库中的显式有序钉选列表驱动。首次失败保留 Error；已有成功快照后的失败
    // 保留最后快照并叠加错误，绝不回退旧频率算法或服务器管理卡片顺序（ADR-0044 v2.0）。
    var sidebarServers by remember { mutableStateOf<List<YanamixNavigationServerItem>>(emptyList()) }
    var sidebarServersLoaded by remember { mutableStateOf(false) }
    var sidebarServersLoading by remember { mutableStateOf(true) }
    var sidebarServersError by remember { mutableStateOf<String?>(null) }
    var sidebarServersRevision by remember { mutableStateOf(0) }
    imageSourceResolutionCache.activateRevision(sidebarServersRevision)
    val pendingServerLoginIdState = remember { mutableStateOf<ServerId?>(null) }
    var pendingServerLoginId by pendingServerLoginIdState
    var inlineLoginServerId by remember { mutableStateOf<ServerId?>(null) }
    val loggedOutServersState = remember { mutableStateOf<Map<ServerId, String>>(emptyMap()) }
    var loggedOutServers by loggedOutServersState
    var sidebarSorting by remember { mutableStateOf(false) }
    var sidebarSortingExitSignal by remember { mutableStateOf(0) }
    val sidebarServerMutations = remember(serverRepo, appScope) {
        SidebarServerMutationQueue(appScope)
    }

    fun requestSidebarServersRefresh() {
        sidebarServersRevision += 1
    }

    fun requestServerLogin(serverId: ServerId) {
        inlineLoginServerId = serverId
    }

    fun showBlockedServerPrompt(serverId: ServerId) {
        val serverName = sidebarServers.firstOrNull { it.id == serverId.value }?.name
            ?: loggedOutServers[serverId]
            ?: serverId.value
        appScope.launch {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = strings.syncBlockedServer(serverName),
                    severity = me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity.Error,
                    // ADR-0072 决策 F：动作从「重新登录」改为「查看」→ 开同步中心。重新登录入口移到
                    // sheet 内的服务器分组头（.3 的「重新登录」按钮经 onReLogin 回到本文件的登录流）。
                    actionLabel = strings.view,
                    duration = androidx.compose.material3.SnackbarDuration.Long,
                    dedupeKey = "sync-blocked:$serverId",
                    onAction = { syncSheetOpen = true },
                ),
            )
        }
        // 保留：这是「用户在 Blocked 期间主动发起写操作」时的既有 P4f 行为（见下方 runBlockedAction），
        // 直接把他带到登录流程，不是上面那条 Snackbar 的动作。ADR-0072 决策 F 只改 Snackbar 动作，
        // 没有推翻这条主动路径。
        requestServerLogin(serverId)
    }

    fun runBlockedAction(serverId: ServerId, action: () -> Unit) {
        if (serverId.value in blockedSyncServers) {
            showBlockedServerPrompt(serverId)
            return
        }
        action()
    }

    fun runBlockedWrite(serverId: ServerId, action: () -> Unit) {
        if (serverId.value in blockedSyncServers) {
            showBlockedServerPrompt(serverId)
            return
        }
        action()
    }

    var announcedBlockedServers by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(blockedSyncServers, sidebarServers, loggedOutServers) {
        val newlyBlocked = blockedSyncServers - announcedBlockedServers
        announcedBlockedServers = blockedSyncServers
        newlyBlocked.forEach { serverId ->
            val serverName = sidebarServers.firstOrNull { it.id == serverId }?.name
                ?: loggedOutServers.entries.firstOrNull { it.key.value == serverId }?.value
                ?: serverId
            snackbarManager.show(
                AppSnackbarMessage(
                    text = strings.syncBlockedServer(serverName),
                    severity = me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity.Error,
                    // ADR-0072 决策 F：动作「查看」→ 开同步中心；重新登录入口在 sheet 的分组头。
                    actionLabel = strings.view,
                    duration = androidx.compose.material3.SnackbarDuration.Long,
                    dedupeKey = "sync-blocked:$serverId",
                    onAction = { syncSheetOpen = true },
                ),
            )
        }
    }

    // 新出现的 Failed 行一次性提示（ADR-0072 决策 F）：去重按 **id 集合差集**，与上面的 Blocked 提示
    // 同形——反复重组不会重复弹，且不依赖任何时间窗。集合来自壳层投影（与角标同源同帧）；
    // 未读到（首次发射前）或无源时为空集，与原先 `syncSnapshot ?: emptySet()` 的落点一致。
    val failedSyncIds = syncShellUiState?.failedIds ?: emptySet<Long>()
    var announcedFailedIds by remember { mutableStateOf(emptySet<Long>()) }
    LaunchedEffect(failedSyncIds) {
        val newlyFailed = newlyFailed(announced = announcedFailedIds, current = failedSyncIds)
        announcedFailedIds = failedSyncIds
        if (newlyFailed.isNotEmpty()) {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = strings.syncFailed(newlyFailed.size),
                    severity = me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity.Error,
                    actionLabel = strings.view,
                    duration = androidx.compose.material3.SnackbarDuration.Long,
                    dedupeKey = "sync-failed",
                    onAction = { syncSheetOpen = true },
                ),
            )
        }
    }

    fun isServerLoggedIn(serverId: ServerId): Boolean =
        activeServer?.takeIf { it.id == serverId }?.loggedIn ?: (serverId !in loggedOutServers)

    LaunchedEffect(sidebarServersRevision, activeServer?.id, activeServer?.loggedIn) {
        if (!sidebarServersLoaded) sidebarServersLoading = true
        when (val result = serverRepo.sidebarServers()) {
            is DomainResult.Success -> {
                val activeId = activeServer?.id
                val pinnedIds = result.value.mapTo(mutableSetOf()) { it.id }
                loggedOutServers = (loggedOutServers - pinnedIds) +
                    result.value.filterNot { it.loggedIn }.associate { it.id to it.name }
                sidebarServers = result.value.map { server ->
                    YanamixNavigationServerItem(
                        id = server.id.value,
                        name = server.name,
                        icon = serverCardIconSource(server),
                        selected = server.id == activeId,
                        loggedIn = server.loggedIn,
                    )
                }
                sidebarServersLoaded = true
                sidebarServersLoading = false
                sidebarServersError = null
            }
            is DomainResult.Failure -> {
                sidebarServersLoading = false
                sidebarServersError = result.error.toDisplayMessage()
            }
        }
    }

    // 排序态优先消费系统返回；播放器返回处理在下方据此禁用，保证一次返回只退出排序态。
    systemBackHandler(sidebarSorting) {
        sidebarSortingExitSignal += 1
    }

    // side sheet 同样消费系统返回（ADR-0072 决策 E：返回键关 sheet）。
    //
    // **仲裁顺序的依据**：`systemBackHandler` 是实现方注入的 @Composable lambda，Android 两端注入的是
    // AndroidX `BackHandler`（`app/android-mobile/src/main/kotlin/me/paxton/yanamix/MainActivity.kt:38`、
    // `app/android-tv/.../MainActivity.kt:39`；桌面走默认空实现 `App.kt:301`，无系统返回键——桌面靠点击
    // 遮罩关闭）。`BackHandler` 经 `OnBackPressedDispatcher.onBackPressed()` 取「**最后注册且启用**」的回调
    // （LIFO）。深层子树里的槽位（毛玻璃预览、播放器）注册得更晚，LIFO 下会压过本顶层槽位，因此本文件既有的
    // 做法不是靠注册顺序，而是**顶层槽位注册 + 深层槽位显式让位**（见下方播放器槽位的 `!sidebarSorting`，
    // 那是同一条约定的先例）。sheet 沿用同一条约定：下面两处深层槽位都加了 `!syncSheetOpen`。
    systemBackHandler(syncSheetOpen) {
        syncSheetOpen = false
    }

    // 每标签一份 SaveableStateHolder 槽位：保存离屏标签子树的 rememberSaveable（含各 NavDisplay 内建
    // SaveableStateHolder 的条目滚动/翻页位置），切回时恢复界面位置（ADR-0033 D2）。系统返回不再在此统一
    // 注册——标签内返回交给各标签 NavDisplay 自身（栈空即交还系统），播放覆盖层返回在其覆盖层内单独注册。
    val tabSaveableStateHolder = rememberSaveableStateHolder()

    // 图片日志页面标识的**壳层兜底值**：只覆盖不在标签栈内渲染的图片（如侧边栏服务器图标、
    // 播放覆盖层）。标签栈内的页面各自由 NavDisplay 的 entryProvider 按条目自身路由覆盖此值
    // （见下方 entryProvider），故这里取全局 currentRoute 不会造成错标。
    //
    // 为何不能只靠这个全局值：它随导航变化，而播放覆盖层盖在标签内容之上、底层页面并未卸载，
    // 底层卡片刷新 identity 时会读到「当前」路由，日志遂错标成播放器（ADR-0048 决策 17）。
    // 存内部标识而非文案：日志查看器经 logPageLabel 映射成本地化页面名后再展示。
    val imagePageScope = currentRoute::class.simpleName ?: ImageLogScope.UnknownPage

    CompositionLocalProvider(
        LocalImageLoader provides imageLoader,
        LocalFailedImageRegistry provides failedImageRegistry,
        LocalImageSourceIdentityResolver provides imageSourceIdentityResolver,
        LocalImageSourceResolutionCache provides imageSourceResolutionCache,
        LocalImageIdentityRevision provides sidebarServersRevision,
        LocalImagePageScope provides imagePageScope,
        LocalNavigationWorkObserver provides navigationWorkObserver,
    ) {
    // 根级键门控：锁定播放页时消费普通应用键（Tab/方向/F5 等）；仅当解除按钮**确实持有焦点**时才把
    // Enter/Space 放行给真实的解除处理器，此外只放行明确的 OS 窗口组合 Alt+F4。挂在这里是因为只有根上的
    // preview 阶段能无条件截住任何焦点路径下的键事件。unlockFocused 惰性读取，避免焦点变化触发整棵重组。
    Box(
        modifier = Modifier.fillMaxSize().playerPageLockKeyGate(
            locked = playerLockState.isLocked,
            unlockFocused = { playerLockState.isUnlockFocused },
            onRequestUnlockFocus = { playerLockState.requestUnlockFocus() },
        ),
    ) {
        AnimatedSceneTheme(targetScheme = sceneTarget) {
            // Splash 前置门覆盖侧边栏偏好加载：showNavigation 在 activeTab!=null 时才为 true，
            // 而 navigate 离开 Splash 发生在偏好 ready 之后，故侧边栏首帧即用最终展开态。
            YanamixNavigationScaffold(
                layout = navigationLayout,
                items = navigationItems,
                compactItems = compactItems,
                // 「同步」项是**动作**不是目的地（ADR-0072 决策 G）：只开 sheet，不切 tab、不动任何标签栈。
                // 竖屏下同一次点击里 Drawer 会自行收起（foundation 的 `onItemSelected` 之后即收起），
                // 两段动画并发、不加任何延时的理由见 ADR-0072 v1.4。
                onItemSelected = { id ->
                    if (id == NavId.Sync) {
                        syncSheetOpen = true
                    } else {
                        navRouteFor(id)?.let { route -> nav.navigateTo(route) }
                    }
                },
                modifier = Modifier.fillMaxSize(),
                showNavigation = showNavigation,
                backLabel = backLabel,
                onBack = { nav.goBack() },
                snackbarHost = {
                    // 播放页锁定期间不呈现 snackbar。业务消息照常进入 manager（不丢），只是不显示。
                    if (shellChrome.snackbar) {
                        AppSnackbarHost(
                            manager = snackbarManager,
                            modifier = Modifier.padding(horizontal = spacingM, vertical = spacingM),
                        )
                    }
                },
                // 顶部内嵌：锁定时归零（标题栏已隐藏，画面铺满客户区）；解锁/全屏既有行为不变。
                contentTopInset = shellChrome.contentTopInset,
                // 进入播放器时收起侧边栏（对齐 try-mpv-overlay 合并前行为）：播放覆盖层已渲染在内容区内、
                // 侧边栏保持可见，收起是为让播放画面获得更大横向空间。playerRoute 作为一次性信号，
                // 每次进/换播放器触发收起；退出播放器（playerRoute 变 null）不强制展开，沿用用户当前状态。
                // 该临时收起不写回偏好；用户点展开/收起按钮时才持久化。
                sideNavigationResetSignal = playerRoute,
                sideNavigationResetExpanded = playerRoute?.let { false },
                sideNavigationExpandedPreference = sideNavigationExpandedPreference,
                sideNavigationExpandedPreferenceReady = sideNavigationExpandedPreferenceReady,
                onSideNavigationExpandedPreferenceChange = { expanded ->
                    sideNavigationExpandedPreference = expanded
                    appScope.launchSettingsWrite(settingsWriteErrors, "AppShell", "writeSideNavigationExpanded") {
                        settingsStore.writeBoolean(SideNavigationExpandedKey, expanded)
                    }
                },
                // 整页毛玻璃背景图源（媒体库 / 详情经 onPageBackdropChange 上报）：非空时导航壳在侧边栏
                // 与内容区之下铺满整窗（含侧边栏区域）的模糊背景图 + 遮罩，形成连续整窗毛玻璃底；侧边栏
                // 另叠更实遮罩（更厚磨砂玻璃）。为 null（关闭 / 非场景页 / 加载态离开上下文）走原纯色底。
                frostedBackdropUrl = effectiveFrostedBackdropUrl,
                // 毛玻璃遮罩强度（外观设置，用户可分别调节）：内容区较通透 / 侧边栏更实。
                frostedContentScrimAlpha = frostedContentScrimAlpha,
                frostedSidebarScrimAlpha = frostedSidebarScrimAlpha,
                // 背景模糊半径（外观设置，用户可调）。
                frostedBackdropBlurDp = frostedBackdropBlurDp,
                // 页面过渡动画进行中时背景层推迟换图（性能）：见 PageTransitionRegistry。
                pageTransitions = pageTransitions,
                sidebarServers = sidebarServers,
                sidebarServersLoading = sidebarServersLoading,
                sidebarServersError = sidebarServersError,
                onSidebarServersRetry = {
                    sidebarServersError = null
                    requestSidebarServersRefresh()
                },
                onSidebarServerSelected = { serverId ->
                    val target = sidebarServers.firstOrNull { it.id == serverId }
                        ?: return@YanamixNavigationScaffold
                    if (!target.loggedIn) {
                        requestServerLogin(ServerId(serverId))
                    } else {
                        appScope.launch {
                            when (val serverResult = serverRepo.server(ServerId(serverId))) {
                                is DomainResult.Success -> {
                                    val server = serverResult.value
                                    if (!server.loggedIn) {
                                        loggedOutServers = loggedOutServers + (server.id to server.name)
                                        requestServerLogin(server.id)
                                    } else {
                                        when (val activateResult = serverRepo.activateServer(server.id)) {
                                            is DomainResult.Success -> {
                                                loggedOutServers = loggedOutServers - server.id
                                                nav.setActiveServer(server)
                                                nav.navigateTo(AppRoute.Library)
                                            }
                                            is DomainResult.Failure -> {
                                                sidebarServersError = activateResult.error.toDisplayMessage()
                                            }
                                        }
                                    }
                                }
                                is DomainResult.Failure -> sidebarServersError = serverResult.error.toDisplayMessage()
                            }
                        }
                    }
                },
                onSidebarServerRemoved = { serverId ->
                    val previous = sidebarServers
                    val updated = previous.filterNot { it.id == serverId }
                    sidebarServers = updated
                    sidebarServersError = null
                    sidebarServerMutations.submit(
                        SidebarServerMutationCommand(
                            execute = {
                                serverRepo.updateServerPinnedToSidebar(
                                    serverId = ServerId(serverId),
                                    pinned = false,
                                )
                            },
                            onSuccess = {
                                if (updated.isEmpty() && sidebarServers.isEmpty()) {
                                    sidebarSortingExitSignal += 1
                                }
                                serverManagementHolder.refreshAfterExternalChange()
                            },
                            onFailure = { error ->
                                sidebarServers = previous
                                sidebarServersError = strings.sidebarRemoveFailed(error.toDisplayMessage())
                            },
                        ),
                    )
                },
                onSidebarServersReordered = { orderedIds ->
                    val previous = sidebarServers
                    val previousById = previous.associateBy { it.id }
                    sidebarServers = orderedIds.mapNotNull(previousById::get)
                    sidebarServersError = null
                    sidebarServerMutations.submit(
                        SidebarServerMutationCommand(
                            execute = { serverRepo.reorderSidebarServers(orderedIds.map(::ServerId)) },
                            onSuccess = {},
                            onFailure = { error ->
                                sidebarServers = previous
                                sidebarServersError = strings.sidebarReorderFailed(error.toDisplayMessage())
                            },
                        ),
                    )
                },
                sidebarSortingExitSignal = sidebarSortingExitSignal,
                onSidebarSortingChanged = { sidebarSorting = it },
                // 同步中心 side sheet（ADR-0072 决策 E）：壳层覆盖层，**不是目的地**——经导航壳的
                // overlay 槽位渲染，故 z 序在内容区、底部栏与竖屏 Drawer 之上。`showNavigation` 参与
                // 开合判断：播放器全屏时导航面整体隐藏，sheet 也随之压下（回到非全屏即按 syncSheetOpen 恢复）。
                //
                // **为什么必须在这个槽位里，而不是像 .4 那样放在壳外同一个 Box 里**：面板的「跟随侧边栏
                // 毛玻璃」质感由 `Modifier.navigationOverlaySurface` 提供，它读的是导航壳内部 provide 的
                // `LocalNavigationFrosted`。放在壳外读到的是默认上下文（alpha 恒 0）⇒ 面板永远是纯色平面，
                // 真机截图里就是那块「纯灰面板」（ADR-0072 决策 E v1.6）。
                overlay = {
                    if (syncCenterHolder != null) {
                        YanamixSideSheet(
                            open = syncSheetOpen && showNavigation,
                            onDismissRequest = { syncSheetOpen = false },
                            scrimContentDescription = strings.syncSheetClose,
                        ) {
                            SyncCenterContent(
                                state = syncCenterHolder.state.collectAsState().value,
                                onCancel = syncCenterHolder::cancel,
                                onRetry = syncCenterHolder::retry,
                                onDiscard = syncCenterHolder::discard,
                                onClearAll = syncCenterHolder::clearAll,
                                onConfirmClear = syncCenterHolder::confirmClear,
                                onDismissClear = syncCenterHolder::dismissClear,
                                // 重新登录：走既有的内联登录流（与服务器卡片 / Blocked 提示同一入口），
                                // 并显式关掉 sheet——那是导航切换，下面那条 LaunchedEffect 也会关，
                                // 这里关一次不依赖时序。
                                onReLogin = { serverId ->
                                    syncSheetOpen = false
                                    requestServerLogin(ServerId(serverId))
                                },
                            )
                        }
                    }
                },
            ) { padding ->
                // Nav3 条目工厂（ADR-0033）：所有可入标签栈的路由在此登记；四个标签共用同一 entryProvider，
                // 每个标签的 NavDisplay 仅渲染各自栈内条目。Player / Splash 不入栈，不在此登记。
                // 子页 Holder 经 nav.entryHolder(条目键) 懒建、随出栈释放（ADR-0033 D2-A）；根页 Holder 用壳层
                // appScope 记忆（活在 AnimatedContent 之上，切标签不销毁）。媒体库 / 详情等自绘避让页透传
                // contentPadding，其余页在条目外层套 padding。
                val appEntryProvider = entryProvider<AppRoute> {
                    entry<AppRoute.ServerManagement> {
                        ServerManagementEntryContent(
                            pendingServerLoginIdState = pendingServerLoginIdState,
                            loggedOutServersState = loggedOutServersState,
                            nav = nav,
                            padding = padding,
                            activeServerState = activeServerState,
                            blockedSyncServers = blockedSyncServers,
                            serverManagementHolder = serverManagementHolder,
                            requestSidebarServersRefresh = ::requestSidebarServersRefresh,
                        )
                    }
                    entry<AppRoute.Library> {
                        LibraryEntryContent(
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            activeServerState = activeServerState,
                            libraryHolder = libraryHolder,
                            libraryTopStartInset = libraryTopStartInset,
                            libraryNavButtonTopAnchor = libraryNavButtonTopAnchor,
                            libraryDynamicThemeEnabled = libraryDynamicThemeEnabled,
                            frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                            onSceneSeedChange = onSceneSeedChange,
                            onPageBackdropChange = onPageBackdropChange,
                            requestServerLogin = ::requestServerLogin,
                        )
                    }
                    entry<AppRoute.Search> {
                        SearchEntryContent(
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            activeServerState = activeServerState,
                            searchHolder = rootPageHolders.searchHolder,
                            aggregateSearchHolder = aggregateSearchHolder,
                            aggregationEnabled = aggregationEnabled,
                            requestServerLogin = ::requestServerLogin,
                        )
                    }
                    entry<AppRoute.Favorites> {
                        FavoritesEntryContent(
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            activeServerState = activeServerState,
                            favoritesHolder = rootPageHolders.favoritesHolder,
                            aggregateFavoritesHolder = aggregateFavoritesHolder,
                            aggregationEnabled = aggregationEnabled,
                            requestServerLogin = ::requestServerLogin,
                        )
                    }
                    // 聚合历史（ADR-0042 §6）：第 6 个条件顶层目的地。Holder 仅在聚合模式开启时存在；
                    // 若栈仍指向本 route 但开关已关（Holder 为 null），显式提示前往设置开启，不静默空白。
                    // 跳转与收藏页一致：电影进详情，剧集进剧集详情并带播放目标 ref。
                    entry<AppRoute.AggregateHistory> {
                        AggregateHistoryEntryContent(
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            aggregateHistoryHolder = aggregateHistoryHolder,
                        )
                    }
                    entry<AppRoute.Details> { route ->
                        DetailsEntryContent(
                            route = route,
                            loggedOutServersState = loggedOutServersState,
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            activeServerState = activeServerState,
                            blockedSyncServers = blockedSyncServers,
                            aggregationEnabled = aggregationEnabled,
                            detailDynamicThemeEnabled = detailDynamicThemeEnabled,
                            frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                            onSceneSeedChange = onSceneSeedChange,
                            onPageBackdropChange = onPageBackdropChange,
                            requestServerLogin = ::requestServerLogin,
                            isServerLoggedIn = ::isServerLoggedIn,
                            showBlockedServerPrompt = ::showBlockedServerPrompt,
                            runBlockedWrite = ::runBlockedWrite,
                            mediaRepo = mediaRepo,
                            playbackUseCase = playbackUseCase,
                            resolvePlaybackTargetUseCase = resolvePlaybackTargetUseCase,
                            trackSelectionRepository = trackSelectionRepository,
                            mediaUserDataUseCase = mediaUserDataUseCase,
                            dataChangeBus = dataChangeBus,
                            cachedMediaSummarySource = cachedMediaSummarySource,
                            cachedPlaybackTracksSource = cachedPlaybackTracksSource,
                            findSameMediaAcrossServersUseCase = findSameMediaAcrossServersUseCase,
                            evaluateCrossServerEpisodeCopiesUseCase = evaluateCrossServerEpisodeCopiesUseCase,
                            serverRepo = serverRepo,
                            settingsRepository = settingsRepository,
                            pendingOperationStore = pendingOperationStore,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                            orientationUi = orientationUi,
                            onPortraitPlayerNavigationRequested = onPortraitPlayerNavigationRequested,
                            pageTransitions = pageTransitions,
                        )
                    }
                    entry<AppRoute.PersonDetails> { route ->
                        PersonDetailsEntryContent(
                            route = route,
                            loggedOutServersState = loggedOutServersState,
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            activeServerState = activeServerState,
                            requestServerLogin = ::requestServerLogin,
                            isServerLoggedIn = ::isServerLoggedIn,
                            mediaRepo = mediaRepo,
                            cachedMediaSummarySource = cachedMediaSummarySource,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                        )
                    }
                    entry<AppRoute.LibraryBrowse> { route ->
                        LibraryBrowseEntryContent(
                            route = route,
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            activeServerState = activeServerState,
                            requestServerLogin = ::requestServerLogin,
                            mediaRepo = mediaRepo,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                        )
                    }
                    entry<AppRoute.MediaList> { route ->
                        MediaListEntryContent(
                            route = route,
                            loggedOutServersState = loggedOutServersState,
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            activeServerState = activeServerState,
                            requestServerLogin = ::requestServerLogin,
                            isServerLoggedIn = ::isServerLoggedIn,
                            mediaRepo = mediaRepo,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                        )
                    }
                    entry<AppRoute.Settings> {
                        SettingsEntryContent(
                            logViewerDetachedState = logViewerDetachedState,
                            logViewerFocusRequestState = logViewerFocusRequestState,
                            nav = nav,
                            padding = padding,
                            settingsHolder = settingsHolder,
                            uiFormFactor = uiFormFactor,
                        )
                    }
                    entry<AppRoute.AppearanceSettings> {
                        AppearanceSettingsEntryContent(
                            frostedPreviewActiveState = frostedPreviewActiveState,
                            frostedPreviewExitSignalState = frostedPreviewExitSignalState,
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            settingsRepository = settingsRepository,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                            settingsWriteErrors = settingsWriteErrors,
                            systemBackHandler = systemBackHandler,
                            syncSheetOpen = syncSheetOpen,
                            systemAccentArgb = globalTheme.systemAccentArgb,
                        )
                    }
                    entry<AppRoute.AggregationSettings> {
                        AggregationSettingsEntryContent(
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            settingsRepository = settingsRepository,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                        )
                    }
                    entry<AppRoute.MediaLibrarySettings> {
                        MediaLibrarySettingsEntryContent(
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            settingsRepository = settingsRepository,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                        )
                    }
                    entry<AppRoute.Diagnostics> {
                        DiagnosticsEntryContent(
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                            orientationUi = orientationUi,
                            uiFormFactor = uiFormFactor,
                            windowSizeClass = windowSizeClass,
                            layoutProfile = layoutProfile,
                            inputProfile = inputProfile,
                            adaptiveLayoutSize = adaptiveLayoutSize,
                            isTv = isTv,
                            platformServices = platformServices,
                            platformDiagnosticsConfig = platformDiagnosticsConfig,
                            dataDiagnosticsConfig = dataDiagnosticsConfig,
                            networkState = networkState,
                        )
                    }
                    // 关于页：只读信息子页，从设置页进入。版本号来自构建期生成的 YanamixAppVersion，
                    // 平台 / 播放器后端 / 数据源复用本次装配已有的诊断配置，不新增数据来源。
                    entry<AppRoute.About> {
                        AboutEntryContent(
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                            platformDiagnosticsConfig = platformDiagnosticsConfig,
                            dataDiagnosticsConfig = dataDiagnosticsConfig,
                        )
                    }
                    // 开源许可页：关于页 Licenses 入口 push 进入的静态列表子页，点击条目跳项目主页。
                    entry<AppRoute.OpenSourceLicenses> {
                        OpenSourceLicensesEntryContent(
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                        )
                    }
                    entry<AppRoute.IconManagement> { route ->
                        IconManagementEntryContent(
                            route = route,
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            serverManagementHolder = serverManagementHolder,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                            iconPackRepo = iconPackRepo,
                        )
                    }
                    // 播放器交互设置（try-mpv-overlay 引入）：作为可入栈子页登记，从设置页进入。
                    entry<AppRoute.PlayerInteractionSettings> {
                        PlayerInteractionSettingsEntryContent(
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                            settingsWriteErrors = settingsWriteErrors,
                            playerInteractionSettingsRepository = playerInteractionSettingsRepository,
                        )
                    }
                    // 播放器设置：后端选择（桌面独占分组）+ 播放缓存（双端）。可入栈子页，从设置页进入。
                    entry<AppRoute.PlayerBackendSettings> {
                        PlayerBackendSettingsEntryContent(
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                            uiFormFactor = uiFormFactor,
                            settingsWriteErrors = settingsWriteErrors,
                            playerBackendSettingsRepository = playerBackendSettingsRepository,
                            playerCacheSettingsRepository = playerCacheSettingsRepository,
                            playerCacheOptions = playerCacheOptions,
                            playerEngineSettingsRepository = playerEngineSettingsRepository,
                        )
                    }
                    entry<AppRoute.MpvOptionsSettings> {
                        MpvOptionsSettingsEntryContent(
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                            settingsWriteErrors = settingsWriteErrors,
                            playerEngineSettingsRepository = playerEngineSettingsRepository,
                            appScope = appScope,
                        )
                    }
                    // 弹幕设置（ADR-0039）：从主设置页剥离为独立可入栈子页，从设置页进入。
                    entry<AppRoute.DanmakuSettings> {
                        DanmakuSettingsEntryContent(
                            nav = nav,
                            padding = padding,
                            strings = strings,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                            settingsWriteErrors = settingsWriteErrors,
                            danmakuSettingsRepository = danmakuSettingsRepository,
                            danmakuFontStore = danmakuFontStore,
                            tokenStore = tokenStore,
                        )
                    }
                    // 日志查看器：从主设置页进入,查看应用日志历史记录，以及 mpv 后端日志（若该端有）。
                    entry<AppRoute.LogViewer> {
                        LogViewerEntryContent(
                            logViewerDetachedState = logViewerDetachedState,
                            nav = nav,
                            padding = padding,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                            platformServices = platformServices,
                            logStorage = logStorage,
                            mpvLogStore = mpvLogStore,
                            currentRouteState = currentRouteState,
                            detachedWindowRenderer = detachedWindowRenderer,
                        )
                    }
                }

                // 标签互切 = 淡入淡出（ADR-0032 §3 TabSwitch）；每个标签独立 NavDisplay，其栈内 push/pop 由
                // NavDisplay 自身横向滑动动画驱动。活动标签为 null = Splash 前置态。tabSaveableStateHolder 按标签
                // 保存离屏子树 rememberSaveable（含 NavDisplay 内建 SaveableStateHolder 持有的条目滚动/翻页位置），
                // 叠加 appScope/entryHolder 存活的数据 Holder = 切走再切回「数据 + 界面位置」全保留（ADR-0033 D2）。
                tabTransition.AnimatedContent(
                    transitionSpec = { fadeIn(tween()) togetherWith fadeOut(tween()) },
                    modifier = Modifier.fillMaxSize(),
                ) { tab ->
                    if (tab == null) {
                        SplashContent()
                    } else {
                        tabSaveableStateHolder.SaveableStateProvider(tab) {
                            NavDisplay(
                                backStack = nav.backStackFor(tab),
                                onBack = { nav.goBack() },
                                // 按**条目自身路由**提供图片日志页面标识，而不是读全局 currentRoute。
                                //
                                // 为什么必须如此：currentRoute 是全局单值，进播放器后即变为 Player；而播放
                                // 覆盖层盖在标签内容之上、底层页面**并未卸载**（仍在组合）。底层卡片一旦因
                                // 滚动复用 / 服务器切换 / identityRevision 变化而刷新 identity，就会重新读取
                                // 该值并捕获到 Player——日志遂出现「播放器 · Images/Primary」这种不可能的组合
                                //（播放器只有一张 logo，且那些 URL 来自多台不同服务器的列表卡片）。
                                //
                                // 改按组合树位置提供后，页面归属由「这段 UI 属于哪个路由」决定，与时间无关，
                                // 故任何时刻重新捕获都拿到同一个值，窗口期彻底消失（ADR-0048 决策 17）。
                                entryProvider = { key ->
                                    val delegate = appNavigationEntry(key, appEntryProvider)
                                    val pageScope = key.route::class.simpleName ?: ImageLogScope.UnknownPage
                                    // NavEntry 的「包装」构造器（entry, content）专为此设计：沿用原 entry 的
                                    // key / contentKey / metadata（NavDisplay 依赖它们做动画与状态保存），
                                    // 只替换内容。显式标注类型参数以消除与 4 参构造器的重载歧义。
                                    //
                                    // 不用 NavDisplay 的 entryDecorators：那需要连默认装饰器列表一并复现
                                    // （含 rememberSaveableStateHolderNavEntryDecorator 等状态保存装饰器），
                                    // 漏一个就静默丢掉既有行为；包装 entry 只加一层 Provider，风险最小。
                                    NavEntry<AppNavigationEntry>(delegate) {
                                        if (navigationWorkObserver != null) {
                                            ObserveNavigationComposition(navigationWorkObserver, NavigationWorkStage.Entry)
                                        }
                                        // 本条目的栈内 enter/exit 过渡是否在跑，就地登记进壳层的页面过渡表：
                                        // 整窗毛玻璃背景据此把换图推迟到滑动结束。Nav3 在每个条目内容外层
                                        // 提供 LocalNavAnimatedContentScope，故这里读到的正是驱动本条目滑动的
                                        // 那个 Transition——与顶层 tabTransition 同口径直接问真实动画状态，
                                        // 不用 delay / 超时 / 轮询推测动画结束。
                                        val entryTransition = LocalNavAnimatedContentScope.current.transition
                                        pageTransitions.Register(
                                            entryTransition.isRunning ||
                                                entryTransition.currentState != entryTransition.targetState,
                                        )
                                        // 本次访问令牌：图片日志树的硬边界（ADR-0048 决策 24）。
                                        // remember 无 key，故它随本条目的组合实例存活；条目出栈再入栈
                                        // 会重新组合 → 新令牌 → 新一批图片另开一棵日志树，而不是追加进
                                        // 上次那棵（那棵的排序时间钉在首次出现的时刻、早已沉到列表底部）。
                                        val pageVisit = remember { nextImagePageVisitToken(pageScope) }
                                        CompositionLocalProvider(
                                            LocalImagePageScope provides pageScope,
                                            LocalImagePageVisit provides pageVisit,
                                        ) {
                                            if (navigationWorkObserver == null) {
                                                delegate.Content()
                                            } else {
                                                Box(Modifier.fillMaxSize().observeNavigationWork(navigationWorkObserver, NavigationWorkStage.Entry)) {
                                                    delegate.Content()
                                                }
                                            }
                                        }
                                    }
                                },
                                transitionSpec = {
                                    slideInHorizontally(initialOffsetX = { it }) togetherWith
                                        slideOutHorizontally(targetOffsetX = { -it })
                                },
                                popTransitionSpec = {
                                    slideInHorizontally(initialOffsetX = { -it }) togetherWith
                                        slideOutHorizontally(targetOffsetX = { it })
                                },
                                predictivePopTransitionSpec = {
                                    slideInHorizontally(initialOffsetX = { -it }) togetherWith
                                        slideOutHorizontally(targetOffsetX = { it })
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
                // 播放覆盖层（对齐 try-mpv-overlay 合并前）：渲染在 scaffold 内容区**内部**，盖在当前标签
                // NavDisplay 之上、侧边栏之内——窗口态下侧边栏/返回入口仍可见，播放画面只占内容区。全屏态由
                // showNavigation=false 收起导航骨架、windowOverlay 隐藏标题栏，画面铺满客户区（桌面端另经
                // onPlayerFullscreenChanged 移窗 + canvas reparent）。playerOverlay 状态不变，换集仍原地换源
                //（ADR-0029）。系统返回在 NavDisplay 之后组合，LIFO 优先消费用于退出播放；退出后交回 NavDisplay。
                // 播放覆盖层的进出过渡动画：进入横向滑入；退出按渲染能力分流。ComposeCanvas 视频与 UI
                // 同属 Compose 场景，保留 route snapshot 到退出动画结束，并先 pause 保持最后帧。mpv `--wid`
                // 与透明 overlay 是钉在屏幕坐标的原生窗口，不随 Compose graphicsLayer 平移，仍在 route 变 null
                // 时立即卸载，仅让不透明黑色容器滑出，避免「背景滑、视频钉住」撕裂。
                //
                // contentKey 语义：AnimatedVisibility 只看布尔 visible，换集（replaceCurrent 换新 Player 实例，route
                // 仍非空 → visible 恒 true）与全屏切换（仅改 playerFullscreen，route 引用不变 → visible 恒 true）
                // 均**不触发过渡**，PlayerRoute 留原 slot 不重建——ADR-0029 原地换源与 ADR-0033 v1.4 单一稳定调用点
                // 约束均不破。动画为纯 UI 呈现，时长为呈现参数、非功能限制/超时（与 ADR-0031/§4 定性一致）。
                AnimatedVisibility(
                    visibleState = playerOverlayVisibility,
                    // 进入：从右滑入（与栈内 push 同向）；退出：向右滑出（与 pop 同向）。
                    enter = slideInHorizontally(tween()) { it },
                    exit = slideOutHorizontally(tween()) { it },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    // 播放器主体：**单一稳定调用点**。窗口态/全屏态/锁态切换时，PlayerRoute 始终处于同一组合树
                    // 位置（PlayerOverlayChromeLayout 内容槽的首子节点），只变**修饰符取值**（背景铺色开关、
                    // 嵌入区 padding / 返回避让），并只在窗口态非锁定**追加/移除尾部兄弟节点** PageBackButton。
                    // 切勿按 fullscreen/locked 分成两个结构不同的调用点——那会让切换时 Compose 从一分支销毁
                    // PlayerRoute、在另一分支重建，导致 mpv 播放器 / surface 绑定 / 全屏控制器整体拆毁重建。
                    // 返回避让顶距无条件计算（含 WindowInsets 读取），与 PageBackAction 同口径（pageBackAvoidanceTop）。
                    val avoidanceTop = pageBackAvoidanceTop(navigationLayout, windowContentTopPadding)
                    PlayerOverlayChromeLayout(
                        locked = playerLockState.isLocked,
                        fullscreenActive = fullscreenActive,
                        contentPadding = padding,
                        backAvoidanceTop = avoidanceTop,
                        // 窗口态铺不透明页面色盖住底下详情；全屏态不铺色，让视频画布铺满客户区。
                        // ComposeCanvas 退出期 snapshot 仍在，保持播放器背景；native route 卸载后使用黑色块滑出。
                        pageColor = MaterialTheme.colorScheme.background,
                        playerContentPresent = playerRoute != null,
                        overlay = {
                            // 窗口态返回浮层：与其他次级页面同位同式（内容区左上角，横屏避开侧边栏与桌面标题
                            // 拖拽带）。作为**尾部条件兄弟节点**追加/移除，不改前面 PlayerRoute 的组合位置；
                            // 锁定/全屏时一并卸载。退出滑动期一并卸载。
                            val backRoute = playerRoute
                            if (backRoute != null && shellChrome.pageBackButton) {
                                PageBackButton(
                                    backLabel = backRoute.backLabel(strings) ?: strings.back,
                                    onBack = { activePlayerRoute?.let(requestPlayerExit) },
                                    layout = navigationLayout,
                                    contentPadding = padding,
                                    contentTopInset = windowContentTopPadding,
                                    modifier = Modifier.align(Alignment.TopStart),
                                )
                            }
                        },
                    ) {
                        // playerRoute 是 active route 或 ComposeCanvas 退出 snapshot；native 路径不会生成 snapshot。
                        playerRoute?.let { route ->
                            CompositionLocalProvider(LocalPlayerDiagnosticScenario provides playerDiagnosticScenario) {
                            PlayerRoute(
                                mediaRef = route.mediaRef,
                                resume = route.resume,
                                startPosition = route.startPosition,
                                playbackUseCase = playbackUseCase,
                                playerFactory = playerFactory,
                                trackSelectionRepository = trackSelectionRepository,
                                danmakuUseCase = danmakuUseCase,
                                danmakuSettingsRepository = danmakuSettingsRepository,
                                danmakuFontStore = danmakuFontStore,
                                playerInteractionSettingsRepository = playerInteractionSettingsRepository,
                                playerEngineSettingsRepository = playerEngineSettingsRepository,
                                appLogger = appLogger,
                                onDanmakuSettingsWriteFailure = { operation, error ->
                                    settingsWriteErrors.report("PlayerDanmakuEffect", operation, error)
                                },
                                onExit = { activePlayerRoute?.let(requestPlayerExit) },
                                isExiting = playerExitInProgress,
                                colorScheme = playerColorScheme,
                                isFullscreen = fullscreenActive,
                                // TV 不显示全屏按钮（进入即自动全屏，返回直接退出播放器）。
                                onToggleFullscreen = if (isTv) {
                                    null
                                } else {
                                    { playerFullscreen = !playerFullscreen }
                                },
                                onPlayEpisode = { episodeRef ->
                                    runBlockedAction(episodeRef.serverId) {
                                        nav.replaceCurrent(AppRoute.Player(episodeRef, resume = true))
                                    }
                                },
                                videoSurface = playerVideoSurface,
                                seekPreviewProvider = seekPreviewProvider,
                                // 页面会话锁态：壳层持有唯一实例，路由只读它；换集/全屏不重建本调用点。
                                pageLock = playerLockState,
                            )
                            }
                        }
                        // 系统返回：仅在播放态注册（NavDisplay 之后组合，LIFO 优先消费用于退出播放）；退出滑动期
                        // route 已 null → 不再拦截，交回 NavDisplay。位置固定，不随 PageBackButton 增删漂移。
                        // `!syncSheetOpen`：sheet 盖在播放器之上时，一次返回应先关 sheet（顶层槽位），
                        // 而不是退出播放——深层槽位注册更晚，LIFO 下会压过顶层，故显式让位（同 `!sidebarSorting`）。
                        // 锁定期间仍注册（消费系统返回），但动作是空操作：一次返回既不退出播放也不解锁，
                        // 只有解除按钮能离开锁定态。不注册会让返回穿透到底层导航。
                        systemBackHandler(activePlayerRoute != null && !sidebarSorting && !syncSheetOpen) {
                            if (!playerLockState.isLocked) {
                                activePlayerRoute?.let(requestPlayerExit)
                            }
                        }
                    }
                }
            }
            // 登录弹窗（重新登录）的呈现门控：锁定播放页时不呈现（登录状态本身不变，仅不显示）。
            val inlineServer = if (shellChrome.appDialog) {
                inlineLoginServerId?.let { requestedId ->
                    (serverManagementState as? ServerManagementUiState.Content)
                        ?.servers
                        ?.firstOrNull { it.id == requestedId }
                }
            } else {
                null
            }
            inlineServer?.let { server ->
                ServerLoginDialog(
                    title = strings.relogin,
                    initialServerUrl = server.baseUrl,
                    initialServerName = server.name,
                    initialAlternateLines = server.alternateLines,
                    operation = (serverManagementState as? ServerManagementUiState.Content)
                        ?.operation
                        ?: me.paxton.yanamix.feature.servermanagement.ServerManagementOperation.Idle,
                    message = (serverManagementState as? ServerManagementUiState.Content)?.dialogMessage,
                    confirmText = strings.relogin,
                    onDismiss = {
                        inlineLoginServerId = null
                        serverManagementHolder.clearDialogMessage()
                    },
                    onDialogMessageCleared = serverManagementHolder::clearDialogMessage,
                    onTestConnection = serverManagementHolder::testConnection,
                    onLogin = { serverName, url, alternateLines, username, password ->
                        serverManagementHolder.login(
                            serverName = serverName,
                            serverUrl = url,
                            alternateLines = alternateLines,
                            username = username,
                            password = password,
                        ) { authenticated ->
                            inlineLoginServerId = null
                            loggedOutServers = loggedOutServers - authenticated.id
                            if (activeServer?.id == authenticated.id) {
                                nav.setActiveServer(authenticated)
                            }
                            requestSidebarServersRefresh()
                        }
                    },
                )
            }
        }
        // 全屏时隐藏窗口标题栏 chrome（桌面自定义标题栏），让播放铺满整个客户区；播放页锁定时同样隐藏
        // （含标题栏让位的那段空白），锁定不改变窗口 placement，只收起应用 chrome。
        if (shellChrome.windowTitleBar) {
            windowOverlay?.invoke()
        }
    }

    // 独立日志窗口（ADR-0049）：在主窗口组合树内 compose 第二个原生窗口，故其内容继承同一 Koin 容器。
    // 位置刻意放在图片 CompositionLocalProvider **之内**（Box 之外）：日志查看器今天不渲染图片，但该契约是
    // 通用的，下一个放进独立窗口的页面若拿到默认 LocalImageLoader=null / 未认证的 identity resolver，会静默
    // 降级成图片不显示或 401，且其请求日志丢失页面归属。放在 Provider 内则与主窗口内页面同源。
    // 主题与 adaptive local 仍须自补（见 DetachedWindowSpec KDoc）：前者由具体 YanamixTheme 调用提供，
    // 后者按承载窗口宽度算出，沿用主窗口的值会得到错误尺寸类。
    if (logViewerDetached && detachedWindowRenderer != null && detachedLogViewerHolder != null) {
        val detachedHolder = detachedLogViewerHolder.value
        val detachedTitle = localizedAppText(simplifiedChinese = "日志查看器", english = "Log viewer")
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
                    AdaptiveScaffold(
                        inputMode = LocalInputMode.current,
                        uiFormFactor = uiFormFactor,
                    ) {
                        DetachedLogViewerContent(
                            holder = detachedHolder.app,
                            alwaysOnTop = logViewerAlwaysOnTop,
                            onToggleAlwaysOnTop = { logViewerAlwaysOnTop = !logViewerAlwaysOnTop },
                            mpvHolder = detachedHolder.mpv,
                        )
                    }
                }
            }
        }
        detachedWindowRenderer(detachedSpec)
    }
    }
}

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

internal class PlayerExitPresentationState {    private var exitingRoute by mutableStateOf<AppRoute.Player?>(null)

    val isRetainingRoute: Boolean
        get() = exitingRoute != null

    fun beginExit(route: AppRoute.Player, retainPlayerContent: Boolean) {
        exitingRoute = route.takeIf { retainPlayerContent }
    }

    fun presentedRoute(activeRoute: AppRoute.Player?): AppRoute.Player? = activeRoute ?: exitingRoute

    fun finishExit() {
        exitingRoute = null
    }
}

/** 播放覆盖层的三态背景：全屏透明、有播放器内容时页面色、native route 卸载后为黑色。 */
internal fun playerOverlayContainerColor(
    fullscreenActive: Boolean,
    playerContentPresent: Boolean,
    pageColor: Color,
): Color? = when {
    fullscreenActive -> null
    playerContentPresent -> pageColor
    else -> Color.Black
}

internal fun handleServerIconSelectionDone(
    refreshServerManagement: () -> Unit,
    goBack: () -> Boolean,
) {
    refreshServerManagement()
    goBack()
}
