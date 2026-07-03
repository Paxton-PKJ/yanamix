package me.paxton.yanamix.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.danmaku.ui.DanmakuHost
import me.paxton.yanamix.danmaku.ui.rememberDanmakuHostState
import me.paxton.yanamix.data.danmaku.DanmakuFontEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.foundation.text.rememberFontFamilyFromFile
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerState

private const val TAG = "PlayerDanmakuEffect"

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

    val panelState = remember { DanmakuPanelState() }
    panelState.updateConfig(config)

    val danmakuState = rememberDanmakuHostState(config)
    // 选中字体 → 文件路径 → FontFamily。fontId 为 null 或字体已被删除时 familyPath 为 null，
    // rememberFontFamilyFromFile 回退 null（平台默认字体），不阻断渲染。
    val selectedFont = fonts.find { it.id == config.fontId }
    val fontFamily = rememberFontFamilyFromFile(
        selectedFont?.let { danmakuFontStore.fontFile(it.fileName).value },
    )
    var resolvedDanmaku by remember { mutableStateOf<List<Danmaku>>(emptyList()) }
    val coroutineScope = rememberCoroutineScope()

    // 弹幕数据加载：切集 / 重新匹配 / 手动选集后均经此函数重排。
    fun loadDanmaku(query: DanmakuSearchQuery) {
        coroutineScope.launch {
            when (val result = danmakuUseCase.resolve(query)) {
                is DomainResult.Success -> {
                    val outcome = result.value
                    resolvedDanmaku = outcome.danmaku
                    danmakuState.repopulate(outcome.danmaku, 0L)
                    panelState.updateMatchInfo(outcome.sourceName, outcome.animeTitle, outcome.danmaku.size)
                    logger?.log(LogLevel.Info, TAG, "弹幕已注入渲染层: count=${outcome.danmaku.size}, source=${outcome.sourceName}, anime=${outcome.animeTitle}")
                }
                is DomainResult.Failure -> {
                    resolvedDanmaku = emptyList()
                    panelState.updateMatchInfo(null, null)
                    logger?.log(LogLevel.Warning, TAG, "弹幕加载失败: ${result.error.message}")
                }
            }
        }
    }

    // 自动匹配：media 变化时触发。优先使用已绑定的 episodeId（手动选集结果），否则自动 resolve。
    LaunchedEffect(media) {
        // 预填手动选集搜索框：用与自动匹配同源的剧名/标题。在任何早退之前更新，保证即使弹幕关闭
        // 或已有绑定时，用户打开手动选集也能拿到默认番名。
        panelState.updateSuggestedSearchTitle(media?.let { suggestedSearchTitle(it) })
        if (media == null) {
            resolvedDanmaku = emptyList()
            danmakuState.repopulate(emptyList(), 0L)
            return@LaunchedEffect
        }
        if (!config.enabled) {
            logger?.log(LogLevel.Info, TAG, "弹幕总开关已关闭，不加载弹幕。")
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
                    when (val result = danmakuUseCase.manualFetch(providerIdForFetch, boundEpisodeId)) {
                        is DomainResult.Success -> {
                            val outcome = result.value
                            resolvedDanmaku = outcome.danmaku
                            danmakuState.repopulate(outcome.danmaku, 0L)
                            panelState.updateMatchInfo(outcome.sourceName, outcome.animeTitle, outcome.danmaku.size)
                            logger?.log(LogLevel.Info, TAG, "弹幕已按手动绑定加载: providerId=$providerIdForFetch, count=${outcome.danmaku.size}")
                        }
                        is DomainResult.Failure -> {
                            logger?.log(LogLevel.Warning, TAG, "手动绑定弹幕加载失败，回退自动匹配: ${result.error.message}")
                            val query = buildSearchQuery(media) ?: return@launch
                            loadDanmaku(query)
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
        fun applyClock() {
            danmakuState.setPaused(!(wantsPlay && firstFrameRendered && !buffering))
        }
        player.events.collect { event ->
            when (event) {
                is PlayerEvent.PositionChanged -> {
                    danmakuState.syncPosition(
                        positionMs = event.position.position.inWholeMilliseconds,
                        speed = 1.0f,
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
                            // 切集/重载：首帧重新计，弹幕清空冻结，等新一集首帧。
                            wantsPlay = false
                            firstFrameRendered = false
                            buffering = false
                            danmakuState.setPaused(true)
                            danmakuState.repopulate(emptyList(), 0L)
                        }
                        else -> {}
                    }
                }
                is PlayerEvent.SeekCompleted -> {
                    val posMs = event.position.position.inWholeMilliseconds
                    danmakuState.repopulate(resolvedDanmaku, posMs)
                }
                is PlayerEvent.SpeedChanged -> {
                    danmakuState.updateSpeed(event.speed.rate)
                }
                else -> {}
            }
        }
    }

    // 配置即时下发 + 持久化
    val onConfigChange: (DanmakuConfig) -> Unit = { newConfig ->
        panelState.updateConfig(newConfig)
        danmakuState.updateConfig(newConfig)
        coroutineScope.launch { settingsRepository.setConfig(newConfig) }
    }

    val onRematch: () -> Unit = {
        val currentMedia = media
        if (currentMedia != null) {
            val query = buildSearchQuery(currentMedia)
            if (query != null) {
                loadDanmaku(query)
            } else {
                logger?.log(LogLevel.Warning, TAG, "重新匹配失败：无法构造搜索 query。")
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
                when (val result = danmakuUseCase.search(query)) {
                    is DomainResult.Success -> {
                        // search 已返回按源分组的 DanmakuSourceSearchResult（ADR-0032），直接填充面板。
                        panelState.manualSearchSuccess(result.value)
                    }
                    is DomainResult.Failure -> {
                        panelState.manualSearchFailure(result.error.message)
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
                        when (val result = danmakuUseCase.countDanmaku(match.providerId, match.episodeId)) {
                            is DomainResult.Success -> panelState.countSuccess(key, result.value)
                            is DomainResult.Failure -> {
                                panelState.countFailure(key)
                                logger?.log(LogLevel.Warning, TAG, "弹幕数量拉取失败: providerId=${match.providerId}, episodeId=${match.episodeId}, ${result.error.message}")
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
            // 按 match 来源的 providerId 路由 fetch（ADR-0032），不再硬编码 dandanplay。
            when (val fetchResult = danmakuUseCase.manualFetch(item.providerId, item.episodeId)) {
                is DomainResult.Success -> {
                    val outcome = fetchResult.value
                    resolvedDanmaku = outcome.danmaku
                    danmakuState.repopulate(outcome.danmaku, 0L)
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
                    logger?.log(LogLevel.Info, TAG, "手动选集弹幕已加载并绑定: providerId=${item.providerId}, episodeId=${item.episodeId}")
                }
                is DomainResult.Failure -> {
                    panelState.manualFetchFailure(fetchResult.error.message)
                }
            }
        }
    }

    val danmakuContent: (@Composable () -> Unit)? = if (config.enabled) {
        { DanmakuHost(state = danmakuState, fontFamily = fontFamily, bold = config.bold) }
    } else {
        null
    }

    val panelContent: @Composable () -> Unit = {
        DanmakuControlPanel(
            state = panelState,
            fonts = fonts,
            onConfigChange = onConfigChange,
            onRematch = { onRematch() },
            onManualSearch = onManualSearch,
            onManualSelect = onManualSelect,
            onLoadCounts = onLoadCounts,
        )
    }

    return PlayerDanmakuController(
        danmakuContent = danmakuContent,
        panelContent = panelContent,
        panelState = panelState,
    )
}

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
