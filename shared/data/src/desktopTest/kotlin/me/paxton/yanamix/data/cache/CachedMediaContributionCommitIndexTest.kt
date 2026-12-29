package me.paxton.yanamix.data.cache

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

/** CT.3b（G1）新增的索引名，与 `.sq` / `10.sqm` 中的 DDL 逐字一致。 */
internal const val CONTRIBUTION_COMMIT_INDEX_NAME = "CachedMediaItemContribution_commit_id_idx"

/**
 * CT.3b（G1）：`CachedMediaItemContribution.commit_id` 单列非唯一索引的语义与查询计划回归。
 *
 * **本类不复制生产 GC SQL**：所有写入/读取/回收都走 SQLDelight 从 `.sq` 生成的真实查询方法
 * （`deleteUnreferencedCommits` / `insertOrReplace` / `selectByMediaIds` / …）。索引是纯粹的性能
 * 结构：七个语义用例全部在**有索引**的 fixture 上运行，钉住回收语义本身（删不删、留不留 commit
 * 只由引用是否存在决定）；**未做双倍语义矩阵**——无索引档只用于计划比较，唯一比较有/无索引两档的
 * 是计划用例（有索引时计划必须走该索引，无索引时计划里不得出现该索引名）。
 *
 * 该索引服务于**全局 commit 引用回收**：`CachedMediaContributionCommit` 行的存活条件是「至少有一条
 * contribution 引用它」，GC 按 `commit_id` 反查引用表（`DISTINCT commit_id` 子查询），故被索引的列是
 * `commit_id` 而不是服务端/用户维度——GC 跨全部 scope 一次执行，不按 scope 过滤。本类因此把
 * 「跨 server/user 的引用同样算数」写成断言，防止后来者把它误当 scope 局部索引使用。
 */
class CachedMediaContributionCommitIndexTest {

    @Test
    fun emptyTablesSurviveGcAndStillAllocateCommitIds() {
        withCache { fixture ->
            assertEquals(0L, fixture.commitCount())

            fixture.contributions.deleteUnreferencedCommits()

            assertEquals(emptyList(), fixture.commitIds())
            assertEquals(0L, fixture.contributions.countAll().executeAsOne())
            // 空表上的 GC 没有可回收对象；此后取号仍从 1 开始，GC 不占用也不重置序号。
            assertEquals(1L, fixture.newCommitId())
        }
    }

    @Test
    fun gcKeepsEveryCommitAndEveryContributionWhenThereIsNoGarbage() {
        withCache { fixture ->
            val sharedCommit = fixture.newCommitId()
            val otherCommit = fixture.newCommitId()
            // 同一 commit 被两条 contribution 共享 + 一条全列非空的贡献行。
            val mediaOne = fixture.insertContribution(sharedCommit, mediaId = "media-1", sourceKey = "source-a")
            val mediaTwo = fixture.insertContribution(sharedCommit, mediaId = "media-2", sourceKey = "source-b")
            val rich = fixture.insertContribution(
                otherCommit,
                mediaId = "media-3",
                scope = ScopeB,
                sourceKey = "source-c",
                sourceKind = "watchHistory",
                title = "Third",
                type = "Episode",
                libraryId = "library-1",
                overview = "overview",
                runtimeMs = 3_600_000L,
                productionYear = 2020L,
                productionEndYear = 2021L,
                episodeCount = 12L,
                communityRating = 7.5,
                genres = "Action, Drama",
                contentRating = "PG-13",
                tags = "tag-1, tag-2",
                favoriteHint = 1L,
                seriesId = "series-1",
                seriesTitle = "Series",
                seasonNumber = 2L,
                episodeNumber = 3L,
                cachedAtEpochMs = 1_234L,
            )

            fixture.contributions.deleteUnreferencedCommits()

            assertEquals(listOf(sharedCommit, otherCommit), fixture.commitIds())
            assertEquals(
                // selectByMediaIds 的既定排序：commit_id DESC, source_key DESC。
                listOf(mediaTwo, mediaOne),
                fixture.rows(ScopeA, listOf("media-1", "media-2")),
            )
            assertEquals(listOf(rich), fixture.rows(ScopeB, listOf("media-3")))
        }
    }

    @Test
    fun gcCollectsOnlyUnreferencedCommitsAndCountsOtherScopesReferences() {
        withCache { fixture ->
            val sharedCommit = fixture.newCommitId()
            val otherScopeCommit = fixture.newCommitId()
            val orphanCommit = fixture.newCommitId()
            fixture.insertContribution(sharedCommit, mediaId = "media-1", sourceKey = "source-a")
            fixture.insertContribution(sharedCommit, mediaId = "media-2", sourceKey = "source-a")
            fixture.insertContribution(otherScopeCommit, mediaId = "media-1", scope = ScopeB, sourceKey = "source-a")
            fixture.insertContribution(orphanCommit, mediaId = "media-9", sourceKey = "source-retired")

            // 解除 orphanCommit 的唯一引用，使它成为孤儿；共享 commit 与另一 scope 的 commit 仍有引用。
            fixture.contributions.deleteBySourceMediaIds(
                ScopeA.serverId.value,
                ScopeA.userId.value,
                "source-retired",
                listOf("media-9"),
            )

            val commitsBefore = fixture.commitCount()
            fixture.contributions.deleteUnreferencedCommits()
            val deleted = commitsBefore - fixture.commitCount()
            assertTrue(deleted > 0, "本用例必须先产生非零删除，否则回收语义未被真正走到")

            assertEquals(listOf(sharedCommit, otherScopeCommit), fixture.commitIds())
            assertEquals(
                3L,
                fixture.contributions.countAll().executeAsOne(),
                "另一 scope 的贡献行同样受保护，不得被全局回收牵连",
            )
            assertEquals(
                otherScopeCommit,
                fixture.rows(ScopeB, listOf("media-1")).single().commit_id,
                "另一 scope 的引用必须在全局回收中算数",
            )
        }
    }

    @Test
    fun commitIsCollectedOnlyAfterItsLastReferenceDisappears() {
        withCache { fixture ->
            val commit = fixture.newCommitId()
            fixture.insertContribution(commit, mediaId = "media-1", sourceKey = "source-a")
            fixture.insertContribution(commit, mediaId = "media-2", sourceKey = "source-b")

            fixture.contributions.deleteBySourceMediaIds(
                ScopeA.serverId.value,
                ScopeA.userId.value,
                "source-a",
                listOf("media-1"),
            )
            fixture.contributions.deleteUnreferencedCommits()
            assertEquals(listOf(commit), fixture.commitIds(), "尚有第二条引用时不得回收该 commit")

            fixture.contributions.deleteBySourceMediaIds(
                ScopeA.serverId.value,
                ScopeA.userId.value,
                "source-b",
                listOf("media-2"),
            )
            fixture.contributions.deleteUnreferencedCommits()
            assertEquals(emptyList(), fixture.commitIds(), "最后一条引用消失后才可回收该 commit")
        }
    }

    @Test
    fun insertOrReplaceRetiresTheOldCommitReferenceAndKeepsTheNewOne() {
        withCache { fixture ->
            val oldCommit = fixture.newCommitId()
            val newCommit = fixture.newCommitId()
            fixture.insertContribution(oldCommit, mediaId = "media-1", title = "旧标题")
            val replaced = fixture.insertContribution(newCommit, mediaId = "media-1", title = "新标题")

            fixture.contributions.deleteUnreferencedCommits()

            assertEquals(listOf(newCommit), fixture.commitIds(), "同一主键 REPLACE 后旧 commit 引用应退休")
            assertEquals(listOf(replaced), fixture.rows(ScopeA, listOf("media-1")))
        }
    }

    @Test
    fun gcCollectsEveryCommitWhenAllReferencesAreRemovedButKeepsAllocationMonotonic() {
        withCache { fixture ->
            val first = fixture.newCommitId()
            val second = fixture.newCommitId()
            fixture.insertContribution(first, mediaId = "media-1")
            fixture.insertContribution(second, mediaId = "media-2")
            fixture.contributions.deleteAll()

            val commitsBefore = fixture.commitCount()
            fixture.contributions.deleteUnreferencedCommits()
            val deleted = commitsBefore - fixture.commitCount()

            assertEquals(emptyList(), fixture.commitIds(), "全部引用消失后应回收所有 commit")
            assertTrue(deleted > 0, "本用例必须先产生非零删除")
            assertEquals(commitsBefore, deleted, "全部孤儿 commit 应一次性回收干净")
            assertTrue(fixture.newCommitId() > second, "回收不得重置取号；新序号必须继续递增")
        }
    }

    @Test
    fun gcKeepsSameMediaRowsOrderedByCommitIdThenSourceKeyDescending() {
        withCache { fixture ->
            val oldest = fixture.newCommitId()
            val middle = fixture.newCommitId()
            val newest = fixture.newCommitId()
            fixture.insertContribution(oldest, mediaId = "media-1", sourceKey = "source-c")
            fixture.insertContribution(middle, mediaId = "media-1", sourceKey = "source-d")
            fixture.insertContribution(newest, mediaId = "media-1", sourceKey = "source-a")
            fixture.insertContribution(newest, mediaId = "media-1", sourceKey = "source-b")

            fixture.contributions.deleteUnreferencedCommits()

            assertEquals(
                listOf(
                    newest to "source-b",
                    newest to "source-a",
                    middle to "source-d",
                    oldest to "source-c",
                ),
                fixture.rows(ScopeA, listOf("media-1")).map { it.commit_id to it.source_key },
            )
        }
    }

    /**
     * 计划回归：有索引 fixture 的全局 commit 清理必须能走该索引；无索引 fixture 的计划里不可能出现
     * 该索引名。SQL 文本取自**真实生成查询**（经录制驱动捕获 `driver.execute` 的原文），不是手工誊写；
     * 只断言「索引是否参与计划」，不逐字钉死整个计划文本。
     */
    @Test
    fun globalCommitGcPlanUsesTheCommitIdIndexOnlyWhenItExists() {
        val gcSql = captureDeleteUnreferencedCommitsSql()

        withCache { fixture ->
            seedPlanFixture(fixture)
            val plan = fixture.driver.queryPlan(gcSql)
            println("CT3B_COMMIT_INDEX_PLAN indexed=true plan=${plan.joinToString(" | ")}")
            assertTrue(
                plan.any { it.contains(CONTRIBUTION_COMMIT_INDEX_NAME) },
                "有索引时全局 commit 清理必须能走 $CONTRIBUTION_COMMIT_INDEX_NAME: $plan",
            )
        }

        withCache(withCommitIndex = false) { fixture ->
            seedPlanFixture(fixture)
            val plan = fixture.driver.queryPlan(gcSql)
            println("CT3B_COMMIT_INDEX_PLAN indexed=false plan=${plan.joinToString(" | ")}")
            assertFalse(
                plan.any { it.contains(CONTRIBUTION_COMMIT_INDEX_NAME) },
                "无索引 fixture 的计划里不得出现 $CONTRIBUTION_COMMIT_INDEX_NAME: $plan",
            )
        }
    }

    // ---------- 夹具 ----------

    private class CacheFixture(val driver: SqlDriver) {
        val cache = YanamixCache(driver)
        val contributions = cache.cachedMediaItemContributionQueries

        /**
         * 造 commit 后立即取号，绝不猜 ID：`selectLastCommitId` 读的就是刚插入那一行。
         *
         * 内存驱动走单连接管理器，事务外也能读到 `last_insert_rowid()`；**文件型**驱动不是这样
         * （事务外每条语句用完即关连接），故那边的同名取号必须包在事务里——见
         * [DesktopCacheMigrationTest] 的 `newCommitId`。
         */
        fun newCommitId(): Long {
            contributions.insertCommit()
            return contributions.selectLastCommitId().executeAsOne()
        }

        fun commitIds(): List<Long> = driver.queryLongs(
            "SELECT commit_id FROM CachedMediaContributionCommit ORDER BY commit_id",
        )

        fun commitCount(): Long = driver.singleLong("SELECT COUNT(*) FROM CachedMediaContributionCommit")

        fun rows(scope: CacheScope, mediaIds: List<String>): List<CachedMediaItemContribution> =
            contributions.selectByMediaIds(scope.serverId.value, scope.userId.value, mediaIds).executeAsList()

        /**
         * 走真实生成查询写入一行贡献，并返回「期望落库」的完整行对象——调用方据此逐字段比对
         * 回收前后的内容，不靠抽查几列。
         */
        @Suppress("LongParameterList")
        fun insertContribution(
            commitId: Long,
            mediaId: String,
            scope: CacheScope = ScopeA,
            sourceKey: String = "source-a",
            sourceKind: String = "browse",
            title: String? = "Title $mediaId",
            type: String? = "Movie",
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
            cachedAtEpochMs: Long = 1_000L,
        ): CachedMediaItemContribution {
            val row = CachedMediaItemContribution(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                media_id = mediaId,
                source_key = sourceKey,
                source_kind = sourceKind,
                commit_id = commitId,
                title = title,
                type = type,
                library_id = libraryId,
                overview = overview,
                runtime_ms = runtimeMs,
                production_year = productionYear,
                production_end_year = productionEndYear,
                episode_count = episodeCount,
                community_rating = communityRating,
                genres = genres,
                content_rating = contentRating,
                tags = tags,
                favorite_hint = favoriteHint,
                series_id = seriesId,
                series_title = seriesTitle,
                season_number = seasonNumber,
                episode_number = episodeNumber,
                cached_at_epoch_ms = cachedAtEpochMs,
            )
            contributions.insertOrReplace(
                server_id = row.server_id,
                user_id = row.user_id,
                media_id = row.media_id,
                source_key = row.source_key,
                source_kind = row.source_kind,
                commit_id = row.commit_id,
                title = row.title,
                type = row.type,
                library_id = row.library_id,
                overview = row.overview,
                runtime_ms = row.runtime_ms,
                production_year = row.production_year,
                production_end_year = row.production_end_year,
                episode_count = row.episode_count,
                community_rating = row.community_rating,
                genres = row.genres,
                content_rating = row.content_rating,
                tags = row.tags,
                favorite_hint = row.favorite_hint,
                series_id = row.series_id,
                series_title = row.series_title,
                season_number = row.season_number,
                episode_number = row.episode_number,
                cached_at_epoch_ms = row.cached_at_epoch_ms,
            )
            return row
        }
    }

    private fun <T> withCache(withCommitIndex: Boolean = true, block: (CacheFixture) -> T): T {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also(YanamixCache.Schema::create)
        if (!withCommitIndex) {
            // 对照档：同一 schema 去掉本单新增的索引。`IF EXISTS` 让实现落地前的红态也能构造出
            // 「无索引」这一档，而不是让夹具在建档时就抛异常。
            driver.execute(null, "DROP INDEX IF EXISTS $CONTRIBUTION_COMMIT_INDEX_NAME", 0, null)
        }
        val fixture = CacheFixture(driver)
        return try {
            block(fixture)
        } finally {
            driver.close()
        }
    }

    /** 让计划夹具带一点真实行数：空表与有行的表代价估算不同，对照两档必须同形。 */
    private fun seedPlanFixture(fixture: CacheFixture) {
        repeat(8) { index ->
            val commit = fixture.newCommitId()
            fixture.insertContribution(commit, mediaId = "plan-media-$index")
        }
        fixture.contributions.deleteUnreferencedCommits()
    }

    private fun captureDeleteUnreferencedCommitsSql(): String = withCache { fixture ->
        val recorded = mutableListOf<String>()
        val recording = object : SqlDriver by fixture.driver {
            override fun execute(
                identifier: Int?,
                sql: String,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<Long> {
                recorded += sql
                return fixture.driver.execute(identifier, sql, parameters, binders)
            }
        }
        YanamixCache(recording).cachedMediaItemContributionQueries.deleteUnreferencedCommits()
        recorded.singleOrNull()
            ?: error("未能从真实生成查询捕获 deleteUnreferencedCommits 的 SQL 文本，录制到 ${recorded.size} 条语句")
    }

    private fun SqlDriver.queryPlan(sql: String): List<String> = executeQuery(
        identifier = null,
        sql = "EXPLAIN QUERY PLAN $sql",
        mapper = { cursor ->
            val details = mutableListOf<String>()
            while (cursor.next().value) {
                // 第 4 列（detail）读不到时明确失败：不得用空串兜底把「读不到」混成一条无信息的计划行。
                details += cursor.getString(3) ?: error("EXPLAIN QUERY PLAN 的 detail 列读不到值: $sql")
            }
            QueryResult.Value(details)
        },
        parameters = 0,
        binders = null,
    ).value

    private companion object {
        val ScopeA = CacheScope(ServerId("server-1"), UserId("user-1"))
        val ScopeB = CacheScope(ServerId("server-2"), UserId("user-2"))
    }
}

// 驱动读取助手放在文件级：`CacheFixture` 是嵌套类，拿不到外层类的成员扩展。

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
