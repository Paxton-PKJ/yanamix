package me.paxton.yanamix.data.media

import app.cash.sqldelight.Query
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.CachedPersonDetailPayload
import me.paxton.yanamix.data.cache.ItemCacheSource
import me.paxton.yanamix.data.cache.MediaMembershipStore
import me.paxton.yanamix.data.cache.MediaSyncWatermark
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.cachedMediaJson
import me.paxton.yanamix.data.cache.createDesktopCacheDriver
import me.paxton.yanamix.data.cache.toPayload
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext

/**
 * Regression tests for gated root loading, candidate-scoped GC, selective query notifications,
 * lazy older-version retirement, and membership sync detail-ref backfill safety.
 */
class MediaCacheGatedRootLoadAndCandidateGcTest {

    @Test
    fun additiveWriteAndEpisodeMaterializationSkipRootLoadsAndScopeGc() {
        withTestEnv("gated-additive-") { env ->
            // Seed a cached series detail so detail-protected IDs and episode materialization are non-empty.
            val seriesDetail = sampleSeriesDetail("series-1", episodeIds = listOf("ep-1", "ep-2"))
            env.cache.transaction {
                env.writes.writeCachedDetailRows(
                    scope = SCOPE,
                    ref = seriesDetail.ref,
                    detail = seriesDetail,
                    payload = cachedMediaJson.encodeToString(seriesDetail.toPayload()),
                    responseReceivedAtEpochMs = 1_000L,
                )
            }

            // 1. Additive single-item write (replaceSnapshot = false, retireAbsentContributions = false).
            env.driver.reset()
            env.writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = "additive:${SCOPE.serverId.value}:${SCOPE.userId.value}",
                items = listOf(sampleItem("single-1", MediaType.Movie)),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 2_000L,
                replaceSnapshot = false,
                retireAbsentContributions = false,
            )
            assertZeroRootLoadsAndZeroScopeGc(env.driver, "additive writeCachedItems")

            // 2. materializeEpisodeSummaryFromCachedSeries (uses replaceSnapshot = false).
            env.driver.reset()
            val materialized = env.cache.transactionWithResult {
                env.writes.materializeEpisodeSummaryFromCachedSeries(SCOPE, MediaId("ep-1"))
            }
            assertTrue(materialized, "Expected ep-1 to materialize from cached series detail")
            assertZeroRootLoadsAndZeroScopeGc(
                env.driver,
                "materializeEpisodeSummaryFromCachedSeries",
                allowDetailRefLookupByEpisode = true,
            )
        }
    }

    @Test
    fun coldStartAndUnchangedShelfRefreshSkipRootLoadsGcAndEmitZeroGcNotifications() {
        withTestEnv("gated-unchanged-") { env ->
            val seriesDetail = sampleSeriesDetail("series-cold", episodeIds = listOf("ep-cold-1"))
            env.cache.transaction {
                env.writes.writeCachedDetailRows(
                    scope = SCOPE,
                    ref = seriesDetail.ref,
                    detail = seriesDetail,
                    payload = cachedMediaJson.encodeToString(seriesDetail.toPayload()),
                    responseReceivedAtEpochMs = 1_000L,
                )
            }

            val shelfKey = "browse:v8:${SCOPE.serverId.value}:${SCOPE.userId.value}:lib-1"
            val shelfItems = listOf(
                sampleItem("movie-1", MediaType.Movie),
                sampleItem("movie-2", MediaType.Movie),
            )

            // Cold start: previousMediaIds is empty -> zero root loads, zero scope GC.
            env.driver.reset()
            val coldTiming = CacheCommitTiming.begin(
                nanoTime = ::currentMonotonicNanos,
                path = CommitWritePath.Items,
                kindName = "browse",
                intentName = "cold-start",
            )
            env.writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = shelfKey,
                items = shelfItems,
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 2_000L,
                replaceSnapshot = true,
                timing = coldTiming,
            )
            val coldSnapshot = coldTiming.snapshot(CommitAttemptOutcome.Completed, null)
            assertZeroRootLoadsAndZeroScopeGc(env.driver, "cold-start shelf write")
            assertNull(coldSnapshot.phaseValues[CommitTimingPhase.GcScopeTotal])
            assertNull(coldSnapshot.sizes[LogContext.CACHE_TIMING_LOCALLY_OWNED_MEDIA_IDS_SIZE])
            assertNull(coldSnapshot.sizes[LogContext.CACHE_TIMING_DETAIL_PROTECTED_MEDIA_IDS_SIZE])

            // Unchanged shelf refresh: identical items -> zero absent IDs -> zero root loads, zero scope GC.
            env.driver.reset()
            val refreshTiming = CacheCommitTiming.begin(
                nanoTime = ::currentMonotonicNanos,
                path = CommitWritePath.Items,
                kindName = "browse",
                intentName = "unchanged-refresh",
            )
            env.writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = shelfKey,
                items = shelfItems,
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 3_000L,
                replaceSnapshot = true,
                timing = refreshTiming,
            )
            val refreshSnapshot = refreshTiming.snapshot(CommitAttemptOutcome.Completed, null)
            assertZeroRootLoadsAndZeroScopeGc(env.driver, "unchanged shelf refresh")
            assertNull(refreshSnapshot.phaseValues[CommitTimingPhase.GcScopeTotal])
            assertNull(refreshSnapshot.sizes[LogContext.CACHE_TIMING_LOCALLY_OWNED_MEDIA_IDS_SIZE])
            assertNull(refreshSnapshot.sizes[LogContext.CACHE_TIMING_DETAIL_PROTECTED_MEDIA_IDS_SIZE])

            // Direct candidate GC with empty candidates emits zero notifyQueries events across all 3 tables.
            val notifications = registerGcTableListeners(env.cache)
            env.cache.transaction {
                env.gc.deleteUnreferencedMediaRowsForCandidates(SCOPE, emptyList())
            }
            assertEquals(0, notifications.contributions.get())
            assertEquals(0, notifications.mediaItems.get())
            assertEquals(0, notifications.userStates.get())
        }
    }

    @Test
    fun shelfRetirementDeletesOrphansAcrossAllFourTablesAndRespectsAllFiveRoots() {
        withTestEnv("gated-retire-roots-") { env ->
            val shelfKey = "browse:v8:${SCOPE.serverId.value}:${SCOPE.userId.value}:lib-1"
            val otherShelfKey = "browse:v8:${SCOPE.serverId.value}:${SCOPE.userId.value}:lib-2"

            val orphan = sampleItem("orphan-1", MediaType.Movie)
            val protectedByQuery = sampleItem("prot-query", MediaType.Movie)
            val protectedByMembership = sampleItem("prot-member", MediaType.Movie)
            val protectedByPending = sampleItem("prot-pending", MediaType.Movie)
            val protectedByDetail = sampleItem("prot-detail-ep", MediaType.Episode)
            val protectedByPerson = sampleItem("prot-person-movie", MediaType.Movie)
            val keptOnShelf = sampleItem("kept-1", MediaType.Movie)

            val allInitial = listOf(
                orphan,
                protectedByQuery,
                protectedByMembership,
                protectedByPending,
                protectedByDetail,
                protectedByPerson,
                keptOnShelf,
            )

            // Populate primary shelf.
            env.writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = shelfKey,
                items = allInitial,
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 1_000L,
                replaceSnapshot = true,
            )

            // Root 1: CachedQueryResult (another shelf).
            env.writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = otherShelfKey,
                items = listOf(protectedByQuery),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 1_100L,
                replaceSnapshot = true,
            )

            // Root 2: CachedMediaLibraryMembership (remote member, local_intent = 0 so writeCachedItems still retires its shelf contribution, but GC keeps its user state).
            env.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
                SCOPE.serverId.value,
                SCOPE.userId.value,
                protectedByMembership.ref.mediaId.value,
            )

            // Root 3: PendingOperation (Pending state).
            env.driver.execute(
                identifier = null,
                sql = """
                    INSERT INTO PendingOperation (
                        server_id, user_id, entity_id, op_kind, payload, coalesce_key,
                        state, created_at_epoch_ms, updated_at_epoch_ms, attempt_count
                    ) VALUES (?, ?, ?, 'Favorite', '{}', 'fav:prot-pending', 'Pending', 1200, 1200, 0)
                """.trimIndent(),
                parameters = 3,
                binders = {
                    bindString(0, SCOPE.serverId.value)
                    bindString(1, SCOPE.userId.value)
                    bindString(2, protectedByPending.ref.mediaId.value)
                },
            )

            // Root 4: CachedMediaDetailRef.
            val seriesDetail = sampleSeriesDetail("series-prot", episodeIds = listOf(protectedByDetail.ref.mediaId.value))
            env.cache.transaction {
                env.writes.writeCachedDetailRows(
                    scope = SCOPE,
                    ref = seriesDetail.ref,
                    detail = seriesDetail,
                    payload = cachedMediaJson.encodeToString(seriesDetail.toPayload()),
                    responseReceivedAtEpochMs = 1_300L,
                )
            }

            // Root 5: CachedPersonDetailRef.
            val personDetail = PersonDetail(
                ref = PersonRef(SCOPE.serverId, PersonId("person-prot"), "Protected Actor"),
                name = "Protected Actor",
                movies = listOf(protectedByPerson),
            )
            env.cache.transaction {
                env.cache.cachedPersonDetailQueries.insertOrReplace(
                    server_id = SCOPE.serverId.value,
                    user_id = SCOPE.userId.value,
                    person_id = personDetail.ref.personId.value,
                    payload = cachedMediaJson.encodeToString(personDetail.toPayload()),
                    payload_version = CachedPersonDetailPayload.VERSION,
                    cached_at_epoch_ms = 1_400L,
                )
                // Intentionally leave CachedPersonDetailRef unindexed to also prove backfill runs before retirement.
            }

            // Retire all items except keptOnShelf from primary shelf.
            env.driver.reset()
            env.writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = shelfKey,
                items = listOf(keptOnShelf),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 2_000L,
                replaceSnapshot = true,
            )

            // Candidate-scoped GC must not create TEMP table YanamixScopeGcRoots.
            assertTrue(env.driver.executes.none { it.contains("YanamixScopeGcRoots") })

            // Orphan must be deleted across all 4 tables.
            val orphanId = orphan.ref.mediaId.value
            assertTrue(env.cache.cachedMediaItemContributionQueries.selectByMediaIds(SCOPE.serverId.value, SCOPE.userId.value, listOf(orphanId)).executeAsList().isEmpty())
            assertTrue(env.cache.cachedMediaItemQueries.selectByIds(SCOPE.serverId.value, SCOPE.userId.value, listOf(orphanId)).executeAsList().isEmpty())
            assertTrue(env.cache.cachedMediaUserStateQueries.selectByMediaIds(SCOPE.serverId.value, SCOPE.userId.value, listOf(orphanId)).executeAsList().isEmpty())
            assertTrue(env.cache.cachedMediaImageQueries.selectByOwnerIds(SCOPE.serverId.value, SCOPE.userId.value, "Media", listOf(orphanId)).executeAsList().isEmpty())

            // Every item protected by any of the 5 root tables must retain its user state (and query/detail/person/local-owned items retain their media item).
            val protectedIds = listOf(
                protectedByQuery.ref.mediaId.value,
                protectedByMembership.ref.mediaId.value,
                protectedByPending.ref.mediaId.value,
                protectedByDetail.ref.mediaId.value,
                protectedByPerson.ref.mediaId.value,
                keptOnShelf.ref.mediaId.value,
            )
            val survivingUserStates = env.cache.cachedMediaUserStateQueries
                .selectByMediaIds(SCOPE.serverId.value, SCOPE.userId.value, protectedIds)
                .executeAsList()
                .map { it.media_id }
                .toSet()
            assertEquals(protectedIds.toSet(), survivingUserStates)

            val itemProtectedIds = setOf(
                protectedByQuery.ref.mediaId.value,
                protectedByDetail.ref.mediaId.value,
                protectedByPerson.ref.mediaId.value,
                keptOnShelf.ref.mediaId.value,
            )
            val survivingItems = env.cache.cachedMediaItemQueries
                .selectByIds(SCOPE.serverId.value, SCOPE.userId.value, itemProtectedIds.toList())
                .executeAsList()
                .map { it.media_id }
                .toSet()
            assertEquals(itemProtectedIds, survivingItems)
        }
    }

    @Test
    fun shelfRetirementSkipsImageGcWhenAllRetiredCandidatesRemainProtected() {
        withTestEnv("gated-skip-image-gc-") { env ->
            val shelf1 = "browse:v8:${SCOPE.serverId.value}:${SCOPE.userId.value}:lib-1"
            val shelf2 = "browse:v8:${SCOPE.serverId.value}:${SCOPE.userId.value}:lib-2"
            val shared = sampleItem("shared-movie", MediaType.Movie)
            val kept = sampleItem("kept-movie", MediaType.Movie)

            env.writes.writeCachedItems(SCOPE, shelf1, listOf(shared, kept), ItemCacheSource.Browse, 1_000L, replaceSnapshot = true)
            env.writes.writeCachedItems(SCOPE, shelf2, listOf(shared), ItemCacheSource.Browse, 1_100L, replaceSnapshot = true)

            // Retiring shared from shelf1 leaves it protected by shelf2's CachedQueryResult and contribution:
            // zero CachedMediaItem rows are deleted, so deleteUnreferencedImages must be skipped.
            env.driver.reset()
            env.writes.writeCachedItems(SCOPE, shelf1, listOf(kept), ItemCacheSource.Browse, 2_000L, replaceSnapshot = true)

            val imageGcExecutes = env.driver.executes.filter {
                it.contains("DELETE FROM CachedMediaImage") && it.contains("NOT EXISTS")
            }
            assertTrue(
                imageGcExecutes.isEmpty(),
                "Expected deleteUnreferencedImages to be skipped when 0 CachedMediaItem rows were deleted, found: $imageGcExecutes",
            )
        }
    }

    @Test
    fun retireOlderQueryVersionsLazilyLoadsDetailProtectedIdsAndCleansRetiredOrphans() {
        withTestEnv("gated-older-version-") { env ->
            val oldKey = "browse:v7:${SCOPE.serverId.value}:${SCOPE.userId.value}:lib-1"
            val newKey = "browse:v8:${SCOPE.serverId.value}:${SCOPE.userId.value}:lib-1"
            val oldOrphan = sampleItem("old-v7-orphan", MediaType.Movie)
            val newItem = sampleItem("new-v8-item", MediaType.Movie)

            // Seed v7 snapshot.
            env.writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = oldKey,
                items = listOf(oldOrphan),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 1_000L,
                replaceSnapshot = true,
            )

            // Writing v8 for the first time has previousMediaIds = empty (so absentMediaIds is empty),
            // but retireOlderQueryVersions finds v7 -> lazily loads detailProtectedMediaIds AND cleans up oldOrphan.
            env.driver.reset()
            env.writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = newKey,
                items = listOf(newItem),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 2_000L,
                replaceSnapshot = true,
            )

            assertTrue(
                env.driver.queries.any { it.contains("CachedMediaDetailRef") },
                "Expected lazy detailProtectedMediaIds load when retiring older cache key v7",
            )
            assertTrue(env.driver.executes.none { it.contains("YanamixScopeGcRoots") })
            assertTrue(
                env.cache.cachedMediaItemQueries
                    .selectByIds(SCOPE.serverId.value, SCOPE.userId.value, listOf(oldOrphan.ref.mediaId.value))
                    .executeAsList()
                    .isEmpty(),
                "Expected old-v7-orphan to be cleaned up by candidate-scoped GC",
            )
            assertTrue(
                env.cache.cachedMediaUserStateQueries
                    .selectByMediaIds(SCOPE.serverId.value, SCOPE.userId.value, listOf(oldOrphan.ref.mediaId.value))
                    .executeAsList()
                    .isEmpty(),
                "Expected old-v7-orphan user state to be cleaned up by candidate-scoped GC",
            )

            // Subsequent unchanged v8 write finds zero retired keys -> zero detail ref queries and zero GC.
            env.driver.reset()
            env.writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = newKey,
                items = listOf(newItem),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 3_000L,
                replaceSnapshot = true,
            )
            assertZeroRootLoadsAndZeroScopeGc(env.driver, "unchanged v8 refresh after v7 retirement")
        }
    }

    @Test
    fun membershipSyncBackfillsUnindexedLegacyDetailAndPersonDetailRefsBeforeGc() = runTest {
        withTestEnv("gated-membership-backfill-") { env ->
            val episodeProtected = sampleItem("legacy-detail-ep", MediaType.Episode)
            val personMovieProtected = sampleItem("legacy-person-movie", MediaType.Movie)
            val removedMember = sampleItem("removed-remote-member", MediaType.Movie)
            val keptMember = sampleItem("kept-remote-member", MediaType.Movie)

            // Insert legacy unindexed CachedMediaDetail (protects episodeProtected) and CachedPersonDetail (protects personMovieProtected),
            // plus their cached items/user-states with no query result root.
            val seriesDetail = sampleSeriesDetail("legacy-series", episodeIds = listOf(episodeProtected.ref.mediaId.value))
            val personDetail = PersonDetail(
                ref = PersonRef(SCOPE.serverId, PersonId("legacy-person"), "Legacy Actor"),
                name = "Legacy Actor",
                movies = listOf(personMovieProtected),
            )
            env.cache.transaction {
                env.cache.cachedMediaDetailQueries.insertOrReplace(
                    server_id = SCOPE.serverId.value,
                    user_id = SCOPE.userId.value,
                    media_id = seriesDetail.ref.mediaId.value,
                    payload = cachedMediaJson.encodeToString(seriesDetail.toPayload()),
                    payload_version = CachedMediaDetailPayload.VERSION,
                    cached_at_epoch_ms = 1_000L,
                )
                env.cache.cachedPersonDetailQueries.insertOrReplace(
                    server_id = SCOPE.serverId.value,
                    user_id = SCOPE.userId.value,
                    person_id = personDetail.ref.personId.value,
                    payload = cachedMediaJson.encodeToString(personDetail.toPayload()),
                    payload_version = CachedPersonDetailPayload.VERSION,
                    cached_at_epoch_ms = 1_000L,
                )
                // Seed unreferenced items (protected only by the unindexed detail/person rows above) and a remote member that will be removed.
                env.writes.writeCachedItems(
                    scope = SCOPE,
                    cacheKey = "seed-protected",
                    items = listOf(episodeProtected, personMovieProtected, removedMember, keptMember),
                    source = ItemCacheSource.Browse,
                    responseReceivedAtEpochMs = 1_000L,
                    replaceSnapshot = false,
                    retireAbsentContributions = false,
                    runScopeGc = false,
                )
                env.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
                    SCOPE.serverId.value,
                    SCOPE.userId.value,
                    removedMember.ref.mediaId.value,
                )
                env.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
                    SCOPE.serverId.value,
                    SCOPE.userId.value,
                    keptMember.ref.mediaId.value,
                )
            }

            // Confirm ref tables are empty before runScopeMediaGc.
            assertTrue(
                env.cache.cachedMediaDetailRefQueries
                    .selectDistinctRefMediaIdsByScopeAndVersion(SCOPE.serverId.value, SCOPE.userId.value, CachedMediaDetailPayload.VERSION)
                    .executeAsList()
                    .isEmpty(),
            )
            assertTrue(
                env.cache.cachedPersonDetailRefQueries
                    .selectDistinctRefMediaIdsByScopeAndVersion(SCOPE.serverId.value, SCOPE.userId.value, CachedPersonDetailPayload.VERSION)
                    .executeAsList()
                    .isEmpty(),
            )

            // Simulate MediaCacheMembership.synchronizeLibraryMembership transaction:
            // writeCachedItems with no absent items (so it skips root loads), replace membership removing removedMember, then runScopeMediaGc.
            val store = MediaMembershipStore(env.cache)
            env.cache.transaction {
                val removedMediaRoots = env.writes.writeCachedItems(
                    scope = SCOPE,
                    cacheKey = "membership:${SCOPE.serverId.value}:${SCOPE.userId.value}:user",
                    items = listOf(keptMember),
                    source = ItemCacheSource.Browse,
                    responseReceivedAtEpochMs = 2_000L,
                    replaceSnapshot = false,
                    retireAbsentContributions = true,
                    runScopeGc = false,
                )
                store.replaceMembersAndWatermark(
                    serverId = SCOPE.serverId,
                    userId = SCOPE.userId,
                    members = listOf(keptMember.ref.mediaId),
                    watermark = MediaSyncWatermark(null),
                    lastRefreshEpochMs = 2_000L,
                )
                env.writes.runScopeMediaGc(SCOPE, forceImageGc = removedMediaRoots)
            }

            // Both ref tables must have been backfilled before GC.
            assertTrue(
                episodeProtected.ref.mediaId.value in env.cache.cachedMediaDetailRefQueries
                    .selectDistinctRefMediaIdsByScopeAndVersion(SCOPE.serverId.value, SCOPE.userId.value, CachedMediaDetailPayload.VERSION)
                    .executeAsList(),
            )
            assertTrue(
                personMovieProtected.ref.mediaId.value in env.cache.cachedPersonDetailRefQueries
                    .selectDistinctRefMediaIdsByScopeAndVersion(SCOPE.serverId.value, SCOPE.userId.value, CachedPersonDetailPayload.VERSION)
                    .executeAsList(),
            )

            // Legacy detail/person protected items + keptMember survive; removedMember is cleaned up across all 4 tables.
            val surviving = env.cache.cachedMediaItemQueries
                .selectByIds(
                    SCOPE.serverId.value,
                    SCOPE.userId.value,
                    listOf(
                        episodeProtected.ref.mediaId.value,
                        personMovieProtected.ref.mediaId.value,
                        keptMember.ref.mediaId.value,
                        removedMember.ref.mediaId.value,
                    ),
                )
                .executeAsList()
                .map { it.media_id }
                .toSet()
            assertEquals(
                setOf(episodeProtected.ref.mediaId.value, personMovieProtected.ref.mediaId.value, keptMember.ref.mediaId.value),
                surviving,
            )
            assertTrue(
                env.cache.cachedMediaImageQueries
                    .selectByOwnerIds(SCOPE.serverId.value, SCOPE.userId.value, "Media", listOf(removedMember.ref.mediaId.value))
                    .executeAsList()
                    .isEmpty(),
                "Expected removedMember images to be deleted without leaking orphans",
            )
        }
    }

    private fun assertZeroRootLoadsAndZeroScopeGc(
        driver: RecordingDriver,
        label: String,
        allowDetailRefLookupByEpisode: Boolean = false,
    ) {
        val localOwnershipSelects = driver.queries.filter {
            it.contains("CachedMediaLibraryMembership") && it.contains("local_intent")
        }
        assertTrue(localOwnershipSelects.isEmpty(), "$label must not query selectLocallyOwnedMediaIds: $localOwnershipSelects")

        val detailRefSelects = driver.queries.filter { sql ->
            val isDetailRef = sql.contains("CachedMediaDetailRef") || sql.contains("CachedPersonDetailRef")
            if (!isDetailRef) return@filter false
            if (allowDetailRefLookupByEpisode && (
                    sql.contains("SELECT DISTINCT detail_media_id FROM CachedMediaDetailRef") ||
                        (sql.contains("FROM CachedMediaDetail AS d") && sql.contains("NOT EXISTS"))
                    )
            ) {
                return@filter false
            }
            true
        }
        assertTrue(detailRefSelects.isEmpty(), "$label must not load detail-protected IDs or check detail refs: $detailRefSelects")

        val tempGcStatements = driver.executes.filter { it.contains("YanamixScopeGcRoots") }
        assertTrue(tempGcStatements.isEmpty(), "$label must not create TEMP YanamixScopeGcRoots: $tempGcStatements")

        val candidateGcChecks = driver.queries.filter { sql ->
            sql.contains("FROM CachedQueryResult WHERE server_id = ? AND user_id = ? AND media_id IN (") ||
                sql.contains("FROM CachedMediaLibraryMembership WHERE server_id = ? AND user_id = ? AND media_id IN (") ||
                sql.contains("FROM PendingOperation WHERE server_id = ? AND user_id = ? AND state IN ('Pending', 'InFlight') AND entity_id IN (")
        }
        assertTrue(candidateGcChecks.isEmpty(), "$label must not run candidate GC root checks: $candidateGcChecks")

        val imageGcStatements = driver.executes.filter {
            it.contains("DELETE FROM CachedMediaImage") && it.contains("NOT EXISTS")
        }
        assertTrue(imageGcStatements.isEmpty(), "$label must not run deleteUnreferencedImages: $imageGcStatements")
    }

    private data class GcTableListeners(
        val contributions: AtomicInteger,
        val mediaItems: AtomicInteger,
        val userStates: AtomicInteger,
    )

    private fun registerGcTableListeners(cache: YanamixCache): GcTableListeners {
        val contributions = AtomicInteger(0)
        val mediaItems = AtomicInteger(0)
        val userStates = AtomicInteger(0)
        cache.cachedMediaItemContributionQueries
            .selectByMediaIds(SCOPE.serverId.value, SCOPE.userId.value, listOf("__probe__"))
            .addListener(Query.Listener { contributions.incrementAndGet() })
        cache.cachedMediaItemQueries
            .selectByIds(SCOPE.serverId.value, SCOPE.userId.value, listOf("__probe__"))
            .addListener(Query.Listener { mediaItems.incrementAndGet() })
        cache.cachedMediaUserStateQueries
            .selectByMediaIds(SCOPE.serverId.value, SCOPE.userId.value, listOf("__probe__"))
            .addListener(Query.Listener { userStates.incrementAndGet() })
        return GcTableListeners(contributions, mediaItems, userStates)
    }

    private data class TestEnv(
        val driver: RecordingDriver,
        val cache: YanamixCache,
        val gc: SharedScopeMediaGc,
        val writes: MediaCacheWrites,
    )

    private inline fun withTestEnv(prefix: String, block: (TestEnv) -> Unit) {
        val directory = Files.createTempDirectory(prefix)
        var rawDriver: SqlDriver? = null
        try {
            rawDriver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val recording = RecordingDriver(rawDriver)
            val cache = YanamixCache(recording)
            val gc = SharedScopeMediaGc(recording)
            val lifecycle = SqlCacheLifecycle(cache)
            val session = DatasourceAuthSession(
                sessionId = "session-1",
                serverId = SCOPE.serverId,
                serverUrl = "https://example.test",
                user = DatasourceUser(id = SCOPE.userId, displayName = "tester"),
                authState = DatasourceAuthState.Authenticated,
                accessToken = "token",
            )
            val commits = MediaCacheCommitPipeline(
                sqlCacheLifecycle = lifecycle,
                inFlightCoordinator = CacheInFlightCoordinator(),
                monotonicClock = ::currentMonotonicNanos,
                logger = null,
                readSession = { session },
            )
            val writes = MediaCacheWrites(
                sqlCacheLifecycle = lifecycle,
                sharedScopeMediaGc = gc,
                clock = { 10_000L },
                logger = null,
                commits = commits,
                readSession = { session },
            )
            block(TestEnv(recording, cache, gc, writes))
        } finally {
            rawDriver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    private fun sampleItem(id: String, type: MediaType): MediaItem = MediaItem(
        ref = MediaRef(SCOPE.serverId, MediaId(id)),
        title = "Item $id",
        type = type,
        libraryId = LIBRARY_ID,
        images = listOf(MediaImage("https://example.test/$id.jpg", kind = MediaImageKind.Primary)),
        isFavorite = false,
    )

    private fun sampleSeriesDetail(seriesId: String, episodeIds: List<String>): MediaDetail = MediaDetail(
        ref = MediaRef(SCOPE.serverId, MediaId(seriesId)),
        title = "Series $seriesId",
        type = MediaType.Series,
        libraryId = LIBRARY_ID,
        seasons = listOf(
            SeasonSummary(
                id = MediaId("$seriesId-s1"),
                title = "Season 1",
                seasonNumber = 1,
                episodeCount = episodeIds.size,
            ),
        ),
        episodes = episodeIds.mapIndexed { index, epId ->
            EpisodeSummary(
                id = MediaId(epId),
                title = "Episode ${index + 1}",
                seasonNumber = 1,
                episodeNumber = index + 1,
                runtime = 42.minutes,
                images = listOf(MediaImage("https://example.test/$epId.jpg", kind = MediaImageKind.Primary)),
            )
        },
    )

    private fun silentLogger(): AppLogger =
        Proxy.newProxyInstance(AppLogger::class.java.classLoader, arrayOf(AppLogger::class.java)) { _, _, _ -> null } as AppLogger

    private class RecordingDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
        val executes = mutableListOf<String>()
        val queries = mutableListOf<String>()

        fun reset() {
            executes.clear()
            queries.clear()
        }

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            executes += sql.trim().replace(Regex("\\s+"), " ")
            return delegate.execute(identifier, sql, parameters, binders)
        }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            queries += sql.trim().replace(Regex("\\s+"), " ")
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }
    }

    private companion object {
        val SCOPE = CacheScope(ServerId("gated-server"), UserId("gated-user"))
        val LIBRARY_ID = LibraryId("gated-lib")
    }
}
