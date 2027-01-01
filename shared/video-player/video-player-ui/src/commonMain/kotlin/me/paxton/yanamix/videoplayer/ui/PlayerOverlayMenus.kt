package me.paxton.yanamix.videoplayer.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.abs
import kotlin.math.roundToInt
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenuItem
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.icon.MingCuteIcons
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.mediaselect.MediaVersionNameContext
import me.paxton.yanamix.ui.mediaselect.subtitleLanguageCodeSummary
import me.paxton.yanamix.ui.mediaselect.trackLanguageCodeSummary
import me.paxton.yanamix.ui.mediaselect.versionDisplayNames
import me.paxton.yanamix.ui.mediaselect.versionTags
import me.paxton.yanamix.ui.mediaselect.versionTitle
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerEpisodeContext
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

private val PlayerMenuMinWidth = 220.dp
private val PlayerLevelAdjusterWidth = 264.dp
private val PlayerMenuVerticalPadding = 8.dp
internal const val PlayerLevelStep = 0.1f
internal const val PlayerDefaultBrightness = 0.5f

internal fun stepLevelFraction(current: Float, delta: Float): Float {
    val stepped = (current.coerceIn(0f, 1f) + delta).coerceIn(0f, 1f)
    return (stepped * 100f).roundToInt() / 100f
}

// 弹幕面板 Popup 退场保活时长（毫秒）。整体面板本身几乎不做视觉动画（进出交给内部各项的
// 横向弹性错峰），此值只保证 Popup 存活到最后一项退场结束再卸载，取值需 ≥ 最慢一项的
// 退场总时长（错峰延迟 + spring 稳定时间）。面板项现为 6 项（标题 + 5 张卡），收起时 index 0
// 的标题最后退场，错峰延迟 (6-1-0)×55=275ms，故此值随项数增加从 700 上调到 760 以覆盖。
private const val PANEL_HOLD_MS = 760

@Composable
internal fun SourceMenu(
    sources: List<PlayerMediaSource>,
    selected: SelectedTrackState,
    versionNameContext: MediaVersionNameContext,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    expanded: Boolean,
    onSourceSelected: (PlayerMediaSource) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
) {
    PlayerOptionIconMenu(
        icon = Icons.Filled.HighQuality,
        label = strings.source,
        contentColor = contentColor,
        expanded = expanded,
        overlayViewportSize = overlayViewportSize,
        onExpandedChange = onExpandedChange,
    ) { closeMenu ->
        val displayNames = remember(sources, versionNameContext) {
            versionDisplayNames(sources, versionNameContext)
        }
        sources.forEach { source ->
            SourceMenuItem(
                source = source,
                displayName = source.versionTitle(displayNames),
                selected = selected.sourceId == source.id,
                onClick = {
                    closeMenu()
                    onSourceSelected(source)
                },
            )
        }
    }
}

/**
 * 版本条目：标题一行 + 规格标签一行（分辨率 / 容器 / 码率 / 编码 / HDR），与详情页版本选择器
 * 同一展示口径（[versionTitle] / [versionTags] 共享于 shared:ui:mediaselect）。
 * 版本之间的差异正体现在这些标签上，只显示容器名（原「清晰度」的做法）无法区分。
 */
@Composable
private fun SourceMenuItem(
    source: PlayerMediaSource,
    displayName: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val tags = source.versionTags()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = spacingM, vertical = spacingS),
    ) {
        Text(
            text = displayName,
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (tags.isNotEmpty()) {
            Spacer(modifier = Modifier.height(spacingXS))
            Row(horizontalArrangement = Arrangement.spacedBy(spacingXS)) {
                tags.forEach { tag -> SourceSpecTag(tag) }
            }
        }
    }
}

internal fun overlayVersionNameContext(
    mediaTitle: String?,
    episodeContext: PlayerEpisodeContext?,
): MediaVersionNameContext {
    val current = episodeContext?.current
    return MediaVersionNameContext(
        mediaTitle = if (episodeContext != null) episodeContext.seriesTitle else mediaTitle,
        seasonNumber = current?.seasonNumber,
        episodeNumber = current?.episodeNumber,
        isEpisode = episodeContext != null,
    )
}

/** 版本规格标签：与详情页 SourceTag 同一视觉（surface 实心底 + outlineVariant 描边）。 */
@Composable
private fun SourceSpecTag(text: String) {
    val shape = RoundedCornerShape(spacingXS)
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier
            .background(color = MaterialTheme.colorScheme.surface, shape = shape)
            .border(width = 1.dp, color = MaterialTheme.colorScheme.outlineVariant, shape = shape)
            .padding(horizontal = spacingS, vertical = 2.dp),
    )
}

@Composable
internal fun VideoTrackMenu(
    tracks: List<PlayerVideoTrack>,
    selected: SelectedTrackState,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    expanded: Boolean,
    onVideoSelected: (PlayerVideoTrack) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
) {
    PlayerOptionIconMenu(
        icon = Icons.Filled.Movie,
        label = strings.videoTrack,
        contentColor = contentColor,
        expanded = expanded,
        overlayViewportSize = overlayViewportSize,
        onExpandedChange = onExpandedChange,
    ) { closeMenu ->
        tracks.forEach { track ->
            PlayerMenuItem(
                text = videoTrackDisplayLabel(track),
                selected = selected.videoTrackId == track.id ||
                    (selected.videoTrackId == null && tracks.size == 1),
                onClick = {
                    closeMenu()
                    onVideoSelected(track)
                },
            )
        }
    }
}

internal val PlayerAudioTrackIcon: ImageVector
    get() = Icons.Filled.MusicNote

enum class PlayerDanmakuIconState {
    Disabled,
    EnabledUnmatched,
    EnabledMatched,
}

internal fun playerDanmakuIcon(state: PlayerDanmakuIconState): ImageVector = when (state) {
    PlayerDanmakuIconState.Disabled -> MingCuteIcons.DanmakuOffFill
    PlayerDanmakuIconState.EnabledUnmatched -> MingCuteIcons.DanmakuFill
    PlayerDanmakuIconState.EnabledMatched -> MingCuteIcons.DanmakuOnFill
}

@Composable
internal fun AudioTrackMenu(
    tracks: List<PlayerAudioTrack>,
    selected: SelectedTrackState,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    expanded: Boolean,
    onAudioSelected: (PlayerAudioTrack) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
) {
    PlayerOptionIconMenu(
        icon = PlayerAudioTrackIcon,
        label = strings.audioTrack,
        contentColor = contentColor,
        expanded = expanded,
        overlayViewportSize = overlayViewportSize,
        onExpandedChange = onExpandedChange,
    ) { closeMenu ->
        tracks.forEach { track ->
            PlayerMenuItem(
                text = audioTrackDisplayLabel(track),
                subtitle = trackLanguageCodeSummary(track.language, track.displayName),
                selected = selected.audioTrackId == track.id,
                onClick = {
                    closeMenu()
                    onAudioSelected(track)
                },
            )
        }
    }
}

@Composable
internal fun SubtitleTrackMenu(
    tracks: List<PlayerSubtitleTrack>,
    selected: SelectedTrackState,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    expanded: Boolean,
    onSubtitleSelected: (PlayerSubtitleTrack?) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
) {
    PlayerOptionIconMenu(
        icon = Icons.Filled.Subtitles,
        label = strings.subtitleTrack,
        contentColor = contentColor,
        expanded = expanded,
        overlayViewportSize = overlayViewportSize,
        onExpandedChange = onExpandedChange,
    ) { closeMenu ->
        PlayerMenuItem(
            text = strings.subtitlesOff,
            selected = selected.subtitleTrackId == null,
            onClick = {
                closeMenu()
                onSubtitleSelected(null)
            },
        )
        tracks.forEach { track ->
            PlayerMenuItem(
                text = subtitleTrackDisplayLabel(track),
                subtitle = subtitleLanguageCodeSummary(track.language, track.title ?: track.displayName),
                selected = selected.subtitleTrackId == track.id,
                onClick = {
                    closeMenu()
                    onSubtitleSelected(track)
                },
            )
        }
    }
}

@Composable
internal fun VideoEnhancementMenu(
    selectedMode: VideoEnhancementMode,
    contentColor: Color,
    expanded: Boolean,
    enabled: Boolean,
    onModeSelected: (VideoEnhancementMode) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
) {
    PlayerOptionIconMenu(
        icon = Icons.Filled.AutoAwesome,
        label = appStringResource(AppStrings.player_anime4k_enhancement),
        contentColor = contentColor,
        expanded = expanded,
        enabled = enabled,
        overlayViewportSize = overlayViewportSize,
        onExpandedChange = onExpandedChange,
    ) { closeMenu ->
        VideoEnhancementMode.entries.forEach { mode ->
            PlayerMenuItem(
                text = when (mode) {
                    VideoEnhancementMode.Off -> appStringResource(AppStrings.player_enhancement_off)
                    VideoEnhancementMode.Performance -> appStringResource(AppStrings.player_enhancement_performance)
                    VideoEnhancementMode.Quality -> appStringResource(AppStrings.player_enhancement_quality)
                },
                selected = selectedMode == mode,
                onClick = {
                    closeMenu()
                    onModeSelected(mode)
                },
            )
        }
    }
}

@Composable
internal fun DanmakuPanelButton(
    iconState: PlayerDanmakuIconState,
    contentColor: Color,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
    panelContent: @Composable () -> Unit,
) {
    Box {
        PlayerIconButton(
            icon = playerDanmakuIcon(iconState),
            label = appStringResource(AppStrings.player_danmaku),
            contentColor = contentColor,
            onClick = { onExpandedChange(!expanded) },
        )
        PlayerOverlayDropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            overlayViewportSize = overlayViewportSize,
            modifier = Modifier.widthIn(min = PlayerMenuMinWidth, max = 360.dp),
            useIntrinsicWidth = false,
            // 弹幕面板自带分组半透卡片，宿主容器透明让视频从卡片间隙透出（悬浮分组观感）。
            transparentContainer = true,
        ) {
            panelContent()
        }
    }
}

@Composable
internal fun VolumeAdjustMenu(
    volumeFraction: Float,
    onVolumeChange: (Float) -> Unit,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
) {
    val clamped = volumeFraction.coerceIn(0f, 1f)
    var lastNonZeroVolume by remember { mutableFloatStateOf(if (clamped > 0f) clamped else 0.5f) }
    if (clamped > 0f) {
        lastNonZeroVolume = clamped
    }
    val triggerIcon = when {
        clamped <= 0f -> Icons.AutoMirrored.Filled.VolumeOff
        clamped < 0.5f -> Icons.AutoMirrored.Filled.VolumeDown
        else -> Icons.AutoMirrored.Filled.VolumeUp
    }
    val isMuted = clamped <= 0f
    PlayerOptionIconMenu(
        icon = triggerIcon,
        label = strings.volume,
        contentColor = contentColor,
        expanded = expanded,
        overlayViewportSize = overlayViewportSize,
        onExpandedChange = onExpandedChange,
        useIntrinsicWidth = false,
        menuModifier = Modifier.width(PlayerLevelAdjusterWidth),
    ) { _ ->
        PlayerLevelAdjuster(
            title = strings.volume,
            fraction = clamped,
            onFractionChange = onVolumeChange,
            decreaseLabel = strings.decreaseVolume,
            increaseLabel = strings.increaseVolume,
            quickActionIcon = if (isMuted) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
            quickActionLabel = if (isMuted) strings.unmuteVolume else strings.muteVolume,
            quickActionEnabled = true,
            onQuickAction = {
                if (isMuted) {
                    onVolumeChange(lastNonZeroVolume.coerceIn(PlayerLevelStep, 1f))
                } else {
                    onVolumeChange(0f)
                }
            },
        )
    }
}

@Composable
internal fun BrightnessAdjustMenu(
    brightnessFraction: Float,
    onBrightnessChange: (Float) -> Unit,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
) {
    val clamped = brightnessFraction.coerceIn(0f, 1f)
    PlayerOptionIconMenu(
        icon = Icons.Filled.BrightnessHigh,
        label = strings.brightness,
        contentColor = contentColor,
        expanded = expanded,
        overlayViewportSize = overlayViewportSize,
        onExpandedChange = onExpandedChange,
        useIntrinsicWidth = false,
        menuModifier = Modifier.width(PlayerLevelAdjusterWidth),
    ) { _ ->
        PlayerLevelAdjuster(
            title = strings.brightness,
            fraction = clamped,
            onFractionChange = onBrightnessChange,
            decreaseLabel = strings.decreaseBrightness,
            increaseLabel = strings.increaseBrightness,
            quickActionIcon = Icons.Filled.RestartAlt,
            quickActionLabel = strings.resetBrightness,
            quickActionEnabled = abs(clamped - PlayerDefaultBrightness) >= 0.01f,
            onQuickAction = { onBrightnessChange(PlayerDefaultBrightness) },
        )
    }
}

@Composable
private fun PlayerLevelAdjuster(
    title: String,
    fraction: Float,
    onFractionChange: (Float) -> Unit,
    decreaseLabel: String,
    increaseLabel: String,
    quickActionIcon: ImageVector,
    quickActionLabel: String,
    quickActionEnabled: Boolean,
    onQuickAction: () -> Unit,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    val percentText = "${(clamped * 100f).roundToInt()}%"
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacingM, vertical = spacingS),
        verticalArrangement = Arrangement.spacedBy(spacingXS),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = percentText,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            YanamixIconButton(
                onClick = { onFractionChange(stepLevelFraction(clamped, -PlayerLevelStep)) },
                contentDescription = decreaseLabel,
                enabled = clamped > 0f,
            ) {
                Icon(
                    imageVector = Icons.Filled.Remove,
                    contentDescription = null,
                )
            }
            Slider(
                value = clamped,
                onValueChange = { onFractionChange(it.coerceIn(0f, 1f)) },
                valueRange = 0f..1f,
                modifier = Modifier
                    .weight(1f)
                    .semantics {
                        contentDescription = title
                        stateDescription = percentText
                    },
            )
            YanamixIconButton(
                onClick = { onFractionChange(stepLevelFraction(clamped, PlayerLevelStep)) },
                contentDescription = increaseLabel,
                enabled = clamped < 1f,
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                )
            }
        }
        TextButton(
            onClick = onQuickAction,
            enabled = quickActionEnabled,
            modifier = Modifier.align(Alignment.End),
        ) {
            Icon(
                imageVector = quickActionIcon,
                contentDescription = null,
            )
            Spacer(modifier = Modifier.width(spacingXS))
            Text(text = quickActionLabel)
        }
    }
}

@Composable
private fun PlayerOptionIconMenu(
    icon: ImageVector,
    label: String,
    contentColor: Color,
    expanded: Boolean,
    overlayViewportSize: IntSize,
    onExpandedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    useIntrinsicWidth: Boolean = true,
    menuModifier: Modifier = Modifier.widthIn(min = PlayerMenuMinWidth),
    menuContent: @Composable ColumnScope.(closeMenu: () -> Unit) -> Unit,
) {
    fun setExpanded(value: Boolean) {
        onExpandedChange(value)
    }
    Box {
        PlayerIconButton(
            icon = icon,
            label = label,
            contentColor = contentColor,
            enabled = enabled,
            onClick = { setExpanded(!expanded) },
        )
        PlayerOverlayDropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { setExpanded(false) },
            overlayViewportSize = overlayViewportSize,
            modifier = menuModifier,
            useIntrinsicWidth = useIntrinsicWidth,
        ) {
            menuContent { setExpanded(false) }
        }
    }
}

@Composable
private fun PlayerOverlayDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    overlayViewportSize: IntSize,
    modifier: Modifier = Modifier,
    // 短菜单用 IntrinsicSize.Max 让列宽贴合最宽项；弹幕面板含 TabRow 等 SubcomposeLayout
    // （不支持 intrinsic 测量），必须传 false 改用固定宽度，否则 IntrinsicSize.Max 查询子内容
    // intrinsic 时崩溃。
    useIntrinsicWidth: Boolean = true,
    // 内容自带分组半透卡片时置 true：宿主容器不再画不透明背景/阴影/内边距，让内容分组直接悬浮，
    // 视频从卡片间隙透出。默认 false 保持普通下拉菜单的单块不透明容器。
    transparentContainer: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 透明容器（弹幕面板）需要退场动画：用 MutableTransitionState 让 Popup 存活到退场结束，
    // expanded 变 false 后先播退场再卸载；普通菜单仍走硬切换 `!expanded return`，不引入动画开销。
    // 面板整体动画只负责"保活 Popup + 极轻淡入淡出"，真正的横向弹性错峰交给内部各分组卡片
    // （见 DanmakuControlPanel.GroupCard）：卡片经 LocalPanelExpandTarget 读到展开目标，各自做
    // 横向 spring 滑入/滑出，进出用相反的错峰顺序。整体 exit 时长（PANEL_HOLD_MS）取够大以覆盖
    // 最后一张卡的退场，避免 Popup 在卡片动画播完前被卸载。
    if (transparentContainer) {
        val transitionState = remember { MutableTransitionState(false) }
        transitionState.targetState = expanded
        // 目标与当前都为 false 时（退场动画已结束）才真正卸载 Popup。
        if (!transitionState.targetState && !transitionState.currentState) return

        PlayerOverlayMenuPopup(
            onDismissRequest = onDismissRequest,
            overlayViewportSize = overlayViewportSize,
        ) {
            val widthModifier = if (useIntrinsicWidth) Modifier.width(IntrinsicSize.Max) else Modifier.fillMaxWidth()
            AnimatedVisibility(
                visibleState = transitionState,
                enter = fadeIn(tween(1)),
                exit = fadeOut(tween(PANEL_HOLD_MS)),
            ) {
                CompositionLocalProvider(
                    LocalPanelExpandTarget provides transitionState.targetState,
                    LocalOverlayViewportSize provides overlayViewportSize,
                ) {
                    Box(modifier = modifier) {
                        DropdownScrollColumn(
                            widthModifier = widthModifier,
                            viewportHeightLimit = viewportHeightLimit(overlayViewportSize),
                            applyVerticalPadding = false,
                            content = content,
                        )
                    }
                }
            }
        }
        return
    }

    if (!expanded) return

    PlayerOverlayMenuPopup(
        onDismissRequest = onDismissRequest,
        overlayViewportSize = overlayViewportSize,
    ) {
        val widthModifier = if (useIntrinsicWidth) Modifier.width(IntrinsicSize.Max) else Modifier.fillMaxWidth()
        Surface(
            modifier = modifier,
            shape = MenuDefaults.shape,
            color = MenuDefaults.containerColor,
            tonalElevation = MenuDefaults.TonalElevation,
            shadowElevation = MenuDefaults.ShadowElevation,
        ) {
            DropdownScrollColumn(
                widthModifier = widthModifier,
                viewportHeightLimit = viewportHeightLimit(overlayViewportSize),
                applyVerticalPadding = true,
                content = content,
            )
        }
    }
}

@Composable
private fun viewportHeightLimit(overlayViewportSize: IntSize): androidx.compose.ui.unit.Dp? {
    val density = LocalDensity.current
    // The Windows overlay HWND can be larger than the real viewport; once measured, cap only the
    // popup container to the viewport so menu items scroll inside the visible player area instead
    // of being placed into the clipped preallocated canvas.
    return overlayViewportSize.height
        .takeIf { it > 0 }
        ?.let { heightPx -> with(density) { heightPx.toDp() } }
}

@Composable
private fun PlayerOverlayMenuPopup(
    onDismissRequest: () -> Unit,
    overlayViewportSize: IntSize,
    content: @Composable () -> Unit,
) {
    val windowOrigin = LocalOverlayWindowOrigin.current
    val effectiveOrigin = playerOverlayViewportOrigin(windowOrigin, overlayViewportSize)
    val positionProvider = remember(overlayViewportSize, effectiveOrigin) {
        PlayerOverlayMenuPositionProvider(overlayViewportSize, effectiveOrigin)
    }
    var pendingDismissKey by remember { mutableStateOf<Key?>(null) }
    val popupFocusRequester = remember { FocusRequester() }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        LaunchedEffect(Unit) {
            try {
                popupFocusRequester.requestFocus()
            } catch (_: IllegalStateException) {
                // Popup 节点尚未完成附着时忽略。
            }
        }
        Box(
            modifier = Modifier
                .onPreviewKeyEvent { event ->
                    if (event.isAltPressed || event.isCtrlPressed || event.isMetaPressed) {
                        return@onPreviewKeyEvent false
                    }
                    val isDismissKey = event.key == Key.Back || event.key == Key.Escape
                    if (!isDismissKey) {
                        return@onPreviewKeyEvent false
                    }
                    when (event.type) {
                        KeyEventType.KeyDown -> {
                            pendingDismissKey = event.key
                            true
                        }
                        KeyEventType.KeyUp -> {
                            if (pendingDismissKey == event.key) {
                                pendingDismissKey = null
                                onDismissRequest()
                                true
                            } else {
                                false
                            }
                        }
                        else -> false
                    }
                }
                .focusRequester(popupFocusRequester)
                .focusable(),
        ) {
            content()
        }
    }
}

@Composable
private fun DropdownScrollColumn(
    widthModifier: Modifier,
    viewportHeightLimit: androidx.compose.ui.unit.Dp?,
    applyVerticalPadding: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = widthModifier
            .then(
                if (viewportHeightLimit != null) Modifier.heightIn(max = viewportHeightLimit) else Modifier,
            )
            .verticalScroll(rememberScrollState())
            .then(
                if (applyVerticalPadding) Modifier.padding(vertical = PlayerMenuVerticalPadding) else Modifier,
            ),
        content = content,
    )
}

private class PlayerOverlayMenuPositionProvider(
    private val overlayViewportSize: IntSize,
    private val windowOrigin: IntOffset,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val visibleWindowSize = overlayViewportSize.takeIf { it.width > 0 && it.height > 0 } ?: windowSize
        val x = playerOverlayMenuHorizontalPosition(
            anchorBounds = anchorBounds,
            visibleWindowWidth = visibleWindowSize.width,
            menuWidth = popupContentSize.width,
            layoutDirection = layoutDirection,
            visibleWindowLeft = windowOrigin.x,
        )
        val y = playerOverlayMenuVerticalPosition(
            anchorBounds = anchorBounds,
            visibleWindowHeight = visibleWindowSize.height,
            menuHeight = popupContentSize.height,
            visibleWindowTop = windowOrigin.y,
        )
        return IntOffset(x, y)
    }
}

internal fun playerOverlayViewportOrigin(
    windowOrigin: IntOffset,
    overlayViewportSize: IntSize,
): IntOffset = if (overlayViewportSize.width > 0 && overlayViewportSize.height > 0) {
    windowOrigin
} else {
    IntOffset.Zero
}

internal fun playerOverlayMenuHorizontalPosition(
    anchorBounds: IntRect,
    visibleWindowWidth: Int,
    menuWidth: Int,
    layoutDirection: LayoutDirection,
    visibleWindowLeft: Int = 0,
): Int {
    if (visibleWindowWidth <= 0) return anchorBounds.left
    val preferred = if (layoutDirection == LayoutDirection.Ltr) {
        anchorBounds.left
    } else {
        anchorBounds.right - menuWidth
    }
    val maxLeft = visibleWindowLeft + (visibleWindowWidth - menuWidth).coerceAtLeast(0)
    return preferred.coerceIn(visibleWindowLeft, maxLeft)
}

internal fun playerOverlayMenuVerticalPosition(
    anchorBounds: IntRect,
    visibleWindowHeight: Int,
    menuHeight: Int,
    visibleWindowTop: Int = 0,
): Int {
    if (visibleWindowHeight <= 0) return anchorBounds.top - menuHeight
    val above = anchorBounds.top - menuHeight
    val below = anchorBounds.bottom
    val maxTop = visibleWindowTop + (visibleWindowHeight - menuHeight).coerceAtLeast(0)
    return if (above >= visibleWindowTop) {
        above
    } else {
        below.coerceIn(visibleWindowTop, maxTop)
    }
}

@Composable
private fun PlayerMenuItem(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    subtitle: String? = null,
) {
    YanamixDropdownMenuItem(
        text = text,
        subtitle = subtitle,
        selected = selected,
        onClick = onClick,
        textColor = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
    )
}

// internal 而非 private：选轨日志的文案必须与菜单上用户实际点到的那一行**逐字一致**，故 PlayerUiPlaceholder
// 的上报处复用同一函数，而不是另写一份「displayName ?: id」的等价推导（双份推导改一边另一边静默漂移）。
internal fun videoTrackDisplayLabel(track: PlayerVideoTrack): String =
    track.displayName ?: track.title ?: track.resolutionLabel() ?: track.language ?: track.id

internal fun audioTrackDisplayLabel(track: PlayerAudioTrack): String =
    track.displayName ?: track.id

internal fun subtitleTrackDisplayLabel(track: PlayerSubtitleTrack): String =
    track.displayName ?: track.title ?: track.language ?: track.id

private fun PlayerVideoTrack.resolutionLabel(): String? = when {
    width != null && height != null -> "${width}x${height}"
    height != null -> "${height}p"
    else -> null
}
