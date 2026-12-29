package me.paxton.yanamix.appshell

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import me.paxton.yanamix.appshell.diagnostics.LibraryNavigationStartupDiagnostics
import me.paxton.yanamix.ui.foundation.component.LocalNavigationWorkObserver
import me.paxton.yanamix.ui.foundation.component.NavigationWorkStage
import me.paxton.yanamix.ui.foundation.component.ObserveNavigationComposition
import me.paxton.yanamix.ui.foundation.component.observeNavigationWork
import me.paxton.yanamix.appshell.di.platformFakeModule
import me.paxton.yanamix.appshell.image.AppImageRuntimeInput
import me.paxton.yanamix.appshell.image.prepareAppImageStartup
import me.paxton.yanamix.appshell.image.appImageRuntimeOrSplash
import me.paxton.yanamix.appshell.image.rememberAppImageRuntimeOwner
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.navigation.NavTab
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.appshell.theme.SceneThemeTarget
import me.paxton.yanamix.appshell.theme.rememberResolvedColorScheme
import me.paxton.yanamix.appshell.theme.AnimatedSceneTheme
import me.paxton.yanamix.appshell.theme.PageTransitionThemeTargetCoordinator
import me.paxton.yanamix.data.dataFakeModule
import me.paxton.yanamix.data.dataRealServerModule
import me.paxton.yanamix.data.image.ServerImageRequestResolution
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.data.sync.PendingOperationSynchronizer
import me.paxton.yanamix.data.sync.SyncAttention
import me.paxton.yanamix.data.sync.SyncQueueObserver
import me.paxton.yanamix.data.sync.SyncQueueSnapshot
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.data.danmaku.danmakuModule
import me.paxton.yanamix.data.player.PlayerBackendSettingsRepository
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.playerBackendSettingsModule
import me.paxton.yanamix.data.player.playerCacheSettingsModule
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.data.player.playerEngineSettingsModule
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.data.player.playerInteractionModule
import me.paxton.yanamix.danmaku.source.dandanplay.dandanplayModule as dandanplayProviderModule
import me.paxton.yanamix.danmaku.source.dandanplaycompatible.dandanplayCompatibleModule
import me.paxton.yanamix.data.playback.CachedPlaybackTracksSource
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.SeekPreviewProvider
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.IconPackRepository
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.media.MediaListFilter
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.feature.details.DetailsRoute
import me.paxton.yanamix.feature.details.DetailsStateHolder
import me.paxton.yanamix.feature.details.DetailsUiState
import me.paxton.yanamix.feature.diagnostics.DiagnosticsRoute
import me.paxton.yanamix.feature.iconmanagement.IconManagementMode
import me.paxton.yanamix.feature.iconmanagement.IconManagementRoute
import me.paxton.yanamix.feature.iconmanagement.IconManagementStateHolder
import me.paxton.yanamix.feature.iconmanagement.IconManagementTopBarActions
import me.paxton.yanamix.feature.diagnostics.PlatformDiagnosticsUiState
import me.paxton.yanamix.data.aggregation.AggregateContentUseCase
import me.paxton.yanamix.data.aggregation.EvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.FindSameMediaAcrossServersUseCase
import me.paxton.yanamix.feature.aggregatehistory.AggregateHistoryRoute
import me.paxton.yanamix.feature.aggregatehistory.AggregateHistoryStateHolder
import me.paxton.yanamix.feature.favorites.AggregateFavoritesRoute
import me.paxton.yanamix.feature.favorites.AggregateFavoritesStateHolder
import me.paxton.yanamix.feature.favorites.FavoritesRoute
import me.paxton.yanamix.feature.favorites.FavoritesStateHolder
import me.paxton.yanamix.feature.library.LibraryRoute
import me.paxton.yanamix.appshell.diagnostics.LibraryStartupProbe
import me.paxton.yanamix.feature.library.LibraryStateHolder
import me.paxton.yanamix.feature.library.LibraryWorkloadDiagnostics
import me.paxton.yanamix.feature.librarybrowser.LibraryBrowserRoute
import me.paxton.yanamix.feature.librarybrowser.LibraryBrowserStateHolder
import me.paxton.yanamix.feature.librarybrowser.LibraryBrowserUiState
import me.paxton.yanamix.feature.librarybrowser.MediaListRoute
import me.paxton.yanamix.feature.librarybrowser.MediaListStateHolder
import me.paxton.yanamix.feature.librarybrowser.MediaListUiState
import me.paxton.yanamix.feature.persondetails.PersonDetailsRoute
import me.paxton.yanamix.feature.persondetails.PersonDetailsStateHolder
import me.paxton.yanamix.feature.persondetails.PersonDetailsUiState
import me.paxton.yanamix.feature.player.LocalPlayerDiagnosticScenario
import me.paxton.yanamix.feature.player.PlayerRoute
import me.paxton.yanamix.videoplayer.ui.PlayerPageLockState
import me.paxton.yanamix.feature.search.AggregateSearchRoute
import me.paxton.yanamix.feature.search.AggregateSearchStateHolder
import me.paxton.yanamix.feature.search.SearchRoute
import me.paxton.yanamix.feature.search.SearchStateHolder
import me.paxton.yanamix.feature.servermanagement.ServerDisplayMode
import me.paxton.yanamix.feature.servermanagement.ServerIconPresentation
import me.paxton.yanamix.feature.servermanagement.ServerManagementRoute
import me.paxton.yanamix.feature.servermanagement.ServerManagementStateHolder
import me.paxton.yanamix.feature.servermanagement.ServerLoginDialog
import me.paxton.yanamix.feature.servermanagement.ServerManagementUiState
import me.paxton.yanamix.feature.servermanagement.ServerCardDetailsCacheStoreImpl
import me.paxton.yanamix.feature.settings.SettingsRoute
import me.paxton.yanamix.feature.settings.SettingsStateHolder
import me.paxton.yanamix.feature.settings.SettingsWriteErrors
import me.paxton.yanamix.feature.settings.launchSettingsWrite
import me.paxton.yanamix.feature.settings.AboutInfo
import me.paxton.yanamix.feature.settings.AboutRoute
import me.paxton.yanamix.feature.settings.OpenSourceLicensesRoute
import me.paxton.yanamix.feature.settings.AggregationSettingsRoute
import me.paxton.yanamix.feature.settings.AggregationSettingsStateHolder
import me.paxton.yanamix.feature.settings.MediaLibrarySettingsRoute
import me.paxton.yanamix.feature.settings.MediaLibrarySettingsStateHolder
import me.paxton.yanamix.feature.settings.appearance.AppearanceRoute
import me.paxton.yanamix.feature.settings.appearance.AppearanceStateHolder
import me.paxton.yanamix.feature.settings.PlayerInteractionSettingsRoute
import me.paxton.yanamix.feature.settings.PlayerSettingsRoute
import me.paxton.yanamix.feature.settings.MpvOptionsEditorScreen
import me.paxton.yanamix.feature.settings.DanmakuSettingsRoute
import me.paxton.yanamix.feature.settings.DanmakuSettingsStateHolder
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore
import me.paxton.yanamix.feature.logviewer.DetachedLogViewerContent
import me.paxton.yanamix.feature.logviewer.LogViewerRoute
import me.paxton.yanamix.feature.logviewer.LogViewerTrailingActions
import me.paxton.yanamix.feature.logviewer.LogViewerSource
import me.paxton.yanamix.feature.logviewer.LogViewerStateHolder
import me.paxton.yanamix.feature.logviewer.MpvLogViewerStateHolder
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.platform.api.logging.pageScopeContextElement
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.data.cache.CacheCleaner
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.feature.synccenter.PendingOperationStoreSyncQueueActions
import me.paxton.yanamix.feature.synccenter.SyncCenterContent
import me.paxton.yanamix.feature.synccenter.SyncCenterStateHolder
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path.Companion.toPath
import me.paxton.yanamix.ui.adaptive.AdaptiveScaffold
import me.paxton.yanamix.ui.adaptive.AdaptiveLayoutSize
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalInputMode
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
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationBadge
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationBadgeSeverity
import me.paxton.yanamix.ui.foundation.component.YanamixSideSheet
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationServerItem
import me.paxton.yanamix.ui.foundation.component.serverCardIconSource
import me.paxton.yanamix.ui.foundation.component.PageBackAction
import me.paxton.yanamix.ui.foundation.component.PageBackButton
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshButton
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.pageBackAvoidanceTop
import me.paxton.yanamix.ui.foundation.component.PortraitNavigationActionSize
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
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
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.foundation.theme.seedColor
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry
import me.paxton.yanamix.ui.foundation.transition.Register
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayerFactory
import org.koin.compose.KoinApplication
import org.koin.compose.getKoin
import org.koin.compose.koinInject
import org.koin.core.module.Module
import org.koin.dsl.bind
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.canRevealDirectory
import me.paxton.yanamix.platform.api.file.revealDirectory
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
        playerBackendSettingsModule,
        playerEngineSettingsModule,
        // 播放缓存档位按平台不同：Android 应用堆有硬上限，桌面没有——同一个 512 MiB 在桌面无感，
        // 在移动端可能直接 OOM。这是有客观依据的平台差异，不是无依据的特殊处理。
        // 该设置目前只由 MediaMP 后端消费（ADR-0048 v2.0），但仓库两端都注册：设置页的可见性由
        // 装配层按"当前端是否有后端消费它"决定，仓库本身与平台无关。
        playerCacheSettingsModule(
            if (uiFormFactor == UiFormFactor.Desktop) PlayerCacheOptions.Desktop else PlayerCacheOptions.Mobile,
        ),
        dandanplayProviderModule,
        dandanplayCompatibleModule,
    )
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

    val colorScheme = rememberResolvedColorScheme(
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

        fun mediamp(): PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig(
            playerBackend = "MediampMediaPlayer (video-player-backend-mediamp)",
            stageDescription = "Windows 桌面使用 MediaMP mpv Render API 后端（视频渲染于主窗口 Compose 画布内）；" +
                "旧 mpv --wid 后端保留，可经 -Dyanamix.player.backend=mpv 切回。",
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
    val appScope = rememberCoroutineScope()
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
    val snackbarManager = remember { AppSnackbarManager() }
    // 根页 Holder 的作用域：在 appScope 之上并入固定页面归属，使该页 Holder 内一切协程发出的日志自动
    // 带上「哪个页面发起的」（ADR-0048 决策 15）。
    //
    // 为什么根页要单独处理：push 子页的 Holder 由 nav.entryHolder 创建、那里已按路由键注入页面归属；
    // 而根页 Holder 直接用跨导航存活的 appScope（切标签不销毁），拿不到那条路径。它们的页面在代码位置
    // 上是固定的，故按名给定即可——语义仍是「发起页」而非「当前页」，后台刷新/离屏完成的请求因此
    // 不会被记成用户当时碰巧所在的页面。
    //
    // 直接派生子作用域而不新建 Job：这些 Holder 原本就活在 appScope 上、随之取消，此处只加上下文元素，
    // 不改变生命周期。
    val serverManagementPageScope = remember(appScope) {
        CoroutineScope(appScope.coroutineContext + pageScopeContextElement("ServerManagement"))
    }
    val libraryPageScope = remember(appScope) {
        CoroutineScope(appScope.coroutineContext + pageScopeContextElement("Library"))
    }
    val searchPageScope = remember(appScope) {
        CoroutineScope(appScope.coroutineContext + pageScopeContextElement("Search"))
    }
    val favoritesPageScope = remember(appScope) {
        CoroutineScope(appScope.coroutineContext + pageScopeContextElement("Favorites"))
    }
    val aggregateHistoryPageScope = remember(appScope) {
        CoroutineScope(appScope.coroutineContext + pageScopeContextElement("AggregateHistory"))
    }
    // 聚合搜索 / 聚合收藏共用「搜索」「收藏」两个顶层入口（聚合模式开启时替换同名入口，ADR-0042），
    // 故沿用同名页面标识，使用户在同一入口下看到一致的页面标签。
    val aggregateSearchPageScope = remember(appScope) {
        CoroutineScope(appScope.coroutineContext + pageScopeContextElement("Search"))
    }
    val aggregateFavoritesPageScope = remember(appScope) {
        CoroutineScope(appScope.coroutineContext + pageScopeContextElement("Favorites"))
    }
    val settingsPageScope = remember(appScope) {
        CoroutineScope(appScope.coroutineContext + pageScopeContextElement("Settings"))
    }
    val nav = remember(appScope) { AppNavigationState(holderScope = appScope) }
    val currentRoute by nav.currentRoute.collectAsState()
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
    val activeServer by nav.activeServer.collectAsState()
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
    val appLogger = getKoin().getOrNull<AppLogger>()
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
    var logViewerDetached by remember { mutableStateOf(false) }
    // 聚焦请求计数：设置页在已弹出时点日志查看器 → 自增 → 平台侧置前取焦（一次性动作，故用计数不用布尔）。
    var logViewerFocusRequest by remember { mutableStateOf(0) }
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
    // 媒体库 / 详情整页毛玻璃背景（外观设置开关；关闭后两页用纯色底）。
    val frostedPageBackgroundEnabled by settingsRepository.frostedPageBackgroundEnabled.collectAsState()
    // 毛玻璃遮罩强度（外观设置，仅毛玻璃开启时生效）：主内容区与侧边栏两路独立不透明度，下发导航壳。
    val frostedContentScrimAlpha by settingsRepository.frostedContentScrimAlpha.collectAsState()
    val frostedSidebarScrimAlpha by settingsRepository.frostedSidebarScrimAlpha.collectAsState()
    // 背景模糊半径（外观设置，仅毛玻璃开启时生效）：用户可调模糊强度，下发导航壳。
    val frostedBackdropBlurDp by settingsRepository.frostedBackdropBlurDp.collectAsState()
    // 聚合模式全局开关（ADR-0042）：驱动聚合历史顶层入口显隐，及关闭时清空其独立回退栈。
    val aggregationEnabled by settingsRepository.aggregationEnabled.collectAsState()
    val aggregateUserIds = remember { mutableStateMapOf<me.paxton.yanamix.domain.id.ServerId, UserId>() }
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

    // 整页毛玻璃背景图源（媒体库 / 详情，全窗口，含侧边栏区域）：由当前场景页经 onPageBackdropChange 回传，
    // 导航壳据此在侧边栏与内容区之下铺一张横跨整窗的模糊图 + 遮罩（见 NavigationFrostedBackdrop）。
    // 生命周期与 sceneSeed 同构：加载中 / 未取到图（回传 null）时保留上一成功图源作底色，避免闪切；
    // 仅当离开「毛玻璃场景上下文」（非场景路由 / 毛玻璃开关关闭）时清空、导航壳缓动回纯色底。
    var pageBackdropUrl by remember { mutableStateOf<String?>(null) }
    // 当前路由是否为「毛玻璃开启的场景页」（Library / Details 且整页毛玻璃开关开启）。
    val currentSceneFrostedEnabled: Boolean = frostedPageBackgroundEnabled && when (currentRoute) {
        is AppRoute.Library, is AppRoute.Details -> true
        else -> false
    }
    LaunchedEffect(currentRoute, currentSceneFrostedEnabled) {
        if (!currentSceneFrostedEnabled) pageBackdropUrl = null
    }
    // 图源回传：仅非空 URL 更新（加载中 / 无图回传 null 不清空，保留上一成功图源）；清空时机由上方效果统一控制。
    val onPageBackdropChange: (String?) -> Unit = { url ->
        if (url != null) pageBackdropUrl = url
    }
    // 外观设置预览用：保留最近一张背景图 URL（不受导航切换清空影响），供外观设置页拖动滑块时实时预览。
    var lastKnownBackdropUrl by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pageBackdropUrl) {
        if (pageBackdropUrl != null) lastKnownBackdropUrl = pageBackdropUrl
    }
    // 外观设置页拖动毛玻璃滑块时进入预览态：把 lastKnownBackdropUrl 喂给真正的导航壳背景层，使整窗（含侧边栏）
    // 呈现与详情页完全一致的毛玻璃预览；松手退出，导航壳背景层随 Crossfade 复原。设置页正文淡出仅留拖拽条。
    var frostedPreviewActive by remember { mutableStateOf(false) }
    // 预览态退出信号（计数器）：预览态收到返回 / Esc 时自增，经 AppearanceRoute 传入外观页触发退出预览
    // （而非导航返回 / 退出页面）。满足「可通过返回按钮、esc 退出预览」。
    var frostedPreviewExitSignal by remember { mutableStateOf(0) }
    // 安全复位：离开外观设置页时强制退出预览态，避免松手回调偶发缺失导致预览态残留（非静默兜底，是显式的
    // 生命周期边界复位——预览仅在外观设置页有意义）。
    LaunchedEffect(currentRoute) {
        if (currentRoute !is AppRoute.AppearanceSettings) frostedPreviewActive = false
    }
    // 导航壳实际使用的背景图源：预览态用 lastKnownBackdropUrl（覆盖当前 pageBackdropUrl——设置页本无背景），
    // 否则用场景页回传的 pageBackdropUrl。预览态进出切换背景图源，导航壳内 Crossfade 负责淡入 / 复原过渡。
    val effectiveFrostedBackdropUrl: String? =
        if (frostedPreviewActive) lastKnownBackdropUrl else pageBackdropUrl

    // 独立日志窗口不属于主导航壳的场景动态主题子树，始终使用全局色源；保留单独 globalScheme
    // 供 DetachedWindowRenderer 下发，避免媒体库/详情 seed 扩散到第二窗口（ADR-0049）。
    val globalScheme: ColorScheme = rememberResolvedColorScheme(themeMode, systemInDark, globalSeed, amoledBlack)

    // 场景主题解析目标使用结构稳定的输入值，而非每次重组新建的 ColorScheme 实例。顶层 tab transition
    // running 时协调器保持切换开始前已提交目标；真正 idle 后直接提交本次重组看到的 latest target，
    // 因而快速连续切 tab 或期间 seed 再变化都只落最终值、不补播中间主题动画（ADR-0031 v1.12）。
    val latestSceneThemeTarget = SceneThemeTarget(
        themeMode = themeMode,
        systemInDark = systemInDark,
        seed = sceneSeed ?: globalSeed,
        amoledBlack = amoledBlack,
    )
    val sceneThemeTargetCoordinator = remember {
        PageTransitionThemeTargetCoordinator(initialTarget = latestSceneThemeTarget)
    }
    val committedSceneThemeTarget = sceneThemeTargetCoordinator.targetFor(
        latestTarget = latestSceneThemeTarget,
        // ADR-0033 v1.7：门控从「仅顶层标签 fade」扩展到「一切页面过渡」，含 NavDisplay 栈内 push/pop
        // 横向滑动（媒体库→详情 / →分区浏览）。归档调查（08-19）测到的乘法成本对两类过渡同样成立——
        // 栈内滑动期同样保留来源页与目标页两棵树，而 v1.6 明确把栈内 push/pop 排除在外。
        //
        // 仍显式或上 tabTransitionRunning，而不是只读 registry：registry 经 DisposableEffect 登记，
        // 比组合晚一帧；标签互切时目标色与切换同帧变化（activeTab 一变，currentSceneDynamicEnabled 随之
        // 变化并清 sceneSeed），差这一帧就会先提交新目标、动画照跑，门控失效。
        //
        // ADR-0033 v1.8：栈内滑动同样有这一帧空档，此前误判为「无此风险」。理由曾是「新页要等数据 +
        // 取色才上报 seed，早已过了首帧」——但那只覆盖「新种子到来」这一种目标变化，漏掉了另一种：
        // 上方 LaunchedEffect(currentRoute, currentSceneDynamicEnabled) 离开场景页时清空 sceneSeed，
        // 它不等任何数据，就落在这一帧空档里。真机实测该漏洞使「媒体库 → 分区浏览」100% 掉帧
        // （见 docs/fix-reports/stage-8-page-transition-jank-ledger.md）。故补传 route + registrationEpoch，
        // 由协调器判定 running 是否已权威。
        route = currentRoute,
        registrationEpoch = pageTransitions.registrationEpoch,
        transitionRunning = tabTransitionRunning || pageTransitions.running,
    )
    val sceneTarget: ColorScheme = rememberResolvedColorScheme(
        mode = committedSceneThemeTarget.themeMode,
        systemInDark = committedSceneThemeTarget.systemInDark,
        seed = committedSceneThemeTarget.seed,
        amoled = committedSceneThemeTarget.amoledBlack,
    )
    // 全色板缓动过渡（时长 = SceneThemeTransitionMillis = 480ms，已与图片 crossfade 解耦，非新增硬编码超时）：
    // 用户要求「减缓全局主题色切换时的过渡速度」，故从旧 300ms 上调；场景页翻页 / 场景页间切换 / 进出场景页 /
    // 取色成功时整棵导航壳颜色平滑过渡，避免侧边栏与内容区不同步跳变。无条件调用（Composable hooks 规则）；
    // 目标与当前各字段结构相等时无实际动画。
    // v1.7：始终用缓动方案——离开场景页时也由 animateColorSchemeAsState 从场景色平滑过渡到全局目标，
    // 不再用 sceneSeed!=null 条件切换（条件切换会在 null 边界闪切，违反「过渡而非闪切」）。
    // AnimatedSceneTheme below owns the frame-by-frame reads; AppShell only reads the target.

    // 播放页 ColorScheme（ADR-0031 §4.1 v1.11）：始终深色沉浸方案，但强调色跟随用户调色板种子色。
    // isDark = true 固定深色（不受全局 themeMode / 场景 sceneSeed 影响，保持沉浸式播放本意）；
    // seed = globalSeed（调色板或系统强调色，与全局同色源，见 §2.6），使进度条 / 选中高亮 / 错误色等
    // colorScheme 着色遵守调色板。amoled = false：保持既有沉浸深色表面（非纯黑），仅新增「强调色跟随调色板」，
    // 不改动播放页表面明度（零表面回归）。globalSeed 恒非空（系统强调色或调色板种子色，见上方 §2.6 色源），
    // 故播放页强调色始终经 dynamicColorScheme 由种子色 tonal 派生。
    val playerColorScheme: ColorScheme =
        rememberResolvedColorScheme(ThemeMode.Dark, systemInDark = true, seed = globalSeed, amoled = false)

    val tokenResolver = koinInject<ServerTokenResolver>()
    val imageSourceResolutionCache = remember { ImageSourceResolutionCache() }
    val imageSourceIdentityResolver = remember(tokenResolver) {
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
                        httpHeaders = mapOf("X-Emby-Token" to auth.token),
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
        AppImageRuntimeInput(imagePlatformContext, cacheDir, tokenResolver, appLogger, startupProbe),
    )

    // 诊断自动播放场景（仅桌面统一采集显式提供）：离开 Splash 后在当前活动服务器上直接打开指定条目并全屏。
    val diagnosticScenario = LocalDiagnosticPlaybackScenario.current
    val playerDiagnosticScenario = remember(diagnosticScenario) { diagnosticScenario?.toPlayerScenario() }
    // 原有偏好/服务器读取及最短展示计时与图片 runtime 并行；ready 只是导航的额外条件。
    var sideNavigationExpandedPreference by remember { mutableStateOf<Boolean?>(null) }
    var sideNavigationExpandedPreferenceReady by remember { mutableStateOf(false) }
    var startupServerResult by remember(nav) { mutableStateOf<DomainResult<ServerProfile?>?>(null) }
    var startupNavigationCompleted by remember(nav) { mutableStateOf(false) }
    // Startup reads and the original minimum belong to this navigation lifetime, independently
    // of image-runtime replacement. An unfinished navigation reuses this single prepared result.
    LaunchedEffect(nav) {
        startupServerResult = prepareAppImageStartup(SplashMinDisplayMs) {
            sideNavigationExpandedPreference = settingsStore.readBoolean(SideNavigationExpandedKey)
            sideNavigationExpandedPreferenceReady = true
            serverRepo.activeServer()
        }
    }
    val navigationWorkObserver = if (startupProbe == null) null else remember(startupProbe) {
        LibraryNavigationStartupDiagnostics(startupProbe)
    }
    LaunchedEffect(nav, startupServerResult, imageRuntimeOwner) {
        if (startupNavigationCompleted) return@LaunchedEffect
        val activeServerResult = startupServerResult ?: return@LaunchedEffect
        imageRuntimeOwner.await()
        when (activeServerResult) {
            is DomainResult.Success -> {
                val server = activeServerResult.value
                if (server == null) {
                    nav.navigateTo(AppRoute.ServerManagement)
                } else {
                    // 只恢复身份，不调用 activateServer 或写入侧栏成员。
                    nav.setActiveServer(server)
                    nav.navigateTo(AppRoute.Library)
                    diagnosticScenario?.let { scenario ->
                        scenario.mark("open_player:server=${server.id.value}", -1, true, null)
                        nav.navigateTo(AppRoute.Player(MediaRef(server.id, MediaId(scenario.mediaId)), startPosition = scenario.start))
                    }
                }
            }
            is DomainResult.Failure -> nav.navigateTo(AppRoute.ServerManagement)
        }
        startupNavigationCompleted = true
    }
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

    val serverManagementHolder = remember(serverRepo, mediaRepo, libraryCategoryPreferenceRepo, settingsStore) {
        ServerManagementStateHolder(
            serverRepo = serverRepo,
            mediaRepo = mediaRepo,
            categoryPreferenceRepo = libraryCategoryPreferenceRepo,
            cacheStore = serverCardDetailsCacheStore,
            scope = serverManagementPageScope,
            readIconPresentation = {
                settingsStore.readBoolean(ServerIconPresentationBackgroundKey).toServerIconPresentation()
            },
            writeIconPresentation = { presentation ->
                settingsStore.writeBoolean(
                    ServerIconPresentationBackgroundKey,
                    presentation == ServerIconPresentation.Background,
                )
            },
            readUsernameVisibleServerIds = {
                decodeUsernameVisibleServerIds(settingsStore.readString(ServerUsernameVisibilityKey))
            },
            writeUsernameVisibleServerIds = { serverIds ->
                settingsStore.writeString(
                    ServerUsernameVisibilityKey,
                    encodeUsernameVisibleServerIds(serverIds),
                )
            },
            readLastPlayedVisibleServerIds = {
                decodeLastPlayedVisibleServerIds(settingsStore.readString(ServerLastPlayedVisibilityKey))
            },
            writeLastPlayedVisibleServerIds = { serverIds ->
                settingsStore.writeString(
                    ServerLastPlayedVisibilityKey,
                    encodeLastPlayedVisibleServerIds(serverIds),
                )
            },
            readDisplayMode = {
                settingsStore.readString(ServerDisplayModeKey).toServerDisplayMode()
            },
            writeDisplayMode = { mode ->
                settingsStore.writeString(ServerDisplayModeKey, mode.name)
            },
            notifyCardRefreshFailed = { failure ->
                snackbarManager.show(
                    AppSnackbarMessage(
                        text = failure.message,
                        severity = me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity.Error,
                        dedupeKey = "server-card-refresh-failed:${failure.serverId.value}",
                    ),
                )
            },
        )
    }
    val serverManagementState by serverManagementHolder.state.collectAsState()
    val libraryHolder = remember(
        mediaRepo,
        libraryCategoryPreferenceRepo,
        dataChangeBus,
        activeServer?.id,
        activeServer?.loggedIn,
        libraryWorkloadDiagnostics,
    ) {
        activeServer?.takeIf { it.loggedIn }?.let { server ->
            LibraryStateHolder(
                mediaRepo = mediaRepo,
                categoryPreferenceRepo = libraryCategoryPreferenceRepo,
                serverId = server.id,
                scope = libraryPageScope,
                dataChangeBus = dataChangeBus,
                diagnostics = libraryWorkloadDiagnostics,
            )
        }
    }
    // 根标签首次访问才创建，之后仍由壳层保留（docs/architecture/navigation.md）。
    // 未访问页的偏好、建议与缓存统计不参与媒体库启动；冻结本代服务器，避免延后创建时读到另一代。
    val searchHolder by remember(
        mediaRepo,
        libraryCategoryPreferenceRepo,
        settingsStore,
        activeServer?.id,
        activeServer?.loggedIn,
    ) {
        val server = activeServer?.takeIf { it.loggedIn }
        lazy {
            server?.let {
                SearchStateHolder(
                    mediaRepo = mediaRepo,
                    categoryPreferenceRepo = libraryCategoryPreferenceRepo,
                    serverId = it.id,
                    scope = searchPageScope,
                    readSetting = settingsStore::readString,
                    writeSetting = settingsStore::writeString,
                )
            }
        }
    }
    // 收藏页 Holder：与 searchHolder 同策略（根标签 Holder 上提壳层 appScope，切标签不销毁），
    // 依赖活动服务器；服务器切换时 activeServer?.id 变化触发重建（ADR-0037）。收藏结果需按媒体库分类偏好过滤，
    // 与 SearchStateHolder 一致注入 categoryPreferenceRepo；展示样式经 settingsStore 读写持久化。
    val favoritesHolder by remember(
        mediaRepo,
        libraryCategoryPreferenceRepo,
        settingsStore,
        dataChangeBus,
        activeServer?.id,
        activeServer?.loggedIn,
    ) {
        val server = activeServer?.takeIf { it.loggedIn }
        lazy {
            server?.let {
                FavoritesStateHolder(
                    mediaRepo = mediaRepo,
                    serverId = it.id,
                    scope = favoritesPageScope,
                    dataChangeBus = dataChangeBus,
                    categoryPreferenceRepo = libraryCategoryPreferenceRepo,
                    readSetting = settingsStore::readString,
                    writeSetting = settingsStore::writeString,
                )
            }
        }
    }
    // 聚合历史页 Holder（ADR-0042 §6）：内容跨「参与聚合」的多台服务器扇出，不绑定单一活动服务器，
    // 故不以 activeServer?.id 为键；仅在聚合模式开启时创建（关闭时顶层入口隐藏、无需 Holder）。
    // 根标签策略：Holder 上提壳层 appScope，切标签不销毁；订阅 DataChangeBus 做可见性边界重读。
    val aggregateHistoryHolder = remember(aggregateContentUseCase, dataChangeBus, aggregationEnabled) {
        if (aggregationEnabled) {
            AggregateHistoryStateHolder(
                aggregateContentUseCase = aggregateContentUseCase,
                scope = aggregateHistoryPageScope,
                dataChangeBus = dataChangeBus,
            )
        } else {
            null
        }
    }
    // 聚合搜索页 Holder（ADR-0042 §4）：聚合模式开启时替代单服务器搜索，内容跨「参与聚合」多台服务器扇出，
    // 不绑定单一活动服务器，故不以 activeServer?.id 为键；仅在聚合模式开启时创建（关闭时走单服务器 searchHolder）。
    // 根标签策略：Holder 上提壳层 appScope，切标签不销毁。搜索为一次性拉取、无可见性边界重读需求，不订阅 DataChangeBus。
    val aggregateSearchHolder = remember(aggregateContentUseCase, aggregationEnabled) {
        if (aggregationEnabled) {
            AggregateSearchStateHolder(
                aggregateContentUseCase = aggregateContentUseCase,
                scope = aggregateSearchPageScope,
            )
        } else {
            null
        }
    }
    // 聚合收藏页 Holder（ADR-0042 §5）：聚合模式开启时替代单服务器收藏，类型标签在外、服务器分区在内，
    // 内容跨「参与聚合」多台服务器扇出，不绑定单一活动服务器，故不以 activeServer?.id 为键；
    // 仅在聚合模式开启时创建（关闭时走单服务器 favoritesHolder）。根标签策略：Holder 上提壳层 appScope，
    // 切标签不销毁；订阅 DataChangeBus 做可见性边界重读（收藏 / 已看变更标脏，对齐单服务器收藏页 ADR-0041）。
    val aggregateFavoritesHolder = remember(aggregateContentUseCase, dataChangeBus, aggregationEnabled) {
        if (aggregationEnabled) {
            AggregateFavoritesStateHolder(
                aggregateContentUseCase = aggregateContentUseCase,
                scope = aggregateFavoritesPageScope,
                dataChangeBus = dataChangeBus,
            )
        } else {
            null
        }
    }
    // Settings 是根标签：Holder 用壳层 appScope 记忆（活在 AnimatedContent 之上，切标签不销毁），
    // 与 Library/Search/ServerManagement 根 Holder 同策略（ADR-0033 D2：根页 Holder 上提壳层）。
    val settingsHolder by remember(
        settingsStore,
        settingsRepository,
        cacheCleaner,
    ) {
        lazy {
            SettingsStateHolder(
                settingsStore = settingsStore,
                settingsRepository = settingsRepository,
                cacheMaintenance = cacheCleaner,
                scope = settingsPageScope,
                writeErrors = settingsWriteErrors,
            )
        }
    }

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
    var pendingServerLoginId by remember { mutableStateOf<ServerId?>(null) }
    var inlineLoginServerId by remember { mutableStateOf<ServerId?>(null) }
    var loggedOutServers by remember { mutableStateOf<Map<ServerId, String>>(emptyMap()) }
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
                val appEntryProvider = entryProvider {
                    entry<AppRoute.ServerManagement> {
                        Box(Modifier.fillMaxSize().padding(padding)) {
                            ServerManagementRoute(
                                holder = serverManagementHolder,
                                activeServerId = activeServer?.id,
                                blockedServerIds = blockedSyncServers.map(::ServerId).toSet(),
                                onServerActivated = { server ->
                                    pendingServerLoginId = null
                                    loggedOutServers = loggedOutServers - server.id
                                    nav.setActiveServer(server)
                                    requestSidebarServersRefresh()
                                    nav.navigateTo(AppRoute.Library)
                                },
                                requestedEditServerId = pendingServerLoginId,
                                onRequestedEditServerHandled = { pendingServerLoginId = null },
                                onSidebarServersChanged = { requestSidebarServersRefresh() },
                                onServerLoggedOut = { server ->
                                    loggedOutServers = loggedOutServers + (server.id to server.name)
                                    if (activeServer?.id == server.id) {
                                        nav.setActiveServer(server.copy(loggedIn = false))
                                    }
                                    requestSidebarServersRefresh()
                                },
                                onServerDeleted = { server ->
                                    loggedOutServers = loggedOutServers - server.id
                                    if (activeServer?.id == server.id) nav.clearActiveServer()
                                    requestSidebarServersRefresh()
                                },
                                onManageIcons = {
                                    nav.navigateTo(AppRoute.IconManagement(IconManagementMode.ManageOnly))
                                },
                                onPickServerIcon = { server ->
                                    nav.navigateTo(AppRoute.IconManagement(IconManagementMode.PickForServer(server.id)))
                                },
                            )
                        }
                    }
                    entry<AppRoute.Library> {
                        // 活动服务器身份或登录态变化时以 holder 一并作为过渡目标：退出登录后旧页面淡出，
                        // 新目标显示重新登录；同服务器重新认证后 holder 重建并淡入。取消钉选不改变 activeServer，
                        // 因此不会触发此过渡（ADR-0044 v2.0）。
                        ActiveServerContent(
                            target = ActiveServerContentTarget(activeServer, libraryHolder),
                            strings = strings,
                            missingMessage = strings.missingServerForLibrary,
                            contentPadding = padding,
                            label = "libraryServerSwitch",
                            onOpenServerManagement = { nav.navigateTo(AppRoute.ServerManagement) },
                            onRelogin = ::requestServerLogin,
                        ) { server, holder ->
                            LibraryRoute(
                                holder = holder,
                                server = server,
                                topStartInset = libraryTopStartInset,
                                topAnchor = libraryNavButtonTopAnchor,
                                onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                                onWatchHistoryClick = { detailsRef, playbackTargetRef ->
                                    nav.navigateTo(AppRoute.Details(detailsRef, playbackTargetRef))
                                },
                                onLibraryClick = { lib -> nav.navigateTo(AppRoute.LibraryBrowse(lib.id, lib.name)) },
                                dynamicThemeEnabled = libraryDynamicThemeEnabled,
                                frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                                onSceneSeedChange = onSceneSeedChange,
                                onPageBackdropChange = onPageBackdropChange,
                                contentPadding = padding,
                            )
                        }
                    }
                    entry<AppRoute.Search> {
                        // 聚合搜索不绑定单一 activeServer；仅单服务器模式进入登录态门控。
                        if (aggregationEnabled && aggregateSearchHolder != null) {
                            Box(Modifier.fillMaxSize().padding(padding)) {
                                AggregateSearchRoute(
                                    holder = aggregateSearchHolder,
                                    onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                                    onPersonClick = { personRef -> nav.navigateTo(AppRoute.PersonDetails(personRef)) },
                                )
                            }
                        } else {
                            ActiveServerContent(
                                target = ActiveServerContentTarget(activeServer, searchHolder),
                                strings = strings,
                                missingMessage = strings.missingServerForSearch,
                                contentPadding = padding,
                                label = "searchServerSession",
                                onOpenServerManagement = { nav.navigateTo(AppRoute.ServerManagement) },
                                onRelogin = ::requestServerLogin,
                            ) { _, holder ->
                                Box(Modifier.fillMaxSize().padding(padding)) {
                                    SearchRoute(
                                        holder = holder,
                                        // 单服务器搜索结果进入媒体库标签并保留 Search 栈。
                                        onMediaClick = { ref ->
                                            nav.navigateToInTab(NavTab.Library, AppRoute.Details(ref))
                                        },
                                        onPersonClick = { personRef ->
                                            nav.navigateToInTab(NavTab.Library, AppRoute.PersonDetails(personRef))
                                        },
                                    )
                                }
                            }
                        }
                    }
                    entry<AppRoute.Favorites> {
                        // 聚合收藏不绑定单一 activeServer；仅单服务器模式进入登录态门控。
                        if (aggregationEnabled && aggregateFavoritesHolder != null) {
                            Box(Modifier.fillMaxSize().padding(padding)) {
                                AggregateFavoritesRoute(
                                    holder = aggregateFavoritesHolder,
                                    onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                                    onPersonClick = { personRef -> nav.navigateTo(AppRoute.PersonDetails(personRef)) },
                                    onEpisodeClick = { seriesRef, episodeRef ->
                                        nav.navigateTo(AppRoute.Details(seriesRef, episodeRef))
                                    },
                                )
                            }
                        } else {
                            ActiveServerContent(
                                target = ActiveServerContentTarget(activeServer, favoritesHolder),
                                strings = strings,
                                missingMessage = strings.missingServerForFavorites,
                                contentPadding = padding,
                                label = "favoritesServerSession",
                                onOpenServerManagement = { nav.navigateTo(AppRoute.ServerManagement) },
                                onRelogin = ::requestServerLogin,
                            ) { _, holder ->
                                Box(Modifier.fillMaxSize().padding(padding)) {
                                    FavoritesRoute(
                                        holder = holder,
                                        onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                                        onPersonClick = { personRef -> nav.navigateTo(AppRoute.PersonDetails(personRef)) },
                                        onEpisodeClick = { seriesRef, episodeRef ->
                                            nav.navigateTo(AppRoute.Details(seriesRef, episodeRef))
                                        },
                                    )
                                }
                            }
                        }
                    }
                    // 聚合历史（ADR-0042 §6）：第 6 个条件顶层目的地。Holder 仅在聚合模式开启时存在；
                    // 若栈仍指向本 route 但开关已关（Holder 为 null），显式提示前往设置开启，不静默空白。
                    // 跳转与收藏页一致：电影进详情，剧集进剧集详情并带播放目标 ref。
                    entry<AppRoute.AggregateHistory> {
                        Box(Modifier.fillMaxSize().padding(padding)) {
                            if (aggregateHistoryHolder != null) {
                                AggregateHistoryRoute(
                                    holder = aggregateHistoryHolder,
                                    onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                                    onEpisodeClick = { seriesRef, episodeRef ->
                                        nav.navigateTo(AppRoute.Details(seriesRef, episodeRef))
                                    },
                                )
                            } else {
                                MissingServerContent(
                                    message = strings.aggregationDisabled,
                                    onOpenServerManagement = { nav.navigateTo(AppRoute.Settings) },
                                )
                            }
                        }
                    }
                    entry<AppRoute.Details> { route ->
                        val serverId = route.mediaRef.serverId
                        val serverName = activeServer?.takeIf { it.id == serverId }?.name
                            ?: loggedOutServers[serverId]
                            ?: serverId.value
                        ServerBoundContent(
                            loggedIn = isServerLoggedIn(serverId),
                            serverId = serverId,
                            serverName = serverName,
                            strings = strings,
                            contentPadding = padding,
                            label = "detailsServerSession",
                            onRelogin = ::requestServerLogin,
                        ) {
                            // Holder 只在所属服务器可用时创建。退出登录后条目和既有 Holder 仍由 Nav3 保留，
                            // 但不会为首次进入的已退出服务器发起媒体请求（ADR-0044 v2.0）。
                            val holder = nav.entryHolder(route) { scope ->
                                DetailsStateHolder(
                                    mediaRepo = mediaRepo,
                                    playbackUseCase = playbackUseCase,
                                    resolvePlaybackTargetUseCase = resolvePlaybackTargetUseCase,
                                    trackSelectionRepository = trackSelectionRepository,
                                    mediaUserDataUseCase = mediaUserDataUseCase,
                                    dataChangeBus = dataChangeBus,
                                    ref = route.mediaRef,
                                    requestedPlaybackTargetRef = route.playbackTargetRef,
                                    scope = scope,
                                    // 首屏 cache-first（ADR-0053）：命中本地条目摘要就先画出来，
                                    // 随后 details() 的服务器真值原子替换；未命中照旧从 Loading 开始。
                                    cachedMediaSummarySource = cachedMediaSummarySource,
                                    // 选轨胶囊 / 媒体信息栏的 cache-first（ADR-0057）：命中本地缓存的
                                    // 文件固有信息就先画标签（只可看不可选），真协商到达后原子替换。
                                    cachedPlaybackTracksSource = cachedPlaybackTracksSource,
                                    // 聚合模式（ADR-0042 surface 4）：开关开启时注入判同用例与服务器清单，
                                    // 详情页渲染「其他服务器上的同一部」卡片块；关闭时 crossServer 恒为 Hidden。
                                    // holder 随条目存活，同时订阅下方 aggregationEnabledState：从设置页切换后
                                    // 返回既有详情条目也会即时隐藏/恢复跨服区，不需销毁详情状态。
                                    aggregationEnabled = aggregationEnabled,
                                    findSameMediaAcrossServersUseCase = findSameMediaAcrossServersUseCase,
                                    evaluateCrossServerEpisodeCopiesUseCase = evaluateCrossServerEpisodeCopiesUseCase,
                                    serverRepository = serverRepo,
                                    recommendationPreferences = settingsRepository.crossServerRecommendationPreferences,
                                    aggregationEnabledState = settingsRepository.aggregationEnabled,
                                    pendingOperationStore = pendingOperationStore,
                                )
                            }
                            // 可见性边界重读派发（ADR-0041 §4）：详情 Holder 随条目存活，被其它页面（播放器 /
                            // 演职人员 / 另一详情）覆盖后返回栈顶时，由 currentRoute 变回本 route 触发 onVisible()。
                            // onVisible 内部仅当被外部数据变更标脏才重读，否则无副作用；当次自身写操作只置脏不重读，
                            // 保住乐观状态（详情页在栈顶发起写时 currentRoute 不变，不触发本效果）。
                            LaunchedEffect(currentRoute) {
                                if (currentRoute == route) holder.onVisible()
                            }
                            // 详情页无 chrome 标题;刷新与返回同行（指针/遥控）。触控端下拉刷新,不叠刷新图标。
                            val detailsInputMode = LocalInputMode.current
                            val detailsState by holder.state.collectAsState()
                            var detailsUseLightButtons by remember { mutableStateOf<Boolean?>(null) }
                            PageBackAction(
                                backLabel = route.backLabel(strings) ?: strings.back,
                                onBack = { nav.goBack() },
                                layout = navigationLayout,
                                contentPadding = padding,
                                contentTopInset = windowContentTopPadding,
                                useLightButtons = detailsUseLightButtons,
                                trailingAction = if (
                                    detailsInputMode != InputMode.Touch &&
                                    detailsState is DetailsUiState.Content
                                ) {
                                    { buttonTint ->
                                        val content = detailsState as DetailsUiState.Content
                                        YanamixRefreshButton(
                                            isRefreshing = content.isRefreshing,
                                            onRefresh = { holder.forceRefresh() },
                                            tint = buttonTint,
                                        )
                                    }
                                } else {
                                    null
                                },
                            ) { backAwarePadding ->
                                DetailsRoute(
                                    holder = holder,
                                    onPlay = { ref, resume, startPosition ->
                                        if (ref.serverId.value in blockedSyncServers) {
                                            showBlockedServerPrompt(ref.serverId)
                                        } else {
                                            // 竖屏进播放器先通知平台入口（对齐 try-mpv-overlay 合并前）：Android 竖屏需锁横屏 /
                                            // 沉浸，桌面竖屏窗口同理由平台侧处理。横屏该回调为空实现，不影响。
                                            if (orientationUi == OrientationUi.PortraitUi) {
                                                onPortraitPlayerNavigationRequested()
                                            }
                                            nav.navigateTo(AppRoute.Player(ref, resume, startPosition))
                                        }
                                    },
                                    onToggleFavorite = { ref ->
                                        runBlockedWrite(ref.serverId) { holder.toggleFavorite() }
                                    },
                                    onToggleWatched = { ref ->
                                        runBlockedWrite(ref.serverId) { holder.toggleWatched() }
                                    },
                                    onToggleEpisodeFavorite = { ref ->
                                        runBlockedWrite(ref.serverId) { holder.toggleEpisodeFavorite(ref) }
                                    },
                                    onToggleEpisodeWatched = { ref ->
                                        runBlockedWrite(ref.serverId) { holder.toggleEpisodeWatched(ref) }
                                    },
                                    onToggleSeasonFavorite = { seasonId ->
                                        runBlockedWrite(serverId) { holder.toggleSeasonFavorite(seasonId) }
                                    },
                                    onToggleSeasonWatched = { seasonId ->
                                        runBlockedWrite(serverId) { holder.toggleSeasonWatched(seasonId) }
                                    },
                                    onPersonClick = { personRef -> nav.navigateTo(AppRoute.PersonDetails(personRef)) },
                                    // 「其他服务器上的同一部」命中点击（ADR-0042 surface 4）：导航到对应服务器详情。
                                    // 当前服务器自身在卡片区不可点（onClick=null），不会走到这里。
                                    onCrossServerMatchClick = { matchRef -> nav.navigateTo(AppRoute.Details(matchRef)) },
                                    onRetryFailed = { operationId -> holder.retryFailed(operationId) },
                                    onDiscardFailed = { operationId -> holder.discardFailed(operationId) },
                                    onGenreClick = { libraryId, genreRef ->
                                        nav.navigateTo(
                                            AppRoute.MediaList(
                                                serverId = genreRef.serverId,
                                                libraryId = libraryId,
                                                title = genreRef.name,
                                                filter = MediaListFilter.Genre(genreRef),
                                            ),
                                        )
                                    },
                                    onBack = { nav.goBack() },
                                    dynamicThemeEnabled = detailDynamicThemeEnabled,
                                    frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                                    onSceneSeedChange = onSceneSeedChange,
                                    onPageBackdropChange = onPageBackdropChange,
                                    onTopButtonThemeChange = { useLightButtons -> detailsUseLightButtons = useLightButtons },
                                    contentPadding = backAwarePadding,
                                    pageTransitions = pageTransitions,
                                )
                            }
                        }
                    }
                    entry<AppRoute.PersonDetails> { route ->
                        val serverId = route.personRef.serverId
                        val serverName = activeServer?.takeIf { it.id == serverId }?.name
                            ?: loggedOutServers[serverId]
                            ?: serverId.value
                        ServerBoundContent(
                            loggedIn = isServerLoggedIn(serverId),
                            serverId = serverId,
                            serverName = serverName,
                            strings = strings,
                            contentPadding = padding,
                            label = "personDetailsServerSession",
                            onRelogin = ::requestServerLogin,
                        ) {
                            val holder = nav.entryHolder(route) { scope ->
                                PersonDetailsStateHolder(
                                    mediaRepo = mediaRepo,
                                    // 人物详情首屏的零网络本地读（ADR-0059）。
                                    cachedPersonSource = cachedMediaSummarySource,
                                    ref = route.personRef,
                                    scope = scope,
                                )
                            }
                            // 人物名在 hero 内，非 chrome 标题；刷新与返回同行（指针/遥控）。
                            val personInputMode = LocalInputMode.current
                            val personState by holder.state.collectAsState()
                            var personUseLightButtons by remember { mutableStateOf<Boolean?>(null) }
                            PageBackAction(
                                backLabel = route.backLabel(strings) ?: strings.back,
                                onBack = { nav.goBack() },
                                layout = navigationLayout,
                                contentPadding = padding,
                                contentTopInset = windowContentTopPadding,
                                useLightButtons = personUseLightButtons,
                                trailingAction = if (
                                    personInputMode != InputMode.Touch &&
                                    personState is PersonDetailsUiState.Content
                                ) {
                                    { buttonTint ->
                                        val content = personState as PersonDetailsUiState.Content
                                        YanamixRefreshButton(
                                            isRefreshing = content.isRefreshing,
                                            onRefresh = { holder.forceRefresh() },
                                            tint = buttonTint,
                                        )
                                    }
                                } else {
                                    null
                                },
                            ) { backAwarePadding ->
                                PersonDetailsRoute(
                                    holder = holder,
                                    onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                                    onBack = { nav.goBack() },
                                    onTopButtonThemeChange = { useLightButtons -> personUseLightButtons = useLightButtons },
                                    contentPadding = backAwarePadding,
                                )
                            }
                        }
                    }
                    entry<AppRoute.LibraryBrowse> { route ->
                        ActiveServerContent(
                            target = ActiveServerContentTarget(activeServer, Unit),
                            strings = strings,
                            missingMessage = strings.missingServerForLibrary,
                            contentPadding = padding,
                            label = "libraryBrowseServerSession",
                            onOpenServerManagement = { nav.navigateTo(AppRoute.ServerManagement) },
                            onRelogin = ::requestServerLogin,
                        ) { server, _ ->
                            val holder = nav.entryHolder(route) { scope ->
                                LibraryBrowserStateHolder(
                                    mediaRepo, server.id, route.libraryId, route.libraryName, scope,
                                )
                            }
                            // 库名作顶栏标题与返回同行；刷新与返回同行（指针/遥控）。
                            val browseInputMode = LocalInputMode.current
                            val browseState by holder.state.collectAsState()
                            PageBackAction(
                                backLabel = route.backLabel(strings) ?: strings.back,
                                onBack = { nav.goBack() },
                                layout = navigationLayout,
                                contentPadding = padding,
                                contentTopInset = windowContentTopPadding,
                                title = route.libraryName,
                                trailingAction = if (
                                    browseInputMode != InputMode.Touch &&
                                    browseState is LibraryBrowserUiState.Content
                                ) {
                                    { buttonTint ->
                                        val content = (browseState as LibraryBrowserUiState.Content).content
                                        YanamixRefreshButton(
                                            isRefreshing = content.isRefreshing,
                                            onRefresh = { holder.forceRefresh() },
                                            tint = buttonTint,
                                        )
                                    }
                                } else {
                                    null
                                },
                            ) { backAwarePadding ->
                                LibraryBrowserRoute(
                                    holder = holder,
                                    onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                                    onWatchHistoryClick = { detailsRef, playbackTargetRef ->
                                        nav.navigateTo(AppRoute.Details(detailsRef, playbackTargetRef))
                                    },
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
                                    onTagClick = { tagRef ->
                                        nav.navigateTo(
                                            AppRoute.MediaList(
                                                serverId = server.id,
                                                libraryId = route.libraryId,
                                                title = tagRef.name,
                                                filter = MediaListFilter.Tag(tagRef),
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
                                    contentPadding = backAwarePadding,
                                )
                            }
                        }
                    }
                    entry<AppRoute.MediaList> { route ->
                        val serverId = route.serverId
                        val serverName = activeServer?.takeIf { it.id == serverId }?.name
                            ?: loggedOutServers[serverId]
                            ?: serverId.value
                        ServerBoundContent(
                            loggedIn = isServerLoggedIn(serverId),
                            serverId = serverId,
                            serverName = serverName,
                            strings = strings,
                            contentPadding = padding,
                            label = "mediaListServerSession",
                            onRelogin = ::requestServerLogin,
                        ) {
                            val holder = nav.entryHolder(route) { scope ->
                                MediaListStateHolder(
                                    mediaRepo,
                                    route.serverId,
                                    route.libraryId,
                                    route.title,
                                    route.filter,
                                    scope,
                                )
                            }
                            // 列表标题（流派名/文件夹名）与返回同行；刷新与返回同行（指针/遥控）。
                            val mediaListInputMode = LocalInputMode.current
                            val mediaListState by holder.state.collectAsState()
                            PageBackAction(
                                backLabel = route.backLabel(strings) ?: strings.back,
                                onBack = { nav.goBack() },
                                layout = navigationLayout,
                                contentPadding = padding,
                                contentTopInset = windowContentTopPadding,
                                title = route.title,
                                trailingAction = if (
                                    mediaListInputMode != InputMode.Touch &&
                                    mediaListState is MediaListUiState.Content
                                ) {
                                    { buttonTint ->
                                        val content = mediaListState as MediaListUiState.Content
                                        YanamixRefreshButton(
                                            isRefreshing = content.isRefreshing,
                                            onRefresh = { holder.forceRefresh() },
                                            tint = buttonTint,
                                        )
                                    }
                                } else {
                                    null
                                },
                            ) { backAwarePadding ->
                                MediaListRoute(
                                    holder = holder,
                                    onMediaClick = { ref -> nav.navigateTo(AppRoute.Details(ref)) },
                                    contentPadding = backAwarePadding,
                                )
                            }
                        }
                    }
                    entry<AppRoute.Settings> {
                        Box(Modifier.fillMaxSize().padding(padding)) {
                            SettingsRoute(
                                holder = settingsHolder,
                                onNavigateToAppearance = { nav.navigateTo(AppRoute.AppearanceSettings) },
                                onNavigateToDiagnostics = { nav.navigateTo(AppRoute.Diagnostics) },
                                onNavigateToInteraction = { nav.navigateTo(AppRoute.PlayerInteractionSettings) },
                                onNavigateToDanmaku = { nav.navigateTo(AppRoute.DanmakuSettings) },
                                onNavigateToAggregation = { nav.navigateTo(AppRoute.AggregationSettings) },
                                onNavigateToMediaLibrary = { nav.navigateTo(AppRoute.MediaLibrarySettings) },
                                // 播放器子页当前仅桌面提供：页内两个分组（播放后端、播放缓存）
                                // 都只对桌面的 MediaMP 后端有意义，Android/TV 上会是一个空页。
                                // 待 MediaMP 全平台 mpv 内核接入后改为双端提供。
                                onNavigateToPlayerBackend = { nav.navigateTo(AppRoute.PlayerBackendSettings) }
                                    .takeIf { uiFormFactor == UiFormFactor.Desktop },
                                onNavigateToAbout = { nav.navigateTo(AppRoute.About) },
                                // 日志已弹出为独立窗口时不再开页面，改为把那个窗口提到前台（ADR-0049）。
                                // 用户「没有把日志窗口收回」时的期望是回到它，而不是在主窗口再开一个副本。
                                onNavigateToLogViewer = {
                                    if (logViewerDetached) {
                                        logViewerFocusRequest += 1
                                    } else {
                                        nav.navigateTo(AppRoute.LogViewer)
                                    }
                                },
                            )
                        }
                    }
                    entry<AppRoute.AppearanceSettings> {
                        val holder = nav.entryHolder(AppRoute.AppearanceSettings) { scope ->
                            AppearanceStateHolder(settingsRepository, scope, settingsWriteErrors)
                        }
                        // 预览态（拖动毛玻璃滑块）时连同顶栏（返回 + 标题）一起淡出，只留被拖拽的拖拽条，
                        // 露出整窗真实毛玻璃预览；退出预览缓动复原。与 AppearanceScreen 正文淡出同拍（220ms）。
                        val appearanceChromeAlpha by animateFloatAsState(
                            targetValue = if (frostedPreviewActive) 0f else 1f,
                            animationSpec = tween(durationMillis = 220),
                            label = "appearanceChromeAlpha",
                        )
                        // 预览态时系统返回（Android 返回手势 / 遥控返回）优先退出预览，而非退出页面。
                        // 位置固定注册；enabled 仅预览态为 true，非预览态交回默认返回处理。
                        // `!syncSheetOpen`：sheet 盖在本页之上时，一次返回应先关 sheet（顶层槽位），
                        // 而不是退出预览——深层槽位注册更晚，LIFO 下会压过顶层，故显式让位（同 `!sidebarSorting`）。
                        systemBackHandler(frostedPreviewActive && !syncSheetOpen) { frostedPreviewExitSignal += 1 }
                        PageBackAction(
                            backLabel = AppRoute.AppearanceSettings.backLabel(strings) ?: strings.back,
                            // 预览态点返回箭头先退出预览，否则正常导航返回。满足「可通过返回按钮退出预览」。
                            onBack = { if (frostedPreviewActive) frostedPreviewExitSignal += 1 else nav.goBack() },
                            layout = navigationLayout,
                            contentPadding = padding,
                            contentTopInset = windowContentTopPadding,
                            title = subPageTitleAppearance(),
                            chromeAlpha = appearanceChromeAlpha,
                        ) { backAwarePadding ->
                            Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
                                AppearanceRoute(
                                    holder = holder,
                                    systemAccentAvailable = systemAccentArgb != null,
                                    onFrostedPreviewActiveChange = { active -> frostedPreviewActive = active },
                                    exitPreviewSignal = frostedPreviewExitSignal,
                                )
                            }
                        }
                    }
                    entry<AppRoute.AggregationSettings> {
                        val holder = nav.entryHolder(AppRoute.AggregationSettings) { scope ->
                            AggregationSettingsStateHolder(settingsRepository, scope)
                        }
                        PageBackAction(
                            backLabel = AppRoute.AggregationSettings.backLabel(strings) ?: strings.back,
                            onBack = { nav.goBack() },
                            layout = navigationLayout,
                            contentPadding = padding,
                            contentTopInset = windowContentTopPadding,
                            title = subPageTitleAggregation(),
                        ) { backAwarePadding ->
                            Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
                                AggregationSettingsRoute(holder)
                            }
                        }
                    }
                    entry<AppRoute.MediaLibrarySettings> {
                        val holder = nav.entryHolder(AppRoute.MediaLibrarySettings) { scope ->
                            MediaLibrarySettingsStateHolder(settingsRepository, scope)
                        }
                        PageBackAction(
                            backLabel = AppRoute.MediaLibrarySettings.backLabel(strings) ?: strings.back,
                            onBack = { nav.goBack() },
                            layout = navigationLayout,
                            contentPadding = padding,
                            contentTopInset = windowContentTopPadding,
                            title = subPageTitleMediaLibrary(),
                        ) { backAwarePadding ->
                            Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
                                MediaLibrarySettingsRoute(holder)
                            }
                        }
                    }
                    entry<AppRoute.Diagnostics> {
                        PageBackAction(
                            backLabel = AppRoute.Diagnostics.backLabel(strings) ?: strings.back,
                            onBack = { nav.goBack() },
                            layout = navigationLayout,
                            contentPadding = padding,
                            contentTopInset = windowContentTopPadding,
                            title = subPageTitleDiagnostics(),
                        ) { backAwarePadding ->
                            Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
                                DiagnosticsRoute(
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
                    // 关于页：只读信息子页，从设置页进入。版本号来自构建期生成的 YanamixAppVersion，
                    // 平台 / 播放器后端 / 数据源复用本次装配已有的诊断配置，不新增数据来源。
                    entry<AppRoute.About> {
                        PageBackAction(
                            backLabel = AppRoute.About.backLabel(strings) ?: strings.back,
                            onBack = { nav.goBack() },
                            layout = navigationLayout,
                            contentPadding = padding,
                            contentTopInset = windowContentTopPadding,
                            title = subPageTitleAbout(),
                        ) { backAwarePadding ->
                            Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
                                AboutRoute(
                                    info = AboutInfo(
                                        appVersion = YanamixAppVersion,
                                        platformType = platformDiagnosticsConfig.platformType,
                                        playerBackend = dataDiagnosticsConfig.playerBackend,
                                        mediaDataSource = dataDiagnosticsConfig.mediaDataSource,
                                    ),
                                    onNavigateToLicenses = { nav.navigateTo(AppRoute.OpenSourceLicenses) },
                                )
                            }
                        }
                    }
                    // 开源许可页：关于页 Licenses 入口 push 进入的静态列表子页，点击条目跳项目主页。
                    entry<AppRoute.OpenSourceLicenses> {
                        PageBackAction(
                            backLabel = AppRoute.OpenSourceLicenses.backLabel(strings) ?: strings.back,
                            onBack = { nav.goBack() },
                            layout = navigationLayout,
                            contentPadding = padding,
                            contentTopInset = windowContentTopPadding,
                            title = subPageTitleOpenSourceLicenses(),
                        ) { backAwarePadding ->
                            Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
                                OpenSourceLicensesRoute()
                            }
                        }
                    }
                    entry<AppRoute.IconManagement> { route ->
                        val holder = nav.entryHolder(route) { scope ->
                            IconManagementStateHolder(iconPackRepo, route.mode, scope)
                        }
                        // 页级菜单（添加图标包 / 更新所有图标包）与返回、标题同一行，由顶栏尾部动作承载，
                        // 不再在正文顶部单独占一行。
                        val iconManagementState by holder.state.collectAsState()
                        PageBackAction(
                            backLabel = route.backLabel(strings) ?: strings.back,
                            onBack = { nav.goBack() },
                            layout = navigationLayout,
                            contentPadding = padding,
                            contentTopInset = windowContentTopPadding,
                            title = subPageTitleIconManagement(route.mode),
                            trailingAction = { buttonTint ->
                                IconManagementTopBarActions(
                                    state = iconManagementState,
                                    onImportPack = holder::importPack,
                                    onUpdateAll = holder::updateAll,
                                    tint = buttonTint,
                                )
                            },
                        ) { backAwarePadding ->
                            Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
                                IconManagementRoute(
                                    mode = route.mode,
                                    holder = holder,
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
                    // 播放器交互设置（try-mpv-overlay 引入）：作为可入栈子页登记，从设置页进入。
                    entry<AppRoute.PlayerInteractionSettings> {
                        PageBackAction(
                            backLabel = AppRoute.PlayerInteractionSettings.backLabel(strings) ?: strings.back,
                            onBack = { nav.goBack() },
                            layout = navigationLayout,
                            contentPadding = padding,
                            contentTopInset = windowContentTopPadding,
                            title = subPageTitlePlayerInteraction(),
                        ) { backAwarePadding ->
                            Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
                                PlayerInteractionSettingsRoute(
                                    repository = playerInteractionSettingsRepository,
                                    writeErrors = settingsWriteErrors,
                                )
                            }
                        }
                    }
                    // 播放器设置：后端选择（桌面独占分组）+ 播放缓存（双端）。可入栈子页，从设置页进入。
                    entry<AppRoute.PlayerBackendSettings> {
                        PageBackAction(
                            backLabel = AppRoute.PlayerBackendSettings.backLabel(strings) ?: strings.back,
                            onBack = { nav.goBack() },
                            layout = navigationLayout,
                            contentPadding = padding,
                            contentTopInset = windowContentTopPadding,
                            title = subPageTitlePlayerBackend(),
                        ) { backAwarePadding ->
                            Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
                                PlayerSettingsRoute(
                                    // 后端分组仅桌面：Android/TV 后端固定，传 null 则整组不渲染。
                                    backendRepository = playerBackendSettingsRepository
                                        .takeIf { uiFormFactor == UiFormFactor.Desktop },
                                    // 播放缓存分组同理按「有无后端消费它」渲染：当前只有 MediaMP
                                    // 后端消费这套设置（ADR-0048 v2.0），而 MediaMP 仅装配在桌面；
                                    // Android/TV 走自构建 mpv 后端、沿用其内置缓存行为，此时渲染
                                    // 该分组等于给用户一组改了不生效的开关。待 MediaMP 提供全平台
                                    // mpv 内核、两端统一后端后，此处传非 null 即全端显示。
                                    cacheRepository = playerCacheSettingsRepository
                                        .takeIf { uiFormFactor == UiFormFactor.Desktop },
                                    cacheOptions = playerCacheOptions,
                                    writeErrors = settingsWriteErrors,
                                    engineSettingsRepository = playerEngineSettingsRepository
                                        .takeIf { uiFormFactor == UiFormFactor.Desktop },
                                    showVideoEnhancement = uiFormFactor == UiFormFactor.Desktop,
                                    onMpvOptionsClick = { nav.navigateTo(AppRoute.MpvOptionsSettings) },
                                )
                            }
                        }
                    }
                    entry<AppRoute.MpvOptionsSettings> {
                        var engineState by remember { mutableStateOf(PlayerEngineSettings()) }
                        LaunchedEffect(Unit) { engineState = playerEngineSettingsRepository.getSettings() }
                        var draft by remember { mutableStateOf("") }
                        var baseline by remember { mutableStateOf("") }
                        LaunchedEffect(engineState) {
                            val text = engineState.mpvOptionsText
                            if (baseline.isEmpty() && text.isNotEmpty()) {
                                baseline = text
                                draft = text
                            }
                        }
                        var showDiscardDialog by remember { mutableStateOf(false) }
                        val dirty = draft != baseline
                        fun requestBack() {
                            if (dirty) showDiscardDialog = true else nav.goBack()
                        }
                        PageBackAction(
                            backLabel = strings.backToSettings,
                            onBack = ::requestBack,
                            layout = navigationLayout,
                            contentPadding = padding,
                            contentTopInset = windowContentTopPadding,
                            title = localizedAppText("自定义 mpv 参数", "Custom mpv options"),
                            trailingAction = { tint ->
                                Button(
                                    onClick = {
                                        // 写入失败时留在本页（草稿仍在）并经 Snackbar 提示，成功才返回。
                                        appScope.launchSettingsWrite(settingsWriteErrors, "AppShell", "saveMpvOptions") {
                                            playerEngineSettingsRepository.setSettings(engineState.copy(mpvOptionsText = draft))
                                            nav.goBack()
                                        }
                                    },
                                    enabled = dirty,
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                        disabledContainerColor = Color.Gray,
                                        disabledContentColor = Color.DarkGray,
                                    ),
                                ) {
                                    androidx.compose.material3.Icon(Icons.Filled.Save, contentDescription = localizedAppText("保存", "Save"))
                                    Spacer(Modifier.width(6.dp))
                                    Text(localizedAppText("保存", "Save"))
                                }
                            },
                        ) { backAwarePadding ->
                            Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
                                MpvOptionsEditorScreen(
                                    text = draft,
                                    onTextChanged = { draft = it },
                                )
                            }
                        }
                        if (showDiscardDialog) {
                            YanamixDialog(
                                onDismissRequest = { showDiscardDialog = false },
                                title = localizedAppText("放弃未保存的修改？", "Discard unsaved changes?"),
                                confirmButton = {
                                    YanamixDialogActions(
                                        primaryText = localizedAppText("放弃", "Discard"),
                                        onPrimaryClick = { showDiscardDialog = false; nav.goBack() },
                                        dismissText = localizedAppText("继续编辑", "Keep editing"),
                                        onDismissClick = { showDiscardDialog = false },
                                    )
                                },
                            ) {
                                Text(localizedAppText(
                                    "编辑器按纯文本保存，不校验参数格式；参数是否存在、值是否有效以及是否能在当前阶段设置，由播放器 backend 调用 mpv 时决定。",
                                    "The editor saves plain text without validating it. Whether an option exists, its value is valid, or it can be set at the current stage is decided when the backend calls mpv.",
                                ))
                            }
                        }
                    }
                    // 弹幕设置（ADR-0039）：从主设置页剥离为独立可入栈子页，从设置页进入。
                    entry<AppRoute.DanmakuSettings> {
                        val holder = nav.entryHolder(AppRoute.DanmakuSettings) { scope ->
                            DanmakuSettingsStateHolder(
                                danmakuSettingsRepository = danmakuSettingsRepository,
                                danmakuFontStore = danmakuFontStore,
                                tokenStore = tokenStore,
                                scope = scope,
                                writeErrors = settingsWriteErrors,
                            )
                        }
                        PageBackAction(
                            backLabel = AppRoute.DanmakuSettings.backLabel(strings) ?: strings.back,
                            onBack = { nav.goBack() },
                            layout = navigationLayout,
                            contentPadding = padding,
                            contentTopInset = windowContentTopPadding,
                            title = subPageTitleDanmaku(),
                        ) { backAwarePadding ->
                            Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
                                DanmakuSettingsRoute(holder = holder)
                            }
                        }
                    }
                    // 日志查看器：从主设置页进入,查看应用日志历史记录，以及 mpv 后端日志（若该端有）。
                    entry<AppRoute.LogViewer> {
                        // 两个数据源的 Holder 共用同一条目作用域：entryHolder 按路由键唯一，且两者本就同
                        // 生命周期（随本页出栈一并释放），没有理由拆成两个条目。
                        val holders = nav.entryHolder(AppRoute.LogViewer) { scope ->
                            logStorage?.let { storage ->
                                LogViewerHolders(
                                    app = LogViewerStateHolder(
                                        logStorage = storage,
                                        scope = scope,
                                    ),
                                    // mpvLogStore 为 null（Android / TV，或宿主未接入采集）时为 null，页面
                                    // 退化为纯应用日志视图、不显示源切换器——即"不支持 mpv 的端不受影响"。
                                    mpv = mpvLogStore?.let { store ->
                                        MpvLogViewerStateHolder(store = store, scope = scope)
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
                            backLabel = "返回设置",
                            onBack = { nav.goBack() },
                            layout = navigationLayout,
                            contentPadding = padding,
                            contentTopInset = windowContentTopPadding,
                            title = "日志查看器",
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
                                        }
                                    },
                                    onClearLogs = {
                                        scope.launch {
                                            if (mpvSelected) mpvHolder?.clearLogs() else holder.clearLogs()
                                        }
                                    },
                                    onDetachToWindow = onDetachToWindow,
                                    onRevealLogDirectory = if (canRevealDirectory) {
                                        val platformServices = koinInject<PlatformServices>()
                                        val action: () -> Unit = {
                                            revealDirectory(platformServices.fileSystem.directories.logs)
                                        }
                                        action
                                    } else {
                                        null
                                    },
                                    // mpv 的等级筛选是页内 chip（与模块筛选同形态），顶栏不再重复给一个下拉。
                                    showLevelFilter = !mpvSelected,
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
                                )
                            }
                        }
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
                                    val delegate: NavEntry<AppRoute> = appEntryProvider(key)
                                    val pageScope = key::class.simpleName ?: ImageLogScope.UnknownPage
                                    // NavEntry 的「包装」构造器（entry, content）专为此设计：沿用原 entry 的
                                    // key / contentKey / metadata（NavDisplay 依赖它们做动画与状态保存），
                                    // 只替换内容。显式标注类型参数以消除与 4 参构造器的重载歧义。
                                    //
                                    // 不用 NavDisplay 的 entryDecorators：那需要连默认装饰器列表一并复现
                                    // （含 rememberSaveableStateHolderNavEntryDecorator 等状态保存装饰器），
                                    // 漏一个就静默丢掉既有行为；包装 entry 只加一层 Provider，风险最小。
                                    NavEntry<AppRoute>(delegate) {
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
            themeMode,
            systemInDark,
            globalSeed,
            amoledBlack,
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

private const val ServerIconPresentationBackgroundKey = "serverManagement.iconPresentation.background"
private const val ServerDisplayModeKey = "serverManagement.displayMode"
private const val SideNavigationExpandedKey = "navigation.sideNavigation.expanded"
// 临时：开屏最短展示 1s，避免本地设置/服务器判定过快导致 Splash 几乎不可见。非协议硬限制，后续可调。
private const val SplashMinDisplayMs = 1_000L
private const val ServerUsernameVisibilityKey = "serverManagement.usernameVisibleServerIds"
private const val ServerLastPlayedVisibilityKey = "serverManagement.lastPlayedVisibleServerIds"
private const val ServerVisibilityEncodingVersion = "v1"

internal fun encodeUsernameVisibleServerIds(serverIds: Set<ServerId>): String =
    encodeServerVisibilityIds(serverIds)

internal fun decodeUsernameVisibleServerIds(encoded: String?): Set<ServerId> =
    decodeServerVisibilityIds(encoded, settingName = "username")

internal fun encodeLastPlayedVisibleServerIds(serverIds: Set<ServerId>): String =
    encodeServerVisibilityIds(serverIds)

internal fun decodeLastPlayedVisibleServerIds(encoded: String?): Set<ServerId> =
    decodeServerVisibilityIds(encoded, settingName = "last-played")

private fun encodeServerVisibilityIds(serverIds: Set<ServerId>): String = buildString {
    append(ServerVisibilityEncodingVersion)
    serverIds.map { it.value }.sorted().forEach { value ->
        append('|')
        append(value.length)
        append(':')
        append(value)
    }
}

private fun decodeServerVisibilityIds(encoded: String?, settingName: String): Set<ServerId> {
    if (encoded == null) return emptySet()
    if (!encoded.startsWith(ServerVisibilityEncodingVersion)) {
        corruptedServerVisibilitySetting(settingName, "unsupported encoding version")
    }
    var cursor = ServerVisibilityEncodingVersion.length
    val decoded = linkedSetOf<ServerId>()
    while (cursor < encoded.length) {
        if (encoded[cursor] != '|') corruptedServerVisibilitySetting(settingName, "missing entry separator")
        val lengthStart = cursor + 1
        val colon = encoded.indexOf(':', startIndex = lengthStart)
        if (colon < 0 || colon == lengthStart) corruptedServerVisibilitySetting(settingName, "missing entry length")
        val lengthText = encoded.substring(lengthStart, colon)
        if (lengthText.any { !it.isDigit() }) corruptedServerVisibilitySetting(settingName, "invalid entry length")
        val valueLength = lengthText.toIntOrNull()
            ?: corruptedServerVisibilitySetting(settingName, "entry length is out of range")
        val valueStart = colon + 1
        if (valueLength > encoded.length - valueStart) {
            corruptedServerVisibilitySetting(settingName, "entry content is truncated")
        }
        val valueEnd = valueStart + valueLength
        val serverId = ServerId(encoded.substring(valueStart, valueEnd))
        if (!decoded.add(serverId)) corruptedServerVisibilitySetting(settingName, "duplicate server id")
        cursor = valueEnd
    }
    return decoded
}

private fun corruptedServerVisibilitySetting(settingName: String, reason: String): Nothing =
    throw IllegalArgumentException("Corrupted server-management $settingName visibility setting: $reason")

private fun Boolean?.toServerIconPresentation(): ServerIconPresentation =
    if (this == true) ServerIconPresentation.Background else ServerIconPresentation.Leading

private fun String?.toServerDisplayMode(): ServerDisplayMode =
    when (this?.lowercase()) {
        "grid" -> ServerDisplayMode.Grid
        "list" -> ServerDisplayMode.List
        else -> ServerDisplayMode.List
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

private data class ActiveServerContentTarget<T : Any>(
    val server: ServerProfile?,
    val holder: T?,
)

@Composable
private fun <T : Any> ActiveServerContent(
    target: ActiveServerContentTarget<T>,
    strings: AppShellStrings,
    missingMessage: String,
    contentPadding: PaddingValues,
    label: String,
    onOpenServerManagement: () -> Unit,
    onRelogin: (ServerId) -> Unit,
    content: @Composable (ServerProfile, T) -> Unit,
) {
    AnimatedContent(
        targetState = target,
        transitionSpec = { fadeIn(tween()) togetherWith fadeOut(tween()) },
        label = label,
    ) { current ->
        val server = current.server
        when {
            server == null -> Box(Modifier.fillMaxSize().padding(contentPadding)) {
                MissingServerContent(
                    message = missingMessage,
                    onOpenServerManagement = onOpenServerManagement,
                )
            }
            !server.loggedIn -> Box(Modifier.fillMaxSize().padding(contentPadding)) {
                ServerReloginContent(
                    serverName = server.name,
                    strings = strings,
                    onRelogin = { onRelogin(server.id) },
                )
            }
            current.holder != null -> content(server, current.holder)
            else -> Box(Modifier.fillMaxSize().padding(contentPadding)) {
                MissingServerContent(
                    message = missingMessage,
                    onOpenServerManagement = onOpenServerManagement,
                )
            }
        }
    }
}

@Composable
private fun ServerBoundContent(
    loggedIn: Boolean,
    serverId: ServerId,
    serverName: String,
    strings: AppShellStrings,
    contentPadding: PaddingValues,
    label: String,
    onRelogin: (ServerId) -> Unit,
    content: @Composable () -> Unit,
) {
    AnimatedContent(
        targetState = loggedIn,
        transitionSpec = { fadeIn(tween()) togetherWith fadeOut(tween()) },
        label = label,
    ) { sessionAvailable ->
        if (sessionAvailable) {
            content()
        } else {
            Box(Modifier.fillMaxSize().padding(contentPadding)) {
                ServerReloginContent(
                    serverName = serverName,
                    strings = strings,
                    onRelogin = { onRelogin(serverId) },
                )
            }
        }
    }
}

@Composable
private fun MissingServerContent(
    message: String,
    onOpenServerManagement: () -> Unit,
    actionLabel: String = "打开服务器管理",
) {
    EmptyState(
        message = message,
        actionLabel = actionLabel,
        onAction = onOpenServerManagement,
    )
}

@Composable
private fun ServerReloginContent(
    serverName: String,
    strings: AppShellStrings,
    onRelogin: () -> Unit,
) {
    MissingServerContent(
        message = strings.serverRequiresLogin(serverName),
        actionLabel = strings.relogin,
        onOpenServerManagement = onRelogin,
    )
}

@Composable
private fun SplashContent() {
    // 开屏动画：覆盖侧边栏偏好与起始路由判定的加载窗口；切出后由 AnimatedContent 淡出，不再回到 Splash。
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        visible = true
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(animationSpec = tween(durationMillis = 420)) +
                scaleIn(
                    initialScale = 0.92f,
                    animationSpec = tween(durationMillis = 420),
                ),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "Yanamix",
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = splashStartingLabel(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        }
    }
}

private fun splashStartingLabel(): String =
    when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> "正在启动…"
        else -> "Starting…"
    }

internal object NavId {
    const val ServerManagement = "server-management"
    const val Library = "library"
    const val Favorites = "favorites"
    const val Search = "search"
    const val Settings = "settings"
    const val Cache = "cache"
    // 聚合历史顶层入口 id（ADR-0042 §6）：仅聚合模式开启时出现于导航项列表。
    const val AggregateHistory = "aggregate-history"
    // 同步中心入口 id（ADR-0072 决策 G）：Bottom 区的**动作**项，点击开 side sheet，不是目的地。
    const val Sync = "sync"
}

// 侧边栏 / 底部栏高亮由**活动标签**驱动（ADR-0032：activeTab 是高亮的单一事实源），而非 currentRoute。
// 这样标签栈内的子页（如媒体库栈里的 LibraryBrowse / MediaList / Details）统一高亮所属标签；搜索结果跨标签
// 进入媒体库栈（navigateToInTab）后 activeTab==Library，媒体库随之高亮。activeTab==null 为 Splash 前置态，
// 各项均不高亮。
// aggregationEnabled 为 true 时追加聚合历史顶层入口（ADR-0042 §6）：位于收藏之下、设置之上；关闭时不出现。
internal fun appNavigationItems(
    activeTab: NavTab?,
    aggregationEnabled: Boolean,
    syncSnapshot: SyncQueueSnapshot?,
): List<YanamixNavigationItem> = appNavigationItemsWithSyncBadge(
    activeTab = activeTab,
    aggregationEnabled = aggregationEnabled,
    syncBadge = syncNavigationBadge(syncSnapshot),
)

/**
 * [appNavigationItems] 的**投影输入**版本：直接吞下已折好的角标，其余（项集合、顺序、placement、
 * 文案、compact 子集归属）与快照版逐字相同——两函数共用同一段 `listOfNotNull`，不复制两份列表实现。
 *
 * 壳层现在走这一条：`AppShell` 只读 [SyncQueueShellUiState]（见 `SyncQueueShellUiState.kt`），
 * 不再为了一个角标订阅整份队列快照。快照版保留给「手上已有快照」的调用方与既有纯函数测试。
 */
internal fun appNavigationItemsWithSyncBadge(
    activeTab: NavTab?,
    aggregationEnabled: Boolean,
    syncBadge: YanamixNavigationBadge?,
): List<YanamixNavigationItem> = listOfNotNull(
    // 聚合模式开启时，搜索入口更名为“聚合搜索”（ADR-0042 聚合搜索 surface）。新增文案经 appShellStrings 走 i18n 分支。
    YanamixNavigationItem(
        id = NavId.Search,
        label = if (aggregationEnabled) appShellStrings().aggregateSearch else "搜索",
        icon = Icons.Filled.Search,
        selected = activeTab == NavTab.Search,
        placement = YanamixNavigationPlacement.Top,
    ),
    YanamixNavigationItem(
        id = NavId.ServerManagement,
        label = "服务器",
        icon = Icons.Filled.Dns,
        selected = activeTab == NavTab.ServerManagement,
    ),
    YanamixNavigationItem(
        id = NavId.Library,
        label = "媒体库",
        icon = Icons.Filled.VideoLibrary,
        selected = activeTab == NavTab.Library,
    ),
    // 收藏为主区第 6 个顶层入口，位于媒体库之下（ADR-0037）。新增文案经 appShellStrings 走 i18n 分支。
    // 聚合模式开启时，收藏入口更名为“聚合收藏”（ADR-0042 聚合收藏 surface）。
    YanamixNavigationItem(
        id = NavId.Favorites,
        label = if (aggregationEnabled) appShellStrings().aggregateFavorites else appShellStrings().favorites,
        icon = Icons.Filled.Favorite,
        selected = activeTab == NavTab.Favorites,
    ),
    // 聚合历史：条件顶层入口（ADR-0042 §6），仅聚合模式开启时出现。文案经 appShellStrings 走 i18n 分支。
    if (aggregationEnabled) {
        YanamixNavigationItem(
            id = NavId.AggregateHistory,
            label = appShellStrings().aggregateHistory,
            icon = Icons.Filled.History,
            selected = activeTab == NavTab.AggregateHistory,
        )
    } else {
        null
    },
    // 同步中心（ADR-0072 决策 G）：Bottom 区的**动作**项，置于「设置」之前。它不是目的地——
    // `navRouteFor` 对它返回 null（与缓存项同形），点击只把 `syncSheetOpen` 置真：不切 tab、不动任何标签栈，
    // 故它不进导航地图的目的地表。角标按队列聚合档位（Blocked > Failed > Backlog，决策 D）。
    YanamixNavigationItem(
        id = NavId.Sync,
        label = appShellStrings().sync,
        icon = Icons.Filled.Sync,
        // 它不参与标签高亮推导（不是目的地，没有对应 NavTab）——恒 false，与缓存项同处理。
        selected = false,
        placement = YanamixNavigationPlacement.Bottom,
        badge = syncBadge,
    ),
    YanamixNavigationItem(
        id = NavId.Settings,
        label = "设置",
        icon = Icons.Filled.Settings,
        selected = activeTab == NavTab.Settings,
        placement = YanamixNavigationPlacement.Bottom,
    ),
)

internal fun navRouteFor(id: String): AppRoute? = when (id) {
    NavId.ServerManagement -> AppRoute.ServerManagement
    NavId.Library -> AppRoute.Library
    NavId.Favorites -> AppRoute.Favorites
    NavId.AggregateHistory -> AppRoute.AggregateHistory
    NavId.Search -> AppRoute.Search
    NavId.Settings -> AppRoute.Settings
    // 两个「不是目的地」的项：缓存是预留 slot（route 未接入）、同步中心是壳层覆盖层的动作项
    //（ADR-0072 决策 E/G）。常量与这个 null 分支都**保留**——前者备接入，后者备回滚，届时只改渲染层。
    NavId.Cache, NavId.Sync -> null
    else -> null
}

/**
 * 竖屏底部栏的高频子集。同步中心**不**进这个子集（ADR-0072 决策 G 第 4 条）：底部栏席位有限
 * （Material ≤5），同步是低频查看动作而非高频切换入口，竖屏经 Drawer 两跳可达即可。
 *
 * 缓存占位自 .4 起**不在导航面任何位置**（决策 H），故这里也不再列它。
 *
 * 抽成独立函数是为了让「底部栏里到底有哪些项」可被单测直接断言（此前是内联在组合体里的一段 filter，
 * 只能靠读代码判断）。
 */
internal fun compactNavigationItems(items: List<YanamixNavigationItem>): List<YanamixNavigationItem> =
    items.filter { item ->
        item.id == NavId.ServerManagement ||
            item.id == NavId.Library
    }

/**
 * 队列快照 → 导航项角标（ADR-0072 决策 D 的判据 + v1.2 写死的档位映射）。
 *
 * 逐档显式映射，**不**拿两套枚举的 ordinal 做算术：`SyncAttention` 与
 * `YanamixNavigationBadgeSeverity` 的成员各自演进，任一侧插入新档位都会让算术映射静默错档。
 *
 * `SyncAttention.None` 与「快照还没到」（null）都给 null：正常排队 / 在飞不该亮灯（决策 D 的 ④ 态），
 * 而「还没读到」也不该先亮一个假角标。
 */
internal fun syncNavigationBadge(snapshot: SyncQueueSnapshot?): YanamixNavigationBadge? = when (snapshot?.attention) {
    null, SyncAttention.None -> null
    SyncAttention.Backlog -> YanamixNavigationBadge(
        severity = YanamixNavigationBadgeSeverity.Notice,
        count = snapshot.attentionCount,
    )

    SyncAttention.Failed -> YanamixNavigationBadge(
        severity = YanamixNavigationBadgeSeverity.Failure,
        count = snapshot.attentionCount,
    )

    SyncAttention.Blocked -> YanamixNavigationBadge(
        severity = YanamixNavigationBadgeSeverity.Critical,
        count = snapshot.attentionCount,
    )
}

/**
 * 「新出现的失败行」＝ 当前失败 id 集合与已提示集合的差集（ADR-0072 决策 F：去重按 id 集合、**零时间窗**）。
 *
 * 纯函数：反复重组时同一集合得空集，故不会重复弹；行被丢弃 / 重试成功后集合变小也不重弹
 * （差集朝「新增」一个方向）。
 */
internal fun newlyFailed(announced: Set<Long>, current: Set<Long>): Set<Long> = current - announced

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

/** 设置/子页 chrome 标题（与返回同行）；文案与各 Screen 原 headline 对齐。 */
private fun subPageTitleAppearance(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "外观"
    else -> "Appearance"
}

private fun subPageTitleAggregation(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "聚合与优选"
    else -> "Aggregation & preference"
}

private fun subPageTitleMediaLibrary(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "媒体库"
    else -> "Media library"
}

private fun subPageTitleDiagnostics(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "诊断信息"
    else -> "Diagnostics"
}

private fun subPageTitlePlayerInteraction(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "交互与界面选项"
    else -> "Interaction & interface"
}

private fun subPageTitlePlayerBackend(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "播放器"
    else -> "Player"
}

private fun subPageTitleDanmaku(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "弹幕"
    else -> "Danmaku"
}

private fun subPageTitleAbout(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "关于"
    else -> "About"
}

private fun subPageTitleOpenSourceLicenses(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "开源许可"
    else -> "Open source licenses"
}

private fun backLabelToAbout(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "返回关于"
    else -> "Back to About"
}

private fun subPageTitleIconManagement(mode: IconManagementMode): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> when (mode) {
        IconManagementMode.ManageOnly -> "图标管理"
        is IconManagementMode.PickForServer -> "选择服务器图标"
    }
    else -> when (mode) {
        IconManagementMode.ManageOnly -> "Icon Management"
        is IconManagementMode.PickForServer -> "Choose Server Icon"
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
    is AppRoute.AggregationSettings -> strings.backToSettings
    is AppRoute.MediaLibrarySettings -> strings.backToSettings
    is AppRoute.PlayerInteractionSettings -> strings.backToSettings
    is AppRoute.PlayerBackendSettings -> strings.backToSettings
    is AppRoute.MpvOptionsSettings -> strings.backToSettings
    is AppRoute.DanmakuSettings -> strings.backToSettings
    is AppRoute.LogViewer -> strings.backToSettings
    is AppRoute.About -> strings.backToSettings
    // 开源许可页从关于页进入,返回语义为「返回关于」。
    is AppRoute.OpenSourceLicenses -> backLabelToAbout()
    AppRoute.Splash,
    AppRoute.ServerManagement,
    AppRoute.Library,
    AppRoute.Favorites,
    AppRoute.AggregateHistory,
    AppRoute.Search,
    AppRoute.Settings,
    -> null
}

private fun appShellStrings(): AppShellStrings = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> AppShellStrings(
        back = "返回",
        backToLibrary = "返回媒体库",
        missingServerForLibrary = "请先添加并选择服务器后再浏览媒体库。",
        missingServerForSearch = "请先添加并选择服务器后再搜索媒体。",
        favorites = "收藏",
        aggregateFavorites = "聚合收藏",
        aggregateSearch = "聚合搜索",
        missingServerForFavorites = "请先添加并选择服务器后再查看收藏。",
        backToSettings = "返回设置",
        aggregateHistory = "聚合历史",
        aggregationDisabled = "聚合模式未开启。请在设置中开启聚合模式后再查看聚合历史。",
        sidebarRemoveFailedPrefix = "无法从侧边栏移除服务器：",
        sidebarReorderFailedPrefix = "无法保存侧边栏服务器顺序：",
        settingsSaveFailed = "设置保存失败",
        serverRequiresLoginTemplate = "服务器“%s”已退出登录，请重新登录后继续。",
        relogin = "重新登录",
        syncFailedSummaryTemplate = "有 %d 条同步失败记录",
        syncBlockedServerTemplate = "服务器“%s”因登录失效已暂停同步",
        sync = "同步",
        view = "查看",
        syncSheetClose = "关闭同步",
        syncFailedTemplate = "%d 项更改同步失败",
    )
    else -> AppShellStrings(
        back = "Back",
        backToLibrary = "Back to library",
        missingServerForLibrary = "Add and select a server before browsing libraries.",
        missingServerForSearch = "Add and select a server before searching media.",
        favorites = "Favorites",
        aggregateFavorites = "Aggregate favorites",
        aggregateSearch = "Aggregate search",
        missingServerForFavorites = "Add and select a server before viewing favorites.",
        backToSettings = "Back to settings",
        aggregateHistory = "Aggregate history",
        aggregationDisabled = "Aggregation mode is off. Enable it in Settings to view aggregate history.",
        sidebarRemoveFailedPrefix = "Could not remove the server from the sidebar: ",
        sidebarReorderFailedPrefix = "Could not save the sidebar server order: ",
        settingsSaveFailed = "Failed to save settings",
        serverRequiresLoginTemplate = "Server “%s” is signed out. Sign in again to continue.",
        relogin = "Sign in again",
        syncFailedSummaryTemplate = "%d sync failures",
        syncBlockedServerTemplate = "Server “%s” is paused because its login expired",
        sync = "Sync",
        view = "View",
        syncSheetClose = "Close sync",
        syncFailedTemplate = "%d changes failed to sync",
    )
}

private fun DomainError.toDisplayMessage(): String = when (this) {
    is DomainError.ExternalFailure ->
        cause?.takeIf { it.isNotBlank() }?.let { "$message $it" } ?: message
    else -> message
}

private data class AppShellStrings(
    val back: String,
    val backToLibrary: String,
    val missingServerForLibrary: String,
    val missingServerForSearch: String,
    val favorites: String,
    val missingServerForFavorites: String,
    val backToSettings: String,
    val aggregateHistory: String,
    val aggregateFavorites: String,
    val aggregateSearch: String,
    val aggregationDisabled: String,
    val sidebarRemoveFailedPrefix: String,
    val sidebarReorderFailedPrefix: String,
    /** 与设置页（聚合 / 媒体库设置）既有的保存失败文案相同。 */
    val settingsSaveFailed: String,
    val serverRequiresLoginTemplate: String,
    val relogin: String,
    val syncFailedSummaryTemplate: String,
    val syncBlockedServerTemplate: String,
    /** 同步中心导航项标签（ADR-0072 决策 G）。 */
    val sync: String,
    /** Snackbar 动作标签「查看」：把用户带到同步中心（决策 F）。 */
    val view: String,
    /** side sheet 遮罩的无障碍描述（决策 E：foundation 的 scrimContentDescription 无默认值）。 */
    val syncSheetClose: String,
    val syncFailedTemplate: String,
) {
    fun sidebarRemoveFailed(detail: String): String = sidebarRemoveFailedPrefix + detail

    fun sidebarReorderFailed(detail: String): String = sidebarReorderFailedPrefix + detail

    /** 与 AggregationSettingsScreen 的「$saveFailed: $error」同一格式。 */
    fun settingsSaveFailed(detail: String): String = "$settingsSaveFailed: $detail"

    fun serverRequiresLogin(serverName: String): String = serverRequiresLoginTemplate.replace("%s", serverName)

    fun syncFailedSummary(count: Int): String = syncFailedSummaryTemplate.replace("%d", count.toString())

    fun syncBlockedServer(serverName: String): String = syncBlockedServerTemplate.replace("%s", serverName)

    /** 新出现的失败行一次性提示（ADR-0072 决策 F）。 */
    fun syncFailed(count: Int): String = syncFailedTemplate.replace("%d", count.toString())
}
