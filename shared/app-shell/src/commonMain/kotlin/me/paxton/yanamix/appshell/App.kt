package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.appshell.di.platformFakeModule
import me.paxton.yanamix.appshell.image.createImageHttpClient
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.data.dataFakeModule
import me.paxton.yanamix.data.dataRealServerModule
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.repository.IconPackRepository
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.media.MediaListFilter
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.feature.details.DetailsRoute
import me.paxton.yanamix.feature.diagnostics.DiagnosticsRoute
import me.paxton.yanamix.feature.iconmanagement.IconManagementMode
import me.paxton.yanamix.feature.iconmanagement.IconManagementRoute
import me.paxton.yanamix.feature.diagnostics.PlatformDiagnosticsUiState
import me.paxton.yanamix.feature.library.LibraryRoute
import me.paxton.yanamix.feature.library.LibraryStateHolder
import me.paxton.yanamix.feature.librarybrowser.LibraryBrowserRoute
import me.paxton.yanamix.feature.librarybrowser.MediaListRoute
import me.paxton.yanamix.feature.persondetails.PersonDetailsRoute
import me.paxton.yanamix.feature.player.PlayerRoute
import me.paxton.yanamix.feature.search.SearchRoute
import me.paxton.yanamix.feature.search.SearchStateHolder
import me.paxton.yanamix.feature.servermanagement.ServerIconPresentation
import me.paxton.yanamix.feature.servermanagement.ServerManagementRoute
import me.paxton.yanamix.feature.servermanagement.ServerManagementStateHolder
import me.paxton.yanamix.feature.settings.SettingsRoute
import me.paxton.yanamix.feature.settings.appearance.AppearanceRoute
import me.paxton.yanamix.platform.api.PlatformServices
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
import me.paxton.yanamix.ui.foundation.component.PortraitNavigationActionSize
import me.paxton.yanamix.ui.foundation.image.FailedImageRegistry
import me.paxton.yanamix.ui.foundation.image.LocalFailedImageRegistry
import me.paxton.yanamix.ui.foundation.image.LocalImageLoader
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.foundation.theme.animateColorSchemeAsState
import me.paxton.yanamix.ui.foundation.theme.resolveColorScheme
import me.paxton.yanamix.ui.foundation.theme.seedColor
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayerFactory
import org.koin.compose.KoinApplication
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
    systemBackHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit = { _, _ -> },
) {
    val dataDiagnosticsConfig = if (datasourceModule != null) {
        DataDiagnosticsConfig.emby(playerBackendDiagnosticsConfig)
    } else {
        DataDiagnosticsConfig.fake(playerBackendDiagnosticsConfig)
    }
    val dataModule = if (datasourceModule != null) dataRealServerModule else dataFakeModule
    val modules = listOfNotNull(dataModule, platformModule, playerBackendModule, datasourceModule)
    KoinApplication(application = { modules(modules) }) {
        ResolvedYanamixTheme {
            AdaptiveScaffold(
                inputMode = inputMode,
                uiFormFactor = uiFormFactor,
            ) {
                AppShell(
                    platformDiagnosticsConfig = platformDiagnosticsConfig,
                    dataDiagnosticsConfig = dataDiagnosticsConfig,
                    windowOverlay = windowOverlay,
                    windowContentTopPadding = windowContentTopPadding,
                    systemBackHandler = systemBackHandler,
                )
            }
        }
    }
}

// 全局主题解析：收集 SettingsRepository 主题偏好流与 SystemAppearanceProvider 系统深浅 / 强调色，
// 经 resolveColorScheme 纯函数派生全局 ColorScheme 传入薄壳 YanamixTheme。见 ADR-0031 §2.4。
@Composable
private fun ResolvedYanamixTheme(content: @Composable () -> Unit) {
    val settingsRepository = koinInject<SettingsRepository>()
    val platformServices = koinInject<PlatformServices>()
    val appearance = platformServices.systemAppearanceProvider

    val themeMode by settingsRepository.themeMode.collectAsState()
    val dynamicColorEnabled by settingsRepository.dynamicColorEnabled.collectAsState()
    val selectedPalette by settingsRepository.selectedPalette.collectAsState()
    val amoledBlack by settingsRepository.amoledBlack.collectAsState()
    val systemInDark by appearance.isSystemInDarkTheme.collectAsState()
    val systemAccentArgb by appearance.systemAccentColorArgb.collectAsState()

    // Level 2 色源二选一：动态色开启且系统能读到强调色时用强调色，否则回退调色板种子色（ADR-0031 §2.6）。
    val seed: Color = if (dynamicColorEnabled && systemAccentArgb != null) {
        Color(systemAccentArgb!!)
    } else {
        selectedPalette.seedColor
    }

    val colorScheme = resolveColorScheme(
        mode = themeMode,
        systemInDark = systemInDark,
        seed = seed,
        amoled = amoledBlack,
    )

    YanamixTheme(colorScheme = colorScheme, content = content)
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

@OptIn(coil3.annotation.ExperimentalCoilApi::class)
@Composable
private fun AppShell(
    platformDiagnosticsConfig: PlatformDiagnosticsConfig,
    dataDiagnosticsConfig: DataDiagnosticsConfig,
    windowOverlay: (@Composable () -> Unit)?,
    windowContentTopPadding: Dp,
    systemBackHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit,
) {
    val nav = remember { AppNavigationState() }
    val currentRoute by nav.currentRoute.collectAsState()
    val canGoBack by nav.canGoBack.collectAsState()
    val activeServer by nav.activeServer.collectAsState()
    val serverRepo = koinInject<ServerRepository>()
    val mediaRepo = koinInject<MediaRepository>()
    val iconPackRepo = koinInject<IconPackRepository>()
    val playbackUseCase = koinInject<PlaybackUseCase>()
    val playerFactory = koinInject<MediaPlayerFactory>()
    val trackSelectionRepository = koinInject<TrackSelectionRepository>()
    val resolvePlaybackTargetUseCase = koinInject<ResolvePlaybackTargetUseCase>()
    val mediaUserDataUseCase = koinInject<MediaUserDataUseCase>()
    val settingsStore = koinInject<SettingsStore>()
    val settingsRepository = koinInject<SettingsRepository>()
    val platformServices = koinInject<PlatformServices>()
    val networkState by platformServices.networkMonitor.state.collectAsState()
    val appScope = rememberCoroutineScope()

    // 场景动态主题上下文（ADR-0031 §4.2 P-T6 / §4.3 P-T8，v1.6 导航壳覆盖）：在此收集与
    // ResolvedYanamixTheme 同源的主题流，并接收 LibraryRoute/DetailsRoute 经 onSceneSeedChange 回传的
    // 场景种子色（封面/推荐图取色），在导航壳层级统一 resolveColorScheme + animateColorSchemeAsState 派生
    // 缓动 ColorScheme，用 YanamixTheme 包裹整棵 YanamixNavigationScaffold——侧边栏 / 底部栏 / 抽屉 + 内容区
    // 全部跟随场景动态主题色，调色板在该页完全不生效。场景 seed=null（未启用 / 未取色）时回退全局方案。
    val themeMode by settingsRepository.themeMode.collectAsState()
    val dynamicColorEnabled by settingsRepository.dynamicColorEnabled.collectAsState()
    val selectedPalette by settingsRepository.selectedPalette.collectAsState()
    val amoledBlack by settingsRepository.amoledBlack.collectAsState()
    val systemInDark by platformServices.systemAppearanceProvider.isSystemInDarkTheme.collectAsState()
    val systemAccentArgb by platformServices.systemAppearanceProvider.systemAccentColorArgb.collectAsState()
    val libraryDynamicThemeEnabled by settingsRepository.libraryDynamicThemeEnabled.collectAsState()
    val detailDynamicThemeEnabled by settingsRepository.detailDynamicThemeEnabled.collectAsState()
    // 全局种子色（ADR-0031 §2.6 色源二选一）：与 ResolvedYanamixTheme 同算法，保持单一事实源逻辑一致。
    val globalSeed: Color = if (dynamicColorEnabled && systemAccentArgb != null) {
        Color(systemAccentArgb!!)
    } else {
        selectedPalette.seedColor
    }

    // 场景种子色（ADR-0031 §4.2 P-T6 / §4.3 P-T8，v1.6 导航壳覆盖；v1.7 场景色生命周期）：
    // 由当前页 LibraryRoute/DetailsRoute 经 onSceneSeedChange 回传封面/推荐图取色种子。
    //
    // 生命周期（v1.7，解决「进出场景页 / 场景页间加载态闪回全局色 + 闪切」）：
    // - sceneSeed 持有「最近一次成功取色」的种子。场景页翻页、场景页间切换、新场景页图片加载中均保留，
    //   不因路由变化清空——新场景页加载期间以上一场景色作底色，待其图片出现、取色成功后再过渡到新封面色。
    //   这是用户明确要求（加载态不恢复应用主题色、两个动态主题页之间在图片出现后过渡切换），非隐藏兜底。
    // - 仅当「离开场景动态上下文」时才清空 sceneSeed：当前路由非场景页，或当前场景页动态主题已关闭。
    //   清空后 sceneTarget=globalScheme，导航壳经 animateColorSchemeAsState 平滑过渡回全局调色板。
    // - 场景页加载中 / 取色失败回传 null 时不清空（保留上一成功种子作加载态底色）；清空时机由下方
    //   LaunchedEffect(currentRoute, currentSceneDynamicEnabled) 统一控制，不由回传 null 触发。
    var sceneSeed by remember { mutableStateOf<Color?>(null) }

    // 当前路由是否为「动态主题开启的场景页」（Library / Details 且对应开关开启）。
    // 用于判定是否仍处于场景动态上下文——仅在离开该上下文时清空 sceneSeed。
    val currentSceneDynamicEnabled: Boolean = when (currentRoute) {
        is AppRoute.Library -> libraryDynamicThemeEnabled
        is AppRoute.Details -> detailDynamicThemeEnabled
        else -> false
    }
    // 离开场景动态上下文（非场景路由，或场景路由但动态主题关）时清空 sceneSeed，导航壳缓动回全局调色板。
    // 仍在场景上下文内（含场景页间切换、场景页加载态）时不清空，保留上一成功种子作加载态底色。
    LaunchedEffect(currentRoute, currentSceneDynamicEnabled) {
        if (!currentSceneDynamicEnabled) sceneSeed = null
    }
    // 场景种子回传：仅非空 seed 更新 sceneSeed；null（场景页加载中 / 取色失败）不清空，保留上一成功种子。
    // 清空时机由上方 LaunchedEffect 统一控制。SideEffect + Color 值类型结构相等，不会因 resolveColorScheme
    // 每次返回新实例触发重组循环。
    val onSceneSeedChange: (Color?) -> Unit = { seed ->
        if (seed != null) sceneSeed = seed
    }

    // 全局 ColorScheme（与 ResolvedYanamixTheme 同算法）：场景 seed 为 null 时导航壳沿用此方案。
    val globalScheme: ColorScheme = resolveColorScheme(themeMode, systemInDark, globalSeed, amoledBlack)
    // 场景目标方案：场景 seed 非空时按同参数派生；为空则与 globalScheme 一致。
    val sceneTarget: ColorScheme = sceneSeed?.let { resolveColorScheme(themeMode, systemInDark, it, amoledBlack) }
        ?: globalScheme
    // 全色板缓动过渡（时长 = SceneThemeTransitionMillis = 480ms，已与图片 crossfade 解耦，非新增硬编码超时）：
    // 用户要求「减缓全局主题色切换时的过渡速度」，故从旧 300ms 上调；场景页翻页 / 场景页间切换 / 进出场景页 /
    // 取色成功时整棵导航壳颜色平滑过渡，避免侧边栏与内容区不同步跳变。无条件调用（Composable hooks 规则）；
    // 目标与当前各字段结构相等时无实际动画。
    // v1.7：始终用缓动方案——离开场景页时也由 animateColorSchemeAsState 从场景色平滑过渡到 globalScheme，
    // 不再用 sceneSeed!=null 条件切换（条件切换会在 null 边界闪切，违反「过渡而非闪切」）。
    val effectiveScheme: ColorScheme = animateColorSchemeAsState(sceneTarget)

    val tokenResolver = koinInject<ServerTokenResolver>()
    val cacheDir = platformServices.fileSystem.directories.cache.value
    val imageDiskCache = remember(cacheDir) {
        DiskCache.Builder()
            .directory("$cacheDir/images".toPath())
            .fileSystem(FileSystem.SYSTEM)
            .maxSizeBytes(512L * 1024 * 1024)
            .build()
    }
    val imagePlatformContext = coil3.compose.LocalPlatformContext.current
    val failedImageRegistry = remember { FailedImageRegistry() }
    val imageLoader = remember(cacheDir, tokenResolver) {
        val imageHttpClient = createImageHttpClient(tokenResolver)
        ImageLoader.Builder(imagePlatformContext)
            .components {
                add(KtorNetworkFetcherFactory(httpClient = imageHttpClient))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(imagePlatformContext, 0.25)
                    .build()
            }
            .diskCache { imageDiskCache }
            .build()
    }
    // 同一 ImageLoader 实例同时作为 Coil 单例（供未传 imageLoader 的 Coil 调用）与 LocalImageLoader。
    setSingletonImageLoaderFactory { imageLoader }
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

    val serverManagementHolder = remember(serverRepo, settingsStore) {
        ServerManagementStateHolder(
            serverRepo = serverRepo,
            scope = appScope,
            readIconPresentation = {
                settingsStore.readBoolean(ServerIconPresentationBackgroundKey).toServerIconPresentation()
            },
            writeIconPresentation = { presentation ->
                settingsStore.writeBoolean(
                    ServerIconPresentationBackgroundKey,
                    presentation == ServerIconPresentation.Background,
                )
            },
        )
    }
    val libraryHolder = remember(mediaRepo, activeServer?.id) {
        activeServer?.let { server -> LibraryStateHolder(mediaRepo, server.id, appScope) }
    }
    val searchHolder = remember(mediaRepo, settingsStore, activeServer?.id) {
        activeServer?.let { server ->
            SearchStateHolder(
                mediaRepo = mediaRepo,
                serverId = server.id,
                scope = appScope,
                readSetting = settingsStore::readString,
                writeSetting = settingsStore::writeString,
            )
        }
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

    val showNavigation = currentRoute !is AppRoute.Splash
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

    systemBackHandler(canGoBack) {
        nav.goBack()
    }

    CompositionLocalProvider(
        LocalImageLoader provides imageLoader,
        LocalFailedImageRegistry provides failedImageRegistry,
    ) {
    Box(modifier = Modifier.fillMaxSize()) {
        YanamixTheme(colorScheme = effectiveScheme) {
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
                        onManageIcons = {
                            nav.navigateTo(AppRoute.IconManagement(IconManagementMode.ManageOnly))
                        },
                        onPickServerIcon = { server ->
                            nav.navigateTo(AppRoute.IconManagement(IconManagementMode.PickForServer(server.id)))
                        },
                    )
                    is AppRoute.Library -> {
                        val server = activeServer
                        if (server != null && libraryHolder != null) {
                            LibraryRoute(
                                holder = libraryHolder,
                                server = server,
                                topStartInset = libraryTopStartInset,
                                topAnchor = libraryNavButtonTopAnchor,
                                onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                                onWatchHistoryClick = { detailsRef, playbackTargetRef ->
                                    nav.navigateTo(AppRoute.Details(detailsRef, playbackTargetRef))
                                },
                                onLibraryClick = { lib -> nav.navigateTo(AppRoute.LibraryBrowse(lib.id, lib.name)) },
                                dynamicThemeEnabled = libraryDynamicThemeEnabled,
                                onSceneSeedChange = onSceneSeedChange,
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
                                onPersonClick = { personRef -> nav.navigateTo(AppRoute.PersonDetails(personRef)) },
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
                            playbackTargetRef = route.playbackTargetRef,
                            mediaRepo = mediaRepo,
                            playbackUseCase = playbackUseCase,
                            resolvePlaybackTargetUseCase = resolvePlaybackTargetUseCase,
                            trackSelectionRepository = trackSelectionRepository,
                            mediaUserDataUseCase = mediaUserDataUseCase,
                            onPlay = { ref, resume, startPosition -> nav.navigateTo(AppRoute.Player(ref, resume, startPosition)) },
                            onPersonClick = { personRef -> nav.navigateTo(AppRoute.PersonDetails(personRef)) },
                            onBack = { nav.goBack() },
                            dynamicThemeEnabled = detailDynamicThemeEnabled,
                            onSceneSeedChange = onSceneSeedChange,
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
                            startPosition = route.startPosition,
                            playbackUseCase = playbackUseCase,
                            playerFactory = playerFactory,
                            trackSelectionRepository = trackSelectionRepository,
                            onExit = { nav.goBack() },
                        )
                    }
                    is AppRoute.Settings -> SettingsRoute(
                        settingsStore = settingsStore,
                        settingsRepository = settingsRepository,
                        cacheCleaner = cacheCleaner,
                        onNavigateToAppearance = { nav.navigateTo(AppRoute.AppearanceSettings) },
                        onNavigateToDiagnostics = { nav.navigateTo(AppRoute.Diagnostics) },
                    )
                    is AppRoute.AppearanceSettings -> AppearanceRoute(
                        settingsRepository = settingsRepository,
                        systemAccentAvailable = systemAccentArgb != null,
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
                    is AppRoute.IconManagement -> {
                        val route = currentRoute as AppRoute.IconManagement
                        IconManagementRoute(
                            mode = route.mode,
                            iconPackRepository = iconPackRepo,
                            serverRepository = serverRepo,
                            onBack = { nav.goBack() },
                            onDone = {
                                handleServerIconSelectionDone(
                                    refreshServerManagement = serverManagementHolder::refreshAfterExternalChange,
                                    goBack = nav::goBack,
                                )
                            },
                        )
                    }
                }
                }
            }
        }
        }
        windowOverlay?.invoke()
    }
    }
}

internal fun handleServerIconSelectionDone(
    refreshServerManagement: () -> Unit,
    goBack: () -> Boolean,
) {
    refreshServerManagement()
    goBack()
}

private const val ServerIconPresentationBackgroundKey = "serverManagement.iconPresentation.background"

private fun Boolean?.toServerIconPresentation(): ServerIconPresentation =
    if (this == true) ServerIconPresentation.Background else ServerIconPresentation.Leading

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
    is AppRoute.IconManagement -> strings.back
    is AppRoute.Player -> "退出播放"
    is AppRoute.Diagnostics -> "返回设置"
    is AppRoute.AppearanceSettings -> "返回设置"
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
    )
    else -> AppShellStrings(
        back = "Back",
        backToLibrary = "Back to library",
        missingServerForLibrary = "Add and select a server before browsing libraries.",
    )
}

private data class AppShellStrings(
    val back: String,
    val backToLibrary: String,
    val missingServerForLibrary: String,
)
