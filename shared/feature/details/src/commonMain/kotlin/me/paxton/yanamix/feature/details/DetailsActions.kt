package me.paxton.yanamix.feature.details

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.time.Duration
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.theme.buttonMinHeight
import me.paxton.yanamix.ui.foundation.theme.ColorFavoriteDark
import me.paxton.yanamix.ui.foundation.theme.ColorFavoriteLight
import me.paxton.yanamix.ui.foundation.theme.pageForegroundPairColor
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.strings.asString
import me.paxton.yanamix.videoplayer.api.MediaSourceInfo
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

private val DetailsPlayButtonWidth = 144.dp

@Composable
internal fun ActionRow(
    state: DetailsUiState.Content,
    versionDisplayNames: Map<String, String>,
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
                modifier = Modifier.widthIn(min = DetailsPlayButtonWidth),
                onClick = { state.playbackTargetRef?.let { onPlay(it, true, null) } },
            )
            // 第二行：版本 + 音轨 + 字幕合并为单个三分胶囊；任一段无数据则隐藏该段，全无则整胶囊不显示。
            TrackSegmentedPicker(
                sources = state.displaySources,
                versionDisplayNames = versionDisplayNames,
                selectionEnabled = state.trackSelectionEnabled,
                selectedSourceId = state.selectedTracks.preferredSourceId,
                tracks = tracks,
                previewState = state.trackPreviewState,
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
                    modifier = Modifier.widthIn(min = DetailsPlayButtonWidth),
                    onClick = { state.playbackTargetRef?.let { onPlay(it, true, null) } },
                )
            },
            controls = { stacked, includeSourceTags ->
                LandscapeActionControls(
                    state = state,
                    versionDisplayNames = versionDisplayNames,
                    tracks = tracks,
                    selectedSource = selectedSource,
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
internal fun LandscapeActionLayout(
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
        val playConstraints = Constraints(
            minWidth = 0,
            maxWidth = constraints.maxWidth,
            minHeight = 0,
            maxHeight = constraints.maxHeight,
        )
        val gap = spacingS.roundToPx()
        val playPlaceable = subcompose(LandscapeActionSlot.Play) {
            Box { playButton() }
        }.first().measure(playConstraints)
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
    versionDisplayNames: Map<String, String>,
    tracks: me.paxton.yanamix.videoplayer.api.PlayerTracks?,
    selectedSource: MediaSourceInfo?,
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
            versionDisplayNames = versionDisplayNames,
            selectionEnabled = state.trackSelectionEnabled,
            selectedSourceId = state.selectedTracks.preferredSourceId,
            tracks = tracks,
            previewState = state.trackPreviewState,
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
internal fun FavoriteButton(
    state: DetailsUiState.Content,
    onToggleFavorite: () -> Unit,
) {
    val isFavorite = state.detail.isFavorite
    YanamixIconButton(
        onClick = onToggleFavorite,
        contentDescription = appStringResource(
            if (isFavorite) AppStrings.details_favorite_active else AppStrings.details_favorite,
        ),
    ) {
        Icon(
            imageVector = if (isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
            contentDescription = null,
            // 收藏红是品牌语义色，不参与对比度校正；未收藏态的中性色按真实背景自适应（ADR-0050）。
            tint = if (isFavorite) {
                pageForegroundPairColor(
                    whenForegroundLight = ColorFavoriteDark,
                    whenForegroundDark = ColorFavoriteLight,
                )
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
internal fun MarkWatchedButton(
    isWatched: Boolean,
    onToggle: () -> Unit,
) {
    YanamixIconButton(
        onClick = onToggle,
        contentDescription = appStringResource(
            if (isWatched) AppStrings.details_watched_toggle_clear else AppStrings.details_watched_toggle_mark,
        ),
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
internal fun PlayButton(
    button: PlaybackButtonState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(percent = 50)
    val loadingLabel = appStringResource(AppStrings.a11y_state_loading)
    Box(
        modifier = modifier
            .heightIn(min = buttonMinHeight)
            .clip(shape)
            .background(MaterialTheme.colorScheme.primary)
            .alpha(if (button.enabled) 1f else 0.38f)
            .clickable(enabled = button.enabled, role = Role.Button, onClick = onClick)
            .semantics {
                if (button.resolving) {
                    contentDescription = loadingLabel
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // 进度填充：按 position/duration 百分比，duration 缺失则不填；与外层共享胶囊裁剪。
        // 外层用 matchParentSize 隔离测量，使 fillMaxWidth(animatedFraction) 严格按按钮实测宽度比例绘制，
        // 不会在按钮采用 widthIn(min = ...) 时把按钮撑到父容器全宽。
        // 切集时进度比例变化（如 30%→新集 0%）用 animateFloatAsState 平滑伸缩，而非瞬跳。
        val targetFraction = button.progressFraction ?: 0f
        val animatedFraction by animateFloatAsState(targetFraction, label = "playButtonProgress")
        if (animatedFraction > 0f) {
            Box(modifier = Modifier.matchParentSize()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxHeight()
                        .fillMaxWidth(animatedFraction)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                )
            }
        }
        // 文案分两层同布局绘制，按进度切分点互补裁切，各自取所压底色的配对 on 色。
        // 未填充层承担尺寸测量（widthIn(min = DetailsPlayButtonWidth).height(buttonMinHeight)），
        // 使长英文文案能撑宽按钮并在达到父容器上限时以省略号截断；填充层用 matchParentSize 对齐同一边界。
        PlayButtonLabel(
            button = button,
            color = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .widthIn(min = DetailsPlayButtonWidth)
                .heightIn(min = buttonMinHeight)
                .clipToProgressSide(animatedFraction, filled = false),
        )
        PlayButtonLabel(
            button = button,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier
                .matchParentSize()
                .clipToProgressSide(animatedFraction, filled = true)
                .clearAndSetSemantics {},
        )
    }
}

/**
 * 按进度切分点裁切绘制：[filled]=true 只画进度填充侧（LTR 为左，RTL 为右），false 只画未填充侧。
 * 两侧互补，合起来等于完整文案；[fraction] 为 0 或 1 时其中一侧被裁成零宽，
 * 渲染结果与单色实现一致，故不需要额外分支。
 */
private fun Modifier.clipToProgressSide(fraction: Float, filled: Boolean) = drawWithContent {
    val split = size.width * fraction
    if (layoutDirection == LayoutDirection.Rtl) {
        val rtlSplit = size.width - split
        if (filled) {
            clipRect(left = rtlSplit) { this@drawWithContent.drawContent() }
        } else {
            clipRect(right = rtlSplit) { this@drawWithContent.drawContent() }
        }
    } else {
        if (filled) {
            clipRect(right = split) { this@drawWithContent.drawContent() }
        } else {
            clipRect(left = split) { this@drawWithContent.drawContent() }
        }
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
    val resolvedText = button.text.asString()
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        AnimatedContent(
            targetState = if (button.resolving) null else resolvedText,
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
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = spacingL),
                )
            }
        }
    }
}
