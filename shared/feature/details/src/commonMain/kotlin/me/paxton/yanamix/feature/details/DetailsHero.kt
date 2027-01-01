package me.paxton.yanamix.feature.details

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.Image
import kotlin.time.Duration
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.media.GenreId
import me.paxton.yanamix.domain.media.GenreRef
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.ui.foundation.component.yanamixFocusRing
import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.HeroImageLuminanceAnalyzer
import me.paxton.yanamix.ui.foundation.theme.isNeutralPageForegroundLight
import me.paxton.yanamix.ui.foundation.theme.pageOverlayTextShadow
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

// ── 详情页分轨滚动 / 毛玻璃（与媒体库 LibraryScreen 同口径）────────────────────────

/** Hero 背景层相对内容层的纵向视差速度比（内容 = 1，背景 = 50%）。 */
private const val DetailsHeroVerticalParallaxFactor: Float = 0.5f

/** Hero 背景底边 alpha 淡出起点（占 hero 高度比例）；不得包住 Logo/信息前景。 */
private const val DetailsHeroBottomFadeStart: Float = 0.62f

/** 详情 hero / 毛玻璃共用图源：Backdrop > Thumbnail > Primary。 */
internal fun detailsPageBackdropUrl(detail: MediaDetail): String? =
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
internal fun DetailsHeroBackdrop(
    detail: MediaDetail,
    heroHeight: Dp,
    verticalParallaxScrollPx: () -> Float,
    frostedPageBackgroundEnabled: Boolean,
    onGenreClick: (LibraryId?, GenreRef) -> Unit,
    modifier: Modifier = Modifier,
    onCoverImageLoaded: ((Image) -> Unit)? = null,
    logoActions: @Composable RowScope.() -> Unit = {},
) {
    val backdropUrl = detailsPageBackdropUrl(detail)
    val logoUrl = detail.images.firstOrNull { it.kind == MediaImageKind.Logo }?.url
    val lightLogoUrl = detail.images.firstOrNull { it.kind == MediaImageKind.LogoLight }?.url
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
                    .graphicsLayer {
                        translationY =
                            verticalParallaxScrollPx().coerceAtLeast(0f) * DetailsHeroVerticalParallaxFactor
                    },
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
                            .widthIn(max = logoMaxWidth)
                            .semantics { heading() },
                        contentScale = ContentScale.Fit,
                        loadingContent = { DetailsLogoText(detail.title) },
                        errorContent = { DetailsLogoText(detail.title) },
                    )
                } else {
                    DetailsLogoText(detail.title)
                }
                // logo 下方一行：评分 · 年份 · 时长 · 分级，居中；缺失项自动跳过，全无则不占位。
                DetailsMetaLine(detail = detail)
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
        modifier = Modifier.semantics { heading() },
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
internal fun rememberDetailsHeroContentColor(emphasized: Boolean): Color {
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
 * logo 下方元信息行：评分 · 年份 · 时长 · 分级，居中一行。
 * 各项缺失自动跳过，全部缺失则整行不渲染（不占位）。评分保留 ★ 前缀；
 * 时长走精简格式（[formatRuntimeCompact]，有小时省秒）。
 */
@Composable
private fun DetailsMetaLine(detail: MediaDetail) {
    val language = LocalAppDisplayLanguage.current
    val yearLabel = detail.productionYearRangeLabel()
    val runtimeLabel = detail.runtime?.let { formatRuntimeCompact(it) }
    val metaParts = buildList {
        detail.communityRating?.let { add("★ ${LocaleFormatters.formatRating(it, language)}") }
        yearLabel?.let { add(it) }
        runtimeLabel?.let { add(it) }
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
@Composable
private fun MediaDetail.productionYearRangeLabel(): String? {
    val startYear = productionYear ?: return productionEndYear?.toString()
    val endYear = productionEndYear
    return when {
        endYear != null && endYear != startYear -> "$startYear-$endYear"
        endYear == null && type == MediaType.Series -> "$startYear-${appStringResource(AppStrings.details_hero_ongoing)}"
        else -> startYear.toString()
    }
}

// 精简时长：有小时显示「X小时Y分」（省秒），不足一小时显示「Y分」，不足一分显示「Z秒」。
// meta 行为一眼概览，不需要秒级精度。
@Composable
private fun formatRuntimeCompact(duration: Duration): String {
    val totalSeconds = duration.inWholeSeconds
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return when {
        hours > 0 -> appStringResource(AppStrings.details_runtime_hm, hours, minutes)
        minutes > 0 -> appStringResource(AppStrings.details_runtime_m, minutes)
        else -> appStringResource(AppStrings.details_runtime_s, seconds)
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
internal fun DetailsGenreLabel(
    name: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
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
        modifier = modifier
            .yanamixFocusRing(
                focused = isFocused,
                shape = MaterialTheme.shapes.small,
                inset = false,
            )
            // padding 在 clickable/hoverable 之前：扩大可点/可悬停区域。
            .padding(horizontal = spacingXS, vertical = 2.dp)
            .hoverable(interactionSource)
            .clickable(
                role = Role.Button,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            ),
    )
}
