package me.paxton.yanamix.data.cache

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import me.paxton.yanamix.data.media.fingerprint
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel

class DesktopCacheMigrationTest {
    @Test
    fun newDatabaseCreatesCurrentSchemaAndRecordsVersion() {
        val database = createTempDirectory("yanamix-cache-create").resolve("yanamix_cache.db")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")

        initializeDesktopCacheSchema(driver, databaseExisted = false)

        assertEquals(17L, driver.singleLong("PRAGMA user_version"))
        assertTrue(driver.tableColumns("CachedMediaUserState").contains("unplayed_item_count"))
        assertTrue(driver.tableColumns("PendingOperation").contains("response_received_at_epoch_ms"))
        assertEquals(cacheTableNames, driver.tableNames())
        // CT.3b（G1）：新库自带 commit_id 单列非唯一索引——index_info 只有 commit_id 一列，
        // index_list 上非唯一、非 partial。
        assertEquals(listOf(IndexedColumn(0, "commit_id")), driver.indexColumns(CONTRIBUTION_COMMIT_INDEX_NAME))
        driver.assertCommitIndexShape()
        assertEquals(
            listOf(
                IndexedColumn(0, "server_id"),
                IndexedColumn(1, "user_id"),
                IndexedColumn(2, "cache_key"),
                IndexedColumn(3, "position"),
                IndexedColumn(4, "media_id"),
            ),
            driver.indexColumns(QUERY_RESULT_SCOPE_KEY_POS_INDEX_NAME),
        )
        assertEquals(
            listOf(
                IndexedColumn(0, "server_id"),
                IndexedColumn(1, "user_id"),
                IndexedColumn(2, "source_key"),
                IndexedColumn(3, "owner_kind"),
                IndexedColumn(4, "owner_id"),
            ),
            driver.indexColumns(MEDIA_IMAGE_SCOPE_SOURCE_INDEX_NAME),
        )
        assertEquals(
            listOf(
                IndexedColumn(0, "state"),
                IndexedColumn(1, "id"),
            ),
            driver.indexColumns(PENDING_OPERATION_STATE_ID_INDEX_NAME),
        )
        assertEquals(
            listOf(
                IndexedColumn(0, "coalesce_key"),
                IndexedColumn(1, "id"),
            ),
            driver.indexColumns(PENDING_OPERATION_COALESCE_ID_INDEX_NAME),
        )
        driver.close()
    }

    @Test
    fun legacyVersionOneDatabaseMigratesToCurrentSchemaAndClearsCache() {
        val baseline = java.io.File("src/commonMain/sqldelight/databases/1.db").toPath()
        val database = createTempDirectory("yanamix-cache-migration").resolve("yanamix_cache.db")
        Files.copy(baseline, database)
        val driver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        driver.execute(
            null,
            """
                INSERT INTO CachedMediaUserState (
                    server_id, user_id, media_id, is_favorite, cached_at_epoch_ms
                ) VALUES ('server-1', 'user-1', 'season-1', 1, 1)
            """.trimIndent(),
            0,
            null,
        )
        assertEquals(1L, driver.singleLong("SELECT COUNT(*) FROM CachedMediaUserState"))

        initializeDesktopCacheSchema(driver, databaseExisted = true)

        assertEquals(17L, driver.singleLong("PRAGMA user_version"))
        assertTrue(driver.tableColumns("CachedMediaUserState").contains("unplayed_item_count"))
        assertTrue(driver.tableColumns("PendingOperation").contains("response_received_at_epoch_ms"))
        assertEquals(0L, driver.singleLong("SELECT COUNT(*) FROM CachedMediaUserState"))
        assertEquals(cacheTableNames, driver.tableNames())
        driver.close()
    }

    @Test
    fun versionFiveMigrationPreservesMembersAndPendingIntents() {
        val database = createTempDirectory("p5h-membership-migration").resolve("cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        val driver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        try {
            YanamixCache.Schema.migrate(driver, 1L, 5L)
            driver.execute(null, "PRAGMA user_version = 5", 0, null)
            driver.execute(null,
                "INSERT INTO CachedMediaLibraryMembership(server_id, user_id, library_id, media_id) VALUES ('s', 'u', 'l', 'm')", 0, null)
            driver.execute(null, """
                INSERT INTO PendingOperation(server_id, user_id, entity_id, op_kind, payload, coalesce_key,
                    state, created_at_epoch_ms, updated_at_epoch_ms, attempt_count)
                VALUES ('s', 'u', 'm', 'SetFavorite', 'true', 'fixture-coalesce', 'Pending', 100, 200, 3)
            """.trimIndent(), 0, null)
            val pendingId = driver.singleLong("SELECT id FROM PendingOperation")

            initializeDesktopCacheSchema(driver, databaseExisted = true)

            assertEquals(17L, driver.singleLong("PRAGMA user_version"))
            assertEquals(1L, driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
            assertEquals(0L, driver.singleLong("SELECT local_intent FROM CachedMediaLibraryMembership"))
            assertEquals(1L, driver.singleLong("SELECT COUNT(*) FROM PendingOperation WHERE server_id='s' AND user_id='u' AND entity_id='m' AND payload='true'"))
            assertEquals(pendingId, driver.singleLong("SELECT id FROM PendingOperation"))
            assertEquals(100L, driver.singleLong("SELECT created_at_epoch_ms FROM PendingOperation"))
            assertEquals(200L, driver.singleLong("SELECT updated_at_epoch_ms FROM PendingOperation"))
            assertEquals(3L, driver.singleLong("SELECT attempt_count FROM PendingOperation"))
        } finally {
            driver.close()
        }
    }

    @Test
    fun versionSixMigrationAddsLocalOwnershipIndexWithoutChangingMembersOrIntents() {
        val database = createTempDirectory("p5h-local-index-migration").resolve("cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        val driver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        try {
            YanamixCache.Schema.migrate(driver, 1L, 6L)
            driver.execute(null, "PRAGMA user_version = 6", 0, null)
            driver.execute(null, """
                INSERT INTO CachedMediaLibraryMembership(server_id, user_id, library_id, media_id, local_intent)
                VALUES ('s', 'u', 'l', 'local', 1), ('s', 'u', 'l', 'remote', 0)
            """.trimIndent(), 0, null)
            driver.execute(null, """
                INSERT INTO PendingOperation(server_id, user_id, entity_id, op_kind, payload, coalesce_key,
                    state, created_at_epoch_ms, updated_at_epoch_ms, attempt_count)
                VALUES ('s', 'u', 'local', 'SetFavorite', 'true', 'index-migration', 'Pending', 100, 200, 3)
            """.trimIndent(), 0, null)
            val intentId = driver.singleLong("SELECT id FROM PendingOperation")
            assertEquals(0L, driver.singleLong("SELECT COUNT(*) FROM sqlite_master WHERE name='CachedMediaLibraryMembership_local_intent_idx'"))

            initializeDesktopCacheSchema(driver, databaseExisted = true)

            assertEquals(17L, driver.singleLong("PRAGMA user_version"))
            assertEquals(1L, driver.singleLong("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='CachedMediaLibraryMembership_local_intent_idx'"))
            assertEquals(2L, driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
            assertEquals(1L, driver.singleLong("SELECT local_intent FROM CachedMediaLibraryMembership WHERE media_id='local'"))
            assertEquals(0L, driver.singleLong("SELECT local_intent FROM CachedMediaLibraryMembership WHERE media_id='remote'"))
            assertEquals(intentId, driver.singleLong("SELECT id FROM PendingOperation"))
            assertEquals(1L, driver.singleLong("SELECT COUNT(*) FROM PendingOperation WHERE payload='true' AND state='Pending' AND created_at_epoch_ms=100 AND updated_at_epoch_ms=200 AND attempt_count=3"))
        } finally {
            driver.close()
        }
    }

    /**
     * P5p.1（ADR-0069 §4.10）：成员表去库迁移。同一 media 的跨库多行折叠为一行且
     * local_intent 取最大（本地声明不因迁移降级）；library_id 列消失；partial index 重建；
     * scope_library_idx 随旧表 DROP 一并消失。
     */
    @Test
    fun migrationSevenCollapsesCrossLibraryRowsAndKeepsLocalIntent() {
        val database = createTempDirectory("p5p-membership-migration").resolve("cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        val driver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        try {
            YanamixCache.Schema.migrate(driver, 1L, 7L)
            driver.execute(null, "PRAGMA user_version = 7", 0, null)
            driver.execute(null, """
                INSERT INTO CachedMediaLibraryMembership(server_id, user_id, library_id, media_id, local_intent)
                VALUES ('s', 'u', 'lib-a', 'shared', 1), ('s', 'u', 'lib-b', 'shared', 0),
                       ('s', 'u', 'lib-c', 'solo', 0)
            """.trimIndent(), 0, null)
            assertEquals(3L, driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))

            initializeDesktopCacheSchema(driver, databaseExisted = true)

            assertEquals(17L, driver.singleLong("PRAGMA user_version"))
            // 跨库两行折叠为一行，local_intent 取最大；另一 media 单行保留。
            assertEquals(2L, driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
            assertEquals(1L, driver.singleLong("SELECT local_intent FROM CachedMediaLibraryMembership WHERE media_id = 'shared'"))
            assertEquals(0L, driver.singleLong("SELECT local_intent FROM CachedMediaLibraryMembership WHERE media_id = 'solo'"))
            assertFalse(
                driver.tableColumns("CachedMediaLibraryMembership").contains("library_id"),
                "library 维度已随 P5p 移除",
            )
            assertEquals(1L, driver.singleLong("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='CachedMediaLibraryMembership_local_intent_idx'"))
            assertEquals(0L, driver.singleLong("SELECT COUNT(*) FROM sqlite_master WHERE name='CachedMediaLibraryMembership_scope_library_idx'"))
        } finally {
            driver.close()
        }
    }

    /**
     * P7.3（ADR-0070 判据 2 / §2）：CachedMediaItem 五个 legacy 用户态列删除迁移。
     * 22 个结构列逐字保留（同表列投影），五列不搬（用户态唯一真相在 CachedMediaUserState）。
     * P7.6 补：既有快照（CachedQueryResult）点名的行迁移后仍可 JOIN——.3 当时只由活库
     * canary 实证，本断言把「搬结构列 = 升级零可见变化」钉进测试。
     */
    @Test
    fun migrationEightDropsLegacyUserStateColumnsAndPreservesStructureColumns() {
        val database = createTempDirectory("p7-legacy-columns-migration").resolve("cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        val driver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        try {
            YanamixCache.Schema.migrate(driver, 1L, 8L)
            driver.execute(null, "PRAGMA user_version = 8", 0, null)
            // 种一行：五列非 NULL + 全部结构列有辨识度的值。
            driver.execute(
                null,
                """
                INSERT INTO CachedMediaItem (
                    server_id, user_id, media_id, title, type, library_id, overview,
                    runtime_ms, production_year, production_end_year, episode_count, community_rating,
                    genres, content_rating, tags,
                    watched_status, playback_position_ms, playback_duration_ms, last_played_epoch_ms,
                    is_favorite,
                    series_id, series_title, season_number, episode_number,
                    aggregate_version, projected_commit_id, cached_at_epoch_ms
                ) VALUES (
                    's', 'u', 'media-1', 'Title', 'Movie', 'lib-1', 'Overview',
                    3600000, 2020, null, 12, 7.5,
                    'Action', 'PG-13', 'space',
                    'InProgress', 60000, 3600000, 5000,
                    1,
                    null, null, null, null,
                    1, 42, 1000
                )
                """.trimIndent(),
                0,
                null,
            )
            // P7.6 补（.3 缺口）：一条既有查询快照点名 media-1——迁移后该行必须仍在，
            // 否则 readCachedItems 会判 Corrupt（快照在、行不在），升级变成回源一次。
            // JDBC execute 不接受 `;` 拼接的多语句（只执行第一条），两条分别执行。
            driver.execute(
                null,
                """
                INSERT INTO CacheMetadata (cache_key, server_id, user_id, family_key, last_refresh_epoch_ms)
                VALUES ('browse:v8:s:u:lib-1', 's', 'u', 'browse', 1)
                """.trimIndent(),
                0,
                null,
            )
            driver.execute(
                null,
                """
                INSERT INTO CachedQueryResult (cache_key, media_id, server_id, user_id, position)
                VALUES ('browse:v8:s:u:lib-1', 'media-1', 's', 'u', 0)
                """.trimIndent(),
                0,
                null,
            )

            initializeDesktopCacheSchema(driver, databaseExisted = true)

            assertEquals(17L, driver.singleLong("PRAGMA user_version"))
            // (a) P7.6 补（.3 缺口）：既有快照点名的行迁移后仍可 JOIN——「搬结构列」不得把
            // 快照变成 Corrupt（快照在、行不在 ⇒ readCachedItems 判损坏、列表页回源一次）。
            // 放在结构断言之前：no-carry 变异（删 INSERT…SELECT）下红首先落在本断言。
            assertEquals(
                1L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM CachedQueryResult q JOIN CachedMediaItem i" +
                        " ON i.server_id = q.server_id AND i.user_id = q.user_id AND i.media_id = q.media_id" +
                        " WHERE q.cache_key = 'browse:v8:s:u:lib-1'",
                ),
                "迁移后既有快照点名的行仍可 JOIN，不得因重建表而丢失",
            )
            // (b) 五列消失。
            val columns = driver.tableColumns("CachedMediaItem")
            listOf(
                "watched_status", "playback_position_ms", "playback_duration_ms",
                "last_played_epoch_ms", "is_favorite",
            ).forEach { legacy ->
                assertFalse(columns.contains(legacy), "legacy 列 $legacy 应随 P7.3 移除")
            }
            // (c) 22 个结构列值逐字保留。
            assertEquals("Title", driver.singleString("SELECT title FROM CachedMediaItem WHERE media_id = 'media-1'"))
            assertEquals(3600000L, driver.singleLong("SELECT runtime_ms FROM CachedMediaItem WHERE media_id = 'media-1'"))
            assertEquals(2020L, driver.singleLong("SELECT production_year FROM CachedMediaItem WHERE media_id = 'media-1'"))
            assertEquals(12L, driver.singleLong("SELECT episode_count FROM CachedMediaItem WHERE media_id = 'media-1'"))
            assertEquals(7.5, driver.singleDouble("SELECT community_rating FROM CachedMediaItem WHERE media_id = 'media-1'"), 1e-9)
            assertEquals(42L, driver.singleLong("SELECT projected_commit_id FROM CachedMediaItem WHERE media_id = 'media-1'"))
            assertEquals(1000L, driver.singleLong("SELECT cached_at_epoch_ms FROM CachedMediaItem WHERE media_id = 'media-1'"))
            assertEquals(1L, driver.singleLong("SELECT COUNT(*) FROM CachedMediaItem"))
        } finally {
            driver.close()
        }
    }

    /**
     * P7.5（ADR-0069 §4.10 v1.37 / ADR-0070 v1.10）：水位双列合并 + 旧基线标记行清理。
     * 只搬 metadata 列（不 COALESCE）：就绪判定只看 metadata 列，取它才保证升级前后
     * 「哪些 scope 就绪」集合逐字不变；仅 user 列有值的 scope 合并后为 NULL（未就绪，
     * 与升级前一致）。两个基线后缀行删除，无后缀活键（MembershipFetch.cacheKey）存活。
     */
    @Test
    fun migrationNineMergesWatermarkColumnsAndDropsBaselineMarkers() {
        val database = createTempDirectory("p7-watermark-merge-migration").resolve("cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        val driver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        try {
            YanamixCache.Schema.migrate(driver, 1L, 9L)
            driver.execute(null, "PRAGMA user_version = 9", 0, null)
            // 三条水位行：A 仅 metadata / B 仅 user / C 两列；last_refresh 各异。
            driver.execute(null, """
                INSERT INTO CachedMediaSyncWatermark(server_id, user_id, metadata_watermark_epoch_ms, user_watermark_epoch_ms, last_refresh_epoch_ms)
                VALUES ('s', 'a', 1000, 900, 5000),
                       ('s', 'b', NULL, 950, 5001),
                       ('s', 'c', 1100, 1050, 5002)
            """.trimIndent(), 0, null)
            // CacheMetadata：两条基线标记（应删）+ 无后缀活键 + 普通键（均应存活）。
            driver.execute(null, """
                INSERT INTO CacheMetadata(cache_key, server_id, user_id, family_key, last_refresh_epoch_ms)
                VALUES ('membership:s:a:metadata-baseline:v1', 's', 'a', 'membership', 1),
                       ('membership:s:a:user-episode-baseline:v1', 's', 'a', 'membership', 2),
                       ('membership:s:a', 's', 'a', 'membership', 3),
                       ('browse:v8:s:a:lib-1', 's', 'a', 'browse', 4)
            """.trimIndent(), 0, null)

            initializeDesktopCacheSchema(driver, databaseExisted = true)

            assertEquals(17L, driver.singleLong("PRAGMA user_version"))
            // (a) 旧双列消失、新单列在。
            val columns = driver.tableColumns("CachedMediaSyncWatermark")
            assertFalse(columns.contains("metadata_watermark_epoch_ms"), "metadata 列应随 P7.5 合并移除")
            assertFalse(columns.contains("user_watermark_epoch_ms"), "user 列应随 P7.5 合并移除")
            assertTrue(columns.contains("watermark_epoch_ms"))
            // (b) 只搬 metadata：A=1000、C=1100；B 仅 user 列 ⇒ NULL（就绪集合逐字不变）。
            assertEquals(1000L, driver.singleLong("SELECT watermark_epoch_ms FROM CachedMediaSyncWatermark WHERE user_id = 'a'"))
            assertEquals(null, driver.singleLongOrNull("SELECT watermark_epoch_ms FROM CachedMediaSyncWatermark WHERE user_id = 'b'"),
                "仅 user 列有值的 scope 合并后必须为 NULL，不得 COALESCE")
            assertEquals(1100L, driver.singleLong("SELECT watermark_epoch_ms FROM CachedMediaSyncWatermark WHERE user_id = 'c'"))
            // (c) last_refresh_epoch_ms 保留。
            assertEquals(5001L, driver.singleLong("SELECT last_refresh_epoch_ms FROM CachedMediaSyncWatermark WHERE user_id = 'b'"))
            // (d) 两条基线标记行删除。
            assertEquals(0L, driver.singleLong(
                "SELECT COUNT(*) FROM CacheMetadata WHERE cache_key LIKE '%baseline:v1'"))
            // (e) 无后缀活键与普通键存活。
            assertEquals(1L, driver.singleLong(
                "SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = 'membership:s:a'"))
            assertEquals(1L, driver.singleLong(
                "SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = 'browse:v8:s:a:lib-1'"))
        } finally {
            driver.close()
        }
    }

    /**
     * CT.3b（G1）：10→11 迁移只新增 `CachedMediaItemContribution.commit_id` 单列非唯一索引。
     *
     * CT.3b.1 补强（初版只比第一 scope 的 contribution、投影/快照只查 JOIN 行数、第二 scope 造数
     * 未查）：升级前捕获**完整业务状态**——夹具实际写入的两个 scope 全部 contribution、全部
     * `CachedMediaItem` 投影行、`CacheMetadata`、`CachedQueryResult`、`PendingOperation` 与
     * `sqlite_sequence` 的**全部行、全列值**（含 NULL，按主键定序）；升级后在新取号**之前**整组
     * 比较（迁移保数），取号之后再另存重开期望，两种状态不混用。关库重开并再次走生产初始化后，
     * 对这同一组业务状态（不只贡献/commit）再整体比较一次。原「快照点名的行仍可 JOIN」断言额外保留。
     *
     * 另保留四条结构/取号断言：版本 11、索引形状（只有 commit_id 一列、非唯一、非 partial）、
     * `sqlite_sequence` 不得被改写、存活 `MAX(commit_id)` 不变且新取号必须大于升级前已分配过的最高
     * 水位——重建 commit 表会静默复用已退休序号。
     */
    @Test
    fun migrationTenAddsContributionCommitIndexWithoutTouchingDataOrCommitSequence() {
        val database = createTempDirectory("ct3b-commit-index-migration").resolve("cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        // 取号之后的完整状态（含新号与推进后的序列）：只用于重开比较，不与迁移保数状态混用。
        lateinit var reopenedExpectation: BusinessStateSnapshot
        val driver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        try {
            // 真实历史迁移链（1.sqm–9.sqm）构造出版本 10，不手工拼表。
            YanamixCache.Schema.migrate(driver, 1L, 10L)
            driver.execute(null, "PRAGMA user_version = 10", 0, null)
            assertEquals(
                0L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = '$CONTRIBUTION_COMMIT_INDEX_NAME'",
                ),
                "前置：版本 10 的库里不得已有该索引",
            )

            val cache = YanamixCache(driver)
            val contributions = cache.cachedMediaItemContributionQueries
            val sharedCommit = cache.newCommitId()
            val otherScopeCommit = cache.newCommitId()
            // 高位 commit 先创建、再解除引用被回收：它的序号此后只留在 sqlite_sequence 里。
            val retiredHighWater = cache.newCommitId()
            insertContributionRow(
                driver, "server-a", "user-a", "media-1", "source-a", sharedCommit,
                title = "Title 1", type = "Movie", libraryId = "lib-1", overview = "overview-1",
                runtimeMs = 3_600_000, productionYear = 2020, episodeCount = 12, communityRating = 7.5,
                genres = "Action", contentRating = "PG-13", tags = "space", favoriteHint = 1,
                cachedAtEpochMs = 1000,
            )
            // 另一行只填 NOT NULL 列：全列比较里 NULL 语义原样参与，既不被全 NULL 掩盖、也不被清空掩盖。
            insertContributionRow(
                driver, "server-a", "user-a", "media-2", "source-a", sharedCommit,
                cachedAtEpochMs = 1500,
            )
            // 第二 scope：非空值与第一 scope 可辨识地不同，且带集归属列。
            insertContributionRow(
                driver, "server-b", "user-b", "media-1", "source-b", otherScopeCommit,
                sourceKind = "watchHistory", title = "Title B", type = "Episode", libraryId = "lib-b",
                overview = "overview-b", runtimeMs = 1_800_000, productionYear = 2021, productionEndYear = 2022,
                episodeCount = 6, communityRating = 8.5, genres = "Drama", contentRating = "TV-14",
                tags = "tv", favoriteHint = 0, seriesId = "series-b", seriesTitle = "Series B",
                seasonNumber = 2, episodeNumber = 3, cachedAtEpochMs = 2000,
            )
            contributions.deleteUnreferencedCommits()
            assertEquals(
                0L,
                driver.singleLong("SELECT COUNT(*) FROM CachedMediaContributionCommit WHERE commit_id = $retiredHighWater"),
                "前置：高位 commit 必须在升级前已回收",
            )

            insertProjectedRow(driver, "media-1", "Title 1", "Movie", sharedCommit, aggregateVersion = 1, cachedAt = 1000)
            insertProjectedRow(driver, "media-2", "Title 2", "Episode", otherScopeCommit, aggregateVersion = 2, cachedAt = 1001)
            driver.execute(
                null,
                "INSERT INTO CacheMetadata (cache_key, server_id, user_id, family_key, last_refresh_epoch_ms)" +
                    " VALUES ('browse:v10:server-a:user-a:lib-1', 'server-a', 'user-a', 'browse', 8765432100)",
                0,
                null,
            )
            driver.execute(
                null,
                "INSERT INTO CachedQueryResult (cache_key, media_id, server_id, user_id, position)" +
                    " VALUES ('browse:v10:server-a:user-a:lib-1', 'media-1', 'server-a', 'user-a', 5)",
                0,
                null,
            )
            driver.execute(
                null,
                "INSERT INTO PendingOperation (server_id, user_id, entity_id, op_kind, payload, coalesce_key," +
                    " state, created_at_epoch_ms, updated_at_epoch_ms, attempt_count)" +
                    " VALUES ('server-a', 'user-a', 'media-1', 'SetFavorite', '{\"favorite\":true}', 'ct3b-coalesce'," +
                    " 'Pending', 1700000000000, 1700000000001, 3)",
                0,
                null,
            )
            assertEquals(
                retiredHighWater,
                driver.singleLong("SELECT seq FROM sqlite_sequence WHERE name = 'CachedMediaContributionCommit'"),
                "前置：取号高水位应停在已回收的那个高位 commit 上",
            )
            // 升级前的完整业务状态：升级后与新取号后的重开比较都以它为基准。
            val expectedState = captureBusinessState(driver)

            initializeDesktopCacheSchema(driver, databaseExisted = true)

            // === 迁移保数：在新取号之前整组比较（不与取号后的重开期望混用）===
            assertEquals(17L, driver.singleLong("PRAGMA user_version"))
            assertEquals(listOf(IndexedColumn(0, "commit_id")), driver.indexColumns(CONTRIBUTION_COMMIT_INDEX_NAME))
            driver.assertCommitIndexShape()
            // (a) 两个 scope 的 contribution、全部投影行、CacheMetadata、CachedQueryResult、队列行、
            //     commit 集合与 sqlite_sequence：全部行、全列值（含 NULL）逐项相等。
            assertBusinessStateUnchanged(expectedState, captureBusinessState(driver), "升级 10→11 后")
            // (b) 既有查询快照点名的行迁移后仍可 JOIN（快照在、行不在是另一种故障，本迁移不得制造）。
            assertEquals(
                1L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM CachedQueryResult q JOIN CachedMediaItem i" +
                        " ON i.server_id = q.server_id AND i.user_id = q.user_id AND i.media_id = q.media_id" +
                        " WHERE q.cache_key = 'browse:v10:server-a:user-a:lib-1'",
                ),
            )
            // (c) 高水位不退：升级本身不改序列（已含在上面整组比较里），新取号必须跨过已退休的序号。
            assertEquals(
                otherScopeCommit,
                driver.singleLong("SELECT MAX(commit_id) FROM CachedMediaContributionCommit"),
                "存活的最高 commit 序号应保持不变",
            )
            val nextCommit = cache.newCommitId()
            assertTrue(
                nextCommit > retiredHighWater,
                "升级后新取号（$nextCommit）必须大于升级前已分配过的最高水位（$retiredHighWater），" +
                    "不得回退到「存活 MAX + 1」",
            )
            // 取号之后的状态另存为重开期望：序列与 commit 集合此时才含新号。
            reopenedExpectation = captureBusinessState(driver)
            assertEquals(listOf(sharedCommit, otherScopeCommit, nextCommit), reopenedExpectation.commitIds)
            assertEquals(
                retiredHighWater + 1,
                driver.singleLong("SELECT seq FROM sqlite_sequence WHERE name = 'CachedMediaContributionCommit'"),
                "取号必须把 sqlite_sequence 推进到新号（高水位只增不减）",
            )
        } finally {
            driver.close()
        }

        // 关库重开：已是最新版本时再次经生产初始化不得重复迁移；版本、索引与**同一组业务状态**
        // （不只贡献/commit）逐项不变。
        val reopened = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        try {
            initializeDesktopCacheSchema(reopened, databaseExisted = true)

            assertEquals(17L, reopened.singleLong("PRAGMA user_version"))
            assertEquals(
                1L,
                reopened.singleLong(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = '$CONTRIBUTION_COMMIT_INDEX_NAME'",
                ),
            )
            assertEquals(listOf(IndexedColumn(0, "commit_id")), reopened.indexColumns(CONTRIBUTION_COMMIT_INDEX_NAME))
            assertBusinessStateUnchanged(reopenedExpectation, captureBusinessState(reopened), "关库重开并再次生产初始化后")
        } finally {
            reopened.close()
        }
    }

    @Test
    fun migrationElevenAddsQueryResultAndImageIndexesWithoutTouchingData() {
        val database = createTempDirectory("schema-11-to-12-migration").resolve("cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        val driver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        try {
            YanamixCache.Schema.migrate(driver, 1L, 11L)
            driver.execute(null, "PRAGMA user_version = 11", 0, null)
            assertEquals(
                0L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = '$QUERY_RESULT_SCOPE_KEY_POS_INDEX_NAME'",
                ),
                "前置：版本 11 的库里不得已有 $QUERY_RESULT_SCOPE_KEY_POS_INDEX_NAME",
            )
            assertEquals(
                0L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = '$MEDIA_IMAGE_SCOPE_SOURCE_INDEX_NAME'",
                ),
                "前置：版本 11 的库里不得已有 $MEDIA_IMAGE_SCOPE_SOURCE_INDEX_NAME",
            )

            driver.execute(
                null,
                "INSERT INTO CacheMetadata (cache_key, server_id, user_id, family_key, last_refresh_epoch_ms)" +
                    " VALUES ('browse:v11:s:u:lib-1', 's', 'u', 'browse', 9001)",
                0,
                null,
            )
            driver.execute(
                null,
                "INSERT INTO CachedQueryResult (cache_key, media_id, server_id, user_id, position)" +
                    " VALUES ('browse:v11:s:u:lib-1', 'media-1', 's', 'u', 0)," +
                    " ('browse:v11:s:u:lib-1', 'media-2', 's', 'u', 1)",
                0,
                null,
            )
            driver.execute(
                null,
                "INSERT INTO CachedMediaImage (server_id, user_id, owner_kind, owner_id, source_key, source_kind, url, full_size_url, kind, cached_at_epoch_ms)" +
                    " VALUES ('s', 'u', 'Media', 'media-1', 'browse:v11:s:u:lib-1', 'browse', 'https://img/1', 'https://img/1-full', 'Primary', 9001)," +
                    " ('s', 'u', 'Library', 'lib-1', 'libraries:v11:s:u', 'libraries', 'https://img/lib', NULL, 'Primary', 9002)",
                0,
                null,
            )
            val expectedQueryResults = driver.rowsAsStrings(
                queryResultColumns,
                "CachedQueryResult",
                "cache_key, media_id, server_id, user_id",
            )
            val expectedImages = driver.rowsAsStrings(
                listOf("server_id", "user_id", "owner_kind", "owner_id", "source_key", "source_kind", "url", "full_size_url", "kind", "cached_at_epoch_ms"),
                "CachedMediaImage",
                "server_id, user_id, owner_kind, owner_id, source_key, kind",
            )

            initializeDesktopCacheSchema(driver, databaseExisted = true)

            assertEquals(17L, driver.singleLong("PRAGMA user_version"))
            assertEquals(
                listOf(
                    IndexedColumn(0, "server_id"),
                    IndexedColumn(1, "user_id"),
                    IndexedColumn(2, "cache_key"),
                    IndexedColumn(3, "position"),
                    IndexedColumn(4, "media_id"),
                ),
                driver.indexColumns(QUERY_RESULT_SCOPE_KEY_POS_INDEX_NAME),
            )
            val qrIndex = driver.tableIndexes("CachedQueryResult")
                .singleOrNull { it.name == QUERY_RESULT_SCOPE_KEY_POS_INDEX_NAME }
                ?: error("CachedQueryResult 上缺少 $QUERY_RESULT_SCOPE_KEY_POS_INDEX_NAME")
            assertFalse(qrIndex.unique)
            assertFalse(qrIndex.partial)

            assertEquals(
                listOf(
                    IndexedColumn(0, "server_id"),
                    IndexedColumn(1, "user_id"),
                    IndexedColumn(2, "source_key"),
                    IndexedColumn(3, "owner_kind"),
                    IndexedColumn(4, "owner_id"),
                ),
                driver.indexColumns(MEDIA_IMAGE_SCOPE_SOURCE_INDEX_NAME),
            )
            val imgIndex = driver.tableIndexes("CachedMediaImage")
                .singleOrNull { it.name == MEDIA_IMAGE_SCOPE_SOURCE_INDEX_NAME }
                ?: error("CachedMediaImage 上缺少 $MEDIA_IMAGE_SCOPE_SOURCE_INDEX_NAME")
            assertFalse(imgIndex.unique)
            assertFalse(imgIndex.partial)

            assertEquals(
                expectedQueryResults,
                driver.rowsAsStrings(queryResultColumns, "CachedQueryResult", "cache_key, media_id, server_id, user_id"),
            )
            assertEquals(
                expectedImages,
                driver.rowsAsStrings(
                    listOf("server_id", "user_id", "owner_kind", "owner_id", "source_key", "source_kind", "url", "full_size_url", "kind", "cached_at_epoch_ms"),
                    "CachedMediaImage",
                    "server_id, user_id, owner_kind, owner_id, source_key, kind",
                ),
            )
        } finally {
            driver.close()
        }
    }

    /**
     * 14→15 迁移：按行所属 `(server_id, user_id)` 精确删除历史非快照写入残留的
     * `membership:<server_id>:<user_id>:user` 与 `detail-episodes:<server_id>:<user_id>:<seriesId>` 行
     * （同时覆盖 `CachedQueryResult` 与 `CacheMetadata`），保留普通查询快照、无额外 `:user` 后缀的
     * `membership:<server>:<user>`（包括 `user_id = 'user'` 时的 `membership:server-1:user`）
     * 以及不匹配当前行 scope 前缀的键。
     */
    @Test
    fun migrationFourteenPurgesLegacyNonSnapshotQueryResultsAndMetadata() {
        val database = createTempDirectory("gc-root-unpin-migration-14").resolve("cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        val driver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        try {
            YanamixCache.Schema.migrate(driver, 1L, 14L)
            driver.execute(null, "PRAGMA user_version = 14", 0, null)

            driver.execute(
                null,
                """
                INSERT INTO CachedQueryResult (cache_key, media_id, server_id, user_id, position)
                VALUES ('membership:server-1:user-1:user', 'media-pinned-membership', 'server-1', 'user-1', 0),
                       ('membership:server-1:user:user', 'media-pinned-literal-user', 'server-1', 'user', 0),
                       ('membership:server-1:user', 'media-plain-literal-user', 'server-1', 'user', 0),
                       ('detail-episodes:server-1:user-1:series-1', 'episode-pinned-detail', 'server-1', 'user-1', 0),
                       ('detail-episodes:server-2:user-2:series-1', 'episode-other-scope-key', 'server-1', 'user-1', 0),
                       ('browse:v8:server-1:user-1:lib-1', 'media-browse', 'server-1', 'user-1', 0),
                       ('favorites:v2:server-1:user-1:', 'media-fav', 'server-1', 'user-1', 0)
                """.trimIndent(),
                0,
                null,
            )
            driver.execute(
                null,
                """
                INSERT INTO CacheMetadata (cache_key, server_id, user_id, family_key, last_refresh_epoch_ms)
                VALUES ('membership:server-1:user-1:user', 'server-1', 'user-1', 'membership:server-1:user-1:user', 100),
                       ('membership:server-1:user:user', 'server-1', 'user', 'membership:server-1:user:user', 100),
                       ('membership:server-1:user', 'server-1', 'user', 'membership', 100),
                       ('detail-episodes:server-1:user-1:series-1', 'server-1', 'user-1', 'detail-episodes:server-1:user-1:series-1', 101),
                       ('detail-episodes:server-2:user-2:series-1', 'server-1', 'user-1', 'detail-episodes:server-2:user-2:series-1', 101),
                       ('membership:server-1:user-1', 'server-1', 'user-1', 'membership', 102),
                       ('browse:v8:server-1:user-1:lib-1', 'server-1', 'user-1', 'browse', 103),
                       ('favorites:v2:server-1:user-1:', 'server-1', 'user-1', 'favorites', 104)
                """.trimIndent(),
                0,
                null,
            )

            initializeDesktopCacheSchema(driver, databaseExisted = true)

            assertEquals(17L, driver.singleLong("PRAGMA user_version"))
            assertEquals(
                0L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM CachedQueryResult WHERE cache_key = 'membership:server-1:user-1:user' AND server_id = 'server-1' AND user_id = 'user-1'",
                ),
                "升级后 membership:server-1:user-1:user 的 CachedQueryResult 行必须删除",
            )
            assertEquals(
                0L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM CachedQueryResult WHERE cache_key = 'membership:server-1:user:user' AND server_id = 'server-1' AND user_id = 'user'",
                ),
                "升级后 user_id='user' 对应的伪快照键 membership:server-1:user:user 必须删除",
            )
            assertEquals(
                1L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM CachedQueryResult WHERE cache_key = 'membership:server-1:user' AND server_id = 'server-1' AND user_id = 'user'",
                ),
                "无额外 :user 后缀、实际 user_id 为 user 的普通键 membership:server-1:user 不得被误删",
            )
            assertEquals(
                0L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM CachedQueryResult WHERE cache_key = 'detail-episodes:server-1:user-1:series-1' AND server_id = 'server-1' AND user_id = 'user-1'",
                ),
                "升级后匹配当前 scope 的 detail-episodes CachedQueryResult 行必须删除",
            )
            assertEquals(
                1L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM CachedQueryResult WHERE cache_key = 'detail-episodes:server-2:user-2:series-1' AND server_id = 'server-1' AND user_id = 'user-1'",
                ),
                "不匹配行所属 scope 前缀的 detail-episodes CachedQueryResult 键不得被误删",
            )
            assertEquals(
                0L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = 'membership:server-1:user-1:user' AND server_id = 'server-1' AND user_id = 'user-1'",
                ),
                "升级后 membership:server-1:user-1:user 的 CacheMetadata 行必须删除",
            )
            assertEquals(
                0L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = 'membership:server-1:user:user' AND server_id = 'server-1' AND user_id = 'user'",
                ),
                "升级后 user_id='user' 对应的伪快照 CacheMetadata 行必须删除",
            )
            assertEquals(
                1L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = 'membership:server-1:user' AND server_id = 'server-1' AND user_id = 'user'",
                ),
                "无额外 :user 后缀、实际 user_id 为 user 的普通 CacheMetadata 键 membership:server-1:user 不得被误删",
            )
            assertEquals(
                0L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = 'detail-episodes:server-1:user-1:series-1' AND server_id = 'server-1' AND user_id = 'user-1'",
                ),
                "升级后匹配当前 scope 的 detail-episodes CacheMetadata 行必须删除",
            )
            assertEquals(
                1L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = 'detail-episodes:server-2:user-2:series-1' AND server_id = 'server-1' AND user_id = 'user-1'",
                ),
                "不匹配行所属 scope 前缀的 detail-episodes CacheMetadata 键不得被误删",
            )
            assertEquals(
                4L,
                driver.singleLong("SELECT COUNT(*) FROM CachedQueryResult"),
                "普通 browse/favorites、非目标 scope 剧集键及普通 membership:server-1:user 必须保留",
            )
            assertEquals(
                1L,
                driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = 'membership:server-1:user-1'"),
                "无 :user 后缀的 membership 键不得被误删",
            )
            assertEquals(
                1L,
                driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = 'browse:v8:server-1:user-1:lib-1'"),
            )
            assertEquals(
                1L,
                driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = 'favorites:v2:server-1:user-1:'"),
            )
        } finally {
            driver.close()
        }
    }

    /**
     * 15→16 迁移：为 PendingOperation 增量补齐 state/coalesce 复合索引（15.sqm），
     * 不改写既有 PendingOperation 行与 sqlite_sequence，保留既有部分唯一索引与 bucket 索引。
     */
    @Test
    fun migrationFifteenAddsPendingOperationCompositeIndexesWithoutTouchingData() {
        val directory = createTempDirectory("schema-15-to-16-pending-op-indexes")
        val database = directory.resolve("yanamix_cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        val expectedPendingOps: List<List<String?>>
        val expectedSequences: List<List<String?>>
        try {
            JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}").use { setup ->
                YanamixCache.Schema.migrate(setup, 1L, 15L)
                setup.execute(null, "PRAGMA user_version = 15", 0, null)
                assertEquals(
                    0L,
                    setup.singleLong(
                        "SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = '$PENDING_OPERATION_STATE_ID_INDEX_NAME'",
                    ),
                    "前置：版本 15 的库里不得已有 $PENDING_OPERATION_STATE_ID_INDEX_NAME",
                )
                assertEquals(
                    0L,
                    setup.singleLong(
                        "SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = '$PENDING_OPERATION_COALESCE_ID_INDEX_NAME'",
                    ),
                    "前置：版本 15 的库里不得已有 $PENDING_OPERATION_COALESCE_ID_INDEX_NAME",
                )

                setup.execute(
                    null,
                    """
                    INSERT INTO PendingOperation (
                        server_id, user_id, entity_id, op_kind, payload, coalesce_key, state,
                        created_at_epoch_ms, updated_at_epoch_ms, attempt_count,
                        next_attempt_at_epoch_ms, response_received_at_epoch_ms,
                        last_error_kind, last_error_detail
                    ) VALUES
                        ('s1', 'u1', 'm1', 'SetFavorite', 'true', 's1:u1:m1:SetFavorite', 'Pending', 1000, 1001, 0, NULL, NULL, NULL, NULL),
                        ('s1', 'u1', 'm2', 'SetProgress', '{"positionMs":5000}', 's1:u1:m2:SetProgress', 'InFlight', 1002, 1003, 1, NULL, NULL, NULL, NULL),
                        ('s1', 'u1', 'm2', 'SetProgress', '{"positionMs":9000}', 's1:u1:m2:SetProgress', 'Pending', 1004, 1005, 0, NULL, NULL, NULL, NULL),
                        ('s1', 'u1', 'm3', 'SetWatched', 'Watched', 's1:u1:m3:SetWatched', 'Failed', 1006, 1007, 3, 2000, 1007, 'Network', 'timeout')
                    """.trimIndent(),
                    0,
                    null,
                )
                expectedPendingOps = setup.rowsAsStrings(pendingOperationColumns, "PendingOperation", "id")
                expectedSequences = setup.rowsAsStrings(sequenceColumns, "sqlite_sequence", "name")
            }

            val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), recordingLogger())
            try {
                assertIs<SerializedWriteSqliteDriver>(driver)
                assertEquals(17L, driver.singleLong("PRAGMA user_version"))
                assertEquals("ok", driver.singleString("PRAGMA integrity_check"))

                assertEquals(
                    listOf(
                        IndexedColumn(0, "state"),
                        IndexedColumn(1, "id"),
                    ),
                    driver.indexColumns(PENDING_OPERATION_STATE_ID_INDEX_NAME),
                )
                assertEquals(
                    listOf(
                        IndexedColumn(0, "coalesce_key"),
                        IndexedColumn(1, "id"),
                    ),
                    driver.indexColumns(PENDING_OPERATION_COALESCE_ID_INDEX_NAME),
                )

                val indexes = driver.tableIndexes("PendingOperation").associateBy { it.name }
                val stateIdx = indexes[PENDING_OPERATION_STATE_ID_INDEX_NAME]
                    ?: error("PendingOperation 上缺少 $PENDING_OPERATION_STATE_ID_INDEX_NAME")
                assertFalse(stateIdx.unique)
                assertFalse(stateIdx.partial)

                val coalesceIdx = indexes[PENDING_OPERATION_COALESCE_ID_INDEX_NAME]
                    ?: error("PendingOperation 上缺少 $PENDING_OPERATION_COALESCE_ID_INDEX_NAME")
                assertFalse(coalesceIdx.unique)
                assertFalse(coalesceIdx.partial)

                val partialUniqueIdx = indexes["PendingOperation_pending_coalesce_idx"]
                    ?: error("PendingOperation 上缺少既有的 PendingOperation_pending_coalesce_idx")
                assertTrue(partialUniqueIdx.unique)
                assertTrue(partialUniqueIdx.partial)

                val bucketIdx = indexes["PendingOperation_bucket_idx"]
                    ?: error("PendingOperation 上缺少既有的 PendingOperation_bucket_idx")
                assertFalse(bucketIdx.unique)
                assertFalse(bucketIdx.partial)

                assertEquals(
                    expectedPendingOps,
                    driver.rowsAsStrings(pendingOperationColumns, "PendingOperation", "id"),
                    "升级 15→16 不得丢失或改写既有 PendingOperation 行",
                )
                assertEquals(
                    expectedSequences,
                    driver.rowsAsStrings(sequenceColumns, "sqlite_sequence", "name"),
                    "升级 15→16 不得改写 sqlite_sequence",
                )
            } finally {
                driver.close()
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    /**
     * 16→17 迁移：新增 PendingOperationWatermark 持久化确认水位表（16.sqm），
     * 不改写既有 PendingOperation 行与 sqlite_sequence，且升级后支持单调写入与跨重开保留。
     */
    @Test
    fun migrationSixteenAddsPendingOperationWatermarkWithoutTouchingExistingData() {
        val directory = createTempDirectory("schema-16-to-17-pending-op-watermark")
        val database = directory.resolve("yanamix_cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        val expectedPendingOps: List<List<String?>>
        val expectedSequences: List<List<String?>>
        try {
            JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}").use { setup ->
                YanamixCache.Schema.migrate(setup, 1L, 16L)
                setup.execute(null, "PRAGMA user_version = 16", 0, null)
                assertEquals(
                    0L,
                    setup.singleLong(
                        "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'PendingOperationWatermark'",
                    ),
                    "前置：版本 16 的库里不得已有 PendingOperationWatermark 表",
                )
                setup.execute(
                    null,
                    """
                    INSERT INTO PendingOperation (
                        server_id, user_id, entity_id, op_kind, payload, coalesce_key, state,
                        created_at_epoch_ms, updated_at_epoch_ms, attempt_count,
                        next_attempt_at_epoch_ms, response_received_at_epoch_ms,
                        last_error_kind, last_error_detail
                    ) VALUES
                        ('s1', 'u1', 'm1', 'SetWatched', 'Watched', 's1:u1:m1:SetWatched', 'Failed', 1000, 1001, 1, NULL, 1001, 'ResponseFailure', '500'),
                        ('s1', 'u1', 'm2', 'SetFavorite', 'true', 's1:u1:m2:SetFavorite', 'Pending', 1002, 1003, 0, NULL, NULL, NULL, NULL)
                    """.trimIndent(),
                    0,
                    null,
                )
                expectedPendingOps = setup.rowsAsStrings(pendingOperationColumns, "PendingOperation", "id")
                expectedSequences = setup.rowsAsStrings(sequenceColumns, "sqlite_sequence", "name")
            }

            val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), recordingLogger())
            try {
                assertIs<SerializedWriteSqliteDriver>(driver)
                assertEquals(17L, driver.singleLong("PRAGMA user_version"))
                assertEquals("ok", driver.singleString("PRAGMA integrity_check"))
                assertEquals(cacheTableNames, driver.tableNames())
                assertEquals(
                    setOf("server_id", "user_id", "entity_id", "max_confirmed_playback_or_watched_id"),
                    driver.tableColumns("PendingOperationWatermark"),
                )
                assertEquals(
                    expectedPendingOps,
                    driver.rowsAsStrings(pendingOperationColumns, "PendingOperation", "id"),
                    "升级 16→17 不得丢失或改写既有 PendingOperation 行",
                )
                assertEquals(
                    expectedSequences,
                    driver.rowsAsStrings(sequenceColumns, "sqlite_sequence", "name"),
                    "升级 16→17 不得改写 sqlite_sequence",
                )

                val cache = YanamixCache(driver)
                cache.pendingOperationWatermarkQueries.upsertMaxConfirmedPlaybackOrWatchedId("s1", "u1", "m1", 42L)
                // Monotonic upsert must never lower an existing watermark.
                cache.pendingOperationWatermarkQueries.upsertMaxConfirmedPlaybackOrWatchedId("s1", "u1", "m1", 10L)
                assertEquals(
                    42L,
                    cache.pendingOperationWatermarkQueries
                        .selectMaxConfirmedPlaybackOrWatchedId("s1", "u1", "m1")
                        .executeAsOneOrNull(),
                )
                cache.pendingOperationWatermarkQueries.upsertMaxConfirmedPlaybackOrWatchedId("s1", "u1", "m1", 99L)
                assertEquals(
                    99L,
                    cache.pendingOperationWatermarkQueries
                        .selectMaxConfirmedPlaybackOrWatchedId("s1", "u1", "m1")
                        .executeAsOneOrNull(),
                )
            } finally {
                driver.close()
            }

            // Reopen database and verify durable watermark persists across restart.
            val reopened = createDesktopCacheDriver(directory.toAbsolutePath().toString(), recordingLogger())
            try {
                assertEquals(17L, reopened.singleLong("PRAGMA user_version"))
                val cache = YanamixCache(reopened)
                assertEquals(
                    99L,
                    cache.pendingOperationWatermarkQueries
                        .selectMaxConfirmedPlaybackOrWatchedId("s1", "u1", "m1")
                        .executeAsOneOrNull(),
                )
            } finally {
                reopened.close()
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    /**
     * T14a（DB.1）：新库走**生产工厂函数**建库。除 schema 结果外还钉住驱动类型——
     * 生产装配若退回 `JdbcSqliteDriver`，本断言先红。
     *
     * DB.2 追加：生产装配开 WAL，且 `journal_size_limit` 连接属性真的落到了业务连接上。
     */
    @Test
    fun productionFactoryCreatesCurrentSchemaForNewDatabase() {
        val directory = createTempDirectory("db1-new-database")
        val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), recordingLogger())
        try {
            assertIs<SerializedWriteSqliteDriver>(driver)

            assertEquals(17L, driver.singleLong("PRAGMA user_version"))
            assertTrue(driver.tableColumns("CachedMediaUserState").contains("unplayed_item_count"))
            assertTrue(driver.tableColumns("PendingOperation").contains("response_received_at_epoch_ms"))
            assertEquals(cacheTableNames, driver.tableNames())
            assertEquals(
                DESKTOP_CACHE_JOURNAL_SIZE_LIMIT_BYTES,
                driver.singleLong("PRAGMA journal_size_limit"),
                "生产装配必须把 journal_size_limit 连接属性下发给业务连接",
            )
            assertEquals("wal", externalJournalMode(directory), "生产建的新库必须以 WAL 运行")
        } finally {
            driver.close()
        }
    }

    /** T14b（DB.1）：`1.db` 旧库经生产工厂迁移到当前版本，结果与旧驱动一致。DB.2 追加：迁移后处于 WAL。 */
    @Test
    fun productionFactoryMigratesLegacyVersionOneDatabase() {
        val directory = createTempDirectory("db1-legacy-migration")
        val database = directory.resolve("yanamix_cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), recordingLogger())
        try {
            assertIs<SerializedWriteSqliteDriver>(driver)

            assertEquals(17L, driver.singleLong("PRAGMA user_version"))
            assertTrue(driver.tableColumns("CachedMediaUserState").contains("unplayed_item_count"))
            assertTrue(driver.tableColumns("PendingOperation").contains("response_received_at_epoch_ms"))
            assertEquals(cacheTableNames, driver.tableNames())
            // CT.3b（G1）：生产工厂打开的旧库经真实迁移链后必须带上新索引（迁移接线的生产路径证据）。
            assertEquals(listOf(IndexedColumn(0, "commit_id")), driver.indexColumns(CONTRIBUTION_COMMIT_INDEX_NAME))
            driver.assertCommitIndexShape()
            // 迁移按既有语义清空缓存表；本断言只钉「迁移确实跑过」，不清空即说明走的是新库分支。
            assertEquals(0L, driver.singleLong("SELECT COUNT(*) FROM CachedMediaUserState"))
            assertEquals("wal", externalJournalMode(directory), "旧回滚日志库经工厂打开后必须切到 WAL")
        } finally {
            driver.close()
        }
    }

    /**
     * 10 → 13 迁移（含 12.sqm 新增 CachedMediaDetailRef）与惰性回填等价性测试：
     * 升级包含有效、版本不匹配、以及损坏 JSON 的 CachedMediaDetail 的 schema-10 数据库后，
     * 首次写入列表触发按 scope 反连接回填，仅对有效且版本匹配的详情写入 CachedMediaDetailRef，
     * 对损坏详情记录 Warning 且不保护，GC 保护结果与改造前完全等价。
     */
    @Test
    fun migrationFromSchemaTenBackfillsDetailRefsWithExactGcProtectionEquivalence() {
        val database = createTempDirectory("detail-ref-schema10-migration").resolve("cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        val driver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        try {
            YanamixCache.Schema.migrate(driver, 1L, 10L)
            driver.execute(null, "PRAGMA user_version = 10", 0, null)
            assertEquals(
                0L,
                driver.singleLong("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'CachedMediaDetailRef'"),
                "前置：schema 10 不应包含 CachedMediaDetailRef 表",
            )

            val scope = CacheScope(me.paxton.yanamix.domain.id.ServerId("server-m"), me.paxton.yanamix.domain.id.UserId("user-m"))
            val validPayload = cachedMediaJson.encodeToString(
                CachedMediaDetailPayload(
                    title = "Valid Series",
                    type = "Series",
                    seriesId = "parent-series-ref",
                    seasons = listOf(SeasonPayload(id = "season-valid", title = "Season 1")),
                    episodes = listOf(
                        EpisodePayload(id = "ep-valid-1", title = "Ep 1"),
                        EpisodePayload(id = "ep-valid-2", title = "Ep 2"),
                    ),
                ),
            )
            val staleVersionPayload = cachedMediaJson.encodeToString(
                CachedMediaDetailPayload(
                    title = "Old Version Series",
                    type = "Series",
                    episodes = listOf(EpisodePayload(id = "ep-stale-version", title = "Stale Ep")),
                ),
            )
            driver.execute(
                null,
                "INSERT INTO CachedMediaDetail (server_id, user_id, media_id, payload, payload_version, cached_at_epoch_ms) VALUES (?, ?, ?, ?, ?, ?)",
                6,
            ) {
                bindString(0, scope.serverId.value)
                bindString(1, scope.userId.value)
                bindString(2, "detail-valid")
                bindString(3, validPayload)
                bindLong(4, CachedMediaDetailPayload.VERSION)
                bindLong(5, 1_000L)
            }
            driver.execute(
                null,
                "INSERT INTO CachedMediaDetail (server_id, user_id, media_id, payload, payload_version, cached_at_epoch_ms) VALUES (?, ?, ?, ?, ?, ?)",
                6,
            ) {
                bindString(0, scope.serverId.value)
                bindString(1, scope.userId.value)
                bindString(2, "detail-stale-version")
                bindString(3, staleVersionPayload)
                bindLong(4, CachedMediaDetailPayload.VERSION - 1L)
                bindLong(5, 1_000L)
            }
            driver.execute(
                null,
                "INSERT INTO CachedMediaDetail (server_id, user_id, media_id, payload, payload_version, cached_at_epoch_ms) VALUES (?, ?, ?, ?, ?, ?)",
                6,
            ) {
                bindString(0, scope.serverId.value)
                bindString(1, scope.userId.value)
                bindString(2, "detail-corrupt")
                bindString(3, "{not-valid-json")
                bindLong(4, CachedMediaDetailPayload.VERSION)
                bindLong(5, 1_000L)
            }

            // Seed CachedMediaItem / Contribution / UserState for every candidate ID plus an unreferenced garbage ID.
            driver.execute(null, "INSERT INTO CachedMediaContributionCommit(commit_id) VALUES (1)", 0, null)
            val allCandidateIds = listOf(
                "detail-valid",
                "parent-series-ref",
                "season-valid",
                "ep-valid-1",
                "ep-valid-2",
                "detail-stale-version",
                "ep-stale-version",
                "detail-corrupt",
                "garbage-unreferenced",
            )
            allCandidateIds.forEach { mediaId ->
                driver.execute(
                    null,
                    "INSERT INTO CachedMediaItem (server_id, user_id, media_id, title, type, aggregate_version, projected_commit_id, cached_at_epoch_ms) " +
                        "VALUES ('${scope.serverId.value}', '${scope.userId.value}', '$mediaId', 'Title $mediaId', 'Movie', 1, 1, 1000)",
                    0,
                    null,
                )
                driver.execute(
                    null,
                    "INSERT INTO CachedMediaItemContribution (server_id, user_id, media_id, source_key, source_kind, commit_id, title, type, cached_at_epoch_ms) " +
                        "VALUES ('${scope.serverId.value}', '${scope.userId.value}', '$mediaId', 'old-source', 'Browse', 1, 'Title $mediaId', 'Movie', 1000)",
                    0,
                    null,
                )
                driver.execute(
                    null,
                    "INSERT INTO CachedMediaUserState (server_id, user_id, media_id, watched_status, is_favorite, cached_at_epoch_ms) " +
                        "VALUES ('${scope.serverId.value}', '${scope.userId.value}', '$mediaId', 'Unwatched', 0, 1000)",
                    0,
                    null,
                )
            }

            initializeDesktopCacheSchema(driver, databaseExisted = true)

            assertEquals(17L, driver.singleLong("PRAGMA user_version"))
            assertEquals(
                listOf(
                    IndexedColumn(0, "server_id"),
                    IndexedColumn(1, "user_id"),
                    IndexedColumn(2, "payload_version"),
                    IndexedColumn(3, "ref_media_id"),
                ),
                driver.indexColumns("CachedMediaDetailRef_scope_version_ref_idx"),
            )
            assertEquals(3L, driver.singleLong("SELECT COUNT(*) FROM CachedMediaDetail"), "迁移不得丢失既有详情行")
            assertEquals(0L, driver.singleLong("SELECT COUNT(*) FROM CachedMediaDetailRef"), "迁移本身不解码 JSON，由惰性回填补齐")

            val warnings = mutableListOf<String>()
            val logger = object : AppLogger {
                override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                    if (level == LogLevel.Warning) warnings += message
                }
            }
            val cache = YanamixCache(driver)
            val sqlCacheLifecycle = SqlCacheLifecycle(cache)
            val commits = me.paxton.yanamix.data.media.MediaCacheCommitPipeline(
                sqlCacheLifecycle = sqlCacheLifecycle,
                inFlightCoordinator = me.paxton.yanamix.data.media.CacheInFlightCoordinator(),
                monotonicClock = { 0L },
                logger = logger,
                readSession = { null },
            )
            val writes = me.paxton.yanamix.data.media.MediaCacheWrites(
                sqlCacheLifecycle = sqlCacheLifecycle,
                sharedScopeMediaGc = me.paxton.yanamix.data.media.SharedScopeMediaGc(driver),
                clock = { 2_000L },
                logger = logger,
                commits = commits,
                readSession = { null },
            )

            writes.writeCachedItems(
                scope = scope,
                cacheKey = "browse:v8:${scope.serverId.value}:${scope.userId.value}:lib-1",
                items = listOf(
                    me.paxton.yanamix.domain.media.MediaItem(
                        ref = me.paxton.yanamix.domain.id.MediaRef(scope.serverId, me.paxton.yanamix.domain.id.MediaId("browse-live")),
                        title = "Browse Live",
                        type = me.paxton.yanamix.domain.media.MediaType.Movie,
                        isFavorite = false,
                    ),
                ),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 2_000L,
                replaceSnapshot = true,
            )
            // Cold-start writeCachedItems skips root loads and GC; full-scope runScopeMediaGc backfills detail refs and sweeps pre-existing orphans.
            writes.timingTransaction(null) {
                writes.runScopeMediaGc(scope)
            }

            val expectedProtected = setOf("detail-valid", "parent-series-ref", "season-valid", "ep-valid-1", "ep-valid-2")
            assertEquals(
                expectedProtected,
                cache.cachedMediaDetailRefQueries
                    .selectDistinctRefMediaIdsByScopeAndVersion(
                        scope.serverId.value,
                        scope.userId.value,
                        CachedMediaDetailPayload.VERSION,
                    )
                    .executeAsList()
                    .toSet(),
                "回填后的受保护集合必须仅包含有效且版本匹配的详情引用",
            )
            assertTrue(
                warnings.any { it.contains("detail-corrupt") },
                "损坏的详情 payload 必须按既有行为记 Warning: $warnings",
            )

            val expectedSurviving = expectedProtected + "browse-live"
            listOf("CachedMediaItem", "CachedMediaItemContribution", "CachedMediaUserState").forEach { table ->
                val actual = driver.rowsAsStrings(listOf("media_id"), table, "media_id").mapNotNull { it.single() }.toSet()
                assertEquals(
                    expectedSurviving,
                    actual,
                    "$table 的 GC 保护结果必须与迁移前严格等价（版本不匹配、损坏详情及垃圾条目均被回收）",
                )
            }
        } finally {
            driver.close()
        }
    }

    /**
     * 11 → 12 → 13 顺序升级（11.sqm → 12.sqm）：验证分步迁移后 user_version 为 13、
     * PRAGMA integrity_check 为 ok、PR #29 索引与 PR #36 引用表/索引全部就位且既有数据无损。
     */
    @Test
    fun sequentialUpgradeFromSchemaElevenThroughTwelveToThirteenPreservesDataAndSchemaIntegrity() {
        val database = createTempDirectory("schema-11-12-13-sequential").resolve("cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        val driver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        try {
            YanamixCache.Schema.migrate(driver, 1L, 11L)
            driver.execute(null, "PRAGMA user_version = 11", 0, null)
            assertEquals(11L, driver.singleLong("PRAGMA user_version"))
            assertEquals(
                0L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = '$QUERY_RESULT_SCOPE_KEY_POS_INDEX_NAME'",
                ),
            )
            assertEquals(
                0L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = '$MEDIA_IMAGE_SCOPE_SOURCE_INDEX_NAME'",
                ),
            )
            assertEquals(
                0L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'CachedMediaDetailRef'",
                ),
            )

            val detailPayload = cachedMediaJson.encodeToString(
                CachedMediaDetailPayload(
                    title = "Sequential Series",
                    type = "Series",
                    seasons = listOf(SeasonPayload(id = "seq-season-1", title = "Season 1")),
                    episodes = listOf(EpisodePayload(id = "seq-ep-1", title = "Episode 1")),
                ),
            )
            driver.execute(
                null,
                "INSERT INTO CacheMetadata (cache_key, server_id, user_id, family_key, last_refresh_epoch_ms)" +
                    " VALUES ('browse:v11:s-seq:u-seq:lib-1', 's-seq', 'u-seq', 'browse', 5000)",
                0,
                null,
            )
            driver.execute(
                null,
                "INSERT INTO CachedQueryResult (cache_key, media_id, server_id, user_id, position)" +
                    " VALUES ('browse:v11:s-seq:u-seq:lib-1', 'seq-movie-1', 's-seq', 'u-seq', 0)",
                0,
                null,
            )
            driver.execute(
                null,
                "INSERT INTO CachedMediaImage (server_id, user_id, owner_kind, owner_id, source_key, source_kind, url, full_size_url, kind, cached_at_epoch_ms)" +
                    " VALUES ('s-seq', 'u-seq', 'Media', 'seq-movie-1', 'browse:v11:s-seq:u-seq:lib-1', 'browse', 'https://img/seq-1', NULL, 'Primary', 5000)",
                0,
                null,
            )
            driver.execute(
                null,
                "INSERT INTO CachedMediaDetail (server_id, user_id, media_id, payload, payload_version, cached_at_epoch_ms)" +
                    " VALUES (?, ?, ?, ?, ?, ?)",
                6,
            ) {
                bindString(0, "s-seq")
                bindString(1, "u-seq")
                bindString(2, "seq-series-1")
                bindString(3, detailPayload)
                bindLong(4, CachedMediaDetailPayload.VERSION)
                bindLong(5, 5000L)
            }

            // Step 1: 11 -> 12 (11.sqm)
            YanamixCache.Schema.migrate(driver, 11L, 12L)
            driver.execute(null, "PRAGMA user_version = 12", 0, null)
            assertEquals(12L, driver.singleLong("PRAGMA user_version"))
            assertEquals("ok", driver.singleString("PRAGMA integrity_check"))
            assertEquals(
                listOf(
                    IndexedColumn(0, "server_id"),
                    IndexedColumn(1, "user_id"),
                    IndexedColumn(2, "cache_key"),
                    IndexedColumn(3, "position"),
                    IndexedColumn(4, "media_id"),
                ),
                driver.indexColumns(QUERY_RESULT_SCOPE_KEY_POS_INDEX_NAME),
            )
            assertEquals(
                listOf(
                    IndexedColumn(0, "server_id"),
                    IndexedColumn(1, "user_id"),
                    IndexedColumn(2, "source_key"),
                    IndexedColumn(3, "owner_kind"),
                    IndexedColumn(4, "owner_id"),
                ),
                driver.indexColumns(MEDIA_IMAGE_SCOPE_SOURCE_INDEX_NAME),
            )
            assertEquals(
                0L,
                driver.singleLong(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'CachedMediaDetailRef'",
                ),
                "schema 12 尚未包含 CachedMediaDetailRef 表",
            )

            // Step 2: 12 -> 13 (12.sqm via production initializer)
            initializeDesktopCacheSchema(driver, databaseExisted = true)

            assertEquals(17L, driver.singleLong("PRAGMA user_version"))
            assertEquals("ok", driver.singleString("PRAGMA integrity_check"))
            assertEquals(cacheTableNames, driver.tableNames())
            assertEquals(
                listOf(
                    IndexedColumn(0, "server_id"),
                    IndexedColumn(1, "user_id"),
                    IndexedColumn(2, "payload_version"),
                    IndexedColumn(3, "ref_media_id"),
                ),
                driver.indexColumns(DETAIL_REF_SCOPE_VERSION_REF_INDEX_NAME),
            )
            val detailRefIndex = driver.tableIndexes("CachedMediaDetailRef")
                .singleOrNull { it.name == DETAIL_REF_SCOPE_VERSION_REF_INDEX_NAME }
                ?: error("CachedMediaDetailRef 上缺少 $DETAIL_REF_SCOPE_VERSION_REF_INDEX_NAME")
            assertFalse(detailRefIndex.unique)
            assertFalse(detailRefIndex.partial)
            assertEquals(1L, driver.singleLong("SELECT COUNT(*) FROM CachedQueryResult"))
            assertEquals(1L, driver.singleLong("SELECT COUNT(*) FROM CachedMediaImage"))
            assertEquals(1L, driver.singleLong("SELECT COUNT(*) FROM CachedMediaDetail"))
            assertEquals(0L, driver.singleLong("SELECT COUNT(*) FROM CachedMediaDetailRef"))
        } finally {
            driver.close()
        }
    }

    /**
     * 存量详情惰性回填与后续写入零全量重解码验证：
     * schema 11 → 12 → 13 升级后的首次写入/GC 按 scope 惰性回填 CachedMediaDetailRef；
     * 后续再次写入/GC 时，反连接查询返回 0 行且不触发任何全量 CachedMediaDetail 读取或 JSON 重解码。
     */
    @Test
    fun upgradedDatabaseLazilyBackfillsExistingDetailRefsOnceWithoutReDecodingOnSubsequentWrites() {
        val database = createTempDirectory("detail-ref-lazy-backfill-once").resolve("cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        val rawDriver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        try {
            YanamixCache.Schema.migrate(rawDriver, 1L, 11L)
            rawDriver.execute(null, "PRAGMA user_version = 11", 0, null)
            YanamixCache.Schema.migrate(rawDriver, 11L, 12L)
            rawDriver.execute(null, "PRAGMA user_version = 12", 0, null)

            val scope = CacheScope(
                me.paxton.yanamix.domain.id.ServerId("server-backfill"),
                me.paxton.yanamix.domain.id.UserId("user-backfill"),
            )
            val series1Payload = cachedMediaJson.encodeToString(
                CachedMediaDetailPayload(
                    title = "Series One",
                    type = "Series",
                    seriesId = "parent-series-1",
                    seasons = listOf(SeasonPayload(id = "s1-season-1", title = "S1")),
                    episodes = listOf(EpisodePayload(id = "s1-ep-1", title = "E1")),
                ),
            )
            val series2Payload = cachedMediaJson.encodeToString(
                CachedMediaDetailPayload(
                    title = "Series Two",
                    type = "Series",
                    seasons = listOf(SeasonPayload(id = "s2-season-1", title = "S1")),
                    episodes = listOf(EpisodePayload(id = "s2-ep-1", title = "E1")),
                ),
            )
            listOf("series-1" to series1Payload, "series-2" to series2Payload).forEach { (id, payload) ->
                rawDriver.execute(
                    null,
                    "INSERT INTO CachedMediaDetail (server_id, user_id, media_id, payload, payload_version, cached_at_epoch_ms)" +
                        " VALUES (?, ?, ?, ?, ?, ?)",
                    6,
                ) {
                    bindString(0, scope.serverId.value)
                    bindString(1, scope.userId.value)
                    bindString(2, id)
                    bindString(3, payload)
                    bindLong(4, CachedMediaDetailPayload.VERSION)
                    bindLong(5, 1_000L)
                }
            }

            rawDriver.execute(null, "INSERT INTO CachedMediaContributionCommit(commit_id) VALUES (1)", 0, null)
            val seededIds = listOf(
                "series-1", "parent-series-1", "s1-season-1", "s1-ep-1",
                "series-2", "s2-season-1", "s2-ep-1",
                "garbage-unreferenced",
            )
            seededIds.forEach { mediaId ->
                seedMediaRowsForGc(rawDriver, scope, mediaId)
            }

            // 12 -> 13
            initializeDesktopCacheSchema(rawDriver, databaseExisted = true)
            assertEquals(17L, rawDriver.singleLong("PRAGMA user_version"))
            assertEquals(0L, rawDriver.singleLong("SELECT COUNT(*) FROM CachedMediaDetailRef"))

            val recordedQueries = mutableListOf<Pair<String, Int>>()
            val trackingDriver = object : SqlDriver by rawDriver {
                override fun <R> executeQuery(
                    identifier: Int?,
                    sql: String,
                    mapper: (app.cash.sqldelight.db.SqlCursor) -> QueryResult<R>,
                    parameters: Int,
                    binders: (app.cash.sqldelight.db.SqlPreparedStatement.() -> Unit)?,
                ): QueryResult<R> {
                    var rows = 0
                    val countingMapper: (app.cash.sqldelight.db.SqlCursor) -> QueryResult<R> = { cursor ->
                        val wrapped = object : app.cash.sqldelight.db.SqlCursor by cursor {
                            override fun next(): QueryResult<Boolean> {
                                val res = cursor.next()
                                if (res.value) rows += 1
                                return res
                            }
                        }
                        mapper(wrapped)
                    }
                    val result = rawDriver.executeQuery(identifier, sql, countingMapper, parameters, binders)
                    recordedQueries += sql.trim().replace(Regex("\\s+"), " ") to rows
                    return result
                }
            }
            val cache = YanamixCache(trackingDriver)
            val writes = newMediaCacheWrites(cache, trackingDriver, recordingLogger())
            val browseKey = "browse:v8:${scope.serverId.value}:${scope.userId.value}:lib-1"

            // First write (cold start) skips backfill/GC; runScopeMediaGc lazily backfills both pre-v13 details and sweeps pre-existing orphans.
            writes.writeCachedItems(
                scope = scope,
                cacheKey = browseKey,
                items = listOf(testMovieItem(scope, "browse-1")),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 2_000L,
                replaceSnapshot = true,
            )
            writes.timingTransaction(null) {
                writes.runScopeMediaGc(scope)
            }

            val expectedProtected = setOf(
                "series-1", "parent-series-1", "s1-season-1", "s1-ep-1",
                "series-2", "s2-season-1", "s2-ep-1",
            )
            assertEquals(
                expectedProtected,
                cache.cachedMediaDetailRefQueries
                    .selectDistinctRefMediaIdsByScopeAndVersion(
                        scope.serverId.value,
                        scope.userId.value,
                        CachedMediaDetailPayload.VERSION,
                    )
                    .executeAsList()
                    .toSet(),
            )
            val firstWriteUnindexedRows = recordedQueries
                .filter { (sql, _) -> sql.contains("FROM CachedMediaDetail") && sql.contains("NOT EXISTS") }
                .sumOf { (_, rows) -> rows }
            assertEquals(2, firstWriteUnindexedRows, "首次写入应恰好回填 2 条存量详情")
            assertEquals(
                expectedProtected + "browse-1",
                rawDriver.rowsAsStrings(listOf("media_id"), "CachedMediaItem", "media_id").mapNotNull { it.single() }.toSet(),
            )

            // Second write: anti-join returns 0 rows, zero full-scope CachedMediaDetail reads/re-decoding.
            recordedQueries.clear()
            writes.writeCachedItems(
                scope = scope,
                cacheKey = browseKey,
                items = listOf(testMovieItem(scope, "browse-2")),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 3_000L,
                replaceSnapshot = true,
            )

            val subsequentUnindexedQueries = recordedQueries.filter { (sql, _) ->
                sql.contains("FROM CachedMediaDetail") && sql.contains("NOT EXISTS")
            }
            assertTrue(subsequentUnindexedQueries.isNotEmpty(), "后续写入仍会执行单条反连接检查")
            assertEquals(
                0,
                subsequentUnindexedQueries.sumOf { (_, rows) -> rows },
                "后续写入不得再次返回已回填的存量详情进行 JSON 重解码: $subsequentUnindexedQueries",
            )
            val fullDetailSelects = recordedQueries.filter { (sql, _) ->
                Regex("""FROM\s+CachedMediaDetail\b""").containsMatchIn(sql) && !sql.contains("NOT EXISTS")
            }
            assertTrue(
                fullDetailSelects.isEmpty(),
                "后续写入不得执行任何全量 CachedMediaDetail SELECT: $fullDetailSelects",
            )
            assertEquals(
                expectedProtected + "browse-2",
                rawDriver.rowsAsStrings(listOf("media_id"), "CachedMediaItem", "media_id").mapNotNull { it.single() }.toSet(),
                "后续写入 GC 仍保护已回填的详情引用并回收已退休的 browse-1",
            )
        } finally {
            rawDriver.close()
        }
    }

    /**
     * 损坏详情处理与精确 GC 保护行为验证：
     * - 损坏 JSON 排在有效详情之前也不中断后续有效详情的回填；
     * - 损坏详情记录 Warning 且不写入 CachedMediaDetailRef；
     * - 无其他根引用的损坏详情会被 GC 回收，有查询快照根引用的损坏详情仍由查询快照保护；
     * - 后续写入不会重新解码已回填的有效详情，也不因损坏详情残留而破坏 GC。
     */
    @Test
    fun corruptDetailPayloadsAreLoggedAndSkippedWithoutBreakingGcOrValidDetailProtection() {
        val database = createTempDirectory("detail-ref-corrupt-gc").resolve("cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        val rawDriver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        try {
            YanamixCache.Schema.migrate(rawDriver, 1L, 11L)
            rawDriver.execute(null, "PRAGMA user_version = 11", 0, null)
            YanamixCache.Schema.migrate(rawDriver, 11L, 12L)
            rawDriver.execute(null, "PRAGMA user_version = 12", 0, null)

            val scope = CacheScope(
                me.paxton.yanamix.domain.id.ServerId("server-corrupt"),
                me.paxton.yanamix.domain.id.UserId("user-corrupt"),
            )
            val validPayload = cachedMediaJson.encodeToString(
                CachedMediaDetailPayload(
                    title = "Valid Series After Corrupt",
                    type = "Series",
                    seriesId = "valid-parent-series",
                    seasons = listOf(SeasonPayload(id = "valid-season", title = "S1")),
                    episodes = listOf(EpisodePayload(id = "valid-ep-1", title = "E1")),
                ),
            )
            val staleVersionPayload = cachedMediaJson.encodeToString(
                CachedMediaDetailPayload(
                    title = "Stale Version Series",
                    type = "Series",
                    episodes = listOf(EpisodePayload(id = "stale-ep-1", title = "Stale E1")),
                ),
            )
            // Lexicographically ordered so corrupt rows precede valid rows.
            val detailRows = listOf(
                Triple("a-corrupt-unreferenced", "{not-valid-json", CachedMediaDetailPayload.VERSION),
                Triple("b-corrupt-snapshot-rooted", "{also-broken", CachedMediaDetailPayload.VERSION),
                Triple("c-valid-after-corrupt", validPayload, CachedMediaDetailPayload.VERSION),
                Triple("d-stale-version", staleVersionPayload, CachedMediaDetailPayload.VERSION - 1L),
            )
            detailRows.forEach { (mediaId, payload, version) ->
                rawDriver.execute(
                    null,
                    "INSERT INTO CachedMediaDetail (server_id, user_id, media_id, payload, payload_version, cached_at_epoch_ms)" +
                        " VALUES (?, ?, ?, ?, ?, ?)",
                    6,
                ) {
                    bindString(0, scope.serverId.value)
                    bindString(1, scope.userId.value)
                    bindString(2, mediaId)
                    bindString(3, payload)
                    bindLong(4, version)
                    bindLong(5, 1_000L)
                }
            }

            rawDriver.execute(null, "INSERT INTO CachedMediaContributionCommit(commit_id) VALUES (1)", 0, null)
            listOf(
                "a-corrupt-unreferenced",
                "b-corrupt-snapshot-rooted",
                "c-valid-after-corrupt",
                "valid-parent-series",
                "valid-season",
                "valid-ep-1",
                "d-stale-version",
                "stale-ep-1",
                "garbage-unreferenced",
            ).forEach { mediaId ->
                seedMediaRowsForGc(rawDriver, scope, mediaId)
            }

            initializeDesktopCacheSchema(rawDriver, databaseExisted = true)
            assertEquals(17L, rawDriver.singleLong("PRAGMA user_version"))

            val warnings = mutableListOf<String>()
            val logger = object : AppLogger {
                override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                    if (level == LogLevel.Warning) warnings += message
                }
            }
            val cache = YanamixCache(rawDriver)
            val writes = newMediaCacheWrites(cache, rawDriver, logger)
            val browseKey = "browse:v8:${scope.serverId.value}:${scope.userId.value}:lib-1"

            // First write: b-corrupt-snapshot-rooted is in the live browse snapshot; a-corrupt-unreferenced is not.
            writes.writeCachedItems(
                scope = scope,
                cacheKey = browseKey,
                items = listOf(testMovieItem(scope, "b-corrupt-snapshot-rooted")),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 2_000L,
                replaceSnapshot = true,
            )
            writes.timingTransaction(null) {
                writes.runScopeMediaGc(scope)
            }

            assertTrue(warnings.any { it.contains("a-corrupt-unreferenced") }, "应记录未引用损坏详情 Warning: $warnings")
            assertTrue(warnings.any { it.contains("b-corrupt-snapshot-rooted") }, "应记录快照根损坏详情 Warning: $warnings")

            val expectedDetailProtected = setOf("c-valid-after-corrupt", "valid-parent-series", "valid-season", "valid-ep-1")
            assertEquals(
                expectedDetailProtected,
                cache.cachedMediaDetailRefQueries
                    .selectDistinctRefMediaIdsByScopeAndVersion(
                        scope.serverId.value,
                        scope.userId.value,
                        CachedMediaDetailPayload.VERSION,
                    )
                    .executeAsList()
                    .toSet(),
                "CachedMediaDetailRef 必须仅包含有效且版本匹配的详情引用",
            )
            // Exact GC protection behavior: valid detail refs + live browse snapshot survive;
            // unreferenced corrupt detail, stale-version detail, and garbage are collected.
            val expectedSurviving = expectedDetailProtected + "b-corrupt-snapshot-rooted"
            listOf("CachedMediaItem", "CachedMediaItemContribution", "CachedMediaUserState").forEach { table ->
                val actual = rawDriver.rowsAsStrings(listOf("media_id"), table, "media_id").mapNotNull { it.single() }.toSet()
                assertEquals(expectedSurviving, actual, "$table GC 保护结果必须精确匹配")
            }
            assertEquals(4L, rawDriver.singleLong("SELECT COUNT(*) FROM CachedMediaDetail"), "GC 不得删除 CachedMediaDetail 原行")

            // Subsequent write: valid detail is NOT returned by selectUnindexedDetailsByScopeAndVersion;
            // retiring b-corrupt-snapshot-rooted from the snapshot causes it to be collected cleanly.
            val unindexedBeforeSecondWrite = cache.cachedMediaDetailRefQueries
                .selectUnindexedDetailsByScopeAndVersion(
                    scope.serverId.value,
                    scope.userId.value,
                    CachedMediaDetailPayload.VERSION,
                )
                .executeAsList()
                .map { it.media_id }
                .toSet()
            assertEquals(
                setOf("a-corrupt-unreferenced", "b-corrupt-snapshot-rooted"),
                unindexedBeforeSecondWrite,
                "已回填的有效详情不得在后续写入中再次进入未索引集合",
            )

            writes.writeCachedItems(
                scope = scope,
                cacheKey = browseKey,
                items = listOf(testMovieItem(scope, "browse-next")),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 3_000L,
                replaceSnapshot = true,
            )
            val expectedAfterSecondWrite = expectedDetailProtected + "browse-next"
            listOf("CachedMediaItem", "CachedMediaItemContribution", "CachedMediaUserState").forEach { table ->
                val actual = rawDriver.rowsAsStrings(listOf("media_id"), table, "media_id").mapNotNull { it.single() }.toSet()
                assertEquals(
                    expectedAfterSecondWrite,
                    actual,
                    "后续写入退休 b-corrupt-snapshot-rooted 后，损坏详情必须被回收且有效详情保持受保护",
                )
            }
        } finally {
            rawDriver.close()
        }
    }

    /**
     * 新建 schema-13 库与经 11 → 12 → 13 顺序升级的库在表结构、索引结构与运行时行为上完全一致。
     */
    @Test
    fun freshSchemaThirteenDatabaseMatchesSequentiallyUpgradedElevenToTwelveToThirteenDatabase() {
        val freshDb = createTempDirectory("schema-13-fresh").resolve("cache.db")
        val upgradedDb = createTempDirectory("schema-13-upgraded").resolve("cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), upgradedDb)

        val freshDriver = JdbcSqliteDriver("jdbc:sqlite:${freshDb.toAbsolutePath()}")
        val upgradedDriver = JdbcSqliteDriver("jdbc:sqlite:${upgradedDb.toAbsolutePath()}")
        try {
            initializeDesktopCacheSchema(freshDriver, databaseExisted = false)

            YanamixCache.Schema.migrate(upgradedDriver, 1L, 11L)
            upgradedDriver.execute(null, "PRAGMA user_version = 11", 0, null)
            YanamixCache.Schema.migrate(upgradedDriver, 11L, 12L)
            upgradedDriver.execute(null, "PRAGMA user_version = 12", 0, null)
            initializeDesktopCacheSchema(upgradedDriver, databaseExisted = true)

            // 1. Version & integrity
            assertEquals(17L, freshDriver.singleLong("PRAGMA user_version"))
            assertEquals(17L, upgradedDriver.singleLong("PRAGMA user_version"))
            assertEquals("ok", freshDriver.singleString("PRAGMA integrity_check"))
            assertEquals("ok", upgradedDriver.singleString("PRAGMA integrity_check"))

            // 2. Tables & full column schemas
            val freshTables = freshDriver.tableNames()
            val upgradedTables = upgradedDriver.tableNames()
            assertEquals(freshTables, upgradedTables, "新建库与升级库的表集合必须完全一致")
            freshTables.sorted().forEach { table ->
                assertEquals(
                    freshDriver.tableColumnSchemas(table),
                    upgradedDriver.tableColumnSchemas(table),
                    "表 $table 的列定义在新建库与升级库之间必须完全一致",
                )
            }

            // 3. Explicit indexes & exact index shapes (columns, unique, partial)
            val freshIndexes = freshDriver.explicitIndexNames()
            val upgradedIndexes = upgradedDriver.explicitIndexNames()
            assertEquals(freshIndexes, upgradedIndexes, "新建库与升级库的显式索引集合必须完全一致")
            freshIndexes.forEach { indexName ->
                assertEquals(
                    freshDriver.indexColumns(indexName),
                    upgradedDriver.indexColumns(indexName),
                    "索引 $indexName 的列顺序在新建库与升级库之间必须完全一致",
                )
            }
            freshTables.sorted().forEach { table ->
                val freshExplicit = freshDriver.tableIndexes(table)
                    .filterNot { it.name.startsWith("sqlite_autoindex_") }
                    .sortedBy { it.name }
                val upgradedExplicit = upgradedDriver.tableIndexes(table)
                    .filterNot { it.name.startsWith("sqlite_autoindex_") }
                    .sortedBy { it.name }
                assertEquals(freshExplicit, upgradedExplicit, "表 $table 的索引属性在新建库与升级库之间必须完全一致")
            }

            // 4. Triggers parity (including CachedPersonDetail_after_delete_cleanup_refs)
            val freshTriggers = freshDriver.rowsAsStrings(
                listOf("name", "sql"),
                "sqlite_master WHERE type = 'trigger'",
                "name",
            )
            val upgradedTriggers = upgradedDriver.rowsAsStrings(
                listOf("name", "sql"),
                "sqlite_master WHERE type = 'trigger'",
                "name",
            )
            assertEquals(freshTriggers, upgradedTriggers, "新建库与升级库的触发器定义必须完全一致")
            assertTrue(
                freshTriggers.any { it.firstOrNull() == "CachedPersonDetail_after_delete_cleanup_refs" },
                "新建库与升级库均应包含 CachedPersonDetail_after_delete_cleanup_refs 触发器: $freshTriggers",
            )

            // 5. Behavioral consistency: identical writes, GC protection, episode materialization, and effective user state
            val freshOutcome = runBehavioralConsistencyScenario(freshDriver)
            val upgradedOutcome = runBehavioralConsistencyScenario(upgradedDriver)
            assertEquals(freshOutcome, upgradedOutcome, "新建库与升级库在写入、详情引用保护、GC、剧集派生与有效用户态查询上必须完全一致")
        } finally {
            freshDriver.close()
            upgradedDriver.close()
        }
    }

    /**
     * schema 13 → 14（13.sqm）升级后存量人物详情惰性回填、哨兵去重解码与更新重建验证：
     * - 升级后表、索引、触发器就位且不丢存量 CachedPersonDetail 行，初始 CachedPersonDetailRef 为空；
     * - 首次列表写入仅对版本匹配的存量人物行解码一次：有效作品受保护，空作品写 Indexed 哨兵，损坏行记 Warning 并写 Corrupt 哨兵，旧版本行跳过且其无引用作品被回收；
     * - 哨兵（''）与 person_id 自身均不会成为媒体根；
     * - 后续列表写入反连接返回 0 行、不重复解码空作品/损坏行、不重复刷 Warning；
     * - 损坏人物经 writeCachedPersonDetail 刷新后清除 Corrupt 哨兵并重建有效引用。
     */
    @Test
    fun upgradedSchemaThirteenToFourteenLazilyBackfillsPersonDetailRefsOnceWithSentinelsAndZeroReDecodes() {
        val database = createTempDirectory("schema-13-to-14-person-backfill").resolve("cache.db")
        Files.copy(java.io.File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        val rawDriver = JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}")
        try {
            YanamixCache.Schema.migrate(rawDriver, 1L, 13L)
            rawDriver.execute(null, "PRAGMA user_version = 13", 0, null)
            assertEquals(13L, rawDriver.singleLong("PRAGMA user_version"))
            assertEquals(
                0L,
                rawDriver.singleLong("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'CachedPersonDetailRef'"),
            )

            val scope = CacheScope(
                me.paxton.yanamix.domain.id.ServerId("server-person-13"),
                me.paxton.yanamix.domain.id.UserId("user-person-13"),
            )
            val validPersonPayload = cachedMediaJson.encodeToString(
                CachedPersonDetailPayload(
                    name = "Valid Actor",
                    movies = listOf(PersonWorkPayload(mediaId = "person-movie-1", title = "Movie 1", type = "Movie")),
                    series = listOf(PersonWorkPayload(mediaId = "person-series-1", title = "Series 1", type = "Series")),
                ),
            )
            val emptyPersonPayload = cachedMediaJson.encodeToString(
                CachedPersonDetailPayload(
                    name = "Empty Filmography Actor",
                    movies = emptyList(),
                    series = emptyList(),
                ),
            )
            val oldVersionPayload = cachedMediaJson.encodeToString(
                CachedPersonDetailPayload(
                    name = "Old Version Actor",
                    movies = listOf(PersonWorkPayload(mediaId = "old-person-movie", title = "Old Movie", type = "Movie")),
                    series = emptyList(),
                ),
            )
            listOf(
                Triple("person-valid", validPersonPayload, CachedPersonDetailPayload.VERSION),
                Triple("person-empty", emptyPersonPayload, CachedPersonDetailPayload.VERSION),
                Triple("person-corrupt", "{ broken json", CachedPersonDetailPayload.VERSION),
                Triple("person-old", oldVersionPayload, CachedPersonDetailPayload.VERSION - 1L),
            ).forEach { (personId, payload, version) ->
                rawDriver.execute(
                    null,
                    "INSERT INTO CachedPersonDetail (server_id, user_id, person_id, payload, payload_version, cached_at_epoch_ms)" +
                        " VALUES (?, ?, ?, ?, ?, ?)",
                    6,
                ) {
                    bindString(0, scope.serverId.value)
                    bindString(1, scope.userId.value)
                    bindString(2, personId)
                    bindString(3, payload)
                    bindLong(4, version)
                    bindLong(5, 1_000L)
                }
            }

            rawDriver.execute(null, "INSERT INTO CachedMediaContributionCommit(commit_id) VALUES (1)", 0, null)
            // 故意种入与 person_id 同名的媒体行和空串哨兵测试项，验证 person_id 自身与哨兵都不会被当成媒体根。
            listOf(
                "person-movie-1",
                "person-series-1",
                "person-valid",
                "person-empty",
                "person-corrupt",
                "old-person-movie",
                "garbage-unreferenced",
            ).forEach { mediaId ->
                seedMediaRowsForGc(rawDriver, scope, mediaId)
            }

            // 生产入口连续执行 13.sqm（人物引用）及 14.sqm（清理伪快照）。
            initializeDesktopCacheSchema(rawDriver, databaseExisted = true)
            assertEquals(17L, rawDriver.singleLong("PRAGMA user_version"))
            assertEquals("ok", rawDriver.singleString("PRAGMA integrity_check"))
            assertEquals(
                listOf(
                    IndexedColumn(0, "server_id"),
                    IndexedColumn(1, "user_id"),
                    IndexedColumn(2, "payload_version"),
                    IndexedColumn(3, "ref_kind"),
                    IndexedColumn(4, "ref_media_id"),
                ),
                rawDriver.indexColumns(PERSON_DETAIL_REF_SCOPE_VERSION_KIND_REF_INDEX_NAME),
            )
            assertEquals(4L, rawDriver.singleLong("SELECT COUNT(*) FROM CachedPersonDetail"), "迁移不得丢失存量人物详情行")
            assertEquals(0L, rawDriver.singleLong("SELECT COUNT(*) FROM CachedPersonDetailRef"), "迁移本身不解码 JSON，由惰性回填补齐")

            val recordedQueries = mutableListOf<Pair<String, Int>>()
            val trackingDriver = object : SqlDriver by rawDriver {
                override fun <R> executeQuery(
                    identifier: Int?,
                    sql: String,
                    mapper: (app.cash.sqldelight.db.SqlCursor) -> QueryResult<R>,
                    parameters: Int,
                    binders: (app.cash.sqldelight.db.SqlPreparedStatement.() -> Unit)?,
                ): QueryResult<R> {
                    var rows = 0
                    val countingMapper: (app.cash.sqldelight.db.SqlCursor) -> QueryResult<R> = { cursor ->
                        val wrapped = object : app.cash.sqldelight.db.SqlCursor by cursor {
                            override fun next(): QueryResult<Boolean> {
                                val res = cursor.next()
                                if (res.value) rows += 1
                                return res
                            }
                        }
                        mapper(wrapped)
                    }
                    val result = rawDriver.executeQuery(identifier, sql, countingMapper, parameters, binders)
                    recordedQueries += sql.trim().replace(Regex("\\s+"), " ") to rows
                    return result
                }
            }
            val warnings = mutableListOf<String>()
            val logger = object : AppLogger {
                override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                    if (level == LogLevel.Warning) warnings += message
                }
            }
            val session = me.paxton.yanamix.datasource.api.DatasourceAuthSession(
                sessionId = "session-1",
                serverId = scope.serverId,
                serverUrl = "https://example.test",
                user = me.paxton.yanamix.datasource.api.DatasourceUser(id = scope.userId, displayName = "tester"),
                authState = me.paxton.yanamix.datasource.api.DatasourceAuthState.Authenticated,
                accessToken = "token",
            )
            val cache = YanamixCache(trackingDriver)
            val sqlCacheLifecycle = SqlCacheLifecycle(cache)
            val commits = me.paxton.yanamix.data.media.MediaCacheCommitPipeline(
                sqlCacheLifecycle = sqlCacheLifecycle,
                inFlightCoordinator = me.paxton.yanamix.data.media.CacheInFlightCoordinator(),
                monotonicClock = { 0L },
                logger = logger,
                readSession = { session },
            )
            val writes = me.paxton.yanamix.data.media.MediaCacheWrites(
                sqlCacheLifecycle = sqlCacheLifecycle,
                sharedScopeMediaGc = me.paxton.yanamix.data.media.SharedScopeMediaGc(trackingDriver),
                clock = { 2_000L },
                logger = logger,
                commits = commits,
                readSession = { session },
            )
            val browseKey = "browse:v8:${scope.serverId.value}:${scope.userId.value}:lib-1"

            // First write (cold start) skips backfill/GC; runScopeMediaGc lazily backfills the 3 current-version rows (valid, empty, corrupt) and skips old-version row.
            writes.writeCachedItems(
                scope = scope,
                cacheKey = browseKey,
                items = listOf(testMovieItem(scope, "browse-1")),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 2_000L,
                replaceSnapshot = true,
            )
            writes.timingTransaction(null) {
                writes.runScopeMediaGc(scope)
            }

            val firstWriteUnindexedPersonRows = recordedQueries
                .filter { (sql, _) -> sql.contains("FROM CachedPersonDetail") && sql.contains("NOT EXISTS") }
                .sumOf { (_, rows) -> rows }
            assertEquals(3, firstWriteUnindexedPersonRows, "首次写入应恰好回填 3 条当前版本存量人物行")
            assertEquals(1, warnings.count { it.contains("person-corrupt") }, "损坏行应记一次 Warning: $warnings")
            assertEquals(
                setOf("person-movie-1", "person-series-1"),
                cache.cachedPersonDetailRefQueries
                    .selectDistinctRefMediaIdsByScopeAndVersion(
                        scope.serverId.value,
                        scope.userId.value,
                        CachedPersonDetailPayload.VERSION,
                    )
                    .executeAsList()
                    .toSet(),
                "仅 Movie/Series 引用行可作为媒体保护根，哨兵行和 person_id 均不得入选",
            )
            assertEquals(
                setOf("person-movie-1", "person-series-1", "browse-1"),
                rawDriver.rowsAsStrings(listOf("media_id"), "CachedMediaUserState", "media_id").mapNotNull { it.single() }.toSet(),
                "有效人物作品受保护；person_id 同名无引用媒体、旧版本作品、垃圾条目均被回收",
            )

            // Second write: 0 unindexed person rows returned (empty + corrupt covered by Indexed/Corrupt sentinels), 0 warnings.
            recordedQueries.clear()
            warnings.clear()
            writes.writeCachedItems(
                scope = scope,
                cacheKey = browseKey,
                items = listOf(testMovieItem(scope, "browse-2")),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 3_000L,
                replaceSnapshot = true,
            )

            val secondWriteUnindexed = recordedQueries.filter { (sql, _) ->
                sql.contains("FROM CachedPersonDetail") && sql.contains("NOT EXISTS")
            }
            assertTrue(secondWriteUnindexed.isNotEmpty(), "后续写入执行单条反连接检查")
            assertEquals(
                0,
                secondWriteUnindexed.sumOf { (_, rows) -> rows },
                "空作品与损坏行已被哨兵覆盖，后续列表写入不得再返回行重解码: $secondWriteUnindexed",
            )
            assertTrue(warnings.isEmpty(), "损坏行已被 Corrupt 哨兵标记，后续列表写入不得重复刷 Warning: $warnings")

            // Updating the previously corrupt person via writeCachedPersonDetail clears Corrupt sentinel and rebuilds refs.
            val healedRef = me.paxton.yanamix.domain.id.PersonRef(
                scope.serverId,
                me.paxton.yanamix.domain.id.PersonId("person-corrupt"),
                "Healed Actor",
            )
            val healedDetail = me.paxton.yanamix.domain.media.PersonDetail(
                ref = healedRef,
                name = "Healed Actor",
                movies = listOf(testMovieItem(scope, "healed-movie")),
                series = emptyList(),
            )
            kotlinx.coroutines.runBlocking {
                writes.writeCachedPersonDetail(
                    scope = scope,
                    expectedFingerprint = session.fingerprint(),
                    expectedWriteEpoch = sqlCacheLifecycle.currentWriteEpoch(scope),
                    ref = healedRef,
                    detail = healedDetail,
                    responseReceivedAtEpochMs = 4_000L,
                )
            }
            assertEquals(
                setOf("person-movie-1", "person-series-1", "healed-movie"),
                cache.cachedPersonDetailRefQueries
                    .selectDistinctRefMediaIdsByScopeAndVersion(
                        scope.serverId.value,
                        scope.userId.value,
                        CachedPersonDetailPayload.VERSION,
                    )
                    .executeAsList()
                    .toSet(),
                "更新修复后应清除 Corrupt 哨兵并重建有效作品引用",
            )
            assertEquals(
                0L,
                rawDriver.singleLong("SELECT COUNT(*) FROM CachedPersonDetailRef WHERE person_id = 'person-corrupt' AND ref_kind = 'Corrupt'"),
                "修复写入后不得残留 Corrupt 哨兵",
            )
        } finally {
            rawDriver.close()
        }
    }

    private fun runBehavioralConsistencyScenario(driver: SqlDriver): List<String> {
        val scope = CacheScope(
            me.paxton.yanamix.domain.id.ServerId("server-eq"),
            me.paxton.yanamix.domain.id.UserId("user-eq"),
        )
        val cache = YanamixCache(driver)
        val writes = newMediaCacheWrites(cache, driver, recordingLogger())
        val seriesRef = me.paxton.yanamix.domain.id.MediaRef(scope.serverId, me.paxton.yanamix.domain.id.MediaId("eq-series"))
        val detail = me.paxton.yanamix.domain.media.MediaDetail(
            ref = seriesRef,
            title = "Equivalence Series",
            type = me.paxton.yanamix.domain.media.MediaType.Series,
            libraryId = me.paxton.yanamix.domain.id.LibraryId("lib-eq"),
            seasons = listOf(
                me.paxton.yanamix.domain.media.SeasonSummary(
                    id = me.paxton.yanamix.domain.id.MediaId("eq-season-1"),
                    title = "Season 1",
                ),
            ),
            episodes = listOf(
                me.paxton.yanamix.domain.media.EpisodeSummary(
                    id = me.paxton.yanamix.domain.id.MediaId("eq-ep-1"),
                    title = "Episode 1",
                    seasonNumber = 1,
                    episodeNumber = 1,
                ),
            ),
        )
        cache.transaction {
            writes.writeCachedDetailRows(
                scope = scope,
                ref = seriesRef,
                detail = detail,
                payload = cachedMediaJson.encodeToString(detail.toPayload()),
                responseReceivedAtEpochMs = 1_000L,
            )
        }
        val browseKey = "browse:v8:${scope.serverId.value}:${scope.userId.value}:lib-eq"
        writes.writeCachedItems(
            scope = scope,
            cacheKey = browseKey,
            items = listOf(testMovieItem(scope, "eq-ep-1"), testMovieItem(scope, "eq-retire")),
            source = ItemCacheSource.Browse,
            responseReceivedAtEpochMs = 2_000L,
            replaceSnapshot = true,
        )
        writes.writeCachedItems(
            scope = scope,
            cacheKey = browseKey,
            items = listOf(testMovieItem(scope, "eq-live")),
            source = ItemCacheSource.Browse,
            responseReceivedAtEpochMs = 3_000L,
            replaceSnapshot = true,
        )
        val materialized = cache.transactionWithResult {
            writes.materializeEpisodeSummaryFromCachedSeries(scope, me.paxton.yanamix.domain.id.MediaId("eq-ep-1"))
        }
        assertTrue(materialized)
        cache.pendingOperationQueries.insert(
            server_id = scope.serverId.value,
            user_id = scope.userId.value,
            entity_id = "eq-live",
            op_kind = "SetFavorite",
            payload = "true",
            coalesce_key = "eq:fav:eq-live",
            created_at_epoch_ms = 3_500L,
            updated_at_epoch_ms = 3_500L,
        )
        val effectiveStates = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates(scope.serverId.value, scope.userId.value, listOf("eq-ep-1", "eq-live", "eq-retire"))
            .executeAsList()
            .sortedBy { it.media_id }
            .map { "${it.media_id}:${it.is_favorite}:${it.watched_status}" }
        val detailRefs = cache.cachedMediaDetailRefQueries
            .selectDistinctRefMediaIdsByScopeAndVersion(scope.serverId.value, scope.userId.value, CachedMediaDetailPayload.VERSION)
            .executeAsList()
            .sorted()
        val mediaItems = driver.rowsAsStrings(listOf("media_id", "title", "type"), "CachedMediaItem", "media_id")
            .map { it.joinToString("|") }
        val queryResults = driver.rowsAsStrings(listOf("cache_key", "media_id", "position"), "CachedQueryResult", "cache_key, position, media_id")
            .map { it.joinToString("|") }
        return listOf(
            "refs=${detailRefs.joinToString(",")}",
            "items=${mediaItems.joinToString(",")}",
            "queryResults=${queryResults.joinToString(",")}",
            "effectiveStates=${effectiveStates.joinToString(",")}",
        )
    }

    private fun seedMediaRowsForGc(driver: SqlDriver, scope: CacheScope, mediaId: String) {
        driver.execute(
            null,
            "INSERT INTO CachedMediaItem (server_id, user_id, media_id, title, type, aggregate_version, projected_commit_id, cached_at_epoch_ms) " +
                "VALUES ('${scope.serverId.value}', '${scope.userId.value}', '$mediaId', 'Title $mediaId', 'Movie', 1, 1, 1000)",
            0,
            null,
        )
        driver.execute(
            null,
            "INSERT INTO CachedMediaItemContribution (server_id, user_id, media_id, source_key, source_kind, commit_id, title, type, cached_at_epoch_ms) " +
                "VALUES ('${scope.serverId.value}', '${scope.userId.value}', '$mediaId', 'old-source', 'Browse', 1, 'Title $mediaId', 'Movie', 1000)",
            0,
            null,
        )
        driver.execute(
            null,
            "INSERT INTO CachedMediaUserState (server_id, user_id, media_id, watched_status, is_favorite, cached_at_epoch_ms) " +
                "VALUES ('${scope.serverId.value}', '${scope.userId.value}', '$mediaId', 'Unwatched', 0, 1000)",
            0,
            null,
        )
    }

    private fun newMediaCacheWrites(
        cache: YanamixCache,
        driver: SqlDriver,
        logger: AppLogger,
    ): me.paxton.yanamix.data.media.MediaCacheWrites {
        val sqlCacheLifecycle = SqlCacheLifecycle(cache)
        val commits = me.paxton.yanamix.data.media.MediaCacheCommitPipeline(
            sqlCacheLifecycle = sqlCacheLifecycle,
            inFlightCoordinator = me.paxton.yanamix.data.media.CacheInFlightCoordinator(),
            monotonicClock = { 0L },
            logger = logger,
            readSession = { null },
        )
        return me.paxton.yanamix.data.media.MediaCacheWrites(
            sqlCacheLifecycle = sqlCacheLifecycle,
            sharedScopeMediaGc = me.paxton.yanamix.data.media.SharedScopeMediaGc(driver),
            clock = { 2_000L },
            logger = logger,
            commits = commits,
            readSession = { null },
        )
    }

    private fun testMovieItem(scope: CacheScope, mediaId: String) = me.paxton.yanamix.domain.media.MediaItem(
        ref = me.paxton.yanamix.domain.id.MediaRef(scope.serverId, me.paxton.yanamix.domain.id.MediaId(mediaId)),
        title = "Movie $mediaId",
        type = me.paxton.yanamix.domain.media.MediaType.Movie,
        isFavorite = false,
    )

    private fun SqlDriver.tableColumnSchemas(table: String): List<TableColumnSchema> = executeQuery(
        identifier = null,
        sql = "PRAGMA table_info($table)",
        mapper = { cursor ->
            val columns = mutableListOf<TableColumnSchema>()
            while (cursor.next().value) {
                columns += TableColumnSchema(
                    name = cursor.getString(1) ?: error("Missing column name for $table"),
                    type = cursor.getString(2).orEmpty(),
                    notNull = (cursor.getLong(3) ?: 0L) != 0L,
                    defaultValue = cursor.getString(4),
                    primaryKeyIndex = cursor.getLong(5) ?: 0L,
                )
            }
            QueryResult.Value(columns)
        },
        parameters = 0,
        binders = null,
    ).value

    private fun SqlDriver.explicitIndexNames(): List<String> = executeQuery(
        identifier = null,
        sql = "SELECT name FROM sqlite_master WHERE type = 'index' AND name NOT LIKE 'sqlite_autoindex_%' ORDER BY name",
        mapper = { cursor ->
            val names = mutableListOf<String>()
            while (cursor.next().value) names += cursor.getString(0) ?: error("Missing index name")
            QueryResult.Value(names)
        },
        parameters = 0,
        binders = null,
    ).value

    /** 外部连接读回库文件当前的日志模式（不经过驱动）。 */
    private fun externalJournalMode(directory: java.nio.file.Path): String {
        val url = "jdbc:sqlite:${directory.resolve("yanamix_cache.db").toAbsolutePath()}"
        return java.sql.DriverManager.getConnection(url).use { connection ->
            connection.prepareStatement("PRAGMA journal_mode").use { statement ->
                statement.executeQuery().use { rows ->
                    check(rows.next()) { "PRAGMA journal_mode 必须返回一行" }
                    rows.getString(1)
                }
            }
        }
    }

    private fun recordingLogger(): AppLogger = object : AppLogger {
        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) = Unit
    }

    private fun SqlDriver.singleLongOrNull(sql: String): Long? = executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            if (cursor.next().value) {
                QueryResult.Value(cursor.getLong(0))
            } else {
                QueryResult.Value(null)
            }
        },
        parameters = 0,
        binders = null,
    ).value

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

    private fun SqlDriver.singleDouble(sql: String): Double =
        singleLong(sql).toDouble().let { longAsDouble ->
            // SQLite REAL 经 JDBC getLong 截断（7.5 → 7）；改用字符串还原精确值。
            executeQuery(
                identifier = null,
                sql = sql,
                mapper = { cursor ->
                    cursor.next().value
                    QueryResult.Value((cursor.getString(0) ?: error("Expected Double from: $sql")).toDouble())
                },
                parameters = 0,
                binders = null,
            ).value ?: longAsDouble
        }

    private fun SqlDriver.singleString(sql: String): String = executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            cursor.next().value
            QueryResult.Value(cursor.getString(0) ?: error("Expected String from: $sql"))
        },
        parameters = 0,
        binders = null,
    ).value

    private fun SqlDriver.tableColumns(table: String): Set<String> = executeQuery(
        identifier = null,
        sql = "PRAGMA table_info($table)",
        mapper = { cursor ->
            val columns = buildSet {
                while (cursor.next().value) add(cursor.getString(1) ?: error("Missing column name for $table"))
            }
            QueryResult.Value(columns)
        },
        parameters = 0,
        binders = null,
    ).value

    private fun SqlDriver.tableNames(): Set<String> = executeQuery(
        identifier = null,
        sql = "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'",
        mapper = { cursor ->
            val names = buildSet {
                while (cursor.next().value) add(cursor.getString(0) ?: error("Missing table name"))
            }
            QueryResult.Value(names)
        },
        parameters = 0,
        binders = null,
    ).value

    private fun SqlDriver.queryLongs(sql: String): List<Long> = executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            val values = mutableListOf<Long>()
            while (cursor.next().value) values += cursor.getLong(0) ?: error("Missing Long from: $sql")
            QueryResult.Value(values)
        },
        parameters = 0,
        binders = null,
    ).value

    /**
     * CT.3b.1：通用整行读取——列名显式列出（列数即读取宽度），每个值按字符串读出以保留
     * INTEGER/REAL 的精确文本形态，NULL 读成 null 参与比较；行序由调用方给出的 ORDER BY 确定。
     */
    private fun SqlDriver.rowsAsStrings(columns: List<String>, table: String, orderBy: String): List<List<String?>> =
        executeQuery(
            identifier = null,
            sql = "SELECT ${columns.joinToString(", ")} FROM $table ORDER BY $orderBy",
            mapper = { cursor ->
                val rows = mutableListOf<List<String?>>()
                while (cursor.next().value) {
                    val row = ArrayList<String?>(columns.size)
                    for (index in columns.indices) row += cursor.getString(index)
                    rows += row
                }
                QueryResult.Value(rows)
            },
            parameters = 0,
            binders = null,
        ).value

    /**
     * CT.3b.1：升级/重开前后用于逐项比较的**完整**业务状态——夹具实际写入的两个 scope 全部行、
     * 全列值（含 NULL），按主键定序；不拿行数或 JOIN 结果代替。
     */
    private fun captureBusinessState(driver: SqlDriver): BusinessStateSnapshot = BusinessStateSnapshot(
        contributions = driver.rowsAsStrings(
            contributionColumns,
            "CachedMediaItemContribution",
            "server_id, user_id, media_id, source_key",
        ),
        projections = driver.rowsAsStrings(projectionColumns, "CachedMediaItem", "server_id, user_id, media_id"),
        metadata = driver.rowsAsStrings(metadataColumns, "CacheMetadata", "cache_key, server_id, user_id"),
        queryResults = driver.rowsAsStrings(
            queryResultColumns,
            "CachedQueryResult",
            "cache_key, media_id, server_id, user_id",
        ),
        pendingOperations = driver.rowsAsStrings(pendingOperationColumns, "PendingOperation", "id"),
        sequences = driver.rowsAsStrings(sequenceColumns, "sqlite_sequence", "name"),
        commitIds = driver.queryLongs("SELECT commit_id FROM CachedMediaContributionCommit ORDER BY commit_id"),
    )

    /** CT.3b.1：同一组业务状态逐项比较；失败信息点名是哪张表，红态落点可直接核对。 */
    private fun assertBusinessStateUnchanged(
        expected: BusinessStateSnapshot,
        actual: BusinessStateSnapshot,
        phase: String,
    ) {
        assertEquals(
            expected.contributions,
            actual.contributions,
            "$phase：两个 scope 的全部 contribution 行（全列值，含 NULL）必须逐字保留",
        )
        assertEquals(expected.projections, actual.projections, "$phase：CachedMediaItem 投影行（全列值）必须逐字保留")
        assertEquals(expected.metadata, actual.metadata, "$phase：CacheMetadata 行必须逐字保留")
        assertEquals(expected.queryResults, actual.queryResults, "$phase：CachedQueryResult 快照行必须逐字保留")
        assertEquals(expected.pendingOperations, actual.pendingOperations, "$phase：PendingOperation 队列行必须逐字保留")
        assertEquals(expected.sequences, actual.sequences, "$phase：sqlite_sequence（含 commit 取号高水位）必须逐字保留")
        assertEquals(expected.commitIds, actual.commitIds, "$phase：commit 集合必须逐字保留")
    }

    /**
     * 与生产同形的取号：`insertCommit` 与 `selectLastCommitId` 必须在**同一个事务**内。
     *
     * 文件型 `JdbcSqliteDriver` 用线程级连接管理器（`ThreadedConnectionManager`）：事务外每条语句
     * 执行完就关闭连接，下一次语句换新连接 ⇒ `last_insert_rowid()` 会读成 0。生产写入本就在
     * `cache.transaction` 内（`CachingMediaRepository.writeCachedItems`），夹具必须保持同一形状。
     */
    private fun YanamixCache.newCommitId(): Long = transactionWithResult {
        cachedMediaItemContributionQueries.insertCommit()
        cachedMediaItemContributionQueries.selectLastCommitId().executeAsOne()
    }

    /** `PRAGMA index_info`：索引列按 seqno 顺序返回（复合索引会给出多列）。 */
    private fun SqlDriver.indexColumns(indexName: String): List<IndexedColumn> = executeQuery(
        identifier = null,
        sql = "PRAGMA index_info($indexName)",
        mapper = { cursor ->
            val columns = mutableListOf<IndexedColumn>()
            while (cursor.next().value) {
                columns += IndexedColumn(
                    seqNo = cursor.getLong(0) ?: error("Missing seqno for $indexName"),
                    columnName = cursor.getString(2) ?: error("Missing column name for $indexName"),
                )
            }
            QueryResult.Value(columns)
        },
        parameters = 0,
        binders = null,
    ).value

    /** `PRAGMA index_list`：(seq, name, unique, origin, partial) 五列取名前四列语义。 */
    private fun SqlDriver.tableIndexes(table: String): List<TableIndex> = executeQuery(
        identifier = null,
        sql = "PRAGMA index_list($table)",
        mapper = { cursor ->
            val indexes = mutableListOf<TableIndex>()
            while (cursor.next().value) {
                indexes += TableIndex(
                    name = cursor.getString(1) ?: error("Missing index name for $table"),
                    // 读不到 unique/partial 时明确失败：不得把「读不到」当成 0（= 非唯一 / 非 partial）而通过。
                    unique = (cursor.getLong(2) ?: error("PRAGMA index_list($table) 的 unique 列读不到值")) != 0L,
                    partial = (cursor.getLong(4) ?: error("PRAGMA index_list($table) 的 partial 列读不到值")) != 0L,
                )
            }
            QueryResult.Value(indexes)
        },
        parameters = 0,
        binders = null,
    ).value

    private fun SqlDriver.assertCommitIndexShape() {
        val index = tableIndexes("CachedMediaItemContribution")
            .singleOrNull { it.name == CONTRIBUTION_COMMIT_INDEX_NAME }
            ?: error("CachedMediaItemContribution 上缺少 $CONTRIBUTION_COMMIT_INDEX_NAME")
        assertFalse(index.unique, "$CONTRIBUTION_COMMIT_INDEX_NAME 不得是唯一索引")
        assertFalse(index.partial, "$CONTRIBUTION_COMMIT_INDEX_NAME 不得是 partial index")
    }

    /**
     * 迁移测试的种子行：一次绑定全部 24 列，未给的列绑定 NULL——全列比较里 NULL 语义原样参与，
     * 「被清成 NULL」与「值被改写」一样会被比较抓住。
     */
    @Suppress("LongParameterList")
    private fun insertContributionRow(
        driver: SqlDriver,
        serverId: String,
        userId: String,
        mediaId: String,
        sourceKey: String,
        commitId: Long,
        sourceKind: String = "browse",
        title: String? = null,
        type: String? = null,
        libraryId: String? = null,
        overview: String? = null,
        runtimeMs: Long? = null,
        productionYear: Long? = null,
        productionEndYear: Long? = null,
        episodeCount: Long? = null,
        communityRating: Double? = null,
        genres: String? = null,
        contentRating: String? = null,
        tags: String? = null,
        favoriteHint: Long? = null,
        seriesId: String? = null,
        seriesTitle: String? = null,
        seasonNumber: Long? = null,
        episodeNumber: Long? = null,
        cachedAtEpochMs: Long,
    ) {
        driver.execute(
            null,
            "INSERT INTO CachedMediaItemContribution" +
                " (server_id, user_id, media_id, source_key, source_kind, commit_id," +
                " title, type, library_id, overview, runtime_ms, production_year, production_end_year," +
                " episode_count, community_rating, genres, content_rating, tags, favorite_hint," +
                " series_id, series_title, season_number, episode_number, cached_at_epoch_ms)" +
                " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            24,
        ) {
            bindString(0, serverId)
            bindString(1, userId)
            bindString(2, mediaId)
            bindString(3, sourceKey)
            bindString(4, sourceKind)
            bindLong(5, commitId)
            bindString(6, title)
            bindString(7, type)
            bindString(8, libraryId)
            bindString(9, overview)
            bindLong(10, runtimeMs)
            bindLong(11, productionYear)
            bindLong(12, productionEndYear)
            bindLong(13, episodeCount)
            bindDouble(14, communityRating)
            bindString(15, genres)
            bindString(16, contentRating)
            bindString(17, tags)
            bindLong(18, favoriteHint)
            bindString(19, seriesId)
            bindString(20, seriesTitle)
            bindLong(21, seasonNumber)
            bindLong(22, episodeNumber)
            bindLong(23, cachedAtEpochMs)
        }
    }

    /** 投影行种子：title/type/projected_commit_id/cached_at 每次都传可辨识的非空值。 */
    private fun insertProjectedRow(
        driver: SqlDriver,
        mediaId: String,
        title: String,
        type: String,
        commitId: Long,
        aggregateVersion: Long,
        cachedAt: Long,
    ) {
        driver.execute(
            null,
            "INSERT INTO CachedMediaItem" +
                " (server_id, user_id, media_id, title, type, aggregate_version, projected_commit_id, cached_at_epoch_ms)" +
                " VALUES ('server-a', 'user-a', '$mediaId', '$title', '$type', $aggregateVersion, $commitId, $cachedAt)",
            0,
            null,
        )
    }

    private companion object {
        const val QUERY_RESULT_SCOPE_KEY_POS_INDEX_NAME = "CachedQueryResult_scope_key_pos_idx"
        const val MEDIA_IMAGE_SCOPE_SOURCE_INDEX_NAME = "CachedMediaImage_scope_source_idx"
        const val DETAIL_REF_SCOPE_VERSION_REF_INDEX_NAME = "CachedMediaDetailRef_scope_version_ref_idx"
        const val PERSON_DETAIL_REF_SCOPE_VERSION_KIND_REF_INDEX_NAME = "CachedPersonDetailRef_scope_version_kind_ref_idx"
        const val PENDING_OPERATION_STATE_ID_INDEX_NAME = "PendingOperation_state_id_idx"
        const val PENDING_OPERATION_COALESCE_ID_INDEX_NAME = "PendingOperation_coalesce_id_idx"

        val contributionColumns = listOf(
            "server_id", "user_id", "media_id", "source_key", "source_kind", "commit_id",
            "title", "type", "library_id", "overview", "runtime_ms", "production_year", "production_end_year",
            "episode_count", "community_rating", "genres", "content_rating", "tags", "favorite_hint",
            "series_id", "series_title", "season_number", "episode_number", "cached_at_epoch_ms",
        )
        val projectionColumns = listOf(
            "server_id", "user_id", "media_id", "title", "type", "library_id", "overview",
            "runtime_ms", "production_year", "production_end_year", "episode_count", "community_rating",
            "genres", "content_rating", "tags", "series_id", "series_title", "season_number",
            "episode_number", "aggregate_version", "projected_commit_id", "cached_at_epoch_ms",
        )
        val metadataColumns = listOf("cache_key", "server_id", "user_id", "family_key", "last_refresh_epoch_ms")
        val queryResultColumns = listOf("cache_key", "media_id", "server_id", "user_id", "position")
        val pendingOperationColumns = listOf(
            "id", "server_id", "user_id", "entity_id", "op_kind", "payload", "coalesce_key", "state",
            "created_at_epoch_ms", "updated_at_epoch_ms", "attempt_count", "next_attempt_at_epoch_ms",
            "response_received_at_epoch_ms", "last_error_kind", "last_error_detail",
        )
        val sequenceColumns = listOf("name", "seq")

        val cacheTableNames = setOf(
            "CacheMetadata",
            "CachedGenre",
            "CachedLibrary",
            "CachedMediaContributionCommit",
            "CachedMediaDetail",
            "CachedMediaDetailRef",
            "CachedMediaImage",
            "CachedMediaItem",
            "CachedMediaItemContribution",
            "CachedMediaLibraryMembership",
            "CachedMediaSyncWatermark",
            "CachedMediaUserState",
            "CachedPersonDetail",
            "CachedPersonDetailRef",
            "CachedPersonList",
            "CachedPlaybackTracks",
            "CachedQueryResult",
            "ItemLibraryAttribution",
            "PendingOperation",
            "PendingOperationWatermark",
        )
    }
}

/**
 * CT.3b.1：升级/重开前后用于逐项比较的完整业务状态快照——每张表都是「全部行、全列值（含 NULL）」，
 * 行序由主键定序；commit 集合单独取出，序列取 `sqlite_sequence` 全表（含 commit 高水位）。
 */
private data class BusinessStateSnapshot(
    val contributions: List<List<String?>>,
    val projections: List<List<String?>>,
    val metadata: List<List<String?>>,
    val queryResults: List<List<String?>>,
    val pendingOperations: List<List<String?>>,
    val sequences: List<List<String?>>,
    val commitIds: List<Long>,
)

/** `PRAGMA index_info` 的一列。 */
private data class IndexedColumn(val seqNo: Long, val columnName: String)

/** `PRAGMA index_list` 的一行（只取本测试判定的三个字段）。 */
private data class TableIndex(val name: String, val unique: Boolean, val partial: Boolean)

/** `PRAGMA table_info` 的一列完整结构定义。 */
private data class TableColumnSchema(
    val name: String,
    val type: String,
    val notNull: Boolean,
    val defaultValue: String?,
    val primaryKeyIndex: Long,
)
