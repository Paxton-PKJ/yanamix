package me.paxton.yanamix.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.danmaku.ui.DanmakuHost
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
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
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
): PlayerDanmakuController {
    val config by settingsRepository.observeConfig().collectAsState(initial = DanmakuConfig())
    // 已导入字体列表：供面板字体选择器列出，并把 config.fontId 解析到磁盘文件路径加载为 FontFamily。
    val fonts by settingsRepository.observeFonts().collectAsState(initial = emptyList())
    // 屏蔽词列表：在渲染层以谓词形式即时过滤（不重拉网络、不重排轨道），D5 设置页与 D6 overlay 面板共享同一持久化源。
    val blocklist by settingsRepository.observeBlocklist().collectAsState(initial = emptyList())

    val panelState = remember { DanmakuPanelState() }
    panelState.updateConfig(config)

    val danmakuState = rememberDanmakuHostState(config)
    // 字体/粗体解析放在 danmakuContent lambda 内（见 lambda 处注释），不在此外层作用域解析。
    var resolvedDanmaku by remember { mutableStateOf<List<Danmaku>>(emptyList()) }
    // 最近一次已知的播放位置（ms）。弹幕匹配是异步网络请求，完成时刻播放器可能已在续播位置 P（进入播放器即
    // 续播、边加载边播放）。若此时仍按 0 重排，随后 syncPosition 会把弹幕时钟跳到 P，提示横幅（锚定在 ~0）
    // 立即被判定滚出屏幕而清除、首条弹幕也不再从右侧滑入。故 repopulate 用此真实位置：提示与首条弹幕都相对
    // 当前位置从右边缘入场。由 PositionChanged/SeekCompleted 更新，切集（Loading）重置为 0。
    var lastKnownPositionMs by remember { mutableLongStateOf(0L) }
    // 弹幕全程发生在播放器内，故把播放器页面归属绑进本控制器的作用域，使弹幕链路（用例 → 弹幕源
    // client → HTTP）的日志自动带上「播放器」（ADR-0048 决策 15）。
    //
    // 为什么要在此单独绑定：播放器是覆盖层、不入标签栈，其协程来自 rememberCoroutineScope() 而非
    // 壳层 entryHolder 作用域，拿不到那条自动注入路径。
    val playerPageScope = rememberCoroutineScope()
    val coroutineScope = remember(playerPageScope) {
        CoroutineScope(playerPageScope.coroutineContext + pageScopeContextElement(PlayerPageScope))
    }

    // 匹配成功后、在加载第一条弹幕前，在 overlay 顶部渲染一条「已装载 N 条弹幕」特殊样式提示横幅（需求）。
    // 文案在此按 AppDisplayLanguage 本地化后注入 danmaku-ui（danmaku-ui 不依赖 i18n，同 fontFamily 注入范式）。
    // 仅在 count>0 时提示：count=0（源命中但无弹幕内容）不构成「已装载」，不误导用户。
    // 各匹配成功路径（自动/绑定/手动选集）均先 repopulate（其内部清旧提示）后调用本函数，故本次提示不被吞。
    fun showLoadedNotice(count: Int) {
        if (count > 0) {
            danmakuState.showNotice(danmakuLoadedNoticeText(count))
        }
    }

    // 弹幕数据加载：切集 / 重新匹配 / 手动选集后均经此函数重排。
    fun loadDanmaku(query: DanmakuSearchQuery) {
        coroutineScope.launch {
            // 整个「取数 + 注入」包在一个 trace 内：withNewTrace 是「有则复用、无则新建」，故 resolve()
            // 内层的 withNewTrace 会复用本 trace，用例层业务日志、其 HTTP 请求子节点、以及下面这条 UI 层
            // 注入日志聚成**同一个**操作节点——它们对用户就是一次「加载弹幕」。
            //
            // 此前 UI 层日志在 resolve() 返回后才记、不在任何 trace 内，落成无卡片素行（无操作名、无页面
            // 标签）；「注入弹幕」那条则单独包一层 withNewTrace 自成一个节点，与它所属的匹配操作割裂。
            withNewTrace {
                when (val result = danmakuUseCase.resolve(query)) {
                    is DomainResult.Success -> {
                        val outcome = result.value
                        resolvedDanmaku = outcome.danmaku
                        // 按最近已知播放位置重排（而非硬编码 0）：续播场景下匹配完成时播放器已在 P，
                        // 按 P 重排使提示与首条弹幕都相对当前位置从右边缘入场（不被随后的 syncPosition 判过期）。
                        // enterFromRightEdge：首次加载/续播时不回补 P 之前的历史弹幕，全部从右边缘滑入（用户要求：
                        // 续播不在时间轴当前位置一次性铺满屏幕）。
                        danmakuState.repopulate(outcome.danmaku, lastKnownPositionMs, enterFromRightEdge = true)
                        showLoadedNotice(outcome.danmaku.size)
                        panelState.updateMatchInfo(outcome.sourceName, outcome.animeTitle, outcome.danmaku.size)
                        logger?.log(
                            LogLevel.Info,
                            TAG,
                            "弹幕已注入渲染层: count=${outcome.danmaku.size}, source=${outcome.sourceName}, anime=${outcome.animeTitle}",
                            context = danmakuUiLogContext(),
                        )
                    }
                    is DomainResult.Failure -> {
                        resolvedDanmaku = emptyList()
                        panelState.updateMatchInfo(null, null)
                        logger?.log(
                            LogLevel.Warning,
                            TAG,
                            "弹幕加载失败: ${result.error.message}",
                            context = danmakuUiLogContext(),
                        )
                    }
                }
            }
        }
    }

    // 自动匹配：media 变化时触发。优先使用已绑定的 episodeId（手动选集结果），否则自动 resolve。
    LaunchedEffect(media) {
        // 预填手动选集搜索框：用与自动匹配同源的剧名/标题。在任何早退之前更新，保证即使弹幕关闭
        // 或已有绑定时，用户打开手动选集也能拿到默认番名。
        panelState.updateSuggestedSearchTitle(media?.let { suggestedSearchTitle(it) })
        // 媒体切换后旧集匹配已不再代表当前媒体；先清空，避免新匹配完成前控制栏和面板仍显示旧集已匹配。
        panelState.updateMatchInfo(null, null)
        if (media == null) {
            resolvedDanmaku = emptyList()
            danmakuState.repopulate(emptyList(), 0L)
            return@LaunchedEffect
        }
        if (!config.enabled) {
            logger?.log(
                LogLevel.Info,
                TAG,
                "弹幕总开关已关闭，不加载弹幕。",
                context = danmakuUiLogContext(),
            )
            return@LaunchedEffect
        }
        // 优先使用手动绑定（用户已手动选过的集）。绑定编码为 "providerId|episodeId"，解析后路由 fetch。
        if (mediaRef != null) {
            val bound = settingsRepository.getBinding(mediaRef.serverId.value, mediaRef.mediaId.value)
            if (bound != null) {
                val sepIdx = bound.indexOf('|')
                val boundProviderId = if (sepIdx > 0) bound.substring(0, sepIdx) else null
                val boundEpisodeId = if (sepIdx > 0) bound.substring(sepIdx + 1) else bound
                val providerIdForFetch = boundProviderId ?: "dandanplay"
                coroutineScope.launch {
                    // 同 loadDanmaku：包一层 trace 让 manualFetch 的用例/请求日志与下面的 UI 层结果日志
                    // 聚成一个「加载弹幕」操作节点。
                    withNewTrace {
                        when (val result = danmakuUseCase.manualFetch(providerIdForFetch, boundEpisodeId)) {
                            is DomainResult.Success -> {
                                val outcome = result.value
                                resolvedDanmaku = outcome.danmaku
                                // 同上：按最近已知播放位置重排，续播场景下提示与首条弹幕从右边缘入场（不回补历史）。
                                danmakuState.repopulate(outcome.danmaku, lastKnownPositionMs, enterFromRightEdge = true)
                                showLoadedNotice(outcome.danmaku.size)
                                panelState.updateMatchInfo(outcome.sourceName, outcome.animeTitle, outcome.danmaku.size)
                                logger?.log(
                                    LogLevel.Info,
                                    TAG,
                                    "弹幕已按手动绑定加载: providerId=$providerIdForFetch, count=${outcome.danmaku.size}",
                                    context = danmakuUiLogContext(),
                                )
                            }
                            is DomainResult.Failure -> {
                                logger?.log(
                                    LogLevel.Warning,
                                    TAG,
                                    "手动绑定弹幕加载失败，回退自动匹配: ${result.error.message}",
                                    context = danmakuUiLogContext(),
                                )
                                val query = buildSearchQuery(media) ?: return@withNewTrace
                                loadDanmaku(query)
                            }
                        }
                    }
                }
                return@LaunchedEffect
            }
        }
        val query = buildSearchQuery(media)
        if (query == null) {
            logger?.log(
                LogLevel.Warning,
                TAG,
                "无法构造弹幕搜索 query（media.title 与 episodeContext.current.title 均为空），跳过弹幕加载。",
                context = danmakuUiLogContext(),
            )
            return@LaunchedEffect
        }
        loadDanmaku(query)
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
            when (event) {
                is PlayerEvent.PositionChanged -> {
                    val posMs = event.position.position.inWholeMilliseconds
                    lastKnownPositionMs = posMs // 记录真实位置，供异步弹幕匹配完成时按当前位置重排（续播场景）。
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
                            lastKnownPositionMs = 0L
                            danmakuState.setPaused(true)
                            danmakuState.repopulate(emptyList(), 0L)
                        }
                        else -> {}
                    }
                }
                is PlayerEvent.SeekCompleted -> {
                    val posMs = event.position.position.inWholeMilliseconds
                    lastKnownPositionMs = posMs // 与 PositionChanged 同口径记录，供 seek 后异步匹配按当前位置重排。
                    danmakuState.repopulate(resolvedDanmaku, posMs)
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
        panelState.updateConfig(newConfig)
        danmakuState.updateConfig(newConfig)
        coroutineScope.launch { settingsRepository.setConfig(newConfig) }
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

    val onRematch: () -> Unit = {
        val currentMedia = media
        if (currentMedia != null) {
            val query = buildSearchQuery(currentMedia)
            if (query != null) {
                loadDanmaku(query)
            } else {
                // 早退分支不经 loadDanmaku，故没有 trace 可复用；单独开一个使其成为带页面/操作标签的
                // 独立节点，而非无标签素行。
                coroutineScope.launch {
                    withNewTrace {
                        logger?.log(
                            LogLevel.Warning,
                            TAG,
                            "重新匹配失败：无法构造搜索 query。",
                            context = danmakuUiLogContext(),
                        )
                    }
                }
            }
        }
    }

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

    val onManualSelect: (ManualSelectItem) -> Unit = { item ->
        panelState.beginManualFetch()
        coroutineScope.launch {
            // 同 loadDanmaku：一个 trace 覆盖「取数 + 绑定 + 注入」，聚成一个「加载弹幕」操作节点。
            withNewTrace {
                // 按 match 来源的 providerId 路由 fetch（ADR-0032），不再硬编码 dandanplay。
                when (val fetchResult = danmakuUseCase.manualFetch(item.providerId, item.episodeId)) {
                    is DomainResult.Success -> {
                        val outcome = fetchResult.value
                        resolvedDanmaku = outcome.danmaku
                        danmakuState.repopulate(outcome.danmaku, lastKnownPositionMs, enterFromRightEdge = true)
                        showLoadedNotice(outcome.danmaku.size)
                        panelState.updateMatchInfo(outcome.sourceName ?: item.providerId, item.title, outcome.danmaku.size)
                        // 持久化绑定（编码 "providerId|episodeId"），下次播放同一集直接使用
                        if (mediaRef != null) {
                            settingsRepository.setBinding(
                                mediaRef.serverId.value,
                                mediaRef.mediaId.value,
                                "${item.providerId}|${item.episodeId}",
                            )
                        }
                        panelState.manualFetchSuccess()
                        panelState.resetManualSearch()
                        logger?.log(
                            LogLevel.Info,
                            TAG,
                            "手动选集弹幕已加载并绑定: providerId=${item.providerId}, episodeId=${item.episodeId}",
                            context = danmakuUiLogContext(),
                        )
                    }
                    is DomainResult.Failure -> {
                        panelState.manualFetchFailure(fetchResult.error.message)
                        logger?.log(
                            LogLevel.Warning,
                            TAG,
                            "手动选集弹幕加载失败: providerId=${item.providerId}, episodeId=${item.episodeId}, ${fetchResult.error.message}",
                            context = danmakuUiLogContext(),
                        )
                    }
                }
            }
        }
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
private fun danmakuUiLogContext(): LogContext = LogContext(domain = LogDomain.Danmaku)

private fun buildSearchQuery(media: PlayerMedia): DanmakuSearchQuery? {
    // 自动匹配按「剧名」检索（弹弹play/兼容源按番剧名检索，单集标题如「第1集」检不到或检偏）。
    // 剧集优先用 series 标题，回退到单集标题；电影用媒体标题。季号优先取当前集的季号。
    val episode = media.episodeContext?.current
    val title = suggestedSearchTitle(media) ?: return null
    return DanmakuSearchQuery(
        title = title,
        season = episode?.seasonNumber,
        episode = episode?.episodeNumber,
        // 父剧首播年份（ADR-0033 §13），自动匹配年份维度。
        year = media.episodeContext?.seriesYear,
        duration = media.duration,
    )
}

/**
 * 手动/自动匹配共用的检索番名：剧集优先 series 标题，回退单集标题，再回退媒体标题。
 * 供 [buildSearchQuery] 与手动选集搜索框预填（[DanmakuPanelState.suggestedSearchTitle]）复用同一口径。
 */
private fun suggestedSearchTitle(media: PlayerMedia): String? =
    media.episodeContext?.seriesTitle
        ?: media.episodeContext?.current?.title
        ?: media.title

/**
 * 「已装载 N 条弹幕」提示横幅文案，按 AppDisplayLanguage 本地化（AGENTS i18n：新增用户可见文本必须走
 * localizedAppText，为多语言解锁预留唯一入口）。当前锁定简体中文，英文分支预置。
 */
private fun danmakuLoadedNoticeText(count: Int): String =
    localizedAppText(
        simplifiedChinese = "已装载 $count 条弹幕",
        english = "Loaded $count danmaku",
    )
