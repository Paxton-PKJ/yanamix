package me.paxton.yanamix.appshell

import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import me.paxton.yanamix.appshell.diagnostics.LibraryStartupProbe
import me.paxton.yanamix.appshell.image.AppImageRuntimeInput
import me.paxton.yanamix.appshell.image.appImageRuntimeOrSplash
import me.paxton.yanamix.appshell.image.clearFailedImagesOnReconnect
import me.paxton.yanamix.appshell.image.rememberAppImageRuntimeOwner
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.appshell.theme.AnimatedSceneTheme
import me.paxton.yanamix.data.aggregation.AggregateContentUseCase
import me.paxton.yanamix.data.aggregation.EvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.FindSameMediaAcrossServersUseCase
import me.paxton.yanamix.data.cache.CacheCleaner
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.data.image.ServerImageRequestResolution
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.playback.CachedPlaybackTracksSource
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.data.playback.SeekPreviewProvider
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.data.sync.PendingOperationSynchronizer
import me.paxton.yanamix.data.sync.SyncQueueObserver
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.image.ImageRequestPolicy
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.IconPackRepository
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.feature.library.LibraryWorkloadDiagnostics
import me.paxton.yanamix.feature.servermanagement.ServerCardDetailsCacheStoreImpl
import me.paxton.yanamix.feature.settings.SettingsWriteErrors
import me.paxton.yanamix.feature.settings.launchSettingsWrite
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.ui.adaptive.AdaptiveScaffold
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalAdaptiveLayoutSize
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.adaptive.LocalIsTv
import me.paxton.yanamix.ui.adaptive.LocalLayoutProfile
import me.paxton.yanamix.ui.adaptive.LocalOrientationUi
import me.paxton.yanamix.ui.adaptive.LocalUiFormFactor
import me.paxton.yanamix.ui.adaptive.LocalWindowSizeClass
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalNavigationWorkObserver
import me.paxton.yanamix.ui.foundation.component.PortraitNavigationActionSize
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationScaffold
import me.paxton.yanamix.ui.foundation.component.yanamixSafeDrawingTopInset
import me.paxton.yanamix.ui.foundation.i18n.OperationalErrorCode
import me.paxton.yanamix.ui.foundation.i18n.presentOperationalError
import me.paxton.yanamix.ui.foundation.image.FailedImageRegistry
import me.paxton.yanamix.ui.foundation.image.ImageLogScope
import me.paxton.yanamix.ui.foundation.image.ImageSourceIdentity
import me.paxton.yanamix.ui.foundation.image.ImageSourceIdentityResolver
import me.paxton.yanamix.ui.foundation.image.ImageSourceResolution
import me.paxton.yanamix.ui.foundation.image.ImageSourceResolutionCache
import me.paxton.yanamix.ui.foundation.image.LocalFailedImageRegistry
import me.paxton.yanamix.ui.foundation.image.LocalImageIdentityRevision
import me.paxton.yanamix.ui.foundation.image.LocalImageLoader
import me.paxton.yanamix.ui.foundation.image.LocalImagePageScope
import me.paxton.yanamix.ui.foundation.image.LocalImageSourceIdentityResolver
import me.paxton.yanamix.ui.foundation.image.LocalImageSourceResolutionCache
import me.paxton.yanamix.ui.foundation.shortcut.DesktopShortcutHandler
import me.paxton.yanamix.ui.foundation.shortcut.LocalDesktopShortcutRegistry
import me.paxton.yanamix.ui.foundation.shortcut.ShortcutScope
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry
import me.paxton.yanamix.ui.foundation.transition.Register
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.strings.ProvideAppDisplayLanguage
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore
import okio.FileSystem
import okio.Path.Companion.toPath
import org.koin.compose.getKoin
import org.koin.compose.koinInject
import org.koin.core.KoinApplication
import org.koin.core.module.Module

@Composable
fun YanamixApp(
    application: KoinApplication,
    hasRealDataSource: Boolean,
    playerBackendDiagnosticsConfig: PlayerBackendDiagnosticsConfig,
    platformDiagnosticsConfig: PlatformDiagnosticsConfig,
    inputMode: InputMode = InputMode.Touch,
    uiFormFactor: UiFormFactor = UiFormFactor.Handheld,
    windowOverlay: (@Composable () -> Unit)? = null,
    windowContentTopPadding: Dp = 0.dp,
    onPortraitPlayerNavigationRequested: () -> Unit = {},
    systemBackHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit = { _, _ -> },
    onDarkThemeChanged: (Boolean) -> Unit = {},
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
) {
    val dataDiagnosticsConfig = if (hasRealDataSource) {
        DataDiagnosticsConfig.emby(playerBackendDiagnosticsConfig)
    } else {
        DataDiagnosticsConfig.fake(playerBackendDiagnosticsConfig)
    }
    YanamixApplicationContext(
        application = application,
        createApplication = { error("Pre-built KoinApplication must be reused") },
    ) {
        ProvideAppDisplayLanguage(AppLanguageSettings.lockedDisplayLanguage) {
            AdaptiveScaffold(
                inputMode = inputMode,
                uiFormFactor = uiFormFactor,
            ) {
                ResolvedYanamixTheme(onDarkThemeChanged = onDarkThemeChanged) { globalTheme ->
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
                        hasRealDataSource = hasRealDataSource,
                        startupProbe = startupProbe,
                    )
                }
            }
        }
    }
}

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
    onDarkThemeChanged: (Boolean) -> Unit = {},
    onPlayerFullscreenChanged: (Boolean) -> Unit = {},
    playerVideoSurface: (@Composable (me.paxton.yanamix.videoplayer.api.MediaPlayer, androidx.compose.ui.Modifier) -> Unit)? = null,
    retainPlayerContentOnExit: Boolean = false,
    detachedWindowRenderer: DetachedWindowRenderer? = null,
    mpvLogStore: MpvLogStore? = null,
    playerDiskCacheDirectoryPath: String? = null,
    startupProbe: LibraryStartupProbe? = null,
    // Platform entry owns the process container; previews/tests may omit it.
    application: KoinApplication? = null,
) {
    val resolvedApplication = rememberYanamixApplication(application) {
        createYanamixApplication(
            platformModule = platformModule,
            dataModule = dataModule,
            datasourceModule = datasourceModule,
            playerBackendModule = playerBackendModule,
            uiFormFactor = uiFormFactor,
        )
    }
    YanamixApp(
        application = resolvedApplication,
        hasRealDataSource = datasourceModule != null,
        playerBackendDiagnosticsConfig = playerBackendDiagnosticsConfig,
        platformDiagnosticsConfig = platformDiagnosticsConfig,
        inputMode = inputMode,
        uiFormFactor = uiFormFactor,
        windowOverlay = windowOverlay,
        windowContentTopPadding = windowContentTopPadding,
        onPortraitPlayerNavigationRequested = onPortraitPlayerNavigationRequested,
        systemBackHandler = systemBackHandler,
        onDarkThemeChanged = onDarkThemeChanged,
        onPlayerFullscreenChanged = onPlayerFullscreenChanged,
        playerVideoSurface = playerVideoSurface,
        retainPlayerContentOnExit = retainPlayerContentOnExit,
        detachedWindowRenderer = detachedWindowRenderer,
        mpvLogStore = mpvLogStore,
        playerDiskCacheDirectoryPath = playerDiskCacheDirectoryPath,
        startupProbe = startupProbe,
    )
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
                val shellStrings = resolveAppShellStrings()
                snackbarManager.show(
                    AppSnackbarMessage(
                        text = presentOperationalError(OperationalErrorCode.AppShellPageFailed, shellStrings.language),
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
    val nav = remember(appScope, appLogger) { AppNavigationState(holderScope = appScope, logger = appLogger) }
    val currentRouteState = nav.currentRoute.collectAsState()
    val currentRoute by currentRouteState
    var previousRouteForSnackbar by remember { mutableStateOf(currentRoute) }
    LaunchedEffect(currentRoute) {
        if (currentRoute != previousRouteForSnackbar) {
            previousRouteForSnackbar = currentRoute
            snackbarManager.clear()
        }
    }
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
        SettingsWriteErrors(logger = appLogger) { _ ->
            appScope.launch {
                val shellStrings = resolveAppShellStrings()
                snackbarManager.show(
                    AppSnackbarMessage(
                        text = shellStrings.settingsSaveFailed(
                            presentOperationalError(OperationalErrorCode.SettingsSaveFailed, shellStrings.language),
                        ),
                        severity = me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity.Error,
                    ),
                )
            }
        }
    }

    val detachedLogViewer = rememberAppDetachedLogViewerState(
        appScope = appScope,
        logStorage = logStorage,
        mpvLogStore = mpvLogStore,
        detachedWindowRenderer = detachedWindowRenderer,
        onFailure = reportScopeFailure,
        appLogger = appLogger,
    )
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
    val syncQueue = rememberAppSyncQueue(
        pendingOperationSynchronizer, syncQueueObserver, pendingOperationStore, serverRepo, appScope,
    )
    val blockedSyncServers = syncQueue.blockedSyncServers
    val syncShellUiState = syncQueue.shellUiState
    val syncCenterHolder = syncQueue.centerHolder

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
    ObserveAppSessionRestore(
        serverRepo = serverRepo,
        activeServer = activeServer,
        aggregationEnabled = aggregationEnabled,
        logger = appLogger,
    )

    // 全局主题由 ResolvedYanamixTheme 解析，场景主题只处理当前页面的取色与过渡。
    val sceneTheme = rememberAppSceneTheme(
        currentRoute, globalTheme, libraryDynamicThemeEnabled, detailDynamicThemeEnabled,
        frostedPageBackgroundEnabled, pageTransitions, tabTransitionRunning,
    )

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
    LaunchedEffect(platformServices.networkMonitor, failedImageRegistry) {
        clearFailedImagesOnReconnect(
            networkStates = platformServices.networkMonitor.state,
            failedImageRegistry = failedImageRegistry,
        )
    }
    val imageRuntimeOwner = rememberAppImageRuntimeOwner(
        AppImageRuntimeInput(imagePlatformContext, cacheDir, tokenResolver, appLogger, startupProbe, imageRequestPolicy),
    )

    // 诊断自动播放场景（仅桌面统一采集显式提供）：离开 Splash 后在当前活动服务器上直接打开指定条目并全屏。
    val diagnosticScenario = LocalDiagnosticPlaybackScenario.current
    val playerDiagnosticScenario = remember(diagnosticScenario) { diagnosticScenario?.toPlayerScenario() }
    val startupNavigation = rememberAppStartupNavigation(
        nav, settingsStore, settingsRepository, serverRepo, imageRuntimeOwner, diagnosticScenario, startupProbe, appLogger,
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
    val serverCardDetailsCacheStore = remember(settingsStore, appLogger) {
        ServerCardDetailsCacheStoreImpl(settingsStore, logger = appLogger)
    }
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
    // 先等 settingsRepository 完成启动加载再订阅，使 drop(1) 始终跳过已持久化的初始档位而非默认值，
    // 仅在用户真正改档时清缓存。图片磁盘缓存不清——URL 变化天然产生新 disk key，
    // 旧字节由 Coil LRU 自然淘汰，无需主动删（避免重复下载已缓存的其它档位）。
    LaunchedEffect(settingsRepository, sqlCacheLifecycle, imageLoader) {
        settingsRepository.awaitLoaded()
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
    val aggregateFavoritesHolder = rootPageHolders.aggregateFavoritesHolder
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

    val playerOverlay = rememberAppPlayerOverlayState(
        currentRoute = currentRoute,
        nav = nav,
        isTv = isTv,
        diagnosticScenario = diagnosticScenario,
        retainPlayerContentOnExit = retainPlayerContentOnExit,
        onPlayerFullscreenChanged = onPlayerFullscreenChanged,
    )

    // 标签栏显隐：Splash 前置态（activeTab==null）隐藏；播放器全屏时也隐藏导航骨架与窗口标题栏；
    // 播放页锁定后壳层一切 chrome 同样不呈现（只留播放画面与播放器内的解除按钮）。
    val shellChrome = playerPageShellChrome(
        locked = playerOverlay.lockState.isLocked,
        fullscreenActive = playerOverlay.fullscreenActive,
        hasActiveTab = activeTab != null,
        windowContentTopPadding = windowContentTopPadding,
    )
    val strings = appShellStrings()
    val showNavigation = shellChrome.navigation
    val syncTriggerFocusRequester = remember { FocusRequester() }
    val navigationItems = appNavigationItemsWithSyncBadge(
        activeTab = activeTab,
        aggregationEnabled = aggregationEnabled,
        syncBadge = syncShellUiState?.badge,
        strings = strings,
        syncFocusRequester = syncTriggerFocusRequester,
    )
    val compactItems = compactNavigationItems(navigationItems)
    // side sheet 的**单一**开合状态（ADR-0072 决策 E：横竖屏共用一份，不做两份）。rememberSaveable：
    // Android 旋转屏幕后 sheet 不应自己关掉。
    val syncSheetOpenState = rememberSaveable { mutableStateOf(false) }
    var syncSheetOpen by syncSheetOpenState
    // 导航切换自动关闭（ADR-0072 决策 E）：切标签、进任何页面都关掉 sheet——它不是目的地，
    // 用户离开原页面后它不该还悬在那里。首次组合时本 effect 也会跑一次（false → false，无副作用）。
    LaunchedEffect(activeTab, currentRoute) {
        syncSheetOpen = false
    }
    // 锁定播放页时立即收起 sync sheet：navigation=false 已使它不呈现，这里再显式关一次状态位，
    // 避免解锁后它又自己弹回去（锁定期间不应有应用弹窗「挂起等解锁」）。
    LaunchedEffect(playerOverlay.lockState.isLocked) {
        if (playerOverlay.lockState.isLocked) syncSheetOpen = false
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
    // 竖屏悬浮导航按钮顶部相对内容区原点的偏移：topSafeInset + spacingS（无系统栏与刘海时为 spacingS）。
    // 用于把媒体库页服务器标识的顶部对齐到按钮顶部，使两者视觉同行。
    val libraryNavButtonTopAnchor = if (navigationLayout == YanamixNavigationLayout.Bottom) {
        yanamixSafeDrawingTopInset() + spacingS
    } else {
        0.dp
    }
    val backLabel = currentRoute.backLabel(strings)

    val sidebarServers = rememberAppSidebarServersState(
        serverRepo = serverRepo,
        appScope = appScope,
        activeServerState = activeServerState,
        imageSourceResolutionCache = imageSourceResolutionCache,
    )

    fun showBlockedServerSnackbar(serverId: ServerId) {
        val serverName = sidebarServers.serverDisplayName(serverId)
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
    }

    fun showBlockedServerPrompt(serverId: ServerId) {
        val serverName = sidebarServers.serverDisplayName(serverId)
        // 保留：这是「用户在 Blocked 期间主动发起写操作」时的既有 P4f 行为（见下方 runBlockedAction），
        // 直接把他带到登录流程并将受阻原因直接展示在重新登录弹窗内，避免 Snackbar 被弹窗遮挡或静默超时；
        // 若用户取消重新登录或弹窗无法打开，再由 onBlockedReloginDismissed 回落到带「查看」动作的根级 Snackbar。
        sidebarServers.requestBlockedLogin(
            serverId = serverId,
            blockedReason = strings.syncBlockedServer(serverName),
        )
    }

    fun runBlockedAction(serverId: ServerId, action: () -> Unit) {
        if (serverId.value in blockedSyncServers) {
            showBlockedServerPrompt(serverId)
            return
        }
        action()
    }

    ObserveAppSyncFeedback(
        blockedSyncServers, syncShellUiState, sidebarServers.serversState, sidebarServers.loggedOutServersState,
        syncSheetOpenState, snackbarManager, strings,
    )

    fun isServerLoggedIn(serverId: ServerId): Boolean =
        sidebarServers.isServerLoggedIn(activeServer, serverId)

    // 排序态优先消费系统返回；播放器返回处理在下方据此禁用，保证一次返回只退出排序态。
    systemBackHandler(sidebarServers.sorting) {
        sidebarServers.exitSorting()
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

    val desktopShortcutRegistry = LocalDesktopShortcutRegistry.current
    if (desktopShortcutRegistry != null && inputProfile == InputMode.Pointer) {
        DesktopAppShellShortcuts(
            registry = desktopShortcutRegistry,
            isPageLocked = playerOverlay.lockState.isLocked,
            isSplash = currentRoute is AppRoute.Splash,
            onBeforeNavigateSearch = {
                if (syncSheetOpen) syncSheetOpen = false
                if (sidebarServers.sorting) sidebarServers.exitSorting()
            },
            onNavigateSearch = { nav.navigateTo(AppRoute.Search) },
            onFallbackBack = { nav.goBack() },
        )
    }

    // 每标签一份 SaveableStateHolder 槽位：保存离屏标签子树的 rememberSaveable（含各 NavDisplay 内建
    // SaveableStateHolder 的条目滚动/翻页位置），切回时恢复界面位置（ADR-0033 D2）。系统返回不再在此统一
    // 注册——标签内返回交给各标签 NavDisplay 自身（栈空即交还系统），播放覆盖层返回在其覆盖层内单独注册。
    val tabSaveableStateHolder = rememberSaveableStateHolder()

    // 图片日志页面标识的**壳层兜底值**：只覆盖不在标签栈内渲染的图片（如侧边栏服务器图标、
    // 播放覆盖层）。标签栈内的页面各自由 NavDisplay 的 entryProvider 按条目自身路由覆盖此值
    // （见 AppRouteHost），故这里取全局 currentRoute 不会造成错标。
    //
    // 为何不能只靠这个全局值：它随导航变化，而播放覆盖层盖在标签内容之上、底层页面并未卸载，
    // 底层卡片刷新 identity 时会读到「当前」路由，日志遂错标成播放器（ADR-0048 决策 17）。
    // 存内部标识而非文案：日志查看器经 logPageLabel 映射成本地化页面名后再展示。
    val imagePageScope = currentRoute::class.simpleName ?: ImageLogScope.UnknownPage

    val routeHostDependencies = AppRouteHostDependencies(
        appScope = appScope,
        serverRepo = serverRepo,
        mediaRepo = mediaRepo,
        cachedMediaSummarySource = cachedMediaSummarySource,
        cachedPlaybackTracksSource = cachedPlaybackTracksSource,
        iconPackRepo = iconPackRepo,
        playbackUseCase = playbackUseCase,
        resolvePlaybackTargetUseCase = resolvePlaybackTargetUseCase,
        trackSelectionRepository = trackSelectionRepository,
        mediaUserDataUseCase = mediaUserDataUseCase,
        dataChangeBus = dataChangeBus,
        findSameMediaAcrossServersUseCase = findSameMediaAcrossServersUseCase,
        evaluateCrossServerEpisodeCopiesUseCase = evaluateCrossServerEpisodeCopiesUseCase,
        settingsRepository = settingsRepository,
        pendingOperationStore = pendingOperationStore,
        playerInteractionSettingsRepository = playerInteractionSettingsRepository,
        playerEngineSettingsRepository = playerEngineSettingsRepository,
        playerCacheSettingsRepository = playerCacheSettingsRepository,
        playerCacheOptions = playerCacheOptions,
        danmakuSettingsRepository = danmakuSettingsRepository,
        danmakuFontStore = danmakuFontStore,
        tokenStore = tokenStore,
        settingsWriteErrors = settingsWriteErrors,
        platformServices = platformServices,
        platformDiagnosticsConfig = platformDiagnosticsConfig,
        dataDiagnosticsConfig = dataDiagnosticsConfig,
        logStorage = logStorage,
        mpvLogStore = mpvLogStore,
        snackbarManager = snackbarManager,
        detachedWindowRenderer = detachedWindowRenderer,
        appLogger = appLogger,
    )
    val playerDependencies = AppPlayerDependencies(
        playbackUseCase = playbackUseCase,
        playerFactory = playerFactory,
        trackSelectionRepository = trackSelectionRepository,
        danmakuUseCase = danmakuUseCase,
        danmakuSettingsRepository = danmakuSettingsRepository,
        danmakuFontStore = danmakuFontStore,
        playerInteractionSettingsRepository = playerInteractionSettingsRepository,
        playerEngineSettingsRepository = playerEngineSettingsRepository,
        seekPreviewProvider = seekPreviewProvider,
        appLogger = appLogger,
        settingsWriteErrors = settingsWriteErrors,
        snackbarManager = snackbarManager,
        appScope = appScope,
        playerVideoSurface = playerVideoSurface,
        playerDiagnosticScenario = playerDiagnosticScenario,
    )

    CompositionLocalProvider(
        LocalAppSnackbarManager provides snackbarManager,
        LocalImageLoader provides imageLoader,
        LocalFailedImageRegistry provides failedImageRegistry,
        LocalImageSourceIdentityResolver provides imageSourceIdentityResolver,
        LocalImageSourceResolutionCache provides imageSourceResolutionCache,
        LocalImageIdentityRevision provides sidebarServers.revision,
        LocalImagePageScope provides imagePageScope,
        LocalNavigationWorkObserver provides navigationWorkObserver,
    ) {
        // 根级键门控：锁定播放页时消费普通应用键（Tab/方向/F5 等）；仅当解除按钮**确实持有焦点**时才把
        // Enter/Space 放行给真实的解除处理器，此外只放行明确的 OS 窗口组合 Alt+F4。挂在这里是因为只有根上的
        // preview 阶段能无条件截住任何焦点路径下的键事件。unlockFocused 惰性读取，避免焦点变化触发整棵重组。
        Box(
            modifier = Modifier.fillMaxSize().playerPageLockKeyGate(
                locked = playerOverlay.lockState.isLocked,
                unlockFocused = { playerOverlay.lockState.isUnlockFocused },
                onRequestUnlockFocus = { playerOverlay.lockState.requestUnlockFocus() },
            ),
        ) {
            AnimatedSceneTheme(targetScheme = sceneTheme.sceneTarget) {
                // Splash 前置门覆盖侧边栏偏好加载：showNavigation 在 activeTab!=null 时才为 true，
                // 而 navigate 离开 Splash 发生在偏好 ready 之后，故侧边栏首帧即用最终展开态。
                val sidebarServerActions = AppSidebarServerActions(
                    serverRepo, appScope, nav, sidebarServers.mutations, strings,
                    sidebarServers::requestLogin, serverManagementHolder::refreshAfterExternalChange,
                    sidebarServers.serversState, sidebarServers.errorState, sidebarServers.loggedOutServersState,
                    sidebarServers.sortingExitSignalState,
                )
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
                    sideNavigationResetSignal = playerOverlay.presentedRoute,
                    sideNavigationResetExpanded = playerOverlay.presentedRoute?.let { false },
                    sideNavigationExpandedPreference = sideNavigationExpandedPreference,
                    sideNavigationExpandedPreferenceReady = sideNavigationExpandedPreferenceReady,
                    onSideNavigationExpandedPreferenceChange = { expanded ->
                        sideNavigationExpandedPreference = expanded
                        appScope.launchSettingsWrite(settingsWriteErrors, "AppShell", "writeSideNavigationExpanded") {
                            settingsStore.writeBoolean(SideNavigationExpandedKey, expanded)
                            settingsWriteErrors.reportInfo(
                                tag = "AppShell",
                                operation = "setting_side_navigation_expanded_updated",
                                message = "Setting updated: side_navigation_expanded=$expanded",
                                extras = mapOf(
                                    LogContext.EXTRA_SETTING_KEY to "side_navigation_expanded",
                                    LogContext.EXTRA_SETTING_VALUE to expanded.toString(),
                                ),
                            )
                        }
                    },
                    // 整页毛玻璃背景图源（媒体库 / 详情经 onPageBackdropChange 上报）：非空时导航壳在侧边栏
                    // 与内容区之下铺满整窗（含侧边栏区域）的模糊背景图 + 遮罩，形成连续整窗毛玻璃底；侧边栏
                    // 另叠更实遮罩（更厚磨砂玻璃）。为 null（关闭 / 非场景页 / 加载态离开上下文）走原纯色底。
                    frostedBackdropUrl = sceneTheme.effectiveFrostedBackdropUrl,
                    // 毛玻璃遮罩强度（外观设置，用户可分别调节）：内容区较通透 / 侧边栏更实。
                    frostedContentScrimAlpha = frostedContentScrimAlpha,
                    frostedSidebarScrimAlpha = frostedSidebarScrimAlpha,
                    // 背景模糊半径（外观设置，用户可调）。
                    frostedBackdropBlurDp = frostedBackdropBlurDp,
                    // 页面过渡动画进行中时背景层推迟换图（性能）：见 PageTransitionRegistry。
                    pageTransitions = pageTransitions,
                    sidebarServers = sidebarServers.servers,
                    sidebarServersLoading = sidebarServers.loading,
                    sidebarServersError = sidebarServers.error?.toDisplayMessage(
                        strings = strings,
                        language = LocalAppDisplayLanguage.current,
                    ),
                    onSidebarServersRetry = sidebarServers::retryRefresh,
                    onSidebarServerSelected = sidebarServerActions::select,
                    onSidebarServerRemoved = sidebarServerActions::remove,
                    onSidebarServersReordered = sidebarServerActions::reorder,
                    sidebarSortingExitSignal = sidebarServers.sortingExitSignal,
                    onSidebarSortingChanged = { sidebarServers.sorting = it },
                    // 同步中心 side sheet（ADR-0072 决策 E）：壳层覆盖层，**不是目的地**——经导航壳的
                    // overlay 槽位渲染，故 z 序在内容区、底部栏与竖屏 Drawer 之上。`showNavigation` 参与
                    // 开合判断：播放器全屏时导航面整体隐藏，sheet 也随之压下（回到非全屏即按 syncSheetOpen 恢复）。
                    //
                    // **为什么必须在这个槽位里，而不是像 .4 那样放在壳外同一个 Box 里**：面板的「跟随侧边栏
                    // 毛玻璃」质感由 `Modifier.navigationOverlaySurface` 提供，它读的是导航壳内部 provide 的
                    // `LocalNavigationFrosted`。放在壳外读到的是默认上下文（alpha 恒 0）⇒ 面板永远是纯色平面，
                    // 真机截图里就是那块「纯灰面板」（ADR-0072 决策 E v1.6）。
                    overlay = {
                        AppSyncSideSheet(
                            syncCenterHolder = syncCenterHolder,
                            syncSheetOpenState = syncSheetOpenState,
                            showNavigation = showNavigation,
                            strings = strings,
                            requestServerLogin = sidebarServers::requestLogin,
                            restoreFocusRequester = syncTriggerFocusRequester,
                        )
                    },
                ) { padding ->
                    AppRouteHost(
                        tabTransition = tabTransition,
                        tabSaveableStateHolder = tabSaveableStateHolder,
                        state = AppRouteHostState(
                            nav = nav,
                            currentRouteState = currentRouteState,
                            activeServerState = activeServerState,
                            rootPageHolders = rootPageHolders,
                            sidebarServers = sidebarServers,
                            detachedLogViewer = detachedLogViewer,
                            sceneTheme = sceneTheme,
                            blockedSyncServers = blockedSyncServers,
                            aggregationEnabled = aggregationEnabled,
                            libraryDynamicThemeEnabled = libraryDynamicThemeEnabled,
                            detailDynamicThemeEnabled = detailDynamicThemeEnabled,
                            frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                            syncSheetOpen = syncSheetOpen,
                            systemAccentArgb = globalTheme.systemAccentArgb,
                            networkState = networkState,
                        ),
                        chrome = AppRouteHostChrome(
                            padding = padding,
                            strings = strings,
                            navigationLayout = navigationLayout,
                            windowContentTopPadding = windowContentTopPadding,
                            libraryTopStartInset = libraryTopStartInset,
                            libraryNavButtonTopAnchor = libraryNavButtonTopAnchor,
                            orientationUi = orientationUi,
                            uiFormFactor = uiFormFactor,
                            desktopMediampAvailable = isDesktopMediampBackendAvailable(playerFactory.capabilities),
                            windowSizeClass = windowSizeClass,
                            layoutProfile = layoutProfile,
                            inputProfile = inputProfile,
                            adaptiveLayoutSize = adaptiveLayoutSize,
                            isTv = isTv,
                            onPortraitPlayerNavigationRequested = onPortraitPlayerNavigationRequested,
                            pageTransitions = pageTransitions,
                            navigationWorkObserver = navigationWorkObserver,
                            systemBackHandler = systemBackHandler,
                        ),
                        actions = AppRouteHostActions(
                            isServerLoggedIn = ::isServerLoggedIn,
                            showBlockedServerPrompt = ::showBlockedServerPrompt,
                            runBlockedAction = ::runBlockedAction,
                        ),
                        dependencies = routeHostDependencies,
                    )
                    AppPlayerOverlayHost(
                        state = playerOverlay,
                        presentation = AppPlayerOverlayPresentation(
                            shellChrome = shellChrome,
                            navigationLayout = navigationLayout,
                            padding = padding,
                            windowContentTopPadding = windowContentTopPadding,
                            strings = strings,
                            playerColorScheme = sceneTheme.playerColorScheme,
                            isTv = isTv,
                            sidebarSorting = sidebarServers.sorting,
                            syncSheetOpen = syncSheetOpen,
                        ),
                        dependencies = playerDependencies,
                        nav = nav,
                        runBlockedAction = ::runBlockedAction,
                        systemBackHandler = systemBackHandler,
                    )
                }
                AppInlineReloginDialog(
                    showDialog = shellChrome.appDialog,
                    inlineLoginServerIdState = sidebarServers.inlineLoginServerIdState,
                    inlineLoginBlockedReasonState = sidebarServers.inlineLoginBlockedReasonState,
                    loggedOutServersState = sidebarServers.loggedOutServersState,
                    activeServerState = activeServerState,
                    serverManagementHolder = serverManagementHolder,
                    serverManagementState = serverManagementState,
                    nav = nav,
                    strings = strings,
                    requestSidebarServersRefresh = sidebarServers::requestRefresh,
                    onBlockedReloginDismissed = ::showBlockedServerSnackbar,
                )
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
        AppDetachedLogViewerHost(
            state = detachedLogViewer,
            detachedWindowRenderer = detachedWindowRenderer,
            globalTheme = globalTheme,
            uiFormFactor = uiFormFactor,
            platformServices = platformServices,
            platformDiagnosticsConfig = platformDiagnosticsConfig,
            dataDiagnosticsConfig = dataDiagnosticsConfig,
            networkState = networkState,
            logStorage = logStorage,
            mpvLogStore = mpvLogStore,
        )
    }
}

internal fun handleServerIconSelectionDone(
    refreshServerManagement: () -> Unit,
    goBack: () -> Boolean,
) {
    refreshServerManagement()
    goBack()
}

@Composable
internal fun DesktopAppShellShortcuts(
    registry: me.paxton.yanamix.ui.foundation.shortcut.DesktopShortcutRegistry,
    isPageLocked: Boolean,
    isSplash: Boolean,
    onBeforeNavigateSearch: () -> Unit,
    onNavigateSearch: () -> Unit,
    onFallbackBack: () -> Boolean,
) {
    SideEffect {
        registry.isPageLocked = isPageLocked
    }
    DisposableEffect(registry) {
        onDispose {
            registry.isPageLocked = false
        }
    }
    // Priority 4: LIFO back stack (Escape) falling back to nav.goBack().
    DesktopShortcutHandler(scope = ShortcutScope.BackStack) { event ->
        if (event.type == KeyEventType.KeyDown && event.isUnmodified && event.key == Key.Escape) {
            if (event.isRepeat) {
                true
            } else {
                registry.backDispatcher.dispatchBack() || onFallbackBack()
            }
        } else {
            false
        }
    }
    // Priority 5: Global desktop navigation shortcuts (Ctrl+K, Ctrl+F, Alt+Left).
    DesktopShortcutHandler(scope = ShortcutScope.GlobalNavigation) { event ->
        if (event.type != KeyEventType.KeyDown) return@DesktopShortcutHandler false
        when {
            event.hasPrimaryModifier && !event.isAltPressed && !event.isShiftPressed &&
                (event.key == Key.K || event.key == Key.F) -> {
                if (isSplash) {
                    false
                } else {
                    if (!event.isRepeat) {
                        onBeforeNavigateSearch()
                        onNavigateSearch()
                    }
                    true
                }
            }

            event.isAltPressed && !event.hasPrimaryModifier && !event.isShiftPressed &&
                event.key == Key.DirectionLeft -> {
                if (event.isRepeat) {
                    true
                } else {
                    registry.backDispatcher.dispatchBack() || onFallbackBack()
                }
            }

            else -> false
        }
    }
}
