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

class RealDanmakuUseCase(
    private val providers: List<DanmakuProvider>,
    private val settingsRepository: DanmakuSettingsRepository,
) : DanmakuUseCase {

    override suspend fun resolve(query: DanmakuSearchQuery): DomainResult<List<Danmaku>> {
        val enabledProviders = getEnabledProviders()
        if (enabledProviders.isEmpty()) {
            return DomainResult.Failure(DomainError.ExternalFailure("No enabled danmaku providers"))
        }

        val (bestMatch, allFailed) = findBestMatch(enabledProviders, query)
        if (bestMatch == null) {
            return if (allFailed) {
                DomainResult.Failure(DomainError.ExternalFailure("All providers failed to search"))
            } else {
                DomainResult.Success(emptyList())
            }
        }

        val merged = collectDanmaku(enabledProviders, bestMatch.episodeId)
        val filtered = applyFilters(merged)
        return DomainResult.Success(filtered)
    }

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

    override suspend fun search(query: DanmakuSearchQuery): DomainResult<List<DanmakuMatch>> {
        val enabledProviders = getEnabledProviders()
        if (enabledProviders.isEmpty()) {
            return DomainResult.Failure(DomainError.ExternalFailure("No enabled danmaku providers"))
        }

        val allMatches = mutableListOf<DanmakuMatch>()
        for (provider in enabledProviders) {
            when (val result = provider.search(query)) {
                is DanmakuProviderResult.Success -> allMatches.addAll(result.data)
                is DanmakuProviderResult.Error -> { /* skip failed provider */ }
            }
        }

        val scored = allMatches
            .map { match -> match.copy(score = DanmakuMatcher.score(query, match)) }
            .sortedByDescending { it.score }

        return DomainResult.Success(scored)
    }

    private suspend fun getEnabledProviders(): List<DanmakuProvider> {
        return providers.filter { settingsRepository.isProviderEnabled(it.id) }
    }

    private data class MatchResult(val match: DanmakuMatch?, val allFailed: Boolean)

    private suspend fun findBestMatch(
        providers: List<DanmakuProvider>,
        query: DanmakuSearchQuery,
    ): MatchResult {
        val allMatches = mutableListOf<DanmakuMatch>()
        var failCount = 0
        for (provider in providers) {
            when (val result = provider.search(query)) {
                is DanmakuProviderResult.Success -> allMatches.addAll(result.data)
                is DanmakuProviderResult.Error -> failCount++
            }
        }
        val best = allMatches
            .map { match -> match.copy(score = DanmakuMatcher.score(query, match)) }
            .maxByOrNull { it.score }
        return MatchResult(match = best, allFailed = failCount == providers.size)
    }

    private suspend fun collectDanmaku(
        providers: List<DanmakuProvider>,
        episodeId: String,
    ): List<Danmaku> {
        val all = mutableListOf<Danmaku>()
        for (provider in providers) {
            when (val result = provider.fetch(episodeId)) {
                is DanmakuProviderResult.Success -> all.addAll(result.data)
                is DanmakuProviderResult.Error -> { /* skip failed provider */ }
            }
        }
        return all.sortedBy { it.playTimeMs }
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
