package me.paxton.yanamix.data.danmaku

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuMatcher
import me.paxton.yanamix.danmaku.api.DanmakuProvider
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel

private const val TAG = "DanmakuUseCase"

class RealDanmakuUseCase(
    private val providers: List<DanmakuProvider>,
    private val settingsRepository: DanmakuSettingsRepository,
    private val logger: AppLogger? = null,
) : DanmakuUseCase {

    /**
     * 自动匹配（算法 B，ADR-0032）：按 sources 列表顺序遍历每个启用源条目，调对应 provider 的
     * search(query, address)。第一个返回非空 match 的源胜出，取该源内最高分 match，只从该源 fetch。
     * 后续源不再考虑。每次仅一个源生效，不合并多源弹幕。
     */
    override suspend fun resolve(query: DanmakuSearchQuery): DomainResult<List<Danmaku>> {
        val enabledEntries = getEnabledSourceEntries()
        if (enabledEntries.isEmpty()) {
            logger?.log(
                LogLevel.Warning,
                TAG,
                "无可用弹幕源。已注册 providers=${providers.map { it.id }}，" +
                    "可能原因：弹幕源未装配到 DI 或未在设置中启用。",
            )
            return DomainResult.Failure(DomainError.ExternalFailure("No enabled danmaku sources"))
        }

        var attemptedCount = 0
        var searchFailCount = 0
        for (entry in enabledEntries) {
            val provider = providers.find { it.id == entry.providerId } ?: continue
            attemptedCount++
            when (val result = provider.search(query, entry.address)) {
                is DanmakuProviderResult.Success -> {
                    if (result.data.isEmpty()) continue // 该源无匹配，继续下一个源
                    val best = result.data.maxByOrNull { it.score } ?: continue
                    return fetchFromProvider(provider, best.episodeId, entry.name)
                }
                is DanmakuProviderResult.Error -> {
                    searchFailCount++
                    logger?.log(
                        LogLevel.Warning,
                        TAG,
                        "源=${entry.name}(${entry.providerId}) 搜索失败: ${result.message}",
                        result.cause,
                    )
                }
            }
        }

        if (attemptedCount == 0) {
            logger?.log(
                LogLevel.Warning,
                TAG,
                "启用的源均无对应已注册 provider。entries=${enabledEntries.map { it.providerId }}",
            )
            return DomainResult.Failure(DomainError.ExternalFailure("No enabled danmaku sources"))
        }
        if (searchFailCount == attemptedCount) {
            logger?.log(LogLevel.Warning, TAG, "所有源搜索均失败，query=$query")
            return DomainResult.Failure(DomainError.ExternalFailure("All sources failed to search"))
        }
        logger?.log(LogLevel.Info, TAG, "所有源均未匹配到弹幕集，query=$query")
        return DomainResult.Success(emptyList())
    }

    /**
     * 手动选集搜索：对所有启用源 fan-out search，保留每源各自结果和状态，返回按源分组的结果
     * （驱动播放器内按源分 Tab 展示）。
     */
    override suspend fun search(query: DanmakuSearchQuery): DomainResult<List<DanmakuSourceSearchResult>> {
        val enabledEntries = getEnabledSourceEntries()
        if (enabledEntries.isEmpty()) {
            return DomainResult.Failure(DomainError.ExternalFailure("No enabled danmaku sources"))
        }

        val results = mutableListOf<DanmakuSourceSearchResult>()
        for (entry in enabledEntries) {
            val provider = providers.find { it.id == entry.providerId } ?: continue
            when (val result = provider.search(query, entry.address)) {
                is DanmakuProviderResult.Success -> {
                    val scored = result.data.map { it.copy(score = DanmakuMatcher.score(query, it)) }
                        .sortedByDescending { it.score }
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
                        )
                    )
                    logger?.log(
                        LogLevel.Warning,
                        TAG,
                        "源=${entry.name}(${entry.providerId}) 搜索失败: ${result.message}",
                        result.cause,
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
    override suspend fun manualFetch(providerId: String, episodeId: String): DomainResult<List<Danmaku>> {
        val provider = providers.find { it.id == providerId }
            ?: return DomainResult.Failure(DomainError.NotFound("Provider '$providerId' not found"))

        return when (val result = provider.fetch(episodeId)) {
            is DanmakuProviderResult.Success -> {
                val filtered = applyFilters(result.data)
                DomainResult.Success(filtered)
            }
            is DanmakuProviderResult.Error -> {
                DomainResult.Failure(DomainError.ExternalFailure(result.message))
            }
        }
    }

    private suspend fun fetchFromProvider(
        provider: DanmakuProvider,
        episodeId: String,
        sourceName: String,
    ): DomainResult<List<Danmaku>> {
        return when (val result = provider.fetch(episodeId)) {
            is DanmakuProviderResult.Success -> {
                val filtered = applyFilters(result.data)
                logger?.log(
                    LogLevel.Info,
                    TAG,
                    "弹幕加载成功: source='$sourceName', 合并=${result.data.size}, 过滤后=${filtered.size}",
                )
                DomainResult.Success(filtered)
            }
            is DanmakuProviderResult.Error -> {
                logger?.log(
                    LogLevel.Warning,
                    TAG,
                    "源=$sourceName 拉取弹幕失败(episodeId=$episodeId): ${result.message}",
                    result.cause,
                )
                DomainResult.Failure(DomainError.ExternalFailure(result.message))
            }
        }
    }

    private suspend fun getEnabledSourceEntries(): List<DanmakuSourceEntry> {
        return settingsRepository.getSources().filter { it.enabled }
    }

    private suspend fun applyFilters(danmakuList: List<Danmaku>): List<Danmaku> {
        val config = settingsRepository.getConfig()
        val blocklist = settingsRepository.getBlocklist().filter { it.enabled }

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

        if (blocklist.isNotEmpty()) {
            val patterns = blocklist.map { entry ->
                if (entry.isRegex) Regex(entry.pattern) else null
            }
            filtered = filtered.filter { danmaku ->
                blocklist.indices.none { i ->
                    val entry = blocklist[i]
                    if (entry.isRegex) {
                        patterns[i]?.containsMatchIn(danmaku.text) == true
                    } else {
                        danmaku.text.contains(entry.pattern, ignoreCase = true)
                    }
                }
            }
        }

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
}
