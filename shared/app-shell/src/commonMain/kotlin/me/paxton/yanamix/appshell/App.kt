package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.appshell.di.platformFakeModule
import me.paxton.yanamix.appshell.image.createImageHttpClient
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.data.dataFakeModule
import me.paxton.yanamix.data.dataRealServerModule
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.data.danmaku.danmakuModule
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.data.player.playerInteractionModule
import me.paxton.yanamix.danmaku.source.dandanplay.dandanplayModule as dandanplayProviderModule
import me.paxton.yanamix.danmaku.source.dandanplaycompatible.dandanplayCompatibleModule
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.media.MediaListFilter
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.feature.details.DetailsRoute
import me.paxton.yanamix.feature.diagnostics.DiagnosticsRoute
import me.paxton.yanamix.feature.diagnostics.PlatformDiagnosticsUiState
import me.paxton.yanamix.feature.library.LibraryRoute
import me.paxton.yanamix.feature.library.LibraryStateHolder
import me.paxton.yanamix.feature.librarybrowser.LibraryBrowserRoute
import me.paxton.yanamix.feature.librarybrowser.MediaListRoute
import me.paxton.yanamix.feature.persondetails.PersonDetailsRoute
import me.paxton.yanamix.feature.player.PlayerRoute
import me.paxton.yanamix.feature.search.SearchRoute
import me.paxton.yanamix.feature.search.SearchStateHolder
import me.paxton.yanamix.feature.servermanagement.ServerManagementRoute
import me.paxton.yanamix.feature.servermanagement.ServerManagementStateHolder
import me.paxton.yanamix.feature.settings.SettingsRoute
import me.paxton.yanamix.feature.settings.PlayerInteractionSettingsRoute
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.data.cache.CacheCleaner
import me.paxton.yanamix.data.cache.YanamixCache
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import okio.FileSystem
import okio.Path.Companion.toPath
import me.paxton.yanamix.ui.adaptive.AdaptiveScaffold
import me.paxton.yanamix.ui.adaptive.AdaptiveLayoutSize
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalAdaptiveLayoutSize
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.adaptive.LocalIsTv
import me.paxton.yanamix.ui.adaptive.LocalLayoutProfile
import me.paxton.yanamix.ui.adaptive.LocalOrientationUi
import me.paxton.yanamix.ui.adaptive.LocalUiFormFactor
import me.paxton.yanamix.ui.adaptive.LocalWindowSizeClass
import me.paxton.yanamix.ui.adaptive.OrientationUi
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationItem
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationPlacement
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationScaffold
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayerFactory
import org.koin.compose.KoinApplication
import org.koin.compose.getKoin
import org.koin.compose.koinInject
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module

val fakePlayerBackendModule: Module = mediaPlayerBackendModule { FakeMediaPlayerFactory() }

internal fun mediaPlayerBackendModule(factory: () -> MediaPlayerFactory): Module = module {
    single { factory() } bind MediaPlayerFactory::class
}

@Composable
fun YanamixApp(
    platformModule: Module = platformFakeModule,
    datasourceModule: Module? = null,
    playerBackendModule: Module = fakePlayerBackendModule,
    playerBackendDiagnosticsConfig: PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
    platformDiagnosticsConfig: PlatformDiagnosticsConfig = PlatformDiagnosticsConfig.fake(),
    inputMode: InputMode = InputMode.Touch,
    uiFormFactor: UiFormFactor = UiFormFactor.Handheld,
    windowOverlay: (@Composable () -> Unit)? = null,
    windowContentTopPadding: Dp = 0.dp,
    onPortraitPlayerNavigationRequested: () -> Unit = {},
    systemBackHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit = { _, _ -> },
    onPlayerFullscreenChanged: (Boolean) -> Unit = {},
) {
    val dataDiagnosticsConfig = if (datasourceModule != null) {
        DataDiagnosticsConfig.emby(playerBackendDiagnosticsConfig)
    } else {
        DataDiagnosticsConfig.fake(playerBackendDiagnosticsConfig)
    }
    val dataModule = if (datasourceModule != null) dataRealServerModule else dataFakeModule
    val modules = listOfNotNull(
        dataModule,
        platformModule,
        playerBackendModule,
        datasourceModule,
        danmakuModule,
        playerInteractionModule,
        dandanplayProviderModule,
        dandanplayCompatibleModule,
    )
    KoinApplication(application = { modules(modules) }) {
        YanamixTheme {
            AdaptiveScaffold(
                inputMode = inputMode,
                uiFormFactor = uiFormFactor,
            ) {
                AppShell(
                    platformDiagnosticsConfig = platformDiagnosticsConfig,
                    dataDiagnosticsConfig = dataDiagnosticsConfig,
                    windowOverlay = windowOverlay,
                    windowContentTopPadding = windowContentTopPadding,
                    onPortraitPlayerNavigationRequested = onPortraitPlayerNavigationRequested,
                    systemBackHandler = systemBackHandler,
                    onPlayerFullscreenChanged = onPlayerFullscreenChanged,
                )
            }
        }
    }
}

data class PlayerBackendDiagnosticsConfig(
    val playerBackend: String,
    val stageDescription: String,
) {
    companion object {
        fun fake(): PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig(
            playerBackend = "FakeMediaPlayer (video-player-backend-fake)",
            stageDescription = "预览/测试装配使用假播放器。",
        )

        fun mpv(): PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig(
            playerBackend = "MpvMediaPlayer (video-player-backend-mpv)",
            stageDescription = "正式入口默认使用 mpv 后端；native runtime 与真实播放验证继续按 Stage 6 门禁推进。",
        )
    }
}

data class DataDiagnosticsConfig(
    val serverDataSource: String,
    val mediaDataSource: String,
    val playbackHistorySource: String,
    val playerBackend: String,
    val stageDescription: String,
) {
    companion object {
        fun fake(
            playerBackendDiagnosticsConfig: PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
        ): DataDiagnosticsConfig = DataDiagnosticsConfig(
            serverDataSource = "FakeServerRepository",
            mediaDataSource = "FakeMediaRepository",
            playbackHistorySource = "FakePlaybackHistoryRepository",
            playerBackend = playerBackendDiagnosticsConfig.playerBackend,
            stageDescription = "预览/测试装配使用假数据。${playerBackendDiagnosticsConfig.stageDescription}",
        )

        fun emby(
            playerBackendDiagnosticsConfig: PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
        ): DataDiagnosticsConfig = DataDiagnosticsConfig(
            serverDataSource = "RealServerRepository + Emby datasource",
            mediaDataSource = "RealMediaRepository + Emby datasource",
            playbackHistorySource = "FakePlaybackHistoryRepository",
            playerBackend = playerBackendDiagnosticsConfig.playerBackend,
            stageDescription = "当前为阶段 6（mpv 真实播放器后端）。正式入口接入真实 Emby 数据源、播放业务 facade 与当前播放器后端。${playerBackendDiagnosticsConfig.stageDescription}",
        )
    }
}

data class PlatformDiagnosticsConfig(
    val platformType: String,
    val tokenStoreType: String,
    val settingsStoreType: String,
    val secureStorageType: String,
    val networkMonitorType: String,
    val fileSystemType: String,
) {
    companion object {
        fun fake(): PlatformDiagnosticsConfig = PlatformDiagnosticsConfig(
            platformType = "内存假实现 (PlatformFakes)",
            tokenStoreType = "FakeTokenStore",
            settingsStoreType = "FakeSettingsStore",
            secureStorageType = "FakeSecureStorage",
            networkMonitorType = "FakeNetworkMonitor",
            fileSystemType = "FakeAppFileSystem",
        )

        fun android(platformType: String = "Android 实现 (shared/platform/android)"): PlatformDiagnosticsConfig =
            PlatformDiagnosticsConfig(
                platformType = platformType,
                tokenStoreType = "AndroidTokenStore",
                settingsStoreType = "AndroidSettingsStore",
                secureStorageType = "AndroidSecureStorage",
                networkMonitorType = "AndroidNetworkMonitor",
                fileSystemType = "AndroidAppFileSystem",
            )

        fun desktop(): PlatformDiagnosticsConfig = PlatformDiagnosticsConfig(
            platformType = "Desktop 实现 (shared/platform/desktop)",
            tokenStoreType = "DesktopTokenStore",
            settingsStoreType = "DesktopSettingsStore",
            secureStorageType = "DesktopSecureStorage",
            networkMonitorType = "DesktopNetworkMonitor",
            fileSystemType = "DesktopAppFileSystem",
        )
    }
}

@Composable
private fun AppShell(
    platformDiagnosticsConfig: PlatformDiagnosticsConfig,
    dataDiagnosticsConfig: DataDiagnosticsConfig,
    windowOverlay: (@Composable () -> Unit)?,
    windowContentTopPadding: Dp,
    onPortraitPlayerNavigationRequested: () -> Unit,
    systemBackHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit,
    onPlayerFullscreenChanged: (Boolean) -> Unit,
) {
    val nav = remember { AppNavigationState() }
    val currentRoute by nav.currentRoute.collectAsState()
    val canGoBack by nav.canGoBack.collectAsState()
    val activeServer by nav.activeServer.collectAsState()
    val serverRepo = koinInject<ServerRepository>()
    val mediaRepo = koinInject<MediaRepository>()
    val playbackUseCase = koinInject<PlaybackUseCase>()
    val playerFactory = koinInject<MediaPlayerFactory>()
    val trackSelectionRepository = koinInject<TrackSelectionRepository>()
    val danmakuUseCase = koinInject<DanmakuUseCase>()
    val danmakuSettingsRepository = koinInject<DanmakuSettingsRepository>()
    val playerInteractionSettingsRepository = koinInject<PlayerInteractionSettingsRepository>()
    val danmakuFontStore = koinInject<DanmakuFontStore>()
    val tokenStore = koinInject<TokenStore>()
    val appLogger = getKoin().getOrNull<AppLogger>()
    val resolvePlaybackTargetUseCase = koinInject<ResolvePlaybackTargetUseCase>()
    val settingsStore = koinInject<SettingsStore>()
    val platformServices = koinInject<PlatformServices>()
    val networkState by platformServices.networkMonitor.state.collectAsState()
    val appScope = rememberCoroutineScope()

    val tokenResolver = koinInject<ServerTokenResolver>()
    val cacheDir = platformServices.fileSystem.directories.cache.value
    val imageDiskCache = remember(cacheDir) {
        DiskCache.Builder()
            .directory("$cacheDir/images".toPath())
            .fileSystem(FileSystem.SYSTEM)
            .maxSizeBytes(512L * 1024 * 1024)
            .build()
    }
    setSingletonImageLoaderFactory { context ->
        val imageHttpClient = createImageHttpClient(tokenResolver)
        ImageLoader.Builder(context)
            .components {
                add(KtorNetworkFetcherFactory(httpClient = imageHttpClient))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.25)
                    .build()
            }
            .diskCache { imageDiskCache }
            .build()
    }
    val sqlCache = koinInject<YanamixCache>()
    val cacheCleaner = remember(sqlCache, imageDiskCache) {
        CacheCleaner(
            sqlCache = sqlCache,
            imageCacheSizeBytes = { imageDiskCache.size },
            clearImageCache = { imageDiskCache.clear() },
        )
    }

    val windowSizeClass = LocalWindowSizeClass.current
    val layoutProfile = LocalLayoutProfile.current
    val inputProfile = LocalInputProfile.current
    val adaptiveLayoutSize = LocalAdaptiveLayoutSize.current
    val uiFormFactor = LocalUiFormFactor.current
    val isTv = LocalIsTv.current
    val orientationUi = LocalOrientationUi.current

    val serverManagementHolder = remember(serverRepo) {
        ServerManagementStateHolder(serverRepo, appScope)
    }
    val libraryHolder = remember(mediaRepo, activeServer?.id) {
        activeServer?.let { server -> LibraryStateHolder(mediaRepo, server.id, appScope) }
    }
    val searchHolder = remember(mediaRepo, activeServer?.id) {
        activeServer?.let { server -> SearchStateHolder(mediaRepo, server.id, appScope) }
    }

    LaunchedEffect(Unit) {
        val activeServerResult = serverRepo.activeServer()
        val server = when (activeServerResult) {
            is DomainResult.Success -> activeServerResult.value
            is DomainResult.Failure -> null
        }
        if (server == null) {
            nav.navigateTo(AppRoute.ServerManagement)
        } else {
            when (val currentUser = serverRepo.currentUser(server.id)) {
                is DomainResult.Success -> {
                    if (currentUser.value != null) {
                        nav.setActiveServer(server)
                        nav.navigateTo(AppRoute.Library)
                    } else {
                        nav.navigateTo(AppRoute.ServerManagement)
                    }
                }
                is DomainResult.Failure -> nav.navigateTo(AppRoute.ServerManagement)
            }
        }
    }

    val playerRoute = currentRoute as? AppRoute.Player
    val playerActive = playerRoute != null

    // 全屏状态由 app-shell 持有、不持久化。退出播放器路由时复位；TV 进入播放器即自动全屏。
    var playerFullscreen by remember { mutableStateOf(false) }
    LaunchedEffect(playerActive, isTv) {
        playerFullscreen = when {
            !playerActive -> false
            isTv -> true
            else -> playerFullscreen
        }
    }
    val fullscreenActive = playerActive && playerFullscreen
    // 全屏状态上提给平台入口：桌面移动窗口铺满显示器、Android 沉浸式隐藏系统栏并锁横屏。
    LaunchedEffect(fullscreenActive) {
        onPlayerFullscreenChanged(fullscreenActive)
    }

    // 全屏时隐藏导航骨架与窗口标题栏，播放铺满整个客户区。
    val showNavigation = currentRoute !is AppRoute.Splash && !fullscreenActive
    val navigationItems = appNavigationItems(currentRoute)
    val compactNavigationItems = navigationItems.filter { item ->
        item.id == NavId.ServerManagement ||
            item.id == NavId.Library ||
            item.id == NavId.Cache
    }
    val navigationLayout = navigationLayoutFor(
        orientationUi = orientationUi,
        adaptiveLayoutSize = adaptiveLayoutSize,
    )
    val strings = appShellStrings()
    val backLabel = currentRoute.backLabel(strings)

    // 返回键优先级：非 TV 全屏时先退全屏，再退播放器；TV 返回直接退出播放器。
    systemBackHandler(canGoBack) {
        if (fullscreenActive && !isTv) {
            playerFullscreen = false
        } else {
            nav.goBack()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        YanamixNavigationScaffold(
            layout = navigationLayout,
            items = navigationItems,
            compactItems = compactNavigationItems,
            onItemSelected = { id -> navRouteFor(id)?.let { route -> nav.navigateTo(route) } },
            modifier = Modifier.fillMaxSize(),
            showNavigation = showNavigation,
            backLabel = backLabel,
            onBack = { nav.goBack() },
            contentTopInset = windowContentTopPadding,
            sideNavigationResetSignal = playerRoute,
            sideNavigationResetExpanded = playerRoute?.let { false },
        ) { padding ->
            Box(modifier = Modifier.fillMaxSize()) {
                // 媒体库和详情页直接拿到 scaffold 内边距自行决定如何应用：hero / 背景铺满
                // 非侧边栏区域、顶到应用边框，正文再补回安全内边距。其余页面沿用统一的 padding 包裹。
                val contentModifier = when (currentRoute) {
                    is AppRoute.Library,
                    is AppRoute.Details,
                    is AppRoute.PersonDetails,
                    is AppRoute.LibraryBrowse,
                    is AppRoute.MediaList,
                    -> Modifier.fillMaxSize()
                    else -> Modifier.fillMaxSize().padding(padding)
                }
                Box(modifier = contentModifier) {
                when (currentRoute) {
                    is AppRoute.Splash -> SplashContent()
                    is AppRoute.ServerManagement -> ServerManagementRoute(
                        holder = serverManagementHolder,
                        onServerActivated = { server ->
                            nav.setActiveServer(server)
                            nav.navigateTo(AppRoute.Library)
                        },
                    )
                    is AppRoute.Library -> {
                        val server = activeServer
                        if (server != null && libraryHolder != null) {
                            LibraryRoute(
                                holder = libraryHolder,
                                onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                                onLibraryClick = { lib -> nav.navigateTo(AppRoute.LibraryBrowse(lib.id, lib.name)) },
                                contentPadding = padding,
                            )
                        } else {
                            MissingServerContent(
                                message = "请先添加并选择服务器后再浏览媒体库。",
                                onOpenServerManagement = { nav.navigateTo(AppRoute.ServerManagement) },
                            )
                        }
                    }
                    is AppRoute.Search -> {
                        if (activeServer != null && searchHolder != null) {
                            SearchRoute(
                                holder = searchHolder,
                                onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                            )
                        } else {
                            MissingServerContent(
                                message = "请先添加并选择服务器后再搜索媒体。",
                                onOpenServerManagement = { nav.navigateTo(AppRoute.ServerManagement) },
                            )
                        }
                    }
                    is AppRoute.Details -> {
                        val route = currentRoute as AppRoute.Details
                        DetailsRoute(
                            mediaRef = route.mediaRef,
                            mediaRepo = mediaRepo,
                            playbackUseCase = playbackUseCase,
                            resolvePlaybackTargetUseCase = resolvePlaybackTargetUseCase,
                            trackSelectionRepository = trackSelectionRepository,
                            onPlay = { ref, resume ->
                                if (orientationUi == OrientationUi.PortraitUi) {
                                    onPortraitPlayerNavigationRequested()
                                }
                                nav.navigateTo(AppRoute.Player(ref, resume))
                            },
                            onPersonClick = { personRef -> nav.navigateTo(AppRoute.PersonDetails(personRef)) },
                            onBack = { nav.goBack() },
                            contentPadding = padding,
                        )
                    }
                    is AppRoute.PersonDetails -> {
                        val route = currentRoute as AppRoute.PersonDetails
                        PersonDetailsRoute(
                            personRef = route.personRef,
                            mediaRepo = mediaRepo,
                            onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                            onBack = { nav.goBack() },
                            contentPadding = padding,
                        )
                    }
                    is AppRoute.LibraryBrowse -> {
                        val route = currentRoute as AppRoute.LibraryBrowse
                        val server = activeServer
                        if (server != null) {
                            LibraryBrowserRoute(
                                serverId = server.id,
                                libraryId = route.libraryId,
                                libraryName = route.libraryName,
                                mediaRepo = mediaRepo,
                                onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                                onGenreClick = { genreRef ->
                                    nav.navigateTo(
                                        AppRoute.MediaList(
                                            serverId = server.id,
                                            libraryId = route.libraryId,
                                            title = genreRef.name,
                                            filter = MediaListFilter.Genre(genreRef),
                                        ),
                                    )
                                },
                                onFolderClick = { folderRef, folderTitle ->
                                    nav.navigateTo(
                                        AppRoute.MediaList(
                                            serverId = server.id,
                                            libraryId = route.libraryId,
                                            title = folderTitle,
                                            filter = MediaListFilter.Folder(folderRef),
                                        ),
                                    )
                                },
                                contentPadding = padding,
                            )
                        } else {
                            MissingServerContent(
                                message = strings.missingServerForLibrary,
                                onOpenServerManagement = { nav.navigateTo(AppRoute.ServerManagement) },
                            )
                        }
                    }
                    is AppRoute.MediaList -> {
                        val route = currentRoute as AppRoute.MediaList
                        MediaListRoute(
                            serverId = route.serverId,
                            libraryId = route.libraryId,
                            title = route.title,
                            filter = route.filter,
                            mediaRepo = mediaRepo,
                            onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                            contentPadding = padding,
                        )
                    }
                    is AppRoute.Player -> {
                        val route = currentRoute as AppRoute.Player
                        PlayerRoute(
                            mediaRef = route.mediaRef,
                            resume = route.resume,
                            playbackUseCase = playbackUseCase,
                            playerFactory = playerFactory,
                            trackSelectionRepository = trackSelectionRepository,
                            danmakuUseCase = danmakuUseCase,
                            danmakuSettingsRepository = danmakuSettingsRepository,
                            danmakuFontStore = danmakuFontStore,
                            playerInteractionSettingsRepository = playerInteractionSettingsRepository,
                            appLogger = appLogger,
                            onExit = { nav.goBack() },
                            isFullscreen = fullscreenActive,
                            // TV 不显示全屏按钮（进入即自动全屏，返回直接退出播放器）。
                            onToggleFullscreen = if (isTv) {
                                null
                            } else {
                                { playerFullscreen = !playerFullscreen }
                            },
                            onPlayEpisode = { episodeRef ->
                                nav.replaceCurrent(AppRoute.Player(episodeRef, resume = true))
                            },
                        )
                    }
                    is AppRoute.Settings -> SettingsRoute(
                        settingsStore = settingsStore,
                        cacheCleaner = cacheCleaner,
                        danmakuSettingsRepository = danmakuSettingsRepository,
                        danmakuFontStore = danmakuFontStore,
                        tokenStore = tokenStore,
                        onNavigateToDiagnostics = { nav.navigateTo(AppRoute.Diagnostics) },
                        onNavigateToInteraction = { nav.navigateTo(AppRoute.PlayerInteractionSettings) },
                    )
                    is AppRoute.PlayerInteractionSettings -> PlayerInteractionSettingsRoute(
                        repository = playerInteractionSettingsRepository,
                    )
                    is AppRoute.Diagnostics -> DiagnosticsRoute(
                        windowSizeClass = windowSizeClass,
                        layoutProfile = layoutProfile,
                        inputProfile = inputProfile,
                        adaptiveLayoutSize = adaptiveLayoutSize,
                        uiFormFactor = uiFormFactor,
                        isTv = isTv,
                        orientationUi = orientationUi,
                        platformDiagnostics = platformServices.toDiagnosticsUiState(
                            platformDiagnosticsConfig = platformDiagnosticsConfig,
                            dataDiagnosticsConfig = dataDiagnosticsConfig,
                            networkState = networkState,
                        ),
                    )
                }
                }
            }
        }
        // 全屏时隐藏窗口标题栏 chrome（桌面自定义标题栏），让播放铺满整个客户区。
        if (!fullscreenActive) {
            windowOverlay?.invoke()
        }
    }
}

private fun PlatformServices.toDiagnosticsUiState(
    platformDiagnosticsConfig: PlatformDiagnosticsConfig,
    dataDiagnosticsConfig: DataDiagnosticsConfig,
    networkState: NetworkState,
): PlatformDiagnosticsUiState {
    val directories = fileSystem.directories
    return PlatformDiagnosticsUiState(
        serverDataSource = dataDiagnosticsConfig.serverDataSource,
        mediaDataSource = dataDiagnosticsConfig.mediaDataSource,
        playbackHistorySource = dataDiagnosticsConfig.playbackHistorySource,
        playerBackend = dataDiagnosticsConfig.playerBackend,
        stageDescription = dataDiagnosticsConfig.stageDescription,
        platformType = platformDiagnosticsConfig.platformType,
        tokenStoreType = platformDiagnosticsConfig.tokenStoreType,
        settingsStoreType = platformDiagnosticsConfig.settingsStoreType,
        secureStorageType = platformDiagnosticsConfig.secureStorageType,
        networkMonitorType = platformDiagnosticsConfig.networkMonitorType,
        networkState = networkState.toDiagnosticsText(),
        fileSystemType = platformDiagnosticsConfig.fileSystemType,
        cacheDirectory = directories.cache.value,
        settingsDirectory = directories.settings.value,
        downloadsDirectory = directories.downloads.value,
    )
}

private fun NetworkState.toDiagnosticsText(): String {
    val status = if (isOnline) "Online" else "Offline"
    return "$status / ${type.name}"
}

@Composable
private fun MissingServerContent(
    message: String,
    onOpenServerManagement: () -> Unit,
) {
    EmptyState(
        message = message,
        actionLabel = "打开服务器管理",
        onAction = onOpenServerManagement,
    )
}

@Composable
private fun SplashContent() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "Yanamix",
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "正在启动…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private object NavId {
    const val ServerManagement = "server-management"
    const val Library = "library"
    const val Search = "search"
    const val Settings = "settings"
    const val Cache = "cache"
}

private fun appNavigationItems(currentRoute: AppRoute): List<YanamixNavigationItem> = listOf(
    YanamixNavigationItem(
        id = NavId.Search,
        label = "搜索",
        icon = Icons.Filled.Search,
        selected = currentRoute is AppRoute.Search,
        placement = YanamixNavigationPlacement.Top,
    ),
    YanamixNavigationItem(
        id = NavId.ServerManagement,
        label = "服务器",
        icon = Icons.Filled.Dns,
        selected = currentRoute is AppRoute.ServerManagement,
    ),
    YanamixNavigationItem(
        id = NavId.Library,
        label = "媒体库",
        icon = Icons.Filled.VideoLibrary,
        selected = currentRoute is AppRoute.Library ||
            currentRoute is AppRoute.LibraryBrowse ||
            currentRoute is AppRoute.MediaList,
    ),
    YanamixNavigationItem(
        id = NavId.Cache,
        label = "缓存",
        icon = Icons.Filled.Storage,
        selected = false,
        enabled = false,
        disabledLabel = "未接入",
    ),
    YanamixNavigationItem(
        id = NavId.Settings,
        label = "设置",
        icon = Icons.Filled.Settings,
        selected = currentRoute is AppRoute.Settings,
        placement = YanamixNavigationPlacement.Bottom,
    ),
)

private fun navRouteFor(id: String): AppRoute? = when (id) {
    NavId.ServerManagement -> AppRoute.ServerManagement
    NavId.Library -> AppRoute.Library
    NavId.Search -> AppRoute.Search
    NavId.Settings -> AppRoute.Settings
    NavId.Cache -> null
    else -> null
}

private fun navigationLayoutFor(
    orientationUi: OrientationUi,
    adaptiveLayoutSize: AdaptiveLayoutSize,
): YanamixNavigationLayout = when (orientationUi) {
    OrientationUi.PortraitUi -> YanamixNavigationLayout.Bottom
    OrientationUi.LandscapeUi -> when (adaptiveLayoutSize) {
        AdaptiveLayoutSize.Touch -> YanamixNavigationLayout.Rail
        AdaptiveLayoutSize.Pointer,
        AdaptiveLayoutSize.Remote,
        -> YanamixNavigationLayout.Side
    }
}

private fun AppRoute.backLabel(strings: AppShellStrings): String? = when (this) {
    is AppRoute.Details -> "返回详情来源"
    is AppRoute.PersonDetails -> "返回"
    is AppRoute.LibraryBrowse -> strings.backToLibrary
    is AppRoute.MediaList -> strings.back
    is AppRoute.Player -> "退出播放"
    is AppRoute.Diagnostics -> "返回设置"
    is AppRoute.PlayerInteractionSettings -> strings.backToSettings
    AppRoute.Splash,
    AppRoute.ServerManagement,
    AppRoute.Library,
    AppRoute.Search,
    AppRoute.Settings,
    -> null
}

private fun appShellStrings(): AppShellStrings = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> AppShellStrings(
        back = "返回",
        backToLibrary = "返回媒体库",
        missingServerForLibrary = "请先添加并选择服务器后再浏览媒体库。",
        backToSettings = "返回设置",
    )
    else -> AppShellStrings(
        back = "Back",
        backToLibrary = "Back to library",
        missingServerForLibrary = "Add and select a server before browsing libraries.",
        backToSettings = "Back to settings",
    )
}

private data class AppShellStrings(
    val back: String,
    val backToLibrary: String,
    val missingServerForLibrary: String,
    val backToSettings: String,
)
