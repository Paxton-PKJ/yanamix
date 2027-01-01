package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

/**
 * WCAG 2.1 AA 正文最小对比度。
 *
 * 这是客观外部标准（W3C WCAG 2.1 SC 1.4.3 normal text），不是本项目自定的阈值；它只决定
 * [readableColorOnBackground] 是否**启动**变色，不截断内容、不改变任何正常成功路径。
 */
const val MinReadableContrastRatio: Float = 4.5f

/**
 * WCAG 2.2 AA 非文本与 UI 组件最小对比度（SC 1.4.11）。
 */
const val MinNonTextContrastRatio: Float = 3.0f

/**
 * 前景色明暗切换的过渡时长。与详情页顶部返回 / 刷新按钮 tint 共用本常量
 * （`PageBackTopBar` 的 `buttonTint`），使同一页上文本与按钮的变色节奏完全一致——
 * 用户反馈纯阶跃变色「过于生硬」，而按钮那套 300ms 缓动观感可接受（ADR-0050 v1.3）。
 */
const val PageForegroundTransitionMillis: Int = 300

/** 主题明暗分界：仅用于「当前主题偏好白字还是黑字」这一起点，与项目既有约定同口径。 */
private const val DarkBackgroundLuminanceThreshold: Float = 0.5f

/**
 * WCAG 2.1 对比度：`(Lmax + 0.05) / (Lmin + 0.05)`，L 取 [Color.luminance]（Compose 已做 sRGB 线性化，
 * 即 WCAG 相对亮度）。两色都必须是**不透明**色——半透明色请先 [Color.compositeOver] 到背景上再传入，
 * 否则 [Color.luminance] 会忽略 alpha 得出偏离实际观感的值。
 */
fun contrastRatio(a: Color, b: Color): Float {
    val la = a.luminance()
    val lb = b.luminance()
    return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
}

/**
 * 按与 [background] 的区分度决定 [preferred] 是否需要变色（ADR-0050 决策 3）。
 *
 * - [preferred] 对比度已达 [MinReadableContrastRatio]：**原样返回，不变色**。
 * - 未达标：换成纯白 / 纯黑中对比度更高者，并保留 [preferred] 的 alpha（半透明次要文本反色后仍是
 *   同一强调层级）。
 *
 * 替换**永不劣化**：纯黑（L=0）与纯白（L=1）是相对亮度的两个端点，任何 [preferred]（含半透明合成后）
 * 的亮度都落在两者之间，而对比度关于「与背景的亮度距离」单调，故 `max(白, 黑) >= preferred` 恒成立。
 * 因此不需要「仅当更优才替换」之类的守卫——那种守卫是不可达分支。
 *
 * 半透明 [preferred] 先 [Color.compositeOver] 到背景上再参与判定，使 8% alpha 的字不会因裸色值
 * 看起来很深就被判为可读。
 */
fun readableColorOnBackground(preferred: Color, background: Color): Color {
    val currentRatio = contrastRatio(preferred.compositeOver(background), background)
    if (currentRatio >= MinReadableContrastRatio) return preferred

    val alpha = preferred.alpha
    val white = Color.White.copy(alpha = alpha)
    val black = Color.Black.copy(alpha = alpha)
    val whiteRatio = contrastRatio(white.compositeOver(background), background)
    val blackRatio = contrastRatio(black.compositeOver(background), background)
    return if (whiteRatio >= blackRatio) white else black
}

/**
 * 非文本/图标/描边版本的对比度校正（WCAG 2.2 SC 1.4.11，门槛 3.0:1）。
 */
fun readableNonTextColorOnBackground(preferred: Color, background: Color): Color {
    val currentRatio = contrastRatio(preferred.compositeOver(background), background)
    if (currentRatio >= MinNonTextContrastRatio) return preferred

    val alpha = preferred.alpha
    val white = Color.White.copy(alpha = alpha)
    val black = Color.Black.copy(alpha = alpha)
    val whiteRatio = contrastRatio(white.compositeOver(background), background)
    val blackRatio = contrastRatio(black.compositeOver(background), background)
    return if (whiteRatio >= blackRatio) white else black
}

/**
 * 内容区实际背景色：按 `YanamixNavigationScaffold` 真实绘制顺序自下而上逐层 [Color.compositeOver]，
 * 不做额外近似（ADR-0050 决策 1）。
 *
 * 1. 背景层（不透明 [themeBackground] 底 + 铺满整窗的模糊图），整层 alpha = [frostedAlpha]。
 * 2. Scaffold containerColor = `themeBackground @ (1 - frostedAlpha)`。
 * 3. 内容区底色 = `themeBackground @ (1 - (1 - contentScrimAlpha) * frostedAlpha)`。
 *
 * [frostedAlpha] = 0 时三层退化为不透明 [themeBackground]。
 */
fun frostedContentBackground(
    backdropColor: Color,
    themeBackground: Color,
    frostedAlpha: Float,
    contentScrimAlpha: Float,
): Color {
    val afterBackdrop = backdropColor.copy(alpha = frostedAlpha).compositeOver(themeBackground)
    val afterContainer = themeBackground.copy(alpha = 1f - frostedAlpha).compositeOver(afterBackdrop)
    val panel = themeBackground.copy(alpha = 1f - (1f - contentScrimAlpha) * frostedAlpha)
    return panel.compositeOver(afterContainer)
}

/**
 * 内容区浮层（`Modifier.navigationOverlaySurface`，如媒体库左上角服务器胶囊）之上的实际背景色：
 * 在 [frostedContentBackground] 之上再叠该 modifier 的两层——`baseColor @ (1 - frostedAlpha)` 与
 * `themeBackground @ (sidebarScrimAlpha * frostedAlpha)`。
 */
fun frostedOverlayBackground(
    contentBackground: Color,
    baseColor: Color,
    themeBackground: Color,
    frostedAlpha: Float,
    sidebarScrimAlpha: Float,
): Color {
    val afterBase = baseColor.copy(alpha = 1f - frostedAlpha).compositeOver(contentBackground)
    return themeBackground.copy(alpha = sidebarScrimAlpha * frostedAlpha).compositeOver(afterBase)
}

/**
 * 毛玻璃页面背景的合成上下文：让页面文本能按**真正落在它下方的那层背景**判定可读性，而不是按主题
 * `background`（ADR-0050）。
 *
 * 毛玻璃开启时媒体库 / 详情页不自绘页面底色，内容区背景由导航壳分层合成（模糊背景图 + 用户可调遮罩），
 * 与主题 `background` 可以是相反极性——这正是「亮色模式出现黑背景 / 暗色模式出现亮背景导致文本不可见」
 * 的根因。本上下文由 `YanamixNavigationScaffold` 提供，页面经 [readableOnPageBackground] /
 * [readableOnOverlayBackground] / [isNeutralPageForegroundLight] 消费。
 *
 * **两个动画量以 [State] 而非裸值持有**（[backdropColor]、[frostedAlpha]）。它们在换背景图（480ms）与
 * 进出毛玻璃（220ms）期间逐帧变化；若作为裸值放进本对象，本对象每帧不等 → 所有读 CompositionLocal
 * 的文本节点每帧重组。而三个消费入口的输出都是**阶跃量**（黑↔白、深↔浅），故一律经 `derivedStateOf`
 * 求值——逐帧只重算不通知，只有判定真正翻转的那一帧才让对应文本重组。这与 ADR-0033 v1.6 / ADR-0031
 * v1.12 归档的「逐帧 CompositionLocal 更新乘以 live 页面树」性能结论一致。
 *
 * @param active 毛玻璃是否真正在影响页面背景（已采到背景图且 `frostedAlpha > 0`）。
 *   `false` 时三个消费入口一律退化为主题行为，「仅在开启毛玻璃背景时生效」由此保证。
 *   本字段是 Boolean 而非 Float，故只在边界翻转、不逐帧变化。
 * @param backdropColor 模糊背景图平均色（导航壳侧已缓动）。
 * @param frostedAlpha 导航壳既有的整片毛玻璃可视区缓动不透明度（0=完全非毛玻璃，1=完全毛玻璃）。
 * @param contentScrimAlpha 用户可调的内容区遮罩不透明度。
 * @param sidebarScrimAlpha 用户可调的侧边栏 / 内容区浮层遮罩不透明度。
 * @param themeBackground 当前主题的 `colorScheme.background`（合成基底与回退值）。
 */
@Immutable
data class FrostedPageBackground(
    val active: Boolean,
    val backdropColor: State<Color>,
    val frostedAlpha: State<Float>,
    val contentScrimAlpha: Float,
    val sidebarScrimAlpha: Float,
    val themeBackground: Color,
) {
    /** 读动画 [State]，只应在 `derivedStateOf` 内调用（见类文档）。 */
    fun contentBackground(): Color = frostedContentBackground(
        backdropColor = backdropColor.value,
        themeBackground = themeBackground,
        frostedAlpha = frostedAlpha.value,
        contentScrimAlpha = contentScrimAlpha,
    )

    /** 读动画 [State]，只应在 `derivedStateOf` 内调用（见类文档）。 */
    fun overlayBackground(baseColor: Color): Color = frostedOverlayBackground(
        contentBackground = contentBackground(),
        baseColor = baseColor,
        themeBackground = themeBackground,
        frostedAlpha = frostedAlpha.value,
        sidebarScrimAlpha = sidebarScrimAlpha,
    )
}

/**
 * 非毛玻璃默认值：任何未被导航壳包裹的子树（弹窗、独立窗口、preview）都退化为主题行为。
 * 用 [compositionLocalOf]（动态）而非 `staticCompositionLocalOf`：静态版本一旦换值会重组整棵子树，
 * 而本值随导航壳重组不断新建，静态语义会把整页拖进逐帧重组。
 */
val LocalFrostedPageBackground = compositionLocalOf {
    FrostedPageBackground(
        active = false,
        backdropColor = mutableStateOf(Color.Unspecified),
        frostedAlpha = mutableStateOf(0f),
        contentScrimAlpha = 1f,
        sidebarScrimAlpha = 0f,
        themeBackground = Color.Unspecified,
    )
}

/**
 * 把 [preferred] 调整为在当前页面实际背景上可读的颜色（ADR-0050）。
 *
 * 毛玻璃未生效时**原样返回**；生效且区分度足够时也原样返回；只有区分度不足且反极性确实更优才变色。
 * 变色是阶跃的（黑↔白不插值）——缓动已经做在背景色一侧（导航壳的 `animateColorAsState`），
 * 若文本色也插值就会在过渡中途穿过中灰，而那一刻背景恰好也在中灰、对比度最低。
 */
@Composable
fun readableOnPageBackground(preferred: Color): Color {
    val frosted = LocalFrostedPageBackground.current
    if (!frosted.active) return preferred
    val readable by remember(frosted, preferred) {
        derivedStateOf { readableColorOnBackground(preferred, frosted.contentBackground()) }
    }
    return animateForegroundCorrection(preferred = preferred, corrected = readable)
}

/** [readableOnPageBackground] 的内容区浮层版本（`Modifier.navigationOverlaySurface` 之上的文本）。 */
@Composable
fun readableOnOverlayBackground(
    preferred: Color,
    baseColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
): Color {
    val frosted = LocalFrostedPageBackground.current
    if (!frosted.active) return preferred
    val readable by remember(frosted, preferred, baseColor) {
        derivedStateOf { readableColorOnBackground(preferred, frosted.overlayBackground(baseColor)) }
    }
    return animateForegroundCorrection(preferred = preferred, corrected = readable)
}

/** 非文本/边框版本的页面背景对比度校正（SC 1.4.11 >= 3.0:1）。 */
@Composable
fun readableNonTextOnPageBackground(preferred: Color): Color {
    val frosted = LocalFrostedPageBackground.current
    if (!frosted.active) return preferred
    val readable by remember(frosted, preferred) {
        derivedStateOf { readableNonTextColorOnBackground(preferred, frosted.contentBackground()) }
    }
    return animateForegroundCorrection(preferred = preferred, corrected = readable)
}

/**
 * 只对「对比度校正引入的差量」做缓动，**不**对 [preferred] 自身做缓动。
 *
 * [preferred] 通常是 `MaterialTheme.colorScheme.onSurface` 之类的主题色，会随场景动态主题的 480ms
 * 全色板动画逐帧变化；若在其外整体套一层 300ms 跟随动画，文本色就会明显滞后于同页其它元素。
 * 而校正本身是阶跃量（黑↔白），正是需要缓动的部分。故用一个 0→1 进度在两端之间插值：
 * 稳态返回精确端点（`progress` 为 0 时就是 [preferred] 本身，主题动画照常直通），
 * 只有判定翻转的那 [PageForegroundTransitionMillis] 内才走插值。
 */
@Composable
private fun animateForegroundCorrection(preferred: Color, corrected: Color): Color {
    val progress by animateFloatAsState(
        targetValue = if (corrected == preferred) 0f else 1f,
        animationSpec = tween(
            durationMillis = PageForegroundTransitionMillis,
            easing = FastOutSlowInEasing,
        ),
        label = "pageForegroundCorrection",
    )
    return when (progress) {
        0f -> preferred
        1f -> corrected
        else -> lerp(preferred, corrected, progress)
    }
}

/**
 * [readableColorOnBackground] 的「中性黑白前景」二值版：返回 `true` 表示应取白色前景、`false` 取黑色。
 *
 * 页面上大量元素只能表达明 / 暗二值而非任意颜色——纯黑白文本、明 / 暗两版 logo 素材、
 * 顶部悬浮按钮的 `useLightButtons` 协议、指示器圆点、文本阴影 halo（取前景的反色）。
 * 它们必须与同一背景上的页面文本得出**同一个**结论，否则会出现「按钮白、标题黑」这类同背景异色。
 *
 * 因此本函数与 [readableColorOnBackground] **共用同一判据**（`themePrefersLight` 对应的黑或白若已达
 * [MinReadableContrastRatio] 就保持，否则取对比度更高的一端），并由
 * `FrostedPageBackgroundTest.neutralForegroundIsLightAgreesWithReadableColor` 锁定二者恒等。
 *
 * 不要再另立 `background.luminance() < 0.5f` 之类的第二套阈值：两套阈值在中间调必然给出不同答案
 * （例：亮色主题 + 默认 0.52 遮罩 + 纯黑背景图，合成亮度 ≈0.22，亮度阈值判「暗背景→用白」，
 * 而白字对比度仅 3.9、黑字 5.4，对比度判据正确地保持黑字）。
 */
fun neutralForegroundIsLight(themePrefersLight: Boolean, background: Color): Boolean {
    val preferred = if (themePrefersLight) Color.White else Color.Black
    if (contrastRatio(preferred, background) >= MinReadableContrastRatio) return themePrefersLight
    return contrastRatio(Color.White, background) >= contrastRatio(Color.Black, background)
}

/**
 * 当前页面背景上的「中性黑白前景」该取白还是黑（`true` = 白）。
 *
 * 这是 [readableOnPageBackground] 的二值版，供只能表达明 / 暗的调用点使用，两者结论恒等
 * （见 [neutralForegroundIsLight]）。毛玻璃未生效时退化为当前主题的明暗，即改动前行为。
 */
@Composable
fun isNeutralPageForegroundLight(): Boolean {
    val frosted = LocalFrostedPageBackground.current
    val themePrefersLight =
        MaterialTheme.colorScheme.background.luminance() < DarkBackgroundLuminanceThreshold
    if (!frosted.active) return themePrefersLight
    val isLight by remember(frosted, themePrefersLight) {
        derivedStateOf { neutralForegroundIsLight(themePrefersLight, frosted.contentBackground()) }
    }
    return isLight
}

/**
 * 中性黑白前景色：极性由 [isNeutralPageForegroundLight] 决定，切换时按
 * [PageForegroundTransitionMillis] 缓动（与详情页顶部按钮同节奏）。
 *
 * 供详情页分区标题 / logo 文本 / 元信息 / 简介、媒体库 hero 前景等「纯黑白中性前景」使用。
 * 两端都是常量（[Color.White] / [Color.Black]），不存在 [animateForegroundCorrection] 要规避的
 * 「主题色逐帧变化被跟随动画拖慢」问题，故直接对结果色缓动。
 */
@Composable
fun neutralPageForegroundColor(): Color =
    animatePageForegroundColor(if (isNeutralPageForegroundLight()) Color.White else Color.Black)

/**
 * 深 / 浅成对色在当前页面背景下的取值，切换时同 [neutralPageForegroundColor] 缓动。
 *
 * 用于不能反成黑白、但需要跟随同一明暗结论的成对色：错误提示红的浅 / 深变体、
 * 文本阴影 halo（取前景**反色**，故 [whenForegroundLight] 传的是深色 halo）。
 *
 * @param whenForegroundLight 前景判定为「用白」时取的颜色
 * @param whenForegroundDark 前景判定为「用黑」时取的颜色
 */
@Composable
fun pageForegroundPairColor(whenForegroundLight: Color, whenForegroundDark: Color): Color =
    animatePageForegroundColor(
        if (isNeutralPageForegroundLight()) whenForegroundLight else whenForegroundDark,
    )

/**
 * 压在 hero 大图 / 毛玻璃背景上的文本阴影：取**前景反色**的 halo，使文字在任意封面亮度下都有轮廓。
 *
 * halo 色经 [pageForegroundPairColor] 得出，因此与同页前景色共用同一明暗结论与同一缓动——
 * 二者若各判一次，中间调下会出现「白字配白 halo」这类互相抵消的组合。
 *
 * 媒体库推荐区信息行 / 简介行与详情页 hero 文本共用本实现，不各自复制一份参数
 * （offset / blurRadius 一旦分叉，两页观感就会漂移）。
 */
@Composable
fun pageOverlayTextShadow(): Shadow = Shadow(
    color = pageForegroundPairColor(
        whenForegroundLight = Color.Black.copy(alpha = 0.85f),
        whenForegroundDark = Color.White.copy(alpha = 0.9f),
    ),
    offset = Offset(0f, 1f),
    blurRadius = 6f,
)

/**
 * 共享 Hero 底边对比度遮罩（LibraryScreen / DetailsHero / PersonDetailsScreen 共用）：
 * 无论毛玻璃还是纯色模式，都在底部文本区域保持连续的高对比度遮罩，避免底部文字直接压在亮/暗封面细节上。
 */
@Composable
fun HeroEdgeScrim(
    gradientColor: Color,
    frostedPageBackgroundEnabled: Boolean,
    modifier: Modifier = Modifier,
    startFraction: Float = 0.35f,
) {
    val scrimColor = if (frostedPageBackgroundEnabled) {
        pageForegroundPairColor(
            whenForegroundLight = Color.Black,
            whenForegroundDark = Color.White,
        )
    } else {
        gradientColor
    }
    Box(
        modifier = modifier.drawWithCache {
            val brush = if (frostedPageBackgroundEnabled) {
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        startFraction to Color.Transparent,
                        0.62f to scrimColor.copy(alpha = 0.56f),
                        0.84f to scrimColor.copy(alpha = 0.78f),
                        1.0f to scrimColor.copy(alpha = 0.84f),
                    ),
                )
            } else {
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        startFraction to Color.Transparent,
                        0.68f to scrimColor.copy(alpha = 0.74f),
                        1.0f to scrimColor,
                    ),
                )
            }
            onDrawBehind { drawRect(brush) }
        },
    )
}

/** 前景色缓动：与详情页顶部按钮 tint 同一 spec（[PageForegroundTransitionMillis] + FastOutSlowIn）。 */
@Composable
private fun animatePageForegroundColor(target: Color): Color {
    val animated by animateColorAsState(
        targetValue = target,
        animationSpec = tween(
            durationMillis = PageForegroundTransitionMillis,
            easing = FastOutSlowInEasing,
        ),
        label = "pageForegroundColor",
    )
    return animated
}

/**
 * 毛玻璃是否正在影响当前页面背景（已采到背景图且未完全淡出）。
 *
 * 用于「本来就有更准判据、只在毛玻璃态才需要回退到页面背景」的调用点——例如详情页顶部悬浮按钮：
 * 它压在 hero 原图上时用 hero 顶部区域局部亮度（比整页平均更贴按钮位置），只有图未就绪、
 * hero 区透出毛玻璃合成背景时才需要 [isNeutralPageForegroundLight]。返回值是 Boolean，只在边界翻转、
 * 不逐帧变化。
 */
@Composable
fun isFrostedPageBackgroundActive(): Boolean = LocalFrostedPageBackground.current.active

/**
 * 背景图平均色的缓动：目标为 `sampled ?: themeBackground`，与 `NavigationFrostedBackdrop` 的
 * `Crossfade` 同拍（[SceneThemeTransitionMillis]）。
 *
 * 目标在无样本时取主题背景而非透明 / 黑，因为背景层在图淡入前显示的正是不透明 `themeBackground` 底；
 * 这样首次采样到达时的缓动起点与真实画面一致，也让「尚未采样」自然退化为改动前行为。
 * 返回 [State] 而非裸 [Color]，避免调用点每帧重组（见 [FrostedPageBackground] 类文档）。
 */
@Composable
fun rememberAnimatedBackdropColor(sampled: Color?, themeBackground: Color): State<Color> =
    animateColorAsState(
        targetValue = sampled ?: themeBackground,
        animationSpec = tween(durationMillis = SceneThemeTransitionMillis),
        label = "frostedBackdropAverageColor",
    )
