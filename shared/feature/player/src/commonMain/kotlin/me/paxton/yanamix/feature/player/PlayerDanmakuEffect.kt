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
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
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
    logger: AppLogger? = null,
): PlayerDanmakuController {
    val config by settingsRepository.observeConfig().collectAsState(initial = DanmakuConfig())
    val sources by settingsRepository.observeSources().collectAsState(initial = emptyList())

    val panelState = remember { DanmakuPanelState() }
    panelState.updateConfig(config)
    panelState.updateSources(sources)

    val danmakuState = rememberDanmakuHostState(config)
    var resolvedDanmaku by remember { mutableStateOf<List<Danmaku>>(emptyList()) }
    val coroutineScope = rememberCoroutineScope()

    // 弹幕数据加载：切集 / 重新匹配 / 手动选集后均经此函数重排。
    fun loadDanmaku(query: DanmakuSearchQuery) {
        coroutineScope.launch {
            when (val result = danmakuUseCase.resolve(query)) {
                is DomainResult.Success -> {
                    resolvedDanmaku = result.value
                    danmakuState.repopulate(result.value, 0L)
                    logger?.log(LogLevel.Info, TAG, "弹幕已注入渲染层: count=${result.value.size}")
                }
                is DomainResult.Failure -> {
                    resolvedDanmaku = emptyList()
                    logger?.log(LogLevel.Warning, TAG, "弹幕加载失败: ${result.error.message}")
                }
            }
        }
    }

    // 自动匹配：media 变化时触发。优先使用已绑定的 episodeId（手动选集结果），否则自动 resolve。
    LaunchedEffect(media) {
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
                            resolvedDanmaku = result.value
                            danmakuState.repopulate(result.value, 0L)
                            logger?.log(LogLevel.Info, TAG, "弹幕已按手动绑定加载: providerId=$providerIdForFetch, count=${result.value.size}")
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

    // 播放器事件同步
    LaunchedEffect(player, danmakuState) {
        player.events.collect { event ->
            when (event) {
                is PlayerEvent.PositionChanged -> {
                    danmakuState.syncPosition(
                        positionMs = event.position.position.inWholeMilliseconds,
                        speed = 1.0f,
                    )
                }
                is PlayerEvent.StateChanged -> {
                    when (event.to) {
                        PlayerState.Playing -> danmakuState.setPaused(false)
                        PlayerState.Paused -> danmakuState.setPaused(true)
                        PlayerState.Loading -> {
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

    val onToggleSource: (String, Boolean) -> Unit = { providerId, enabled ->
        val updated = sources.map { source ->
            if (source.providerId == providerId) source.copy(enabled = enabled) else source
        }
        panelState.updateSources(updated)
        coroutineScope.launch { settingsRepository.setSources(updated) }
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
                val query = DanmakuSearchQuery(title = keyword)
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

    val onManualSelect: (ManualSelectItem) -> Unit = { item ->
        panelState.beginManualFetch()
        coroutineScope.launch {
            // 按 match 来源的 providerId 路由 fetch（ADR-0032），不再硬编码 dandanplay。
            when (val fetchResult = danmakuUseCase.manualFetch(item.providerId, item.episodeId)) {
                is DomainResult.Success -> {
                    resolvedDanmaku = fetchResult.value
                    danmakuState.repopulate(fetchResult.value, 0L)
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
        { DanmakuHost(state = danmakuState) }
    } else {
        null
    }

    val panelContent: @Composable () -> Unit = {
        DanmakuControlPanel(
            state = panelState,
            onConfigChange = onConfigChange,
            onToggleSource = onToggleSource,
            onRematch = { onRematch() },
            onManualSearch = onManualSearch,
            onManualSelect = onManualSelect,
        )
    }

    return PlayerDanmakuController(
        danmakuContent = danmakuContent,
        panelContent = panelContent,
        panelState = panelState,
    )
}

private fun buildSearchQuery(media: PlayerMedia): DanmakuSearchQuery? {
    val title = media.episodeContext?.current?.title
        ?: media.title
        ?: return null
    return DanmakuSearchQuery(
        title = title,
        season = media.episodeContext?.current?.seasonNumber,
        episode = media.episodeContext?.current?.episodeNumber,
        duration = media.duration,
    )
}
