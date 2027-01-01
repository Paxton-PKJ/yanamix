package me.paxton.yanamix.feature.details

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.sync.FailedOperationsStore
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.repository.MediaRepository

/**
 * 详情页用户数据变更与失败写队列协调器（ADR-0047）。
 *
 * 独占收藏 / 已看乐观更新、变更版本表、[seasonWatchedJob]，以及 [FailedOperationsStore] 的观察、重试与丢弃。
 */
internal class DetailsUserDataMutator(
    private val ref: MediaRef,
    private val scope: CoroutineScope,
    private val mediaRepo: MediaRepository,
    private val mediaUserDataUseCase: MediaUserDataUseCase,
    private val pendingOperationStore: FailedOperationsStore? = null,
    private val state: MutableStateFlow<DetailsUiState>,
) {
    private var seasonWatchedJob: Job? = null
    private var favoriteMutationSequence: Long = 0L
    private val favoriteMutationVersions = mutableMapOf<MediaId?, Long>()
    private var watchedMutationSequence: Long = 0L
    private val watchedMutationVersions = mutableMapOf<MediaId, Long>()

    fun start() {
        val store = pendingOperationStore ?: return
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

    suspend fun refreshFailedOperations() {
        val store = pendingOperationStore ?: return
        refreshFailedOperations(store)
    }

    private suspend fun refreshFailedOperations(store: FailedOperationsStore) {
        if (state.value !is DetailsUiState.Content) return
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
        val current = state.value as? DetailsUiState.Content ?: return
        when (result) {
            is DomainResult.Success -> {
                val mediaIds = buildSet {
                    add(ref.mediaId.value)
                    current.detail.seasons.forEach { add(it.id.value) }
                    current.detail.episodes.forEach { add(it.id.value) }
                }
                val failed = result.value.filter { it.serverId == ref.serverId.value && it.entityId in mediaIds }
                if (current.failedOperations != failed || current.failedOperationsError != null) {
                    state.value = current.copy(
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
        val current = state.value as? DetailsUiState.Content
        if (current?.failedOperationsError != null) {
            state.value = current.copy(failedOperationsError = null)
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
        val current = state.value as? DetailsUiState.Content ?: return
        if (current.failedOperationsError != error) {
            state.value = current.copy(failedOperationsError = error)
        }
    }

    fun toggleFavorite() {
        val current = state.value as? DetailsUiState.Content ?: return
        val newFavorite = !current.detail.isFavorite
        scope.launch {
            when (val result = mediaRepo.setFavorite(ref, newFavorite)) {
                is DomainResult.Success -> {
                    val latest = state.value as? DetailsUiState.Content ?: return@launch
                    favoriteMutationVersions[null] = ++favoriteMutationSequence
                    state.value = latest.copy(detail = latest.detail.copy(isFavorite = newFavorite))
                }
                is DomainResult.Failure -> {
                    val latest = state.value as? DetailsUiState.Content ?: return@launch
                    state.value = latest.copy(favoriteError = result.error.message)
                }
            }
        }
    }

    fun clearFavoriteError() {
        val current = state.value
        if (current is DetailsUiState.Content && current.favoriteError != null) {
            state.value = current.copy(favoriteError = null)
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
        val current = state.value as? DetailsUiState.Content ?: return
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
                    val latest = state.value as? DetailsUiState.Content ?: return@launch
                    watchedMutationVersions[detailRef.mediaId] = ++watchedMutationSequence
                    state.value = latest.withDetailWatched(!currentlyWatched)
                }
                is DomainResult.Failure -> {
                    val latest = state.value as? DetailsUiState.Content ?: return@launch
                    state.value = latest.copy(watchedError = result.error.message)
                }
            }
        }
    }

    fun clearWatchedError() {
        val current = state.value
        if (current is DetailsUiState.Content &&
            (current.watchedError != null || current.seasonWatchedRefreshError != null)
        ) {
            state.value = current.copy(watchedError = null, seasonWatchedRefreshError = null)
        }
    }

    fun toggleSeasonFavorite(seasonId: MediaId) {
        val current = state.value as? DetailsUiState.Content ?: return
        val season = current.detail.seasons.firstOrNull { it.id == seasonId } ?: return
        val newFavorite = !season.isFavorite
        val seasonRef = MediaRef(ref.serverId, seasonId)
        scope.launch {
            when (val result = mediaRepo.setFavorite(seasonRef, newFavorite)) {
                is DomainResult.Success -> {
                    val latest = state.value as? DetailsUiState.Content ?: return@launch
                    favoriteMutationVersions[seasonId] = ++favoriteMutationSequence
                    state.value = latest.updateSeason(seasonId) { it.copy(isFavorite = newFavorite) }
                }
                is DomainResult.Failure -> {
                    val latest = state.value as? DetailsUiState.Content ?: return@launch
                    state.value = latest.copy(favoriteError = result.error.message)
                }
            }
        }
    }

    fun toggleSeasonWatched(seasonId: MediaId) {
        val current = state.value as? DetailsUiState.Content ?: return
        if (current.isRefreshing || seasonWatchedJob?.isActive == true || current.seasonWatchedInFlightId != null) return
        val season = current.detail.seasons.firstOrNull { it.id == seasonId } ?: return
        val currentlyWatched = current.seasonWatched(season)
        val seasonRef = MediaRef(ref.serverId, seasonId)
        state.value = current.copy(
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
                val latest = state.value as? DetailsUiState.Content ?: return@launch
                state.value = latest.copy(
                    watchedError = writeResult.error.message,
                    seasonWatchedInFlightId = null,
                )
                return@launch
            }

            val latest = state.value as? DetailsUiState.Content ?: return@launch
            watchedMutationVersions[seasonId] = ++watchedMutationSequence
            state.value = latest.copy(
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
        val current = state.value as? DetailsUiState.Content ?: return
        val episode = current.detail.episodes.firstOrNull { it.id == episodeRef.mediaId } ?: return
        val newFavorite = !episode.isFavorite
        scope.launch {
            when (val result = mediaRepo.setFavorite(episodeRef, newFavorite)) {
                is DomainResult.Success -> {
                    val latest = state.value as? DetailsUiState.Content ?: return@launch
                    favoriteMutationVersions[episodeRef.mediaId] = ++favoriteMutationSequence
                    state.value = latest.updateEpisode(episodeRef.mediaId) { it.copy(isFavorite = newFavorite) }
                }
                is DomainResult.Failure -> {
                    val latest = state.value as? DetailsUiState.Content ?: return@launch
                    state.value = latest.copy(favoriteError = result.error.message)
                }
            }
        }
    }

    /** 集卡片当前已看态：优先取乐观覆盖 [DetailsUiState.Content.episodeWatchedOverrides]，否则以该集 watchedState 为准。 */
    fun isEpisodeWatched(episode: EpisodeSummary): Boolean {
        val current = state.value as? DetailsUiState.Content ?: return false
        return current.episodeWatched(episode)
    }

    /**
     * 切换某一集的已看态（集卡片右上角按钮）。作用对象是该集自身 [episodeRef]，与详情主体已看
     * （[toggleWatched] 作用于 [MediaDetail.ref]）相互独立：本方法不改主体状态，主按钮也不改集。
     * 乐观本地更新该集 [EpisodeSummary.watchedState] 的 [WatchStatus]，
     * 写回失败暴露到 [DetailsUiState.Content.watchedError]，不伪造成功。
     */
    fun toggleEpisodeWatched(episodeRef: MediaRef) {
        val current = state.value as? DetailsUiState.Content ?: return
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
                    (state.value as? DetailsUiState.Content)?.let { latest ->
                        watchedMutationVersions[episodeRef.mediaId] = ++watchedMutationSequence
                        state.value = latest.copy(
                            episodeWatchedOverrides = latest.episodeWatchedOverrides +
                                (episodeRef.mediaId to !currentlyWatched),
                        )
                    }
                is DomainResult.Failure -> {
                    val latest = state.value as? DetailsUiState.Content ?: return@launch
                    state.value = latest.copy(watchedError = result.error.message)
                }
            }
        }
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
     * 乐观更新某一集（[mediaId]）的字段，同步 `detail.episodes` 与 `seasonEpisodes` 两处副本，
     * 保证集卡片（读 seasonEpisodes）与后续季切换（读 detail.episodes）看到一致的即时态。
     */
    private fun DetailsUiState.Content.updateEpisode(
        mediaId: MediaId,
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
}

/**
 * 这份详情资源是否已经确认了主体已看覆盖 [override]：`watchedState` 非 null 且其布尔语义
 * （`status == Watched`）与该覆盖一致。`watchedState == null` 一律答「未确认」——页面显示 false
 * 不等于资源确认了 Unwatched（ADR-0047 §7）；[WatchStatus.InProgress] 按未看语义参与比较，
 * 不伪造 [me.paxton.yanamix.domain.playback.WatchedState]。
 */
internal fun MediaDetail.confirmsDetailWatched(override: Boolean): Boolean {
    val status = watchedState?.status ?: return false
    return (status == WatchStatus.Watched) == override
}
