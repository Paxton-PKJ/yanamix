package me.paxton.yanamix.feature.library

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters
import me.paxton.yanamix.ui.foundation.media.toMediaCardTypeLabel
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

// ── 推荐区 Hero：两段速翻页 + 背景优先预加载（§三–§八 全量重构）─────────────────────────────
//
// 渲染模型：静止时只渲染「当前页」；翻页时叠放「离场页 Outgoing」与「入场页 Incoming」两层，二者背景图
// 共存并各自缓慢视差平移（图片慢），入场页由一条从右→左（或左→右）快速扫过的裁剪边界揭示（遮罩快，
// 恒有 reveal(p) ≥ imageShift(p)，见 recommendationRevealFraction / recommendationImageShiftFraction 的
// 不变量单测）；这不是整页平移或硬切，遮罩也不钉在几何缝上，满足 §五「两段速」。左下三层文字（Logo/标题、
// 信息行、简介）跟随揭示边界从侧向错峰滑入、旧内容向反向滑出（§六）。所有动画均由纯函数按进度 p 计算，可单测。

// 两段速翻页时长（毫秒）。纯 UI 呈现参数（非功能限制），沿用旧「减缓滑动」定性。
internal const val RecommendationTransitionDurationMillis: Int = 420

// 揭示遮罩相对背景图视差位移的「提前量」指数 k：reveal(p)=1-(1-p)^k，k>1 使遮罩恒领先图片位移（§五）。纯呈现参数。
internal const val RecommendationRevealExponent: Float = 2.2f

// 背景图视差位移幅度（占页宽比例）。远小于 1，背景只做小幅缓慢平移，主运动交给揭示遮罩（§五）。纯呈现参数。
// internal：供 recommendationImageTranslationPx 的纯函数单测直接引用同一常量校验视差幅度。
internal const val RecommendationImageParallaxFraction: Float = 0.16f

/**
 * 页面纵向滚动时，推荐区**背景层**相对内容层的速度比（内容层 = 1）。
 * 背景单独一层；信息区 / 指示器 / 下方 rails 同层正常滚动；背景按 50% 错位滚动。
 */
internal const val RecommendationVerticalParallaxFactor: Float = 0.5f

/**
 * 推荐区底部 alpha 淡出起点（占 hero 高度比例）。此高度以下逐渐透明，透出固定毛玻璃页背景，
 * 避免实心渐变与下方通透区形成硬分界。纯呈现参数。
 */
internal const val RecommendationHeroBottomFadeStart: Float = 0.62f

// 左下内容三层滑入/滑出的水平行程。跟随揭示边界的错峰滑动（§六）。纯呈现参数。
internal val RecommendationContentEnterTravel: Dp = 56.dp

// 内容三层（Logo/标题、信息行、简介）的错峰延迟（进度轴），同节奏依次入场（§六）。纯呈现参数。
internal val RecommendationContentStaggerDelays: List<Float> = listOf(0f, 0.08f, 0.16f)

// 松手吸附判据：拖动跨过半页即提交到相邻页，否则回弹当前页（§八 归位判定）。纯呈现参数。
internal const val RecommendationDragCommitFraction: Float = 0.5f

// 简介固定行数：超出 ellipsis，缺失以 minLines 保留等高空行，翻页信息不跳动。纯呈现参数。
internal const val RecommendationOverviewLines: Int = 3

/** 推荐区 hero 背景模糊半径（dp）。原为调用点内联字面量 32dp，提为常量以便单变量实验引用。 */
internal const val RecommendationBackdropBlurDp: Float = 32f

// Logo 显示预算（占 hero 宽/高比例）。
// - maxHeight 给竖条/方形贴高放大（旧 0.22 竖条过小）。
// - maxWidth 专收横条：过宽会使横条在 Fit 后视觉过大；竖条/方通常先触高度上限，收宽不伤它们。
// 纯呈现参数。
internal const val RecommendationLogoMaxWidthFraction: Float = 0.36f
internal const val RecommendationLogoMaxHeightFraction: Float = 0.38f

// 渲染舞台上一页所处角色：静止当前页 / 过渡中的离场页 / 过渡中的入场页。
internal enum class RecommendationStageRole { Current, Outgoing, Incoming }

// 渲染舞台：静止（仅当前页）或过渡（离场+入场两层 + 进度 0..1）。纯数据，供纯函数派生布局。
internal sealed interface RecommendationStage {
    data class Rest(val index: Int) : RecommendationStage
    data class Transition(
        val fromIndex: Int,
        val toIndex: Int,
        val direction: Int,
        val progress: Float,
    ) : RecommendationStage
}

// 一页在舞台上的落位（页索引 + 角色 + 方向 + 进度），供渲染层逐页套用平移/裁剪/内容动画。
internal data class RecommendationStagePlacement(
    val index: Int,
    val role: RecommendationStageRole,
    val direction: Int,
    val progress: Float,
)

// 入场页背景的揭示裁剪边界（占页宽比例的左右界）。
internal data class RecommendationRevealBounds(
    val leftFraction: Float,
    val rightFraction: Float,
)

// 舞台落位：静止仅当前页；过渡叠放离场（下）+入场（上）两层，共享同一进度。纯函数，供单测。
internal fun recommendationStagePlacements(
    stage: RecommendationStage,
): List<RecommendationStagePlacement> = when (stage) {
    is RecommendationStage.Rest -> listOf(
        RecommendationStagePlacement(
            index = stage.index,
            role = RecommendationStageRole.Current,
            direction = 0,
            progress = 0f,
        ),
    )
    is RecommendationStage.Transition -> {
        val progress = stage.progress.coerceIn(0f, 1f)
        // fromIndex==toIndex 仅当 itemCount<=1，而此时舞台恒为 Rest，故过渡态两页索引必不同；仍保护以防同 key
        // 双层导致 Compose 重复键崩溃（最小必要兜底，非产品限制）。
        if (stage.fromIndex == stage.toIndex) {
            listOf(
                RecommendationStagePlacement(stage.toIndex, RecommendationStageRole.Current, 0, 0f),
            )
        } else {
            listOf(
                RecommendationStagePlacement(stage.fromIndex, RecommendationStageRole.Outgoing, stage.direction, progress),
                RecommendationStagePlacement(stage.toIndex, RecommendationStageRole.Incoming, stage.direction, progress),
            )
        }
    }
}

// 视觉主导页索引（取色时机，ADR-0031 §4.3）：过渡过半即认定目标页主导，与拖动提交判据 0.5 一致。
internal fun recommendationDominantIndex(stage: RecommendationStage): Int = when (stage) {
    is RecommendationStage.Rest -> stage.index
    is RecommendationStage.Transition ->
        if (stage.progress >= RecommendationDragCommitFraction) stage.toIndex else stage.fromIndex
}

// 背景图视差位移进度（smoothstep：慢起慢收）。§五「图片慢」。恒 ≤ recommendationRevealFraction（见单测不变量）。
internal fun recommendationImageShiftFraction(progress: Float): Float {
    val p = progress.coerceIn(0f, 1f)
    return p * p * (3f - 2f * p)
}

// 揭示遮罩推进进度：reveal(p)=1-(1-p)^k，k>1 使遮罩恒领先图片位移。§五「遮罩快」。
internal fun recommendationRevealFraction(progress: Float): Float {
    val p = progress.coerceIn(0f, 1f)
    return 1f - (1f - p).pow(RecommendationRevealExponent)
}

// 左下内容第 i 层入场进度：在总进度上施加错峰延迟 delay 后重标定，再套用揭示曲线（跟随揭示边界，§六）。
internal fun recommendationContentRevealFraction(progress: Float, delayFraction: Float): Float {
    val p = progress.coerceIn(0f, 1f)
    val delay = delayFraction.coerceIn(0f, 0.99f)
    if (p <= delay) return 0f
    val rescaled = (p - delay) / (1f - delay)
    return recommendationRevealFraction(rescaled)
}

// 背景图水平视差位移（像素，有符号）：入场页从来向侧收敛到 0，离场页朝反向缓慢漂移；单侧位移使露边恒被裁剪或覆盖。
internal fun recommendationImageTranslationPx(
    role: RecommendationStageRole,
    direction: Int,
    progress: Float,
    pageWidthPx: Float,
): Float {
    if (pageWidthPx <= 0f) return 0f
    val parallax = RecommendationImageParallaxFraction * pageWidthPx
    val shift = recommendationImageShiftFraction(progress)
    return when (role) {
        RecommendationStageRole.Current -> 0f
        RecommendationStageRole.Outgoing -> -direction * parallax * shift
        RecommendationStageRole.Incoming -> direction * parallax * (1f - shift)
    }
}

// 入场页背景揭示裁剪边界：direction>=0（去下页）从右向左揭示 [1-reveal,1]；否则从左向右揭示 [0,reveal]。
internal fun recommendationIncomingRevealBounds(
    direction: Int,
    progress: Float,
): RecommendationRevealBounds {
    val reveal = recommendationRevealFraction(progress).coerceIn(0f, 1f)
    return if (direction >= 0) {
        RecommendationRevealBounds(leftFraction = 1f - reveal, rightFraction = 1f)
    } else {
        RecommendationRevealBounds(leftFraction = 0f, rightFraction = reveal)
    }
}

// 左下内容第 i 层水平位移（像素）：入场跟随错峰揭示从来向侧滑入到 0；离场按 smoothstep 朝反向滑出。
internal fun recommendationContentTranslationPx(
    role: RecommendationStageRole,
    direction: Int,
    progress: Float,
    layerIndex: Int,
    travelPx: Float,
): Float = when (role) {
    RecommendationStageRole.Current -> 0f
    RecommendationStageRole.Incoming -> {
        val delay = RecommendationContentStaggerDelays.getOrElse(layerIndex) {
            RecommendationContentStaggerDelays.lastOrNull() ?: 0f
        }
        val enter = recommendationContentRevealFraction(progress, delay)
        direction * travelPx * (1f - enter)
    }
    RecommendationStageRole.Outgoing -> -direction * travelPx * recommendationImageShiftFraction(progress)
}

// 左下内容第 i 层不透明度：入场随错峰揭示 0→1，离场随 smoothstep 1→0，交叉淡入淡出避免重影（§六）。
internal fun recommendationContentAlpha(
    role: RecommendationStageRole,
    progress: Float,
    layerIndex: Int,
): Float = when (role) {
    RecommendationStageRole.Current -> 1f
    RecommendationStageRole.Incoming -> {
        val delay = RecommendationContentStaggerDelays.getOrElse(layerIndex) {
            RecommendationContentStaggerDelays.lastOrNull() ?: 0f
        }
        recommendationContentRevealFraction(progress, delay).coerceIn(0f, 1f)
    }
    RecommendationStageRole.Outgoing -> (1f - recommendationImageShiftFraction(progress)).coerceIn(0f, 1f)
}

// 松手吸附/回弹时长：按剩余行程等比缩放全程时长（松手越接近目标收尾越短，视觉连续）。非固定阈值。
internal fun recommendationSettleDurationMillis(
    magnitude: Float,
    complete: Boolean,
    fullDurationMillis: Int,
): Int {
    val remaining = (if (complete) 1f - magnitude else magnitude).coerceIn(0f, 1f)
    // coerceAtLeast(1)：tween 时长须为正，remaining≈0 时退化为 1ms（≈即时），属退化输入保护而非产品限制。
    return (fullDurationMillis * remaining).roundToInt().coerceAtLeast(1)
}

// 信息行文案：评分 · 年份 · 剧集/电影 · 流派 · 分级。缺失字段不加入，joinToString 只在相邻存在项间插分隔符，
// 天然满足「缺字段不产生分隔符/双分隔符」（§六）。流派有多项时作为同一字段段内连接（不拆成多个 · 段）。
// 新增用户可见文案经 AppDisplayLanguage 分支（i18n）。
@Composable
internal fun recommendationMetaLine(media: MediaItem): String = formatRecommendationMetaLine(
    media = media,
    typeLabel = if (media.type != MediaType.Unknown) media.type.toMediaCardTypeLabel() else null,
    genreSeparator = appStringResource(AppStrings.common_list_separator),
)

internal fun formatRecommendationMetaLine(
    media: MediaItem,
    typeLabel: String?,
    genreSeparator: String,
): String {
    val parts = buildList {
        media.communityRating?.let { add("★ ${LocaleFormatters.formatRating(it)}") }
        media.productionYear?.let { add(it.toString()) }
        typeLabel?.takeIf { it.isNotEmpty() }?.let { add(it) }
        media.genres
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .takeIf { it.isNotEmpty() }
            ?.let { add(it.joinToString(genreSeparator)) }
        media.contentRating?.takeIf { it.isNotBlank() }?.let { add(it) }
    }
    return parts.joinToString("  ·  ")
}

/**
 * Logo 最大显示预算（横条/竖条/方形共用上限，非强制铺满）。
 * 实际绘制用 sizeIn(max) + Fit：竖条贴 maxHeight、横条贴 maxWidth、方形贴较短边；
 * maxWidth 刻意小于旧宽预算，避免横条在宽槽内被 Fit 撑得过大。
 */
internal data class RecommendationLogoBounds(
    val maxWidth: Dp,
    val maxHeight: Dp,
)

internal fun recommendationLogoBounds(heroWidth: Dp, heroHeight: Dp): RecommendationLogoBounds =
    RecommendationLogoBounds(
        maxWidth = heroWidth * RecommendationLogoMaxWidthFraction,
        maxHeight = heroHeight * RecommendationLogoMaxHeightFraction,
    )

/**
 * 循环推荐页上从 [from] 到 [to] 的最短环向方向：`+1` 前进、`-1` 后退。
 * 等距时取前进（与按钮「下一页」一致）。
 */
internal fun recommendationShortestPageDirection(from: Int, to: Int, count: Int): Int {
    if (count <= 1 || from == to) return 1
    val forward = (to - from).floorMod(count)
    val backward = (from - to).floorMod(count)
    return if (forward <= backward) 1 else -1
}

internal fun recommendationVisibleResourcesReady(
    primaryTerminal: Boolean,
    logoTerminal: Boolean,
): Boolean = primaryTerminal && logoTerminal

internal fun Int.floorMod(modulus: Int): Int = ((this % modulus) + modulus) % modulus


// ── 顶停推荐区高度：推荐 + 分类版式预留 ≈ 视口；短窗触底后下方 rail 移出 ──────────────

/**
 * 顶停时推荐区下方为「媒体库分类」预留的版式高度估算。
 *
 * **不** `onGloballyPositioned` 测量 CategoryRail，也**不**把推荐高度绑定到该行实际 measure：
 * 仅用与当前分类 item 结构对齐的 token 量级，使常规窗口下分类行刚好落在视口下沿附近。
 * 分类行仍按自身内容自然高度布局；预留只影响推荐区目标高度。
 *
 * 组成量级（与 LibraryContent 分类 item 对齐，非强制布局约束）：
 * LazyColumn item 间距 + 标题区外/内边距 + titleLarge 单行 + Spacer + 分类卡（图 100 + 名 + highlight）。
 */
internal val LibraryCategoryViewportReserve: Dp =
    spacingS + // LazyColumn spacedBy(recommendation → category)
        8.dp + // SectionHeader 外层 top padding（LibraryContent）
        spacingM + // SectionHeader 内部 top
        28.dp + // titleLarge 单行约高
        spacingXS + // SectionHeader 内部 bottom
        spacingS + // 标题与 rail 间距
        cardHighlightPadding * 2 + // YanamixHighlightableCard contentPadding
        100.dp + // 分类卡图片高
        spacingS + // 库名 top padding
        20.dp // titleSmall 单行约高

// ── 短窗触底：大窗 fill；到达最小窗前明显触底；最小高度时必触底 ──────────────

/**
 * 桌面最小窗口高度，与 `app/desktop` `DesktopMinimumWindowDpSize.height`（480.dp）对齐。
 * **产品要求：到达该最小高度时推荐区必须已触底**（推荐粘住下限，分类/下方 rail 可被顶出）。
 */
internal val LibraryDesktopMinWindowHeight: Dp = 480.dp

/**
 * 桌面标题栏控件高度，与 `YanamixDesktopWindowControlHeight` /
 * `DesktopWindowChromeContentTopPadding`（32.dp）对齐。
 */
internal val LibraryDesktopChromeTopPadding: Dp = 32.dp

/**
 * 桌面最小窗下媒体库内容区高度估计 = 最小窗高 − chrome 顶垫。
 * 内容区可能等于或略小于窗高；触底判定对两者都要求在最小态必触底。
 */
internal val LibraryDesktopMinContentHeightEstimate: Dp =
    LibraryDesktopMinWindowHeight - LibraryDesktopChromeTopPadding

/**
 * 触底提前量（相对桌面最小窗高）。越大则缩窗时越早进入触底区。
 *
 * 取 **≥ [LibraryCategoryViewportReserve]**：最小窗时
 * `viewport − absoluteMin = reserve − headroom ≤ 0`，分类预留带在缩到最小前被**逐渐**顶完，
 * 不会只剩半截 SectionHeader 标题挂在底部。
 * 仍靠粘住 absoluteMin + 缩窗实现，**禁止**把推荐一次性改成铺满视口。
 *
 * 触底起始视口 ≈ minWindow + headroom（约 480+216=696.dp）。
 */
internal val LibraryRecommendationFloorHeadroom: Dp = LibraryCategoryViewportReserve

/**
 * 推荐区触底粘住高度（固定下限，**不**随视口同比缩小）。
 *
 * 公式：`minWindow − categoryReserve + headroom`
 * - 大窗：`fill = viewport − reserve ≥ absoluteMin` → 用 fill（推荐+分类占满 Y）
 * - 触底区：`fill < absoluteMin` → 推荐**粘住**本值；继续缩窗时视口变矮、粘住高度不变，
 *   分类与下方 rail **逐渐**从底部移出
 * - 最小窗：必触底；在 headroom ≥ reserve 时底部预留带被逐渐顶尽
 *
 * **禁止**用「推荐高度 = 视口」藏标题残片（会满屏跳变，违背逐渐触底）。
 */
internal val LibraryRecommendationAbsoluteMinHeight: Dp =
    (LibraryDesktopMinWindowHeight - LibraryCategoryViewportReserve + LibraryRecommendationFloorHeadroom)
        .coerceAtLeast(200.dp)

/**
 * 触底起始视口高度（内容区）。`viewport &lt; 此值` 时 [libraryRecommendationFloorActive] 为 true。
 * = absoluteMin + categoryReserve = minWindow + headroom。
 */
internal val LibraryRecommendationFloorStartViewport: Dp =
    LibraryRecommendationAbsoluteMinHeight + LibraryCategoryViewportReserve

/**
 * 媒体库顶停时推荐区目标高度。
 *
 * - **大窗**（未触底）：`viewport − categoryReserve`，推荐+分类版式占满 Y。
 * - **触底区**（`fill &lt; absoluteMin`，含最小窗）：推荐粘住 [LibraryRecommendationAbsoluteMinHeight]
 *   （再 `coerceAtMost(viewport)`）；缩窗过程中下方内容逐渐移出可视区。
 * - 不在触底时把推荐设为铺满视口。
 */
internal fun libraryTopPinnedRecommendationHeight(
    viewportHeight: Dp,
    categoryReserve: Dp,
    absoluteMin: Dp = LibraryRecommendationAbsoluteMinHeight,
): Dp {
    if (viewportHeight <= 0.dp) return absoluteMin
    val fillToCategory = (viewportHeight - categoryReserve).coerceAtLeast(0.dp)
    // 逐渐触底：fill 不足时粘住 absoluteMin；视口继续变矮时由 coerceAtMost 跟着封顶，
    // 下方 rail 随窗口缩小逐渐移出（禁止改为 return viewportHeight 的满屏跳变）。
    return maxOf(fillToCategory, absoluteMin).coerceAtMost(viewportHeight)
}

/**
 * 短窗触底是否生效。供单测；UI 不直接分支。
 * 桌面最小窗 / 最小内容区估计下必须为 true。
 */
internal fun libraryRecommendationFloorActive(
    viewportHeight: Dp,
    categoryReserve: Dp,
    absoluteMin: Dp = LibraryRecommendationAbsoluteMinHeight,
): Boolean =
    viewportHeight > 0.dp &&
        (viewportHeight - categoryReserve) < absoluteMin

/**
 * 推荐 hero 已被列表滚过的像素（内容层位移，≥0）。
 * [visibleItems] 为 `(key, offset)`；offset 为 Lazy 项相对视口顶的偏移（滚出上方为负）。
 */
internal fun recommendationHeroScrollPx(
    visibleItems: List<Pair<Any?, Int>>,
    firstVisibleItemIndex: Int,
    recommendationKey: String,
    pagerHeightPx: Int,
): Float {
    val item = visibleItems.firstOrNull { it.first == recommendationKey }
    return when {
        item != null -> (-item.second).coerceAtLeast(0).toFloat()
        firstVisibleItemIndex > 0 -> pagerHeightPx.toFloat().coerceAtLeast(0f)
        else -> 0f
    }
}

/**
 * 背景层相对 hero 容器的纵向 translationY。
 * 内容层随列表上移 [heroScrollPx]；背景再加本位移 → 净速度 = factor（默认 50%）。
 */
internal fun recommendationBackgroundParallaxTranslationY(
    heroScrollPx: Float,
    factor: Float = RecommendationVerticalParallaxFactor,
): Float = heroScrollPx.coerceAtLeast(0f) * factor

/**
 * 推荐页 / 整页毛玻璃背景共用图源选择：Backdrop > Thumbnail > Primary。
 * 与 [RecommendationPageBackground] 一致，保证整页背景与当前推荐页同图。
 */
internal fun recommendationPageBackdropUrl(media: MediaItem): String? =
    media.images.firstOrNull { it.kind == MediaImageKind.Backdrop }?.fullSizeUrl
        ?: media.images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.fullSizeUrl
        ?: media.images.firstOrNull { it.kind == MediaImageKind.Primary }?.fullSizeUrl

