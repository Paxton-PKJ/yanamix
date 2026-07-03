package me.paxton.yanamix.feature.library

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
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
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.foundation.theme.animateColorSchemeAsState
import me.paxton.yanamix.ui.foundation.theme.resolveColorScheme

/**
 * 媒体库路由。ADR-0031 §4.3 P-T8：当 [dynamicThemeEnabled]（由 `libraryDynamicThemeEnabled` 驱动）开启时，
 * 从 `RecommendationPager` 当前页 primary backdrop（Backdrop>Thumbnail>Primary，非 logo）提取主导色，
 * 经 [resolveColorScheme] 派生子树 [androidx.compose.material3.ColorScheme] 并用 [YanamixTheme] 包裹
 * `LibraryScreen` 子树，作用于顶部推荐区、分类卡片、继续观看行、各媒体库分类内容行。
 *
 * 翻页时序（ADR §4.3）：用确定后的 `currentIndex`（松手吸附后稳定值）触发取色，不在拖拽跟手过程中实时插值；
 * 新页 primary backdrop 加载成功后取色 → 生成 ColorScheme → 经 [animateColorSchemeAsState] 对全色板
 * 关键颜色做 300ms 缓动过渡（与 `ImageTransitionSpec.crossfadeMillis` 对齐）。
 *
 * - 单页取色失败保留上次成功种子、不回退全局（ADR §4.3）：失败时不更新 `coverSeed`，保持上次成功值或 null。
 * - 首次进入用全局主题直至首图加载成功：`coverSeed` 初始 null → `effectiveSeed = globalSeed`（=全局种子），
 *   子树主题与全局一致、无缝；首图取色成功后切到封面色并缓动过渡。
 * - [dynamicThemeEnabled] 关闭时不包主题、不发起取色，子树沿用全局主题。
 *
 * @param globalSeed 全局主题种子色（= app-shell `ResolvedYanamixTheme` 解析出的种子）。
 * @param dynamicThemeEnabled 是否启用媒体库推荐图动态主题（= `libraryDynamicThemeEnabled`，默认 false）。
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
    themeMode: me.paxton.yanamix.ui.foundation.theme.ThemeMode,
    systemInDark: Boolean,
    amoled: Boolean,
    globalSeed: Color,
    dynamicThemeEnabled: Boolean,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val state by holder.state.collectAsState()
    val scope = rememberCoroutineScope()

    // 封面取色种子：保留上次成功值，单页取色失败不回退全局（ADR-0031 §4.3）。
    var coverSeed by remember { mutableStateOf<Color?>(null) }

    // 当前推荐页索引：由 RecommendationPager 上报，用于路由侧无关；取色由子树回调 onCurrentPagePrimaryLoaded
    // 触发，currentIndex 在子树内门控（松手吸附后稳定值，不在拖拽跟手中插值）。
    var currentIndex by remember { mutableIntStateOf(0) }

    val onCurrentPagePrimaryLoaded: (Image) -> Unit = { image ->
        scope.launch {
            val color = CoverColorExtractor.extract(image)
            if (color != null) coverSeed = color
            // 取色失败：不更新 coverSeed，保留上次成功种子或 null（null 时 effectiveSeed 回退 globalSeed）。
        }
    }

    val screen = @Composable {
        LibraryScreen(
            state = state,
            server = server,
            topStartInset = topStartInset,
            topAnchor = topAnchor,
            onRetry = { holder.retry() },
            onMediaClick = onMediaClick,
            onWatchHistoryClick = onWatchHistoryClick,
            onLibraryClick = onLibraryClick,
            contentPadding = contentPadding,
            onCurrentIndexChanged = { currentIndex = it },
            onCurrentPagePrimaryLoaded = if (dynamicThemeEnabled) onCurrentPagePrimaryLoaded else null,
        )
    }

    if (dynamicThemeEnabled) {
        val effectiveSeed = coverSeed ?: globalSeed
        val targetScheme = resolveColorScheme(themeMode, systemInDark, effectiveSeed, amoled)
        // 全色板 300ms 缓动过渡；首次进入 coverSeed=null 时 targetScheme=全局方案，与外层一致、无可见过渡。
        val animatedScheme = animateColorSchemeAsState(targetScheme)
        YanamixTheme(colorScheme = animatedScheme) { screen() }
    } else {
        screen()
    }
}
