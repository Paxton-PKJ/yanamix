package me.paxton.yanamix.feature.logviewer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import me.paxton.yanamix.ui.foundation.shortcut.desktopTextInputShortcutGuard
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.system.formatLocalTimeOfDay
import me.paxton.yanamix.ui.foundation.component.SeverityBadge
import me.paxton.yanamix.ui.foundation.icon.MingCuteIcons
import me.paxton.yanamix.ui.foundation.image.logPageLabel
import me.paxton.yanamix.ui.foundation.image.imageLogKindLabel
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.theme.semanticColors
import me.paxton.yanamix.ui.strings.AppPlurals
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appPluralStringResource
import me.paxton.yanamix.ui.strings.appStringResource

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LogViewerScreen(
    state: LogViewerUiState,
    onFilterLevelSelected: (LogLevel?) -> Unit,
    trailingActions: @Composable () -> Unit,
    onQueryChange: (String) -> Unit = {},
    onToggleDomain: (LogDomain) -> Unit = {},
    onClearDomainSelection: () -> Unit = {},
    onRetry: (() -> Unit)? = null,
    activeCaptureMinLevel: LogLevel? = null,
) {
    // 渲染顶栏按钮（清空日志的确认对话框随清空按钮一起在 LogViewerTrailingActions 内）
    trailingActions()

    // Mirror MpvLogViewerScreen: keep search text in UI state so rapid typing does not lose characters
    // while async background filtering rebuilds the log tree.
    var queryText by remember {
        mutableStateOf((state as? LogViewerUiState.Content)?.query.orEmpty())
    }
    val onQueryTextChange: (String) -> Unit = { text ->
        queryText = text
        onQueryChange(text)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
    ) {

        // 内容区域
        when (state) {
            is LogViewerUiState.Loading -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            is LogViewerUiState.Content -> {
                AppLogFilterBar(
                    state = state,
                    query = queryText,
                    onQueryChange = onQueryTextChange,
                    onToggleDomain = onToggleDomain,
                    onClearDomainSelection = onClearDomainSelection,
                    activeCaptureMinLevel = activeCaptureMinLevel,
                )

                Spacer(Modifier.height(8.dp))

                if (state.nodes.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = appStringResource(
                                if (state.totalCount == 0L) {
                                    AppStrings.log_viewer_empty
                                } else {
                                    AppStrings.log_viewer_empty_filtered
                                },
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    // 展开态按稳定 id 记忆（traceId / requestId），跨重组与列表刷新保留。
                    val expandedOperations = remember { mutableStateMapOf<String, Boolean>() }
                    val expandedRequests = remember { mutableStateMapOf<String, Boolean>() }

                    val listState = rememberLazyListState()
                    // 贴顶跟随：列表处于顶端时，新日志到达应让视口继续贴顶（跟着最新一条走）。
                    //
                    // 为什么必须显式做：新日志追加到列表**头部**（buildLogTree 按时间倒序，最新在前），而
                    // LazyColumn 以 key 锚定「当前首个可见项」——插到它前面的内容把它往下推，视口相对那条旧项
                    // 不动，结果是列表自己往下滚、新日志被顶到视口上方（实测压根不进入组合，完全看不见），
                    // 与「实时追加」的语义完全相反。
                    //
                    // followTop 只在**用户滚动停下时**重新判定，不能直接用当前的 firstVisibleItemIndex：
                    // 插入头部会先把该索引从 0 顶到 1（锚定旧项），等 effect 跑到时已读不出「原本贴顶」这个事实。
                    // 以「滚动结束时是否停在顶端」为准，则插入引起的索引位移（非用户滚动）不会误清该标志。
                    var followTop by remember { mutableStateOf(true) }
                    LaunchedEffect(listState) {
                        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
                            // 用户手动向下翻看历史时不打断他（这也是日志/聊天类列表的通行行为）；
                            // 滑回顶端后重新开始跟随。
                            if (!scrolling) {
                                followTop = listState.firstVisibleItemIndex == 0 &&
                                    listState.firstVisibleItemScrollOffset == 0
                            }
                        }
                    }
                    val topNodeKey = state.nodes.firstOrNull()?.let(::logNodeKey)
                    LaunchedEffect(topNodeKey) {
                        // 顶端节点换人（有更新的操作/日志插到最前）且此前正贴顶 → 继续贴顶。
                        // 用 scrollToItem 而非 animateScrollToItem：日志可能密集到达，逐次动画会持续抖动。
                        if (followTop) {
                            listState.scrollToItem(0)
                        }
                    }

                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().testTag(LogViewerListTestTag),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            items = state.nodes,
                            key = ::logNodeKey,
                        ) { node ->
                            when (node) {
                                is LogNode.Operation -> OperationCard(
                                    node = node,
                                    expanded = expandedOperations[node.traceId] ?: false,
                                    onToggle = {
                                        expandedOperations[node.traceId] =
                                            !(expandedOperations[node.traceId] ?: false)
                                    },
                                    isRequestExpanded = { expandedRequests[it] ?: false },
                                    onToggleRequest = { rid ->
                                        expandedRequests[rid] = !(expandedRequests[rid] ?: false)
                                    },
                                )
                                is LogNode.Standalone -> StandaloneLogRow(node.entry)
                            }
                        }
                    }
                }
            }

            is LogViewerUiState.Error -> {
                ErrorState(
                    message = state.message,
                    onRetry = onRetry,
                )
            }
        }
    }
}

/**
 * 日志列表的测试标签，供「贴顶跟随」相关 UI 测试驱动滚动。
 */
internal const val LogViewerListTestTag = "log-viewer-list"
internal const val AppLogSearchFieldTestTag = "app-log-search-field"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppLogFilterBar(
    state: LogViewerUiState.Content,
    query: String,
    onQueryChange: (String) -> Unit,
    onToggleDomain: (LogDomain) -> Unit,
    onClearDomainSelection: () -> Unit,
    activeCaptureMinLevel: LogLevel? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val filterLevel = state.filterLevel
        val summaryText = when {
            filterLevel != null && activeCaptureMinLevel != null && filterLevel < activeCaptureMinLevel ->
                appStringResource(
                    AppStrings.log_viewer_total_count_filtered_gated,
                    state.totalCount,
                    filterLevel.displayName,
                    activeCaptureMinLevel.displayName,
                )
            filterLevel != null ->
                appStringResource(AppStrings.log_viewer_total_count_filtered, state.totalCount, filterLevel.displayName)
            activeCaptureMinLevel != null && activeCaptureMinLevel > LogLevel.Verbose ->
                appStringResource(
                    AppStrings.log_viewer_total_count_capture_level,
                    state.totalCount,
                    activeCaptureMinLevel.displayName,
                )
            else ->
                appStringResource(AppStrings.log_viewer_total_count, state.totalCount)
        }
        Text(
            text = summaryText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier
                .fillMaxWidth()
                .desktopTextInputShortcutGuard()
                .testTag(AppLogSearchFieldTestTag),
            singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(
                            imageVector = Icons.Default.Clear,
                            contentDescription = appStringResource(AppStrings.log_viewer_clear_search),
                        )
                    }
                }
            } else {
                null
            },
            placeholder = {
                Text(text = appStringResource(AppStrings.log_viewer_search_placeholder))
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            textStyle = MaterialTheme.typography.bodySmall,
        )

        if (state.availableDomains.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = state.selectedDomains.isEmpty(),
                    onClick = onClearDomainSelection,
                    label = { Text(appStringResource(AppStrings.log_viewer_all_domains)) },
                )
                state.availableDomains.forEach { facet ->
                    FilterChip(
                        selected = facet.domain in state.selectedDomains,
                        onClick = { onToggleDomain(facet.domain) },
                        label = { Text("${facet.domain.label} ${facet.count}") },
                    )
                }
            }
        }
    }
}

/**
 * 列表项的稳定 key。
 *
 * 提取为顶层函数（原先内联在 `items(key = ...)` 里）是因为「贴顶跟随」也要用它判断顶端节点是否换了人，
 * 两处必须同一口径——若判定用的 key 与列表用的 key 不一致，会出现「列表换了顶但不滚」或反之。
 */
internal fun logNodeKey(node: LogNode): String = when (node) {
    is LogNode.Operation -> "op-${node.traceId}"
    // 日志条目在语义上是事件序列，sequence 是写入时分配的身份；内容和时间戳都允许重复，不能充当 key。
    is LogNode.Standalone -> "sa-${node.entry.sequence}"
}

/** 操作父节点卡片：可展开查看自身业务日志与其触发的 HTTP 请求（含重定向链）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OperationCard(
    node: LogNode.Operation,
    expanded: Boolean,
    onToggle: () -> Unit,
    isRequestExpanded: (String) -> Boolean,
    onToggleRequest: (String) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 操作头部：两行。第一行 展开箭头 + 等级点 + 操作标题 + 时间（靠右）；
            // 第二行（缩进对齐标题）component + HTTP 标签/状态码 + 服务器名 + 计数。
            // 展开态不改变头部结构（本轮只优化折叠态可读性），展开内容仍在下方 if (expanded) 段。
            val expandedState = appStringResource(
                if (expanded) AppStrings.a11y_state_expanded else AppStrings.a11y_state_collapsed,
            )
            val toggleActionLabel = appStringResource(
                if (expanded) AppStrings.log_viewer_collapse else AppStrings.log_viewer_expand,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        role = Role.Button,
                        onClickLabel = toggleActionLabel,
                        onClick = onToggle,
                    )
                    .semantics { stateDescription = expandedState },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // 第一行：箭头 + 等级点 + 标题 + 时间
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (expanded) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    SeverityBadge(
                        label = node.maxLevel.displayName,
                        icon = node.maxLevel.icon,
                        color = node.maxLevel.color,
                    )
                    Text(
                        text = node.title,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = formatTimestamp(node.sortTimestamp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // 第二行：缩进对齐标题（箭头 20dp + 间距 8dp + 等级点 10dp + 间距 8dp = 46dp）。
                // 排列顺序固定为「归属类 chip（页面/域 → 服务器）→ 结果判读类 chip（缓存 → 状态码 →
                // 图片来源）→ 弱化文字（图片类型）→ 条数」，使不同操作节点之间同类信息落在同一水平位置，
                // 可纵向扫读。归属在前、结果在后，一行读下来即「谁在哪台服务器上做什么、结果如何」。
                //
                // 用 FlowRow 而非 Row：本行最多可并排 5 个标签（非图片节点为 页面+服务器+缓存+状态码+条数，
                // 图片节点为 页面+来源汇总+状态码+类型+条数），手机窄屏扣掉 46dp 缩进后放不下，Row 会把
                // 尾部的条数直接裁掉且无省略号提示。
                // FlowRow 自动折行，任何标签都不会因屏宽而丢失（项目既有做法，见 DanmakuSettingsScreen）。
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 46.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // 首位带底 chip：**发起本次操作的页面**（ADR-0048 决策 15）。
                    //
                    // 页面归属由日志框架经协程上下文自动注入，不需人工声明——这消除了「按实现相似度
                    // 归类」这一错误来源（曾连错三次：收藏归媒体库、服务器卡片概览归媒体库、按外部ID
                    // 查找归搜索）。页面标识存路由类名，经 logPageLabel 映射为本地化页面名。
                    //
                    // 回退到业务域的情形：弹幕 / 图片 / 播放上报这三类**跨页功能组件**不走页面 Holder
                    // 作用域（分别在组合作用域、Coil 内部 dispatcher、datasource 创建的 reporter 中发起），
                    // 拿不到页面归属。它们保留域标签直到「功能标签」维度落地；届时域可整体退场。
                    // 图片另有 image.page extras 这条独立通道，故优先级为 pageScope → imagePage → 域。
                    val primaryChipText = (node.pageScope ?: node.imagePage)?.let { logPageLabel(it) }
                        ?: node.domain?.label
                    // 后台来源（同步 / 会话恢复）与页面归属同色时，扫一眼分不出「我点的页面」与
                    // 「后台在跑」——故这两类用固定紫（见 BackgroundOriginColorLight/Dark），并补一个
                    // 功能 chip（见 isBackgroundOrigin）。
                    val backgroundOrigin = node.pageScope.isBackgroundOrigin()
                    primaryChipText?.let { chipText ->
                        TintedChip(
                            text = chipText,
                            color = if (backgroundOrigin) {
                                backgroundOriginColor()
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                        )
                    }
                    if (backgroundOrigin) {
                        node.domain?.label?.let { domainLabel ->
                            TintedChip(text = domainLabel, color = MaterialTheme.colorScheme.primary)
                        }
                    }

                    // 服务器名 chip：紧随页面 chip，构成「哪个页面 · 哪台服务器」这对归属信息。
                    //
                    // 原先是无底弱化文字（ADR-0048 决策 8 把它归为「身份类信息」）。改为带底 chip 的理由：
                    // 多服务器并用时，「这条请求打到哪台」与页面归属同属定位维度，而非可略读的附注——
                    // 排查「某台服务器慢/返回 401」时它是首要筛选依据，混在无底小字里需要逐行辨认。
                    //
                    // 用 secondary 而非 primary：与页面 chip 同色会让两个 chip 糊成一片、看不出是两类信息；
                    // secondary 是本行唯一未被占用的主色位（primary 归页面/域与回源，tertiary 归缓存与
                    // 全命中来源，状态码用自有绿/橙/error）。ADR-0048 背景第 3 条记录过一次撞色事故
                    // （请求 chip 与服务器名同为 secondaryContainer），故这里明确记下当前色位分配。
                    node.serverName?.let { serverName ->
                        TintedChip(text = serverName, color = MaterialTheme.colorScheme.secondary)
                    }

                    // 缓存标签：由缓存层写入 extras[EXTRA_CACHE_RESULT] 冒泡而来。折叠态即可见，
                    // 使用户无需展开就能区分「命中缓存（新鲜/陈旧）」与「回源联网」。
                    node.cacheResult?.let { cacheResult ->
                        val (cacheLabel, cacheColor) = cacheChipLabelAndColor(cacheResult)
                        TintedChip(text = cacheLabel, color = cacheColor)
                    }

                    // 最终状态码：仅当操作含网络请求时显示。带「HTTP」前缀以区别于其他数字标签。
                    node.finalHttpStatus?.let { statusText ->
                        TintedChip(text = "HTTP $statusText", color = httpStatusColor(statusText))
                    }

                    // 图片来源汇总：仅图片节点有。一个图片节点可累积上百张图（同页同类型持续并入），
                    // 折叠态给出「缓存 N · 网络 M」是判断「这页图是否真在重下」的唯一依据。
                    // 全部命中缓存属正常态，用中性柔和色；有网络回源用强调色，但不是错误色。
                    node.imageSourceSummary?.let { summary ->
                        val summaryText = appStringResource(
                            AppStrings.log_viewer_image_source_summary,
                            summary.cachedCount,
                            summary.networkCount,
                        )
                        TintedChip(
                            text = summaryText,
                            color = if (summary.networkCount > 0) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.tertiary
                            },
                        )
                    }

                    // 以下为弱化次位文字（不带底）：身份类信息，用于区分同名节点，不参与结果判读。
                    // imagePage 不在此重复——它已升为首位带底 chip；serverName 同理已升为 secondary chip。
                    // 类型经 imageLogKindLabel 映射：本地图标类用稳定 key（`icon.server` 等），须转成
                    // 本地化文案；Emby 的 `Images/Primary` 本身可读，按原样返回。
                    node.imageKind?.let { SubtleLabel(imageLogKindLabel(it)) }

                    // 条数紧跟在末尾流式排布，不用 weight 顶到行尾——FlowRow 折行后 weight 会让占位符
                    // 吃掉整行剩余宽度，把条数挤到独占一行。
                    SubtleLabel(appPluralStringResource(AppPlurals.log_entry_count, node.entryCount, node.entryCount))
                }
            }

            if (expanded) {
                node.children.forEach { child ->
                    when (child) {
                        is OperationChild.Log -> LogEntryCard(
                            log = child.entry,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                        is OperationChild.Request -> RequestGroupCard(
                            group = child.group,
                            expanded = isRequestExpanded(child.group.requestId),
                            onToggle = { onToggleRequest(child.group.requestId) },
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 请求子节点卡片：一次逻辑 HTTP 请求，可展开查看重定向跳转与最终响应（同一 requestId 的多条）。 */
@Composable
private fun RequestGroupCard(
    group: RequestGroup,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val expandedState = appStringResource(
                if (expanded) AppStrings.a11y_state_expanded else AppStrings.a11y_state_collapsed,
            )
            val toggleActionLabel = appStringResource(
                if (expanded) AppStrings.log_viewer_collapse else AppStrings.log_viewer_expand,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        role = Role.Button,
                        onClickLabel = toggleActionLabel,
                        onClick = onToggle,
                    )
                    .semantics { stateDescription = expandedState },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                SeverityBadge(
                    label = group.maxLevel.displayName,
                    icon = group.maxLevel.icon,
                    color = group.maxLevel.color,
                    compact = true,
                )
                // 不再挂「请求」chip（ADR-0048）：它不携带新信息（展开箭头 + 等宽的 `METHOD url → status`
                // 已充分表明这是一次请求），且原先与服务器名 chip 同为 secondaryContainer，语义无关却
                // 不可区分——正是本次要消除的撞色。
                //
                // 折叠态优先显示「用途 · 主机 → 状态码」（决策 21）：一次弹幕自动匹配会并发十余条请求，
                // 原先各行都是撑满整行的裸 URL，「这条在做什么」只能从 `/api/v2/bangumi/7038678` 这类
                // 路径里辨认——即便请求与其业务结果已配对在同一子节点内，观感上仍像「对不上」。
                // 展开后仍显示完整 URL（排查需要）。无用途标识的请求（Emby 等未接入方）折叠态也退回
                // 完整 URL，行为不变。
                val kindLabel = group.requestKind?.let { requestKindLabel(it) }
                val collapsedSummary = if (kindLabel != null) {
                    buildString {
                        append(kindLabel)
                        group.host?.let { append(" · ").append(it) }
                        group.finalStatus?.let { append(" → ").append(it) }
                    }
                } else {
                    group.summary
                }
                Text(
                    text = if (expanded) group.summary else collapsedSummary,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = if (expanded) Int.MAX_VALUE else 1,
                    modifier = Modifier.weight(1f),
                )
                // 「N 跳」只数**传输层**条目，不数请求组的全部条目：图片请求子节点里除 HTTP 日志外还有
                // 一条 ImageLoader 结果日志（缓存层），按总条数会把「缓存命中、零次网络」误报成「2 跳」。
                // 只有真正发生重定向（同一 requestId 内多条传输日志）时才显示。
                if (group.transportCount > 1) {
                    SubtleLabel(
                        appStringResource(AppStrings.log_viewer_hops_count, group.transportCount),
                    )
                }
            }

            if (expanded) {
                group.entries.forEach { entry ->
                    LogEntryCard(
                        log = entry,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }
            }
        }
    }
}

/**
 * 顶层的无 trace 单条日志（ADR-0048）：渲染为**无卡片**素行。
 *
 * 为什么不复用 [LogEntryCard]：顶层列表里「一组操作」与「一条散日志」语义完全不同，原先两者同为
 * surfaceContainerHigh 卡片、视觉重量相等，扫读时无法区分。降为素行后层级差异一眼可辨，且不再暗示
 * 它「可以展开」（它没有子项）。
 *
 * 但「降低视觉重量」不等于「丢掉分类信息」：初版只留等级/时间/tag，把页面归属与域一并剥掉了，于是散
 * 日志成了唯一看不出「哪个页面、什么功能」的一类——而它恰恰是最需要这些信息的一类（没有父节点可供
 * 冒泡）。现补回首位带底 chip，取值口径与操作节点一致（页面优先、域兜底），仅字号与内距沿用素行风格。
 */
@Composable
private fun StandaloneLogRow(log: LogEntry, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SeverityBadge(
                label = log.level.displayName,
                icon = log.level.icon,
                color = log.level.color,
                compact = true,
            )
            // 首位 chip 与操作节点同口径：页面归属优先，域兜底（见 OperationCard 处说明）。
            // 散日志无父节点可冒泡，故只能取本条自身携带的值；两者皆无（如启动期日志）时不显示。
            // 后台来源（同步 / 会话恢复）同样是「固定语义色 + 功能 chip」，与操作节点一字不差——同一条日志
            // 在树里一个样、平铺时另一个样会显得像丢数据（ADR-0048 决策 19d：口径与操作节点一致）。
            val scopeChipText = log.pageScope?.let { logPageLabel(it) } ?: log.context?.domain?.label
            val backgroundOrigin = log.pageScope.isBackgroundOrigin()
            scopeChipText?.let { chipText ->
                TintedChip(
                    text = chipText,
                    color = if (backgroundOrigin) {
                        backgroundOriginColor()
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                )
            }
            if (backgroundOrigin) {
                log.context?.domain?.label?.let { domainLabel ->
                    TintedChip(text = domainLabel, color = MaterialTheme.colorScheme.primary)
                }
            }
            // 服务器名 chip：与操作节点同口径同色位（secondary）。散日志同样无父节点可冒泡，只取自身 extras；
            // 绝大多数带服务器名的业务日志都在 trace 内（datasource 经 TracingMediaDatasource 包裹），故此处
            // 通常为空——但两处必须同一契约，否则「同一条日志在树里有服务器名、平铺时没有」会显得像丢数据。
            log.context?.extras?.get(LogContext.EXTRA_SERVER_NAME)?.let { serverName ->
                TintedChip(text = serverName, color = MaterialTheme.colorScheme.secondary)
            }
            SubtleLabel(formatTimestamp(log.timestamp))
            Spacer(Modifier.weight(1f))
            SubtleLabel(log.tag)
        }
        Text(
            text = log.message,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface,
        )
        ThrowableDetails(
            throwableMessage = log.throwableMessage,
            stackTrace = log.stackTrace,
        )
    }
}

@Composable
private fun LogEntryCard(log: LogEntry, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // 第一行：等级图标 + 时间
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .background(log.level.color.copy(alpha = 0.2f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = log.level.icon,
                            contentDescription = null,
                            tint = log.level.color,
                            modifier = Modifier.size(16.dp),
                        )
                    }

                    Text(
                        text = log.level.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = log.level.color,
                    )
                }

                Text(
                    text = formatTimestamp(log.timestamp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 第二行：层标签 + 状态码 + 发出方类名（ADR-0048）。
            //
            // 原先此处并排 component / operation / 裸状态码三个 chip，其中前两者是跨层重复——component
            // 已由父操作节点的域标签表达，operation 就是父节点标题本身。改为只留一个由 requestId /
            // 缓存信号派生的「层」chip，回答这条日志在架构里的位置（业务/缓存/传输），这是同一操作节点
            // 内不同子日志之间真正需要区分的维度。类名降为右侧弱化文字，供排查时定位源文件。
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val layer = log.deriveLayer()
                TintedChip(
                    text = layer.label,
                    color = when (layer) {
                        LogLayer.Business -> MaterialTheme.colorScheme.primary
                        LogLayer.Cache -> MaterialTheme.colorScheme.tertiary
                        LogLayer.Transport -> MaterialTheme.colorScheme.secondary
                    },
                )

                // 状态码：带底并按类别着色，与操作节点折叠态一致（原先此处是无底裸数字，跨层形态不一）。
                log.context?.extras?.get(LogContext.EXTRA_HTTP_STATUS)?.let { statusText ->
                    TintedChip(text = statusText, color = httpStatusColor(statusText))
                }

                Spacer(Modifier.weight(1f))
                // 发出方类名：始终显示（原先仅在 context == null 的兜底分支出现，而实际几乎所有日志都带
                // context，等于永不可见）。弱化为无底小字，不抢视觉重心。
                SubtleLabel(log.tag)
            }

            // 第三行：消息内容
            Text(
                text = log.message,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface,
            )

            // 异常信息与堆栈跟踪（如果有）
            ThrowableDetails(
                throwableMessage = log.throwableMessage,
                stackTrace = log.stackTrace,
            )
        }
    }
}

@Composable
private fun ThrowableDetails(
    throwableMessage: String?,
    stackTrace: String?,
    modifier: Modifier = Modifier,
) {
    val nonBlankStackTrace = stackTrace?.takeIf { it.isNotBlank() }
    if (throwableMessage == null && nonBlankStackTrace == null) return

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        throwableMessage?.let { throwable ->
            Text(
                text = throwable,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.error,
            )
        }

        nonBlankStackTrace?.let { trace ->
            var expanded by remember(trace) { mutableStateOf(false) }
            val expandedState = appStringResource(
                if (expanded) AppStrings.a11y_state_expanded else AppStrings.a11y_state_collapsed,
            )
            val toggleLabel = appStringResource(
                if (expanded) AppStrings.log_viewer_hide_stack_trace else AppStrings.log_viewer_show_stack_trace,
            )

            Row(
                modifier = Modifier
                    .clickable(
                        role = Role.Button,
                        onClickLabel = toggleLabel,
                        onClick = { expanded = !expanded },
                    )
                    .semantics { stateDescription = expandedState }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = toggleLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            if (expanded) {
                Text(
                    text = trace,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            shape = RoundedCornerShape(6.dp),
                        )
                        .padding(8.dp),
                )
            }
        }
    }
}

private val LogLevel.displayName: String
    @Composable get() = when (this) {
        LogLevel.Verbose -> appStringResource(AppStrings.log_viewer_level_verbose)
        LogLevel.Debug -> appStringResource(AppStrings.log_viewer_level_debug)
        LogLevel.Info -> appStringResource(AppStrings.log_viewer_level_info)
        LogLevel.Warning -> appStringResource(AppStrings.log_viewer_level_warning)
        LogLevel.Error -> appStringResource(AppStrings.log_viewer_level_error)
    }

// ---- 标签体系（ADR-0048）：域 / 层 / 状态码 / 缓存 四类带底 chip + 弱化次位文字 ----
//
// 分级规则：只有「分类主轴」与「结果判读」带底色——域、缓存态、HTTP 状态码；身份类信息（服务器名、
// 图片页面/类型、发出方类名）降为无底弱化文字。避免一行并排五六个彩色方块，使颜色仍具信号价值。

/** 域标签文案：数据层只存 [LogDomain] 枚举 key，文案在此唯一映射（AGENTS：新增文本须走 i18n）。 */
private val LogDomain.label: String
    @Composable get() = when (this) {
        LogDomain.Server -> appStringResource(AppStrings.log_viewer_domain_server)
        LogDomain.Library -> appStringResource(AppStrings.log_viewer_domain_library)
        LogDomain.Search -> appStringResource(AppStrings.log_viewer_domain_search)
        LogDomain.Favorites -> appStringResource(AppStrings.log_viewer_domain_favorites)
        LogDomain.Playback -> appStringResource(AppStrings.log_viewer_domain_playback)
        LogDomain.Danmaku -> appStringResource(AppStrings.log_viewer_domain_danmaku)
        LogDomain.Image -> appStringResource(AppStrings.log_viewer_domain_image)
    }

/** 层标签文案：由 [deriveLayer] 派生，非调用方声明。 */
private val LogLayer.label: String
    @Composable get() = when (this) {
        LogLayer.Business -> appStringResource(AppStrings.log_viewer_layer_business)
        LogLayer.Cache -> appStringResource(AppStrings.log_viewer_layer_cache)
        LogLayer.Transport -> appStringResource(AppStrings.log_viewer_layer_transport)
    }

/**
 * 请求用途文案：数据层只存稳定 key（[LogContext.EXTRA_REQUEST_KIND]），文案在此唯一映射
 * （AGENTS：新增用户可见文本须走 i18n）。
 *
 * 未知 key 按原样返回而非吞成空——与 `logPageLabel` 同一取舍：新增用途若忘记补映射，露出内部 key
 * 能被一眼发现，吞掉则会静默混作一团。
 */
@Composable
private fun requestKindLabel(kind: String): String = when (kind) {
    LogContext.REQUEST_KIND_DANMAKU_SEARCH -> appStringResource(AppStrings.log_viewer_request_danmaku_search)
    LogContext.REQUEST_KIND_DANMAKU_BANGUMI -> appStringResource(AppStrings.log_viewer_request_danmaku_bangumi)
    LogContext.REQUEST_KIND_DANMAKU_COMMENT -> appStringResource(AppStrings.log_viewer_request_danmaku_comment)
    else -> kind
}

/**
 * 后台来源（同步 / 会话恢复）chip 的**固定语义色**，明 / 暗各一。
 *
 * 语义色不跟主题种子走——同 [httpStatusColor] 的绿 / 橙、`LogLevel.color` 的等级色：它们是「这一类信息」
 * 的固定标识，随种子色漂移就失去识别价值。
 *
 * 为什么从 `colorScheme.outline` 换过来：`.6` 选的 `outline` 与 `primary`（页面 / 域 chip）**同色相、
 * 只差饱和度**（实测 `outline #74777F` S≈5% vs `primary #2E58BF` S≈61%），真机实测两者**不可分辨**，
 * 「我点的页面」与「后台在跑」扫一眼分不出来。改用色相轴上干净的一个色位——蓝（primary）/ 绿
 * `2E7D32`（2xx）/ 橙 `FFA726`（3xx、警告）/ 红（error）均已占用，紫（约 270°）未被占用。
 *
 * 两档取自 Material Purple 700 / 200：浅底用深紫以保证对比度（浅色 surface 上 ≈8.2:1），
 * 深底用浅紫（AMOLED 纯黑底上 ≈8.8:1）。明暗判定沿用本仓既有口径
 * `background.luminance() < 0.5f`（见 `ColorScheme.cardHighlightShadow`、`DetailsScreen` 的
 * `isDarkTheme`）——不用 `isSystemInDarkTheme()`：那是**系统**设置，应用内强制浅/深色时会给错答案。
 *
 * `TintedChip` 的实际观感是「文字 = 本色、底色 = 本色 alpha 0.15」，两档按此比对可读性。
 */
private val BackgroundOriginColorLight = Color(0xFF7B1FA2) // Purple 700
private val BackgroundOriginColorDark = Color(0xFFCE93D8) // Purple 200

@Composable
private fun backgroundOriginColor(): Color =
    if (MaterialTheme.colorScheme.background.luminance() < 0.5f) {
        BackgroundOriginColorDark
    } else {
        BackgroundOriginColorLight
    }

/**
 * HTTP 状态码着色：2xx 绿、3xx 橙、4xx/5xx 错误色。
 * 常态码也带底（用户选择），异常靠颜色本身跳出，并与左侧等级点（maxLevel 因 Warning/Error 变色）双重提示。
 */
@Composable
private fun httpStatusColor(statusText: String): Color {
    val statusCode = statusText.toIntOrNull()
    val semantic = MaterialTheme.colorScheme.semanticColors
    return when {
        statusCode == null -> MaterialTheme.colorScheme.onSurfaceVariant
        statusCode in 200..299 -> semantic.success
        statusCode in 300..399 -> semantic.warning
        else -> semantic.error
    }
}

/** 带底色标签：域 / 层 / 缓存 / 状态码共用同一形状与内距，使跨层级形态一致（原先各处自行拼装）。 */
@Composable
internal fun TintedChip(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        color = color,
        modifier = modifier
            .background(color = color.copy(alpha = 0.15f), shape = RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/**
 * 该归属是否为「非页面发起方」（后台同步 / 启动期会话恢复）的保留取值。
 *
 * 这两类节点的首位 chip 用中性色（outline），并在其后追加一个**功能 chip**（业务域）——为什么只在这
 * 两类放开功能 chip：它们的域来自数据源层、是准确的；而页面归属为空的普通节点其域标注并不可靠
 * （缓存层多处硬写 `LogDomain.Library`），给所有节点都加功能 chip 会把「收藏页同时显示 [收藏][媒体库]」
 * 这类既有缺陷暴露成用户可见的矛盾。故适用面严格限于这两个保留取值。
 */
private fun String?.isBackgroundOrigin(): Boolean =
    this == LogEntry.PAGE_SCOPE_SYNC || this == LogEntry.PAGE_SCOPE_SESSION_RESTORE

/** 弱化次位文字：服务器名、图片页面/类型、发出方类名等身份信息，不带底、不抢视觉重心。 */
@Composable
internal fun SubtleLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

/** 缓存标签文案与配色：命中用中性柔和色（tertiary），回源用强调色（primary）——回源不是错误。 */
@Composable
private fun cacheChipLabelAndColor(cacheResult: String): Pair<String, Color> = when (cacheResult) {
    LogContext.CACHE_RESULT_HIT_FRESH ->
        appStringResource(AppStrings.log_viewer_cache_fresh) to MaterialTheme.colorScheme.tertiary
    LogContext.CACHE_RESULT_HIT_STALE ->
        appStringResource(AppStrings.log_viewer_cache_stale) to MaterialTheme.colorScheme.tertiary
    LogContext.CACHE_RESULT_REFRESHED ->
        appStringResource(AppStrings.log_viewer_cache_refreshed) to MaterialTheme.colorScheme.tertiary
    // 陈旧命中但刷新以失败/取消收尾：都不是「还在刷」，故不能沿用「刷新中」。
    // 两者仍是「命中」系，色位与其它缓存态一致（tertiary）——失败也是刷新这件事的结局，不是请求错误。
    LogContext.CACHE_RESULT_STALE_REFRESH_FAILED ->
        appStringResource(AppStrings.log_viewer_cache_stale_failed) to MaterialTheme.colorScheme.tertiary
    LogContext.CACHE_RESULT_STALE_REFRESH_CANCELLED ->
        appStringResource(AppStrings.log_viewer_cache_stale_cancelled) to MaterialTheme.colorScheme.tertiary
    else ->
        appStringResource(AppStrings.log_viewer_cache_network) to MaterialTheme.colorScheme.primary
}

private val LogLevel.icon: ImageVector
    get() = when (this) {
        LogLevel.Verbose -> MingCuteIcons.InformationLine
        LogLevel.Debug -> MingCuteIcons.BugLine
        LogLevel.Info -> Icons.Default.Info
        LogLevel.Warning -> Icons.Default.Warning
        LogLevel.Error -> Icons.Default.Error
    }

private val LogLevel.color: Color
    @Composable get() = when (this) {
        LogLevel.Verbose -> MaterialTheme.colorScheme.onSurfaceVariant
        LogLevel.Debug -> MaterialTheme.colorScheme.primary
        LogLevel.Info -> MaterialTheme.colorScheme.semanticColors.info
        LogLevel.Warning -> MaterialTheme.colorScheme.semanticColors.warning
        LogLevel.Error -> MaterialTheme.colorScheme.semanticColors.error
    }

/**
 * 日志时间列：按**系统时区**显示「时:分:秒.毫秒」。
 *
 * 原实现用纯算术 `timestamp / 3600 % 24` 取模，等价于恒按 UTC 显示——用户在 UTC+8 看到的时间比系统
 * 时钟早 8 小时，与播放器时钟等其它界面对不上，也容易在排查时误判事件先后。改用平台时区换算
 * （[formatLocalTimeOfDay]，JVM `ZoneId.systemDefault()`）。
 *
 * 平台换算失败时回退到原始 epoch 毫秒数值：宁可显示一个明显异常的裸数字，也不伪造一个看似正常
 * 却错误的时刻。
 */
internal fun formatTimestamp(timestamp: Long): String =
    formatLocalTimeOfDay(timestamp) ?: timestamp.toString()
