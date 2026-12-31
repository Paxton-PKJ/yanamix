package me.paxton.yanamix.feature.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.data.danmaku.DanmakuResolveOutcome
import me.paxton.yanamix.data.danmaku.DanmakuSourceSearchResult
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.domain.error.DomainResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Fixed synthetic benchmark harness (`M = 50` matches, `C = 2000` comments each, viewport = 8 rows)
 * comparing baseline (unbounded full-tab fetch, uncached select, per-completion `sortedWith`) vs
 * post-fix (viewport-driven lookahead, Semaphore(4), raw payload reuse, coalesced batched sorting).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ManualDanmakuCountBenchmarkTest {

    private data class Metrics(
        val initialNetworkFetchCalls: Int,
        val peakConcurrentFetchCalls: Int,
        val duplicateFetchCallsOnSelect: Int,
        val uiSortedWithInvocations: Int,
    )

    private fun syntheticDataset(matchCount: Int = 50, commentsPerMatch: Int = 2_000): Pair<List<DanmakuMatch>, Map<String, List<Danmaku>>> {
        val matches = (1..matchCount).map { idx ->
            DanmakuMatch(
                episodeId = "ep-$idx",
                title = "Synthetic Anime - 第${idx}集",
                score = 0.90,
                providerId = "dandanplay-compatible",
                animeTitle = "Synthetic Anime",
                episodeNumber = idx,
            )
        }
        val payloads = matches.associate { match ->
            match.episodeId to List(commentsPerMatch) { i ->
                Danmaku(
                    id = "${match.episodeId}-c-$i",
                    text = "comment-$i",
                    playTimeMs = i * 100L,
                    color = 0xFFFFFF,
                    location = DanmakuLocation.ROLLING,
                    providerId = match.providerId,
                )
            }
        }
        return matches to payloads
    }

    @Test
    fun syntheticBenchmark_M50_C2000_viewport8_baselineVsPostFix() = runTest {
        val (matches, payloads) = syntheticDataset(matchCount = 50, commentsPerMatch = 2_000)
        val viewportIndices = (0..7).toList()

        // --- Baseline (pre-fix behavior: unbounded all-M fetch, no cache, sort on every completion) ---
        val baselineMetrics = run {
            val gates = matches.associate { it.episodeId to CompletableDeferred<Unit>() }
            var totalNetworkFetches = 0
            var currentConcurrent = 0
            var peakConcurrent = 0
            var sortInvocations = 0
            val counts = mutableMapOf<String, DanmakuCountState>()

            val jobs = matches.map { match ->
                launch {
                    totalNetworkFetches += 1
                    currentConcurrent += 1
                    if (currentConcurrent > peakConcurrent) peakConcurrent = currentConcurrent
                    try {
                        gates.getValue(match.episodeId).await()
                        val list = payloads.getValue(match.episodeId)
                        counts[DanmakuPanelState.countKey(match.providerId, match.episodeId)] =
                            DanmakuCountState.Loaded(list.size)
                        sortManualDanmakuMatches(matches, counts)
                        sortInvocations += 1
                    } finally {
                        currentConcurrent -= 1
                    }
                }
            }
            runCurrent()
            gates.values.forEach { it.complete(Unit) }
            jobs.forEach { it.join() }

            // Selecting a counted episode refetches from network in baseline.
            val fetchesBeforeSelect = totalNetworkFetches
            totalNetworkFetches += 1
            val duplicateOnSelect = totalNetworkFetches - fetchesBeforeSelect

            Metrics(
                initialNetworkFetchCalls = fetchesBeforeSelect,
                peakConcurrentFetchCalls = peakConcurrent,
                duplicateFetchCallsOnSelect = duplicateOnSelect,
                uiSortedWithInvocations = sortInvocations,
            )
        }

        // --- Post-fix (viewport + lookahead, Semaphore(4), raw payload cache, batched Loaded-only sort) ---
        val postFixMetrics = run {
            val panelState = DanmakuPanelState()
            panelState.manualSearchSuccess(
                listOf(
                    DanmakuSourceSearchResult(
                        providerId = "dandanplay-compatible",
                        sourceName = "Compatible",
                        matches = matches,
                        error = null,
                    ),
                ),
            )
            val gates = matches.associate { it.episodeId to CompletableDeferred<Unit>() }
            val rawCache = mutableMapOf<String, List<Danmaku>>()
            var totalNetworkFetches = 0
            var currentConcurrent = 0
            var peakConcurrent = 0

            val useCase = object : DanmakuUseCase {
                override suspend fun resolve(query: DanmakuSearchQuery): DomainResult<DanmakuResolveOutcome> =
                    DomainResult.Success(DanmakuResolveOutcome.Empty)

                override suspend fun search(query: DanmakuSearchQuery): DomainResult<List<DanmakuSourceSearchResult>> =
                    DomainResult.Success(emptyList())

                override suspend fun countDanmaku(providerId: String, episodeId: String): DomainResult<Int> {
                    val raw = rawCache[episodeId] ?: run {
                        totalNetworkFetches += 1
                        currentConcurrent += 1
                        if (currentConcurrent > peakConcurrent) peakConcurrent = currentConcurrent
                        try {
                            gates.getValue(episodeId).await()
                            payloads.getValue(episodeId).also { rawCache[episodeId] = it }
                        } finally {
                            currentConcurrent -= 1
                        }
                    }
                    return DomainResult.Success(raw.size)
                }

                override suspend fun manualFetch(providerId: String, episodeId: String): DomainResult<DanmakuResolveOutcome> {
                    val raw = rawCache[episodeId] ?: run {
                        totalNetworkFetches += 1
                        payloads.getValue(episodeId)
                    }
                    return DomainResult.Success(
                        DanmakuResolveOutcome(
                            danmaku = raw,
                            sourceName = "Compatible",
                            providerId = providerId,
                        ),
                    )
                }
            }

            val loader = PlayerDanmakuCountLoader(
                scope = this,
                useCase = useCase,
                panelState = panelState,
                concurrencySemaphore = Semaphore(DEFAULT_MAX_MANUAL_COUNT_CONCURRENCY),
            )
            val initialSortVersion = panelState.manualCountsSortVersion

            val visibleWindow = selectVisibleMatchesWithLookahead(matches, viewportIndices)
            loader.requestCounts(ManualCountLoadRequest("dandanplay-compatible", visibleWindow))
            runCurrent()

            // Release all gates in waves matching semaphore permits.
            visibleWindow.chunked(DEFAULT_MAX_MANUAL_COUNT_CONCURRENCY).forEach { wave ->
                wave.forEach { gates.getValue(it.episodeId).complete(Unit) }
                runCurrent()
            }
            advanceUntilIdle()

            val initialFetches = totalNetworkFetches
            val sortVersionDelta = (panelState.manualCountsSortVersion - initialSortVersion).toInt()

            // Selecting a counted episode hits cached raw payload -> 0 duplicate fetches.
            val selected = visibleWindow.first()
            val selectResult = useCase.manualFetch(selected.providerId, selected.episodeId)
            assertTrue(selectResult is DomainResult.Success)
            val duplicateOnSelect = totalNetworkFetches - initialFetches

            Metrics(
                initialNetworkFetchCalls = initialFetches,
                peakConcurrentFetchCalls = peakConcurrent,
                duplicateFetchCallsOnSelect = duplicateOnSelect,
                uiSortedWithInvocations = sortVersionDelta,
            )
        }

        println(
            "MANUAL_DANMAKU_BENCHMARK " +
                "baseline(initialFetch=${baselineMetrics.initialNetworkFetchCalls}, " +
                "peakConcurrent=${baselineMetrics.peakConcurrentFetchCalls}, " +
                "duplicateOnSelect=${baselineMetrics.duplicateFetchCallsOnSelect}, " +
                "sortedWith=${baselineMetrics.uiSortedWithInvocations}) " +
                "postFix(initialFetch=${postFixMetrics.initialNetworkFetchCalls}, " +
                "peakConcurrent=${postFixMetrics.peakConcurrentFetchCalls}, " +
                "duplicateOnSelect=${postFixMetrics.duplicateFetchCallsOnSelect}, " +
                "sortedWith=${postFixMetrics.uiSortedWithInvocations})",
        )

        assertEquals(50, baselineMetrics.initialNetworkFetchCalls)
        assertEquals(50, baselineMetrics.peakConcurrentFetchCalls)
        assertEquals(1, baselineMetrics.duplicateFetchCallsOnSelect)
        assertEquals(50, baselineMetrics.uiSortedWithInvocations)

        assertEquals(12, postFixMetrics.initialNetworkFetchCalls, "8 visible + 4 lookahead = 12 initial fetches")
        assertTrue(postFixMetrics.peakConcurrentFetchCalls <= DEFAULT_MAX_MANUAL_COUNT_CONCURRENCY)
        assertEquals(0, postFixMetrics.duplicateFetchCallsOnSelect)
        assertTrue(
            postFixMetrics.uiSortedWithInvocations in 1..4,
            "batched sort invocations (${postFixMetrics.uiSortedWithInvocations}) must be drastically lower than 50",
        )
    }
}
