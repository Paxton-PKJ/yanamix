package me.paxton.yanamix.feature.persondetails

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
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import coil3.Image
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.sanitizeExternalHttpUrl
import me.paxton.yanamix.ui.adaptive.LocalAdaptiveLayoutSpec
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.component.MediaPoster
import me.paxton.yanamix.ui.foundation.component.SectionHeader
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixMediaRail
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshablePage
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.HeroImageLuminanceAnalyzer
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.HeroEdgeScrim
import me.paxton.yanamix.ui.foundation.theme.neutralPageForegroundColor
import me.paxton.yanamix.ui.foundation.theme.pageOverlayTextShadow
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS

import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/** 人物页头区背景模糊半径（dp）。原为调用点内联字面量 48dp，提为常量以便单变量实验引用。 */
private const val PersonDetailsPhotoBlurDp: Float = 48f

/**
 * 进页面加载指示器的显示延迟（ADR-0059 §7）。沿用 `LibraryBrowserScreen` / `FavoritesRoute` 的
 * 既有约定与**同一数值**，非新造阈值。**只延迟视觉指示器**：数据加载与错误语义完全不变。
 */
private val PageEntryLoadingIndicatorDelay = 150.milliseconds

@Composable
fun PersonDetailsScreen(
    state: PersonDetailsUiState,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onBack: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    /**
     * 顶部按钮主题回传：根据 hero 图片亮度与滚动位置动态决定悬浮按钮（返回/刷新）应使用亮色还是暗色。
     * true = 使用亮色按钮（暗色背景），false = 使用暗色按钮（亮色背景），null = 使用主题默认色。
     */
    onTopButtonThemeChange: (Boolean?) -> Unit = {},
) {
    if (state !is PersonDetailsUiState.Content) {
        LaunchedEffect(state) {
            onTopButtonThemeChange(null)
        }
    }
    when (state) {
        is PersonDetailsUiState.Loading -> LoadingState(
            message = appStringResource(AppStrings.person_details_loading),
            visibilityDelay = PageEntryLoadingIndicatorDelay,
        )
        is PersonDetailsUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
        is PersonDetailsUiState.Content -> YanamixRefreshablePage(
            isRefreshing = state.isRefreshing,
            onRefresh = onRefresh,
            // 刷新与返回同行由 app-shell PageBackAction.trailingAction 承载，抑制默认右上角浮层。
            showOverlayButton = false,
        ) {
            PersonDetailsContent(
                detail = state.detail,
                onMediaClick = onMediaClick,
                contentPadding = contentPadding,
                onTopButtonThemeChange = onTopButtonThemeChange,
            )
        }
    }
}

@Composable
private fun PersonDetailsContent(
    detail: PersonDetail,
    onMediaClick: (MediaRef) -> Unit,
    contentPadding: PaddingValues,
    onTopButtonThemeChange: (Boolean?) -> Unit,
) {
    val layoutSpec = LocalAdaptiveLayoutSpec.current
    val layoutDirection = LocalLayoutDirection.current
    val startInset = contentPadding.calculateStartPadding(layoutDirection)
    val endInset = contentPadding.calculateEndPadding(layoutDirection)
    val bottomInset = contentPadding.calculateBottomPadding()
    val horizontalMargin = layoutSpec.pageHorizontalPadding
    val sectionSpacing = layoutSpec.sectionSpacing
    val horizontal = Modifier.padding(start = startInset + horizontalMargin, end = endInset + horizontalMargin)
    val railPadding = PaddingValues(start = startInset + horizontalMargin, end = endInset + horizontalMargin)
    val overviewMaxWidth = layoutSpec.readableContentMaxWidth.takeIf { it.isSpecified } ?: 720.dp

    val scrollState = rememberScrollState()
    // Hero 图片亮度分析：图片加载成功后分析顶部区域亮度，缓存结果供滚动判定使用。
    var heroImageLuminance by remember { mutableStateOf<Float?>(null) }
    val coroutineScope = rememberCoroutineScope()

    val themeLuminance = MaterialTheme.colorScheme.background.luminance()

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val heroHeight = layoutSpec.detailsHeroHeight(maxHeight)
        val heroHeightPx = with(LocalDensity.current) { heroHeight.toPx() }
        val buttonAreaHeightPx = with(LocalDensity.current) { 56.dp.toPx() }

        // 顶部按钮主题判定：滚动越过 hero 边界稳定后（debounce 200ms）根据滚动位置与图片亮度决定按钮明暗。
        val currentOnTopButtonThemeChange by rememberUpdatedState(onTopButtonThemeChange)
        LaunchedEffect(scrollState, heroHeightPx, buttonAreaHeightPx, heroImageLuminance, themeLuminance) {
            snapshotFlow { scrollState.value.toFloat() < heroHeightPx - buttonAreaHeightPx }
                .distinctUntilChanged()
                .collectLatest { isOverHero ->
                    kotlinx.coroutines.delay(200)
                    val useLightButtons = if (isOverHero) {
                        // 按钮仍在 hero 图片上：根据图片亮度判定（亮度 < 0.5 为暗背景，需亮色按钮）
                        heroImageLuminance?.let { it < 0.5f }
                    } else {
                        // 按钮已滚出图片区域：根据主题明暗判定
                        themeLuminance < 0.5f
                    }
                    currentOnTopButtonThemeChange(useLightButtons)
                }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState),
        ) {
            PersonHero(
                detail = detail,
                heroHeight = heroHeight,
                modifier = Modifier.fillMaxWidth().height(heroHeight),
                onImageLoaded = { image ->
                    // 图片加载成功后分析亮度（采样顶部 25% 区域）
                    coroutineScope.launch {
                        heroImageLuminance = HeroImageLuminanceAnalyzer.analyzeTopRegion(image)
                    }
                },
            )

            // 简介为空时隐藏简介区，不显示占位。
            detail.overview?.let { overview ->
                Spacer(Modifier.height(spacingM))
                Text(
                    text = overview,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = horizontal.then(Modifier.widthIn(max = overviewMaxWidth)),
                )
            }

            if (detail.movies.isNotEmpty()) {
                Spacer(Modifier.height(sectionSpacing))
                SectionHeader(title = appStringResource(AppStrings.person_details_movies), modifier = horizontal)
                Spacer(Modifier.height(spacingS))
                WorkRail(items = detail.movies, onMediaClick = onMediaClick, contentPadding = railPadding)
            }

            if (detail.series.isNotEmpty()) {
                Spacer(Modifier.height(sectionSpacing))
                SectionHeader(title = appStringResource(AppStrings.person_details_series), modifier = horizontal)
                Spacer(Modifier.height(spacingS))
                WorkRail(items = detail.series, onMediaClick = onMediaClick, contentPadding = railPadding)
            }

            // 电影与剧集都为空时，在作品区显示占位。
            if (detail.movies.isEmpty() && detail.series.isEmpty()) {
                Spacer(Modifier.height(sectionSpacing))
                Text(
                    text = appStringResource(AppStrings.person_details_no_works),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = horizontal,
                )
            }

            ExternalLinks(detail = detail, modifier = horizontal)

            Spacer(Modifier.height(bottomInset + 24.dp))
        }
    }
}

@Composable
private fun PersonHero(
    detail: PersonDetail,
    heroHeight: Dp,
    modifier: Modifier = Modifier,
    onImageLoaded: ((Image) -> Unit)? = null,
) {
    val layoutSpec = LocalAdaptiveLayoutSpec.current
    val horizontalMargin = layoutSpec.pageHorizontalPadding
    val photoUrl = detail.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
        ?: detail.images.firstOrNull()?.url

    Box(modifier = modifier) {
        if (photoUrl != null) {
            // 背景层：同一图片放大 + 模糊，模拟图片边缘色扩展填充。
            AsyncMediaImage(
                url = photoUrl,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    // 离屏 layer（人物头区）：BlurEffect。
                    .blur(PersonDetailsPhotoBlurDp.dp),
                contentScale = ContentScale.Crop,
            )
            // 前景层：头像完整显示、不裁切。
            AsyncMediaImage(
                url = photoUrl,
                contentDescription = detail.name,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = horizontalMargin),
                contentScale = ContentScale.Fit,
                onImageLoaded = { image ->
                    onImageLoaded?.invoke(image)
                },
            )
        }

        val gradientColor = MaterialTheme.colorScheme.background
        HeroEdgeScrim(
            gradientColor = gradientColor,
            frostedPageBackgroundEnabled = false,
            startFraction = 0.40f,
            modifier = Modifier.fillMaxSize(),
        )

        Text(
            text = detail.name,
            style = MaterialTheme.typography.headlineMedium.copy(
                shadow = pageOverlayTextShadow(),
            ),
            color = neutralPageForegroundColor(),
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = horizontalMargin, vertical = spacingL)
                .semantics { heading() },
        )
    }
}

@Composable
private fun WorkRail(
    items: List<MediaItem>,
    onMediaClick: (MediaRef) -> Unit,
    contentPadding: PaddingValues,
) {
    YanamixMediaRail(
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        items(items.size, key = { items[it].ref.mediaId.value }) { index ->
            val media = items[index]
            YanamixActionSurface(
                onClick = { onMediaClick(media.ref) },
                contentDescription = media.title,
                color = MaterialTheme.colorScheme.surface,
                contentPadding = PaddingValues(0.dp),
            ) {
                MediaPoster(
                    images = media.images,
                    title = media.title,
                    subtitle = media.productionYear?.toString(),
                )
            }
        }
    }
}

@Composable
private fun ExternalLinks(
    detail: PersonDetail,
    modifier: Modifier = Modifier,
) {
    val uriHandler = LocalUriHandler.current
    val tmdbUrl = detail.tmdbUrl()
    val imdbUrl = detail.imdbUrl()
    // 两个 provider ID 都缺失时隐藏整个外部链接区，不显示占位。
    if (tmdbUrl == null && imdbUrl == null) return

    var linkError by remember { mutableStateOf<String?>(null) }
    val openLinkFailedTemplate = appStringResource(AppStrings.person_details_open_link_failed, "__DETAIL__")

    Spacer(Modifier.height(spacingL))
    SectionHeader(title = appStringResource(AppStrings.person_details_external_links), modifier = modifier)
    Spacer(Modifier.height(spacingS))
    Column(modifier = modifier) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(spacingS),
        ) {
            tmdbUrl?.let { url ->
                val tmdbDescription = appStringResource(AppStrings.a11y_open_external_link, "TMDB")
                YanamixButton(
                    text = "TMDB",
                    onClick = { linkError = openUri(uriHandler, url, openLinkFailedTemplate) },
                    modifier = Modifier.semantics { contentDescription = tmdbDescription },
                )
            }
            imdbUrl?.let { url ->
                val imdbDescription = appStringResource(AppStrings.a11y_open_external_link, "IMDb")
                YanamixButton(
                    text = "IMDb",
                    onClick = { linkError = openUri(uriHandler, url, openLinkFailedTemplate) },
                    modifier = Modifier.semantics { contentDescription = imdbDescription },
                )
            }
        }
        // 打开失败显式展示错误信息，不伪装成功。
        linkError?.let { message ->
            Spacer(Modifier.height(spacingS))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.statusLiveRegion(StatusLiveRegionRole.Status),
            )
        }
    }
}

internal fun openUri(uriHandler: UriHandler, url: String, errorTemplate: String): String? {
    val sanitizedUrl = sanitizeExternalHttpUrl(url)
        ?: return errorTemplate.replace("__DETAIL__", url)
    return try {
        uriHandler.openUri(sanitizedUrl)
        null
    } catch (error: Throwable) {
        errorTemplate.replace("__DETAIL__", error.message ?: sanitizedUrl)
    }
}
