package me.paxton.yanamix.feature.details

import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.strings.resolveAppString

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.Image
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.time.Duration
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.media.GenreRef
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationRecord
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshablePage
import me.paxton.yanamix.ui.foundation.i18n.presentDomainError
import me.paxton.yanamix.ui.foundation.image.HeroImageLuminanceAnalyzer
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.isFrostedPageBackgroundActive
import me.paxton.yanamix.ui.foundation.theme.isNeutralPageForegroundLight
import me.paxton.yanamix.ui.foundation.theme.pageOverlayTextShadow
import me.paxton.yanamix.ui.foundation.theme.pageForegroundPairColor
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.mediaselect.versionDisplayNames
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.strings.appStringResource

internal const val DetailsFailedOperationsErrorTestTag = "details-failed-operations-error"

@Composable
fun DetailsScreen(
    state: DetailsUiState,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    onPlay: (MediaRef, Boolean, Duration?) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onSelectSeason: (Int?) -> Unit,
    onSelectEpisode: (MediaRef) -> Unit,
    onSelectAudioTrack: (String?) -> Unit,
    onSelectSubtitleTrack: (String?) -> Unit,
    onSelectSource: (String?) -> Unit,
    onRetryTracks: () -> Unit = {},
    onToggleFavorite: () -> Unit,
    onClearFavoriteError: () -> Unit,
    onToggleWatched: () -> Unit,
    onClearWatchedError: () -> Unit,
    onRetryFailed: (Long) -> Unit = {},
    onDiscardFailed: (Long) -> Unit = {},
    onToggleEpisodeFavorite: (MediaRef) -> Unit = {},
    onToggleEpisodeWatched: (MediaRef) -> Unit = {},
    onToggleSeasonFavorite: (me.paxton.yanamix.domain.id.MediaId) -> Unit = {},
    onToggleSeasonWatched: (me.paxton.yanamix.domain.id.MediaId) -> Unit = {},
    onBack: () -> Unit,
    onCrossServerMatchClick: (MediaRef) -> Unit = {},
    onCrossServerPartitionRetry: (ServerProfile) -> Unit = {},
    /** 用户点击「在其他服务器上查找」（ADR-0055）：跨服判同的唯一触发入口，不再进页面自动扇出。 */
    onFindSameMediaAcrossServers: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(0.dp),
    /** 整页毛玻璃背景；false 时用纯色 background。 */
    frostedPageBackgroundEnabled: Boolean = true,
    /**
     * 整页毛玻璃背景图源回传（与媒体库同思路，导航壳上提）：开启毛玻璃时上报本页背景图 URL，由 app-shell
     * 在导航壳层级铺满整窗（含侧边栏区域）；关闭 / 非内容态时上报 null。本页不再自绘整页毛玻璃底。
     */
    onPageBackdropChange: (String?) -> Unit = {},
    /**
     * 顶部按钮主题回传：根据 hero 图片亮度与滚动位置动态决定悬浮按钮（返回/刷新）应使用亮色还是暗色。
     * true = 使用亮色按钮（暗色背景），false = 使用暗色按钮（亮色背景），null = 使用主题默认色。
     */
    onTopButtonThemeChange: (Boolean?) -> Unit = {},
    /**
     * 点击流派文字链 → 进入流派媒体列表。
     * 参数：所属库（可空，空时列表侧不带 ParentId，按流派名全库过滤）+ GenreRef
     * （详情仅有名称时 GenreId 用名占位，列表侧走 Genres 名过滤）。
     */
    onGenreClick: (LibraryId?, GenreRef) -> Unit = { _, _ -> },
    onCoverImageLoaded: ((Image) -> Unit)? = null,
    /**
     * 媒体信息栏是否允许组合。切页动画期间为 false，结束后为 true。
     * 选轨胶囊不受此门控，仍可在进场时展示缓存/协商结果。
     */
    mediaInfoEnabled: Boolean = true,
) {
    // 非内容态（加载 / 错误）无本页背景图可上报。注意 app-shell 的 onPageBackdropChange **忽略 null**
    // （加载中保留上一成功图源，ADR-0031 v1.7），故此期间毛玻璃通常仍在生效、按钮仍压在合成背景上；
    // 因此顶部按钮不能一律回退主题默认色，需按真实页面背景判定（ADR-0050）。毛玻璃未生效时仍回退 null。
    // 内容态由 DetailsContent 内按 frostedPageBackgroundEnabled 与实际图源上报。
    val nonContentForegroundLight = isNeutralPageForegroundLight()
    val nonContentFrostedActive = isFrostedPageBackgroundActive()
    if (state !is DetailsUiState.Content) {
        LaunchedEffect(state, nonContentForegroundLight, nonContentFrostedActive) {
            onPageBackdropChange(null)
            onTopButtonThemeChange(nonContentForegroundLight.takeIf { nonContentFrostedActive })
        }
    }
    when (state) {
        is DetailsUiState.Loading -> LoadingState(message = appStringResource(AppStrings.details_loading))
        is DetailsUiState.Error -> ErrorState(
            message = presentDomainError(state.error, LocalAppDisplayLanguage.current),
            onRetry = onRetry,
        )
        is DetailsUiState.Content -> YanamixRefreshablePage(
            isRefreshing = state.isRefreshing,
            onRefresh = onRefresh,
            // 刷新按钮改由 app-shell 经 PageBackAction 的 trailingAction 摆放到返回按钮同行（本次需求①），
            // 故抑制本组件默认右上角浮层。触控端仍走 PullToRefreshBox 下拉刷新（不受此参数影响）。
            showOverlayButton = false,
        ) {
            DetailsContent(
                state = state,
                onPlay = onPlay,
                onPersonClick = onPersonClick,
                onSelectSeason = onSelectSeason,
                onSelectEpisode = onSelectEpisode,
                onSelectAudioTrack = onSelectAudioTrack,
                onSelectSubtitleTrack = onSelectSubtitleTrack,
                onSelectSource = onSelectSource,
                onToggleFavorite = onToggleFavorite,
                onClearFavoriteError = onClearFavoriteError,
                onToggleWatched = onToggleWatched,
                onClearWatchedError = onClearWatchedError,
                onToggleEpisodeFavorite = onToggleEpisodeFavorite,
                onToggleEpisodeWatched = onToggleEpisodeWatched,
                onToggleSeasonFavorite = onToggleSeasonFavorite,
                onToggleSeasonWatched = onToggleSeasonWatched,
                onRetryFailed = onRetryFailed,
                onDiscardFailed = onDiscardFailed,
                onCrossServerMatchClick = onCrossServerMatchClick,
                onCrossServerPartitionRetry = onCrossServerPartitionRetry,
                onFindSameMediaAcrossServers = onFindSameMediaAcrossServers,
                onRetryTracks = onRetryTracks,
                contentPadding = contentPadding,
                frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                onPageBackdropChange = onPageBackdropChange,
                onTopButtonThemeChange = onTopButtonThemeChange,
                onGenreClick = onGenreClick,
                onCoverImageLoaded = onCoverImageLoaded,
                mediaInfoEnabled = mediaInfoEnabled,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailsContent(
    state: DetailsUiState.Content,
    onPlay: (MediaRef, Boolean, Duration?) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onSelectSeason: (Int?) -> Unit,
    onSelectEpisode: (MediaRef) -> Unit,
    onSelectAudioTrack: (String?) -> Unit,
    onSelectSubtitleTrack: (String?) -> Unit,
    onSelectSource: (String?) -> Unit,
    onToggleFavorite: () -> Unit,
    onClearFavoriteError: () -> Unit,
    onToggleWatched: () -> Unit,
    onClearWatchedError: () -> Unit,
    onToggleEpisodeFavorite: (MediaRef) -> Unit,
    onToggleEpisodeWatched: (MediaRef) -> Unit,
    onToggleSeasonFavorite: (me.paxton.yanamix.domain.id.MediaId) -> Unit,
    onToggleSeasonWatched: (me.paxton.yanamix.domain.id.MediaId) -> Unit,
    onRetryFailed: (Long) -> Unit,
    onDiscardFailed: (Long) -> Unit,
    onCrossServerMatchClick: (MediaRef) -> Unit,
    onCrossServerPartitionRetry: (ServerProfile) -> Unit,
    onFindSameMediaAcrossServers: () -> Unit,
    onRetryTracks: () -> Unit = {},
    contentPadding: PaddingValues,
    frostedPageBackgroundEnabled: Boolean,
    onPageBackdropChange: (String?) -> Unit,
    onTopButtonThemeChange: (Boolean?) -> Unit,
    onGenreClick: (LibraryId?, GenreRef) -> Unit,
    onCoverImageLoaded: ((Image) -> Unit)? = null,
    mediaInfoEnabled: Boolean = true,
) {
    val detail = state.detail
    val versionNameContext = state.versionNameContext()
    val resolvedVersionDisplayNames = remember(state.displaySources, versionNameContext) {
        versionDisplayNames(state.displaySources, versionNameContext)
    }
    val layoutDirection = LocalLayoutDirection.current
    val startInset = contentPadding.calculateStartPadding(layoutDirection)
    val endInset = contentPadding.calculateEndPadding(layoutDirection)
    val bottomInset = contentPadding.calculateBottomPadding()
    val coroutineScope = rememberCoroutineScope()
    val snackbarManager = LocalAppSnackbarManager.current
    val retryLabel = appStringResource(AppStrings.common_retry)
    val discardLabel = appStringResource(AppStrings.common_discard)
    val currentOnRetryTracks by rememberUpdatedState(onRetryTracks)
    val currentOnRetryFailed by rememberUpdatedState(onRetryFailed)
    val currentOnDiscardFailed by rememberUpdatedState(onDiscardFailed)
    val displayLanguage = LocalAppDisplayLanguage.current
    val tracksErrorMessage = state.tracksError?.let { error ->
        presentDomainError(error, displayLanguage)
    }
    val favoriteErrorMessage = state.favoriteError?.let { error ->
        presentDomainError(error, displayLanguage)
    }
    val watchedErrorMessage = (state.seasonWatchedRefreshError ?: state.watchedError)?.let { error ->
        val message = presentDomainError(error, displayLanguage)
        if (state.seasonWatchedRefreshError != null) {
            appStringResource(AppStrings.details_season_watched_refresh_error, message)
        } else {
            appStringResource(AppStrings.details_watched_error, message)
        }
    }
    val failedOperationsErrorMessage = state.failedOperationsError?.let { error ->
        presentDomainError(error, displayLanguage)
    }
    val failedOperationMessages = state.failedOperations.map { operation ->
        operation.id to failedOperationLabel(operation)
    }
    var emittedFailedOperationIds by remember(detail.ref) { mutableStateOf<Set<Long>>(emptySet()) }
    LaunchedEffect(snackbarManager, detail.ref, tracksErrorMessage) {
        if (tracksErrorMessage != null && snackbarManager != null) {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = tracksErrorMessage,
                    severity = AppSnackbarSeverity.Error,
                    actionLabel = retryLabel,
                    dedupeKey = "details-tracks-error:${detail.ref.serverId.value}:${detail.ref.mediaId.value}",
                    onAction = { currentOnRetryTracks() },
                ),
            )
        }
    }
    LaunchedEffect(snackbarManager, favoriteErrorMessage) {
        if (favoriteErrorMessage != null && snackbarManager != null) {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = favoriteErrorMessage,
                    severity = AppSnackbarSeverity.Error,
                    dedupeKey = "details-favorite-error:${detail.ref.serverId.value}:${detail.ref.mediaId.value}",
                ),
            )
            onClearFavoriteError()
        }
    }
    LaunchedEffect(snackbarManager, watchedErrorMessage) {
        if (watchedErrorMessage != null && snackbarManager != null) {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = watchedErrorMessage,
                    severity = AppSnackbarSeverity.Error,
                    dedupeKey = "details-watched-error:${detail.ref.serverId.value}:${detail.ref.mediaId.value}",
                ),
            )
            onClearWatchedError()
        }
    }
    LaunchedEffect(snackbarManager, failedOperationsErrorMessage) {
        if (failedOperationsErrorMessage != null && snackbarManager != null) {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = failedOperationsErrorMessage,
                    severity = AppSnackbarSeverity.Error,
                    dedupeKey = "details-failed-ops-error:${detail.ref.serverId.value}:${detail.ref.mediaId.value}",
                ),
            )
        }
    }
    LaunchedEffect(snackbarManager, failedOperationMessages) {
        val activeIds = failedOperationMessages.mapTo(mutableSetOf()) { it.first }
        val retainedIds = emittedFailedOperationIds.intersect(activeIds)
        if (snackbarManager != null) {
            val newlyEmitted = mutableSetOf<Long>()
            failedOperationMessages.forEach { (operationId, label) ->
                if (operationId !in retainedIds) {
                    snackbarManager.show(
                        AppSnackbarMessage(
                            text = label,
                            severity = AppSnackbarSeverity.Error,
                            actionLabel = retryLabel,
                            secondaryActionLabel = discardLabel,
                            dedupeKey = "details-failed-op:$operationId",
                            onAction = { currentOnRetryFailed(operationId) },
                            onSecondaryAction = { currentOnDiscardFailed(operationId) },
                        ),
                    )
                    newlyEmitted += operationId
                }
            }
            emittedFailedOperationIds = retainedIds + newlyEmitted
        } else {
            emittedFailedOperationIds = retainedIds
        }
    }
    val horizontal = Modifier.padding(start = startInset + spacingL, end = endInset + spacingL)

    var showOverviewSheet by remember { mutableStateOf(false) }
    var episodeRailSyncNonce by remember { mutableStateOf(0) }
    val scrollState = rememberScrollState()
    // 与 hero 主视觉同源：Backdrop > Thumbnail > Primary；驱动固定毛玻璃 + Crossfade。
    val pageBackdropUrl = remember(detail.images) { detailsPageBackdropUrl(detail) }
    // 整页毛玻璃背景图源上报 app-shell（导航壳层级铺满整窗，含侧边栏区域）：开启毛玻璃时上报本页背景图 URL；
    // 关闭时上报 null。本页不再自绘整页毛玻璃底（改由导航壳统一绘制）。
    LaunchedEffect(pageBackdropUrl, frostedPageBackgroundEnabled) {
        onPageBackdropChange(if (frostedPageBackgroundEnabled) pageBackdropUrl else null)
    }

    // Hero 图片亮度分析：图片加载成功后分析顶部区域亮度，缓存结果供滚动判定使用。
    var heroImageLuminance by remember { mutableStateOf<Float?>(null) }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val heroHeight = maxHeight * 0.55f
        val heroHeightPx = with(LocalDensity.current) { heroHeight.toPx() }
        val buttonAreaHeightPx = with(LocalDensity.current) { 56.dp.toPx() }

        // 顶部按钮主题判定：滚动越过 hero 边界稳定后（debounce 200ms）按按钮当前压在什么上面决定明暗，
        // 判定拆到纯函数 [detailsTopButtonUseLightButtons]（ADR-0050 §5 顶部按钮小节）。
        val pageForegroundLight = isNeutralPageForegroundLight()
        val frostedActive = isFrostedPageBackgroundActive()
        val currentOnTopButtonThemeChange by rememberUpdatedState(onTopButtonThemeChange)
        LaunchedEffect(
            scrollState,
            heroHeightPx,
            buttonAreaHeightPx,
            heroImageLuminance,
            pageForegroundLight,
            frostedActive,
        ) {
            snapshotFlow { scrollState.value.toFloat() < heroHeightPx - buttonAreaHeightPx }
                .distinctUntilChanged()
                .collectLatest {
                    kotlinx.coroutines.delay(200)
                    currentOnTopButtonThemeChange(
                        detailsTopButtonUseLightButtons(
                            scrollPx = scrollState.value.toFloat(),
                            heroHeightPx = heroHeightPx,
                            buttonAreaHeightPx = buttonAreaHeightPx,
                            heroImageLuminance = heroImageLuminance,
                            pageForegroundLight = pageForegroundLight,
                            frostedPageBackgroundActive = frostedActive,
                        ),
                    )
                }
        }

        // 整页底：
        // - 毛玻璃开启：不在本页自绘背景。整窗毛玻璃底（含侧边栏区域）由 app-shell 经导航壳统一绘制
        //   （见 NavigationFrostedBackdrop），本页内容区透明，露出下方铺满整窗的模糊图 + 遮罩。
        // - 毛玻璃关闭：本页铺纯色 background，恢复毛玻璃前行为。
        if (!frostedPageBackgroundEnabled) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState),
        ) {
            DetailsHeroBackdrop(
                detail = detail,
                heroHeight = heroHeight,
                verticalParallaxScrollPx = { scrollState.value.toFloat().coerceAtLeast(0f) },
                frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                onGenreClick = onGenreClick,
                modifier = Modifier.fillMaxWidth().height(heroHeight),
                onCoverImageLoaded = { image ->
                    onCoverImageLoaded?.invoke(image)
                    // 图片加载成功后分析亮度（采样顶部 25% 区域）
                    coroutineScope.launch {
                        heroImageLuminance = HeroImageLuminanceAnalyzer.analyzeTopRegion(image)
                    }
                },
            ) {
                FavoriteButton(state = state, onToggleFavorite = onToggleFavorite)
                MarkWatchedButton(
                    isWatched = state.detailWatched,
                    onToggle = onToggleWatched,
                )
            }

            Spacer(Modifier.height(spacingM))

            // 元信息 / 流派已移入 hero（logo 正下方，见 DetailsMetaLine / DetailsGenreRow）。

            Spacer(Modifier.height(spacingM))
            // 选轨器/播放按钮块：切集时不整块重建、不做整块 crossfade。
            // 整块 crossfade 会带来 SizeTransform 尺寸弹簧，既让下方简介被顶上去（问题①），
            // 又使胶囊无法就地做 Ready→Loading 相位过渡（问题②）。改为块内各元素各自就地过渡：
            // 播放按钮文案 crossfade + 进度伸缩，胶囊段内 spinner↔文字 crossfade，标签行等高占位固定。
            Column(modifier = horizontal) {
                ActionRow(
                    state = state,
                    versionDisplayNames = resolvedVersionDisplayNames,
                    onPlay = onPlay,
                    onSelectAudioTrack = onSelectAudioTrack,
                    onSelectSubtitleTrack = onSelectSubtitleTrack,
                    onSelectSource = onSelectSource,
                )
            }

            // 简介块：与选轨器过渡完全解耦，只在简介文本变化时自身 crossfade。
            // 竖屏时简介在选轨器下方，切集时随内容淡入淡出即可，不受选轨器加载态影响。
            AnimatedContent(
                targetState = state.overview,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "detailsOverview",
            ) { overview ->
                if (overview != null) {
                    val expandOverviewLabel = appStringResource(AppStrings.a11y_details_overview_expand)
                    Column(modifier = horizontal) {
                        Spacer(Modifier.height(spacingM))
                        Text(
                            text = overview,
                            // 简介与元信息行统一：走中性黑白（不吃封面动态染色）+ 主题自适应阴影，
                            // 毛玻璃模式浮在模糊封面上、非毛玻璃模式坐在页面背景上，两种模式颜色都稳定。
                            style = MaterialTheme.typography.bodyMedium.copy(shadow = pageOverlayTextShadow()),
                            color = rememberDetailsHeroContentColor(emphasized = false),
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .widthIn(max = 600.dp)
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = expandOverviewLabel,
                                ) { showOverviewSheet = true },
                        )
                    }
                }
            }

            if (detail.type == MediaType.Series && state.seasonEpisodes.isNotEmpty()) {
                Spacer(Modifier.height(spacingL))
                Row(
                    modifier = horizontal,
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacingL),
                ) {
                    SectionTitle(appStringResource(AppStrings.details_section_episodes))
                    EpisodeJumpCapsule(
                        episodes = state.seasonEpisodes,
                        selectedEpisodeRef = state.selectedEpisodeRef,
                        playbackTargetRef = state.playbackTargetRef,
                        onSelectEpisode = { episode ->
                            val episodeRef = MediaRef(detail.ref.serverId, episode.id)
                            if (state.selectedEpisodeRef != episodeRef) {
                                onSelectEpisode(episodeRef)
                            }
                            episodeRailSyncNonce++
                        },
                    )
                }
                Spacer(Modifier.height(spacingS))
                EpisodeRail(
                    episodes = state.seasonEpisodes,
                    selectedEpisodeRef = state.selectedEpisodeRef,
                    selectionSyncNonce = episodeRailSyncNonce,
                    onEpisodeClick = { episodeId ->
                        val episodeRef = MediaRef(detail.ref.serverId, episodeId)
                        if (state.selectedEpisodeRef == episodeRef) {
                            onPlay(episodeRef, true, null)
                        } else {
                            onSelectEpisode(episodeRef)
                        }
                    },
                    episodeWatched = { episode -> state.episodeWatched(episode) },
                    onToggleEpisodeFavorite = { episodeId ->
                        onToggleEpisodeFavorite(MediaRef(detail.ref.serverId, episodeId))
                    },
                    onToggleEpisodeWatched = { episodeId ->
                        onToggleEpisodeWatched(MediaRef(detail.ref.serverId, episodeId))
                    },
                    contentPadding = PaddingValues(start = startInset + spacingL, end = endInset + spacingL),
                )
            }

            // 章节：当前播放目标（电影/选中集，与播放按钮 / 媒体信息同一目标层级）的章节列表，
            // 仅在有章节数据时整栏渲染。注意主「已看」按钮自 ADR-0047 §6 起锚在详情主体，不属于该目标层级。
            // 卡片复用集卡片版式（200dp 宽、112dp 图），主标题为章节标题、副标题为章节起始时间戳。
            // 点击某章节即以当前目标从该章节起始位置起播（startPosition 直传播放页 seek）。
            val chapters = state.currentTargetChapters
            if (chapters.isNotEmpty()) {
                Spacer(Modifier.height(spacingL))
                SectionTitle(appStringResource(AppStrings.details_chapter_section_title), modifier = horizontal)
                Spacer(Modifier.height(spacingS))
                ChapterRail(
                    chapters = chapters,
                    onChapterClick = { chapter ->
                        val targetRef = state.playbackTargetRef ?: detail.ref
                        onPlay(targetRef, true, chapter.startPosition)
                    },
                    contentPadding = PaddingValues(start = startInset + spacingL, end = endInset + spacingL),
                )
            }

            if (detail.type == MediaType.Series && detail.seasons.isNotEmpty()) {
                Spacer(Modifier.height(spacingL))
                SectionTitle(appStringResource(AppStrings.details_section_seasons), modifier = horizontal)
                Spacer(Modifier.height(spacingS))
                SeasonRail(
                    seasons = detail.seasons,
                    selectedSeasonNumber = state.selectedSeasonNumber,
                    seasonWatchedOverrides = state.seasonWatchedOverrides,
                    watchedOperationSeasonId = state.seasonWatchedInFlightId,
                    watchedButtonsEnabled = !state.isRefreshing,
                    onSelectSeason = onSelectSeason,
                    onToggleSeasonFavorite = onToggleSeasonFavorite,
                    onToggleSeasonWatched = onToggleSeasonWatched,
                    contentPadding = PaddingValues(start = startInset + spacingL, end = endInset + spacingL),
                )
            }

            if (detail.credits.isNotEmpty()) {
                Spacer(Modifier.height(spacingL))
                SectionTitle(appStringResource(AppStrings.details_section_credits), modifier = horizontal)
                Spacer(Modifier.height(spacingS))
                CreditRail(
                    credits = detail.credits,
                    onPersonClick = onPersonClick,
                    contentPadding = PaddingValues(start = startInset + spacingL, end = endInset + spacingL),
                )
            }

            // 其他服务器上的同一部（ADR-0042 聚合模式 surface 4）：仅在聚合模式开启时渲染。
            // Hidden 整栏不出现；Loading 显示占位；Ready 至少含当前服务器自身（标记且不可点），
            // 弱键命中标「可能是」；Error 显式暴露原因不伪造成功。参与聚合服务器不足两台时展示回退提示。
            CrossServerSection(
                state = state.crossServer,
                onMatchClick = onCrossServerMatchClick,
                onPartitionRetry = onCrossServerPartitionRetry,
                onFindSameMedia = onFindSameMediaAcrossServers,
                titleModifier = horizontal,
                railContentPadding = PaddingValues(start = startInset + spacingL, end = endInset + spacingL),
            )

            // 外部链接：当前目标（电影/选中集/选中季，跟随简介的层级选择）的 Emby ExternalUrls。
            // 位于演职人员 rail 下方；无链接时展示标题 + 空态文字（不整栏隐藏）。
            // 摘要态（ADR-0053）不渲染本栏：摘要里根本没有外部链接，此时那句空态文字会变成
            // 「已确认没有链接」的假陈述。本栏在页面下部，晚一拍出现不顶动上方内容。
            // 详情缓存态（ADR-0056）**要**渲染：它是上一次 details 响应的原样存档，外部链接就在里面，
            // 空就是真的空。故这里的判据是「字段是否完整」而不是「是否来自服务器」。
            if (state.hasFullDetailFields) {
                Spacer(Modifier.height(spacingL))
                ExternalLinksSection(
                    links = state.currentTargetExternalLinks,
                    modifier = horizontal,
                )
            }

            // 媒体信息：列出选轨器中的全部版本。有源可显示就整栏渲染，未就绪不占位——
            // 本栏在页面最底部，缺失时下方无内容被顶动，无需保留行高。
            //
            // 门控自 ADR-0057 起看**有没有源**而不是 `trackPreviewState == Ready`：本栏展示的全是
            // 文件固有信息（容器 / 大小 / 逐轨编码色彩帧率），本地缓存里就有，没有一项需要等本次会话协商。
            // 继续用 Ready 门控会把已经在手的内容硬压到一个网络往返之后。
            //
            // 另等切页动画结束（[mediaInfoEnabled]）再组合：进场滑动期来源页与目标页两棵树同时存活，
            // 此时把全部版本的逐轨卡片算进首帧会拉高 C1/C2。选轨胶囊仍用同一份 displaySources，不受此门控。
            if (mediaInfoEnabled && state.displaySources.isNotEmpty()) {
                Spacer(Modifier.height(spacingL))
                MediaInfoSection(
                    sources = state.displaySources,
                    selectedSourceId = state.selectedTracks.preferredSourceId,
                    versionDisplayNames = resolvedVersionDisplayNames,
                    dateCreated = state.currentTargetDateCreated,
                    titleModifier = horizontal,
                    railContentPadding = PaddingValues(start = startInset + spacingL, end = endInset + spacingL),
                )
            }

            Spacer(Modifier.height(bottomInset + 24.dp))
        }
    }

    // ModalBottomSheet 显示全文简介
    if (showOverviewSheet) {
        state.overview?.let { overview ->
            ModalBottomSheet(onDismissRequest = { showOverviewSheet = false }) {
                Text(
                    text = overview,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .padding(horizontal = 24.dp, vertical = 16.dp)
                        .verticalScroll(rememberScrollState()),
                )
            }
        }
    }
}

@Composable
internal fun failedOperationLabel(
    operation: PendingOperationRecord,
): String {
    val detail = operation.lastErrorDetail?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""
    val prefix = appStringResource(
        when (operation.kind) {
            PendingOperationKind.SetFavorite -> AppStrings.details_failed_sync_favorite
            PendingOperationKind.SetWatched -> AppStrings.details_failed_sync_watched
            PendingOperationKind.SetProgress -> AppStrings.details_failed_sync_progress
            PendingOperationKind.ReportStop -> AppStrings.details_failed_sync_stop
        },
    )
    return prefix + detail
}

internal fun resolveFailedOperationLabel(
    operation: PendingOperationRecord,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String {
    val detail = operation.lastErrorDetail?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""
    val prefix = resolveAppString(
        language,
        when (operation.kind) {
            PendingOperationKind.SetFavorite -> AppStrings.details_failed_sync_favorite
            PendingOperationKind.SetWatched -> AppStrings.details_failed_sync_watched
            PendingOperationKind.SetProgress -> AppStrings.details_failed_sync_progress
            PendingOperationKind.ReportStop -> AppStrings.details_failed_sync_stop
        },
    )
    return prefix + detail
}
