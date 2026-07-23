package me.paxton.yanamix.feature.library

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.Image
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.theme.CoverColorExtractor

/**
 * 媒体库路由。ADR-0031 §4.3 P-T8：当 [dynamicThemeEnabled]（由 `libraryDynamicThemeEnabled` 驱动）开启时，
 * 从 `RecommendationPager` 当前页 primary backdrop（Backdrop>Thumbnail>Primary，非 logo）提取主导色作为
 * 场景种子色，经 [onSceneSeedChange] 回传 app-shell；app-shell 在导航壳层级（侧边栏 / 底部栏 / 抽屉 + 内容区
 * 整棵子树）用 [me.paxton.yanamix.ui.foundation.theme.YanamixTheme] 包裹 `YanamixNavigationScaffold` 统一
 * 解析派生 ColorScheme 并做整张色板缓动过渡（`SceneThemeTransitionMillis`）——本页所有组件与此时侧边栏都
 * 跟随动态主题色，调色板完全不在此时生效。
 *
 * 自 ADR-0031 v1.6 起主题解析+包裹从 Route 子树上提到 app-shell 导航壳（中变更）：Route 不再自包
 * `YanamixTheme`，改为经 [onSceneSeedChange] 上报 [Color?] seed（null=未启用 / 取色未成功），由 app-shell 与
 * 详情页共用同一套场景 seed → ColorScheme 解析 + 缓动逻辑，导航壳随之同步换色。Route 不再需要
 * themeMode/systemInDark/amoled/globalSeed——全局回退由 app-shell 统一处理。
 *
 * 翻页时序（ADR §4.3 v1.10）：取色跟随「视觉主导页」——图片滑过推荐区一半即换色（含手动拖动），由
 * `RecommendationPager` 依 `dragOffsetPx` / `pageWidthPx` 实时判定主导页并回调；取色成功更新 `coverSeed`，
 * 逐页换色经 app-shell `SceneThemeTransitionMillis` 缓动过渡。
 *
 * 场景色生命周期（ADR-0031 v1.7）：翻页切到新页时 `coverSeed` 更新为新页取色；新页图片尚未加载完成时
 * `coverSeed` 暂为上一页值，上报后 app-shell 保留该值作底色，待新页图片出现、取色成功后再过渡到新色。
 * 这是用户显式要求（「进行主题色切换时需要有过渡而非闪切」「两个动态主题页之间在图片出现后过渡切换」）。
 *
 * - 单页取色失败保留上次成功种子、不回退全局（ADR §4.3）：失败时不更新 `coverSeed`，保持上次成功值或 null。
 * - 首次进入 `coverSeed` 初始 null → 上报 null；app-shell 此时若仍无上一场景色则用全局种子派生方案，
 *   导航壳与全局一致、无缝；首图取色成功后切到封面色并缓动过渡。
 * - [dynamicThemeEnabled] 关闭时不发起取色、上报 null；app-shell 此时已离开场景上下文，清空 seed、
 *   导航壳缓动回全局主题。
 *
 * 上报用 [LaunchedEffect] 订阅 (coverSeed, dynamicThemeEnabled) + seed（[Color] 值类型，结构相等）：
 * 避免 SideEffect 依赖外层 recompose 的悬置（见下方内联注释 v1.9 根因），且避免上报已解析的 ColorScheme
 * 实例——`resolveColorScheme` 每次重组返回新实例会导致 app-shell 无限重组。
 *
 * @param dynamicThemeEnabled 是否启用媒体库推荐图动态主题（= `libraryDynamicThemeEnabled`，默认 false）。
 * @param onSceneSeedChange 场景种子色回传：seed 非空=取色成功用当前页主色；null=加载中 / 取色失败
 *   （app-shell 保留上一成功种子，不清空；清空时机由 app-shell 离开场景上下文时统一控制）。
 */
@Composable
fun LibraryRoute(
    holder: LibraryStateHolder,
    server: ServerProfile,
    topStartInset: Dp = 0.dp,
    topAnchor: Dp = 0.dp,
    onMediaClick: (MediaRef) -> Unit,
    onWatchHistoryClick: (MediaRef, MediaRef?) -> Unit,
    onLibraryClick: (LibrarySummary) -> Unit,
    dynamicThemeEnabled: Boolean,
    /** 整页毛玻璃背景（外观设置）；false 时媒体库用纯色底。默认 true 与已落地体验一致。 */
    frostedPageBackgroundEnabled: Boolean = true,
    onSceneSeedChange: (Color?) -> Unit,
    /**
     * 整页毛玻璃背景图源回传：开启毛玻璃时上报当前主导页背景图 URL，由 app-shell 在导航壳层级铺满整窗
     * （含侧边栏区域）；关闭时上报 null。与 [onSceneSeedChange] 同思路（导航壳上提，ADR-0031 v1.6）。
     */
    onPageBackdropChange: (String?) -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val state by holder.state.collectAsState()
    val categories by holder.categories.collectAsState()
    val scope = rememberCoroutineScope()

    // 封面取色种子：保留上次成功值，单页取色失败不回退全局（ADR-0031 §4.3）。
    var coverSeed by remember { mutableStateOf<Color?>(null) }

    // 当前推荐页索引：由 RecommendationPager 上报，路由侧仅记录；取色由子树回调 onCurrentPagePrimaryLoaded
    // 触发，子树内按「视觉主导页」（图片滑过推荐区一半即换色，含手动拖动）门控，见 ADR-0031 §4.3 v1.10。
    var currentIndex by remember { mutableIntStateOf(0) }

    val onCurrentPagePrimaryLoaded: (Image) -> Unit = { image ->
        scope.launch {
            val color = CoverColorExtractor.extract(image)
            if (color != null) coverSeed = color
            // 取色失败：不更新 coverSeed，保留上次成功种子或 null（null 时 app-shell 回退全局主题）。
        }
    }

    // 场景种子回传 app-shell（ADR-0031 v1.7 生命周期）：开启时上报当前 coverSeed（加载中 / 取色失败为 null），
    // 关闭时上报 null。app-shell 仅在收到非空 seed 时更新；为 null 时保留上一成功种子作底色（不清空），
    // 仅当 app-shell 判定离开场景动态上下文时才清空 seed、缓动回全局调色板。
    //
    // 用 LaunchedEffect(coverSeed, dynamicThemeEnabled) 精确按种子/开关变化驱动上报，而非 SideEffect。
    // 根因（v1.9 修复）：coverSeed 在 onCurrentPagePrimaryLoaded 的 scope.launch{} 协程里被裸写——
    // 这是对 MutableState 在 Compose recompose phase 之外的写，仅标记失效、需等下次 LibraryRoute 重组才同步。
    // SideEffect 依赖外层 LibraryRoute recompose 才执行：首屏 state 从 Loading→Content 高频重组时 SideEffect
    // 被反复捎带执行、首张取色被顺带上报（故首张生效）；翻页后界面稳定、state 不再变、LibraryRoute 不再重组，
    // SideEffect 不再执行，翻页取色成功后 coverSeed 的新值悬置、上报不到 app-shell，sceneSeed 停在首张色
    // → 翻页不换色。LaunchedEffect(key) 在 key 变化时确定性重启并执行，直接订阅 coverSeed，不依赖外层
    // 是否重组——翻页取色成功后 coverSeed 变化 → 本 effect 重启 → 确定性上报新色 → app-shell sceneSeed
    // 更新 → 换色。上报用 Color 值类型结构相等，不会因 resolveColorScheme 每次返回新实例触发重组循环。
    LaunchedEffect(coverSeed, dynamicThemeEnabled) {
        onSceneSeedChange(if (dynamicThemeEnabled) coverSeed else null)
    }

    LibraryScreen(
        state = state,
        server = server,
        categories = categories,
        topStartInset = topStartInset,
        topAnchor = topAnchor,
        onRetry = { holder.retry() },
        onRefresh = { holder.forceRefresh() },
        onMediaClick = onMediaClick,
        onWatchHistoryClick = onWatchHistoryClick,
        onLibraryClick = onLibraryClick,
        onCategoryVisibleChange = { libraryId, visible -> holder.setCategoryVisible(libraryId, visible) },
        onCategoryReorder = { holder.reorderCategories(it) },
        onCategorySheetOpen = { holder.onCategorySheetOpen() },
        onCategorySheetDismiss = { holder.onCategorySheetDismiss() },
        contentPadding = contentPadding,
        frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
        onPageBackdropChange = onPageBackdropChange,
        onCurrentIndexChanged = { currentIndex = it },
        onCurrentPagePrimaryLoaded = if (dynamicThemeEnabled) onCurrentPagePrimaryLoaded else null,
    )
}
