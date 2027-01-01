package me.paxton.yanamix.data.danmaku

import java.util.Locale
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuMatcher
import me.paxton.yanamix.danmaku.api.DanmakuProvider
import me.paxton.yanamix.danmaku.api.DanmakuProviderErrorCode
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withNewTrace

private const val TAG = "DanmakuUseCase"

class RealDanmakuUseCase(
    private val providers: List<DanmakuProvider>,
    private val settingsRepository: DanmakuSettingsRepository,
    private val logger: AppLogger? = null,
    private val maxCachedEpisodes: Int = DEFAULT_MAX_CACHED_EPISODES,
    private val fetchScope: CoroutineScope? = null,
) : DanmakuUseCase {

    init {
        require(maxCachedEpisodes >= 0) {
            "maxCachedEpisodes must be non-negative, was $maxCachedEpisodes"
        }
    }

    private data class FetchCacheKey(
        val providerId: String,
        val episodeId: String,
    )

    private class InFlightFetch(
        val result: CompletableDeferred<DanmakuProviderResult<List<Danmaku>>> = CompletableDeferred(),
        var waiters: Int = 0,
        var cacheOnSuccess: Boolean = false,
        var runnerJob: Job? = null,
        var completed: Boolean = false,
    )

    // 仅保护内存中的原始载荷 LRU 缓存与在途去重表，绝不跨任何挂起点持有。
    private val fetchLock = Any()
    private val rawPayloadCache = LinkedHashMap<FetchCacheKey, List<Danmaku>>()
    private val inFlightFetches = mutableMapOf<FetchCacheKey, InFlightFetch>()

    /**
     * 自动匹配（重构，见 docs/stages/changes/danmaku-overlay-and-match-rework.md）：
     * 按 sources 顺序对每个启用源 search，用 [DanmakuMatcher.scoreMatch]（标题相似度 + 季号 + 集号）
     * 对每个候选打分。原算法「第一个有 match 的源胜出 + 源内最高分」无法跨「第一季/第二季/电视剧/
     * 重复源」候选选对番剧；现改为：第一个**有候选超过匹配阈值**的源胜出，取该源内最高分候选 fetch。
     * 仍是单源生效，不合并多源。
     */
    override suspend fun resolve(query: DanmakuSearchQuery): DomainResult<DanmakuResolveOutcome> =
        withNewTrace { resolveInner(query) }

    private suspend fun resolveInner(query: DanmakuSearchQuery): DomainResult<DanmakuResolveOutcome> {
        val enabledEntries = when (val sourcesResult = readEnabledSourceEntries(OPERATION_AUTO_MATCH)) {
            is DomainResult.Success -> sourcesResult.value
            is DomainResult.Failure -> return sourcesResult
        }
        if (enabledEntries.isEmpty()) {
            logger?.log(
                LogLevel.Warning,
                TAG,
                "无可用弹幕源。已注册 providers=${providers.map { it.id }}，" +
                    "可能原因：弹幕源未装配到 DI 或未在设置中启用。",
                context = LogContext(
                    domain = LogDomain.Danmaku,
                    operation = OPERATION_AUTO_MATCH,
                ),
            )
            return DomainResult.Failure(
                DomainError.ExternalFailure(
                    message = "No enabled danmaku sources",
                    code = DomainErrorCode.DanmakuNoEnabledSources,
                ),
            )
        }

        val targets = enabledEntries.mapNotNull { entry ->
            val provider = providers.find { it.id == entry.providerId } ?: return@mapNotNull null
            entry to provider
        }
        if (targets.isEmpty()) {
            logger?.log(
                LogLevel.Warning,
                TAG,
                "启用的源均无对应已注册 provider。entries=${enabledEntries.map { it.providerId }}",
                context = LogContext(
                    domain = LogDomain.Danmaku,
                    operation = OPERATION_AUTO_MATCH,
                ),
            )
            return DomainResult.Failure(
                DomainError.ExternalFailure(
                    message = "No enabled danmaku sources",
                    code = DomainErrorCode.DanmakuNoEnabledSources,
                ),
            )
        }

        // 并发启动所有启用源搜索，仍严格按 enabledEntries 优先级顺序检查结果：高优先级源命中阈值即立刻取消
        // 剩余低优先级源任务并只对胜出源 fetch，兼顾多源回退延迟与单源优先级契约。
        // 使用 supervisorScope + safeProviderCall 做单源异常隔离与错误脱敏：某个 provider 直接抛出非取消异常
        // 或返回带敏感信息的 Error 时均仅视为该源失败并记录脱敏日志，不取消仍在运行的兄弟源，同时继续向上传播
        // CancellationException。
        var searchFailCount = 0
        val winner: WinningCandidate? = supervisorScope {
            val deferreds = targets.map { (entry, provider) ->
                async { safeProviderCall { provider.search(query, entry.address) } }
            }
            try {
                var found: WinningCandidate? = null
                for (index in targets.indices) {
                    val (entry, provider) = targets[index]
                    when (val result = deferreds[index].await()) {
                        is DanmakuProviderResult.Success -> {
                            if (result.data.isEmpty()) continue
                            val scored = result.data
                                .map { it to DanmakuMatcher.scoreMatch(query, it) }
                                .sortedByDescending { it.second }
                            val (best, bestScore) = scored.first()
                            if (bestScore < MATCH_ACCEPT_THRESHOLD) {
                                // 该源有候选但都不够像（如只搜到无关番剧），不在此源硬选，让位下一个源。
                                logger?.log(
                                    LogLevel.Info,
                                    TAG,
                                    "源=${entry.name} 最佳候选分数 ${String.format(Locale.ROOT, "%.2f", bestScore)} 低于阈值 " +
                                        "$MATCH_ACCEPT_THRESHOLD，跳过该源。best='${best.title}'",
                                    context = LogContext(
                                        domain = LogDomain.Danmaku,
                                        operation = OPERATION_AUTO_MATCH,
                                    ),
                                )
                                continue
                            }
                            logger?.log(
                                LogLevel.Info,
                                TAG,
                                "源=${entry.name} 命中: '${best.title}' 分数=${String.format(Locale.ROOT, "%.2f", bestScore)} " +
                                    "(query.title='${query.title}', season=${query.season}, episode=${query.episode})",
                                context = LogContext(
                                    domain = LogDomain.Danmaku,
                                    operation = OPERATION_AUTO_MATCH,
                                ),
                            )
                            found = WinningCandidate(entry, provider, best)
                            break
                        }
                        is DanmakuProviderResult.Error -> {
                            searchFailCount++
                            logger?.log(
                                LogLevel.Warning,
                                TAG,
                                "源=${entry.name}(${entry.providerId}) 搜索失败: ${result.message}",
                                cause = null,
                                context = LogContext(
                                    domain = LogDomain.Danmaku,
                                    operation = OPERATION_AUTO_MATCH,
                                ),
                            )
                        }
                    }
                }
                found
            } finally {
                deferreds.forEach { it.cancel() }
            }
        }

        if (winner != null) {
            val outcome = fetchFromProvider(winner.provider, winner.best, winner.entry.name)
            if (outcome is DomainResult.Success) {
                logger?.log(
                    LogLevel.Info,
                    TAG,
                    "自动匹配成功: source='${winner.entry.name}', anime='${winner.best.animeTitle ?: winner.best.title}', " +
                        "episode=${query.episode}",
                    context = LogContext(
                        domain = LogDomain.Danmaku,
                        operation = OPERATION_AUTO_MATCH,
                    ),
                )
            }
            return outcome
        }

        if (searchFailCount == targets.size) {
            logger?.log(
                LogLevel.Warning,
                TAG,
                "所有源搜索均失败，query=$query",
                context = LogContext(
                    domain = LogDomain.Danmaku,
                    operation = OPERATION_AUTO_MATCH,
                ),
            )
            return DomainResult.Failure(
                DomainError.ExternalFailure(
                    message = "All sources failed to search",
                    code = DomainErrorCode.DanmakuAllSourcesSearchFailed,
                ),
            )
        }
        logger?.log(
            LogLevel.Info,
            TAG,
            "所有源均未匹配到合适的弹幕集，query=$query",
            context = LogContext(
                domain = LogDomain.Danmaku,
                operation = OPERATION_AUTO_MATCH,
            ),
        )
        return DomainResult.Success(DanmakuResolveOutcome.Empty)
    }

    private data class WinningCandidate(
        val entry: DanmakuSourceEntry,
        val provider: DanmakuProvider,
        val best: DanmakuMatch,
    )

    /**
     * 手动选集搜索：对所有启用源 fan-out search，保留每源各自结果和状态，返回按源分组的结果
     * （驱动播放器内按源分 Tab 展示）。
     */
    override suspend fun search(query: DanmakuSearchQuery): DomainResult<List<DanmakuSourceSearchResult>> =
        withNewTrace { searchInner(query) }

    private suspend fun searchInner(query: DanmakuSearchQuery): DomainResult<List<DanmakuSourceSearchResult>> {
        val enabledEntries = when (val sourcesResult = readEnabledSourceEntries(OPERATION_MANUAL_SEARCH)) {
            is DomainResult.Success -> sourcesResult.value
            is DomainResult.Failure -> return sourcesResult
        }
        if (enabledEntries.isEmpty()) {
            return DomainResult.Failure(
                DomainError.ExternalFailure(
                    message = "No enabled danmaku sources",
                    code = DomainErrorCode.DanmakuNoEnabledSources,
                ),
            )
        }

        val targets = enabledEntries.mapNotNull { entry ->
            val provider = providers.find { it.id == entry.providerId } ?: return@mapNotNull null
            entry to provider
        }

        val results = supervisorScope {
            targets.map { (entry, provider) ->
                async {
                    searchSource(entry, provider, query)
                }
            }.awaitAll()
        }
        return DomainResult.Success(results)
    }

    private suspend fun searchSource(
        entry: DanmakuSourceEntry,
        provider: DanmakuProvider,
        query: DanmakuSearchQuery,
    ): DanmakuSourceSearchResult {
        return when (val result = safeProviderCall { provider.search(query, entry.address) }) {
            is DanmakuProviderResult.Success -> {
                // 用综合打分(标题相似度 + 季号 + 集号),而非仅标题相似度:仅标题会让同一番剧的
                // 每一集都因 animeTitle 相同而得分恒为 100%,无法区分「哪一集更贴近当前播放集」。
                // query 的季/集来自当前播放媒体(手动搜索时经 controller 注入),据此让贴合集浮到前面。
                val scored = result.data.map { it.copy(score = DanmakuMatcher.scoreMatch(query, it)) }
                    .sortedByDescending { it.score }
                logger?.log(
                    LogLevel.Debug,
                    TAG,
                    "源=${entry.name} 搜索成功: 找到 ${scored.size} 个候选",
                    context = LogContext(
                        domain = LogDomain.Danmaku,
                        operation = OPERATION_MANUAL_SEARCH,
                    ),
                )
                DanmakuSourceSearchResult(
                    providerId = entry.providerId,
                    sourceName = entry.name,
                    matches = scored,
                    error = null,
                )
            }
            is DanmakuProviderResult.Error -> {
                logger?.log(
                    LogLevel.Warning,
                    TAG,
                    "源=${entry.name}(${entry.providerId}) 搜索失败: ${result.message}",
                    cause = null,
                    context = LogContext(
                        domain = LogDomain.Danmaku,
                        operation = OPERATION_MANUAL_SEARCH,
                    ),
                )
                DanmakuSourceSearchResult(
                    providerId = entry.providerId,
                    sourceName = entry.name,
                    matches = emptyList(),
                    error = result.message,
                    errorCode = result.toDomainErrorCode(),
                )
            }
        }
    }

    /**
     * 手动选集拉取：按 providerId 找对应 provider，调 fetch(episodeId)。
     * episodeId 对 dandanplay-compatible 含 `address|realId` 编码，provider 内部解析定向。
     */
    override suspend fun manualFetch(providerId: String, episodeId: String): DomainResult<DanmakuResolveOutcome> =
        withNewTrace { manualFetchInner(providerId, episodeId) }

    private suspend fun manualFetchInner(providerId: String, episodeId: String): DomainResult<DanmakuResolveOutcome> {
        val provider = providers.find { it.id == providerId }
            ?: run {
                logger?.log(
                    LogLevel.Warning,
                    TAG,
                    "手动选集拉取失败：providerId='$providerId' 无对应已注册 provider。" +
                        "已注册=${providers.map { it.id }}",
                    context = LogContext(domain = LogDomain.Danmaku, operation = OPERATION_LOAD),
                )
                return DomainResult.Failure(
                    DomainError.NotFound(
                        message = "Provider '$providerId' not found",
                        code = DomainErrorCode.DanmakuProviderNotFound(providerId),
                    ),
                )
            }
        val sources = when (val sourcesResult = readSettingsOrFailure(OPERATION_LOAD, "sources") { settingsRepository.getSources() }) {
            is DomainResult.Success -> sourcesResult.value
            is DomainResult.Failure -> return sourcesResult
        }
        val sourceName = sources.find { it.providerId == providerId }?.name ?: providerId

        return when (val result = fetchRawDanmaku(provider, episodeId, cacheOnSuccess = false)) {
            is DanmakuProviderResult.Success -> {
                val filtered = when (val filteredResult = applyFilters(result.data, OPERATION_LOAD)) {
                    is DomainResult.Success -> filteredResult.value
                    is DomainResult.Failure -> return filteredResult
                }
                // 与自动匹配路径（fetchFromProvider）同操作名「加载弹幕」：对用户是同一件事——把某一集的
                // 弹幕装上，差别只在怎么选中的；节点上已有「播放器」页面标签，无需再靠标题区分入口。
                // 此前手动路径在用例层一条日志都不写，节点标题只能取到 client 的「获取弹幕」，多条并发
                // 时全部同名、无法区分，也看不到条数与源名。
                logger?.log(
                    LogLevel.Info,
                    TAG,
                    "手动选集弹幕加载成功: source='$sourceName', episodeId=${redactDanmakuEpisodeIdForLog(episodeId)}, " +
                        "合并=${result.data.size}, 过滤后=${filtered.size}",
                    context = LogContext(domain = LogDomain.Danmaku, operation = OPERATION_LOAD),
                )
                DomainResult.Success(
                    DanmakuResolveOutcome(
                        danmaku = filtered,
                        sourceName = sourceName,
                        providerId = providerId,
                    )
                )
            }
            is DanmakuProviderResult.Error -> {
                logger?.log(
                    LogLevel.Warning,
                    TAG,
                    "手动选集弹幕加载失败: source='$sourceName', episodeId=${redactDanmakuEpisodeIdForLog(episodeId)}, ${result.message}",
                    cause = null,
                    context = LogContext(domain = LogDomain.Danmaku, operation = OPERATION_LOAD),
                )
                DomainResult.Failure(result.toDomainError())
            }
        }
    }

    /**
     * 手动选集列表用：拉取单集弹幕并返回过滤后条数。复用 fetch + applyFilters，与真正播放的弹幕口径一致。
     */
    override suspend fun countDanmaku(providerId: String, episodeId: String): DomainResult<Int> =
        withNewTrace { countDanmakuInner(providerId, episodeId) }

    private suspend fun countDanmakuInner(providerId: String, episodeId: String): DomainResult<Int> {
        val provider = providers.find { it.id == providerId }
            ?: run {
                logger?.log(
                    LogLevel.Warning,
                    TAG,
                    "查询弹幕数量失败：providerId='$providerId' 无对应已注册 provider。" +
                        "已注册=${providers.map { it.id }}",
                    context = LogContext(domain = LogDomain.Danmaku, operation = OPERATION_COUNT),
                )
                return DomainResult.Failure(
                    DomainError.NotFound(
                        message = "Provider '$providerId' not found",
                        code = DomainErrorCode.DanmakuProviderNotFound(providerId),
                    ),
                )
            }
        return when (val result = fetchRawDanmaku(provider, episodeId, cacheOnSuccess = true)) {
            is DanmakuProviderResult.Success -> {
                val count = when (val filteredResult = applyFilters(result.data, OPERATION_COUNT)) {
                    is DomainResult.Success -> filteredResult.value.size
                    is DomainResult.Failure -> return filteredResult
                }
                // 数量查询与真正加载分列不同操作名：切到某源 Tab 会对该源全部条目并发触发，若与「加载弹幕」
                // 同名，会在查看器里与用户真正选中的那一集混作一片同名节点。
                logger?.log(
                    LogLevel.Debug,
                    TAG,
                    "查询弹幕数量成功: episodeId=${redactDanmakuEpisodeIdForLog(episodeId)}, 过滤后=$count",
                    context = LogContext(domain = LogDomain.Danmaku, operation = OPERATION_COUNT),
                )
                DomainResult.Success(count)
            }
            is DanmakuProviderResult.Error -> {
                logger?.log(
                    LogLevel.Warning,
                    TAG,
                    "查询弹幕数量失败: episodeId=${redactDanmakuEpisodeIdForLog(episodeId)}, ${result.message}",
                    cause = null,
                    context = LogContext(domain = LogDomain.Danmaku, operation = OPERATION_COUNT),
                )
                DomainResult.Failure(result.toDomainError())
            }
        }
    }

    private suspend fun fetchFromProvider(
        provider: DanmakuProvider,
        match: DanmakuMatch,
        sourceName: String,
    ): DomainResult<DanmakuResolveOutcome> {
        return when (val result = safeProviderCall { provider.fetch(match.episodeId) }) {
            is DanmakuProviderResult.Success -> {
                val filtered = when (val filteredResult = applyFilters(result.data, OPERATION_LOAD)) {
                    is DomainResult.Success -> filteredResult.value
                    is DomainResult.Failure -> return filteredResult
                }
                logger?.log(
                    LogLevel.Info,
                    TAG,
                    "弹幕加载成功: source='$sourceName', anime='${match.animeTitle ?: match.title}', " +
                        "合并=${result.data.size}, 过滤后=${filtered.size}",
                    context = LogContext(
                        domain = LogDomain.Danmaku,
                        operation = OPERATION_LOAD,
                    ),
                )
                DomainResult.Success(
                    DanmakuResolveOutcome(
                        danmaku = filtered,
                        sourceName = sourceName,
                        animeTitle = match.animeTitle ?: match.title,
                        episodeTitle = match.title,
                        providerId = provider.id,
                    )
                )
            }
            is DanmakuProviderResult.Error -> {
                evictCachedPayload(FetchCacheKey(provider.id, match.episodeId))
                logger?.log(
                    LogLevel.Warning,
                    TAG,
                    "源=$sourceName 拉取弹幕失败(episodeId=${redactDanmakuEpisodeIdForLog(match.episodeId)}): ${result.message}",
                    cause = null,
                    context = LogContext(
                        domain = LogDomain.Danmaku,
                        operation = OPERATION_LOAD,
                    ),
                )
                DomainResult.Failure(result.toDomainError())
            }
        }
    }

    /**
     * 按 `(providerId, episodeId)` 复用的原始弹幕载荷获取入口：
     * - 命中会话级 LRU 原始载荷缓存时零网络请求直接返回（不缓存错误结果，也不缓存过滤后结果，调用方始终按最新 [DanmakuConfig] 过滤）。
     * - 同一 key 并发调用（如 `countDanmaku` 与 `manualFetch`）合并到同一个在途 [InFlightFetch]；
     *   采用引用计数管理取消：仅取消单个等待者（如切 Tab 取消 `countDanmaku`）不会打断或卡死仍在等待的 `manualFetch`，
     *   仅当所有等待者都取消时才取消底层 `provider.fetch`。
     */
    private suspend fun fetchRawDanmaku(
        provider: DanmakuProvider,
        episodeId: String,
        cacheOnSuccess: Boolean,
    ): DanmakuProviderResult<List<Danmaku>> {
        currentCoroutineContext().ensureActive()
        val key = FetchCacheKey(provider.id, episodeId)
        val runnerContext = currentCoroutineContext().minusKey(Job)

        val entry: InFlightFetch
        var shouldStart = false
        synchronized(fetchLock) {
            val cached = getCachedPayloadLocked(key)
            if (cached != null) {
                return DanmakuProviderResult.Success(cached)
            }
            val existing = inFlightFetches[key]
            if (existing != null) {
                existing.waiters += 1
                if (cacheOnSuccess) {
                    existing.cacheOnSuccess = true
                }
                entry = existing
            } else {
                val created = InFlightFetch(
                    waiters = 1,
                    cacheOnSuccess = cacheOnSuccess,
                )
                val parentContext = fetchScope?.coroutineContext
                val fallbackExceptionHandler =
                    parentContext?.get(CoroutineExceptionHandler) ?: EmptyCoroutineContext
                val parentJob = parentContext?.get(Job) ?: EmptyCoroutineContext
                val launchContext = fallbackExceptionHandler + runnerContext + parentJob
                inFlightFetches[key] = created
                val runnerJob = CoroutineScope(launchContext).launch(start = CoroutineStart.LAZY) {
                    try {
                        val fetchResult = safeProviderCall { provider.fetch(episodeId) }
                        synchronized(fetchLock) {
                            if (!created.completed && created.cacheOnSuccess &&
                                fetchResult is DanmakuProviderResult.Success && maxCachedEpisodes > 0
                            ) {
                                putCachedPayloadLocked(key, fetchResult.data)
                            }
                            if (inFlightFetches[key] === created) {
                                inFlightFetches.remove(key)
                            }
                            created.completed = true
                        }
                        created.result.complete(fetchResult)
                    } catch (cancellation: CancellationException) {
                        synchronized(fetchLock) {
                            if (inFlightFetches[key] === created) {
                                inFlightFetches.remove(key)
                            }
                            created.completed = true
                        }
                        created.result.cancel(cancellation)
                        throw cancellation
                    } catch (error: Throwable) {
                        synchronized(fetchLock) {
                            if (inFlightFetches[key] === created) {
                                inFlightFetches.remove(key)
                            }
                            created.completed = true
                        }
                        created.result.completeExceptionally(error)
                    }
                }
                created.runnerJob = runnerJob
                runnerJob.invokeOnCompletion { cause ->
                    if (cause != null) {
                        val cancellation = cause as? CancellationException
                            ?: CancellationException("Danmaku fetch cancelled", cause)
                        synchronized(fetchLock) {
                            if (inFlightFetches[key] === created) {
                                inFlightFetches.remove(key)
                            }
                            created.completed = true
                        }
                        if (!created.result.isCompleted) {
                            created.result.cancel(cancellation)
                        }
                    }
                }
                entry = created
                shouldStart = true
            }
        }

        if (shouldStart) {
            entry.runnerJob?.start()
        }

        return try {
            entry.result.await()
        } catch (cancellation: CancellationException) {
            var jobToCancel: Job? = null
            synchronized(fetchLock) {
                entry.waiters -= 1
                if (entry.waiters <= 0 && !entry.completed) {
                    if (inFlightFetches[key] === entry) {
                        inFlightFetches.remove(key)
                    }
                    entry.completed = true
                    jobToCancel = entry.runnerJob
                }
            }
            jobToCancel?.cancel(cancellation)
            throw cancellation
        }
    }

    private fun getCachedPayloadLocked(key: FetchCacheKey): List<Danmaku>? {
        val cached = rawPayloadCache.remove(key) ?: return null
        rawPayloadCache[key] = cached
        return cached
    }

    private fun putCachedPayloadLocked(key: FetchCacheKey, payload: List<Danmaku>) {
        rawPayloadCache.remove(key)
        rawPayloadCache[key] = payload
        while (rawPayloadCache.size > maxCachedEpisodes) {
            val eldestKey = rawPayloadCache.entries.iterator().next().key
            rawPayloadCache.remove(eldestKey)
        }
    }

    private fun evictCachedPayload(key: FetchCacheKey) {
        synchronized(fetchLock) {
            rawPayloadCache.remove(key)
        }
    }

    private fun DanmakuProviderResult.Error.toDomainErrorCode(): DomainErrorCode = when (code) {
        DanmakuProviderErrorCode.MissingAddress -> DomainErrorCode.DanmakuMissingProviderAddress
        DanmakuProviderErrorCode.InvalidEpisodeId -> DomainErrorCode.DanmakuInvalidEpisodeId
        DanmakuProviderErrorCode.HttpFailure -> DomainErrorCode.DanmakuProviderHttpFailure(httpStatusCode)
        DanmakuProviderErrorCode.ProviderError -> DomainErrorCode.DanmakuProviderBusinessFailure
        DanmakuProviderErrorCode.NetworkOrRequestFailure,
        DanmakuProviderErrorCode.Unknown,
        -> DomainErrorCode.DanmakuProviderRequestFailure
    }

    private fun DanmakuProviderResult.Error.toDomainError(): DomainError = when (code) {
        DanmakuProviderErrorCode.MissingAddress -> DomainError.Validation(
            message = message,
            code = DomainErrorCode.DanmakuMissingProviderAddress,
        )
        DanmakuProviderErrorCode.InvalidEpisodeId -> DomainError.Validation(
            message = message,
            code = DomainErrorCode.DanmakuInvalidEpisodeId,
        )
        DanmakuProviderErrorCode.HttpFailure -> DomainError.ResponseFailure(
            message = message,
            statusCode = httpStatusCode,
            code = DomainErrorCode.DanmakuProviderHttpFailure(httpStatusCode),
        )
        DanmakuProviderErrorCode.ProviderError -> DomainError.ExternalFailure(
            message = message,
            cause = cause?.message,
            code = DomainErrorCode.DanmakuProviderBusinessFailure,
        )
        DanmakuProviderErrorCode.NetworkOrRequestFailure,
        DanmakuProviderErrorCode.Unknown,
        -> DomainError.ExternalFailure(
            message = message,
            cause = cause?.message,
            code = DomainErrorCode.DanmakuProviderRequestFailure,
        )
    }

    private suspend fun readEnabledSourceEntries(operation: String): DomainResult<List<DanmakuSourceEntry>> =
        when (val result = readSettingsOrFailure(operation, "sources") { settingsRepository.getSources() }) {
            is DomainResult.Success -> DomainResult.Success(result.value.filter { it.enabled })
            is DomainResult.Failure -> result
        }

    private suspend fun applyFilters(
        danmakuList: List<Danmaku>,
        operation: String,
    ): DomainResult<List<Danmaku>> {
        val config = when (val configResult = readSettingsOrFailure(operation, "config") { settingsRepository.getConfig() }) {
            is DomainResult.Success -> configResult.value
            is DomainResult.Failure -> return configResult
        }

        var filtered = danmakuList

        if (!config.allowTop) {
            filtered = filtered.filter { it.location != DanmakuLocation.TOP }
        }
        if (!config.allowBottom) {
            filtered = filtered.filter { it.location != DanmakuLocation.BOTTOM }
        }
        if (!config.allowRolling) {
            filtered = filtered.filter { it.location != DanmakuLocation.ROLLING }
        }

        // 屏蔽词过滤已下移到渲染层（DanmakuHostState 的注入谓词），不在拉取时执行：这样在 overlay 面板
        // 增删屏蔽词能即时作用于已显示/后续弹幕、且删词可恢复（原始弹幕仍在渲染层，不因拉取时过滤而丢失）。
        // 见 fix report danmaku-blocklist-overlay-panel。类型开关与 mergeDuplicates 仍在此处（拉取口径）。

        if (config.mergeDuplicates) {
            filtered = mergeDuplicates(filtered)
        }

        return DomainResult.Success(filtered)
    }

    private fun mergeDuplicates(danmakuList: List<Danmaku>): List<Danmaku> {
        if (danmakuList.size <= 1) return danmakuList

        val result = mutableListOf<Danmaku>()
        val seen = mutableSetOf<String>()

        for (danmaku in danmakuList) {
            val key = "${danmaku.text}|${danmaku.playTimeMs / 1000}"
            if (key !in seen) {
                seen.add(key)
                result.add(danmaku)
            }
        }
        return result
    }

    /**
     * 仅包裹持久化设置读取边界：取消原样传播，其余失败记录脱敏日志并转为 [DomainResult.Failure]，
     * 绝不把原始异常 message（可能含地址、查询参数或原始存储内容）泄露给调用方。
     */
    private suspend fun <T> readSettingsOrFailure(
        operation: String,
        settingName: String,
        read: suspend () -> T,
    ): DomainResult<T> = try {
        DomainResult.Success(read())
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        val errorType = error::class.simpleName ?: "Throwable"
        logger?.log(
            LogLevel.Warning,
            TAG,
            "读取弹幕设置失败，操作中止: operation=$operation, setting=$settingName, type=$errorType",
            cause = null,
            context = LogContext(domain = LogDomain.Danmaku, operation = operation),
        )
        DomainResult.Failure(
            DomainError.StorageFailure("Failed to read danmaku settings ($settingName: $errorType)"),
        )
    }

    /**
     * 包裹 provider 直接调用边界：取消原样传播，意外抛错与返回的 [DanmakuProviderResult.Error] 均按单源错误
     * 隔离并脱敏（保留 HTTP 状态码、结构化错误码与异常分类，不透传可能含私有地址、查询参数、签名或
     * 响应原文的原始 message 或 cause），避免被误归因于设置读取失败或经日志/面板泄露敏感内容。
     */
    private suspend fun <T> safeProviderCall(
        call: suspend () -> DanmakuProviderResult<T>,
    ): DanmakuProviderResult<T> = try {
        when (val result = call()) {
            is DanmakuProviderResult.Success -> result
            is DanmakuProviderResult.Error -> sanitizeProviderError(result)
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        val errorType = error::class.simpleName ?: "Throwable"
        DanmakuProviderResult.Error(
            message = "Provider failed ($errorType)",
            cause = null,
            code = DanmakuProviderErrorCode.NetworkOrRequestFailure,
        )
    }

    private companion object {
        private val HTTP_STATUS_REGEX = Regex("""\bHTTP\s+(\d{3})\b""", RegexOption.IGNORE_CASE)
        private val BUSINESS_ERROR_CODE_REGEX = Regex("""\berrorCode\s*=\s*(\d+)\b""", RegexOption.IGNORE_CASE)

        fun sanitizeProviderError(error: DanmakuProviderResult.Error): DanmakuProviderResult.Error {
            val sanitizedMessage = sanitizeProviderErrorMessage(error.message, error.cause)
            if (error.code != DanmakuProviderErrorCode.Unknown) {
                return DanmakuProviderResult.Error(
                    message = sanitizedMessage,
                    cause = null,
                    code = error.code,
                    httpStatusCode = error.httpStatusCode,
                )
            }
            val inferredHttpStatus = error.httpStatusCode
                ?: HTTP_STATUS_REGEX.find(error.message)?.groupValues?.get(1)?.toIntOrNull()
            val inferredCode = when {
                inferredHttpStatus != null -> DanmakuProviderErrorCode.HttpFailure
                BUSINESS_ERROR_CODE_REGEX.find(error.message) != null -> DanmakuProviderErrorCode.ProviderError
                "未配置地址" in error.message -> DanmakuProviderErrorCode.MissingAddress
                else -> error.code
            }
            return DanmakuProviderResult.Error(
                message = sanitizedMessage,
                cause = null,
                code = inferredCode,
                httpStatusCode = inferredHttpStatus,
            )
        }

        fun sanitizeProviderErrorMessage(message: String, cause: Throwable?): String {
            HTTP_STATUS_REGEX.find(message)?.let { match ->
                return "HTTP ${match.groupValues[1]}"
            }
            BUSINESS_ERROR_CODE_REGEX.find(message)?.let { match ->
                val code = match.groupValues[1]
                return if (code != "0") "Provider error (code=$code)" else "Provider error"
            }
            if (cause != null) {
                val errorType = cause::class.simpleName ?: "Throwable"
                return "Provider failed ($errorType)"
            }
            if ("未配置地址" in message) {
                return "弹幕源未配置地址"
            }
            if (message.contains("timeout", ignoreCase = true)) {
                return "Provider timeout"
            }
            return "Provider error"
        }
        // 弹幕业务操作名（日志查看器的操作节点标题）。集中此处而非散在各调用点：同一条链路上的多条日志
        // 必须写同一个名字才能聚成一个节点、标题才稳定；散字面量下改一处漏一处会让节点标题漂移。
        // 弹幕源 client 一律不写 operation，操作名的唯一来源就是这里（见两个 Dandanplay*Client 的说明）。
        const val OPERATION_AUTO_MATCH = "自动匹配弹幕"
        const val OPERATION_MANUAL_SEARCH = "手动搜索弹幕"
        const val OPERATION_LOAD = "加载弹幕"
        const val OPERATION_COUNT = "查询弹幕数量"

        // 会话级原始弹幕载荷 LRU 缓存上限：单集典型弹幕约 1,000–3,000 条（JVM/ART 堆约 0.3–0.6 MiB），
        // 上限 24 集可将最坏内存占用控制在约 7–14 MiB 内，足以覆盖手动选集 2–3 屏浏览窗口与 1–2 季常见番剧，
        // 同时避免低内存 Android TV / 移动端 OOM。
        internal const val DEFAULT_MAX_CACHED_EPISODES = 24

        // 自动匹配接受阈值：综合分（标题0.45 + 季0.2 + 集0.2 + 年份0.15，见 ADR-0033 §13）需达到此值
        // 才认为该源命中。依据：标题完全相同但季/集/年份均未知时综合分 = 0.45+0.2*0.5+0.2*0.5+0.15*0.5
        // = 0.725；标题高度相似且季或集确证则更高。取 0.5 可纳入「标题强相似、季集年份信息缺失」的
        // 合理命中，又排除「仅搜到无关番剧」（标题相似度低 → 综合分低）的情况。阈值集中此处便于后续
        // 按真机表现调整。
        const val MATCH_ACCEPT_THRESHOLD = 0.5
    }
}
