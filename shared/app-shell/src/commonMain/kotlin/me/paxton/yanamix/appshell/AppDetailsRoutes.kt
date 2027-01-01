package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.navigation.LocalAppNavigationEntry
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.data.playback.CachedPlaybackTracksSource
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.media.MediaListFilter
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.feature.details.DetailsRoute
import me.paxton.yanamix.feature.details.DetailsStateHolder
import me.paxton.yanamix.feature.details.DetailsUiState
import me.paxton.yanamix.data.aggregation.EvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.FindSameMediaAcrossServersUseCase
import me.paxton.yanamix.feature.persondetails.PersonDetailsRoute
import me.paxton.yanamix.feature.persondetails.PersonDetailsStateHolder
import me.paxton.yanamix.feature.persondetails.PersonDetailsUiState
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalInputMode
import me.paxton.yanamix.ui.adaptive.OrientationUi
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.foundation.component.PageBackAction
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshButton
import me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry
import androidx.compose.runtime.MutableState

internal class DetailsRouteSession(
    val activeServerState: State<ServerProfile?>,
    val loggedOutServersState: MutableState<Map<ServerId, String>>,
    val blockedSyncServers: Set<String>,
    val aggregationEnabled: Boolean,
    val requestServerLogin: (ServerId) -> Unit,
    val isServerLoggedIn: (ServerId) -> Boolean,
    val showBlockedServerPrompt: (ServerId) -> Unit,
    val runBlockedAction: (ServerId, () -> Unit) -> Unit,
)

internal class DetailsRoutePresentation(
    val padding: PaddingValues,
    val strings: AppShellStrings,
    val detailDynamicThemeEnabled: Boolean,
    val frostedPageBackgroundEnabled: Boolean,
    val onSceneSeedChange: (Color?) -> Unit,
    val onPageBackdropChange: (String?) -> Unit,
    val navigationLayout: YanamixNavigationLayout,
    val windowContentTopPadding: Dp,
    val orientationUi: OrientationUi,
    val onPortraitPlayerNavigationRequested: () -> Unit,
    val pageTransitions: PageTransitionRegistry,
)

internal class DetailsRouteDependencies(
    val mediaRepo: MediaRepository,
    val playbackUseCase: PlaybackUseCase,
    val resolvePlaybackTargetUseCase: ResolvePlaybackTargetUseCase,
    val trackSelectionRepository: TrackSelectionRepository,
    val mediaUserDataUseCase: MediaUserDataUseCase,
    val dataChangeBus: DataChangeBus,
    val cachedMediaSummarySource: CachedMediaSummarySource,
    val cachedPlaybackTracksSource: CachedPlaybackTracksSource,
    val findSameMediaAcrossServersUseCase: FindSameMediaAcrossServersUseCase,
    val evaluateCrossServerEpisodeCopiesUseCase: EvaluateCrossServerEpisodeCopiesUseCase,
    val serverRepo: ServerRepository,
    val settingsRepository: SettingsRepository,
    val pendingOperationStore: PendingOperationStore?,
)

@Composable
internal fun DetailsEntryContent(
    route: AppRoute.Details,
    nav: AppNavigationState,
    session: DetailsRouteSession,
    presentation: DetailsRoutePresentation,
    dependencies: DetailsRouteDependencies,
) {
    val activeServer by session.activeServerState
    val loggedOutServers by session.loggedOutServersState
    val serverId = route.mediaRef.serverId
    val serverName = activeServer?.takeIf { it.id == serverId }?.name
        ?: loggedOutServers[serverId]
        ?: serverId.value
    ServerBoundContent(
        loggedIn = session.isServerLoggedIn(serverId),
        serverId = serverId,
        serverName = serverName,
        strings = presentation.strings,
        contentPadding = presentation.padding,
        label = "detailsServerSession",
        onRelogin = session.requestServerLogin,
    ) {
        // Holder 只在所属服务器可用时创建。退出登录后条目和既有 Holder 仍由 Nav3 保留，
        // 但不会为首次进入的已退出服务器发起媒体请求（ADR-0044 v2.0）。
        val entry = LocalAppNavigationEntry.current
        val holder = nav.entryHolder(entry) { scope ->
            DetailsStateHolder(
                mediaRepo = dependencies.mediaRepo,
                playbackUseCase = dependencies.playbackUseCase,
                resolvePlaybackTargetUseCase = dependencies.resolvePlaybackTargetUseCase,
                trackSelectionRepository = dependencies.trackSelectionRepository,
                mediaUserDataUseCase = dependencies.mediaUserDataUseCase,
                dataChangeBus = dependencies.dataChangeBus,
                ref = route.mediaRef,
                requestedPlaybackTargetRef = route.playbackTargetRef,
                scope = scope,
                // 首屏 cache-first（ADR-0053）：命中本地条目摘要就先画出来，
                // 随后 details() 的服务器真值原子替换；未命中照旧从 Loading 开始。
                cachedMediaSummarySource = dependencies.cachedMediaSummarySource,
                // 选轨胶囊 / 媒体信息栏的 cache-first（ADR-0057）：命中本地缓存的
                // 文件固有信息就先画标签（只可看不可选），真协商到达后原子替换。
                cachedPlaybackTracksSource = dependencies.cachedPlaybackTracksSource,
                // 聚合模式（ADR-0042 surface 4）：开关开启时注入判同用例与服务器清单，
                // 详情页渲染「其他服务器上的同一部」卡片块；关闭时 crossServer 恒为 Hidden。
                // holder 随条目存活，同时订阅下方 aggregationEnabledState：从设置页切换后
                // 返回既有详情条目也会即时隐藏/恢复跨服区，不需销毁详情状态。
                aggregationEnabled = session.aggregationEnabled,
                findSameMediaAcrossServersUseCase = dependencies.findSameMediaAcrossServersUseCase,
                evaluateCrossServerEpisodeCopiesUseCase = dependencies.evaluateCrossServerEpisodeCopiesUseCase,
                serverRepository = dependencies.serverRepo,
                recommendationPreferences = dependencies.settingsRepository.crossServerRecommendationPreferences,
                aggregationEnabledState = dependencies.settingsRepository.aggregationEnabled,
                pendingOperationStore = dependencies.pendingOperationStore,
            )
        }
        // 可见性边界重读派发（ADR-0041 §4）：详情 Holder 随条目存活，被其它页面（播放器 /
        // 演职人员 / 另一详情）覆盖后返回栈顶时，由可见条目身份触发 onVisible()。
        // onVisible 内部仅当被外部数据变更标脏才重读，否则无副作用；当次自身写操作只置脏不重读，
        // 保住乐观状态（详情页在栈顶发起写时条目身份不变，不触发本效果）。
        val visibleEntry by nav.currentEntry.collectAsState()
        LaunchedEffect(visibleEntry) {
            if (visibleEntry === entry) holder.onVisible()
        }
        // 详情页无 chrome 标题;刷新与返回同行（指针/遥控）。触控端下拉刷新,不叠刷新图标。
        val detailsInputMode = LocalInputMode.current
        val detailsState by holder.state.collectAsState()
        var detailsUseLightButtons by remember { mutableStateOf<Boolean?>(null) }
        PageBackAction(
            backLabel = route.backLabel(presentation.strings) ?: presentation.strings.back,
            onBack = { nav.goBack() },
            layout = presentation.navigationLayout,
            contentPadding = presentation.padding,
            contentTopInset = presentation.windowContentTopPadding,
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
                    if (ref.serverId.value in session.blockedSyncServers) {
                        session.showBlockedServerPrompt(ref.serverId)
                    } else {
                        // 竖屏进播放器先通知平台入口（对齐 try-mpv-overlay 合并前）：供平台侧按需处理竖屏窗口适配
                        // （桌面端）；Android 端不锁定屏幕方向，横屏该回调为空实现，不影响。
                        if (presentation.orientationUi == OrientationUi.PortraitUi) {
                            presentation.onPortraitPlayerNavigationRequested()
                        }
                        nav.navigateTo(AppRoute.Player(ref, resume, startPosition))
                    }
                },
                onToggleFavorite = { ref ->
                    session.runBlockedAction(ref.serverId) { holder.toggleFavorite() }
                },
                onToggleWatched = { ref ->
                    session.runBlockedAction(ref.serverId) { holder.toggleWatched() }
                },
                onToggleEpisodeFavorite = { ref ->
                    session.runBlockedAction(ref.serverId) { holder.toggleEpisodeFavorite(ref) }
                },
                onToggleEpisodeWatched = { ref ->
                    session.runBlockedAction(ref.serverId) { holder.toggleEpisodeWatched(ref) }
                },
                onToggleSeasonFavorite = { seasonId ->
                    session.runBlockedAction(serverId) { holder.toggleSeasonFavorite(seasonId) }
                },
                onToggleSeasonWatched = { seasonId ->
                    session.runBlockedAction(serverId) { holder.toggleSeasonWatched(seasonId) }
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
                dynamicThemeEnabled = presentation.detailDynamicThemeEnabled,
                frostedPageBackgroundEnabled = presentation.frostedPageBackgroundEnabled,
                onSceneSeedChange = presentation.onSceneSeedChange,
                onPageBackdropChange = presentation.onPageBackdropChange,
                onTopButtonThemeChange = { useLightButtons -> detailsUseLightButtons = useLightButtons },
                contentPadding = backAwarePadding,
                pageTransitions = presentation.pageTransitions,
            )
        }
    }
}

@Composable
internal fun PersonDetailsEntryContent(
    route: AppRoute.PersonDetails,
    loggedOutServersState: MutableState<Map<ServerId, String>>,
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    activeServerState: State<ServerProfile?>,
    requestServerLogin: (ServerId) -> Unit,
    isServerLoggedIn: (ServerId) -> Boolean,
    mediaRepo: MediaRepository,
    cachedMediaSummarySource: CachedMediaSummarySource,
    navigationLayout: YanamixNavigationLayout,
    windowContentTopPadding: Dp,
) {
    val activeServer by activeServerState
    var loggedOutServers by loggedOutServersState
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
        onRelogin = requestServerLogin,
    ) {
        val holder = nav.entryHolder(LocalAppNavigationEntry.current) { scope ->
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
