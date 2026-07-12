package me.paxton.yanamix.data.cache

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CacheSchemaMaintenanceTest {
    @Test
    fun legacyCacheTablesAreRebuiltWithoutTouchingNonCacheData() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        legacyCacheTables.forEach { table ->
            driver.executeSql("CREATE TABLE $table (legacy_id TEXT NOT NULL)")
            driver.executeSql("INSERT INTO $table (legacy_id) VALUES ('legacy')")
        }
        driver.executeSql("CREATE TABLE Sentinel (value TEXT NOT NULL)")
        driver.executeSql("INSERT INTO Sentinel (value) VALUES ('keep')")

        driver.ensureCacheSchemaMaintenance()

        legacyCacheTables.forEach { table ->
            assertTrue(driver.hasColumn(table, "user_id"), "$table must be user scoped")
            assertEquals(0L, driver.rowCount(table), "$table legacy rows must be invalidated")
        }
        assertTrue(driver.hasColumn("CachedLibrary", "cache_key"), "CachedLibrary must be snapshot scoped")
        assertEquals(1L, driver.rowCount("Sentinel"))

        val cache = YanamixCache(driver)
        cache.cachedLibraryQueries.insertOrReplace(
            cache_key = "libraries:v2:server-1:user-1:",
            server_id = "server-1",
            user_id = "user-1",
            library_id = "library-1",
            name = "Library",
            supported_types = "Movie",
            cached_at_epoch_ms = 1L,
        )
        assertEquals(
            "Library",
            cache.cachedLibraryQueries.selectByKey("libraries:v2:server-1:user-1:", "server-1", "user-1").executeAsOne().name,
        )
    }

    private fun SqlDriver.hasColumn(table: String, column: String): Boolean = executeQuery(
        identifier = null,
        sql = "PRAGMA table_info($table)",
        mapper = { cursor ->
            var found = false
            while (cursor.next().value) {
                if (cursor.getString(1) == column) found = true
            }
            QueryResult.Value(found)
        },
        parameters = 0,
        binders = null,
    ).value

    private fun SqlDriver.rowCount(table: String): Long = executeQuery(
        identifier = null,
        sql = "SELECT COUNT(*) FROM $table",
        mapper = { cursor ->
            cursor.next().value
            QueryResult.Value(cursor.getLong(0) ?: 0L)
        },
        parameters = 0,
        binders = null,
    ).value

    private fun SqlDriver.executeSql(sql: String) {
        execute(null, sql, 0, null)
    }

    private companion object {
        val legacyCacheTables = listOf(
            "CachedLibrary",
            "CachedGenre",
            "CachedMediaItem",
            "CachedMediaImage",
            "CachedQueryResult",
            "CacheMetadata",
            "ItemLibraryAttribution",
        )
    }
}