package me.paxton.yanamix.feature.details

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.ImageNotSupported
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.Image
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import yanamix.shared.feature.details.generated.resources.Res
import yanamix.shared.feature.details.generated.resources.logo_imdb
import yanamix.shared.feature.details.generated.resources.logo_musicbrainz
import yanamix.shared.feature.details.generated.resources.logo_tmdb
import yanamix.shared.feature.details.generated.resources.logo_trakt
import yanamix.shared.feature.details.generated.resources.logo_tvdb
import kotlin.time.Duration
import kotlin.time.Instant
import me.paxton.yanamix.domain.aggregation.MatchConfidence
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.ExternalLink
import me.paxton.yanamix.domain.media.GenreId
import me.paxton.yanamix.domain.media.GenreRef
import me.paxton.yanamix.domain.media.MediaCredit
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaChapter
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationRecord
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.MediaPosterBadges
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.YanamixMediaRail
import me.paxton.yanamix.ui.foundation.component.LocalCardHighlighted
import me.paxton.yanamix.ui.foundation.component.rememberNestedControlScale
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenu
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenuItem
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshablePage
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.HeroImageLuminanceAnalyzer
import me.paxton.yanamix.ui.foundation.image.ImageTransitionPolicy
import me.paxton.yanamix.ui.foundation.media.toMinuteSecondLabel
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.SceneThemeTransitionMillis
import me.paxton.yanamix.ui.foundation.theme.buttonMinHeight
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.cardTitleFontWeight
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusS
import me.paxton.yanamix.ui.foundation.theme.focusHighlight
import me.paxton.yanamix.ui.foundation.theme.iconSizeLarge
import me.paxton.yanamix.ui.foundation.theme.iconSizeSmall
import me.paxton.yanamix.ui.foundation.theme.isFrostedPageBackgroundActive
import me.paxton.yanamix.ui.foundation.theme.isNeutralPageForegroundLight
import me.paxton.yanamix.ui.foundation.theme.neutralPageForegroundColor
import me.paxton.yanamix.ui.foundation.theme.pageOverlayTextShadow
import me.paxton.yanamix.ui.foundation.theme.pageForegroundPairColor
import me.paxton.yanamix.ui.foundation.theme.posterHeight
import me.paxton.yanamix.ui.foundation.theme.posterWidth
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.platform.api.system.formatLocalDateTime
import me.paxton.yanamix.videoplayer.api.MediaSourceInfo
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.ui.mediaselect.subtitleLanguageCodeSummary
import me.paxton.yanamix.ui.mediaselect.versionDisplayNames
import me.paxton.yanamix.ui.mediaselect.versionTags
import me.paxton.yanamix.ui.mediaselect.versionTitle

private val DetailsPlayButtonWidth = 144.dp

// ── 详情页分轨滚动 / 毛玻璃（与媒体库 LibraryScreen 同口径）────────────────────────

/** Hero 背景层相对内容层的纵向视差速度比（内容 = 1，背景 = 50%）。 */
private const val DetailsHeroVerticalParallaxFactor: Float = 0.5f

/** Hero 背景底边 alpha 淡出起点（占 hero 高度比例）；不得包住 Logo/信息前景。 */
private const val DetailsHeroBottomFadeStart: Float = 0.62f

/**
 * 选轨胶囊 / 版本标签底色的主题着色浓度：从中性 surface 向 secondaryContainer 插值的比例
 * （0 = 完全中性、不跟随主题；1 = 整块饱和容器色）。纯视觉呈现值，调这一处即可整组同步。
 * 见 [capsuleContainerColor]。
 */
internal const val CapsuleTonalStrength: Float = 0.22f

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
        is DetailsUiState.Loading -> LoadingState(message = "正在加载详情…")
        is DetailsUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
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
                onToggleWatched = onToggleWatched,
                onToggleEpisodeFavorite = onToggleEpisodeFavorite,
                onToggleEpisodeWatched = onToggleEpisodeWatched,
                onToggleSeasonFavorite = onToggleSeasonFavorite,
                onToggleSeasonWatched = onToggleSeasonWatched,
                onRetryFailed = onRetryFailed,
                onDiscardFailed = onDiscardFailed,
                onCrossServerMatchClick = onCrossServerMatchClick,
                onCrossServerPartitionRetry = onCrossServerPartitionRetry,
                onFindSameMediaAcrossServers = onFindSameMediaAcrossServers,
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
    onToggleWatched: () -> Unit,
    onToggleEpisodeFavorite: (MediaRef) -> Unit,
    onToggleEpisodeWatched: (MediaRef) -> Unit,
    onToggleSeasonFavorite: (me.paxton.yanamix.domain.id.MediaId) -> Unit,
    onToggleSeasonWatched: (me.paxton.yanamix.domain.id.MediaId) -> Unit,
    onRetryFailed: (Long) -> Unit,
    onDiscardFailed: (Long) -> Unit,
    onCrossServerMatchClick: (MediaRef) -> Unit,
    onCrossServerPartitionRetry: (ServerProfile) -> Unit,
    onFindSameMediaAcrossServers: () -> Unit,
    contentPadding: PaddingValues,
    frostedPageBackgroundEnabled: Boolean,
    onPageBackdropChange: (String?) -> Unit,
    onTopButtonThemeChange: (Boolean?) -> Unit,
    onGenreClick: (LibraryId?, GenreRef) -> Unit,
    onCoverImageLoaded: ((Image) -> Unit)? = null,
    mediaInfoEnabled: Boolean = true,
) {
    val detail = state.detail
    val layoutDirection = LocalLayoutDirection.current
    val startInset = contentPadding.calculateStartPadding(layoutDirection)
    val endInset = contentPadding.calculateEndPadding(layoutDirection)
    val bottomInset = contentPadding.calculateBottomPadding()
    val coroutineScope = rememberCoroutineScope()
    val horizontal = Modifier.padding(start = startInset + spacingL, end = endInset + spacingL)
    val appDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage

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
        // 页面滚动像素 → hero 背景 50% 视差（与媒体库推荐区同公式）。
        val heroParallaxScrollPx = scrollState.value.toFloat().coerceAtLeast(0f)

        // 顶部按钮主题判定：滚动稳定后（debounce 200ms）按按钮当前压在什么上面决定明暗，判定拆到
        // 纯函数 [detailsTopButtonUseLightButtons]（ADR-0050 §5 顶部按钮小节）。
        val pageForegroundLight = isNeutralPageForegroundLight()
        val frostedActive = isFrostedPageBackgroundActive()
        LaunchedEffect(scrollState.value, heroImageLuminance, pageForegroundLight, frostedActive) {
            kotlinx.coroutines.delay(200)
            onTopButtonThemeChange(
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
                verticalParallaxScrollPx = heroParallaxScrollPx,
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
                    appDisplayLanguage = appDisplayLanguage,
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
                    appDisplayLanguage = appDisplayLanguage,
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
                            modifier = Modifier.widthIn(max = 600.dp).clickable { showOverviewSheet = true },
                        )
                    }
                }
            }

            state.favoriteError?.let { message ->
                Spacer(Modifier.height(spacingS))
                // 深 / 浅成对错误色：与同背景上的页面文本共用同一明暗结论与同一缓动（ADR-0050）。
                // #FFB4AB 是配深背景的浅变体、#B3261E 是配浅背景的深变体。
                val errorColor = pageForegroundPairColor(
                    whenForegroundLight = Color(0xFFFFB4AB),
                    whenForegroundDark = Color(0xFFB3261E),
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = errorColor,
                    modifier = horizontal,
                )
            }

            (state.seasonWatchedRefreshError ?: state.watchedError)?.let { message ->
                Spacer(Modifier.height(spacingS))
                // 深 / 浅成对错误色：与同背景上的页面文本共用同一明暗结论与同一缓动（ADR-0050）。
                // #FFB4AB 是配深背景的浅变体、#B3261E 是配浅背景的深变体。
                val errorColor = pageForegroundPairColor(
                    whenForegroundLight = Color(0xFFFFB4AB),
                    whenForegroundDark = Color(0xFFB3261E),
                )
                Text(
                    text = if (state.seasonWatchedRefreshError != null) {
                        seasonWatchedRefreshErrorLabel(appDisplayLanguage, message)
                    } else {
                        watchedErrorLabel(appDisplayLanguage, message)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = errorColor,
                    modifier = horizontal,
                )
            }

            state.failedOperations.forEach { operation ->
                Spacer(Modifier.height(spacingS))
                Column(modifier = horizontal, verticalArrangement = Arrangement.spacedBy(spacingXS)) {
                    Text(
                        text = failedOperationLabel(appDisplayLanguage, operation),
                        style = MaterialTheme.typography.bodySmall,
                        color = pageForegroundPairColor(
                            whenForegroundLight = Color(0xFFFFB4AB),
                            whenForegroundDark = Color(0xFFB3261E),
                        ),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(spacingS)) {
                        Button(onClick = { onRetryFailed(operation.id) }) {
                            Text(failedRetryLabel(appDisplayLanguage))
                        }
                        Button(onClick = { onDiscardFailed(operation.id) }) {
                            Text(failedDiscardLabel(appDisplayLanguage))
                        }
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
                    SectionTitle("剧集")
                    EpisodeJumpCapsule(
                        episodes = state.seasonEpisodes,
                        selectedEpisodeRef = state.selectedEpisodeRef,
                        playbackTargetRef = state.playbackTargetRef,
                        appDisplayLanguage = appDisplayLanguage,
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
                    appDisplayLanguage = appDisplayLanguage,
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
                SectionTitle(chapterLabel(appDisplayLanguage, ChaptersKey.SectionTitle), modifier = horizontal)
                Spacer(Modifier.height(spacingS))
                ChapterRail(
                    chapters = chapters,
                    appDisplayLanguage = appDisplayLanguage,
                    onChapterClick = { chapter ->
                        val targetRef = state.playbackTargetRef ?: detail.ref
                        onPlay(targetRef, true, chapter.startPosition)
                    },
                    contentPadding = PaddingValues(start = startInset + spacingL, end = endInset + spacingL),
                )
            }

            if (detail.type == MediaType.Series && detail.seasons.isNotEmpty()) {
                Spacer(Modifier.height(spacingL))
                SectionTitle("季", modifier = horizontal)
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
                    appDisplayLanguage = appDisplayLanguage,
                    contentPadding = PaddingValues(start = startInset + spacingL, end = endInset + spacingL),
                )
            }

            if (detail.credits.isNotEmpty()) {
                Spacer(Modifier.height(spacingL))
                SectionTitle("演职人员", modifier = horizontal)
                Spacer(Modifier.height(spacingS))
                CreditRail(
                    credits = detail.credits,
                    appDisplayLanguage = appDisplayLanguage,
                    onPersonClick = onPersonClick,
                    contentPadding = PaddingValues(start = startInset + spacingL, end = endInset + spacingL),
                )
            }

            // 其他服务器上的同一部（ADR-0042 聚合模式 surface 4）：仅在聚合模式开启时渲染。
            // Hidden 整栏不出现；Loading 显示占位；Ready 至少含当前服务器自身（标记且不可点），
            // 弱键命中标「可能是」；Error 显式暴露原因不伪造成功。参与聚合服务器不足两台时展示回退提示。
            CrossServerSection(
                state = state.crossServer,
                appDisplayLanguage = appDisplayLanguage,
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
                    appDisplayLanguage = appDisplayLanguage,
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
                    versionDisplayNames = versionDisplayNames(
                        state.displaySources,
                        state.versionNameContext(),
                    ),
                    dateCreated = state.currentTargetDateCreated,
                    appDisplayLanguage = appDisplayLanguage,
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

/** 详情 hero / 毛玻璃共用图源：Backdrop > Thumbnail > Primary。 */
private fun detailsPageBackdropUrl(detail: MediaDetail): String? =
    detail.images.firstOrNull { it.kind == MediaImageKind.Backdrop }?.fullSizeUrl
        ?: detail.images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.fullSizeUrl
        ?: detail.images.firstOrNull { it.kind == MediaImageKind.Primary }?.fullSizeUrl

/**
 * 透明占位槽：交给 [AsyncMediaImage] 的 loading / error 内容，使其在图片未就绪时**什么都不画**。
 * 默认占位是不透明 `surfaceVariant`，在整窗毛玻璃态下会盖住毛玻璃底、进页时闪成一块纯色。
 */
private val TransparentImageSlot: @Composable () -> Unit = {}

/**
 * Hero 底边渐变：钉在裁剪框上，不随背景 50% 视差。
 * 毛玻璃模式末端透明；纯色模式收到实心 background。
 */
@Composable
private fun DetailsHeroEdgeGradient(
    gradientColor: Color,
    frostedPageBackgroundEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.drawWithCache {
            val brush = if (frostedPageBackgroundEnabled) {
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.45f to Color.Transparent,
                        0.72f to gradientColor.copy(alpha = 0.42f),
                        1.0f to Color.Transparent,
                    ),
                )
            } else {
                Brush.verticalGradient(
                    colors = listOf(Color.Transparent, gradientColor.copy(alpha = 0.6f), gradientColor),
                    startY = size.height * 0.35f,
                    endY = size.height,
                )
            }
            onDrawBehind { drawRect(brush) }
        },
    )
}

/** 仅用于背景层：底边 alpha 淡出溶入整页毛玻璃；不得包住 Logo/信息前景。 */
private fun Modifier.detailsHeroBottomFadeModifier(): Modifier =
    this
        // 离屏 layer（hero = 内容面板高度 × 0.55）：显式 Offscreen。
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to Color.White,
                        DetailsHeroBottomFadeStart to Color.White,
                        1.0f to Color.Transparent,
                    ),
                ),
                blendMode = BlendMode.DstIn,
            )
        }

/**
 * 详情 hero 分轨：
 * - **背景层**：封面大图，纵向视差 50% + 底边淡出（溶入毛玻璃）
 * - **前景层**：Logo / 元信息 / 收藏·已看（与下方内容同滚动速度，全不透明）
 */
@Composable
private fun DetailsHeroBackdrop(
    detail: MediaDetail,
    heroHeight: Dp,
    verticalParallaxScrollPx: Float,
    frostedPageBackgroundEnabled: Boolean,
    onGenreClick: (LibraryId?, GenreRef) -> Unit,
    modifier: Modifier = Modifier,
    onCoverImageLoaded: ((Image) -> Unit)? = null,
    logoActions: @Composable RowScope.() -> Unit = {},
) {
    val backdropUrl = detailsPageBackdropUrl(detail)
    val logoUrl = detail.images.firstOrNull { it.kind == MediaImageKind.Logo }?.url
    val lightLogoUrl = detail.images.firstOrNull { it.kind == MediaImageKind.LogoLight }?.url
    val bgParallaxY = verticalParallaxScrollPx.coerceAtLeast(0f) * DetailsHeroVerticalParallaxFactor
    val gradientColor = MaterialTheme.colorScheme.background
    // 毛玻璃态：hero 图未就绪时什么都不画，透出下方整窗毛玻璃底；纯色态保留默认不透明占位。
    val heroPlaceholderSlot: (@Composable () -> Unit)? =
        if (frostedPageBackgroundEnabled) TransparentImageSlot else null

    Box(modifier = modifier.clip(RectangleShape)) {
        // ── 背景层：封面 + 底边；50% 视差；毛玻璃时底边淡出 ──
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (frostedPageBackgroundEnabled) {
                        Modifier.detailsHeroBottomFadeModifier()
                    } else {
                        Modifier
                    },
                ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { translationY = bgParallaxY },
            ) {
                if (backdropUrl != null) {
                    AsyncMediaImage(
                        url = backdropUrl,
                        contentDescription = detail.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        placeholderLabel = null,
                        // 毛玻璃态图片未就绪时不画任何底（见下方 else 分支的说明）。
                        // AsyncMediaImage 的默认加载 / 错误占位是不透明 surfaceVariant，故必须显式换成空槽。
                        loadingContent = heroPlaceholderSlot,
                        errorContent = heroPlaceholderSlot,
                        // 详情页顶部大图：按源图原始分辨率解码，避免 resize 放大后 upscale 模糊。
                        fullSize = true,
                        onImageLoaded = onCoverImageLoaded ?: {},
                    )
                } else if (!frostedPageBackgroundEnabled) {
                    // 无背景图 URL 时铺不透明 surfaceVariant，与纯色页底衔接（恢复毛玻璃前行为）。
                    //
                    // 毛玻璃态下则整层不画：hero 之下就是导航壳铺满整窗的毛玻璃底，铺不透明底会把它盖住——
                    // 进入详情页时观感即「上一页的毛玻璃底 → 突然一块纯色 → 图到了才换成本片背景」。
                    // 与媒体库推荐区 hero 同一处理（见 LibraryScreen 的 opaquePlaceholder）；差别在于详情页
                    // hero 没有翻页舞台、不存在需要被入场层遮挡的离场页，故无条件透明即可。
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    )
                }
            }
            DetailsHeroEdgeGradient(
                gradientColor = gradientColor,
                frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // ── 前景层：信息与封面 Logo（正常滚动，不受底边淡出影响）──
        BoxWithConstraints(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = spacingL, vertical = spacingL),
            contentAlignment = Alignment.Center,
        ) {
            // Logo 变体（明/暗两版素材）与其文字回退 [DetailsLogoText] 同判据：hero 底边在毛玻璃态会淡出
            // 溶入整页毛玻璃底，logo 正落在该淡出带内，故按真实页面背景判定（ADR-0050）。
            // 注意 gradientColor 仍是主题 background——它给的是渐变**画的颜色**，与「logo 压在什么颜色上」是两件事。
            val useLightLogo = isNeutralPageForegroundLight()
            val resolvedLogoUrl = if (useLightLogo) (lightLogoUrl ?: logoUrl) else (logoUrl ?: lightLogoUrl)
            val logoMaxHeight = heroHeight * 0.22f
            val logoMaxWidth = maxWidth * 0.62f

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (resolvedLogoUrl != null) {
                    AsyncMediaImage(
                        url = resolvedLogoUrl,
                        contentDescription = detail.title,
                        modifier = Modifier
                            .heightIn(min = 56.dp, max = logoMaxHeight)
                            .widthIn(max = logoMaxWidth),
                        contentScale = ContentScale.Fit,
                        loadingContent = { DetailsLogoText(detail.title) },
                        errorContent = { DetailsLogoText(detail.title) },
                    )
                } else {
                    DetailsLogoText(detail.title)
                }
                // logo 下方一行：评分 · 年份 · 时长 · 分级，居中；缺失项自动跳过，全无则不占位。
                DetailsMetaLine(detail = detail, appDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage)
                // 元信息下再一行：流派文字链（无填充、字号与 meta 同行）；可点进入流派列表。
                if (detail.genres.isNotEmpty()) {
                    Spacer(Modifier.height(spacingS))
                    DetailsGenreRow(
                        genres = detail.genres,
                        serverId = detail.ref.serverId,
                        libraryId = detail.libraryId,
                        onGenreClick = onGenreClick,
                    )
                }
                Spacer(Modifier.height(spacingS))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(spacingS),
                    verticalAlignment = Alignment.CenterVertically,
                    content = logoActions,
                )
            }
        }
    }
}

@Composable
private fun DetailsLogoText(title: String) {
    val textColor = detailsNeutralForeground()
    Text(
        text = title,
        style = MaterialTheme.typography.headlineMedium,
        color = textColor,
        fontWeight = FontWeight.Bold,
    )
}

/**
 * 详情页 hero 区及其下方跟随内容（元信息 / 流派 / 简介）用的中性前景色：
 * 暗色主题白、亮色主题黑（与 [DetailsLogoText] 同口径）。
 * 不沿用封面动态取色派生的 onSurfaceVariant——那是带封面主色染色的低强调色，会随封面漂移、显脏。
 * 此处走固定黑白，配合 [pageOverlayTextShadow] 保证在封面图 / 模糊背景 / 纯色背景上都可辨。
 * [emphasized] 为 false 时降到 0.85 alpha 作次要信息，仍保持中性不染色。
 */
@Composable
private fun rememberDetailsHeroContentColor(emphasized: Boolean): Color {
    // 极性由 detailsNeutralForeground 统一决定（与分区标题、顶部按钮等同一结论），
    // 次要层级只在其上降 alpha，不单独再判一次——否则同一页的主/次文本可能落到相反极性。
    val base = detailsNeutralForeground()
    return if (emphasized) base else base.copy(alpha = 0.85f)
}

/** hero 图片顶部区域亮度低于此值视为暗背景（需亮色按钮）。沿用项目既有 0.5 明暗分界。 */
private const val DetailsHeroDarkLuminanceThreshold = 0.5f

/**
 * 详情页顶部悬浮按钮（返回 / 刷新 / 页面标题）的明暗判定（ADR-0050 §5 顶部按钮小节）。
 *
 * 返回 `true` = 亮色按钮（暗背景）、`false` = 暗色按钮（亮背景）、`null` = 用主题默认色。
 *
 * **刻意不与页面文本共用一套判据。** 按钮位于页面顶端，压在 hero 原图的**顶部区域**上——那里既没有
 * 内容区遮罩（hero 画在遮罩之上），图也没有模糊（模糊只发生在导航壳背景层）。因此
 * [heroImageLuminance]（[HeroImageLuminanceAnalyzer] 采样顶部 25%）是比「整页模糊平均色 + 遮罩」
 * 更贴按钮位置的判据：一张整体偏暗但顶部有亮天空的横图，整页平均会判「暗」而给出白色按钮，
 * 白图标压在亮天空上恰好不可读。故只在下面两种「hero 原图判不出来」的情况才回退到页面背景：
 *
 * - [heroImageLuminance] 为 null（图未加载完 / 无 backdrop）：此时 hero 区透出的正是毛玻璃合成背景。
 * - 按钮已滚出 hero 区（[scrollPx] 越过 `heroHeightPx - buttonAreaHeightPx`）：按钮此后一直压在页面背景上。
 *
 * 回退用的 [pageForegroundLight] 必须来自 `isNeutralPageForegroundLight()`，即与同背景上的分区标题、
 * 简介等**完全同一个结论**——按钮与页面文本共处一个背景时同色是硬要求。曾因这里另用
 * `background.luminance() < 0.5f` 而在中间调出现「按钮白、分区标题黑」（ADR-0050 v1.2）。
 *
 * 回退时若毛玻璃未生效（[frostedPageBackgroundActive] 为 false），保留原有的 `null`（主题默认色）语义，
 * 不把非毛玻璃页的按钮改成纯黑 / 纯白。
 */
internal fun detailsTopButtonUseLightButtons(
    scrollPx: Float,
    heroHeightPx: Float,
    buttonAreaHeightPx: Float,
    heroImageLuminance: Float?,
    pageForegroundLight: Boolean,
    frostedPageBackgroundActive: Boolean,
): Boolean? = if (scrollPx < heroHeightPx - buttonAreaHeightPx) {
    heroImageLuminance?.let { it < DetailsHeroDarkLuminanceThreshold }
        ?: pageForegroundLight.takeIf { frostedPageBackgroundActive }
} else {
    pageForegroundLight
}

/**
 * 按当前主题明暗给出的中性前景基色（暗色主题白、亮色主题黑）。
 *
 * 这是**未经对比度校正**的偏好色；毛玻璃下的实际取值由 [readableOnPageBackground] 按真实页面背景决定
 * （ADR-0050）。毛玻璃关闭时二者等价，即本页改动前的行为。
 */
@Composable
private fun detailsNeutralForeground(): Color = neutralPageForegroundColor()

/**
 * logo 下方元信息行：评分 · 年份 · 时长 · 分级，居中一行。
 * 各项缺失自动跳过，全部缺失则整行不渲染（不占位）。评分保留 ★ 前缀；
 * 时长走精简格式（[formatRuntimeCompact]，有小时省秒）。
 */
@Composable
private fun DetailsMetaLine(detail: MediaDetail, appDisplayLanguage: AppDisplayLanguage) {
    val metaParts = buildList {
        detail.communityRating?.let { add("★ ${formatRating(it)}") }
        detail.productionYearRangeLabel(appDisplayLanguage)?.let { add(it) }
        detail.runtime?.let { add(formatRuntimeCompact(it, appDisplayLanguage)) }
        detail.contentRating?.let { add(it) }
    }
    if (metaParts.isEmpty()) return
    Spacer(Modifier.height(spacingS))
    Text(
        text = metaParts.joinToString("  ·  "),
        // 覆盖在封面 hero 上：走中性黑白（不吃封面动态染色）+ 主题自适应阴影，避免随封面漂移/糊在亮部。
        style = MaterialTheme.typography.bodyMedium.copy(shadow = pageOverlayTextShadow()),
        color = rememberDetailsHeroContentColor(emphasized = false),
    )
}

// 详情页年份：与媒体卡片（LibraryScreen.productionYearRangeLabel）保持同一口径。
// - 剧集：显示整部剧的年份区间（起始年-结束年），无结束年时用「至今/Present」；不随所选季变化。
// - 电影/无区间条目：显示单一年份（productionYear 缺失时 mapper 已用 PremiereDate 回退）。
private fun MediaDetail.productionYearRangeLabel(language: AppDisplayLanguage): String? {
    val startYear = productionYear ?: return productionEndYear?.toString()
    val endYear = productionEndYear
    return when {
        endYear != null && endYear != startYear -> "$startYear-$endYear"
        endYear == null && type == MediaType.Series -> "$startYear-${language.ongoingYearLabel()}"
        else -> startYear.toString()
    }
}

private fun AppDisplayLanguage.ongoingYearLabel(): String = when (this) {
    AppDisplayLanguage.SimplifiedChinese -> "至今"
    else -> "Present"
}

// 精简时长：有小时显示「X小时Y分」（省秒），不足一小时显示「Y分」，不足一分显示「Z秒」。
// meta 行为一眼概览，不需要秒级精度。
private fun formatRuntimeCompact(duration: Duration, appDisplayLanguage: AppDisplayLanguage): String {
    val totalSeconds = duration.inWholeSeconds
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return when (appDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> when {
            hours > 0 -> "${hours}小时${minutes}分"
            minutes > 0 -> "${minutes}分"
            else -> "${seconds}秒"
        }
        else -> when {
            hours > 0 -> "${hours}h ${minutes}m"
            minutes > 0 -> "${minutes}m"
            else -> "${seconds}s"
        }
    }
}

/**
 * logo 元信息下方的流派行：居中换行；与上方 meta 同行等大、无填充底板。
 * 悬停/焦点用字色 + 下划线高亮；点击进入对应流派媒体列表。
 * [libraryId] 可空：空时仍回调，列表侧不带 ParentId、按流派名过滤。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailsGenreRow(
    genres: List<String>,
    serverId: me.paxton.yanamix.domain.id.ServerId,
    libraryId: LibraryId?,
    onGenreClick: (LibraryId?, GenreRef) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(spacingS, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(spacingXS),
    ) {
        genres.forEach { genreName ->
            DetailsGenreLabel(
                name = genreName,
                onClick = {
                    // 详情仅有流派名：GenreId 用名占位，MediaList 侧走 Genres 名过滤。
                    onGenreClick(
                        libraryId,
                        GenreRef(
                            serverId = serverId,
                            genreId = GenreId(genreName),
                            name = genreName,
                        ),
                    )
                },
            )
        }
    }
}

/**
 * 流派文字链：字号对齐 [DetailsMetaLine]（bodyMedium），中性黑白配色（脱离封面动态染色），
 * 无填充、无描边；悬停/焦点/按压时提至全不透明并加下划线，保证在封面 hero 上可辨。
 */
@Composable
private fun DetailsGenreLabel(
    name: String,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isPressed by interactionSource.collectIsPressedAsState()
    val highlighted = isHovered || isFocused || isPressed
    val contentColor = rememberDetailsHeroContentColor(emphasized = highlighted)
    Text(
        text = name,
        // 与上方信息行 DetailsMetaLine 同字号 + 同款覆盖阴影（封面 hero 上可辨）。
        style = MaterialTheme.typography.bodyMedium.copy(shadow = pageOverlayTextShadow()),
        color = contentColor,
        textDecoration = if (highlighted) TextDecoration.Underline else TextDecoration.None,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            // padding 在 clickable/hoverable 之前：扩大可点/可悬停区域。
            .padding(horizontal = spacingXS, vertical = 2.dp)
            .hoverable(interactionSource)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            ),
    )
}

@Composable
private fun ActionRow(
    state: DetailsUiState.Content,
    appDisplayLanguage: AppDisplayLanguage,
    onPlay: (MediaRef, Boolean, Duration?) -> Unit,
    onSelectAudioTrack: (String?) -> Unit,
    onSelectSubtitleTrack: (String?) -> Unit,
    onSelectSource: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tracks = state.tracks
    val selectedSource = state.sources.firstOrNull { it.id == state.selectedTracks.preferredSourceId }
        ?: state.sources.firstOrNull()
    val orientationUi = me.paxton.yanamix.ui.adaptive.LocalOrientationUi.current
    val isPortrait = orientationUi == me.paxton.yanamix.ui.adaptive.OrientationUi.PortraitUi

    if (isPortrait) {
        // 竖屏 UI：三行居中 —— 第一行播放按钮；第二行三分胶囊（版本/音轨/字幕，无数据段隐藏）；第三行版本标签。
        Column(
            modifier = modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacingS),
        ) {
            // 第一行：播放按钮
            PlayButton(
                button = state.playbackButton,
                modifier = Modifier.width(DetailsPlayButtonWidth),
                onClick = { state.playbackTargetRef?.let { onPlay(it, true, null) } },
            )
            // 第二行：版本 + 音轨 + 字幕合并为单个三分胶囊；任一段无数据则隐藏该段，全无则整胶囊不显示。
            TrackSegmentedPicker(
                sources = state.displaySources,
                versionDisplayNames = versionDisplayNames(state.displaySources, state.versionNameContext()),
                selectionEnabled = state.trackSelectionEnabled,
                selectedSourceId = state.selectedTracks.preferredSourceId,
                tracks = tracks,
                previewState = state.trackPreviewState,
                appDisplayLanguage = appDisplayLanguage,
                selectedAudioTrackId = state.selectedTracks.audioTrackId,
                selectedSubtitleTrackId = state.selectedTracks.subtitleTrackId,
                onSelectSource = onSelectSource,
                onSelectAudioTrack = onSelectAudioTrack,
                onSelectSubtitleTrack = onSelectSubtitleTrack,
                fillWidth = true,
            )
            // 第三行：版本标签。切集加载态标签未就绪也保留等高占位，防止下方简介上移侵占其位置（问题②）。
            ReservedSourceTagRow(selectedSource)
        }
    } else {
        // 横屏 UI：宽度不足时，轨道选择器与版本标签整体换到播放按钮下方。
        LandscapeActionLayout(
            modifier = modifier.fillMaxWidth(),
            playButton = {
                PlayButton(
                    button = state.playbackButton,
                    modifier = Modifier.width(DetailsPlayButtonWidth),
                    onClick = { state.playbackTargetRef?.let { onPlay(it, true, null) } },
                )
            },
            controls = { stacked, includeSourceTags ->
                LandscapeActionControls(
                    state = state,
                    tracks = tracks,
                    selectedSource = selectedSource,
                    appDisplayLanguage = appDisplayLanguage,
                    stacked = stacked,
                    includeSourceTags = includeSourceTags,
                    onSelectAudioTrack = onSelectAudioTrack,
                    onSelectSubtitleTrack = onSelectSubtitleTrack,
                    onSelectSource = onSelectSource,
                )
            },
        )
    }
}

@Composable
private fun LandscapeActionLayout(
    playButton: @Composable () -> Unit,
    controls: @Composable (stacked: Boolean, includeSourceTags: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    SubcomposeLayout(modifier = modifier) { constraints ->
        val looseConstraints = Constraints(
            minWidth = 0,
            maxWidth = Constraints.Infinity,
            minHeight = 0,
            maxHeight = constraints.maxHeight,
        )
        val gap = spacingS.roundToPx()
        val playPlaceable = subcompose(LandscapeActionSlot.Play) {
            Box { playButton() }
        }.first().measure(looseConstraints)
        val dividerPlaceable = subcompose(LandscapeActionSlot.Divider) {
            Box(
                modifier = Modifier.height(buttonMinHeight),
                contentAlignment = Alignment.Center,
            ) {
                VerticalDivider(modifier = Modifier.height(32.dp))
            }
        }.first().measure(looseConstraints)
        val inlineControlsHeaderPlaceable = subcompose(LandscapeActionSlot.InlineControlsHeader) {
            Box { controls(false, false) }
        }.first().measure(looseConstraints)
        val oneLineWidth = playPlaceable.width + gap + dividerPlaceable.width + gap + inlineControlsHeaderPlaceable.width
        val useOneLine = oneLineWidth <= constraints.maxWidth

        if (useOneLine) {
            val controlsX = playPlaceable.width + gap + dividerPlaceable.width + gap
            val inlineControlsPlaceable = subcompose(LandscapeActionSlot.InlineControls) {
                Box { controls(false, true) }
            }.first().measure(
                Constraints(
                    minWidth = 0,
                    maxWidth = (constraints.maxWidth - controlsX).coerceAtLeast(0),
                    minHeight = 0,
                    maxHeight = constraints.maxHeight,
                )
            )
            val height = maxOf(playPlaceable.height, dividerPlaceable.height, inlineControlsPlaceable.height)
            layout(width = constraints.maxWidth, height = height) {
                playPlaceable.placeRelative(0, 0)
                val dividerX = playPlaceable.width + gap
                dividerPlaceable.placeRelative(dividerX, 0)
                inlineControlsPlaceable.placeRelative(controlsX, 0)
            }
        } else {
            val stackedControlsPlaceable = subcompose(LandscapeActionSlot.StackedControls) {
                Box { controls(true, true) }
            }.first().measure(
                Constraints(
                    minWidth = 0,
                    maxWidth = constraints.maxWidth,
                    minHeight = 0,
                    maxHeight = constraints.maxHeight,
                )
            )
            val height = playPlaceable.height + gap + stackedControlsPlaceable.height
            layout(width = constraints.maxWidth, height = height) {
                playPlaceable.placeRelative(0, 0)
                stackedControlsPlaceable.placeRelative(0, playPlaceable.height + gap)
            }
        }
    }
}

private enum class LandscapeActionSlot { Play, Divider, InlineControlsHeader, InlineControls, StackedControls }

@Composable
private fun LandscapeActionControls(
    state: DetailsUiState.Content,
    tracks: me.paxton.yanamix.videoplayer.api.PlayerTracks?,
    selectedSource: MediaSourceInfo?,
    appDisplayLanguage: AppDisplayLanguage,
    stacked: Boolean,
    includeSourceTags: Boolean,
    onSelectAudioTrack: (String?) -> Unit,
    onSelectSubtitleTrack: (String?) -> Unit,
    onSelectSource: (String?) -> Unit,
) {
    Column {
        // 版本/音轨/字幕合并为单个三分胶囊；横屏堆叠时填满宽度，内联时按内容宽度。
        TrackSegmentedPicker(
            sources = state.displaySources,
            versionDisplayNames = versionDisplayNames(state.displaySources, state.versionNameContext()),
            selectionEnabled = state.trackSelectionEnabled,
            selectedSourceId = state.selectedTracks.preferredSourceId,
            tracks = tracks,
            previewState = state.trackPreviewState,
            appDisplayLanguage = appDisplayLanguage,
            selectedAudioTrackId = state.selectedTracks.audioTrackId,
            selectedSubtitleTrackId = state.selectedTracks.subtitleTrackId,
            onSelectSource = onSelectSource,
            onSelectAudioTrack = onSelectAudioTrack,
            onSelectSubtitleTrack = onSelectSubtitleTrack,
            fillWidth = stacked,
        )
        if (includeSourceTags) {
            // 切集加载态标签未就绪也保留等高占位，防止下方简介上移侵占其位置（问题②）。
            ReservedSourceTagRow(selectedSource)
        }
    }
}

@Composable
private fun FavoriteButton(
    state: DetailsUiState.Content,
    onToggleFavorite: () -> Unit,
) {
    val isFavorite = state.detail.isFavorite
    YanamixIconButton(
        onClick = onToggleFavorite,
        contentDescription = if (isFavorite) "已收藏" else "收藏",
    ) {
        Icon(
            imageVector = if (isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
            contentDescription = null,
            // 收藏红是品牌语义色，不参与对比度校正；未收藏态的中性色按真实背景自适应（ADR-0050）。
            tint = if (isFavorite) {
                Color(0xFFE53935)
            } else {
                readableOnPageBackground(MaterialTheme.colorScheme.onSurface)
            },
        )
    }
}

/**
 * 标记已看 / 取消标记已看主按钮，位于 logo 下方按钮行（与收藏按钮并列）。
 * 作用于**详情主体**（剧集根 / 电影自身，ADR-0047 §6），与播放按钮（作用于当前播放目标）语义不同：
 * 选择集 / 季不改变本按钮状态，点它也不改选集。
 */
@Composable
private fun MarkWatchedButton(
    isWatched: Boolean,
    onToggle: () -> Unit,
    appDisplayLanguage: AppDisplayLanguage,
) {
    YanamixIconButton(
        onClick = onToggle,
        contentDescription = watchedToggleContentDescription(appDisplayLanguage, isWatched),
    ) {
        Icon(
            imageVector = if (isWatched) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle,
            contentDescription = null,
            // 已看态用主题强调色（语义色，不校正）；未标记态的中性色按真实背景自适应（ADR-0050）。
            tint = if (isWatched) {
                MaterialTheme.colorScheme.primary
            } else {
                readableOnPageBackground(MaterialTheme.colorScheme.onSurface)
            },
        )
    }
}

@Composable
private fun PlayButton(
    button: PlaybackButtonState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(percent = 50)
    Box(
        modifier = modifier
            .height(buttonMinHeight)
            .clip(shape)
            .background(MaterialTheme.colorScheme.primary)
            .alpha(if (button.enabled) 1f else 0.38f)
            .clickable(enabled = button.enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        // 进度填充：按 position/duration 百分比，duration 缺失则不填；与外层共享胶囊裁剪。
        // 切集时进度比例变化（如 30%→新集 0%）用 animateFloatAsState 平滑伸缩，而非瞬跳。
        val targetFraction = button.progressFraction ?: 0f
        val animatedFraction by animateFloatAsState(targetFraction, label = "playButtonProgress")
        if (animatedFraction > 0f) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight()
                    .fillMaxWidth(animatedFraction)
                    .background(MaterialTheme.colorScheme.primaryContainer),
            )
        }
        // 文案分两层同布局绘制，按进度切分点互补裁切，各自取所压底色的配对 on 色。
        // 单色在此处无解：暗色下 primary(L≈0.36) 与 primaryContainer(L≈0.04) 的可读区间不相交，
        // 任何单一文本色都必然在其中一段跌破 WCAG 4.5:1（原实现两段都用 onPrimary，
        // 进度覆盖段只有约 1.5:1，进度扫过文字即不可读）。
        PlayButtonLabel(
            button = button,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.matchParentSize().clipToProgressSide(animatedFraction, filled = true),
        )
        PlayButtonLabel(
            button = button,
            color = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.matchParentSize().clipToProgressSide(animatedFraction, filled = false),
        )
    }
}

/**
 * 按进度切分点裁切绘制：[filled]=true 只画进度填充侧（左），false 只画未填充侧（右）。
 * 两侧互补，合起来等于完整文案；[fraction] 为 0 或 1 时其中一侧被裁成零宽，
 * 渲染结果与单色实现一致，故不需要额外分支。
 */
private fun Modifier.clipToProgressSide(fraction: Float, filled: Boolean) = drawWithContent {
    val split = size.width * fraction
    if (filled) {
        clipRect(right = split) { this@drawWithContent.drawContent() }
    } else {
        clipRect(left = split) { this@drawWithContent.drawContent() }
    }
}

/**
 * 播放按钮的文案层。两层实例共用同一 [button] 与动画规格，故文案切换的 crossfade 同步；
 * 差异只在 [color] 与外部传入的裁切范围。
 *
 * 文案变化（切集导致「播放 / 继续」等文案切换）段内 crossfade，不硬切。
 * resolving（摘要态剧集，播放目标未定）时渲染进行中指示而非文案：与选轨胶囊的
 * Loading 相位同一处理方式，避免显示「暂无可播放剧集」这句在摘要态并不成立的话。
 */
@Composable
private fun PlayButtonLabel(
    button: PlaybackButtonState,
    color: Color,
    modifier: Modifier = Modifier,
) {
    // 「撑满按钮以承载裁切」与「文案布局」必须分两层：裁切要按按钮全宽算切分点，故外层需 matchParentSize；
    // 但 AnimatedContent 会把收到的约束原样递给内容，若让它自己撑满，Text 就拿到 minHeight=48dp 精确约束
    // 被拉满整高、字形绘于节点顶部（曾因此竖直顶对齐）。外层 Box 默认不传递 min 约束，
    // 内层 AnimatedContent 因此回到 wrap-content 并由 Box 居中，几何与未分段前完全一致。
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        AnimatedContent(
            targetState = if (button.resolving) null else button.text,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "playButtonText",
        ) { text ->
            if (text == null) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = color,
                )
            } else {
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelLarge,
                    color = color,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = spacingL),
                )
            }
        }
    }
}

private data class TrackOption(val id: String, val label: String, val subtitle: String? = null)

// 胶囊的三种相位：加载中 / 不可用 / 就绪。三相位共用同一 Row 结构（三段占位），
// 让 Loading→Ready 在胶囊内部就地过渡，而不是切换到另一套组件再整块淡入（问题③）。
/**
 * 选轨胶囊的四个相位。
 *
 * [CachedPreview] 是 ADR-0057 新增的：本地缓存已还原出**真实**的版本 / 音轨 / 字幕文案，
 * 但真协商（`resolvePlayback`）还没回来。故它显示真值而**不可点**——
 * 一次选择会写 `preferredSourceId` 并影响真实播放，而缓存里的 source id 可能已经不在服务器上
 * （换过文件 / 转码档变了）。可点就等于允许用户对陈旧数据下决定。
 *
 * 与 [Loading] 的区别正是「有内容可看」与「什么都没有」：[Loading] 画三段占位转圈，
 * [CachedPreview] 画三段真文案。
 */
private enum class CapsulePhase { Loading, CachedPreview, Unavailable, Ready }

/**
 * 三分胶囊选择器：把「版本 / 音轨 / 字幕」三个原分离的选轨器合并为单个圆角胶囊，
 * 三段紧邻、中间以细分隔线分隔，点击某段弹出该段下拉。任一段无数据则隐藏该段；
 * 全部无数据时整胶囊不渲染。[fillWidth]=true 时各段均分宽度（竖屏 / 横屏堆叠），
 * 否则按内容宽度（横屏内联，与播放按钮同行）。
 */
@Composable
private fun TrackSegmentedPicker(
    sources: List<MediaSourceInfo>,
    versionDisplayNames: Map<String, String>,
    selectedSourceId: String?,
    tracks: me.paxton.yanamix.videoplayer.api.PlayerTracks?,
    previewState: TrackPreviewState,
    appDisplayLanguage: AppDisplayLanguage,
    selectedAudioTrackId: String?,
    selectedSubtitleTrackId: String?,
    /**
     * 这些段此刻能不能点（ADR-0057）。false = 内容来自本地缓存，只能看不能选：一次选择会写
     * `preferredSourceId` 并影响真实播放，而缓存里的 source id 可能已经不在服务器上。
     */
    selectionEnabled: Boolean,
    onSelectSource: (String?) -> Unit,
    onSelectAudioTrack: (String?) -> Unit,
    onSelectSubtitleTrack: (String?) -> Unit,
    fillWidth: Boolean,
    modifier: Modifier = Modifier,
) {
    // 有内容可显示（无论来自真协商还是本地缓存）就不画占位：占位是「什么都不知道」的表达，
    // 而此刻我们知道版本 / 音轨 / 字幕分别是什么，只是还不能让用户改（见 selectionEnabled）。
    val phase = when {
        previewState == TrackPreviewState.Unavailable -> CapsulePhase.Unavailable
        sources.isNotEmpty() && !selectionEnabled -> CapsulePhase.CachedPreview
        previewState == TrackPreviewState.Loading -> CapsulePhase.Loading
        else -> CapsulePhase.Ready
    }

    val selectedSource = sources.firstOrNull { it.id == selectedSourceId } ?: sources.firstOrNull()
    // 轨道来源：真协商的 [tracks] 优先；它为 null（缓存态）时退到所选版本自带的轨道。
    // 少了这个回退，缓存态就只有「版本」一段有内容、音轨与字幕两段恒空——而那两段恰是本轮要提前的东西。
    val displayTracks = tracks ?: selectedSource?.tracks
    val audioOptions = displayTracks?.audio?.map { TrackOption(it.id, it.displayName ?: it.language ?: it.id) } ?: emptyList()
    val subtitleOptions = displayTracks?.subtitles?.map {
        TrackOption(
            id = it.id,
            label = it.displayName ?: it.title ?: it.language ?: it.id,
            subtitle = subtitleLanguageCodeSummary(it.language, it.title ?: it.displayName),
        )
    } ?: emptyList()

    // Ready 相位的真实分段：仅保留有数据的段（版本需 sources 非空；音轨需有音轨；字幕需有字幕，无字幕时整段隐藏）。
    // 段 lambda 在 RowScope 上下文中执行，weight(1f) 在此处构建后传入段按钮（段按钮自身无 RowScope 接收者）。
    val readySegments: List<@Composable RowScope.() -> Unit> = buildList {
        if (sources.isNotEmpty() && selectedSource != null) {
            add {
                TrackSegmentButton(
                    label = "版本",
                    selectedLabel = selectedSource.versionTitle(versionDisplayNames),
                    modifier = if (fillWidth) Modifier.weight(1f) else Modifier,
                    // 缓存态只能看不能选（ADR-0057）：标签是真的，但一次选择会写 preferredSourceId
                    // 并影响真实播放，而缓存里的 source id 可能已经不在服务器上。
                    enabled = selectionEnabled,
                ) { onDismiss ->
                    sources.forEach { source ->
                        SourceDropdownItem(
                            source = source,
                            displayName = source.versionTitle(versionDisplayNames),
                            onClick = { onDismiss(); onSelectSource(source.id) },
                        )
                    }
                }
            }
        }
        if (audioOptions.isNotEmpty()) {
            add {
                TrackSegmentButton(
                    label = "音轨",
                    selectedLabel = audioOptions.firstOrNull { it.id == selectedAudioTrackId }?.label ?: "默认",
                    modifier = if (fillWidth) Modifier.weight(1f) else Modifier,
                    enabled = selectionEnabled,
                ) { onDismiss ->
                    audioOptions.forEach { option ->
                        YanamixDropdownMenuItem(
                            text = option.label,
                            onClick = { onDismiss(); onSelectAudioTrack(option.id) },
                        )
                    }
                }
            }
        }
        if (subtitleOptions.isNotEmpty()) {
            add {
                TrackSegmentButton(
                    label = "字幕",
                    selectedLabel = subtitleOptions.firstOrNull { it.id == selectedSubtitleTrackId }?.label
                        ?: if (selectedSubtitleTrackId == null) "关闭" else "默认",
                    modifier = if (fillWidth) Modifier.weight(1f) else Modifier,
                    enabled = selectionEnabled,
                ) { onDismiss ->
                    YanamixDropdownMenuItem(
                        text = "关闭",
                        onClick = { onDismiss(); onSelectSubtitleTrack(null) },
                    )
                    subtitleOptions.forEach { option ->
                        YanamixDropdownMenuItem(
                            text = option.label,
                            subtitle = option.subtitle,
                            onClick = { onDismiss(); onSelectSubtitleTrack(option.id) },
                        )
                    }
                }
            }
        }
    }
    // 有内容却没有任何真实分段：整胶囊不渲染（无版本/音轨/字幕数据）。缓存态同理——
    // 它和 Ready 一样是「有内容」的相位，只是不可选，故共用这条判定。
    if ((phase == CapsulePhase.Ready || phase == CapsulePhase.CachedPreview) && readySegments.isEmpty()) return

    // 实际渲染的分段：Ready / CachedPreview 用真实分段；Loading/Unavailable 用三段固定占位（版本/音轨/字幕），
    // 保持三段结构不变，让 Loading→Ready 在同一 Row 内就地过渡，而不是切换到另一套组件再整块淡入（问题③）。
    // CachedPreview 走真实分段是本轮的要点：缓存已经知道版本 / 音轨 / 字幕是什么，
    // 画占位等于把已知信息藏起来，用户仍旧对着三段转圈。
    val unavailableLabel = trackUnavailableLabel(appDisplayLanguage)
    val segments: List<@Composable RowScope.() -> Unit> = when (phase) {
        CapsulePhase.Ready, CapsulePhase.CachedPreview -> readySegments
        else -> listOf("版本", "音轨", "字幕").map { label ->
            {
                TrackSegmentButton(
                    label = label,
                    selectedLabel = unavailableLabel,
                    modifier = if (fillWidth) Modifier.weight(1f) else Modifier,
                    enabled = false,
                    loading = phase == CapsulePhase.Loading,
                ) {}
            }
        }
    }

    Row(
        modifier = modifier
            .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
            .height(buttonMinHeight)
            .clip(RoundedCornerShape(percent = 50))
            // 主题色实心底：毛玻璃页上不可透明，否则与页底糊成一片。见 capsuleContainerColor。
            .background(capsuleContainerColor())
            .border(
                width = 1.dp,
                color = capsuleOutlineColor(),
                shape = RoundedCornerShape(percent = 50),
            )
            // 内容宽度变化（分段数量变化、内联态文字长度变化）时平滑伸缩（问题①）。
            // 竖屏 fillWidth 时宽度恒为满宽，此处仅对横屏内联的宽度变化生效。
            .animateContentSize(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        segments.forEachIndexed { index, segment ->
            if (index > 0) {
                VerticalDivider(
                    modifier = Modifier.height(24.dp),
                    color = capsuleOutlineColor(),
                )
            }
            segment()
        }
    }
}

/**
 * 选轨胶囊 / 版本标签的实心底色：中性 surface 往 secondaryContainer 挪一小段。
 *
 * 直接用 secondaryContainer 会得到一整块饱和色（深色态 0xFF233A6A 是中蓝），压在页底上过重、
 * 抢掉同行播放按钮的主次层级。但退回纯 surface 又几乎不跟随主题——surface 深色态是固定灰蓝，
 * 浅色态仅染 3% primary（resolveColorScheme 的 adjustLightSidebar）。
 *
 * 故以 surface 为基底、向 secondaryContainer 插值 [CapsuleTonalStrength]：明度仍贴近页底一侧，
 * 只带上主题色相。取 secondary 系而非 primary 系，是把 primary / primaryContainer
 * 留给播放按钮及其进度段的语义。
 */
@Composable
internal fun capsuleContainerColor(): Color = lerp(
    MaterialTheme.colorScheme.surface,
    MaterialTheme.colorScheme.secondaryContainer,
    CapsuleTonalStrength,
)

/**
 * 选轨胶囊 / 版本标签的描边与分隔线色：沿用中性的 outlineVariant。
 *
 * 底色只带 [CapsuleTonalStrength] 这一点色相、明度仍在 surface 档，故 surface 系的
 * outlineVariant 与它的关系与改色前一致，不需要换成 secondary 系。
 */
@Composable
internal fun capsuleOutlineColor(): Color = MaterialTheme.colorScheme.outlineVariant

/**
 * 胶囊中的单段按钮：显示「label：selectedLabel」，点击弹出 [dropdown] 内容。
 * [modifier] 由调用方在 RowScope 中构建（fillWidth 时传 weight(1f) 均分宽度，否则按内容宽度）。
 */
@Composable
private fun TrackSegmentButton(
    label: String,
    selectedLabel: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    dropdown: @Composable (onDismiss: () -> Unit) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .height(buttonMinHeight)
            .clickable(enabled = enabled) { expanded = true }
            .padding(horizontal = spacingM),
        contentAlignment = Alignment.Center,
    ) {
        // Loading↔文字、以及文字内容变化都在段内 crossfade：spinner→文字不闪切，选中标签变化平滑淡换（问题①③）。
        // key 用 loading + 完整文案，任一变化即触发一次淡入淡出；宽度伸缩交给外层 Row 的 animateContentSize。
        val content = if (loading) null else "$label：$selectedLabel"
        AnimatedContent(
            targetState = content,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "trackSegmentContent",
        ) { text ->
            if (text == null) {
                CircularProgressIndicator(
                    modifier = Modifier.width(18.dp).height(18.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        YanamixDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            // 函数类型调用不能用命名参数，按位置传 onDismiss（= 关闭本段下拉）。
            dropdown { expanded = false }
        }
    }
}

@Composable
private fun SourceDropdownItem(
    source: MediaSourceInfo,
    displayName: String,
    onClick: () -> Unit,
) {
    val tags = source.versionTags()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = spacingL, vertical = spacingS),
    ) {
        Text(
            text = displayName,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (tags.isNotEmpty()) {
            Spacer(Modifier.height(spacingXS))
            Row(horizontalArrangement = Arrangement.spacedBy(spacingXS)) {
                tags.forEach { tag -> SourceTag(tag) }
            }
        }
    }
}

/**
 * 保留行高的版本标签行：即使 source 为空或无标签（切集加载态 sources 尚未就绪），也用一枚不可见占位标签
 * 保留同等行高，防止未加载时下方简介上移侵占标签行位置（问题②）。占位用真实 [SourceTag] 渲染后 alpha 置零，
 * 行高随字体/密度自动适配，不硬编码 dp。竖屏与横屏（简介统一在动作块下方）均调用此版本。
 */
@Composable
private fun ReservedSourceTagRow(source: MediaSourceInfo?) {
    val tags = source?.versionTags().orEmpty()
    Row(
        modifier = Modifier
            .horizontalScroll(rememberScrollState())
            .padding(top = spacingXS),
        horizontalArrangement = Arrangement.spacedBy(spacingXS),
    ) {
        if (tags.isEmpty()) {
            Box(Modifier.alpha(0f)) { SourceTag(" ") }
        } else {
            tags.forEach { tag -> SourceTag(tag) }
        }
    }
}

@Composable
private fun SourceTag(text: String) {
    val shape = RoundedCornerShape(spacingXS)
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        // 次要信息用 onSurfaceVariant：它不是「半透明的 onSurface」，而是另一档仍保持高对比度的色调
        // （深色 0xFFC4C6D0 / 浅色 0xFF44474F）。底色只带 CapsuleTonalStrength 那点色相、仍属 surface
        // 家族，故 surface 系的配对色依然成立且对比度充足。
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier
            // 主题色实心底：与选轨胶囊同源（见 capsuleContainerColor），毛玻璃页上保持可读、不透底。
            // 版本标签紧贴在胶囊下方、同属一组信息，两者底色必须同源，否则换主题时一处变色一处不变、
            // 或着色浓度不一致。
            .background(
                color = capsuleContainerColor(),
                shape = shape,
            )
            .border(
                width = 1.dp,
                color = capsuleOutlineColor(),
                shape = shape,
            )
            .padding(horizontal = spacingS, vertical = 2.dp),
    )
}

private fun String.toCreditCategoryLabel(appDisplayLanguage: AppDisplayLanguage): String = when (appDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> when (this) {
        "Actor" -> "演员"
        "Director" -> "导演"
        "Writer" -> "编剧"
        "Producer" -> "制片"
        "GuestStar" -> "客串"
        else -> this
    }
    else -> this
}

// 「标记已看」按钮无障碍描述：经 AppDisplayLanguage 分支提供（当前锁定简中，else 为英文回退），
// 为后续多语言解锁预留唯一入口，与 toCreditCategoryLabel 同构。
private fun watchedToggleContentDescription(appDisplayLanguage: AppDisplayLanguage, isWatched: Boolean): String =
    when (appDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese ->
            if (isWatched) "已看，点击取消标记" else "标记已看"
        else -> if (isWatched) "Watched — tap to clear" else "Mark as watched"
    }

// 「标记已看」写回失败提示文案：同上经 AppDisplayLanguage 分支提供。
private fun watchedErrorLabel(appDisplayLanguage: AppDisplayLanguage, message: String): String =
    when (appDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> "标记已看失败：$message"
        else -> "Failed to update watched: $message"
    }

private fun seasonWatchedRefreshErrorLabel(appDisplayLanguage: AppDisplayLanguage, message: String): String =
    when (appDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> "观看状态已提交，但刷新失败：$message"
        else -> "Watched state was submitted, but refresh failed: $message"
    }

internal fun failedOperationLabel(
    appDisplayLanguage: AppDisplayLanguage,
    operation: PendingOperationRecord,
): String {
    val detail = operation.lastErrorDetail?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""
    val prefix = when (appDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> when (operation.kind) {
            PendingOperationKind.SetFavorite -> "收藏同步失败"
            PendingOperationKind.SetWatched -> "观看状态同步失败"
            PendingOperationKind.SetProgress -> "播放进度同步失败"
        }
        else -> when (operation.kind) {
            PendingOperationKind.SetFavorite -> "Favorite sync failed"
            PendingOperationKind.SetWatched -> "Watched state sync failed"
            PendingOperationKind.SetProgress -> "Playback progress sync failed"
        }
    }
    return prefix + detail
}

internal fun failedRetryLabel(appDisplayLanguage: AppDisplayLanguage): String = when (appDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "重试"
    else -> "Retry"
}

internal fun failedDiscardLabel(appDisplayLanguage: AppDisplayLanguage): String = when (appDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "丢弃"
    else -> "Discard"
}

private fun trackUnavailableLabel(appDisplayLanguage: AppDisplayLanguage): String =
    when (appDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> "不可用"
        else -> "Unavailable"
    }

@Composable
private fun EpisodeRail(
    episodes: List<EpisodeSummary>,
    selectedEpisodeRef: MediaRef?,
    selectionSyncNonce: Int,
    onEpisodeClick: (me.paxton.yanamix.domain.id.MediaId) -> Unit,
    episodeWatched: (EpisodeSummary) -> Boolean,
    onToggleEpisodeFavorite: (me.paxton.yanamix.domain.id.MediaId) -> Unit,
    onToggleEpisodeWatched: (me.paxton.yanamix.domain.id.MediaId) -> Unit,
    appDisplayLanguage: AppDisplayLanguage,
    contentPadding: PaddingValues,
) {
    val listState = rememberLazyListState()
    val episodeIds = remember(episodes) { episodes.map { it.id.value } }
    var previousEpisodeIds by remember { mutableStateOf(episodeIds) }
    LaunchedEffect(selectedEpisodeRef, selectionSyncNonce, episodeIds) {
        val index = episodes.indexOfFirst { episode -> episode.id == selectedEpisodeRef?.mediaId }
        val identityChanged = previousEpisodeIds != episodeIds
        previousEpisodeIds = episodeIds
        if (identityChanged) {
            if (index >= 0) listState.scrollToItem(index) else listState.scrollToItem(0)
        } else if (index >= 0) {
            // 选中已在上面的状态里更新完毕。这里只滚视口；目标一变本协程被取消，旧动画不会排队。
            listState.bringEpisodeCardIntoView(index)
        }
    }
    YanamixMediaRail(
        modifier = Modifier.fillMaxWidth(),
        state = listState,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        items(episodes, key = { it.id.value }) { episode ->
            EpisodeCard(
                episode = episode,
                selected = selectedEpisodeRef?.mediaId == episode.id,
                watched = episodeWatched(episode),
                onClick = { onEpisodeClick(episode.id) },
                onToggleFavorite = { onToggleEpisodeFavorite(episode.id) },
                onToggleWatched = { onToggleEpisodeWatched(episode.id) },
                appDisplayLanguage = appDisplayLanguage,
            )
        }
    }
}

/**
 * 胶囊确认后的横向列表定位。选中态由 [selectedEpisodeRef] 立即更新，本函数只负责滚视口，
 * 不等待动画结束再改选中。
 *
 * [LaunchedEffect] 在目标变化时取消上一轮协程，因此连续快切会丢掉未完成的旧滚动，
 * 不会排队或来回拉锯。
 */
private val EpisodeRailScrollAnimation = tween<Float>(
    durationMillis = 280,
    easing = FastOutSlowInEasing,
)

/** 远距入场：时长与路程都由视口决定，不随相隔集数拉长。LinearOutSlowIn 是减速曲线，无 bounce。 */
private val EpisodeRailFarEntranceAnimation = tween<Float>(
    durationMillis = 360,
    easing = LinearOutSlowInEasing,
)

/** 远距入场路程占视口的比例，落在需求的 0.6～1.0 之间。 */
internal const val EpisodeRailFarEntranceViewportFraction = 0.8f

internal enum class EpisodeRailJumpKind { None, Near, Far }

internal fun episodeRailJumpKind(
    targetIndex: Int,
    lastIndex: Int,
    firstVisibleIndex: Int,
    lastVisibleIndex: Int,
    targetFullyVisible: Boolean,
    alreadyAtStart: Boolean,
    alreadyAtEnd: Boolean,
): EpisodeRailJumpKind {
    val near = episodeRailIsNearJump(targetIndex, firstVisibleIndex, lastVisibleIndex)
    return when {
        targetIndex <= 0 -> if (alreadyAtStart) {
            EpisodeRailJumpKind.None
        } else if (near) {
            EpisodeRailJumpKind.Near
        } else {
            EpisodeRailJumpKind.Far
        }
        targetIndex >= lastIndex -> if (alreadyAtEnd) {
            EpisodeRailJumpKind.None
        } else if (near) {
            EpisodeRailJumpKind.Near
        } else {
            EpisodeRailJumpKind.Far
        }
        targetFullyVisible -> EpisodeRailJumpKind.None
        near -> EpisodeRailJumpKind.Near
        else -> EpisodeRailJumpKind.Far
    }
}

/**
 * 近距：目标落在「当前可见范围再向外扩一屏卡片」内。一屏内平滑滚过是可感知的定位；
 * 再远就会高速穿越大量中间卡，必须改走远距预定位。
 */
internal fun episodeRailIsNearJump(
    targetIndex: Int,
    firstVisibleIndex: Int,
    lastVisibleIndex: Int,
): Boolean {
    val visibleCount = (lastVisibleIndex - firstVisibleIndex + 1).coerceAtLeast(1)
    val nearStart = firstVisibleIndex - visibleCount
    val nearEnd = lastVisibleIndex + visibleCount
    return targetIndex in nearStart..nearEnd
}

internal data class EpisodeRailPrePosition(
    val index: Int,
    val scrollOffset: Int,
)

/**
 * 远距第二阶段的预定行程：约 0.8 个 viewport，夹在 0.6～1.0 屏之间。
 *
 * 路程只由视口决定，与相隔多少集无关。并保证按该行程预定位后，目标不会完整落在视口内
 * （至少有 1px 在视口外），这样入场是「从边缘滑入」而不是「视口内微调」。
 */
internal fun episodeRailFarRemainingPx(
    viewportSize: Int,
    itemSize: Int,
): Int {
    val safeViewport = viewportSize.coerceAtLeast(1)
    val byFraction = (safeViewport * EpisodeRailFarEntranceViewportFraction).toInt()
    val minToHide = (safeViewport - itemSize.coerceAtLeast(0) + 1).coerceAtLeast(1)
    val low = (safeViewport * 0.6f).toInt().coerceAtLeast(1)
    val high = safeViewport
    return byFraction.coerceAtLeast(minToHide).coerceIn(low, high)
}

/**
 * 远距第一阶段：无动画跳到「动画起点」，让目标从跳转方向对应的视口外（或边缘）准备入场。
 *
 * [scrollOffset] 与 [LazyListState.scrollToItem] 相同：0 贴视口起点，负值在起点右侧，
 * 正值表示已滚过该卡起点。向前跳时目标在右侧外；向后跳时目标在左侧外。
 */
internal fun episodeRailFarPrePosition(
    targetIndex: Int,
    lastIndex: Int,
    goingForward: Boolean,
    itemSize: Int,
    spacing: Int,
    viewportSize: Int,
): EpisodeRailPrePosition {
    val remaining = episodeRailFarRemainingPx(viewportSize, itemSize)
    val stride = (itemSize + spacing).coerceAtLeast(1)
    return when {
        targetIndex <= 0 -> EpisodeRailPrePosition(index = 0, scrollOffset = remaining)
        targetIndex >= lastIndex -> {
            // 末卡最终贴列表终点。预定位让末卡落在终点右侧约一屏处（仍在视口外或只露边），
            // 用更早的 index 贴视口起点。第二段必须按真实 offset 滚完，不能只用预定 remaining。
            val finalLastOffset = (viewportSize - itemSize).coerceAtLeast(0)
            val desiredLastOffset = finalLastOffset + remaining
            val itemsBefore = (desiredLastOffset / stride).coerceAtLeast(1)
            EpisodeRailPrePosition(
                index = (lastIndex - itemsBefore).coerceAtLeast(0),
                scrollOffset = 0,
            )
        }
        goingForward -> EpisodeRailPrePosition(index = targetIndex, scrollOffset = -remaining)
        else -> EpisodeRailPrePosition(index = targetIndex, scrollOffset = remaining)
    }
}

private suspend fun LazyListState.bringEpisodeCardIntoView(index: Int) {
    if (index < 0) return
    val layout = layoutInfo
    val visible = layout.visibleItemsInfo
    if (visible.isEmpty()) {
        scrollToItem(index)
        return
    }
    val firstVis = visible.first().index
    val lastVis = visible.last().index
    val lastIndex = (layout.totalItemsCount - 1).coerceAtLeast(0)
    val targetItem = visible.firstOrNull { it.index == index }
    val fullyVisible = targetItem != null &&
        targetItem.offset >= layout.viewportStartOffset &&
        targetItem.offset + targetItem.size <= layout.viewportEndOffset
    val alreadyAtStart = firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0
    val alreadyAtEnd = !canScrollForward
    when (
        episodeRailJumpKind(
            targetIndex = index,
            lastIndex = lastIndex,
            firstVisibleIndex = firstVis,
            lastVisibleIndex = lastVis,
            targetFullyVisible = fullyVisible,
            alreadyAtStart = alreadyAtStart,
            alreadyAtEnd = alreadyAtEnd,
        )
    ) {
        EpisodeRailJumpKind.None -> return
        EpisodeRailJumpKind.Near -> animateRemainingToFullyVisible(index)
        EpisodeRailJumpKind.Far -> {
            val itemSize = visible.first().size
            val viewportSize = (layout.viewportEndOffset - layout.viewportStartOffset).coerceAtLeast(1)
            val goingForward = index > firstVisibleItemIndex
            val remaining = episodeRailFarRemainingPx(viewportSize, itemSize)
            val pre = episodeRailFarPrePosition(
                targetIndex = index,
                lastIndex = lastIndex,
                goingForward = goingForward,
                itemSize = itemSize,
                spacing = layout.mainAxisItemSpacing,
                viewportSize = viewportSize,
            )
            scrollToItem(pre.index, pre.scrollOffset)
            // 等一帧拿到预定位后的真实 item offset，再算第二阶段入场距离。
            withFrameNanos {}
            animateFarJumpFinish(
                index = index,
                goingForward = goingForward,
                plannedRemainingPx = remaining,
            )
        }
    }
}

private suspend fun LazyListState.animateRemainingToFullyVisible(index: Int) {
    val layout = layoutInfo
    val visible = layout.visibleItemsInfo
    if (visible.isEmpty()) {
        scrollToItem(index)
        return
    }
    val item = visible.firstOrNull { it.index == index }
    val lastIndex = layout.totalItemsCount - 1
    val lastVisible = visible.last()
    val isBoundary = index <= 0 || index >= lastIndex
    val delta = when {
        index >= lastIndex -> episodeRailRemainingToEndPx(
            lastVisibleIndex = lastVisible.index,
            lastVisibleOffset = lastVisible.offset,
            lastVisibleSize = lastVisible.size,
            lastIndex = lastIndex,
            spacing = layout.mainAxisItemSpacing,
            viewportEndOffset = layout.viewportEndOffset,
            afterContentPadding = layout.afterContentPadding,
        )
        item != null && isBoundary -> episodeRailFinalAlignDeltaPx(
            index = index,
            lastIndex = lastIndex,
            itemOffset = item.offset,
            itemSize = item.size,
            viewportStart = layout.viewportStartOffset,
            viewportEnd = layout.viewportEndOffset,
            afterContentPadding = layout.afterContentPadding,
        )
        item != null -> episodeRailScrollDeltaPx(
            index = index,
            lastIndex = lastIndex,
            itemOffset = item.offset,
            itemSize = item.size,
            viewportStart = layout.viewportStartOffset,
            viewportEnd = layout.viewportEndOffset,
        )
        else -> episodeRailEstimatedScrollDeltaPx(
            targetIndex = index,
            lastIndex = lastIndex,
            firstVisibleIndex = firstVisibleItemIndex,
            firstVisibleScrollOffset = firstVisibleItemScrollOffset,
            visible = visible,
            viewportStart = layout.viewportStartOffset,
            viewportEnd = layout.viewportEndOffset,
        )
    }
    if (delta != 0f) {
        animateScrollBy(delta, EpisodeRailScrollAnimation)
    }
}

/**
 * 远距第二阶段：用预定位后的真实布局把目标从视口外/边缘送到最终对齐位置。
 * 末卡预定位后往往还在 visibleItemsInfo 之外，必须按可见项推算它的 offset，
 * 不能退回预定 remaining（那会少滚一截，末卡停在窗外）。
 */
private suspend fun LazyListState.animateFarJumpFinish(
    index: Int,
    goingForward: Boolean,
    plannedRemainingPx: Int,
) {
    val layout = layoutInfo
    val visible = layout.visibleItemsInfo
    val lastIndex = layout.totalItemsCount - 1
    val lastVisible = visible.lastOrNull()
    if (index >= lastIndex && lastVisible != null) {
        val delta = episodeRailRemainingToEndPx(
            lastVisibleIndex = lastVisible.index,
            lastVisibleOffset = lastVisible.offset,
            lastVisibleSize = lastVisible.size,
            lastIndex = lastIndex,
            spacing = layout.mainAxisItemSpacing,
            viewportEndOffset = layout.viewportEndOffset,
            afterContentPadding = layout.afterContentPadding,
        )
        if (delta != 0f) {
            animateScrollBy(delta, EpisodeRailFarEntranceAnimation)
        }
        return
    }
    val item = visible.firstOrNull { it.index == index }
    val itemSize = item?.size ?: visible.firstOrNull()?.size
    val itemOffset = when {
        item != null -> item.offset
        itemSize != null && visible.isNotEmpty() -> {
            val ref = if (goingForward) visible.last() else visible.first()
            episodeRailEstimateItemOffsetPx(
                targetIndex = index,
                referenceIndex = ref.index,
                referenceOffset = ref.offset,
                itemSize = itemSize,
                spacing = layout.mainAxisItemSpacing,
            )
        }
        else -> null
    }
    val measured = if (itemOffset != null && itemSize != null) {
        episodeRailFinalAlignDeltaPx(
            index = index,
            lastIndex = lastIndex,
            itemOffset = itemOffset,
            itemSize = itemSize,
            viewportStart = layout.viewportStartOffset,
            viewportEnd = layout.viewportEndOffset,
            afterContentPadding = layout.afterContentPadding,
        )
    } else {
        null
    }
    val planned = if (goingForward) plannedRemainingPx.toFloat() else -plannedRemainingPx.toFloat()
    val delta = when {
        measured != null && measured != 0f -> measured
        else -> planned
    }
    if (delta != 0f) {
        animateScrollBy(delta, EpisodeRailFarEntranceAnimation)
    }
}

internal fun episodeRailEstimateItemOffsetPx(
    targetIndex: Int,
    referenceIndex: Int,
    referenceOffset: Int,
    itemSize: Int,
    spacing: Int,
): Int {
    val stride = (itemSize + spacing).coerceAtLeast(1)
    return referenceOffset + (targetIndex - referenceIndex) * stride
}

internal fun episodeRailScrollDeltaPx(
    index: Int,
    lastIndex: Int,
    itemOffset: Int,
    itemSize: Int,
    viewportStart: Int,
    viewportEnd: Int,
): Float {
    val fullyVisible = itemOffset >= viewportStart && itemOffset + itemSize <= viewportEnd
    if (fullyVisible) return 0f
    return when (index) {
        0 -> (itemOffset - viewportStart).toFloat()
        lastIndex -> (itemOffset + itemSize - viewportEnd).toFloat()
        else -> when {
            itemOffset < viewportStart -> (itemOffset - viewportStart).toFloat()
            itemOffset + itemSize > viewportEnd -> (itemOffset + itemSize - viewportEnd).toFloat()
            else -> 0f
        }
    }
}

/**
 * 远距收尾对齐：第一集贴列表起点，最后一集贴列表终点，其余贴视口起点。
 * 不因「当前已完整可见」归零，专门给两阶段跳转的第二段用。
 *
 * 末集剩余距离必须用 [episodeRailRemainingToEndPx] 同一套比较，不能拿
 * `layout.viewportSize.width` 当 mainAxis：Compose 1.11 的可用主轴是
 * 视口宽减去 before+after content padding。
 */
internal fun episodeRailFinalAlignDeltaPx(
    index: Int,
    lastIndex: Int,
    itemOffset: Int,
    itemSize: Int,
    viewportStart: Int,
    viewportEnd: Int,
    afterContentPadding: Int = 0,
): Float = when {
    index <= 0 -> (itemOffset - viewportStart).toFloat()
    index >= lastIndex -> episodeRailRemainingToEndPx(
        lastVisibleIndex = index,
        lastVisibleOffset = itemOffset,
        lastVisibleSize = itemSize,
        lastIndex = lastIndex,
        spacing = 0,
        viewportEndOffset = viewportEnd,
        afterContentPadding = afterContentPadding,
    )
    else -> (itemOffset - viewportStart).toFloat()
}

/**
 * 滚到列表真正终点还差多少像素。
 *
 * 与 Compose 1.11 `LazyListMeasure.measureLazyList` 的 `canScrollForward` 同一比较：
 * `last.offset + last.size > mainAxisAvailableSize`，其中
 * `mainAxisAvailableSize = viewportEndOffset - afterContentPadding`。
 * `viewportEndOffset` 本身是「视口宽 − beforePadding」，不是视口宽 + afterPadding。
 *
 * 末卡还没进 `visibleItemsInfo` 时，用当前最后一张可见卡按 stride 外推。
 */
internal fun episodeRailRemainingToEndPx(
    lastVisibleIndex: Int,
    lastVisibleOffset: Int,
    lastVisibleSize: Int,
    lastIndex: Int,
    spacing: Int,
    viewportEndOffset: Int,
    afterContentPadding: Int,
): Float {
    val mainAxisAvailable = viewportEndOffset - afterContentPadding
    val lastOffset = if (lastVisibleIndex >= lastIndex) {
        lastVisibleOffset
    } else {
        val stride = (lastVisibleSize + spacing).coerceAtLeast(1)
        lastVisibleOffset + (lastIndex - lastVisibleIndex) * stride
    }
    return (lastOffset + lastVisibleSize - mainAxisAvailable).toFloat()
}

internal fun episodeRailEstimatedScrollDeltaPx(
    targetIndex: Int,
    lastIndex: Int,
    firstVisibleIndex: Int,
    firstVisibleScrollOffset: Int,
    visible: List<LazyListItemInfo>,
    viewportStart: Int,
    viewportEnd: Int,
): Float {
    val template = visible.first()
    val stride = if (visible.size >= 2) {
        kotlin.math.abs(visible[1].offset - visible[0].offset)
    } else {
        template.size
    }
    if (stride <= 0) return 0f
    val currentPx = firstVisibleIndex * stride + firstVisibleScrollOffset
    val viewportSize = viewportEnd - viewportStart
    val targetPx = when (targetIndex) {
        lastIndex -> (targetIndex * stride - (viewportSize - template.size)).coerceAtLeast(0)
        else -> targetIndex * stride
    }
    return (targetPx - currentPx).toFloat()
}

@Composable
private fun EpisodeCard(
    episode: EpisodeSummary,
    selected: Boolean,
    watched: Boolean,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onToggleWatched: () -> Unit,
    appDisplayLanguage: AppDisplayLanguage,
) {
    val thumbUrl = episode.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
    val cardFocusRequester = remember { FocusRequester() }
    YanamixHighlightableCard(
        onClick = onClick,
        modifier = Modifier
            .width(200.dp)
            .focusRequester(cardFocusRequester),
        contentDescription = episode.title,
        // 常态透明；悬停半透明阴影（与媒体库同口径，避免毛玻璃页常亮底板）。
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        contentPadding = PaddingValues(cardHighlightPadding),
        // 图上两个角标按钮各自独立放大，并在激活时让本卡片退回非高亮态（见 DetailsCardCornerButton）。
        allowNestedHighlightClaim = true,
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "episodeImageScale",
        )
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(112.dp)
                    .graphicsLayer {
                        scaleX = imageScale
                        scaleY = imageScale
                        shape = RoundedCornerShape(cornerRadiusM)
                        clip = true
                        // 离屏合成只在缩放态挂，见 MediaPoster 同处说明与 ADR-0030 v1.13。
                        compositingStrategy = if (imageScale != 1f) {
                            CompositingStrategy.Offscreen
                        } else {
                            CompositingStrategy.Auto
                        }
                    }
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                if (thumbUrl != null) {
                    AsyncMediaImage(
                        url = thumbUrl,
                        contentDescription = episode.title,
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                // 左上角：集收藏按钮；右上角：集已看按钮。半透明圆形底衬保证在任意缩略图上可辨识。
                DetailsCardCornerButton(
                    onClick = onToggleFavorite,
                    focusReturnRequester = cardFocusRequester,
                    contentDescription = if (episode.isFavorite) {
                        episodeCardLabel(appDisplayLanguage, EpisodeCardKey.Favorited)
                    } else {
                        episodeCardLabel(appDisplayLanguage, EpisodeCardKey.Favorite)
                    },
                    icon = if (episode.isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    tint = if (episode.isFavorite) Color(0xFFE53935) else Color.White,
                    modifier = Modifier.align(Alignment.TopStart),
                )
                DetailsCardCornerButton(
                    onClick = onToggleWatched,
                    focusReturnRequester = cardFocusRequester,
                    contentDescription = if (watched) {
                        episodeCardLabel(appDisplayLanguage, EpisodeCardKey.Watched)
                    } else {
                        episodeCardLabel(appDisplayLanguage, EpisodeCardKey.MarkWatched)
                    },
                    icon = if (watched) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle,
                    tint = if (watched) MaterialTheme.colorScheme.primary else Color.White,
                    modifier = Modifier.align(Alignment.TopEnd),
                )
                // InProgress：底部悬浮进度条（不贴左右/底边）+ 上排「已观看/总时长」「剩余」时长文本。
                // 与继续观看卡同观感：文本纯白带阴影、分:秒；进度条焦点态起波、未观看部分不波浪（LinearWavyProgressIndicator）。
                val state = episode.watchedState
                if (state?.status == WatchStatus.InProgress) {
                    state.progressFraction()?.let { fraction ->
                        val position = state.position?.position
                        val duration = state.position?.duration ?: episode.runtime
                        EpisodeProgressOverlay(
                            progress = fraction,
                            selected = selected,
                            positionLabel = if (position != null && duration != null) {
                                "${position.toMinuteSecondLabel()} / ${duration.toMinuteSecondLabel()}"
                            } else {
                                null
                            },
                            remainingLabel = if (position != null && duration != null) {
                                (duration - position).coerceAtLeast(Duration.ZERO).toMinuteSecondLabel()
                            } else {
                                null
                            },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
            Text(
                text = episode.episodeTitle(),
                style = MaterialTheme.typography.bodyMedium,
                // 卡片主标题统一加重字重，与下方 bodySmall 简介副标题拉开层级（见 cardTitleFontWeight）。
                fontWeight = cardTitleFontWeight,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = spacingXS),
            )
            episode.overview?.let { overview ->
                Text(
                    text = overview,
                    style = MaterialTheme.typography.bodySmall,
                    // 直接压在 hero 图 / 毛玻璃页面背景上，按真实背景对比度自适应（ADR-0050）。
                    color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 详情卡片图片角标按钮：半透明圆形底衬 + 图标，供集/季卡片的收藏与已看操作复用。
 *
 * 自带独立的聚焦 / 悬停放大动画，并在激活时向所属卡片认领高亮，使卡片本身退回非高亮态
 * （不显示高亮底板、缩略图不放大）——指针压在角标上时焦点语义归该按钮，见 [rememberNestedControlScale]。
 */
@Composable
private fun DetailsCardCornerButton(
    onClick: () -> Unit,
    focusReturnRequester: FocusRequester,
    contentDescription: String,
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val scale = rememberNestedControlScale(interactionSource)
    var focusReturnRequest by remember { mutableStateOf(0L) }
    LaunchedEffect(focusReturnRequest) {
        if (focusReturnRequest > 0L) {
            // Desktop 会在点击回调后最终提交指针焦点；跨一帧再归还，避免子按钮重新成为最终焦点。
            withFrameNanos {}
            focusReturnRequester.requestFocus()
        }
    }
    Box(
        modifier = modifier
            .padding(spacingXS)
            .size(28.dp)
            // 缩放挂在定尺之后：以自身中心为原点放大，不挤动同层另一个角标，也不改变布局尺寸。
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.4f))
            // hoverable + clickable 共用同一 interactionSource，保证认领与实际交互同步；
            // indication = null 沿用本项目卡片/角标一律自绘反馈、不用默认涟漪的既有约定。
            .hoverable(interactionSource, enabled = enabled && !loading)
            .clickable(
                enabled = enabled && !loading,
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    onClick()
                    focusReturnRequest++
                },
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = tint,
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(iconSizeSmall),
            )
        }
    }
}

/**
 * 集卡片底部悬浮进度区（与继续观看卡同观感）：上排左「已观看/总时长」、右「剩余」纯白带阴影文本（分:秒），
 * 下方为焦点态起波、未观看部分不波浪的进度条。四周留白不贴边（左/右/下 spacingS）。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun EpisodeProgressOverlay(
    progress: Float,
    selected: Boolean,
    positionLabel: String?,
    remainingLabel: String?,
    modifier: Modifier = Modifier,
) {
    val labelShadow = Shadow(color = Color.Black.copy(alpha = 0.85f), offset = Offset(0f, 2f), blurRadius = 6f)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacingS, vertical = spacingS),
    ) {
        if (positionLabel != null || remainingLabel != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = positionLabel ?: "",
                    style = MaterialTheme.typography.labelMedium.copy(shadow = labelShadow),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = remainingLabel ?: "",
                    style = MaterialTheme.typography.labelMedium.copy(shadow = labelShadow),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.height(spacingXS))
        }
        // 静态/波浪统一交给 LinearWavyProgressIndicator：振幅只依赖 selected 的阶跃回调，由组件内部平滑起波/落回。
        // 未观看部分（track）恒为直线不波浪，只有已观看的进度段在 selected 时起波（组件天然行为）。
        LinearWavyProgressIndicator(
            progress = { progress },
            modifier = Modifier.fillMaxWidth().height(WavyProgressContainerHeight),
            color = MaterialTheme.colorScheme.primary,
            trackColor = Color.White.copy(alpha = 0.32f),
            gapSize = 0.dp,
            stopSize = 0.dp,
            amplitude = { if (selected) SelectedEpisodeProgressAmplitude else 0f },
        )
    }
}

// 章节 rail：复用集卡片版式（200dp 宽、112dp 图）。点击某章节即从其起始位置起播。
@Composable
private fun ChapterRail(
    chapters: List<MediaChapter>,
    appDisplayLanguage: AppDisplayLanguage,
    onChapterClick: (MediaChapter) -> Unit,
    contentPadding: PaddingValues,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        itemsIndexed(chapters) { index, chapter ->
            ChapterCard(
                chapter = chapter,
                index = index,
                appDisplayLanguage = appDisplayLanguage,
                onClick = { onChapterClick(chapter) },
            )
        }
    }
}

@Composable
private fun ChapterCard(
    chapter: MediaChapter,
    index: Int,
    appDisplayLanguage: AppDisplayLanguage,
    onClick: () -> Unit,
) {
    // 主标题：章节标题，缺失时回退「第 N 章」（走语言分支，不硬编码单语言）。
    val title = chapter.title?.takeIf { it.isNotBlank() }
        ?: chapterLabel(appDisplayLanguage, ChaptersKey.FallbackTitle, index + 1)
    YanamixHighlightableCard(
        onClick = onClick,
        modifier = Modifier.width(200.dp),
        contentDescription = title,
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(cardHighlightPadding),
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "chapterImageScale",
        )
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(112.dp)
                    .graphicsLayer {
                        scaleX = imageScale
                        scaleY = imageScale
                        shape = RoundedCornerShape(cornerRadiusM)
                        clip = true
                        // 离屏合成只在缩放态挂，见 MediaPoster 同处说明与 ADR-0030 v1.13。
                        compositingStrategy = if (imageScale != 1f) {
                            CompositingStrategy.Offscreen
                        } else {
                            CompositingStrategy.Auto
                        }
                    }
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                val url = chapter.imageUrl
                if (url != null) {
                    AsyncMediaImage(
                        url = url,
                        contentDescription = title,
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    // 无章节图：居中渲染「无图」图标占位，明确表示该章节无缩略图（不留空白格）。
                    Icon(
                        imageVector = Icons.Filled.ImageNotSupported,
                        contentDescription = chapterLabel(appDisplayLanguage, ChaptersKey.NoImage),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(iconSizeLarge),
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                // 卡片主标题统一加重字重，与下方时间戳副标题拉开层级（见 cardTitleFontWeight）。
                fontWeight = cardTitleFontWeight,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = spacingXS),
            )
            // 副标题：章节起始时间戳（H:MM:SS / M:SS），与集卡片副标题同层级。
            Text(
                text = formatChapterTimestamp(chapter.startPosition),
                style = MaterialTheme.typography.bodySmall,
                // 直接压在 hero 图 / 毛玻璃页面背景上，按真实背景对比度自适应（ADR-0050）。
                color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private const val SelectedEpisodeProgressAmplitude = 0.75f
// 与 M3 WavyProgressIndicatorDefaults.LinearContainerHeight(WaveHeight=10dp) 对齐，
// 波形绕容器垂直中心摆动，0.75 振幅峰值约 2.25dp，加圆头半宽仍落在 10dp 内不裁切。
private val WavyProgressContainerHeight = 10.dp

@Composable
private fun CreditRail(
    credits: List<MediaCredit>,
    appDisplayLanguage: AppDisplayLanguage,
    onPersonClick: (PersonRef) -> Unit,
    contentPadding: PaddingValues,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        items(credits) { credit ->
            CreditCard(credit = credit, appDisplayLanguage = appDisplayLanguage, onPersonClick = onPersonClick)
        }
    }
}

@Composable
private fun CreditCard(
    credit: MediaCredit,
    appDisplayLanguage: AppDisplayLanguage,
    onPersonClick: (PersonRef) -> Unit,
) {
    // 有完整 personRef 才可点击跳转人物页；否则保留展示但不可点击、不伪造跳转。
    val personRef = credit.personRef
    YanamixHighlightableCard(
        onClick = { personRef?.let { onPersonClick(it) } },
        enabled = personRef != null,
        contentDescription = credit.name,
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(cardHighlightPadding),
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "creditImageScale",
        )
        Column(
            modifier = Modifier.width(120.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .width(120.dp)
                    .height(180.dp)
                    .graphicsLayer {
                        scaleX = imageScale
                        scaleY = imageScale
                        shape = RoundedCornerShape(cornerRadiusM)
                        clip = true
                        // 离屏合成只在缩放态挂，见 MediaPoster 同处说明与 ADR-0030 v1.13。
                        compositingStrategy = if (imageScale != 1f) {
                            CompositingStrategy.Offscreen
                        } else {
                            CompositingStrategy.Auto
                        }
                    }
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                val imageUrl = credit.image?.url
                if (imageUrl != null) {
                    AsyncMediaImage(
                        url = imageUrl,
                        contentDescription = credit.name,
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Text(
                        text = "无图",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = credit.name,
                style = MaterialTheme.typography.titleSmall,
                // 卡片主标题统一加重字重，与下方角色名 / 分类副标题拉开层级（见 cardTitleFontWeight）。
                fontWeight = cardTitleFontWeight,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = spacingXS).fillMaxWidth(),
            )
            credit.role?.let { role ->
                Text(
                    text = role,
                    style = MaterialTheme.typography.bodySmall,
                    // 直接压在 hero 图 / 毛玻璃页面背景上，按真实背景对比度自适应（ADR-0050）。
                    color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            credit.category?.toCreditCategoryLabel(appDisplayLanguage)?.let { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    // 直接压在 hero 图 / 毛玻璃页面背景上，按真实背景对比度自适应（ADR-0050）。
                    color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun SeasonRail(
    seasons: List<SeasonSummary>,
    selectedSeasonNumber: Int?,
    seasonWatchedOverrides: Map<me.paxton.yanamix.domain.id.MediaId, Boolean>,
    watchedOperationSeasonId: me.paxton.yanamix.domain.id.MediaId?,
    watchedButtonsEnabled: Boolean,
    onSelectSeason: (Int?) -> Unit,
    onToggleSeasonFavorite: (me.paxton.yanamix.domain.id.MediaId) -> Unit,
    onToggleSeasonWatched: (me.paxton.yanamix.domain.id.MediaId) -> Unit,
    appDisplayLanguage: AppDisplayLanguage,
    contentPadding: PaddingValues,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        items(seasons, key = { it.id.value }) { season ->
            SeasonCard(
                season = season,
                watched = seasonWatchedOverrides[season.id] ?: (season.watchedState?.status == WatchStatus.Watched),
                explicitlyUnwatched = seasonWatchedOverrides[season.id]?.not() == true ||
                    season.watchedState?.status == WatchStatus.Unwatched,
                selected = season.seasonNumber == selectedSeasonNumber,
                onClick = { onSelectSeason(season.seasonNumber) },
                onToggleFavorite = { onToggleSeasonFavorite(season.id) },
                onToggleWatched = { onToggleSeasonWatched(season.id) },
                watchedOperationSeasonId = watchedOperationSeasonId,
                watchedButtonEnabled = watchedButtonsEnabled,
                appDisplayLanguage = appDisplayLanguage,
            )
        }
    }
}

@Composable
private fun SeasonCard(
    season: SeasonSummary,
    watched: Boolean,
    explicitlyUnwatched: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onToggleWatched: () -> Unit,
    watchedOperationSeasonId: me.paxton.yanamix.domain.id.MediaId?,
    watchedButtonEnabled: Boolean,
    appDisplayLanguage: AppDisplayLanguage,
) {
    val posterUrl = season.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
    val defaultTextColor = detailsNeutralForeground()
    val cardFocusRequester = remember { FocusRequester() }
    YanamixHighlightableCard(
        onClick = onClick,
        modifier = Modifier.focusRequester(cardFocusRequester),
        contentDescription = season.title,
        color = Color.Transparent,
        contentColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(cardHighlightPadding),
        allowNestedHighlightClaim = true,
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "seasonImageScale",
        )
        Column(
            modifier = Modifier.width(120.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .graphicsLayer {
                        scaleX = imageScale
                        scaleY = imageScale
                        shape = RoundedCornerShape(cornerRadiusM)
                        clip = true
                        // 离屏合成只在缩放态挂，见 MediaPoster 同处说明与 ADR-0030 v1.13。
                        compositingStrategy = if (imageScale != 1f) {
                            CompositingStrategy.Offscreen
                        } else {
                            CompositingStrategy.Auto
                        }
                    }
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                if (posterUrl != null) {
                    AsyncMediaImage(
                        url = posterUrl,
                        contentDescription = season.title,
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                DetailsCardCornerButton(
                    onClick = onToggleFavorite,
                    focusReturnRequester = cardFocusRequester,
                    contentDescription = if (season.isFavorite) {
                        seasonCardLabel(appDisplayLanguage, SeasonCardKey.Favorited, season.title)
                    } else {
                        seasonCardLabel(appDisplayLanguage, SeasonCardKey.Favorite, season.title)
                    },
                    icon = if (season.isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    tint = if (season.isFavorite) Color(0xFFE53935) else Color.White,
                    modifier = Modifier.align(Alignment.TopStart),
                )
                DetailsCardCornerButton(
                    onClick = onToggleWatched,
                    focusReturnRequester = cardFocusRequester,
                    contentDescription = if (watched) {
                        seasonCardLabel(appDisplayLanguage, SeasonCardKey.Watched, season.title)
                    } else {
                        seasonCardLabel(appDisplayLanguage, SeasonCardKey.MarkWatched, season.title)
                    },
                    icon = if (watched) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle,
                    tint = if (watched) MaterialTheme.colorScheme.primary else Color.White,
                    modifier = Modifier.align(Alignment.TopEnd),
                    enabled = watchedButtonEnabled && watchedOperationSeasonId == null,
                    loading = watchedOperationSeasonId == season.id,
                )
                val unplayedCount = season.unplayedItemCount
                if (explicitlyUnwatched && unplayedCount != null && unplayedCount > 0) {
                    SeasonUnplayedCountBadge(
                        count = unplayedCount,
                        contentDescription = seasonUnplayedCountLabel(appDisplayLanguage, unplayedCount),
                        modifier = Modifier.align(Alignment.BottomEnd),
                    )
                }
                MediaPosterBadges(
                    episodeCount = null,
                    communityRating = season.communityRating,
                )
            }
            Text(
                text = season.title,
                style = MaterialTheme.typography.bodyMedium,
                // 卡片主标题统一加重字重，与其余卡片主标题同口径（见 cardTitleFontWeight）。
                fontWeight = cardTitleFontWeight,
                color = if (selected) MaterialTheme.colorScheme.primary else defaultTextColor,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = spacingXS).fillMaxWidth(),
            )
        }
    }
}

private enum class SeasonCardKey { Favorite, Favorited, MarkWatched, Watched }

private fun seasonCardLabel(
    appDisplayLanguage: AppDisplayLanguage,
    key: SeasonCardKey,
    seasonTitle: String,
): String =
    when (appDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> when (key) {
            SeasonCardKey.Favorite -> "收藏此季：$seasonTitle"
            SeasonCardKey.Favorited -> "已收藏此季：$seasonTitle"
            SeasonCardKey.MarkWatched -> "标记此季已看：$seasonTitle"
            SeasonCardKey.Watched -> "此季已看，点击取消标记：$seasonTitle"
        }
        else -> when (key) {
            SeasonCardKey.Favorite -> "Favorite season: $seasonTitle"
            SeasonCardKey.Favorited -> "Season favorited: $seasonTitle"
            SeasonCardKey.MarkWatched -> "Mark season as watched: $seasonTitle"
            SeasonCardKey.Watched -> "Season watched — tap to clear: $seasonTitle"
        }
    }

private fun seasonUnplayedCountLabel(appDisplayLanguage: AppDisplayLanguage, count: Int): String =
    when (appDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> "剩余 $count 集未观看"
        else -> "$count episodes unwatched"
    }

@Composable
private fun SeasonUnplayedCountBadge(
    count: Int,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .padding(spacingXS)
            .height(24.dp)
            .widthIn(min = 28.dp)
            .clip(RoundedCornerShape(cornerRadiusS))
            .background(Color.Black.copy(alpha = 0.72f))
            .padding(horizontal = spacingS)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            maxLines = 1,
        )
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    val textColor = detailsNeutralForeground()
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = textColor,
        modifier = modifier,
    )
}

/**
 * 「其他服务器上的同一部」卡片区（ADR-0042 聚合模式 surface 4）。
 *
 * - [CrossServerMatchState.Hidden]：聚合模式关闭，整栏不渲染（唯一隐藏入口）。
 * - [CrossServerMatchState.Idle]：聚合模式开启但用户本次访问还没要过，渲染查找按钮（ADR-0055）。
 * - [CrossServerMatchState.Loading]：服务器清单尚未建立时显示整栏占位。
 * - [CrossServerMatchState.Ready]：完整服务器骨架已建立，每张卡独立展示 Match / Loading / Missing / Degraded / NotFound；
 *   弱键命中（[MatchConfidence.Weak]）标「可能是」；按 Match → Loading → Missing → Degraded → NotFound 稳定分组。
 * - [CrossServerMatchState.Error]：显式暴露领域层原因，不伪造成功、不静默吞没；同时给出重试按钮
 *   （查找已改为显式触发，失败后没有自动重来的那一趟）。
 */
@Composable
private fun CrossServerSection(
    state: CrossServerMatchState,
    appDisplayLanguage: AppDisplayLanguage,
    onMatchClick: (MediaRef) -> Unit,
    onPartitionRetry: (ServerProfile) -> Unit,
    onFindSameMedia: () -> Unit,
    titleModifier: Modifier = Modifier,
    railContentPadding: PaddingValues,
) {
    if (state is CrossServerMatchState.Hidden) return
    val strings = crossServerStrings(appDisplayLanguage)
    Spacer(Modifier.height(spacingL))
    SectionTitle(strings.sectionTitle, modifier = titleModifier)
    Spacer(Modifier.height(spacingS))
    when (state) {
        CrossServerMatchState.Hidden -> Unit
        // 未发起：只画一句说明 + 一个按钮，零请求。这一栏在页面下部，用户不点就不为它付任何代价。
        CrossServerMatchState.Idle -> Column(modifier = titleModifier) {
            Text(
                text = strings.idleHint,
                style = MaterialTheme.typography.bodySmall,
                // 直接压在 hero 图 / 毛玻璃页面背景上，按真实背景对比度自适应（ADR-0050）。
                color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
            )
            Spacer(Modifier.height(spacingS))
            CrossServerLookupButton(label = strings.findAcrossServers, onClick = onFindSameMedia)
        }
        CrossServerMatchState.Loading -> LoadingState(message = strings.loading)
        is CrossServerMatchState.Error -> {
            // 深 / 浅成对错误色不适用反黑白，只把明暗判定输入换成真实页面背景（ADR-0050）。
            val errorColor = pageForegroundPairColor(
                whenForegroundLight = Color(0xFFFFB4AB),
                whenForegroundDark = Color(0xFFB3261E),
            )
            Column(modifier = titleModifier) {
                Text(
                    text = strings.error(state.message),
                    style = MaterialTheme.typography.bodySmall,
                    color = errorColor,
                )
                Spacer(Modifier.height(spacingS))
                CrossServerLookupButton(label = strings.retry, onClick = onFindSameMedia)
            }
        }
        is CrossServerMatchState.Ready -> {
            if (state.singleServerFallback) {
                Text(
                    text = strings.singleServerFallback,
                    style = MaterialTheme.typography.bodySmall,
                    // 直接压在 hero 图 / 毛玻璃页面背景上，按真实背景对比度自适应（ADR-0050）。
                    color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
                    modifier = titleModifier,
                )
                Spacer(Modifier.height(spacingS))
            }
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(spacingM),
                contentPadding = railContentPadding,
            ) {
                items(state.orderedPartitions, key = { it.server.id.value }) { partition ->
                    CrossServerPartitionCard(
                        partition = partition,
                        evaluationState = state.episodeEvaluation,
                        appDisplayLanguage = appDisplayLanguage,
                        strings = strings,
                        onRetry = { onPartitionRetry(partition.server) },
                        onMatchClick = onMatchClick,
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
    }
}

@Composable
private fun CrossServerPartitionCard(
    partition: ServerPartition<MediaMatch>,
    evaluationState: CrossServerEpisodeEvaluationState,
    appDisplayLanguage: AppDisplayLanguage,
    strings: CrossServerStrings,
    onRetry: () -> Unit,
    onMatchClick: (MediaRef) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .width(posterWidth + cardHighlightPadding * 2)
            .height(posterHeight + cardHighlightPadding * 2),
        contentAlignment = Alignment.Center,
    ) {
        val cardState = partition.crossServerCardState(evaluationState)
        AnimatedContent(
            targetState = cardState,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
            label = "crossServerPartitionCard",
        ) { displayedState ->
            val match = partition.items.firstOrNull()
            if (displayedState == CrossServerCardState.Match && match != null) {
                CrossServerMatchCard(
                    match = match,
                    evaluationState = evaluationState,
                    appDisplayLanguage = appDisplayLanguage,
                    strings = strings,
                    // 当前服务器自身不可点（已在此详情页），其余命中点击导航到对应服务器的详情。
                    onClick = if (match.isCurrentServer) null else { { onMatchClick(match.ref) } },
                )
            } else {
                CrossServerStatusCard(
                    server = partition.server,
                    cardState = displayedState,
                    message = crossServerStatusMessage(
                        partition = partition,
                        cardState = displayedState,
                        evaluationState = evaluationState,
                        appDisplayLanguage = appDisplayLanguage,
                        strings = strings,
                    ),
                    strings = strings,
                    onRetry = onRetry,
                )
            }
        }
    }
}

@Composable
private fun CrossServerStatusCard(
    server: ServerProfile,
    cardState: CrossServerCardState,
    message: String,
    strings: CrossServerStrings,
    onRetry: () -> Unit,
) {
    Box(
        modifier = Modifier
            .width(posterWidth + cardHighlightPadding * 2)
            .height(posterHeight + cardHighlightPadding * 2),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(posterWidth)
                .height(posterHeight)
                .clip(RoundedCornerShape(cornerRadiusM))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(cornerRadiusM))
                .padding(spacingM),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = server.name.ifBlank { server.baseUrl },
                    style = MaterialTheme.typography.titleMedium,
                    // 与 CrossServerMatchCard 同为「跨服务器」卡的一种状态，主标题字重必须同口径，
                    // 否则同一 rail 内加载态与命中态的服务器名会粗细不一（见 cardTitleFontWeight）。
                    fontWeight = cardTitleFontWeight,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    when (cardState) {
                        CrossServerCardState.Loading -> {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(spacingS),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                                Text(
                                    text = message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                        CrossServerCardState.Missing,
                        CrossServerCardState.Degraded,
                        CrossServerCardState.NotFound,
                        -> {
                            val toneColor = if (cardState == CrossServerCardState.Degraded) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Box(
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = crossServerTerminalIcon(cardState),
                                        contentDescription = null,
                                        modifier = Modifier.size(36.dp),
                                        tint = toneColor,
                                    )
                                }
                                Box(
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                    contentAlignment = Alignment.TopCenter,
                                ) {
                                    Text(
                                        text = message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = toneColor,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                                YanamixIconButton(
                                    onClick = onRetry,
                                    contentDescription = strings.retry,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = null,
                                    )
                                }
                            }
                        }
                        CrossServerCardState.Match -> Unit
                    }
                }
            }
        }
    }
}

private fun crossServerTerminalIcon(cardState: CrossServerCardState): ImageVector = when (cardState) {
    CrossServerCardState.Missing -> Icons.Default.ImageNotSupported
    CrossServerCardState.Degraded -> Icons.Default.Error
    CrossServerCardState.NotFound -> Icons.Default.SearchOff
    CrossServerCardState.Match,
    CrossServerCardState.Loading,
    -> error("Terminal cross-server card expected")
}

private fun crossServerStatusMessage(
    partition: ServerPartition<MediaMatch>,
    cardState: CrossServerCardState,
    evaluationState: CrossServerEpisodeEvaluationState,
    appDisplayLanguage: AppDisplayLanguage,
    strings: CrossServerStrings,
): String = when (cardState) {
    // 下面 Match / Loading-under-Degraded / items 落空三处，在「一致快照」里都不可能与 cardState 组合出现
    // （crossServerCardState 的投影保证：status==Loading 必投 Loading，Degraded 仅来自 Degraded/Success）。
    // 唯一触发路径是 AnimatedContent 正在淡出的**旧帧**：重试把 partition.status 翻回 Loading 后，淡出帧的
    // displayedState 仍是上一态（Degraded/Match），却读到已更新的 live partition，二者瞬时不自洽。该帧马上被
    // 新帧取代，只需给一个不崩溃、与 live 状态一致的过渡文案即可（原先在此 error()/requireNotNull 直接崩溃，
    // 即本次 socket 超时重试崩溃的根因）。这不是伪造成功：真实的自洽 Degraded 错误仍走下方 status 分支显示。
    CrossServerCardState.Match -> partition.crossServerTransitionMessage(strings)
    CrossServerCardState.Loading -> if (partition.status == PartitionStatus.Loading) {
        strings.loadingServer
    } else {
        strings.checkingServer
    }
    CrossServerCardState.Missing -> crossServerMissingEpisodeLabel(appDisplayLanguage)
    CrossServerCardState.NotFound -> strings.notFound
    CrossServerCardState.Degraded -> when (val status = partition.status) {
        is PartitionStatus.Degraded -> strings.partitionError(status.error.message)
        // 重试进行中：live status 已回到 Loading，旧的 Degraded 帧回退到加载文案，不崩溃。
        PartitionStatus.Loading -> partition.crossServerTransitionMessage(strings)
        PartitionStatus.Success -> when (evaluationState) {
            is CrossServerEpisodeEvaluationState.Failed -> strings.partitionError(evaluationState.message)
            else -> partition.items.firstOrNull()?.let { match ->
                crossServerCardPresentation(match, evaluationState, appDisplayLanguage).status
            }
                // items 在动画中被清空（旧帧读到空 items）时回退，不 requireNotNull 崩溃。
                ?: partition.crossServerTransitionMessage(strings)
        }
    }
}

// AnimatedContent 淡出旧帧与 live partition 状态瞬时不自洽时的过渡文案：按 live status 给「加载中/检测中」，
// 该帧随即被新帧取代，故文案只需一致、不崩溃。
private fun ServerPartition<MediaMatch>.crossServerTransitionMessage(strings: CrossServerStrings): String =
    if (status == PartitionStatus.Loading) strings.loadingServer else strings.checkingServer

@Composable
private fun CrossServerMatchCard(
    match: MediaMatch,
    evaluationState: CrossServerEpisodeEvaluationState,
    appDisplayLanguage: AppDisplayLanguage,
    strings: CrossServerStrings,
    onClick: (() -> Unit)?,
) {
    val presentation = crossServerCardPresentation(
        match = match,
        evaluationState = evaluationState,
        language = appDisplayLanguage,
    )
    val posterUrl = crossServerPosterUrl(match)
    var posterLoaded by remember(posterUrl) { mutableStateOf(false) }
    val hoverInteractionSource = remember { MutableInteractionSource() }
    val cardInteractionSource = remember { MutableInteractionSource() }
    val isHovered by hoverInteractionSource.collectIsHoveredAsState()
    val isFocused by cardInteractionSource.collectIsFocusedAsState()
    val isPressed by cardInteractionSource.collectIsPressedAsState()
    val isHighlighted = isHovered || isFocused || isPressed
    val cardScale by animateFloatAsState(
        targetValue = if (isHighlighted) 1.04f else 1f,
        animationSpec = spring(),
        label = "crossServerCardScale",
    )
    val shadowElevation by animateDpAsState(
        targetValue = if (isHighlighted) 10.dp else 0.dp,
        animationSpec = spring(),
        label = "crossServerCardShadow",
    )
    val cardShape = RoundedCornerShape(cornerRadiusM)
    val cardContentDescription = buildList {
        add(presentation.serverName)
        presentation.episodeLabel?.let { add(it) }
        presentation.status?.let { add(it) }
        presentation.deliveryLabel?.let { add(it) }
        presentation.mediaInfoRows.forEach { row -> add("${row.label} ${row.value}") }
        presentation.recommendationDescription?.let { add(it) }
        if (presentation.isWeakMatch) add(strings.maybeMatch)
    }.joinToString(", ")
    Box(
        modifier = Modifier
            .width(posterWidth + cardHighlightPadding * 2)
            .height(posterHeight + cardHighlightPadding * 2)
            .hoverable(hoverInteractionSource),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(posterWidth)
                .height(posterHeight)
                .graphicsLayer {
                    scaleX = cardScale
                    scaleY = cardScale
                    this.shadowElevation = shadowElevation.toPx()
                    shape = cardShape
                    clip = false
                },
        ) {
            YanamixHighlightableCard(
                onClick = { onClick?.invoke() },
                modifier = Modifier.fillMaxSize(),
                enabled = onClick != null,
                interactionSource = cardInteractionSource,
                shape = cardShape,
                contentDescription = cardContentDescription,
                color = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (posterLoaded) Color.White else MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (posterLoaded) {
                        Color.White.copy(alpha = 0.18f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                ),
                contentPadding = PaddingValues(0.dp),
            ) {
                val primaryTextColor = if (posterLoaded) Color.White else MaterialTheme.colorScheme.onSurface
                val secondaryTextColor = if (posterLoaded) {
                    Color.White.copy(alpha = 0.76f)
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
                val accentColor = MaterialTheme.colorScheme.primary
                val errorTextColor = if (posterLoaded) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.error
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    posterUrl?.let { url ->
                        AsyncMediaImage(
                            url = url,
                            contentDescription = "",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            placeholderLabel = null,
                            loadingContent = {},
                            errorContent = {},
                            onSuccess = { posterLoaded = true },
                            onError = { posterLoaded = false },
                            transitionPolicy = ImageTransitionPolicy.PendingWhenVisible,
                        )
                    }
                    if (posterLoaded) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.34f)),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.horizontalGradient(
                                        colorStops = arrayOf(
                                            0f to Color.Black.copy(alpha = 0.70f),
                                            0.58f to Color.Black.copy(alpha = 0.28f),
                                            1f to Color.Transparent,
                                        ),
                                    ),
                                ),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        colorStops = arrayOf(
                                            0f to Color.Black.copy(alpha = 0.08f),
                                            0.44f to Color.Transparent,
                                            1f to Color.Black.copy(alpha = 0.80f),
                                        ),
                                    ),
                                ),
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(7.dp),
                    ) {
                        Text(
                            text = presentation.serverName,
                            style = MaterialTheme.typography.titleMedium.copy(lineHeight = 18.sp),
                            color = primaryTextColor,
                            // 原为硬写 Bold，收敛到全局卡片主标题字重，与同 rail 的 CrossServerStatusCard
                            // 及其余卡片主标题一致（见 cardTitleFontWeight）。
                            fontWeight = cardTitleFontWeight,
                            // 产品要求卡片固定为海报尺寸；标题保留两行，避免异常长服务器名挤掉状态与质量信息。
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(
                                end = when {
                                    presentation.isCurrentServer && presentation.isRecommended -> 52.dp
                                    presentation.isCurrentServer || presentation.isRecommended -> 26.dp
                                    else -> 0.dp
                                },
                            ),
                        )
                        Spacer(Modifier.height(1.dp))
                        if (presentation.episodeLabel != null || presentation.isWeakMatch) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(spacingXS),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                presentation.episodeLabel?.let { episodeLabel ->
                                    Text(
                                        text = episodeLabel,
                                        style = MaterialTheme.typography.labelMedium.copy(lineHeight = 14.sp),
                                        color = secondaryTextColor,
                                    )
                                }
                                if (presentation.isWeakMatch) {
                                    Text(
                                        text = strings.maybeMatch,
                                        style = MaterialTheme.typography.labelSmall.copy(lineHeight = 12.sp),
                                        color = accentColor,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .width(22.dp)
                                .height(1.dp)
                                .background(accentColor),
                        )
                        Spacer(Modifier.height(5.dp))
                        if (presentation.status != null && presentation.statusKind != null) {
                            CrossServerStatusPill(
                                label = presentation.status,
                                kind = presentation.statusKind,
                                accentColor = accentColor,
                                errorColor = errorTextColor,
                                textColor = primaryTextColor,
                                posterLoaded = posterLoaded,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        if (presentation.mediaInfoRows.isNotEmpty()) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                presentation.mediaInfoRows.forEachIndexed { index, row ->
                                    CrossServerMediaInfo(
                                        row = row,
                                        iconColor = accentColor,
                                        labelColor = secondaryTextColor,
                                        valueColor = primaryTextColor,
                                    )
                                    if (index < presentation.mediaInfoRows.lastIndex) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(start = 21.dp),
                                            thickness = 0.5.dp,
                                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.42f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (presentation.isCurrentServer || presentation.isRecommended) {
                        Row(
                            modifier = Modifier.align(Alignment.TopEnd).padding(7.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            if (presentation.isCurrentServer) {
                                CrossServerIdentityMarker(icon = Icons.Default.Check)
                            }
                            if (presentation.isRecommended) {
                                CrossServerIdentityMarker(icon = Icons.Default.ThumbUp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CrossServerStatusPill(
    label: String,
    kind: CrossServerCardStatusKind,
    accentColor: Color,
    errorColor: Color,
    textColor: Color,
    posterLoaded: Boolean,
    modifier: Modifier = Modifier,
) {
    val toneColor = if (kind == CrossServerCardStatusKind.Unavailable) errorColor else accentColor
    val statusIcon = when (kind) {
        CrossServerCardStatusKind.Unavailable -> Icons.Default.ImageNotSupported
        CrossServerCardStatusKind.Checking -> null
    }
    Row(
        modifier = modifier
            .heightIn(min = 20.dp)
            .clip(RoundedCornerShape(cornerRadiusM))
            .background(
                if (posterLoaded) Color.Black.copy(alpha = 0.24f) else MaterialTheme.colorScheme.surface,
            )
            .border(0.75.dp, toneColor.copy(alpha = 0.78f), RoundedCornerShape(cornerRadiusM))
            .padding(horizontal = 5.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (kind == CrossServerCardStatusKind.Checking) {
            CircularProgressIndicator(
                modifier = Modifier.size(12.dp),
                color = toneColor,
                strokeWidth = 1.5.dp,
            )
        } else if (statusIcon != null) {
            Icon(
                imageVector = statusIcon,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = toneColor,
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(lineHeight = 12.sp),
            color = textColor,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun CrossServerMediaInfo(
    row: CrossServerMediaInfoRow,
    iconColor: Color,
    labelColor: Color,
    valueColor: Color,
) {
    val icon = when (row.kind) {
        CrossServerMediaInfoKind.Resolution -> Icons.Default.AspectRatio
        CrossServerMediaInfoKind.FrameRate -> Icons.Default.Speed
        CrossServerMediaInfoKind.Video -> Icons.Default.Movie
        CrossServerMediaInfoKind.Audio -> Icons.Default.MusicNote
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = iconColor,
        )
        Spacer(Modifier.width(6.dp))
        Column {
            Text(
                text = row.label,
                style = MaterialTheme.typography.labelSmall.copy(lineHeight = 11.sp),
                color = labelColor,
            )
            Text(
                text = row.value,
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 14.sp),
                color = valueColor,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun CrossServerIdentityMarker(
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(24.dp)
            .background(MaterialTheme.colorScheme.primary, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = MaterialTheme.colorScheme.onPrimary,
        )
    }
}

private data class CrossServerStrings(
    val sectionTitle: String,
    val loading: String,
    val loadingServer: String,
    val checkingServer: String,
    val notFound: String,
    val retry: String,
    val maybeMatch: String,
    val singleServerFallback: String,
    /** 未发起态的说明句（ADR-0055）：讲清为什么这一栏空着、点了会发生什么。 */
    val idleHint: String,
    /** 未发起态的触发按钮文案（ADR-0055）。 */
    val findAcrossServers: String,
    val error: (String) -> String,
    val partitionError: (String) -> String,
)

/**
 * 卡片区的显式查找 / 重试按钮（ADR-0055）。复用 [YanamixActionSurface]（本页其他可点表面同一组件），
 * 故焦点 / 悬停 / 无障碍 role 与页面其余部分一致。
 */
@Composable
private fun CrossServerLookupButton(
    label: String,
    onClick: () -> Unit,
) {
    YanamixActionSurface(
        onClick = onClick,
        contentDescription = label,
        shape = RoundedCornerShape(percent = 50),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(horizontal = spacingL, vertical = spacingS),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(spacingS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = null,
                modifier = Modifier.size(iconSizeSmall),
            )
            Text(text = label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/**
 * 「其他服务器上的同一部」卡片区文案（ADR-0042 surface 4）。遵守应用展示语言分支
 * （[AppLanguageSettings.lockedDisplayLanguage]），当前仅简体中文锁定，为后续多语言解锁预留唯一入口。
 */
private fun crossServerStrings(appDisplayLanguage: AppDisplayLanguage): CrossServerStrings =
    when (appDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> CrossServerStrings(
            sectionTitle = "其他服务器上的同一部",
            loading = "正在跨服务器查找同一部…",
            loadingServer = "正在加载此服务器…",
            checkingServer = "正在检测",
            notFound = "服务器未收录该剧",
            retry = "重试",
            maybeMatch = "可能是",
            singleServerFallback = "当前仅一台服务器参与聚合，暂以单服务器展示。标记至少两台服务器后即可跨服务器对照。",
            idleHint = "跨服务器查找需要逐台搜索，故不在进入页面时自动进行。",
            findAcrossServers = "在其他服务器上查找",
            error = { message -> "跨服务器查找失败：$message" },
            partitionError = { message -> "此服务器加载失败：$message" },
        )
        else -> CrossServerStrings(
            sectionTitle = "Same title on other servers",
            loading = "Searching the same title across servers…",
            loadingServer = "Loading this server…",
            checkingServer = "Checking",
            notFound = "This server does not have this title",
            retry = "Retry",
            maybeMatch = "Possible match",
            singleServerFallback = "Only one server participates in aggregation, showing a single server for now. Mark at least two servers to compare across servers.",
            idleHint = "Looking across servers searches each one in turn, so it does not start automatically.",
            findAcrossServers = "Look on other servers",
            error = { message -> "Cross-server lookup failed: $message" },
            partitionError = { message -> "Failed to load this server: $message" },
        )
    }

/**
 * 外部链接栏：当前目标（电影/选中集/选中季，层级跟随简介）的 Emby ExternalUrls，
 * 每条链接一个按钮，按钮文字为服务端返回的 Name（IMDb / TheMovieDb / Trakt…）。
 * 单行放得下时横向排布；放不下时整体改为垂直排布（不换行折叠、不裁剪）。
 * 无任何链接时展示标题 + 空态文字（不整栏隐藏）。打开失败显式报错，不伪装成功。
 */
@Composable
private fun ExternalLinksSection(
    links: List<ExternalLink>,
    appDisplayLanguage: AppDisplayLanguage,
    modifier: Modifier = Modifier,
) {
    SectionTitle(externalLinksLabel(appDisplayLanguage, ExternalLinksKey.SectionTitle), modifier = modifier)
    Spacer(Modifier.height(spacingS))

    if (links.isEmpty()) {
        Text(
            text = externalLinksLabel(appDisplayLanguage, ExternalLinksKey.Empty),
            style = MaterialTheme.typography.bodySmall,
            // 直接压在 hero 图 / 毛玻璃页面背景上，按真实背景对比度自适应（ADR-0050）。
            color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
            modifier = modifier,
        )
        return
    }

    val uriHandler = LocalUriHandler.current
    var linkError by remember { mutableStateOf<String?>(null) }

    Column(modifier = modifier) {
        ExternalLinkButtons(
            links = links,
            onClick = { url -> linkError = openExternalUri(uriHandler, url, appDisplayLanguage) },
        )
        // 打开失败显式展示错误信息，不伪装成功（与 person-details 外部链接一致）。
        linkError?.let { message ->
            Spacer(Modifier.height(spacingS))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/**
 * 外部链接按钮组：先按单行横向排布测量总宽度，能容纳则保持单行；
 * 一行放不下时整体切换为垂直排布（每个按钮占一行、左对齐、按钮宽度自适应文字）。
 * 用 SubcomposeLayout 先量单行所需宽度，再据可用宽度决定横/竖排，避免按钮被裁剪或挤压。
 */
@Composable
private fun ExternalLinkButtons(
    links: List<ExternalLink>,
    onClick: (String) -> Unit,
) {
    val spacingPx = with(LocalDensity.current) { spacingS.roundToPx() }
    SubcomposeLayout(modifier = Modifier.fillMaxWidth()) { constraints ->
        val maxWidth = constraints.maxWidth
        val itemConstraints = Constraints(maxWidth = maxWidth)

        // 先量每个按钮的自然尺寸（单行时的理想宽度）。
        val rowMeasurables = subcompose("row") {
            links.forEach { link -> ExternalLinkButton(link = link, onClick = onClick) }
        }
        val rowPlaceables = rowMeasurables.map { it.measure(itemConstraints) }
        val rowWidth = rowPlaceables.sumOf { it.width } +
            spacingPx * (rowPlaceables.size - 1).coerceAtLeast(0)

        if (rowWidth <= maxWidth) {
            // 单行放得下：横向排布。
            val rowHeight = rowPlaceables.maxOfOrNull { it.height } ?: 0
            layout(width = maxWidth, height = rowHeight) {
                var x = 0
                rowPlaceables.forEach { placeable ->
                    placeable.placeRelative(x, 0)
                    x += placeable.width + spacingPx
                }
            }
        } else {
            // 单行放不下：整体改垂直排布，逐个换行、左对齐。
            val columnPlaceables = subcompose("column") {
                links.forEach { link -> ExternalLinkButton(link = link, onClick = onClick) }
            }.map { it.measure(itemConstraints) }
            val totalHeight = columnPlaceables.sumOf { it.height } +
                spacingPx * (columnPlaceables.size - 1).coerceAtLeast(0)
            layout(width = maxWidth, height = totalHeight) {
                var y = 0
                columnPlaceables.forEach { placeable ->
                    placeable.placeRelative(0, y)
                    y += placeable.height + spacingPx
                }
            }
        }
    }
}

// 外部链接胶囊尺寸：小胶囊高度与内嵌 logo 图标直径（本栏局部样式，不属通用按钮规格）。
private val externalLinkPillHeight = 32.dp
private val externalLinkLogoSize = 18.dp

/**
 * 单个外部链接胶囊：描边 + 全圆角（非实心），左侧站点 logo + 站点名文字。
 * logo 走打包内置的站点矢量图（IMDb / TMDb / TheTVDB / Trakt / MusicBrainz，见 [externalLinkLogo]），
 * 加载方式与服务器图标同理（compose 资源 + painterResource）；未知站点回退通用链接图标。
 * 品牌名文字保留以保证可读性与无障碍语义。
 */
@Composable
private fun ExternalLinkButton(link: ExternalLink, onClick: (String) -> Unit) {
    val logo = externalLinkLogo(link.name)
    val outline = MaterialTheme.colorScheme.outline
    Row(
        modifier = Modifier
            .height(externalLinkPillHeight)
            .clip(CircleShape)
            .border(width = 1.dp, color = outline, shape = CircleShape)
            .clickable { onClick(link.url) }
            .padding(horizontal = spacingM),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        ExternalLinkLogo(logo = logo)
        Text(
            text = link.name,
            style = MaterialTheme.typography.labelLarge,
            // 胶囊只有描边、无实底，文字直接压在页面背景上（ADR-0050）。
            color = readableOnPageBackground(MaterialTheme.colorScheme.onSurface),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 站点 logo：已知站点用打包内置的品牌矢量图（保留品牌原色，不做 tint），
 * 未知站点用通用链接图标（跟随主题着色）。
 */
@Composable
private fun ExternalLinkLogo(logo: DrawableResource?) {
    if (logo == null) {
        Icon(
            imageVector = Icons.Filled.Public,
            contentDescription = null,
            // 直接压在 hero 图 / 毛玻璃页面背景上，按真实背景对比度自适应（ADR-0050）。
            tint = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
            modifier = Modifier.size(iconSizeSmall),
        )
        return
    }
    Image(
        painter = painterResource(logo),
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = Modifier.size(externalLinkLogoSize),
    )
}

/**
 * 由 Emby 返回的站点 Name 映射到打包内置的品牌矢量图。识别失败返回 null（用通用图标）。
 * 仅按站点名做大小写不敏感的包含匹配，不自造 URL，不依赖服务端未返回的字段。
 */
private fun externalLinkLogo(name: String): DrawableResource? {
    val normalized = name.lowercase()
    return when {
        "imdb" in normalized -> Res.drawable.logo_imdb
        "themoviedb" in normalized || "tmdb" in normalized || "moviedb" in normalized -> Res.drawable.logo_tmdb
        "thetvdb" in normalized || "tvdb" in normalized -> Res.drawable.logo_tvdb
        "trakt" in normalized -> Res.drawable.logo_trakt
        "musicbrainz" in normalized -> Res.drawable.logo_musicbrainz
        else -> null
    }
}

private enum class ChaptersKey { SectionTitle, FallbackTitle, NoImage }

// 章节栏新增文案：走 AppDisplayLanguage 分支（当前锁定简中，其余回退英文），
// 为后续多语言解锁预留唯一入口——与外部链接栏 externalLinksLabel 同构。
// FallbackTitle 需要章节序号，故带 number 参数（缺失标题时用「第 N 章」/「Chapter N」）。
private fun chapterLabel(
    appDisplayLanguage: AppDisplayLanguage,
    key: ChaptersKey,
    number: Int = 0,
): String = when (appDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> when (key) {
        ChaptersKey.SectionTitle -> "章节"
        ChaptersKey.FallbackTitle -> "第 $number 章"
        ChaptersKey.NoImage -> "无章节图"
    }
    else -> when (key) {
        ChaptersKey.SectionTitle -> "Chapters"
        ChaptersKey.FallbackTitle -> "Chapter $number"
        ChaptersKey.NoImage -> "No chapter image"
    }
}

// 章节起始时间戳：Duration → H:MM:SS（有小时）/ M:SS（无小时）。语言无关的时间码，两侧一致。
private fun formatChapterTimestamp(position: Duration): String {
    val totalSeconds = position.inWholeSeconds
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "$hours:${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
    } else {
        "$minutes:${seconds.toString().padStart(2, '0')}"
    }
}

private enum class ExternalLinksKey { SectionTitle, Empty }

// 外部链接栏新增文案：走 AppDisplayLanguage 分支（当前锁定简中，其余回退英文），
// 为后续多语言解锁预留唯一入口——与媒体信息栏 mediaInfoLabel 同构。
private fun externalLinksLabel(appDisplayLanguage: AppDisplayLanguage, key: ExternalLinksKey): String =
    when (appDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> when (key) {
            ExternalLinksKey.SectionTitle -> "外部链接"
            ExternalLinksKey.Empty -> "暂无外部链接"
        }
        else -> when (key) {
            ExternalLinksKey.SectionTitle -> "External Links"
            ExternalLinksKey.Empty -> "No external links"
        }
    }

private enum class EpisodeCardKey { Favorite, Favorited, MarkWatched, Watched }

// 集卡片角标按钮的无障碍文案：走 AppDisplayLanguage 分支（当前锁定简中，其余回退英文），
// 为后续多语言解锁预留唯一入口——与 externalLinksLabel / watchedToggleContentDescription 同构。
private fun episodeCardLabel(appDisplayLanguage: AppDisplayLanguage, key: EpisodeCardKey): String =
    when (appDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> when (key) {
            EpisodeCardKey.Favorite -> "收藏本集"
            EpisodeCardKey.Favorited -> "已收藏本集，点击取消"
            EpisodeCardKey.MarkWatched -> "标记本集已看"
            EpisodeCardKey.Watched -> "本集已看，点击取消"
        }
        else -> when (key) {
            EpisodeCardKey.Favorite -> "Favorite this episode"
            EpisodeCardKey.Favorited -> "Favorited — tap to clear"
            EpisodeCardKey.MarkWatched -> "Mark episode as watched"
            EpisodeCardKey.Watched -> "Watched — tap to clear"
        }
    }

// 打开外链失败时返回可读错误文案（不吞异常、不伪装成功），成功返回 null。
private fun openExternalUri(
    uriHandler: UriHandler,
    url: String,
    appDisplayLanguage: AppDisplayLanguage,
): String? = try {
    uriHandler.openUri(url)
    null
} catch (error: Throwable) {
    val reason = error.message ?: url
    when (appDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> "无法打开链接：$reason"
        else -> "Failed to open link: $reason"
    }
}

/**
 * 媒体信息栏：列出选轨器中的全部版本。当前选中版本置顶，其余保持原相对顺序。
 * 每个版本：清洗后的主标题、容器/大小/添加时间副行，再接既有逐轨横向卡片。
 */
@Composable
private fun MediaInfoSection(
    sources: List<MediaSourceInfo>,
    selectedSourceId: String?,
    versionDisplayNames: Map<String, String>,
    dateCreated: Instant?,
    appDisplayLanguage: AppDisplayLanguage,
    titleModifier: Modifier,
    railContentPadding: PaddingValues,
) {
    val orderedSources = orderedMediaInfoSources(sources, selectedSourceId)
    if (orderedSources.isEmpty()) return

    SectionTitle(mediaInfoLabel(appDisplayLanguage, MediaInfoKey.SectionTitle), modifier = titleModifier)
    Spacer(Modifier.height(spacingS))

    val formattedDateAdded = dateCreated?.let(::formatDateAdded)
    orderedSources.forEachIndexed { index, source ->
        if (index > 0) Spacer(Modifier.height(spacingL))
        MediaInfoVersionBlock(
            source = source,
            displayName = source.versionTitle(versionDisplayNames),
            formattedDateAdded = formattedDateAdded,
            appDisplayLanguage = appDisplayLanguage,
            titleModifier = titleModifier,
            railContentPadding = railContentPadding,
        )
    }
}

@Composable
private fun MediaInfoVersionBlock(
    source: MediaSourceInfo,
    displayName: String,
    formattedDateAdded: String?,
    appDisplayLanguage: AppDisplayLanguage,
    titleModifier: Modifier,
    railContentPadding: PaddingValues,
) {
    val titleColor = detailsNeutralForeground()
    Text(
        text = displayName,
        style = MaterialTheme.typography.titleSmall,
        color = titleColor,
        modifier = titleModifier,
    )
    val metaLine = mediaInfoMetaLine(
        container = source.container,
        formattedSize = source.sizeBytes?.let(::formatSize),
        formattedDateAdded = formattedDateAdded,
    )
    if (metaLine != null) {
        Text(
            text = metaLine,
            style = MaterialTheme.typography.bodySmall,
            color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
            modifier = titleModifier.padding(top = spacingXS),
        )
    }

    val cards = buildTrackCards(source, appDisplayLanguage)
    if (cards.isNotEmpty()) {
        Spacer(Modifier.height(spacingM))
        FixedMaxHeightTrackRail(
            cards = cards,
            contentPadding = railContentPadding,
            cardWidth = 200.dp,
            horizontalSpacing = spacingM,
            railModifier = Modifier.fillMaxWidth(),
        )
    }
}

private enum class TrackInfoCardType { Video, Audio, Subtitle }

// 轨道类型图标：视频用胶片、音频用音符、字幕用字幕条，与卡片头部文字呼应。
private fun trackIcon(type: TrackInfoCardType): ImageVector = when (type) {
    TrackInfoCardType.Video -> Icons.Filled.Movie
    TrackInfoCardType.Audio -> Icons.Filled.MusicNote
    TrackInfoCardType.Subtitle -> Icons.Filled.Subtitles
}

private data class TrackInfoCard(
    val key: String,
    val type: TrackInfoCardType,
    val header: String,
    val fields: List<Pair<String, String>>,
)

private fun buildTrackCards(
    source: MediaSourceInfo,
    appDisplayLanguage: AppDisplayLanguage,
): List<TrackInfoCard> = buildList {
    source.tracks.video.forEachIndexed { index, track ->
        add(
            TrackInfoCard(
                key = "${source.id}-video-${track.id}",
                type = TrackInfoCardType.Video,
                header = "${mediaInfoLabel(appDisplayLanguage, MediaInfoKey.TrackVideo)} #${index + 1}",
                fields = buildTrackFields(appDisplayLanguage) {
                    // 标题类（标题 / 名称）优先，便于一眼识别轨道。
                    text(MediaInfoKey.FieldTitle, track.title)
                    text(MediaInfoKey.FieldDisplayName, track.displayName)
                    text(MediaInfoKey.FieldCodec, track.codec)
                    text(MediaInfoKey.FieldProfile, track.profile)
                    number(MediaInfoKey.FieldLevel, track.level)
                    text(MediaInfoKey.FieldLanguage, track.language)
                    if (track.width != null && track.height != null) {
                        put(MediaInfoKey.FieldResolution, "${track.width}x${track.height}")
                    }
                    text(MediaInfoKey.FieldAspectRatio, track.aspectRatio)
                    text(MediaInfoKey.FieldPixelFormat, track.pixelFormat)
                    int(MediaInfoKey.FieldBitDepth, track.bitDepth)
                    text(MediaInfoKey.FieldVideoRange, track.videoRange)
                    text(MediaInfoKey.FieldVideoRangeType, track.videoRangeType)
                    text(MediaInfoKey.FieldColorSpace, track.colorSpace)
                    text(MediaInfoKey.FieldColorTransfer, track.colorTransfer)
                    text(MediaInfoKey.FieldColorPrimaries, track.colorPrimaries)
                    number(MediaInfoKey.FieldFrameRate, track.frameRate)
                    int(MediaInfoKey.FieldRefFrames, track.refFrames)
                    if (track.isAvc) flag(MediaInfoKey.FieldIsAvc)
                    if (track.isInterlaced) flag(MediaInfoKey.FieldIsInterlaced)
                    track.bitrate?.let { put(MediaInfoKey.FieldBitrate, formatBitrate(it)) }
                },
            ),
        )
    }
    source.tracks.audio.forEachIndexed { index, track ->
        add(
            TrackInfoCard(
                key = "${source.id}-audio-${track.id}",
                type = TrackInfoCardType.Audio,
                header = "${mediaInfoLabel(appDisplayLanguage, MediaInfoKey.TrackAudio)} #${index + 1}",
                fields = buildTrackFields(appDisplayLanguage) {
                    text(MediaInfoKey.FieldDisplayName, track.displayName)
                    text(MediaInfoKey.FieldCodec, track.codec)
                    text(MediaInfoKey.FieldProfile, track.profile)
                    number(MediaInfoKey.FieldLevel, track.level)
                    int(MediaInfoKey.FieldBitDepth, track.bitDepth)
                    text(MediaInfoKey.FieldLanguage, track.language)
                    int(MediaInfoKey.FieldChannels, track.channels)
                    text(MediaInfoKey.FieldChannelLayout, track.channelLayout)
                    int(MediaInfoKey.FieldSampleRate, track.sampleRate)
                    track.bitrate?.let { put(MediaInfoKey.FieldBitrate, formatBitrate(it)) }
                    if (track.isDefault) flag(MediaInfoKey.FieldDefault)
                },
            ),
        )
    }
    source.tracks.subtitles.forEachIndexed { index, track ->
        add(
            TrackInfoCard(
                key = "${source.id}-subtitle-${track.id}",
                type = TrackInfoCardType.Subtitle,
                header = "${mediaInfoLabel(appDisplayLanguage, MediaInfoKey.TrackSubtitle)} #${index + 1}",
                fields = buildTrackFields(appDisplayLanguage) {
                    text(MediaInfoKey.FieldTitle, track.title)
                    text(MediaInfoKey.FieldDisplayName, track.displayName)
                    text(MediaInfoKey.FieldCodec, track.codec)
                    text(MediaInfoKey.FieldLanguage, track.language)
                    if (track.isForced) flag(MediaInfoKey.FieldForced)
                    if (track.isExternal) flag(MediaInfoKey.FieldExternal)
                    if (track.isDefault) flag(MediaInfoKey.FieldDefault)
                },
            ),
        )
    }
}

// 轨道字段收集器：只收非空字段，键为已本地化的标签，值保留原样。
private class TrackFieldBuilder(private val appDisplayLanguage: AppDisplayLanguage) {
    val fields = mutableListOf<Pair<String, String>>()
    fun put(key: MediaInfoKey, value: String) {
        fields.add(mediaInfoLabel(appDisplayLanguage, key) to value)
    }
    fun text(key: MediaInfoKey, value: String?) {
        value?.takeIf { it.isNotBlank() }?.let { put(key, it) }
    }
    fun number(key: MediaInfoKey, value: Double?) {
        value?.let { put(key, formatNumber(it)) }
    }
    fun int(key: MediaInfoKey, value: Int?) {
        value?.let { put(key, it.toString()) }
    }
    fun flag(key: MediaInfoKey) {
        fields.add(mediaInfoLabel(appDisplayLanguage, key) to mediaInfoLabel(appDisplayLanguage, MediaInfoKey.ValueYes))
    }
}

private fun buildTrackFields(
    appDisplayLanguage: AppDisplayLanguage,
    block: TrackFieldBuilder.() -> Unit,
): List<Pair<String, String>> = TrackFieldBuilder(appDisplayLanguage).apply(block).fields

/**
 * 逐轨信息卡片：纯展示，无点击。悬停/焦点时整卡缩放（graphicsLayer scale），带背景与描边。
 * 卡片宽度固定、高度随字段数自适应，rail 中形成不等高布局。
 */
@Composable
private fun TrackInfoCard(card: TrackInfoCard, cardWidth: Dp) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHighlighted = isHovered || isFocused
    val scale by animateFloatAsState(
        targetValue = if (isHighlighted) 1.04f else 1f,
        animationSpec = spring(),
        label = "trackCardScale",
    )
    val shape = RoundedCornerShape(cornerRadiusM)
    // 本卡有不透明 surfaceVariant 实底（见下方 background），文字并不压在毛玻璃背景上，
    // 故**刻意**保留主题极性判定，不接 isNeutralPageForegroundLight（ADR-0050 §5 排除项）。
    val isDarkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val headerTextColor = if (isDarkTheme) Color.White else Color.Black
    val valueTextColor = if (isDarkTheme) Color.White else Color.Black
    Column(
        modifier = Modifier
            .width(cardWidth)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(
                if (isHighlighted) MaterialTheme.colorScheme.focusHighlight else MaterialTheme.colorScheme.surfaceVariant,
            )
            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), shape)
            .hoverable(interactionSource)
            .focusable(interactionSource = interactionSource)
            .padding(spacingM),
        verticalArrangement = Arrangement.spacedBy(spacingXS),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacingXS)) {
            Icon(
                imageVector = trackIcon(card.type),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = card.header,
                style = MaterialTheme.typography.labelLarge,
                color = headerTextColor,
                fontWeight = FontWeight.Bold,
            )
        }
        if (card.fields.isNotEmpty()) {
            TrackFieldTable(
                fields = card.fields,
                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                valueColor = valueTextColor,
                textStyle = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

/**
 * 逐轨卡片字段表：字段名按本卡最长标签定列宽并右对齐，内容从同一 x 起排。
 * 避免「标题：」「动态范围类型：」长短不一把内容列挤乱。
 */
@Composable
private fun TrackFieldTable(
    fields: List<Pair<String, String>>,
    labelColor: Color,
    valueColor: Color,
    textStyle: TextStyle,
) {
    val spacingPx = with(LocalDensity.current) { spacingXS.roundToPx() }
    Layout(
        content = {
            fields.forEach { (label, value) ->
                Text(
                    text = "$label：",
                    style = textStyle,
                    color = labelColor,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                )
                Text(
                    text = value,
                    style = textStyle,
                    color = valueColor,
                )
            }
        },
    ) { measurables, constraints ->
        if (measurables.isEmpty()) {
            return@Layout layout(0, 0) {}
        }
        val pairs = measurables.chunked(2)
        val labelColumnWidth = trackFieldLabelColumnWidth(
            labelIntrinsicWidths = pairs.map { it[0].maxIntrinsicWidth(Constraints.Infinity) },
            maxWidth = constraints.maxWidth,
        )
        val valueX = trackFieldValueColumnX(labelColumnWidth, spacingPx)
        val valueMaxWidth = (constraints.maxWidth - valueX).coerceAtLeast(0)
        val rows = pairs.map { (labelMeasurable, valueMeasurable) ->
            val labelPlaceable = labelMeasurable.measure(
                Constraints(minWidth = labelColumnWidth, maxWidth = labelColumnWidth),
            )
            val valuePlaceable = valueMeasurable.measure(
                Constraints(maxWidth = valueMaxWidth),
            )
            labelPlaceable to valuePlaceable
        }
        val contentWidth = valueX + (rows.maxOfOrNull { it.second.width } ?: 0)
        val width = when {
            constraints.hasBoundedWidth -> constraints.maxWidth
            else -> contentWidth.coerceIn(constraints.minWidth, constraints.maxWidth)
        }
        var y = 0
        val ys = IntArray(rows.size)
        rows.forEachIndexed { index, (label, value) ->
            ys[index] = y
            y += maxOf(label.height, value.height) + spacingPx
        }
        val height = (y - spacingPx).coerceAtLeast(0)
        layout(width, height) {
            rows.forEachIndexed { index, (label, value) ->
                label.place(0, ys[index])
                value.place(valueX, ys[index])
            }
        }
    }
}

/**
 * 固定行高到最长卡片的逐轨 rail。
 *
 * 用 SubcomposeLayout 把每张卡片在固定宽度、无高度上限的约束下「预量」一次，取所有卡片高度的最大值，
 * 再用该最大值固定 LazyRow 行高。这样长卡片滚入/滚出时不会撑动 rail 渲染区域（高度恒定），
 * 短卡片在固定行高内顶对齐、下方留空，保留「不等高」外观。
 *
 * 预量阶段把每张卡片 subcompose 一次仅为读高度，LazyRow 中真正组合渲染的卡片是另一组实例，
 * 因此每张卡片最终组合两次（一次量高度、一次渲染）。逐轨卡片数量很少（一个源一到十几条），
 * 双倍组合代价可忽略，换来 rail 高度恒定、滚动不抖动，符合需求。
 */
@Composable
private fun FixedMaxHeightTrackRail(
    cards: List<TrackInfoCard>,
    contentPadding: PaddingValues,
    cardWidth: Dp,
    horizontalSpacing: Dp,
    railModifier: Modifier,
) {
    val cardWidthPx = with(LocalDensity.current) { cardWidth.roundToPx() }
    val horizontalSpacingPx = with(LocalDensity.current) { horizontalSpacing.roundToPx() }
    val startPaddingPx = with(LocalDensity.current) { contentPadding.calculateStartPadding(LayoutDirection.Ltr).roundToPx() }
    val endPaddingPx = with(LocalDensity.current) { contentPadding.calculateEndPadding(LayoutDirection.Ltr).roundToPx() }

    SubcomposeLayout(modifier = railModifier) { constraints ->
        // 可用宽度：去掉左右内容内边距，得到 LazyRow 的实际可用宽度。
        val availableWidth = (constraints.maxWidth - startPaddingPx - endPaddingPx).coerceAtLeast(0)
        // 预量约束：卡片宽度固定，高度不限（maxHeight = Constraints.Infinity），测得每张卡片自然高度。
        val cardMeasureConstraints = Constraints(
            maxWidth = cardWidthPx,
            maxHeight = Constraints.Infinity,
        )
        // subcompose 每张卡片一次仅为读高度；slot indices 与 cards 下标一一对应。
        var maxHeightPx = 0
        cards.forEachIndexed { index, card ->
            val measurable = subcompose(index) { TrackInfoCard(card = card, cardWidth = cardWidth) }.single()
            val placeable = measurable.measure(cardMeasureConstraints)
            if (placeable.height > maxHeightPx) maxHeightPx = placeable.height
        }
        maxHeightPx = maxHeightPx.coerceAtLeast(0)

        // 用最大高度固定 LazyRow 行高。LazyRow 子项的纵向可用高度与 row 一致（不再随当前可见项纠缠）。
        val rowConstraints = Constraints(
            maxWidth = constraints.maxWidth,
            maxHeight = maxHeightPx.coerceAtLeast(1),
        )
        val rowPlaceable = subcompose(cards.size) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
                verticalAlignment = Alignment.Top,
                contentPadding = contentPadding,
            ) {
                items(cards, key = { it.key }) { card ->
                    TrackInfoCard(card = card, cardWidth = cardWidth)
                }
            }
        }.single().measure(rowConstraints)

        layout(constraints.maxWidth, maxHeightPx) {
            rowPlaceable.place(0, 0)
        }
    }
}

private enum class MediaInfoKey {
    SectionTitle, FileName, DateAdded, Container, Size, Duration,
    TrackVideo, TrackAudio, TrackSubtitle,
    FieldTitle, FieldDisplayName, FieldCodec, FieldLanguage, FieldResolution,
    FieldVideoRange, FieldVideoRangeType, FieldBitrate, FieldChannels, FieldChannelLayout,
    FieldSampleRate, FieldProfile, FieldLevel, FieldBitDepth, FieldAspectRatio, FieldPixelFormat,
    FieldColorSpace, FieldColorTransfer, FieldColorPrimaries, FieldFrameRate,
    FieldIsAvc, FieldIsInterlaced, FieldRefFrames,
    FieldDefault, FieldForced, FieldExternal,
    ValueYes,
}

// 媒体信息栏所有用户可见标签，经 AppDisplayLanguage 分支提供（当前锁定简中，else 英文回退），
// 为后续多语言解锁预留唯一入口，与 toCreditCategoryLabel / watchedToggleContentDescription 同构。
private fun mediaInfoLabel(appDisplayLanguage: AppDisplayLanguage, key: MediaInfoKey): String =
    when (appDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> when (key) {
            MediaInfoKey.SectionTitle -> "媒体信息"
            MediaInfoKey.FileName -> "视频文件名"
            MediaInfoKey.DateAdded -> "添加日期"
            MediaInfoKey.Container -> "容器格式"
            MediaInfoKey.Size -> "大小"
            MediaInfoKey.Duration -> "时长"
            MediaInfoKey.TrackVideo -> "视频"
            MediaInfoKey.TrackAudio -> "音频"
            MediaInfoKey.TrackSubtitle -> "字幕"
            MediaInfoKey.FieldTitle -> "标题"
            MediaInfoKey.FieldDisplayName -> "名称"
            MediaInfoKey.FieldCodec -> "编解码"
            MediaInfoKey.FieldLanguage -> "语言"
            MediaInfoKey.FieldResolution -> "分辨率"
            MediaInfoKey.FieldVideoRange -> "动态范围"
            MediaInfoKey.FieldVideoRangeType -> "动态范围类型"
            MediaInfoKey.FieldBitrate -> "比特率"
            MediaInfoKey.FieldChannels -> "声道数"
            MediaInfoKey.FieldChannelLayout -> "声道布局"
            MediaInfoKey.FieldSampleRate -> "采样率"
            MediaInfoKey.FieldProfile -> "编码配置"
            MediaInfoKey.FieldLevel -> "级别"
            MediaInfoKey.FieldBitDepth -> "位深"
            MediaInfoKey.FieldAspectRatio -> "宽高比"
            MediaInfoKey.FieldPixelFormat -> "像素格式"
            MediaInfoKey.FieldColorSpace -> "色彩空间"
            MediaInfoKey.FieldColorTransfer -> "色彩传输"
            MediaInfoKey.FieldColorPrimaries -> "色彩原色"
            MediaInfoKey.FieldFrameRate -> "帧率"
            MediaInfoKey.FieldIsAvc -> "AVC"
            MediaInfoKey.FieldIsInterlaced -> "隔行扫描"
            MediaInfoKey.FieldRefFrames -> "参考帧"
            MediaInfoKey.FieldDefault -> "默认"
            MediaInfoKey.FieldForced -> "强制"
            MediaInfoKey.FieldExternal -> "外挂"
            MediaInfoKey.ValueYes -> "是"
        }
        else -> when (key) {
            MediaInfoKey.SectionTitle -> "Media info"
            MediaInfoKey.FileName -> "File name"
            MediaInfoKey.DateAdded -> "Date added"
            MediaInfoKey.Container -> "Container"
            MediaInfoKey.Size -> "Size"
            MediaInfoKey.Duration -> "Duration"
            MediaInfoKey.TrackVideo -> "Video"
            MediaInfoKey.TrackAudio -> "Audio"
            MediaInfoKey.TrackSubtitle -> "Subtitle"
            MediaInfoKey.FieldTitle -> "Title"
            MediaInfoKey.FieldDisplayName -> "Name"
            MediaInfoKey.FieldCodec -> "Codec"
            MediaInfoKey.FieldLanguage -> "Language"
            MediaInfoKey.FieldResolution -> "Resolution"
            MediaInfoKey.FieldVideoRange -> "Dynamic range"
            MediaInfoKey.FieldVideoRangeType -> "HDR type"
            MediaInfoKey.FieldBitrate -> "Bitrate"
            MediaInfoKey.FieldChannels -> "Channels"
            MediaInfoKey.FieldChannelLayout -> "Channel layout"
            MediaInfoKey.FieldSampleRate -> "Sample rate"
            MediaInfoKey.FieldProfile -> "Profile"
            MediaInfoKey.FieldLevel -> "Level"
            MediaInfoKey.FieldBitDepth -> "Bit depth"
            MediaInfoKey.FieldAspectRatio -> "Aspect ratio"
            MediaInfoKey.FieldPixelFormat -> "Pixel format"
            MediaInfoKey.FieldColorSpace -> "Color space"
            MediaInfoKey.FieldColorTransfer -> "Color transfer"
            MediaInfoKey.FieldColorPrimaries -> "Color primaries"
            MediaInfoKey.FieldFrameRate -> "Frame rate"
            MediaInfoKey.FieldIsAvc -> "AVC"
            MediaInfoKey.FieldIsInterlaced -> "Interlaced"
            MediaInfoKey.FieldRefFrames -> "Ref frames"
            MediaInfoKey.FieldDefault -> "Default"
            MediaInfoKey.FieldForced -> "Forced"
            MediaInfoKey.FieldExternal -> "External"
            MediaInfoKey.ValueYes -> "Yes"
        }
    }

// 大小：字节 → 人类可读 GB/MB/KB，保留两位小数（GB）/一位（MB）。1024 进制。
private fun formatSize(bytes: Long): String {
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> "${roundTo(gb, 2)} GB"
        mb >= 1.0 -> "${roundTo(mb, 1)} MB"
        kb >= 1.0 -> "${roundTo(kb, 0)} KB"
        else -> "$bytes B"
    }
}

// 比特率：bps → kbps（整数）。与 buildTags 中 "${it / 1000} kbps" 保持一致口径。
internal fun formatBitrate(bitrate: Long): String = "${bitrate / 1000} kbps"

// 数值型字段（级别 / 帧率等）：整数去掉 ".0" 尾巴，非整数保留原值。不做四舍五入、不截断。
internal fun formatNumber(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()

// 添加日期：Emby DateCreated 是 UTC 时间，必须按用户当前系统时区展示，否则小时会与本地时间错位。
// 走平台 expect/actual（formatLocalDateTime）做 UTC→本地时区换算并格式化为「年-月-日 时:分:秒」，
// 失败（无法解析）返回 null，由调用方按缺失处理——不伪造时间、不静默吞错。
private fun formatDateAdded(instant: Instant): String? = instant.formatLocalDateTime()

private fun roundTo(value: Double, decimals: Int): String {
    var factor = 1.0
    repeat(decimals) { factor *= 10 }
    val rounded = kotlin.math.round(value * factor) / factor
    return if (decimals == 0) rounded.toLong().toString() else rounded.toString()
}

internal fun EpisodeSummary.episodeTitle(): String {
    val s = seasonNumber?.let { "S$it" }.orEmpty()
    val e = episodeNumber?.let { "E$it" }.orEmpty()
    val prefix = "$s$e".takeIf { it.isNotBlank() }?.let { "$it. " }.orEmpty()
    return "$prefix$title"
}

private fun me.paxton.yanamix.domain.playback.WatchedState.progressFraction(): Float? {
    val pos = position ?: return null
    val duration = pos.duration ?: return null
    if (duration.inWholeMilliseconds <= 0) return null
    return (pos.position.inWholeMilliseconds.toFloat() / duration.inWholeMilliseconds.toFloat())
        .coerceIn(0f, 1f)
}

private fun formatRating(value: Double): String {
    // 用 round 四舍五入而非 toLong 截断：浮点下 8.7 实存为 8.6999…，截断会得 8.6；
    // CriticRating/10 归一化后同样受影响。与 MediaPosterBadges.formatRatingOneDecimal 同步修正，见 ADR-0040 v1.3。
    val rounded = kotlin.math.round(value * 10) / 10.0
    return rounded.toString()
}
