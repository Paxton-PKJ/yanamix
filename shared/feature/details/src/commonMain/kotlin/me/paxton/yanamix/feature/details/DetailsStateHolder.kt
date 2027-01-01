package me.paxton.yanamix.feature.details

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.aggregation.EvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.FindSameMediaAcrossServersUseCase
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.playback.CachedPlaybackTracksSource
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.data.sync.FailedOperationsStore
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences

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

    // request-ownership.md：四个主加载意图统一取消上一个 [loadJob]。P2b 后 repository/cache 都以 Flow
    // 持续发射；取消收集即撤销旧意图的全部提交机会，不再给每次发射并列维护第二套 generation 检查。
    private var loadJob: Job? = null

    private val crossServerCoordinator = DetailsCrossServerCoordinator(
        ref = ref,
        scope = scope,
        state = _state,
        aggregationEnabled = aggregationEnabled,
        findSameMediaAcrossServersUseCase = findSameMediaAcrossServersUseCase,
        evaluateCrossServerEpisodeCopiesUseCase = evaluateCrossServerEpisodeCopiesUseCase,
        recommendationPreferences = recommendationPreferences,
        aggregationEnabledState = aggregationEnabledState,
    )

    private val trackSelectionCoordinator = DetailsTrackSelectionCoordinator(
        ref = ref,
        scope = scope,
        playbackUseCase = playbackUseCase,
        trackSelectionRepository = trackSelectionRepository,
        cachedPlaybackTracksSource = cachedPlaybackTracksSource,
        state = _state,
        onTrackContextChanged = { crossServerCoordinator.resolveEpisodeForCurrentTarget() },
    )

    private val userDataMutator = DetailsUserDataMutator(
        ref = ref,
        scope = scope,
        mediaRepo = mediaRepo,
        mediaUserDataUseCase = mediaUserDataUseCase,
        pendingOperationStore = pendingOperationStore,
        state = _state,
    )

    init {
        startLoad()
        trackSelectionCoordinator.start()
        crossServerCoordinator.start()
        observeDataChanges()
        userDataMutator.start()
    }

    fun retryFailed(operationId: Long) = userDataMutator.retryFailed(operationId)

    fun discardFailed(operationId: Long) = userDataMutator.discardFailed(operationId)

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
        val refreshing = current.copy(isRefreshing = true)
        _state.value = refreshing
        startLoad(preserveOnError = refreshing)
    }

    fun retry() {
        startLoad()
    }

    /**
     * 重新触发当前播放目标的音轨/字幕轨解析，用于 [DetailsUiState.Content.tracksError] 的重试入口。
     */
    fun retryTracks() {
        val current = _state.value as? DetailsUiState.Content ?: return
        val targetRef = current.playbackTargetRef ?: return
        _state.value = current.copy(
            trackPreviewState = TrackPreviewState.Loading,
            tracksError = null,
        )
        trackSelectionCoordinator.resolveTracksFor(targetRef)
    }

    fun findSameMediaAcrossServers() = crossServerCoordinator.findSameMediaAcrossServers()

    fun retryCrossServerPartition(server: ServerProfile) =
        crossServerCoordinator.retryCrossServerPartition(server)

    /**
     * 手动刷新（ADR-0043）。详情为实时端点，无条件重读服务器真实数据。
     * Content 态下先置 [DetailsUiState.Content.isRefreshing]，重读期间保留当前内容不闪 Loading；
     * 失败保留旧内容仅清 isRefreshing（沿用 ADR-0041 §4.5，不覆盖 Error、不伪造成功）。
     * 非 Content 态（Loading/Error）退化为整页 [load]。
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
        crossServerCoordinator.cancelEpisodeEvaluations()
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
        trackSelectionCoordinator.resolveTracksFor(targetRef)
        crossServerCoordinator.resolveEpisodeForCurrentTarget()
    }

    fun selectEpisode(episodeRef: MediaRef) {
        val current = _state.value as? DetailsUiState.Content ?: return
        val episode = current.detail.episodes.firstOrNull { it.id == episodeRef.mediaId } ?: return
        val episodes = current.detail.episodesForSeason(episode.seasonNumber)
        crossServerCoordinator.cancelEpisodeEvaluations()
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
        trackSelectionCoordinator.resolveTracksFor(episodeRef)
        crossServerCoordinator.resolveEpisodeForCurrentTarget()
    }

    fun toggleFavorite() = userDataMutator.toggleFavorite()

    fun clearFavoriteError() = userDataMutator.clearFavoriteError()

    fun toggleWatched() = userDataMutator.toggleWatched()

    fun clearWatchedError() = userDataMutator.clearWatchedError()

    fun toggleSeasonFavorite(seasonId: MediaId) = userDataMutator.toggleSeasonFavorite(seasonId)

    fun toggleSeasonWatched(seasonId: MediaId) = userDataMutator.toggleSeasonWatched(seasonId)

    fun toggleEpisodeFavorite(episodeRef: MediaRef) = userDataMutator.toggleEpisodeFavorite(episodeRef)

    fun isEpisodeWatched(episode: EpisodeSummary): Boolean = userDataMutator.isEpisodeWatched(episode)

    fun toggleEpisodeWatched(episodeRef: MediaRef) = userDataMutator.toggleEpisodeWatched(episodeRef)

    fun selectAudioTrack(trackId: String?) = trackSelectionCoordinator.selectAudioTrack(trackId)

    fun selectSubtitleTrack(trackId: String?) = trackSelectionCoordinator.selectSubtitleTrack(trackId)

    fun selectVideoTrack(trackId: String?) = trackSelectionCoordinator.selectVideoTrack(trackId)

    fun selectSource(sourceId: String?) = trackSelectionCoordinator.selectSource(sourceId)

    /** 主详情 Resource 与摘要 Resource 持续合流；完整详情始终压过摘要，与两者到达顺序无关。 */
    private suspend fun load(
        preserveOnError: DetailsUiState.Content? = null,
        renegotiateTracks: Boolean = false,
    ) {
        var activePreserveOnError = preserveOnError
        var renegotiateOnNextTerminalDetail = renegotiateTracks
        if (preserveOnError == null) {
            crossServerCoordinator.cancelEpisodeEvaluations()
            _state.value = DetailsUiState.Loading
        }
        val missingSummary = Resource<MediaItem>(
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
        summaryResource: Resource<MediaItem>,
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
                crossServerCoordinator.cancelEpisodeEvaluations()
            }
            userDataMutator.refreshFailedOperations()
            if (renegotiateTracks || trackSelectionCoordinator.shouldResolveTracks(content)) {
                trackSelectionCoordinator.resolveTracksFor(content.playbackTargetRef)
            }
            crossServerCoordinator.maybeResumeCrossServerLookup(content)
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
                crossServer = crossServerCoordinator.initialCrossServerState(),
                localDetailWatchedOverride = previous
                    ?.takeIf { it.detail.ref == detail.ref }
                    ?.localDetailWatchedOverride
                    ?.takeIf { !detail.confirmsDetailWatched(it) },
                hasFullDetailFields = false,
            )
            userDataMutator.refreshFailedOperations()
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
        val inherited = inheritTracksFrom?.takeIf { targetRef != null && it.playbackTargetRef == targetRef }
        val seasonWatchedOverrides = (inheritTracksFrom?.seasonWatchedOverrides
            ?: preserveSelectionFrom?.seasonWatchedOverrides.orEmpty())
            .filterKeys { seasonId -> detail.seasons.any { it.id == seasonId } }
            .filter { (seasonId, localValue) ->
                val confirmedValue = detail.seasons.first { it.id == seasonId }
                    .watchedState?.status == WatchStatus.Watched
                confirmedValue != localValue
            }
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
            tracks = inherited?.tracks,
            sources = inherited?.sources ?: emptyList(),
            cachedSources = inherited?.cachedSources ?: emptyList(),
            selectedTracks = inherited?.selectedTracks ?: UserTrackSelection(),
            persistedTrackSelection = inherited?.persistedTrackSelection,
            tracksError = inherited?.tracksError,
            seasonWatchedOverrides = seasonWatchedOverrides,
            localDetailWatchedOverride = detailWatchedOverride,
            trackPreviewState = inherited?.trackPreviewState
                ?: if (targetRef == null) TrackPreviewState.Idle else TrackPreviewState.Loading,
            crossServer = preserveCrossServerFrom
                ?.takeIf { it.playbackTargetRef == targetRef }
                ?.crossServer
                ?: crossServerCoordinator.initialCrossServerState(),
            hasFullDetailFields = hasFullDetailFields,
        )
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
                watchedState.status != WatchStatus.Watched
        }

    private data class InitialPlaybackTarget(
        val playbackTargetRef: MediaRef?,
        val selectedEpisodeRef: MediaRef?,
    )
}
