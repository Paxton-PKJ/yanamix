package me.paxton.yanamix.feature.details

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.aggregation.ServerPartitionUpdate
import me.paxton.yanamix.data.aggregation.EvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.FindSameMediaAcrossServersUseCase
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.playback.CachedPlaybackTracksSource
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.aggregation.replacePartition
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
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
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.ui.foundation.retry.RetrySpec
import me.paxton.yanamix.ui.foundation.retry.retryContentLoad
import me.paxton.yanamix.ui.foundation.retry.hasRetryableContentFailure
import me.paxton.yanamix.videoplayer.api.PlayerMedia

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
     * 条目级本地缓存读（ADR-0053）。非空时首屏先画本地摘要，随后被服务器详情原子替换。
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
) {
    private val _state = MutableStateFlow<DetailsUiState>(DetailsUiState.Loading)
    val state: StateFlow<DetailsUiState> = _state.asStateFlow()

    // 本次访问内是否被外部数据变更标记为“需重读”（ADR-0041）。
    // 详情页对收藏 / 已看做乐观本地更新且自身在栈顶时不重读，故当次自身写操作产生的事件只置脏、不重读，
    // 保住乐观状态；被其它页面覆盖后返回，才在 onVisible() 携脏重读，从服务器取真实数据。
    private var dirty: Boolean = false

    // Cancels an in-flight track preview when the season changes again before it completes.
    private var resolveTracksJob: Job? = null

    // 单集质量评估与播放预览互相独立。切换比较集时取消旧任务，并在应用结果前再次核对 source ref。
    private var crossServerEpisodeEvaluationJob: Job? = null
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
    private val crossServerPartitionRetryJobs = mutableMapOf<String, Job>()
    private var crossServerPartitionRetrySequence = 0L
    private val crossServerPartitionRetryTokens = mutableMapOf<String, Long>()

    private var aggregationActive = aggregationEnabledState?.value ?: aggregationEnabled

    private var currentRecommendationPreferences =
        recommendationPreferences?.value ?: CrossServerRecommendationPreferences()

    // The playback target whose track selection this page reads/writes (resume episode for a series,
    // the item itself otherwise). The reverse-sync subscription follows it as the season changes.
    private val activeTargetRef = MutableStateFlow<MediaRef?>(null)

    // request-ownership.md：主加载的请求归属。四个加载意图（init / retry / forceRefresh / onVisible 携脏重读）
    // 统一经 [startLoad] 自增 [loadGeneration] 并取消上一个 [loadJob]；[load] 把代号透传到每个提交点，
    // 旧代的迟到结果一律丢弃，杜绝旧请求覆盖新意图（§2/§3/§4）。本轮新增的「摘要态首屏」又多一个提交点，
    // 没有归属的话，一次慢的旧加载能在新意图已经画好之后把页面推回旧内容。
    private var loadJob: Job? = null
    private var loadGeneration: Long = 0L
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
        val generation = ++loadGeneration
        loadJob?.cancel()
        loadJob = scope.launch { load(generation, preserveOnError, renegotiateTracks) }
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
                    is DataChangeEvent.FavoriteChanged -> event.ref == ref
                    is DataChangeEvent.WatchedChanged -> event.ref == ref || event.ref == targetRef
                    is DataChangeEvent.PlaybackProgressChanged -> event.ref == ref || event.ref == targetRef
                    is DataChangeEvent.LibraryCategoryPreferenceChanged -> false
                    // 详情主体（details）仍是实时端点、不进 SQL 缓存（ADR-0041）。本页首屏虽会先用
                    // 条目级缓存摘要垫一帧（ADR-0053），但紧随其后的 details() 一定会把它整份换掉，
                    // 所以列表快照的刷新完成与本页无关，不必据此重读。
                    is DataChangeEvent.CachedContentRefreshed -> false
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
                }
            }
    }

    private suspend fun observeRecommendationPreferences() {
        recommendationPreferences?.collect { preferences ->
            currentRecommendationPreferences = preferences
            val useCase = evaluateCrossServerEpisodeCopiesUseCase ?: return@collect
            val current = _state.value as? DetailsUiState.Content ?: return@collect
            val ready = current.crossServer as? CrossServerMatchState.Ready ?: return@collect
            val evaluation = (ready.episodeEvaluation as? CrossServerEpisodeEvaluationState.Ready)?.evaluation
                ?: return@collect
            _state.value = current.copy(
                crossServer = ready.copy(
                    episodeEvaluation = CrossServerEpisodeEvaluationState.Ready(
                        useCase.rerank(evaluation, preferences),
                    ),
                ),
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
                crossServerEpisodeEvaluationJob?.cancel()
                crossServerPartitionRetryJobs.values.forEach(Job::cancel)
                crossServerPartitionRetryJobs.clear()
                crossServerPartitionRetryTokens.clear()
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
        val retryToken = beginCrossServerPartitionRetry(key)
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
            if (isCurrentCrossServerPartitionRetry(key, retryToken)) {
                replaceCrossServerPartitionIfCurrent(generation, current.detail, result)
            }
            finishCrossServerPartitionRetry(key, retryToken)
        }
        crossServerPartitionRetryJobs[key] = job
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
            localTargetWatchedOverride = null,
        )
        resolveTracksFor(targetRef)
        resolveCrossServerEpisodeForCurrentTarget()
    }

    fun selectEpisode(episodeRef: MediaRef) {
        val current = _state.value as? DetailsUiState.Content ?: return
        val episode = current.detail.episodes.firstOrNull { it.id == episodeRef.mediaId } ?: return
        val episodes = current.detail.episodesForSeason(episode.seasonNumber)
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
            localTargetWatchedOverride = null,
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
     * 标记/取消标记当前播放目标为已看。作用对象为 [playbackTargetRef]（详情页播放按钮对应的对象：
     * 影片自身或当前选中集），与播放按钮语义一致——见用户要求「标记播放按钮对应显示的集」。
     */
    fun toggleWatched() {
        val current = _state.value as? DetailsUiState.Content ?: return
        val targetRef = current.playbackTargetRef ?: ref
        val currentlyWatched = current.currentTargetWatched
        scope.launch {
            val result = if (currentlyWatched) {
                mediaUserDataUseCase.markUnwatched(targetRef)
            } else {
                mediaUserDataUseCase.markWatched(targetRef)
            }
            when (result) {
                is DomainResult.Success -> {
                    val latest = _state.value as? DetailsUiState.Content ?: return@launch
                    watchedMutationVersions[targetRef.mediaId] = ++watchedMutationSequence
                    _state.value = latest.withTargetWatched(!currentlyWatched)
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
        val currentlyWatched = season.watchedState?.status == WatchStatus.Watched
        val seasonRef = MediaRef(ref.serverId, seasonId)
        val favoriteSnapshot = FavoriteSnapshot(favoriteMutationVersions.toMap())
        val watchedVersionsSnapshot = watchedMutationVersions.toMap()

        ++loadGeneration
        loadJob?.cancel()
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

            val refreshed = when (val result = mediaRepo.details(ref)) {
                is DomainResult.Success -> result.value.withResolvedLibraryId()
                is DomainResult.Failure -> {
                    dirty = true
                    val latest = _state.value as? DetailsUiState.Content ?: return@launch
                    _state.value = latest.copy(
                        seasonWatchedRefreshError = result.error.message,
                        seasonWatchedInFlightId = null,
                    )
                    return@launch
                }
            }

            val latest = _state.value as? DetailsUiState.Content ?: return@launch
            val mergedDetail = refreshed.mergeFavoriteChangesSince(favoriteSnapshot, latest)
            val next = projectContent(
                detail = mergedDetail,
                provenance = DetailProvenance.Server,
                inheritTracksFrom = latest,
                preserveSelectionFrom = latest,
                preserveCrossServerFrom = latest,
            )
            val concurrentEpisodeOverrides = latest.episodeWatchedOverrides.filter { (id, _) ->
                watchedMutationVersions[id] != watchedVersionsSnapshot[id]
            }
            val latestTargetId = (latest.playbackTargetRef ?: latest.detail.ref).mediaId
            val concurrentTargetOverride = latest.localTargetWatchedOverride.takeIf {
                watchedMutationVersions[latestTargetId] != watchedVersionsSnapshot[latestTargetId]
            }
            val targetChanged = next.playbackTargetRef != latest.playbackTargetRef
            val committed = next.copy(
                favoriteError = latest.favoriteError,
                watchedError = null,
                seasonWatchedRefreshError = null,
                seasonWatchedInFlightId = null,
                episodeWatchedOverrides = concurrentEpisodeOverrides,
                localTargetWatchedOverride = concurrentTargetOverride,
            )
            _state.value = committed
            if (targetChanged && shouldResolveTracks(committed)) resolveTracksFor(committed.playbackTargetRef)
            if (targetChanged && crossServerLookupRequested && aggregationActive) resolveCrossServerMatches()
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
     * 切换某一集的已看态（集卡片右上角按钮）。作用对象是该集自身 [episodeRef]，与详情播放目标已看
     * （[toggleWatched] 作用于 [playbackTargetRef]）相互独立。乐观本地更新该集 [EpisodeSummary.watchedState]
     * 的 [WatchStatus]，写回失败暴露到 [DetailsUiState.Content.watchedError]，不伪造成功。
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
                    // 乐观覆盖该集已看态；不伪造 WatchedState（缺 userId），与 localTargetWatchedOverride 同思路，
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

    /**
     * @param generation 本次加载意图的代号（见 [startLoad]）。每个提交点前先核对，旧代不提交。
     * @param preserveOnError 手动刷新（forceRefresh）/ 携脏重读传入当前 Content：重读失败时保留旧内容
     *   仅清 isRefreshing（ADR-0041 §4.5），而非覆盖为整页 Error。为 null（首次加载 / retry）时失败即 Error。
     */
    private suspend fun load(
        generation: Long,
        preserveOnError: DetailsUiState.Content? = null,
        renegotiateTracks: Boolean = false,
    ) {
        fun isCurrent(): Boolean = generation == loadGeneration

        if (preserveOnError == null) {
            _state.value = DetailsUiState.Loading
            // cache-first 首屏，两级：
            // 1. 整份详情缓存（ADR-0056）——命中则**整页**（含季 / 集 rail / 演职人员 / 章节 /
            //    外部链接）首帧即可见，这是「第二次及以后进入」的正常路径。
            // 2. 条目摘要缓存（ADR-0053）——只有上半页。详情缓存未命中时的退路：条目摘要来自列表快照，
            //    所以「刚在列表里点进来但从没打开过这一条」也能垫出 hero + 元信息。
            // 两级都未命中就照旧停在 Loading，不伪造内容。
            // 顺序不能反：详情是摘要的严格超集，先画摘要再画详情等于白渲染一帧、且让下半页多闪一次。
            if (!commitCachedDetail(generation)) {
                commitCachedSummary(generation)
            }
        }
        val rawDetail = when (val result = mediaRepo.details(ref)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> {
                if (!isCurrent()) return
                // 缓存态（摘要或整份详情）都算「已有内容」：回源失败时保留它，比把已经画出来的
                // 页面换成整页错误更接近事实（错误经 retry 重来）。
                // **必须同时放行 CachedDetail**（ADR-0056）：它比摘要完整，若只认 CachedSummary，
                // 断网时反而是「整页缓存」被丢掉、「半页缓存」被留下，越好的缓存越吃亏。
                val fallback = preserveOnError ?: (_state.value as? DetailsUiState.Content)
                    ?.takeIf { it.provenance.isFromCache }
                _state.value = fallback?.copy(isRefreshing = false)
                    ?: DetailsUiState.Error(result.error.message)
                return
            }
        }
        if (!isCurrent()) return
        // 流派点击导航需要 libraryId。Emby ParentId 可能缺失或只是子文件夹（ADR-0035）；
        // 缺失时走 resolveItemLibraryId（缓存 + 祖先链）补顶层库，供 hero 流派链构造 MediaList。
        val detail = rawDetail.withResolvedLibraryId()
        if (!isCurrent()) return

        // 选轨轴的七个字段由 [projectContent] 从当前 Content 继承（ADR-0058）：详情刷新不得把
        // 胶囊已经算出来的真值抹回占位。目标真的变了才由它清空。
        val previous = _state.value as? DetailsUiState.Content
        val content = projectContent(detail, DetailProvenance.Server, inheritTracksFrom = previous)
        _state.value = content

        // 选轨：目标未变且已在解析 / 已解析完时不重来。详情缓存命中的路径（ADR-0056）已经用同一个
        // 目标发起过一次，若此处无条件重启，那次会被 cancel 掉、白等一轮——而它本是该路径的收益之一。
        // 判据必须读**继承后**的 content 而非抹平后的 state（ADR-0058）：读抹平后的值会让
        // `tracks == null` 恒成立，这道门只剩「job 还活着」一条实际有效，于是 resolvePlayback 先返回时
        // 白发第二次请求。
        if (renegotiateTracks || shouldResolveTracks(content)) resolveTracksFor(content.playbackTargetRef)
        if (crossServerLookupRequested && aggregationActive) resolveCrossServerMatches()
    }

    /**
     * 把一份完整 [MediaDetail] 投影成 `Content`。[load] 与 [commitCachedDetail] 共用，
     * 保证「缓存画出来的页」与「服务器画出来的页」逐字段同构——两处各写一遍必然渐渐走偏。
     *
     * @param inheritTracksFrom 非 null 时，从这份 `Content` 继承**选轨轴**的七个字段（ADR-0058）。
     *   选轨轴（[resolveTracksFor] / [commitCachedTracks] / [applyResolvedTracks]）是与加载轴并行的
     *   独立生命周期，那七个字段归它所有。加载轴每次提交都从默认值重建，等于把选轨已经算出来的结果
     *   抹平一次——即使详情内容逐字节相同，胶囊也会从真值退回三段占位。
     *
     *   继承的前提是**播放目标没变**：`playbackTargetRef` 一致才谈得上「同一次协商的结果仍然有效」。
     *   目标变了（切季切集、缓存陈旧导致续播集不同、变成 null）则照旧清空并由调用方重新解析——
     *   继承一份属于别的集的轨道，比多转一圈严重得多。
     */
    private fun projectContent(
        detail: MediaDetail,
        provenance: DetailProvenance,
        inheritTracksFrom: DetailsUiState.Content? = null,
        preserveSelectionFrom: DetailsUiState.Content? = null,
        preserveCrossServerFrom: DetailsUiState.Content? = null,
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
            provenance = provenance,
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
     * 用整份详情缓存提交首屏（ADR-0056）。返回 true = 已提交，调用方据此跳过摘要那一级。
     *
     * 与 [commitCachedSummary] 的差别不只是字段多：这里拿到的是**完整**详情，所以
     * 季 / 集 rail / 演职人员 / 章节 / 外部链接首帧即可见，且播放目标此刻就能定下来
     * （摘要没有集列表，剧集的续播目标只能等真详情）。因此这里**会**发起选轨——它比
     * `details()` 早整整一个往返（剧集是三个串行请求），选轨胶囊与媒体信息栏随之提前就位。
     *
     * 跨服判同仍不在此发起：自 ADR-0055 起它只由用户点击触发。
     */
    private suspend fun commitCachedDetail(generation: Long): Boolean {
        val source = cachedMediaSummarySource ?: return false
        val detail = when (val result = source.cachedDetail(ref)) {
            is DomainResult.Success -> result.value
            // 未命中 / payload 版本不认 / 解不出来 = 本地没有可信内容，不是要暴露的错误：真详情马上就来。
            is DomainResult.Failure -> return false
        }
        if (generation != loadGeneration) return false
        // 只在页面还是 Loading 时提交。真详情已经抢先到达（缓存读慢于网络）时不得倒退。
        if (_state.value !is DetailsUiState.Loading) return false
        val content = projectContent(detail, DetailProvenance.CachedDetail)
        _state.value = content
        resolveTracksFor(content.playbackTargetRef)
        return true
    }

    /**
     * 用本地缓存的条目摘要提交摘要态首屏（ADR-0053）。零网络：无缓存源、未命中、行损坏都直接返回，
     * 页面停在 [DetailsUiState.Loading]，与本轮改动前完全一致。
     *
     * 这里**不启动**任何下游异步任务（选轨、跨服判同）：
     * - 选轨要的 `playbackUseCase.resolvePlayback` 是网络请求，等真详情到达后由既有逻辑统一发起；
     *   摘要态只把选轨器置 Loading，使胶囊从首帧就在原位显示加载相位、不做「凭空出现」的弹入。
     * - 跨服判同自 ADR-0055 起只由用户点击触发，摘要态照 [initialCrossServerState] 落 `Idle`。
     *   摘要没有 `externalIds`，所以即便用户在摘要态就点了按钮，也得等真详情——那一步由
     *   [findSameMediaAcrossServers] 记下 [crossServerLookupRequested]、由 [load] 在真详情到达后接上。
     */
    private suspend fun commitCachedSummary(generation: Long) {
        val source = cachedMediaSummarySource ?: return
        val summary = when (val result = source.cachedSummary(ref)) {
            is DomainResult.Success -> result.value
            // 未命中 / 行损坏 = 本地确实没有可信内容，不是需要暴露的错误：真详情马上就来。
            is DomainResult.Failure -> return
        }
        if (generation != loadGeneration) return
        // 只在页面还是 Loading 时提交。真详情已经抢先到达（缓存读慢于网络）时不得倒退。
        if (_state.value !is DetailsUiState.Loading) return
        val detail = summary.toSummaryDetail()
        _state.value = DetailsUiState.Content(
            detail = detail,
            overview = detail.overview,
            // 摘要没有集列表：影片/单集的播放目标就是自身，剧集则未知（见 summaryPlaybackButtonState）。
            playbackTargetRef = detail.ref.takeIf {
                detail.type == MediaType.Movie || detail.type == MediaType.Episode
            },
            playbackButton = detail.summaryPlaybackButtonState(),
            trackPreviewState = TrackPreviewState.Loading,
            crossServer = initialCrossServerState(),
            provenance = DetailProvenance.CachedSummary,
        )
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
        crossServerPartitionRetryJobs.values.forEach(Job::cancel)
        crossServerPartitionRetryJobs.clear()
        crossServerPartitionRetryTokens.clear()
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
        val retryToken = beginCrossServerPartitionRetry(key)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val useCase = findSameMediaAcrossServersUseCase ?: return@launch
            val result = retryContentLoad(
                initialFailureCount = 1,
                isRetryableFailure = { it.hasRetryableContentFailure() },
            ) {
                useCase.findSameMediaPartition(detail, server)
            }
            if (isCurrentCrossServerPartitionRetry(key, retryToken)) {
                replaceCrossServerPartitionIfCurrent(generation, detail, result)
            }
            finishCrossServerPartitionRetry(key, retryToken)
        }
        crossServerPartitionRetryJobs[key] = job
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
        val previousMatches = ready.matches.map { it.ref }
        val updated = ready.partitioned.replacePartition(partition)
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
    }

    private fun isCurrentCrossServerRequest(generation: Long): Boolean =
        aggregationActive && generation == crossServerMatchesGeneration

    private fun beginCrossServerPartitionRetry(key: String): Long {
        crossServerPartitionRetryJobs.remove(key)?.cancel()
        val token = ++crossServerPartitionRetrySequence
        crossServerPartitionRetryTokens[key] = token
        return token
    }

    private fun isCurrentCrossServerPartitionRetry(key: String, token: Long): Boolean =
        crossServerPartitionRetryTokens[key] == token

    private fun finishCrossServerPartitionRetry(key: String, token: Long) {
        if (crossServerPartitionRetryTokens[key] != token) return
        crossServerPartitionRetryTokens.remove(key)
        crossServerPartitionRetryJobs.remove(key)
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
        val sourceEpisodeRef = when (current.detail.type) {
            MediaType.Series -> current.selectedEpisodeRef ?: current.playbackTargetRef
            MediaType.Movie, MediaType.Episode -> current.playbackTargetRef ?: ref
            else -> null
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
     * 写回后本地乐观更新：用 [localTargetWatchedOverride] 标记当前播放目标的已看态。
     * 不伪造 domain watchedState——页面显示态与下次重新加载由服务器真实数据驱动。
     */
    private fun DetailsUiState.Content.withTargetWatched(watched: Boolean): DetailsUiState.Content {
        return copy(localTargetWatchedOverride = watched)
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
}

private fun ServerPartitioned<MediaMatch>.successMatches(): List<MediaMatch> =
    partitions.flatMap { partition ->
        if (partition.status == PartitionStatus.Success) partition.items else emptyList()
    }
