package me.paxton.yanamix.data.sync

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.CachedMediaUserState
import me.paxton.yanamix.data.cache.RestoredWatchedState
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.resolveEffectiveWatchStatus
import me.paxton.yanamix.data.cache.selectEffectiveUserStates
import me.paxton.yanamix.data.cache.toDetailUserState
import me.paxton.yanamix.data.cache.toRestoredWatchedState
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.currentTraceId
import kotlin.io.path.createTempDirectory

@OptIn(ExperimentalCoroutinesApi::class)
class PendingOperationStoreTest {
    @Test
    fun coalescingMovesPendingRowToTailAndPreservesAttemptAndCreationTime() = runTest {
        var now = 100L
        val store = PendingOperationStore(YanamixCache(newDriver()), clock = { now })
        val first = store.enqueue(input(payload = progressPayload(10_000L), kind = PendingOperationKind.SetProgress))
        store.markInFlight(first.id)
        store.markRetry(
            id = first.id,
            nextAttemptAtEpochMs = 500L,
            errorKind = "ResponseFailure",
            errorDetail = "500",
            responseReceivedAtEpochMs = 200L,
        )

        now = 300L
        val replacement = store.enqueue(input(payload = progressPayload(20_000L), kind = PendingOperationKind.SetProgress))

        assertTrue(replacement.id > first.id)
        assertEquals(1L, replacement.attemptCount)
        assertEquals(100L, replacement.createdAtEpochMs)
        assertNull(replacement.nextAttemptAtEpochMs)

        store.markInFlight(replacement.id)
        store.markRetry(
            id = replacement.id,
            nextAttemptAtEpochMs = 900L,
            errorKind = "ResponseFailure",
            errorDetail = "500",
            responseReceivedAtEpochMs = 400L,
        )
        now = 500L
        val secondReplacement = store.enqueue(input(payload = progressPayload(30_000L), kind = PendingOperationKind.SetProgress))
        assertTrue(secondReplacement.id > replacement.id)
        assertEquals(2L, secondReplacement.attemptCount)
        assertEquals(100L, secondReplacement.createdAtEpochMs)
    }

    @Test
    fun sevenHundredTwentyProgressUpdatesKeepOneRowAndStrictlyIncreaseIds() = runTest {
        var now = 0L
        val store = PendingOperationStore(YanamixCache(newDriver()), clock = { now })
        val ids = buildList {
            repeat(720) { index ->
                now += 10_000L
                add(store.enqueue(input(payload = progressPayload(index.toLong()), kind = PendingOperationKind.SetProgress)).id)
            }
        }

        assertEquals(1L, store.countByBucket("server-1", "user-1", "media-1"))
        assertTrue(ids.zipWithNext().all { (previous, current) -> current > previous })
    }

    @Test
    fun watchedAndProgressOverlayUsesTheLatestIntentInBothDirections() = runTest {
        val firstCache = YanamixCache(newDriver())
        val firstStore = PendingOperationStore(firstCache, clock = { 100L })
        firstStore.enqueue(input(payload = progressPayload(10_000L), kind = PendingOperationKind.SetProgress))
        firstStore.enqueue(input(payload = WatchStatus.Watched.name, kind = PendingOperationKind.SetWatched))
        val watchedWins = firstCache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.Watched.name, watchedWins.watched_status)
        assertNull(watchedWins.playback_position_ms)

        val secondCache = YanamixCache(newDriver())
        val secondStore = PendingOperationStore(secondCache, clock = { 100L })
        secondStore.enqueue(input(payload = WatchStatus.Watched.name, kind = PendingOperationKind.SetWatched))
        secondStore.enqueue(input(payload = progressPayload(20_000L), kind = PendingOperationKind.SetProgress))
        val progressWins = secondCache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.Watched.name, progressWins.watched_status)
        assertEquals(20_000L, progressWins.playback_position_ms)
    }

    @Test
    fun latestProgressNullDurationDoesNotFallBackToConfirmedDuration() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 100L })
        cache.cachedMediaUserStateQueries.insertOrReplace(
            "server-1", "user-1", "media-1", WatchStatus.InProgress.name,
            10_000L, 60_000L, 1_700_000_000_000L, 0L, null, 50L,
        )
        store.enqueue(
            input(
                payload = progressPayload(positionMs = 20_000L, durationMs = null),
                kind = PendingOperationKind.SetProgress,
            ),
        )

        val effective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(20_000L, effective.playback_position_ms)
        assertNull(effective.playback_duration_ms)
    }

    @Test
    fun allNullProgressPayloadIsRejectedByTheEffectiveProjection() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 100L })
        store.enqueue(
            input(
                payload = Json.encodeToString(PendingProgressPayload(null, null, null)),
                kind = PendingOperationKind.SetProgress,
            ),
        )

        assertFailsWith<IllegalArgumentException> {
            cache.cachedMediaUserStateQueries
                .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
                .executeAsOne()
        }
    }

    @Test
    fun pendingInFlightAndConfirmedProgressWithNullWatchedStatusRestoresInProgressWithoutFakingStatus() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 100L })
        cache.cachedMediaUserStateQueries.insertOrReplace(
            server_id = "server-1",
            user_id = "user-1",
            media_id = "media-1",
            watched_status = null,
            playback_position_ms = null,
            playback_duration_ms = null,
            last_played_epoch_ms = null,
            is_favorite = 0L,
            unplayed_item_count = null,
            cached_at_epoch_ms = 50L,
        )
        val pending = store.enqueue(
            input(
                payload = progressPayload(
                    positionMs = 25_000L,
                    durationMs = 90_000L,
                    lastPlayedEpochMs = 1_700_000_000_000L,
                ),
                kind = PendingOperationKind.SetProgress,
            ),
        )
        val scope = CacheScope(ServerId("server-1"), UserId("user-1"))

        val pendingEffective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertNull(pendingEffective.watched_status)
        val pendingDetailState = assertNotNull(pendingEffective.toDetailUserState(scope))
        val pendingWatched = assertNotNull(pendingDetailState.watchedState)
        assertEquals(WatchStatus.InProgress, pendingWatched.status)
        assertEquals(PlaybackPosition(25_000.milliseconds, 90_000.milliseconds), pendingWatched.position)
        assertEquals(Instant.fromEpochMilliseconds(1_700_000_000_000L), pendingWatched.lastPlayedDate)

        store.markInFlight(pending.id)
        val inFlightEffective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertNull(inFlightEffective.watched_status)
        val inFlightDetailState = assertNotNull(inFlightEffective.toDetailUserState(scope))
        val inFlightWatched = assertNotNull(inFlightDetailState.watchedState)
        assertEquals(WatchStatus.InProgress, inFlightWatched.status)
        assertEquals(PlaybackPosition(25_000.milliseconds, 90_000.milliseconds), inFlightWatched.position)
        assertEquals(Instant.fromEpochMilliseconds(1_700_000_000_000L), inFlightWatched.lastPlayedDate)

        assertTrue(
            store.completeProgress(
                id = pending.id,
                positionMs = 25_000L,
                durationMs = 90_000L,
                lastPlayedEpochMs = 1_700_000_000_000L,
                responseReceivedAtEpochMs = 200L,
            ),
        )

        val storedRow = cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertNull(storedRow.watched_status, "completeProgress must not write back a fabricated watched_status")
        val confirmedEffective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertNull(confirmedEffective.watched_status)
        val confirmedDetailState = assertNotNull(confirmedEffective.toDetailUserState(scope))
        val confirmedWatched = assertNotNull(confirmedDetailState.watchedState)
        assertEquals(WatchStatus.InProgress, confirmedWatched.status)
        assertEquals(PlaybackPosition(25_000.milliseconds, 90_000.milliseconds), confirmedWatched.position)
        assertEquals(Instant.fromEpochMilliseconds(1_700_000_000_000L), confirmedWatched.lastPlayedDate)
    }

    @Test
    fun pendingAndInFlightZeroPositionProgressWithNullWatchedStatusStaysUnknown() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 100L })
        cache.cachedMediaUserStateQueries.insertOrReplace(
            server_id = "server-1",
            user_id = "user-1",
            media_id = "media-1",
            watched_status = null,
            playback_position_ms = null,
            playback_duration_ms = null,
            last_played_epoch_ms = null,
            is_favorite = 1L,
            unplayed_item_count = null,
            cached_at_epoch_ms = 50L,
        )
        val pending = store.enqueue(
            input(
                payload = progressPayload(
                    positionMs = 0L,
                    durationMs = 90_000L,
                    lastPlayedEpochMs = 1L,
                ),
                kind = PendingOperationKind.SetProgress,
            ),
        )
        val scope = CacheScope(ServerId("server-1"), UserId("user-1"))

        val pendingEffective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertNull(pendingEffective.watched_status)
        assertEquals(0L, pendingEffective.playback_position_ms)
        assertNull(assertNotNull(pendingEffective.toDetailUserState(scope)).watchedState)

        store.markInFlight(pending.id)
        val inFlightEffective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertNull(inFlightEffective.watched_status)
        assertEquals(0L, inFlightEffective.playback_position_ms)
        assertNull(assertNotNull(inFlightEffective.toDetailUserState(scope)).watchedState)
    }

    @Test
    fun resolveEffectiveWatchStatusMatchesServerPrecedence() {
        assertEquals(WatchStatus.Watched, resolveEffectiveWatchStatus(WatchStatus.Watched, null))
        assertEquals(WatchStatus.Watched, resolveEffectiveWatchStatus(WatchStatus.Watched, 0L))
        assertEquals(WatchStatus.Watched, resolveEffectiveWatchStatus(WatchStatus.Watched, -1L))
        assertEquals(WatchStatus.Watched, resolveEffectiveWatchStatus(WatchStatus.Watched, 25_000L))

        assertEquals(WatchStatus.InProgress, resolveEffectiveWatchStatus(WatchStatus.Unwatched, 25_000L))
        assertEquals(WatchStatus.Unwatched, resolveEffectiveWatchStatus(WatchStatus.Unwatched, null))
        assertEquals(WatchStatus.Unwatched, resolveEffectiveWatchStatus(WatchStatus.Unwatched, 0L))
        assertEquals(WatchStatus.Unwatched, resolveEffectiveWatchStatus(WatchStatus.Unwatched, -1L))

        assertEquals(WatchStatus.InProgress, resolveEffectiveWatchStatus(WatchStatus.InProgress, null))
        assertEquals(WatchStatus.InProgress, resolveEffectiveWatchStatus(WatchStatus.InProgress, 0L))
        assertEquals(WatchStatus.InProgress, resolveEffectiveWatchStatus(WatchStatus.InProgress, 25_000L))

        assertEquals(WatchStatus.InProgress, resolveEffectiveWatchStatus(null, 25_000L))
        assertNull(resolveEffectiveWatchStatus(null, null))
        assertNull(resolveEffectiveWatchStatus(null, 0L))
        assertNull(resolveEffectiveWatchStatus(null, -1L))
    }

    @Test
    fun cachedUnwatchedWithPositiveSetProgressAndReportStopDerivesInProgressWithoutFakingStatus() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 100L })
        val scope = CacheScope(ServerId("server-1"), UserId("user-1"))
        cache.cachedMediaUserStateQueries.insertOrReplace(
            server_id = "server-1",
            user_id = "user-1",
            media_id = "media-1",
            watched_status = WatchStatus.Unwatched.name,
            playback_position_ms = null,
            playback_duration_ms = null,
            last_played_epoch_ms = null,
            is_favorite = 0L,
            unplayed_item_count = null,
            cached_at_epoch_ms = 50L,
        )

        val progress = store.enqueue(
            input(
                payload = progressPayload(
                    positionMs = 25_000L,
                    durationMs = 90_000L,
                    lastPlayedEpochMs = 1_700_000_000_000L,
                ),
                kind = PendingOperationKind.SetProgress,
            ),
        )
        val pendingEffective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.Unwatched.name, pendingEffective.watched_status)
        assertEquals(WatchStatus.InProgress, assertNotNull(pendingEffective.toDetailUserState(scope)).watchedState?.status)

        store.markInFlight(progress.id)
        val inFlightEffective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.Unwatched.name, inFlightEffective.watched_status)
        assertEquals(WatchStatus.InProgress, assertNotNull(inFlightEffective.toDetailUserState(scope)).watchedState?.status)

        assertTrue(
            store.completeProgress(
                id = progress.id,
                positionMs = 25_000L,
                durationMs = 90_000L,
                lastPlayedEpochMs = 1_700_000_000_000L,
                responseReceivedAtEpochMs = 200L,
            ),
        )
        val storedAfterProgress = cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(
            WatchStatus.Unwatched.name,
            storedAfterProgress.watched_status,
            "completeProgress must not write back a fabricated watched_status",
        )
        val confirmedProgressEffective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.InProgress, assertNotNull(confirmedProgressEffective.toDetailUserState(scope)).watchedState?.status)

        val stop = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = UserId("user-1"),
                mediaId = MediaId("media-1"),
                position = 40_000.milliseconds,
                duration = 90_000.milliseconds,
                playSessionId = "ps-1",
                mediaSourceId = "ms-1",
            ),
            lastPlayedEpochMs = 1_700_000_010_000L,
        )
        val pendingStopEffective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.Unwatched.name, pendingStopEffective.watched_status)
        val pendingStopWatched = assertNotNull(assertNotNull(pendingStopEffective.toDetailUserState(scope)).watchedState)
        assertEquals(WatchStatus.InProgress, pendingStopWatched.status)
        assertEquals(PlaybackPosition(40_000.milliseconds, 90_000.milliseconds), pendingStopWatched.position)

        store.markInFlight(stop.id)
        assertTrue(
            store.completeStop(
                id = stop.id,
                positionMs = 40_000L,
                durationMs = 90_000L,
                lastPlayedEpochMs = 1_700_000_010_000L,
                responseReceivedAtEpochMs = 300L,
            ),
        )
        val storedAfterStop = cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(
            WatchStatus.Unwatched.name,
            storedAfterStop.watched_status,
            "completeStop must not write back a fabricated watched_status",
        )
        val confirmedStopEffective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.InProgress, assertNotNull(confirmedStopEffective.toDetailUserState(scope)).watchedState?.status)
    }

    @Test
    fun cachedWatchedWithPositiveProgressStaysWatchedAndZeroPositionUnwatchedStaysUnwatched() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 100L })
        val scope = CacheScope(ServerId("server-1"), UserId("user-1"))
        cache.cachedMediaUserStateQueries.insertOrReplace(
            server_id = "server-1",
            user_id = "user-1",
            media_id = "watched-media",
            watched_status = WatchStatus.Watched.name,
            playback_position_ms = null,
            playback_duration_ms = null,
            last_played_epoch_ms = null,
            is_favorite = 0L,
            unplayed_item_count = null,
            cached_at_epoch_ms = 50L,
        )
        cache.cachedMediaUserStateQueries.insertOrReplace(
            server_id = "server-1",
            user_id = "user-1",
            media_id = "unwatched-zero-media",
            watched_status = WatchStatus.Unwatched.name,
            playback_position_ms = 0L,
            playback_duration_ms = 90_000L,
            last_played_epoch_ms = null,
            is_favorite = 0L,
            unplayed_item_count = null,
            cached_at_epoch_ms = 50L,
        )

        val progress = store.enqueue(
            input(
                entityId = "watched-media",
                payload = progressPayload(positionMs = 30_000L, durationMs = 90_000L, lastPlayedEpochMs = 1_500L),
                kind = PendingOperationKind.SetProgress,
            ),
        )
        val pendingWatched = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("watched-media"))
            .executeAsOne()
        assertEquals(WatchStatus.Watched, assertNotNull(pendingWatched.toDetailUserState(scope)).watchedState?.status)

        store.markInFlight(progress.id)
        assertTrue(
            store.completeProgress(
                id = progress.id,
                positionMs = 30_000L,
                durationMs = 90_000L,
                lastPlayedEpochMs = 1_500L,
                responseReceivedAtEpochMs = 200L,
            ),
        )
        val confirmedWatched = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("watched-media"))
            .executeAsOne()
        assertEquals(WatchStatus.Watched, assertNotNull(confirmedWatched.toDetailUserState(scope)).watchedState?.status)

        val unwatchedZero = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("unwatched-zero-media"))
            .executeAsOne()
        assertEquals(WatchStatus.Unwatched, assertNotNull(unwatchedZero.toDetailUserState(scope)).watchedState?.status)

        val corruptRow = CachedMediaUserState(
            server_id = "server-1",
            user_id = "user-1",
            media_id = "corrupt-media",
            watched_status = "NotAValidStatus",
            playback_position_ms = 25_000L,
            playback_duration_ms = 90_000L,
            last_played_epoch_ms = 1_500L,
            is_favorite = 0L,
            unplayed_item_count = null,
            cached_at_epoch_ms = 50L,
        )
        assertEquals(
            RestoredWatchedState.Corrupt,
            corruptRow.toRestoredWatchedState(ServerId("server-1"), UserId("user-1"), MediaId("corrupt-media")),
        )
        assertNull(corruptRow.toDetailUserState(scope))
    }

    @Test
    fun setWatchedUnwatchedFollowedBySetProgressOrReportStopDerivesInProgress() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 100L })
        val scope = CacheScope(ServerId("server-1"), UserId("user-1"))
        cache.cachedMediaUserStateQueries.insertOrReplace(
            server_id = "server-1",
            user_id = "user-1",
            media_id = "media-1",
            watched_status = WatchStatus.Watched.name,
            playback_position_ms = null,
            playback_duration_ms = null,
            last_played_epoch_ms = null,
            is_favorite = 0L,
            unplayed_item_count = null,
            cached_at_epoch_ms = 50L,
        )

        store.enqueue(
            input(
                payload = WatchStatus.Unwatched.name,
                kind = PendingOperationKind.SetWatched,
            ),
        )
        val afterUnwatched = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.Unwatched, assertNotNull(afterUnwatched.toDetailUserState(scope)).watchedState?.status)

        store.enqueue(
            input(
                payload = progressPayload(positionMs = 15_000L, durationMs = 90_000L, lastPlayedEpochMs = 2_000L),
                kind = PendingOperationKind.SetProgress,
            ),
        )
        val afterProgress = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.Unwatched.name, afterProgress.watched_status)
        assertEquals(WatchStatus.InProgress, assertNotNull(afterProgress.toDetailUserState(scope)).watchedState?.status)

        store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = UserId("user-1"),
                mediaId = MediaId("media-1"),
                position = 35_000.milliseconds,
                duration = 90_000.milliseconds,
                playSessionId = "ps-2",
                mediaSourceId = "ms-2",
            ),
            lastPlayedEpochMs = 3_000L,
        )
        val afterStop = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.Unwatched.name, afterStop.watched_status)
        val watchedAfterStop = assertNotNull(assertNotNull(afterStop.toDetailUserState(scope)).watchedState)
        assertEquals(WatchStatus.InProgress, watchedAfterStop.status)
        assertEquals(PlaybackPosition(35_000.milliseconds, 90_000.milliseconds), watchedAfterStop.position)
    }

    @Test
    fun newerManualSetWatchedOverridesEarlierProgressWithNullWatchedStatus() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 100L })
        cache.cachedMediaUserStateQueries.insertOrReplace(
            server_id = "server-1",
            user_id = "user-1",
            media_id = "media-1",
            watched_status = null,
            playback_position_ms = null,
            playback_duration_ms = null,
            last_played_epoch_ms = null,
            is_favorite = 0L,
            unplayed_item_count = null,
            cached_at_epoch_ms = 50L,
        )
        val scope = CacheScope(ServerId("server-1"), UserId("user-1"))

        val progress = store.enqueue(
            input(
                payload = progressPayload(
                    positionMs = 25_000L,
                    durationMs = 90_000L,
                    lastPlayedEpochMs = 1_700_000_000_000L,
                ),
                kind = PendingOperationKind.SetProgress,
            ),
        )
        store.markInFlight(progress.id)
        val manualWatched = store.enqueue(
            input(
                payload = WatchStatus.Watched.name,
                kind = PendingOperationKind.SetWatched,
            ),
        )

        val effectiveWhilePending = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.Watched.name, effectiveWhilePending.watched_status)
        assertNull(effectiveWhilePending.playback_position_ms)
        val detailWhilePending = assertNotNull(effectiveWhilePending.toDetailUserState(scope))
        assertEquals(WatchStatus.Watched, detailWhilePending.watchedState?.status)
        assertNull(detailWhilePending.watchedState?.position)

        // Even if the older InFlight SetProgress finishes first, the newer manual SetWatched
        // remains Pending/InFlight and keeps winning in the effective state.
        assertTrue(
            store.completeProgress(
                id = progress.id,
                positionMs = 25_000L,
                durationMs = 90_000L,
                lastPlayedEpochMs = 1_700_000_000_000L,
                responseReceivedAtEpochMs = 150L,
            ),
        )
        store.markInFlight(manualWatched.id)
        val effectiveWhileWatchedInFlight = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.Watched.name, effectiveWhileWatchedInFlight.watched_status)
        assertNull(effectiveWhileWatchedInFlight.playback_position_ms)
        val detailWhileWatchedInFlight = assertNotNull(effectiveWhileWatchedInFlight.toDetailUserState(scope))
        assertEquals(WatchStatus.Watched, detailWhileWatchedInFlight.watchedState?.status)
        assertNull(detailWhileWatchedInFlight.watchedState?.position)

        assertTrue(
            store.completeWatched(
                id = manualWatched.id,
                status = WatchStatus.Watched,
                responseReceivedAtEpochMs = 200L,
            ),
        )
        val effectiveConfirmed = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.Watched.name, effectiveConfirmed.watched_status)
        assertNull(effectiveConfirmed.playback_position_ms)
        val detailConfirmed = assertNotNull(effectiveConfirmed.toDetailUserState(scope))
        assertEquals(WatchStatus.Watched, detailConfirmed.watchedState?.status)
        assertNull(detailConfirmed.watchedState?.position)
    }

    @Test
    fun coalescingKeepsDepthAtOneAfterOneHundredWrites() = runTest {
        val store = PendingOperationStore(YanamixCache(newDriver()))

        repeat(100) { index ->
            store.enqueue(input(payload = "progress-$index", kind = PendingOperationKind.SetProgress))
        }

        assertEquals(1L, store.countByBucket("server-1", "user-1", "media-1"))
        assertEquals("progress-99", store.pendingByBucket("server-1", "user-1", "media-1").single().payload)
    }

    @Test
    fun inFlightOperationIsNotCoalescedAndProducesSuccessor() = runTest {
        val store = PendingOperationStore(YanamixCache(newDriver()))
        val first = store.enqueue(input(payload = "old", kind = PendingOperationKind.SetFavorite))
        val inFlight = store.markInFlight(first.id)
        val successor = store.enqueue(input(payload = "new", kind = PendingOperationKind.SetFavorite))

        assertEquals(PendingOperationState.InFlight, inFlight?.state)
        assertNotEquals(first.id, successor.id)
        assertEquals(2L, store.countByBucket("server-1", "user-1", "media-1"))
    }

    @Test
    fun sameEntityIsFifoWhileDifferentEntitiesRunInParallel() = runTest {
        val store = PendingOperationStore(YanamixCache(newDriver()))
        store.enqueue(input(payload = "first", kind = PendingOperationKind.SetFavorite, entityId = "media-1"))
        store.enqueue(input(payload = "second", kind = PendingOperationKind.SetWatched, entityId = "media-1"))
        val order = mutableListOf<String>()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val sameEntity = async {
            store.drainBucket("server-1", "user-1", "media-1") { operation ->
                order += operation.payload
                if (operation.payload == "first") {
                    entered.complete(Unit)
                    release.await()
                }
                PendingOperationDisposition.Succeeded
            }
        }
        entered.await()
        assertEquals(listOf("first"), order)
        release.complete(Unit)
        sameEntity.await()
        assertEquals(listOf("first", "second"), order)

        store.enqueue(input(payload = "entity-a", kind = PendingOperationKind.SetFavorite, entityId = "media-a"))
        store.enqueue(input(payload = "entity-b", kind = PendingOperationKind.SetFavorite, entityId = "media-b"))
        val enteredA = CompletableDeferred<Unit>()
        val enteredB = CompletableDeferred<Unit>()
        val releaseBoth = CompletableDeferred<Unit>()
        val entityA = async {
            store.drainBucket("server-1", "user-1", "media-a") {
                enteredA.complete(Unit)
                releaseBoth.await()
                PendingOperationDisposition.Succeeded
            }
        }
        val entityB = async {
            store.drainBucket("server-1", "user-1", "media-b") {
                enteredB.complete(Unit)
                releaseBoth.await()
                PendingOperationDisposition.Succeeded
            }
        }
        enteredA.await()
        enteredB.await()
        assertTrue(entityA.isActive && entityB.isActive)
        releaseBoth.complete(Unit)
        entityA.await()
        entityB.await()
    }

    @Test
    fun restartRecoveryResetsInFlightToPending() = runTest {
        val store = PendingOperationStore(YanamixCache(newDriver()))
        val operation = store.enqueue(input(payload = "value"))
        store.markInFlight(operation.id)

        store.recoverInFlight()

        val recovered = store.pendingByBucket("server-1", "user-1", "media-1").single()
        assertEquals(PendingOperationState.Pending, recovered.state)
        assertEquals(1L, recovered.attemptCount)
    }

    @Test
    fun restartRecoveryKeepsNewerPendingSuccessorWhenSameKeyExists() = runTest {
        val store = PendingOperationStore(YanamixCache(newDriver()))
        val first = store.enqueue(input(payload = "old"))
        store.markInFlight(first.id)
        val successor = store.enqueue(input(payload = "new"))

        store.recoverInFlight()

        val recovered = store.pendingByBucket("server-1", "user-1", "media-1").single()
        assertEquals(successor.id, recovered.id)
        assertEquals("new", recovered.payload)
        assertEquals(PendingOperationState.Pending, recovered.state)
    }

    @Test
    fun deleteSupersededOnlyDeletesTheInFlightPredecessor() = runTest {
        val store = PendingOperationStore(YanamixCache(newDriver()))
        val predecessor = store.enqueue(input(payload = "old"))
        store.markInFlight(predecessor.id)
        val successor = store.enqueue(input(payload = "new"))

        store.deleteSuperseded(predecessor.id)

        val remaining = store.pendingByBucket("server-1", "user-1", "media-1")
        assertEquals(listOf(successor.id), remaining.map { it.id })
        assertEquals("new", remaining.single().payload)

        val pending = store.enqueue(input(payload = "pending", entityId = "media-2"))
        store.deleteSuperseded(pending.id)
        assertEquals(PendingOperationState.Pending, store.pendingByBucket("server-1", "user-1", "media-2").single().state)
    }

    // 分支 2 第 3 项：InFlight 行已有同键 Pending 后继时，markRetry/markBlocked 把它改回 Pending 会违反
    // `PendingOperation_pending_coalesce_idx`。修复前两条测试都在 mark 调用处抛 SQLite 约束异常。
    @Test
    fun markRetryWithPendingSuccessorDeletesSupersededInFlightRow() = runTest {
        val store = PendingOperationStore(YanamixCache(newDriver()), clock = { 1_000L })
        val first = store.enqueue(input(payload = "true"))
        store.markInFlight(first.id)
        val successor = store.enqueue(input(payload = "false"))

        val marked = store.markRetry(
            id = first.id,
            nextAttemptAtEpochMs = 9_000L,
            errorKind = "ResponseFailure",
            errorDetail = "503",
            responseReceivedAtEpochMs = 1_000L,
        )

        assertNull(marked)
        val remaining = store.pendingByBucket("server-1", "user-1", "media-1").single()
        assertEquals(successor.id, remaining.id)
        assertEquals("false", remaining.payload)
        assertNull(remaining.nextAttemptAtEpochMs)
        assertEquals(1L, store.countByBucket("server-1", "user-1", "media-1"))
    }

    @Test
    fun markBlockedWithPendingSuccessorMovesBlockedMarkerToSuccessor() = runTest {
        val store = PendingOperationStore(YanamixCache(newDriver()), clock = { 1_000L })
        val first = store.enqueue(input(payload = "true"))
        store.markInFlight(first.id)
        val successor = store.enqueue(input(payload = "false"))

        val marked = store.markBlocked(
            id = first.id,
            errorKind = "Blocked",
            errorDetail = "expired",
            responseReceivedAtEpochMs = 1_000L,
        )

        assertNull(marked)
        val remaining = store.pendingByBucket("server-1", "user-1", "media-1").single()
        assertEquals(successor.id, remaining.id)
        assertEquals("false", remaining.payload)
        // Blocked 是重启后恢复阻塞集的唯一持久依据，被取代时必须转给后继（与 enqueue 合并保留 Blocked 同规则）。
        assertEquals("Blocked", remaining.lastErrorKind)
        assertEquals("expired", remaining.lastErrorDetail)
        assertEquals(1_000L, remaining.responseReceivedAtEpochMs)
    }

    @Test
    fun drainBucketDispositionWithSuccessorEnqueuedDuringRequestDoesNotFailCommit() = runTest {
        val store = PendingOperationStore(YanamixCache(newDriver()), clock = { 1_000L })
        store.enqueue(input(payload = "true"))
        val dispositions = listOf(
            PendingOperationDisposition.Retry(nextAttemptAtEpochMs = 9_000L, errorKind = "ResponseFailure", errorDetail = "503"),
            PendingOperationDisposition.Blocked(errorKind = "Blocked", errorDetail = "expired"),
        )
        dispositions.forEachIndexed { index, disposition ->
            val sent = mutableListOf<String>()
            store.drainBucket("server-1", "user-1", "media-1") { operation ->
                sent += operation.payload
                // 请求在途时用户再次点击：形成同键 Pending 后继。
                store.enqueue(input(payload = "after-$index"))
                disposition
            }
            assertEquals(1, sent.size)
            val remaining = store.pendingByBucket("server-1", "user-1", "media-1").single()
            assertEquals("after-$index", remaining.payload)
            assertEquals(PendingOperationState.Pending, remaining.state)
        }
        assertEquals("Blocked", store.pendingByBucket("server-1", "user-1", "media-1").single().lastErrorKind)
    }

    @Test
    fun serverDeletionDiscardsAllUsersButLogoutAndOtherUsersRemainIsolated() = runTest {
        val store = PendingOperationStore(YanamixCache(newDriver()))
        store.enqueue(input(payload = "server-1-user-1"))
        store.enqueue(input(payload = "server-1-user-2", userId = "user-2"))
        store.enqueue(input(payload = "server-2-user-1", serverId = "server-2"))

        assertEquals(1, store.pendingByBucket("server-1", "user-1", "media-1").size)
        assertTrue(store.pendingByBucket("server-1", "user-2", "media-1").isNotEmpty())
        store.deleteByServer("server-1")

        assertTrue(store.pendingByBucket("server-1", "user-1", "media-1").isEmpty())
        assertTrue(store.pendingByBucket("server-1", "user-2", "media-1").isEmpty())
        assertTrue(store.pendingByBucket("server-2", "user-1", "media-1").isNotEmpty())
    }

    @Test
    fun sqlCacheLifecycleNeverClearsPendingOperations() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache)
        store.enqueue(input(payload = "keep"))

        me.paxton.yanamix.data.cache.SqlCacheLifecycle(cache).clearAll()

        assertEquals(1L, store.countByBucket("server-1", "user-1", "media-1"))
    }

    @Test
    fun gcStatementCountDoesNotGrowWithQueueDepth() {
        val recorder = SqlStatementRecorder()
        val driver = recorder.wrap(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY))
        val cache = YanamixCache(driver)
        YanamixCache.Schema.create(driver)
        cache.cachedMediaItemQueries.insertOrIgnore(
            "server-1", "user-1", "media-1", "Title", "Movie", null, null,
            null, null, null, null, null, null, null, null,
            null, null, null, null, 1L, 1L, 1L,
        )

        recorder.reset()
        cache.cachedMediaItemQueries.deleteUnreferencedByScopeWithPendingOperations("server-1", "user-1")
        val shallowCount = recorder.statements.size

        repeat(100) { index ->
            cache.pendingOperationQueries.insert(
                "server-1", "user-1", "media-$index", "SetProgress", "0",
                "server-1\u001Fuser-1\u001Fmedia-$index\u001FSetProgress", 1L, 1L,
            )
        }
        recorder.reset()
        cache.cachedMediaItemQueries.deleteUnreferencedByScopeWithPendingOperations("server-1", "user-1")
        assertEquals(shallowCount, recorder.statements.size)
    }

    @Test
    fun pendingOperationProtectsAllMediaRowsFromReferenceSafeGc() = runTest {
        val driver = newDriver()
        val cache = YanamixCache(driver)
        driver.execute(
            null,
            """
                INSERT INTO CachedMediaItem (
                    server_id, user_id, media_id, title, type, aggregate_version,
                    projected_commit_id, cached_at_epoch_ms
                ) VALUES ('server-1', 'user-1', 'media-1', 'Title', 'Movie', 1, 1, 1)
            """.trimIndent(),
            0,
            null,
        )
        driver.execute(
            null,
            """
                INSERT INTO CachedMediaItemContribution (
                    server_id, user_id, media_id, source_key, source_kind, commit_id, cached_at_epoch_ms
                ) VALUES ('server-1', 'user-1', 'media-1', 'source-1', 'Browse', 1, 1)
            """.trimIndent(),
            0,
            null,
        )
        driver.execute(
            null,
            """
                INSERT INTO CachedMediaUserState (server_id, user_id, media_id, is_favorite, cached_at_epoch_ms)
                VALUES ('server-1', 'user-1', 'media-1', 0, 1)
            """.trimIndent(),
            0,
            null,
        )
        cache.pendingOperationQueries.insert(
            "server-1", "user-1", "media-1", "SetFavorite", "true",
            "server-1\u001Fuser-1\u001Fmedia-1\u001FSetFavorite", 1L, 1L,
        )

        cache.cachedMediaItemQueries.deleteUnreferencedByScopeWithPendingOperations("server-1", "user-1")
        cache.cachedMediaItemContributionQueries.deleteUnreferencedByScopeWithPendingOperations("server-1", "user-1")
        cache.cachedMediaUserStateQueries.deleteUnreferencedByScopeWithPendingOperations("server-1", "user-1")

        assertEquals(1, cache.cachedMediaItemQueries.selectByIds("server-1", "user-1", listOf("media-1")).executeAsList().size)
        assertEquals(1, cache.cachedMediaItemContributionQueries.selectByMediaIds("server-1", "user-1", listOf("media-1")).executeAsList().size)
        assertEquals(1, cache.cachedMediaUserStateQueries.selectByMediaIds("server-1", "user-1", listOf("media-1")).executeAsList().size)
    }

    @Test
    fun failedFavoriteDoesNotParticipateInEffectiveOverlay() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 100L })
        cache.cachedMediaUserStateQueries.insertOrReplace(
            "server-1", "user-1", "media-1", null, null, null, null, 0L, null, 10L,
        )
        val operation = store.enqueue(input(payload = "true"))
        val optimistic = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(1L, optimistic.is_favorite)

        store.markInFlight(operation.id)
        store.markFailed(operation.id, "ResponseFailure", "404", responseReceivedAtEpochMs = 200L)
        val confirmed = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(0L, confirmed.is_favorite)
        assertEquals(1, store.failedByBucket("server-1", "user-1", "media-1").size)
    }

    @Test
    fun failedFavoriteRecordSurvivesStoreRecreation() = runTest {
        val database = createTempDirectory("yanamix-pending-failure").resolve("yanamix_cache.db")
        val firstDriver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        YanamixCache.Schema.create(firstDriver)
        val firstStore = PendingOperationStore(YanamixCache(firstDriver), clock = { 100L })
        val operation = firstStore.enqueue(input(payload = "true"))
        firstStore.markInFlight(operation.id)
        firstStore.markFailed(operation.id, "ResponseFailure", "404", responseReceivedAtEpochMs = 200L)
        firstDriver.close()

        val restartedDriver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        val restartedStore = PendingOperationStore(YanamixCache(restartedDriver), clock = { 300L })
        assertEquals(
            listOf("ResponseFailure"),
            restartedStore.failedByBucket("server-1", "user-1", "media-1").map { it.lastErrorKind },
        )
        assertEquals("404", restartedStore.failedByBucket("server-1", "user-1", "media-1").single().lastErrorDetail)
        assertEquals(1L, restartedStore.countByBucket("server-1", "user-1", "media-1"))
        restartedDriver.close()
    }

    @Test
    fun retryFailedKeepsIdAndAttemptCountButClearsNextAttemptImmediately() = runTest {
        var now = 100L
        val store = PendingOperationStore(YanamixCache(newDriver()), clock = { now })
        val operation = store.enqueue(input(payload = "true"))
        store.markInFlight(operation.id)
        now = 200L
        store.markFailed(operation.id, "ResponseFailure", "404", responseReceivedAtEpochMs = now)

        now = 300L
        val retried = assertIs<DomainResult.Success<PendingOperationStore.FailedRetryResult>>(store.retryFailed(operation.id)).value
        assertTrue(retried is PendingOperationStore.FailedRetryResult.Requeued)
        val record = (retried as PendingOperationStore.FailedRetryResult.Requeued).record
        assertEquals(operation.id, record.id)
        assertEquals(100L, record.createdAtEpochMs)
        assertEquals(300L, record.updatedAtEpochMs)
        assertEquals(1L, record.attemptCount)
        assertNull(record.nextAttemptAtEpochMs)
        assertNull(record.responseReceivedAtEpochMs)
        assertNull(record.lastErrorKind)
        assertNull(record.lastErrorDetail)
        assertEquals(PendingOperationState.Pending, record.state)
    }

    @Test
    fun enqueueDeletesPriorFailedRowWithSameCoalesceKeyAtomically() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 100L })
        cache.cachedMediaUserStateQueries.insertOrReplace(
            "server-1", "user-1", "media-1", null, null, null, null, 0L, null, 1L,
        )

        val failedFavorite = store.enqueue(input(payload = "true", kind = PendingOperationKind.SetFavorite))
        store.markInFlight(failedFavorite.id)
        store.markFailed(failedFavorite.id, "ResponseFailure", "404", responseReceivedAtEpochMs = 200L)

        // A Failed row with a different coalesce_key on the same entity must remain untouched.
        val failedWatched = store.enqueue(input(payload = WatchStatus.Watched.name, kind = PendingOperationKind.SetWatched))
        store.markInFlight(failedWatched.id)
        store.markFailed(failedWatched.id, "ResponseFailure", "404", responseReceivedAtEpochMs = 210L)

        val replacement = store.enqueue(input(payload = "false", kind = PendingOperationKind.SetFavorite))

        assertNull(cache.pendingOperationQueries.selectById(failedFavorite.id).executeAsOneOrNull())
        assertEquals(DomainResult.Success(PendingOperationStore.FailedRetryResult.NotFound), store.retryFailed(failedFavorite.id))
        assertEquals(listOf(replacement.id), store.pendingByBucket("server-1", "user-1", "media-1").map { it.id })
        assertEquals(listOf(failedWatched.id), store.failedByBucket("server-1", "user-1", "media-1").map { it.id })
        assertEquals(
            0L,
            cache.cachedMediaUserStateQueries
                .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
                .executeAsOne()
                .is_favorite,
        )
    }

    @Test
    fun markFailedWithPendingSuccessorDeletesSupersededInFlightRow() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 1_000L })
        val first = store.enqueue(input(payload = "true"))
        store.markInFlight(first.id)
        val successor = store.enqueue(input(payload = "false"))

        val marked = store.markFailed(
            id = first.id,
            errorKind = "ResponseFailure",
            errorDetail = "404",
            responseReceivedAtEpochMs = 1_000L,
        )

        assertNull(marked)
        assertNull(cache.pendingOperationQueries.selectById(first.id).executeAsOneOrNull())
        assertTrue(store.failedByBucket("server-1", "user-1", "media-1").isEmpty())
        val remaining = store.pendingByBucket("server-1", "user-1", "media-1").single()
        assertEquals(successor.id, remaining.id)
        assertEquals("false", remaining.payload)
        assertEquals(1L, store.countByBucket("server-1", "user-1", "media-1"))
    }

    @Test
    fun drainBucketDeletesSupersededFailedRowAndContinuesToNewerSuccessor() = runTest {
        val store = PendingOperationStore(YanamixCache(newDriver()), clock = { 1_000L })
        store.enqueue(input(payload = "old"))
        val processed = mutableListOf<String>()

        store.drainBucket("server-1", "user-1", "media-1") { operation ->
            processed += operation.payload
            if (operation.payload == "old") {
                store.enqueue(input(payload = "new"))
                PendingOperationDisposition.Failed(errorKind = "ResponseFailure", errorDetail = "404")
            } else {
                PendingOperationDisposition.Succeeded
            }
        }

        assertEquals(listOf("old", "new"), processed)
        assertTrue(store.failedByBucket("server-1", "user-1", "media-1").isEmpty())
        assertEquals(0L, store.countByBucket("server-1", "user-1", "media-1"))
    }

    @Test
    fun retryFailedDeletesObsoleteFailedRowWhenNewerPendingIntentExists() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 100L })
        cache.cachedMediaUserStateQueries.insertOrReplace(
            "server-1", "user-1", "media-1", null, null, null, null, 0L, null, 1L,
        )

        val first = store.enqueue(input(payload = "true"))
        store.markInFlight(first.id)
        store.markFailed(first.id, "ResponseFailure", "404", responseReceivedAtEpochMs = 2L)
        // Seed an active Pending row for the same coalesce_key directly (e.g., pre-existing legacy DB state)
        // to exercise retryFailed's defensive Superseded branch.
        cache.pendingOperationQueries.insert(
            server_id = "server-1",
            user_id = "user-1",
            entity_id = "media-1",
            op_kind = PendingOperationKind.SetFavorite.name,
            payload = "false",
            coalesce_key = first.coalesceKey,
            created_at_epoch_ms = 100L,
            updated_at_epoch_ms = 100L,
        )
        val newer = store.pendingByBucket("server-1", "user-1", "media-1").single()

        val retryResult = assertIs<DomainResult.Success<PendingOperationStore.FailedRetryResult>>(store.retryFailed(first.id)).value
        assertEquals(PendingOperationStore.FailedRetryResult.Superseded, retryResult)
        assertNull(cache.pendingOperationQueries.selectById(first.id).executeAsOneOrNull())
        assertEquals(listOf(newer.id), store.pendingByBucket("server-1", "user-1", "media-1").map { it.id })
        assertEquals(
            0L,
            cache.cachedMediaUserStateQueries
                .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
                .executeAsOne()
                .is_favorite,
        )
    }

    @Test
    fun enqueueProgressPrunesOlderFailedWatchedAndOnlyReplaysNewerIntent() = runTest {
        var now = 100L
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { now })

        val failedWatched = store.enqueue(input(payload = WatchStatus.Watched.name, kind = PendingOperationKind.SetWatched))
        store.markInFlight(failedWatched.id)
        now = 200L
        store.markFailed(failedWatched.id, "ResponseFailure", "500", responseReceivedAtEpochMs = now)

        now = 300L
        val pendingProgress = store.enqueue(input(payload = progressPayload(25_000L), kind = PendingOperationKind.SetProgress))

        assertNull(cache.pendingOperationQueries.selectById(failedWatched.id).executeAsOneOrNull())
        assertTrue(store.failedByBucket("server-1", "user-1", "media-1").isEmpty())
        now = 400L
        assertEquals(DomainResult.Success(PendingOperationStore.FailedRetryResult.NotFound), store.retryFailed(failedWatched.id))
        assertEquals(
            listOf(pendingProgress.id),
            store.pendingByBucket("server-1", "user-1", "media-1").map { it.id },
        )

        val effective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertNull(effective.watched_status)
        assertEquals(25_000L, effective.playback_position_ms)

        val replayOrder = mutableListOf<PendingOperationKind>()
        store.drainBucket("server-1", "user-1", "media-1") { operation ->
            replayOrder += operation.kind
            PendingOperationDisposition.Succeeded
        }
        assertEquals(listOf(PendingOperationKind.SetProgress), replayOrder)
    }

    @Test
    fun enqueueWatchedPrunesOlderFailedProgressAndOnlyReplaysNewerIntent() = runTest {
        var now = 100L
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { now })

        val failedProgress = store.enqueue(input(payload = progressPayload(25_000L), kind = PendingOperationKind.SetProgress))
        store.markInFlight(failedProgress.id)
        now = 200L
        store.markFailed(failedProgress.id, "ResponseFailure", "500", responseReceivedAtEpochMs = now)

        now = 300L
        val pendingWatched = store.enqueue(input(payload = WatchStatus.Watched.name, kind = PendingOperationKind.SetWatched))

        assertNull(cache.pendingOperationQueries.selectById(failedProgress.id).executeAsOneOrNull())
        assertTrue(store.failedByBucket("server-1", "user-1", "media-1").isEmpty())
        now = 400L
        assertEquals(DomainResult.Success(PendingOperationStore.FailedRetryResult.NotFound), store.retryFailed(failedProgress.id))
        assertEquals(
            listOf(pendingWatched.id),
            store.pendingByBucket("server-1", "user-1", "media-1").map { it.id },
        )

        val effective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.Watched.name, effective.watched_status)
        assertNull(effective.playback_position_ms)

        val replayOrder = mutableListOf<PendingOperationKind>()
        store.drainBucket("server-1", "user-1", "media-1") { operation ->
            replayOrder += operation.kind
            PendingOperationDisposition.Succeeded
        }
        assertEquals(listOf(PendingOperationKind.SetWatched), replayOrder)
    }

    @Test
    fun discardFailedDeletesOnlySelectedRow() = runTest {
        val store = PendingOperationStore(YanamixCache(newDriver()))
        val first = store.enqueue(input(payload = "first", entityId = "media-1"))
        store.markInFlight(first.id)
        store.markFailed(first.id, "ResponseFailure", "404")
        val second = store.enqueue(input(payload = "second", entityId = "media-2"))
        store.markInFlight(second.id)
        store.markFailed(second.id, "ResponseFailure", "404")

        assertEquals(DomainResult.Success(true), store.discardFailed(first.id))
        assertTrue(store.failedByBucket("server-1", "user-1", "media-1").isEmpty())
        assertEquals(1, store.failedByBucket("server-1", "user-1", "media-2").size)
    }

    @Test
    fun olderFavoriteResponseCannotOverwriteNewerConfirmation() = runTest {
        val cache = YanamixCache(newDriver())
        cache.cachedMediaUserStateQueries.insertOrReplace(
            "server-1", "user-1", "media-1", null, null, null, null, 0L, null, 500L,
        )
        val store = PendingOperationStore(cache, clock = { 600L })
        val operation = store.enqueue(input(payload = "true"))
        store.markInFlight(operation.id)
        store.completeFavorite(operation.id, favorite = true, responseReceivedAtEpochMs = 400L)

        assertEquals(
            0L,
            cache.cachedMediaUserStateQueries.selectByMediaIds("server-1", "user-1", listOf("media-1"))
                .executeAsOne().is_favorite,
        )
        assertEquals(500L, cache.cachedMediaUserStateQueries.selectByMediaIds("server-1", "user-1", listOf("media-1"))
            .executeAsOne().cached_at_epoch_ms)
    }

    @Test
    fun replayingSetFavoriteTwiceHasSameFinalConfirmationAsOnce() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 100L })
        suspend fun replay() {
            val operation = store.enqueue(input(payload = "true"))
            store.markInFlight(operation.id)
            store.completeFavorite(operation.id, favorite = true, responseReceivedAtEpochMs = 200L)
        }

        replay()
        val once = cache.cachedMediaUserStateQueries.selectByMediaIds("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        replay()
        val twice = cache.cachedMediaUserStateQueries.selectByMediaIds("server-1", "user-1", listOf("media-1"))
            .executeAsOne()

        assertEquals(once.is_favorite, twice.is_favorite)
        assertEquals(once.cached_at_epoch_ms, twice.cached_at_epoch_ms)
        assertEquals(0L, store.countByBucket("server-1", "user-1", "media-1"))
    }

    @Test
    fun replayingSetWatchedTwiceHasSameFinalConfirmationAsOnce() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 100L })

        suspend fun replay() {
            val operation = store.enqueue(input(payload = WatchStatus.Watched.name, kind = PendingOperationKind.SetWatched))
            store.markInFlight(operation.id)
            store.completeWatched(operation.id, WatchStatus.Watched, responseReceivedAtEpochMs = 200L)
        }

        replay()
        val once = cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        replay()
        val twice = cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-1"))
            .executeAsOne()

        assertEquals(once.watched_status, twice.watched_status)
        assertEquals(once.playback_position_ms, twice.playback_position_ms)
        assertEquals(once.playback_duration_ms, twice.playback_duration_ms)
        assertEquals(once.last_played_epoch_ms, twice.last_played_epoch_ms)
        assertEquals(once.cached_at_epoch_ms, twice.cached_at_epoch_ms)
        assertEquals(0L, store.countByBucket("server-1", "user-1", "media-1"))
    }

    @Test
    fun olderWatchedResponseCannotOverwriteNewerConfirmation() = runTest {
        val cache = YanamixCache(newDriver())
        cache.cachedMediaUserStateQueries.insertOrReplace(
            "server-1", "user-1", "media-1", WatchStatus.Unwatched.name,
            30_000L, 60_000L, 1_700_000_000_000L, 0L, null, 500L,
        )
        val store = PendingOperationStore(cache, clock = { 600L })
        val operation = store.enqueue(input(payload = WatchStatus.Watched.name, kind = PendingOperationKind.SetWatched))
        store.markInFlight(operation.id)
        store.completeWatched(operation.id, WatchStatus.Watched, responseReceivedAtEpochMs = 400L)

        val confirmed = cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.Unwatched.name, confirmed.watched_status)
        assertEquals(30_000L, confirmed.playback_position_ms)
        assertEquals(60_000L, confirmed.playback_duration_ms)
        assertEquals(1_700_000_000_000L, confirmed.last_played_epoch_ms)
        assertEquals(500L, confirmed.cached_at_epoch_ms)
    }

    @Test
    fun favoriteAndWatchedPendingOverlaysCoexistInOneEffectiveProjection() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 100L })
        cache.cachedMediaUserStateQueries.insertOrReplace(
            "server-1", "user-1", "media-1", WatchStatus.InProgress.name,
            10_000L, 20_000L, 1_700_000_000_000L, 0L, null, 10L,
        )
        store.enqueue(input(payload = "true", kind = PendingOperationKind.SetFavorite))
        store.enqueue(input(payload = WatchStatus.Watched.name, kind = PendingOperationKind.SetWatched))

        val effective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(1L, effective.is_favorite)
        assertEquals(WatchStatus.Watched.name, effective.watched_status)
        assertNull(effective.playback_position_ms)
        assertNull(effective.playback_duration_ms)
        assertNull(effective.last_played_epoch_ms)
    }

    @Test
    fun enqueueUsesConstantStatementBoundRegardlessOfExistingDepth() = runTest {
        val recorder = SqlStatementRecorder()
        val cache = YanamixCache(recorder.wrap(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)))
        YanamixCache.Schema.create(recorder.delegate)
        val store = PendingOperationStore(cache)
        val counts = mutableListOf<Int>()
        val totalCounts = mutableListOf<Int>()
        repeat(100) { index ->
            recorder.reset()
            store.enqueue(input(payload = "$index", kind = PendingOperationKind.SetProgress))
            // Keep the original P4 queue budget. P5h additionally must check whether a readable
            // summary exists; this no-summary fixture takes exactly one indexed summary SELECT.
            val summarySelects = recorder.statements.count {
                it.trimStart().startsWith("SELECT ") && it.contains("FROM CachedMediaItem WHERE")
            }
            assertEquals(1, summarySelects, "Membership admission must not repeat the missing-summary lookup")
            counts += recorder.statements.size - summarySelects
            totalCounts += recorder.statements.size
        }
        assertTrue(counts.all { it <= 4 })
        assertTrue(counts.distinct().size <= 2)
        assertEquals(setOf(4, 5), totalCounts.toSet(), "One admission SELECT plus initial/coalesced queue writes")
    }

    @Test
    fun cancelPendingRefusesInFlightRowAndLeavesItUntouched() = runTest {
        var now = 100L
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { now })
        val operation = store.enqueue(input(payload = "true"))
        store.markInFlight(operation.id)
        val before = cache.pendingOperationQueries.selectById(operation.id).executeAsOne()

        now = 500L
        assertEquals(DomainResult.Success(false), store.cancelPending(operation.id))

        val after = cache.pendingOperationQueries.selectById(operation.id).executeAsOne()
        assertEquals(PendingOperationState.InFlight.name, after.state)
        assertEquals(before.attempt_count, after.attempt_count)
        assertEquals(before.updated_at_epoch_ms, after.updated_at_epoch_ms)
        assertEquals(before.created_at_epoch_ms, after.created_at_epoch_ms)
    }

    @Test
    fun clearQueueRemovesPendingAndFailedButKeepsInFlight() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache)
        val pending = store.enqueue(input(payload = "true", entityId = "media-pending"))
        val inFlight = store.enqueue(input(payload = "true", entityId = "media-in-flight"))
        val failed = store.enqueue(input(payload = "true", entityId = "media-failed"))
        store.markInFlight(inFlight.id)
        store.markInFlight(failed.id)
        store.markFailed(failed.id, errorKind = "ResponseFailure", errorDetail = "404")

        val cleared = assertIs<DomainResult.Success<Int>>(store.clearQueue()).value

        // 先断言不变量（InFlight 必须活下来），再看返回的删除行数：前者是语义，后者是报数。
        assertEquals(1, cache.pendingOperationQueries.selectInFlight().executeAsList().size)
        val kept = cache.pendingOperationQueries.selectById(inFlight.id).executeAsOneOrNull()
        assertNotNull(kept)
        assertEquals(PendingOperationState.InFlight.name, kept.state)
        assertNull(cache.pendingOperationQueries.selectById(pending.id).executeAsOneOrNull())
        assertNull(cache.pendingOperationQueries.selectById(failed.id).executeAsOneOrNull())
        assertEquals(2, cleared)
    }

    @Test
    fun clearQueueByServerLeavesOtherServersUntouched() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache)
        val target = store.enqueue(input(payload = "true", serverId = "server-1", entityId = "media-1"))
        val other = store.enqueue(input(payload = "true", serverId = "server-2", entityId = "media-1"))

        assertEquals(DomainResult.Success(1), store.clearQueue("server-1"))

        assertNull(cache.pendingOperationQueries.selectById(target.id).executeAsOneOrNull())
        assertNotNull(cache.pendingOperationQueries.selectById(other.id).executeAsOneOrNull())
    }

    @Test
    fun cancelBeforeDrainMeansProcessIsNeverCalled() = runTest {
        val store = PendingOperationStore(YanamixCache(newDriver()))
        val operation = store.enqueue(input(payload = "true"))

        assertEquals(DomainResult.Success(true), store.cancelPending(operation.id))

        var processCalls = 0
        store.drainBucket("server-1", "user-1", "media-1") {
            processCalls += 1
            PendingOperationDisposition.Succeeded
        }
        assertEquals(0, processCalls)
    }

    /**
     * 顺序不变量：排空已经把行标成 InFlight 之后，取消必须为 false，且该行由 `markSucceeded`
     * 消失（而不是被取消删掉）。这条断言的是**顺序**，不是 `writeMutex` 的互斥本身——
     * `cancelPending` 在 `writeMutex` 内是代码事实（见方法头），互斥不做运行时断言。
     */
    @Test
    fun cancelDuringDrainReturnsFalseAndRowCompletesViaMarkSucceeded() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache)
        val operation = store.enqueue(input(payload = "true"))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val drain = async {
            store.drainBucket("server-1", "user-1", "media-1") {
                entered.complete(Unit)
                release.await()
                PendingOperationDisposition.Succeeded
            }
        }
        entered.await()
        assertEquals(DomainResult.Success(false), store.cancelPending(operation.id))
        assertNotNull(cache.pendingOperationQueries.selectById(operation.id).executeAsOneOrNull())

        release.complete(Unit)
        drain.await()
        assertNull(cache.pendingOperationQueries.selectById(operation.id).executeAsOneOrNull())
    }

    /**
     * `.8`：入队日志必须携带 `operation`（业务目的），否则该节点标题回退到类名 `PendingOperationStore`
     * ——写入口包上 trace 后，盒子里只剩这一条日志，标题就是它的全部可读信息。
     *
     * 三种 kind 的取值**不是新命名**：全部与执行同一次写操作的数据源层 operation 保持同一字符串
     * （`EmbyPlaybackReporter` 的「上报观看状态」/「上报播放进度」、`EmbyDatasource` 的「设置收藏状态」），
     * 使「入队」与「补发」两个盒子在查看器里描述同一件事时不换词。
     */
    @Test
    fun enqueueLogCarriesTheOperationThatNamesTheBusinessIntent() = runTest {
        val logger = RecordingAppLogger()
        val store = PendingOperationStore(YanamixCache(newDriver()), clock = { 1_000L }, logger = logger)

        store.enqueue(input(payload = "true", kind = PendingOperationKind.SetFavorite))
        store.enqueue(input(payload = WatchStatus.Watched.name, kind = PendingOperationKind.SetWatched))
        store.enqueue(input(payload = progressPayload(10_000L), kind = PendingOperationKind.SetProgress))
        store.enqueue(input(payload = progressPayload(20_000L), kind = PendingOperationKind.ReportStop))

        val operations = logger.entries
            .filter {
                it.context?.extras?.get(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS) ==
                    LogContext.PENDING_OPERATION_STATUS_ENQUEUED
            }
            .map { it.context?.operation }
        assertEquals(
            listOf("设置收藏状态", "上报观看状态", "上报播放进度", "上报播放停止"),
            operations,
            "四种 kind 的入队日志都必须带业务目的 operation，取值与数据源层写操作同字符串",
        )
    }

    @Test
    fun reportStopUsesDistinctCoalesceKeyPreservesFifoAfterProgressAndUpdatesEffectiveUserState() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 2_000L })

        val progress = store.enqueueProgress(
            me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                serverId = me.paxton.yanamix.domain.id.ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-1"),
                position = 10_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
                playSessionId = "ps-1",
                mediaSourceId = "ms-1",
            ),
            lastPlayedEpochMs = 1_500L,
        )
        val firstStop = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = me.paxton.yanamix.domain.id.ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-1"),
                position = 25_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
                playSessionId = "ps-1",
                mediaSourceId = "ms-1",
            ),
            lastPlayedEpochMs = 2_000L,
        )
        val coalescedStop = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = me.paxton.yanamix.domain.id.ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-1"),
                position = 30_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
                playSessionId = "ps-1",
                mediaSourceId = "ms-1",
            ),
            lastPlayedEpochMs = 2_500L,
        )

        val bucket = store.pendingByBucket("server-1", "user-1", "media-1")
        assertEquals(listOf(PendingOperationKind.SetProgress, PendingOperationKind.ReportStop), bucket.map { it.kind })
        assertTrue(progress.id < firstStop.id)
        assertTrue(firstStop.id < coalescedStop.id)
        assertEquals(30_000L, decodePendingStopPayload(bucket.last().payload).positionMs)

        val effective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(30_000L, effective.playback_position_ms)
        assertEquals(60_000L, effective.playback_duration_ms)
        assertEquals(2_500L, effective.last_played_epoch_ms)

        store.markInFlight(coalescedStop.id)
        assertTrue(
            store.completeStop(
                id = coalescedStop.id,
                positionMs = 30_000L,
                durationMs = 60_000L,
                lastPlayedEpochMs = 2_500L,
                responseReceivedAtEpochMs = 3_000L,
            ),
        )
        val confirmed = cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(30_000L, confirmed.playback_position_ms)
        assertEquals(60_000L, confirmed.playback_duration_ms)
        assertEquals(2_500L, confirmed.last_played_epoch_ms)
        assertNull(cache.pendingOperationQueries.selectById(coalescedStop.id).executeAsOneOrNull())
    }

    @Test
    fun sameSessionStopCleansUpOnlyMatchingPendingProgressAndSuppressesLateSameSessionProgress() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 2_000L })
        val server = me.paxton.yanamix.domain.id.ServerId("server-1")
        val user = me.paxton.yanamix.domain.id.UserId("user-1")
        val media = me.paxton.yanamix.domain.id.MediaId("media-cleanup")

        // 1. Same-session Pending progress is deleted atomically when ReportStop enqueues.
        val p1 = store.enqueueProgressForSession(
            me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                serverId = server,
                userId = user,
                mediaId = media,
                position = 10_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            clientPlaybackSessionId = "session-a",
            lastPlayedEpochMs = 1_500L,
        )
        assertNotNull(p1)
        val stop1 = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = server,
                userId = user,
                mediaId = media,
                position = 20_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 2_000L,
            clientPlaybackSessionId = "session-a",
        )
        assertEquals(listOf(stop1.id), store.pendingByBucket("server-1", "user-1", "media-cleanup").map { it.id })

        // 2. Late non-terminal progress from already-terminated session-a is suppressed.
        val late = store.enqueueProgressForSession(
            me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                serverId = server,
                userId = user,
                mediaId = media,
                position = 12_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            clientPlaybackSessionId = "session-a",
            lastPlayedEpochMs = 2_100L,
        )
        assertNull(late)
        assertEquals(listOf(stop1.id), store.pendingByBucket("server-1", "user-1", "media-cleanup").map { it.id })

        // 3. Different-session progress and InFlight progress are NEVER deleted by another session's stop.
        val media2 = me.paxton.yanamix.domain.id.MediaId("media-different-session")
        val pOther = store.enqueueProgressForSession(
            me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                serverId = server,
                userId = user,
                mediaId = media2,
                position = 5_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            clientPlaybackSessionId = "session-x",
            lastPlayedEpochMs = 1_000L,
        )!!
        store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = server,
                userId = user,
                mediaId = media2,
                position = 15_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 2_000L,
            clientPlaybackSessionId = "session-y",
        )
        assertEquals(
            listOf(PendingOperationKind.SetProgress, PendingOperationKind.ReportStop),
            store.pendingByBucket("server-1", "user-1", "media-different-session").map { it.kind },
        )
        assertNotNull(store.operationById(pOther.id))

        // 4. Historical Pending progress without clientPlaybackSessionId is NEVER deleted.
        val media3 = me.paxton.yanamix.domain.id.MediaId("media-legacy")
        val pLegacy = store.enqueueProgress(
            me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                serverId = server,
                userId = user,
                mediaId = media3,
                position = 5_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 1_000L,
        )
        store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = server,
                userId = user,
                mediaId = media3,
                position = 15_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 2_000L,
            clientPlaybackSessionId = "session-z",
        )
        assertNotNull(store.operationById(pLegacy.id))

        // 5. InFlight same-session progress is NEVER deleted by enqueueStop.
        val media4 = me.paxton.yanamix.domain.id.MediaId("media-inflight")
        val pInFlight = store.enqueueProgressForSession(
            me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                serverId = server,
                userId = user,
                mediaId = media4,
                position = 8_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            clientPlaybackSessionId = "session-if",
            lastPlayedEpochMs = 1_000L,
        )!!
        store.markInFlight(pInFlight.id)
        store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = server,
                userId = user,
                mediaId = media4,
                position = 18_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 2_000L,
            clientPlaybackSessionId = "session-if",
        )
        assertEquals(PendingOperationState.InFlight, store.operationById(pInFlight.id)?.state)
    }

    @Test
    fun twoConsecutiveOfflinePlaybacksKeepConsistentEffectiveProgressAndQueueState() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 2_000L })
        val server = me.paxton.yanamix.domain.id.ServerId("server-1")
        val user = me.paxton.yanamix.domain.id.UserId("user-1")
        val media = me.paxton.yanamix.domain.id.MediaId("media-two-offline")

        // First offline playback: progress at 5m, stops at 10m.
        store.enqueueProgressForSession(
            me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                serverId = server, userId = user, mediaId = media,
                position = 300_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 1_800_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            clientPlaybackSessionId = "offline-s1",
            lastPlayedEpochMs = 1_000L,
        )
        store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = server, userId = user, mediaId = media,
                position = 600_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 1_800_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 2_000L,
            clientPlaybackSessionId = "offline-s1",
        )

        // Second offline playback: progress at 15m, stops at 20m.
        store.enqueueProgressForSession(
            me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                serverId = server, userId = user, mediaId = media,
                position = 900_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 1_800_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            clientPlaybackSessionId = "offline-s2",
            lastPlayedEpochMs = 3_000L,
        )
        store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = server, userId = user, mediaId = media,
                position = 1_200_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 1_800_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 4_000L,
            clientPlaybackSessionId = "offline-s2",
        )

        val bucket = store.pendingByBucket("server-1", "user-1", "media-two-offline")
        assertEquals(listOf(PendingOperationKind.ReportStop), bucket.map { it.kind })
        assertEquals(1_200_000L, decodePendingStopPayload(bucket.single().payload).positionMs)
        val effective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-two-offline"))
            .executeAsOne()
        assertEquals(1_200_000L, effective.playback_position_ms)
    }

    @Test
    fun staleStopConfirmationDoesNotOverwriteNewerIntentWhileIntentionalSeekBackAndRewatchSucceed() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 2_000L })
        val server = me.paxton.yanamix.domain.id.ServerId("server-1")
        val user = me.paxton.yanamix.domain.id.UserId("user-1")
        val media = me.paxton.yanamix.domain.id.MediaId("media-stale-guard")

        // Session 1 stop enters InFlight at 20m.
        val stop1 = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = server, userId = user, mediaId = media,
                position = 1_200_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 1_800_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 1_000L,
            clientPlaybackSessionId = "s1",
        )
        store.markInFlight(stop1.id)

        // Session 2 intentionally rewatches / seeks back to 2m and stops while stop1 is still InFlight.
        val stop2 = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = server, userId = user, mediaId = media,
                position = 120_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 1_800_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 2_000L,
            clientPlaybackSessionId = "s2",
        )

        // Stale stop1 finishes while stop2 is still Pending: must remove stop1 row but NOT write 20m to cache.
        assertTrue(
            store.completeStop(
                id = stop1.id,
                positionMs = 1_200_000L,
                durationMs = 1_800_000L,
                lastPlayedEpochMs = 1_000L,
                responseReceivedAtEpochMs = 2_500L,
            ),
        )
        assertNull(store.operationById(stop1.id))
        assertNull(
            cache.cachedMediaUserStateQueries
                .selectByMediaIds("server-1", "user-1", listOf("media-stale-guard"))
                .executeAsOneOrNull(),
        )

        // Newer stop2 confirms at 2m (seek-back/rewatch): must update confirmed cache to 2m.
        store.markInFlight(stop2.id)
        assertTrue(
            store.completeStop(
                id = stop2.id,
                positionMs = 120_000L,
                durationMs = 1_800_000L,
                lastPlayedEpochMs = 2_000L,
                responseReceivedAtEpochMs = 3_000L,
            ),
        )
        assertEquals(
            120_000L,
            cache.cachedMediaUserStateQueries
                .selectByMediaIds("server-1", "user-1", listOf("media-stale-guard"))
                .executeAsOne()
                .playback_position_ms,
        )

        // Subsequent intentional seek-back to 30s (smaller than 2m, newer timestamps) MUST apply (not max(position)).
        val stop3 = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = server, userId = user, mediaId = media,
                position = 30_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 1_800_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 4_000L,
            clientPlaybackSessionId = "s3",
        )
        store.markInFlight(stop3.id)
        assertTrue(
            store.completeStop(
                id = stop3.id,
                positionMs = 30_000L,
                durationMs = 1_800_000L,
                lastPlayedEpochMs = 4_000L,
                responseReceivedAtEpochMs = 5_000L,
            ),
        )
        assertEquals(
            30_000L,
            cache.cachedMediaUserStateQueries
                .selectByMediaIds("server-1", "user-1", listOf("media-stale-guard"))
                .executeAsOne()
                .playback_position_ms,
        )
    }

    @Test
    fun bidirectionalWatchedAndReportStopOrderingPreservesNewestIntent() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 2_000L })
        val server = me.paxton.yanamix.domain.id.ServerId("server-1")
        val user = me.paxton.yanamix.domain.id.UserId("user-1")

        // Case A: ReportStop (id=1, InFlight) followed by manual SetWatched(Watched) (id=2, Pending).
        val stopA = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = server, userId = user, mediaId = me.paxton.yanamix.domain.id.MediaId("media-order-a"),
                position = 40_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 1_000L,
        )
        store.markInFlight(stopA.id)
        val watchedA = store.enqueue(
            input(
                payload = me.paxton.yanamix.domain.playback.WatchStatus.Watched.name,
                kind = PendingOperationKind.SetWatched,
                entityId = "media-order-a",
            ),
        )
        // Effective state must reflect newer SetWatched (position cleared, status Watched).
        val effA = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-order-a"))
            .executeAsOne()
        assertEquals("Watched", effA.watched_status)
        assertNull(effA.playback_position_ms)

        // Older stopA completes: skipped because newer SetWatched is active.
        assertTrue(store.completeStop(stopA.id, 40_000L, 60_000L, 1_000L, 2_000L))
        assertNull(
            cache.cachedMediaUserStateQueries
                .selectByMediaIds("server-1", "user-1", listOf("media-order-a"))
                .executeAsOneOrNull(),
        )
        store.markInFlight(watchedA.id)
        assertTrue(store.completeWatched(watchedA.id, me.paxton.yanamix.domain.playback.WatchStatus.Watched, 3_000L))
        val confirmedA = cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-order-a"))
            .executeAsOne()
        assertEquals("Watched", confirmedA.watched_status)
        assertNull(confirmedA.playback_position_ms)

        // Case B: Manual SetWatched(Unwatched) (id=3) followed by new playback ReportStop (id=4).
        val watchedB = store.enqueue(
            input(
                payload = me.paxton.yanamix.domain.playback.WatchStatus.Unwatched.name,
                kind = PendingOperationKind.SetWatched,
                entityId = "media-order-b",
            ),
        )
        val stopB = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = server, userId = user, mediaId = me.paxton.yanamix.domain.id.MediaId("media-order-b"),
                position = 25_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 4_000L,
        )
        val effB = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-order-b"))
            .executeAsOne()
        assertEquals(25_000L, effB.playback_position_ms)
        store.markInFlight(watchedB.id)
        // Older watchedB completes: skipped because newer ReportStop is active (symmetric with Case A).
        assertTrue(store.completeWatched(watchedB.id, me.paxton.yanamix.domain.playback.WatchStatus.Unwatched, 4_500L))
        assertNull(
            cache.cachedMediaUserStateQueries
                .selectByMediaIds("server-1", "user-1", listOf("media-order-b"))
                .executeAsOneOrNull(),
        )
        store.markInFlight(stopB.id)
        assertTrue(store.completeStop(stopB.id, 25_000L, 60_000L, 4_000L, 5_000L))
        val confirmedB = cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-order-b"))
            .executeAsOne()
        assertEquals(25_000L, confirmedB.playback_position_ms)
        assertNull(confirmedB.watched_status)
    }

    @Test
    fun cancelPendingReportStopPreservesOtherOpsAndRejectsInFlightStop() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 2_000L })
        val server = me.paxton.yanamix.domain.id.ServerId("server-1")
        val user = me.paxton.yanamix.domain.id.UserId("user-1")
        val media = me.paxton.yanamix.domain.id.MediaId("media-cancel")

        val fav = store.enqueue(input(payload = "true", kind = PendingOperationKind.SetFavorite, entityId = "media-cancel"))
        val stop = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = server, userId = user, mediaId = media,
                position = 35_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 2_000L,
        )

        // Cancelling Pending ReportStop preserves SetFavorite and rolls back derived playback position.
        assertEquals(DomainResult.Success(true), store.cancelPending(stop.id))
        assertEquals(listOf(fav.id), store.pendingByBucket("server-1", "user-1", "media-cancel").map { it.id })
        val effAfterCancel = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-cancel"))
            .executeAsOne()
        assertEquals(1L, effAfterCancel.is_favorite)
        assertNull(effAfterCancel.playback_position_ms)

        // Once ReportStop enters InFlight, cancelPending returns false and clearQueue leaves it untouched.
        val stop2 = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = server, userId = user, mediaId = media,
                position = 45_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 3_000L,
        )
        store.markInFlight(stop2.id)
        assertEquals(DomainResult.Success(false), store.cancelPending(stop2.id))
        assertEquals(DomainResult.Success(1), store.clearQueue()) // Only fav (Pending) cleared; InFlight stop2 remains.
        assertEquals(PendingOperationState.InFlight, store.operationById(stop2.id)?.state)
    }

    @Test
    fun terminatedPlaybackSessionsPreservesLateProgressIsolationAfterCompleteStopAndReleasesDeterministically() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 2_000L })
        val server = me.paxton.yanamix.domain.id.ServerId("server-1")
        val user = me.paxton.yanamix.domain.id.UserId("user-1")
        val media1 = me.paxton.yanamix.domain.id.MediaId("media-term-1")
        val media2 = me.paxton.yanamix.domain.id.MediaId("media-term-2")

        // Session s1 stops on media1 and completes quickly online.
        val stop1 = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = server, userId = user, mediaId = media1,
                position = 40_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 2_000L,
            clientPlaybackSessionId = "session-1",
        )
        assertEquals(1, store.terminatedPlaybackSessionCountForTest())
        store.markInFlight(stop1.id)
        assertTrue(store.completeStop(stop1.id, 40_000L, 60_000L, 2_000L, 2_500L))

        // Late SetProgress from s1 arriving right after fast completeStop MUST still be suppressed.
        val lateProgress1 = store.enqueueProgressForSession(
            me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                serverId = server, userId = user, mediaId = media1,
                position = 15_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            clientPlaybackSessionId = "session-1",
            lastPlayedEpochMs = 2_600L,
        )
        assertNull(lateProgress1)
        assertEquals(0L, store.countByBucket("server-1", "user-1", "media-term-1"))

        // Once a subsequent session s2 commits a stop on media2, s1 on media1 MUST STILL stay
        // protected so late progress from s1 cannot rebuild old progress or overwrite new intent.
        val stop2 = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = server, userId = user, mediaId = media2,
                position = 50_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 3_000L,
            clientPlaybackSessionId = "session-2",
        )
        assertNull(
            store.enqueueProgressForSession(
                me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                    serverId = server, userId = user, mediaId = media1,
                    position = 12_000L.let { kotlin.time.Duration.parse("${it}ms") },
                    duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
                ),
                clientPlaybackSessionId = "session-1",
                lastPlayedEpochMs = 3_050L,
            ),
            "Late progress from s1 after s2 stopped on media2 must still be suppressed",
        )
        assertEquals(0L, store.countByBucket("server-1", "user-1", "media-term-1"))
        // Even after a brand-new session s3 records new progress on media1, late progress from s1
        // must still be rejected and cannot overwrite s3's new intent.
        val newIntentS3 = store.enqueueProgressForSession(
            me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                serverId = server, userId = user, mediaId = media1,
                position = 5_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            clientPlaybackSessionId = "session-3",
            lastPlayedEpochMs = 3_060L,
        )
        assertNotNull(newIntentS3)
        assertNull(
            store.enqueueProgressForSession(
                me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                    serverId = server, userId = user, mediaId = media1,
                    position = 18_000L.let { kotlin.time.Duration.parse("${it}ms") },
                    duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
                ),
                clientPlaybackSessionId = "session-1",
                lastPlayedEpochMs = 3_070L,
            ),
            "Late progress from s1 must not overwrite newer session s3 intent on media1",
        )
        val remainingProgress = store.pendingByBucket("server-1", "user-1", "media-term-1").single()
        assertEquals(5_000L, decodePendingProgressPayload(remainingProgress.payload).positionMs)
        assertNull(
            store.enqueueProgressForSession(
                me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                    serverId = server, userId = user, mediaId = media2,
                    position = 20_000L.let { kotlin.time.Duration.parse("${it}ms") },
                    duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
                ),
                clientPlaybackSessionId = "session-2",
                lastPlayedEpochMs = 3_100L,
            ),
        )
        assertNotNull(store.operationById(stop2.id))

        // deleteByServer immediately releases all entries for that server.
        store.deleteByServer("server-1")
        assertEquals(0, store.terminatedPlaybackSessionCountForTest())

        // Lifecycle & in-flight owned reclamation (no arbitrary numeric cap):
        // Complete 4 sessions while keeping 1 active stop; sessions whose producer released are
        // reclaimed immediately on completion, while s-done-1 (whose producer has not released yet)
        // stays protected so late progress from s-done-1 cannot overwrite a new session's intent.
        val lifecycleStore = PendingOperationStore(
            cache = YanamixCache(newDriver()),
            clock = { 4_000L },
        )
        val bActive = lifecycleStore.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = server, userId = user, mediaId = me.paxton.yanamix.domain.id.MediaId("m-active"),
                position = 10_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 4_000L,
            clientPlaybackSessionId = "s-active",
        )
        for (i in 1..4) {
            val done = lifecycleStore.enqueueStop(
                me.paxton.yanamix.datasource.api.PlaybackStopReport(
                    serverId = server, userId = user, mediaId = me.paxton.yanamix.domain.id.MediaId("m-done-$i"),
                    position = 20_000L.let { kotlin.time.Duration.parse("${it}ms") },
                    duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
                ),
                lastPlayedEpochMs = 4_000L + i,
                clientPlaybackSessionId = "s-done-$i",
            )
            lifecycleStore.markInFlight(done.id)
            assertTrue(lifecycleStore.completeStop(done.id, 20_000L, 60_000L, 4_000L + i, 4_500L + i))
            // Sessions 2..4 have exited their progress producers; session 1 still has a pending late progress.
            if (i >= 2) {
                lifecycleStore.releaseTerminatedPlaybackSession("server-1", "user-1", "m-done-$i", "s-done-$i")
            }
        }
        // Only s-active (stopRowActive) + s-done-1 (producer not yet released) remain = 2 total;
        // s-done-2..s-done-4 were reclaimed immediately upon release without any numeric cap.
        assertEquals(2, lifecycleStore.terminatedPlaybackSessionCountForTest())
        assertNotNull(lifecycleStore.operationById(bActive.id))
        assertNull(
            lifecycleStore.enqueueProgressForSession(
                me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                    serverId = server, userId = user, mediaId = me.paxton.yanamix.domain.id.MediaId("m-active"),
                    position = 5_000L.let { kotlin.time.Duration.parse("${it}ms") },
                    duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
                ),
                clientPlaybackSessionId = "s-active",
                lastPlayedEpochMs = 5_000L,
            ),
        )
        // New session writes progress on m-done-1, then suspended/late progress from s-done-1 arrives:
        // s-done-1 must NOT be re-accepted or overwrite the new session's progress!
        val newSessionProgress = lifecycleStore.enqueueProgressForSession(
            me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                serverId = server, userId = user, mediaId = me.paxton.yanamix.domain.id.MediaId("m-done-1"),
                position = 7_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            clientPlaybackSessionId = "s-new-1",
            lastPlayedEpochMs = 5_100L,
        )
        assertNotNull(newSessionProgress)
        val lateOldProgress = lifecycleStore.enqueueProgressForSession(
            me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                serverId = server, userId = user, mediaId = me.paxton.yanamix.domain.id.MediaId("m-done-1"),
                position = 19_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            clientPlaybackSessionId = "s-done-1",
            lastPlayedEpochMs = 5_200L,
        )
        assertNull(
            lateOldProgress,
            "Late progress from s-done-1 must NOT be accepted or overwrite s-new-1 after 4 other stops completed",
        )
        val currentDone1Progress = lifecycleStore.pendingByBucket("server-1", "user-1", "m-done-1").single()
        assertEquals(7_000L, decodePendingProgressPayload(currentDone1Progress.payload).positionMs)

        // Once s-done-1's producer exits and releases, its terminated state is immediately reclaimed.
        lifecycleStore.releaseTerminatedPlaybackSession("server-1", "user-1", "m-done-1", "s-done-1")
        assertEquals(1, lifecycleStore.terminatedPlaybackSessionCountForTest())

        // Even if s-active's producer releases BEFORE completeStop, s-active stays protected while
        // its stop row is active and is reclaimed immediately upon completeStop.
        lifecycleStore.releaseTerminatedPlaybackSession("server-1", "user-1", "m-active", "s-active")
        assertEquals(1, lifecycleStore.terminatedPlaybackSessionCountForTest())
        lifecycleStore.markInFlight(bActive.id)
        assertTrue(lifecycleStore.completeStop(bActive.id, 10_000L, 60_000L, 4_000L, 5_500L))
        assertEquals(0, lifecycleStore.terminatedPlaybackSessionCountForTest())
    }

    @Test
    fun pausedReportProgressAfterValidationPreventsEarlyReleaseAndSuppressesLateSetProgressAfterStopCompletion() = runTest {
        val store = PendingOperationStore(
            cache = YanamixCache(newDriver()),
            clock = { 10_000L },
        )
        val releasedSessions = mutableListOf<String>()
        var gateProgressEntered: CompletableDeferred<Unit>? = null
        var gateProgressRelease: CompletableDeferred<Unit>? = null
        val stopOperationIds = mutableListOf<Long>()
        var nextClientSession = 0

        val manager = me.paxton.yanamix.playback.session.DefaultPlaybackSessionManager(
            sessionIdFactory = me.paxton.yanamix.playback.testing.FakePlaybackSessionIdFactory()::nextId,
            clientSessionIdFactory = { "client-session-${++nextClientSession}" },
            progressSink = object : me.paxton.yanamix.playback.session.PlaybackProgressSink {
                override suspend fun enqueue(
                    report: me.paxton.yanamix.datasource.api.PlaybackProgressReport,
                ): me.paxton.yanamix.domain.error.DomainResult<Unit> = enqueue(report, null)

                override suspend fun enqueue(
                    report: me.paxton.yanamix.datasource.api.PlaybackProgressReport,
                    clientPlaybackSessionId: String?,
                ): me.paxton.yanamix.domain.error.DomainResult<Unit> {
                    gateProgressEntered?.complete(Unit)
                    gateProgressRelease?.await()
                    store.enqueueProgressForSession(
                        report = report,
                        clientPlaybackSessionId = clientPlaybackSessionId,
                        lastPlayedEpochMs = 10_500L,
                    )
                    return me.paxton.yanamix.domain.error.DomainResult.Success(Unit)
                }
            },
            stopSink = object : me.paxton.yanamix.playback.session.PlaybackStopSink {
                override suspend fun enqueue(
                    report: me.paxton.yanamix.datasource.api.PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): me.paxton.yanamix.domain.error.DomainResult<me.paxton.yanamix.playback.session.PlaybackStopReceipt> {
                    val record = store.enqueueStop(
                        report = report,
                        lastPlayedEpochMs = 10_100L,
                        clientPlaybackSessionId = clientPlaybackSessionId,
                    )
                    stopOperationIds += record.id
                    return me.paxton.yanamix.domain.error.DomainResult.Success(
                        me.paxton.yanamix.playback.session.PlaybackStopReceipt(
                            operationId = record.id,
                            serverId = report.serverId,
                            userId = report.userId,
                            clientPlaybackSessionId = clientPlaybackSessionId,
                        ),
                    )
                }

                override suspend fun releaseSession(
                    serverId: ServerId,
                    userId: UserId,
                    mediaId: me.paxton.yanamix.domain.id.MediaId,
                    clientPlaybackSessionId: String,
                ) {
                    releasedSessions += clientPlaybackSessionId
                    store.releaseTerminatedPlaybackSession(
                        serverId = serverId.value,
                        userId = userId.value,
                        entityId = mediaId.value,
                        clientPlaybackSessionId = clientPlaybackSessionId,
                    )
                }
            },
        )

        fun prepareRequest(mediaId: String) = me.paxton.yanamix.playback.session.PlaybackSessionPrepareRequest(
            ref = me.paxton.yanamix.domain.id.MediaRef(ServerId("server-1"), me.paxton.yanamix.domain.id.MediaId(mediaId)),
            userId = UserId("user-1"),
            media = me.paxton.yanamix.videoplayer.api.PlayerMedia(
                id = mediaId,
                duration = 60_000.milliseconds,
                sources = listOf(
                    me.paxton.yanamix.videoplayer.api.PlayerMediaSource(
                        id = "source-1",
                        uri = "https://media.example.invalid/$mediaId.mp4",
                    ),
                ),
            ),
            reporter = me.paxton.yanamix.playback.testing.FakePlaybackReporter(),
            playSessionId = "play-session-1",
            mediaSourceId = "media-source-1",
        )

        // Case 1: reportProgress pauses after validation while reportStopped commits and completes stop.
        val s1 = assertIs<me.paxton.yanamix.domain.error.DomainResult.Success<me.paxton.yanamix.playback.session.PreparedPlaybackSession>>(
            manager.prepare(prepareRequest("media-stop-race")),
        ).value.ref
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Success<Unit>>(manager.reportStarted(s1, 5_000.milliseconds))

        val progressEntered1 = CompletableDeferred<Unit>()
        val progressRelease1 = CompletableDeferred<Unit>()
        gateProgressEntered = progressEntered1
        gateProgressRelease = progressRelease1
        val inFlightProgress1 = async {
            manager.reportProgress(
                s1,
                15_000.milliseconds,
                me.paxton.yanamix.playback.session.PlaybackProgressReportReason.Checkpoint,
            )
        }
        progressEntered1.await()

        assertIs<me.paxton.yanamix.domain.error.DomainResult.Success<Unit>>(manager.reportStopped(s1, 45_000.milliseconds))
        val stopOp1 = stopOperationIds.single()
        store.markInFlight(stopOp1)
        assertTrue(store.completeStop(stopOp1, 45_000L, 60_000L, 10_100L, 10_200L))

        // Producer has an in-flight progress write, so releaseSession must NOT have run early and
        // terminatedPlaybackSessions must retain the session key even though the stop row is inactive.
        assertEquals(emptyList(), releasedSessions)
        assertEquals(1, store.terminatedPlaybackSessionCountForTest())

        progressRelease1.complete(Unit)
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Success<Unit>>(inFlightProgress1.await())

        // Stale SetProgress must be suppressed (zero pending rows) and session key reclaimed on exit.
        assertEquals(emptyList(), store.pendingByBucket("server-1", "user-1", "media-stop-race"))
        assertEquals(listOf("client-session-1"), releasedSessions)
        assertEquals(0, store.terminatedPlaybackSessionCountForTest())

        // Case 2: reportProgress pauses after validation while close() commits and completes stop.
        val s2 = assertIs<me.paxton.yanamix.domain.error.DomainResult.Success<me.paxton.yanamix.playback.session.PreparedPlaybackSession>>(
            manager.prepare(prepareRequest("media-close-race")),
        ).value.ref
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Success<Unit>>(manager.reportStarted(s2, 20_000.milliseconds))

        val progressEntered2 = CompletableDeferred<Unit>()
        val progressRelease2 = CompletableDeferred<Unit>()
        gateProgressEntered = progressEntered2
        gateProgressRelease = progressRelease2
        val inFlightProgress2 = async {
            manager.reportProgress(
                s2,
                12_000.milliseconds,
                me.paxton.yanamix.playback.session.PlaybackProgressReportReason.Checkpoint,
            )
        }
        progressEntered2.await()

        assertIs<me.paxton.yanamix.domain.error.DomainResult.Success<Unit>>(manager.close(s2))
        val stopOp2 = stopOperationIds.last()
        store.markInFlight(stopOp2)
        assertTrue(store.completeStop(stopOp2, 20_000L, 60_000L, 10_100L, 10_200L))

        assertEquals(listOf("client-session-1"), releasedSessions)
        assertEquals(1, store.terminatedPlaybackSessionCountForTest())

        progressRelease2.complete(Unit)
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Success<Unit>>(inFlightProgress2.await())

        assertEquals(emptyList(), store.pendingByBucket("server-1", "user-1", "media-close-race"))
        assertEquals(listOf("client-session-1", "client-session-2"), releasedSessions)
        assertEquals(0, store.terminatedPlaybackSessionCountForTest())
    }

    /**
     * ADR-0051 v1.2 主判据之一：队列的全部落库工作必须跑在注入的存储上下文上，而不是调用方线程。
     *
     * 调用方是页面 Holder 的协程（`App.kt` 的 `rememberCoroutineScope()`，即 Compose 主线程调度器），
     * 故这里用两个具名单线程调度器分别充当「存储」与「界面」。覆盖 ticket §3.3 A 列出的公开写/读方法，
     * 逐条断言语句实际执行的线程名——只断言「没在界面线程上」会漏掉「根本没换线程」的替身。
     */
    @Test
    fun storageWorkRunsOnInjectedContextNotCallerThread() = runTest {
        val storageExecutor = Executors.newSingleThreadExecutor(namedDaemonThread("yanamix-store-probe"))
        val callerExecutor = Executors.newSingleThreadExecutor(namedDaemonThread("yanamix-ui-probe"))
        try {
            val recorder = StatementThreadRecorder()
            val cache = YanamixCache(recorder.wrap(newDriver()))
            val store = PendingOperationStore(
                cache = cache,
                clock = { 1_000L },
                storageContext = storageExecutor.asCoroutineDispatcher(),
            )

            val callerThreads = mutableSetOf<String>()
            withContext(callerExecutor.asCoroutineDispatcher()) {
                callerThreads += Thread.currentThread().name
                // enqueue / cancelPending
                assertEquals(DomainResult.Success(true), store.cancelPending(store.enqueue(input(payload = "true")).id))
                // enqueue / markFailed / retryFailed
                val retried = store.enqueue(input(payload = "true"))
                store.markInFlight(retried.id)
                store.markFailed(retried.id, "ResponseFailure", "404")
                assertIs<PendingOperationStore.FailedRetryResult.Requeued>(
                    assertIs<DomainResult.Success<PendingOperationStore.FailedRetryResult>>(store.retryFailed(retried.id)).value,
                )
                // markFailed / discardFailed
                store.markInFlight(retried.id)
                store.markFailed(retried.id, "ResponseFailure", "404")
                assertEquals(DomainResult.Success(true), store.discardFailed(retried.id))
                // enqueue / clearBlockedByServer / failedOperations
                val blocked = store.enqueue(input(payload = "true"))
                store.markInFlight(blocked.id)
                store.markFailed(blocked.id, "ResponseFailure", "404")
                store.clearBlockedByServer("server-1")
                assertEquals(1, assertIs<DomainResult.Success<List<PendingOperationRecord>>>(store.failedOperations()).value.size)
                // deleteByServer / clearQueue
                store.deleteByServer("server-1")
                assertEquals(DomainResult.Success(0), store.clearQueue())
            }

            assertEquals(setOf("yanamix-ui-probe"), callerThreads)
            assertTrue(recorder.statements.isNotEmpty(), "本用例必须真的产生语句，否则线程断言是空转")
            assertEquals(
                setOf("yanamix-store-probe"),
                recorder.statements.map { it.second }.toSet(),
                "队列的每条语句都必须跑在注入的存储上下文上",
            )
        } finally {
            storageExecutor.shutdown()
            callerExecutor.shutdown()
        }
    }

    /**
     * 存储被门闩挡住时，界面线程必须仍然可用——这正是本单要解决的问题本身。
     * 等门闩的上限只用来把「卡死」变成一条带消息的失败，不作为通过条件。
     */
    @Test
    fun callerThreadStaysFreeWhileStorageIsGated() = runTest {
        val storageExecutor = Executors.newSingleThreadExecutor(namedDaemonThread("yanamix-store-probe"))
        val callerExecutor = Executors.newSingleThreadExecutor(namedDaemonThread("yanamix-ui-probe"))
        // release 声明在 try 之外：任何断言失败都必须放行，否则被门闩挡住的线程会永远卡住。
        val release = CountDownLatch(1)
        try {
            val entered = CountDownLatch(1)
            val recorder = StatementThreadRecorder().apply {
                gateOn("INSERT INTO PendingOperation", entered, release)
            }
            val store = PendingOperationStore(
                cache = YanamixCache(recorder.wrap(newDriver())),
                clock = { 1_000L },
                storageContext = storageExecutor.asCoroutineDispatcher(),
            )

            val enqueue = async(callerExecutor.asCoroutineDispatcher()) {
                store.enqueue(input(payload = "true"))
            }
            assertTrue(
                entered.await(10, TimeUnit.SECONDS),
                "存储线程应已卡在被门闩挡住的写语句上",
            )

            val probeThread = callerExecutor.submit(Callable { Thread.currentThread().name })
                .get(10, TimeUnit.SECONDS)
            assertEquals("yanamix-ui-probe", probeThread, "存储被挡住期间界面线程必须还能跑别的活")

            release.countDown()
            assertEquals("true", enqueue.await().payload)
        } finally {
            release.countDown()
            storageExecutor.shutdown()
            callerExecutor.shutdown()
        }
    }

    /**
     * 顺序不变量（ticket §3.1 第 4 条）：必须**先取得业务锁、再切存储线程**。
     * 反过来的话，界面线程上先后发起的两次入队会到后台线程上抢锁，顺序可能颠倒。
     *
     * 存储上下文刻意做成「先把派发来的任务攒住、再逆序放行」——真并发下这种颠倒确实会发生，
     * 这里把它变成确定性可复现的事件。断言打在**最终落库的行值**上：合并语义下后发起者的值必须胜出。
     */
    @Test
    fun successiveEnqueuesKeepCallerOrderWhenStorageDispatchIsReordered() = runTest {
        val dispatcher = ReorderingStorageDispatcher()
        val cache = YanamixCache(StatementThreadRecorder().wrap(newDriver()))
        val store = PendingOperationStore(cache, clock = { 1_000L }, storageContext = dispatcher)
        val caller = UnconfinedTestDispatcher(testScheduler)

        val first = async(caller) {
            store.enqueue(input(payload = "true", kind = PendingOperationKind.SetWatched))
        }
        val second = async(caller) {
            store.enqueue(input(payload = "false", kind = PendingOperationKind.SetWatched))
        }

        while (dispatcher.hasPending()) {
            dispatcher.releaseReversed()
            testScheduler.runCurrent()
        }
        first.await()
        second.await()

        val rows = cache.pendingOperationQueries
            .selectPendingByBucket("server-1", "user-1", "media-1")
            .executeAsList()
        assertEquals(1, rows.size, "同一个 coalesce key 只应剩一行")
        assertEquals("false", rows.single().payload, "后发起的意图必须胜出：先取锁、再切线程")
    }

    /** 取消时机 (a)：还在等业务锁、尚未开始修改时被取消——什么都不改，也不发任何通知。 */
    @Test
    fun enqueueCancelledWhileWaitingForWriteMutexWritesNothing() = runTest {
        val storageExecutor = Executors.newSingleThreadExecutor(namedDaemonThread("yanamix-store-probe"))
        val callerExecutor = Executors.newSingleThreadExecutor(namedDaemonThread("yanamix-ui-probe"))
        // release 声明在 try 之外：任何断言失败都必须放行，否则被门闩挡住的线程会永远卡住。
        val release = CountDownLatch(1)
        try {
            val entered = CountDownLatch(1)
            val recorder = StatementThreadRecorder().apply {
                gateOn("INSERT INTO PendingOperation", entered, release)
            }
            val cache = YanamixCache(recorder.wrap(newDriver()))
            val store = PendingOperationStore(
                cache = cache,
                clock = { 1_000L },
                storageContext = storageExecutor.asCoroutineDispatcher(),
            )
            val signals = collectStoreSignals(store)

            val firstCommitted = AtomicInteger()
            val first = async(callerExecutor.asCoroutineDispatcher()) {
                store.enqueue(input(payload = "first")) { firstCommitted.incrementAndGet() }
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS), "第一个入队应已卡在写语句上并持有业务锁")

            var secondStarted = false
            var secondResult: PendingOperationRecord? = null
            val secondCommitted = AtomicInteger()
            val second = async(callerExecutor.asCoroutineDispatcher()) {
                secondStarted = true
                secondResult = store.enqueue(input(payload = "second")) { secondCommitted.incrementAndGet() }
            }
            // 界面线程能立刻接活 ⇒ 第二个协程已挂起；它内部唯一的挂起点就是等业务锁。
            callerExecutor.submit(Callable { }).get(10, TimeUnit.SECONDS)
            assertTrue(secondStarted, "第二个协程必须已经启动，否则本用例没有真的构造出「等锁」")
            assertFalse(second.isCompleted, "第二个协程此时必须挂在等锁上")

            second.cancel()
            assertFailsWith<CancellationException> { second.await() }
            release.countDown()
            assertEquals("first", first.await().payload)

            assertNull(secondResult, "被取消的调用方不得拿到返回值")
            assertEquals(0, secondCommitted.get(), "被取消的入队不得触发 onCommitted")
            assertEquals(1, signals.enqueueEvents.get(), "只有第一个入队该发唤醒")
            assertEquals(1, signals.stateChanges.get(), "只有第一个入队该发状态变更")
            val rows = cache.pendingOperationQueries
                .selectPendingByBucket("server-1", "user-1", "media-1")
                .executeAsList()
            assertEquals(listOf("first"), rows.map { it.payload }, "被取消的入队不得落任何行")
        } finally {
            release.countDown()
            storageExecutor.shutdown()
            callerExecutor.shutdown()
        }
    }

    /** 取消时机 (b)(c)：存储块已开始/已提交时被取消——修改与通知作为一个整体完成，调用方拿不到返回值。 */
    @Test
    fun enqueueCancelledDuringStorageStillCommitsAndNotifiesOnce() = runTest {
        val storageExecutor = Executors.newSingleThreadExecutor(namedDaemonThread("yanamix-store-probe"))
        val callerExecutor = Executors.newSingleThreadExecutor(namedDaemonThread("yanamix-ui-probe"))
        // release 声明在 try 之外：任何断言失败都必须放行，否则被门闩挡住的线程会永远卡住。
        val release = CountDownLatch(1)
        try {
            val entered = CountDownLatch(1)
            val committed = CountDownLatch(1)
            val recorder = StatementThreadRecorder().apply {
                gateOn("INSERT INTO PendingOperation", entered, release)
            }
            val cache = YanamixCache(recorder.wrap(newDriver()))
            val store = PendingOperationStore(
                cache = cache,
                clock = { 1_000L },
                storageContext = storageExecutor.asCoroutineDispatcher(),
            )
            val signals = collectStoreSignals(store)

            val committedCount = AtomicInteger()
            var result: PendingOperationRecord? = null
            val caller = async(callerExecutor.asCoroutineDispatcher()) {
                result = store.enqueue(input(payload = "true")) {
                    committedCount.incrementAndGet()
                    committed.countDown()
                }
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS), "写语句必须已经开始执行")

            caller.cancel()
            release.countDown()
            assertTrue(
                committed.await(10, TimeUnit.SECONDS),
                "取消不得打断已经开始的存储块：提交与 onCommitted 必须完成",
            )
            assertFailsWith<CancellationException> { caller.await() }

            assertNull(result, "被取消的调用方不得拿到返回值")
            assertEquals(1, committedCount.get(), "onCommitted 必须在提交时恰好调用一次")
            assertEquals(1, signals.enqueueEvents.get(), "提交后的唤醒必须发出且只发一次")
            assertEquals(1, signals.stateChanges.get(), "提交后的状态变更必须发出且只发一次")
            val rows = cache.pendingOperationQueries
                .selectPendingByBucket("server-1", "user-1", "media-1")
                .executeAsList()
            assertEquals(listOf("true"), rows.map { it.payload }, "行必须已经提交")
        } finally {
            release.countDown()
            storageExecutor.shutdown()
            callerExecutor.shutdown()
        }
    }

    /** 失败路径：写语句抛错时异常原样向上抛，且**不**产生任何通知、不调用回调、不落行。 */
    @Test
    fun storageExceptionPropagatesWithoutNotifications() = runTest {
        val storageExecutor = Executors.newSingleThreadExecutor(namedDaemonThread("yanamix-store-probe"))
        try {
            val recorder = StatementThreadRecorder().apply {
                failOn("INSERT INTO PendingOperation", IllegalStateException("insert failed"))
            }
            val cache = YanamixCache(recorder.wrap(newDriver()))
            val store = PendingOperationStore(
                cache = cache,
                clock = { 1_000L },
                storageContext = storageExecutor.asCoroutineDispatcher(),
            )
            val signals = collectStoreSignals(store)
            val committed = AtomicInteger()

            val thrown = assertFailsWith<Throwable> {
                store.enqueue(input(payload = "true")) { committed.incrementAndGet() }
            }

            val root = generateSequence(thrown) { it.cause }
                .firstOrNull { it is IllegalStateException }
            assertNotNull(root, "写语句的异常必须原样向上抛，不得被吞掉或替换：$thrown")
            assertEquals("insert failed", root.message)
            assertEquals(0, signals.enqueueEvents.get(), "提交失败不得发唤醒")
            assertEquals(0, signals.stateChanges.get(), "提交失败不得发状态变更")
            assertEquals(0, committed.get(), "提交失败不得触发 onCommitted")
            assertTrue(
                cache.pendingOperationQueries
                    .selectPendingByBucket("server-1", "user-1", "media-1")
                    .executeAsList()
                    .isEmpty(),
                "事务必须回滚",
            )
        } finally {
            storageExecutor.shutdown()
        }
    }

    @Test
    fun effectiveOverlayDoesNotFabricateWatchedStatusForPendingOrInFlightProgressOnReconciledRow() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 100L })
        cache.cachedMediaUserStateQueries.insertOrReplace(
            server_id = "server-1",
            user_id = "user-1",
            media_id = "media-1",
            watched_status = null,
            playback_position_ms = 0L,
            playback_duration_ms = 90_000L,
            last_played_epoch_ms = 1L,
            is_favorite = 1L,
            unplayed_item_count = null,
            cached_at_epoch_ms = 50L,
        )

        val baseline = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertNull(baseline.watched_status)
        assertEquals(0L, baseline.playback_position_ms)

        val progress = store.enqueue(
            input(
                payload = progressPayload(
                    positionMs = 25_000L,
                    durationMs = 90_000L,
                    lastPlayedEpochMs = 1_700_000_000_000L,
                ),
                kind = PendingOperationKind.SetProgress,
            ),
        )
        val pendingEffective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertNull(pendingEffective.watched_status)
        assertEquals(25_000L, pendingEffective.playback_position_ms)

        store.markInFlight(progress.id)
        val inFlightEffective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertNull(inFlightEffective.watched_status)
        assertEquals(25_000L, inFlightEffective.playback_position_ms)
    }

    @Test
    fun enqueueCrossKindPlaybackOrWatchedPrunesOlderFailedFamilyRowsButPreservesSetFavorite() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 1_000L })

        val failedFavorite = store.enqueue(input(payload = "true", kind = PendingOperationKind.SetFavorite))
        store.markInFlight(failedFavorite.id)
        store.markFailed(failedFavorite.id, "ResponseFailure", "500", responseReceivedAtEpochMs = 1_000L)

        // Enqueue ReportStop -> fails; enqueue SetWatched -> prunes failed ReportStop, keeps SetFavorite.
        val failedStop = store.enqueue(input(payload = progressPayload(30_000L), kind = PendingOperationKind.ReportStop))
        store.markInFlight(failedStop.id)
        store.markFailed(failedStop.id, "ResponseFailure", "500", responseReceivedAtEpochMs = 1_100L)

        val watched = store.enqueue(input(payload = WatchStatus.Watched.name, kind = PendingOperationKind.SetWatched))
        assertNull(store.operationById(failedStop.id))
        assertEquals(listOf(failedFavorite.id), store.failedByBucket("server-1", "user-1", "media-1").map { it.id })
        assertEquals(listOf(watched.id), store.pendingByBucket("server-1", "user-1", "media-1").map { it.id })

        // Mark watched failed, then enqueue ReportStop -> prunes failed SetWatched, keeps SetFavorite.
        store.markInFlight(watched.id)
        store.markFailed(watched.id, "ResponseFailure", "500", responseReceivedAtEpochMs = 1_200L)
        val stop2 = store.enqueue(input(payload = progressPayload(45_000L), kind = PendingOperationKind.ReportStop))
        assertNull(store.operationById(watched.id))
        assertEquals(listOf(failedFavorite.id), store.failedByBucket("server-1", "user-1", "media-1").map { it.id })
        assertEquals(listOf(stop2.id), store.pendingByBucket("server-1", "user-1", "media-1").map { it.id })

        // Mark stop2 failed, then enqueue SetProgress -> prunes failed ReportStop, keeps SetFavorite.
        store.markInFlight(stop2.id)
        store.markFailed(stop2.id, "ResponseFailure", "500", responseReceivedAtEpochMs = 1_300L)
        val progress = store.enqueue(input(payload = progressPayload(50_000L), kind = PendingOperationKind.SetProgress))
        assertNull(store.operationById(stop2.id))
        assertEquals(listOf(failedFavorite.id), store.failedByBucket("server-1", "user-1", "media-1").map { it.id })
        assertEquals(listOf(progress.id), store.pendingByBucket("server-1", "user-1", "media-1").map { it.id })

        // SetFavorite remains retryable independently of playback/watched operations.
        assertIs<PendingOperationStore.FailedRetryResult.Requeued>(
            assertIs<DomainResult.Success<PendingOperationStore.FailedRetryResult>>(store.retryFailed(failedFavorite.id)).value,
        )
    }

    @Test
    fun retryFailedRejectsStaleCrossKindRowsAfterNewerConfirmationWithinStoreAndAcrossRestart() = runTest {
        val driver = newDriver()
        val cache = YanamixCache(driver)
        val store = PendingOperationStore(cache, clock = { 2_000L })
        val signals = collectStoreSignals(store)

        // Scenario 1: Older Failed ReportStop after newer SetWatched confirmed (same store & after restart).
        val oldStop = store.enqueue(input(payload = progressPayload(20_000L), kind = PendingOperationKind.ReportStop, entityId = "media-s1"))
        store.markInFlight(oldStop.id)
        val newerWatched = store.enqueue(input(payload = WatchStatus.Watched.name, kind = PendingOperationKind.SetWatched, entityId = "media-s1"))
        // oldStop fails while newerWatched is Pending, then newerWatched confirms (pruning oldStop).
        store.markFailed(oldStop.id, "ResponseFailure", "500", responseReceivedAtEpochMs = 2_000L)
        store.markInFlight(newerWatched.id)
        assertTrue(store.completeWatched(newerWatched.id, WatchStatus.Watched, responseReceivedAtEpochMs = 2_500L))
        assertNull(store.operationById(oldStop.id), "Confirmation must prune older cross-kind Failed row")
        assertEquals(
            newerWatched.id,
            cache.pendingOperationWatermarkQueries
                .selectMaxConfirmedPlaybackOrWatchedId("server-1", "user-1", "media-s1")
                .executeAsOneOrNull(),
        )

        // Seed a legacy older Failed ReportStop row (id < newerWatched.id) to verify retryFailed guard directly.
        driver.execute(
            null,
            """
            INSERT INTO PendingOperation (
                id, server_id, user_id, entity_id, op_kind, payload, coalesce_key, state,
                created_at_epoch_ms, updated_at_epoch_ms, attempt_count,
                next_attempt_at_epoch_ms, response_received_at_epoch_ms, last_error_kind, last_error_detail
            ) VALUES (
                ${oldStop.id}, 'server-1', 'user-1', 'media-s1', 'ReportStop', '${progressPayload(20_000L)}',
                '${oldStop.coalesceKey}', 'Failed', 1000, 2000, 1, NULL, 2000, 'ResponseFailure', '500'
            )
            """.trimIndent(),
            0,
            null,
        )
        val wakeupsBeforeSameStore = signals.enqueueEvents.get()
        assertEquals(DomainResult.Success(PendingOperationStore.FailedRetryResult.Superseded), store.retryFailed(oldStop.id))
        assertNull(store.operationById(oldStop.id))
        assertEquals(wakeupsBeforeSameStore, signals.enqueueEvents.get(), "Superseded retry must not emit synchronizer wakeup")

        // Scenario 2: Older Failed SetWatched after newer ReportStop confirmed across simulated app restart.
        val oldWatched = store.enqueue(input(payload = WatchStatus.Unwatched.name, kind = PendingOperationKind.SetWatched, entityId = "media-s2"))
        store.markInFlight(oldWatched.id)
        val newerStop = store.enqueue(input(payload = progressPayload(40_000L), kind = PendingOperationKind.ReportStop, entityId = "media-s2"))
        store.markInFlight(newerStop.id)
        assertTrue(store.completeStop(newerStop.id, 40_000L, 60_000L, 2_000L, 2_500L))
        // oldWatched fails after newerStop already confirmed.
        store.markFailed(oldWatched.id, "ResponseFailure", "500", responseReceivedAtEpochMs = 2_600L)

        // Simulate app restart with a fresh PendingOperationStore on the same SQLite database.
        val restartedStore = PendingOperationStore(YanamixCache(driver), clock = { 3_000L })
        val restartedSignals = collectStoreSignals(restartedStore)
        assertEquals(DomainResult.Success(PendingOperationStore.FailedRetryResult.Superseded), restartedStore.retryFailed(oldWatched.id))
        assertNull(restartedStore.operationById(oldWatched.id))
        assertEquals(0, restartedSignals.enqueueEvents.get(), "Superseded retry after restart must not wake synchronizer")
        val confirmedS2 = cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-s2"))
            .executeAsOne()
        assertEquals(40_000L, confirmedS2.playback_position_ms)

        // Scenario 3: Older Failed SetWatched after newer SetProgress confirmed across simulated app restart.
        val oldWatchedS3 = restartedStore.enqueue(input(payload = WatchStatus.Watched.name, kind = PendingOperationKind.SetWatched, entityId = "media-s3"))
        restartedStore.markInFlight(oldWatchedS3.id)
        val newerProgress = restartedStore.enqueue(input(payload = progressPayload(15_000L), kind = PendingOperationKind.SetProgress, entityId = "media-s3"))
        restartedStore.markInFlight(newerProgress.id)
        assertTrue(restartedStore.completeProgress(newerProgress.id, 15_000L, 60_000L, 3_000L, 3_500L))
        restartedStore.markFailed(oldWatchedS3.id, "ResponseFailure", "500", responseReceivedAtEpochMs = 3_600L)

        val secondRestartStore = PendingOperationStore(YanamixCache(driver), clock = { 4_000L })
        val secondRestartSignals = collectStoreSignals(secondRestartStore)
        assertEquals(DomainResult.Success(PendingOperationStore.FailedRetryResult.Superseded), secondRestartStore.retryFailed(oldWatchedS3.id))
        assertNull(secondRestartStore.operationById(oldWatchedS3.id))
        assertEquals(0, secondRestartSignals.enqueueEvents.get())
    }

    @Test
    fun retryFailedRejectsStaleCrossKindRowWhenNewerActivePendingOrInFlightExists() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 1_000L })
        val signals = collectStoreSignals(store)

        val olderProgress = store.enqueue(input(payload = progressPayload(10_000L), kind = PendingOperationKind.SetProgress))
        store.markInFlight(olderProgress.id)
        val newerWatched = store.enqueue(input(payload = WatchStatus.Watched.name, kind = PendingOperationKind.SetWatched))
        store.markFailed(olderProgress.id, "ResponseFailure", "500", responseReceivedAtEpochMs = 1_100L)

        val wakeupsBefore = signals.enqueueEvents.get()
        assertEquals(DomainResult.Success(PendingOperationStore.FailedRetryResult.Superseded), store.retryFailed(olderProgress.id))
        assertNull(store.operationById(olderProgress.id))
        assertEquals(wakeupsBefore, signals.enqueueEvents.get())
        assertEquals(listOf(newerWatched.id), store.pendingByBucket("server-1", "user-1", "media-1").map { it.id })
    }

    @Test
    fun completeWatchedFencedSkipsLocalWriteWhenNewerConfirmedPlaybackExistsAcrossRestart() = runTest {
        val driver = newDriver()
        val cache = YanamixCache(driver)
        val store = PendingOperationStore(cache, clock = { 1_000L })

        val olderWatched = store.enqueue(input(payload = WatchStatus.Watched.name, kind = PendingOperationKind.SetWatched))
        store.markInFlight(olderWatched.id)
        val newerStop = store.enqueue(input(payload = progressPayload(35_000L), kind = PendingOperationKind.ReportStop))
        store.markInFlight(newerStop.id)
        assertTrue(store.completeStop(newerStop.id, 35_000L, 60_000L, 1_500L, 2_000L))

        // Simulate restart: in-memory state is empty, durable watermark must still guard late completeWatched.
        val restartedStore = PendingOperationStore(YanamixCache(driver), clock = { 3_000L })
        assertTrue(restartedStore.completeWatched(olderWatched.id, WatchStatus.Watched, responseReceivedAtEpochMs = 3_500L))
        assertNull(restartedStore.operationById(olderWatched.id))

        val confirmed = cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(35_000L, confirmed.playback_position_ms)
        assertEquals(1_500L, confirmed.last_played_epoch_ms)
        assertNull(confirmed.watched_status)
        assertEquals(
            newerStop.id,
            cache.pendingOperationWatermarkQueries
                .selectMaxConfirmedPlaybackOrWatchedId("server-1", "user-1", "media-1")
                .executeAsOneOrNull(),
        )
    }

    @Test
    fun deleteByServerAndDeleteByServerIfEpochMatchesClearDurableWatermarksOnlyForTargetServer() = runTest {
        val cache = YanamixCache(newDriver())
        val store = PendingOperationStore(cache, clock = { 1_000L })

        val op1 = store.enqueue(input(payload = WatchStatus.Watched.name, kind = PendingOperationKind.SetWatched, serverId = "server-1"))
        store.markInFlight(op1.id)
        assertTrue(store.completeWatched(op1.id, WatchStatus.Watched, responseReceivedAtEpochMs = 1_500L))

        val op2 = store.enqueue(input(payload = WatchStatus.Watched.name, kind = PendingOperationKind.SetWatched, serverId = "server-2"))
        store.markInFlight(op2.id)
        assertTrue(store.completeWatched(op2.id, WatchStatus.Watched, responseReceivedAtEpochMs = 1_600L))

        assertEquals(
            op1.id,
            cache.pendingOperationWatermarkQueries
                .selectMaxConfirmedPlaybackOrWatchedId("server-1", "user-1", "media-1")
                .executeAsOneOrNull(),
        )
        assertEquals(
            op2.id,
            cache.pendingOperationWatermarkQueries
                .selectMaxConfirmedPlaybackOrWatchedId("server-2", "user-1", "media-1")
                .executeAsOneOrNull(),
        )

        store.deleteByServer("server-1")
        assertNull(
            cache.pendingOperationWatermarkQueries
                .selectMaxConfirmedPlaybackOrWatchedId("server-1", "user-1", "media-1")
                .executeAsOneOrNull(),
        )
        assertEquals(
            op2.id,
            cache.pendingOperationWatermarkQueries
                .selectMaxConfirmedPlaybackOrWatchedId("server-2", "user-1", "media-1")
                .executeAsOneOrNull(),
        )

        val epoch2 = store.currentDeletionEpoch("server-2")
        assertFalse(store.deleteByServerIfEpochMatches("server-2", epoch2 + 1L))
        assertEquals(
            op2.id,
            cache.pendingOperationWatermarkQueries
                .selectMaxConfirmedPlaybackOrWatchedId("server-2", "user-1", "media-1")
                .executeAsOneOrNull(),
        )
        assertTrue(store.deleteByServerIfEpochMatches("server-2", epoch2))
        assertNull(
            cache.pendingOperationWatermarkQueries
                .selectMaxConfirmedPlaybackOrWatchedId("server-2", "user-1", "media-1")
                .executeAsOneOrNull(),
        )
    }

    /**
     * 具名**守护**线程工厂。守护是必需的：断言失败时可能有线程仍被门闩挡着（它不可能被中断），
     * 非守护线程会让测试 worker 的 JVM 永远退不出去——2026-09-25 实测过一次，
     * 表现为整个构建挂死、必须手工 kill 掉测试 worker 进程。
     */
    private fun namedDaemonThread(name: String): ThreadFactory = ThreadFactory { runnable ->
        Thread(runnable, name).apply { isDaemon = true }
    }

    private class StoreSignalCounters {
        val enqueueEvents = AtomicInteger()
        val stateChanges = AtomicInteger()
    }

    /**
     * 订阅两个通知流并**在触发线程上原地计数**（UnconfinedTestDispatcher ⇒ `tryEmit` 的恢复不换线程），
     * 避免用 `delay` 去赌跨线程投递的时机。
     */
    private fun TestScope.collectStoreSignals(store: PendingOperationStore): StoreSignalCounters {
        val counters = StoreSignalCounters()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            store.enqueueEvents.collect { counters.enqueueEvents.incrementAndGet() }
        }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            store.stateChanges.collect { counters.stateChanges.incrementAndGet() }
        }
        return counters
    }

    private fun input(
        payload: String,
        kind: PendingOperationKind = PendingOperationKind.SetFavorite,
        serverId: String = "server-1",
        userId: String = "user-1",
        entityId: String = "media-1",
    ) = PendingOperationInput(serverId, userId, entityId, kind, payload)

    private fun progressPayload(positionMs: Long, durationMs: Long? = 60_000L, lastPlayedEpochMs: Long = 1_700_000_000_000L): String =
        Json.encodeToString(PendingProgressPayload(positionMs, durationMs, lastPlayedEpochMs))

    private fun newDriver(): JdbcSqliteDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also {
        YanamixCache.Schema.create(it)
    }

    private class RecordingAppLogger : AppLogger {
        data class Entry(
            val message: String,
            val traceId: String?,
            val context: LogContext?,
        )

        val entries = mutableListOf<Entry>()

        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            entries += Entry(message, currentTraceId(), context)
        }
    }

    /**
     * 逐条记录「SQL 文本 → 实际执行它的线程名」，并可在指定语句上阻塞执行线程（门闩同时给「已进入」信号），
     * 或在指定语句上抛出指定异常。三条能力都作用于**语句级**，故断言的是真实执行位置而非替身行为。
     */
    private class StatementThreadRecorder {
        val statements = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()
        private var gate: Gate? = null
        private var failure: Failure? = null

        fun gateOn(sqlFragment: String, entered: CountDownLatch, release: CountDownLatch) {
            gate = Gate(sqlFragment, entered, release)
        }

        fun failOn(sqlFragment: String, error: Throwable) {
            failure = Failure(sqlFragment, error)
        }

        fun wrap(delegate: SqlDriver): SqlDriver = object : SqlDriver by delegate {
            override fun execute(
                identifier: Int?,
                sql: String,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<Long> {
                onStatement(sql)
                return delegate.execute(identifier, sql, parameters, binders)
            }

            override fun <R> executeQuery(
                identifier: Int?,
                sql: String,
                mapper: (SqlCursor) -> QueryResult<R>,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<R> {
                onStatement(sql)
                return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
            }
        }

        private fun onStatement(sql: String) {
            statements += sql to Thread.currentThread().name
            failure?.takeIf { sql.contains(it.sqlFragment) }?.let { throw it.error }
            gate?.takeIf { sql.contains(it.sqlFragment) }?.let { matching ->
                matching.entered.countDown()
                matching.release.await()
            }
        }

        private data class Gate(
            val sqlFragment: String,
            val entered: CountDownLatch,
            val release: CountDownLatch,
        )

        private data class Failure(val sqlFragment: String, val error: Throwable)
    }

    /**
     * 把派发来的任务攒住，等 `releaseReversed()` 时**逆序**放行。用来把「先后发起的两次调用被后台
     * 线程乱序执行」变成确定性事件：真并发下这种颠倒会发生，而正确实现（先取锁、再切线程）不会。
     */
    private class ReorderingStorageDispatcher : CoroutineDispatcher() {
        private val queue = mutableListOf<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(queue) { queue += block }
        }

        fun hasPending(): Boolean = synchronized(queue) { queue.isNotEmpty() }

        fun releaseReversed() {
            val batch = synchronized(queue) { queue.toList().also { queue.clear() } }
            batch.asReversed().forEach { it.run() }
        }
    }

    private class SqlStatementRecorder {
        val statements = mutableListOf<String>()
        lateinit var delegate: SqlDriver

        fun reset() = statements.clear()

        fun wrap(driver: SqlDriver): SqlDriver {
            delegate = driver
            return object : SqlDriver by driver {
                override fun execute(
                    identifier: Int?,
                    sql: String,
                    parameters: Int,
                    binders: (SqlPreparedStatement.() -> Unit)?,
                ): QueryResult<Long> {
                    statements += sql
                    return driver.execute(identifier, sql, parameters, binders)
                }

                override fun <R> executeQuery(
                    identifier: Int?,
                    sql: String,
                    mapper: (SqlCursor) -> QueryResult<R>,
                    parameters: Int,
                    binders: (SqlPreparedStatement.() -> Unit)?,
                ): QueryResult<R> {
                    statements += sql
                    return driver.executeQuery(identifier, sql, mapper, parameters, binders)
                }
            }
        }
    }
}
