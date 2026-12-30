package me.paxton.yanamix.datasource.emby

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceServerNameRequest
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaCollectionCounts
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.platform.api.logging.currentTraceId
import me.paxton.yanamix.platform.api.logging.withNewTrace

/**
 * P5o.5a 契约测试（ADR-0069 §4.8.5a）：追踪装饰器必须覆写 [MediaDatasource] 的**每一个**方法，
 * 含带默认实现的。否则接口默认实现会把调用拆回单条方法、绕开被装饰者的批量/特化实现——
 * `TracingMediaDatasource` 曾缺 `details(refs)` 覆写，使 ADR-0069 §4.4 的「一次 `Ids=` 批量补齐」
 * 在生产从未生效（真机表现为 user 轴增量后几十条连续 `/Items/{id}` 单请求，P5n .2g 取证）。
 */
class TracingMediaDatasourceContractTest {
    private fun session(): DatasourceAuthSession = DatasourceAuthSession(
        sessionId = "session-1",
        serverId = ServerId("server-1"),
        serverUrl = "https://example.test",
        user = DatasourceUser(UserId("user-1"), "Demo"),
        authState = DatasourceAuthState.Authenticated,
        accessToken = "token-1",
    )

    private fun detail(id: String): MediaDetail = MediaDetail(
        ref = MediaRef(ServerId("server-1"), me.paxton.yanamix.domain.id.MediaId(id)),
        title = "Detail $id",
        type = MediaType.Movie,
    )

    /** 记录型 fake：单条与批量 details 各自计数，批量方法必须被独立观察到。 */
    private class RecordingDelegate(
        val batchDetailsTraceIds: MutableList<String?> = mutableListOf(),
        val playbackSeriesContextTraceIds: MutableList<String?> = mutableListOf(),
    ) : MediaDatasource {
        var batchDetailsCalls = 0
            private set
        var singleDetailsCalls = 0
            private set
        var playbackSeriesContextCalls = 0
            private set
        val batchDetails: MutableList<MediaDetail> = mutableListOf()

        override val identity = DatasourceIdentity(DatasourceId("test"), DatasourceKind.MediaServer, "Test")
        override val capabilities = DatasourceCapabilities()

        override suspend fun testConnection(request: DatasourceConnectionRequest) = unsupported<Unit>()
        override suspend fun authenticate(request: DatasourceAuthRequest) = unsupported<DatasourceAuthSession>()
        override suspend fun restoreSession(session: DatasourceAuthSession) = DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession) = unsupported<Unit>()
        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery) = unsupported<List<LibrarySummary>>()
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery) = unsupported<PagedResult<MediaItem>>()
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery) = unsupported<PagedResult<MediaItem>>()
        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery) = unsupported<List<Genre>>()
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery) = unsupported<PagedResult<MediaItem>>()
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
            singleDetailsCalls++
            return DatasourceResult.Success(detail(ref.mediaId.value))
        }

        override suspend fun playbackSeriesContext(
            session: DatasourceAuthSession,
            seriesRef: MediaRef,
        ): DatasourceResult<MediaDetail> {
            playbackSeriesContextCalls++
            playbackSeriesContextTraceIds += currentTraceId()
            return DatasourceResult.Success(detail(seriesRef.mediaId.value))
        }

        override suspend fun details(session: DatasourceAuthSession, refs: List<MediaRef>): DatasourceResult<List<MediaDetail>> {
            batchDetailsCalls++
            batchDetailsTraceIds += currentTraceId()
            val details = refs.map { detail(it.mediaId.value) }
            batchDetails += details
            return DatasourceResult.Success(details)
        }

        override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef) = unsupported<PersonDetail>()
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean) = unsupported<Unit>()
        override suspend fun playback(session: DatasourceAuthSession, request: DatasourcePlaybackRequest) = unsupported<DatasourcePlayback>()
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null

        private fun <T> unsupported(): DatasourceResult<T> =
            DatasourceResult.Failure(DatasourceError.Unsupported("not used"))

        private fun detail(id: String): MediaDetail = MediaDetail(
            ref = MediaRef(ServerId("server-1"), me.paxton.yanamix.domain.id.MediaId(id)),
            title = "Detail $id",
            type = MediaType.Movie,
        )
    }

    @Test
    fun batchDetailsForwardsToDelegateBatchOnceInsteadOfPerItemLoop() = runTest {
        val delegate = RecordingDelegate()
        val refs = (1..3).map { MediaRef(ServerId("server-1"), me.paxton.yanamix.domain.id.MediaId("media-$it")) }

        val result = TracingMediaDatasource(delegate).details(session(), refs)

        assertTrue(result is DatasourceResult.Success, "批量 details 必须成功返回")
        assertEquals(1, delegate.batchDetailsCalls, "批量补取必须转发到被装饰者的批量实现一次")
        assertEquals(0, delegate.singleDetailsCalls, "不得拆成逐条请求")
        assertEquals((result as DatasourceResult.Success).value, delegate.batchDetails)
    }

    @Test
    fun everyMediaDatasourceMethodIsOverriddenByTracingDecorator() {
        // 只比接口本身的 declaredMethods（DefaultImpls 静态方法首参是接口自身，排除在比较来源之外）。
        // JVM 上 suspend 方法末尾多一个 Continuation 参数，接口与覆写两侧都有，直接比 parameterTypes。
        val overridden = TracingMediaDatasource::class.java.declaredMethods
            .filter { !it.isSynthetic && !it.isBridge && !it.name.contains("$") }
            .map { it.name to it.parameterTypes.toList() }
            .toSet()
        val missing = MediaDatasource::class.java.declaredMethods
            .filter { !it.isSynthetic && !it.isBridge && !it.name.contains("$") }
            .map { it.name to it.parameterTypes.toList() }
            .filterNot { it in overridden }
        assertTrue(
            missing.isEmpty(),
            "装饰器未覆写: " + missing.joinToString("; ") { (name, types) ->
                "$name(${types.joinToString(",") { it.simpleName }})"
            },
        )
    }

    @Test
    fun batchDetailsReusesCallerTraceId() = runTest {
        val delegate = RecordingDelegate()
        val refs = listOf(MediaRef(ServerId("server-1"), me.paxton.yanamix.domain.id.MediaId("media-1")))

        withNewTrace {
            val outer = currentTraceId()
            TracingMediaDatasource(delegate).details(session(), refs)
            assertNotNull(outer)
            assertEquals(1, delegate.batchDetailsTraceIds.size, "批量路径必须被观察到一次")
            assertEquals(outer, delegate.batchDetailsTraceIds.single(), "装饰器有则复用：批量 details 须沿用外层 traceId")
        }
    }

    @Test
    fun playbackSeriesContextForwardsToDelegateAndReusesCallerTraceId() = runTest {
        val delegate = RecordingDelegate()
        val seriesRef = MediaRef(ServerId("server-1"), me.paxton.yanamix.domain.id.MediaId("series-1"))

        withNewTrace {
            val outer = currentTraceId()
            val result = TracingMediaDatasource(delegate).playbackSeriesContext(session(), seriesRef)
            assertTrue(result is DatasourceResult.Success)
            assertEquals(1, delegate.playbackSeriesContextCalls)
            assertEquals(0, delegate.singleDetailsCalls)
            assertNotNull(outer)
            assertEquals(outer, delegate.playbackSeriesContextTraceIds.single())
        }
    }
}
