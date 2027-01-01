package me.paxton.yanamix.feature.details

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import coil3.Image
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.media.GenreRef
import me.paxton.yanamix.ui.foundation.theme.CoverColorExtractor
import me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry

/**
 * 详情页路由。ADR-0031 §4.2 P-T6：当 [dynamicThemeEnabled]（由 `detailDynamicThemeEnabled` 驱动）开启时，
 * 从 `DetailsHeroBackdrop` 封面图（Backdrop>Thumbnail>Primary）提取主导色作为场景种子，经
 * [onSceneSeedChange] 回传 app-shell；app-shell 在导航壳层级（侧边栏 / 底部栏 / 抽屉 + 内容区整棵子树）用
 * [me.paxton.yanamix.ui.foundation.theme.YanamixTheme] 包裹 `YanamixNavigationScaffold` 统一解析派生
 * ColorScheme 并做 300ms 缓动——本页所有组件与此时侧边栏都跟随动态主题色，调色板完全不在此时生效。
 *
 * 自 ADR-0031 v1.6 起主题解析+包裹从 Route 子树上提到 app-shell 导航壳（中变更）：Route 不再自包
 * `YanamixTheme`，改为经 [onSceneSeedChange] 上报 [Color?] seed，由 app-shell 与媒体库共用同一套场景 seed
 * → ColorScheme 解析 + 缓动逻辑，导航壳随之同步换色。Route 不再需要
 * themeMode/systemInDark/amoled/globalSeed——全局回退由 app-shell 统一处理。
 *
 * 场景色生命周期（ADR-0031 v1.7）：换媒体时（不同 Details 栈条目各自独立组合）`coverSeed` 随条目组合初始化为 null。加载期间上报 null
 * 时，app-shell **不清空**已持有的上一场景种子——导航壳保留上一场景色（如媒体库推荐图色）作加载态底色，
 * 待本页封面图加载、取色成功后上报新 seed，再经 300ms 缓动过渡到新封面色。这是用户显式要求
 * （「加载态不恢复应用主题色，两个动态主题页之间在图片出现后过渡切换」），非隐藏兜底。仅当离开场景动态
 * 上下文（非场景路由 / 当前场景页动态主题关）时 app-shell 才清空 seed、缓动回全局调色板。
 *
 * - 取色失败保留上次成功种子、不回退全局（ADR-0031 §4.3）：失败时不更新 `coverSeed`，保持上次成功值或 null。
 * - [dynamicThemeEnabled] 关闭时不发起取色（`onCoverImageLoaded` 传 null），上报 null；app-shell 此时已离开
 *   场景上下文（[dynamicThemeEnabled]=false），清空 seed、导航壳缓动回全局主题。
 *
 * 上报用 [LaunchedEffect] 订阅 (coverSeed, dynamicThemeEnabled) + seed（[Color] 值类型，结构相等）：
 * 避免 SideEffect 依赖外层 recompose 的悬置（见下方内联注释 v1.9 根因），且避免上报已解析的 ColorScheme
 * 实例——`resolveColorScheme` 每次重组返回新实例会导致 app-shell 无限重组。
 *
 * @param dynamicThemeEnabled 是否启用详情页封面动态主题（= `detailDynamicThemeEnabled`）。
 * @param onSceneSeedChange 场景种子色回传：seed 非空=取色成功用封面色；null=加载中 / 取色失败（app-shell
 *   保留上一成功种子，不清空；清空时机由 app-shell 离开场景上下文时统一控制）。
 * @param onTopButtonThemeChange 顶部按钮主题回传：根据 hero 图片亮度与滚动位置动态决定悬浮按钮（返回/刷新）
 *   应使用亮色还是暗色。true = 使用亮色按钮（暗色背景），false = 使用暗色按钮（亮色背景），null = 使用主题默认色。
 */
@Composable
fun DetailsRoute(
    holder: DetailsStateHolder,
    onPlay: (MediaRef, Boolean, kotlin.time.Duration?) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onCrossServerMatchClick: (MediaRef) -> Unit,
    onToggleFavorite: (MediaRef) -> Unit = { holder.toggleFavorite() },
    onToggleWatched: (MediaRef) -> Unit = { holder.toggleWatched() },
    onToggleEpisodeFavorite: (MediaRef) -> Unit = { holder.toggleEpisodeFavorite(it) },
    onToggleEpisodeWatched: (MediaRef) -> Unit = { holder.toggleEpisodeWatched(it) },
    onToggleSeasonFavorite: (me.paxton.yanamix.domain.id.MediaId) -> Unit = { holder.toggleSeasonFavorite(it) },
    onToggleSeasonWatched: (me.paxton.yanamix.domain.id.MediaId) -> Unit = { holder.toggleSeasonWatched(it) },
    onGenreClick: (LibraryId?, GenreRef) -> Unit = { _, _ -> },
    onBack: () -> Unit,
    dynamicThemeEnabled: Boolean,
    /** 整页毛玻璃背景（外观设置）；false 时详情用纯色底。默认 true。 */
    frostedPageBackgroundEnabled: Boolean = true,
    onSceneSeedChange: (Color?) -> Unit,
    /**
     * 整页毛玻璃背景图源回传：开启毛玻璃时上报本页背景图 URL，由 app-shell 在导航壳层级铺满整窗
     * （含侧边栏区域）；关闭 / 非内容态时上报 null。与 [onSceneSeedChange] 同思路（导航壳上提，ADR-0031 v1.6）。
     */
    onPageBackdropChange: (String?) -> Unit = {},
    onTopButtonThemeChange: (Boolean?) -> Unit = {},
    onRetryFailed: (Long) -> Unit = {},
    onDiscardFailed: (Long) -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(0.dp),
    /**
     * 页面过渡登记表。媒体信息栏等切页动画结束（含登记空档）后再组合，避免进场滑动期
     * 把全部版本的逐轨卡片算进 C1/C2。预览 / 单测不传则立即展示。
     */
    pageTransitions: PageTransitionRegistry? = null,
) {
    // 封面取色协程作用域：属本条目组合，随条目出栈销毁；与 holder 数据加载作用域隔离，仅服务 UI 取色。
    val scope = rememberCoroutineScope()
    val state by holder.state.collectAsState()
    val stateRef = (state as? DetailsUiState.Content)?.detail?.ref

    // 封面取色种子：随本 Details 栈条目组合初始化；保留上次成功值，取色失败不回退全局（ADR-0031 §4.3）。
    var coverSeed by remember { mutableStateOf<Color?>(null) }

    // 封面图加载完成回调：仅开关开启时传入（见下方 onCoverImageLoaded 传参），故此处无条件发起取色。
    // 失败保留上次种子（不更新 coverSeed）。
    val onCoverImageLoaded: (Image) -> Unit = { image ->
        scope.launch {
            val color = CoverColorExtractor.extract(image)
            if (color != null) coverSeed = color
            // 取色失败：不更新 coverSeed，保留上次成功种子或 null（null 时 app-shell 回退全局主题）。
        }
    }

    // 场景种子回传 app-shell（ADR-0031 v1.7 生命周期）：开启时上报当前 coverSeed（加载中 / 取色失败为 null），
    // 关闭时上报 null。app-shell 仅在收到非空 seed 时更新；为 null 时保留上一成功种子作加载态底色
    // （不清空），仅当 app-shell 判定离开场景动态上下文时才清空 seed、缓动回全局调色板。
    //
    // 用 LaunchedEffect(coverSeed, dynamicThemeEnabled) 精确按种子/开关变化驱动上报，而非 SideEffect。
    // 根因（v1.9 修复，与 LibraryRoute 同构）：coverSeed 在 onCoverImageLoaded 的 scope.launch{} 协程里被
    // 裸写——这是对 MutableState 在 Compose recompose phase 之外的写，仅标记失效、需等下次 DetailsRoute
    // 重组才同步。SideEffect 依赖外层 DetailsRoute recompose 才执行：若详情页换媒体时 state 已稳定、外层
    // 不重组，新封面取色成功后 coverSeed 的新值悬置、上报不到 app-shell，sceneSeed 停在旧封面色 → 详情页
    // 换媒体可能不换色（与媒体库翻页同症状）。LaunchedEffect(key) 在 key 变化时确定性重启并执行，直接订阅
    // coverSeed，不依赖外层是否重组——新封面取色成功后 coverSeed 变化 → 本 effect 重启 → 确定性上报新色。
    // 上报用 Color 值类型结构相等，不会因 resolveColorScheme 每次返回新实例触发重组循环。
    LaunchedEffect(coverSeed, dynamicThemeEnabled) {
        onSceneSeedChange(if (dynamicThemeEnabled) coverSeed else null)
    }

    val mediaInfoEnabled = rememberPageContentSettled(pageTransitions)

    DetailsScreen(
        state = state,
        onRetry = { holder.retry() },
        onRefresh = { holder.forceRefresh() },
        onPlay = onPlay,
        onPersonClick = onPersonClick,
        onCrossServerMatchClick = onCrossServerMatchClick,
        onCrossServerPartitionRetry = { holder.retryCrossServerPartition(it) },
        onFindSameMediaAcrossServers = { holder.findSameMediaAcrossServers() },
        onSelectSeason = { holder.selectSeason(it) },
        onSelectEpisode = { holder.selectEpisode(it) },
        onSelectAudioTrack = { holder.selectAudioTrack(it) },
        onSelectSubtitleTrack = { holder.selectSubtitleTrack(it) },
        onSelectSource = { holder.selectSource(it) },
        onRetryTracks = { holder.retryTracks() },
        onToggleFavorite = { stateRef?.let(onToggleFavorite) },
        onClearFavoriteError = { holder.clearFavoriteError() },
        onToggleWatched = { stateRef?.let(onToggleWatched) },
        onClearWatchedError = { holder.clearWatchedError() },
        onRetryFailed = onRetryFailed,
        onDiscardFailed = onDiscardFailed,
        onToggleEpisodeFavorite = onToggleEpisodeFavorite,
        onToggleEpisodeWatched = onToggleEpisodeWatched,
        onToggleSeasonFavorite = onToggleSeasonFavorite,
        onToggleSeasonWatched = onToggleSeasonWatched,
        onBack = onBack,
        contentPadding = contentPadding,
        frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
        onPageBackdropChange = onPageBackdropChange,
        onTopButtonThemeChange = onTopButtonThemeChange,
        onGenreClick = onGenreClick,
        onCoverImageLoaded = if (dynamicThemeEnabled) onCoverImageLoaded else null,
        mediaInfoEnabled = mediaInfoEnabled,
    )
}

@Composable
private fun rememberPageContentSettled(registry: PageTransitionRegistry?): Boolean {
    if (registry == null) return true
    val gate = remember { PageContentSettleGate() }
    return gate.isSettled(
        registrationEpoch = registry.registrationEpoch,
        running = registry.running,
    )
}
