package me.paxton.yanamix.feature.details

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.time.Instant
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.focusHighlight
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.platform.api.system.formatLocalDateTime
import me.paxton.yanamix.videoplayer.api.MediaSourceInfo
import me.paxton.yanamix.ui.mediaselect.versionTitle

/**
 * 媒体信息栏：列出选轨器中的全部版本。当前选中版本置顶，其余保持原相对顺序。
 * 每个版本：清洗后的主标题、容器/大小/添加时间副行，再接既有逐轨横向卡片。
 */
@Composable
internal fun MediaInfoSection(
    sources: List<MediaSourceInfo>,
    selectedSourceId: String?,
    versionDisplayNames: Map<String, String>,
    dateCreated: Instant?,
    appDisplayLanguage: AppDisplayLanguage,
    titleModifier: Modifier,
    railContentPadding: PaddingValues,
) {
    val orderedSources = orderedMediaInfoSources(sources, selectedSourceId)
    if (orderedSources.isEmpty()) return

    SectionTitle(mediaInfoLabel(appDisplayLanguage, MediaInfoKey.SectionTitle), modifier = titleModifier)
    Spacer(Modifier.height(spacingS))

    val formattedDateAdded = dateCreated?.let(::formatDateAdded)
    orderedSources.forEachIndexed { index, source ->
        if (index > 0) Spacer(Modifier.height(spacingL))
        MediaInfoVersionBlock(
            source = source,
            displayName = source.versionTitle(versionDisplayNames),
            formattedDateAdded = formattedDateAdded,
            appDisplayLanguage = appDisplayLanguage,
            titleModifier = titleModifier,
            railContentPadding = railContentPadding,
        )
    }
}

@Composable
private fun MediaInfoVersionBlock(
    source: MediaSourceInfo,
    displayName: String,
    formattedDateAdded: String?,
    appDisplayLanguage: AppDisplayLanguage,
    titleModifier: Modifier,
    railContentPadding: PaddingValues,
) {
    val titleColor = detailsNeutralForeground()
    Text(
        text = displayName,
        style = MaterialTheme.typography.titleSmall,
        color = titleColor,
        modifier = titleModifier,
    )
    val metaLine = mediaInfoMetaLine(
        container = source.container,
        formattedSize = source.sizeBytes?.let(::formatSize),
        formattedDateAdded = formattedDateAdded,
    )
    if (metaLine != null) {
        Text(
            text = metaLine,
            style = MaterialTheme.typography.bodySmall,
            color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
            modifier = titleModifier.padding(top = spacingXS),
        )
    }

    val cards = buildTrackCards(source, appDisplayLanguage)
    if (cards.isNotEmpty()) {
        Spacer(Modifier.height(spacingM))
        FixedMaxHeightTrackRail(
            cards = cards,
            contentPadding = railContentPadding,
            cardWidth = 200.dp,
            horizontalSpacing = spacingM,
            railModifier = Modifier.fillMaxWidth(),
        )
    }
}

private enum class TrackInfoCardType { Video, Audio, Subtitle }

// 轨道类型图标：视频用胶片、音频用音符、字幕用字幕条，与卡片头部文字呼应。
private fun trackIcon(type: TrackInfoCardType): ImageVector = when (type) {
    TrackInfoCardType.Video -> Icons.Filled.Movie
    TrackInfoCardType.Audio -> Icons.Filled.MusicNote
    TrackInfoCardType.Subtitle -> Icons.Filled.Subtitles
}

private data class TrackInfoCard(
    val key: String,
    val type: TrackInfoCardType,
    val header: String,
    val fields: List<Pair<String, String>>,
)

private fun buildTrackCards(
    source: MediaSourceInfo,
    appDisplayLanguage: AppDisplayLanguage,
): List<TrackInfoCard> = buildList {
    source.tracks.video.forEachIndexed { index, track ->
        add(
            TrackInfoCard(
                key = "${source.id}-video-${track.id}",
                type = TrackInfoCardType.Video,
                header = "${mediaInfoLabel(appDisplayLanguage, MediaInfoKey.TrackVideo)} #${index + 1}",
                fields = buildTrackFields(appDisplayLanguage) {
                    // 标题类（标题 / 名称）优先，便于一眼识别轨道。
                    text(MediaInfoKey.FieldTitle, track.title)
                    text(MediaInfoKey.FieldDisplayName, track.displayName)
                    text(MediaInfoKey.FieldCodec, track.codec)
                    text(MediaInfoKey.FieldProfile, track.profile)
                    number(MediaInfoKey.FieldLevel, track.level)
                    text(MediaInfoKey.FieldLanguage, track.language)
                    if (track.width != null && track.height != null) {
                        put(MediaInfoKey.FieldResolution, "${track.width}x${track.height}")
                    }
                    text(MediaInfoKey.FieldAspectRatio, track.aspectRatio)
                    text(MediaInfoKey.FieldPixelFormat, track.pixelFormat)
                    int(MediaInfoKey.FieldBitDepth, track.bitDepth)
                    text(MediaInfoKey.FieldVideoRange, track.videoRange)
                    text(MediaInfoKey.FieldVideoRangeType, track.videoRangeType)
                    text(MediaInfoKey.FieldColorSpace, track.colorSpace)
                    text(MediaInfoKey.FieldColorTransfer, track.colorTransfer)
                    text(MediaInfoKey.FieldColorPrimaries, track.colorPrimaries)
                    number(MediaInfoKey.FieldFrameRate, track.frameRate)
                    int(MediaInfoKey.FieldRefFrames, track.refFrames)
                    if (track.isAvc) flag(MediaInfoKey.FieldIsAvc)
                    if (track.isInterlaced) flag(MediaInfoKey.FieldIsInterlaced)
                    track.bitrate?.let { put(MediaInfoKey.FieldBitrate, formatBitrate(it)) }
                },
            ),
        )
    }
    source.tracks.audio.forEachIndexed { index, track ->
        add(
            TrackInfoCard(
                key = "${source.id}-audio-${track.id}",
                type = TrackInfoCardType.Audio,
                header = "${mediaInfoLabel(appDisplayLanguage, MediaInfoKey.TrackAudio)} #${index + 1}",
                fields = buildTrackFields(appDisplayLanguage) {
                    text(MediaInfoKey.FieldDisplayName, track.displayName)
                    text(MediaInfoKey.FieldCodec, track.codec)
                    text(MediaInfoKey.FieldProfile, track.profile)
                    number(MediaInfoKey.FieldLevel, track.level)
                    int(MediaInfoKey.FieldBitDepth, track.bitDepth)
                    text(MediaInfoKey.FieldLanguage, track.language)
                    int(MediaInfoKey.FieldChannels, track.channels)
                    text(MediaInfoKey.FieldChannelLayout, track.channelLayout)
                    int(MediaInfoKey.FieldSampleRate, track.sampleRate)
                    track.bitrate?.let { put(MediaInfoKey.FieldBitrate, formatBitrate(it)) }
                    if (track.isDefault) flag(MediaInfoKey.FieldDefault)
                },
            ),
        )
    }
    source.tracks.subtitles.forEachIndexed { index, track ->
        add(
            TrackInfoCard(
                key = "${source.id}-subtitle-${track.id}",
                type = TrackInfoCardType.Subtitle,
                header = "${mediaInfoLabel(appDisplayLanguage, MediaInfoKey.TrackSubtitle)} #${index + 1}",
                fields = buildTrackFields(appDisplayLanguage) {
                    text(MediaInfoKey.FieldTitle, track.title)
                    text(MediaInfoKey.FieldDisplayName, track.displayName)
                    text(MediaInfoKey.FieldCodec, track.codec)
                    text(MediaInfoKey.FieldLanguage, track.language)
                    if (track.isForced) flag(MediaInfoKey.FieldForced)
                    if (track.isExternal) flag(MediaInfoKey.FieldExternal)
                    if (track.isDefault) flag(MediaInfoKey.FieldDefault)
                },
            ),
        )
    }
}

// 轨道字段收集器：只收非空字段，键为已本地化的标签，值保留原样。
private class TrackFieldBuilder(private val appDisplayLanguage: AppDisplayLanguage) {
    val fields = mutableListOf<Pair<String, String>>()
    fun put(key: MediaInfoKey, value: String) {
        fields.add(mediaInfoLabel(appDisplayLanguage, key) to value)
    }
    fun text(key: MediaInfoKey, value: String?) {
        value?.takeIf { it.isNotBlank() }?.let { put(key, it) }
    }
    fun number(key: MediaInfoKey, value: Double?) {
        value?.let { put(key, formatNumber(it)) }
    }
    fun int(key: MediaInfoKey, value: Int?) {
        value?.let { put(key, it.toString()) }
    }
    fun flag(key: MediaInfoKey) {
        fields.add(mediaInfoLabel(appDisplayLanguage, key) to mediaInfoLabel(appDisplayLanguage, MediaInfoKey.ValueYes))
    }
}

private fun buildTrackFields(
    appDisplayLanguage: AppDisplayLanguage,
    block: TrackFieldBuilder.() -> Unit,
): List<Pair<String, String>> = TrackFieldBuilder(appDisplayLanguage).apply(block).fields

/**
 * 逐轨信息卡片：纯展示，无点击。悬停/焦点时整卡缩放（graphicsLayer scale），带背景与描边。
 * 卡片宽度固定、高度随字段数自适应，rail 中形成不等高布局。
 */
@Composable
private fun TrackInfoCard(card: TrackInfoCard, cardWidth: Dp) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHighlighted = isHovered || isFocused
    val scale by animateFloatAsState(
        targetValue = if (isHighlighted) 1.04f else 1f,
        animationSpec = spring(),
        label = "trackCardScale",
    )
    val shape = RoundedCornerShape(cornerRadiusM)
    // 本卡有不透明 surfaceVariant 实底（见下方 background），文字并不压在毛玻璃背景上，
    // 故**刻意**保留主题极性判定，不接 isNeutralPageForegroundLight（ADR-0050 §5 排除项）。
    val isDarkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val headerTextColor = if (isDarkTheme) Color.White else Color.Black
    val valueTextColor = if (isDarkTheme) Color.White else Color.Black
    Column(
        modifier = Modifier
            .width(cardWidth)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(
                if (isHighlighted) MaterialTheme.colorScheme.focusHighlight else MaterialTheme.colorScheme.surfaceVariant,
            )
            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), shape)
            .hoverable(interactionSource)
            .focusable(interactionSource = interactionSource)
            .padding(spacingM),
        verticalArrangement = Arrangement.spacedBy(spacingXS),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacingXS)) {
            Icon(
                imageVector = trackIcon(card.type),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = card.header,
                style = MaterialTheme.typography.labelLarge,
                color = headerTextColor,
                fontWeight = FontWeight.Bold,
            )
        }
        if (card.fields.isNotEmpty()) {
            TrackFieldTable(
                fields = card.fields,
                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                valueColor = valueTextColor,
                textStyle = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

/**
 * 逐轨卡片字段表：字段名按本卡最长标签定列宽并右对齐，内容从同一 x 起排。
 * 避免「标题：」「动态范围类型：」长短不一把内容列挤乱。
 */
@Composable
private fun TrackFieldTable(
    fields: List<Pair<String, String>>,
    labelColor: Color,
    valueColor: Color,
    textStyle: TextStyle,
) {
    val spacingPx = with(LocalDensity.current) { spacingXS.roundToPx() }
    Layout(
        content = {
            fields.forEach { (label, value) ->
                Text(
                    text = "$label：",
                    style = textStyle,
                    color = labelColor,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                )
                Text(
                    text = value,
                    style = textStyle,
                    color = valueColor,
                )
            }
        },
    ) { measurables, constraints ->
        if (measurables.isEmpty()) {
            return@Layout layout(0, 0) {}
        }
        val pairs = measurables.chunked(2)
        val labelColumnWidth = trackFieldLabelColumnWidth(
            labelIntrinsicWidths = pairs.map { it[0].maxIntrinsicWidth(Constraints.Infinity) },
            maxWidth = constraints.maxWidth,
        )
        val valueX = trackFieldValueColumnX(labelColumnWidth, spacingPx)
        val valueMaxWidth = (constraints.maxWidth - valueX).coerceAtLeast(0)
        val rows = pairs.map { (labelMeasurable, valueMeasurable) ->
            val labelPlaceable = labelMeasurable.measure(
                Constraints(minWidth = labelColumnWidth, maxWidth = labelColumnWidth),
            )
            val valuePlaceable = valueMeasurable.measure(
                Constraints(maxWidth = valueMaxWidth),
            )
            labelPlaceable to valuePlaceable
        }
        val contentWidth = valueX + (rows.maxOfOrNull { it.second.width } ?: 0)
        val width = when {
            constraints.hasBoundedWidth -> constraints.maxWidth
            else -> contentWidth.coerceIn(constraints.minWidth, constraints.maxWidth)
        }
        var y = 0
        val ys = IntArray(rows.size)
        rows.forEachIndexed { index, (label, value) ->
            ys[index] = y
            y += maxOf(label.height, value.height) + spacingPx
        }
        val height = (y - spacingPx).coerceAtLeast(0)
        layout(width, height) {
            rows.forEachIndexed { index, (label, value) ->
                label.place(0, ys[index])
                value.place(valueX, ys[index])
            }
        }
    }
}

/**
 * 固定行高到最长卡片的逐轨 rail。
 *
 * 用 SubcomposeLayout 把每张卡片在固定宽度、无高度上限的约束下「预量」一次，取所有卡片高度的最大值，
 * 再用该最大值固定 LazyRow 行高。这样长卡片滚入/滚出时不会撑动 rail 渲染区域（高度恒定），
 * 短卡片在固定行高内顶对齐、下方留空，保留「不等高」外观。
 *
 * 预量阶段把每张卡片 subcompose 一次仅为读高度，LazyRow 中真正组合渲染的卡片是另一组实例，
 * 因此每张卡片最终组合两次（一次量高度、一次渲染）。逐轨卡片数量很少（一个源一到十几条），
 * 双倍组合代价可忽略，换来 rail 高度恒定、滚动不抖动，符合需求。
 */
@Composable
private fun FixedMaxHeightTrackRail(
    cards: List<TrackInfoCard>,
    contentPadding: PaddingValues,
    cardWidth: Dp,
    horizontalSpacing: Dp,
    railModifier: Modifier,
) {
    val cardWidthPx = with(LocalDensity.current) { cardWidth.roundToPx() }
    val horizontalSpacingPx = with(LocalDensity.current) { horizontalSpacing.roundToPx() }
    val startPaddingPx = with(LocalDensity.current) { contentPadding.calculateStartPadding(LayoutDirection.Ltr).roundToPx() }
    val endPaddingPx = with(LocalDensity.current) { contentPadding.calculateEndPadding(LayoutDirection.Ltr).roundToPx() }

    SubcomposeLayout(modifier = railModifier) { constraints ->
        // 可用宽度：去掉左右内容内边距，得到 LazyRow 的实际可用宽度。
        val availableWidth = (constraints.maxWidth - startPaddingPx - endPaddingPx).coerceAtLeast(0)
        // 预量约束：卡片宽度固定，高度不限（maxHeight = Constraints.Infinity），测得每张卡片自然高度。
        val cardMeasureConstraints = Constraints(
            maxWidth = cardWidthPx,
            maxHeight = Constraints.Infinity,
        )
        // subcompose 每张卡片一次仅为读高度；slot indices 与 cards 下标一一对应。
        var maxHeightPx = 0
        cards.forEachIndexed { index, card ->
            val measurable = subcompose(index) { TrackInfoCard(card = card, cardWidth = cardWidth) }.single()
            val placeable = measurable.measure(cardMeasureConstraints)
            if (placeable.height > maxHeightPx) maxHeightPx = placeable.height
        }
        maxHeightPx = maxHeightPx.coerceAtLeast(0)

        // 用最大高度固定 LazyRow 行高。LazyRow 子项的纵向可用高度与 row 一致（不再随当前可见项纠缠）。
        val rowConstraints = Constraints(
            maxWidth = constraints.maxWidth,
            maxHeight = maxHeightPx.coerceAtLeast(1),
        )
        val rowPlaceable = subcompose(cards.size) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
                verticalAlignment = Alignment.Top,
                contentPadding = contentPadding,
            ) {
                items(cards, key = { it.key }) { card ->
                    TrackInfoCard(card = card, cardWidth = cardWidth)
                }
            }
        }.single().measure(rowConstraints)

        layout(constraints.maxWidth, maxHeightPx) {
            rowPlaceable.place(0, 0)
        }
    }
}

private enum class MediaInfoKey {
    SectionTitle, FileName, DateAdded, Container, Size, Duration,
    TrackVideo, TrackAudio, TrackSubtitle,
    FieldTitle, FieldDisplayName, FieldCodec, FieldLanguage, FieldResolution,
    FieldVideoRange, FieldVideoRangeType, FieldBitrate, FieldChannels, FieldChannelLayout,
    FieldSampleRate, FieldProfile, FieldLevel, FieldBitDepth, FieldAspectRatio, FieldPixelFormat,
    FieldColorSpace, FieldColorTransfer, FieldColorPrimaries, FieldFrameRate,
    FieldIsAvc, FieldIsInterlaced, FieldRefFrames,
    FieldDefault, FieldForced, FieldExternal,
    ValueYes,
}

// 媒体信息栏所有用户可见标签，经 AppDisplayLanguage 分支提供（当前锁定简中，else 英文回退），
// 为后续多语言解锁预留唯一入口，与 toCreditCategoryLabel / watchedToggleContentDescription 同构。
private fun mediaInfoLabel(appDisplayLanguage: AppDisplayLanguage, key: MediaInfoKey): String =
    when (appDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> when (key) {
            MediaInfoKey.SectionTitle -> "媒体信息"
            MediaInfoKey.FileName -> "视频文件名"
            MediaInfoKey.DateAdded -> "添加日期"
            MediaInfoKey.Container -> "容器格式"
            MediaInfoKey.Size -> "大小"
            MediaInfoKey.Duration -> "时长"
            MediaInfoKey.TrackVideo -> "视频"
            MediaInfoKey.TrackAudio -> "音频"
            MediaInfoKey.TrackSubtitle -> "字幕"
            MediaInfoKey.FieldTitle -> "标题"
            MediaInfoKey.FieldDisplayName -> "名称"
            MediaInfoKey.FieldCodec -> "编解码"
            MediaInfoKey.FieldLanguage -> "语言"
            MediaInfoKey.FieldResolution -> "分辨率"
            MediaInfoKey.FieldVideoRange -> "动态范围"
            MediaInfoKey.FieldVideoRangeType -> "动态范围类型"
            MediaInfoKey.FieldBitrate -> "比特率"
            MediaInfoKey.FieldChannels -> "声道数"
            MediaInfoKey.FieldChannelLayout -> "声道布局"
            MediaInfoKey.FieldSampleRate -> "采样率"
            MediaInfoKey.FieldProfile -> "编码配置"
            MediaInfoKey.FieldLevel -> "级别"
            MediaInfoKey.FieldBitDepth -> "位深"
            MediaInfoKey.FieldAspectRatio -> "宽高比"
            MediaInfoKey.FieldPixelFormat -> "像素格式"
            MediaInfoKey.FieldColorSpace -> "色彩空间"
            MediaInfoKey.FieldColorTransfer -> "色彩传输"
            MediaInfoKey.FieldColorPrimaries -> "色彩原色"
            MediaInfoKey.FieldFrameRate -> "帧率"
            MediaInfoKey.FieldIsAvc -> "AVC"
            MediaInfoKey.FieldIsInterlaced -> "隔行扫描"
            MediaInfoKey.FieldRefFrames -> "参考帧"
            MediaInfoKey.FieldDefault -> "默认"
            MediaInfoKey.FieldForced -> "强制"
            MediaInfoKey.FieldExternal -> "外挂"
            MediaInfoKey.ValueYes -> "是"
        }
        else -> when (key) {
            MediaInfoKey.SectionTitle -> "Media info"
            MediaInfoKey.FileName -> "File name"
            MediaInfoKey.DateAdded -> "Date added"
            MediaInfoKey.Container -> "Container"
            MediaInfoKey.Size -> "Size"
            MediaInfoKey.Duration -> "Duration"
            MediaInfoKey.TrackVideo -> "Video"
            MediaInfoKey.TrackAudio -> "Audio"
            MediaInfoKey.TrackSubtitle -> "Subtitle"
            MediaInfoKey.FieldTitle -> "Title"
            MediaInfoKey.FieldDisplayName -> "Name"
            MediaInfoKey.FieldCodec -> "Codec"
            MediaInfoKey.FieldLanguage -> "Language"
            MediaInfoKey.FieldResolution -> "Resolution"
            MediaInfoKey.FieldVideoRange -> "Dynamic range"
            MediaInfoKey.FieldVideoRangeType -> "HDR type"
            MediaInfoKey.FieldBitrate -> "Bitrate"
            MediaInfoKey.FieldChannels -> "Channels"
            MediaInfoKey.FieldChannelLayout -> "Channel layout"
            MediaInfoKey.FieldSampleRate -> "Sample rate"
            MediaInfoKey.FieldProfile -> "Profile"
            MediaInfoKey.FieldLevel -> "Level"
            MediaInfoKey.FieldBitDepth -> "Bit depth"
            MediaInfoKey.FieldAspectRatio -> "Aspect ratio"
            MediaInfoKey.FieldPixelFormat -> "Pixel format"
            MediaInfoKey.FieldColorSpace -> "Color space"
            MediaInfoKey.FieldColorTransfer -> "Color transfer"
            MediaInfoKey.FieldColorPrimaries -> "Color primaries"
            MediaInfoKey.FieldFrameRate -> "Frame rate"
            MediaInfoKey.FieldIsAvc -> "AVC"
            MediaInfoKey.FieldIsInterlaced -> "Interlaced"
            MediaInfoKey.FieldRefFrames -> "Ref frames"
            MediaInfoKey.FieldDefault -> "Default"
            MediaInfoKey.FieldForced -> "Forced"
            MediaInfoKey.FieldExternal -> "External"
            MediaInfoKey.ValueYes -> "Yes"
        }
    }

// 大小：字节 → 人类可读 GB/MB/KB，保留两位小数（GB）/一位（MB）。1024 进制。
private fun formatSize(bytes: Long): String {
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> "${roundTo(gb, 2)} GB"
        mb >= 1.0 -> "${roundTo(mb, 1)} MB"
        kb >= 1.0 -> "${roundTo(kb, 0)} KB"
        else -> "$bytes B"
    }
}

// 比特率：bps → kbps（整数）。与 buildTags 中 "${it / 1000} kbps" 保持一致口径。
internal fun formatBitrate(bitrate: Long): String = "${bitrate / 1000} kbps"

// 数值型字段（级别 / 帧率等）：整数去掉 ".0" 尾巴，非整数保留原值。不做四舍五入、不截断。
internal fun formatNumber(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()

// 添加日期：Emby DateCreated 是 UTC 时间，必须按用户当前系统时区展示，否则小时会与本地时间错位。
// 走平台 expect/actual（formatLocalDateTime）做 UTC→本地时区换算并格式化为「年-月-日 时:分:秒」，
// 失败（无法解析）返回 null，由调用方按缺失处理——不伪造时间、不静默吞错。
private fun formatDateAdded(instant: Instant): String? = instant.formatLocalDateTime()

private fun roundTo(value: Double, decimals: Int): String {
    var factor = 1.0
    repeat(decimals) { factor *= 10 }
    val rounded = kotlin.math.round(value * factor) / factor
    return if (decimals == 0) rounded.toLong().toString() else rounded.toString()
}
