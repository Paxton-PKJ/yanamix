package me.paxton.yanamix.feature.details

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.aggregation.ServerPartitionUpdate
import me.paxton.yanamix.data.aggregation.EvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.FindSameMediaAcrossServersUseCase
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.playback.CachedPlaybackTracksSource
import me.paxton.yanamix.data.sync.FailedOperationsStore
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.aggregation.replacePartition
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.data.retry.PartitionRetryTracker
import me.paxton.yanamix.data.retry.retryContentLoad
import me.paxton.yanamix.domain.retry.RetrySpec
import me.paxton.yanamix.domain.retry.hasRetryableContentFailure
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource

class DetailsStateHolder(
    private val mediaRepo: MediaRepository,
    private val playbackUseCase: PlaybackUseCase,
    private val resolvePlaybackTargetUseCase: ResolvePlaybackTargetUseCase,
    private val trackSelectionRepository: TrackSelectionRepository,
    private val mediaUserDataUseCase: MediaUserDataUseCase,
    private val dataChangeBus: DataChangeBus,
    private val ref: MediaRef,
    private val requestedPlaybackTargetRef: MediaRef? = null,
    private val scope: CoroutineScope,
    /**
     * 条目级摘要的响应式本地读（ADR-0053）。完整详情已由 [MediaRepository.observeDetails] 同时承载
     * 缓存与回源；本接口只提供详情缓存未命中时的摘要降级层。
     * null = 本环境没有本地条目缓存（fake 仓库 / 未注入的测试），首屏照旧从 Loading 开始——
     * 这是真实情况，不是降级兜底。
     */
    private val cachedMediaSummarySource: CachedMediaSummarySource? = null,
    /**
     * 播放信息文件固有部分的本地缓存读（ADR-0057）。非空且命中时，选轨胶囊与媒体信息栏在首帧就有内容，
     * 比真协商（`resolvePlayback`，一次网络往返）早整整一拍。
     *
     * null = 本环境没有该缓存（fake / 未注入的测试），行为与本轮改动前完全一致：胶囊照旧先转圈。
     */
    private val cachedPlaybackTracksSource: CachedPlaybackTracksSource? = null,
    // 聚合模式相关（ADR-0042 surface 4）。初值由 aggregationEnabled 提供；真实 app 额外传入
    // aggregationEnabledState，使存活在 Settings 标签栈下方的详情条目也能实时响应总开关。
    private val aggregationEnabled: Boolean = false,
    private val findSameMediaAcrossServersUseCase: FindSameMediaAcrossServersUseCase? = null,
    private val evaluateCrossServerEpisodeCopiesUseCase: EvaluateCrossServerEpisodeCopiesUseCase? = null,
    private val serverRepository: ServerRepository? = null,
    private val recommendationPreferences: StateFlow<CrossServerRecommendationPreferences>? = null,
    private val aggregationEnabledState: StateFlow<Boolean>? = null,
    private val pendingOperationStore: FailedOperationsStore? = null,
) {
    private val _state = MutableStateFlow<DetailsUiState>(DetailsUiState.Loading)
    val state: StateFlow<DetailsUiState> = _state.asStateFlow()

    // 本次访问内是否被外部数据变更标记为“需重读”（ADR-0041）。
    // 详情页对收藏 / 已看做乐观本地更新且自身在栈顶时不重读，故当次自身写操作产生的事件只置脏、不重读，
    // 保住乐观状态；被其它页面覆盖后返回，才在 onVisible() 携脏重读，从服务器取真实数据。
    private var dirty: Boolean = false

    // Cancels an in-flight track preview when the season changes again before it completes.
    private var resolveTracksJob: Job? = null

    // 单集质量评估与播放预览互相独立。按 (crossServerMatchesGeneration, sourceEpisodeRef) 纪元
    // 为每台命中的服务器独立追踪评估任务，并在应用结果前再次核对纪元与目标 ref。
    private var crossServerEpisodeEvaluationJob: Job? = null
    private var crossServerEvaluationEpoch: CrossServerEvaluationEpoch? = null
    private val crossServerServerEvaluationJobs = mutableMapOf<ServerId, Job>()
    private val crossServerEvaluatedCandidates = mutableMapOf<ServerId, EvaluatedServerCandidate>()
    private val crossServerCheckingKeys = mutableMapOf<ServerId, ServerEvaluationKey>()
    private var crossServerMatchesJob: Job? = null
    private var crossServerMatchesGeneration: Long = 0L

    /**
     * 本次页面访问内用户是否已显式要求过跨服查找（ADR-0055）。
     *
     * 存在的唯一理由是**手动刷新不该丢掉用户已经要过的结果**：`load()` 会整份重建 `Content`，
     * 若不记这一位，一次 `forceRefresh()` / 携脏重读就会把已经查出来的卡片区打回 [CrossServerMatchState.Idle]，
     * 逼用户再点一次。置位后 `load()` 会连同详情一起重新查找，与改动前的刷新语义一致。
     *
     * 聚合总开关关掉时清零：关掉再打开属于新的一轮，不应凭上一轮的点击自动扇出。
     */
    private var crossServerLookupRequested: Boolean = false
    private val crossServerPartitionRetries = PartitionRetryTracker<String>()

    private var aggregationActive = aggregationEnabledState?.value ?: aggregationEnabled

    private var currentRecommendationPreferences =
        recommendationPreferences?.value ?: CrossServerRecommendationPreferences()

    // The playback target whose track selection this page reads/writes (resume episode for a series,
    // the item itself otherwise). The reverse-sync subscription follows it as the season changes.
    private val activeTargetRef = MutableStateFlow<MediaRef?>(null)

    // request-ownership.md：四个主加载意图统一取消上一个 [loadJob]。P2b 后 repository/cache 都以 Flow
    // 持续发射；取消收集即撤销旧意图的全部提交机会，不再给每次发射并列维护第二套 generation 检查。
    // season watched 写后真值重读仍是独立 mutation 事务，继续由 [seasonWatchedJob] 自己持有。
    private var loadJob: Job? = null
    private var seasonWatchedJob: Job? = null
    private var favoriteMutationSequence: Long = 0L
    private val favoriteMutationVersions = mutableMapOf<MediaId?, Long>()
    private var watchedMutationSequence: Long = 0L
    private val watchedMutationVersions = mutableMapOf<MediaId, Long>()

    init {
        startLoad()
        scope.launch { observeExternalSelectionChanges() }
        scope.launch { observeRecommendationPreferences() }
        scope.launch { observeAggregationEnabled() }
        observeDataChanges()
        pendingOperationStore?.let { store ->
            scope.launch {
                refreshFailedOperations(store)
                store.stateChanges
                    .catch { cause ->
                        if (cause is CancellationException) throw cause
                        reportFailedOperationsError(
                            DomainError.StorageFailure(
                                message = "Failed to observe failed sync operations.",
                                cause = cause::class.simpleName ?: "Throwable",
                                code = DomainErrorCode.SyncQueueReadFailed,
                            ),
                        )
                    }
                    .collect { refreshFailedOperations(store) }
            }
        }
    }

    private suspend fun refreshFailedOperations(store: FailedOperationsStore) {
        if (_state.value !is DetailsUiState.Content) return
        val result = try {
            store.failedOperations()
        } catch (cause: CancellationException) {
            throw cause
        } catch (cause: Throwable) {
            DomainResult.Failure(
                DomainError.StorageFailure(
                    message = "Failed to read failed sync operations.",
                    cause = cause::class.simpleName ?: "Throwable",
                    code = DomainErrorCode.SyncQueueReadFailed,
                ),
            )
        }
        // 读队列会挂起；挂起期间选集、已看、选轨都可能已变。按挂起后的最新状态过滤并只替换本字段，
        // 不拿挂起前的快照整体写回。
        val current = _state.value as? DetailsUiState.Content ?: return
        when (result) {
            is DomainResult.Success -> {
                val mediaIds = buildSet {
                    add(ref.mediaId.value)
                    current.detail.seasons.forEach { add(it.id.value) }
                    current.detail.episodes.forEach { add(it.id.value) }
                }
                val failed = result.value.filter { it.serverId == ref.serverId.value && it.entityId in mediaIds }
                if (current.failedOperations != failed || current.failedOperationsError != null) {
                    _state.value = current.copy(
                        failedOperations = failed,
                        failedOperationsError = null,
                    )
                }
            }
            is DomainResult.Failure -> {
                reportFailedOperationsError(result.error)
            }
        }
    }

    fun retryFailed(operationId: Long) {
        val store = pendingOperationStore ?: return
        runFailedOperationAction { store.retryFailedOperation(operationId) }
    }

    fun discardFailed(operationId: Long) {
        val store = pendingOperationStore ?: return
        runFailedOperationAction { store.discardFailedOperation(operationId) }
    }

    private fun runFailedOperationAction(block: suspend () -> DomainResult<Unit>) {
        val current = _state.value as? DetailsUiState.Content
        if (current?.failedOperationsError != null) {
            _state.value = current.copy(failedOperationsError = null)
        }
        scope.launch {
            val result = try {
                block()
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Throwable) {
                DomainResult.Failure(
                    DomainError.StorageFailure(
                        message = "Failed to update failed sync operation.",
                        cause = cause::class.simpleName ?: "Throwable",
                        code = DomainErrorCode.SyncQueueActionFailed,
                    ),
                )
            }
            if (result is DomainResult.Failure) {
                reportFailedOperationsError(result.error)
            }
        }
    }

    private fun reportFailedOperationsError(error: DomainError) {
        val current = _state.value as? DetailsUiState.Content ?: return
        if (current.failedOperationsError != error) {
            _state.value = current.copy(failedOperationsError = error)
        }
    }

    /**
     * @param renegotiateTracks 本次加载是否**显式要求**重新协商选轨（ADR-0058 §3）。只有手动刷新为 true：
     *   「刷新」这个手势承诺重读一遍，若胶囊停在 `Unavailable` 而刷新对它毫无作用，那个按钮就是骗人的。
     *   其余三个加载意图（init / retry / onVisible 携脏重读）为 false——它们不是冲着胶囊来的，
     *   选轨结果按 [projectContent] 的所有权规则原样继承。
     */
    private fun startLoad(
        preserveOnError: DetailsUiState.Content? = null,
        renegotiateTracks: Boolean = false,
    ) {
        loadJob?.cancel()
        loadJob = scope.launch { load(preserveOnError, renegotiateTracks) }
    }

    /**
     * 订阅数据变更总线（ADR-0041）。只关心与本详情自身 [ref] 或当前播放目标匹配的事件：
     * - [DataChangeEvent.FavoriteChanged]：收藏挂在条目自身，匹配 [ref]。
     * - [DataChangeEvent.WatchedChanged] / [DataChangeEvent.PlaybackProgressChanged]：已看 / 进度挂在播放目标
     *   （影片自身或当前选中集），匹配 [ref] 或当前播放目标 ref。
     *
     * 命中只置脏、不立即重读：详情页对收藏 / 已看做乐观本地更新，自身在栈顶时当次写操作不应触发重读覆盖
     * 乐观状态（否则闪烁）；被其它页面覆盖后返回，才由 Route 层调用 [onVisible] 携脏重读。
     */
    private fun observeDataChanges() {
        scope.launch {
            dataChangeBus.events.collect { event ->
                if (event.serverId != ref.serverId) return@collect
                val targetRef = (_state.value as? DetailsUiState.Content)?.playbackTargetRef
                val relevant = when (event) {
                    // 收藏挂在条目自身：命中本详情自身 [ref]，或命中本 Holder 已知的任一集 / 季 ref。
                    // 修复 P5j §.2 缺陷——原先只比 [ref]（剧集页自身），外部对某一集的收藏变更（event.ref 为集 ref）
                    // 匹配不上、不置脏，返回该详情页时 onVisible() 不重读，导致列表页改了集收藏而详情页不同步。
                    is DataChangeEvent.FavoriteChanged -> event.ref == ref ||
                        (_state.value as? DetailsUiState.Content)?.detail?.let { detail ->
                            detail.episodes.any { it.id == event.ref.mediaId } ||
                                detail.seasons.any { it.id == event.ref.mediaId }
                        } == true
                    is DataChangeEvent.WatchedChanged -> event.ref == ref || event.ref == targetRef ||
                        (_state.value as? DetailsUiState.Content)?.detail?.seasons?.any { it.id == event.ref.mediaId } == true
                    is DataChangeEvent.PlaybackProgressChanged -> event.ref == ref || event.ref == targetRef
                    is DataChangeEvent.LibraryCategoryPreferenceChanged -> false
                }
                if (relevant) dirty = true
            }
        }
    }

    /**
     * 可见性边界回调（ADR-0041）：详情 route 被其它页面覆盖后重新回到栈顶时由 Route 层调用。
     * 若被外部变更标脏则重新加载详情（服务器真实数据覆盖本地乐观态）；未标脏则不产生任何请求。
     */
    fun onVisible() {
        if (!dirty) return
        dirty = false
        val current = _state.value as? DetailsUiState.Content
        if (current?.seasonWatchedInFlightId != null) {
            dirty = true
            return
        }
        if (current?.isRefreshing == true) return
        if (current == null) {
            startLoad()
            return
        }

        // 播放器覆盖期间 holder 与 Content 一直存活；返回时只需后台重读进度/watched 的真实服务器状态。
        // 旧实现先写整页 Loading，导致长时间播放后返回详情时页面闪空，也让下层退出动画难以辨认。
        // 沿用 forceRefresh 的 preserveOnError 契约：保留现有详情、显式显示 refreshing，成功后原子替换。
        val refreshing = current.copy(isRefreshing = true)
        _state.value = refreshing
        startLoad(preserveOnError = refreshing)
    }

    // Reflects a selection made elsewhere (the player overlay writes the same repository) back into
    // the details page without a reload. Subscribes to the active playback target ref — the same key
    // the player reads/writes — and re-subscribes when it changes. Only applies once tracks are
    // resolved so the ids map to a track; skips no-op echoes of this page's own writes.
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun observeExternalSelectionChanges() {
        activeTargetRef
            .flatMapLatest { target ->
                if (target == null) flowOf(null) else trackSelectionRepository.observe(target)
            }
            .collect { stored ->
                val current = _state.value as? DetailsUiState.Content ?: return@collect
                // observe() intentionally maps storage failures to null. Once this target has a
                // successful persisted read, do not let that failure-shaped null erase user intent.
                if (stored == null && current.persistedTrackSelection != null) return@collect
                val merged = if (stored != null && current.tracks != null) {
                    current.selectedTracks.copy(
                        videoTrackId = stored.videoTrackId,
                        audioTrackId = stored.audioTrackId,
                        subtitleTrackId = stored.subtitleTrackId,
                        preferredSourceId = stored.preferredSourceId,
                    )
                } else {
                    current.selectedTracks
                }
                if (stored != current.persistedTrackSelection || merged != current.selectedTracks) {
                    _state.value = current.copy(
                        selectedTracks = merged,
                        persistedTrackSelection = stored,
                    )
                    if (stored != current.persistedTrackSelection) {
                        resolveCrossServerEpisodeForCurrentTarget()
                    }
                }
            }
    }

    private suspend fun observeRecommendationPreferences() {
        recommendationPreferences?.collect { preferences ->
            currentRecommendationPreferences = preferences
            val useCase = evaluateCrossServerEpisodeCopiesUseCase ?: return@collect
            val current = _state.value as? DetailsUiState.Content ?: return@collect
            val ready = current.crossServer as? CrossServerMatchState.Ready ?: return@collect
            val nextEvaluation = when (val existing = ready.episodeEvaluation) {
                is CrossServerEpisodeEvaluationState.Ready -> CrossServerEpisodeEvaluationState.Ready(
                    useCase.rerank(existing.evaluation, preferences),
                )
                is CrossServerEpisodeEvaluationState.Checking -> {
                    val evaluation = existing.evaluation ?: return@collect
                    existing.copy(evaluation = useCase.rerank(evaluation, preferences))
                }
                CrossServerEpisodeEvaluationState.NotApplicable,
                is CrossServerEpisodeEvaluationState.Failed,
                -> return@collect
            }
            _state.value = current.copy(
                crossServer = ready.copy(episodeEvaluation = nextEvaluation),
            )
        }
    }

    private suspend fun observeAggregationEnabled() {
        aggregationEnabledState?.collect { enabled ->
            if (enabled == aggregationActive) return@collect
            aggregationActive = enabled
            val current = _state.value as? DetailsUiState.Content ?: return@collect
            if (!enabled) {
                crossServerMatchesJob?.cancel()
                cancelCrossServerEpisodeEvaluations()
                crossServerPartitionRetries.cancelAll()
                crossServerMatchesGeneration++
                _state.value = current.copy(crossServer = CrossServerMatchState.Hidden)
            } else {
                // 总开关重新打开：回到 Idle 等用户点按钮（ADR-0055），除非本次访问已经要过一次查找——
                // 那种情况下直接续上，不让用户为同一份结果点第二次。
                _state.value = current.copy(crossServer = initialCrossServerState())
                if (crossServerLookupRequested) resolveCrossServerMatches()
            }
        }
    }

    fun retry() {
        startLoad()
    }

    /**
     * 提交一份新 `Content` 时卡片区的初始状态（ADR-0055）。
     *
     * 聚合关 ⇒ [CrossServerMatchState.Hidden]（整栏不渲染，唯一隐藏入口，不变）。
     * 聚合开但用户本次访问还没要过 ⇒ [CrossServerMatchState.Idle]，渲染查找按钮、**不发任何请求**。
     * 已经要过（[crossServerLookupRequested]）⇒ [CrossServerMatchState.Loading]，由调用方紧接着发起查找，
     * 使手动刷新不丢结果。
     */
    private fun initialCrossServerState(): CrossServerMatchState = when {
        !aggregationActive -> CrossServerMatchState.Hidden
        crossServerLookupRequested -> CrossServerMatchState.Loading
        else -> CrossServerMatchState.Idle
    }

    /**
     * 用户点击「在其他服务器上查找」（ADR-0055）。这是卡片区扇出的**唯一**自动触发替代入口：
     * 一次点击要 `externalIds` + 每台参与聚合服务器各一次搜索，改为显式触发后进详情页不再为它等待。
     *
     * 幂等：已在查找中（[CrossServerMatchState.Loading]）或已有结果（[CrossServerMatchState.Ready]）时
     * 直接返回，避免连点重复扇出。[CrossServerMatchState.Error] 允许再点一次即重试。
     */
    fun findSameMediaAcrossServers() {
        val current = _state.value as? DetailsUiState.Content ?: return
        if (!aggregationActive) return
        when (current.crossServer) {
            CrossServerMatchState.Idle, is CrossServerMatchState.Error -> Unit
            CrossServerMatchState.Hidden, CrossServerMatchState.Loading, is CrossServerMatchState.Ready -> return
        }
        crossServerLookupRequested = true
        _state.value = current.copy(crossServer = CrossServerMatchState.Loading)
        resolveCrossServerMatches()
    }

    fun retryCrossServerPartition(server: me.paxton.yanamix.domain.server.ServerProfile) {
        val current = _state.value as? DetailsUiState.Content ?: return
        val ready = current.crossServer as? CrossServerMatchState.Ready ?: return
        val partition = ready.partitioned.partitions.firstOrNull { it.server.id == server.id } ?: return
        val generation = crossServerMatchesGeneration
        val key = server.id.value
        val retryToken = crossServerPartitionRetries.begin(key)
        replaceCrossServerPartitionIfCurrent(
            generation = generation,
            detail = current.detail,
            partition = partition.copy(status = PartitionStatus.Loading),
        )
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val useCase = findSameMediaAcrossServersUseCase ?: return@launch
            val result = retryContentLoad(
                initialFailureCount = 0,
                isRetryableFailure = { it.hasRetryableContentFailure() },
            ) {
                useCase.findSameMediaPartition(current.detail, server)
            }
            if (crossServerPartitionRetries.isCurrent(key, retryToken)) {
                replaceCrossServerPartitionIfCurrent(generation, current.detail, result)
            }
            crossServerPartitionRetries.finish(key, retryToken)
        }
        crossServerPartitionRetries.attach(key, job)
        job.start()
    }

    /**
     * 手动刷新（ADR-0043）。详情为实时端点，无条件重读服务器真实数据。
     * Content 态下先置 [DetailsUiState.Content.isRefreshing]，重读期间保留当前内容不闪 Loading；
     * 失败保留旧内容仅清 isRefreshing（沿用 ADR-0041 §4.5，不覆盖 Error、不伪造成功）。
     * 非 Content 态（Loading/Error）退化为整页 [load]。
     *
     * 选轨也一并重新协商（`renegotiateTracks = true`，ADR-0058 §3）：这是四个加载意图里唯一显式要求
     * 「重读一遍」的手势。不接这一位的话，胶囊停在 `Unavailable` 时刷新按钮对它毫无作用——而那一栏
     * 恰恰是用户最想靠刷新救回来的东西。重协商期间**不清空**当前真值：`preserveOnError` 与
     * [projectContent] 的继承规则共同保证胶囊保持可见可点，拿到新结果后由 [applyResolvedTracks] 原子替换。
     */
    fun forceRefresh() {
        val current = _state.value
        if (current is DetailsUiState.Content) {
            if (current.isRefreshing || current.seasonWatchedInFlightId != null) return
            _state.value = current.copy(isRefreshing = true)
            startLoad(preserveOnError = current, renegotiateTracks = true)
        } else {
            startLoad(renegotiateTracks = true)
        }
    }

    fun selectSeason(seasonNumber: Int?) {
        val current = _state.value as? DetailsUiState.Content ?: return
        if (current.selectedSeasonNumber == seasonNumber && current.selectedEpisodeRef == null) return
        val episodes = current.detail.episodesForSeason(seasonNumber)
        val targetEpisode = episodes.previewTargetEpisode()
        val targetRef = targetEpisode?.let { MediaRef(ref.serverId, it.id) }
        cancelCrossServerEpisodeEvaluations()
        val resetCrossServer = (current.crossServer as? CrossServerMatchState.Ready)
            ?.copy(episodeEvaluation = CrossServerEpisodeEvaluationState.NotApplicable)
            ?: current.crossServer
        _state.value = current.copy(
            selectedSeasonNumber = seasonNumber,
            seasonEpisodes = episodes,
            overview = current.detail.overviewForSeason(seasonNumber),
            playbackTargetRef = targetRef,
            selectedEpisodeRef = null,
            playbackButton = current.detail.playbackButtonState(targetRef),
            tracks = null,
            sources = emptyList(),
            selectedTracks = UserTrackSelection(),
            persistedTrackSelection = null,
            trackPreviewState = if (targetRef == null) TrackPreviewState.Idle else TrackPreviewState.Loading,
            tracksError = null,
            crossServer = resetCrossServer,
        )
        resolveTracksFor(targetRef)
        resolveCrossServerEpisodeForCurrentTarget()
    }

    fun selectEpisode(episodeRef: MediaRef) {
        val current = _state.value as? DetailsUiState.Content ?: return
        val episode = current.detail.episodes.firstOrNull { it.id == episodeRef.mediaId } ?: return
        val episodes = current.detail.episodesForSeason(episode.seasonNumber)
        cancelCrossServerEpisodeEvaluations()
        val resetCrossServer = (current.crossServer as? CrossServerMatchState.Ready)
            ?.copy(episodeEvaluation = CrossServerEpisodeEvaluationState.NotApplicable)
            ?: current.crossServer
        _state.value = current.copy(
            selectedSeasonNumber = episode.seasonNumber,
            seasonEpisodes = episodes,
            overview = current.detail.overviewForEpisode(episodeRef),
            playbackTargetRef = episodeRef,
            selectedEpisodeRef = episodeRef,
            playbackButton = current.detail.playbackButtonState(episodeRef),
            tracks = null,
            sources = emptyList(),
            selectedTracks = UserTrackSelection(),
            persistedTrackSelection = null,
            trackPreviewState = TrackPreviewState.Loading,
            tracksError = null,
            crossServer = resetCrossServer,
        )
        resolveTracksFor(episodeRef)
        resolveCrossServerEpisodeForCurrentTarget()
    }

    fun toggleFavorite() {
        val current = _state.value as? DetailsUiState.Content ?: return
        val newFavorite = !current.detail.isFavorite
        scope.launch {
            when (val result = mediaRepo.setFavorite(ref, newFavorite)) {
                is DomainResult.Success -> {
                    val latest = _state.value as? DetailsUiState.Content ?: return@launch
                    favoriteMutationVersions[null] = ++favoriteMutationSequence
                    _state.value = latest.copy(detail = latest.detail.copy(isFavorite = newFavorite))
                }
                is DomainResult.Failure -> {
                    val latest = _state.value as? DetailsUiState.Content ?: return@launch
                    _state.value = latest.copy(favoriteError = result.error.message)
                }
            }
        }
    }

    fun clearFavoriteError() {
        val current = _state.value
        if (current is DetailsUiState.Content && current.favoriteError != null) {
            _state.value = current.copy(favoriteError = null)
        }
    }

    /**
     * 标记/取消标记**详情主体**为已看（ADR-0047 §6）。作用对象是主体自身 [MediaDetail.ref]：
     * 剧集页是整部剧、电影页是电影本身，与当前播放目标（选中集）无关——
     * 选择集 / 季不得改变主按钮状态，主按钮也不得改选集。
     *
     * 只发送一个根主体 SetWatched / SetUnwatched，**不枚举后代、不做本地级联**：
     * 根主体写成功不等于后代已在服务器更新，服务器如何处理后代需另行观察。
     */
    fun toggleWatched() {
        val current = _state.value as? DetailsUiState.Content ?: return
        val detailRef = current.detail.ref
        val currentlyWatched = current.detailWatched
        scope.launch {
            val result = if (currentlyWatched) {
                mediaUserDataUseCase.markUnwatched(detailRef)
            } else {
                mediaUserDataUseCase.markWatched(detailRef)
            }
            when (result) {
                is DomainResult.Success -> {
                    val latest = _state.value as? DetailsUiState.Content ?: return@launch
                    watchedMutationVersions[detailRef.mediaId] = ++watchedMutationSequence
                    _state.value = latest.withDetailWatched(!currentlyWatched)
                }
                is DomainResult.Failure -> {
                    val latest = _state.value as? DetailsUiState.Content ?: return@launch
                    _state.value = latest.copy(watchedError = result.error.message)
                }
            }
        }
    }

    fun clearWatchedError() {
        val current = _state.value
        if (current is DetailsUiState.Content &&
            (current.watchedError != null || current.seasonWatchedRefreshError != null)
        ) {
            _state.value = current.copy(watchedError = null, seasonWatchedRefreshError = null)
        }
    }

    fun toggleSeasonFavorite(seasonId: MediaId) {
        val current = _state.value as? DetailsUiState.Content ?: return
        val season = current.detail.seasons.firstOrNull { it.id == seasonId } ?: return
        val newFavorite = !season.isFavorite
        val seasonRef = MediaRef(ref.serverId, seasonId)
        scope.launch {
            when (val result = mediaRepo.setFavorite(seasonRef, newFavorite)) {
                is DomainResult.Success -> {
                    val latest = _state.value as? DetailsUiState.Content ?: return@launch
                    favoriteMutationVersions[seasonId] = ++favoriteMutationSequence
                    _state.value = latest.updateSeason(seasonId) { it.copy(isFavorite = newFavorite) }
                }
                is DomainResult.Failure -> {
                    val latest = _state.value as? DetailsUiState.Content ?: return@launch
                    _state.value = latest.copy(favoriteError = result.error.message)
                }
            }
        }
    }

    fun toggleSeasonWatched(seasonId: MediaId) {
        val current = _state.value as? DetailsUiState.Content ?: return
        if (current.isRefreshing || seasonWatchedJob?.isActive == true || current.seasonWatchedInFlightId != null) return
        val season = current.detail.seasons.firstOrNull { it.id == seasonId } ?: return
        val currentlyWatched = current.seasonWatched(season)
        val seasonRef = MediaRef(ref.serverId, seasonId)
        _state.value = current.copy(
            watchedError = null,
            seasonWatchedRefreshError = null,
            seasonWatchedInFlightId = seasonId,
        )
        seasonWatchedJob = scope.launch {
            val writeResult = if (currentlyWatched) {
                mediaUserDataUseCase.markUnwatched(seasonRef)
            } else {
                mediaUserDataUseCase.markWatched(seasonRef)
            }
            if (writeResult is DomainResult.Failure) {
                val latest = _state.value as? DetailsUiState.Content ?: return@launch
                _state.value = latest.copy(
                    watchedError = writeResult.error.message,
                    seasonWatchedInFlightId = null,
                )
                return@launch
            }

            val latest = _state.value as? DetailsUiState.Content ?: return@launch
            watchedMutationVersions[seasonId] = ++watchedMutationSequence
            _state.value = latest.copy(
                watchedError = null,
                seasonWatchedRefreshError = null,
                seasonWatchedInFlightId = null,
                seasonWatchedOverrides = latest.seasonWatchedOverrides + (seasonId to !currentlyWatched),
            )
        }
    }

    /**
     * 切换某一集的收藏态（集卡片左上角按钮）。作用对象是该集自身 [episodeRef]，与详情主对象收藏
     * （[toggleFavorite] 作用于 [ref]）相互独立。乐观本地更新该集 [EpisodeSummary.isFavorite]，
     * 写回失败暴露到 [DetailsUiState.Content.favoriteError]，不伪造成功。
     */
    fun toggleEpisodeFavorite(episodeRef: MediaRef) {
        val current = _state.value as? DetailsUiState.Content ?: return
        val episode = current.detail.episodes.firstOrNull { it.id == episodeRef.mediaId } ?: return
        val newFavorite = !episode.isFavorite
        scope.launch {
            when (val result = mediaRepo.setFavorite(episodeRef, newFavorite)) {
                is DomainResult.Success -> {
                    val latest = _state.value as? DetailsUiState.Content ?: return@launch
                    favoriteMutationVersions[episodeRef.mediaId] = ++favoriteMutationSequence
                    _state.value = latest.updateEpisode(episodeRef.mediaId) { it.copy(isFavorite = newFavorite) }
                }
                is DomainResult.Failure -> {
                    val latest = _state.value as? DetailsUiState.Content ?: return@launch
                    _state.value = latest.copy(favoriteError = result.error.message)
                }
            }
        }
    }

    /** 集卡片当前已看态：优先取乐观覆盖 [DetailsUiState.Content.episodeWatchedOverrides]，否则以该集 watchedState 为准。 */
    fun isEpisodeWatched(episode: EpisodeSummary): Boolean {
        val current = _state.value as? DetailsUiState.Content ?: return false
        return current.episodeWatched(episode)
    }

    /**
     * 切换某一集的已看态（集卡片右上角按钮）。作用对象是该集自身 [episodeRef]，与详情主体已看
     * （[toggleWatched] 作用于 [MediaDetail.ref]）相互独立：本方法不改主体状态，主按钮也不改集。
     * 乐观本地更新该集 [EpisodeSummary.watchedState] 的 [WatchStatus]，
     * 写回失败暴露到 [DetailsUiState.Content.watchedError]，不伪造成功。
     */
    fun toggleEpisodeWatched(episodeRef: MediaRef) {
        val current = _state.value as? DetailsUiState.Content ?: return
        val episode = current.detail.episodes.firstOrNull { it.id == episodeRef.mediaId } ?: return
        val currentlyWatched = current.episodeWatched(episode)
        scope.launch {
            val result = if (currentlyWatched) {
                mediaUserDataUseCase.markUnwatched(episodeRef)
            } else {
                mediaUserDataUseCase.markWatched(episodeRef)
            }
            when (result) {
                is DomainResult.Success ->
                    // 乐观覆盖该集已看态；不伪造 WatchedState（缺 userId），与 localDetailWatchedOverride 同思路，
                    // 下次重新加载由服务器真实数据驱动。
                    (_state.value as? DetailsUiState.Content)?.let { latest ->
                        watchedMutationVersions[episodeRef.mediaId] = ++watchedMutationSequence
                        _state.value = latest.copy(
                            episodeWatchedOverrides = latest.episodeWatchedOverrides +
                                (episodeRef.mediaId to !currentlyWatched),
                        )
                    }
                is DomainResult.Failure -> {
                    val latest = _state.value as? DetailsUiState.Content ?: return@launch
                    _state.value = latest.copy(watchedError = result.error.message)
                }
            }
        }
    }

    fun selectAudioTrack(trackId: String?) = updateSelection { it.copy(audioTrackId = trackId) }

    fun selectSubtitleTrack(trackId: String?) = updateSelection { it.copy(subtitleTrackId = trackId) }

    fun selectVideoTrack(trackId: String?) = updateSelection { it.copy(videoTrackId = trackId) }

    fun selectSource(sourceId: String?) = updateSelection { it.copy(preferredSourceId = sourceId) }

    private fun updateSelection(transform: (UserTrackSelection) -> UserTrackSelection) {
        val current = _state.value as? DetailsUiState.Content ?: return
        val updated = transform(current.selectedTracks)
        _state.value = current.copy(selectedTracks = updated)
        // Persist against the actual playback target (resume episode for a series, the item itself for
        // a movie/episode). prepare() reads the selection by the same target ref; writing it to the
        // details `ref` would store a series-level key the player never reads back.
        val persistRef = current.playbackTargetRef ?: ref
        scope.launch { trackSelectionRepository.set(persistRef, updated) }
    }

    /** 主详情 Resource 与摘要 Resource 持续合流；完整详情始终压过摘要，与两者到达顺序无关。 */
    private suspend fun load(
        preserveOnError: DetailsUiState.Content? = null,
        renegotiateTracks: Boolean = false,
    ) {
        var activePreserveOnError = preserveOnError
        var renegotiateOnNextTerminalDetail = renegotiateTracks
        if (preserveOnError == null) {
            cancelCrossServerEpisodeEvaluations()
            _state.value = DetailsUiState.Loading
        }
        val missingSummary = Resource<me.paxton.yanamix.domain.media.MediaItem>(
            value = null,
            origin = Resource.Origin.None,
            lastLoadedAt = null,
            isRevalidating = true,
            lastFailure = null,
        )
        val summaries = cachedMediaSummarySource
            ?.observeCachedSummary(ref)
            ?.onStart { emit(missingSummary) }
            ?: flowOf(missingSummary)

        mediaRepo.observeDetails(ref)
            .combine(summaries) { detailResource, summaryResource -> detailResource to summaryResource }
            .collect { (detailResource, summaryResource) ->
                applyDetailResources(
                    detailResource = detailResource,
                    summaryResource = summaryResource,
                    preserveOnError = activePreserveOnError,
                    renegotiateTracks = renegotiateOnNextTerminalDetail,
                )
                if (!detailResource.isRevalidating &&
                    (detailResource.origin == Resource.Origin.Server || detailResource.lastFailure != null)
                ) {
                    activePreserveOnError = null
                    renegotiateOnNextTerminalDetail = false
                }
            }
    }

    private suspend fun applyDetailResources(
        detailResource: Resource<MediaDetail>,
        summaryResource: Resource<me.paxton.yanamix.domain.media.MediaItem>,
        preserveOnError: DetailsUiState.Content?,
        renegotiateTracks: Boolean,
    ) {
        var previous = _state.value as? DetailsUiState.Content
        if (preserveOnError != null && detailResource.origin != Resource.Origin.Server) {
            when {
                detailResource.isRevalidating -> {
                    _state.value = preserveOnError.copy(isRefreshing = true)
                    return
                }
                detailResource.lastFailure != null -> {
                    _state.value = preserveOnError.copy(isRefreshing = false)
                    return
                }
            }
        }

        val fullDetail = detailResource.value
        if (fullDetail != null) {
            val detail = fullDetail.withResolvedLibraryId()
            // 补解析 libraryId 会挂起；挂起期间用户可能已切季、选集或改已看。投影要继承的是挂起后的最新状态。
            previous = _state.value as? DetailsUiState.Content
            val content = projectContent(
                detail = detail,
                hasFullDetailFields = true,
                inheritTracksFrom = previous ?: preserveOnError,
                preserveSelectionFrom = previous.takeUnless { detailResource.origin == Resource.Origin.Server },
                preserveCrossServerFrom = if (preserveOnError == null) previous else null,
                preserveDetailWatchedFrom = previous ?: preserveOnError,
            ).copy(
                isRefreshing = preserveOnError != null && detailResource.isRevalidating,
            )
            _state.value = content
            if (content.crossServer !is CrossServerMatchState.Ready) {
                cancelCrossServerEpisodeEvaluations()
            }
            pendingOperationStore?.let { refreshFailedOperations(it) }
            if (renegotiateTracks || shouldResolveTracks(content)) resolveTracksFor(content.playbackTargetRef)
            if (crossServerLookupRequested &&
                aggregationActive &&
                content.crossServer == CrossServerMatchState.Loading &&
                crossServerMatchesJob?.isActive != true
            ) {
                resolveCrossServerMatches()
            }
            return
        }

        val summary = summaryResource.value
        if (summary != null) {
            if (previous?.hasFullDetailFields == true) return
            if (preserveOnError != null) {
                _state.value = preserveOnError.copy(isRefreshing = detailResource.isRevalidating)
                return
            }
            val detail = summary.toSummaryDetail()
            _state.value = DetailsUiState.Content(
                detail = detail,
                overview = detail.overview,
                playbackTargetRef = detail.ref.takeIf {
                    detail.type == MediaType.Movie || detail.type == MediaType.Episode
                },
                playbackButton = detail.summaryPlaybackButtonState(),
                trackPreviewState = TrackPreviewState.Loading,
                crossServer = initialCrossServerState(),
                // 摘要分支是 `projectContent` 之外的另一条提交入口，主体已看覆盖同样按 ADR-0047 §7
                // 交接：同一 detail.ref 下携带，直到这份摘要资源自己确认该值才释放。
                localDetailWatchedOverride = previous
                    ?.takeIf { it.detail.ref == detail.ref }
                    ?.localDetailWatchedOverride
                    ?.takeIf { !detail.confirmsDetailWatched(it) },
                hasFullDetailFields = false,
            )
            pendingOperationStore?.let { refreshFailedOperations(it) }
            return
        }

        val failure = detailResource.lastFailure
        if (failure != null) {
            val fallback = preserveOnError ?: previous
            _state.value = fallback?.copy(isRefreshing = false) ?: DetailsUiState.Error(failure.message)
        } else if (preserveOnError == null && previous == null) {
            _state.value = DetailsUiState.Loading
        }
    }

    /**
     * 把任意完整 [MediaDetail] Resource 投影成 `Content`，保证缓存与服务器来源逐字段同构。
     *
     * @param inheritTracksFrom 非 null 时，从这份 `Content` 继承**选轨轴**的七个字段（ADR-0058）。
     *   选轨轴（[resolveTracksFor] / [commitCachedTracks] / [applyResolvedTracks]）是与加载轴并行的
     *   独立生命周期，那七个字段归它所有。加载轴每次提交都从默认值重建，等于把选轨已经算出来的结果
     *   抹平一次——即使详情内容逐字节相同，胶囊也会从真值退回三段占位。
     *
     *   继承的前提是**播放目标没变**：`playbackTargetRef` 一致才谈得上「同一次协商的结果仍然有效」。
     *   目标变了（切季切集、缓存陈旧导致续播集不同、变成 null）则照旧清空并由调用方重新解析——
     *   继承一份属于别的集的轨道，比多转一圈严重得多。
     *
     * @param preserveDetailWatchedFrom 非 null 时，把这份 `Content` 的主体已看乐观覆盖
     *   （[DetailsUiState.Content.localDetailWatchedOverride]）在 **`detail.ref` 相同**的前提下交接给新投影：
     *   它表示「已写成功、尚未被详情资源确认」，旧资源回放不得把它打回（ADR-0047 §7）。
     *   仅当新 [MediaDetail.watchedState] 非 null 且其布尔语义与该覆盖一致（资源自己确认了这个值）才释放。
     *   这里**不看播放目标**：主体已看挂在详情主体上，切集 / 切季改变播放目标不影响它的归属。
     *   除这一字段外，其余字段一律按新资源投影，不整体冻结旧 `Content`。
     */
    private fun projectContent(
        detail: MediaDetail,
        hasFullDetailFields: Boolean,
        inheritTracksFrom: DetailsUiState.Content? = null,
        preserveSelectionFrom: DetailsUiState.Content? = null,
        preserveCrossServerFrom: DetailsUiState.Content? = null,
        preserveDetailWatchedFrom: DetailsUiState.Content? = null,
    ): DetailsUiState.Content {
        val initialTarget = resolveInitialTarget(detail)
        val preservedSeasonId = preserveSelectionFrom?.let { previous ->
            previous.detail.seasons.firstOrNull { it.seasonNumber == previous.selectedSeasonNumber }?.id
        }
        val preservedSeasonNumber = preservedSeasonId?.let { id ->
            detail.seasons.firstOrNull { it.id == id }?.seasonNumber
        }
        val preservedSelectedEpisodeRef = preserveSelectionFrom?.selectedEpisodeRef?.takeIf { selected ->
            detail.episodes.any { it.id == selected.mediaId }
        }
        val preservedTargetRef = preserveSelectionFrom?.playbackTargetRef?.takeIf { target ->
            target == detail.ref || detail.episodes.any { it.id == target.mediaId }
        }
        val selectedEpisodeRef = preservedSelectedEpisodeRef ?: initialTarget.selectedEpisodeRef
        val targetCandidate = preservedTargetRef ?: initialTarget.playbackTargetRef.takeIf {
            preservedSeasonNumber == null && preservedSelectedEpisodeRef == null
        }
        val selectedSeason = selectedEpisodeRef?.let { detail.seasonNumberOf(it) }
            ?: targetCandidate?.let { detail.seasonNumberOf(it) }
            ?: preservedSeasonNumber
            ?: initialTarget.playbackTargetRef?.let { detail.seasonNumberOf(it) }
            ?: detail.defaultSeasonNumber()
        val episodes = detail.episodesForSeason(selectedSeason)
        val targetRef = targetCandidate
            ?: episodes.firstPlayableEpisode()?.let { MediaRef(ref.serverId, it.id) }
        val overview = selectedEpisodeRef?.let { detail.overviewForEpisode(it) }
            ?: detail.overviewForSeason(selectedSeason)
        // 只有目标一致才继承。null 目标不参与：那种情况下选轨轴本就无事可做（Idle）。
        val inherited = inheritTracksFrom?.takeIf { targetRef != null && it.playbackTargetRef == targetRef }
        val seasonWatchedOverrides = (inheritTracksFrom?.seasonWatchedOverrides
            ?: preserveSelectionFrom?.seasonWatchedOverrides.orEmpty())
            .filterKeys { seasonId -> detail.seasons.any { it.id == seasonId } }
            .filter { (seasonId, localValue) ->
                val confirmedValue = detail.seasons.first { it.id == seasonId }
                    .watchedState?.status == WatchStatus.Watched
                confirmedValue != localValue
            }
        // 主体已看覆盖的交接：只在同一详情主体下携带，且仅当新资源尚未确认该值时保留；
        // 新资源确认后交由 `detail.watchedState` 接管，之后相反状态必须正常显示。
        val detailWatchedOverride = preserveDetailWatchedFrom
            ?.takeIf { it.detail.ref == detail.ref }
            ?.localDetailWatchedOverride
            ?.takeIf { !detail.confirmsDetailWatched(it) }
        return DetailsUiState.Content(
            detail = detail,
            selectedSeasonNumber = selectedSeason,
            seasonEpisodes = episodes,
            overview = overview,
            playbackTargetRef = targetRef,
            selectedEpisodeRef = selectedEpisodeRef,
            playbackButton = detail.playbackButtonState(targetRef),
            // ↓ 选轨轴的七个字段。inherited 为 null 时全部落回默认（= 本次要重新解析）。
            tracks = inherited?.tracks,
            sources = inherited?.sources ?: emptyList(),
            cachedSources = inherited?.cachedSources ?: emptyList(),
            selectedTracks = inherited?.selectedTracks ?: UserTrackSelection(),
            persistedTrackSelection = inherited?.persistedTrackSelection,
            tracksError = inherited?.tracksError,
            seasonWatchedOverrides = seasonWatchedOverrides,
            localDetailWatchedOverride = detailWatchedOverride,
            // 继承相位而不是一律置 Loading：已经 Ready 就保持 Ready（胶囊不倒退），
            // 已经 Unavailable 也保持 Unavailable（一次详情刷新不该把真实失败洗成「还在努力」）。
            trackPreviewState = inherited?.trackPreviewState
                ?: if (targetRef == null) TrackPreviewState.Idle else TrackPreviewState.Loading,
            // 卡片区不再随进页面自动扇出（ADR-0055）：聚合关 ⇒ Hidden；聚合开且本次访问还没点过查找
            // ⇒ Idle（渲染按钮、零请求）；已点过 ⇒ Loading 并由调用方重新发起，使手动刷新不丢已有结果。
            crossServer = preserveCrossServerFrom
                ?.takeIf { it.playbackTargetRef == targetRef }
                ?.crossServer
                ?: initialCrossServerState(),
            hasFullDetailFields = hasFullDetailFields,
        )
    }

    /**
     * 该不该为 [content] 的播放目标发起选轨。已经在为**同一个**目标解析（或已解析出结果）时答 false。
     *
     * 这道门只为详情缓存路径而存在（ADR-0056）：那条路径在首屏就用缓存里的集列表定下了播放目标并发起
     * 选轨，随后真详情到达时若无条件重启，[resolveTracksFor] 会 cancel 掉那次在途请求，
     * 于是「选轨提前一个往返」这个收益被自己抹掉。目标变了（例如缓存陈旧、续播集已经不同）则照常重来。
     *
     * **参数取即将提交的 [content] 而不是读 `_state`**（ADR-0058）：调用点在加载轴提交之后，
     * 若在这里读 `_state`，读到的是那次提交的结果。改动前 `projectContent` 会把 `tracks` 抹成 null，
     * 于是最后一行恒真、整道门只剩「job 还活着」一条实际有效——`resolvePlayback` 先于 `details()`
     * 返回时白发第二次请求。现在 `content` 已继承选轨字段，判据回到它本该表达的意思。
     */
    private fun shouldResolveTracks(content: DetailsUiState.Content): Boolean {
        val targetRef = content.playbackTargetRef ?: return true
        if (activeTargetRef.value != targetRef) return true
        if (resolveTracksJob?.isActive == true) return false
        return content.tracks == null
    }

    /**
     * 加载「其他服务器上的同一部」卡片块（ADR-0042 surface 4）。仅在聚合模式开启时调用。
     *
     * 与详情主体独立并发：判同失败不影响详情正文，仅让卡片块进入 [CrossServerMatchState.Error]，
     * 暴露领域层原因，不伪造成功、不静默吞没。
     *
     * [CrossServerMatchState.Ready] 在服务器骨架初始化后立即提交；单服务器请求各自更新、各自退避重试。
     * [CrossServerMatchState.Ready.singleServerFallback] 直接由骨架中的 participatesInAggregation 计数判定。
     */
    private fun resolveCrossServerMatches() {
        val useCase = findSameMediaAcrossServersUseCase ?: return
        crossServerMatchesJob?.cancel()
        cancelCrossServerEpisodeEvaluations()
        crossServerPartitionRetries.cancelAll()
        val generation = ++crossServerMatchesGeneration
        crossServerMatchesJob = scope.launch {
            useCase.findSameMedia(currentDetail = (_state.value as? DetailsUiState.Content)?.detail ?: return@launch)
                .collect { result ->
                    if (!isCurrentCrossServerRequest(generation)) return@collect
                    when (result) {
                        is DomainResult.Failure -> {
                            _state.value = (_state.value as? DetailsUiState.Content)?.copy(
                                crossServer = CrossServerMatchState.Error(result.error.message),
                            ) ?: return@collect
                        }
                        is DomainResult.Success -> when (val update = result.value) {
                            is ServerPartitionUpdate.Initialized -> {
                                val participatingCount = update.value.partitions.count {
                                    it.server.participatesInAggregation
                                }
                                val current = _state.value as? DetailsUiState.Content ?: return@collect
                                _state.value = current.copy(
                                    crossServer = CrossServerMatchState.Ready(
                                        partitioned = update.value,
                                        singleServerFallback = participatingCount < 2,
                                    ),
                                )
                                resolveCrossServerEpisodeForCurrentTarget()
                            }
                            is ServerPartitionUpdate.Updated -> {
                                handleCrossServerPartitionUpdate(
                                    generation = generation,
                                    detail = (_state.value as? DetailsUiState.Content)?.detail ?: return@collect,
                                    partition = update.partition,
                                )
                            }
                        }
                    }
                }
        }
    }

    private fun handleCrossServerPartitionUpdate(
        generation: Long,
        detail: MediaDetail,
        partition: ServerPartition<MediaMatch>,
    ) {
        if (partition.hasRetryableContentFailure()) {
            replaceCrossServerPartitionIfCurrent(
                generation,
                detail,
                partition.copy(status = PartitionStatus.Loading),
            )
            launchAutomaticCrossServerPartitionRetry(generation, detail, partition.server)
        } else {
            replaceCrossServerPartitionIfCurrent(generation, detail, partition)
        }
    }

    private fun launchAutomaticCrossServerPartitionRetry(
        generation: Long,
        detail: MediaDetail,
        server: me.paxton.yanamix.domain.server.ServerProfile,
    ) {
        val key = server.id.value
        val retryToken = crossServerPartitionRetries.begin(key)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val useCase = findSameMediaAcrossServersUseCase ?: return@launch
            val result = retryContentLoad(
                initialFailureCount = 1,
                isRetryableFailure = { it.hasRetryableContentFailure() },
            ) {
                useCase.findSameMediaPartition(detail, server)
            }
            if (crossServerPartitionRetries.isCurrent(key, retryToken)) {
                replaceCrossServerPartitionIfCurrent(generation, detail, result)
            }
            crossServerPartitionRetries.finish(key, retryToken)
        }
        crossServerPartitionRetries.attach(key, job)
        job.start()
    }

    private fun replaceCrossServerPartitionIfCurrent(
        generation: Long,
        detail: MediaDetail,
        partition: ServerPartition<MediaMatch>,
    ) {
        if (!isCurrentCrossServerRequest(generation)) return
        val current = _state.value as? DetailsUiState.Content ?: return
        if (current.detail.ref != detail.ref) return
        val ready = current.crossServer as? CrossServerMatchState.Ready ?: return
        val useCase = evaluateCrossServerEpisodeCopiesUseCase
        val updated = ready.partitioned.replacePartition(partition)
        if (useCase?.supportsIncrementalEvaluation != true) {
            val previousMatches = ready.matches.map { it.ref }
            val nextReady = ready.copy(
                partitioned = updated,
                episodeEvaluation = if (updated.successMatches().map { it.ref } == previousMatches) {
                    ready.episodeEvaluation
                } else {
                    CrossServerEpisodeEvaluationState.NotApplicable
                },
            )
            _state.value = current.copy(crossServer = nextReady)
            if (nextReady.episodeEvaluation == CrossServerEpisodeEvaluationState.NotApplicable) {
                resolveCrossServerEpisodeForCurrentTarget()
            }
            return
        }

        val serverId = partition.server.id
        val previousMatchRef = ready.partitioned.partitions
            .firstOrNull { it.server.id == serverId }
            ?.takeIf { it.status == PartitionStatus.Success }
            ?.items
            ?.firstOrNull()
            ?.ref
        val newMatchRef = partition
            .takeIf { it.status == PartitionStatus.Success }
            ?.items
            ?.firstOrNull()
            ?.ref
        if (partition.status != PartitionStatus.Success || newMatchRef != previousMatchRef) {
            cancelCrossServerEvaluationForServer(serverId)
        }

        val sourceEpisodeRef = current.comparisonEpisodeRef()
        val activeEpoch = crossServerEvaluationEpoch
        val nextEvaluation = if (
            sourceEpisodeRef != null &&
            activeEpoch == CrossServerEvaluationEpoch(generation, sourceEpisodeRef) &&
            ready.episodeEvaluation !is CrossServerEpisodeEvaluationState.Failed
        ) {
            buildIncrementalEvaluationState(
                detail = current.detail,
                sourceEpisodeRef = sourceEpisodeRef,
                partitioned = updated,
                useCase = useCase,
            )
        } else {
            ready.episodeEvaluation
        }
        _state.value = current.copy(
            crossServer = ready.copy(
                partitioned = updated,
                episodeEvaluation = nextEvaluation,
            ),
        )
        if (partition.status == PartitionStatus.Success && newMatchRef != null) {
            resolveCrossServerEpisodeForCurrentTarget()
        }
    }

    private fun isCurrentCrossServerRequest(generation: Long): Boolean =
        aggregationActive && generation == crossServerMatchesGeneration

    private fun cancelCrossServerEpisodeEvaluations() {
        crossServerEpisodeEvaluationJob?.cancel()
        crossServerEpisodeEvaluationJob = null
        crossServerServerEvaluationJobs.values.forEach { it.cancel() }
        crossServerServerEvaluationJobs.clear()
        crossServerEvaluatedCandidates.clear()
        crossServerCheckingKeys.clear()
        crossServerEvaluationEpoch = null
    }

    private fun cancelCrossServerEvaluationForServer(serverId: ServerId) {
        crossServerServerEvaluationJobs.remove(serverId)?.cancel()
        crossServerCheckingKeys.remove(serverId)
        crossServerEvaluatedCandidates.remove(serverId)
    }

    private fun buildIncrementalEvaluationState(
        detail: MediaDetail,
        sourceEpisodeRef: MediaRef,
        partitioned: ServerPartitioned<MediaMatch>,
        useCase: EvaluateCrossServerEpisodeCopiesUseCase,
    ): CrossServerEpisodeEvaluationState {
        val orderedCandidates = partitioned.partitions.mapNotNull { partition ->
            if (partition.status != PartitionStatus.Success) return@mapNotNull null
            val partitionMatch = partition.items.firstOrNull() ?: return@mapNotNull null
            crossServerEvaluatedCandidates[partition.server.id]
                ?.takeIf { it.key.matchRef == partitionMatch.ref }
                ?.candidate
        }
        val ranked = if (orderedCandidates.isNotEmpty()) {
            useCase.rerank(
                evaluation = CrossServerEpisodeEvaluation(
                    sourceEpisodeRef = sourceEpisodeRef,
                    candidates = orderedCandidates,
                ),
                preferences = currentRecommendationPreferences,
            )
        } else {
            null
        }
        val checkingRefs = crossServerCheckingKeys.values.map { it.matchRef }.toSet()
        return when {
            checkingRefs.isNotEmpty() -> {
                val sourceEpisode = detail.episodes.firstOrNull { it.id == sourceEpisodeRef.mediaId }
                CrossServerEpisodeEvaluationState.Checking(
                    sourceEpisodeRef = sourceEpisodeRef,
                    seasonNumber = sourceEpisode?.seasonNumber,
                    episodeNumber = sourceEpisode?.episodeNumber,
                    checkingMatchRefs = checkingRefs,
                    evaluation = ranked,
                )
            }
            ranked != null -> CrossServerEpisodeEvaluationState.Ready(ranked)
            else -> CrossServerEpisodeEvaluationState.NotApplicable
        }
    }

    /**
     * 在既有 series matches 上评估当前比较集。用户显式选集使用 selectedEpisodeRef；未显式选集时
     * 使用详情页既有 playbackTargetRef。评估只更新 crossServer display state，不读取或写入播放选择。
     */
    private fun resolveCrossServerEpisodeForCurrentTarget() {
        val current = _state.value as? DetailsUiState.Content ?: return
        val ready = current.crossServer as? CrossServerMatchState.Ready ?: return
        val useCase = evaluateCrossServerEpisodeCopiesUseCase ?: return
        if (current.trackPreviewState == TrackPreviewState.Loading) return
        val sourceEpisodeRef = current.comparisonEpisodeRef()
        if (useCase.supportsIncrementalEvaluation) {
            resolveCrossServerEpisodeIncrementally(
                current = current,
                ready = ready,
                useCase = useCase,
                sourceEpisodeRef = sourceEpisodeRef,
            )
            return
        }
        crossServerEpisodeEvaluationJob?.cancel()
        if (sourceEpisodeRef == null) {
            _state.value = current.copy(
                crossServer = ready.copy(episodeEvaluation = CrossServerEpisodeEvaluationState.NotApplicable),
            )
            return
        }

        when (val existing = ready.episodeEvaluation) {
            is CrossServerEpisodeEvaluationState.Checking -> if (existing.sourceEpisodeRef == sourceEpisodeRef) return
            is CrossServerEpisodeEvaluationState.Ready -> if (existing.evaluation.sourceEpisodeRef == sourceEpisodeRef) return
            is CrossServerEpisodeEvaluationState.Failed -> if (existing.sourceEpisodeRef == sourceEpisodeRef) return
            CrossServerEpisodeEvaluationState.NotApplicable -> Unit
        }

        val sourceEpisode = current.detail.episodes.firstOrNull { it.id == sourceEpisodeRef.mediaId }
        _state.value = current.copy(
            crossServer = ready.copy(
                episodeEvaluation = CrossServerEpisodeEvaluationState.Checking(
                    sourceEpisodeRef = sourceEpisodeRef,
                    seasonNumber = sourceEpisode?.seasonNumber,
                    episodeNumber = sourceEpisode?.episodeNumber,
                ),
            ),
        )
        crossServerEpisodeEvaluationJob = scope.launch {
            val result = useCase.evaluate(
                currentSeriesRef = ref,
                selectedEpisodeRef = sourceEpisodeRef,
                seriesMatches = ready.matches,
                currentSources = current.sources,
                currentUserSelection = current.persistedTrackSelection,
                preferences = currentRecommendationPreferences,
            )
            val latest = _state.value as? DetailsUiState.Content ?: return@launch
            val latestReady = latest.crossServer as? CrossServerMatchState.Ready ?: return@launch
            val latestChecking = latestReady.episodeEvaluation as? CrossServerEpisodeEvaluationState.Checking
                ?: return@launch
            if (latestChecking.sourceEpisodeRef != sourceEpisodeRef || latest.comparisonEpisodeRef() != sourceEpisodeRef) {
                return@launch
            }
            val evaluationState = when (result) {
                is DomainResult.Success -> {
                    if (result.value.sourceEpisodeRef != sourceEpisodeRef) return@launch
                    CrossServerEpisodeEvaluationState.Ready(result.value)
                }
                is DomainResult.Failure -> CrossServerEpisodeEvaluationState.Failed(
                    sourceEpisodeRef = sourceEpisodeRef,
                    seasonNumber = latestChecking.seasonNumber,
                    episodeNumber = latestChecking.episodeNumber,
                    message = result.error.message,
                )
            }
            _state.value = latest.copy(
                crossServer = latestReady.copy(episodeEvaluation = evaluationState),
            )
        }
    }

    private fun resolveCrossServerEpisodeIncrementally(
        current: DetailsUiState.Content,
        ready: CrossServerMatchState.Ready,
        useCase: EvaluateCrossServerEpisodeCopiesUseCase,
        sourceEpisodeRef: MediaRef?,
    ) {
        if (sourceEpisodeRef == null) {
            cancelCrossServerEpisodeEvaluations()
            _state.value = current.copy(
                crossServer = ready.copy(episodeEvaluation = CrossServerEpisodeEvaluationState.NotApplicable),
            )
            return
        }
        val generation = crossServerMatchesGeneration
        val epoch = CrossServerEvaluationEpoch(generation, sourceEpisodeRef)
        if (crossServerEvaluationEpoch != epoch) {
            cancelCrossServerEpisodeEvaluations()
            crossServerEvaluationEpoch = epoch
        } else if (
            ready.episodeEvaluation is CrossServerEpisodeEvaluationState.Failed &&
            ready.episodeEvaluation.sourceEpisodeRef == sourceEpisodeRef
        ) {
            return
        }

        val detail = current.detail
        val detailRef = detail.ref
        val currentSources = current.sources
        val currentUserSelection = current.persistedTrackSelection
        val currentServerInput = current.currentServerEvaluationInput()
        val jobsToStart = mutableListOf<Job>()

        for (match in ready.matches) {
            val serverId = match.server.id
            val evalKey = ServerEvaluationKey(
                matchRef = match.ref,
                currentServerInput = if (match.isCurrentServer) currentServerInput else null,
            )
            if (crossServerEvaluatedCandidates[serverId]?.key == evalKey) continue
            if (
                crossServerCheckingKeys[serverId] == evalKey &&
                crossServerServerEvaluationJobs[serverId]?.isActive == true
            ) {
                continue
            }
            cancelCrossServerEvaluationForServer(serverId)
            crossServerCheckingKeys[serverId] = evalKey
            lateinit var job: Job
            job = scope.launch(start = CoroutineStart.LAZY) {
                val result = useCase.evaluateMatch(
                    sourceDetail = detail,
                    selectedEpisodeRef = sourceEpisodeRef,
                    match = match,
                    currentSources = currentSources,
                    currentUserSelection = currentUserSelection,
                )
                if (!isCurrentCrossServerRequest(generation)) return@launch
                if (crossServerEvaluationEpoch != epoch) return@launch
                if (crossServerServerEvaluationJobs[serverId] !== job) return@launch
                if (crossServerCheckingKeys[serverId] != evalKey) return@launch
                val latest = _state.value as? DetailsUiState.Content ?: return@launch
                if (latest.detail.ref != detailRef || latest.comparisonEpisodeRef() != sourceEpisodeRef) {
                    return@launch
                }
                if (match.isCurrentServer && latest.currentServerEvaluationInput() != evalKey.currentServerInput) {
                    return@launch
                }
                val latestReady = latest.crossServer as? CrossServerMatchState.Ready ?: return@launch
                val latestPartitionMatchRef = latestReady.partitioned.partitions
                    .firstOrNull { it.server.id == serverId }
                    ?.takeIf { it.status == PartitionStatus.Success }
                    ?.items
                    ?.firstOrNull()
                    ?.ref
                if (latestPartitionMatchRef != match.ref) return@launch

                crossServerServerEvaluationJobs.remove(serverId)
                crossServerCheckingKeys.remove(serverId)
                when (result) {
                    is DomainResult.Success -> {
                        crossServerEvaluatedCandidates[serverId] = EvaluatedServerCandidate(
                            key = evalKey,
                            candidate = result.value,
                        )
                        val nextEvaluation = buildIncrementalEvaluationState(
                            detail = latest.detail,
                            sourceEpisodeRef = sourceEpisodeRef,
                            partitioned = latestReady.partitioned,
                            useCase = useCase,
                        )
                        _state.value = latest.copy(
                            crossServer = latestReady.copy(episodeEvaluation = nextEvaluation),
                        )
                    }
                    is DomainResult.Failure -> {
                        crossServerServerEvaluationJobs.values.forEach { it.cancel() }
                        crossServerServerEvaluationJobs.clear()
                        crossServerCheckingKeys.clear()
                        crossServerEvaluatedCandidates.clear()
                        val sourceEpisode = latest.detail.episodes.firstOrNull { it.id == sourceEpisodeRef.mediaId }
                        _state.value = latest.copy(
                            crossServer = latestReady.copy(
                                episodeEvaluation = CrossServerEpisodeEvaluationState.Failed(
                                    sourceEpisodeRef = sourceEpisodeRef,
                                    seasonNumber = sourceEpisode?.seasonNumber,
                                    episodeNumber = sourceEpisode?.episodeNumber,
                                    message = result.error.message,
                                ),
                            ),
                        )
                    }
                }
            }
            crossServerServerEvaluationJobs[serverId] = job
            jobsToStart += job
        }

        val nextEvaluation = buildIncrementalEvaluationState(
            detail = detail,
            sourceEpisodeRef = sourceEpisodeRef,
            partitioned = ready.partitioned,
            useCase = useCase,
        )
        if (nextEvaluation != ready.episodeEvaluation) {
            _state.value = current.copy(
                crossServer = ready.copy(episodeEvaluation = nextEvaluation),
            )
        }
        jobsToStart.forEach { it.start() }
    }

    private fun DetailsUiState.Content.currentServerEvaluationInput(): CurrentServerEvaluationInput =
        CurrentServerEvaluationInput(
            sources = sources,
            userSelection = persistedTrackSelection,
        )

    private fun DetailsUiState.Content.comparisonEpisodeRef(): MediaRef? = when (detail.type) {
        MediaType.Series -> selectedEpisodeRef ?: playbackTargetRef
        MediaType.Movie, MediaType.Episode -> playbackTargetRef ?: ref
        else -> null
    }

    private fun resolveInitialTarget(detail: MediaDetail): InitialPlaybackTarget {
        if (detail.type == MediaType.Series) {
            requestedPlaybackTargetRef
                ?.takeIf { requested ->
                    requested.serverId == ref.serverId && detail.episodes.any { it.id == requested.mediaId }
                }
                ?.let { return InitialPlaybackTarget(playbackTargetRef = it, selectedEpisodeRef = it) }
        }

        val targetRef = when (detail.type) {
            MediaType.Movie, MediaType.Episode -> ref
            // 复用手上这份 detail 跑同一条续播规则。此处原先调 `resolvePlaybackTargetUseCase.resolve(ref)`，
            // 而那个重载会把整份详情重拉一遍（details 无缓存、剧集 3 个串行 HTTP），使首屏延迟翻倍——
            // 而规则只需要 detail.episodes，本函数已经在用它（见上方 requested 校验与下方 validTargetRef）。
            MediaType.Series -> resolvePlaybackTargetUseCase.resolve(detail, ref)
            else -> null
        }

        val validTargetRef = targetRef?.takeIf { target ->
            detail.type != MediaType.Series || detail.episodes.any { it.id == target.mediaId }
        }
        val selectedEpisodeRef = validTargetRef
            ?.takeIf { detail.type == MediaType.Series && detail.isContinueTarget(it) }
        return InitialPlaybackTarget(playbackTargetRef = validTargetRef, selectedEpisodeRef = selectedEpisodeRef)
    }

    private fun resolveTracksFor(targetRef: MediaRef?) {
        // Follow the active playback target so the external-selection observer re-subscribes to the
        // ref the player reads/writes (null when there is no playable target).
        activeTargetRef.value = targetRef
        resolveTracksJob?.cancel()
        if (targetRef == null) return
        resolveTracksJob = scope.launch {
            // 先零网络读文件固有部分（ADR-0057）：命中即让选轨胶囊与媒体信息栏首帧有内容，
            // 比下面那次 resolvePlayback 早整整一个网络往返。缓存态只可看不可选
            // （见 DetailsUiState.Content.trackSelectionEnabled）。
            commitCachedTracks(targetRef)
            var failureCount = 0
            while (true) {
                val persistedSelection = when (val result = trackSelectionRepository.get(targetRef)) {
                    is DomainResult.Success -> result.value
                    is DomainResult.Failure -> {
                        failureCount++
                        if (failureCount >= RetrySpec.maxRetries) {
                            val current = _state.value as? DetailsUiState.Content ?: return@launch
                            if (current.playbackTargetRef == targetRef) {
                                _state.value = current.copy(
                                    tracks = null,
                                    sources = emptyList(),
                                    trackPreviewState = TrackPreviewState.Unavailable,
                                    tracksError = result.error.message,
                                )
                                resolveCrossServerEpisodeForCurrentTarget()
                            }
                            return@launch
                        }
                        delay(RetrySpec.delayFor(failureCount))
                        continue
                    }
                }
                val beforeResolve = _state.value as? DetailsUiState.Content ?: return@launch
                if (beforeResolve.playbackTargetRef != targetRef) return@launch
                if (beforeResolve.persistedTrackSelection != persistedSelection) {
                    _state.value = beforeResolve.copy(persistedTrackSelection = persistedSelection)
                }
                when (val result = playbackUseCase.resolvePlayback(targetRef)) {
                    is DomainResult.Success -> {
                        applyResolvedTracks(targetRef, result.value)
                        return@launch
                    }
                    is DomainResult.Failure -> {
                        failureCount++
                        if (failureCount >= RetrySpec.maxRetries) {
                            val current = _state.value as? DetailsUiState.Content ?: return@launch
                            if (current.playbackTargetRef == targetRef) {
                                _state.value = current.copy(
                                    tracks = null,
                                    sources = emptyList(),
                                    trackPreviewState = TrackPreviewState.Unavailable,
                                    tracksError = result.error.message,
                                )
                                resolveCrossServerEpisodeForCurrentTarget()
                            }
                            return@launch
                        }
                        delay(RetrySpec.delayFor(failureCount))
                    }
                }
            }
        }
    }

    /**
     * 用本地缓存的文件固有信息垫上选轨胶囊与媒体信息栏（ADR-0057）。零网络。
     *
     * 提交的是 [DetailsUiState.Content.cachedSources]（**不是** `sources`）：缓存里没有 `uri`、
     * 没有 delivery，混进 `sources` 会让跨服务器质量评估拿不存在的 delivery 去比较。
     *
     * `trackPreviewState` 仍留在 `Loading`：胶囊此刻显示的是真实标签但**不可点**，
     * 因为一次选择会写 `preferredSourceId` 并影响真实播放，而缓存里的 source id 可能已经不在服务器上。
     * 待 [applyResolvedTracks] 用真协商结果替换后才可交互。
     */
    private suspend fun commitCachedTracks(targetRef: MediaRef) {
        val source = cachedPlaybackTracksSource ?: return
        val cached = when (val result = source.cachedPlaybackTracks(targetRef)) {
            is DomainResult.Success -> result.value
            // 未命中 = 本地确实没有，照旧等真协商。不是需要暴露的错误。
            is DomainResult.Failure -> return
        }
        if (cached.isEmpty()) return
        val current = _state.value as? DetailsUiState.Content ?: return
        // 目标已经变了（用户在缓存读期间切了集/季），或真协商已经抢先到达，都不得倒退。
        if (current.playbackTargetRef != targetRef) return
        if (current.sources.isNotEmpty()) return
        _state.value = current.copy(cachedSources = cached)
    }

    private fun applyResolvedTracks(targetRef: MediaRef, media: PlayerMedia) {
        val current = _state.value as? DetailsUiState.Content ?: return
        if (current.playbackTargetRef != targetRef) return
        val selected = media.sources.firstOrNull()?.selectedTracks
        _state.value = current.copy(
            tracks = media.tracks,
            sources = media.sources,
            // 真协商已到达，缓存态清空：留着它只会让 displaySources 的回退分支变成死代码，
            // 也让「现在显示的是缓存还是真值」这件事变得不可判断。
            cachedSources = emptyList(),
            tracksError = null,
            trackPreviewState = TrackPreviewState.Ready,
            selectedTracks = UserTrackSelection(
                videoTrackId = selected?.videoTrackId,
                audioTrackId = selected?.audioTrackId,
                subtitleTrackId = selected?.subtitleTrackId,
                preferredSourceId = current.selectedTracks.preferredSourceId,
            ),
        )
        resolveCrossServerEpisodeForCurrentTarget()
    }

    private fun MediaDetail.defaultSeasonNumber(): Int? =
        seasons.minByOrNull { it.seasonNumber ?: Int.MAX_VALUE }?.seasonNumber

    /**
     * 详情 hero 流派链导航依赖 libraryId。ParentId 缺失时补解析顶层库（ADR-0035）。
     * 已有 libraryId（可能是库或子文件夹）保留原值：可作为 MediaQuery.ParentId 使用。
     * 解析失败保持 null，不伪造库归属。
     */
    private suspend fun MediaDetail.withResolvedLibraryId(): MediaDetail {
        if (libraryId != null) return this
        return when (val result = mediaRepo.resolveItemLibraryId(ref)) {
            is DomainResult.Success -> result.value?.let { copy(libraryId = it) } ?: this
            is DomainResult.Failure -> this
        }
    }

    private fun MediaDetail.isContinueTarget(targetRef: MediaRef): Boolean =
        episodes.any { episode ->
            val watchedState = episode.watchedState
            episode.id == targetRef.mediaId &&
                watchedState?.lastPlayedDate != null &&
                watchedState.status != me.paxton.yanamix.domain.playback.WatchStatus.Watched
        }

    /**
     * 写回后本地乐观更新：用 [DetailsUiState.Content.localDetailWatchedOverride] 标记详情主体的已看态。
     * 不伪造 domain watchedState——页面显示态与下次重新加载由服务器真实数据驱动。
     *
     * 写完成时先做一次确认判断（ADR-0047 §7）：若当前手上的详情资源已经有非 null `watchedState`
     * 且其布尔语义就等于本次写入值（资源先到、写函数后返回的顺序），就不必再挂覆盖，直接释放；
     * 否则挂上覆盖，等待后续资源确认。两种顺序下都不会把已确认的值再变回永久覆盖。
     */
    private fun DetailsUiState.Content.withDetailWatched(watched: Boolean): DetailsUiState.Content {
        return copy(
            localDetailWatchedOverride = if (detail.confirmsDetailWatched(watched)) null else watched,
        )
    }

    /**
     * 这份详情资源是否已经确认了主体已看覆盖 [override]：`watchedState` 非 null 且其布尔语义
     * （`status == Watched`）与该覆盖一致。`watchedState == null` 一律答「未确认」——页面显示 false
     * 不等于资源确认了 Unwatched（ADR-0047 §7）；[WatchStatus.InProgress] 按未看语义参与比较，
     * 不伪造 [me.paxton.yanamix.domain.playback.WatchedState]。
     */
    private fun MediaDetail.confirmsDetailWatched(override: Boolean): Boolean {
        val status = watchedState?.status ?: return false
        return (status == WatchStatus.Watched) == override
    }

    /**
     * 乐观更新某一集（[mediaId]）的字段，同步 `detail.episodes` 与 `seasonEpisodes` 两处副本，
     * 保证集卡片（读 seasonEpisodes）与后续季切换（读 detail.episodes）看到一致的即时态。
     */
    private fun DetailsUiState.Content.updateEpisode(
        mediaId: me.paxton.yanamix.domain.id.MediaId,
        transform: (EpisodeSummary) -> EpisodeSummary,
    ): DetailsUiState.Content {
        return copy(
            detail = detail.copy(
                episodes = detail.episodes.map { if (it.id == mediaId) transform(it) else it },
            ),
            seasonEpisodes = seasonEpisodes.map { if (it.id == mediaId) transform(it) else it },
        )
    }

    private fun DetailsUiState.Content.updateSeason(
        mediaId: MediaId,
        transform: (SeasonSummary) -> SeasonSummary,
    ): DetailsUiState.Content = copy(
        detail = detail.copy(
            seasons = detail.seasons.map { if (it.id == mediaId) transform(it) else it },
        ),
    )

    private fun MediaDetail.mergeFavoriteChangesSince(
        snapshot: FavoriteSnapshot,
        latest: DetailsUiState.Content,
    ): MediaDetail {
        val latestSeasonFavorites = latest.detail.seasons.associate { it.id to it.isFavorite }
        val latestEpisodeFavorites = latest.detail.episodes.associate { it.id to it.isFavorite }
        val mergedSeasons = seasons.map { season ->
            val current = latestSeasonFavorites[season.id]
            if (current != null && favoriteMutationVersions[season.id] != snapshot.versions[season.id]) {
                season.copy(isFavorite = current)
            } else {
                season
            }
        }
        val mergedEpisodes = episodes.map { episode ->
            val current = latestEpisodeFavorites[episode.id]
            if (current != null && favoriteMutationVersions[episode.id] != snapshot.versions[episode.id]) {
                episode.copy(isFavorite = current)
            } else {
                episode
            }
        }
        val mergedDetailFavorite = if (favoriteMutationVersions[null] != snapshot.versions[null]) {
            latest.detail.isFavorite
        } else {
            isFavorite
        }
        return copy(
            isFavorite = mergedDetailFavorite,
            seasons = mergedSeasons,
            episodes = mergedEpisodes,
        )
    }

    private data class FavoriteSnapshot(
        val versions: Map<MediaId?, Long>,
    )

    private data class InitialPlaybackTarget(
        val playbackTargetRef: MediaRef?,
        val selectedEpisodeRef: MediaRef?,
    )

    private data class CrossServerEvaluationEpoch(
        val matchesGeneration: Long,
        val sourceEpisodeRef: MediaRef,
    )

    private data class CurrentServerEvaluationInput(
        val sources: List<PlayerMediaSource>,
        val userSelection: UserTrackSelection?,
    )

    private data class ServerEvaluationKey(
        val matchRef: MediaRef,
        val currentServerInput: CurrentServerEvaluationInput? = null,
    )

    private data class EvaluatedServerCandidate(
        val key: ServerEvaluationKey,
        val candidate: CrossServerEpisodeCandidate,
    )
}

private fun ServerPartitioned<MediaMatch>.successMatches(): List<MediaMatch> =
    partitions.flatMap { partition ->
        if (partition.status == PartitionStatus.Success) partition.items else emptyList()
    }
