package me.paxton.yanamix.data.cache

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
        assertTrue(driver.hasColumn("CachedMediaImage", "owner_kind"))
        assertTrue(driver.hasColumn("CachedMediaImage", "owner_id"))
        assertTrue(driver.hasColumn("CachedMediaImage", "source_key"))
        assertTrue(driver.hasColumn("CachedMediaImage", "source_kind"))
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

    /**
     * ADR-0052 迁移：已是用户作用域（不触发 legacy 重建）但缺观看态四列的旧 schema，
     * 必须靠 `ALTER TABLE ADD COLUMN` 就地补列，且**不得丢已缓存的业务值**。
     *
     * 为什么必须单独钉住：`ensureUserScopedCacheTables` 只在缺 user_id / cache_key 时整体重建表；
     * 一个 v7 时期安装过的库已有 user_id，走不到重建分支，只能靠探列补列这条路。
     * 若这条路漏了，旧行会缺列 → 读取时 SQLDelight 取列失败或恒 null → 「播放状态」筛选静默错判。
     */
    @Test
    fun userScopedCacheMissingWatchedColumnsIsMigratedInPlaceWithoutLosingRows() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        // 先按当前 schema 建全套表，再把 CachedMediaItem 换成**缺观看态四列**的旧版本。
        // 必须留全其余表：ensureUserScopedCacheTables 只要发现任一表缺 user_id/cache_key 就整体重建
        // （连带清空 CachedMediaItem），那样验的就是重建分支而不是补列分支了。
        YanamixCache.Schema.create(driver)
        driver.executeSql("DROP TABLE CachedMediaItem")
        driver.executeSql(
            """
                CREATE TABLE CachedMediaItem (
                    server_id TEXT NOT NULL,
                    user_id TEXT NOT NULL,
                    media_id TEXT NOT NULL,
                    title TEXT NOT NULL,
                    type TEXT NOT NULL,
                    library_id TEXT,
                    overview TEXT,
                    runtime_ms INTEGER,
                    production_year INTEGER,
                    production_end_year INTEGER,
                    episode_count INTEGER,
                    community_rating REAL,
                    genres TEXT,
                    content_rating TEXT,
                    tags TEXT,
                    aggregate_version INTEGER NOT NULL,
                    projected_commit_id INTEGER NOT NULL,
                    cached_at_epoch_ms INTEGER NOT NULL,
                    PRIMARY KEY (server_id, user_id, media_id)
                )
            """.trimIndent(),
        )
        driver.executeSql(
            "INSERT INTO CachedMediaItem (server_id, user_id, media_id, title, type, aggregate_version, projected_commit_id, cached_at_epoch_ms) " +
                "VALUES ('server-1', 'user-1', 'media-1', 'Kept Movie', 'Movie', 1, 1, 1)",
        )
        watchedColumns.forEach { column ->
            assertFalse(driver.hasColumn("CachedMediaItem", column), "前置条件：旧 schema 不该有 $column")
        }

        driver.ensureCacheSchemaMaintenance()

        watchedColumns.forEach { column ->
            assertTrue(driver.hasColumn("CachedMediaItem", column), "$column must be added in place")
        }
        // v7 fixture 同样缺 is_favorite（ADR-0053）与集归属四列（ADR-0054）：一次维护要把三批列都补齐。
        assertTrue(driver.hasColumn("CachedMediaItem", favoriteColumn), "$favoriteColumn must be added in place")
        episodeColumns.forEach { column ->
            assertTrue(driver.hasColumn("CachedMediaItem", column), "$column must be added in place")
        }
        // 关键：仅 ADD COLUMN，旧行必须原样保留（ADR-0052 Decision 1「不删表、不迁移业务值」）。
        assertEquals(1L, driver.rowCount("CachedMediaItem"), "补列不得丢弃已缓存的行")
        assertEquals("Kept Movie", driver.singleString("SELECT title FROM CachedMediaItem"))
        // 补出来的列对旧行必须是 NULL —— 四列全 null ⇔ watchedState == null，而不是被填成 Unwatched。
        assertEquals(
            1L,
            driver.rowCount("CachedMediaItem WHERE watched_status IS NULL AND playback_position_ms IS NULL"),
            "旧行的观看态必须是 null（无记录），不得被默认成 Unwatched",
        )
    }

    @Test
    fun schemaMaintenanceIsIdempotent() {
        // 每次 app 启动都会跑一遍：重复执行不得因列已存在而抛错。
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)

        driver.ensureCacheSchemaMaintenance()
        driver.ensureCacheSchemaMaintenance()

        watchedColumns.forEach { column ->
            assertTrue(driver.hasColumn("CachedMediaItem", column))
        }
        assertTrue(driver.hasColumn("CachedMediaItem", favoriteColumn))
        episodeColumns.forEach { column ->
            assertTrue(driver.hasColumn("CachedMediaItem", column))
        }
    }

    @Test
    fun legacyCacheMetadataAddsNullableFamilyKeyInPlaceAndRemainsIdempotent() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        driver.executeSql("DROP TABLE CacheMetadata")
        driver.executeSql(
            """
                CREATE TABLE CacheMetadata (
                    cache_key TEXT NOT NULL,
                    server_id TEXT NOT NULL,
                    user_id TEXT NOT NULL,
                    last_refresh_epoch_ms INTEGER NOT NULL,
                    PRIMARY KEY (cache_key, server_id, user_id)
                )
            """.trimIndent(),
        )
        driver.executeSql("INSERT INTO CacheMetadata VALUES ('browse:v7:old','server-1','user-1',123)")

        driver.ensureCacheSchemaMaintenance()
        driver.ensureCacheSchemaMaintenance()

        assertTrue(driver.hasColumn("CacheMetadata", "family_key"))
        assertEquals(1L, driver.rowCount("CacheMetadata"), "补 nullable family_key 不得清空旧 metadata")
        assertEquals(1L, driver.rowCount("CacheMetadata WHERE family_key IS NULL"))
    }

    @Test
    fun legacySharedMediaRootIsInvalidatedWithoutGuessingContributionSource() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        driver.executeSql("DROP TABLE CachedMediaItem")
        driver.executeSql(
            """
                CREATE TABLE CachedMediaItem (
                    server_id TEXT NOT NULL,
                    user_id TEXT NOT NULL,
                    media_id TEXT NOT NULL,
                    title TEXT NOT NULL,
                    type TEXT NOT NULL,
                    cached_at_epoch_ms INTEGER NOT NULL,
                    PRIMARY KEY (server_id, user_id, media_id)
                )
            """.trimIndent(),
        )
        driver.executeSql("INSERT INTO CachedMediaItem VALUES ('server-1','user-1','media-1','Legacy','Movie',1)")
        driver.executeSql("CREATE TABLE AggregateRootSentinel (value TEXT NOT NULL)")
        driver.executeSql("INSERT INTO AggregateRootSentinel VALUES ('keep')")

        driver.ensureCacheSchemaMaintenance()

        assertTrue(driver.hasColumn("CachedMediaItem", "aggregate_version"))
        assertTrue(driver.hasColumn("CachedMediaItem", "projected_commit_id"))
        assertEquals(0L, driver.rowCount("CachedMediaItem"), "旧共享资料行没有 source identity，必须定向失效")
        assertEquals(0L, driver.rowCount("CachedMediaItemContribution"))
        assertEquals(1L, driver.rowCount("AggregateRootSentinel"), "不得触碰非缓存业务表")
    }

    @Test
    fun legacyPlaybackTracksTableIsRebuiltWithoutGuessingSourceIdentity() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        driver.executeSql("DROP TABLE CachedPlaybackTracks")
        driver.executeSql(
            """
                CREATE TABLE CachedPlaybackTracks (
                    server_id TEXT NOT NULL,
                    user_id TEXT NOT NULL,
                    media_id TEXT NOT NULL,
                    payload TEXT NOT NULL,
                    payload_version INTEGER NOT NULL,
                    cached_at_epoch_ms INTEGER NOT NULL,
                    PRIMARY KEY (server_id, user_id, media_id)
                )
            """.trimIndent(),
        )
        driver.executeSql(
            "INSERT INTO CachedPlaybackTracks VALUES ('server-1', 'user-1', 'media-1', '{}', 1, 1)",
        )
        driver.executeSql("CREATE TABLE SentinelPlaybackMigration (value TEXT NOT NULL)")
        driver.executeSql("INSERT INTO SentinelPlaybackMigration VALUES ('keep')")

        driver.ensureCacheSchemaMaintenance()

        assertTrue(driver.hasColumn("CachedPlaybackTracks", "source_key"))
        assertEquals(
            listOf("server_id", "user_id", "media_id", "source_key"),
            driver.primaryKeyColumns("CachedPlaybackTracks"),
        )
        assertEquals(0L, driver.rowCount("CachedPlaybackTracks"), "旧行无法证明 source identity，必须定向失效")
        assertEquals(1L, driver.rowCount("SentinelPlaybackMigration"), "不得波及非目标表")
    }

    @Test
    fun userStateFavoriteConstraintIsMigratedToNullableWithoutLosingRows() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        driver.executeSql("DROP TABLE CachedMediaUserState")
        driver.executeSql(
            """
                CREATE TABLE CachedMediaUserState (
                    server_id TEXT NOT NULL,
                    user_id TEXT NOT NULL,
                    media_id TEXT NOT NULL,
                    watched_status TEXT,
                    playback_position_ms INTEGER,
                    playback_duration_ms INTEGER,
                    last_played_epoch_ms INTEGER,
                    is_favorite INTEGER NOT NULL,
                    cached_at_epoch_ms INTEGER NOT NULL,
                    PRIMARY KEY (server_id, user_id, media_id)
                )
            """.trimIndent(),
        )
        driver.executeSql(
            "INSERT INTO CachedMediaUserState (server_id, user_id, media_id, is_favorite, cached_at_epoch_ms) " +
                "VALUES ('server-1', 'user-1', 'media-1', 1, 1)",
        )

        assertTrue(driver.columnIsNotNull("CachedMediaUserState", "is_favorite"))

        driver.ensureCacheSchemaMaintenance()

        assertFalse(driver.columnIsNotNull("CachedMediaUserState", "is_favorite"))
        assertEquals(1L, driver.rowCount("CachedMediaUserState"), "重建 nullable 用户状态表不得丢行")
        assertEquals(1L, driver.singleLong("SELECT is_favorite FROM CachedMediaUserState"))

        driver.executeSql("UPDATE CachedMediaUserState SET is_favorite = NULL")
        assertEquals(1L, driver.rowCount("CachedMediaUserState WHERE is_favorite IS NULL"))

        driver.ensureCacheSchemaMaintenance()
        assertFalse(driver.columnIsNotNull("CachedMediaUserState", "is_favorite"))
        assertEquals(1L, driver.rowCount("CachedMediaUserState WHERE is_favorite IS NULL"))
    }

    @Test
    fun imageOwnerKindSeparatesSameRawIdAcrossMediaLibraryAndGenre() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        val cache = YanamixCache(driver)
        cache.cachedMediaImageQueries.insertOrReplace(
            "server-1", "user-1", "Media", "same-id", "media:key", "Browse",
            "media-url", "media-full", "Primary", 1L,
        )
        cache.cachedMediaImageQueries.insertOrReplace(
            "server-1", "user-1", "Library", "same-id", "library:key", "Libraries",
            "library-url", "library-full", "Primary", 1L,
        )
        cache.cachedMediaImageQueries.insertOrReplace(
            "server-1", "user-1", "Genre", "same-id", "genre:key", "Genres",
            "genre-url", "genre-full", "Primary", 1L,
        )

        assertEquals(
            "media-url",
            cache.cachedMediaImageQueries
                .selectByOwnerIds("server-1", "user-1", "Media", listOf("same-id"))
                .executeAsOne().url,
        )
        assertEquals(
            "library-url",
            cache.cachedMediaImageQueries
                .selectByOwnerIds("server-1", "user-1", "Library", listOf("same-id"))
                .executeAsOne().url,
        )
        assertEquals(
            "genre-url",
            cache.cachedMediaImageQueries
                .selectByOwnerIds("server-1", "user-1", "Genre", listOf("same-id"))
                .executeAsOne().url,
        )
    }

    /**
     * ADR-0053 Decision 1：v8 时期（已有观看态四列）安装的库缺 `is_favorite`，必须就地补列且不丢行。
     *
     * 为什么必须单独钉住：`ensureUserScopedCacheTables` 只在缺 user_id / cache_key 时整体重建表，
     * 这种库走不到重建分支；而**递增缓存键也管不到它**——条目级读（cachedSummary）按 media_id 直取、
     * 绕过查询快照。补出的列对旧行必须是 NULL，因为 NULL 就是「本行早于该列」的唯一标记，
     * CacheMappers 据此判该行损坏并回源重建，而不是把收藏态默认成 false 在按钮上显示错值。
     */
    @Test
    fun userScopedCacheMissingFavoriteColumnIsMigratedInPlaceWithoutLosingRows() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        // 先建全套表（留全其余表，避免走进整体重建分支），再把 CachedMediaItem 换成
        // 「有观看态四列、缺 is_favorite」的 v8 版本。
        YanamixCache.Schema.create(driver)
        driver.executeSql("DROP TABLE CachedMediaItem")
        driver.executeSql(
            """
                CREATE TABLE CachedMediaItem (
                    server_id TEXT NOT NULL,
                    user_id TEXT NOT NULL,
                    media_id TEXT NOT NULL,
                    title TEXT NOT NULL,
                    type TEXT NOT NULL,
                    library_id TEXT,
                    overview TEXT,
                    runtime_ms INTEGER,
                    production_year INTEGER,
                    production_end_year INTEGER,
                    episode_count INTEGER,
                    community_rating REAL,
                    genres TEXT,
                    content_rating TEXT,
                    tags TEXT,
                    watched_status TEXT,
                    playback_position_ms INTEGER,
                    playback_duration_ms INTEGER,
                    last_played_epoch_ms INTEGER,
                    aggregate_version INTEGER NOT NULL,
                    projected_commit_id INTEGER NOT NULL,
                    cached_at_epoch_ms INTEGER NOT NULL,
                    PRIMARY KEY (server_id, user_id, media_id)
                )
            """.trimIndent(),
        )
        driver.executeSql(
            "INSERT INTO CachedMediaItem (server_id, user_id, media_id, title, type, watched_status, aggregate_version, projected_commit_id, cached_at_epoch_ms) " +
                "VALUES ('server-1', 'user-1', 'media-1', 'Kept Movie', 'Movie', 'Watched', 1, 1, 1)",
        )
        watchedColumns.forEach { column ->
            assertTrue(driver.hasColumn("CachedMediaItem", column), "前置条件：v8 schema 应已有 $column")
        }
        assertFalse(driver.hasColumn("CachedMediaItem", favoriteColumn), "前置条件：v8 schema 不该有 $favoriteColumn")

        driver.ensureCacheSchemaMaintenance()

        assertTrue(driver.hasColumn("CachedMediaItem", favoriteColumn), "$favoriteColumn must be added in place")
        assertEquals(1L, driver.rowCount("CachedMediaItem"), "补列不得丢弃已缓存的行")
        assertEquals("Kept Movie", driver.singleString("SELECT title FROM CachedMediaItem"))
        assertEquals("Watched", driver.singleString("SELECT watched_status FROM CachedMediaItem"), "既有列的值必须原样保留")
        assertEquals(
            1L,
            driver.rowCount("CachedMediaItem WHERE is_favorite IS NULL"),
            "旧行的 is_favorite 必须是 NULL（即「本行早于该列」），不得被默认成 0",
        )
    }

    /**
     * ADR-0054 Decision 1：v9 时期（已有观看态 + is_favorite）安装的库缺集归属四列，必须就地补列且不丢行。
     *
     * 为什么必须单独钉住：与前两批同理，这种库走不到整体重建分支。补出的列对旧行为 NULL——
     * 这里 NULL **是合法值**（非集条目本来就没有集归属），故不判该行损坏；旧的 Episode 行靠
     * `watchHistory` 缓存键递增到 v2 使其失效后重拉，而不是靠映射层拒收。
     */
    @Test
    fun userScopedCacheMissingEpisodeColumnsIsMigratedInPlaceWithoutLosingRows() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        // 先建全套表（留全其余表，避免走进整体重建分支），再把 CachedMediaItem 换成
        // 「有观看态四列 + is_favorite、缺集归属四列」的 v9 版本。
        YanamixCache.Schema.create(driver)
        driver.executeSql("DROP TABLE CachedMediaItem")
        driver.executeSql(
            """
                CREATE TABLE CachedMediaItem (
                    server_id TEXT NOT NULL,
                    user_id TEXT NOT NULL,
                    media_id TEXT NOT NULL,
                    title TEXT NOT NULL,
                    type TEXT NOT NULL,
                    library_id TEXT,
                    overview TEXT,
                    runtime_ms INTEGER,
                    production_year INTEGER,
                    production_end_year INTEGER,
                    episode_count INTEGER,
                    community_rating REAL,
                    genres TEXT,
                    content_rating TEXT,
                    tags TEXT,
                    watched_status TEXT,
                    playback_position_ms INTEGER,
                    playback_duration_ms INTEGER,
                    last_played_epoch_ms INTEGER,
                    is_favorite INTEGER,
                    aggregate_version INTEGER NOT NULL,
                    projected_commit_id INTEGER NOT NULL,
                    cached_at_epoch_ms INTEGER NOT NULL,
                    PRIMARY KEY (server_id, user_id, media_id)
                )
            """.trimIndent(),
        )
        driver.executeSql(
            "INSERT INTO CachedMediaItem (server_id, user_id, media_id, title, type, is_favorite, aggregate_version, projected_commit_id, cached_at_epoch_ms) " +
                "VALUES ('server-1', 'user-1', 'episode-1', 'Kept Episode', 'Episode', 1, 1, 1, 1)",
        )
        assertTrue(driver.hasColumn("CachedMediaItem", favoriteColumn), "前置条件：v9 schema 应已有 $favoriteColumn")
        episodeColumns.forEach { column ->
            assertFalse(driver.hasColumn("CachedMediaItem", column), "前置条件：v9 schema 不该有 $column")
        }

        driver.ensureCacheSchemaMaintenance()

        episodeColumns.forEach { column ->
            assertTrue(driver.hasColumn("CachedMediaItem", column), "$column must be added in place")
        }
        assertEquals(1L, driver.rowCount("CachedMediaItem"), "补列不得丢弃已缓存的行")
        assertEquals("Kept Episode", driver.singleString("SELECT title FROM CachedMediaItem"))
        assertEquals(
            1L,
            driver.rowCount("CachedMediaItem WHERE is_favorite = 1"),
            "既有列的值必须原样保留",
        )
        assertEquals(
            1L,
            driver.rowCount("CachedMediaItem WHERE series_id IS NULL AND season_number IS NULL"),
            "补出的集归属列对旧行必须是 NULL（合法值，非损坏）",
        )
    }

    private fun SqlDriver.singleString(sql: String): String? = executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            cursor.next().value
            QueryResult.Value(cursor.getString(0))
        },
        parameters = 0,
        binders = null,
    ).value

    private fun SqlDriver.singleLong(sql: String): Long? = executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            cursor.next().value
            QueryResult.Value(cursor.getLong(0))
        },
        parameters = 0,
        binders = null,
    ).value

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

    private fun SqlDriver.columnIsNotNull(table: String, column: String): Boolean = executeQuery(
        identifier = null,
        sql = "PRAGMA table_info($table)",
        mapper = { cursor ->
            var notNull = false
            while (cursor.next().value) {
                if (cursor.getString(1) == column) notNull = cursor.getLong(3) == 1L
            }
            QueryResult.Value(notNull)
        },
        parameters = 0,
        binders = null,
    ).value

    private fun SqlDriver.primaryKeyColumns(table: String): List<String> = executeQuery(
        identifier = null,
        sql = "PRAGMA table_info($table)",
        mapper = { cursor ->
            val columns = mutableListOf<Pair<Long, String>>()
            while (cursor.next().value) {
                val pk = cursor.getLong(5) ?: 0L
                if (pk > 0L) columns += pk to (cursor.getString(1) ?: "")
            }
            QueryResult.Value(columns.sortedBy { it.first }.map { it.second })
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

        /** ADR-0052 Decision 1 补的四列。 */
        val watchedColumns = listOf(
            "watched_status",
            "playback_position_ms",
            "playback_duration_ms",
            "last_played_epoch_ms",
        )

        /** ADR-0053 Decision 1 补的一列。 */
        const val favoriteColumn = "is_favorite"

        /** ADR-0054 Decision 1 补的四列（集归属）。 */
        val episodeColumns = listOf(
            "series_id",
            "series_title",
            "season_number",
            "episode_number",
        )
    }
}
