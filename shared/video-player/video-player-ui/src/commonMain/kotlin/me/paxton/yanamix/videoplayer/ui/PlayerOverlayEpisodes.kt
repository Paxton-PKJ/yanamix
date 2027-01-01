package me.paxton.yanamix.videoplayer.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusS
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.videoplayer.api.PlayerEpisode
import me.paxton.yanamix.videoplayer.api.PlayerEpisodeContext
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

// 选集抽屉固定宽度（设计共识：右侧固定宽度抽屉，不随内容/视口伸缩）。360dp 容纳一行缩略图 + 集号/集名
// 两行文字 + 已看角标，且在手机横屏下不至于压掉过多视频画面。
private val EpisodeDrawerWidth = 360.dp
// 选集行缩略图宽度；16:9 由 aspectRatio 决定高度。行高随缩略图高度自适应。
private val EpisodeThumbnailWidth = 96.dp
// 抽屉横向滑入/滑出动画时长（毫秒）。整体抽屉仍以单块从右滑入交付透明悬浮分组，与弹幕面板同口径轻量过渡，
// 仅保证 Popup 存活到退场结束；卡片/行的弹性错峰由内部各自承担。
private const val EPISODE_DRAWER_SLIDE_MS = 260
// 选集季卡片背景不透明度：与弹幕面板 GroupCard 同口径（GROUP_CARD_ALPHA=0.72f），让半透卡片透出背后视频，
// 卡片间隙不压暗画面。原抽屉的 EPISODE_DRAWER_SURFACE_ALPHA（0.9f 整块不透明 Surface）已废弃。
private const val EPISODE_CARD_ALPHA = 0.72f

// 选集抽屉内部错峰动画：与弹幕面板 StaggeredPanelItem 完全同款——横向 spring 弹入、tween 弹出，
// 仅作用于绘制层（graphicsLayer translationX + alpha），不改变布局尺寸，避免 LazyColumn 逐项增高抖动。
// 因弹幕面板的 StaggeredPanelItem/GroupCard 为 feature/player 模块内 private，且该模块依赖本模块，
// 无法反向引用，故在此本地等价重实现，保证两处动画语义一致。
private const val EPISODE_ANIM_MS = 160
private const val EPISODE_ANIM_STAGGER_MS = 55L
// 卡内集行逐行错峰的上限：行级错峰基于「当前可视窗口内的相对位置」而非绝对列表下标，
// 故最大延迟恒被此值封顶，自动滚到第 200 集也不会出现 index×55ms 的超长延迟。
private const val EPISODE_ROW_STAGGER_CAP = 8

// 选集入口按钮 + 右侧抽屉。抽屉不走 PlayerOverlayDropdownMenu（那是锚定在按钮上方的下拉），而是
// 独占一个覆盖整个视口的 Popup：左侧透明遮罩点击关闭 + 右侧定宽容器横向滑入交付。抽屉内部按弹幕设置
// 面板同款：透明悬浮分组，每个季一张半透 GroupCard，卡片间隙透出视频；标题作 index0、季卡各自、卡内
// 集行各自横向 spring 错峰弹入/弹出，错峰目标经 LocalPanelExpandTarget 下发。集号采用 S01E02 格式。
// 高亮当前集、打开时自动滚到当前集；点击某集经 onPlayEpisode(opaque id) 原地切集并关抽屉；点当前集
// 只关抽屉不重载。
//
// 必须用 Box 包住按钮 + 抽屉（与 DanmakuPanelButton / PlayerOptionIconMenu 同款）：控件条 Row 是
// horizontalScroll 可滚动，会按子项实际宽度累加定位。若不包 Box，抽屉展开渲染 Popup 时 EpisodeSelectionButton
// 在 RowScope 里会作为独立子项贡献非零宽度，把其右侧按钮（Stats/Fullscreen）整体向右挤位移；Box 让
// Popup 浮层不进入 Row 的水平排布，按钮宽度恒等于 PlayerIconButton 宽度。
@Composable
internal fun EpisodeSelectionButton(
    episodeContext: PlayerEpisodeContext,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
    onPlayEpisode: (String) -> Unit,
) {
    Box {
        PlayerIconButton(
            icon = Icons.AutoMirrored.Filled.PlaylistPlay,
            label = strings.episodeList,
            contentColor = contentColor,
            onClick = { onExpandedChange(!expanded) },
        )
        EpisodeSelectionDrawer(
            episodeContext = episodeContext,
            strings = strings,
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            overlayViewportSize = overlayViewportSize,
            onPlayEpisode = { episodeId ->
                onExpandedChange(false)
                onPlayEpisode(episodeId)
            },
        )
    }
}

@Composable
private fun EpisodeSelectionDrawer(
    episodeContext: PlayerEpisodeContext,
    strings: PlayerOverlayStrings,
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    overlayViewportSize: IntSize,
    onPlayEpisode: (String) -> Unit,
) {
    // 用 MutableTransitionState 保活 Popup 至退场滑出结束再卸载，与弹幕面板同口径。
    val transitionState = remember { MutableTransitionState(false) }
    transitionState.targetState = expanded
    if (!transitionState.targetState && !transitionState.currentState) return

    // 抽屉铺满整个视口：左侧透明遮罩吞掉抽屉外点击→关闭，右侧定宽容器横向滑入。Popup 覆盖全窗，焦点化以吃返回键。
    val windowOrigin = LocalOverlayWindowOrigin.current
    val effectiveOrigin = playerOverlayViewportOrigin(windowOrigin, overlayViewportSize)
    val positionProvider = remember(effectiveOrigin) { FillViewportPositionProvider(effectiveOrigin) }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        val viewportSize = overlayViewportSize.takeIf { it.width > 0 && it.height > 0 }
        val density = LocalDensity.current
        // 整体抽屉仍以单块从右滑入「交付」透明悬浮分组；卡片/行再各自横向 spring 错峰弹入/弹出。
        // cardsExpandTarget 跟随整体展开目标——打开时随整块滑入同步逐卡弹入，收起时先弹收回再整块滑出。
        val cardsExpandTarget = transitionState.targetState
        // 面板是否正处于开合过渡动画期：targetState 与 currentState 不一致即为动画中。供内部
        // EpisodeStaggeredItem 判定「滚动带入视野的项不应再重播错峰」（详见 LocalPanelAnimating 注释）。
        val panelAnimating by remember(transitionState) {
            derivedStateOf { transitionState.targetState != transitionState.currentState }
        }
        CompositionLocalProvider(
            LocalPanelExpandTarget provides cardsExpandTarget,
            LocalPanelAnimating provides panelAnimating,
        ) {
            Box(
                modifier = Modifier
                    .then(
                        if (viewportSize != null) {
                            with(density) {
                                Modifier.size(viewportSize.width.toDp(), viewportSize.height.toDp())
                            }
                        } else {
                            Modifier.fillMaxSize()
                        },
                    ),
            ) {
                // 抽屉外遮罩：不压暗视频（透明），仅承接点击关闭。无涟漪。
                val dismissLabel = appStringResource(AppStrings.a11y_player_episodes_dismiss)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            role = Role.Button,
                            onClickLabel = dismissLabel,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismissRequest,
                        )
                        .semantics { contentDescription = dismissLabel },
                )
                AnimatedVisibility(
                    visibleState = transitionState,
                    modifier = Modifier.align(Alignment.CenterEnd),
                    enter = slideInHorizontally(
                        animationSpec = tween(EPISODE_DRAWER_SLIDE_MS),
                        initialOffsetX = { it },
                    ),
                    exit = slideOutHorizontally(
                        animationSpec = tween(EPISODE_DRAWER_SLIDE_MS),
                        targetOffsetX = { it },
                    ),
                ) {
                    EpisodeDrawerPanel(
                        episodeContext = episodeContext,
                        strings = strings,
                        onPlayEpisode = onPlayEpisode,
                    )
                }
            }
        }
    }
}

@Composable
private fun EpisodeDrawerPanel(
    episodeContext: PlayerEpisodeContext,
    strings: PlayerOverlayStrings,
    onPlayEpisode: (String) -> Unit,
) {
    val episodes = episodeContext.episodes
    val currentIndex = episodeContext.currentIndex
    // 按季分组成卡片：每个季一个 EpisodeSeason，季内含其各集。打开时定位到当前集所在卡片内的那一条。
    val seasons = remember(episodes, strings) {
        buildEpisodeSeasons(episodes, strings.seasonFallback, strings.episodeList)
    }
    val scrollTarget = remember(episodes, currentIndex) { episodeDrawerScrollTarget(episodes, currentIndex) }
    val listState = rememberLazyListState()
    // 每次打开（seasons/currentIndex 稳定）定位到当前季卡片，让高亮项进入视野顶部附近。
    LaunchedEffect(seasons, scrollTarget) {
        if (scrollTarget != null) listState.scrollToItem(scrollTarget)
    }

    // 透明悬浮分组：不再画整块不透明 Surface。容器仅定宽 + 右贴边，背景完全透明，让半透季卡直接悬浮、
    // 视频从卡片间隙透出。与弹幕面板 transparentContainer 同口径。
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .width(EpisodeDrawerWidth),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().fillMaxHeight(),
            contentPadding = PaddingValues(horizontal = spacingM, vertical = spacingM),
            verticalArrangement = Arrangement.spacedBy(spacingM),
        ) {
            // 标题项（index 0）：白色 headlineLarge，作第一个错峰项，与弹幕面板总标题同款。
            item {
                EpisodeStaggeredItem(index = 0, totalCount = seasons.size + 1) {
                    Text(
                        text = episodeContext.seriesTitle ?: strings.episodeList,
                        style = MaterialTheme.typography.headlineLarge,
                        color = Color.White,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, bottom = 2.dp)
                            .semantics { heading() },
                    )
                }
            }
            items(seasons.size) { seasonIndex ->
                val season = seasons[seasonIndex]
                // 每个季一张错峰卡：index 自 title 之后从 1 起计，反向收起时按 (count-1-index) 收回。
                EpisodeSeasonCard(
                    index = seasonIndex + 1,
                    seasonCount = seasons.size + 1,
                    title = season.title,
                    episodes = season.episodes,
                    currentIndex = currentIndex,
                    strings = strings,
                    onPlayEpisode = onPlayEpisode,
                )
            }
        }
    }
}

// 单个季卡片：与弹幕面板 GroupCard 同款——Surface(shapes.large, surface alpha 0.72)，
// 外包一个 EpisodeStaggeredItem，按季序错峰弹入。卡内集行再各自按「可视位置」错峰弹入。
@Composable
private fun EpisodeSeasonCard(
    index: Int,
    seasonCount: Int,
    title: String,
    episodes: List<IndexedEpisode>,
    currentIndex: Int,
    strings: PlayerOverlayStrings,
    onPlayEpisode: (String) -> Unit,
) {
    EpisodeStaggeredItem(
        index = index,
        totalCount = seasonCount,
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface.copy(alpha = EPISODE_CARD_ALPHA),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = spacingL, vertical = spacingM),
                verticalArrangement = Arrangement.spacedBy(spacingS),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.semantics { heading() },
                )
                episodes.forEachIndexed { rowInSeason, indexed ->
                    // 行级错峰基于「本卡内行号从 0 重计」而非绝对集号：延迟恒 ≤ 本季集数×55ms，
                    // 自动滚到第 200 集也不会出现 index×55ms 的超长延迟。封顶 EPISODE_ROW_STAGGER_CAP
                    // 让长季（>8 集）也能在一屏内顺序入完，不无限拉长。
                    val rowStaggerIndex = rowInSeason.coerceAtMost(EPISODE_ROW_STAGGER_CAP - 1)
                    EpisodeStaggeredItem(
                        index = rowStaggerIndex,
                        totalCount = episodes.size.coerceAtMost(EPISODE_ROW_STAGGER_CAP),
                    ) {
                        EpisodeListItem(
                            episode = indexed.episode,
                            strings = strings,
                            isCurrent = indexed.index == currentIndex,
                            onClick = { onPlayEpisode(indexed.episode.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeListItem(
    episode: PlayerEpisode,
    strings: PlayerOverlayStrings,
    isCurrent: Boolean,
    onClick: () -> Unit,
) {
    val rowBackground = if (isCurrent) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    } else {
        Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { selected = isCurrent }
            .background(rowBackground)
            .padding(horizontal = spacingS, vertical = spacingS),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        Box(
            modifier = Modifier
                .width(EpisodeThumbnailWidth)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(cornerRadiusS)),
        ) {
            val thumbnailUrl = episode.thumbnailUrl
            if (thumbnailUrl != null) {
                AsyncMediaImage(
                    url = thumbnailUrl,
                    contentDescription = episode.title,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
            }
            // 观看进度条贴缩略图底边；null（无进度或缺 duration）时不画。已看整片由角标单独表达。
            val progress = episode.progress
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(3.dp),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            Text(
                text = episodeRowTitle(episode),
                style = MaterialTheme.typography.bodyMedium,
                color = if (isCurrent) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            if (episode.watched) {
                Text(
                    text = strings.watchedBadge,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (isCurrent) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

// 选集行标题：S01E02 · 标题。季/集号各补零两位；缺季号退化为 E02 · 标题；缺集号退化为纯标题。
// 季信息虽已在卡片标题承载，但需求明确要求集号内仍带 SxEx。补零两位置参考常见番剧 SxxExx 列对齐习惯。
private fun episodeRowTitle(episode: PlayerEpisode): String {
    val number = episode.episodeNumber
    if (number == null) return episode.title
    val episodePart = number.twoDigit()
    val seasonNumber = episode.seasonNumber
    return if (seasonNumber != null) {
        "S${seasonNumber.twoDigit()}E$episodePart · ${episode.title}"
    } else {
        "E$episodePart · ${episode.title}"
    }
}

private fun Int.twoDigit(): String = if (this in 0..9) "0$this" else this.toString()

// 按季分组：遍历 episodes，季号变化处（含首项）开一个新季段。始终显示季标题（单季也显示），与设计一致。
// 季标题文案优先用 seasonName，缺失时用季号退化格式；季号也缺失时用通用「选集」占位（复用 strings.seasonFallback）。
private data class EpisodeSeason(val title: String, val episodes: List<IndexedEpisode>)
private data class IndexedEpisode(val episode: PlayerEpisode, val index: Int)

/**
 * 选集抽屉打开时滚动到的 LazyColumn 项索引：当前集所在季卡片。抽屉的第 0 项是剧名标题，季卡片从第 1 项起，
 * 因此是「季序号 + 1」（原实现直接用季序号，定位差一项）。当前集不在列表中时为 null（不滚动）。
 */
internal fun episodeDrawerScrollTarget(episodes: List<PlayerEpisode>, currentIndex: Int): Int? {
    val seasonIndex = buildEpisodeSeasons(episodes)
        .indexOfFirst { season -> season.episodes.any { it.index == currentIndex } }
    return if (seasonIndex >= 0) seasonIndex + EPISODE_DRAWER_HEADER_ITEM_COUNT else null
}

/** 抽屉 LazyColumn 中位于季卡片之前的项数（剧名标题一项）。 */
private const val EPISODE_DRAWER_HEADER_ITEM_COUNT = 1

private fun buildEpisodeSeasons(
    episodes: List<PlayerEpisode>,
    seasonFallback: (Int) -> String = { "Season $it" },
    episodesFallback: String = "Episodes",
): List<EpisodeSeason> {
    if (episodes.isEmpty()) return emptyList()
    val seasons = mutableListOf<EpisodeSeason>()
    var current = mutableListOf<IndexedEpisode>()
    var lastSeason: Int? = null
    var title = seasonHeaderTitle(episodes.first(), seasonFallback, episodesFallback)
    episodes.forEachIndexed { index, episode ->
        if (index == 0 || episode.seasonNumber != lastSeason) {
            if (current.isNotEmpty()) {
                seasons += EpisodeSeason(title, current)
            }
            current = mutableListOf()
            title = seasonHeaderTitle(episode, seasonFallback, episodesFallback)
            lastSeason = episode.seasonNumber
        }
        current += IndexedEpisode(episode, index)
    }
    if (current.isNotEmpty()) seasons += EpisodeSeason(title, current)
    return seasons
}

private fun seasonHeaderTitle(
    episode: PlayerEpisode,
    seasonFallback: (Int) -> String,
    episodesFallback: String,
): String {
    episode.seasonName?.let { return it }
    val number = episode.seasonNumber
    return if (number != null) seasonFallback(number) else episodesFallback
}

// 错峰弹入/弹出动画包装：与弹幕面板 StaggeredPanelItem 同款——按 index 错峰、进出顺序相反、横向 spring 弹入、
// tween 弹出，仅作用于绘制层（graphicsLayer translationX + alpha），不改布局尺寸。totalCount 用于反向收起时
// 计算 (totalCount-1-index) 的错峰顺序；动态季数场景由调用方传入实际总数。
//
// 关键：错峰动画只在面板出现/消失时播放，滚动时不重播。LazyColumn 回收复用会让重新带入视野的项重新组合，
// 若 itemTarget 总是从 false 起步，滚动就会不断重播弹入动画。故读取 LocalPanelAnimating：初次组合时若面板
// 已稳定（panelAnimating=false，即滚动带入的项），itemTarget 直接初始化为当前 expandTarget（可见）并跳过延迟；
// 仅当面板正处于开合过渡（panelAnimating=true）时才从隐藏起步、按 index 错峰弹入/弹出。
@Composable
private fun EpisodeStaggeredItem(
    index: Int,
    totalCount: Int,
    content: @Composable () -> Unit,
) {
    val expandTarget = LocalPanelExpandTarget.current
    val panelAnimating = LocalPanelAnimating.current
    // 初次组合：面板动画中→从「未展开」起步参与错峰；面板已稳定→直接落到当前目标（滚动带入视野即立即可见）。
    var itemTarget by remember { mutableStateOf(if (panelAnimating) !expandTarget else expandTarget) }

    LaunchedEffect(expandTarget) {
        if (panelAnimating) {
            // 面板开合过渡：按 index 错峰。展开自上而下（index 小先入），收起自下而上（(count-1-index) 先出）。
            val staggerDelay = if (expandTarget) {
                index.toLong() * EPISODE_ANIM_STAGGER_MS
            } else {
                (totalCount - 1 - index).coerceAtLeast(0).toLong() * EPISODE_ANIM_STAGGER_MS
            }
            delay(staggerDelay)
            itemTarget = expandTarget
        } else {
            // 面板已稳定（滚动带入视野的项）：无延迟直接跟随，不触发过渡动画。
            itemTarget = expandTarget
        }
    }

    val transition = updateTransition(itemTarget, label = "episodeStaggerItem")
    val offsetFraction by transition.animateFloat(
        label = "offsetFraction",
        transitionSpec = {
            if (targetState) {
                spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow)
            } else {
                tween(EPISODE_ANIM_MS)
            }
        },
    ) { visible -> if (visible) 0f else 1f }
    val itemAlpha by transition.animateFloat(
        label = "itemAlpha",
        transitionSpec = { tween(EPISODE_ANIM_MS) },
    ) { visible -> if (visible) 1f else 0f }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                translationX = size.width * offsetFraction
                alpha = itemAlpha
            },
    ) {
        content()
    }
}

// 抽屉铺满整个 overlay 视口，从视口在宿主窗口内的原点起绘。抽屉本体靠内部 Box 的 CenterEnd 对齐贴右。
private class FillViewportPositionProvider(
    private val windowOrigin: IntOffset,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = windowOrigin
}
