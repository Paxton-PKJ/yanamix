package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVolumeMaxPercent
import me.paxton.yanamix.videoplayer.api.PlayerVolumeMinPercent
import me.paxton.yanamix.videoplayer.api.PlayerVolumeState
import me.paxton.yanamix.videoplayer.api.PlayerVolumeSupport
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import me.paxton.yanamix.videoplayer.api.VideoEnhancementSupport
import me.paxton.yanamix.videoplayer.api.matchesSessionEpoch
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * 平台特定的播放器 Surface 内容实现
 *
 * - Android 端：使用 Box { SurfaceView + PlayerOverlayContent } 叠加布局
 * - 桌面端：宿主注入 videoSurface，视频与控制层同在主窗口 Compose 树内 Box 叠加
 *
 * `positionProvider` 是位置读取的**唯一**入口：由控制层在独立组合作用域内消费它（见 [PlayerPositionReadScope]）。
 */
@Composable
internal expect fun PlatformPlayerSurfaceContent(
    player: MediaPlayer,
    media: PlayerMedia,
    state: PlayerState,
    positionProvider: () -> PlayerPosition,
    buffering: PlayerBufferingState,
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    commandError: PlayerError?,
    hasRenderedFirstFrame: Boolean,
    onSurfaceError: (PlayerError) -> Unit,
    onExit: () -> Unit,
    onPlayPause: () -> Unit,
    onSeek: (Duration) -> Unit,
    onStop: () -> Unit,
    onVideoSelected: (me.paxton.yanamix.videoplayer.api.PlayerVideoTrack) -> Unit,
    onAudioSelected: (me.paxton.yanamix.videoplayer.api.PlayerAudioTrack) -> Unit,
    onSubtitleSelected: (me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack?) -> Unit,
    onSourceSelected: (me.paxton.yanamix.videoplayer.api.PlayerMediaSource) -> Unit,
    onToggleStats: (() -> Unit)?,
    isFullscreen: Boolean,
    onToggleFullscreen: (() -> Unit)?,
    logoUrl: String?,
    episodeLabel: String?,
    showEpisodeNavigation: Boolean,
    onPlayPrevious: (() -> Unit)?,
    onPlayNext: (() -> Unit)?,
    episodeContext: me.paxton.yanamix.videoplayer.api.PlayerEpisodeContext?,
    onPlayEpisode: ((String) -> Unit)?,
    danmakuContent: (@Composable () -> Unit)?,
    danmakuPanelContent: (@Composable () -> Unit)?,
    danmakuIconState: PlayerDanmakuIconState,
    interactionOptions: PlayerOverlayInteractionOptions,
    // 进度条悬停预览取图入口（宿主下发）；null=无该能力，悬停只显示时间。
    seekPreviewImageUrl: (suspend (Duration) -> String?)?,
    speedBoost: PlayerSpeedBoostController?,
    batteryPercent: Int?,
    currentSpeed: PlaybackSpeed,
    onSpeedSelected: ((Float) -> Unit)?,
    // 截图入口（宿主 feature:player 下发）。null = 不该显示入口：后端未实现 PlayerScreenshotSupport、
    // 平台无保存能力，或当前媒体没有视频轨——三重判断都在宿主完成，UI 层只负责「给了就画、没给就不画」。
    onScreenshot: (() -> Unit)?,
    // 截图动作进行中 / 换集窗口内：入口**可见但禁用**（不排队、也不把按钮藏起来）。仅在 onScreenshot 非空时有意义。
    screenshotEnabled: Boolean,
    // 页面会话锁态（宿主下发）：平台内容据此门控弹幕绘制并透传给 PlayerOverlayContent。见 PlayerPageLockState。
    pageLock: PlayerPageLockState,
    // 锁入口回调（宿主下发），原样透传给 overlay。
    onRequestLock: (() -> Unit)?,
    // 桌面指针档位音量能力（由 VideoPlayerUi 据 player as? PlayerVolumeSupport 门控）。
    desktopVolumeState: PlayerVolumeState?,
    onDesktopVolumeChange: ((Int) -> Unit)?,
    onDesktopMuteToggle: (() -> Unit)?,
    // 后端注入的视频画布 Composable（Compose 画布渲染路径，如 MediaMP Render API）。
    // null 时桌面 Fake 装配保留黑底与控制层；Android 使用平台 SurfaceView 宿主。
    videoSurface: (@Composable (MediaPlayer, Modifier) -> Unit)?,
)

@Composable
fun VideoPlayerUi(
    player: MediaPlayer,
    media: PlayerMedia?,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    onSelectSource: (suspend (String) -> PlayerResult<Unit>)? = null,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (() -> Unit)? = null,
    // Forces the buffering spinner on regardless of the player's own state. The host raises it during
    // an episode switch, where the old file is stopped and the new one not yet loaded — the player
    // would otherwise read Stopped and show nothing during the prepare() network window.
    loadingOverride: Boolean = false,
    onPlayEpisode: ((String) -> Unit)? = null,
    danmakuContent: (@Composable () -> Unit)? = null,
    danmakuPanelContent: (@Composable () -> Unit)? = null,
    danmakuIconState: PlayerDanmakuIconState = PlayerDanmakuIconState.EnabledUnmatched,
    interactionOptions: PlayerOverlayInteractionOptions = PlayerOverlayInteractionOptions(),
    // 进度条悬停预览取图入口。由 feature:player 从 SeekPreviewProvider 适配下发；
    // null=宿主未提供（假数据装配 / 无会话）→ 悬停只显示时间。
    seekPreviewImageUrl: (suspend (Duration) -> String?)? = null,
    // 后端注入的视频画布（见 PlatformPlayerSurfaceContent.videoSurface）。由应用入口按所选后端下发，
    // 经 PlayerRoute 原样透传；默认 null 支持未注入真实画布的 Fake 装配。
    videoSurface: (@Composable (MediaPlayer, Modifier) -> Unit)? = null,
    // 用户选轨结果的观测插槽。由 feature:player 下发（该模块持有 AppLogger），在拿到 PlayerResult 之后回调
    // 一次，成功与失败都上报。suspend 是必需的：宿主要用 withPageScope 绑页面归属，而本回调运行在
    // rememberCoroutineScope() 的组合作用域里，拿不到 entryHolder 的自动注入。
    // null=宿主未提供（假数据装配 / 预览）→ 不上报，行为与既有实现完全一致。
    onTrackSwitched: (suspend (PlayerTrackSwitch) -> Unit)? = null,
    onVideoEnhancementModeChanged: (VideoEnhancementMode) -> Unit = {},
    // 截图入口（见 PlatformPlayerSurfaceContent 的同名参数）。默认 null = 不显示入口，保持既有装配零回归。
    onScreenshot: (() -> Unit)? = null,
    screenshotEnabled: Boolean = true,
    // 页面会话锁态（宿主 app-shell → PlayerRoute 下发，见 PlayerOverlayContent）。必填：锁态必须是页面会话
    // 那一份共享实例，且本层要据它隐藏 Anime4K 菜单（它挂在 surface 内容之外，不随 overlay 卸载）。
    pageLock: PlayerPageLockState,
    // 锁入口回调（宿主下发）；非空时工具栏显示锁定入口。见 PlayerOverlayContent 的同名参数。
    onRequestLock: (() -> Unit)? = null,
    // 桌面音量与静音成功变更后的持久化通知回调（仅在后端支持 PlayerVolumeSupport 时触发）。
    onVolumeChanged: ((Int) -> Unit)? = null,
    onMutedChanged: ((Boolean) -> Unit)? = null,
) {
    val playerState by player.state.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    val volumeSupport = player as? PlayerVolumeSupport
    val desktopVolumeState by remember(volumeSupport) {
        volumeSupport?.volumeState ?: MutableStateFlow<PlayerVolumeState?>(null)
    }.collectAsState()
    val currentOnVolumeChanged by rememberUpdatedState(onVolumeChanged)
    val currentOnMutedChanged by rememberUpdatedState(onMutedChanged)

    // 正在播放（含缓冲）时阻止系统休眠 / 锁屏 / 熄屏；暂停、停止、错误或离开播放器时释放。
    KeepScreenAwake(
        active = playerState == PlayerState.Playing || playerState == PlayerState.Buffering,
    )

    // Per-episode UI state is owned solely by the event collector below, NOT re-keyed on `media`.
    // The collector is a long-lived LaunchedEffect(player) that survives an in-place episode switch
    // (the player instance is reused). If these states were remember(media), the switch would hand the
    // composition fresh MutableState objects while the still-running collector kept writing the old
    // ones — freezing the progress bar, track selector, elapsed time and the fullscreen first-frame
    // gate at their reset values. Instead the collector resets them on StateChanged→Loading (mpv emits
    // it on every loadfile, in-place included) and refines them from the subsequent load events, all in
    // one ordered coroutine. `currentMedia` exposes the latest episode's baseline to that reset.
    val currentMedia by rememberUpdatedState(media)
    val currentLoadingOverride by rememberUpdatedState(loadingOverride)
    val currentOnSelectSource by rememberUpdatedState(onSelectSource)

    var position by remember { mutableStateOf(PlayerPosition(Duration.ZERO, media?.duration)) }
    var buffering by remember { mutableStateOf(PlayerBufferingState(isBuffering = false)) }
    var tracks by remember { mutableStateOf(media?.tracks ?: PlayerTracks()) }
    var selected by remember {
        mutableStateOf(
            media?.sources?.firstOrNull()?.selectedTracks
                ?: SelectedTrackState(sourceId = media?.sources?.firstOrNull()?.id),
        )
    }
    var playerError by remember { mutableStateOf<PlayerError?>(null) }
    var commandError by remember { mutableStateOf<PlayerError?>(null) }
    // True once the backend reports its first rendered frame for the current media. Independent of
    // Playing: the surface content keeps its loading mask until the current media reaches this point.
    var hasRenderedFirstFrame by remember { mutableStateOf(false) }
    // 引擎回报的当前倍率。长按加速在按下时记下这里的值作为「基准倍率」，松手后原样还原——因此用户若在
    // 别处设过 1.25×，长按结束会回到 1.25× 而不是硬编码 1.0×。由下方 SpeedChanged 事件持续同步。
    var currentSpeed by remember { mutableStateOf(PlaybackSpeed.Normal) }
    // 长按加速进行中标志。仅用于隔离上面 SpeedChanged 回报（加速期忽略），不做其它控制。
    var speedBoostActive by remember { mutableStateOf(false) }

    LaunchedEffect(player) {
        var surfaceAutoplayStarted = false
        player.events.collect { event ->
            if (!event.matchesSessionEpoch(player.currentSessionEpoch)) return@collect
            when (event) {
                is PlayerEvent.PositionChanged -> position = position.withRetainedDuration(event.position)
                is PlayerEvent.BufferingChanged -> buffering = event.buffering
                is PlayerEvent.TracksChanged -> {
                    tracks = event.tracks
                    selected = event.selected
                }
                is PlayerEvent.SourceChanged -> selected = selected.copy(sourceId = event.sourceId)
                is PlayerEvent.SeekCompleted -> position = position.withRetainedDuration(event.position)
                is PlayerEvent.PauseCheckpoint -> position = position.withRetainedDuration(event.position)
                is PlayerEvent.ErrorOccurred -> {
                    if (!currentLoadingOverride) {
                        playerError = event.error
                    }
                }
                // 后端异步发现的动作级失败（如 file-loaded 时外挂字幕被拒）：与同步命令失败同口径，进 overlay
                // 的命令错误提示，不替换视频。
                is PlayerEvent.ActionFailed -> commandError = event.error
                is PlayerEvent.PlaybackCompleted -> commandError = null
                is PlayerEvent.FirstFrameRendered -> hasRenderedFirstFrame = true
                is PlayerEvent.StateChanged -> {
                    // A new load restarts the render lifecycle. Reset every per-episode state to the
                    // incoming episode's baseline so an in-place switch starts clean; the load's
                    // TracksChanged/Position/FirstFrameRendered events then refine these in order. Keyed
                    // on Loading because mpv emits it on every loadfile (in-place included), and the
                    // reset runs in this same collector coroutine, so it can never race the events it
                    // precedes. Guarded by matchesSessionEpoch above so a stale buffered Loading from a
                    // superseded episode never wipes the active episode's position, tracks, or first-frame flag.
                    if (event.to == PlayerState.Loading) {
                        val nextMedia = currentMedia
                        position = PlayerPosition(Duration.ZERO, nextMedia?.duration)
                        buffering = PlayerBufferingState(isBuffering = false)
                        tracks = nextMedia?.tracks ?: PlayerTracks()
                        selected = nextMedia?.sources?.firstOrNull()?.selectedTracks
                            ?: SelectedTrackState(sourceId = nextMedia?.sources?.firstOrNull()?.id)
                        hasRenderedFirstFrame = false
                        playerError = null
                    }
                }
                is PlayerEvent.SurfaceChanged -> {
                    if (event.handle != null && !surfaceAutoplayStarted && player.state.value != PlayerState.Playing) {
                        surfaceAutoplayStarted = true
                        // 异步派发 play()，避免在 events.collect 内同步重入持 commandMutex 的命令与事件流形成死锁环路。
                        launch {
                            when (val result = player.play()) {
                                is PlayerResult.Success -> commandError = null
                                is PlayerResult.Failure -> commandError = result.error
                            }
                        }
                    }
                }
                // 长按加速期间引擎也会发 SpeedChanged（boost 值），此时不能把它当基准，否则松手会还原到 boost。
                // 用 speedBoostActive 标志隔离：加速中忽略回报，仅在非加速时同步用户的正常倍率。
                is PlayerEvent.SpeedChanged -> if (!speedBoostActive) currentSpeed = event.speed
            }
        }
    }

    fun runCommand(command: suspend MediaPlayer.() -> PlayerResult<Unit>) {
        coroutineScope.launch {
            when (val result = player.command()) {
                is PlayerResult.Success -> commandError = null
                is PlayerResult.Failure -> commandError = result.error
            }
        }
    }

    // 选轨专用：错误态处理与 runCommand 完全相同，额外在**结果时刻**上报一次 onTrackSwitched。
    // 上报放在结果之后而非点击时刻，故成功与失败各一条、不产生「意图 + 结果」两条需要配对的日志。
    // 失败分支尤其重要：runCommand 原本只把 PlayerError 塞进 commandError 给 UI 显示，选轨被引擎拒绝
    // （如 ADR-0028 那类 id 空间问题）在应用日志里完全不留痕。
    fun runTrackCommand(
        kind: PlayerTrackKind,
        trackId: String?,
        trackLabel: String?,
        command: suspend MediaPlayer.() -> PlayerResult<Unit>,
    ) {
        coroutineScope.launch {
            val result = player.command()
            when (result) {
                is PlayerResult.Success -> commandError = null
                is PlayerResult.Failure -> commandError = result.error
            }
            onTrackSwitched?.invoke(
                PlayerTrackSwitch(
                    kind = kind,
                    trackId = trackId,
                    trackLabel = trackLabel,
                    error = (result as? PlayerResult.Failure)?.error,
                ),
            )
        }
    }

    // 长按加速的按下前基准：松手时原样还原倍率与播放态。onStart 记录、onEnd 消费，同一手势内跨回调保持。
    val speedBoostBaseSpeed = remember { mutableStateOf(PlaybackSpeed.Normal) }
    val speedBoostWasPaused = remember { mutableStateOf(false) }
    // 长按加速控制器：引擎支持变速时非空，否则 null → 手势层整体关闭长按加速（镜像 ADR-0037 的能力门控，
    // 与 brightness/volume 控制器缺席即禁用同一口径）。三段回调都在播放器协程域执行，不阻塞手势线程。
    val speedBoost = remember(player) {
        if (!player.capabilities.supportsPlaybackSpeedChange) {
            null
        } else {
            PlayerSpeedBoostController(
                onStart = { multiplier ->
                    // 记基准倍率与播放态；若按下时处于暂停，先恢复播放再升速（“暂停也生效”）。
                    speedBoostBaseSpeed.value = currentSpeed
                    speedBoostWasPaused.value = player.state.value != PlayerState.Playing
                    speedBoostActive = true
                    coroutineScope.launch {
                        if (speedBoostWasPaused.value) player.play()
                        player.setPlaybackSpeed(PlaybackSpeed(multiplier))
                    }
                },
                onAdjust = { multiplier ->
                    coroutineScope.launch { player.setPlaybackSpeed(PlaybackSpeed(multiplier)) }
                },
                onEnd = {
                    coroutineScope.launch {
                        player.setPlaybackSpeed(speedBoostBaseSpeed.value)
                        if (speedBoostWasPaused.value) player.pause()
                        speedBoostActive = false
                    }
                },
            )
        }
    }

    // 电量百分比：仅在 showBattery 开启时由平台 actual 注册监听（Android 读电量广播，桌面恒为 null → overlay 隐藏该项）。
    val batteryPercent = rememberBatteryPercent(interactionOptions.showBattery)

    // 把 `position` 包成一个稳定引用交给平台内容，由其在独立组合作用域内读取（见 PlayerPositionReadScope）。
    // `remember` 不取 key：provider 实例不随位置变化而更换，故位置值变化不再从该参数订阅父作用域。
    // 此处**不得**读 `position` 的值——读一次就等于把父作用域重新挂回位置订阅（onSeek 等回调仍各自独立读取）。
    val positionProvider: () -> PlayerPosition = remember { { position } }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Box(Modifier.fillMaxSize()) {
            when {
                // 页面锁定＝全页只剩视频与解除按钮：错误 / 空媒体这两个**业务呈现**锁定时不画（业务状态仍
                // 保留在 playerState / playerError 里，解锁后按最新值重现）。`else` 分支（视频 surface）的
                // 条件与组合调用点不随锁态改变，故锁定不重建、不重绑视频画面。
                media == null -> if (!pageLock.isLocked) EmptyState(message = appStringResource(AppStrings.player_media_not_ready))
                // 内部错误态在锁定时或宿主换集窗口（loadingOverride）内不呈现，且必须继续走 `else` 的 surface
                // 调用点：锁态下的 playerState.Error 或换集窗口内旧会话迟到的 Error 都不得卸载视频 surface
                // 或把旧会话错误闪现给正在切集的新会话。未锁定且非换集时保持历史语义——错误页替换播放器。
                playerState == PlayerState.Error && !pageLock.isLocked && !loadingOverride -> ErrorState(
                    message = playerError?.message ?: commandError?.message ?: appStringResource(AppStrings.player_error_generic),
                    onRetry = onRetry,
                    secondaryActionText = appStringResource(AppStrings.player_exit),
                    onSecondaryAction = onExit,
                )
                else -> PlatformPlayerSurfaceContent(
                player = player,
                media = media,
                state = playerState,
                positionProvider = positionProvider,
                buffering = if (loadingOverride) buffering.copy(isBuffering = true) else buffering,
                tracks = tracks,
                selected = selected,
                commandError = commandError,
                hasRenderedFirstFrame = hasRenderedFirstFrame,
                onSurfaceError = { error ->
                    playerError = error
                    commandError = error
                },
                onExit = onExit,
                onPlayPause = {
                    if (playerShowsPauseAction(playerState)) {
                        runCommand { pause() }
                    } else {
                        runCommand { play() }
                    }
                },
                onSeek = { seekPosition ->
                    runCommand { seek(PlayerPosition(seekPosition, position.duration)) }
                },
                onStop = { runCommand { stop() } },
                onVideoSelected = { track ->
                    runTrackCommand(PlayerTrackKind.Video, track.id, videoTrackDisplayLabel(track)) {
                        selectVideoTrack(track.id)
                    }
                },
                onAudioSelected = { track ->
                    runTrackCommand(PlayerTrackKind.Audio, track.id, audioTrackDisplayLabel(track)) {
                        selectAudioTrack(track.id)
                    }
                },
                onSubtitleSelected = { track ->
                    // 字幕「关闭」项没有 track：id 与文案同时为 null，宿主据此记成「关闭字幕」而非「切换字幕轨」。
                    runTrackCommand(
                        PlayerTrackKind.Subtitle,
                        track?.id,
                        track?.let { subtitleTrackDisplayLabel(it) },
                    ) {
                        selectSubtitleTrack(track?.id)
                    }
                },
                onSourceSelected = { source ->
                    runCommand {
                        val controlled = currentOnSelectSource
                        if (controlled != null) controlled(source.id) else selectSource(source.id)
                    }
                },
                onToggleStats = if (player.capabilities.supportsStatsOverlay) {
                    { runCommand { toggleStatsOverlay() } }
                } else {
                    null
                },
                isFullscreen = isFullscreen,
                onToggleFullscreen = onToggleFullscreen,
                logoUrl = media.logoUrl,
                episodeLabel = media.episodeLabel(),
                showEpisodeNavigation = media.episodeContext != null,
                onPlayPrevious = media.episodeContext?.previous?.let { previous ->
                    onPlayEpisode?.let { play -> { play(previous.id) } }
                },
                onPlayNext = media.episodeContext?.next?.let { next ->
                    onPlayEpisode?.let { play -> { play(next.id) } }
                },
                episodeContext = media.episodeContext,
                onPlayEpisode = onPlayEpisode,
                danmakuContent = danmakuContent,
                danmakuPanelContent = danmakuPanelContent,
                danmakuIconState = danmakuIconState,
                interactionOptions = interactionOptions,
                seekPreviewImageUrl = seekPreviewImageUrl,
                speedBoost = speedBoost,
                batteryPercent = batteryPercent,
                currentSpeed = currentSpeed,
                onSpeedSelected = if (player.capabilities.supportsPlaybackSpeedChange) {
                    { rate -> runCommand { setPlaybackSpeed(PlaybackSpeed(rate)) } }
                } else {
                    null
                },
                onScreenshot = onScreenshot,
                screenshotEnabled = screenshotEnabled,
                pageLock = pageLock,
                onRequestLock = onRequestLock,
                desktopVolumeState = desktopVolumeState,
                onDesktopVolumeChange = volumeSupport?.let { support ->
                    { percent ->
                        val clamped = percent.coerceIn(PlayerVolumeMinPercent, PlayerVolumeMaxPercent)
                        coroutineScope.launch {
                            when (val result = support.setVolumePercent(clamped)) {
                                is PlayerResult.Success -> {
                                    commandError = null
                                    currentOnVolumeChanged?.invoke(clamped)
                                }
                                is PlayerResult.Failure -> commandError = result.error
                            }
                        }
                    }
                },
                onDesktopMuteToggle = volumeSupport?.let { support ->
                    {
                        val nextMuted = !support.volumeState.value.isMuted
                        coroutineScope.launch {
                            when (val result = support.setMuted(nextMuted)) {
                                is PlayerResult.Success -> {
                                    commandError = null
                                    currentOnMutedChanged?.invoke(nextMuted)
                                }
                                is PlayerResult.Failure -> commandError = result.error
                            }
                        }
                    }
                },
                videoSurface = videoSurface,
                )
            }
            // 锁定时隐藏 Anime4K 入口：它是本组合树里的独立兄弟节点（不在 PlayerOverlayContent 子树内，
            // 后者锁定后整棵卸载），故必须单独门控，否则锁定后仍能点开画质菜单。
            if (!pageLock.isLocked) {
                Anime4kModeMenu(
                    player = player,
                    onModeSelected = onVideoEnhancementModeChanged,
                    modifier = Modifier.align(Alignment.TopEnd),
                )
            }
        }
    }
}

@Composable
private fun Anime4kModeMenu(
    player: MediaPlayer,
    onModeSelected: (VideoEnhancementMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val support = player as? VideoEnhancementSupport ?: return
    var expanded by remember { mutableStateOf(false) }
    var selected by remember(player) { mutableStateOf(support.videoEnhancementMode) }
    Box(
        modifier = modifier
            .padding(12.dp),
    ) {
        IconButton(
            onClick = { expanded = true },
            enabled = player.state.value != PlayerState.Released,
        ) {
            Icon(
                imageVector = Icons.Filled.AutoAwesome,
                contentDescription = appStringResource(AppStrings.player_anime4k_enhancement),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            VideoEnhancementMode.entries.forEach { mode ->
                DropdownMenuItem(
                    text = {
                        Text(
                            when (mode) {
                                VideoEnhancementMode.Off -> appStringResource(AppStrings.player_enhancement_off)
                                VideoEnhancementMode.Performance -> appStringResource(AppStrings.player_enhancement_performance)
                                VideoEnhancementMode.Quality -> appStringResource(AppStrings.player_enhancement_quality)
                            },
                        )
                    },
                    onClick = {
                        selected = mode
                        support.setVideoEnhancementMode(mode)
                        onModeSelected(mode)
                        expanded = false
                    },
                    trailingIcon = if (selected == mode) {
                        { Text("✓") }
                    } else null,
                )
            }
        }
    }
}

// Keeps a once-known total duration when a later position event reports a null one. mpv emits
// `time-pos` updates before (and during buffering/seek, around) the `duration` property settling, so a
// raw assignment would blank the timeline's end time and disable the slider. Buffering must not strip
// already-resolved overlay state, so the previous non-null duration is retained.
private fun PlayerPosition.withRetainedDuration(next: PlayerPosition): PlayerPosition =
    if (next.duration == null && duration != null) next.copy(duration = duration) else next

// The overlay caption shown above the timeline. For a series episode it is "S01E02 · Title" (the
// SxxExx prefix is dropped when the numbers are unknown); for a movie it is the title alone. Null when
// neither an episode label nor a title is available.
internal fun PlayerMedia.episodeLabel(): String? {
    val current = episodeContext?.current
    if (current != null) {
        val code = episodeCode(current.seasonNumber, current.episodeNumber)
        return if (code != null) "$code · ${current.title}" else current.title
    }
    return title?.takeIf { it.isNotBlank() }
}

internal fun episodeCode(seasonNumber: Int?, episodeNumber: Int?): String? = when {
    seasonNumber != null && episodeNumber != null -> "S${seasonNumber.twoDigits()}E${episodeNumber.twoDigits()}"
    seasonNumber != null -> "S${seasonNumber.twoDigits()}"
    episodeNumber != null -> "E${episodeNumber.twoDigits()}"
    else -> null
}

private fun Int.twoDigits(): String = if (this in 0..9) "0$this" else toString()
