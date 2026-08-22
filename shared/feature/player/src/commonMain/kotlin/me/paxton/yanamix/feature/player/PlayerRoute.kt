package me.paxton.yanamix.feature.player

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.SeekPreviewProvider
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.ui.PlayerDanmakuIconState
import me.paxton.yanamix.videoplayer.ui.PlayerOverlayInteractionOptions
import me.paxton.yanamix.videoplayer.ui.VideoPlayerUi

@Composable
fun PlayerRoute(
    mediaRef: MediaRef,
    resume: Boolean,
    playbackUseCase: PlaybackUseCase,
    playerFactory: MediaPlayerFactory,
    trackSelectionRepository: TrackSelectionRepository,
    danmakuUseCase: DanmakuUseCase,
    danmakuSettingsRepository: DanmakuSettingsRepository,
    danmakuFontStore: DanmakuFontStore,
    playerInteractionSettingsRepository: PlayerInteractionSettingsRepository,
    playerEngineSettingsRepository: PlayerEngineSettingsRepository? = null,
    // 进度条悬停预览缩略图来源。null=宿主未装配该能力 → 悬停只显示时间（零回归）。
    seekPreviewProvider: SeekPreviewProvider? = null,
    appLogger: AppLogger? = null,
    onExit: () -> Unit,
    // startPosition：非空时从该位置起播（章节点播），优先于服务端续播位置；null 时沿用原续播逻辑。
    startPosition: kotlin.time.Duration? = null,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (() -> Unit)? = null,
    // 播放页 ColorScheme：始终为深色沉浸方案（不受全局模式 / 场景动态主题影响，见 ADR-0031 §4.1），
    // 但强调色（primary/secondary 等着色层）跟随用户调色板种子色——由宿主经 resolveColorScheme(Dark, seed=globalSeed)
    // 派生后下发，使进度条 / 选中高亮 / 错误色等 colorScheme 着色遵守调色板。宿主未下发时回退品牌基础深色
    // DarkColorScheme（seed=null），行为与历史一致（零回归）。见 ADR-0031 §4.1 v1.11。
    colorScheme: ColorScheme = DarkColorScheme,
    // Switches the player to a sibling episode in place: the same MediaPlayer (and its bound surface +
    // fullscreen state) is kept alive and only re-load()ed with the new episode. The episode media id
    // comes from the overlay's PlayerEpisodeContext (opaque to the player layer); the host resolves it
    // against the active server and re-enters playback (resume from history).
    onPlayEpisode: ((MediaRef) -> Unit)? = null,
    // 后端注入的视频画布 Composable（Compose 画布渲染路径，如 MediaMP Render API）。由应用入口按
    // 所选后端下发（backend 选择的唯一装配点），原样透传给 VideoPlayerUi；null=既有平台 surface。
    videoSurface: (@Composable (MediaPlayer, androidx.compose.ui.Modifier) -> Unit)? = null,
    // true only while a ComposeCanvas exit animation retains this route; pause preserves the last frame.
    isExiting: Boolean = false,
) {
    val routeScope = rememberCoroutineScope()
    // The active media shown by the player UI. Created once and re-load()ed on episode switch, so the
    // surface binding and desktop native fullscreen controller survive the switch (a route teardown
    // would drop native fullscreen while app-shell still believed it was fullscreen, and reloading the
    // whole player produced a visible flash).
    var media by remember { mutableStateOf<PlayerMedia?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var eventBridge by remember { mutableStateOf<PlayerPlaybackEventBridge?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    // True from the moment an episode switch begins (old file stopped) until the new episode's load()
    // returns. Drives the overlay buffering spinner across the prepare() network window, where the
    // player's own state would otherwise read Stopped and show nothing.
    var switching by remember { mutableStateOf(false) }

    // Player interaction/overlay preferences (gesture toggles, overlay info clusters, long-press speed).
    // Observed live so a change made in the settings subpage takes effect on the open player at once;
    // observeConfig() first-emits the current config, so the overlay never renders with stale defaults.
    val interactionConfig by playerInteractionSettingsRepository.observeConfig()
        .collectAsState(initial = PlayerInteractionConfig())

    // 悬停预览取图入口：把 provider 绑定到**当前** mediaRef，overlay 只看到 (位置) -> URL?。
    // 绑定在 mediaRef 上是媒体切换隔离的关键：换集后 mediaRef 变化 → 重建 lambda → 旧集的在途
    // 请求即使返回也写不进新集的状态（它捕获的是旧 ref，且 overlay 侧的 LaunchedEffect 已随之重启）。
    val seekPreviewImageUrl: (suspend (kotlin.time.Duration) -> String?)? =
        remember(seekPreviewProvider, mediaRef) {
            seekPreviewProvider?.let { provider ->
                { position -> provider.previewImageUrl(mediaRef, position) }
            }
        }
    // 离开该集（换集 / 退出播放器）时释放其帧索引与不可用闩，避免跨媒体串味与状态泄漏。
    DisposableEffect(seekPreviewProvider, mediaRef) {
        onDispose { seekPreviewProvider?.forget(mediaRef) }
    }

    // Player lifecycle: created once, released on dispose. A single long-lived collector forwards every
    // event to the currently-active session bridge (swapped on each episode switch).
    //
    // 同 media lifecycle：包 withPageScope 使会话关闭/实例释放的告警日志归属「播放器」而非无页面。
    LaunchedEffect(Unit) {
        withPageScope(PlayerPageScope) {
            val activePlayer = playerFactory.createPlayer()
            player = activePlayer
            try {
                activePlayer.events.collect { event ->
                    val bridge = eventBridge ?: return@collect
                    when (val result = bridge.onEvent(event)) {
                        is DomainResult.Success -> Unit
                        is DomainResult.Failure -> error = result.error.message
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    when (val closeResult = eventBridge?.close()) {
                        is DomainResult.Failure -> appLogger?.log(
                            LogLevel.Warning,
                            PlayerRouteLogTag,
                            "播放器会话关闭失败: ${closeResult.error.message}",
                        )
                        else -> Unit
                    }
                    when (val releaseResult = activePlayer.release()) {
                        is PlayerResult.Failure -> appLogger?.log(
                            LogLevel.Warning,
                            PlayerRouteLogTag,
                            "播放器实例释放失败: ${releaseResult.error.message}",
                        )
                        is PlayerResult.Success -> Unit
                    }
                }
            }
        }
    }

    // Media lifecycle: on first entry and on every episode switch, close the previous session bridge,
    // prepare the next episode, and re-load() it on the existing player. The previous mpv file is
    // replaced in place (loadfile ... replace); no surface rebind, no fullscreen reset.
    //
    // 整体包 withPageScope(PlayerPageScope)：本效果里的 prepare() 会走 datasource.details()（取剧集/季/集
    // 列表），而 LaunchedEffect 用的是**组合作用域**、不是弹幕控制器那个已绑定页面归属的 scope，故这些日志
    // 原先 pageScope 为空、在查看器里回退显示成域标签「媒体库」——用户只在详情页与播放器之间切换却看到
    // 「媒体库」的操作节点，正是此因（ADR-0048 决策 18 声称「播放上报一处覆盖全部路径」时漏了 prepare
    // 这条**取数**路径：决策 18 只包了 PlayerPlaybackEventBridge 的上报入口）。
    LaunchedEffect(mediaRef, resume, startPosition, player, isExiting) {
        val activePlayer = player ?: return@LaunchedEffect
        if (isExiting) return@LaunchedEffect
        // 早退分支不记日志，故放在 withPageScope 之外——避免为两个 return 把整段包进嵌套 lambda。
        withPageScope(PlayerPageScope) {
            error = null
            // On an episode switch the previous episode is already loaded: stop it immediately so it does
            // not keep playing through the prepare() network window, and raise the switching flag so the
            // overlay shows the buffering spinner the whole time. The first entry (no media yet) skips this.
            val isSwitch = media != null
            if (isSwitch) {
                switching = true
                activePlayer.stop()
            }
            // Closing the bridge reports the outgoing episode's stop and clears the active session, so the
            // upcoming prepare() starts a fresh session without double-reporting.
            eventBridge?.close()
            eventBridge = null
            when (val result = playbackUseCase.prepare(PlaybackPrepareRequest(mediaRef, resume))) {
                is DomainResult.Success -> {
                    val pb = result.value
                    // Publish the new episode's media and session bridge BEFORE load(). The UI keeps a
                    // rememberUpdatedState(media); publishing first ensures that snapshot already holds the
                    // new episode when the collector resets per-episode state on StateChanged→Loading (which
                    // load() emits). The bridge is set first too, so load's start events report to the new
                    // session.
                    eventBridge = PlayerPlaybackEventBridge(
                        playbackUseCase = playbackUseCase,
                        session = pb.session,
                        ref = mediaRef,
                        trackSelectionRepository = trackSelectionRepository,
                        initialPosition = pb.resumePosition?.position ?: kotlin.time.Duration.ZERO,
                    )
                    media = pb.media
                    // Fold the start position into load() (mpv start= option) instead of a post-load seek,
                    // so playback begins at the target position with no frame-0 flash — on both first
                    // entry and an in-place switch. 章节点播：startPosition 参数非空时优先，覆盖服务端续播位置；
                    // null 时沿用 prepare 返回的 resumePosition（原续播逻辑）。
                    val loadStartPosition = (startPosition ?: pb.resumePosition?.position)
                        ?.let { PlayerPosition(it, pb.media.duration) }
                    when (val loadResult = activePlayer.load(pb.media, loadStartPosition)) {
                        is PlayerResult.Success -> Unit
                        is PlayerResult.Failure -> {
                            eventBridge?.close()
                            eventBridge = null
                            error = loadResult.error.displayMessage()
                        }
                    }
                    switching = false
                }
                is DomainResult.Failure -> {
                    switching = false
                    error = result.error.message
                }
            }
        }
    }

    LaunchedEffect(isExiting, player) {
        if (isExiting) {
            player?.let { activePlayer -> pausePlayerForExit(activePlayer, appLogger) }
        }
    }

    fun exitPlayer() {
        // 导航与退出动画必须立即响应点击；session close 可能包含服务端 stop/report IO，不能成为 UI
        // 退出的前置门。route 卸载会取消上方 player LaunchedEffect，其 finally 已在 NonCancellable 中
        // 严格执行 eventBridge.close() + player.release()，因此提前导航不会丢失关闭上报或 native 释放。
        onExit()
    }

    val danmakuController = if (player != null) {
        rememberPlayerDanmakuController(
            player = player!!,
            media = media,
            mediaRef = mediaRef,
            danmakuUseCase = danmakuUseCase,
            settingsRepository = danmakuSettingsRepository,
            danmakuFontStore = danmakuFontStore,
            logger = appLogger,
        )
    } else {
        null
    }

    // 播放页强制深色（沉浸式），不受全局主题模式 / 场景动态主题影响，退出播放页自然恢复外层主题。
    // colorScheme 由宿主下发：始终为深色方案，但强调色跟随用户调色板种子色（见形参注释与 ADR-0031 §4.1 v1.11）。
    YanamixTheme(colorScheme = colorScheme) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            when {
                error != null -> ErrorState(
                    message = error!!,
                    onRetry = { exitPlayer() },
                )
                player != null && media != null -> {
                    VideoPlayerUi(
                        player = player!!,
                        media = media!!,
                        onExit = { exitPlayer() },
                        isFullscreen = isFullscreen,
                        onToggleFullscreen = onToggleFullscreen,
                        loadingOverride = switching,
                        onPlayEpisode = onPlayEpisode?.let { play ->
                            { episodeId -> play(MediaRef(mediaRef.serverId, MediaId(episodeId))) }
                        },
                        danmakuContent = danmakuController?.danmakuContent,
                        danmakuPanelContent = danmakuController?.panelContent,
                        danmakuIconState = danmakuController?.panelState?.let { panelState ->
                            resolvePlayerDanmakuIconState(
                                enabled = panelState.config.enabled,
                                currentDanmakuCount = panelState.currentDanmakuCount,
                            )
                        } ?: PlayerDanmakuIconState.Disabled,
                        interactionOptions = interactionConfig.toOverlayOptions(),
                        seekPreviewImageUrl = seekPreviewImageUrl,
                        videoSurface = videoSurface,
                        onTrackSwitched = { switch -> logPlayerTrackSwitch(appLogger, switch) },
                        onVideoEnhancementModeChanged = { mode ->
                            playerEngineSettingsRepository?.let { repository ->
                                routeScope.launch {
                                    try {
                                        val current = repository.getSettings()
                                        repository.setSettings(current.copy(videoEnhancementMode = mode))
                                        logVideoEnhancementChange(appLogger, mode)
                                    } catch (error: Throwable) {
                                        logVideoEnhancementChange(appLogger, mode, error)
                                    }
                                }
                            }
                        },
                    )
                }
                else -> LoadingState(message = playerLoadingMessage())
            }
        }
    }
}

internal fun playerLoadingMessage(): String = localizedAppText(
    simplifiedChinese = "正在加载播放器…",
    english = "Loading player…",
)

internal suspend fun pausePlayerForExit(
    player: MediaPlayer,
    appLogger: AppLogger?,
) {
    if (player.state.value != PlayerState.Playing && player.state.value != PlayerState.Buffering) return
    when (val result = player.pause()) {
        is PlayerResult.Success -> Unit
        is PlayerResult.Failure -> appLogger?.log(
            LogLevel.Warning,
            PlayerRouteLogTag,
            "播放器退出暂停失败: ${result.error.message}",
        )
    }
}

internal fun resolvePlayerDanmakuIconState(
    enabled: Boolean,
    currentDanmakuCount: Int?,
): PlayerDanmakuIconState = when {
    !enabled -> PlayerDanmakuIconState.Disabled
    currentDanmakuCount == null -> PlayerDanmakuIconState.EnabledUnmatched
    else -> PlayerDanmakuIconState.EnabledMatched
}

private const val PlayerRouteLogTag = "PlayerRoute"

// Maps the persisted interaction/overlay config to the video-player-ui layer's own options type. The two
// mirror each other field-for-field but are deliberately separate types: PlayerInteractionConfig lives in
// shared:data, while PlayerOverlayInteractionOptions lives in video-player-ui — reusing the former would
// force video-player-ui to depend on shared:data. feature:player depends on both, so the 1:1 copy lives
// here (see ADR-0038).
private fun PlayerInteractionConfig.toOverlayOptions(): PlayerOverlayInteractionOptions =
    PlayerOverlayInteractionOptions(
        brightnessGestureEnabled = brightnessGestureEnabled,
        volumeGestureEnabled = volumeGestureEnabled,
        seekGestureEnabled = seekGestureEnabled,
        showBufferSpeed = showBufferSpeed,
        showSystemTime = showSystemTime,
        showBattery = showBattery,
        showLogo = showLogo,
        showSeekPreviewThumbnails = showSeekPreviewThumbnails,
        longPressSpeedEnabled = longPressSpeedEnabled,
        longPressSpeedMultiplier = longPressSpeedMultiplier,
        longPressSlideAdjustEnabled = longPressSlideAdjustEnabled,
    )

private fun PlayerError.displayMessage(): String {
    val cause = when (this) {
        is PlayerError.BackendFailure -> cause
        is PlayerError.MediaLoadFailed -> cause
        is PlayerError.PlaybackFailed -> cause
        is PlayerError.SurfaceBindingFailed -> cause
        is PlayerError.InvalidState,
        is PlayerError.UnsupportedOperation,
        -> null
    }
    return if (cause.isNullOrBlank()) message else "$message\n$cause"
}
