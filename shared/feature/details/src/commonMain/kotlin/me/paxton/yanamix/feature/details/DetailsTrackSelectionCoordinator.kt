package me.paxton.yanamix.feature.details

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.playback.CachedPlaybackTracksSource
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.retry.RetrySpec
import me.paxton.yanamix.videoplayer.api.PlayerMedia

/**
 * 详情页选轨预览与持久化反向同步协调器（ADR-0056 / ADR-0057 / ADR-0058）。
 *
 * 独占 [activeTargetRef]、[resolveTracksJob]、缓存选轨预览读、[PlaybackUseCase] 协商，
 * 以及 [TrackSelectionRepository] 双向读写同步。
 */
internal class DetailsTrackSelectionCoordinator(
    private val ref: MediaRef,
    private val scope: CoroutineScope,
    private val playbackUseCase: PlaybackUseCase,
    private val trackSelectionRepository: TrackSelectionRepository,
    private val cachedPlaybackTracksSource: CachedPlaybackTracksSource? = null,
    private val state: MutableStateFlow<DetailsUiState>,
    private val onTrackContextChanged: () -> Unit,
) {
    // The playback target whose track selection this page reads/writes (resume episode for a series,
    // the item itself otherwise). The reverse-sync subscription follows it as the season changes.
    private val activeTargetRef = MutableStateFlow<MediaRef?>(null)

    // Cancels an in-flight track preview when the season changes again before it completes.
    private var resolveTracksJob: Job? = null

    fun start() {
        scope.launch { observeExternalSelectionChanges() }
    }

    /**
     * 该不该为 [content] 的播放目标发起选轨。已经在为**同一个**目标解析（或已解析出结果）时答 false。
     *
     * 这道门只为详情缓存路径而存在（ADR-0056）：那条路径在首屏就用缓存里的集列表定下了播放目标并发起
     * 选轨，随后真详情到达时若无条件重启，[resolveTracksFor] 会 cancel 掉那次在途请求，
     * 于是「选轨提前一个往返」这个收益被自己抹掉。目标变了（例如缓存陈旧、续播集已经不同）则照常重来。
     *
     * **参数取即将提交的 [content] 而不是读 `_state`**（ADR-0058）：调用点在加载轴提交之后，
     * 若在这里读 `_state`，读到的是那次提交的结果。
     */
    fun shouldResolveTracks(content: DetailsUiState.Content): Boolean {
        val targetRef = content.playbackTargetRef ?: return true
        if (activeTargetRef.value != targetRef) return true
        if (resolveTracksJob?.isActive == true) return false
        return content.tracks == null
    }

    fun resolveTracksFor(targetRef: MediaRef?) {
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
                            val current = state.value as? DetailsUiState.Content ?: return@launch
                            if (current.playbackTargetRef == targetRef) {
                                state.value = current.copy(
                                    tracks = null,
                                    sources = emptyList(),
                                    trackPreviewState = TrackPreviewState.Unavailable,
                                    tracksError = result.error.message,
                                )
                                onTrackContextChanged()
                            }
                            return@launch
                        }
                        delay(RetrySpec.delayFor(failureCount))
                        continue
                    }
                }
                val beforeResolve = state.value as? DetailsUiState.Content ?: return@launch
                if (beforeResolve.playbackTargetRef != targetRef) return@launch
                if (beforeResolve.persistedTrackSelection != persistedSelection) {
                    state.value = beforeResolve.copy(persistedTrackSelection = persistedSelection)
                }
                when (val result = playbackUseCase.resolvePlayback(targetRef)) {
                    is DomainResult.Success -> {
                        applyResolvedTracks(targetRef, result.value)
                        return@launch
                    }
                    is DomainResult.Failure -> {
                        failureCount++
                        if (failureCount >= RetrySpec.maxRetries) {
                            val current = state.value as? DetailsUiState.Content ?: return@launch
                            if (current.playbackTargetRef == targetRef) {
                                state.value = current.copy(
                                    tracks = null,
                                    sources = emptyList(),
                                    trackPreviewState = TrackPreviewState.Unavailable,
                                    tracksError = result.error.message,
                                )
                                onTrackContextChanged()
                            }
                            return@launch
                        }
                        delay(RetrySpec.delayFor(failureCount))
                    }
                }
            }
        }
    }

    fun selectAudioTrack(trackId: String?) = updateSelection { it.copy(audioTrackId = trackId) }

    fun selectSubtitleTrack(trackId: String?) = updateSelection { it.copy(subtitleTrackId = trackId) }

    fun selectVideoTrack(trackId: String?) = updateSelection { it.copy(videoTrackId = trackId) }

    fun selectSource(sourceId: String?) = updateSelection { it.copy(preferredSourceId = sourceId) }

    private fun updateSelection(transform: (UserTrackSelection) -> UserTrackSelection) {
        val current = state.value as? DetailsUiState.Content ?: return
        val updated = transform(current.selectedTracks)
        state.value = current.copy(selectedTracks = updated)
        // Persist against the actual playback target (resume episode for a series, the item itself for
        // a movie/episode). prepare() reads the selection by the same target ref; writing it to the
        // details `ref` would store a series-level key the player never reads back.
        val persistRef = current.playbackTargetRef ?: ref
        scope.launch { trackSelectionRepository.set(persistRef, updated) }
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
                val current = state.value as? DetailsUiState.Content ?: return@collect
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
                    state.value = current.copy(
                        selectedTracks = merged,
                        persistedTrackSelection = stored,
                    )
                    if (stored != current.persistedTrackSelection) {
                        onTrackContextChanged()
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
        val current = state.value as? DetailsUiState.Content ?: return
        // 目标已经变了（用户在缓存读期间切了集/季），或真协商已经抢先到达，都不得倒退。
        if (current.playbackTargetRef != targetRef) return
        if (current.sources.isNotEmpty()) return
        state.value = current.copy(cachedSources = cached)
    }

    private fun applyResolvedTracks(targetRef: MediaRef, media: PlayerMedia) {
        val current = state.value as? DetailsUiState.Content ?: return
        if (current.playbackTargetRef != targetRef) return
        val selected = media.sources.firstOrNull()?.selectedTracks
        state.value = current.copy(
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
        onTrackContextChanged()
    }
}
