package me.paxton.yanamix.feature.details

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ImageNotSupported
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.paxton.yanamix.domain.aggregation.MatchConfidence
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.ImageTransitionPolicy
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.cardTitleFontWeight
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.iconSizeSmall
import me.paxton.yanamix.ui.foundation.theme.pageForegroundPairColor
import me.paxton.yanamix.ui.foundation.theme.posterHeight
import me.paxton.yanamix.ui.foundation.theme.posterWidth
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

/**
 * 「其他服务器上的同一部」卡片区（ADR-0042 聚合模式 surface 4）。
 *
 * - [CrossServerMatchState.Hidden]：聚合模式关闭，整栏不渲染（唯一隐藏入口）。
 * - [CrossServerMatchState.Idle]：聚合模式开启但用户本次访问还没要过，渲染查找按钮（ADR-0055）。
 * - [CrossServerMatchState.Loading]：服务器清单尚未建立时显示整栏占位。
 * - [CrossServerMatchState.Ready]：完整服务器骨架已建立，每张卡独立展示 Match / Loading / Missing / Degraded / NotFound；
 *   弱键命中（[MatchConfidence.Weak]）标「可能是」；按 Match → Loading → Missing → Degraded → NotFound 稳定分组。
 * - [CrossServerMatchState.Error]：显式暴露领域层原因，不伪造成功、不静默吞没；同时给出重试按钮
 *   （查找已改为显式触发，失败后没有自动重来的那一趟）。
 */
@Composable
internal fun CrossServerSection(
    state: CrossServerMatchState,
    appDisplayLanguage: AppDisplayLanguage,
    onMatchClick: (MediaRef) -> Unit,
    onPartitionRetry: (ServerProfile) -> Unit,
    onFindSameMedia: () -> Unit,
    titleModifier: Modifier = Modifier,
    railContentPadding: PaddingValues,
) {
    if (state is CrossServerMatchState.Hidden) return
    val strings = crossServerStrings(appDisplayLanguage)
    Spacer(Modifier.height(spacingL))
    SectionTitle(strings.sectionTitle, modifier = titleModifier)
    Spacer(Modifier.height(spacingS))
    when (state) {
        CrossServerMatchState.Hidden -> Unit
        // 未发起：只画一句说明 + 一个按钮，零请求。这一栏在页面下部，用户不点就不为它付任何代价。
        CrossServerMatchState.Idle -> Column(modifier = titleModifier) {
            Text(
                text = strings.idleHint,
                style = MaterialTheme.typography.bodySmall,
                // 直接压在 hero 图 / 毛玻璃页面背景上，按真实背景对比度自适应（ADR-0050）。
                color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
            )
            Spacer(Modifier.height(spacingS))
            CrossServerLookupButton(label = strings.findAcrossServers, onClick = onFindSameMedia)
        }
        CrossServerMatchState.Loading -> LoadingState(message = strings.loading)
        is CrossServerMatchState.Error -> {
            // 深 / 浅成对错误色不适用反黑白，只把明暗判定输入换成真实页面背景（ADR-0050）。
            val errorColor = pageForegroundPairColor(
                whenForegroundLight = Color(0xFFFFB4AB),
                whenForegroundDark = Color(0xFFB3261E),
            )
            Column(modifier = titleModifier) {
                Text(
                    text = strings.error(state.message),
                    style = MaterialTheme.typography.bodySmall,
                    color = errorColor,
                )
                Spacer(Modifier.height(spacingS))
                CrossServerLookupButton(label = strings.retry, onClick = onFindSameMedia)
            }
        }
        is CrossServerMatchState.Ready -> {
            if (state.singleServerFallback) {
                Text(
                    text = strings.singleServerFallback,
                    style = MaterialTheme.typography.bodySmall,
                    // 直接压在 hero 图 / 毛玻璃页面背景上，按真实背景对比度自适应（ADR-0050）。
                    color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
                    modifier = titleModifier,
                )
                Spacer(Modifier.height(spacingS))
            }
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(spacingM),
                contentPadding = railContentPadding,
            ) {
                items(state.orderedPartitions, key = { it.server.id.value }) { partition ->
                    CrossServerPartitionCard(
                        partition = partition,
                        evaluationState = state.episodeEvaluation,
                        appDisplayLanguage = appDisplayLanguage,
                        strings = strings,
                        onRetry = { onPartitionRetry(partition.server) },
                        onMatchClick = onMatchClick,
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
    }
}

@Composable
private fun CrossServerPartitionCard(
    partition: ServerPartition<MediaMatch>,
    evaluationState: CrossServerEpisodeEvaluationState,
    appDisplayLanguage: AppDisplayLanguage,
    strings: CrossServerStrings,
    onRetry: () -> Unit,
    onMatchClick: (MediaRef) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .width(posterWidth + cardHighlightPadding * 2)
            .height(posterHeight + cardHighlightPadding * 2),
        contentAlignment = Alignment.Center,
    ) {
        val cardState = partition.crossServerCardState(evaluationState)
        AnimatedContent(
            targetState = cardState,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
            label = "crossServerPartitionCard",
        ) { displayedState ->
            val match = partition.items.firstOrNull()
            if (displayedState == CrossServerCardState.Match && match != null) {
                CrossServerMatchCard(
                    match = match,
                    evaluationState = evaluationState,
                    appDisplayLanguage = appDisplayLanguage,
                    strings = strings,
                    // 当前服务器自身不可点（已在此详情页），其余命中点击导航到对应服务器的详情。
                    onClick = if (match.isCurrentServer) null else { { onMatchClick(match.ref) } },
                )
            } else {
                CrossServerStatusCard(
                    server = partition.server,
                    cardState = displayedState,
                    message = crossServerStatusMessage(
                        partition = partition,
                        cardState = displayedState,
                        evaluationState = evaluationState,
                        appDisplayLanguage = appDisplayLanguage,
                        strings = strings,
                    ),
                    strings = strings,
                    onRetry = onRetry,
                )
            }
        }
    }
}

@Composable
private fun CrossServerStatusCard(
    server: ServerProfile,
    cardState: CrossServerCardState,
    message: String,
    strings: CrossServerStrings,
    onRetry: () -> Unit,
) {
    Box(
        modifier = Modifier
            .width(posterWidth + cardHighlightPadding * 2)
            .height(posterHeight + cardHighlightPadding * 2),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(posterWidth)
                .height(posterHeight)
                .clip(RoundedCornerShape(cornerRadiusM))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(cornerRadiusM))
                .padding(spacingM),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = server.name.ifBlank { server.baseUrl },
                    style = MaterialTheme.typography.titleMedium,
                    // 与 CrossServerMatchCard 同为「跨服务器」卡的一种状态，主标题字重必须同口径，
                    // 否则同一 rail 内加载态与命中态的服务器名会粗细不一（见 cardTitleFontWeight）。
                    fontWeight = cardTitleFontWeight,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    when (cardState) {
                        CrossServerCardState.Loading -> {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(spacingS),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                                Text(
                                    text = message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                        CrossServerCardState.Missing,
                        CrossServerCardState.Degraded,
                        CrossServerCardState.NotFound,
                        -> {
                            val toneColor = if (cardState == CrossServerCardState.Degraded) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Box(
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = crossServerTerminalIcon(cardState),
                                        contentDescription = null,
                                        modifier = Modifier.size(36.dp),
                                        tint = toneColor,
                                    )
                                }
                                Box(
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                    contentAlignment = Alignment.TopCenter,
                                ) {
                                    Text(
                                        text = message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = toneColor,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                                YanamixIconButton(
                                    onClick = onRetry,
                                    contentDescription = strings.retry,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = null,
                                    )
                                }
                            }
                        }
                        CrossServerCardState.Match -> Unit
                    }
                }
            }
        }
    }
}

private fun crossServerTerminalIcon(cardState: CrossServerCardState): ImageVector = when (cardState) {
    CrossServerCardState.Missing -> Icons.Default.ImageNotSupported
    CrossServerCardState.Degraded -> Icons.Default.Error
    CrossServerCardState.NotFound -> Icons.Default.SearchOff
    CrossServerCardState.Match,
    CrossServerCardState.Loading,
    -> error("Terminal cross-server card expected")
}

private fun crossServerStatusMessage(
    partition: ServerPartition<MediaMatch>,
    cardState: CrossServerCardState,
    evaluationState: CrossServerEpisodeEvaluationState,
    appDisplayLanguage: AppDisplayLanguage,
    strings: CrossServerStrings,
): String = when (cardState) {
    // 下面 Match / Loading-under-Degraded / items 落空三处，在「一致快照」里都不可能与 cardState 组合出现
    // （crossServerCardState 的投影保证：status==Loading 必投 Loading，Degraded 仅来自 Degraded/Success）。
    // 唯一触发路径是 AnimatedContent 正在淡出的**旧帧**：重试把 partition.status 翻回 Loading 后，淡出帧的
    // displayedState 仍是上一态（Degraded/Match），却读到已更新的 live partition，二者瞬时不自洽。该帧马上被
    // 新帧取代，只需给一个不崩溃、与 live 状态一致的过渡文案即可（原先在此 error()/requireNotNull 直接崩溃，
    // 即本次 socket 超时重试崩溃的根因）。这不是伪造成功：真实的自洽 Degraded 错误仍走下方 status 分支显示。
    CrossServerCardState.Match -> partition.crossServerTransitionMessage(strings)
    CrossServerCardState.Loading -> if (partition.status == PartitionStatus.Loading) {
        strings.loadingServer
    } else {
        strings.checkingServer
    }
    CrossServerCardState.Missing -> crossServerMissingEpisodeLabel(appDisplayLanguage)
    CrossServerCardState.NotFound -> strings.notFound
    CrossServerCardState.Degraded -> when (val status = partition.status) {
        is PartitionStatus.Degraded -> strings.partitionError(status.error.message)
        // 重试进行中：live status 已回到 Loading，旧的 Degraded 帧回退到加载文案，不崩溃。
        PartitionStatus.Loading -> partition.crossServerTransitionMessage(strings)
        PartitionStatus.Success -> when (evaluationState) {
            is CrossServerEpisodeEvaluationState.Failed -> strings.partitionError(evaluationState.message)
            else -> partition.items.firstOrNull()?.let { match ->
                crossServerCardPresentation(match, evaluationState, appDisplayLanguage).status
            }
                // items 在动画中被清空（旧帧读到空 items）时回退，不 requireNotNull 崩溃。
                ?: partition.crossServerTransitionMessage(strings)
        }
    }
}

// AnimatedContent 淡出旧帧与 live partition 状态瞬时不自洽时的过渡文案：按 live status 给「加载中/检测中」，
// 该帧随即被新帧取代，故文案只需一致、不崩溃。
private fun ServerPartition<MediaMatch>.crossServerTransitionMessage(strings: CrossServerStrings): String =
    if (status == PartitionStatus.Loading) strings.loadingServer else strings.checkingServer

@Composable
private fun CrossServerMatchCard(
    match: MediaMatch,
    evaluationState: CrossServerEpisodeEvaluationState,
    appDisplayLanguage: AppDisplayLanguage,
    strings: CrossServerStrings,
    onClick: (() -> Unit)?,
) {
    val presentation = crossServerCardPresentation(
        match = match,
        evaluationState = evaluationState,
        language = appDisplayLanguage,
    )
    val posterUrl = crossServerPosterUrl(match)
    var posterLoaded by remember(posterUrl) { mutableStateOf(false) }
    val hoverInteractionSource = remember { MutableInteractionSource() }
    val cardInteractionSource = remember { MutableInteractionSource() }
    val isHovered by hoverInteractionSource.collectIsHoveredAsState()
    val isFocused by cardInteractionSource.collectIsFocusedAsState()
    val isPressed by cardInteractionSource.collectIsPressedAsState()
    val isHighlighted = isHovered || isFocused || isPressed
    val cardScale by animateFloatAsState(
        targetValue = if (isHighlighted) 1.04f else 1f,
        animationSpec = spring(),
        label = "crossServerCardScale",
    )
    val shadowElevation by animateDpAsState(
        targetValue = if (isHighlighted) 10.dp else 0.dp,
        animationSpec = spring(),
        label = "crossServerCardShadow",
    )
    val cardShape = RoundedCornerShape(cornerRadiusM)
    val cardContentDescription = buildList {
        add(presentation.serverName)
        presentation.episodeLabel?.let { add(it) }
        presentation.status?.let { add(it) }
        presentation.deliveryLabel?.let { add(it) }
        presentation.mediaInfoRows.forEach { row -> add("${row.label} ${row.value}") }
        presentation.recommendationDescription?.let { add(it) }
        if (presentation.isWeakMatch) add(strings.maybeMatch)
    }.joinToString(", ")
    Box(
        modifier = Modifier
            .width(posterWidth + cardHighlightPadding * 2)
            .height(posterHeight + cardHighlightPadding * 2)
            .hoverable(hoverInteractionSource),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(posterWidth)
                .height(posterHeight)
                .graphicsLayer {
                    scaleX = cardScale
                    scaleY = cardScale
                    this.shadowElevation = shadowElevation.toPx()
                    shape = cardShape
                    clip = false
                },
        ) {
            YanamixHighlightableCard(
                onClick = { onClick?.invoke() },
                modifier = Modifier.fillMaxSize(),
                enabled = onClick != null,
                interactionSource = cardInteractionSource,
                shape = cardShape,
                contentDescription = cardContentDescription,
                color = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (posterLoaded) Color.White else MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (posterLoaded) {
                        Color.White.copy(alpha = 0.18f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                ),
                contentPadding = PaddingValues(0.dp),
            ) {
                val primaryTextColor = if (posterLoaded) Color.White else MaterialTheme.colorScheme.onSurface
                val secondaryTextColor = if (posterLoaded) {
                    Color.White.copy(alpha = 0.76f)
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
                val accentColor = MaterialTheme.colorScheme.primary
                val errorTextColor = if (posterLoaded) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.error
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    posterUrl?.let { url ->
                        AsyncMediaImage(
                            url = url,
                            contentDescription = "",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            placeholderLabel = null,
                            loadingContent = {},
                            errorContent = {},
                            onSuccess = { posterLoaded = true },
                            onError = { posterLoaded = false },
                            transitionPolicy = ImageTransitionPolicy.PendingWhenVisible,
                        )
                    }
                    if (posterLoaded) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.34f)),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.horizontalGradient(
                                        colorStops = arrayOf(
                                            0f to Color.Black.copy(alpha = 0.70f),
                                            0.58f to Color.Black.copy(alpha = 0.28f),
                                            1f to Color.Transparent,
                                        ),
                                    ),
                                ),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        colorStops = arrayOf(
                                            0f to Color.Black.copy(alpha = 0.08f),
                                            0.44f to Color.Transparent,
                                            1f to Color.Black.copy(alpha = 0.80f),
                                        ),
                                    ),
                                ),
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(7.dp),
                    ) {
                        Text(
                            text = presentation.serverName,
                            style = MaterialTheme.typography.titleMedium.copy(lineHeight = 18.sp),
                            color = primaryTextColor,
                            // 原为硬写 Bold，收敛到全局卡片主标题字重，与同 rail 的 CrossServerStatusCard
                            // 及其余卡片主标题一致（见 cardTitleFontWeight）。
                            fontWeight = cardTitleFontWeight,
                            // 产品要求卡片固定为海报尺寸；标题保留两行，避免异常长服务器名挤掉状态与质量信息。
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(
                                end = when {
                                    presentation.isCurrentServer && presentation.isRecommended -> 52.dp
                                    presentation.isCurrentServer || presentation.isRecommended -> 26.dp
                                    else -> 0.dp
                                },
                            ),
                        )
                        Spacer(Modifier.height(1.dp))
                        if (presentation.episodeLabel != null || presentation.isWeakMatch) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(spacingXS),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                presentation.episodeLabel?.let { episodeLabel ->
                                    Text(
                                        text = episodeLabel,
                                        style = MaterialTheme.typography.labelMedium.copy(lineHeight = 14.sp),
                                        color = secondaryTextColor,
                                    )
                                }
                                if (presentation.isWeakMatch) {
                                    Text(
                                        text = strings.maybeMatch,
                                        style = MaterialTheme.typography.labelSmall.copy(lineHeight = 12.sp),
                                        color = accentColor,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .width(22.dp)
                                .height(1.dp)
                                .background(accentColor),
                        )
                        Spacer(Modifier.height(5.dp))
                        if (presentation.status != null && presentation.statusKind != null) {
                            CrossServerStatusPill(
                                label = presentation.status,
                                kind = presentation.statusKind,
                                accentColor = accentColor,
                                errorColor = errorTextColor,
                                textColor = primaryTextColor,
                                posterLoaded = posterLoaded,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        if (presentation.mediaInfoRows.isNotEmpty()) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                presentation.mediaInfoRows.forEachIndexed { index, row ->
                                    CrossServerMediaInfo(
                                        row = row,
                                        iconColor = accentColor,
                                        labelColor = secondaryTextColor,
                                        valueColor = primaryTextColor,
                                    )
                                    if (index < presentation.mediaInfoRows.lastIndex) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(start = 21.dp),
                                            thickness = 0.5.dp,
                                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.42f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (presentation.isCurrentServer || presentation.isRecommended) {
                        Row(
                            modifier = Modifier.align(Alignment.TopEnd).padding(7.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            if (presentation.isCurrentServer) {
                                CrossServerIdentityMarker(icon = Icons.Default.Check)
                            }
                            if (presentation.isRecommended) {
                                CrossServerIdentityMarker(icon = Icons.Default.ThumbUp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CrossServerStatusPill(
    label: String,
    kind: CrossServerCardStatusKind,
    accentColor: Color,
    errorColor: Color,
    textColor: Color,
    posterLoaded: Boolean,
    modifier: Modifier = Modifier,
) {
    val toneColor = if (kind == CrossServerCardStatusKind.Unavailable) errorColor else accentColor
    val statusIcon = when (kind) {
        CrossServerCardStatusKind.Unavailable -> Icons.Default.ImageNotSupported
        CrossServerCardStatusKind.Checking -> null
    }
    Row(
        modifier = modifier
            .heightIn(min = 20.dp)
            .clip(RoundedCornerShape(cornerRadiusM))
            .background(
                if (posterLoaded) Color.Black.copy(alpha = 0.24f) else MaterialTheme.colorScheme.surface,
            )
            .border(0.75.dp, toneColor.copy(alpha = 0.78f), RoundedCornerShape(cornerRadiusM))
            .padding(horizontal = 5.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (kind == CrossServerCardStatusKind.Checking) {
            CircularProgressIndicator(
                modifier = Modifier.size(12.dp),
                color = toneColor,
                strokeWidth = 1.5.dp,
            )
        } else if (statusIcon != null) {
            Icon(
                imageVector = statusIcon,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = toneColor,
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(lineHeight = 12.sp),
            color = textColor,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun CrossServerMediaInfo(
    row: CrossServerMediaInfoRow,
    iconColor: Color,
    labelColor: Color,
    valueColor: Color,
) {
    val icon = when (row.kind) {
        CrossServerMediaInfoKind.Resolution -> Icons.Default.AspectRatio
        CrossServerMediaInfoKind.FrameRate -> Icons.Default.Speed
        CrossServerMediaInfoKind.Video -> Icons.Default.Movie
        CrossServerMediaInfoKind.Audio -> Icons.Default.MusicNote
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = iconColor,
        )
        Spacer(Modifier.width(6.dp))
        Column {
            Text(
                text = row.label,
                style = MaterialTheme.typography.labelSmall.copy(lineHeight = 11.sp),
                color = labelColor,
            )
            Text(
                text = row.value,
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 14.sp),
                color = valueColor,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun CrossServerIdentityMarker(
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(24.dp)
            .background(MaterialTheme.colorScheme.primary, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = MaterialTheme.colorScheme.onPrimary,
        )
    }
}

private data class CrossServerStrings(
    val sectionTitle: String,
    val loading: String,
    val loadingServer: String,
    val checkingServer: String,
    val notFound: String,
    val retry: String,
    val maybeMatch: String,
    val singleServerFallback: String,
    /** 未发起态的说明句（ADR-0055）：讲清为什么这一栏空着、点了会发生什么。 */
    val idleHint: String,
    /** 未发起态的触发按钮文案（ADR-0055）。 */
    val findAcrossServers: String,
    val error: (String) -> String,
    val partitionError: (String) -> String,
)

/**
 * 卡片区的显式查找 / 重试按钮（ADR-0055）。复用 [YanamixActionSurface]（本页其他可点表面同一组件），
 * 故焦点 / 悬停 / 无障碍 role 与页面其余部分一致。
 */
@Composable
private fun CrossServerLookupButton(
    label: String,
    onClick: () -> Unit,
) {
    YanamixActionSurface(
        onClick = onClick,
        contentDescription = label,
        shape = RoundedCornerShape(percent = 50),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(horizontal = spacingL, vertical = spacingS),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(spacingS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = null,
                modifier = Modifier.size(iconSizeSmall),
            )
            Text(text = label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/**
 * 「其他服务器上的同一部」卡片区文案（ADR-0042 surface 4）。遵守应用展示语言分支
 * （[AppLanguageSettings.lockedDisplayLanguage]），当前仅简体中文锁定，为后续多语言解锁预留唯一入口。
 */
private fun crossServerStrings(appDisplayLanguage: AppDisplayLanguage): CrossServerStrings =
    when (appDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> CrossServerStrings(
            sectionTitle = "其他服务器上的同一部",
            loading = "正在跨服务器查找同一部…",
            loadingServer = "正在加载此服务器…",
            checkingServer = "正在检测",
            notFound = "服务器未收录该剧",
            retry = "重试",
            maybeMatch = "可能是",
            singleServerFallback = "当前仅一台服务器参与聚合，暂以单服务器展示。标记至少两台服务器后即可跨服务器对照。",
            idleHint = "跨服务器查找需要逐台搜索，故不在进入页面时自动进行。",
            findAcrossServers = "在其他服务器上查找",
            error = { message -> "跨服务器查找失败：$message" },
            partitionError = { message -> "此服务器加载失败：$message" },
        )
        else -> CrossServerStrings(
            sectionTitle = "Same title on other servers",
            loading = "Searching the same title across servers…",
            loadingServer = "Loading this server…",
            checkingServer = "Checking",
            notFound = "This server does not have this title",
            retry = "Retry",
            maybeMatch = "Possible match",
            singleServerFallback = "Only one server participates in aggregation, showing a single server for now. Mark at least two servers to compare across servers.",
            idleHint = "Looking across servers searches each one in turn, so it does not start automatically.",
            findAcrossServers = "Look on other servers",
            error = { message -> "Cross-server lookup failed: $message" },
            partitionError = { message -> "Failed to load this server: $message" },
        )
    }
