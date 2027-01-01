package me.paxton.yanamix.feature.details

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenu
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenuItem
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.foundation.theme.buttonMinHeight
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.videoplayer.api.MediaSourceInfo
import me.paxton.yanamix.ui.mediaselect.subtitleLanguageCodeSummary
import me.paxton.yanamix.ui.mediaselect.versionTags
import me.paxton.yanamix.ui.mediaselect.versionTitle
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * 选轨胶囊 / 版本标签底色的主题着色浓度：从中性 surface 向 secondaryContainer 插值的比例
 * （0 = 完全中性、不跟随主题；1 = 整块饱和容器色）。纯视觉呈现值，调这一处即可整组同步。
 * 见 [capsuleContainerColor]。
 */
internal const val CapsuleTonalStrength: Float = 0.22f

private data class TrackOption(val id: String, val label: String, val subtitle: String? = null)

// 胶囊的三种相位：加载中 / 不可用 / 就绪。三相位共用同一 Row 结构（三段占位），
// 让 Loading→Ready 在胶囊内部就地过渡，而不是切换到另一套组件再整块淡入（问题③）。
/**
 * 选轨胶囊的四个相位。
 *
 * [CachedPreview] 是 ADR-0057 新增的：本地缓存已还原出**真实**的版本 / 音轨 / 字幕文案，
 * 但真协商（`resolvePlayback`）还没回来。故它显示真值而**不可点**——
 * 一次选择会写 `preferredSourceId` 并影响真实播放，而缓存里的 source id 可能已经不在服务器上
 * （换过文件 / 转码档变了）。可点就等于允许用户对陈旧数据下决定。
 *
 * 与 [Loading] 的区别正是「有内容可看」与「什么都没有」：[Loading] 画三段占位转圈，
 * [CachedPreview] 画三段真文案。
 */
private enum class CapsulePhase { Loading, CachedPreview, Unavailable, Ready }

/**
 * 三分胶囊选择器：把「版本 / 音轨 / 字幕」三个原分离的选轨器合并为单个圆角胶囊，
 * 三段紧邻、中间以细分隔线分隔，点击某段弹出该段下拉。任一段无数据则隐藏该段；
 * 全部无数据时整胶囊不渲染。[fillWidth]=true 时各段均分宽度（竖屏 / 横屏堆叠），
 * 否则按内容宽度（横屏内联，与播放按钮同行）。
 */
@Composable
internal fun TrackSegmentedPicker(
    sources: List<MediaSourceInfo>,
    versionDisplayNames: Map<String, String>,
    selectedSourceId: String?,
    tracks: me.paxton.yanamix.videoplayer.api.PlayerTracks?,
    previewState: TrackPreviewState,
    selectedAudioTrackId: String?,
    selectedSubtitleTrackId: String?,
    /**
     * 这些段此刻能不能点（ADR-0057）。false = 内容来自本地缓存，只能看不能选：一次选择会写
     * `preferredSourceId` 并影响真实播放，而缓存里的 source id 可能已经不在服务器上。
     */
    selectionEnabled: Boolean,
    onSelectSource: (String?) -> Unit,
    onSelectAudioTrack: (String?) -> Unit,
    onSelectSubtitleTrack: (String?) -> Unit,
    fillWidth: Boolean,
    modifier: Modifier = Modifier,
    appDisplayLanguage: AppDisplayLanguage = LocalAppDisplayLanguage.current,
) {
    // 有内容可显示（无论来自真协商还是本地缓存）就不画占位：占位是「什么都不知道」的表达，
    // 而此刻我们知道版本 / 音轨 / 字幕分别是什么，只是还不能让用户改（见 selectionEnabled）。
    val phase = when {
        previewState == TrackPreviewState.Unavailable -> CapsulePhase.Unavailable
        sources.isNotEmpty() && !selectionEnabled -> CapsulePhase.CachedPreview
        previewState == TrackPreviewState.Loading -> CapsulePhase.Loading
        else -> CapsulePhase.Ready
    }

    val selectedSource = sources.firstOrNull { it.id == selectedSourceId } ?: sources.firstOrNull()
    // 轨道来源：真协商的 [tracks] 优先；它为 null（缓存态）时退到所选版本自带的轨道。
    // 少了这个回退，缓存态就只有「版本」一段有内容、音轨与字幕两段恒空——而那两段恰是本轮要提前的东西。
    val displayTracks = tracks ?: selectedSource?.tracks
    val audioOptions = displayTracks?.audio?.map { TrackOption(it.id, it.displayName ?: it.language ?: it.id) } ?: emptyList()
    val subtitleOptions = displayTracks?.subtitles?.map {
        TrackOption(
            id = it.id,
            label = it.displayName ?: it.title ?: it.language ?: it.id,
            subtitle = subtitleLanguageCodeSummary(it.language, it.title ?: it.displayName),
        )
    } ?: emptyList()

    val versionLabel = appStringResource(AppStrings.details_track_version)
    val audioLabel = appStringResource(AppStrings.details_track_audio)
    val subtitleLabel = appStringResource(AppStrings.details_track_subtitle)
    val defaultLabel = appStringResource(AppStrings.details_track_default)
    val offLabel = appStringResource(AppStrings.details_track_off)
    val readySegmentCount = (if (sources.isNotEmpty() && selectedSource != null) 1 else 0) +
        (if (audioOptions.isNotEmpty()) 1 else 0) +
        (if (subtitleOptions.isNotEmpty()) 1 else 0)
    // 竖屏或窄宽堆叠态多段平分时改为上下双行（上行字段名、下行选中值），避免每段 ~85dp 宽度把选中值挤掉。
    val stackReadySegments = fillWidth && readySegmentCount > 1

    // Ready 相位的真实分段：仅保留有数据的段（版本需 sources 非空；音轨需有音轨；字幕需有字幕，无字幕时整段隐藏）。
    // 段 lambda 在 RowScope 上下文中执行，weight(1f) 在此处构建后传入段按钮（段按钮自身无 RowScope 接收者）。
    val readySegments: List<@Composable RowScope.() -> Unit> = buildList {
        if (sources.isNotEmpty() && selectedSource != null) {
            add {
                TrackSegmentButton(
                    label = versionLabel,
                    selectedLabel = selectedSource.versionTitle(versionDisplayNames),
                    appDisplayLanguage = appDisplayLanguage,
                    stacked = stackReadySegments,
                    modifier = if (fillWidth) Modifier.weight(1f) else Modifier,
                    // 缓存态只能看不能选（ADR-0057）：标签是真的，但一次选择会写 preferredSourceId
                    // 并影响真实播放，而缓存里的 source id 可能已经不在服务器上。
                    enabled = selectionEnabled,
                ) { onDismiss ->
                    sources.forEach { source ->
                        SourceDropdownItem(
                            source = source,
                            displayName = source.versionTitle(versionDisplayNames),
                            selected = source.id == selectedSource.id,
                            onClick = { onDismiss(); onSelectSource(source.id) },
                        )
                    }
                }
            }
        }
        if (audioOptions.isNotEmpty()) {
            add {
                TrackSegmentButton(
                    label = audioLabel,
                    selectedLabel = audioOptions.firstOrNull { it.id == selectedAudioTrackId }?.label ?: defaultLabel,
                    appDisplayLanguage = appDisplayLanguage,
                    stacked = stackReadySegments,
                    modifier = if (fillWidth) Modifier.weight(1f) else Modifier,
                    enabled = selectionEnabled,
                ) { onDismiss ->
                    audioOptions.forEach { option ->
                        YanamixDropdownMenuItem(
                            text = option.label,
                            selected = option.id == selectedAudioTrackId,
                            onClick = { onDismiss(); onSelectAudioTrack(option.id) },
                        )
                    }
                }
            }
        }
        if (subtitleOptions.isNotEmpty()) {
            add {
                TrackSegmentButton(
                    label = subtitleLabel,
                    selectedLabel = subtitleOptions.firstOrNull { it.id == selectedSubtitleTrackId }?.label
                        ?: if (selectedSubtitleTrackId == null) offLabel else defaultLabel,
                    appDisplayLanguage = appDisplayLanguage,
                    stacked = stackReadySegments,
                    modifier = if (fillWidth) Modifier.weight(1f) else Modifier,
                    enabled = selectionEnabled,
                ) { onDismiss ->
                    YanamixDropdownMenuItem(
                        text = offLabel,
                        selected = selectedSubtitleTrackId == null,
                        onClick = { onDismiss(); onSelectSubtitleTrack(null) },
                    )
                    subtitleOptions.forEach { option ->
                        YanamixDropdownMenuItem(
                            text = option.label,
                            subtitle = option.subtitle,
                            selected = option.id == selectedSubtitleTrackId,
                            onClick = { onDismiss(); onSelectSubtitleTrack(option.id) },
                        )
                    }
                }
            }
        }
    }
    // 有内容却没有任何真实分段：整胶囊不渲染（无版本/音轨/字幕数据）。缓存态同理——
    // 它和 Ready 一样是「有内容」的相位，只是不可选，故共用这条判定。
    if ((phase == CapsulePhase.Ready || phase == CapsulePhase.CachedPreview) && readySegments.isEmpty()) return

    // 实际渲染的分段：Ready / CachedPreview 用真实分段；Loading/Unavailable 用三段固定占位（版本/音轨/字幕），
    // 保持三段结构不变，让 Loading→Ready 在同一 Row 内就地过渡，而不是切换到另一套组件再整块淡入（问题③）。
    // CachedPreview 走真实分段是本轮的要点：缓存已经知道版本 / 音轨 / 字幕是什么，
    // 画占位等于把已知信息藏起来，用户仍旧对着三段转圈。
    val unavailableLabel = appStringResource(AppStrings.details_track_unavailable)
    val segments: List<@Composable RowScope.() -> Unit> = when (phase) {
        CapsulePhase.Ready, CapsulePhase.CachedPreview -> readySegments
        else -> listOf(versionLabel, audioLabel, subtitleLabel).map { label ->
            {
                TrackSegmentButton(
                    label = label,
                    selectedLabel = unavailableLabel,
                    appDisplayLanguage = appDisplayLanguage,
                    stacked = fillWidth,
                    modifier = if (fillWidth) Modifier.weight(1f) else Modifier,
                    enabled = false,
                    loading = phase == CapsulePhase.Loading,
                ) {}
            }
        }
    }

    Row(
        modifier = modifier
            .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
            .heightIn(min = buttonMinHeight)
            .clip(RoundedCornerShape(percent = 50))
            // 主题色实心底：毛玻璃页上不可透明，否则与页底糊成一片。见 capsuleContainerColor。
            .background(capsuleContainerColor())
            .border(
                width = 1.dp,
                color = capsuleOutlineColor(),
                shape = RoundedCornerShape(percent = 50),
            )
            // 内容宽度变化（分段数量变化、内联态文字长度变化）时平滑伸缩（问题①）。
            // 竖屏 fillWidth 时宽度恒为满宽，此处仅对横屏内联的宽度变化生效。
            .animateContentSize(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        segments.forEachIndexed { index, segment ->
            if (index > 0) {
                VerticalDivider(
                    modifier = Modifier.height(24.dp),
                    color = capsuleOutlineColor(),
                )
            }
            segment()
        }
    }
}

/**
 * 选轨胶囊 / 版本标签的实心底色：中性 surface 往 secondaryContainer 挪一小段。
 *
 * 直接用 secondaryContainer 会得到一整块饱和色（深色态 0xFF233A6A 是中蓝），压在页底上过重、
 * 抢掉同行播放按钮的主次层级。但退回纯 surface 又几乎不跟随主题——surface 深色态是固定灰蓝，
 * 浅色态仅染 3% primary（resolveColorScheme 的 adjustLightSidebar）。
 *
 * 故以 surface 为基底、向 secondaryContainer 插值 [CapsuleTonalStrength]：明度仍贴近页底一侧，
 * 只带上主题色相。取 secondary 系而非 primary 系，是把 primary / primaryContainer
 * 留给播放按钮及其进度段的语义。
 */
@Composable
internal fun capsuleContainerColor(): Color = lerp(
    MaterialTheme.colorScheme.surface,
    MaterialTheme.colorScheme.secondaryContainer,
    CapsuleTonalStrength,
)

/**
 * 选轨胶囊 / 版本标签的描边与分隔线色：沿用中性的 outlineVariant。
 *
 * 底色只带 [CapsuleTonalStrength] 这一点色相、明度仍在 surface 档，故 surface 系的
 * outlineVariant 与它的关系与改色前一致，不需要换成 secondary 系。
 */
@Composable
internal fun capsuleOutlineColor(): Color = MaterialTheme.colorScheme.outlineVariant

/**
 * 胶囊中的单段按钮：横屏内联或单段时单行显示按语言格式化的「label + selectedLabel」，
 * 竖屏多段平分（[stacked]=true）时改为上下双行以保证选中值在窄屏可读；点击弹出 [dropdown] 内容。
 * [modifier] 由调用方在 RowScope 中构建（fillWidth 时传 weight(1f) 均分宽度，否则按内容宽度）。
 */
@Composable
private fun TrackSegmentButton(
    label: String,
    selectedLabel: String,
    appDisplayLanguage: AppDisplayLanguage,
    stacked: Boolean = false,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    dropdown: @Composable (onDismiss: () -> Unit) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val horizontalPadding = if (stacked) spacingS else spacingM
    val expandedState = appStringResource(AppStrings.a11y_state_expanded)
    val collapsedState = appStringResource(AppStrings.a11y_state_collapsed)
    val loadingState = appStringResource(AppStrings.a11y_state_loading)
    Box(
        modifier = modifier
            .heightIn(min = buttonMinHeight)
            .clickable(enabled = enabled, role = Role.DropdownList) { expanded = true }
            .semantics {
                if (loading) {
                    contentDescription = label
                    stateDescription = loadingState
                } else {
                    stateDescription = if (expanded) expandedState else collapsedState
                }
            }
            .padding(horizontal = horizontalPadding, vertical = spacingXS),
        contentAlignment = Alignment.Center,
    ) {
        // Loading↔文字、以及文字内容变化都在段内 crossfade：spinner→文字不闪切，选中标签变化平滑淡换（问题①③）。
        // key 用 loading + 完整文案，任一变化即触发一次淡入淡出；宽度伸缩交给外层 Row 的 animateContentSize。
        val formattedText = formatTrackSegmentLabel(label, selectedLabel, appDisplayLanguage)
        val content = if (loading) null else formattedText
        AnimatedContent(
            targetState = content,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "trackSegmentContent",
        ) { text ->
            if (text == null) {
                CircularProgressIndicator(
                    modifier = Modifier.width(18.dp).height(18.dp),
                    strokeWidth = 2.dp,
                )
            } else if (stacked) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = selectedLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        YanamixDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            // 函数类型调用不能用命名参数，按位置传 onDismiss（= 关闭本段下拉）。
            dropdown { expanded = false }
        }
    }
}

internal fun formatTrackSegmentLabel(
    label: String,
    selectedLabel: String,
    appDisplayLanguage: AppDisplayLanguage,
): String = when (appDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese,
    AppDisplayLanguage.TraditionalChinese,
    AppDisplayLanguage.Japanese,
    -> "$label：$selectedLabel"

    else -> "$label: $selectedLabel"
}

@Composable
private fun SourceDropdownItem(
    source: MediaSourceInfo,
    displayName: String,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val tags = source.versionTags()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = spacingL, vertical = spacingS),
    ) {
        Text(
            text = displayName,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (tags.isNotEmpty()) {
            Spacer(Modifier.height(spacingXS))
            Row(horizontalArrangement = Arrangement.spacedBy(spacingXS)) {
                tags.forEach { tag -> SourceTag(tag) }
            }
        }
    }
}

/**
 * 保留行高的版本标签行：即使 source 为空或无标签（切集加载态 sources 尚未就绪），也用一枚不可见占位标签
 * 保留同等行高，防止未加载时下方简介上移侵占标签行位置（问题②）。占位用真实 [SourceTag] 渲染后 alpha 置零，
 * 行高随字体/密度自动适配，不硬编码 dp。竖屏与横屏（简介统一在动作块下方）均调用此版本。
 */
@Composable
internal fun ReservedSourceTagRow(source: MediaSourceInfo?) {
    val tags = source?.versionTags().orEmpty()
    Row(
        modifier = Modifier
            .horizontalScroll(rememberScrollState())
            .padding(top = spacingXS),
        horizontalArrangement = Arrangement.spacedBy(spacingXS),
    ) {
        if (tags.isEmpty()) {
            Box(Modifier.alpha(0f).clearAndSetSemantics {}) { SourceTag(" ") }
        } else {
            tags.forEach { tag -> SourceTag(tag) }
        }
    }
}

@Composable
private fun SourceTag(text: String) {
    val shape = RoundedCornerShape(spacingXS)
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        // 次要信息用 onSurfaceVariant：它不是「半透明的 onSurface」，而是另一档仍保持高对比度的色调
        // （深色 0xFFC4C6D0 / 浅色 0xFF44474F）。底色只带 CapsuleTonalStrength 那点色相、仍属 surface
        // 家族，故 surface 系的配对色依然成立且对比度充足。
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier
            // 主题色实心底：与选轨胶囊同源（见 capsuleContainerColor），毛玻璃页上保持可读、不透底。
            // 版本标签紧贴在胶囊下方、同属一组信息，两者底色必须同源，否则换主题时一处变色一处不变、
            // 或着色浓度不一致。
            .background(
                color = capsuleContainerColor(),
                shape = shape,
            )
            .border(
                width = 1.dp,
                color = capsuleOutlineColor(),
                shape = shape,
            )
            .padding(horizontal = spacingS, vertical = 2.dp),
    )
}
