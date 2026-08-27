package me.paxton.yanamix.data.cache

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

class CacheLifecycleTest {
    @Test
    fun invalidateServerRemovesOnlyTargetServerAcrossEverySqlCacheTable() {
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
    fun invalidateUserRemovesOnlyTargetUserWithinTheServer() {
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
    fun clearAllReturnsEveryClearedComponentAndRemovesSqlRows() {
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
    fun clearAllAttemptsRemainingComponentsAndExposesRealFailures() {
        val cache = YanamixCache(newDriver())
        var diskCleared = false
        var failuresCleared = false
        val cleaner = CacheCleaner(
            sqlCacheLifecycle = SqlCacheLifecycle(cache),
            sqlCacheSizeBytes = { 0L },
            imageDiskCacheSizeBytes = { 0L },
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
    fun measureReportsExplicitPhysicalComponentsWithoutRowEstimates() {
        val cache = YanamixCache(newDriver())
        seedEveryTable(cache, "server-1", "user-1")
        val cleaner = CacheCleaner(
            sqlCacheLifecycle = SqlCacheLifecycle(cache),
            sqlCacheSizeBytes = { 1_234L },
            imageDiskCacheSizeBytes = { 5_678L },
            clearImageMemoryCache = {},
            clearImageDiskCache = {},
            clearFailedImageState = {},
        )

        val measurement = cleaner.measure()

        assertEquals(1_234L, measurement.sqlDatabaseBytes)
        assertEquals(5_678L, measurement.imageDiskBytes)
        assertEquals(6_912L, measurement.totalBytes)
    }

    private fun newDriver(): JdbcSqliteDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also {
        YanamixCache.Schema.create(it)
    }

    private fun seedEveryTable(cache: YanamixCache, serverId: String, userId: String) {
        val suffix = "$serverId-$userId"
        cache.cachedLibraryQueries.insertOrReplace("libraries:$suffix", serverId, userId, "library-$suffix", "Library", "Movie", 1L)
        cache.cachedGenreQueries.insertOrReplace("genres:$suffix", serverId, userId, "library-$suffix", "genre-$suffix", "Genre", 1L)
        cache.cachedMediaItemQueries.insertOrIgnore(
            serverId, userId, "media-$suffix", "Title", "Movie", "library-$suffix", null,
            null, null, null, null, null, null, null, null,
            // watched_status, playback_position_ms, playback_duration_ms, last_played_epoch_ms（ADR-0052）
            null, null, null, null,
            // is_favorite（ADR-0053）：本用例只验生命周期，写 0 即「未收藏」，不写 NULL（NULL 表示行损坏）。
            0L,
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
            serverId, userId, "media-$suffix", null, null, null, null, null, 1L,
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
        cache.cachedPlaybackTracksQueries.insertOrReplace(serverId, userId, "media-$suffix", "source-$suffix", 0L, "{}", 2L, 1L)
        cache.cachedPersonDetailQueries.insertOrReplace(serverId, userId, "person-$suffix", "{}", 1L, 1L)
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

    private companion object {
        val cacheTables = listOf(
            "CachedLibrary", "CachedGenre", "CachedMediaItem", "CachedMediaItemContribution", "CachedMediaImage",
            "CachedMediaUserState",
            "CachedQueryResult", "CacheMetadata", "ItemLibraryAttribution",
            // 不参与引用清理、只能显式清的四张表（ADR-0056 / 0057 / 0059）。
            // 漏掉任一张，「退出服务器 / 清空缓存要清它」这条就没有测试守着。
            "CachedMediaDetail", "CachedPlaybackTracks", "CachedPersonDetail", "CachedPersonList",
        )
    }
}
