package me.paxton.yanamix.appshell

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import kotlinx.coroutines.CoroutineScope
import me.paxton.yanamix.appshell.navigation.AppNavigationEntry
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.navigation.NavTab
import me.paxton.yanamix.appshell.navigation.appNavigationEntry
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.data.aggregation.EvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.FindSameMediaAcrossServersUseCase
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.playback.CachedPlaybackTracksSource
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.IconPackRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.feature.settings.SettingsWriteErrors
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevelController
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.ui.adaptive.AdaptiveLayoutSize
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LayoutProfile
import me.paxton.yanamix.ui.adaptive.OrientationUi
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.adaptive.WindowSizeClass
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.NavigationWorkObserver
import me.paxton.yanamix.ui.foundation.component.NavigationWorkStage
import me.paxton.yanamix.ui.foundation.component.ObserveNavigationComposition
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.foundation.component.observeNavigationWork
import me.paxton.yanamix.ui.foundation.image.ImageLogScope
import me.paxton.yanamix.ui.foundation.image.LocalImagePageScope
import me.paxton.yanamix.ui.foundation.image.LocalImagePageVisit
import me.paxton.yanamix.ui.foundation.image.nextImagePageVisitToken
import me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry
import me.paxton.yanamix.ui.foundation.transition.Register
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore

internal class AppRouteHostState(
    val nav: AppNavigationState,
    val currentRouteState: State<AppRoute>,
    val activeServerState: State<ServerProfile?>,
    val rootPageHolders: AppRootPageHolders,
    val sidebarServers: AppSidebarServersState,
    val detachedLogViewer: AppDetachedLogViewerState,
    val sceneTheme: AppSceneTheme,
    val blockedSyncServers: Set<String>,
    val aggregationEnabled: Boolean,
    val libraryDynamicThemeEnabled: Boolean,
    val detailDynamicThemeEnabled: Boolean,
    val frostedPageBackgroundEnabled: Boolean,
    val syncSheetOpen: Boolean,
    val systemAccentArgb: Long?,
    val networkState: NetworkState,
)

internal class AppRouteHostChrome(
    val padding: PaddingValues,
    val strings: AppShellStrings,
    val navigationLayout: YanamixNavigationLayout,
    val windowContentTopPadding: Dp,
    val libraryTopStartInset: Dp,
    val libraryNavButtonTopAnchor: Dp,
    val orientationUi: OrientationUi,
    val uiFormFactor: UiFormFactor,
    val desktopMediampAvailable: Boolean = uiFormFactor == UiFormFactor.Desktop,
    val windowSizeClass: WindowSizeClass,
    val layoutProfile: LayoutProfile,
    val inputProfile: InputProfile,
    val adaptiveLayoutSize: AdaptiveLayoutSize,
    val isTv: Boolean,
    val onPortraitPlayerNavigationRequested: () -> Unit,
    val pageTransitions: PageTransitionRegistry,
    val navigationWorkObserver: NavigationWorkObserver?,
    val systemBackHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit,
)

internal class AppRouteHostActions(
    val isServerLoggedIn: (ServerId) -> Boolean,
    val showBlockedServerPrompt: (ServerId) -> Unit,
    val runBlockedAction: (ServerId, () -> Unit) -> Unit,
)

internal class AppRouteHostDependencies(
    val appScope: CoroutineScope,
    val serverRepo: ServerRepository,
    val mediaRepo: MediaRepository,
    val cachedMediaSummarySource: CachedMediaSummarySource,
    val cachedPlaybackTracksSource: CachedPlaybackTracksSource,
    val iconPackRepo: IconPackRepository,
    val playbackUseCase: PlaybackUseCase,
    val resolvePlaybackTargetUseCase: ResolvePlaybackTargetUseCase,
    val trackSelectionRepository: TrackSelectionRepository,
    val mediaUserDataUseCase: MediaUserDataUseCase,
    val dataChangeBus: DataChangeBus,
    val findSameMediaAcrossServersUseCase: FindSameMediaAcrossServersUseCase,
    val evaluateCrossServerEpisodeCopiesUseCase: EvaluateCrossServerEpisodeCopiesUseCase,
    val settingsRepository: SettingsRepository,
    val pendingOperationStore: PendingOperationStore?,
    val playerInteractionSettingsRepository: PlayerInteractionSettingsRepository,
    val playerEngineSettingsRepository: PlayerEngineSettingsRepository,
    val playerCacheSettingsRepository: PlayerCacheSettingsRepository,
    val playerCacheOptions: PlayerCacheOptions,
    val danmakuSettingsRepository: DanmakuSettingsRepository,
    val danmakuFontStore: DanmakuFontStore,
    val tokenStore: TokenStore,
    val settingsWriteErrors: SettingsWriteErrors,
    val platformServices: PlatformServices,
    val platformDiagnosticsConfig: PlatformDiagnosticsConfig,
    val dataDiagnosticsConfig: DataDiagnosticsConfig,
    val logStorage: LogStorage?,
    val mpvLogStore: MpvLogStore?,
    val snackbarManager: AppSnackbarManager,
    val detachedWindowRenderer: DetachedWindowRenderer?,
    val logLevelController: LogLevelController? = null,
    val appLogger: AppLogger? = null,
)

@Composable
internal fun AppRouteHost(
    tabTransition: Transition<NavTab?>,
    tabSaveableStateHolder: SaveableStateHolder,
    state: AppRouteHostState,
    chrome: AppRouteHostChrome,
    actions: AppRouteHostActions,
    dependencies: AppRouteHostDependencies,
) {
    val nav = state.nav
    val padding = chrome.padding
    val strings = chrome.strings
    val detailsSession = DetailsRouteSession(
        activeServerState = state.activeServerState,
        loggedOutServersState = state.sidebarServers.loggedOutServersState,
        blockedSyncServers = state.blockedSyncServers,
        aggregationEnabled = state.aggregationEnabled,
        requestServerLogin = state.sidebarServers::requestLogin,
        isServerLoggedIn = actions.isServerLoggedIn,
        showBlockedServerPrompt = actions.showBlockedServerPrompt,
        runBlockedAction = actions.runBlockedAction,
    )
    val detailsPresentation = DetailsRoutePresentation(
        padding = padding,
        strings = strings,
        detailDynamicThemeEnabled = state.detailDynamicThemeEnabled,
        frostedPageBackgroundEnabled = state.frostedPageBackgroundEnabled,
        onSceneSeedChange = state.sceneTheme.onSceneSeedChange,
        onPageBackdropChange = state.sceneTheme.onPageBackdropChange,
        navigationLayout = chrome.navigationLayout,
        windowContentTopPadding = chrome.windowContentTopPadding,
        orientationUi = chrome.orientationUi,
        onPortraitPlayerNavigationRequested = chrome.onPortraitPlayerNavigationRequested,
        pageTransitions = chrome.pageTransitions,
    )
    val detailsDependencies = DetailsRouteDependencies(
        mediaRepo = dependencies.mediaRepo,
        playbackUseCase = dependencies.playbackUseCase,
        resolvePlaybackTargetUseCase = dependencies.resolvePlaybackTargetUseCase,
        trackSelectionRepository = dependencies.trackSelectionRepository,
        mediaUserDataUseCase = dependencies.mediaUserDataUseCase,
        dataChangeBus = dependencies.dataChangeBus,
        cachedMediaSummarySource = dependencies.cachedMediaSummarySource,
        cachedPlaybackTracksSource = dependencies.cachedPlaybackTracksSource,
        findSameMediaAcrossServersUseCase = dependencies.findSameMediaAcrossServersUseCase,
        evaluateCrossServerEpisodeCopiesUseCase = dependencies.evaluateCrossServerEpisodeCopiesUseCase,
        serverRepo = dependencies.serverRepo,
        settingsRepository = dependencies.settingsRepository,
        pendingOperationStore = dependencies.pendingOperationStore,
    )

    // Nav3 条目工厂（ADR-0033）：所有可入标签栈的路由在此登记；四个标签共用同一 entryProvider，
    // 每个标签的 NavDisplay 仅渲染各自栈内条目。Player / Splash 不入栈，不在此登记。
    // 子页 Holder 经 nav.entryHolder(条目键) 懒建、随出栈释放（ADR-0033 D2-A）；根页 Holder 用壳层
    // appScope 记忆（活在 AnimatedContent 之上，切标签不销毁）。媒体库 / 详情等自绘避让页透传
    // contentPadding，其余页在条目外层套 padding。
    val appEntryProvider = entryProvider<AppRoute> {
        entry<AppRoute.ServerManagement> {
            ServerManagementEntryContent(
                pendingServerLoginIdState = state.sidebarServers.pendingServerLoginIdState,
                loggedOutServersState = state.sidebarServers.loggedOutServersState,
                nav = nav,
                padding = padding,
                activeServerState = state.activeServerState,
                blockedSyncServers = state.blockedSyncServers,
                serverManagementHolder = state.rootPageHolders.serverManagementHolder,
                requestSidebarServersRefresh = state.sidebarServers::requestRefresh,
            )
        }
        entry<AppRoute.Library> {
            LibraryEntryContent(
                nav = nav,
                padding = padding,
                strings = strings,
                activeServerState = state.activeServerState,
                libraryHolder = state.rootPageHolders.libraryHolder,
                libraryTopStartInset = chrome.libraryTopStartInset,
                libraryNavButtonTopAnchor = chrome.libraryNavButtonTopAnchor,
                libraryDynamicThemeEnabled = state.libraryDynamicThemeEnabled,
                frostedPageBackgroundEnabled = state.frostedPageBackgroundEnabled,
                onSceneSeedChange = state.sceneTheme.onSceneSeedChange,
                onPageBackdropChange = state.sceneTheme.onPageBackdropChange,
                requestServerLogin = state.sidebarServers::requestLogin,
            )
        }
        entry<AppRoute.Search> {
            SearchEntryContent(
                nav = nav,
                padding = padding,
                strings = strings,
                activeServerState = state.activeServerState,
                searchHolder = state.rootPageHolders.searchHolder,
                aggregateSearchHolder = state.rootPageHolders.aggregateSearchHolder,
                aggregationEnabled = state.aggregationEnabled,
                requestServerLogin = state.sidebarServers::requestLogin,
            )
        }
        entry<AppRoute.Favorites> {
            FavoritesEntryContent(
                nav = nav,
                padding = padding,
                strings = strings,
                activeServerState = state.activeServerState,
                favoritesHolder = state.rootPageHolders.favoritesHolder,
                aggregateFavoritesHolder = state.rootPageHolders.aggregateFavoritesHolder,
                aggregationEnabled = state.aggregationEnabled,
                requestServerLogin = state.sidebarServers::requestLogin,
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
                aggregateHistoryHolder = state.rootPageHolders.aggregateHistoryHolder,
            )
        }
        entry<AppRoute.Details> { route ->
            DetailsEntryContent(
                route = route,
                nav = nav,
                session = detailsSession,
                presentation = detailsPresentation,
                dependencies = detailsDependencies,
            )
        }
        entry<AppRoute.PersonDetails> { route ->
            PersonDetailsEntryContent(
                route = route,
                loggedOutServersState = state.sidebarServers.loggedOutServersState,
                nav = nav,
                padding = padding,
                strings = strings,
                activeServerState = state.activeServerState,
                requestServerLogin = state.sidebarServers::requestLogin,
                isServerLoggedIn = actions.isServerLoggedIn,
                mediaRepo = dependencies.mediaRepo,
                cachedMediaSummarySource = dependencies.cachedMediaSummarySource,
                navigationLayout = chrome.navigationLayout,
                windowContentTopPadding = chrome.windowContentTopPadding,
            )
        }
        entry<AppRoute.LibraryBrowse> { route ->
            LibraryBrowseEntryContent(
                route = route,
                nav = nav,
                padding = padding,
                strings = strings,
                activeServerState = state.activeServerState,
                requestServerLogin = state.sidebarServers::requestLogin,
                mediaRepo = dependencies.mediaRepo,
                navigationLayout = chrome.navigationLayout,
                windowContentTopPadding = chrome.windowContentTopPadding,
            )
        }
        entry<AppRoute.MediaList> { route ->
            MediaListEntryContent(
                route = route,
                loggedOutServersState = state.sidebarServers.loggedOutServersState,
                nav = nav,
                padding = padding,
                strings = strings,
                activeServerState = state.activeServerState,
                requestServerLogin = state.sidebarServers::requestLogin,
                isServerLoggedIn = actions.isServerLoggedIn,
                mediaRepo = dependencies.mediaRepo,
                navigationLayout = chrome.navigationLayout,
                windowContentTopPadding = chrome.windowContentTopPadding,
            )
        }
        entry<AppRoute.Settings> {
            SettingsEntryContent(
                logViewerDetachedState = state.detachedLogViewer.detachedState,
                logViewerFocusRequestState = state.detachedLogViewer.focusRequestState,
                nav = nav,
                padding = padding,
                settingsHolder = state.rootPageHolders.settingsHolder.value,
                uiFormFactor = chrome.uiFormFactor,
                desktopMediampAvailable = chrome.desktopMediampAvailable,
            )
        }
        entry<AppRoute.AppearanceSettings> {
            AppearanceSettingsEntryContent(
                frostedPreviewActiveState = state.sceneTheme.frostedPreviewActiveState,
                frostedPreviewExitSignalState = state.sceneTheme.frostedPreviewExitSignalState,
                nav = nav,
                padding = padding,
                strings = strings,
                settingsRepository = dependencies.settingsRepository,
                navigationLayout = chrome.navigationLayout,
                windowContentTopPadding = chrome.windowContentTopPadding,
                settingsWriteErrors = dependencies.settingsWriteErrors,
                systemBackHandler = chrome.systemBackHandler,
                syncSheetOpen = state.syncSheetOpen,
                systemAccentArgb = state.systemAccentArgb,
            )
        }
        entry<AppRoute.AggregationSettings> {
            AggregationSettingsEntryContent(
                nav = nav,
                padding = padding,
                strings = strings,
                settingsRepository = dependencies.settingsRepository,
                navigationLayout = chrome.navigationLayout,
                windowContentTopPadding = chrome.windowContentTopPadding,
                appLogger = dependencies.appLogger,
            )
        }
        entry<AppRoute.MediaLibrarySettings> {
            MediaLibrarySettingsEntryContent(
                nav = nav,
                padding = padding,
                strings = strings,
                settingsRepository = dependencies.settingsRepository,
                navigationLayout = chrome.navigationLayout,
                windowContentTopPadding = chrome.windowContentTopPadding,
                appLogger = dependencies.appLogger,
            )
        }
        entry<AppRoute.Diagnostics> {
            DiagnosticsEntryContent(
                nav = nav,
                padding = padding,
                strings = strings,
                navigationLayout = chrome.navigationLayout,
                windowContentTopPadding = chrome.windowContentTopPadding,
                orientationUi = chrome.orientationUi,
                uiFormFactor = chrome.uiFormFactor,
                windowSizeClass = chrome.windowSizeClass,
                layoutProfile = chrome.layoutProfile,
                inputProfile = chrome.inputProfile,
                adaptiveLayoutSize = chrome.adaptiveLayoutSize,
                isTv = chrome.isTv,
                platformServices = dependencies.platformServices,
                platformDiagnosticsConfig = dependencies.platformDiagnosticsConfig,
                dataDiagnosticsConfig = dependencies.dataDiagnosticsConfig,
                networkState = state.networkState,
                logStorage = dependencies.logStorage,
                mpvLogStore = dependencies.mpvLogStore,
                snackbarManager = dependencies.snackbarManager,
                logLevelController = dependencies.logLevelController,
            )
        }
        // 关于页：只读信息子页，从设置页进入。版本号来自构建期生成的 YanamixAppVersion，
        // 平台 / 播放器后端 / 数据源复用本次装配已有的诊断配置，不新增数据来源。
        entry<AppRoute.About> {
            AboutEntryContent(
                nav = nav,
                padding = padding,
                strings = strings,
                navigationLayout = chrome.navigationLayout,
                windowContentTopPadding = chrome.windowContentTopPadding,
                platformDiagnosticsConfig = dependencies.platformDiagnosticsConfig,
                dataDiagnosticsConfig = dependencies.dataDiagnosticsConfig,
            )
        }
        // 开源许可页：关于页 Licenses 入口 push 进入的静态列表子页，点击条目跳项目主页。
        entry<AppRoute.OpenSourceLicenses> {
            OpenSourceLicensesEntryContent(
                nav = nav,
                padding = padding,
                strings = strings,
                navigationLayout = chrome.navigationLayout,
                windowContentTopPadding = chrome.windowContentTopPadding,
            )
        }
        entry<AppRoute.IconManagement> { route ->
            IconManagementEntryContent(
                route = route,
                nav = nav,
                padding = padding,
                strings = strings,
                serverManagementHolder = state.rootPageHolders.serverManagementHolder,
                navigationLayout = chrome.navigationLayout,
                windowContentTopPadding = chrome.windowContentTopPadding,
                iconPackRepo = dependencies.iconPackRepo,
            )
        }
        // 播放器交互设置（try-mpv-overlay 引入）：作为可入栈子页登记，从设置页进入。
        entry<AppRoute.PlayerInteractionSettings> {
            PlayerInteractionSettingsEntryContent(
                nav = nav,
                padding = padding,
                strings = strings,
                navigationLayout = chrome.navigationLayout,
                windowContentTopPadding = chrome.windowContentTopPadding,
                settingsWriteErrors = dependencies.settingsWriteErrors,
                playerInteractionSettingsRepository = dependencies.playerInteractionSettingsRepository,
            )
        }
        // 桌面 MediaMP 的播放缓冲与引擎设置。
        entry<AppRoute.PlayerSettings> {
            PlayerSettingsEntryContent(
                nav = nav,
                padding = padding,
                strings = strings,
                navigationLayout = chrome.navigationLayout,
                windowContentTopPadding = chrome.windowContentTopPadding,
                uiFormFactor = chrome.uiFormFactor,
                settingsWriteErrors = dependencies.settingsWriteErrors,
                playerCacheSettingsRepository = dependencies.playerCacheSettingsRepository,
                playerCacheOptions = dependencies.playerCacheOptions,
                playerEngineSettingsRepository = dependencies.playerEngineSettingsRepository,
            )
        }
        entry<AppRoute.MpvOptionsSettings> {
            MpvOptionsSettingsEntryContent(
                nav = nav,
                padding = padding,
                strings = strings,
                navigationLayout = chrome.navigationLayout,
                windowContentTopPadding = chrome.windowContentTopPadding,
                settingsWriteErrors = dependencies.settingsWriteErrors,
                playerEngineSettingsRepository = dependencies.playerEngineSettingsRepository,
                appScope = dependencies.appScope,
            )
        }
        // 弹幕设置（ADR-0039）：从主设置页剥离为独立可入栈子页，从设置页进入。
        entry<AppRoute.DanmakuSettings> {
            DanmakuSettingsEntryContent(
                nav = nav,
                padding = padding,
                strings = strings,
                navigationLayout = chrome.navigationLayout,
                windowContentTopPadding = chrome.windowContentTopPadding,
                settingsWriteErrors = dependencies.settingsWriteErrors,
                danmakuSettingsRepository = dependencies.danmakuSettingsRepository,
                danmakuFontStore = dependencies.danmakuFontStore,
                tokenStore = dependencies.tokenStore,
            )
        }
        // 日志查看器：从主设置页进入,查看应用日志历史记录，以及 mpv 后端日志（若该端有）。
        entry<AppRoute.LogViewer> {
            LogViewerEntryContent(
                logViewerDetachedState = state.detachedLogViewer.detachedState,
                nav = nav,
                padding = padding,
                navigationLayout = chrome.navigationLayout,
                windowContentTopPadding = chrome.windowContentTopPadding,
                platformServices = dependencies.platformServices,
                platformDiagnosticsConfig = dependencies.platformDiagnosticsConfig,
                dataDiagnosticsConfig = dependencies.dataDiagnosticsConfig,
                networkState = state.networkState,
                logStorage = dependencies.logStorage,
                mpvLogStore = dependencies.mpvLogStore,
                snackbarManager = dependencies.snackbarManager,
                currentRouteState = state.currentRouteState,
                detachedWindowRenderer = dependencies.detachedWindowRenderer,
                logLevelController = dependencies.logLevelController,
                appLogger = dependencies.appLogger,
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
                            val navigationWorkObserver = chrome.navigationWorkObserver
                            if (navigationWorkObserver != null) {
                                ObserveNavigationComposition(navigationWorkObserver, NavigationWorkStage.Entry)
                            }
                            // 本条目的栈内 enter/exit 过渡是否在跑，就地登记进壳层的页面过渡表：
                            // 整窗毛玻璃背景据此把换图推迟到滑动结束。Nav3 在每个条目内容外层
                            // 提供 LocalNavAnimatedContentScope，故这里读到的正是驱动本条目滑动的
                            // 那个 Transition——与顶层 tabTransition 同口径直接问真实动画状态，
                            // 不用 delay / 超时 / 轮询推测动画结束。
                            val entryTransition = LocalNavAnimatedContentScope.current.transition
                            chrome.pageTransitions.Register(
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
                                    Box(
                                        Modifier.fillMaxSize().observeNavigationWork(
                                            navigationWorkObserver,
                                            NavigationWorkStage.Entry,
                                        ),
                                    ) {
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
}
