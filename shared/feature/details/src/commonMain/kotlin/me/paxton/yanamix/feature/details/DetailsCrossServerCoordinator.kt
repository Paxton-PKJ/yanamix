package me.paxton.yanamix.feature.details

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.aggregation.EvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.FindSameMediaAcrossServersUseCase
import me.paxton.yanamix.data.aggregation.ServerPartitionUpdate
import me.paxton.yanamix.data.retry.PartitionRetryTracker
import me.paxton.yanamix.data.retry.retryContentLoad
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.aggregation.replacePartition
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.retry.hasRetryableContentFailure
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource

/**
 * 详情页跨服匹配与单集质量评估协调器（ADR-0042 surface 4 / ADR-0055）。
 *
 * 独占跨服查找任务（[crossServerMatchesJob]）、分区重试追踪器（[crossServerPartitionRetries]）、
 * 代际计数（[crossServerMatchesGeneration]）、逐服单集评估任务与纪元（[crossServerEvaluationEpoch]），
 * 以及聚合总开关与推荐偏好观察。
 */
internal class DetailsCrossServerCoordinator(
    private val ref: MediaRef,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<DetailsUiState>,
    aggregationEnabled: Boolean = false,
    private val findSameMediaAcrossServersUseCase: FindSameMediaAcrossServersUseCase? = null,
    private val evaluateCrossServerEpisodeCopiesUseCase: EvaluateCrossServerEpisodeCopiesUseCase? = null,
    private val recommendationPreferences: StateFlow<CrossServerRecommendationPreferences>? = null,
    private val aggregationEnabledState: StateFlow<Boolean>? = null,
) {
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
     */
    private var crossServerLookupRequested: Boolean = false
    private val crossServerPartitionRetries = PartitionRetryTracker<String>()

    private var aggregationActive = aggregationEnabledState?.value ?: aggregationEnabled

    private var currentRecommendationPreferences =
        recommendationPreferences?.value ?: CrossServerRecommendationPreferences()

    fun start() {
        scope.launch { observeRecommendationPreferences() }
        scope.launch { observeAggregationEnabled() }
    }

    /**
     * 提交一份新 `Content` 时卡片区的初始状态（ADR-0055）。
     *
     * 聚合关 ⇒ [CrossServerMatchState.Hidden]（整栏不渲染，唯一隐藏入口，不变）。
     * 聚合开但用户本次访问还没要过 ⇒ [CrossServerMatchState.Idle]，渲染查找按钮、**不发任何请求**。
     * 已经要过（[crossServerLookupRequested]）⇒ [CrossServerMatchState.Loading]，由调用方紧接着发起查找，
     * 使手动刷新不丢结果。
     */
    fun initialCrossServerState(): CrossServerMatchState = when {
        !aggregationActive -> CrossServerMatchState.Hidden
        crossServerLookupRequested -> CrossServerMatchState.Loading
        else -> CrossServerMatchState.Idle
    }

    fun maybeResumeCrossServerLookup(content: DetailsUiState.Content) {
        if (crossServerLookupRequested &&
            aggregationActive &&
            content.crossServer == CrossServerMatchState.Loading &&
            crossServerMatchesJob?.isActive != true
        ) {
            resolveCrossServerMatches()
        }
    }

    /**
     * 用户点击「在其他服务器上查找」（ADR-0055）。这是卡片区扇出的**唯一**自动触发替代入口：
     * 一次点击要 `externalIds` + 每台参与聚合服务器各一次搜索，改为显式触发后进详情页不再为它等待。
     *
     * 幂等：已在查找中（[CrossServerMatchState.Loading]）或已有结果（[CrossServerMatchState.Ready]）时
     * 直接返回，避免连点重复扇出。[CrossServerMatchState.Error] 允许再点一次即重试。
     */
    fun findSameMediaAcrossServers() {
        val current = state.value as? DetailsUiState.Content ?: return
        if (!aggregationActive) return
        when (current.crossServer) {
            CrossServerMatchState.Idle, is CrossServerMatchState.Error -> Unit
            CrossServerMatchState.Hidden, CrossServerMatchState.Loading, is CrossServerMatchState.Ready -> return
        }
        crossServerLookupRequested = true
        state.value = current.copy(crossServer = CrossServerMatchState.Loading)
        resolveCrossServerMatches()
    }

    fun retryCrossServerPartition(server: ServerProfile) {
        val current = state.value as? DetailsUiState.Content ?: return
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

    fun cancelEpisodeEvaluations() {
        crossServerEpisodeEvaluationJob?.cancel()
        crossServerEpisodeEvaluationJob = null
        crossServerServerEvaluationJobs.values.forEach { it.cancel() }
        crossServerServerEvaluationJobs.clear()
        crossServerEvaluatedCandidates.clear()
        crossServerCheckingKeys.clear()
        crossServerEvaluationEpoch = null
    }

    /**
     * 在既有 series matches 上评估当前比较集。用户显式选集使用 selectedEpisodeRef；未显式选集时
     * 使用详情页既有 playbackTargetRef。评估只更新 crossServer display state，不读取或写入播放选择。
     */
    fun resolveEpisodeForCurrentTarget() {
        val current = state.value as? DetailsUiState.Content ?: return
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
            state.value = current.copy(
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
        state.value = current.copy(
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
            val latest = state.value as? DetailsUiState.Content ?: return@launch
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
            state.value = latest.copy(
                crossServer = latestReady.copy(episodeEvaluation = evaluationState),
            )
        }
    }

    private suspend fun observeRecommendationPreferences() {
        recommendationPreferences?.collect { preferences ->
            currentRecommendationPreferences = preferences
            val useCase = evaluateCrossServerEpisodeCopiesUseCase ?: return@collect
            val current = state.value as? DetailsUiState.Content ?: return@collect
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
            state.value = current.copy(
                crossServer = ready.copy(episodeEvaluation = nextEvaluation),
            )
        }
    }

    private suspend fun observeAggregationEnabled() {
        aggregationEnabledState?.collect { enabled ->
            if (enabled == aggregationActive) return@collect
            aggregationActive = enabled
            val current = state.value as? DetailsUiState.Content ?: return@collect
            if (!enabled) {
                crossServerMatchesJob?.cancel()
                cancelEpisodeEvaluations()
                crossServerPartitionRetries.cancelAll()
                crossServerMatchesGeneration++
                state.value = current.copy(crossServer = CrossServerMatchState.Hidden)
            } else {
                // 总开关重新打开：回到 Idle 等用户点按钮（ADR-0055），除非本次访问已经要过一次查找——
                // 那种情况下直接续上，不让用户为同一份结果点第二次。
                state.value = current.copy(crossServer = initialCrossServerState())
                if (crossServerLookupRequested) resolveCrossServerMatches()
            }
        }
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
        cancelEpisodeEvaluations()
        crossServerPartitionRetries.cancelAll()
        val generation = ++crossServerMatchesGeneration
        crossServerMatchesJob = scope.launch {
            useCase.findSameMedia(currentDetail = (state.value as? DetailsUiState.Content)?.detail ?: return@launch)
                .collect { result ->
                    if (!isCurrentCrossServerRequest(generation)) return@collect
                    when (result) {
                        is DomainResult.Failure -> {
                            state.value = (state.value as? DetailsUiState.Content)?.copy(
                                crossServer = CrossServerMatchState.Error(result.error.message),
                            ) ?: return@collect
                        }
                        is DomainResult.Success -> when (val update = result.value) {
                            is ServerPartitionUpdate.Initialized -> {
                                val participatingCount = update.value.partitions.count {
                                    it.server.participatesInAggregation
                                }
                                val current = state.value as? DetailsUiState.Content ?: return@collect
                                state.value = current.copy(
                                    crossServer = CrossServerMatchState.Ready(
                                        partitioned = update.value,
                                        singleServerFallback = participatingCount < 2,
                                    ),
                                )
                                resolveEpisodeForCurrentTarget()
                            }
                            is ServerPartitionUpdate.Updated -> {
                                handleCrossServerPartitionUpdate(
                                    generation = generation,
                                    detail = (state.value as? DetailsUiState.Content)?.detail ?: return@collect,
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
        server: ServerProfile,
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
        val current = state.value as? DetailsUiState.Content ?: return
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
            state.value = current.copy(crossServer = nextReady)
            if (nextReady.episodeEvaluation == CrossServerEpisodeEvaluationState.NotApplicable) {
                resolveEpisodeForCurrentTarget()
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
        state.value = current.copy(
            crossServer = ready.copy(
                partitioned = updated,
                episodeEvaluation = nextEvaluation,
            ),
        )
        if (partition.status == PartitionStatus.Success && newMatchRef != null) {
            resolveEpisodeForCurrentTarget()
        }
    }

    private fun isCurrentCrossServerRequest(generation: Long): Boolean =
        aggregationActive && generation == crossServerMatchesGeneration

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

    private fun resolveCrossServerEpisodeIncrementally(
        current: DetailsUiState.Content,
        ready: CrossServerMatchState.Ready,
        useCase: EvaluateCrossServerEpisodeCopiesUseCase,
        sourceEpisodeRef: MediaRef?,
    ) {
        if (sourceEpisodeRef == null) {
            cancelEpisodeEvaluations()
            state.value = current.copy(
                crossServer = ready.copy(episodeEvaluation = CrossServerEpisodeEvaluationState.NotApplicable),
            )
            return
        }
        val generation = crossServerMatchesGeneration
        val epoch = CrossServerEvaluationEpoch(generation, sourceEpisodeRef)
        if (crossServerEvaluationEpoch != epoch) {
            cancelEpisodeEvaluations()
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
                val latest = state.value as? DetailsUiState.Content ?: return@launch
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
                        state.value = latest.copy(
                            crossServer = latestReady.copy(episodeEvaluation = nextEvaluation),
                        )
                    }
                    is DomainResult.Failure -> {
                        crossServerServerEvaluationJobs.values.forEach { it.cancel() }
                        crossServerServerEvaluationJobs.clear()
                        crossServerCheckingKeys.clear()
                        crossServerEvaluatedCandidates.clear()
                        val sourceEpisode = latest.detail.episodes.firstOrNull { it.id == sourceEpisodeRef.mediaId }
                        state.value = latest.copy(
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
            state.value = current.copy(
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
