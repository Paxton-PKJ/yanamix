package me.paxton.yanamix.data.cache

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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

    private fun assertSearches(plan: List<String>, table: String) {
        assertFalse(plan.any { it.contains("SCAN $table") }, "$table query plan contains SCAN: $plan")
        assertTrue(plan.any { it.contains("SEARCH $table") }, "$table query plan contains no SEARCH: $plan")
    }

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
