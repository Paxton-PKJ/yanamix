package me.paxton.yanamix.data.media

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.CacheRead
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.CachedImageOwnerKind
import me.paxton.yanamix.data.cache.CachedMediaAggregateVersion
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.MediaSummaryBatchSize
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.cachedMediaJson
import me.paxton.yanamix.data.cache.createDesktopCacheDriver
import me.paxton.yanamix.data.cache.toPayload
import me.paxton.yanamix.data.sync.PendingOperationInput
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.platform.api.logging.AppLogger

class WatchHistoryDetailReadOptimizationTest {

    @Test
    fun watchHistoryUsesBatchedMetadataAndSelectByIdsInsteadOfSelectByScopeAndIgnoresMovieDetails() = withFixture { fixture ->
        val seriesCount = MediaSummaryBatchSize + 50
        val cachedSeriesCount = 25
        val movieCount = 40

        fixture.cache.transaction {
            fixture.seedWatermark(SCOPE)
            repeat(movieCount) { i ->
                val movieId = "movie-$i"
                fixture.seedMemberItem(SCOPE, movieId, MediaType.Movie, WatchStatus.Watched)
                fixture.seedMovieDetail(SCOPE, movieId, cachedAtEpochMs = 1_000L + i)
            }
            repeat(seriesCount) { i ->
                val seriesId = "series-%04d".format(i)
                fixture.seedMemberItem(SCOPE, seriesId, MediaType.Series, WatchStatus.Unwatched)
                if (i < cachedSeriesCount) {
                    fixture.seedSeriesDetail(
                        scope = SCOPE,
                        seriesId = seriesId,
                        episodes = listOf(
                            episode(SCOPE, "$seriesId-ep-1", 1, 1, WatchStatus.Watched),
                            episode(SCOPE, "$seriesId-ep-2", 1, 2, WatchStatus.Unwatched),
                        ),
                        cachedAtEpochMs = 2_000L + i,
                    )
                }
            }
        }

        fixture.driver.reset()
        fixture.snapshots.resetWatchHistoryDetailDecodeCountForTest()
        val result = assertIs<CacheRead.Hit<List<MediaItem>>>(
            fixture.snapshots.readDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory),
        )

        assertEquals(cachedSeriesCount, result.value.size)
        assertTrue(result.value.all { it.ref.mediaId.value.endsWith("-ep-2") })

        val detailQueries = fixture.driver.detailQueries()
        val selectByScope = detailQueries.filter { it.isSelectByScope() }
        val metadataQueries = detailQueries.filter { it.isSelectMetadataByIds() }
        val payloadQueries = detailQueries.filter { it.isSelectByIds() }

        assertTrue(selectByScope.isEmpty(), "WatchHistory must never call selectByScope, found: $selectByScope")
        assertEquals(
            ceilDiv(seriesCount, MediaSummaryBatchSize),
            metadataQueries.size,
            "selectMetadataByIds must be batched by MediaSummaryBatchSize (900)",
        )
        assertEquals(
            ceilDiv(cachedSeriesCount, MediaSummaryBatchSize),
            payloadQueries.size,
            "selectByIds must be batched by MediaSummaryBatchSize (900) for cached series only",
        )
        assertEquals(
            cachedSeriesCount,
            payloadQueries.sumOf { it.parameterCount - 2 },
            "selectByIds must fetch only cached member series IDs and zero movie detail IDs",
        )
        assertTrue(
            fixture.driver.queries.all { it.parameterCount <= LEGACY_ANDROID_VARIABLE_LIMIT },
            "Every SQL statement must stay within Android SQLite 999 host-parameter limit",
        )
        assertEquals(cachedSeriesCount, fixture.snapshots.watchHistoryDetailDecodeCountForTest())
    }

    @Test
    fun warmWatchHistoryRereadAfterPlaybackProgressOrMovieDetailWriteSkipsPayloadReadsAndJsonDecodes() = runTest {
        withFixture { fixture ->
            fixture.cache.transaction {
                fixture.seedWatermark(SCOPE)
                fixture.seedMemberItem(SCOPE, "movie-1", MediaType.Movie, WatchStatus.Unwatched)
                fixture.seedMemberItem(SCOPE, "series-1", MediaType.Series, WatchStatus.Unwatched)
                fixture.seedMemberItem(SCOPE, "series-2", MediaType.Series, WatchStatus.Unwatched)
                fixture.seedSeriesDetail(
                    scope = SCOPE,
                    seriesId = "series-1",
                    episodes = listOf(
                        episode(SCOPE, "series-1-ep-1", 1, 1, WatchStatus.Watched),
                        episode(SCOPE, "series-1-ep-2", 1, 2, WatchStatus.Unwatched),
                    ),
                    cachedAtEpochMs = 1_000L,
                )
                fixture.seedSeriesDetail(
                    scope = SCOPE,
                    seriesId = "series-2",
                    episodes = listOf(
                        episode(SCOPE, "series-2-ep-1", 1, 1, WatchStatus.Watched),
                        episode(SCOPE, "series-2-ep-2", 1, 2, WatchStatus.Unwatched),
                    ),
                    cachedAtEpochMs = 1_000L,
                )
            }

            // Cold read populates the in-memory decoded detail cache.
            val cold = assertIs<CacheRead.Hit<List<MediaItem>>>(
                fixture.snapshots.readDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory),
            )
            assertEquals(setOf("series-1-ep-2", "series-2-ep-2"), cold.value.map { it.ref.mediaId.value }.toSet())
            assertEquals(setOf("series-1", "series-2"), fixture.snapshots.cachedDecodedDetailIdsForTest(SCOPE))

            // Simulate playback progress update via PendingOperation AND an unrelated movie detail write.
            fixture.pendingOperationStore.enqueue(
                PendingOperationInput(
                    serverId = SCOPE.serverId.value,
                    userId = SCOPE.userId.value,
                    entityId = "series-1-ep-2",
                    kind = PendingOperationKind.SetProgress,
                    payload = """{"positionMs":120000,"durationMs":2400000,"lastPlayedEpochMs":20000}""",
                ),
            )
            fixture.cache.transaction {
                fixture.seedMovieDetail(SCOPE, "movie-1", cachedAtEpochMs = 5_000L)
            }

            fixture.driver.reset()
            fixture.snapshots.resetWatchHistoryDetailDecodeCountForTest()
            val warm = assertIs<CacheRead.Hit<List<MediaItem>>>(
                fixture.snapshots.readDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory),
            )

            val updatedEp2 = warm.value.single { it.ref.mediaId.value == "series-1-ep-2" }
            assertEquals(120_000L, updatedEp2.watchedState?.position?.position?.inWholeMilliseconds)

            val detailQueries = fixture.driver.detailQueries()
            assertTrue(detailQueries.none { it.isSelectByScope() }, "Warm read must never call selectByScope")
            assertEquals(1, detailQueries.count { it.isSelectMetadataByIds() }, "Warm read should check series metadata")
            assertEquals(0, detailQueries.count { it.isSelectByIds() }, "Warm read must load zero CachedMediaDetail.payload blobs")
            assertEquals(0, fixture.snapshots.watchHistoryDetailDecodeCountForTest(), "Warm read must perform zero JSON decodes")
        }
    }

    @Test
    fun seriesDetailUpdateDeletionMembershipRemovalVersionMismatchAndLifecycleClearInvalidateCache() = runTest {
        withFixture { fixture ->
            fixture.cache.transaction {
                fixture.seedWatermark(SCOPE)
                fixture.seedWatermark(OTHER_SCOPE)
                fixture.seedMemberItem(SCOPE, "series-a", MediaType.Series, WatchStatus.Unwatched)
                fixture.seedMemberItem(SCOPE, "series-b", MediaType.Series, WatchStatus.Unwatched)
                fixture.seedMemberItem(OTHER_SCOPE, "other-series", MediaType.Series, WatchStatus.Unwatched)
                fixture.seedSeriesDetail(
                    scope = SCOPE,
                    seriesId = "series-a",
                    episodes = listOf(
                        episode(SCOPE, "series-a-ep-1", 1, 1, WatchStatus.Watched),
                        episode(SCOPE, "series-a-ep-2", 1, 2, WatchStatus.Watched),
                    ),
                    cachedAtEpochMs = 1_000L,
                )
                fixture.seedSeriesDetail(
                    scope = SCOPE,
                    seriesId = "series-b",
                    episodes = listOf(
                        episode(SCOPE, "series-b-ep-1", 1, 1, WatchStatus.Watched),
                        episode(SCOPE, "series-b-ep-2", 1, 2, WatchStatus.Unwatched),
                    ),
                    cachedAtEpochMs = 1_000L,
                )
                fixture.seedSeriesDetail(
                    scope = OTHER_SCOPE,
                    seriesId = "other-series",
                    episodes = listOf(
                        episode(OTHER_SCOPE, "other-series-ep-1", 1, 1, WatchStatus.Watched),
                        episode(OTHER_SCOPE, "other-series-ep-2", 1, 2, WatchStatus.Unwatched),
                    ),
                    cachedAtEpochMs = 1_000L,
                )
            }

            // Warm both scopes.
            val initial = assertIs<CacheRead.Hit<List<MediaItem>>>(
                fixture.snapshots.readDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory),
            )
            assertEquals(listOf("series-b-ep-2"), initial.value.map { it.ref.mediaId.value })
            assertIs<CacheRead.Hit<List<MediaItem>>>(
                fixture.snapshots.readDerivedItems(OTHER_SCOPE, MediaQuery(OTHER_SCOPE.serverId), "wh-key-2", DerivedListKind.WatchHistory),
            )
            assertEquals(setOf("series-a", "series-b"), fixture.snapshots.cachedDecodedDetailIdsForTest(SCOPE))
            assertEquals(setOf("other-series"), fixture.snapshots.cachedDecodedDetailIdsForTest(OTHER_SCOPE))

            // 1. Update series-a with a new episode (episode 3); series-b stays unchanged.
            fixture.cache.transaction {
                fixture.seedSeriesDetail(
                    scope = SCOPE,
                    seriesId = "series-a",
                    episodes = listOf(
                        episode(SCOPE, "series-a-ep-1", 1, 1, WatchStatus.Watched),
                        episode(SCOPE, "series-a-ep-2", 1, 2, WatchStatus.Watched),
                        episode(SCOPE, "series-a-ep-3", 1, 3, WatchStatus.Unwatched),
                    ),
                    cachedAtEpochMs = 1_000L, // writeCachedDetailRows monotonically advances cached_at_epoch_ms
                )
            }
            fixture.driver.reset()
            fixture.snapshots.resetWatchHistoryDetailDecodeCountForTest()
            val afterUpdate = assertIs<CacheRead.Hit<List<MediaItem>>>(
                fixture.snapshots.readDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory),
            )
            assertEquals(setOf("series-a-ep-3", "series-b-ep-2"), afterUpdate.value.map { it.ref.mediaId.value }.toSet())
            assertEquals(1, fixture.snapshots.watchHistoryDetailDecodeCountForTest(), "Only updated series-a should be re-decoded")
            val payloadReads = fixture.driver.detailQueries().filter { it.isSelectByIds() }
            assertEquals(1, payloadReads.size)
            assertEquals(1, payloadReads.single().parameterCount - 2, "Only updated series-a should be fetched via selectByIds")

            // 2. Delete series-b detail row -> pruned from in-memory cache and episodes removed.
            fixture.cache.transaction {
                fixture.cache.cachedMediaDetailQueries.deleteById(SCOPE.serverId.value, SCOPE.userId.value, "series-b")
            }
            fixture.driver.reset()
            fixture.snapshots.resetWatchHistoryDetailDecodeCountForTest()
            val afterDelete = assertIs<CacheRead.Hit<List<MediaItem>>>(
                fixture.snapshots.readDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory),
            )
            assertEquals(listOf("series-a-ep-3"), afterDelete.value.map { it.ref.mediaId.value })
            assertEquals(setOf("series-a"), fixture.snapshots.cachedDecodedDetailIdsForTest(SCOPE))
            assertEquals(0, fixture.snapshots.watchHistoryDetailDecodeCountForTest())

            // 3. Downgrade series-a payload_version -> treated as Miss (unavailable context), pruned, zero selectByIds.
            fixture.cache.transaction {
                val existing = fixture.cache.cachedMediaDetailQueries
                    .selectById(SCOPE.serverId.value, SCOPE.userId.value, "series-a")
                    .executeAsOne()
                fixture.cache.cachedMediaDetailQueries.insertOrReplace(
                    server_id = existing.server_id,
                    user_id = existing.user_id,
                    media_id = existing.media_id,
                    payload = existing.payload,
                    payload_version = CachedMediaDetailPayload.VERSION - 1L,
                    cached_at_epoch_ms = existing.cached_at_epoch_ms + 1L,
                )
            }
            fixture.driver.reset()
            fixture.snapshots.resetWatchHistoryDetailDecodeCountForTest()
            val afterVersionMismatch = assertIs<CacheRead.Hit<List<MediaItem>>>(
                fixture.snapshots.readDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory),
            )
            assertTrue(afterVersionMismatch.value.isEmpty())
            assertTrue(fixture.snapshots.cachedDecodedDetailIdsForTest(SCOPE).isEmpty())
            assertEquals(0, fixture.driver.detailQueries().count { it.isSelectByIds() })
            assertEquals(0, fixture.snapshots.watchHistoryDetailDecodeCountForTest())

            // Re-seed series-a with current version, then remove series-a from membership -> pruned.
            fixture.cache.transaction {
                fixture.seedSeriesDetail(
                    scope = SCOPE,
                    seriesId = "series-a",
                    episodes = listOf(
                        episode(SCOPE, "series-a-ep-1", 1, 1, WatchStatus.Watched),
                        episode(SCOPE, "series-a-ep-2", 1, 2, WatchStatus.Unwatched),
                    ),
                    cachedAtEpochMs = 5_000L,
                )
            }
            assertIs<CacheRead.Hit<List<MediaItem>>>(
                fixture.snapshots.readDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory),
            )
            assertEquals(setOf("series-a"), fixture.snapshots.cachedDecodedDetailIdsForTest(SCOPE))

            fixture.cache.transaction {
                fixture.cache.cachedMediaLibraryMembershipQueries.deleteByUser(SCOPE.serverId.value, SCOPE.userId.value)
            }
            val afterMembershipRemoval = assertIs<CacheRead.Hit<List<MediaItem>>>(
                fixture.snapshots.readDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory),
            )
            assertTrue(afterMembershipRemoval.value.isEmpty())
            assertTrue(fixture.snapshots.cachedDecodedDetailIdsForTest(SCOPE).isEmpty())

            // 4. SqlCacheLifecycle.invalidateUser clears SCOPE without clearing OTHER_SCOPE.
            fixture.cache.transaction {
                fixture.seedMemberItem(SCOPE, "series-a", MediaType.Series, WatchStatus.Unwatched)
            }
            assertIs<CacheRead.Hit<List<MediaItem>>>(
                fixture.snapshots.readDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory),
            )
            assertEquals(setOf("series-a"), fixture.snapshots.cachedDecodedDetailIdsForTest(SCOPE))

            fixture.lifecycle.invalidateUser(SCOPE.serverId, SCOPE.userId)
            val afterInvalidateUser = fixture.snapshots.readDerivedItems(
                SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory,
            )
            assertEquals(CacheRead.Miss, afterInvalidateUser)
            assertTrue(fixture.snapshots.cachedDecodedDetailIdsForTest(SCOPE).isEmpty())
            assertEquals(setOf("other-series"), fixture.snapshots.cachedDecodedDetailIdsForTest(OTHER_SCOPE))

            // 5. SqlCacheLifecycle.clearAll invalidates OTHER_SCOPE on next read.
            fixture.lifecycle.clearAll()
            val afterClearAll = fixture.snapshots.readDerivedItems(
                OTHER_SCOPE, MediaQuery(OTHER_SCOPE.serverId), "wh-key-2", DerivedListKind.WatchHistory,
            )
            assertEquals(CacheRead.Miss, afterClearAll)
            assertTrue(fixture.snapshots.cachedDecodedDetailIdsForTest(OTHER_SCOPE).isEmpty())
        }
    }

    @Test
    fun corruptSeriesDetailReturnsDeterministicFirstCorruptAndIsNeverCached() = withFixture { fixture ->
        fixture.cache.transaction {
            fixture.seedWatermark(SCOPE)
            // Insert series-b before series-a to ensure ascending media_id ordering is deterministic regardless of insertion order.
            fixture.seedMemberItem(SCOPE, "series-b", MediaType.Series, WatchStatus.Unwatched)
            fixture.seedMemberItem(SCOPE, "series-a", MediaType.Series, WatchStatus.Unwatched)
            fixture.cache.cachedMediaDetailQueries.insertOrReplace(
                server_id = SCOPE.serverId.value,
                user_id = SCOPE.userId.value,
                media_id = "series-b",
                payload = "{not-valid-json-b",
                payload_version = CachedMediaDetailPayload.VERSION,
                cached_at_epoch_ms = 1_000L,
            )
            fixture.cache.cachedMediaDetailQueries.insertOrReplace(
                server_id = SCOPE.serverId.value,
                user_id = SCOPE.userId.value,
                media_id = "series-a",
                payload = "{not-valid-json-a",
                payload_version = CachedMediaDetailPayload.VERSION,
                cached_at_epoch_ms = 1_000L,
            )
        }

        val firstRead = assertIs<CacheRead.Corrupt>(
            fixture.snapshots.readDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory),
        )
        assertTrue(firstRead.reason.contains("series-a"), "Expected deterministic first corrupt series-a, got: ${firstRead.reason}")
        assertTrue(fixture.snapshots.cachedDecodedDetailIdsForTest(SCOPE).isEmpty(), "Corrupt detail must never be cached")

        // Re-reading returns the exact same corrupt result.
        val secondRead = assertIs<CacheRead.Corrupt>(
            fixture.snapshots.readDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory),
        )
        assertEquals(firstRead.reason, secondRead.reason)

        // Fixing series-a exposes series-b as corrupt.
        fixture.cache.transaction {
            fixture.seedSeriesDetail(
                scope = SCOPE,
                seriesId = "series-a",
                episodes = listOf(episode(SCOPE, "series-a-ep-1", 1, 1, WatchStatus.Unwatched)),
                cachedAtEpochMs = 2_000L,
            )
        }
        val thirdRead = assertIs<CacheRead.Corrupt>(
            fixture.snapshots.readDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory),
        )
        assertTrue(thirdRead.reason.contains("series-b"), "Expected series-b corrupt after fixing series-a, got: ${thirdRead.reason}")
        assertFalse("series-b" in fixture.snapshots.cachedDecodedDetailIdsForTest(SCOPE))

        // Valid JSON but missing episode user state -> toCacheRead returns Corrupt and must never be cached.
        fixture.cache.transaction {
            fixture.seedSeriesDetail(
                scope = SCOPE,
                seriesId = "series-b",
                episodes = listOf(episode(SCOPE, "series-b-ep-1", 1, 1, WatchStatus.Unwatched)),
                cachedAtEpochMs = 2_000L,
            )
            fixture.cache.cachedMediaUserStateQueries.deleteByUser(SCOPE.serverId.value, SCOPE.userId.value)
            // Restore user state for the member series rows and series-a's episode, leaving series-b-ep-1 missing.
            fixture.seedUserState(SCOPE, "series-a", WatchStatus.Unwatched)
            fixture.seedUserState(SCOPE, "series-b", WatchStatus.Unwatched)
            fixture.seedUserState(SCOPE, "series-a-season-1", WatchStatus.Unwatched)
            fixture.seedUserState(SCOPE, "series-b-season-1", WatchStatus.Unwatched)
            fixture.seedUserState(SCOPE, "series-a-ep-1", WatchStatus.Unwatched)
        }
        val missingStateRead = assertIs<CacheRead.Corrupt>(
            fixture.snapshots.readDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory),
        )
        assertTrue(missingStateRead.reason.contains("series-b"), "Expected series-b domain-corrupt, got: ${missingStateRead.reason}")
        assertFalse("series-b" in fixture.snapshots.cachedDecodedDetailIdsForTest(SCOPE))
    }

    @Test
    fun nextEpisodeDerivationParityAcrossMoviesMultiSeasonSeriesResumeActivityAndPendingOverlays() = runTest {
        withFixture { fixture ->
            fixture.cache.transaction {
                fixture.seedWatermark(SCOPE)
                // Watched movie (seriesRef == null) and in-progress movie.
                fixture.seedMemberItem(SCOPE, "movie-watched", MediaType.Movie, WatchStatus.Watched)
                fixture.seedMemberItem(
                    scope = SCOPE,
                    mediaId = "movie-resumable",
                    type = MediaType.Movie,
                    status = WatchStatus.InProgress,
                    positionMs = 300_000L,
                    durationMs = 5_400_000L,
                )

                // Series 1: watched ep 1 & ep 3, ep 2 unwatched -> maxEpisode=3, next is ep 4.
                fixture.seedMemberItem(SCOPE, "series-gap", MediaType.Series, WatchStatus.Unwatched)
                fixture.seedSeriesDetail(
                    scope = SCOPE,
                    seriesId = "series-gap",
                    episodes = listOf(
                        episode(SCOPE, "gap-ep-1", 1, 1, WatchStatus.Watched),
                        episode(SCOPE, "gap-ep-2", 1, 2, WatchStatus.Unwatched),
                        episode(SCOPE, "gap-ep-3", 1, 3, WatchStatus.Watched),
                        episode(SCOPE, "gap-ep-4", 1, 4, WatchStatus.Unwatched),
                    ),
                    cachedAtEpochMs = 1_000L,
                )

                // Series 2: multi-season; S1E1 watched, S1E2 & S2E2 both episodeNumber=2 (first in order wins).
                fixture.seedMemberItem(SCOPE, "series-multi", MediaType.Series, WatchStatus.Unwatched)
                fixture.seedSeriesDetail(
                    scope = SCOPE,
                    seriesId = "series-multi",
                    episodes = listOf(
                        episode(SCOPE, "multi-s1-e1", 1, 1, WatchStatus.Watched),
                        episode(SCOPE, "multi-s1-e2", 1, 2, WatchStatus.Unwatched),
                        episode(SCOPE, "multi-s2-e2", 2, 2, WatchStatus.Unwatched),
                    ),
                    cachedAtEpochMs = 1_000L,
                )

                // Series 3: ep 1 is Watched WITH nonzero position (hasResumeActivity == true -> resumable, does NOT advance maxEpisode).
                // ep 2 is InProgress WITH zero position (NOT resumable).
                fixture.seedMemberItem(SCOPE, "series-resume", MediaType.Series, WatchStatus.Unwatched)
                fixture.seedSeriesDetail(
                    scope = SCOPE,
                    seriesId = "series-resume",
                    episodes = listOf(
                        episode(SCOPE, "res-ep-1", 1, 1, WatchStatus.Watched, positionMs = 45_000L, durationMs = 1_800_000L),
                        episode(SCOPE, "res-ep-2", 1, 2, WatchStatus.InProgress, positionMs = 0L, durationMs = 1_800_000L),
                    ),
                    cachedAtEpochMs = 1_000L,
                )

                // Series 4: all episodes watched -> no next episode.
                fixture.seedMemberItem(SCOPE, "series-done", MediaType.Series, WatchStatus.Unwatched)
                fixture.seedSeriesDetail(
                    scope = SCOPE,
                    seriesId = "series-done",
                    episodes = listOf(
                        episode(SCOPE, "done-ep-1", 1, 1, WatchStatus.Watched),
                        episode(SCOPE, "done-ep-2", 1, 2, WatchStatus.Watched),
                    ),
                    cachedAtEpochMs = 1_000L,
                )
            }

            val first = assertIs<CacheRead.Hit<List<MediaItem>>>(
                fixture.snapshots.readDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory),
            )
            assertEquals(
                setOf("movie-resumable", "gap-ep-4", "multi-s1-e2", "res-ep-1"),
                first.value.map { it.ref.mediaId.value }.toSet(),
            )

            // Pending SetWatched overlay on res-ep-1 clears its resume activity and advances next episode to res-ep-2!
            fixture.pendingOperationStore.enqueue(
                PendingOperationInput(
                    serverId = SCOPE.serverId.value,
                    userId = SCOPE.userId.value,
                    entityId = "res-ep-1",
                    kind = PendingOperationKind.SetWatched,
                    payload = WatchStatus.Watched.name,
                ),
            )
            val afterPendingWatched = assertIs<CacheRead.Hit<List<MediaItem>>>(
                fixture.snapshots.readDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "wh-key", DerivedListKind.WatchHistory),
            )
            assertEquals(
                setOf("movie-resumable", "gap-ep-4", "multi-s1-e2", "res-ep-2"),
                afterPendingWatched.value.map { it.ref.mediaId.value }.toSet(),
            )
        }
    }

    @Test
    fun concurrentMultiServerReadsAreThreadSafeWithoutCrossScopeLeakage() = runTest {
        withFixture { fixture ->
            fixture.cache.transaction {
                fixture.seedWatermark(SCOPE)
                fixture.seedWatermark(OTHER_SCOPE)
                repeat(10) { i ->
                    val s1 = "s1-series-$i"
                    fixture.seedMemberItem(SCOPE, s1, MediaType.Series, WatchStatus.Unwatched)
                    fixture.seedSeriesDetail(
                        scope = SCOPE,
                        seriesId = s1,
                        episodes = listOf(
                            episode(SCOPE, "$s1-ep-1", 1, 1, WatchStatus.Watched),
                            episode(SCOPE, "$s1-ep-2", 1, 2, WatchStatus.Unwatched),
                        ),
                        cachedAtEpochMs = 1_000L + i,
                    )
                    val s2 = "s2-series-$i"
                    fixture.seedMemberItem(OTHER_SCOPE, s2, MediaType.Series, WatchStatus.Unwatched)
                    fixture.seedSeriesDetail(
                        scope = OTHER_SCOPE,
                        seriesId = s2,
                        episodes = listOf(
                            episode(OTHER_SCOPE, "$s2-ep-1", 1, 1, WatchStatus.Watched),
                            episode(OTHER_SCOPE, "$s2-ep-2", 1, 2, WatchStatus.Unwatched),
                        ),
                        cachedAtEpochMs = 1_000L + i,
                    )
                }
            }

            coroutineScope {
                val jobs = (0 until 8).map { worker ->
                    async(Dispatchers.Default) {
                        val scope = if (worker % 2 == 0) SCOPE else OTHER_SCOPE
                        val prefix = if (worker % 2 == 0) "s1-" else "s2-"
                        repeat(15) {
                            val beforeGen = fixture.lifecycle.currentReadGeneration(scope)
                            when (
                                val read = fixture.snapshots.readDerivedItems(
                                    scope, MediaQuery(scope.serverId), "wh-$prefix", DerivedListKind.WatchHistory,
                                )
                            ) {
                                is CacheRead.Hit -> {
                                    assertTrue(
                                        read.value.all { it.ref.serverId == scope.serverId && it.ref.mediaId.value.startsWith(prefix) },
                                        "Cross-scope leakage detected for $scope",
                                    )
                                }
                                CacheRead.Miss -> {
                                    assertEquals(SCOPE, scope, "Unaffected scope $OTHER_SCOPE must never Miss")
                                }
                                is CacheRead.Corrupt -> {
                                    assertEquals(SCOPE, scope, "Unaffected scope $OTHER_SCOPE must never return Corrupt: ${read.reason}")
                                    assertFalse(
                                        fixture.lifecycle.isCurrentReadGeneration(scope, beforeGen),
                                        "Corrupt result on $SCOPE is only valid when racing with invalidateServer: ${read.reason}",
                                    )
                                }
                            }
                        }
                    }
                }
                val invalidator = async(Dispatchers.Default) {
                    fixture.lifecycle.invalidateServer(SCOPE.serverId)
                }
                jobs.awaitAll()
                invalidator.await()
            }

            // OTHER_SCOPE must remain completely intact after SCOPE's server was invalidated.
            val otherAfter = assertIs<CacheRead.Hit<List<MediaItem>>>(
                fixture.snapshots.readDerivedItems(OTHER_SCOPE, MediaQuery(OTHER_SCOPE.serverId), "wh-s2-", DerivedListKind.WatchHistory),
            )
            assertEquals(10, otherAfter.value.size)
            assertTrue(otherAfter.value.all { it.ref.serverId == OTHER_SCOPE.serverId })
        }
    }

    // ---- fixture & helpers ----

    private inline fun withFixture(block: (Fixture) -> Unit) {
        val directory: Path = Files.createTempDirectory("watch-history-detail-opt-")
        var rawDriver: SqlDriver? = null
        try {
            rawDriver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val measuringDriver = MeasuringDriver(rawDriver)
            val cache = YanamixCache(measuringDriver)
            val lifecycle = SqlCacheLifecycle(cache)
            val commits = MediaCacheCommitPipeline(
                sqlCacheLifecycle = lifecycle,
                inFlightCoordinator = CacheInFlightCoordinator(),
                monotonicClock = ::currentMonotonicNanos,
                logger = null,
                readSession = { null },
            )
            val writes = MediaCacheWrites(
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(measuringDriver),
                clock = { 10_000L },
                logger = null,
                commits = commits,
                readSession = { null },
            )
            val snapshots = MediaCacheSnapshots(lifecycle, EmptyCoroutineContext)
            val pendingStore = PendingOperationStore(cache, { 20_000L })
            block(Fixture(cache, lifecycle, writes, snapshots, pendingStore, measuringDriver))
        } finally {
            rawDriver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
        }
    }

    private class Fixture(
        val cache: YanamixCache,
        val lifecycle: SqlCacheLifecycle,
        val writes: MediaCacheWrites,
        val snapshots: MediaCacheSnapshots,
        val pendingOperationStore: PendingOperationStore,
        val driver: MeasuringDriver,
    ) {
        fun seedWatermark(scope: CacheScope) {
            cache.cachedMediaSyncWatermarkQueries.upsert(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                watermark_epoch_ms = 900L,
                last_refresh_epoch_ms = 1_000L,
            )
        }

        fun seedMemberItem(
            scope: CacheScope,
            mediaId: String,
            type: MediaType,
            status: WatchStatus,
            positionMs: Long? = null,
            durationMs: Long? = null,
        ) {
            cache.cachedMediaItemQueries.insertOrReplaceProjected(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                media_id = mediaId,
                title = "Title $mediaId",
                type = type.name,
                library_id = LIBRARY_ID.value,
                overview = "Overview $mediaId",
                runtime_ms = durationMs ?: 3_600_000L,
                production_year = 2024L,
                production_end_year = null,
                episode_count = null,
                community_rating = 8.0,
                genres = null,
                content_rating = null,
                tags = null,
                series_id = null,
                series_title = null,
                season_number = null,
                episode_number = null,
                aggregate_version = CachedMediaAggregateVersion,
                projected_commit_id = 1L,
                cached_at_epoch_ms = 1_000L,
            )
            cache.cachedMediaImageQueries.insertOrReplace(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                owner_kind = CachedImageOwnerKind.Media.name,
                owner_id = mediaId,
                source_key = "test-source",
                source_kind = "Browse",
                url = "https://example.test/$mediaId/primary",
                full_size_url = "https://example.test/$mediaId/primary/full",
                kind = MediaImageKind.Primary.name,
                cached_at_epoch_ms = 1_000L,
            )
            cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(scope.serverId.value, scope.userId.value, mediaId)
            seedUserState(scope, mediaId, status, positionMs, durationMs)
        }

        fun seedUserState(
            scope: CacheScope,
            mediaId: String,
            status: WatchStatus,
            positionMs: Long? = null,
            durationMs: Long? = null,
        ) {
            cache.cachedMediaUserStateQueries.insertOrReplace(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                media_id = mediaId,
                watched_status = status.name,
                playback_position_ms = positionMs,
                playback_duration_ms = durationMs,
                last_played_epoch_ms = if (status != WatchStatus.Unwatched) 5_000L else null,
                is_favorite = 0L,
                unplayed_item_count = null,
                cached_at_epoch_ms = 1_000L,
            )
        }

        fun seedMovieDetail(scope: CacheScope, movieId: String, cachedAtEpochMs: Long) {
            val detail = MediaDetail(
                ref = MediaRef(scope.serverId, MediaId(movieId)),
                title = "Movie $movieId",
                type = MediaType.Movie,
                libraryId = LIBRARY_ID,
                overview = "Detailed movie overview for $movieId",
                watchedState = WatchedState(scope.serverId, scope.userId, MediaId(movieId), WatchStatus.Watched),
                isFavorite = false,
            )
            val payload = cachedMediaJson.encodeToString(detail.toPayload())
            writes.writeCachedDetailRows(scope, detail.ref, detail, payload, cachedAtEpochMs)
        }

        fun seedSeriesDetail(
            scope: CacheScope,
            seriesId: String,
            episodes: List<EpisodeSummary>,
            cachedAtEpochMs: Long,
        ) {
            val seasons = episodes.mapNotNull { it.seasonNumber }.distinct().sorted().map { seasonNumber ->
                SeasonSummary(
                    id = MediaId("$seriesId-season-$seasonNumber"),
                    title = "Season $seasonNumber",
                    seasonNumber = seasonNumber,
                    watchedState = WatchedState(
                        scope.serverId, scope.userId, MediaId("$seriesId-season-$seasonNumber"), WatchStatus.Unwatched,
                    ),
                )
            }
            val detail = MediaDetail(
                ref = MediaRef(scope.serverId, MediaId(seriesId)),
                title = "Series $seriesId",
                type = MediaType.Series,
                libraryId = LIBRARY_ID,
                watchedState = WatchedState(scope.serverId, scope.userId, MediaId(seriesId), WatchStatus.Unwatched),
                seasons = seasons,
                episodes = episodes,
            )
            val payload = cachedMediaJson.encodeToString(detail.toPayload())
            writes.writeCachedDetailRows(scope, detail.ref, detail, payload, cachedAtEpochMs)
        }
    }

    private fun episode(
        scope: CacheScope,
        id: String,
        seasonNumber: Int,
        episodeNumber: Int,
        status: WatchStatus,
        positionMs: Long? = null,
        durationMs: Long? = null,
    ): EpisodeSummary = EpisodeSummary(
        id = MediaId(id),
        title = "Episode $id",
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
        runtime = 42.minutes,
        images = listOf(MediaImage("https://example.test/$id.jpg", kind = MediaImageKind.Primary)),
        watchedState = WatchedState(
            serverId = scope.serverId,
            userId = scope.userId,
            mediaId = MediaId(id),
            status = status,
            position = positionMs?.let { PlaybackPosition(it.milliseconds, durationMs?.milliseconds) },
        ),
    )

    private data class RecordedQuery(val sql: String, val parameterCount: Int) {
        private val normalized: String = sql.trim().replace(Regex("\\s+"), " ")

        fun isCachedMediaDetailQuery(): Boolean = CACHED_MEDIA_DETAIL_FROM_REGEX.containsMatchIn(normalized)

        fun isSelectByScope(): Boolean =
            isCachedMediaDetailQuery() && !normalized.contains("media_id IN") && !normalized.contains("media_id =")

        fun isSelectMetadataByIds(): Boolean =
            isCachedMediaDetailQuery() &&
                normalized.startsWith("SELECT media_id, payload_version, cached_at_epoch_ms") &&
                normalized.contains("media_id IN")

        fun isSelectByIds(): Boolean =
            isCachedMediaDetailQuery() &&
                normalized.contains("payload,") &&
                normalized.contains("media_id IN")
    }

    private class MeasuringDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
        val queries = CopyOnWriteArrayList<RecordedQuery>()

        fun reset() {
            queries.clear()
        }

        fun detailQueries(): List<RecordedQuery> = queries.filter { it.isCachedMediaDetailQuery() }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            queries += RecordedQuery(sql, parameters)
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }
    }

    private fun silentLogger(): AppLogger =
        Proxy.newProxyInstance(AppLogger::class.java.classLoader, arrayOf(AppLogger::class.java)) { _, _, _ -> null } as AppLogger

    private fun ceilDiv(value: Int, divisor: Int): Int = (value + divisor - 1) / divisor

    private companion object {
        const val LEGACY_ANDROID_VARIABLE_LIMIT = 999
        val CACHED_MEDIA_DETAIL_FROM_REGEX = Regex("""FROM\s+CachedMediaDetail\b""")
        val SCOPE = CacheScope(ServerId("wh-opt-server-1"), UserId("wh-opt-user-1"))
        val OTHER_SCOPE = CacheScope(ServerId("wh-opt-server-2"), UserId("wh-opt-user-2"))
        val LIBRARY_ID = LibraryId("wh-opt-lib")
    }
}
