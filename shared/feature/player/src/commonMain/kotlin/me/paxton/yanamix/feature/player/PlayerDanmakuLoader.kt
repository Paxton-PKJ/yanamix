package me.paxton.yanamix.feature.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.danmaku.ui.DanmakuHostState
import me.paxton.yanamix.data.danmaku.DanmakuResolveOutcome
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.data.danmaku.redactDanmakuEpisodeIdForLog
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import me.paxton.yanamix.ui.foundation.i18n.presentDomainError
import me.paxton.yanamix.videoplayer.api.PlayerMedia

// 日志 tag 沿用既有「播放器弹幕编排」类别名，不因装载逻辑搬到本文件而改变日志分类（用户可见）。
private const val TAG = "PlayerDanmakuEffect"

/**
 * 一次弹幕装载所属的**媒体身份**：当前媒体 + 其可空 [MediaRef]。二者都是结构化相等（data class），故相同媒体的
 * 普通重组不会改变身份、不触发重载；切换媒体（media 或 mediaRef 变更）才改变身份。
 */
internal data class DanmakuMediaIdentity(
    val media: PlayerMedia,
    val mediaRef: MediaRef?,
)

/**
 * 装载协调器对**渲染目标**（真实实现为 [DanmakuHostState]）的最小写入面：装载提交与重开校时。
 *
 * 抽成接口的目的：让协调器的**归属**逻辑可在**不渲染 composition、不依赖 danmaku-ui 内部可见性**的情况下离线
 * 验证（Host 的可见集合 / notice 均为 danmaku-ui internal，feature 层测试读不到）。生产实现 [DanmakuHostLoadTarget]
 * 只是把调用原样转发给真实 Host，不新增或改变其时钟语义。
 */
internal interface DanmakuLoadHost {
    /** 当前弹幕时钟位置（整毫秒边界），供装载完成时重排到同一时间权威。 */
    val currentPositionMs: Long

    /** 装载/重排一批弹幕数据（[enterFromRightEdge] 为 true 时不回补历史，全部从右缘进场）。 */
    fun repopulate(danmaku: List<Danmaku>, positionMs: Long, enterFromRightEdge: Boolean)

    /** 显示「已装载 N 条弹幕」提示横幅。 */
    fun showNotice(text: String)

    /** 复用已装载索引校时，保持 Host 自身的暂停/缓冲语义。 */
    fun seek(positionMs: Long)
}

/** [DanmakuLoadHost] 的生产实现：原样转发到真实 [DanmakuHostState]。 */
internal class DanmakuHostLoadTarget(private val host: DanmakuHostState) : DanmakuLoadHost {
    override val currentPositionMs: Long get() = host.currentPositionMs
    override fun repopulate(danmaku: List<Danmaku>, positionMs: Long, enterFromRightEdge: Boolean) =
        host.repopulate(danmaku, positionMs, enterFromRightEdge)
    override fun showNotice(text: String) = host.showNotice(text)
    override fun seek(positionMs: Long) = host.seek(positionMs)
}

/**
 * 播放器弹幕装载的**归属协调器**：把「自动匹配 / 手动绑定 / 同媒体重新匹配 / 手动选集」统一成单一「当前有效
 * 请求」，用**媒体身份 + 单调请求令牌**保证异步结果只归属其发起时的媒体与请求。
 *
 * 解决的问题（见 implementation-audit.md「编排层静态确认事项」1–3）：旧的 `rememberCoroutineScope.launch`
 * 各自为战，media 变化不会取消它们；一个媒体的迟到成功/失败/notice 会覆盖后来媒体的 Host 与匹配信息。
 *
 * 机制：
 * - 每次有效的 scope 变化或用户重选（[onMediaScopeChanged] / [rematch] / [manualSelect] / [dispose]）都
 *   [beginRequest]：取消并作废仍在途的旧 job，递增 [requestToken]。
 * - 每条装载协程在**任何提交**（repopulate / showNotice / updateMatchInfo / 日志 / 绑定持久化）之前用
 *   [isCurrent] 校验自己的令牌；令牌过期即静默丢弃——**覆盖取消不合作或已返回仍迟到的结果**（取消只服务
 *   愿意协作的挂起点，迟到结果的归属由令牌兜底）。
 * - 绑定 fetch 失败的自动回退**留在同一有效请求**（同一令牌）内，不另起无保护 job，故其迟到结果同样受门禁约束。
 * - 播放器切集/重载的 `Loading` 清场也走本协调器的显式生命周期入口 [onPlaybackLoading]：清场即作废「已装载」
 *   标记，并按当前请求是否还有未来结果决定「保留在途请求」还是「补一次有效重载」。
 *
 * 本类是纯状态/逻辑（无 Compose、无 UI），可被离线测试直接驱动：用可控挂起的 fake `DanmakuUseCase` 与
 * `DanmakuSettingsRepository` 构造 A/B 乱序、迟到返回、dispose 等场景，断言真实 `DanmakuHostState` 与
 * `DanmakuPanelState` 的归属。此类**不**验证 composition 行为（effect 接线、remember 生命周期由静态核对）。
 */
internal class PlayerDanmakuLoader(
    private val scope: CoroutineScope,
    private val useCase: DanmakuUseCase,
    private val settingsRepository: DanmakuSettingsRepository,
    private val host: DanmakuLoadHost,
    private val panelState: DanmakuPanelState,
    private val logger: AppLogger?,
    private val currentPlaybackPositionMs: () -> Long = { host.currentPositionMs },
    private val onSettingsWriteFailure: ((String, Throwable) -> Unit)? = null,
    private val onSettingsReadFailure: ((String, Throwable) -> Unit)? = null,
) {
    // 单调递增的请求令牌：每次 beginRequest 递增。装载结果提交前比对，过期即丢弃。
    private var requestToken = 0L
    // 当前仍在途的装载 job（自动/绑定/回退/重匹配/手动）。切换或销毁时取消它（协作路径）；其迟到结果由令牌兜底。
    private var activeJob: Job? = null
    // 最近一次 onMediaScopeChanged 的媒体身份：用于判定「身份是否变化」（变化才清匹配信息、预填检索名）。
    private var scopeIdentity: DanmakuMediaIdentity? = null
    // 最近一次**成功装载**的媒体身份。同一身份再次触发（如弹幕总开关关→开、字体/透明度等无关配置变更后重进）
    // 时保留已装载数据、不重新拉取；身份变化（数据将被替换）时清除。见 [onMediaScopeChanged]。
    private var loadedIdentity: DanmakuMediaIdentity? = null
    // 最近一次**已提交装载结果**（成功装载）的请求令牌：用于判断「当前有效请求是否还有未来结果」。见
    // [onPlaybackLoading]。只看 [activeJob]`.isActive` 不够——它无法区分「已提交、不会再有结果」与「跑完但
    // 从未提交」（后者同样没有未来结果，必须允许重载）。
    private var committedToken = 0L
    // 最近一次 onMediaScopeChanged 的启用态：Loading 生命周期入口据此判断是否为当前媒体重启装载。
    private var lastEnabled = false

    /** 开启一次新的「有效请求」：取消并作废仍在途的旧 job，返回新令牌。 */
    private fun beginRequest(): Long {
        activeJob?.cancel()
        activeJob = null
        requestToken++
        return requestToken
    }

    /** 该令牌是否仍是当前有效请求（未过期）。所有提交前必须以此校验归属。 */
    private fun isCurrent(token: Long): Boolean = token == requestToken

    /**
     * 媒体身份/启用状态进入或变化（由 `LaunchedEffect(identity, enabled)` 驱动）。
     *
     * - 身份变化（含切到 `null`）：旧集匹配不再代表当前媒体 → 清匹配信息、按新媒体预填建议检索名、清除已装载标记，
     *   并**立即清掉 Host 上属于上一个媒体的数据**（不等 Loading 事件：事件未到/未被订阅时会遗留旧集数据在屏上）。
     * - 任何 scope 变化都开启新的有效请求：作废并取消先前仍在途的装载。
     * - `identity == null`：清空画面（切集 Loading 之外的媒体清空路径），不装载。
     * - `!enabled`：弹幕总开关关闭，不装载（画面保留，由 Host 的 enabled 分支卸载渲染）。
     * - 同一身份**已成功装载**：保留已装载数据与手动选择/绑定结果，不重新拉取（关→开、字体/透明度等配置变更后
     *   重进都不触发重拉）；关→开时仍按最新播放位置校时一次。
     * - 其余（新身份、或尚未成功装载）：按「手动绑定优先，否则自动匹配」装载当前媒体。
     */
    suspend fun onMediaScopeChanged(identity: DanmakuMediaIdentity?, enabled: Boolean) {
        val reopening = enabled && !lastEnabled
        lastEnabled = enabled
        val identityChanged = identity != scopeIdentity
        scopeIdentity = identity
        if (identityChanged) {
            panelState.updateSuggestedSearchTitle(identity?.media?.let { suggestedSearchTitle(it) })
            panelState.updateMatchInfo(null, null)
            // 新身份即将替换 Host 数据（或切到 null），旧的「已装载」标记不再适用。
            loadedIdentity = null
            // 立即清掉上一个媒体的 Host 数据。位置锚点用**当前时钟**（不用 0 或旧媒体的位置常量乱覆盖），
            // 交给新媒体的位置事件同步；切到 null 走下面的既有清 0 分支（保留其语义）。
            if (identity != null) {
                host.repopulate(emptyList(), host.currentPositionMs, enterFromRightEdge = false)
            }
        }
        val token = beginRequest()
        if (identity == null) {
            host.repopulate(emptyList(), 0L, enterFromRightEdge = false)
            return
        }
        if (!enabled) {
            logDanmakuAutoLoadSkipped(logger)
            return
        }
        // Host 关闭期间没有 tick；暂停恢复、缓冲结束或倍速事件留下的旧锚点不能当作重开位置。
        // 同媒体真正关→开只校准一次（包括首次启用时数据尚未装载），普通重组与换集不重复 seek。
        if (reopening && !identityChanged) host.seek(currentPlaybackPositionMs())
        if (loadedIdentity == identity) return
        activeJob = scope.launch { runMediaLoad(token, identity) }
    }

    /**
     * 同媒体重新匹配（用户显式动作）：即使已有数据也重新按自动匹配拉取。开启新的有效请求（latest-request-wins）：
     * 在途的旧自动/绑定装载被作废，其迟到结果不得覆盖本次结果。
     */
    fun rematch() {
        val identity = scopeIdentity ?: return
        val query = buildSearchQuery(identity.media)
        if (query == null) {
            // 早退不经装载，故没有 trace 可复用；单独开一个使其成为带页面/操作标签的独立节点，而非无标签素行。
            scope.launch {
                withNewTrace {
                    logger?.log(
                        LogLevel.Warning,
                        TAG,
                        "重新匹配失败：无法构造搜索 query。",
                        context = danmakuUiLogContext(),
                    )
                }
            }
            return
        }
        val token = beginRequest()
        activeJob = scope.launch { runAutoMatch(token, identity, query) }
    }

    /**
     * 手动选集（用户显式动作）：按所选 providerId/episodeId 拉取、注入并持久化绑定。
     *
     * - 开启新的有效请求（latest-request-wins）：在途的旧自动匹配迟到也不得覆盖本次手动结果。
     * - 绑定持久化用**发起请求时捕获的 [mediaRef]**：跨挂起点后即便上层闭包变量已变，也不操作新媒体状态。
     * - 绑定持久化（[DanmakuSettingsRepository.setBinding]）本身是挂起点：**整个成功提交**（repopulate / notice /
     *   匹配信息 / 面板成功态 / 搜索态复位）统一排在它之后并**再次校验令牌**，故挂起期间被后来者取代时，恢复后
     *   不会用已被取代的请求清掉后来者已开始的手动面板（搜索结果/加载态）。
     */
    fun manualSelect(item: ManualSelectItem, mediaRef: MediaRef?) {
        val capturedRef = mediaRef
        val token = beginRequest()
        panelState.beginManualFetch()
        activeJob = scope.launch {
            try {
                withNewTrace {
                    when (val fetchResult = useCase.manualFetch(item.providerId, item.episodeId)) {
                        is DomainResult.Success -> {
                            if (!isCurrent(token)) return@withNewTrace
                            val outcome = fetchResult.value
                            // 持久化绑定（编码 "providerId|episodeId"），下次播放同一集直接使用；用**发起请求时捕获的**
                            // mediaRef 写入原目标，不操作新媒体状态。
                            if (capturedRef != null) {
                                try {
                                    settingsRepository.setBinding(
                                        capturedRef.serverId.value,
                                        capturedRef.mediaId.value,
                                        "${item.providerId}|${item.episodeId}",
                                    )
                                } catch (cancellation: CancellationException) {
                                    throw cancellation
                                } catch (error: Throwable) {
                                    if (isCurrent(token)) {
                                        val diagnosticMessage = error.message ?: error.toString()
                                        val domainError = DomainError.StorageFailure(
                                            message = diagnosticMessage,
                                            cause = error::class.simpleName,
                                            code = DomainErrorCode.DanmakuBindingSaveFailed,
                                        )
                                        panelState.manualFetchFailure(domainError, diagnosticMessage)
                                        reportDanmakuSettingsWriteFailure(
                                            logger = logger,
                                            onFailure = onSettingsWriteFailure,
                                            operation = DanmakuBindingSaveOperation,
                                            error = error,
                                        )
                                    }
                                    return@withNewTrace
                                }
                            }
                            // setBinding 是真实挂起点（写数据库，可能不响应取消）：期间本请求可能已被更新请求取代。
                            // 故成功提交与面板复位统一放在「持久化完成 + 再次校验令牌」之后——否则 A 在此挂起、B 已开始
                            // 搜索/加载后再放行 A，A 的 manualFetchSuccess/resetManualSearch 会清掉 B 的面板。
                            if (!isCurrent(token)) return@withNewTrace
                            // 手动选集的展示信息口径与自动/绑定不同：番名用**所选条目**的 title，源名回退到 providerId。
                            commitOutcome(
                                token = token,
                                outcome = outcome,
                                sourceName = outcome.sourceName ?: item.providerId,
                                animeTitle = item.title,
                                logMessage = "手动选集弹幕已加载并绑定: providerId=${item.providerId}, episodeId=${redactDanmakuEpisodeIdForLog(item.episodeId)}",
                            )
                            panelState.manualFetchSuccess()
                            panelState.resetManualSearch()
                        }
                        is DomainResult.Failure -> {
                            if (!isCurrent(token)) return@withNewTrace
                            panelState.manualFetchFailure(fetchResult.error, presentDomainError(fetchResult.error))
                            logger?.log(
                                LogLevel.Warning,
                                TAG,
                                "手动选集弹幕加载失败: providerId=${item.providerId}, episodeId=${redactDanmakuEpisodeIdForLog(item.episodeId)}, ${fetchResult.error.message}",
                                context = danmakuUiLogContext(),
                            )
                        }
                    }
                }
            } catch (cancellation: CancellationException) {
                // 仅当本请求仍持有当前令牌时才收尾加载态，避免旧请求 A 被新请求 B 接管后迟到的取消清掉 B 的加载状态；
                // 不走假成功、不重置搜索结果，并原样重抛取消。
                if (isCurrent(token)) {
                    panelState.manualFetchCancelled()
                }
                throw cancellation
            } catch (error: Throwable) {
                if (isCurrent(token)) {
                    val detail = formatSanitizedDanmakuThrowableDetail(error)
                    val domainError = DomainError.ExternalFailure(
                        message = detail,
                        cause = error::class.simpleName,
                    )
                    panelState.manualFetchFailure(domainError, presentDomainError(domainError))
                    logger?.log(
                        LogLevel.Warning,
                        TAG,
                        "手动选集弹幕加载异常: providerId=${item.providerId}, episodeId=${redactDanmakuEpisodeIdForLog(item.episodeId)} ($detail)",
                        cause = null,
                        context = danmakuUiLogContext(),
                    )
                }
            }
        }
    }

    /** 退出组合/控制器销毁：作废并取消仍在途的装载，清理本控制器持有的匹配信息。 */
    fun dispose() {
        beginRequest()
        panelState.updateMatchInfo(null, null)
    }

    /**
     * 播放器进入 `Loading`（切集/重载）的**显式生命周期入口**（由 `PlayerEvent.StateChanged(Loading)` 驱动；
     * 时钟暂停与首帧复位仍留在 effect 侧，见 `PlayerDanmakuEffect`）。
     *
     * 此前该清场由 effect 直接 `state.repopulate(emptyList(), 0L)` 完成，协调器不知情 → [loadedIdentity] 仍标记
     * 成功，其后同一媒体的开关/配置变更会因「已装载」早退而不重拉，画面可能永久为空。
     *
     * 职责：
     * - **清场**：清空 Host 数据并**作废已装载标记**，使同一媒体随后仍能重新装载。位置复位到 0（切集/重载：
     *   新一集从头计，与既有 effect 行为一致）。
     * - **不误伤在途请求**：当前有效请求尚未提交（仍在 fetch/绑定等待）时**保留**它——它返回后按同一令牌重新
     *   提交，既不取消、也不另起一次重复取数。判定同时用 [committedToken] 与 [activeJob]：跑完但从未提交的请求
     *   （如无法构造 query）同样没有未来结果，必须允许重载。
     * - **补一次有效重载**：该请求已经提交过（没有未来结果能重装）时，为当前媒体开启新的有效请求，保证清场后
     *   不会永久空屏；[beginRequest] 递增令牌使清场前的结果不能越代提交。
     * - 只在**这个显式生命周期入口**触发，普通重组/字体/透明度变更不走此路径，故不会重拉。
     */
    fun onPlaybackLoading() {
        loadedIdentity = null
        val identity = scopeIdentity
        host.repopulate(emptyList(), 0L, enterFromRightEdge = false)
        if (identity == null) return
        if (!lastEnabled) return
        val hasPendingResult = committedToken != requestToken && activeJob?.isActive == true
        if (hasPendingResult) return
        val token = beginRequest()
        activeJob = scope.launch { runMediaLoad(token, identity) }
    }

    // ---- 装载管线（全部在 scope 内运行，每个提交点校验令牌）----

    private suspend fun runMediaLoad(token: Long, identity: DanmakuMediaIdentity) {
        val media = identity.media
        val mediaRef = identity.mediaRef
        // 优先使用手动绑定（用户已手动选过的集）。绑定编码 "providerId|episodeId"，解析后按 providerId 路由 fetch。
        if (mediaRef != null) {
            val bound = try {
                settingsRepository.getBinding(mediaRef.serverId.value, mediaRef.mediaId.value)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                if (isCurrent(token)) {
                    val detail = formatSanitizedDanmakuThrowableDetail(error)
                    panelState.recordLoadFailure(DomainError.StorageFailure("danmaku binding read failed ($detail)"))
                    reportDanmakuSettingsReadFailure(
                        logger = logger,
                        onFailure = onSettingsReadFailure,
                        operation = DanmakuBindingReadOperation,
                        error = error,
                    )
                }
                return
            }
            if (!isCurrent(token)) return
            if (bound != null) {
                val sepIdx = bound.indexOf('|')
                val boundProviderId = if (sepIdx > 0) bound.substring(0, sepIdx) else "dandanplay"
                val boundEpisodeId = if (sepIdx > 0) bound.substring(sepIdx + 1) else bound
                // 同 loadDanmaku：一个 trace 覆盖「取数 + 注入」，聚成一个「加载弹幕」操作节点。
                try {
                    withNewTrace {
                        when (val result = useCase.manualFetch(boundProviderId, boundEpisodeId)) {
                            is DomainResult.Success -> commitOutcome(
                                token = token,
                                outcome = result.value,
                                sourceName = result.value.sourceName,
                                animeTitle = result.value.animeTitle,
                                logMessage = "弹幕已按手动绑定加载: providerId=$boundProviderId, count=${result.value.danmaku.size}",
                            )
                            is DomainResult.Failure -> {
                                if (!isCurrent(token)) return@withNewTrace
                                logger?.log(
                                    LogLevel.Warning,
                                    TAG,
                                    "手动绑定弹幕加载失败，回退自动匹配: ${result.error.message}",
                                    context = danmakuUiLogContext(),
                                )
                                val query = buildSearchQuery(media) ?: return@withNewTrace
                                // 回退自动匹配留在**同一有效请求**（同一 token）：不另起无保护 job，其结果仍受同一门禁约束。
                                runAutoMatch(token, identity, query)
                            }
                        }
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Throwable) {
                    if (isCurrent(token)) {
                        val detail = formatSanitizedDanmakuThrowableDetail(error)
                        panelState.recordLoadFailure(
                            DomainError.ExternalFailure(
                                message = "danmaku bound fetch failed ($detail)",
                                code = DomainErrorCode.DanmakuProviderRequestFailure,
                            ),
                        )
                        logger?.log(
                            LogLevel.Warning,
                            TAG,
                            "手动绑定弹幕加载异常: providerId=$boundProviderId, episodeId=${redactDanmakuEpisodeIdForLog(boundEpisodeId)} ($detail)",
                            cause = null,
                            context = danmakuUiLogContext(),
                        )
                    }
                }
                return
            }
        }
        val query = buildSearchQuery(media)
        if (query == null) {
            panelState.recordLoadFailure(DomainError.Validation("no danmaku search query for this media"))
            logger?.log(
                LogLevel.Warning,
                TAG,
                "无法构造弹幕搜索 query（media.title 与 episodeContext.current.title 均为空），跳过弹幕加载。",
                context = danmakuUiLogContext(),
            )
            return
        }
        runAutoMatch(token, identity, query)
    }

    private suspend fun runAutoMatch(token: Long, identity: DanmakuMediaIdentity, query: DanmakuSearchQuery) {
        try {
            withNewTrace {
                when (val result = useCase.resolve(query)) {
                    is DomainResult.Success -> commitOutcome(
                        token = token,
                        outcome = result.value,
                        sourceName = result.value.sourceName,
                        animeTitle = result.value.animeTitle,
                        logMessage = "弹幕已注入渲染层: count=${result.value.danmaku.size}, source=${result.value.sourceName}, anime=${result.value.animeTitle}",
                    )
                    is DomainResult.Failure -> {
                        if (!isCurrent(token)) return@withNewTrace
                        panelState.recordLoadFailure(result.error)
                        logger?.log(
                            LogLevel.Warning,
                            TAG,
                            "弹幕加载失败: ${result.error.message}",
                            context = danmakuUiLogContext(),
                        )
                    }
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            if (isCurrent(token)) {
                val detail = formatSanitizedDanmakuThrowableDetail(error)
                panelState.recordLoadFailure(
                    DomainError.ExternalFailure(
                        message = "danmaku resolve failed ($detail)",
                        code = DomainErrorCode.DanmakuProviderRequestFailure,
                    ),
                )
                logger?.log(
                    LogLevel.Warning,
                    TAG,
                    "弹幕加载异常 ($detail)",
                    cause = null,
                    context = danmakuUiLogContext(),
                )
            }
        }
    }

    /**
     * 提交一次成功装载（repopulate + 提示横幅 + 匹配信息 + 日志）。**唯一**提交点：令牌过期即整体丢弃，
     * 故迟到结果不会改动 Host、notice 或匹配信息。
     *
     * [sourceName]/[animeTitle] 由各路径显式给出（自动/绑定用 outcome 的命中信息；手动选集用所选条目 title、
     * 源名回退 providerId），保持与拆分前一致的面板展示口径。
     */
    private fun commitOutcome(
        token: Long,
        outcome: DanmakuResolveOutcome,
        sourceName: String?,
        animeTitle: String?,
        logMessage: String,
    ) {
        if (!isCurrent(token)) return
        // 记录「本次有效请求已产出结果」：其后 OnPlaybackLoading 据此判断是否还有未来结果能重装（见 [onPlaybackLoading]）。
        committedToken = token
        host.repopulate(outcome.danmaku, host.currentPositionMs, enterFromRightEdge = true)
        if (outcome.danmaku.isNotEmpty()) {
            host.showNotice(danmakuLoadedNoticeText(outcome.danmaku.size))
        }
        panelState.updateMatchInfo(sourceName, animeTitle, outcome.danmaku.size)
        // 记录「该身份已成功装载」：其后同类触发（关→开、无关配置变更后重进）保留数据、不重拉。
        loadedIdentity = scopeIdentity
        logger?.log(LogLevel.Info, TAG, logMessage, context = danmakuUiLogContext())
    }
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

/**
 * 「已装载 N 条弹幕」提示横幅文案，通过 `:shared:ui:strings` 显式语言表解析。
 */
private fun danmakuLoadedNoticeText(count: Int): String =
    resolveAppString(
        AppLanguageSettings.lockedDisplayLanguage,
        AppStrings.player_danmaku_loaded_notice,
        count,
    )
