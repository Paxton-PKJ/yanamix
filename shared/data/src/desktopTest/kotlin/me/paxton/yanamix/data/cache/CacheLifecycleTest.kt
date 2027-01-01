package me.paxton.yanamix.data.cache

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.media.CacheIdentity
import me.paxton.yanamix.data.media.CacheInFlightCoordinator
import me.paxton.yanamix.data.media.CacheRefreshIntent
import me.paxton.yanamix.data.media.SessionCoordinationKey
import me.paxton.yanamix.data.media.SessionFingerprint
import me.paxton.yanamix.data.media.WriteEpochCoordinationKey
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

class CacheLifecycleTest {
    @Test
    fun invalidateServerRemovesOnlyTargetServerAcrossEverySqlCacheTable() = runTest {
        val driver = newDriver()
        val cache = YanamixCache(driver)
        seedEveryTable(cache, "server-1", "user-1")
        seedEveryTable(cache, "server-1", "user-2")
        seedEveryTable(cache, "server-2", "user-1")

        SqlCacheLifecycle(cache).invalidateServer(ServerId("server-1"))

        cacheTables.forEach { table ->
            assertEquals(0L, driver.rowCount(table, "server-1"), "$table retained deleted-server cache")
            assertTrue(driver.rowCount(table, "server-2") > 0L, "$table removed unrelated server cache")
        }
        assertEquals(1L, driver.rowCount("CachedMediaContributionCommit"), "仍被 server-2 contribution 引用的 commit 必须保留")
    }

    @Test
    fun invalidateUserRemovesOnlyTargetUserWithinTheServer() = runTest {
        val driver = newDriver()
        val cache = YanamixCache(driver)
        seedEveryTable(cache, "server-1", "user-1")
        seedEveryTable(cache, "server-1", "user-2")
        seedEveryTable(cache, "server-2", "user-1")

        SqlCacheLifecycle(cache).invalidateUser(ServerId("server-1"), UserId("user-1"))

        cacheTables.forEach { table ->
            assertEquals(0L, driver.rowCount(table, "server-1", "user-1"), "$table retained target user cache")
            assertTrue(driver.rowCount(table, "server-1", "user-2") > 0L, "$table removed sibling user cache")
            assertTrue(driver.rowCount(table, "server-2", "user-1") > 0L, "$table removed other server cache")
        }
        assertEquals(2L, driver.rowCount("CachedMediaContributionCommit"), "仍被其它用户/服务器引用的 commit 必须保留")
    }

    @Test
    fun clearAllReturnsEveryClearedComponentAndRemovesSqlRows() = runTest {
        val driver = newDriver()
        val cache = YanamixCache(driver)
        seedEveryTable(cache, "server-1", "user-1")
        var memoryClears = 0
        var diskClears = 0
        var failureClears = 0
        val cleaner = CacheCleaner(
            sqlCacheLifecycle = SqlCacheLifecycle(cache),
            sqlCacheSizeBytes = { 300L },
            imageDiskCacheSizeBytes = { 700L },
            playerDiskCacheSizeBytes = { 0L },
            serverCardDetailsCacheSizeBytes = { 0L },
            danmakuFontSizeBytes = { 0L },
            iconPackSizeBytes = { 0L },
            clearImageMemoryCache = { memoryClears++ },
            clearImageDiskCache = { diskClears++ },
            clearFailedImageState = { failureClears++ },
        )

        val result = cleaner.clearAll()

        assertEquals(CacheComponent.entries.toSet(), result.clearedComponents)
        assertEquals(1, memoryClears)
        assertEquals(1, diskClears)
        assertEquals(1, failureClears)
        cacheTables.forEach { table -> assertEquals(0L, driver.rowCount(table)) }
        assertEquals(0L, driver.rowCount("CachedMediaContributionCommit"))
    }

    @Test
    fun clearAllAttemptsRemainingComponentsAndExposesRealFailures() = runTest {
        val cache = YanamixCache(newDriver())
        var diskCleared = false
        var failuresCleared = false
        val cleaner = CacheCleaner(
            sqlCacheLifecycle = SqlCacheLifecycle(cache),
            sqlCacheSizeBytes = { 0L },
            imageDiskCacheSizeBytes = { 0L },
            playerDiskCacheSizeBytes = { 0L },
            serverCardDetailsCacheSizeBytes = { 0L },
            danmakuFontSizeBytes = { 0L },
            iconPackSizeBytes = { 0L },
            clearImageMemoryCache = { error("memory clear failed") },
            clearImageDiskCache = { diskCleared = true },
            clearFailedImageState = { failuresCleared = true },
        )

        val failure = assertFailsWith<CacheClearException> { cleaner.clearAll() }

        assertTrue(diskCleared)
        assertTrue(failuresCleared)
        assertEquals(setOf(CacheComponent.IMAGE_MEMORY), failure.failures.keys)
        assertTrue(failure.message.orEmpty().contains("memory clear failed"))
    }

    @Test
    fun measureReportsExplicitPhysicalComponentsWithoutRowEstimates() = runTest {
        val cache = YanamixCache(newDriver())
        seedEveryTable(cache, "server-1", "user-1")
        val cleaner = CacheCleaner(
            sqlCacheLifecycle = SqlCacheLifecycle(cache),
            sqlCacheSizeBytes = { 1_234L },
            imageDiskCacheSizeBytes = { 5_678L },
            playerDiskCacheSizeBytes = { 90L },
            serverCardDetailsCacheSizeBytes = { 12L },
            danmakuFontSizeBytes = { 34L },
            iconPackSizeBytes = { 56L },
            clearImageMemoryCache = {},
            clearImageDiskCache = {},
            clearFailedImageState = {},
        )

        val measurement = cleaner.measure()

        assertEquals(1_234L, measurement.clearable.sqlDatabaseBytes)
        assertEquals(5_678L, measurement.clearable.imageDiskBytes)
        assertEquals(90L, measurement.clearable.playerDiskBytes)
        assertEquals(12L, measurement.clearable.serverCardDetailsBytes)
        assertEquals(7_014L, measurement.clearable.totalBytes)
        assertEquals(34L, measurement.userContent.danmakuFontBytes)
        assertEquals(56L, measurement.userContent.iconPackBytes)
        assertEquals(90L, measurement.userContent.totalBytes)
        assertEquals(7_104L, measurement.totalBytes)
    }

    @Test
    fun clearAllDoesNotChangeUserContentMeasurements() = runTest {
        val cleaner = CacheCleaner(
            sqlCacheLifecycle = SqlCacheLifecycle(YanamixCache(newDriver())),
            sqlCacheSizeBytes = { 10L },
            imageDiskCacheSizeBytes = { 20L },
            playerDiskCacheSizeBytes = { 30L },
            serverCardDetailsCacheSizeBytes = { 40L },
            danmakuFontSizeBytes = { 50L },
            iconPackSizeBytes = { 60L },
            clearImageMemoryCache = {},
            clearImageDiskCache = {},
            clearFailedImageState = {},
        )

        val before = cleaner.measure().userContent
        cleaner.clearAll()
        val after = cleaner.measure().userContent

        assertEquals(before, after)
        assertEquals(110L, after.totalBytes)
    }

    @Test
    fun writeEpochInvalidationIsScopeAwareAndInvalidatesCoordinator() = runTest {
        val driver = newDriver()
        val cache = YanamixCache(driver)
        val coordinator = CacheInFlightCoordinator()
        val lifecycle = SqlCacheLifecycle(cache, inFlightCoordinator = coordinator)
        val scopeS1U1 = CacheScope(ServerId("server-1"), UserId("user-1"))
        val scopeS1U2 = CacheScope(ServerId("server-1"), UserId("user-2"))
        val scopeS2U1 = CacheScope(ServerId("server-2"), UserId("user-1"))

        val epochS1U1 = lifecycle.currentWriteEpoch(scopeS1U1)
        val epochS1U2 = lifecycle.currentWriteEpoch(scopeS1U2)
        val epochS2U1 = lifecycle.currentWriteEpoch(scopeS2U1)

        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val inFlightUser = async {
            coordinator.execute(
                identity = CacheIdentity(
                    serverId = "server-1",
                    userId = "user-1",
                    kind = "browse",
                    cacheKey = "k1",
                    sessionScope = testSessionScope("user-1"),
                    writeEpoch = WriteEpochCoordinationKey.of(epochS1U1),
                ),
                intent = CacheRefreshIntent.DefaultMiss,
                produce = { commitIfCurrent ->
                    entered.complete(Unit)
                    release.await()
                    commitIfCurrent { true }
                },
            )
        }
        entered.await()

        lifecycle.invalidateUser(ServerId("server-1"), UserId("user-1"))
        release.complete(Unit)
        assertFalse(inFlightUser.await(), "invalidateUser must revoke matching coordinator entry")
        assertFalse(lifecycle.isCurrentWriteEpoch(scopeS1U1, epochS1U1))
        assertTrue(lifecycle.isCurrentWriteEpoch(scopeS1U2, epochS1U2))
        assertTrue(lifecycle.isCurrentWriteEpoch(scopeS2U1, epochS2U1))

        val freshS1U1 = lifecycle.currentWriteEpoch(scopeS1U1)
        lifecycle.invalidateServer(ServerId("server-1"))
        assertFalse(lifecycle.isCurrentWriteEpoch(scopeS1U1, freshS1U1))
        assertFalse(lifecycle.isCurrentWriteEpoch(scopeS1U2, epochS1U2))
        assertTrue(lifecycle.isCurrentWriteEpoch(scopeS2U1, epochS2U1))

        val enteredAll = CompletableDeferred<Unit>()
        val releaseAll = CompletableDeferred<Unit>()
        val inFlightAll = async {
            coordinator.execute(
                identity = CacheIdentity(
                    serverId = "server-2",
                    userId = "user-1",
                    kind = "browse",
                    cacheKey = "k2",
                    sessionScope = testSessionScope("user-1"),
                    writeEpoch = WriteEpochCoordinationKey.of(epochS2U1),
                ),
                intent = CacheRefreshIntent.DefaultMiss,
                produce = { commitIfCurrent ->
                    enteredAll.complete(Unit)
                    releaseAll.await()
                    commitIfCurrent { true }
                },
            )
        }
        enteredAll.await()
        lifecycle.clearAll()
        releaseAll.complete(Unit)
        assertFalse(inFlightAll.await(), "clearAll must revoke all coordinator entries")
        assertFalse(lifecycle.isCurrentWriteEpoch(scopeS2U1, epochS2U1))
        driver.close()
    }

    @Test
    fun clearAllSerializesAgainstWriteMutex() = runTest {
        val driver = newDriver()
        val cache = YanamixCache(driver)
        seedEveryTable(cache, "server-1", "user-1")
        val lifecycle = SqlCacheLifecycle(cache)
        val scope = CacheScope(ServerId("server-1"), UserId("user-1"))
        val epochBefore = lifecycle.currentWriteEpoch(scope)

        val lockAcquired = CompletableDeferred<Unit>()
        val releaseLock = CompletableDeferred<Unit>()
        val holder = async {
            lifecycle.writeMutex.withLock {
                lockAcquired.complete(Unit)
                releaseLock.await()
            }
        }
        lockAcquired.await()

        val clearing = async { lifecycle.clearAll() }
        testScheduler.runCurrent()

        assertFalse(clearing.isCompleted, "clearAll must wait while writeMutex is held")
        assertEquals(1L, driver.rowCount("CachedLibrary", "server-1"))

        releaseLock.complete(Unit)
        holder.await()
        clearing.await()

        assertEquals(0L, driver.rowCount("CachedLibrary", "server-1"))
        assertFalse(lifecycle.isCurrentWriteEpoch(scope, epochBefore))
        driver.close()
    }

    /**
     * 三个清理入口此前是同步方法，整段删除事务直接跑在调用方线程上；调用方是界面侧
     * （切图片清晰度的 `LaunchedEffect`、服务器管理页删除、设置页清缓存）。这里断言语句实际
     * 执行的线程名集合恰为注入的存储线程——只断言「没在调用方线程上」会漏掉「根本没换线程」。
     */
    @Test
    fun clearOperationsRunOnInjectedStorageContext() = runTest {
        val executor = Executors.newSingleThreadExecutor(namedDaemonThread("yanamix-clear-probe"))
        try {
            val threads = CopyOnWriteArrayList<String>()
            val driver = newDriver()
            val cache = YanamixCache(StatementThreadGate(threads).wrap(driver))
            seedEveryTable(cache, "server-1", "user-1")
            val lifecycle = SqlCacheLifecycle(cache, storageContext = executor.asCoroutineDispatcher())

            val callerThread = Thread.currentThread().name
            threads.clear()
            lifecycle.invalidateServer(ServerId("server-1"))
            lifecycle.invalidateUser(ServerId("server-1"), UserId("user-1"))
            lifecycle.clearAll()

            assertTrue(threads.isNotEmpty(), "本用例必须真的产生语句，否则线程断言是空转")
            assertEquals(
                setOf("yanamix-clear-probe"),
                threads.toSet(),
                "清理的每条语句都必须跑在注入的存储上下文上",
            )
            assertNotEquals(callerThread, threads.first())
            driver.close()
        } finally {
            executor.shutdown()
        }
    }

    /** 取消时机 (a)：派发已攒住、存储块尚未开始时取消——数据与读代际都不得变化。 */
    @Test
    fun clearCancelledBeforeStorageStartsLeavesDataUntouched() = runTest {
        val driver = newDriver()
        val cache = YanamixCache(driver)
        seedEveryTable(cache, "server-1", "user-1")
        val lifecycle = SqlCacheLifecycle(cache, storageContext = StandardTestDispatcher(testScheduler))
        val scope = CacheScope(ServerId("server-1"), UserId("user-1"))
        val generationBefore = lifecycle.observeReadGeneration(scope).first()

        // `clearAll` 返回 Unit，故「拿不到返回值」等价于「它根本没返回到调用方」。
        var returned = false
        val caller = async(UnconfinedTestDispatcher(testScheduler)) {
            lifecycle.clearAll()
            returned = true
        }
        caller.cancel()
        assertFailsWith<CancellationException> { caller.await() }
        advanceUntilIdle()

        assertFalse(returned, "被取消的调用方不得拿到返回值")
        assertEquals(1L, driver.rowCount("CachedLibrary", "server-1"), "存储块没开始，数据不得被清")
        assertTrue(
            lifecycle.isCurrentReadGeneration(scope, generationBefore),
            "读代际不得变化：没有任何清理完成过",
        )
    }

    /** 取消时机 (b)(c)：清理已开始后取消——清理必须整段完成，调用方拿不到返回值。 */
    @Test
    fun clearCancelledDuringStorageCompletesAndCallerSeesCancellation() = runTest {
        val storageExecutor = Executors.newSingleThreadExecutor(namedDaemonThread("yanamix-clear-probe"))
        val callerExecutor = Executors.newSingleThreadExecutor(namedDaemonThread("yanamix-ui-probe"))
        // release 声明在 try 之外：任何断言失败都必须放行，否则被门闩挡住的线程会永远卡住。
        val release = CountDownLatch(1)
        try {
            val entered = CountDownLatch(1)
            val driver = newDriver()
            val gate = StatementThreadGate(
                threads = CopyOnWriteArrayList(),
                sqlFragment = "DELETE FROM CachedLibrary",
                entered = entered,
                release = release,
            )
            val cache = YanamixCache(gate.wrap(driver))
            seedEveryTable(cache, "server-1", "user-1")
            val lifecycle = SqlCacheLifecycle(cache, storageContext = storageExecutor.asCoroutineDispatcher())
            val scope = CacheScope(ServerId("server-1"), UserId("user-1"))
            lifecycle.publishMembershipReady(scope)
            val generationBefore = lifecycle.observeReadGeneration(scope).first()

            var returned = false
            val caller = async(callerExecutor.asCoroutineDispatcher()) {
                lifecycle.clearAll()
                returned = true
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS), "删除语句必须已经开始执行")
            assertEquals(
                "yanamix-ui-probe",
                callerExecutor.submit(Callable { Thread.currentThread().name }).get(10, TimeUnit.SECONDS),
                "存储被挡住期间界面线程必须还能跑别的活",
            )

            caller.cancel()
            release.countDown()
            // 单线程执行器的 FIFO：这条探针跑完即说明存储块整段结束（含 finally 里的状态更新）。
            storageExecutor.submit(Callable { }).get(10, TimeUnit.SECONDS)
            assertFailsWith<CancellationException> { caller.await() }

            assertFalse(returned, "被取消的调用方不得拿到返回值")
            assertEquals(0L, driver.rowCount("CachedLibrary", "server-1"), "已开始的清理必须整段完成")
            assertFalse(lifecycle.observeMembershipReady(scope).first(), "受影响范围的就绪标记必须已移除")
            val generationAfter = lifecycle.observeReadGeneration(scope).first()
            assertFalse(generationAfter.isClearing, "清理必须已结束（不得停留在清理中）")
            assertNotEquals(generationBefore, generationAfter, "清理完成必须产生新的读代际")
            driver.close()
        } finally {
            release.countDown()
            storageExecutor.shutdown()
            callerExecutor.shutdown()
        }
    }

    @Test
    fun publishMembershipReadyCoordinatesAtomicallyWithScopeWriteEpoch() = runTest {
        val scope = CacheScope(ServerId("server-1"), UserId("user-1"))

        // 1. Stale epoch after completed user/server/all clear cannot re-publish ready.
        val coveringClears: List<Pair<String, suspend (SqlCacheLifecycle) -> Unit>> = listOf(
            "invalidateUser" to { it.invalidateUser(scope.serverId, scope.userId) },
            "invalidateServer" to { it.invalidateServer(scope.serverId) },
            "clearAll" to { it.clearAll() },
        )
        for ((label, clear) in coveringClears) {
            val driver = newDriver()
            val lifecycle = SqlCacheLifecycle(YanamixCache(driver))
            val epoch = lifecycle.currentWriteEpoch(scope)
            clear(lifecycle)
            assertFalse(
                lifecycle.publishMembershipReady(scope, epoch),
                "[$label] Stale epoch must be rejected by publishMembershipReady",
            )
            assertFalse(
                lifecycle.observeMembershipReady(scope).first(),
                "[$label] Ready state must remain false after stale publish attempt",
            )
            driver.close()
        }

        // 2. Active in-flight clear also rejects publishMembershipReady on the pre-clear epoch.
        val storageExecutor = Executors.newSingleThreadExecutor(namedDaemonThread("yanamix-ready-epoch-probe"))
        val release = CountDownLatch(1)
        try {
            val entered = CountDownLatch(1)
            val driver = newDriver()
            val gate = StatementThreadGate(
                threads = CopyOnWriteArrayList(),
                sqlFragment = "DELETE FROM CachedLibrary",
                entered = entered,
                release = release,
            )
            val lifecycle = SqlCacheLifecycle(YanamixCache(gate.wrap(driver)), storageContext = storageExecutor.asCoroutineDispatcher())
            val epoch = lifecycle.currentWriteEpoch(scope)
            val clearing = async(storageExecutor.asCoroutineDispatcher()) {
                lifecycle.invalidateUser(scope.serverId, scope.userId)
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS))

            assertFalse(
                lifecycle.publishMembershipReady(scope, epoch),
                "Active clearing epoch must reject publishMembershipReady",
            )
            assertFalse(lifecycle.observeMembershipReady(scope).first())

            release.countDown()
            clearing.await()
            assertFalse(lifecycle.observeMembershipReady(scope).first())
            driver.close()
        } finally {
            release.countDown()
            storageExecutor.shutdown()
        }

        // 3. Unrelated scope clear does not block publishMembershipReady, and ready publication does
        //    not trigger observeReadGeneration re-emission (ADR-0069 §4.7).
        val driver = newDriver()
        val lifecycle = SqlCacheLifecycle(YanamixCache(driver))
        val readGenerations = mutableListOf<SqlCacheLifecycle.ReadGeneration>()
        val genJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            lifecycle.observeReadGeneration(scope).collect { readGenerations += it }
        }
        val epoch = lifecycle.currentWriteEpoch(scope)
        lifecycle.invalidateUser(scope.serverId, UserId("other-user"))
        lifecycle.invalidateServer(ServerId("other-server"))
        assertTrue(lifecycle.publishMembershipReady(scope, epoch))
        assertTrue(lifecycle.observeMembershipReady(scope).first())
        testScheduler.runCurrent()
        assertEquals(1, readGenerations.size, "Publishing membership ready must not emit a new ReadGeneration")
        genJob.cancel()
        driver.close()
    }

    /**
     * 具名**守护**线程工厂。守护是必需的：断言失败时可能有线程仍被门闩挡着（它不可能被中断），
     * 非守护线程会让测试 worker 的 JVM 永远退不出去——2026-09-25 实测过一次，
     * 表现为整个构建挂死、必须手工 kill 掉测试 worker 进程。
     */
    private fun namedDaemonThread(name: String): ThreadFactory = ThreadFactory { runnable ->
        Thread(runnable, name).apply { isDaemon = true }
    }

    private fun newDriver(): JdbcSqliteDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also {
        YanamixCache.Schema.create(it)
    }

    /**
     * 逐条记录「执行语句的线程名」，并可在指定语句上阻塞执行线程（门闩同时给出「已进入」信号）。
     */
    private class StatementThreadGate(
        private val threads: MutableList<String>,
        private val sqlFragment: String? = null,
        private val entered: CountDownLatch? = null,
        private val release: CountDownLatch? = null,
    ) {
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
            threads += Thread.currentThread().name
            if (sqlFragment != null && sql.contains(sqlFragment)) {
                entered?.countDown()
                release?.await()
            }
        }
    }

    private fun seedEveryTable(cache: YanamixCache, serverId: String, userId: String) {
        val suffix = "$serverId-$userId"
        cache.cachedLibraryQueries.insertOrReplace("libraries:$suffix", serverId, userId, "library-$suffix", "Library", "Movie", 1L)
        cache.cachedGenreQueries.insertOrReplace("genres:$suffix", serverId, userId, "library-$suffix", "genre-$suffix", "Genre", 1L)
        cache.cachedMediaItemQueries.insertOrIgnore(
            serverId, userId, "media-$suffix", "Title", "Movie", "library-$suffix", null,
            null, null, null, null, null, null, null, null,
            // P7.3：五个 legacy 用户态列已随 8.sqm 删除（用户态唯一真相在 CachedMediaUserState，
            // 本用例在下方独立表行里种了 is_favorite=1）。
            // series_id, series_title, season_number, episode_number（ADR-0054）：本用例的条目是电影，
            // 四列为 NULL 即「无集归属」，这是合法值而非损坏。
            null, null, null, null,
            1L, 1L,
            1L,
        )
        cache.cachedMediaItemContributionQueries.insertCommit()
        val commitId = cache.cachedMediaItemContributionQueries.selectLastCommitId().executeAsOne()
        cache.cachedMediaItemContributionQueries.insertOrReplace(
            serverId, userId, "media-$suffix", "query:$suffix", "Browse", commitId,
            "Title", "Movie", "library-$suffix", null, null, null, null, null, null,
            null, null, null, 0L, null, null, null, null, 1L,
        )
        cache.cachedMediaUserStateQueries.insertOrReplace(
            serverId, userId, "media-$suffix", null, null, null, null, null, null, 1L,
        )
        cache.cachedMediaImageQueries.insertOrReplace(
            serverId, userId, "Media", "media-$suffix",
            "query:$suffix", "Browse", "https://example.test/$suffix", "https://example.test/$suffix", "Primary", 1L,
        )
        cache.cachedQueryResultQueries.insertOrReplace("query:$suffix", "media-$suffix", serverId, userId, 0L)
        cache.cacheMetadataQueries.upsert("query:$suffix", serverId, userId, null, 1L)
        cache.itemLibraryAttributionQueries.insertOrReplace(serverId, userId, "media-$suffix", "library-$suffix", 1L)
        // 以下四张表**不参与** ADR-0045 §3 的 reference-safe cleanup，只能由 SqlCacheLifecycle 显式清。
        // 它们此前不在本用例里（ADR-0056/0057 落地时漏了），于是「退出服务器要清它们」这条从未被钉住。
        // ADR-0059 补齐：payload 内容与本用例无关（只验生命周期），给一份能解码的最小 JSON 即可。
        cache.cachedMediaDetailQueries.insertOrReplace(serverId, userId, "media-$suffix", "{}", 1L, 1L)
        cache.cachedMediaDetailRefQueries.insertOrReplace(serverId, userId, "media-$suffix", "media-$suffix", "Self", 1L)
        cache.cachedPlaybackTracksQueries.insertOrReplace(serverId, userId, "media-$suffix", "source-$suffix", 0L, "{}", 2L, 1L)
        cache.cachedPersonDetailQueries.insertOrReplace(serverId, userId, "person-$suffix", "{}", 1L, 1L)
        cache.cachedPersonDetailRefQueries.insertOrReplace(serverId, userId, "person-$suffix", "", "Indexed", 1L)
        cache.cachedPersonListQueries.insertOrReplace(serverId, userId, "people:$suffix", "{}", 1L, 1L)
    }

    private fun SqlDriver.rowCount(table: String, serverId: String? = null): Long {
        val sql = if (serverId == null) "SELECT COUNT(*) FROM $table" else "SELECT COUNT(*) FROM $table WHERE server_id = ?"
        return executeQuery(
            identifier = null,
            sql = sql,
            mapper = { cursor ->
                cursor.next().value
                QueryResult.Value(cursor.getLong(0) ?: 0L)
            },
            parameters = if (serverId == null) 0 else 1,
            binders = serverId?.let { value -> { bindString(0, value) } },
        ).value
    }

    private fun SqlDriver.rowCount(table: String, serverId: String, userId: String): Long = executeQuery(
        identifier = null,
        sql = "SELECT COUNT(*) FROM $table WHERE server_id = ? AND user_id = ?",
        mapper = { cursor ->
            cursor.next().value
            QueryResult.Value(cursor.getLong(0) ?: 0L)
        },
        parameters = 2,
        binders = {
            bindString(0, serverId)
            bindString(1, userId)
        },
    ).value

    private fun testSessionScope(userId: String): SessionCoordinationKey = SessionCoordinationKey.of(
        SessionFingerprint(
            sessionId = "session-$userId",
            userId = userId,
            accessToken = "token-$userId",
            serverUrl = "https://example.com",
            authState = DatasourceAuthState.Authenticated,
        ),
    )

    private companion object {
        val cacheTables = listOf(
            "CachedLibrary", "CachedGenre", "CachedMediaItem", "CachedMediaItemContribution", "CachedMediaImage",
            "CachedMediaUserState",
            "CachedQueryResult", "CacheMetadata", "ItemLibraryAttribution",
            // 不参与引用清理、只能显式清的四张表（ADR-0056 / 0057 / 0059）。
            // 漏掉任一张，「退出服务器 / 清空缓存要清它」这条就没有测试守着。
            "CachedMediaDetail", "CachedMediaDetailRef", "CachedPlaybackTracks", "CachedPersonDetail", "CachedPersonDetailRef", "CachedPersonList",
        )
    }
}
