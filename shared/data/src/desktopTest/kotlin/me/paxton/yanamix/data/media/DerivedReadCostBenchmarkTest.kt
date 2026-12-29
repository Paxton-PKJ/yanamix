package me.paxton.yanamix.data.media

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.system.measureTimeMillis
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.CachedMediaAggregateVersion
import me.paxton.yanamix.data.cache.CachedImageOwnerKind
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.sync.PendingOperationInput
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

/**
 * derived 读的**代价基线**（P5n .2f-a）。不是行为测试：它测「同一次列表读发出多少条 SQL 语句」
 * 与墙钟耗时，用来量化 ADR-0069 §4.6 之后暴露的 O(N) 点查询问题。
 *
 * 为什么需要它：R1 之前故障 scope 只有 3 行成员，`readDerivedItems` 逐条调
 * `readCachedMediaSummary` 的成本从未暴露；投影建立后活库最大 scope 有 19,496 个成员，
 * 而收藏与继续观看用 `selectAllMediaIds`（不按库收窄）⇒ 单次读要发约 3N 条语句。
 *
 * **默认跳过**：N=20,000 一档就要发 6 万条语句，不适合进每次全量门禁。用
 * `-Dyanamix.bench.derivedRead=1` 显式开启。跳过时打印 SKIPPED 而不是静默通过。
 * 这里放宽 `runTest` 的默认 60s 上限是**放宽框架限制**、不是新增超时约束：被测代码路径
 * 本身没有任何时间阈值，放宽只为让最大一档能跑完并报出真实耗时。
 */
class DerivedReadCostBenchmarkTest {

    @Test
    fun derivedListReadCostGrowsLinearlyWithMemberCount() = runTest(timeout = 30.minutes) {
        if (!benchmarkEnabled()) {
            println("$SKIP_PREFIX derivedListReadCostGrowsLinearlyWithMemberCount (set -D$BENCH_PROPERTY=1)")
            return@runTest
        }
        val rows = mutableListOf<CostRow>()
        listOf(100, 1_000, 10_000, 20_000).forEach { n ->
            rows += measureScenario(memberCount = n)
        }
        println("=== P5N_2FA derived read cost ===")
        println(CostRow.header())
        rows.forEach { println(it.render()) }
        // 关系式拟合：语句条数应是 a*N + b。用最小与最大两档解出斜率，再核对中间两档。
        val first = rows.first()
        val last = rows.last()
        val slope = (last.favoritesStatements - first.favoritesStatements).toDouble() /
            (last.memberCount - first.memberCount)
        val intercept = first.favoritesStatements - slope * first.memberCount
        println("P5N_2FA favorites_statements ≈ %.4f * N + %.2f".format(slope, intercept))
        rows.forEach { row ->
            val predicted = slope * row.memberCount + intercept
            println(
                "P5N_2FA fit N=%d actual=%d predicted=%.1f".format(
                    row.memberCount, row.favoritesStatements, predicted,
                ),
            )
        }
        // P5n .2f-b 之后的验收形状：语句数 = 3⌈N/900⌉ + 3，斜率 ≤ 3/900，不得残留 O(N) 项。
        // 改前的形状（约 3N 线性）由本测试的历史输出与 .2f-a 基线记录，不再断言。
        assertTrue(
            last.favoritesStatements <= 100,
            "N=20,000 时收藏 derived 读语句数应 ≤ 100（3⌈N/900⌉+3），实测 ${last.favoritesStatements}",
        )
        assertTrue(
            slope <= 3.0 / 900 + 1e-9,
            "拟合斜率应 ≤ 3/B（B=900），实测 $slope",
        )
        assertTrue(
            last.watchHistoryStatements <= 100,
            "N=20,000 时继续观看 derived 读语句数应 ≤ 100，实测 ${last.watchHistoryStatements}",
        )
        // P7.1b：库分区对照组已删——它测的是「browse 按 libraryId 收窄的派生读」，P5o.2 起
        // browse 恒读 CachedQueryResult 快照、P5p.1 起带 libraryId 的派生读也退快照，被测
        // 对象不存在；seedMembers 从不写快照行，该组对 HEAD 必失败（.1 停报，详见
        // docs/fix-reports/local-first-data-layer-p7.md .1 节）。favorites/watchHistory 两组
        // 的 ≤100 上界依据（.2f-b 的 3⌈N/900⌉+3）不受影响。
    }

    private suspend fun measureScenario(memberCount: Int): CostRow {
        val recorder = StatementRecorder()
        val fixture = benchmarkFixture(recorder)
        try {
            fixture.seedMembers(memberCount, libraryCount = LIBRARY_COUNT)

            recorder.reset()
            var favorites: List<SearchResult>
            val favoritesMs = measureTimeMillis {
                // P7.1b：suspend favorites 已删，改经 observeFavorites + readOnce（CacheOnly 第 1 发即终态）。
                favorites = assertSuccess(
                    fixture.repository.observeFavorites(cacheOnly()).readOnce(CachePolicy.CacheOnly),
                )
            }
            val favoritesStatements = recorder.count()
            val favoritesBreakdown = recorder.breakdown()

            recorder.reset()
            var watchHistory: List<MediaItem>
            val watchHistoryMs = measureTimeMillis {
                // P7.1b：同上。
                watchHistory = assertSuccess(
                    fixture.repository.observeWatchHistory(cacheOnly()).readOnce(CachePolicy.CacheOnly),
                )
            }
            val watchHistoryStatements = recorder.count()

            println("P5N_2FA breakdown N=$memberCount favorites=$favoritesBreakdown")
            return CostRow(
                memberCount = memberCount,
                favoritesStatements = favoritesStatements,
                favoritesMs = favoritesMs,
                favoritesResults = favorites.size,
                watchHistoryStatements = watchHistoryStatements,
                watchHistoryMs = watchHistoryMs,
                watchHistoryResults = watchHistory.size,
            )
        } finally {
            fixture.driver.close()
        }
    }

    private data class CostRow(
        val memberCount: Int,
        val favoritesStatements: Int,
        val favoritesMs: Long,
        val favoritesResults: Int,
        val watchHistoryStatements: Int,
        val watchHistoryMs: Long,
        val watchHistoryResults: Int,
    ) {
        fun render(): String = "P5N_2FA | %6d | %7d | %7d | %5d | %7d | %7d | %5d |".format(
            memberCount,
            favoritesStatements, favoritesMs, favoritesResults,
            watchHistoryStatements, watchHistoryMs, watchHistoryResults,
        )

        companion object {
            fun header(): String = "P5N_2FA |      N | fav_stmt | fav_ms | fav_n | wh_stmt | wh_ms | wh_n |"
        }
    }

    // ---- fixture ----

    private class BenchmarkFixture(
        val repository: CachingMediaRepository,
        val cache: YanamixCache,
        val driver: JdbcSqliteDriver,
        val pendingOperationStore: PendingOperationStore,
    ) {
        /**
         * 按生产写入的行形状装入成员。刻意做出混合形态，使 `selectEffectiveUserStates` 的
         * PendingOperation 相关子查询在基线里也真实参与：
         * - 全部条目 `is_favorite = 1`（收藏列表返回全量，量的是最坏情况）
         * - 每 7 条一个 InProgress（继续观看候选）
         * - 少量条目带独立用户态行与本地 pending 覆盖
         */
        suspend fun seedMembers(memberCount: Int, libraryCount: Int) {
            cache.transaction {
                repeat(memberCount) { index ->
                    val mediaId = "bench-media-$index"
                    val libraryId = "library-${index % libraryCount}"
                    val inProgress = index % 7 == 0
                    cache.cachedMediaItemQueries.insertOrReplaceProjected(
                        server_id = SERVER_ID.value,
                        user_id = USER_ID.value,
                        media_id = mediaId,
                        title = "Bench item %06d".format(index),
                        type = MediaType.Movie.name,
                        library_id = libraryId,
                        overview = "Overview for $mediaId",
                        runtime_ms = 3_600_000L,
                        production_year = 2020L,
                        production_end_year = null,
                        episode_count = null,
                        community_rating = 7.5,
                        genres = null,
                        content_rating = null,
                        tags = null,
                        // P7.3：五个 legacy 用户态列已随 8.sqm 删除；用户态全部走下方独立表行
                        //（每 5 条一条）+ PendingOperation 覆盖，被测的批量读/相关子查询路径不变。
                        series_id = null,
                        series_title = null,
                        season_number = null,
                        episode_number = null,
                        aggregate_version = CachedMediaAggregateVersion,
                        projected_commit_id = 1L,
                        cached_at_epoch_ms = 1_000L,
                    )
                    cache.cachedMediaImageQueries.insertOrReplace(
                        server_id = SERVER_ID.value,
                        user_id = USER_ID.value,
                        owner_kind = CachedImageOwnerKind.Media.name,
                        owner_id = mediaId,
                        source_key = "bench-source",
                        source_kind = "Browse",
                        url = "https://example.test/$mediaId/primary",
                        full_size_url = "https://example.test/$mediaId/primary/full",
                        kind = MediaImageKind.Primary.name,
                        cached_at_epoch_ms = 1_000L,
                    )
                    // P5p.1：成员表无库维度，成员按 media_id 直插（libraryId 只进条目摘要）。
                    cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
                        SERVER_ID.value, USER_ID.value, mediaId,
                    )
                    // P7.3：legacy 列删除后，独立用户态行是 is_favorite 的唯一来源——
                    // 只给一部分条目会让其余条目全部 Corrupt、favorites 组回到 0 条，
                    // 基准失去「全量收藏返回」形态。改为每条都给独立行（被测的
                    // LEFT JOIN / PendingOperation 相关子查询路径不变——两侧仍有
                    // NULL/非 NULL 的混合：watched_status 四列按 inProgress 交替）。
                    cache.cachedMediaUserStateQueries.insertOrReplace(
                        server_id = SERVER_ID.value,
                        user_id = USER_ID.value,
                        media_id = mediaId,
                        watched_status = if (inProgress) WatchStatus.InProgress.name else WatchStatus.Unwatched.name,
                        playback_position_ms = if (inProgress) 60_000L else null,
                        playback_duration_ms = if (inProgress) 3_600_000L else null,
                        last_played_epoch_ms = if (inProgress) 5_000L else null,
                        is_favorite = 1L,
                        unplayed_item_count = null,
                        cached_at_epoch_ms = 1_000L,
                    )
                }
                cache.cachedMediaSyncWatermarkQueries.upsert(
                    server_id = SERVER_ID.value,
                    user_id = USER_ID.value,
                    watermark_epoch_ms = 900L,
                    last_refresh_epoch_ms = 1_000L,
                )
            }
            // 本地 pending 覆盖：走生产入队路径，使 PendingOperation 表非空。
            repeat(minOf(memberCount, PENDING_ROWS)) { index ->
                pendingOperationStore.enqueue(
                    PendingOperationInput(
                        serverId = SERVER_ID.value,
                        userId = USER_ID.value,
                        entityId = "bench-media-$index",
                        kind = PendingOperationKind.SetFavorite,
                        payload = "true",
                    ),
                )
            }
        }
    }

    private suspend fun benchmarkFixture(recorder: StatementRecorder): BenchmarkFixture {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        val cacheDriver = recorder.wrap(driver)
        val cache = YanamixCache(cacheDriver)
        val settingsStore = BenchSettingsStore()
        val tokenStore = BenchTokenStore()
        settingsStore.writeString(
            "emby.servers",
            """{"servers":[{"id":"${SERVER_ID.value}","name":"Bench","baseUrl":"https://example.test","type":"Emby","session":{"sessionId":"session-1","userId":"${USER_ID.value}","userName":"Bench"}}]}""",
        )
        tokenStore.write(RealServerRepository.tokenKey(SERVER_ID), "token-1")
        val pendingOperationStore = PendingOperationStore(cache, { 1_000L })
        return BenchmarkFixture(
            repository = CachingMediaRepository(
                datasource = UnusedDatasource(),
                sqlCacheLifecycle = SqlCacheLifecycle(cache),
                // CT.5d：与 cache 共用被记录器包装的同一个 driver。
                sharedScopeMediaGc = SharedScopeMediaGc(cacheDriver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()),
                dataChangeBus = RealDataChangeBus(),
                clock = { 1_000L },
                pendingOperationStore = pendingOperationStore,
                storageContext = EmptyCoroutineContext,
            ),
            cache = cache,
            driver = driver,
            pendingOperationStore = pendingOperationStore,
        )
    }

    /** 只数 SQL 语句，不改行为。与 CachingMediaRepositoryTest 的同名范式一致。 */
    private class StatementRecorder {
        private val statements = java.util.concurrent.CopyOnWriteArrayList<String>()

        fun reset() = statements.clear()

        fun count(): Int = statements.size

        /** 按语句首个 FROM/INTO 目标聚合，给出「哪条查询贡献了多少次」。 */
        fun breakdown(): String = statements
            .groupingBy { sql -> sql.lineSequence().first { it.isNotBlank() }.trim().take(48) }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .joinToString("; ") { "${it.value}x ${it.key}" }

        fun wrap(delegate: SqlDriver): SqlDriver = object : SqlDriver by delegate {
            override fun execute(
                identifier: Int?,
                sql: String,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<Long> {
                statements += sql
                return delegate.execute(identifier, sql, parameters, binders)
            }

            override fun <R> executeQuery(
                identifier: Int?,
                sql: String,
                mapper: (SqlCursor) -> QueryResult<R>,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<R> {
                statements += sql
                return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
            }
        }
    }

    /** CacheOnly 读必须零网络，故本桩的每个方法被调用即为缺陷。 */
    private class UnusedDatasource : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("bench"), DatasourceKind.MediaServer, "Bench")
        override val capabilities = DatasourceCapabilities()

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> = unused()
        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> = unused()
        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> =
            DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> = unused()
        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> = unused()
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unused()
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unused()
        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> = unused()
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> = unused()
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> = unused()
        override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef): DatasourceResult<PersonDetail> = unused()
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> = unused()
        override suspend fun playback(
            session: DatasourceAuthSession,
            request: DatasourcePlaybackRequest,
        ): DatasourceResult<DatasourcePlayback> = unused()
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null

        private fun unused(): Nothing = error("CacheOnly benchmark read must not touch the network")
    }

    private class BenchSettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        override suspend fun readString(key: String): String? = strings[key]
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = booleans[key]
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) booleans.remove(key) else booleans[key] = value
        }
    }

    private class BenchTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private fun cacheOnly(): MediaQuery = MediaQuery(SERVER_ID, cachePolicy = CachePolicy.CacheOnly)

    private fun <T> assertSuccess(result: DomainResult<T>): T = assertIs<DomainResult.Success<T>>(result).value

    private fun benchmarkEnabled(): Boolean = System.getProperty(BENCH_PROPERTY) == "1"

    private companion object {
        const val BENCH_PROPERTY = "yanamix.bench.derivedRead"
        const val SKIP_PREFIX = "P5N_2FA SKIPPED"
        const val LIBRARY_COUNT = 10
        const val PENDING_ROWS = 20
        val SERVER_ID = ServerId("server-1")
        val USER_ID = UserId("user-1")
    }
}
