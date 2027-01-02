package me.paxton.yanamix.data.cache

import app.cash.sqldelight.Transacter
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.io.File
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel

class CacheQueryPlanTest {
    @Test
    fun localOwnershipSelectionUsesPartialIndexAndGcDeletesUseMembershipScopeIndex() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also(YanamixCache.Schema::create)
        try {
            val statements = mutableListOf<Pair<String, Int>>()
            val recording = object : SqlDriver by driver {
                override fun execute(identifier: Int?, sql: String, parameters: Int,
                    binders: (SqlPreparedStatement.() -> Unit)?): QueryResult<Long> {
                    statements += sql to parameters
                    return driver.execute(identifier, sql, parameters, binders)
                }
                override fun <R> executeQuery(identifier: Int?, sql: String, mapper: (SqlCursor) -> QueryResult<R>,
                    parameters: Int, binders: (SqlPreparedStatement.() -> Unit)?): QueryResult<R> {
                    statements += sql to parameters
                    return driver.executeQuery(identifier, sql, mapper, parameters, binders)
                }
            }
            val cache = YanamixCache(recording)
            cache.cachedMediaLibraryMembershipQueries.selectLocallyOwnedMediaIds("s", "u").executeAsList()
            cache.cachedMediaItemContributionQueries.deleteUnreferencedByScopeWithPendingOperations("s", "u")
            cache.cachedMediaItemQueries.deleteUnreferencedByScopeWithPendingOperations("s", "u")
            cache.cachedMediaUserStateQueries.deleteUnreferencedByScopeWithPendingOperations("s", "u")
            cache.cachedMediaItemContributionQueries.deleteUnreferencedByScopeWithProtectedMediaIdsAndPendingOperations("s", "u", listOf("detail"))
            cache.cachedMediaItemQueries.deleteUnreferencedByScopeWithProtectedMediaIdsAndPendingOperations("s", "u", listOf("detail"))
            cache.cachedMediaUserStateQueries.deleteUnreferencedByScopeWithProtectedMediaIdsAndPendingOperations("s", "u", listOf("detail"))
            // 退休旧版本的受保护删除：保护集已在 Kotlin 侧减掉，成员保护子查询仍须走成员表主键。
            cache.cachedMediaItemContributionQueries.deleteBySourcesAndMediaIdsExceptMembers("s", "u", listOf("retired"), listOf("candidate"))
            cache.cachedMediaImageQueries.deleteMediaBySourceKeysAndOwnerIdsExceptMembers("s", "u", listOf("retired"), listOf("candidate"))
            // P5o.4：释放语句（ADR-0069 §4.8.4）。local_intent = 1 谓词使 partial index 可用；
            // P5p.1 起成员表主键 (server_id, user_id, media_id) 同为候选。任选其一即可，
            // 但不得退化为成员表 SCAN。
            cache.cachedMediaLibraryMembershipQueries.releaseLocallyOwnedByMediaIds("s", "u", listOf("m"))
            assertEquals(10, statements.size)
            for ((index, statement) in statements.withIndex()) {
                val plan = driver.queryPlan(statement.first, List(statement.second) { "fixture" })
                println("P5P_MEMBERSHIP_INDEX statement=$index plan=${plan.joinToString(" | ")}")
                if (index == 0) {
                    // selectLocallyOwnedMediaIds 的 WHERE local_intent = 1 仍由 partial index 覆盖。
                    assertTrue(plan.any { it.contains("CachedMediaLibraryMembership_local_intent_idx") }, "statement=$index: $plan")
                    assertFalse(plan.any { it.contains("TEMP B-TREE") }, "$plan")
                } else if (index == 9) {
                    assertTrue(
                        plan.any {
                            it.contains("CachedMediaLibraryMembership_local_intent_idx") ||
                                it.contains("sqlite_autoindex_CachedMediaLibraryMembership_1") ||
                                (it.contains("CachedMediaLibraryMembership") && it.contains("PRIMARY KEY"))
                        },
                        "statement=$index: $plan",
                    )
                } else {
                    // P5p.1（ADR-0069 §4.10）：成员表去库后 scope_media_idx 删除，GC 删除的成员
                    // 保护子查询按 (server_id, user_id, media_id) 查找——恰为新表主键，走
                    // sqlite_autoindex_CachedMediaLibraryMembership_1（或报告为 PRIMARY KEY），
                    // 不得退化为成员表 SCAN。
                    assertTrue(
                        plan.any {
                            it.contains("sqlite_autoindex_CachedMediaLibraryMembership_1") ||
                                (it.contains("CachedMediaLibraryMembership") && it.contains("PRIMARY KEY"))
                        },
                        "statement=$index: $plan",
                    )
                }
                assertFalse(
                    plan.any { it.contains("SCAN member") || it.contains("SCAN CachedMediaLibraryMembership") },
                    "statement=$index: $plan",
                )
            }
        } finally {
            driver.close()
        }
    }

    @Test
    fun criticalScopeAndReverseQueriesUseIndexes() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also(YanamixCache.Schema::create)

        listOf("CachedMediaItem", "CachedMediaItemContribution", "CachedMediaUserState").forEach { table ->
            val plan = driver.queryPlan(
                """
                    DELETE FROM $table
                    WHERE server_id = ? AND user_id = ?
                    AND media_id NOT IN (
                        SELECT media_id FROM CachedQueryResult
                        WHERE server_id = ? AND user_id = ?
                    )
                    AND media_id NOT IN (?, ?)
                """.trimIndent(),
                listOf("server-1", "user-1", "server-1", "user-1", "protected-1", "protected-2"),
            )
            assertSearches(plan, table)
            assertSearches(plan, "CachedQueryResult")
        }

        listOf("CachedLibrary", "CachedGenre", "CachedQueryResult", "CacheMetadata").forEach { table ->
            assertSearches(
                driver.queryPlan("DELETE FROM $table WHERE server_id = ?", listOf("server-1")),
                table,
            )
        }

        assertSearches(
            driver.queryPlan(
                """
                    SELECT cache_key FROM CacheMetadata
                    WHERE server_id = ? AND user_id = ? AND family_key = ? AND cache_key != ?
                """.trimIndent(),
                listOf("server-1", "user-1", "browse", "browse:v2"),
            ),
            "CacheMetadata",
        )
        val libraryReversePlan = driver.queryPlan(
            """
                SELECT item_id FROM ItemLibraryAttribution
                WHERE server_id = ? AND user_id = ? AND library_id = ?
            """.trimIndent(),
            listOf("server-1", "user-1", "library-1"),
        )
        assertSearches(libraryReversePlan, "ItemLibraryAttribution")
        assertTrue(
            libraryReversePlan.any { it.contains("ItemLibraryAttribution_scope_library_idx") },
            "library reverse query does not use library_id index: $libraryReversePlan",
        )

        // P5p.1（ADR-0069 §4.10）：成员表已无 library 维度（selectByLibrary / scope_library_idx
        // 随列删除），原「按库查成员走 scope_library_idx」断言随语句一并移除。

        val cache = YanamixCache(driver)
        cache.itemLibraryAttributionQueries.insertOrReplace("server-1", "user-1", "item-1", "library-1", 1L)
        cache.itemLibraryAttributionQueries.insertOrReplace("server-1", "user-1", "item-2", "library-1", 1L)
        cache.itemLibraryAttributionQueries.insertOrReplace("server-1", "user-1", "item-3", "library-2", 1L)
        assertEquals(
            setOf("item-1", "item-2"),
            cache.itemLibraryAttributionQueries
                .selectItemIdsByLibrary("server-1", "user-1", "library-1")
                .executeAsList()
                .toSet(),
        )
        driver.close()
    }

    @Test
    fun queryResultImageAndEffectiveUserStateQueriesUseCompositeIndexesWithoutCorrelatedSubqueries() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also(YanamixCache.Schema::create)
        try {
            assertQueryResultImageAndEffectiveUserStateQueryPlans(driver)
        } finally {
            driver.close()
        }
    }

    @Test
    fun pendingOperationQueriesUseCompositeIndexesWithoutFullTableScans() {
        val directory = createTempDirectory("query-plan-pending-op-fresh-v16")
        val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), noOpLogger())
        try {
            assertEquals(17L, driver.singleLong("PRAGMA user_version"))
            assertPendingOperationQueryPlans(driver)
        } finally {
            driver.close()
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun upgradedSchemaThirteenDatabaseRetainsCompositeIndexesAndQueryPlans() {
        val directory = createTempDirectory("query-plan-upgraded-v13")
        val database = directory.resolve("cache.db")
        Files.copy(File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        val driver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        try {
            YanamixCache.Schema.migrate(driver, 1L, 11L)
            driver.execute(null, "PRAGMA user_version = 11", 0, null)
            YanamixCache.Schema.migrate(driver, 11L, 12L)
            driver.execute(null, "PRAGMA user_version = 12", 0, null)
            initializeDesktopCacheSchema(driver, databaseExisted = true)

            assertEquals(17L, driver.singleLong("PRAGMA user_version"))
            val existingIndexes = driver.executeQuery(
                identifier = null,
                sql = "SELECT name FROM sqlite_master WHERE type = 'index'",
                mapper = { cursor ->
                    val names = buildSet {
                        while (cursor.next().value) add(cursor.getString(0).orEmpty())
                    }
                    QueryResult.Value(names)
                },
                parameters = 0,
                binders = null,
            ).value
            assertTrue("CachedQueryResult_scope_key_pos_idx" in existingIndexes)
            assertTrue("CachedMediaImage_scope_source_idx" in existingIndexes)
            assertTrue("CachedMediaDetailRef_scope_version_ref_idx" in existingIndexes)
            assertTrue("CachedPersonDetailRef_scope_version_kind_ref_idx" in existingIndexes)
            assertTrue("PendingOperation_state_id_idx" in existingIndexes)
            assertTrue("PendingOperation_coalesce_id_idx" in existingIndexes)

            // Verify PR #29's composite indexes and effective user state query plans on the upgraded DB.
            assertQueryResultImageAndEffectiveUserStateQueryPlans(driver)

            // Verify PR #36's CachedMediaDetailRef secondary index query plans on the upgraded DB.
            val distinctRefPlan = driver.queryPlan(
                "SELECT DISTINCT ref_media_id FROM CachedMediaDetailRef WHERE server_id = ? AND user_id = ? AND payload_version = ?",
                listOf("server-0", "user-0", CachedMediaDetailPayload.VERSION.toString()),
            )
            assertTrue(
                distinctRefPlan.any { it.contains("CachedMediaDetailRef_scope_version_ref_idx") },
                "selectDistinctRefMediaIdsByScopeAndVersion on upgraded DB must use CachedMediaDetailRef_scope_version_ref_idx: $distinctRefPlan",
            )
            assertFalse(distinctRefPlan.any { it.contains("SCAN CachedMediaDetailRef") }, "$distinctRefPlan")

            val reverseRefPlan = driver.queryPlan(
                "SELECT DISTINCT detail_media_id FROM CachedMediaDetailRef WHERE server_id = ? AND user_id = ? AND payload_version = ? AND ref_media_id = ? AND ref_kind = ?",
                listOf("server-0", "user-0", CachedMediaDetailPayload.VERSION.toString(), "media-0-0", "Episode"),
            )
            assertTrue(
                reverseRefPlan.any { it.contains("SEARCH CachedMediaDetailRef") },
                "selectDetailMediaIdsByRef on upgraded DB must use index SEARCH: $reverseRefPlan",
            )
            assertFalse(reverseRefPlan.any { it.contains("SCAN CachedMediaDetailRef") }, "$reverseRefPlan")

            // Verify PR #43's CachedPersonDetailRef secondary index and anti-join backfill query plans.
            val personDistinctRefPlan = driver.queryPlan(
                "SELECT DISTINCT ref_media_id FROM CachedPersonDetailRef WHERE server_id = ? AND user_id = ? AND payload_version = ? AND ref_kind IN ('Movie', 'Series')",
                listOf("server-0", "user-0", CachedPersonDetailPayload.VERSION.toString()),
            )
            assertTrue(
                personDistinctRefPlan.any { it.contains("CachedPersonDetailRef_scope_version_kind_ref_idx") },
                "CachedPersonDetailRef selectDistinctRefMediaIdsByScopeAndVersion must use secondary index: $personDistinctRefPlan",
            )
            assertFalse(personDistinctRefPlan.any { it.contains("SCAN CachedPersonDetailRef") }, "$personDistinctRefPlan")

            val personBackfillPlan = driver.queryPlan(
                """
                    SELECT d.person_id, d.payload, d.payload_version
                    FROM CachedPersonDetail AS d
                    WHERE d.server_id = ? AND d.user_id = ? AND d.payload_version = ?
                      AND NOT EXISTS (
                          SELECT 1
                          FROM CachedPersonDetailRef AS r
                          WHERE r.server_id = d.server_id
                            AND r.user_id = d.user_id
                            AND r.person_id = d.person_id
                            AND r.ref_media_id = ''
                            AND r.ref_kind IN ('Indexed', 'Corrupt')
                            AND r.payload_version = d.payload_version
                      )
                """.trimIndent(),
                listOf("server-0", "user-0", CachedPersonDetailPayload.VERSION.toString()),
            )
            assertTrue(
                personBackfillPlan.any { it.contains("SEARCH d") },
                "Person backfill outer query must use primary key SEARCH: $personBackfillPlan",
            )
            assertTrue(
                personBackfillPlan.any { it.contains("SEARCH r") },
                "Person backfill anti-join subquery must use index SEARCH: $personBackfillPlan",
            )
            assertFalse(
                personBackfillPlan.any { it.contains("SCAN CachedPersonDetail") || it.contains("SCAN d") || it.contains("SCAN r") },
                "Person backfill must not table-scan: $personBackfillPlan",
            )

            // Verify PendingOperation state/coalesce composite indexes on the upgraded DB.
            assertPendingOperationQueryPlans(driver)
        } finally {
            driver.close()
            directory.toFile().deleteRecursively()
        }
    }

    private fun assertPendingOperationQueryPlans(driver: SqlDriver) {
        val cache = YanamixCache(driver)
        val pendingOps = cache.pendingOperationQueries

        // Seed multi-state rows (Pending, InFlight, Failed) so query plans reflect populated tables.
        for (i in 0 until 20) {
            val coalesceKey = "server-0:user-0:media-$i:SetProgress"
            pendingOps.insert(
                server_id = "server-0",
                user_id = "user-0",
                entity_id = "media-$i",
                op_kind = "SetProgress",
                payload = """{"positionMs":${i * 1000},"durationMs":60000,"lastPlayedEpochMs":1000}""",
                coalesce_key = coalesceKey,
                created_at_epoch_ms = 1_000L + i,
                updated_at_epoch_ms = 1_000L + i,
            )
            if (i % 3 != 0) {
                val id = pendingOps.selectPendingByCoalesceKey(coalesceKey).executeAsOne().id
                pendingOps.markInFlight(2_000L + i, id)
                if (i % 3 == 2) {
                    pendingOps.markFailed(3_000L + i, 3_000L + i, "Network", "timeout", id)
                }
            }
        }

        val statements = mutableListOf<Pair<String, String>>()
        val parameterCounts = mutableListOf<Int>()
        var currentLabel = ""
        val recording = object : SqlDriver by driver {
            override fun execute(
                identifier: Int?,
                sql: String,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<Long> {
                statements += currentLabel to sql
                parameterCounts += parameters
                return driver.execute(identifier, sql, parameters, binders)
            }

            override fun <R> executeQuery(
                identifier: Int?,
                sql: String,
                mapper: (SqlCursor) -> QueryResult<R>,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<R> {
                statements += currentLabel to sql
                parameterCounts += parameters
                return driver.executeQuery(identifier, sql, mapper, parameters, binders)
            }
        }
        val recordedPendingOps = YanamixCache(recording).pendingOperationQueries

        // State-indexed queries (expected: PendingOperation_state_id_idx)
        currentLabel = "selectPending"
        recordedPendingOps.selectPending().executeAsList()
        currentLabel = "selectFailed"
        recordedPendingOps.selectFailed().executeAsList()
        currentLabel = "selectInFlight"
        recordedPendingOps.selectInFlight().executeAsList()
        currentLabel = "countPending"
        recordedPendingOps.countPending().executeAsOne()

        // Coalesce-indexed read queries (expected: PendingOperation_coalesce_id_idx)
        currentLabel = "selectPendingAndFailedByCoalesceKey"
        recordedPendingOps.selectPendingAndFailedByCoalesceKey("server-0:user-0:media-0:SetProgress").executeAsList()
        currentLabel = "selectActiveByCoalesceKeyExcept"
        recordedPendingOps.selectActiveByCoalesceKeyExcept("server-0:user-0:media-0:SetProgress", 999_999L).executeAsOneOrNull()

        // State-indexed and coalesce-indexed write queries
        currentLabel = "resetInFlight"
        recordedPendingOps.resetInFlight(4_000L)
        currentLabel = "deleteFailedByCoalesceKey"
        recordedPendingOps.deleteFailedByCoalesceKey("server-0:user-0:media-nonexistent:SetProgress")
        currentLabel = "deletePendingAndFailedByCoalesceKey"
        recordedPendingOps.deletePendingAndFailedByCoalesceKey("server-0:user-0:media-nonexistent:SetProgress")
        currentLabel = "clearPendingAndFailed"
        recordedPendingOps.clearPendingAndFailed()

        // Cross-kind playback/watched bucket queries (expected: PendingOperation_bucket_idx)
        currentLabel = "deleteFailedPlaybackOrWatchedByBucket"
        recordedPendingOps.deleteFailedPlaybackOrWatchedByBucket("server-0", "user-0", "media-nonexistent")
        currentLabel = "deleteOlderFailedPlaybackOrWatchedByBucket"
        recordedPendingOps.deleteOlderFailedPlaybackOrWatchedByBucket("server-0", "user-0", "media-nonexistent", 999_999L)

        assertEquals(12, statements.size)
        val expectedIndexByLabel = mapOf(
            "selectPending" to "PendingOperation_state_id_idx",
            "selectFailed" to "PendingOperation_state_id_idx",
            "selectInFlight" to "PendingOperation_state_id_idx",
            "countPending" to "PendingOperation_state_id_idx",
            "resetInFlight" to "PendingOperation_state_id_idx",
            "clearPendingAndFailed" to "PendingOperation_state_id_idx",
            "selectPendingAndFailedByCoalesceKey" to "PendingOperation_coalesce_id_idx",
            "deletePendingAndFailedByCoalesceKey" to "PendingOperation_coalesce_id_idx",
            "deleteFailedByCoalesceKey" to "PendingOperation_coalesce_id_idx",
            "selectActiveByCoalesceKeyExcept" to "PendingOperation_coalesce_id_idx",
            "deleteFailedPlaybackOrWatchedByBucket" to "PendingOperation_bucket_idx",
            "deleteOlderFailedPlaybackOrWatchedByBucket" to "PendingOperation_bucket_idx",
        )

        statements.forEachIndexed { idx, (label, sql) ->
            val expectedIndex = expectedIndexByLabel.getValue(label)
            val plan = driver.queryPlan(sql, List(parameterCounts[idx]) { "fixture" })
            assertTrue(
                plan.any { it.contains("SEARCH PendingOperation") && it.contains(expectedIndex) },
                "$label must SEARCH PendingOperation via $expectedIndex: $plan",
            )
            assertFalse(
                plan.any { it.contains("SCAN PendingOperation") },
                "$label must not SCAN PendingOperation: $plan",
            )
            assertFalse(
                plan.any { it.contains("TEMP B-TREE") },
                "$label must not use TEMP B-TREE: $plan",
            )
        }

        // Verify PendingOperationWatermark queries use its primary key without full table scans.
        val watermarkSelectPlan = driver.queryPlan(
            "SELECT max_confirmed_playback_or_watched_id FROM PendingOperationWatermark WHERE server_id = ? AND user_id = ? AND entity_id = ?",
            listOf("server-0", "user-0", "media-0"),
        )
        assertSearches(watermarkSelectPlan, "PendingOperationWatermark")
        val watermarkDeletePlan = driver.queryPlan(
            "DELETE FROM PendingOperationWatermark WHERE server_id = ?",
            listOf("server-0"),
        )
        assertSearches(watermarkDeletePlan, "PendingOperationWatermark")
    }

    private fun noOpLogger(): AppLogger = object : AppLogger {
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
    }

    private fun assertQueryResultImageAndEffectiveUserStateQueryPlans(driver: SqlDriver) {
        val cache = YanamixCache(driver)
        // Seed realistic multi-scope rows so SQLite cost estimation matches populated tables.
        for (scopeIdx in 0..1) {
            val server = "server-$scopeIdx"
            val user = "user-$scopeIdx"
            for (k in 0..3) {
                val key = "browse:v8:$server:$user:lib-$k"
                cache.cacheMetadataQueries.upsert(key, server, user, "browse", 1_000L + k)
                for (pos in 0..19) {
                    val mediaId = "media-$k-$pos"
                    cache.cachedQueryResultQueries.insertOrReplace(key, mediaId, server, user, pos.toLong())
                    cache.cachedMediaItemQueries.insertOrReplaceProjected(
                        server_id = server,
                        user_id = user,
                        media_id = mediaId,
                        title = "Title $mediaId",
                        type = "Movie",
                        library_id = "lib-$k",
                        overview = null,
                        runtime_ms = 3_600_000L,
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
                        aggregate_version = 1L,
                        projected_commit_id = 1L,
                        cached_at_epoch_ms = 1_000L,
                    )
                    cache.cachedMediaUserStateQueries.insertOrReplace(
                        server_id = server,
                        user_id = user,
                        media_id = mediaId,
                        watched_status = "Unwatched",
                        playback_position_ms = 0L,
                        playback_duration_ms = 3_600_000L,
                        last_played_epoch_ms = null,
                        is_favorite = 0L,
                        unplayed_item_count = null,
                        cached_at_epoch_ms = 1_000L,
                    )
                    cache.cachedMediaImageQueries.insertOrReplace(
                        server_id = server,
                        user_id = user,
                        owner_kind = "Media",
                        owner_id = mediaId,
                        source_key = key,
                        source_kind = "browse",
                        url = "https://img/$mediaId",
                        full_size_url = null,
                        kind = "Primary",
                        cached_at_epoch_ms = 1_000L,
                    )
                }
            }
            cache.pendingOperationQueries.insert(
                server_id = server,
                user_id = user,
                entity_id = "media-0-0",
                op_kind = "SetFavorite",
                payload = "true",
                coalesce_key = "$server:$user:media-0-0:SetFavorite",
                created_at_epoch_ms = 2_000L,
                updated_at_epoch_ms = 2_000L,
            )
        }

        val statements = mutableListOf<Pair<String, Int>>()
        val recording = object : SqlDriver by driver {
            override fun execute(
                identifier: Int?,
                sql: String,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<Long> {
                statements += sql to parameters
                return driver.execute(identifier, sql, parameters, binders)
            }

            override fun <R> executeQuery(
                identifier: Int?,
                sql: String,
                mapper: (SqlCursor) -> QueryResult<R>,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<R> {
                statements += sql to parameters
                return driver.executeQuery(identifier, sql, mapper, parameters, binders)
            }
        }
        val recordedCache = YanamixCache(recording)

        // 0: CachedQueryResult.selectByKey
        recordedCache.cachedQueryResultQueries
            .selectByKey("browse:v8:server-0:user-0:lib-0", "server-0", "user-0")
            .executeAsList()
        // 1: CachedQueryResult.selectReactiveSnapshotByKey
        recordedCache.cachedQueryResultQueries
            .selectReactiveSnapshotByKey("browse:v8:server-0:user-0:lib-0", "server-0", "user-0")
            .executeAsList()
        // 2: CachedMediaImage.selectMediaOwnerIdsBySourceKeys
        recordedCache.cachedMediaImageQueries
            .selectMediaOwnerIdsBySourceKeys("server-0", "user-0", listOf("browse:v8:server-0:user-0:lib-0"))
            .executeAsList()
        // 3: CachedMediaImage.deleteBySourceKey
        recordedCache.cachedMediaImageQueries
            .deleteBySourceKey("server-0", "user-0", "Library", "nonexistent-key")
        // 4: CachedMediaImage.deleteBySourceKeys
        recordedCache.cachedMediaImageQueries
            .deleteBySourceKeys("server-0", "user-0", listOf("nonexistent-key"))
        // 5: CachedMediaImage.deleteNonMediaBySourceKeys
        recordedCache.cachedMediaImageQueries
            .deleteNonMediaBySourceKeys("server-0", "user-0", listOf("nonexistent-key"))
        // 6..8: selectEffectiveUserStates executes selectByMediaIds, hasActivePendingOperations,
        // and selectActivePendingUserStateOperationsByMediaIds
        recordedCache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-0", "user-0", listOf("media-0-0", "media-0-1"))
            .executeAsList()
        // 9: PendingOperation.selectActiveUserStateOperationsByMediaIds (used by RealPlaybackUseCase)
        recordedCache.pendingOperationQueries
            .selectActiveUserStateOperationsByMediaIds("server-0", "user-0", listOf("media-0-0", "media-0-1"))
            .executeAsList()

        assertEquals(10, statements.size)
        val plans = statements.map { (sql, paramCount) ->
            driver.queryPlan(sql, List(paramCount) { "fixture" })
        }

        // 0: selectByKey uses COVERING INDEX CachedQueryResult_scope_key_pos_idx without TEMP B-TREE
        assertTrue(
            plans[0].any { it.contains("COVERING INDEX CachedQueryResult_scope_key_pos_idx") },
            "selectByKey must use COVERING INDEX CachedQueryResult_scope_key_pos_idx: ${plans[0]}",
        )
        assertFalse(
            plans[0].any { it.contains("TEMP B-TREE") },
            "selectByKey must not use TEMP B-TREE: ${plans[0]}",
        )

        // 1: selectReactiveSnapshotByKey uses CachedQueryResult_scope_key_pos_idx without unused joins or TEMP B-TREE
        assertTrue(
            plans[1].any { it.contains("COVERING INDEX CachedQueryResult_scope_key_pos_idx") },
            "selectReactiveSnapshotByKey must use COVERING INDEX CachedQueryResult_scope_key_pos_idx: ${plans[1]}",
        )
        assertFalse(
            plans[1].any { it.contains("TEMP B-TREE FOR GROUP BY") || it.contains("TEMP B-TREE") },
            "selectReactiveSnapshotByKey must not use TEMP B-TREE: ${plans[1]}",
        )
        assertFalse(
            plans[1].any { it.contains("CachedMediaImage") || it.contains("CachedMediaUserState") },
            "selectReactiveSnapshotByKey must not join CachedMediaImage or CachedMediaUserState: ${plans[1]}",
        )
        assertFalse(
            plans[1].any { it.contains("SCAN result") || it.contains("SCAN CachedQueryResult") },
            "selectReactiveSnapshotByKey must not SCAN CachedQueryResult: ${plans[1]}",
        )

        // 2..5: CachedMediaImage source_key lookup and retirement queries seek CachedMediaImage_scope_source_idx
        for (idx in 2..5) {
            assertTrue(
                plans[idx].any { it.contains("SEARCH CachedMediaImage") && it.contains("CachedMediaImage_scope_source_idx") },
                "CachedMediaImage query #$idx must seek CachedMediaImage_scope_source_idx: ${plans[idx]}",
            )
            assertFalse(
                plans[idx].any { it.contains("SCAN CachedMediaImage") },
                "CachedMediaImage query #$idx must not SCAN CachedMediaImage: ${plans[idx]}",
            )
        }

        // 6: CachedMediaUserState.selectByMediaIds seeks primary key index with zero TEMP B-TREE / SCAN
        assertTrue(
            plans[6].any {
                it.contains("SEARCH CachedMediaUserState") &&
                    (it.contains("sqlite_autoindex_CachedMediaUserState_1") || it.contains("PRIMARY KEY"))
            },
            "selectByMediaIds must seek sqlite_autoindex_CachedMediaUserState_1: ${plans[6]}",
        )
        assertFalse(
            plans[6].any { it.contains("TEMP B-TREE") || it.contains("SCAN ") },
            "selectByMediaIds must have zero TEMP B-TREE and zero SCAN: ${plans[6]}",
        )

        // 7: hasActivePendingOperations seeks PendingOperation_state_id_idx covering index with zero TEMP B-TREE / SCAN
        assertTrue(
            plans[7].any { it.contains("SEARCH PendingOperation") && it.contains("PendingOperation_state_id_idx") },
            "hasActivePendingOperations must seek PendingOperation_state_id_idx: ${plans[7]}",
        )
        assertFalse(
            plans[7].any { it.contains("TEMP B-TREE") || it.contains("SCAN ") },
            "hasActivePendingOperations must have zero TEMP B-TREE and zero SCAN: ${plans[7]}",
        )

        // 8..9: active user-state PendingOperation queries seek PendingOperation_bucket_idx with zero TEMP B-TREE / SCAN
        for (idx in 8..9) {
            assertTrue(
                plans[idx].any { it.contains("SEARCH PendingOperation") && it.contains("PendingOperation_bucket_idx") },
                "PendingOperation query #$idx must seek PendingOperation_bucket_idx: ${plans[idx]}",
            )
            assertFalse(
                plans[idx].any { it.contains("TEMP B-TREE") || it.contains("SCAN ") },
                "PendingOperation query #$idx must have zero TEMP B-TREE and zero SCAN: ${plans[idx]}",
            )
        }
    }

    @Test
    fun selectEffectiveUserStatesPreservesConfirmedPendingMixedAndEmptySemantics() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also(YanamixCache.Schema::create)
        try {
            val cache = YanamixCache(driver)
            val userStates = cache.cachedMediaUserStateQueries
            val pendingOps = cache.pendingOperationQueries

            // Empty list returns empty without error.
            assertEquals(
                emptyList(),
                userStates.selectEffectiveUserStates("s1", "u1", emptyList()).executeAsList(),
            )

            // 1. Confirmed-only with null is_favorite (verifies nullable-first CASE preservation).
            userStates.insertOrReplace(
                server_id = "s1",
                user_id = "u1",
                media_id = "confirmed-null-fav",
                watched_status = "InProgress",
                playback_position_ms = 12_000L,
                playback_duration_ms = 60_000L,
                last_played_epoch_ms = 5_000L,
                is_favorite = null,
                unplayed_item_count = 3L,
                cached_at_epoch_ms = 1_000L,
            )

            // 2. Pending-only row (no confirmed row): Pending favorite + InFlight progress.
            pendingOps.insert("s1", "u1", "pending-only", "SetFavorite", "true", "c-po-fav", 2_000L, 2_000L)
            pendingOps.insert(
                "s1",
                "u1",
                "pending-only",
                "SetProgress",
                """{"positionMs":30000,"durationMs":90000,"lastPlayedEpochMs":2500}""",
                "c-po-prog",
                2_100L,
                2_100L,
            )
            val pendingOnlyProgId = pendingOps.selectPendingByBucket("s1", "u1", "pending-only").executeAsList().last().id
            pendingOps.markInFlight(2_150L, pendingOnlyProgId)

            // 3. Mixed: confirmed InProgress + older SetProgress + newer SetWatched('Watched') -> clears playback.
            userStates.insertOrReplace(
                server_id = "s1",
                user_id = "u1",
                media_id = "watched-after-progress",
                watched_status = "InProgress",
                playback_position_ms = 10_000L,
                playback_duration_ms = 50_000L,
                last_played_epoch_ms = 4_000L,
                is_favorite = 1L,
                unplayed_item_count = null,
                cached_at_epoch_ms = 1_100L,
            )
            pendingOps.insert(
                "s1",
                "u1",
                "watched-after-progress",
                "SetProgress",
                """{"positionMs":20000,"durationMs":50000,"lastPlayedEpochMs":4500}""",
                "c-wap-prog",
                3_000L,
                3_000L,
            )
            pendingOps.insert(
                "s1",
                "u1",
                "watched-after-progress",
                "SetWatched",
                "Watched",
                "c-wap-watch",
                3_100L,
                3_100L,
            )
            // Also toggle favorite twice (InFlight false, then newer Pending true -> latest id wins).
            pendingOps.insert("s1", "u1", "watched-after-progress", "SetFavorite", "false", "c-wap-fav-1", 3_200L, 3_200L)
            val olderFavId = pendingOps.selectPendingByBucket("s1", "u1", "watched-after-progress").executeAsList().last().id
            pendingOps.markInFlight(3_210L, olderFavId)
            pendingOps.insert("s1", "u1", "watched-after-progress", "SetFavorite", "true", "c-wap-fav-2", 3_300L, 3_300L)

            // 4. Mixed: confirmed Watched + older SetWatched('Unwatched') + newer SetProgress -> progress wins.
            userStates.insertOrReplace(
                server_id = "s1",
                user_id = "u1",
                media_id = "progress-after-watched",
                watched_status = "Watched",
                playback_position_ms = null,
                playback_duration_ms = null,
                last_played_epoch_ms = null,
                is_favorite = 0L,
                unplayed_item_count = 0L,
                cached_at_epoch_ms = 1_200L,
            )
            pendingOps.insert("s1", "u1", "progress-after-watched", "SetWatched", "Unwatched", "c-paw-w", 4_000L, 4_000L)
            pendingOps.insert(
                "s1",
                "u1",
                "progress-after-watched",
                "SetProgress",
                """{"positionMs":45000,"durationMs":120000,"lastPlayedEpochMs":4900}""",
                "c-paw-p",
                4_100L,
                4_100L,
            )

            // 5. Failed-only pending op and other-scope pending op must NOT appear.
            pendingOps.insert("s1", "u1", "failed-only", "SetFavorite", "true", "c-fail", 5_000L, 5_000L)
            val failedId = pendingOps.selectPendingByBucket("s1", "u1", "failed-only").executeAsOne().id
            pendingOps.markInFlight(5_010L, failedId)
            pendingOps.markFailed(5_020L, 5_020L, "Network", "timeout", failedId)
            pendingOps.insert("s2", "u1", "other-scope", "SetFavorite", "true", "c-other", 5_100L, 5_100L)

            val results = userStates.selectEffectiveUserStates(
                "s1",
                "u1",
                listOf(
                    "confirmed-null-fav",
                    "pending-only",
                    "watched-after-progress",
                    "progress-after-watched",
                    "failed-only",
                    "other-scope",
                    "missing-id",
                ),
            ).executeAsList().associateBy { it.media_id }

            assertEquals(
                setOf("confirmed-null-fav", "pending-only", "watched-after-progress", "progress-after-watched"),
                results.keys,
            )

            val confirmed = results.getValue("confirmed-null-fav")
            assertEquals("InProgress", confirmed.watched_status)
            assertEquals(12_000L, confirmed.playback_position_ms)
            assertEquals(60_000L, confirmed.playback_duration_ms)
            assertEquals(5_000L, confirmed.last_played_epoch_ms)
            assertEquals(null, confirmed.is_favorite)
            assertEquals(3L, confirmed.unplayed_item_count)
            assertEquals(1_000L, confirmed.cached_at_epoch_ms)

            val pendingOnly = results.getValue("pending-only")
            assertEquals(null, pendingOnly.watched_status)
            assertEquals(30_000L, pendingOnly.playback_position_ms)
            assertEquals(90_000L, pendingOnly.playback_duration_ms)
            assertEquals(2_500L, pendingOnly.last_played_epoch_ms)
            assertEquals(1L, pendingOnly.is_favorite)
            assertEquals(null, pendingOnly.unplayed_item_count)
            assertEquals(2_100L, pendingOnly.cached_at_epoch_ms)

            val watchedAfterProgress = results.getValue("watched-after-progress")
            assertEquals("Watched", watchedAfterProgress.watched_status)
            assertEquals(null, watchedAfterProgress.playback_position_ms)
            assertEquals(null, watchedAfterProgress.playback_duration_ms)
            assertEquals(null, watchedAfterProgress.last_played_epoch_ms)
            assertEquals(1L, watchedAfterProgress.is_favorite)
            assertEquals(1_100L, watchedAfterProgress.cached_at_epoch_ms)

            val progressAfterWatched = results.getValue("progress-after-watched")
            assertEquals("Unwatched", progressAfterWatched.watched_status)
            assertEquals(45_000L, progressAfterWatched.playback_position_ms)
            assertEquals(120_000L, progressAfterWatched.playback_duration_ms)
            assertEquals(4_900L, progressAfterWatched.last_played_epoch_ms)
            assertEquals(0L, progressAfterWatched.is_favorite)
            assertEquals(0L, progressAfterWatched.unplayed_item_count)
            assertEquals(1_200L, progressAfterWatched.cached_at_epoch_ms)
        } finally {
            driver.close()
        }
    }

    @Test
    fun selectReactiveSnapshotByKeyUsesCoveringIndexWithoutTempBTreeAfterAnalyze() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also(YanamixCache.Schema::create)
        try {
            val cache = YanamixCache(driver)
            val imageKinds = listOf("Primary", "Backdrop", "Thumb", "Logo")
            cache.transaction {
                for (scopeIdx in 0..1) {
                    val server = "server-$scopeIdx"
                    val user = "user-$scopeIdx"
                    for (k in 0..3) {
                        val key = "browse:v8:$server:$user:lib-$k"
                        cache.cacheMetadataQueries.upsert(key, server, user, "browse", 1_000L + k)
                        for (pos in 0..49) {
                            val mediaId = "media-$k-$pos"
                            cache.cachedQueryResultQueries.insertOrReplace(key, mediaId, server, user, pos.toLong())
                            cache.cachedMediaItemQueries.insertOrReplaceProjected(
                                server_id = server,
                                user_id = user,
                                media_id = mediaId,
                                title = "Title $mediaId",
                                type = "Movie",
                                library_id = "lib-$k",
                                overview = null,
                                runtime_ms = 3_600_000L,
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
                                aggregate_version = 1L,
                                projected_commit_id = 1L,
                                cached_at_epoch_ms = 1_000L,
                            )
                            cache.cachedMediaUserStateQueries.insertOrReplace(
                                server_id = server,
                                user_id = user,
                                media_id = mediaId,
                                watched_status = "Unwatched",
                                playback_position_ms = 0L,
                                playback_duration_ms = 3_600_000L,
                                last_played_epoch_ms = null,
                                is_favorite = 0L,
                                unplayed_item_count = null,
                                cached_at_epoch_ms = 1_000L,
                            )
                            for (kind in imageKinds) {
                                cache.cachedMediaImageQueries.insertOrReplace(
                                    server_id = server,
                                    user_id = user,
                                    owner_kind = "Media",
                                    owner_id = mediaId,
                                    source_key = key,
                                    source_kind = "browse",
                                    url = "https://img/$mediaId/$kind",
                                    full_size_url = null,
                                    kind = kind,
                                    cached_at_epoch_ms = 1_000L,
                                )
                            }
                        }
                    }
                }
            }
            driver.execute(null, "ANALYZE", 0)

            var capturedSql: String? = null
            var capturedParams = 0
            val recording = object : SqlDriver by driver {
                override fun <R> executeQuery(
                    identifier: Int?,
                    sql: String,
                    mapper: (SqlCursor) -> QueryResult<R>,
                    parameters: Int,
                    binders: (SqlPreparedStatement.() -> Unit)?,
                ): QueryResult<R> {
                    capturedSql = sql
                    capturedParams = parameters
                    return driver.executeQuery(identifier, sql, mapper, parameters, binders)
                }
            }
            YanamixCache(recording).cachedQueryResultQueries
                .selectReactiveSnapshotByKey("browse:v8:server-0:user-0:lib-0", "server-0", "user-0")
                .executeAsList()

            val plan = driver.queryPlan(requireNotNull(capturedSql), List(capturedParams) { "fixture" })
            assertTrue(
                plan.any { it.contains("COVERING INDEX CachedQueryResult_scope_key_pos_idx") },
                "selectReactiveSnapshotByKey must use COVERING INDEX CachedQueryResult_scope_key_pos_idx after ANALYZE: $plan",
            )
            assertFalse(
                plan.any { it.contains("TEMP B-TREE FOR GROUP BY") || it.contains("TEMP B-TREE") },
                "selectReactiveSnapshotByKey must not use TEMP B-TREE after ANALYZE: $plan",
            )
            assertFalse(
                plan.any { it.contains("CachedMediaImage") || it.contains("CachedMediaUserState") },
                "selectReactiveSnapshotByKey must not join CachedMediaImage or CachedMediaUserState after ANALYZE: $plan",
            )
            assertFalse(
                plan.any { it.contains("SCAN result") || it.contains("SCAN CachedQueryResult") },
                "selectReactiveSnapshotByKey must not SCAN CachedQueryResult after ANALYZE: $plan",
            )
        } finally {
            driver.close()
        }
    }

    @Test
    fun selectEffectiveUserStatesSkipsPendingBatchQueryWhenNoActiveOperationsOrEmptyIds() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also(YanamixCache.Schema::create)
        try {
            val statements = mutableListOf<String>()
            val recording = object : SqlDriver by driver {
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
            val cache = YanamixCache(recording)
            cache.cachedMediaUserStateQueries.insertOrReplace(
                server_id = "s1",
                user_id = "u1",
                media_id = "m1",
                watched_status = "Unwatched",
                playback_position_ms = null,
                playback_duration_ms = null,
                last_played_epoch_ms = null,
                is_favorite = null,
                unplayed_item_count = 5L,
                cached_at_epoch_ms = 1_000L,
            )

            // 1. Empty mediaIds executes zero SQL queries.
            statements.clear()
            assertEquals(emptyList(), cache.cachedMediaUserStateQueries.selectEffectiveUserStates("s1", "u1", emptyList()).executeAsList())
            assertEquals(0, statements.size, "Empty mediaIds must not execute any SQL: $statements")

            // 2. Empty PendingOperation executes selectByMediaIds + O(1) check, skipping batch PendingOperation query.
            statements.clear()
            val confirmedOnly = cache.cachedMediaUserStateQueries
                .selectEffectiveUserStates("s1", "u1", listOf("m1"))
                .executeAsList()
            assertEquals(1, confirmedOnly.size)
            assertEquals(null, confirmedOnly.single().is_favorite)
            assertEquals(5L, confirmedOnly.single().unplayed_item_count)
            assertEquals(2, statements.size, "Empty PendingOperation must skip batch pending query: $statements")
            assertFalse(statements.any { it.contains("entity_id IN") }, "Batch pending query must be skipped: $statements")

            // 3. Failed-only PendingOperation also skips batch PendingOperation query.
            cache.pendingOperationQueries.insert("s1", "u1", "m1", "SetFavorite", "true", "c-fail", 2_000L, 2_000L)
            val failedId = cache.pendingOperationQueries.selectPendingByBucket("s1", "u1", "m1").executeAsOne().id
            cache.pendingOperationQueries.markInFlight(2_010L, failedId)
            cache.pendingOperationQueries.markFailed(2_020L, 2_020L, "Network", "timeout", failedId)

            statements.clear()
            val withFailedOnly = cache.cachedMediaUserStateQueries
                .selectEffectiveUserStates("s1", "u1", listOf("m1"))
                .executeAsList()
            assertEquals(null, withFailedOnly.single().is_favorite)
            assertEquals(2, statements.size, "Failed-only PendingOperation must skip batch pending query: $statements")
            assertFalse(statements.any { it.contains("entity_id IN") }, "Batch pending query must be skipped for Failed rows: $statements")
        } finally {
            driver.close()
        }
    }

    @Test
    fun selectEffectiveUserStatesExecutesConfirmedAndPendingReadsInSingleTransaction() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also(YanamixCache.Schema::create)
        try {
            var transactionStarts = 0
            val queryTransactions = mutableListOf<Transacter.Transaction?>()
            val recording = object : SqlDriver by driver {
                override fun newTransaction(): QueryResult<Transacter.Transaction> {
                    transactionStarts += 1
                    return driver.newTransaction()
                }

                override fun <R> executeQuery(
                    identifier: Int?,
                    sql: String,
                    mapper: (SqlCursor) -> QueryResult<R>,
                    parameters: Int,
                    binders: (SqlPreparedStatement.() -> Unit)?,
                ): QueryResult<R> {
                    queryTransactions += driver.currentTransaction()
                    return driver.executeQuery(identifier, sql, mapper, parameters, binders)
                }
            }
            val cache = YanamixCache(recording)
            cache.cachedMediaUserStateQueries.insertOrReplace(
                server_id = "s1",
                user_id = "u1",
                media_id = "m1",
                watched_status = "InProgress",
                playback_position_ms = 5_000L,
                playback_duration_ms = 60_000L,
                last_played_epoch_ms = 1_000L,
                is_favorite = 0L,
                unplayed_item_count = 2L,
                cached_at_epoch_ms = 1_000L,
            )
            cache.pendingOperationQueries.insert("s1", "u1", "m1", "SetFavorite", "true", "c-tx", 2_000L, 2_000L)

            transactionStarts = 0
            queryTransactions.clear()

            val result = cache.cachedMediaUserStateQueries
                .selectEffectiveUserStates("s1", "u1", listOf("m1"))
                .executeAsOne()

            assertEquals(1L, result.is_favorite)
            assertEquals(1, transactionStarts, "Effective user-state read must open exactly one transaction")
            assertEquals(3, queryTransactions.size, "Expected selectByMediaIds + active check + batch pending query")
            val tx = queryTransactions.first()
            assertTrue(tx != null, "Queries must execute inside an active transaction")
            assertTrue(queryTransactions.all { it === tx }, "All queries must share the same transaction")
        } finally {
            driver.close()
        }
    }

    @Test
    fun selectEffectiveUserStatesReEmitsOnBothConfirmedAndPendingTableMutations() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also(YanamixCache.Schema::create)
        try {
            val cache = YanamixCache(driver)
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val emissions = mutableListOf<List<CachedMediaUserState>>()
            val job = backgroundScope.launch(dispatcher) {
                cache.cachedMediaUserStateQueries
                    .selectEffectiveUserStates("s1", "u1", listOf("m1"))
                    .asFlow()
                    .mapToList(dispatcher)
                    .collect { emissions += it }
            }
            testScheduler.runCurrent()
            assertEquals(1, emissions.size)
            assertEquals(emptyList(), emissions.last())

            // 1. Mutation on CachedMediaUserState triggers re-emission.
            cache.cachedMediaUserStateQueries.insertOrReplace(
                server_id = "s1",
                user_id = "u1",
                media_id = "m1",
                watched_status = "Unwatched",
                playback_position_ms = null,
                playback_duration_ms = null,
                last_played_epoch_ms = null,
                is_favorite = 0L,
                unplayed_item_count = 4L,
                cached_at_epoch_ms = 1_000L,
            )
            testScheduler.runCurrent()
            assertEquals(2, emissions.size)
            assertEquals(0L, emissions.last().single().is_favorite)

            // 2. Mutation on PendingOperation triggers re-emission with overlay applied.
            cache.pendingOperationQueries.insert("s1", "u1", "m1", "SetFavorite", "true", "c-rx-fav", 2_000L, 2_000L)
            testScheduler.runCurrent()
            assertEquals(3, emissions.size)
            assertEquals(1L, emissions.last().single().is_favorite)
            assertEquals(4L, emissions.last().single().unplayed_item_count)

            // 3. Completing PendingOperation triggers re-emission reverting to confirmed state.
            val opId = cache.pendingOperationQueries.selectPendingByBucket("s1", "u1", "m1").executeAsOne().id
            cache.pendingOperationQueries.markSucceeded(opId)
            testScheduler.runCurrent()
            assertEquals(4, emissions.size)
            assertEquals(0L, emissions.last().single().is_favorite)

            job.cancel()
        } finally {
            driver.close()
        }
    }

    @Test
    fun selectEffectiveUserStatesWithEmptyMediaIdsNotifiesOnBothUserStateSources() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also(YanamixCache.Schema::create)
        try {
            val activeListeners = mutableSetOf<app.cash.sqldelight.Query.Listener>()
            var selectCount = 0
            val tracking = object : SqlDriver by driver {
                override fun addListener(vararg queryKeys: String, listener: app.cash.sqldelight.Query.Listener) {
                    assertTrue(activeListeners.add(listener), "Expected a single listener registration per query")
                    driver.addListener(*queryKeys, listener = listener)
                }

                override fun removeListener(vararg queryKeys: String, listener: app.cash.sqldelight.Query.Listener) {
                    driver.removeListener(*queryKeys, listener = listener)
                    assertTrue(activeListeners.remove(listener), "Expected balanced listener removal")
                }

                override fun <R> executeQuery(
                    identifier: Int?,
                    sql: String,
                    mapper: (SqlCursor) -> QueryResult<R>,
                    parameters: Int,
                    binders: (SqlPreparedStatement.() -> Unit)?,
                ): QueryResult<R> {
                    if (sql.trimStart().startsWith("SELECT", ignoreCase = true) || sql.trimStart().startsWith("WITH", ignoreCase = true)) {
                        selectCount += 1
                    }
                    return driver.executeQuery(identifier, sql, mapper, parameters, binders)
                }
            }
            val cache = YanamixCache(tracking)
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            var notifications = 0
            val job = backgroundScope.launch(dispatcher) {
                cache.cachedMediaUserStateQueries
                    .selectEffectiveUserStates("s1", "u1", emptyList())
                    .asFlow()
                    .collect { notifications += 1 }
            }
            testScheduler.runCurrent()
            assertEquals(1, notifications)
            assertEquals(1, activeListeners.size)
            assertEquals(0, selectCount, "Empty-mediaIds trigger flow must not execute SQL")

            // 1. Mutation on CachedMediaUserState triggers notification.
            cache.cachedMediaUserStateQueries.insertOrReplace(
                server_id = "s1",
                user_id = "u1",
                media_id = "m1",
                watched_status = "Unwatched",
                playback_position_ms = null,
                playback_duration_ms = null,
                last_played_epoch_ms = null,
                is_favorite = 0L,
                unplayed_item_count = null,
                cached_at_epoch_ms = 1_000L,
            )
            testScheduler.runCurrent()
            assertEquals(2, notifications)
            assertEquals(0, selectCount)

            // 2. Mutation on PendingOperation triggers notification.
            cache.pendingOperationQueries.insert("s1", "u1", "m1", "SetFavorite", "true", "c-empty-rx", 2_000L, 2_000L)
            testScheduler.runCurrent()
            assertEquals(3, notifications)
            assertEquals(0, selectCount)

            job.cancel()
            job.join()
            assertEquals(0, activeListeners.size, "Cancelling empty-mediaIds trigger flow must remove its listener")
        } finally {
            driver.close()
        }
    }

    @Test
    fun selectEffectiveUserStatesRespectsReportStopAndSetProgressPrecedence() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also(YanamixCache.Schema::create)
        try {
            val cache = YanamixCache(driver)
            cache.pendingOperationQueries.insert(
                "s1",
                "u1",
                "m-stop",
                "SetProgress",
                """{"positionMs":15000,"durationMs":60000,"lastPlayedEpochMs":1500}""",
                "c-stop-1",
                1_500L,
                1_500L,
            )
            cache.pendingOperationQueries.insert(
                "s1",
                "u1",
                "m-stop",
                "ReportStop",
                """{"positionMs":42000,"durationMs":60000,"lastPlayedEpochMs":2500}""",
                "c-stop-2",
                2_500L,
                2_500L,
            )
            val row = cache.cachedMediaUserStateQueries
                .selectEffectiveUserStates("s1", "u1", listOf("m-stop"))
                .executeAsOne()
            assertEquals(42_000L, row.playback_position_ms)
            assertEquals(60_000L, row.playback_duration_ms)
            assertEquals(2_500L, row.last_played_epoch_ms)
            assertEquals(2_500L, row.cached_at_epoch_ms)
            assertEquals(null, row.is_favorite)
        } finally {
            driver.close()
        }
    }

    @Test
    fun selectEffectiveUserStatesFiltersConfirmedRowsByMinConfirmedCachedAtEpochMs() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also(YanamixCache.Schema::create)
        try {
            val cache = YanamixCache(driver)
            cache.cachedMediaUserStateQueries.insertOrReplace(
                server_id = "s1",
                user_id = "u1",
                media_id = "m-old",
                watched_status = "Watched",
                playback_position_ms = null,
                playback_duration_ms = null,
                last_played_epoch_ms = null,
                is_favorite = 1L,
                unplayed_item_count = null,
                cached_at_epoch_ms = 1_999L,
            )
            cache.cachedMediaUserStateQueries.insertOrReplace(
                server_id = "s1",
                user_id = "u1",
                media_id = "m-exact",
                watched_status = "Watched",
                playback_position_ms = null,
                playback_duration_ms = null,
                last_played_epoch_ms = null,
                is_favorite = 1L,
                unplayed_item_count = null,
                cached_at_epoch_ms = 2_000L,
            )
            cache.cachedMediaUserStateQueries.insertOrReplace(
                server_id = "s1",
                user_id = "u1",
                media_id = "m-new",
                watched_status = "Unwatched",
                playback_position_ms = null,
                playback_duration_ms = null,
                last_played_epoch_ms = null,
                is_favorite = 0L,
                unplayed_item_count = null,
                cached_at_epoch_ms = 2_001L,
            )
            cache.pendingOperationQueries.insert(
                "s1",
                "u1",
                "m-old",
                "SetFavorite",
                "false",
                "c-old-fav",
                1_500L,
                1_500L,
            )
            cache.pendingOperationQueries.insert(
                "s1",
                "u1",
                "m-pending-only",
                "SetWatched",
                "Watched",
                "c-pending-only",
                1_500L,
                1_500L,
            )

            val rows = cache.cachedMediaUserStateQueries
                .selectEffectiveUserStates(
                    serverId = "s1",
                    userId = "u1",
                    mediaIds = listOf("m-old", "m-exact", "m-new", "m-pending-only"),
                    minConfirmedCachedAtEpochMs = 2_000L,
                )
                .executeAsList()
                .associateBy { it.media_id }

            assertEquals(setOf("m-old", "m-new", "m-pending-only"), rows.keys)
            assertEquals(null, rows["m-exact"])
            // m-old confirmed row (1_999L <= 2_000L) is filtered out; only its pending favorite remains.
            assertEquals(0L, rows.getValue("m-old").is_favorite)
            assertEquals(null, rows.getValue("m-old").watched_status)
            // m-new confirmed row (2_001L > 2_000L) is retained.
            assertEquals(0L, rows.getValue("m-new").is_favorite)
            assertEquals("Unwatched", rows.getValue("m-new").watched_status)
            // m-pending-only is retained regardless of created_at_epoch_ms.
            assertEquals("Watched", rows.getValue("m-pending-only").watched_status)
        } finally {
            driver.close()
        }
    }

    @Test
    fun decodeEffectivePlaybackOverlayOrNullHandlesMalformedEmptyMissingAndUnknownPayloads() {
        assertNull(decodeEffectivePlaybackOverlayOrNull(PendingOperationKind.SetProgress.name, null))
        assertNull(decodeEffectivePlaybackOverlayOrNull(PendingOperationKind.ReportStop.name, null))
        assertNull(decodeEffectivePlaybackOverlayOrNull(PendingOperationKind.SetProgress.name, ""))
        assertNull(decodeEffectivePlaybackOverlayOrNull(PendingOperationKind.ReportStop.name, ""))
        assertNull(decodeEffectivePlaybackOverlayOrNull(PendingOperationKind.SetProgress.name, """{"positionMs":12"""))
        assertNull(decodeEffectivePlaybackOverlayOrNull(PendingOperationKind.ReportStop.name, """{"positionMs":12"""))
        assertNull(decodeEffectivePlaybackOverlayOrNull(PendingOperationKind.SetProgress.name, "{}"))
        assertNull(decodeEffectivePlaybackOverlayOrNull(PendingOperationKind.ReportStop.name, "{}"))
        assertNull(
            decodeEffectivePlaybackOverlayOrNull(
                PendingOperationKind.SetFavorite.name,
                """{"positionMs":12000}""",
            ),
        )
        assertNull(decodeEffectivePlaybackOverlayOrNull(null, """{"positionMs":12000}"""))

        assertEquals(
            EffectivePlaybackOverlay(positionMs = 12_000L, durationMs = 60_000L, lastPlayedEpochMs = 5_000L),
            decodeEffectivePlaybackOverlayOrNull(
                PendingOperationKind.SetProgress.name,
                """{"positionMs":12000,"durationMs":60000,"lastPlayedEpochMs":5000}""",
            ),
        )
        assertEquals(
            EffectivePlaybackOverlay(positionMs = 42_000L, durationMs = 60_000L, lastPlayedEpochMs = 9_000L),
            decodeEffectivePlaybackOverlayOrNull(
                PendingOperationKind.ReportStop.name,
                """{"positionMs":42000,"durationMs":60000,"lastPlayedEpochMs":9000}""",
            ),
        )

        val allNullJson = """{"positionMs":null,"durationMs":null,"lastPlayedEpochMs":null}"""
        assertFailsWith<IllegalArgumentException> {
            decodeEffectivePlaybackOverlayOrNull(PendingOperationKind.SetProgress.name, allNullJson)
        }
        assertFailsWith<IllegalArgumentException> {
            decodeEffectivePlaybackOverlayOrNull(PendingOperationKind.ReportStop.name, allNullJson)
        }
        assertNull(decodeResumePlaybackOverlayOrNull(PendingOperationKind.SetProgress.name, allNullJson))
        assertNull(decodeResumePlaybackOverlayOrNull(PendingOperationKind.ReportStop.name, allNullJson))
        assertNull(decodeResumePlaybackOverlayOrNull(PendingOperationKind.SetProgress.name, """{"positionMs":12"""))
        assertNull(decodeResumePlaybackOverlayOrNull(PendingOperationKind.ReportStop.name, "{}"))
        assertEquals(
            EffectivePlaybackOverlay(positionMs = 12_000L, durationMs = 60_000L, lastPlayedEpochMs = 5_000L),
            decodeResumePlaybackOverlayOrNull(
                PendingOperationKind.SetProgress.name,
                """{"positionMs":12000,"durationMs":60000,"lastPlayedEpochMs":5000}""",
            ),
        )
    }

    @Test
    fun selectEffectiveUserStatesIsolatesMalformedPendingPlaybackPayloadsAlongsideHealthyRows() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also(YanamixCache.Schema::create)
        try {
            val cache = YanamixCache(driver)
            val userStates = cache.cachedMediaUserStateQueries
            val pendingOps = cache.pendingOperationQueries

            // 1. Confirmed row + truncated SetProgress JSON -> preserves confirmed playback fields.
            userStates.insertOrReplace(
                server_id = "s1",
                user_id = "u1",
                media_id = "confirmed-truncated-progress",
                watched_status = "InProgress",
                playback_position_ms = 12_000L,
                playback_duration_ms = 60_000L,
                last_played_epoch_ms = 5_000L,
                is_favorite = 1L,
                unplayed_item_count = null,
                cached_at_epoch_ms = 1_000L,
            )
            pendingOps.insert(
                "s1",
                "u1",
                "confirmed-truncated-progress",
                "SetProgress",
                """{"positionMs":99""",
                "c-mal-1",
                2_000L,
                2_000L,
            )

            // 2. Confirmed row + empty ReportStop payload -> preserves confirmed playback fields.
            userStates.insertOrReplace(
                server_id = "s1",
                user_id = "u1",
                media_id = "confirmed-empty-stop",
                watched_status = "InProgress",
                playback_position_ms = 15_000L,
                playback_duration_ms = 70_000L,
                last_played_epoch_ms = 6_000L,
                is_favorite = 0L,
                unplayed_item_count = null,
                cached_at_epoch_ms = 1_100L,
            )
            pendingOps.insert(
                "s1",
                "u1",
                "confirmed-empty-stop",
                "ReportStop",
                "{}",
                "c-mal-2",
                2_100L,
                2_100L,
            )

            // 3. Confirmed row + blank ReportStop payload -> preserves confirmed playback fields.
            userStates.insertOrReplace(
                server_id = "s1",
                user_id = "u1",
                media_id = "confirmed-blank-stop",
                watched_status = "InProgress",
                playback_position_ms = 18_000L,
                playback_duration_ms = 80_000L,
                last_played_epoch_ms = 7_000L,
                is_favorite = null,
                unplayed_item_count = null,
                cached_at_epoch_ms = 1_200L,
            )
            pendingOps.insert(
                "s1",
                "u1",
                "confirmed-blank-stop",
                "ReportStop",
                "",
                "c-mal-3",
                2_200L,
                2_200L,
            )

            // 4. Pending-only row (no confirmed row) + malformed SetProgress + valid SetWatched/SetFavorite.
            pendingOps.insert("s1", "u1", "pending-only-malformed", "SetWatched", "Unwatched", "c-mal-4-w", 2_300L, 2_300L)
            pendingOps.insert("s1", "u1", "pending-only-malformed", "SetFavorite", "true", "c-mal-4-f", 2_310L, 2_310L)
            pendingOps.insert("s1", "u1", "pending-only-malformed", "SetProgress", """{"positionMs":""", "c-mal-4-p", 2_320L, 2_320L)

            // 5. Healthy SetProgress and ReportStop rows in the same batch continue to work.
            userStates.insertOrReplace(
                server_id = "s1",
                user_id = "u1",
                media_id = "healthy-progress",
                watched_status = "InProgress",
                playback_position_ms = 10_000L,
                playback_duration_ms = 90_000L,
                last_played_epoch_ms = 1_500L,
                is_favorite = 0L,
                unplayed_item_count = null,
                cached_at_epoch_ms = 1_300L,
            )
            pendingOps.insert(
                "s1",
                "u1",
                "healthy-progress",
                "SetProgress",
                """{"positionMs":35000,"durationMs":90000,"lastPlayedEpochMs":3000}""",
                "c-ok-1",
                3_000L,
                3_000L,
            )
            pendingOps.insert(
                "s1",
                "u1",
                "healthy-stop",
                "ReportStop",
                """{"positionMs":48000,"durationMs":100000,"lastPlayedEpochMs":3500}""",
                "c-ok-2",
                3_500L,
                3_500L,
            )

            val mediaIds = listOf(
                "confirmed-truncated-progress",
                "confirmed-empty-stop",
                "confirmed-blank-stop",
                "pending-only-malformed",
                "healthy-progress",
                "healthy-stop",
            )

            val effective = userStates
                .selectEffectiveUserStates("s1", "u1", mediaIds)
                .executeAsList()
                .associateBy { it.media_id }

            assertEquals(mediaIds.toSet(), effective.keys)

            val truncated = effective.getValue("confirmed-truncated-progress")
            assertEquals(12_000L, truncated.playback_position_ms)
            assertEquals(60_000L, truncated.playback_duration_ms)
            assertEquals(5_000L, truncated.last_played_epoch_ms)
            assertEquals(1L, truncated.is_favorite)

            val emptyStop = effective.getValue("confirmed-empty-stop")
            assertEquals(15_000L, emptyStop.playback_position_ms)
            assertEquals(70_000L, emptyStop.playback_duration_ms)
            assertEquals(6_000L, emptyStop.last_played_epoch_ms)

            val blankStop = effective.getValue("confirmed-blank-stop")
            assertEquals(18_000L, blankStop.playback_position_ms)
            assertEquals(80_000L, blankStop.playback_duration_ms)
            assertEquals(7_000L, blankStop.last_played_epoch_ms)

            val pendingOnly = effective.getValue("pending-only-malformed")
            assertEquals("Unwatched", pendingOnly.watched_status)
            assertEquals(1L, pendingOnly.is_favorite)
            assertNull(pendingOnly.playback_position_ms)
            assertNull(pendingOnly.playback_duration_ms)
            assertNull(pendingOnly.last_played_epoch_ms)

            val healthyProgress = effective.getValue("healthy-progress")
            assertEquals(35_000L, healthyProgress.playback_position_ms)
            assertEquals(90_000L, healthyProgress.playback_duration_ms)
            assertEquals(3_000L, healthyProgress.last_played_epoch_ms)

            val healthyStop = effective.getValue("healthy-stop")
            assertEquals(48_000L, healthyStop.playback_position_ms)
            assertEquals(100_000L, healthyStop.playback_duration_ms)
            assertEquals(3_500L, healthyStop.last_played_epoch_ms)

            // Filtered selectEffectiveUserStates (unpersisted fallback path) also isolates malformed rows without failing the batch.
            val filteredEffective = userStates
                .selectEffectiveUserStates("s1", "u1", mediaIds, minConfirmedCachedAtEpochMs = 2_000L)
                .executeAsList()
                .associateBy { it.media_id }
            assertEquals(mediaIds.toSet(), filteredEffective.keys)
            assertNull(filteredEffective.getValue("confirmed-truncated-progress").playback_position_ms)
            assertNull(filteredEffective.getValue("confirmed-empty-stop").playback_position_ms)
            assertNull(filteredEffective.getValue("confirmed-blank-stop").playback_position_ms)
            assertEquals("Unwatched", filteredEffective.getValue("pending-only-malformed").watched_status)
            assertEquals(1L, filteredEffective.getValue("pending-only-malformed").is_favorite)
            assertNull(filteredEffective.getValue("pending-only-malformed").playback_position_ms)
            assertEquals(35_000L, filteredEffective.getValue("healthy-progress").playback_position_ms)
            assertEquals(48_000L, filteredEffective.getValue("healthy-stop").playback_position_ms)
        } finally {
            driver.close()
        }
    }

    private fun assertSearches(plan: List<String>, table: String) {
        assertFalse(plan.any { it.contains("SCAN $table") }, "$table query plan contains SCAN: $plan")
        assertTrue(plan.any { it.contains("SEARCH $table") }, "$table query plan contains no SEARCH: $plan")
    }

    private fun SqlDriver.singleLong(sql: String): Long = executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            cursor.next().value
            QueryResult.Value(cursor.getLong(0) ?: error("Expected Long from: $sql"))
        },
        parameters = 0,
        binders = null,
    ).value

    private fun SqlDriver.queryPlan(sql: String, parameters: List<String>): List<String> = executeQuery(
        identifier = null,
        sql = "EXPLAIN QUERY PLAN $sql",
        mapper = { cursor ->
            val details = mutableListOf<String>()
            while (cursor.next().value) details += cursor.getString(3).orEmpty()
            QueryResult.Value(details)
        },
        parameters = parameters.size,
        binders = {
            parameters.forEachIndexed { index, value -> bindString(index, value) }
        },
    ).value
}
