package me.paxton.yanamix.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.danmaku.ui.DanmakuHost
import me.paxton.yanamix.danmaku.ui.DanmakuHostState
import me.paxton.yanamix.danmaku.ui.DanmakuPlaybackDiagnosticEvent
import me.paxton.yanamix.danmaku.ui.rememberDanmakuHostState
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.pageScopeContextElement
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.ui.foundation.text.rememberFontFamilyFromFile
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerState

private const val TAG = "PlayerDanmakuEffect"

/**
 * 播放器的日志页面标识。须与 `AppRoute.Player` 的类简单名一致——`logPageLabel` 按该名映射为「播放器」。
 * 播放器是覆盖层、不入标签栈，故拿不到壳层 entryHolder 的自动注入，需在此显式声明。
 */
internal const val PlayerPageScope = "Player"

/**
 * 播放器弹幕编排控制器：聚合弹幕渲染内容、控制面板内容与交互回调。
 *
 * - [danmakuContent]：渲染 [DanmakuHost] 的 composable lambda，挂载到视频层之上、控件之下。
 * - [panelContent]：渲染 [DanmakuControlPanel] 的 composable lambda，由控制层弹幕按钮触发弹出。
 * - [panelState]：面板交互状态（即时渲染参数 + 源启停 + 手动选集搜索状态）。
 */
internal class PlayerDanmakuController(
    val danmakuContent: (@Composable () -> Unit)?,
    val panelContent: @Composable () -> Unit,
    val panelState: DanmakuPanelState,
)

@Composable
internal fun rememberPlayerDanmakuController(
    player: MediaPlayer,
    media: PlayerMedia?,
    mediaRef: MediaRef?,
    danmakuUseCase: DanmakuUseCase,
    settingsRepository: DanmakuSettingsRepository,
    danmakuFontStore: DanmakuFontStore,
    logger: AppLogger? = null,
    // 诊断场景对照：仅本次 Host 不画描边（strokeWidth=0），不写用户配置。普通播放为 false。
    diagnosticStrokeOff: Boolean = false,
): PlayerDanmakuController {
    val config by settingsRepository.observeConfig().collectAsState(initial = DanmakuConfig())
    // 已导入字体列表：供面板字体选择器列出，并把 config.fontId 解析到磁盘文件路径加载为 FontFamily。
    val fonts by settingsRepository.observeFonts().collectAsState(initial = emptyList())
    // 屏蔽词列表：在渲染层以谓词形式即时过滤（不重拉网络、不重排轨道），D5 设置页与 D6 overlay 面板共享同一持久化源。
    val blocklist by settingsRepository.observeBlocklist().collectAsState(initial = emptyList())

    val panelState = remember { DanmakuPanelState() }
    panelState.updateConfig(config)

    val danmakuState = rememberDanmakuHostState(if (diagnosticStrokeOff) config.copy(strokeWidth = 0f) else config)
    // 字体/粗体解析放在 danmakuContent lambda 内（见 lambda 处注释），不在此外层作用域解析。
    // 不在此保留 `resolvedDanmaku` 副本：弹幕数据的唯一持有者就是 Host 的 `DanmakuHostState`（各加载路径
    // 经 repopulate 装载），seek 由 `danmakuState.seek(posMs)` 在已装载数据上换位置——不再需要（也不再允许）
    // 编排层另存一份「上一次匹配结果」当作 seek 的回补数据源。
    // 弹幕全程发生在播放器内，故把播放器页面归属绑进本控制器的作用域，使弹幕链路（用例 → 弹幕源
    // client → HTTP）的日志自动带上「播放器」（ADR-0048 决策 15）。
    //
    // 为什么要在此单独绑定：播放器是覆盖层、不入标签栈，其协程来自 rememberCoroutineScope() 而非
    // 壳层 entryHolder 作用域，拿不到那条自动注入路径。
    val playerPageScope = rememberCoroutineScope()
    val coroutineScope = remember(playerPageScope) {
        CoroutineScope(playerPageScope.coroutineContext + pageScopeContextElement(PlayerPageScope))
    }

    // 弹幕装载归属协调器：把自动匹配 / 手动绑定 / 重新匹配 / 手动选集统一成单一「当前有效请求」，用媒体身份
    // + 请求令牌保证异步结果只归属其发起时的媒体与请求（见 [PlayerDanmakuLoader]）。身份 = media + mediaRef，
    // 均为结构化相等，故相同媒体的普通重组不改变 key、不触发重载。
    val mediaIdentity = media?.let { DanmakuMediaIdentity(it, mediaRef) }
    val danmakuLoader = remember(coroutineScope, danmakuState, panelState) {
        PlayerDanmakuLoader(
            scope = coroutineScope,
            useCase = danmakuUseCase,
            settingsRepository = settingsRepository,
            host = DanmakuHostLoadTarget(danmakuState),
            panelState = panelState,
            logger = logger,
        )
    }
    // 媒体身份进入/变化、或弹幕总开关 enabled 变化时触发装载。key 含 enabled：false→true 会为**当前媒体**
    // 重新触发（旧实现只以 media 为 key，关闭后再开启不会加载，见 implementation-audit.md 编排层事项 2）。
    // key **只**含 identity 与 enabled 这两个布尔/结构化相等的量，不含其它 config 字段，故字体/透明度等变更
    // 不会触发重拉；相同身份已成功装载时由 loader 保留数据、不重拉（手动选择/绑定语义得以保留）。
    LaunchedEffect(mediaIdentity, config.enabled) {
        danmakuLoader.onMediaScopeChanged(mediaIdentity, config.enabled)
    }
    // 退出组合期：作废并取消仍在途的装载，清理匹配信息。
    DisposableEffect(danmakuLoader) {
        onDispose { danmakuLoader.dispose() }
    }

    // 播放器事件同步。弹幕时钟只在「播放器想播 && 首帧已渲染 && 未在缓冲」时推进：mpv 在
    // file-loaded 即报 Playing（此时视频输出尚未配置、画面还在加载转圈），且播放中途 buffering 时
    // 画面卡住，若此刻仍放行弹幕会出现「视频未加载/缓冲中弹幕仍在播」。与桌面视频遮罩同口径。
    LaunchedEffect(player, danmakuState) {
        var wantsPlay = false
        var firstFrameRendered = false
        var buffering = false
        // 弹幕时钟当前倍率：随 SpeedChanged 更新，供每次 PositionChanged 重锚时沿用。此前 syncPosition 硬编码
        // 传 1.0f，会把 updateSpeed 设的倍率在下一个位置刷新时覆盖回 1.0×，导致变速下弹幕仍按原速滚动。
        var clockSpeed = 1.0f
        fun applyClock() {
            danmakuState.setPaused(!(wantsPlay && firstFrameRendered && !buffering))
        }
        player.events.collect { event ->
            // 临时诊断（默认关闭）：在既有事件消费**旁**记录高频「位置变更」之外的**低频播放边界**到达时刻，
            // 供帧 CSV 与 JFR 用共同 session UUID 对齐。只向时间线 sink 广播，**不**读/写任何状态机字段，
            // 因此**不改变**下面 `when` 的处理顺序、暂停或重锚语义（探针关闭时 sink 为空，此调用立即返回）。
            danmakuState.recordPlaybackBoundary(event)
            when (event) {
                is PlayerEvent.PositionChanged -> {
                    val posMs = event.position.position.inWholeMilliseconds
                    danmakuState.syncPosition(
                        positionMs = posMs,
                        speed = clockSpeed,
                    )
                }
                PlayerEvent.FirstFrameRendered -> {
                    firstFrameRendered = true
                    applyClock()
                }
                is PlayerEvent.BufferingChanged -> {
                    buffering = event.buffering.isBuffering
                    applyClock()
                }
                is PlayerEvent.StateChanged -> {
                    when (event.to) {
                        PlayerState.Playing -> {
                            wantsPlay = true
                            applyClock()
                        }
                        PlayerState.Paused -> {
                            wantsPlay = false
                            applyClock()
                        }
                        PlayerState.Loading -> {
                            // 切集/重载：首帧重新计，弹幕清空冻结，等新一集首帧；位置游标复位（新一集从头计）。
                            wantsPlay = false
                            firstFrameRendered = false
                            buffering = false
                            danmakuState.setPaused(true)
                            // 清场交给协调器的显式生命周期入口：effect 不再直接 repopulate(emptyList())。直接清空会让
                            // 协调器不知道数据已被清掉（loadedIdentity 仍标成功 → 同媒体再开因「已装载」早退而不重拉，
                            // 可能永久空屏）；该入口同时决定「保留在途请求」还是「补一次有效重载」。
                            // 时钟暂停（setPaused）与首帧复位仍留在 effect 本处。
                            danmakuLoader.onPlaybackLoading()
                        }
                        else -> {}
                    }
                }
                is PlayerEvent.SeekCompleted -> {
                    val posMs = event.position.position.inWholeMilliseconds
                    // seek 复用**已装载到 Host 的那份数据的时间索引**（只换位置、不重传数据）：既不再对同一份
                    // 数据重复排序/错峰，也不会像旧的 `repopulate(resolvedDanmaku, …)` 那样把「上一次匹配的
                    // resolvedDanmaku」在迟到 seek 里带回渲染层（切集后旧集数据、或新集结果尚未返回时的旧集数据）。
                    danmakuState.seek(posMs)
                }
                is PlayerEvent.SpeedChanged -> {
                    clockSpeed = event.speed.rate
                    danmakuState.updateSpeed(event.speed.rate)
                }
                else -> {}
            }
        }
    }

    // 屏蔽词谓词注入：在父组合作用域用 LaunchedEffect(blocklist) 编译谓词并直接 setBlockPredicate 到 state。
    // blocklist 是 collectAsState，在此组合体直接读取（作 LaunchedEffect 的 key）→ 订阅本作用域（同 composition）；
    // blocklist 变更 → 本 LaunchedEffect 重启 → 重编谓词 → setBlockPredicate（内对已显示集合 removeAll 命中项即时
    // 消失，emitNewDanmaku 后续用新谓词跳过）。不放 danmakuContent lambda 内：lambda 实际在 overlay 独立 composition
    // invoke，跨 composition 订阅 collectAsState 不可靠（字体靠同 composition 的 danmakuState.config 生效，不能证明
    // blocklist 跨 composition 订阅成立）。setBlockPredicate 是普通函数，可在 LaunchedEffect 调用，无需走 composable 参数。
    LaunchedEffect(blocklist) {
        val active = blocklist.filter { it.enabled }
        val keywords = active.filterNot { it.isRegex }.map { it.pattern }
        val regexes = active.filter { it.isRegex }
            .mapNotNull { runCatching { Regex(it.pattern) }.getOrNull() }
        danmakuState.setBlockPredicate { danmaku ->
            val text = danmaku.text
            keywords.any { text.contains(it, ignoreCase = true) } ||
                regexes.any { it.containsMatchIn(text) }
        }
    }

    // 配置即时下发 + 持久化
    val onConfigChange: (DanmakuConfig) -> Unit = { newConfig ->
        val enabledChanged = panelState.config.enabled != newConfig.enabled
        panelState.updateConfig(newConfig)
        danmakuState.updateConfig(newConfig)
        if (enabledChanged) {
            coroutineScope.launch {
                try {
                    settingsRepository.setConfig(newConfig)
                    logDanmakuToggle(logger, newConfig.enabled)
                } catch (error: Throwable) {
                    logDanmakuToggle(logger, newConfig.enabled, error)
                    throw error
                }
            }
        } else {
            coroutineScope.launch { settingsRepository.setConfig(newConfig) }
        }
    }

    // 屏蔽词增删改：均写回同一持久化源（observeBlocklist 会驱动 blocklist 重组 → 谓词重编译 → 即时生效），
    // D5 设置页与 D6 overlay 面板共享同一 setBlocklist 通道，互相同步。
    val onAddBlocklistEntry: (String, Boolean) -> Unit = { pattern, isRegex ->
        val trimmed = pattern.trim()
        if (trimmed.isNotEmpty() && blocklist.none { it.pattern == trimmed }) {
            coroutineScope.launch {
                settingsRepository.setBlocklist(blocklist + BlocklistEntry(pattern = trimmed, isRegex = isRegex))
            }
        }
    }
    val onRemoveBlocklistEntry: (BlocklistEntry) -> Unit = { entry ->
        coroutineScope.launch {
            settingsRepository.setBlocklist(blocklist.filterNot { it.pattern == entry.pattern })
        }
    }
    val onToggleBlocklistEntry: (BlocklistEntry, Boolean) -> Unit = { entry, enabled ->
        coroutineScope.launch {
            settingsRepository.setBlocklist(
                blocklist.map { if (it.pattern == entry.pattern) it.copy(enabled = enabled) else it },
            )
        }
    }

    // 重新匹配：委托给装载协调器（开启新的有效请求，latest-request-wins）。
    val onRematch: () -> Unit = { danmakuLoader.rematch() }

    val onManualSearch: (String) -> Unit = { keyword ->
        if (keyword.isNotBlank()) {
            panelState.beginManualSearch()
            coroutineScope.launch {
                // 带上当前播放媒体的季/集，让手动搜索结果打分能区分「哪一集更贴近当前播放集」，
                // 而非仅按番名相似度（同一番剧每集恒为满分）。仅关键词由用户输入替换。
                val episode = media?.episodeContext?.current
                val query = DanmakuSearchQuery(
                    title = keyword,
                    season = episode?.seasonNumber,
                    episode = episode?.episodeNumber,
                    // 父剧首播年份（ADR-0033 §13），让手动搜索结果也能用年份维度区分同名不同年。
                    year = media?.episodeContext?.seriesYear,
                    duration = media?.duration,
                )
                // 包一层 trace：使用例层的「手动搜索弹幕」日志、各源的 HTTP 请求子节点与下面的 UI 层
                // 失败日志聚成一个操作节点（此前 UI 侧失败只更新面板状态、完全不记日志）。
                withNewTrace {
                    when (val result = danmakuUseCase.search(query)) {
                        is DomainResult.Success -> {
                            // search 已返回按源分组的 DanmakuSourceSearchResult（ADR-0032），直接填充面板。
                            panelState.manualSearchSuccess(result.value)
                        }
                        is DomainResult.Failure -> {
                            panelState.manualSearchFailure(result.error.message)
                            logger?.log(
                                LogLevel.Warning,
                                TAG,
                                "手动搜索弹幕失败: keyword='$keyword', ${result.error.message}",
                                context = danmakuUiLogContext(),
                            )
                        }
                    }
                }
            }
        }
    }

    // 加载某源 Tab 内所有条目的弹幕数量（search/bangumi 不返回逐集数，须对单集额外 fetch）。
    // 只在用户切到该源 Tab 时触发，跳过已有状态的条目，并发拉取；单条失败不影响其他条。
    val onLoadCounts: (String) -> Unit = { providerId ->
        val source = panelState.manualSearchResults.find { it.providerId == providerId }
        if (source != null) {
            val pending = source.matches.filter { match ->
                DanmakuPanelState.countKey(match.providerId, match.episodeId) !in panelState.manualCounts
            }
            if (pending.isNotEmpty()) {
                panelState.beginCounts(
                    pending.map { DanmakuPanelState.countKey(it.providerId, it.episodeId) },
                )
                pending.forEach { match ->
                    val key = DanmakuPanelState.countKey(match.providerId, match.episodeId)
                    coroutineScope.launch {
                        // 每条数量查询各自一个 trace（不共用）：它们是并发的独立取数，共用 trace 会把几十条
                        // 混进一个节点、各自的 HTTP 子节点无从对应到具体条目。
                        withNewTrace {
                            when (val result = danmakuUseCase.countDanmaku(match.providerId, match.episodeId)) {
                                is DomainResult.Success -> panelState.countSuccess(key, result.value)
                                is DomainResult.Failure -> {
                                    panelState.countFailure(key)
                                    logger?.log(
                                        LogLevel.Warning,
                                        TAG,
                                        "弹幕数量拉取失败: providerId=${match.providerId}, episodeId=${match.episodeId}, ${result.error.message}",
                                        context = danmakuUiLogContext(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 手动选集：委托给装载协调器（按 match 来源的 providerId 路由 fetch；用发起请求时捕获的 mediaRef 持久化绑定）。
    val onManualSelect: (ManualSelectItem) -> Unit = { item ->
        danmakuLoader.manualSelect(item, mediaRef)
    }

    val danmakuContent: (@Composable () -> Unit)? = if (config.enabled) {
        // 字体/粗体必须在 lambda 调用现场（即 VideoPlayerUi 组合该 lambda 的作用域）按即时
        // danmakuState.config 解析，不能在外层 rememberPlayerDanmakuController 作用域解析后捕获：
        // 外层作用域虽读 danmakuState.config 并会重组，但其返回值（PlayerDanmakuController）非快照状态，
        // PlayerRoute 不直接读该 state，故外层重组不会传播到 PlayerRoute → danmakuContent lambda 引用不换 →
        // DanmakuHost 永远收不到新 fontFamily/bold，字体/粗体不生效。其它配置（字号/透明度等）之所以即时，
        // 是因为 DanmakuHost 内部直接读 state.config（drawPhase + composition），不走参数；唯字体/粗体因
        // danmaku-ui 不依赖 data、无法在内部解析 fontId→文件，必须经参数注入，故受此传播断裂影响。
        // 解析移入 lambda 后，读取发生在 lambda 的组合作用域：config 变更 → 该作用域重组 → 重新解析
        // fontFamily/bold 并以新值调用 DanmakuHost，字体/粗体即时生效。DanmakuHost 渲染缓存的 fontKey
        // 亦取自同一份 state.config，key 与测量值同源、同帧更新，无缓存污染。
        // 屏蔽词谓词不在此 lambda 内注入：blocklist 是 collectAsState，lambda 实际在 overlay 独立 composition
        // 内 invoke，跨 composition 订阅 collectAsState 不可靠（字体靠同 composition 的 danmakuState.config 生效，
        // 不能证明 blocklist 跨 composition 订阅）。改在父作用域 LaunchedEffect(blocklist) 直接 setBlockPredicate，
        // 见下方。setBlockPredicate 是普通函数（非 composable），可在 LaunchedEffect 调用，无需走 lambda 参数。
        {
            val liveConfig = danmakuState.config
            // fontId 为 null 或字体已被删除时路径为 null，rememberFontFamilyFromFile 回退 null（平台默认），不阻断渲染。
            val selectedFont = fonts.find { it.id == liveConfig.fontId }
            val fontFamily = rememberFontFamilyFromFile(
                selectedFont?.let { danmakuFontStore.fontFile(it.fileName).value },
            )
            DanmakuHost(state = danmakuState, fontFamily = fontFamily, bold = liveConfig.bold)
        }
    } else {
        null
    }

    val panelContent: @Composable () -> Unit = {
        DanmakuControlPanel(
            state = panelState,
            fonts = fonts,
            blocklist = blocklist,
            onConfigChange = onConfigChange,
            onRematch = { onRematch() },
            onManualSearch = onManualSearch,
            onManualSelect = onManualSelect,
            onLoadCounts = onLoadCounts,
            onAddBlocklistEntry = onAddBlocklistEntry,
            onRemoveBlocklistEntry = onRemoveBlocklistEntry,
            onToggleBlocklistEntry = onToggleBlocklistEntry,
        )
    }

    return PlayerDanmakuController(
        danmakuContent = danmakuContent,
        panelContent = panelContent,
        panelState = panelState,
    )
}

/**
 * 临时诊断（默认关闭）：把到达的 [PlayerEvent] 映射为**有限**的 [DanmakuPlaybackDiagnosticEvent]，并记录到弹幕
 * 时间线 sink。这是 feature 层**唯一**的 production 记录入口——既有事件消费者在 `when` 之前调用它。
 *
 * 边界：
 * - 只映射低频播放边界；**高频**的 `PositionChanged` 与其余无边界意义的类型返回 null（不记录），保持帧路径
 *   不被日志淹没。
 * - 记录的是**消费端观测时刻**，不是 native 原始发射时刻。
 * - 位置/倍速只在事件本身携带时以**可空**形式随行（null = 缺失，**不**伪成真实 0）；state 类事件不臆造位置。
 * - 只向 sink 广播，不改任何状态机语义。
 */
internal fun DanmakuHostState.recordPlaybackBoundary(event: PlayerEvent) {
    val mapped = event.toDanmakuPlaybackDiagnosticEvent() ?: return
    recordPlaybackDiagnostic(
        event = mapped,
        positionMs = event.danmakuPlaybackDiagnosticPositionMs(),
        speed = event.danmakuPlaybackDiagnosticSpeed(),
    )
}

/** [PlayerEvent] → 有限诊断枚举；无边界意义或高频事件返回 null（不记录）。 */
internal fun PlayerEvent.toDanmakuPlaybackDiagnosticEvent(): DanmakuPlaybackDiagnosticEvent? = when (this) {
    is PlayerEvent.StateChanged -> when (to) {
        PlayerState.Idle -> DanmakuPlaybackDiagnosticEvent.StateIdle
        PlayerState.Loading -> DanmakuPlaybackDiagnosticEvent.StateLoading
        PlayerState.Ready -> DanmakuPlaybackDiagnosticEvent.StateReady
        PlayerState.Buffering -> DanmakuPlaybackDiagnosticEvent.StateBuffering
        PlayerState.Playing -> DanmakuPlaybackDiagnosticEvent.StatePlaying
        PlayerState.Paused -> DanmakuPlaybackDiagnosticEvent.StatePaused
        PlayerState.Stopped -> DanmakuPlaybackDiagnosticEvent.StateStopped
        PlayerState.Completed -> DanmakuPlaybackDiagnosticEvent.StateCompleted
        PlayerState.Error -> DanmakuPlaybackDiagnosticEvent.StateError
        PlayerState.Released -> DanmakuPlaybackDiagnosticEvent.StateReleased
    }
    PlayerEvent.FirstFrameRendered -> DanmakuPlaybackDiagnosticEvent.FirstFrameRendered
    is PlayerEvent.BufferingChanged ->
        if (buffering.isBuffering) {
            DanmakuPlaybackDiagnosticEvent.BufferingStarted
        } else {
            DanmakuPlaybackDiagnosticEvent.BufferingEnded
        }
    is PlayerEvent.SeekCompleted -> DanmakuPlaybackDiagnosticEvent.SeekCompleted
    is PlayerEvent.SpeedChanged -> DanmakuPlaybackDiagnosticEvent.SpeedChanged
    else -> null
}

/** 事件自身携带的播放位置（ms）；不携带则 null（缺失**不**伪成 0）。 */
internal fun PlayerEvent.danmakuPlaybackDiagnosticPositionMs(): Long? = when (this) {
    is PlayerEvent.SeekCompleted -> position.position.inWholeMilliseconds
    else -> null
}

/** 事件自身携带的播放倍速；不携带则 null。 */
internal fun PlayerEvent.danmakuPlaybackDiagnosticSpeed(): Float? = when (this) {
    is PlayerEvent.SpeedChanged -> speed.rate
    else -> null
}

/**
 * 播放器弹幕 UI 层日志的上下文：只写域、不写 operation。
 *
 * 为什么不写 operation：这些日志都是在 `danmakuUseCase` 调用**返回后**记录的结果/状态，与用例层日志同处
 * 一个 trace（调用点已包 `withNewTrace`，其「有则复用」语义使内层复用同一 traceId）。操作名由用例层
 * 提供（`加载弹幕` / `手动搜索弹幕` / `查询弹幕数量`），此处再写会与之竞争节点标题——节点标题取组内首个
 * 非空 operation，谁先写入不确定，标题就会漂移（同 ADR-0048 决策 4 对传输层的处理）。
 *
 * 页面归属无需填：控制器的 `coroutineScope` 已绑定 `PlayerPageScope`（ADR-0048 决策 18），经协程上下文
 * 自动注入。
 */
internal fun danmakuUiLogContext(): LogContext = LogContext(domain = LogDomain.Danmaku)
