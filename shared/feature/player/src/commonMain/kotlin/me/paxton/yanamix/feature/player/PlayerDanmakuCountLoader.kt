package me.paxton.yanamix.feature.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.data.danmaku.redactDanmakuEpisodeIdForLog
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withNewTrace

private const val TAG = "PlayerDanmakuEffect"

/**
 * 手动选集弹幕数量并发上限默认值：与 `DandanplayCompatibleProvider.DEFAULT_MAX_BANGUMI_CONCURRENCY = 4`
 * 对齐，避免自部署 `danmu_api` 实例触发限流/连接被拒。
 */
internal const val DEFAULT_MAX_MANUAL_COUNT_CONCURRENCY = 4

/**
 * 批量提交弹幕数量状态的合并窗口（毫秒）：约 3 帧（60fps）窗口，将并发完成的条目聚合成单次
 * [DanmakuPanelState.applyCountUpdates] 与单次 UI 线程 `sortedWith`；当前波次全部完成时会提前立即刷新。
 */
internal const val DEFAULT_COUNT_BATCH_FLUSH_DELAY_MS = 50L

/** 手动选集按视口窗口发起的数量查询请求：仅携带当前可见行及少量预取行，而非整页全部候选。 */
internal data class ManualCountLoadRequest(
    val providerId: String,
    val matches: List<DanmakuMatch>,
)

/**
 * 按当前 `LazyColumn` 可见项索引计算需要加载弹幕数量的窗口（可见行 + 按视口大小派生的少量向下预取行）。
 * 预取量取 `max(1, visibleCount / 2)`，随视口高度自适应，不使用无依据的固定条数上限。
 */
internal fun selectVisibleMatchesWithLookahead(
    ranked: List<DanmakuMatch>,
    visibleIndices: List<Int>,
): List<DanmakuMatch> {
    if (ranked.isEmpty() || visibleIndices.isEmpty()) return emptyList()
    val firstVisible = visibleIndices.min().coerceIn(0, ranked.lastIndex)
    val lastVisible = visibleIndices.max().coerceIn(firstVisible, ranked.lastIndex)
    val visibleCount = (lastVisible - firstVisible + 1).coerceAtLeast(1)
    val lookahead = (visibleCount / 2).coerceAtLeast(1)
    val endIndex = (lastVisible + lookahead).coerceAtMost(ranked.lastIndex)
    return ranked.subList(firstVisible, endIndex + 1)
}

/**
 * 惰性二次排序（ADR-0033 §13）：按 `DanmakuMatch.score` 降序为主序，
 * 再按 `DanmakuCountState.Loaded.count` 降序为次序（非 `Loaded` 取 [Int.MIN_VALUE]，不干扰主序）。
 */
internal fun sortManualDanmakuMatches(
    matches: List<DanmakuMatch>,
    counts: Map<String, DanmakuCountState>,
): List<DanmakuMatch> = matches.sortedWith(
    compareByDescending<DanmakuMatch> { it.score }
        .thenByDescending {
            (counts[DanmakuPanelState.countKey(it.providerId, it.episodeId)] as? DanmakuCountState.Loaded)?.count
                ?: Int.MIN_VALUE
        },
)

/**
 * 手动选集弹幕数量加载协调器：
 * - 将数量查询协程绑定到「当前搜索代数 + 当前激活源 Tab」，切 Tab、关闭弹窗、销毁面板、开始新搜索或
 *   `resetManualSearch` 时立即取消仍在途的旧数量任务，并阻止过期代/旧 Tab 的迟到结果写入 [panelState]。
 * - 使用可注入的 [concurrencySemaphore]（默认 4）限制并发评论拉取数。
 * - 将单条完成结果聚合成批次调用 [DanmakuPanelState.applyCountUpdates]，减少列表重排次数。
 */
internal class PlayerDanmakuCountLoader(
    private val scope: CoroutineScope,
    private val useCase: DanmakuUseCase,
    private val panelState: DanmakuPanelState,
    private val logger: AppLogger? = null,
    private val concurrencySemaphore: Semaphore = Semaphore(DEFAULT_MAX_MANUAL_COUNT_CONCURRENCY),
    private val batchFlushDelayMs: Long = DEFAULT_COUNT_BATCH_FLUSH_DELAY_MS,
) {
    private var activeProviderId: String? = null
    private var activeGeneration: Long = panelState.manualSearchGeneration
    private var activeTabEpoch: Long = 0L
    private val activeJobs = mutableSetOf<Job>()
    private var flushJob: Job? = null
    private var activeInFlightCount: Int = 0
    private val activeTabLoadingKeys = mutableSetOf<String>()
    private val pendingUpdates = linkedMapOf<String, DanmakuCountState>()

    /** 切换手动选集源 Tab 或弹窗关闭（`providerId == null`）时调用：立即取消上一个 Tab 的在途数量任务。 */
    fun onActiveTabChanged(providerId: String?) {
        val currentGeneration = panelState.manualSearchGeneration
        if (providerId == null) {
            cancelActiveTab(isSameGeneration = (activeGeneration == currentGeneration))
            activeProviderId = null
            activeGeneration = currentGeneration
            return
        }
        if (providerId != activeProviderId || currentGeneration != activeGeneration) {
            cancelActiveTab(isSameGeneration = (activeGeneration == currentGeneration))
            activeProviderId = providerId
            activeGeneration = currentGeneration
        }
    }

    /** 搜索代数变化（`manualSearchSuccess` / `resetManualSearch`）时调用：取消旧代所有在途数量任务。 */
    fun onSearchGenerationChanged(generation: Long) {
        if (generation != activeGeneration) {
            cancelActiveTab(isSameGeneration = false)
            activeGeneration = generation
            activeProviderId = null
        }
    }

    /** 按可见窗口请求弹幕数量：跳过已有状态（Loading/Loaded/Failed）条目，有界并发拉取并批量回写。 */
    fun requestCounts(request: ManualCountLoadRequest) {
        val generation = panelState.manualSearchGeneration
        if (request.providerId != activeProviderId || generation != activeGeneration) {
            cancelActiveTab(isSameGeneration = (activeGeneration == generation))
            activeProviderId = request.providerId
            activeGeneration = generation
        }

        val currentCounts = panelState.manualCounts
        val seenKeys = hashSetOf<String>()
        val pending = request.matches.filter { match ->
            if (match.providerId != request.providerId) return@filter false
            val key = DanmakuPanelState.countKey(match.providerId, match.episodeId)
            key !in currentCounts && seenKeys.add(key)
        }
        if (pending.isEmpty()) return

        val tabEpoch = activeTabEpoch
        val pendingKeys = pending.map { DanmakuPanelState.countKey(it.providerId, it.episodeId) }
        if (!panelState.beginCounts(pendingKeys, expectedGeneration = generation)) {
            return
        }

        activeTabLoadingKeys.addAll(pendingKeys)
        activeInFlightCount += pending.size

        pending.forEach { match ->
            val key = DanmakuPanelState.countKey(match.providerId, match.episodeId)
            lateinit var job: Job
            job = scope.launch {
                try {
                    val result = concurrencySemaphore.withPermit {
                        // 每条数量查询各自一个 trace（不共用）：避免多条并发请求混进一个日志节点。
                        withNewTrace {
                            useCase.countDanmaku(match.providerId, match.episodeId)
                        }
                    }
                    if (!isCurrentTab(generation, tabEpoch)) return@launch
                    val nextState = when (result) {
                        is DomainResult.Success -> DanmakuCountState.Loaded(result.value)
                        is DomainResult.Failure -> {
                            logger?.log(
                                LogLevel.Warning,
                                TAG,
                                "弹幕数量拉取失败: providerId=${match.providerId}, episodeId=${redactDanmakuEpisodeIdForLog(match.episodeId)}, ${result.error.message}",
                                context = danmakuUiLogContext(),
                            )
                            DanmakuCountState.Failed
                        }
                    }
                    enqueueResult(generation, tabEpoch, key, nextState)
                } catch (cancellation: CancellationException) {
                    if (isCurrentTab(generation, tabEpoch)) {
                        activeTabLoadingKeys.remove(key)
                        activeInFlightCount = (activeInFlightCount - 1).coerceAtLeast(0)
                        panelState.clearLoadingCounts(listOf(key), expectedGeneration = generation)
                        if (activeInFlightCount == 0 && pendingUpdates.isNotEmpty()) {
                            flushPendingUpdates(generation, tabEpoch)
                        }
                    }
                    throw cancellation
                } catch (error: Throwable) {
                    if (isCurrentTab(generation, tabEpoch)) {
                        val detail = formatSanitizedDanmakuThrowableDetail(error)
                        logger?.log(
                            LogLevel.Warning,
                            TAG,
                            "弹幕数量拉取异常: providerId=${match.providerId}, episodeId=${redactDanmakuEpisodeIdForLog(match.episodeId)} ($detail)",
                            cause = null,
                            context = danmakuUiLogContext(),
                        )
                        enqueueResult(generation, tabEpoch, key, DanmakuCountState.Failed)
                    }
                } finally {
                    activeJobs.remove(job)
                }
            }
            if (job.isActive) {
                activeJobs.add(job)
            }
        }
    }

    /** 控制器或面板销毁时调用：取消所有在途数量查询并清理未完成的加载态。 */
    fun dispose() {
        cancelActiveTab(isSameGeneration = (activeGeneration == panelState.manualSearchGeneration))
        activeProviderId = null
    }

    private fun isCurrentTab(generation: Long, tabEpoch: Long): Boolean =
        generation == activeGeneration &&
            generation == panelState.manualSearchGeneration &&
            tabEpoch == activeTabEpoch

    private fun enqueueResult(
        generation: Long,
        tabEpoch: Long,
        key: String,
        nextState: DanmakuCountState,
    ) {
        if (!isCurrentTab(generation, tabEpoch)) return
        activeTabLoadingKeys.remove(key)
        activeInFlightCount = (activeInFlightCount - 1).coerceAtLeast(0)
        pendingUpdates[key] = nextState

        if (activeInFlightCount == 0 || batchFlushDelayMs <= 0L) {
            flushPendingUpdates(generation, tabEpoch)
        } else if (flushJob?.isActive != true) {
            flushJob = scope.launch {
                delay(batchFlushDelayMs)
                flushPendingUpdates(generation, tabEpoch)
            }
        }
    }

    private fun flushPendingUpdates(generation: Long, tabEpoch: Long) {
        if (!isCurrentTab(generation, tabEpoch)) return
        flushJob?.cancel()
        flushJob = null
        if (pendingUpdates.isEmpty()) return
        val batch = pendingUpdates.toMap()
        pendingUpdates.clear()
        panelState.applyCountUpdates(batch, expectedGeneration = generation)
    }

    private fun cancelActiveTab(isSameGeneration: Boolean) {
        val previousGeneration = activeGeneration
        val keysToClear = if (isSameGeneration) activeTabLoadingKeys.toList() else emptyList()
        val updatesToCommit = if (isSameGeneration && pendingUpdates.isNotEmpty()) {
            pendingUpdates.toMap()
        } else {
            emptyMap()
        }
        activeTabEpoch += 1L
        flushJob?.cancel()
        flushJob = null
        val jobsToCancel = activeJobs.toList()
        activeJobs.clear()
        jobsToCancel.forEach { it.cancel() }
        activeInFlightCount = 0
        activeTabLoadingKeys.clear()
        pendingUpdates.clear()
        if (updatesToCommit.isNotEmpty()) {
            panelState.applyCountUpdates(updatesToCommit, expectedGeneration = previousGeneration)
        }
        if (keysToClear.isNotEmpty()) {
            panelState.clearLoadingCounts(keysToClear, expectedGeneration = previousGeneration)
        }
    }
}
