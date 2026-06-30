package me.paxton.yanamix.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.danmaku.ui.DanmakuHost
import me.paxton.yanamix.danmaku.ui.DanmakuHostState
import me.paxton.yanamix.danmaku.ui.rememberDanmakuHostState
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerState

private const val TAG = "PlayerDanmakuEffect"

@Composable
internal fun PlayerDanmakuEffect(
    player: MediaPlayer,
    media: PlayerMedia?,
    danmakuUseCase: DanmakuUseCase,
    settingsRepository: DanmakuSettingsRepository,
    logger: AppLogger? = null,
): (@Composable () -> Unit)? {
    val config by settingsRepository.observeConfig().collectAsState(initial = null)
    val currentConfig = config ?: return null

    if (!currentConfig.enabled) {
        logger?.log(LogLevel.Info, TAG, "弹幕总开关已关闭，不加载弹幕。")
        return null
    }

    val danmakuState = rememberDanmakuHostState(currentConfig)
    var resolvedDanmaku by remember { mutableStateOf<List<Danmaku>>(emptyList()) }

    LaunchedEffect(media) {
        if (media == null) {
            resolvedDanmaku = emptyList()
            danmakuState.repopulate(emptyList(), 0L)
            return@LaunchedEffect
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

    return { DanmakuHost(state = danmakuState) }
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
