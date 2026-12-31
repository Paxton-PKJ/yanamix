package me.paxton.yanamix.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onEach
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
import me.paxton.yanamix.data.danmaku.redactDanmakuEpisodeIdForLog
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.settings.AppLanguageSettings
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
import me.paxton.yanamix.videoplayer.api.matchesSessionEpoch
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource
import me.paxton.yanamix.ui.strings.resolveAppString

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
    onSettingsWriteFailure: ((String, Throwable) -> Unit)? = null,
    onSettingsReadFailure: ((String, Throwable) -> Unit)? = null,
    shouldAcceptEvent: (PlayerEvent) -> Boolean = { it.matchesSessionEpoch(player.currentSessionEpoch) },
): PlayerDanmakuController {
    val panelState = remember { DanmakuPanelState() }
    val latestWriteFailure by rememberUpdatedState(onSettingsWriteFailure)
    val latestReadFailure by rememberUpdatedState(onSettingsReadFailure)
    val reportWriteFailure: (String, Throwable) -> Unit = remember(logger) {
        { operation, error -> reportDanmakuSettingsWriteFailure(logger, latestWriteFailure, operation, error) }
    }
    val reportReadFailure: (String, Throwable) -> Unit = remember(logger) {
        { operation, error -> reportDanmakuSettingsReadFailure(logger, latestReadFailure, operation, error) }
    }
    val settingsLoadErrorText = appStringResource(AppStrings.danmaku_settings_load_error)
    val latestSettingsLoadErrorText by rememberUpdatedState(settingsLoadErrorText)
    val reloadGeneration = panelState.settingsReloadGeneration

    // 观察流遇解码/存储失败时保留占位展示并按源记录失败，绝不把占位写回；
    // Flow.catch 仅忽略与下游收集协程同源的取消，上游在当前 Job 仍活跃时主动抛出的 CancellationException
    // 须在记录失败前显式重抛；各源仅在自身收到健康值时清除对应错误，避免其他健康流掩盖仍在失败的源。
    val config by remember(settingsRepository, reloadGeneration) {
        settingsRepository.observeConfig()
            .onEach { panelState.clearSettingsLoadFailure(DanmakuSettingsSource.Config) }
            .catch { error ->
                if (error is CancellationException) throw error
                panelState.recordSettingsLoadFailure(DanmakuSettingsSource.Config, latestSettingsLoadErrorText)
                reportReadFailure("读取弹幕配置", error)
            }
    }.collectAsState(initial = DanmakuConfig())
    // 已导入字体列表：供面板字体选择器列出，并把 config.fontId 解析到磁盘文件路径加载为 FontFamily。
    val fonts by remember(settingsRepository, reloadGeneration) {
        settingsRepository.observeFonts()
            .onEach { panelState.clearSettingsLoadFailure(DanmakuSettingsSource.Fonts) }
            .catch { error ->
                if (error is CancellationException) throw error
                panelState.recordSettingsLoadFailure(DanmakuSettingsSource.Fonts, latestSettingsLoadErrorText)
                reportReadFailure("读取弹幕字体列表", error)
            }
    }.collectAsState(initial = emptyList())
    // 屏蔽词列表：在渲染层以谓词形式即时过滤（不重拉网络、不重排轨道），D5 设置页与 D6 overlay 面板共享同一持久化源。
    val blocklist by remember(settingsRepository, reloadGeneration) {
        settingsRepository.observeBlocklist()
            .onEach { panelState.clearSettingsLoadFailure(DanmakuSettingsSource.Blocklist) }
            .catch { error ->
                if (error is CancellationException) throw error
                panelState.recordSettingsLoadFailure(DanmakuSettingsSource.Blocklist, latestSettingsLoadErrorText)
                reportReadFailure("读取弹幕屏蔽词", error)
            }
    }.collectAsState(initial = emptyList())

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
    val coroutineScope = remember(playerPageScope, logger) {
        PlayerDanmakuScope(playerPageScope, logger)
    }

    // 弹幕装载归属协调器：把自动匹配 / 手动绑定 / 重新匹配 / 手动选集统一成单一「当前有效请求」，用媒体身份
    // + 请求令牌保证异步结果只归属其发起时的媒体与请求（见 [PlayerDanmakuLoader]）。身份 = media + mediaRef，
    // 均为结构化相等，故相同媒体的普通重组不改变 key、不触发重载。
    val mediaIdentity = media?.let { DanmakuMediaIdentity(it, mediaRef) }
    val playbackClock = remember(player, danmakuState) { PlayerDanmakuPlaybackClock(danmakuState) }
    val danmakuLoader = remember(
        coroutineScope,
        danmakuState,
        panelState,
        danmakuUseCase,
        settingsRepository,
        playbackClock,
        reportWriteFailure,
        reportReadFailure,
    ) {
        PlayerDanmakuLoader(
            scope = coroutineScope,
            useCase = danmakuUseCase,
            settingsRepository = settingsRepository,
            host = DanmakuHostLoadTarget(danmakuState),
            panelState = panelState,
            logger = logger,
            currentPlaybackPositionMs = { playbackClock.latestPositionMs },
            onSettingsWriteFailure = reportWriteFailure,
            onSettingsReadFailure = reportReadFailure,
        )
    }
    // 媒体身份进入/变化、或弹幕总开关 enabled 变化时触发装载。key 含 enabled：false→true 会为**当前媒体**
    // 重新触发（旧实现只以 media 为 key，关闭后再开启不会加载，见 implementation-audit.md 编排层事项 2）。
    // 同一 loader 下 key 只含 identity 与 enabled，不含其它 config 字段，故字体/透明度等变更
    // 不会触发重拉；相同身份已成功装载时由 loader 保留数据、不重拉（手动选择/绑定语义得以保留）。
    LaunchedEffect(danmakuLoader, mediaIdentity, config.enabled) {
        danmakuLoader.onMediaScopeChanged(mediaIdentity, config.enabled)
    }
    // 退出组合期：作废并取消仍在途的装载，清理匹配信息。
    DisposableEffect(danmakuLoader) {
        onDispose { danmakuLoader.dispose() }
    }

    // 播放器事件同步。弹幕时钟只在「播放器想播 && 首帧已渲染 && 未在缓冲」时推进：mpv 在
    // file-loaded 即报 Playing（此时视频输出尚未配置、画面还在加载转圈），且播放中途 buffering 时
    // 画面卡住，若此刻仍放行弹幕会出现「视频未加载/缓冲中弹幕仍在播」。与桌面视频遮罩同口径。
    // 经统一会话来源过滤（默认 matchesSessionEpoch，在 PlayerRoute 中接入同一 PlayerSessionErrorGuard），
    // 确保旧会话滞留的 Loading / SeekCompleted / PositionChanged / FirstFrameRendered / BufferingChanged
    // 不会归零当前时钟、清空并重拉当前弹幕或提前解除首帧门控。
    val currentShouldAcceptEvent by rememberUpdatedState(shouldAcceptEvent)
    LaunchedEffect(player, playbackClock, danmakuLoader) {
        collectPlayerDanmakuEvents(
            player = player,
            playbackClock = playbackClock,
            onPlaybackLoading = danmakuLoader::onPlaybackLoading,
            shouldAcceptEvent = { event -> currentShouldAcceptEvent(event) },
        )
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
    val settingsWriter = remember(coroutineScope, settingsRepository, logger, reportWriteFailure) {
        PlayerDanmakuSettingsWriter(coroutineScope, settingsRepository, logger, reportWriteFailure)
    }
    val onConfigChange: ((DanmakuConfig) -> DanmakuConfig) -> Unit = { transform ->
        val newConfig = transform(panelState.config)
        panelState.updateConfig(newConfig)
        danmakuState.updateConfig(newConfig)
        settingsWriter.updateConfig(transform)
    }

    // 屏蔽词增删改：均写回同一持久化源（observeBlocklist 会驱动 blocklist 重组 → 谓词重编译 → 即时生效），
    // 设置页与 overlay 面板共用仓储的原子增量修改，回调不捕获组合期的列表快照。
    val onAddBlocklistEntry: (String, Boolean) -> Unit = { pattern, isRegex ->
        settingsWriter.addBlocklistEntry(pattern, isRegex)
    }
    val onRemoveBlocklistEntry: (BlocklistEntry) -> Unit = { entry ->
        settingsWriter.removeBlocklistEntry(entry)
    }
    val onToggleBlocklistEntry: (BlocklistEntry, Boolean) -> Unit = { entry, enabled ->
        settingsWriter.toggleBlocklistEntry(entry, enabled)
    }

    // 重新匹配：委托给装载协调器（开启新的有效请求，latest-request-wins）。
    val onRematch: () -> Unit = { danmakuLoader.rematch() }

    val onManualSearch: (String) -> Unit = { keyword ->
        launchPlayerDanmakuManualSearch(
            scope = coroutineScope,
            media = media,
            keyword = keyword,
            danmakuUseCase = danmakuUseCase,
            panelState = panelState,
            logger = logger,
        )
    }

    // 加载某源 Tab 内所有条目的弹幕数量（search/bangumi 不返回逐集数，须对单集额外 fetch）。
    // 只在用户切到该源 Tab 时触发，跳过已有状态的条目，并发拉取；单条失败不影响其他条。
    val onLoadCounts: (String) -> Unit = { providerId ->
        launchPlayerDanmakuLoadCounts(
            scope = coroutineScope,
            providerId = providerId,
            danmakuUseCase = danmakuUseCase,
            panelState = panelState,
            logger = logger,
        )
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
    is PlayerEvent.FirstFrameRendered -> DanmakuPlaybackDiagnosticEvent.FirstFrameRendered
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
internal suspend fun collectPlayerDanmakuEvents(
    player: MediaPlayer,
    playbackClock: PlayerDanmakuPlaybackClock,
    onPlaybackLoading: () -> Unit,
    shouldAcceptEvent: (PlayerEvent) -> Boolean = { it.matchesSessionEpoch(player.currentSessionEpoch) },
) {
    player.events.collect { event ->
        if (!shouldAcceptEvent(event)) return@collect
        playbackClock.onEvent(event, onPlaybackLoading)
    }
}

internal fun danmakuUiLogContext(): LogContext = LogContext(domain = LogDomain.Danmaku)

/**
 * 播放器弹幕编排的受监督子作用域：以 `SupervisorJob` 隔离单条装载/搜索/计数/设置写入异常，
 * 避免单个子协程异常取消整个播放器会话的弹幕能力；同时实现 [RememberObserver]，在退出组合或
 * 组合被放弃时主动取消子作用域与全部在途弹幕协程（与 `OwnedAppScope` 生命周期契约一致）。
 */
internal class PlayerDanmakuScope(
    parent: CoroutineScope,
    private val logger: AppLogger? = null,
) : CoroutineScope, RememberObserver {
    private val job = SupervisorJob(parent.coroutineContext[Job])
    private val exceptionHandler = CoroutineExceptionHandler { _, failure ->
        if (failure !is CancellationException) {
            logSanitizedDanmakuUnhandledException(logger, failure)
        }
    }

    override val coroutineContext: CoroutineContext = parent.coroutineContext + job +
        pageScopeContextElement(PlayerPageScope) + exceptionHandler

    fun close() {
        job.cancel()
    }

    override fun onRemembered() = Unit
    override fun onForgotten() = close()
    override fun onAbandoned() = close()
}

internal fun logSanitizedDanmakuUnhandledException(
    logger: AppLogger?,
    error: Throwable,
) {
    if (logger == null) return
    val detail = formatSanitizedDanmakuThrowableDetail(error)
    logger.log(
        level = LogLevel.Error,
        tag = TAG,
        message = "弹幕协程未捕获异常 ($detail)",
        cause = null,
        context = danmakuUiLogContext(),
    )
}

internal fun launchPlayerDanmakuManualSearch(
    scope: CoroutineScope,
    media: PlayerMedia?,
    keyword: String,
    danmakuUseCase: DanmakuUseCase,
    panelState: DanmakuPanelState,
    logger: AppLogger?,
) {
    if (keyword.isBlank()) return
    panelState.beginManualSearch()
    scope.launch {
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
        try {
            withNewTrace {
                when (val result = danmakuUseCase.search(query)) {
                    is DomainResult.Success -> {
                        // search 已返回按源分组的 DanmakuSourceSearchResult（ADR-0032），直接填充面板。
                        panelState.manualSearchSuccess(result.value)
                    }
                    is DomainResult.Failure -> {
                        panelState.manualSearchFailure(presentManualSearchFailure(result.error))
                        logger?.log(
                            LogLevel.Warning,
                            TAG,
                            "手动搜索弹幕失败: keyword='$keyword', ${result.error.message}",
                            context = danmakuUiLogContext(),
                        )
                    }
                }
            }
        } catch (cancellation: CancellationException) {
            panelState.cancelManualSearch()
            throw cancellation
        } catch (error: Throwable) {
            val detail = formatSanitizedDanmakuThrowableDetail(error)
            panelState.manualSearchFailure(
                presentManualSearchFailure(
                    DomainError.ExternalFailure(
                        message = detail,
                        cause = error::class.simpleName,
                    ),
                ),
            )
            logger?.log(
                LogLevel.Warning,
                TAG,
                "手动搜索弹幕异常 ($detail)",
                cause = null,
                context = danmakuUiLogContext(),
            )
        }
    }
}

internal fun launchPlayerDanmakuLoadCounts(
    scope: CoroutineScope,
    providerId: String,
    danmakuUseCase: DanmakuUseCase,
    panelState: DanmakuPanelState,
    logger: AppLogger?,
) {
    val source = panelState.manualSearchResults.find { it.providerId == providerId } ?: return
    val pending = source.matches.filter { match ->
        DanmakuPanelState.countKey(match.providerId, match.episodeId) !in panelState.manualCounts
    }
    if (pending.isEmpty()) return
    panelState.beginCounts(
        pending.map { DanmakuPanelState.countKey(it.providerId, it.episodeId) },
    )
    pending.forEach { match ->
        val key = DanmakuPanelState.countKey(match.providerId, match.episodeId)
        scope.launch {
            // 每条数量查询各自一个 trace（不共用）：它们是并发的独立取数，共用 trace 会把几十条
            // 混进一个节点、各自的 HTTP 子节点无从对应到具体条目。
            try {
                withNewTrace {
                    when (val result = danmakuUseCase.countDanmaku(match.providerId, match.episodeId)) {
                        is DomainResult.Success -> panelState.countSuccess(key, result.value)
                        is DomainResult.Failure -> {
                            panelState.countFailure(key)
                            logger?.log(
                                LogLevel.Warning,
                                TAG,
                                "弹幕数量拉取失败: providerId=${match.providerId}, episodeId=${redactDanmakuEpisodeIdForLog(match.episodeId)}, ${result.error.message}",
                                context = danmakuUiLogContext(),
                            )
                        }
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                panelState.countFailure(key)
                val detail = formatSanitizedDanmakuThrowableDetail(error)
                logger?.log(
                    LogLevel.Warning,
                    TAG,
                    "弹幕数量拉取异常: providerId=${match.providerId}, episodeId=${redactDanmakuEpisodeIdForLog(match.episodeId)} ($detail)",
                    cause = null,
                    context = danmakuUiLogContext(),
                )
            }
        }
    }
}

/**
 * 将手动搜索的 [DomainError] 映射为安全本地化的用户可见文案，不透传原始异常/地址文本，
 * 且按类型区分设置读取失败（[DomainError.StorageFailure]）与网络/响应/外部失败。
 */
internal fun presentManualSearchFailure(error: DomainError): String {
    val language = AppLanguageSettings.lockedDisplayLanguage
    return when (error) {
        is DomainError.StorageFailure -> resolveAppString(language, AppStrings.danmaku_manual_search_error_storage)
        is DomainError.NetworkFailure -> resolveAppString(language, AppStrings.danmaku_manual_search_error_network)
        is DomainError.ResponseFailure -> {
            val status = error.statusCode
            if (status != null) {
                resolveAppString(language, AppStrings.danmaku_manual_search_error_response_status, status)
            } else {
                resolveAppString(language, AppStrings.danmaku_manual_search_error_response)
            }
        }
        is DomainError.Unauthorized, is DomainError.PermissionDenied -> resolveAppString(language, AppStrings.danmaku_manual_search_error_auth)
        is DomainError.NotFound -> resolveAppString(language, AppStrings.danmaku_manual_search_error_not_found)
        is DomainError.Unsupported, is DomainError.Validation -> resolveAppString(language, AppStrings.danmaku_manual_search_error_unsupported)
        is DomainError.ExternalFailure, is PlaybackError -> resolveAppString(language, AppStrings.danmaku_manual_search_error_generic)
    }
}
