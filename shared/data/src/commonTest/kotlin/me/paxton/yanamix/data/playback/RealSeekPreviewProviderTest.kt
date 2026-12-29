package me.paxton.yanamix.data.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceSeekPreviewImageRequest
import me.paxton.yanamix.datasource.api.DatasourceSeekPreviewIndex
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.datasource.api.SeekPreviewFrame
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class RealSeekPreviewProviderTest {
    private val serverId = ServerId("server-1")
    private val mediaRef = MediaRef(serverId, MediaId("media-1"))
    private val otherRef = MediaRef(serverId, MediaId("media-2"))

    @Test
    fun sameSamplingFrameIsFetchedOnlyOnceAndIndexIsQueriedOnce() = runTest {
        // 帧间隔 30s：61.2s / 63.8s / 66.1s 都落在 60s 那一帧的采样区间内，应命中同一张图。
        val datasource = FakeDatasource(index = evenlySpacedIndex(count = 8, stepSeconds = 30))
        val provider = provider(datasource)

        val first = provider.previewImageUrl(mediaRef, 61_200.milliseconds)
        val second = provider.previewImageUrl(mediaRef, 63_800.milliseconds)
        val third = provider.previewImageUrl(mediaRef, 66_100.milliseconds)

        // 同一帧 → 同一个 URL → 图片层天然复用缓存，不会重复下载。
        assertEquals("image/media-1/2", first)
        assertEquals(first, second)
        assertEquals(first, third)
        // 索引每条媒体只拉一次，与鼠标移动次数无关。
        assertEquals(1, datasource.indexCalls)
    }

    @Test
    fun nearestFrameWinsAcrossTheMidpoint() = runTest {
        val provider = provider(FakeDatasource(index = evenlySpacedIndex(count = 12, stepSeconds = 10)))

        // 中点之前归前一帧，之后归后一帧——「就近」而非「向下取整」。
        assertEquals("image/media-1/6", provider.previewImageUrl(mediaRef, 64_900.milliseconds))
        assertEquals("image/media-1/7", provider.previewImageUrl(mediaRef, 65_100.milliseconds))
    }

    @Test
    fun emptyFrameListIsTreatedAsUnavailableAndNotRetried() = runTest {
        // 实测 Emby 未生成缩略图时返回 200 + 空列表（不是 404），这是「该媒体没有」的正常信号。
        val datasource = FakeDatasource(index = DatasourceSeekPreviewIndex(frames = emptyList()))
        val provider = provider(datasource)

        assertNull(provider.previewImageUrl(mediaRef, 10.seconds))
        assertNull(provider.previewImageUrl(mediaRef, 20.seconds))
        assertNull(provider.previewImageUrl(mediaRef, 30.seconds))

        // 加闩后不再重复请求已知不存在的索引（避免鼠标移动造成请求风暴）。
        assertEquals(1, datasource.indexCalls)
    }

    @Test
    fun unsupportedDatasourceIsNotRetried() = runTest {
        val datasource = FakeDatasource(
            indexResult = DatasourceResult.Failure(DatasourceError.Unsupported("no preview")),
        )
        val provider = provider(datasource)

        assertNull(provider.previewImageUrl(mediaRef, 10.seconds))
        assertNull(provider.previewImageUrl(mediaRef, 20.seconds))

        assertEquals(1, datasource.indexCalls)
    }

    @Test
    fun requestFailureDoesNotThrowAndIsNotRetried() = runTest {
        val datasource = FakeDatasource(
            indexResult = DatasourceResult.Failure(DatasourceError.ResponseFailure("boom", statusCode = 500)),
        )
        val provider = provider(datasource)

        // 失败只表现为「没有图」，不抛异常、不影响播放。
        assertNull(provider.previewImageUrl(mediaRef, 10.seconds))
        assertNull(provider.previewImageUrl(mediaRef, 11.seconds))
        assertEquals(1, datasource.indexCalls)
    }

    @Test
    fun forgetClearsPerMediaStateSoNextMediaIsProbedIndependently() = runTest {
        val datasource = FakeDatasource(index = evenlySpacedIndex(count = 4, stepSeconds = 10))
        val provider = provider(datasource)

        assertNotNull(provider.previewImageUrl(mediaRef, 10.seconds))
        assertEquals(1, datasource.indexCalls)

        // 换集：旧媒体状态释放，新媒体独立探测，不复用上一条的帧索引。
        provider.forget(mediaRef)
        assertEquals("image/media-2/1", provider.previewImageUrl(otherRef, 10.seconds))
        assertEquals(2, datasource.indexCalls)
    }

    @Test
    fun missingSessionYieldsNoPreviewWithoutQueryingDatasource() = runTest {
        val datasource = FakeDatasource(index = evenlySpacedIndex(count = 4, stepSeconds = 10))
        val provider = provider(datasource, writeSession = false)

        assertNull(provider.previewImageUrl(mediaRef, 10.seconds))
        assertEquals(0, datasource.indexCalls)
    }

    private fun evenlySpacedIndex(count: Int, stepSeconds: Int) = DatasourceSeekPreviewIndex(
        frames = (0 until count).map { i ->
            SeekPreviewFrame(index = i, position = (i * stepSeconds).seconds, cacheTag = "tag-$i")
        },
        aspectRatio = 16.0 / 9.0,
    )

    private suspend fun provider(
        datasource: FakeDatasource,
        writeSession: Boolean = true,
    ): RealSeekPreviewProvider {
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        if (writeSession) {
            settingsStore.writeString(
                "emby.servers",
                """
                {"servers":[{"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://example.test","session":{"sessionId":"session-1","userId":"user-1","userName":"Demo"}}]}
                """.trimIndent(),
            )
            tokenStore.write(RealServerRepository.tokenKey(serverId), "token-1")
        }
        return RealSeekPreviewProvider(
            datasource = datasource,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
        )
    }

    private class FakeDatasource(
        private val index: DatasourceSeekPreviewIndex? = null,
        private val indexResult: DatasourceResult<DatasourceSeekPreviewIndex>? = null,
    ) : MediaDatasource {
        var indexCalls: Int = 0
            private set

        override val identity = DatasourceIdentity(DatasourceId("emby"), DatasourceKind.MediaServer, "Emby")
        override val capabilities = DatasourceCapabilities()

        override suspend fun seekPreviewIndex(
            session: DatasourceAuthSession,
            ref: MediaRef,
        ): DatasourceResult<DatasourceSeekPreviewIndex> {
            indexCalls++
            return indexResult ?: DatasourceResult.Success(index ?: DatasourceSeekPreviewIndex(emptyList()))
        }

        // 用 itemId + 帧序号编码 URL，便于断言「哪一帧被取到了」。
        override fun seekPreviewImageUrl(
            session: DatasourceAuthSession,
            ref: MediaRef,
            request: DatasourceSeekPreviewImageRequest,
        ): String = "image/${ref.mediaId.value}/${request.frame.index}"

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> =
            DatasourceResult.Success(Unit)
        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> = unsupported()
        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> =
            DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> = unsupported()
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> = unsupported()
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> = unsupported()
        override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef): DatasourceResult<PersonDetail> = unsupported()
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> = unsupported()
        override suspend fun playback(
            session: DatasourceAuthSession,
            request: DatasourcePlaybackRequest,
        ): DatasourceResult<DatasourcePlayback> = unsupported()
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null

        private fun <T> unsupported(): DatasourceResult<T> =
            DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))
    }

    private class MemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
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
}
