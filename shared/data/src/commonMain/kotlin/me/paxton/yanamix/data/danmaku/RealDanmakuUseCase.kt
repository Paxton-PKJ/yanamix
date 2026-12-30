package me.paxton.yanamix.data.danmaku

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
) : DanmakuUseCase {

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
        val enabledEntries = getEnabledSourceEntries()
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

        var attemptedCount = 0
        var searchFailCount = 0
        for (entry in enabledEntries) {
            val provider = providers.find { it.id == entry.providerId } ?: continue
            attemptedCount++
            when (val result = provider.search(query, entry.address)) {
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
                            "源=${entry.name} 最佳候选分数 ${"%.2f".format(bestScore)} 低于阈值 " +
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
                        "源=${entry.name} 命中: '${best.title}' 分数=${"%.2f".format(bestScore)} " +
                            "(query.title='${query.title}', season=${query.season}, episode=${query.episode})",
                        context = LogContext(
                            domain = LogDomain.Danmaku,
                            operation = OPERATION_AUTO_MATCH,
                        ),
                    )
                    val outcome = fetchFromProvider(provider, best, entry.name)
                    if (outcome is DomainResult.Success) {
                        logger?.log(
                            LogLevel.Info,
                            TAG,
                            "自动匹配成功: source='${entry.name}', anime='${best.animeTitle ?: best.title}', " +
                                "episode=${query.episode}",
                            context = LogContext(
                                domain = LogDomain.Danmaku,
                                operation = OPERATION_AUTO_MATCH,
                            ),
                        )
                    }
                    return outcome
                }
                is DanmakuProviderResult.Error -> {
                    searchFailCount++
                    logger?.log(
                        LogLevel.Warning,
                        TAG,
                        "源=${entry.name}(${entry.providerId}) 搜索失败: ${result.message}",
                        result.cause,
                        LogContext(
                            domain = LogDomain.Danmaku,
                            operation = OPERATION_AUTO_MATCH,
                        ),
                    )
                }
            }
        }

        if (attemptedCount == 0) {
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
        if (searchFailCount == attemptedCount) {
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

    /**
     * 手动选集搜索：对所有启用源 fan-out search，保留每源各自结果和状态，返回按源分组的结果
     * （驱动播放器内按源分 Tab 展示）。
     */
    override suspend fun search(query: DanmakuSearchQuery): DomainResult<List<DanmakuSourceSearchResult>> =
        withNewTrace { searchInner(query) }

    private suspend fun searchInner(query: DanmakuSearchQuery): DomainResult<List<DanmakuSourceSearchResult>> {
        val enabledEntries = getEnabledSourceEntries()
        if (enabledEntries.isEmpty()) {
            return DomainResult.Failure(
                DomainError.ExternalFailure(
                    message = "No enabled danmaku sources",
                    code = DomainErrorCode.DanmakuNoEnabledSources,
                ),
            )
        }

        val results = mutableListOf<DanmakuSourceSearchResult>()
        for (entry in enabledEntries) {
            val provider = providers.find { it.id == entry.providerId } ?: continue
            when (val result = provider.search(query, entry.address)) {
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
                    results.add(
                        DanmakuSourceSearchResult(
                            providerId = entry.providerId,
                            sourceName = entry.name,
                            matches = scored,
                            error = null,
                        )
                    )
                }
                is DanmakuProviderResult.Error -> {
                    results.add(
                        DanmakuSourceSearchResult(
                            providerId = entry.providerId,
                            sourceName = entry.name,
                            matches = emptyList(),
                            error = result.message,
                            errorCode = result.toDomainErrorCode(),
                        )
                    )
                    logger?.log(
                        LogLevel.Warning,
                        TAG,
                        "源=${entry.name}(${entry.providerId}) 搜索失败: ${result.message}",
                        result.cause,
                        LogContext(
                            domain = LogDomain.Danmaku,
                            operation = OPERATION_MANUAL_SEARCH,
                        ),
                    )
                }
            }
        }
        return DomainResult.Success(results)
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
        val sourceName = settingsRepository.getSources().find { it.providerId == providerId }?.name ?: providerId

        return when (val result = provider.fetch(episodeId)) {
            is DanmakuProviderResult.Success -> {
                val filtered = applyFilters(result.data)
                // 与自动匹配路径（fetchFromProvider）同操作名「加载弹幕」：对用户是同一件事——把某一集的
                // 弹幕装上，差别只在怎么选中的；节点上已有「播放器」页面标签，无需再靠标题区分入口。
                // 此前手动路径在用例层一条日志都不写，节点标题只能取到 client 的「获取弹幕」，多条并发
                // 时全部同名、无法区分，也看不到条数与源名。
                logger?.log(
                    LogLevel.Info,
                    TAG,
                    "手动选集弹幕加载成功: source='$sourceName', episodeId=$episodeId, " +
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
                    "手动选集弹幕加载失败: source='$sourceName', episodeId=$episodeId, ${result.message}",
                    result.cause,
                    LogContext(domain = LogDomain.Danmaku, operation = OPERATION_LOAD),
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
        return when (val result = provider.fetch(episodeId)) {
            is DanmakuProviderResult.Success -> {
                val count = applyFilters(result.data).size
                // 数量查询与真正加载分列不同操作名：切到某源 Tab 会对该源全部条目并发触发，若与「加载弹幕」
                // 同名，会在查看器里与用户真正选中的那一集混作一片同名节点。
                logger?.log(
                    LogLevel.Debug,
                    TAG,
                    "查询弹幕数量成功: episodeId=$episodeId, 过滤后=$count",
                    context = LogContext(domain = LogDomain.Danmaku, operation = OPERATION_COUNT),
                )
                DomainResult.Success(count)
            }
            is DanmakuProviderResult.Error -> {
                logger?.log(
                    LogLevel.Warning,
                    TAG,
                    "查询弹幕数量失败: episodeId=$episodeId, ${result.message}",
                    result.cause,
                    LogContext(domain = LogDomain.Danmaku, operation = OPERATION_COUNT),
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
        return when (val result = provider.fetch(match.episodeId)) {
            is DanmakuProviderResult.Success -> {
                val filtered = applyFilters(result.data)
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
                logger?.log(
                    LogLevel.Warning,
                    TAG,
                    "源=$sourceName 拉取弹幕失败(episodeId=${match.episodeId}): ${result.message}",
                    result.cause,
                    LogContext(
                        domain = LogDomain.Danmaku,
                        operation = OPERATION_LOAD,
                    ),
                )
                DomainResult.Failure(result.toDomainError())
            }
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

    private suspend fun getEnabledSourceEntries(): List<DanmakuSourceEntry> {
        return settingsRepository.getSources().filter { it.enabled }
    }

    private suspend fun applyFilters(danmakuList: List<Danmaku>): List<Danmaku> {
        val config = settingsRepository.getConfig()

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
        // 增删屏蔽词能即时作用于已显示/后续弹幕、且删词能恢复（原始弹幕仍在渲染层，不因拉取时过滤而丢失）。
        // 见 fix report danmaku-blocklist-overlay-panel。类型开关与 mergeDuplicates 仍在此处（拉取口径）。

        if (config.mergeDuplicates) {
            filtered = mergeDuplicates(filtered)
        }

        return filtered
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

    private companion object {
        // 弹幕业务操作名（日志查看器的操作节点标题）。集中此处而非散在各调用点：同一条链路上的多条日志
        // 必须写同一个名字才能聚成一个节点、标题才稳定；散字面量下改一处漏一处会让节点标题漂移。
        // 弹幕源 client 一律不写 operation，操作名的唯一来源就是这里（见两个 Dandanplay*Client 的说明）。
        const val OPERATION_AUTO_MATCH = "自动匹配弹幕"
        const val OPERATION_MANUAL_SEARCH = "手动搜索弹幕"
        const val OPERATION_LOAD = "加载弹幕"
        const val OPERATION_COUNT = "查询弹幕数量"

        // 自动匹配接受阈值：综合分（标题0.45 + 季0.2 + 集0.2 + 年份0.15，见 ADR-0033 §13）需达到此值
        // 才认为该源命中。依据：标题完全相同但季/集/年份均未知时综合分 = 0.45+0.2*0.5+0.2*0.5+0.15*0.5
        // = 0.725；标题高度相似且季或集确证则更高。取 0.5 可纳入「标题强相似、季集年份信息缺失」的
        // 合理命中，又排除「仅搜到无关番剧」（标题相似度低 → 综合分低）的情况。阈值集中此处便于后续
        // 按真机表现调整。
        const val MATCH_ACCEPT_THRESHOLD = 0.5
    }
}
