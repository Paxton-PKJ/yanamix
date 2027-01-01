package me.paxton.yanamix.data.media

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.CacheRead
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.MediaMembershipStore
import me.paxton.yanamix.data.cache.MediaSummaryBatchSize
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.cachedMediaJson
import me.paxton.yanamix.data.cache.toPayload
import me.paxton.yanamix.data.server.RealServerRepository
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
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

/**
 * IN 列表分批与浏览快照监听（工作记录 c521d49c 第 5、6 项）。
 *
 * 桌面 sqlite-jdbc 的宿主参数上限远高于 999，复现不了 Android 旧系统库（SQLite 3.32.0 之前默认 999）
 * 上的失败。因此这里不靠「执行失败」判红，而是记录每条语句的实际绑定参数数，断言：
 * 1. 没有任何语句超过 [LegacyAndroidVariableLimit]；
 * 2. 同一查询按 [MediaSummaryBatchSize] 分批，批数为 ceil(N/900)；
 * 3. 分批后的读写结果与输入逐条一致（分批只是实现细节，不截断、不丢行）。
 * 规模 N 只是夹具大小，不是产品上限。
 */
class CacheBindParameterBatchingTest {
    @Test
    fun browseRefreshWithMoreThanOneBatchKeepsEveryStatementWithinLegacyLimit() = runTest {
        val fixture = fixture()
        val count = MediaSummaryBatchSize * 2 + 1
        val first = (0 until count).map { item("browse-$it") }
        fixture.datasource.browseItems = first
        assertEquals(first.map { it.ref }, assertSuccess(fixture.repository.browseOnce(forceRefresh())).map { it.ref })

        // 第二次刷新：一半旧条目退出、一半新条目进入，覆盖退休删除、图片替换与重投影。
        val second = first.drop(count / 2) + (0 until count / 2).map { item("browse-new-$it") }
        fixture.datasource.browseItems = second
        fixture.recorder.reset()
        assertEquals(second.map { it.ref }, assertSuccess(fixture.repository.browseOnce(forceRefresh())).map { it.ref })
        fixture.assertWithinLegacyLimit("second refresh")

        fixture.recorder.reset()
        val cached = assertSuccess(fixture.repository.browseOnce(MediaQuery(SERVER_ID, cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(second, cached)
        fixture.assertWithinLegacyLimit("cache-only read")
        // 每次快照读，有效用户态与来源图片查询各按批发出 ceil(N/900) 次，批内 id 数为 900、900、1。
        val snapshotReads = fixture.recorder.count(SNAPSHOT_SQL)
        assertTrue(snapshotReads > 0, "the cache-only read must reach the snapshot query")
        val expectedBatchSizes = batchSizes(count)
        assertEquals(
            List(snapshotReads) { expectedBatchSizes }.flatten().sorted(),
            fixture.recorder.parameterCounts(EFFECTIVE_USER_STATE_SQL).map { it - 2 }.sorted(),
        )
        assertEquals(
            List(snapshotReads) { expectedBatchSizes }.flatten().sorted(),
            fixture.recorder.parameterCounts(SOURCE_IMAGE_SELECT_SQL).map { it - 4 }.sorted(),
        )
    }

    @Test
    fun retiringAnOlderQueryVersionWithManyDetailRootsKeepsProtectionWithinLegacyLimit() = runTest {
        // 详情根（剧集的全部集 id）是退休删除的保护集。它随缓存的详情增长，不能作为一条 NOT IN 参数列表发出。
        val fixture = fixture()
        val episodes = (0 until MediaSummaryBatchSize * 2 + 1).map { episode("root-episode-$it") }
        val detail = seriesDetail(episodes)
        fixture.datasource.detail = detail
        assertSuccess(fixture.repository.details(detail.ref))
        fixture.datasource.browseItems = listOf(item("current-0"))
        val query = forceRefresh()
        val scope = CacheScope(SERVER_ID, USER_ID)
        assertSuccess(fixture.repository.browseOnce(query))

        val currentKey = fixture.singleString("SELECT cache_key FROM CacheMetadata WHERE cache_key LIKE 'browse:v9:%'")
        val oldKey = query.legacyBrowseV8CacheKey(scope)
        val oldFamily = oldKey.replaceFirst("browse:v8:", "browse:")
        assertTrue(currentKey.endsWith("::"))
        assertFalse(oldKey.endsWith("::"))
        val protectedId = episodes.first().id.value
        fixture.seedOldVersion(oldKey, oldFamily, mediaIds = listOf(protectedId, "old-only"))

        fixture.datasource.browseItems = listOf(item("current-1"))
        fixture.recorder.reset()
        assertSuccess(fixture.repository.browseOnce(query))
        fixture.assertWithinLegacyLimit("retire older version")

        assertEquals(0L, fixture.count("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = '$oldKey'"))
        // 受保护的详情根贡献与图片保留；未受保护的旧版本贡献、媒体图片与非媒体图片删除。
        assertEquals(1L, fixture.count("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE source_key = '$oldKey' AND media_id = '$protectedId'"))
        assertEquals(0L, fixture.count("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE source_key = '$oldKey' AND media_id = 'old-only'"))
        assertEquals(1L, fixture.count("SELECT COUNT(*) FROM CachedMediaImage WHERE source_key = '$oldKey' AND owner_kind = 'Media' AND owner_id = '$protectedId'"))
        assertEquals(0L, fixture.count("SELECT COUNT(*) FROM CachedMediaImage WHERE source_key = '$oldKey' AND owner_kind = 'Media' AND owner_id = 'old-only'"))
        assertEquals(0L, fixture.count("SELECT COUNT(*) FROM CachedMediaImage WHERE source_key = '$oldKey' AND owner_kind = 'Library'"))
    }

    @Test
    fun browseSnapshotReemitsWhenOnlyThePendingQueueChanges() = runTest {
        // 离线切换收藏只写 PendingOperation。快照读本来就把队列覆盖到有效用户态上，但订阅若不依赖
        // PendingOperation 表，入队后列表不会重发，界面停在旧收藏态。
        val fixture = fixture()
        val target = item("pending-favorite").copy(isFavorite = false)
        fixture.datasource.browseItems = listOf(target)
        assertSuccess(fixture.repository.browseOnce(forceRefresh()))
        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(SERVER_ID, cachePolicy = CachePolicy.CacheOnly))
                .collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertEquals(false, emissions.last().value!!.single().isFavorite)

        assertSuccess(fixture.repository.setFavorite(target.ref, true))
        testScheduler.runCurrent()

        assertEquals(1L, fixture.count("SELECT COUNT(*) FROM PendingOperation"))
        assertEquals(true, emissions.last().value!!.single().isFavorite)
        assertEquals(0, fixture.datasource.favoriteCalls, "the queue owns delivery; the repository must not call the server")
        job.cancel()
    }

    @Test
    fun seriesDetailWithMoreThanOneBatchOfEpisodesReadsAndObservesWithinLegacyLimit() = runTest {
        val fixture = fixture()
        val episodes = (0 until MediaSummaryBatchSize * 2 + 1).map { episode("episode-$it") }
        val detail = seriesDetail(episodes)
        fixture.datasource.detail = detail
        fixture.recorder.reset()
        assertSuccess(fixture.repository.details(detail.ref))
        fixture.assertWithinLegacyLimit("detail write")

        fixture.recorder.reset()
        assertEquals(detail.episodes.map { it.id }, assertSuccess(fixture.repository.cachedDetail(detail.ref)).episodes.map { it.id })
        fixture.assertWithinLegacyLimit("detail cached read")

        fixture.recorder.reset()
        val observed = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(detail.ref).collect { observed += it }
        }
        testScheduler.runCurrent()
        assertEquals(detail.episodes.map { it.id }, observed.first { it.value != null }.value!!.episodes.map { it.id })
        fixture.assertWithinLegacyLimit("detail observation")
        job.cancel()
    }

    @Test
    fun unplayedItemCountOverMoreThanOneBatchStaysWithinLegacyLimit() = runTest {
        val fixture = fixture()
        val ids = (0 until MediaSummaryBatchSize * 2 + 1).map { MediaId("unplayed-$it") }
        fixture.recorder.reset()
        assertEquals(ids.size, MediaMembershipStore(fixture.cache).unplayedItemCount(SERVER_ID, USER_ID, ids))
        fixture.assertWithinLegacyLimit("unplayed count")
        assertEquals(ceilDiv(ids.size, MediaSummaryBatchSize), fixture.recorder.count(EFFECTIVE_USER_STATE_SQL))
    }

    @Test
    fun readCachedDetailsOverMoreThanOneBatchStaysWithinLegacyLimitAndPreservesReadStates() = runTest {
        val fixture = fixture()
        val scope = CacheScope(SERVER_ID, USER_ID)
        val count = MediaSummaryBatchSize * 2 + 1
        val refs = (0 until count).map { MediaRef(SERVER_ID, MediaId("detail-$it")) }
        val hitCount = count - 4
        fixture.cache.transaction {
            for (i in 0 until hitCount) {
                val ref = refs[i]
                val detail = MediaDetail(
                    ref = ref,
                    title = "Detail $i",
                    type = MediaType.Movie,
                    libraryId = LIBRARY_ID,
                    isFavorite = false,
                )
                fixture.cache.cachedMediaDetailQueries.insertOrReplace(
                    SERVER_ID.value,
                    USER_ID.value,
                    ref.mediaId.value,
                    cachedMediaJson.encodeToString(detail.toPayload()),
                    CachedMediaDetailPayload.VERSION,
                    1_000L,
                )
                fixture.cache.cachedMediaUserStateQueries.insertOrReplace(
                    server_id = SERVER_ID.value,
                    user_id = USER_ID.value,
                    media_id = ref.mediaId.value,
                    watched_status = "Unwatched",
                    playback_position_ms = null,
                    playback_duration_ms = null,
                    last_played_epoch_ms = null,
                    is_favorite = 0L,
                    unplayed_item_count = null,
                    cached_at_epoch_ms = 1_000L,
                )
            }
            // hitCount: missing row -> CacheRead.Miss
            // hitCount + 1: wrong payload_version -> CacheRead.Miss
            fixture.cache.cachedMediaDetailQueries.insertOrReplace(
                SERVER_ID.value, USER_ID.value, refs[hitCount + 1].mediaId.value, "{}", -1L, 1_000L,
            )
            // hitCount + 2: malformed JSON -> CacheRead.Corrupt
            fixture.cache.cachedMediaDetailQueries.insertOrReplace(
                SERVER_ID.value,
                USER_ID.value,
                refs[hitCount + 2].mediaId.value,
                "{bad-json",
                CachedMediaDetailPayload.VERSION,
                1_000L,
            )
            // hitCount + 3: valid payload without authoritative user state -> CacheRead.Corrupt
            val noUserStateDetail = MediaDetail(
                ref = refs[hitCount + 3],
                title = "No user state",
                type = MediaType.Movie,
                libraryId = LIBRARY_ID,
            )
            fixture.cache.cachedMediaDetailQueries.insertOrReplace(
                SERVER_ID.value,
                USER_ID.value,
                refs[hitCount + 3].mediaId.value,
                cachedMediaJson.encodeToString(noUserStateDetail.toPayload()),
                CachedMediaDetailPayload.VERSION,
                1_000L,
            )
        }

        val snapshots = MediaCacheSnapshots(SqlCacheLifecycle(fixture.cache), EmptyCoroutineContext)
        fixture.recorder.reset()
        val results = snapshots.readCachedDetails(scope, refs)
        fixture.assertWithinLegacyLimit("readCachedDetails")

        assertEquals(count, results.size)
        for (i in 0 until hitCount) {
            val hit = assertIs<CacheRead.Hit<MediaDetail>>(results[refs[i]])
            assertEquals(refs[i], hit.value.ref)
        }
        assertEquals(CacheRead.Miss, results[refs[hitCount]])
        assertEquals(CacheRead.Miss, results[refs[hitCount + 1]])
        assertIs<CacheRead.Corrupt>(results[refs[hitCount + 2]])
        assertIs<CacheRead.Corrupt>(results[refs[hitCount + 3]])

        assertEquals(
            ceilDiv(count, MediaSummaryBatchSize),
            fixture.recorder.count(DETAIL_SELECT_BY_IDS_SQL),
        )
        // Decoded hits are hitCount + 1 (including hitCount + 3 which decoded JSON before failing user-state lookup).
        assertEquals(
            ceilDiv(hitCount + 1, MediaSummaryBatchSize),
            fixture.recorder.count(EFFECTIVE_USER_STATE_SQL),
        )
    }

    private class Fixture(
        val repository: CachingMediaRepository,
        val cache: YanamixCache,
        val driver: JdbcSqliteDriver,
        val recorder: ParameterRecorder,
        val datasource: ControlledDatasource,
    ) {
        fun assertWithinLegacyLimit(stage: String) {
            val oversized = recorder.statements.filter { it.parameters > LegacyAndroidVariableLimit }
            assertTrue(
                oversized.isEmpty(),
                "$stage: ${oversized.size} statements bind more than $LegacyAndroidVariableLimit parameters, e.g. " +
                    oversized.take(3).joinToString { "${it.parameters} -> ${it.sql.normalized().take(120)}" },
            )
        }

        fun singleString(sql: String): String = driver.executeQuery(null, sql, { cursor ->
            check(cursor.next().value)
            QueryResult.Value(requireNotNull(cursor.getString(0)))
        }, 0).value

        fun count(sql: String): Long = driver.executeQuery(null, sql, { cursor ->
            check(cursor.next().value)
            QueryResult.Value(requireNotNull(cursor.getLong(0)))
        }, 0).value

        /** 在同一 family 下造一个旧版本快照：元数据、两条贡献、两张媒体图片与一张库图片。 */
        fun seedOldVersion(oldKey: String, family: String, mediaIds: List<String>) {
            val server = SERVER_ID.value
            val user = USER_ID.value
            driver.execute(null, "INSERT INTO CacheMetadata (cache_key, server_id, user_id, family_key, last_refresh_epoch_ms) VALUES ('$oldKey', '$server', '$user', '$family', 1)", 0)
            driver.execute(null, "INSERT INTO CachedMediaContributionCommit DEFAULT VALUES", 0)
            for (mediaId in mediaIds) {
                driver.execute(
                    null,
                    "INSERT INTO CachedMediaItemContribution (server_id, user_id, media_id, source_key, source_kind, commit_id, title, type, cached_at_epoch_ms) " +
                        "VALUES ('$server', '$user', '$mediaId', '$oldKey', 'Browse', (SELECT MAX(commit_id) FROM CachedMediaContributionCommit), 'Old $mediaId', 'Movie', 1)",
                    0,
                )
                driver.execute(
                    null,
                    "INSERT INTO CachedMediaImage (server_id, user_id, owner_kind, owner_id, source_key, source_kind, url, kind, cached_at_epoch_ms) " +
                        "VALUES ('$server', '$user', 'Media', '$mediaId', '$oldKey', 'Browse', 'old-$mediaId', 'Primary', 1)",
                    0,
                )
            }
            driver.execute(
                null,
                "INSERT INTO CachedMediaImage (server_id, user_id, owner_kind, owner_id, source_key, source_kind, url, kind, cached_at_epoch_ms) " +
                    "VALUES ('$server', '$user', 'Library', 'old-library', '$oldKey', 'Browse', 'old-library', 'Primary', 1)",
                0,
            )
        }
    }

    private suspend fun fixture(): Fixture {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        val recorder = ParameterRecorder()
        val cacheDriver = recorder.wrap(driver)
        val cache = YanamixCache(cacheDriver)
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        settingsStore.writeString(
            "emby.servers",
            """{"servers":[{"id":"${SERVER_ID.value}","name":"Batch","baseUrl":"https://example.test","type":"Emby","session":{"sessionId":"session-1","userId":"${USER_ID.value}","userName":"Batch"}}]}""",
        )
        tokenStore.write(RealServerRepository.tokenKey(SERVER_ID), "token-1")
        val datasource = ControlledDatasource()
        val clock = { 1_000L }
        return Fixture(
            repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = SqlCacheLifecycle(cache),
                sharedScopeMediaGc = SharedScopeMediaGc(cacheDriver),
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = CoroutineScope(SupervisorJob()),
                dataChangeBus = RealDataChangeBus(),
                clock = clock,
                pendingOperationStore = PendingOperationStore(cache, clock),
                storageContext = EmptyCoroutineContext,
            ),
            cache = cache,
            driver = driver,
            recorder = recorder,
            datasource = datasource,
        )
    }

    private data class RecordedStatement(val sql: String, val parameters: Int, val isQuery: Boolean)

    /** 只记录语句与绑定参数数，不改变行为。 */
    private class ParameterRecorder {
        val statements = java.util.concurrent.CopyOnWriteArrayList<RecordedStatement>()

        fun reset() = statements.clear()

        fun count(marker: String): Int = statements.count { it.isQuery && marker in it.sql.normalized() }

        fun parameterCounts(marker: String): List<Int> =
            statements.filter { it.isQuery && marker in it.sql.normalized() }.map { it.parameters }

        fun wrap(delegate: SqlDriver): SqlDriver = object : SqlDriver by delegate {
            override fun execute(
                identifier: Int?,
                sql: String,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<Long> {
                statements += RecordedStatement(sql, parameters, isQuery = false)
                return delegate.execute(identifier, sql, parameters, binders)
            }

            override fun <R> executeQuery(
                identifier: Int?,
                sql: String,
                mapper: (SqlCursor) -> QueryResult<R>,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<R> {
                statements += RecordedStatement(sql, parameters, isQuery = true)
                return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
            }
        }
    }

    /** 浏览与详情由用例设定；其余端点在本测试中被调用即为缺陷。 */
    private class ControlledDatasource : MediaDatasource {
        var browseItems: List<MediaItem> = emptyList()
        var detail: MediaDetail? = null
        var favoriteCalls = 0
            private set

        override val identity = DatasourceIdentity(DatasourceId("batching"), DatasourceKind.MediaServer, "Batching")
        override val capabilities = DatasourceCapabilities()

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> = unused()
        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> = unused()
        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> =
            DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> = unused()
        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> = unused()
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unused()
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> =
            DatasourceResult.Success(PagedResult(browseItems, totalRecordCount = browseItems.size))
        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> = unused()
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> = unused()
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> =
            DatasourceResult.Success(requireNotNull(detail) { "detail not configured" })
        override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef): DatasourceResult<PersonDetail> = unused()
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> {
            favoriteCalls++
            return DatasourceResult.Success(Unit)
        }
        override suspend fun playback(
            session: DatasourceAuthSession,
            request: DatasourcePlaybackRequest,
        ): DatasourceResult<DatasourcePlayback> = unused()
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null

        private fun unused(): Nothing = error("endpoint not used by the batching tests")
    }

    private class MemorySettingsStore : SettingsStore {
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

    private class MemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private fun item(id: String): MediaItem = MediaItem(
        ref = MediaRef(SERVER_ID, MediaId(id)),
        title = "Item $id",
        type = MediaType.Movie,
        libraryId = LIBRARY_ID,
        images = listOf(MediaImage("image-$id")),
        isFavorite = true,
    )

    private fun episode(id: String): EpisodeSummary = EpisodeSummary(id = MediaId(id), title = "Episode $id")

    private fun seriesDetail(episodes: List<EpisodeSummary>): MediaDetail = MediaDetail(
        ref = MediaRef(SERVER_ID, MediaId("long-series")),
        title = "Long series",
        type = MediaType.Series,
        libraryId = LIBRARY_ID,
        episodes = episodes,
    )

    private fun forceRefresh(): MediaQuery = MediaQuery(SERVER_ID, cachePolicy = CachePolicy.ForceRefresh)

    /** 构造升级前的真实 browse:v8 键（不含 v9 追加的 genreName 与 tagId 两段）。 */
    private fun MediaQuery.legacyBrowseV8CacheKey(scope: CacheScope): String = buildString {
        append("browse:v8:").append(scope.serverId.value).append(":").append(scope.userId.value)
        append(":").append(libraryId?.value.orEmpty())
        append(":").append(genreId?.value.orEmpty())
        append(":").append(mediaTypes.map { it.name }.sorted().joinToString(","))
        append(":").append(recursive?.toString().orEmpty())
        append(":").append(sort?.field?.name.orEmpty())
        append(":").append(sort?.direction?.name.orEmpty())
        append(":").append(page.offset)
        append(":").append(page.limit?.toString().orEmpty())
        append(":").append(favoritePeople)
    }

    private fun <T> assertSuccess(result: DomainResult<T>): T = assertIs<DomainResult.Success<T>>(result).value

    private fun ceilDiv(a: Int, b: Int): Int = (a + b - 1) / b

    private fun batchSizes(count: Int): List<Int> = (0 until count).chunked(MediaSummaryBatchSize).map { it.size }

    private companion object {
        /**
         * SQLite 3.32.0 之前 `SQLITE_MAX_VARIABLE_NUMBER` 的默认值；Android 驱动随系统库变化，
         * 不能假定新值（依据同 [MediaSummaryBatchSize]）。这是断言用的平台下限，不是产品上限。
         */
        const val LegacyAndroidVariableLimit = 999
        const val EFFECTIVE_USER_STATE_SQL = "FROM CachedMediaUserState WHERE server_id = ? AND user_id = ? AND media_id IN"
        const val DETAIL_SELECT_BY_IDS_SQL = "FROM CachedMediaDetail WHERE server_id = ? AND user_id = ? AND media_id IN"
        const val SOURCE_IMAGE_SELECT_SQL = "owner_kind = ? AND source_key = ? AND owner_id IN"
        const val SNAPSHOT_SQL = "FROM CacheMetadata AS metadata LEFT JOIN CachedQueryResult AS result"
        val SERVER_ID = ServerId("server-1")
        val USER_ID = UserId("user-1")
        val LIBRARY_ID = LibraryId("library-1")
    }
}

private fun String.normalized(): String = trim().replace(Regex("\\s+"), " ")
