package me.paxton.yanamix.feature.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.data.danmaku.DanmakuResolveOutcome
import me.paxton.yanamix.data.danmaku.DanmakuSourceSearchResult
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerDanmakuCountLoaderTest {

    private fun makeMatches(providerId: String, count: Int): List<DanmakuMatch> =
        (1..count).map { index ->
            DanmakuMatch(
                episodeId = "$providerId-ep-$index",
                title = "Show - 第${index}集",
                score = 0.9,
                providerId = providerId,
                animeTitle = "Show",
                episodeNumber = index,
            )
        }

    private fun countUseCase(
        onCount: suspend (String, String) -> DomainResult<Int>,
    ): DanmakuUseCase = object : DanmakuUseCase {
        override suspend fun resolve(query: DanmakuSearchQuery): DomainResult<DanmakuResolveOutcome> =
            DomainResult.Success(DanmakuResolveOutcome.Empty)

        override suspend fun search(query: DanmakuSearchQuery): DomainResult<List<DanmakuSourceSearchResult>> =
            DomainResult.Success(emptyList())

        override suspend fun manualFetch(providerId: String, episodeId: String): DomainResult<DanmakuResolveOutcome> =
            DomainResult.Success(DanmakuResolveOutcome.Empty)

        override suspend fun countDanmaku(providerId: String, episodeId: String): DomainResult<Int> =
            onCount(providerId, episodeId)
    }

    @Test
    fun viewportWindow_requestsOnlyVisiblePlusLookahead_andSkipsExistingStates() = runTest {
        val matches = makeMatches("provider-a", 60)
        val panelState = DanmakuPanelState()
        panelState.manualSearchSuccess(
            listOf(
                DanmakuSourceSearchResult(
                    providerId = "provider-a",
                    sourceName = "Provider A",
                    matches = matches,
                    error = null,
                ),
            ),
        )
        val requestedEpisodes = mutableListOf<String>()
        val useCase = countUseCase { _, episodeId ->
                requestedEpisodes += episodeId
                if (episodeId.endsWith("-2")) {
                    DomainResult.Failure(DomainError.NetworkFailure("timeout"))
                } else {
                    DomainResult.Success(100)
                }
        }
        val loader = PlayerDanmakuCountLoader(
            scope = this,
            useCase = useCase,
            panelState = panelState,
        )

        // Viewport shows 8 rows (indices 0..7) -> lookahead = 4 -> 12 matches out of 60.
        val initialWindow = selectVisibleMatchesWithLookahead(matches, (0..7).toList())
        assertEquals(12, initialWindow.size)

        loader.requestCounts(ManualCountLoadRequest("provider-a", initialWindow))
        advanceUntilIdle()

        assertEquals(12, requestedEpisodes.size, "initial tab open must only fetch visible + lookahead rows")
        assertEquals(
            DanmakuCountState.Failed,
            panelState.manualCounts[DanmakuPanelState.countKey("provider-a", "provider-a-ep-2")],
        )
        assertEquals(
            DanmakuCountState.Loaded(100),
            panelState.manualCounts[DanmakuPanelState.countKey("provider-a", "provider-a-ep-1")],
        )

        // Scroll to indices 6..13 -> lookahead = 4 -> window indices 6..17 (indices 6..11 already Loaded/Failed, only 12..17 are new).
        val scrolledWindow = selectVisibleMatchesWithLookahead(matches, (6..13).toList())
        assertEquals(12, scrolledWindow.size)
        loader.requestCounts(ManualCountLoadRequest("provider-a", scrolledWindow))
        advanceUntilIdle()

        assertEquals(18, requestedEpisodes.size, "scrolling must skip already Loaded/Failed rows and only fetch newly exposed rows")
        assertEquals(requestedEpisodes.distinct().size, requestedEpisodes.size)
    }

    @Test
    fun boundedConcurrency_neverExceedsConfiguredSemaphoreLimit() = runTest {
        val matches = makeMatches("provider-a", 20)
        val panelState = DanmakuPanelState()
        panelState.manualSearchSuccess(
            listOf(
                DanmakuSourceSearchResult(
                    providerId = "provider-a",
                    sourceName = "Provider A",
                    matches = matches,
                    error = null,
                ),
            ),
        )
        val gates = matches.associate { it.episodeId to CompletableDeferred<Unit>() }
        var inFlight = 0
        var peakInFlight = 0
        val useCase = countUseCase { _, episodeId ->
                inFlight += 1
                if (inFlight > peakInFlight) peakInFlight = inFlight
                try {
                    gates.getValue(episodeId).await()
                    DomainResult.Success(42)
                } finally {
                    inFlight -= 1
                }
        }
        val limit = 4
        val loader = PlayerDanmakuCountLoader(
            scope = this,
            useCase = useCase,
            panelState = panelState,
            concurrencySemaphore = Semaphore(limit),
        )

        loader.requestCounts(ManualCountLoadRequest("provider-a", matches))
        runCurrent()
        assertEquals(limit, inFlight, "initial concurrent fetches must be capped at semaphore limit")
        assertEquals(limit, peakInFlight)

        // Release in waves and verify peak never exceeds limit.
        matches.chunked(limit).forEach { wave ->
            wave.forEach { gates.getValue(it.episodeId).complete(Unit) }
            runCurrent()
            assertTrue(peakInFlight <= limit, "peak concurrent fetches ($peakInFlight) must stay <= $limit")
        }
        advanceUntilIdle()

        assertEquals(limit, peakInFlight)
        assertEquals(20, panelState.manualCounts.size)
        assertTrue(panelState.manualCounts.values.all { it == DanmakuCountState.Loaded(42) })
    }

    @Test
    fun tabSwitch_cancelsInFlightCountJobs_andPreventsStaleStateMutation() = runTest {
        val matchesA = makeMatches("provider-a", 4)
        val matchesB = makeMatches("provider-b", 4)
        val panelState = DanmakuPanelState()
        panelState.manualSearchSuccess(
            listOf(
                DanmakuSourceSearchResult("provider-a", "A", matchesA, error = null),
                DanmakuSourceSearchResult("provider-b", "B", matchesB, error = null),
            ),
        )

        val gateA = CompletableDeferred<Unit>()
        var cancelledA = 0
        val useCase = countUseCase { providerId, _ ->
                if (providerId == "provider-a") {
                    try {
                        gateA.await()
                        DomainResult.Success(999)
                    } catch (e: CancellationException) {
                        cancelledA += 1
                        throw e
                    }
                } else {
                    DomainResult.Success(10)
                }
        }
        val loader = PlayerDanmakuCountLoader(
            scope = this,
            useCase = useCase,
            panelState = panelState,
        )

        loader.requestCounts(ManualCountLoadRequest("provider-a", matchesA))
        runCurrent()
        assertEquals(4, panelState.manualCounts.size)
        assertTrue(panelState.manualCounts.values.all { it == DanmakuCountState.Loading })

        // Switch to Tab B while Tab A fetches are suspended.
        loader.onActiveTabChanged("provider-b")
        loader.requestCounts(ManualCountLoadRequest("provider-b", matchesB))
        advanceUntilIdle()

        assertEquals(4, cancelledA, "all in-flight jobs for Tab A must be cancelled on tab switch")
        // Tab A loading entries must be cleared (so returning to Tab A can reload them), and Tab B loaded.
        matchesA.forEach { match ->
            val key = DanmakuPanelState.countKey(match.providerId, match.episodeId)
            assertFalse(key in panelState.manualCounts, "cancelled Tab A Loading key must be cleared")
        }
        matchesB.forEach { match ->
            val key = DanmakuPanelState.countKey(match.providerId, match.episodeId)
            assertEquals(DanmakuCountState.Loaded(10), panelState.manualCounts[key])
        }
    }

    @Test
    fun newSearchAndReset_cancelsInFlightCountJobs_andRejectsStaleGenerationWrites() = runTest {
        val gen1Matches = makeMatches("provider-a", 4)
        val gen2Matches = makeMatches("provider-a", 2)
        val panelState = DanmakuPanelState()
        panelState.manualSearchSuccess(
            listOf(DanmakuSourceSearchResult("provider-a", "A", gen1Matches, error = null)),
        )
        val gen1 = panelState.manualSearchGeneration

        val gate = CompletableDeferred<Unit>()
        var cancelledCount = 0
        val useCase = countUseCase { _, _ ->
                try {
                    gate.await()
                    DomainResult.Success(500)
                } catch (e: CancellationException) {
                    cancelledCount += 1
                    throw e
                }
        }
        val loader = PlayerDanmakuCountLoader(
            scope = this,
            useCase = useCase,
            panelState = panelState,
        )

        loader.requestCounts(ManualCountLoadRequest("provider-a", gen1Matches))
        runCurrent()

        // New search arrives: increments generation and clears manualCounts.
        panelState.manualSearchSuccess(
            listOf(DanmakuSourceSearchResult("provider-a", "A", gen2Matches, error = null)),
        )
        loader.onSearchGenerationChanged(panelState.manualSearchGeneration)
        advanceUntilIdle()

        assertEquals(4, cancelledCount, "generation change must cancel in-flight jobs")
        assertTrue(panelState.manualCounts.isEmpty())

        // Direct stale-generation write attempt must be rejected by DanmakuPanelState.
        val staleKey = DanmakuPanelState.countKey("provider-a", "provider-a-ep-1")
        assertFalse(
            panelState.applyCountUpdates(
                updates = mapOf(staleKey to DanmakuCountState.Loaded(500)),
                expectedGeneration = gen1,
            ),
        )
        assertTrue(panelState.manualCounts.isEmpty())

        // Reset also increments generation and rejects previous generation writes.
        val gen2 = panelState.manualSearchGeneration
        panelState.resetManualSearch()
        loader.onSearchGenerationChanged(panelState.manualSearchGeneration)
        assertFalse(
            panelState.applyCountUpdates(
                updates = mapOf(staleKey to DanmakuCountState.Loaded(123)),
                expectedGeneration = gen2,
            ),
        )
    }

    @Test
    fun batchedUpdates_triggerSortVersionOnlyOnLoadedChanges_andPreserveAdr0033Ranking() = runTest {
        val matches = listOf(
            DanmakuMatch(episodeId = "ep-low-score-high-count", title = "Low Score", score = 0.7, providerId = "p"),
            DanmakuMatch(episodeId = "ep-tie-small", title = "Tie Small", score = 0.9, providerId = "p"),
            DanmakuMatch(episodeId = "ep-tie-large", title = "Tie Large", score = 0.9, providerId = "p"),
            DanmakuMatch(episodeId = "ep-tie-failed", title = "Tie Failed", score = 0.9, providerId = "p"),
        )
        val panelState = DanmakuPanelState()
        panelState.manualSearchSuccess(
            listOf(DanmakuSourceSearchResult("p", "P", matches, error = null)),
        )
        val initialSortVersion = panelState.manualCountsSortVersion

        // Marking Loading must NOT increment sort version.
        val keys = matches.map { DanmakuPanelState.countKey(it.providerId, it.episodeId) }
        assertTrue(panelState.beginCounts(keys, expectedGeneration = panelState.manualSearchGeneration))
        assertEquals(initialSortVersion, panelState.manualCountsSortVersion)

        // Marking Failed must NOT increment sort version.
        assertTrue(
            panelState.applyCountUpdates(
                mapOf(DanmakuPanelState.countKey("p", "ep-tie-failed") to DanmakuCountState.Failed),
                expectedGeneration = panelState.manualSearchGeneration,
            ),
        )
        assertEquals(initialSortVersion, panelState.manualCountsSortVersion)

        // Bulk Loaded batch increments sort version ONCE.
        assertTrue(
            panelState.applyCountUpdates(
                mapOf(
                    DanmakuPanelState.countKey("p", "ep-low-score-high-count") to DanmakuCountState.Loaded(9_999),
                    DanmakuPanelState.countKey("p", "ep-tie-small") to DanmakuCountState.Loaded(50),
                    DanmakuPanelState.countKey("p", "ep-tie-large") to DanmakuCountState.Loaded(800),
                ),
                expectedGeneration = panelState.manualSearchGeneration,
            ),
        )
        assertEquals(initialSortVersion + 1L, panelState.manualCountsSortVersion)

        // Exact ADR-0033 §13 ranking: score desc first, then Loaded count desc (Failed = Int.MIN_VALUE).
        val ranked = sortManualDanmakuMatches(matches, panelState.manualCounts)
        assertEquals(
            listOf("ep-tie-large", "ep-tie-small", "ep-tie-failed", "ep-low-score-high-count"),
            ranked.map { it.episodeId },
        )

        // Re-applying identical Loaded values must NOT bump sort version.
        assertFalse(
            panelState.applyCountUpdates(
                mapOf(DanmakuPanelState.countKey("p", "ep-tie-large") to DanmakuCountState.Loaded(800)),
                expectedGeneration = panelState.manualSearchGeneration,
            ),
        )
        assertEquals(initialSortVersion + 1L, panelState.manualCountsSortVersion)
    }

    @Test
    fun batchFlushDelay_coalescesWaveIntoSingleSortVersionIncrement() = runTest {
        val matches = makeMatches("provider-a", 8)
        val panelState = DanmakuPanelState()
        panelState.manualSearchSuccess(
            listOf(DanmakuSourceSearchResult("provider-a", "A", matches, error = null)),
        )
        val initialSortVersion = panelState.manualCountsSortVersion

        val useCase = countUseCase { _, episodeId ->
            DomainResult.Success(episodeId.substringAfterLast("-").toInt() * 10)
        }
        val loader = PlayerDanmakuCountLoader(
            scope = this,
            useCase = useCase,
            panelState = panelState,
            concurrencySemaphore = Semaphore(4),
            batchFlushDelayMs = DEFAULT_COUNT_BATCH_FLUSH_DELAY_MS,
        )

        loader.requestCounts(ManualCountLoadRequest("provider-a", matches))
        advanceTimeBy(1L)
        advanceUntilIdle()

        assertEquals(8, panelState.manualCounts.size)
        assertEquals(
            initialSortVersion + 1L,
            panelState.manualCountsSortVersion,
            "all 8 coalesced completions should trigger only 1 sort version increment",
        )
    }
}
