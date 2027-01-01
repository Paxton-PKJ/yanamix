package me.paxton.yanamix.data.media

import app.cash.sqldelight.Query
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.SerializedWriteSqliteDriver
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.createDesktopCacheDriver
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel

/**
 * CT.5c：共享保护根三表清理组件与事务通知契约。
 *
 * 全部用例都经生产工厂 [createDesktopCacheDriver] 建**真实临时文件库**，不自己拼驱动装配；
 * 故障注入只用测试侧委托驱动，组件本身没有故障钩子。本文件不接入生产。
 */
class SharedScopeMediaGcTest {
    private companion object {
        const val SOURCE_KEY = "ct5c"
        const val QUERY_CACHE_KEY = "ct5c-query"

        /** 与组件内 DELETE_ITEMS 逐字一致：故障注入按整条 SQL 文本判定，不用 contains。 */
        const val DELETE_ITEMS =
            "DELETE FROM CachedMediaItem WHERE server_id = ? AND user_id = ? AND media_id NOT IN " +
                "(SELECT media_id FROM temp.YanamixScopeGcRoots)"

        /** 与组件内 DROP_ROOTS 逐字一致。 */
        const val DROP_ROOTS = "DROP TABLE temp.YanamixScopeGcRoots"

        const val TEMP_COUNT = "SELECT count(*) FROM sqlite_temp_master WHERE name='YanamixScopeGcRoots'"

        val MAIN_SCOPE = CacheScope(ServerId("S"), UserId("U"))
        val OTHER_SCOPES = listOf(
            CacheScope(ServerId("S2"), UserId("U")),
            CacheScope(ServerId("S"), UserId("U2")),
        )

        /** 主 scope 的 9 个材料 ID。 */
        val MAIN_MEDIA_IDS = listOf(
            "query", "member0", "member1", "detail", "pending", "inflight", "failed", "garbage", "multi",
        )

        /** 其他两个 scope 各一个同名材料，用于证明作用域过滤。 */
        val OTHER_MEDIA_IDS = listOf("garbage")

        /** 方法参数固定为它：query/member0/member1/pending/inflight/detail/multi 七项应有根。 */
        val DETAIL_ROOTS = listOf("detail", "detail", "multi")

        /** 带详情根时应保留的 7 个 ID（字典序）。 */
        val PROTECTED_WITH_DETAILS = listOf("detail", "inflight", "member0", "member1", "multi", "pending", "query")

        /** 空详情根时应保留的 6 个 ID（字典序）。 */
        val PROTECTED_WITHOUT_DETAILS = listOf("inflight", "member0", "member1", "multi", "pending", "query")

        val MEDIA_TABLES = listOf(
            "CachedMediaItemContribution",
            "CachedMediaItem",
            "CachedMediaUserState",
        )

        /** 组件调用前后完整内容不得变化的表：四张哨兵表 + 全局 commit 表。 */
        val UNTOUCHED_TABLES = listOf(
            "CachedMediaImage",
            "CachedMediaDetail",
            "CachedLibrary",
            "CachedGenre",
            "CachedMediaContributionCommit",
        )

        const val TEN_ROWS = 11L
        const val NINE_ROWS = 9L
    }

    private inner class Fixture : AutoCloseable {
        val directory: Path = createTempDirectory("ct5c-")
        val logger = RecordingLogger()
        var driver: SqlDriver = createDesktopCacheDriver(directory.toString(), logger)
            private set
        var cache: YanamixCache = YanamixCache(driver)
            private set
        var gc: SharedScopeMediaGc = SharedScopeMediaGc(driver)
            private set

        init {
            assertIs<SerializedWriteSqliteDriver>(driver)
            cache.transaction { driver.seed() }
            println("CT5C_TEST_DATABASE=${directory.toAbsolutePath()}")
        }

        /**
         * 关闭当前驱动并在**同一目录**重新打开（仍是生产工厂）。
         * 之后的比较读的是已落盘的库，不再是原来那条连接上的状态。
         */
        fun reopen() {
            driver.close()
            driver = createDesktopCacheDriver(directory.toString(), logger)
            assertIs<SerializedWriteSqliteDriver>(driver)
            cache = YanamixCache(driver)
            gc = SharedScopeMediaGc(driver)
        }

        override fun close() = driver.close()
    }

    /** 测试侧 SQL 记录器 / 故障注入器：只委托，不改语义；不给生产组件加钩子。 */
    private class RecordingDriver(
        private val delegate: SqlDriver,
        var failBefore: Pair<String, Throwable>? = null,
    ) : SqlDriver by delegate {
        val statements = CopyOnWriteArrayList<String>()

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            statements += sql
            val failure = failBefore
            if (failure != null && sql == failure.first) throw failure.second
            return delegate.execute(identifier, sql, parameters, binders)
        }
    }

    private class RecordingLogger : AppLogger {
        val entries = CopyOnWriteArrayList<String>()

        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            entries += "$level $tag $message"
        }
    }

    private class CountingListener<Row>(private val read: (() -> Row)? = null) : Query.Listener {
        var calls = 0
        val seen = mutableListOf<Row>()

        override fun queryResultsChanged() {
            calls += 1
            read?.let { seen += it() }
        }
    }

    private class ColumnInfo(val name: String, val pk: Int)

    // ---------- 夹具 ----------

    private fun SqlDriver.seed() {
        exec("INSERT INTO CachedMediaContributionCommit(commit_id) VALUES (?)", 1) { bindLong(0, 1L) }
        (listOf(MAIN_SCOPE) + OTHER_SCOPES).forEach { scope ->
            val ids = if (scope == MAIN_SCOPE) MAIN_MEDIA_IDS else OTHER_MEDIA_IDS
            ids.forEach { mediaId ->
                insertContribution(scope, mediaId)
                insertItem(scope, mediaId)
                insertUserState(scope, mediaId)
            }
        }
        insertQueryResult(QUERY_CACHE_KEY, "query", position = 0)
        insertQueryResult(QUERY_CACHE_KEY, "multi", position = 1)
        insertMembership("member0", localIntent = 0)
        insertMembership("member1", localIntent = 1)
        insertMembership("multi", localIntent = 0)
        insertPendingOperation("pending", state = "Pending")
        insertPendingOperation("inflight", state = "InFlight")
        insertPendingOperation("failed", state = "Failed")
        insertPendingOperation("multi", state = "Pending")
        insertSentinels()
    }

    private fun SqlDriver.insertContribution(scope: CacheScope, mediaId: String) = exec(
        "INSERT INTO CachedMediaItemContribution " +
            "(server_id, user_id, media_id, source_key, source_kind, commit_id, title, type, cached_at_epoch_ms) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
        9,
    ) {
        bindString(0, scope.serverId.value)
        bindString(1, scope.userId.value)
        bindString(2, mediaId)
        bindString(3, SOURCE_KEY)
        bindString(4, "Browse")
        bindLong(5, 1L)
        bindString(6, "title-$mediaId")
        bindString(7, "Movie")
        bindLong(8, 1L)
    }

    private fun SqlDriver.insertItem(scope: CacheScope, mediaId: String) = exec(
        "INSERT INTO CachedMediaItem " +
            "(server_id, user_id, media_id, title, type, aggregate_version, projected_commit_id, cached_at_epoch_ms) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
        8,
    ) {
        bindString(0, scope.serverId.value)
        bindString(1, scope.userId.value)
        bindString(2, mediaId)
        bindString(3, "title-$mediaId")
        bindString(4, "Movie")
        bindLong(5, 1L)
        bindLong(6, 1L)
        bindLong(7, 1L)
    }

    private fun SqlDriver.insertUserState(scope: CacheScope, mediaId: String) = exec(
        "INSERT INTO CachedMediaUserState " +
            "(server_id, user_id, media_id, watched_status, is_favorite, cached_at_epoch_ms) " +
            "VALUES (?, ?, ?, ?, ?, ?)",
        6,
    ) {
        bindString(0, scope.serverId.value)
        bindString(1, scope.userId.value)
        bindString(2, mediaId)
        bindString(3, "Unwatched")
        bindLong(4, 0L)
        bindLong(5, 1L)
    }

    private fun SqlDriver.insertQueryResult(cacheKey: String, mediaId: String, position: Long) = exec(
        "INSERT INTO CachedQueryResult(cache_key, media_id, server_id, user_id, position) VALUES (?, ?, ?, ?, ?)",
        5,
    ) {
        bindString(0, cacheKey)
        bindString(1, mediaId)
        bindString(2, MAIN_SCOPE.serverId.value)
        bindString(3, MAIN_SCOPE.userId.value)
        bindLong(4, position)
    }

    private fun SqlDriver.insertMembership(mediaId: String, localIntent: Long) = exec(
        "INSERT INTO CachedMediaLibraryMembership(server_id, user_id, media_id, local_intent) VALUES (?, ?, ?, ?)",
        4,
    ) {
        bindString(0, MAIN_SCOPE.serverId.value)
        bindString(1, MAIN_SCOPE.userId.value)
        bindString(2, mediaId)
        bindLong(3, localIntent)
    }

    private fun SqlDriver.insertPendingOperation(mediaId: String, state: String) = exec(
        "INSERT INTO PendingOperation " +
            "(server_id, user_id, entity_id, op_kind, payload, coalesce_key, state, " +
            "created_at_epoch_ms, updated_at_epoch_ms, attempt_count) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        10,
    ) {
        bindString(0, MAIN_SCOPE.serverId.value)
        bindString(1, MAIN_SCOPE.userId.value)
        bindString(2, mediaId)
        bindString(3, "SetFavorite")
        bindString(4, "true")
        bindString(5, "ct5c-$mediaId")
        bindString(6, state)
        bindLong(7, 1L)
        bindLong(8, 1L)
        bindLong(9, 0L)
    }

    /**
     * 哨兵行（计划 §Task3 固定 SQL，逐字保留）。只作为数据库文本，不发网络请求。
     * 图片哨兵指向本次会被删除的 garbage，故它仍在能证明本组件没有擅自执行图片 GC。
     */
    private fun SqlDriver.insertSentinels() {
        exec(
            "INSERT INTO CachedMediaImage " +
                "(server_id,user_id,owner_kind,owner_id,source_key,source_kind,url,full_size_url,kind,cached_at_epoch_ms) " +
                "VALUES ('S','U','Media','garbage','ct5c','Browse','https://example.invalid/image',NULL,'Primary',1)",
        )
        exec(
            "INSERT INTO CachedMediaDetail " +
                "(server_id,user_id,media_id,payload,payload_version,cached_at_epoch_ms) " +
                "VALUES ('S','U','sentinel-detail','{\"t\":\"sentinel\",\"ty\":\"Movie\"}',3,1)",
        )
        exec(
            "INSERT INTO CachedLibrary " +
                "(cache_key,server_id,user_id,library_id,name,supported_types,cached_at_epoch_ms) " +
                "VALUES ('ct5c-libraries','S','U','library','Library','Movie',1)",
        )
        exec(
            "INSERT INTO CachedGenre " +
                "(cache_key,server_id,user_id,library_id,genre_id,name,cached_at_epoch_ms) " +
                "VALUES ('ct5c-genres','S','U','library','genre','Genre',1)",
        )
    }

    // ---------- 读取与比较 ----------

    private fun SqlDriver.exec(sql: String) {
        execute(identifier = null, sql = sql, parameters = 0, binders = null).value
    }

    private fun SqlDriver.exec(sql: String, parameters: Int, bind: SqlPreparedStatement.() -> Unit) {
        execute(identifier = null, sql = sql, parameters = parameters, binders = bind).value
    }

    private fun SqlDriver.strings(sql: String, vararg values: String): List<String> = executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            val rows = mutableListOf<String>()
            while (cursor.next().value) rows += requireNotNull(cursor.getString(0))
            QueryResult.Value(rows)
        },
        parameters = values.size,
        binders = { values.forEachIndexed { index, value -> bindString(index, value) } },
    ).value

    private fun SqlDriver.number(sql: String, vararg values: String): Long = executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            check(cursor.next().value) { "Expected a scalar row: $sql" }
            QueryResult.Value(requireNotNull(cursor.getLong(0)))
        },
        parameters = values.size,
        binders = { values.forEachIndexed { index, value -> bindString(index, value) } },
    ).value

    private fun quoteIdentifier(name: String): String = "\"" + name.replace("\"", "\"\"") + "\""

    private fun SqlDriver.tableInfo(table: String): List<ColumnInfo> = executeQuery(
        identifier = null,
        sql = "PRAGMA table_info(${quoteIdentifier(table)})",
        mapper = { cursor: SqlCursor ->
            val columns = mutableListOf<ColumnInfo>()
            while (cursor.next().value) {
                columns += ColumnInfo(
                    name = requireNotNull(cursor.getString(1)),
                    pk = requireNotNull(cursor.getLong(5)).toInt(),
                )
            }
            QueryResult.Value(columns)
        },
        parameters = 0,
        binders = null,
    ).value

    /**
     * 全表完整内容：按主键排序（无主键的表按全列排序），每行每列取 `quote(col)`，
     * 保留为嵌套 List 逐行逐列比较——SQLite `quote()` 区分 NULL / 文本 / 数值 / blob，
     * 不用裸分隔符拼字符串，也不只比行数。
     */
    private fun SqlDriver.tableDump(table: String): List<List<String?>> {
        val columns = tableInfo(table)
        check(columns.isNotEmpty()) { "Table $table has no columns" }
        val projection = columns.joinToString(", ") { "quote(${quoteIdentifier(it.name)})" }
        val primaryKey = columns.filter { it.pk > 0 }.sortedBy { it.pk }
        val orderBy = (primaryKey.ifEmpty { columns }).joinToString(", ") { quoteIdentifier(it.name) }
        return executeQuery(
            identifier = null,
            sql = "SELECT $projection FROM ${quoteIdentifier(table)} ORDER BY $orderBy",
            mapper = { cursor: SqlCursor ->
                val rows = mutableListOf<List<String?>>()
                while (cursor.next().value) rows += columns.indices.map { cursor.getString(it) }
                QueryResult.Value(rows)
            },
            parameters = 0,
            binders = null,
        ).value
    }

    private fun SqlDriver.businessTables(): List<String> = strings(
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name",
    )

    private fun SqlDriver.dumpAllBusinessTables(): Map<String, List<List<String?>>> =
        (businessTables() + "sqlite_sequence").associateWith { tableDump(it) }

    private fun Fixture.tableDumpOf(tables: List<String>): Map<String, List<List<String?>>> =
        tables.associateWith { driver.tableDump(it) }

    private fun Fixture.counts(): List<Long> = listOf(
        cache.cachedMediaItemContributionQueries.countAll().executeAsOne(),
        cache.cachedMediaItemQueries.countAll().executeAsOne(),
        cache.cachedMediaUserStateQueries.countAll().executeAsOne(),
    )

    private fun Fixture.idsOf(table: String, scope: CacheScope = MAIN_SCOPE): List<String> = driver.strings(
        "SELECT media_id FROM $table WHERE server_id = ? AND user_id = ? ORDER BY media_id",
        scope.serverId.value,
        scope.userId.value,
    )

    private fun Fixture.tempRootsVisible(): Long = driver.number(TEMP_COUNT)

    /** 三表主键集合在三个 scope 上逐表断言：主 scope 精确等于 [expected]，其他 scope 只剩 garbage。 */
    private fun Fixture.assertScopeProtection(expected: List<String>) {
        MEDIA_TABLES.forEach { table ->
            assertEquals(expected, idsOf(table), "$table 主 scope 保留集合不符")
            OTHER_SCOPES.forEach { scope ->
                assertEquals(listOf("garbage"), idsOf(table, scope), "$table ${scope.serverId.value}/${scope.userId.value} 不应被清理")
            }
        }
    }

    // ---------- 10 例 ----------

    @Test
    fun sharedRootsMatchLegacyThreeTableGcAndPreserveOtherTables() {
        Fixture().use { legacy ->
            Fixture().use { component ->
                val legacyBefore = legacy.driver.dumpAllBusinessTables()
                val componentBefore = component.driver.dumpAllBusinessTables()
                assertEquals(legacyBefore, componentBefore, "两份同构夹具在操作前必须完全一致")

                legacy.cache.transaction {
                    legacy.cache.cachedMediaItemContributionQueries
                        .deleteUnreferencedByScopeWithProtectedMediaIdsAndPendingOperations(
                            MAIN_SCOPE.serverId.value,
                            MAIN_SCOPE.userId.value,
                            DETAIL_ROOTS,
                        )
                    legacy.cache.cachedMediaItemQueries
                        .deleteUnreferencedByScopeWithProtectedMediaIdsAndPendingOperations(
                            MAIN_SCOPE.serverId.value,
                            MAIN_SCOPE.userId.value,
                            DETAIL_ROOTS,
                        )
                    legacy.cache.cachedMediaUserStateQueries
                        .deleteUnreferencedByScopeWithProtectedMediaIdsAndPendingOperations(
                            MAIN_SCOPE.serverId.value,
                            MAIN_SCOPE.userId.value,
                            DETAIL_ROOTS,
                        )
                }
                component.cache.transaction {
                    component.gc.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS)
                }

                // 提交后重开：比较的是已落盘的库，不是原连接上的状态。
                legacy.reopen()
                component.reopen()

                assertEquals(legacy.driver.dumpAllBusinessTables(), component.driver.dumpAllBusinessTables())
                component.assertScopeProtection(PROTECTED_WITH_DETAILS)

                val untouchedBefore = componentBefore.filterKeys { it in UNTOUCHED_TABLES }
                assertEquals(UNTOUCHED_TABLES.sorted(), untouchedBefore.keys.sorted())
                val untouchedAfter = component.tableDumpOf(UNTOUCHED_TABLES)
                UNTOUCHED_TABLES.forEach { table ->
                    assertEquals(1, untouchedBefore.getValue(table).size, "$table 哨兵行缺失，比较将失去意义")
                }
                assertEquals(untouchedBefore, untouchedAfter)
            }
        }
    }

    @Test
    fun emptyAndRepeatedDetailRootsKeepExactProtectionSemantics() {
        Fixture().use { repeated ->
            Fixture().use { empty ->
                repeated.cache.transaction {
                    repeated.gc.deleteUnreferencedMediaRows(MAIN_SCOPE, listOf("detail", "detail", "multi"))
                }
                repeated.assertScopeProtection(PROTECTED_WITH_DETAILS)
                val protected = repeated.idsOf("CachedMediaItem")
                assertTrue(protected.containsAll(listOf("member0", "member1")), "成员行（含 local_intent=0/1）必须有根")
                assertTrue(protected.containsAll(listOf("pending", "inflight")), "Pending/InFlight 必须有根")
                assertFalse(protected.contains("failed"), "Failed 状态不提供保护")

                empty.cache.transaction {
                    empty.gc.deleteUnreferencedMediaRows(MAIN_SCOPE, emptyList())
                }
                empty.assertScopeProtection(PROTECTED_WITHOUT_DETAILS)
                assertFalse(empty.idsOf("CachedMediaItem").contains("detail"), "空详情参数不得保护 detail")
            }
        }
    }

    @Test
    fun requiresTransactionBeforeAnySql() {
        Fixture().use { f ->
            val recorder = RecordingDriver(f.driver)
            val isolated = SharedScopeMediaGc(recorder)

            assertFailsWith<IllegalStateException> {
                isolated.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS)
            }
            assertTrue(recorder.statements.isEmpty(), "事务前置检查必须先于任何 SQL")
            assertEquals(listOf(TEN_ROWS, TEN_ROWS, TEN_ROWS), f.counts())
        }
    }

    @Test
    fun generatedQueriesInvalidateOnlyAfterOuterCommit() {
        Fixture().use { f ->
            val contributions = f.cache.cachedMediaItemContributionQueries.countAll()
            val items = f.cache.cachedMediaItemQueries.countAll()
            val userStates = f.cache.cachedMediaUserStateQueries.countAll()
            val contributionListener = CountingListener(contributions::executeAsOne)
            val itemListener = CountingListener(items::executeAsOne)
            val userStateListener = CountingListener(userStates::executeAsOne)
            contributions.addListener(contributionListener)
            items.addListener(itemListener)
            userStates.addListener(userStateListener)
            try {
                f.cache.transaction {
                    f.gc.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS)
                    assertEquals(0, contributionListener.calls, "提交前不得通知")
                    assertEquals(0, itemListener.calls, "提交前不得通知")
                    assertEquals(0, userStateListener.calls, "提交前不得通知")
                }
                assertEquals(1, contributionListener.calls)
                assertEquals(1, itemListener.calls)
                assertEquals(1, userStateListener.calls)
                assertEquals(listOf(NINE_ROWS), contributionListener.seen, "回调应读到已提交的删除结果")
                assertEquals(listOf(NINE_ROWS), itemListener.seen, "回调应读到已提交的删除结果")
                assertEquals(listOf(NINE_ROWS), userStateListener.seen, "回调应读到已提交的删除结果")
            } finally {
                contributions.removeListener(contributionListener)
                items.removeListener(itemListener)
                userStates.removeListener(userStateListener)
            }
        }
    }

    @Test
    fun nestedAndRepeatedCallsCoalesceAtTheOutermostCommit() {
        Fixture().use { f ->
            val contributions = f.cache.cachedMediaItemContributionQueries.countAll()
            val items = f.cache.cachedMediaItemQueries.countAll()
            val userStates = f.cache.cachedMediaUserStateQueries.countAll()
            val contributionListener = CountingListener(contributions::executeAsOne)
            val itemListener = CountingListener(items::executeAsOne)
            val userStateListener = CountingListener(userStates::executeAsOne)
            contributions.addListener(contributionListener)
            items.addListener(itemListener)
            userStates.addListener(userStateListener)
            try {
                f.cache.transaction {
                    f.cache.transaction {
                        f.gc.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS)
                        assertEquals(0, itemListener.calls, "内层事务不得通知")
                    }
                    assertEquals(0, itemListener.calls, "内层事务结束后外层未提交，不得通知")
                    assertEquals(0L, f.tempRootsVisible(), "每次调用结束 TEMP 根表应已 DROP")

                    f.cache.transaction {
                        f.gc.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS)
                        assertEquals(0, itemListener.calls, "第二次内层事务不得通知")
                    }
                    assertEquals(0, itemListener.calls)
                    assertEquals(0L, f.tempRootsVisible(), "每次调用结束 TEMP 根表应已 DROP")
                }
                assertEquals(1, contributionListener.calls, "同一外层提交只通知一次")
                assertEquals(1, itemListener.calls, "同一外层提交只通知一次")
                assertEquals(1, userStateListener.calls, "同一外层提交只通知一次")
            } finally {
                contributions.removeListener(contributionListener)
                items.removeListener(itemListener)
                userStates.removeListener(userStateListener)
            }
        }
    }

    @Test
    fun joinedGeneratedQueryIsNotifiedOnceForThreeChangedTables() {
        Fixture().use { f ->
            val snapshotQuery = f.cache.cachedQueryResultQueries
                .selectReactiveSnapshotByKey(QUERY_CACHE_KEY, MAIN_SCOPE.serverId.value, MAIN_SCOPE.userId.value)
            val snapshotListener = CountingListener<Unit>()
            val multiTableListener = CountingListener<Unit>()
            snapshotQuery.addListener(snapshotListener)
            // selectReactiveSnapshotByKey 不再 JOIN CachedMediaUserState（仅依赖 CachedMediaItem）；
            // 同时注册覆盖 GC 三张表的监听，确保同一提交内三张真实表变更只回调一次。
            f.driver.addListener(*MEDIA_TABLES.toTypedArray(), listener = multiTableListener)
            try {
                f.cache.transaction {
                    f.gc.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS)
                    assertEquals(0, snapshotListener.calls, "提交前不得通知")
                    assertEquals(0, multiTableListener.calls, "提交前不得通知")
                }
                assertEquals(1, snapshotListener.calls, "快照查询经 CachedMediaItem 只回调一次")
                assertEquals(1, multiTableListener.calls, "同一提交内三张真实表变更只回调一次")
            } finally {
                snapshotQuery.removeListener(snapshotListener)
                f.driver.removeListener(*MEDIA_TABLES.toTypedArray(), listener = multiTableListener)
            }
        }
    }

    @Test
    fun rollbackDiscardsChangesAndNotifications() {
        Fixture().use { f ->
            val marker = IllegalStateException("ct5c-rollback-marker")
            val contributions = f.cache.cachedMediaItemContributionQueries.countAll()
            val items = f.cache.cachedMediaItemQueries.countAll()
            val userStates = f.cache.cachedMediaUserStateQueries.countAll()
            val contributionListener = CountingListener(contributions::executeAsOne)
            val itemListener = CountingListener(items::executeAsOne)
            val userStateListener = CountingListener(userStates::executeAsOne)
            contributions.addListener(contributionListener)
            items.addListener(itemListener)
            userStates.addListener(userStateListener)
            try {
                val caught = assertFailsWith<IllegalStateException> {
                    f.cache.transaction {
                        f.gc.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS)
                        assertEquals(listOf(NINE_ROWS, NINE_ROWS, NINE_ROWS), f.counts(), "组件在事务内确实删除了")
                        throw marker
                    }
                }
                assertSame(marker, caught)
                assertEquals(listOf(TEN_ROWS, TEN_ROWS, TEN_ROWS), f.counts())
                assertEquals(0L, f.tempRootsVisible(), "回滚后 TEMP 根表不可见")
                assertEquals(0, contributionListener.calls)
                assertEquals(0, itemListener.calls)
                assertEquals(0, userStateListener.calls)
            } finally {
                contributions.removeListener(contributionListener)
                items.removeListener(itemListener)
                userStates.removeListener(userStateListener)
            }
        }
    }

    @Test
    fun secondDeleteFailurePreservesOriginalErrorAndRollsBack() {
        Fixture().use { f ->
            val marker = IllegalStateException("ct5c-second-delete-marker")
            val recorder = RecordingDriver(f.driver)
            val isolated = SharedScopeMediaGc(recorder)
            val contributions = f.cache.cachedMediaItemContributionQueries.countAll()
            val items = f.cache.cachedMediaItemQueries.countAll()
            val userStates = f.cache.cachedMediaUserStateQueries.countAll()
            val contributionListener = CountingListener(contributions::executeAsOne)
            val itemListener = CountingListener(items::executeAsOne)
            val userStateListener = CountingListener(userStates::executeAsOne)
            contributions.addListener(contributionListener)
            items.addListener(itemListener)
            userStates.addListener(userStateListener)
            try {
                recorder.failBefore = DELETE_ITEMS to marker
                val caught = assertFailsWith<IllegalStateException> {
                    f.cache.transaction { isolated.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS) }
                }
                assertSame(marker, caught)
                assertEquals(listOf(TEN_ROWS, TEN_ROWS, TEN_ROWS), f.counts(), "第一条 DELETE 应随事务回滚")
                assertEquals(0L, f.tempRootsVisible(), "回滚后 TEMP 根表不可见")
                assertEquals(0, contributionListener.calls)
                assertEquals(0, itemListener.calls)
                assertEquals(0, userStateListener.calls)
                assertTrue(recorder.statements.none { it == DROP_ROOTS }, "第二条 DELETE 失败时不得尝试 DROP")

                recorder.failBefore = null
                f.cache.transaction { isolated.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS) }
                assertEquals(listOf(NINE_ROWS, NINE_ROWS, NINE_ROWS), f.counts(), "故障关闭后同一驱动应可正常清理")
                f.assertScopeProtection(PROTECTED_WITH_DETAILS)
            } finally {
                contributions.removeListener(contributionListener)
                items.removeListener(itemListener)
                userStates.removeListener(userStateListener)
            }
        }
    }

    @Test
    fun dropFailurePreventsCommitAndNotification() {
        Fixture().use { f ->
            val marker = IllegalStateException("ct5c-drop-marker")
            val recorder = RecordingDriver(f.driver)
            val isolated = SharedScopeMediaGc(recorder)
            val contributions = f.cache.cachedMediaItemContributionQueries.countAll()
            val items = f.cache.cachedMediaItemQueries.countAll()
            val userStates = f.cache.cachedMediaUserStateQueries.countAll()
            val contributionListener = CountingListener(contributions::executeAsOne)
            val itemListener = CountingListener(items::executeAsOne)
            val userStateListener = CountingListener(userStates::executeAsOne)
            contributions.addListener(contributionListener)
            items.addListener(itemListener)
            userStates.addListener(userStateListener)
            try {
                recorder.failBefore = DROP_ROOTS to marker
                val caught = assertFailsWith<IllegalStateException> {
                    f.cache.transaction { isolated.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS) }
                }
                assertSame(marker, caught)
                assertEquals(listOf(TEN_ROWS, TEN_ROWS, TEN_ROWS), f.counts())
                assertEquals(0L, f.tempRootsVisible(), "DROP 失败后 TEMP 根表随事务回滚")
                assertEquals(0, contributionListener.calls)
                assertEquals(0, itemListener.calls)
                assertEquals(0, userStateListener.calls)

                recorder.failBefore = null
                f.cache.transaction { isolated.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS) }
                assertEquals(listOf(NINE_ROWS, NINE_ROWS, NINE_ROWS), f.counts(), "故障关闭后同一驱动应可正常清理")
                f.assertScopeProtection(PROTECTED_WITH_DETAILS)
            } finally {
                contributions.removeListener(contributionListener)
                items.removeListener(itemListener)
                userStates.removeListener(userStateListener)
            }
        }
    }

    @Test
    fun zeroDeletionEmitsNoQueryNotifications() {
        Fixture().use { f ->
            val firstResult = f.cache.transactionWithResult {
                f.gc.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS)
            }
            assertEquals(ScopeMediaGcResult(2L, 2L, 2L), firstResult)
            assertEquals(listOf(NINE_ROWS, NINE_ROWS, NINE_ROWS), f.counts())
            f.assertScopeProtection(PROTECTED_WITH_DETAILS)

            val contributions = f.cache.cachedMediaItemContributionQueries.countAll()
            val items = f.cache.cachedMediaItemQueries.countAll()
            val userStates = f.cache.cachedMediaUserStateQueries.countAll()
            val contributionListener = CountingListener(contributions::executeAsOne)
            val itemListener = CountingListener(items::executeAsOne)
            val userStateListener = CountingListener(userStates::executeAsOne)
            contributions.addListener(contributionListener)
            items.addListener(itemListener)
            userStates.addListener(userStateListener)
            try {
                val secondResult = f.cache.transactionWithResult {
                    val result = f.gc.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS)
                    assertEquals(0, itemListener.calls, "提交前不得通知")
                    result
                }
                assertEquals(ScopeMediaGcResult.Empty, secondResult)
                assertEquals(listOf(NINE_ROWS, NINE_ROWS, NINE_ROWS), f.counts(), "第二次清理应删除 0 行")
                assertEquals(0, contributionListener.calls, "零删除不得通知 CachedMediaItemContribution")
                assertEquals(0, itemListener.calls, "零删除不得通知 CachedMediaItem")
                assertEquals(0, userStateListener.calls, "零删除不得通知 CachedMediaUserState")
            } finally {
                contributions.removeListener(contributionListener)
                items.removeListener(itemListener)
                userStates.removeListener(userStateListener)
            }
        }
    }

    @Test
    fun notifyQueriesEmitsOnlyForTablesWithDeletedRows() {
        Fixture().use { f ->
            f.cache.transaction {
                f.gc.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS)
                // Seed an orphan that exists ONLY in CachedMediaUserState (not in Contribution or MediaItem).
                f.driver.insertUserState(MAIN_SCOPE, "user-state-only-orphan")
            }

            val contributions = f.cache.cachedMediaItemContributionQueries.countAll()
            val items = f.cache.cachedMediaItemQueries.countAll()
            val userStates = f.cache.cachedMediaUserStateQueries.countAll()
            val contributionListener = CountingListener(contributions::executeAsOne)
            val itemListener = CountingListener(items::executeAsOne)
            val userStateListener = CountingListener(userStates::executeAsOne)
            contributions.addListener(contributionListener)
            items.addListener(itemListener)
            userStates.addListener(userStateListener)
            try {
                val result = f.cache.transactionWithResult {
                    f.gc.deleteUnreferencedMediaRowsForCandidates(
                        scope = MAIN_SCOPE,
                        candidateMediaIds = listOf("user-state-only-orphan"),
                    )
                }
                assertEquals(ScopeMediaGcResult(0L, 0L, 1L), result)
                assertEquals(0, contributionListener.calls, "未删除任何行的表不得通知")
                assertEquals(0, itemListener.calls, "未删除任何行的表不得通知")
                assertEquals(1, userStateListener.calls, "仅删除了行的表必须发出通知")
            } finally {
                contributions.removeListener(contributionListener)
                items.removeListener(itemListener)
                userStates.removeListener(userStateListener)
            }
        }
    }

    @Test
    fun candidateScopedGcChecksAllFiveRootsWithoutTempTableAndDeletesOnlyUnreferencedCandidates() {
        Fixture().use { f ->
            val recorder = RecordingDriver(f.driver)
            val isolated = SharedScopeMediaGc(recorder)
            f.cache.transaction {
                f.cache.cachedMediaDetailRefQueries.insertOrReplace(
                    server_id = MAIN_SCOPE.serverId.value,
                    user_id = MAIN_SCOPE.userId.value,
                    detail_media_id = "series-1",
                    ref_media_id = "detail",
                    ref_kind = "Episode",
                    payload_version = me.paxton.yanamix.data.cache.CachedMediaDetailPayload.VERSION,
                )
                f.cache.cachedPersonDetailRefQueries.insertOrReplace(
                    server_id = MAIN_SCOPE.serverId.value,
                    user_id = MAIN_SCOPE.userId.value,
                    person_id = "person-1",
                    ref_media_id = "person-movie",
                    ref_kind = "Movie",
                    payload_version = me.paxton.yanamix.data.cache.CachedPersonDetailPayload.VERSION,
                )
                f.driver.insertContribution(MAIN_SCOPE, "person-movie")
                f.driver.insertItem(MAIN_SCOPE, "person-movie")
                f.driver.insertUserState(MAIN_SCOPE, "person-movie")
            }

            recorder.statements.clear()
            // Pass all MAIN_MEDIA_IDS + person-movie EXCEPT "failed" as candidates:
            // "garbage" is unreferenced & in candidates -> deleted;
            // "failed" is unreferenced but NOT in candidates -> untouched;
            // query/member0/member1/pending/inflight/detail/multi/person-movie are protected by the 5 root tables -> kept.
            val candidates = MAIN_MEDIA_IDS.filterNot { it == "failed" } + "person-movie"
            val result = f.cache.transactionWithResult {
                isolated.deleteUnreferencedMediaRowsForCandidates(MAIN_SCOPE, candidates)
            }

            assertEquals(ScopeMediaGcResult(1L, 1L, 1L), result)
            assertTrue(
                recorder.statements.none { it.contains("YanamixScopeGcRoots") },
                "候选集 GC 不得创建 TEMP 表: ${recorder.statements}",
            )
            assertEquals(
                (PROTECTED_WITH_DETAILS + listOf("failed", "person-movie")).sorted(),
                f.idsOf("CachedMediaItem"),
            )
            assertEquals(
                (PROTECTED_WITH_DETAILS + listOf("failed", "person-movie")).sorted(),
                f.idsOf("CachedMediaItemContribution"),
            )
            assertEquals(
                (PROTECTED_WITH_DETAILS + listOf("failed", "person-movie")).sorted(),
                f.idsOf("CachedMediaUserState"),
            )
            OTHER_SCOPES.forEach { scope ->
                assertEquals(listOf("garbage"), f.idsOf("CachedMediaItem", scope))
            }
        }
    }

    @Test
    fun candidateScopedGcWithEmptyCandidatesExecutesZeroSql() {
        Fixture().use { f ->
            val recorder = RecordingDriver(f.driver)
            val isolated = SharedScopeMediaGc(recorder)
            val result = f.cache.transactionWithResult {
                isolated.deleteUnreferencedMediaRowsForCandidates(MAIN_SCOPE, emptyList())
            }
            assertEquals(ScopeMediaGcResult.Empty, result)
            assertTrue(recorder.statements.isEmpty(), "空候选集不得执行任何 SQL: ${recorder.statements}")
            assertEquals(listOf(TEN_ROWS, TEN_ROWS, TEN_ROWS), f.counts())
        }
    }

    @Test
    fun candidateScopedGcBatchesLargeCandidateSetsWithinMediaSummaryBatchSize() {
        Fixture().use { f ->
            val totalCandidates = 1_250
            val orphanIds = (0 until totalCandidates).map { "batch-orphan-$it" }
            f.cache.transaction {
                orphanIds.forEach { mediaId ->
                    f.driver.insertContribution(MAIN_SCOPE, mediaId)
                    f.driver.insertItem(MAIN_SCOPE, mediaId)
                    f.driver.insertUserState(MAIN_SCOPE, mediaId)
                }
            }
            val result = f.cache.transactionWithResult {
                f.gc.deleteUnreferencedMediaRowsForCandidates(MAIN_SCOPE, orphanIds + "query")
            }
            assertEquals(
                ScopeMediaGcResult(totalCandidates.toLong(), totalCandidates.toLong(), totalCandidates.toLong()),
                result,
            )
            assertTrue("query" in f.idsOf("CachedMediaItem"))
            assertTrue(f.idsOf("CachedMediaItem").none { it.startsWith("batch-orphan-") })
        }
    }

    /**
     * CT.5d：非空 timing 下三个删除子阶段各记录**一个步长**；image/commits 子项属于仓储层职责，
     * 组件不得越权记录。本用例只验证组件自身的子项，完整父子关系由仓储侧测试校验。
     */
    @Test
    fun nonNullTimingRecordsAllThreeDeletePhases() {
        Fixture().use { f ->
            var tick = 0L
            val step = 1_000_000L
            val timing = CacheCommitTiming.begin(
                nanoTime = { (++tick) * step },
                path = CommitWritePath.Items,
                kindName = "ct5d",
                intentName = "ct5d",
            )
            f.cache.transaction { f.gc.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS, timing) }
            val extras = timing.snapshot(CommitAttemptOutcome.Completed, null).toExtras()

            assertEquals(step.toString(), extras["cache.timing.gc_contribution_ns"])
            assertEquals(step.toString(), extras["cache.timing.gc_media_item_ns"])
            assertEquals(step.toString(), extras["cache.timing.gc_user_state_ns"])
            assertFalse(extras.containsKey("cache.timing.gc_image_ns"))
            assertFalse(extras.containsKey("cache.timing.gc_commits_ns"))
            assertFalse(extras.containsKey("cache.timing.measurement_invalid"), extras.toString())
            f.assertScopeProtection(PROTECTED_WITH_DETAILS)
        }
    }

    /**
     * CT.5d：删除失败必须穿过外层事务 —— contribution/media_item 各记录一个步长（media_item 标
     * interrupted），user_state 从未进入；三表随事务回滚到 11 行。不得为让记录好看而吞掉错误。
     */
    @Test
    fun failedDeleteKeepsTimingInterruptionAndRollsBack() {
        Fixture().use { f ->
            var tick = 0L
            val step = 1_000_000L
            val timing = CacheCommitTiming.begin(
                nanoTime = { (++tick) * step },
                path = CommitWritePath.Items,
                kindName = "ct5d",
                intentName = "ct5d",
            )
            val marker = IllegalStateException("ct5d-delete-marker")
            val recorder = RecordingDriver(f.driver)
            val isolated = SharedScopeMediaGc(recorder)
            recorder.failBefore = DELETE_ITEMS to marker

            val caught = assertFailsWith<IllegalStateException> {
                f.cache.transaction { isolated.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS, timing) }
            }
            assertSame(marker, caught)
            assertEquals(listOf(TEN_ROWS, TEN_ROWS, TEN_ROWS), f.counts(), "整次清理应随外层事务回滚")

            val extras = timing.snapshot(CommitAttemptOutcome.Failed, caught::class.simpleName).toExtras()
            assertEquals(step.toString(), extras["cache.timing.gc_contribution_ns"])
            assertEquals(step.toString(), extras["cache.timing.gc_media_item_ns"])
            assertEquals("gc_media_item_ns", extras["cache.timing.interrupted"])
            assertFalse(extras.containsKey("cache.timing.gc_user_state_ns"))
            assertFalse(extras.containsKey("cache.timing.gc_image_ns"))
            assertFalse(extras.containsKey("cache.timing.gc_commits_ns"))
        }
    }

    @Test
    fun personDetailFilmographyRootsProtectUserStatesAndReclaimAfterRemoval() {
        Fixture().use { f ->
            val filmographyIds = listOf("person-movie", "person-series")
            f.cache.transaction {
                f.cache.cachedPersonDetailQueries.insertOrReplace(
                    server_id = MAIN_SCOPE.serverId.value,
                    user_id = MAIN_SCOPE.userId.value,
                    person_id = "person-1",
                    payload = "{}",
                    payload_version = 2L,
                    cached_at_epoch_ms = 1L,
                )
                filmographyIds.forEach { mediaId ->
                    f.driver.insertUserState(MAIN_SCOPE, mediaId)
                }
            }

            f.cache.transaction {
                f.gc.deleteUnreferencedMediaRows(
                    MAIN_SCOPE,
                    DETAIL_ROOTS + filmographyIds + listOf("person-movie"),
                )
            }

            assertEquals(
                (PROTECTED_WITH_DETAILS + filmographyIds).sorted(),
                f.idsOf("CachedMediaUserState"),
                "人物参演作品的 user state 必须受 detailProtectedMediaIds 保护",
            )
            assertEquals(
                1L,
                f.cache.cachedPersonDetailQueries.countAll().executeAsOne(),
                "SharedScopeMediaGc 不得删除 CachedPersonDetail 行",
            )

            f.cache.transaction {
                f.cache.cachedPersonDetailQueries.deleteById(
                    MAIN_SCOPE.serverId.value,
                    MAIN_SCOPE.userId.value,
                    "person-1",
                )
                f.gc.deleteUnreferencedMediaRows(MAIN_SCOPE, DETAIL_ROOTS)
            }

            assertEquals(
                PROTECTED_WITH_DETAILS,
                f.idsOf("CachedMediaUserState"),
                "人物详情移除后，不再被引用的参演作品 user state 应被回收",
            )
        }
    }

    @Test
    fun persistedDetailRefTableProtectsMatchingScopeAndVersionInConstantSql() {
        Fixture().use { f ->
            val recorder = RecordingDriver(f.driver)
            val isolated = SharedScopeMediaGc(recorder)
            f.cache.transaction {
                f.cache.cachedMediaDetailRefQueries.insertOrReplace(
                    server_id = MAIN_SCOPE.serverId.value,
                    user_id = MAIN_SCOPE.userId.value,
                    detail_media_id = "series-1",
                    ref_media_id = "detail",
                    ref_kind = "Episode",
                    payload_version = me.paxton.yanamix.data.cache.CachedMediaDetailPayload.VERSION,
                )
                // 版本不匹配的行不得提供保护。
                f.cache.cachedMediaDetailRefQueries.insertOrReplace(
                    server_id = MAIN_SCOPE.serverId.value,
                    user_id = MAIN_SCOPE.userId.value,
                    detail_media_id = "series-old",
                    ref_media_id = "garbage",
                    ref_kind = "Episode",
                    payload_version = me.paxton.yanamix.data.cache.CachedMediaDetailPayload.VERSION - 1L,
                )
                // 其它 scope 的行不得保护主 scope。
                f.cache.cachedMediaDetailRefQueries.insertOrReplace(
                    server_id = OTHER_SCOPES.first().serverId.value,
                    user_id = OTHER_SCOPES.first().userId.value,
                    detail_media_id = "series-other",
                    ref_media_id = "failed",
                    ref_kind = "Episode",
                    payload_version = me.paxton.yanamix.data.cache.CachedMediaDetailPayload.VERSION,
                )
            }

            recorder.statements.clear()
            f.cache.transaction {
                isolated.deleteUnreferencedMediaRows(MAIN_SCOPE)
            }

            assertEquals(6, recorder.statements.size, "无额外内存详情根时 GC 必须固定 6 条 SQL: ${recorder.statements}")
            f.assertScopeProtection(PROTECTED_WITH_DETAILS)
        }
    }

    @Test
    fun persistedPersonDetailRefTableProtectsMovieAndSeriesOnlyInConstantSql() {
        Fixture().use { f ->
            val recorder = RecordingDriver(f.driver)
            val isolated = SharedScopeMediaGc(recorder)
            val currentVersion = me.paxton.yanamix.data.cache.CachedPersonDetailPayload.VERSION
            f.cache.transaction {
                f.cache.cachedPersonDetailRefQueries.insertOrReplace(
                    server_id = MAIN_SCOPE.serverId.value,
                    user_id = MAIN_SCOPE.userId.value,
                    person_id = "detail",
                    ref_media_id = "detail",
                    ref_kind = "Movie",
                    payload_version = currentVersion,
                )
                // 哨兵行（Indexed / Corrupt）即便 ref_media_id 碰巧等于某个 media_id 也不得成为保护根。
                f.cache.cachedPersonDetailRefQueries.insertOrReplace(
                    server_id = MAIN_SCOPE.serverId.value,
                    user_id = MAIN_SCOPE.userId.value,
                    person_id = "garbage",
                    ref_media_id = "garbage",
                    ref_kind = "Indexed",
                    payload_version = currentVersion,
                )
                f.cache.cachedPersonDetailRefQueries.insertOrReplace(
                    server_id = MAIN_SCOPE.serverId.value,
                    user_id = MAIN_SCOPE.userId.value,
                    person_id = "failed",
                    ref_media_id = "failed",
                    ref_kind = "Corrupt",
                    payload_version = currentVersion,
                )
                // 版本不匹配的行不得提供保护。
                f.cache.cachedPersonDetailRefQueries.insertOrReplace(
                    server_id = MAIN_SCOPE.serverId.value,
                    user_id = MAIN_SCOPE.userId.value,
                    person_id = "person-old",
                    ref_media_id = "garbage",
                    ref_kind = "Series",
                    payload_version = currentVersion - 1L,
                )
                // 其它 scope 的行不得保护主 scope。
                f.cache.cachedPersonDetailRefQueries.insertOrReplace(
                    server_id = OTHER_SCOPES.first().serverId.value,
                    user_id = OTHER_SCOPES.first().userId.value,
                    person_id = "person-other",
                    ref_media_id = "failed",
                    ref_kind = "Movie",
                    payload_version = currentVersion,
                )
            }

            recorder.statements.clear()
            f.cache.transaction {
                isolated.deleteUnreferencedMediaRows(MAIN_SCOPE)
            }

            assertEquals(6, recorder.statements.size, "仅凭持久化引用表 GC 必须固定 6 条 SQL: ${recorder.statements}")
            f.assertScopeProtection(PROTECTED_WITH_DETAILS)
        }
    }
}
