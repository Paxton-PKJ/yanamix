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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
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
import me.paxton.yanamix.ui.foundation.shortcut.desktopTextInputShortcutGuard
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.foundation.component.SeverityBadge
import me.paxton.yanamix.ui.foundation.icon.MingCuteIcons
import me.paxton.yanamix.ui.foundation.theme.semanticColors
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogEntry
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogLevel
import me.paxton.yanamix.ui.strings.AppPlurals
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appPluralStringResource
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * mpv 后端日志视图。
 *
 * 与应用日志视图**并列**而非替换：结构（会话 → 模块 → 行）与筛选维度（等级 / 模块 / 搜索）都按 mpv 日志
 * 的实际形态设计，而视觉语汇（[TintedChip] / [SubtleLabel] / 卡片层级 / 时间列 / 等级点）与展开交互全部
 * 复用应用日志侧的既有组件，使两个源看起来是同一个查看器的两页，而不是两套 UI。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MpvLogViewerScreen(
    state: MpvLogViewerUiState,
    onQueryChange: (String) -> Unit,
    onMinLevelSelected: (MpvLogLevel?) -> Unit,
    onToggleModule: (String) -> Unit,
    onClearModuleSelection: () -> Unit,
) {
    // 搜索框文本同步保存在 UI 层：筛选结果要经后台建树才回到 state，若输入框直接显示 state.filter.query，
    // 两次按键之间旧值会把输入框打回去，快速输入时丢字。放在 when 之外，使 Loading/Error 往返也不丢输入。
    var queryText by remember {
        mutableStateOf((state as? MpvLogViewerUiState.Content)?.filter?.query.orEmpty())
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
        when (state) {
            is MpvLogViewerUiState.Loading -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }

            is MpvLogViewerUiState.Error -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Error,
                        contentDescription = null,
                        modifier = Modifier.size(48.dp),
                        tint = MaterialTheme.colorScheme.error,
                    )
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            is MpvLogViewerUiState.Content -> {
                MpvLogFilterBar(
                    state = state,
                    query = queryText,
                    onQueryChange = onQueryTextChange,
                    onMinLevelSelected = onMinLevelSelected,
                    onToggleModule = onToggleModule,
                    onClearModuleSelection = onClearModuleSelection,
                )

                Spacer(Modifier.height(8.dp))

                if (state.sessions.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            // 两种空态语义不同，必须分开：一个是「还没开始播放」（正常，等着即可），
                            // 另一个是「有日志但被筛掉了」（用户需要知道该放宽筛选，否则会误以为没采集到）。
                            text = appStringResource(
                                if (state.totalCount == 0) {
                                    AppStrings.log_viewer_mpv_empty_none
                                } else {
                                    AppStrings.log_viewer_mpv_empty_filtered
                                },
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    val expandedSessions = remember { mutableStateMapOf<Long, Boolean>() }
                    val expandedModules = remember { mutableStateMapOf<String, Boolean>() }
                    val listState = rememberLazyListState()

                    // 贴顶跟随：与应用日志侧同一机制、同一理由。新的播放会话会插到列表**头部**，
                    // 而 LazyColumn 以 key 锚定首个可见项，不处理的话视口会被推下去、新会话看不见。
                    // followTop 只在用户滚动停下时重判（插入引起的索引位移不是用户滚动，不应清标志）。
                    var followTop by remember { mutableStateOf(true) }
                    LaunchedEffect(listState) {
                        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
                            if (!scrolling) {
                                followTop = listState.firstVisibleItemIndex == 0 &&
                                    listState.firstVisibleItemScrollOffset == 0
                            }
                        }
                    }
                    val topSessionId = state.sessions.firstOrNull()?.sessionId
                    LaunchedEffect(topSessionId) {
                        if (followTop) listState.scrollToItem(0)
                    }

                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().testTag(MpvLogViewerListTestTag),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(items = state.sessions, key = { "mpv-session-${it.sessionId}" }) { session ->
                            MpvSessionCard(
                                node = session,
                                // 最新会话默认展开：进来就要看到当前这次播放，不该先点一下。
                                // 更早的会话默认收起，避免一屏塞满历史。
                                expanded = expandedSessions[session.sessionId]
                                    ?: (session.sessionId == topSessionId),
                                onToggle = {
                                    val current = expandedSessions[session.sessionId]
                                        ?: (session.sessionId == topSessionId)
                                    expandedSessions[session.sessionId] = !current
                                },
                                isModuleExpanded = { expandedModules[it] ?: false },
                                onToggleModule = { key ->
                                    expandedModules[key] = !(expandedModules[key] ?: false)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

internal const val MpvLogViewerListTestTag = "mpv-log-viewer-list"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MpvLogFilterBar(
    state: MpvLogViewerUiState.Content,
    query: String,
    onQueryChange: (String) -> Unit,
    onMinLevelSelected: (MpvLogLevel?) -> Unit,
    onToggleModule: (String) -> Unit,
    onClearModuleSelection: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = appStringResource(AppStrings.log_viewer_mpv_count_summary, state.totalCount, state.matchedCount),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // 搜索只作用于当前源（mpv）。应用日志侧本就没有搜索，故这里新增不影响其行为。
        // mpv 正文是自由文本且信息密度高（编解码器名、分辨率、错误串），子串匹配是最实用的定位手段。
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth().desktopTextInputShortcutGuard(),
            singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(
                            imageVector = Icons.Default.Clear,
                            contentDescription = appStringResource(AppStrings.log_viewer_mpv_clear_search),
                        )
                    }
                }
            } else {
                null
            },
            placeholder = {
                Text(
                    text = appStringResource(AppStrings.log_viewer_mpv_search_placeholder),
                )
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            textStyle = MaterialTheme.typography.bodySmall,
        )

        // 等级筛选做成 chip 而不是沿用应用日志顶栏的下拉菜单：mpv 侧本来就有模块 chip 一行，
        // 等级同为 chip 才是同一形态；且 mpv 只有 5 档实际会到达（Fatal..Verbose），一行放得下，
        // 比"点开下拉再选"少一次交互。语义是**最低等级**，与应用日志的等级筛选一致。
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = state.filter.minLevel == null,
                onClick = { onMinLevelSelected(null) },
                label = { Text(appStringResource(AppStrings.log_viewer_mpv_all_levels)) },
            )
            // 倒序展示（Fatal 在前）：严重的在左手边，与"先看错误"的排查顺序一致。
            MpvLogLevel.entries.reversed().forEach { level ->
                FilterChip(
                    selected = state.filter.minLevel == level,
                    onClick = { onMinLevelSelected(level) },
                    label = { Text(level.label) },
                )
            }
        }

        // 模块 chip 由**当前等级/搜索筛选后**的结果动态生成，不预设任何 mpv 模块名清单：
        // mpv 的 prefix 取决于实际启用的 VO/AO/解码器与片源容器，写死一张表必然既有遗漏又有永不出现的死项。
        // 不设数量上限（AGENTS：不加无依据的上限）——FlowRow 自动折行，且 mpv 的模块集天然有界；
        // 按条数降序使噪声大户排在最前，一眼就能点掉。
        if (state.availableModules.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = state.filter.modules.isEmpty(),
                    onClick = onClearModuleSelection,
                    label = { Text(appStringResource(AppStrings.log_viewer_mpv_all_modules)) },
                )
                state.availableModules.forEach { facet ->
                    FilterChip(
                        selected = facet.prefix in state.filter.modules,
                        onClick = { onToggleModule(facet.prefix) },
                        label = { Text("${facet.prefix} ${facet.count}") },
                    )
                }
            }
        }
    }
}

/** 顶层节点卡片：一次播放会话。视觉与应用日志的操作节点一致（同色位、同层级、同展开交互）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MpvSessionCard(
    node: MpvSessionNode,
    expanded: Boolean,
    onToggle: () -> Unit,
    isModuleExpanded: (String) -> Boolean,
    onToggleModule: (String) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (expanded) {
                            Icons.Default.KeyboardArrowDown
                        } else {
                            Icons.AutoMirrored.Filled.KeyboardArrowRight
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    SeverityBadge(
                        label = node.maxLevel.label,
                        icon = node.maxLevel.icon,
                        color = node.maxLevel.color,
                    )
                    Text(
                        text = node.sessionTitle(),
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

                // 缩进对齐标题（箭头 20 + 间距 8 + 等级点 10 + 间距 8 = 46dp），与应用日志侧一致。
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(start = 46.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // 首位 chip 用 primary，与应用日志的「页面归属」同色位：两者都回答「这是哪儿的日志」。
                    TintedChip(
                        text = appStringResource(AppStrings.log_viewer_mpv_session_chip, node.sessionId),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    // 最高等级只在值得注意时才挂 chip：正常播放整屏都是 Info/Verbose，逐节点挂一个
                    // 「信息」chip 是零信息量的噪声（与 ADR-0048 消除的跨层冗余同类）。
                    if (node.maxLevel >= MpvLogLevel.Warn) {
                        TintedChip(text = node.maxLevel.label, color = node.maxLevel.color)
                    }
                    SubtleLabel(
                        appStringResource(
                            AppStrings.mpv_session_summary,
                            appPluralStringResource(AppPlurals.mpv_module_count, node.modules.size, node.modules.size),
                            appPluralStringResource(AppPlurals.log_entry_count, node.entryCount, node.entryCount),
                        ),
                    )
                }
            }

            if (expanded) {
                node.modules.forEach { module ->
                    val key = "${node.sessionId}/${module.prefix}"
                    MpvModuleCard(
                        node = module,
                        expanded = isModuleExpanded(key),
                        onToggle = { onToggleModule(key) },
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
            }
        }
    }
}

/**
 * 二级节点卡片：会话内的一个 mpv 模块。
 *
 * 折叠态显示**最近一条正文**作为摘要，与应用日志请求子节点显示 `用途 · 主机 → 状态码` 同一思路：
 * 让「不展开就能判断这个模块出了什么事」成立，否则会话下十几个模块名对着看不出所以然。
 */
@Composable
private fun MpvModuleCard(
    node: MpvModuleNode,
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
            modifier = Modifier.fillMaxWidth().padding(10.dp),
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
                    imageVector = if (expanded) {
                        Icons.Default.KeyboardArrowDown
                    } else {
                        Icons.AutoMirrored.Filled.KeyboardArrowRight
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                SeverityBadge(
                    label = node.maxLevel.label,
                    icon = node.maxLevel.icon,
                    color = node.maxLevel.color,
                    compact = true,
                )
                Text(
                    text = node.prefix,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = node.entries.lastOrNull()?.line.orEmpty(),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                SubtleLabel(
                    appPluralStringResource(AppPlurals.log_entry_count, node.entries.size, node.entries.size),
                )
            }

            if (expanded) {
                node.entries.forEach { entry ->
                    MpvLogRow(entry = entry, modifier = Modifier.padding(start = 10.dp))
                }
            }
        }
    }
}

/**
 * 日志行：素行而非卡片。
 *
 * 展开一个模块常常是几百条，逐条套卡片会让视觉重量压过层级本身、也拖慢滚动；
 * 应用日志侧对散日志的处理同理（ADR-0048 决策 8）。模块名不在行内重复——父节点已给出。
 */
@Composable
private fun MpvLogRow(entry: MpvLogEntry, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        SubtleLabel(formatTimestamp(entry.timestamp))
        SeverityBadge(
            label = entry.level.label,
            icon = entry.level.icon,
            color = entry.level.color,
            compact = true,
        )
        Text(
            text = entry.line,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * 会话标题。
 *
 * 会话号 0 是「首次 load 之前」到达的日志（native runtime 解包、mpv_create/initialize、属性写入等）。
 * 它不是某一次播放，故给专门文案而不是显示「会话 #0」——那会让人以为存在第 0 次播放。
 */
@Composable
private fun MpvSessionNode.sessionTitle(): String = label
    ?: if (sessionId == 0L) {
        appStringResource(AppStrings.log_viewer_mpv_session_init)
    } else {
        appStringResource(AppStrings.log_viewer_mpv_session_playback, sessionId)
    }

/**
 * mpv 级别文案。
 *
 * 保留 mpv 自己的七档命名而不压到应用日志的五档：`Fatal` 与 `Error`、`Verbose` 与 `Debug` 在 mpv 语境下
 * 是不同的东西，映射成应用日志的 `Error`/`Verbose` 会丢掉排查依据（原始数值级别也仍保留在
 * [MpvLogEntry.rawLevel] 里，便于与 mpv 文档直接对照）。
 */
private val MpvLogLevel.label: String
    @Composable get() = when (this) {
        MpvLogLevel.Trace -> appStringResource(AppStrings.log_viewer_mpv_level_trace)
        MpvLogLevel.Debug -> appStringResource(AppStrings.log_viewer_level_debug)
        MpvLogLevel.Verbose -> appStringResource(AppStrings.log_viewer_level_verbose)
        MpvLogLevel.Info -> appStringResource(AppStrings.log_viewer_level_info)
        MpvLogLevel.Warn -> appStringResource(AppStrings.log_viewer_mpv_level_warn)
        MpvLogLevel.Error -> appStringResource(AppStrings.log_viewer_level_error)
        MpvLogLevel.Fatal -> appStringResource(AppStrings.log_viewer_mpv_level_fatal)
    }

private val MpvLogLevel.icon: ImageVector
    get() = when (this) {
        MpvLogLevel.Trace, MpvLogLevel.Verbose -> MingCuteIcons.InformationLine
        MpvLogLevel.Debug -> MingCuteIcons.BugLine
        MpvLogLevel.Info -> Icons.Default.Info
        MpvLogLevel.Warn -> Icons.Default.Warning
        MpvLogLevel.Error, MpvLogLevel.Fatal -> Icons.Default.Error
    }

/** 等级配色：与应用日志侧同一套语义色 token，满足浅色/深色/AMOLED/动态主题对比度要求。 */
private val MpvLogLevel.color: Color
    @Composable get() = when (this) {
        MpvLogLevel.Trace, MpvLogLevel.Debug -> MaterialTheme.colorScheme.onSurfaceVariant
        MpvLogLevel.Verbose -> MaterialTheme.colorScheme.onSurfaceVariant
        MpvLogLevel.Info -> MaterialTheme.colorScheme.semanticColors.info
        MpvLogLevel.Warn -> MaterialTheme.colorScheme.semanticColors.warning
        MpvLogLevel.Error, MpvLogLevel.Fatal -> MaterialTheme.colorScheme.semanticColors.error
    }
