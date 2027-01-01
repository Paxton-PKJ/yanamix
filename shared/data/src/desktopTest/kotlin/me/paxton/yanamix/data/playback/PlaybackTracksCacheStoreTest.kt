package me.paxton.yanamix.data.playback

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.minutes
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.CachedPlaybackTracksPayload
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.media.CacheCoordinationEvent
import me.paxton.yanamix.data.media.CacheInFlightCoordinator
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.datasource.api.DatasourceAudioTrack
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourcePlaybackSource
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceSubtitleTrack
import me.paxton.yanamix.datasource.api.DatasourceVideoTrack
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PlaybackDelivery
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PlaybackSessionId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.playback.resolver.DefaultPlaybackResolver
import me.paxton.yanamix.playback.session.DefaultPlaybackSessionManager
import me.paxton.yanamix.playback.testing.PlaybackTestMediaPlayerFactory
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack

/**
 * 播放信息「文件固有部分」缓存的读写（ADR-0057）。
 *
 * 本类最重要的一组断言不是「能存能取」，而是**哪些字段绝不能落盘**：uri / requiredHttpHeaders /
 * delivery / selectedTracks / 字幕 url。它们是会话或设备协商的产物，缓存下来就会在下次读出时
 * 变成一份「看着能播、一播就错」的假凭据。
 */
class PlaybackTracksCacheStoreTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { YanamixCache.Schema.create(it) }
    private val cache = YanamixCache(driver)
    private val store = PlaybackTracksCacheStore(cache = cache, clock = { 1_000L })

    private val serverId = ServerId("server-1")
    private val userId = UserId("user-1")
    private val ref = MediaRef(serverId, MediaId("episode-1"))

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    @Test
    fun roundTripsEveryFieldTheTrackCapsuleAndMediaInfoRowsActuallyRender() = runTest {
        write(playback())

        val sources = assertNotNull(store.read(ref, userId))
        val source = sources.single()
        // 文件级：媒体信息栏的文本表逐行读这些。
        assertEquals("file-1", source.id)
        assertEquals("mkv", source.container)
        assertNull(source.mimeType)
        assertEquals("/media/movies/example.mkv", source.path)
        assertEquals(8_589_934_592L, source.sizeBytes)
        // 视频轨：媒体信息栏逐轨卡片 + 选轨胶囊「版本」段的标题都来自这里。
        val video = source.tracks.video.single()
        assertEquals("v1", video.id)
        assertEquals("hevc", video.codec)
        assertEquals(3840, video.width)
        assertEquals(2160, video.height)
        assertEquals(10, video.bitDepth)
        assertEquals("HDR10", video.videoRangeType)
        assertEquals(23.976, video.frameRate)
        assertEquals("1080p HEVC 国语内嵌", video.title)
        // 音轨 / 字幕：选轨胶囊后两段的下拉项。
        val audio = source.tracks.audio.single()
        assertEquals("a1", audio.id)
        assertEquals("truehd", audio.codec)
        assertEquals(8, audio.channels)
        assertEquals("7.1", audio.channelLayout)
        val subtitle = source.tracks.subtitles.single()
        assertEquals("s1", subtitle.id)
        assertEquals("chi", subtitle.language)
        assertTrue(subtitle.isExternal)
    }

    @Test
    fun neverPersistsSessionBoundFieldsBecauseTheyExpireWithTheSession() = runTest {
        // 本轮最关键的一条：会话性字段**在磁盘上根本不存在**，而不是「存了但读的时候记得别用」。
        // 断言直接打在原始 JSON 上——这样即便以后有人给 CachedPlaybackSource 补上 uri 字段，
        // 只要 payload 里没写，这条仍然守得住。
        write(playback())

        val payload = cache.cachedPlaybackTracksQueries
            .selectByMedia(serverId.value, userId.value, ref.mediaId.value)
            .executeAsList()
            .joinToString { it.payload }
        // 这些是本次会话签发的流地址 / 凭据，过期即废。
        assertFalse(payload.contains("https://stream.example.test"), "落盘 payload 不得含 uri: $payload")
        assertFalse(payload.contains("X-Emby-Token"), "落盘 payload 不得含会话 header: $payload")
        assertFalse(payload.contains("secret-token"), "落盘 payload 不得含 token 值: $payload")
        assertFalse(payload.contains("subtitle-delivery"), "落盘 payload 不得含字幕下发地址: $payload")
        // delivery 不是文件属性，而是服务器拿本机 DeviceProfile 协商出的结论，换设备就变。
        // 查 JSON **键**而不是查 "Direct"/"Transcoded" 这两个词：后者会被将来某个 codec 或
        // displayName 里出现的同名子串误判成失败，那种红灯与本条要守的东西无关。
        assertFalse(payload.contains("\"delivery\""), "落盘 payload 不得含 delivery: $payload")
        // selectedTracks 由本地 resolver 依用户偏好算出，不该由缓存冒充。
        assertFalse(payload.contains("selectedTracks"), "落盘 payload 不得含选轨结论: $payload")
        // uri / headers 同理用键判定，与上面按值判定互为双保险（值可能变，键不会）。
        assertFalse(payload.contains("\"uri\""), "落盘 payload 不得含 uri 键: $payload")
        assertFalse(payload.contains("requiredHttpHeaders"), "落盘 payload 不得含 header 键: $payload")
    }

    @Test
    fun readMissIsNullSoTheCallerFallsBackToARealNegotiation() = runTest {
        assertNull(store.read(MediaRef(serverId, MediaId("never-played")), userId))
    }

    @Test
    fun payloadVersionMismatchReadsAsMissRatherThanCorruption() = runTest {
        // 版本不等 = 旧版本写的行本身没错，只是结构已经不认了 ⇒ 未命中，回源重建。
        write(playback())
        val original = assertNotNull(
            cache.cachedPlaybackTracksQueries
                .selectByMedia(serverId.value, userId.value, ref.mediaId.value)
                .executeAsList()
                .singleOrNull(),
        )
        // 只改版本号、payload 保持**合法**：这样「删掉版本判定」会让本例读出 Hit 而不是继续 miss，
        // 红灯才真的能亮（换成非法 JSON 会被解码失败那条路挡住，测不到版本这一关）。
        cache.cachedPlaybackTracksQueries.insertOrReplace(
            server_id = serverId.value,
            user_id = userId.value,
            media_id = ref.mediaId.value,
            source_key = original.source_key,
            position = original.position,
            payload = original.payload,
            payload_version = CachedPlaybackTracksPayload.VERSION + 1,
            cached_at_epoch_ms = 0L,
        )

        assertNull(store.read(ref, userId))
    }

    @Test
    fun undecodablePayloadReadsAsMissInsteadOfHalfASource() = runTest {
        cache.cachedPlaybackTracksQueries.insertOrReplace(
            server_id = serverId.value,
            user_id = userId.value,
            media_id = ref.mediaId.value,
            source_key = "file-1",
            position = 0L,
            payload = "{ this is not json",
            payload_version = CachedPlaybackTracksPayload.VERSION,
            cached_at_epoch_ms = 0L,
        )

        assertNull(store.read(ref, userId))
    }

    @Test
    fun cacheIsScopedPerUserSoASecondAccountNeverSeesTheFirstOnesTracks() = runTest {
        write(playback())

        assertNull(store.read(ref, UserId("someone-else")))
        assertNotNull(store.read(ref, userId))
    }

    @Test
    fun sameFileDirectAndTranscodedVariantsShareOneCacheOwner() = runTest {
        write(
            playback(
                sources = listOf(
                    source(
                        id = "file-1:transcoded",
                        mediaSourceId = "file-1",
                        container = "ts",
                        delivery = PlaybackDelivery.Transcoded,
                    ),
                    source(
                        id = "file-1:direct",
                        mediaSourceId = "file-1",
                        container = "mkv",
                        delivery = PlaybackDelivery.Direct,
                    ),
                ),
            ),
        )

        val sources = assertNotNull(store.read(ref, userId))
        assertEquals(1, sources.size)
        assertEquals("file-1", sources.single().id)
        assertEquals("mkv", sources.single().container, "同文件变体必须优先缓存 direct 文件属性，而非依赖返回顺序")
    }

    @Test
    fun differentFilesCoexistAndACompleteRefreshRemovesMissingFiles() = runTest {
        write(
            playback(sources = listOf(source(mediaSourceId = "file-1"), source(mediaSourceId = "file-2"))),
        )
        assertEquals(setOf("file-1", "file-2"), assertNotNull(store.read(ref, userId)).map { it.id }.toSet())

        write(playback(sources = listOf(source(mediaSourceId = "file-2", container = "mp4"))))

        val remaining = assertNotNull(store.read(ref, userId)).single()
        assertEquals("file-2", remaining.id)
        assertEquals("mp4", remaining.container)
    }

    @Test
    fun sourceWithoutProvenIdentityDoesNotEraseExistingCache() = runTest {
        write(playback())
        write(playback(sources = listOf(source(mediaSourceId = null))))

        assertEquals("file-1", assertNotNull(store.read(ref, userId)).single().id)
    }

    @Test
    fun emptySourceListIsNotWrittenAtAll() = runTest {
        // 空来源还原不出任何可显示内容。写一个空行只会让下次读出「这个文件没有轨道」——那是假话。
        write(playback(sources = emptyList()))

        assertNull(store.read(ref, userId))
    }

    @Test
    fun writeFencedRejectsCommitAfterClearAllOrServerInvalidationOrSessionMismatch() = runTest {
        val lifecycle = SqlCacheLifecycle(cache)
        val fencedStore = PlaybackTracksCacheStore(
            cache = cache,
            sqlCacheLifecycle = lifecycle,
            clock = { 1_000L },
        )
        val scope = CacheScope(serverId, userId)
        val samplePlayback = playback()
        val sampleMedia = samplePlayback.toPlayerMedia()

        val epochBeforeClear = lifecycle.currentWriteEpoch(scope)
        lifecycle.clearAll()
        assertFalse(
            fencedStore.writeFenced(
                ref = ref,
                userId = userId,
                playback = samplePlayback,
                media = sampleMedia,
                expectedWriteEpoch = epochBeforeClear,
            ),
        )
        assertNull(fencedStore.read(ref, userId))

        val epochBeforeServerInvalidation = lifecycle.currentWriteEpoch(scope)
        lifecycle.invalidateServer(serverId)
        assertFalse(
            fencedStore.writeFenced(
                ref = ref,
                userId = userId,
                playback = samplePlayback,
                media = sampleMedia,
                expectedWriteEpoch = epochBeforeServerInvalidation,
            ),
        )
        assertNull(fencedStore.read(ref, userId))

        val epochBeforeSessionReject = lifecycle.currentWriteEpoch(scope)
        assertFalse(
            fencedStore.writeFenced(
                ref = ref,
                userId = userId,
                playback = samplePlayback,
                media = sampleMedia,
                expectedWriteEpoch = epochBeforeSessionReject,
                validateSession = { false },
            ),
        )
        assertNull(fencedStore.read(ref, userId))

        val epochForUnrelatedInvalidation = lifecycle.currentWriteEpoch(scope)
        lifecycle.invalidateServer(ServerId("other-server"))
        assertTrue(
            fencedStore.writeFenced(
                ref = ref,
                userId = userId,
                playback = samplePlayback,
                media = sampleMedia,
                expectedWriteEpoch = epochForUnrelatedInvalidation,
                validateSession = { true },
            ),
        )
        assertNotNull(fencedStore.read(ref, userId))
    }

    /**
     * 入口 9：`resolvePlayback` 在详情页 Holder 的协程里写这份缓存，即 Compose 主线程调度器上。
     * 这里断言语句实际执行的线程名恰为注入的存储线程，而不是调用方线程。
     */
    @Test
    fun writeRunsOnInjectedStorageContext() = runTest {
        val executor = Executors.newSingleThreadExecutor { Thread(it, "yanamix-tracks-probe") }
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { YanamixCache.Schema.create(it) }
        try {
            val threads = java.util.concurrent.CopyOnWriteArrayList<String>()
            val recordingStore = PlaybackTracksCacheStore(
                cache = YanamixCache(
                    object : app.cash.sqldelight.db.SqlDriver by driver {
                        override fun execute(
                            identifier: Int?,
                            sql: String,
                            parameters: Int,
                            binders: (app.cash.sqldelight.db.SqlPreparedStatement.() -> Unit)?,
                        ): app.cash.sqldelight.db.QueryResult<Long> {
                            threads += Thread.currentThread().name
                            return driver.execute(identifier, sql, parameters, binders)
                        }

                        override fun <R> executeQuery(
                            identifier: Int?,
                            sql: String,
                            mapper: (app.cash.sqldelight.db.SqlCursor) -> app.cash.sqldelight.db.QueryResult<R>,
                            parameters: Int,
                            binders: (app.cash.sqldelight.db.SqlPreparedStatement.() -> Unit)?,
                        ): app.cash.sqldelight.db.QueryResult<R> {
                            threads += Thread.currentThread().name
                            return driver.executeQuery(identifier, sql, mapper, parameters, binders)
                        }
                    },
                ),
                clock = { 1_000L },
                storageContext = executor.asCoroutineDispatcher(),
            )
            val callerThread = Thread.currentThread().name

            recordingStore.write(ref, userId, playback(), playback().toPlayerMedia())

            assertTrue(threads.isNotEmpty(), "本用例必须真的产生语句，否则线程断言是空转")
            assertEquals(
                setOf("yanamix-tracks-probe"),
                threads.toSet(),
                "播放信息缓存的写入必须整体跑在注入的存储上下文上",
            )
            assertNotEquals(callerThread, threads.first())
        } finally {
            executor.shutdown()
            driver.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun resolvePlaybackSkipsStaleCacheWriteOnSameSessionCacheClearAndStillReturnsSuccess() = runTest {
        val secretToken = "secret-playback-clear-token"
        val coordinatorEvents = mutableListOf<CacheCoordinationEvent>()
        val coordinator = CacheInFlightCoordinator { coordinatorEvents += it }
        val lifecycle = SqlCacheLifecycle(cache, inFlightCoordinator = coordinator)
        val fencedStore = PlaybackTracksCacheStore(cache = cache, clock = { 1_000L }, sqlCacheLifecycle = lifecycle)
        val settingsStore = InMemorySettingsStore().apply {
            writeString(
                "emby.servers",
                """{"servers":[{"id":"${serverId.value}","name":"One","type":"Emby","baseUrl":"https://example.test","session":{"sessionId":"session-1","userId":"${userId.value}","userName":"Demo"}}]}""",
            )
        }
        val tokenStore = InMemoryTokenStore().apply {
            write(RealServerRepository.tokenKey(serverId), secretToken)
        }

        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        var playbackCalls = 0
        val datasource = object : StubPlaybackDatasource() {
            override suspend fun playback(
                session: DatasourceAuthSession,
                request: DatasourcePlaybackRequest,
            ): DatasourceResult<DatasourcePlayback> {
                val callIndex = ++playbackCalls
                return if (callIndex == 1) {
                    firstEntered.complete(Unit)
                    releaseFirst.await()
                    DatasourceResult.Success(playback(sources = listOf(source(id = "stale:direct", mediaSourceId = "stale-file", container = "avi"))))
                } else {
                    secondEntered.complete(Unit)
                    releaseSecond.await()
                    DatasourceResult.Success(playback(sources = listOf(source(id = "fresh:direct", mediaSourceId = "fresh-file", container = "mkv"))))
                }
            }
        }
        val useCase = RealPlaybackUseCase(
            datasource = datasource,
            settingsStore = settingsStore,
            systemLanguageProvider = object : SystemLanguageProvider {
                override fun currentLanguageTag(): String = "en"
            },
            tokenStore = tokenStore,
            resolver = DefaultPlaybackResolver(),
            sessionManager = DefaultPlaybackSessionManager(sessionIdFactory = { PlaybackSessionId("ps-1") }),
            playerFactory = PlaybackTestMediaPlayerFactory(),
            trackSelectionRepository = RealTrackSelectionRepository(settingsStore),
            playbackTracksCache = fencedStore,
            playbackCacheCoordinator = coordinator,
            sqlCacheLifecycle = lifecycle,
        )

        // 1. Start pre-clear resolvePlayback and suspend in datasource.playback.
        val firstCall = async { useCase.resolvePlayback(ref) }
        firstEntered.await()

        // 2. Clear user cache under the exact same valid session.
        lifecycle.invalidateUser(serverId, userId)

        // 3. Before releasing firstCall, start post-clear resolvePlayback; it must isolate by writeEpoch.
        val secondCall = async { useCase.resolvePlayback(ref) }
        secondEntered.await()
        releaseSecond.complete(Unit)
        val secondSuccess = assertIs<DomainResult.Success<PlayerMedia>>(secondCall.await())
        assertEquals("fresh:direct", secondSuccess.value.sources.single().id)
        assertEquals("mkv", assertNotNull(fencedStore.read(ref, userId)).single().container)

        // 4. Release pre-clear call: session is still valid so it must still return Success,
        //    while skipping its stale cache write so fresh cached tracks are not overwritten.
        releaseFirst.complete(Unit)
        val firstSuccess = assertIs<DomainResult.Success<PlayerMedia>>(firstCall.await())
        assertEquals("stale:direct", firstSuccess.value.sources.single().id)
        assertEquals(2, playbackCalls, "Pre-clear and post-clear resolvePlayback must isolate by writeEpoch")
        assertEquals("mkv", assertNotNull(fencedStore.read(ref, userId)).single().container)

        // 5. Verify CacheIdentity.toString() redacts both token and writeEpoch.
        assertTrue(coordinatorEvents.isNotEmpty())
        coordinatorEvents.forEach { event ->
            val text = event.identity.toString()
            assertFalse(text.contains(secretToken), "CacheIdentity.toString() must redact token: $text")
            assertFalse(text.contains("WriteEpoch("), "CacheIdentity.toString() must redact WriteEpoch: $text")
            assertFalse(text.contains("java.lang.Object@"), "CacheIdentity.toString() must not expose epoch hash: $text")
            assertTrue(text.contains("SessionCoordinationKey(redacted)"))
            assertTrue(text.contains("WriteEpochCoordinationKey(redacted)"))
        }
    }

    @Test
    fun resolvePlaybackReturnsSuccessWhenSessionValidAndSourcePayloadsEmpty() = runTest {
        val lifecycle = SqlCacheLifecycle(cache)
        val fencedStore = PlaybackTracksCacheStore(cache = cache, clock = { 1_000L }, sqlCacheLifecycle = lifecycle)
        val settingsStore = InMemorySettingsStore().apply {
            writeString(
                "emby.servers",
                """{"servers":[{"id":"${serverId.value}","name":"One","type":"Emby","baseUrl":"https://example.test","session":{"sessionId":"session-1","userId":"${userId.value}","userName":"Demo"}}]}""",
            )
        }
        val tokenStore = InMemoryTokenStore().apply {
            write(RealServerRepository.tokenKey(serverId), "valid-token")
        }
        val datasource = object : StubPlaybackDatasource() {
            override suspend fun playback(
                session: DatasourceAuthSession,
                request: DatasourcePlaybackRequest,
            ): DatasourceResult<DatasourcePlayback> = DatasourceResult.Success(
                playback(sources = listOf(source(mediaSourceId = null))),
            )
        }
        val useCase = RealPlaybackUseCase(
            datasource = datasource,
            settingsStore = settingsStore,
            systemLanguageProvider = object : SystemLanguageProvider {
                override fun currentLanguageTag(): String = "en"
            },
            tokenStore = tokenStore,
            resolver = DefaultPlaybackResolver(),
            sessionManager = DefaultPlaybackSessionManager(sessionIdFactory = { PlaybackSessionId("ps-1") }),
            playerFactory = PlaybackTestMediaPlayerFactory(),
            trackSelectionRepository = RealTrackSelectionRepository(settingsStore),
            playbackTracksCache = fencedStore,
            sqlCacheLifecycle = lifecycle,
        )

        val result = assertIs<DomainResult.Success<PlayerMedia>>(useCase.resolvePlayback(ref))
        assertEquals("file-1:direct", result.value.sources.single().id)
        assertNull(fencedStore.read(ref, userId), "Empty sourcePayloads skips cache write without failing playback")
    }

    private class InMemorySettingsStore : SettingsStore {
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

    private class InMemoryTokenStore : TokenStore {
        private val tokens = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = tokens[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) tokens.remove(key) else tokens[key] = value
        }
        override suspend fun invalidate(key: String) {
            tokens.remove(key)
        }
    }

    private abstract class StubPlaybackDatasource : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("emby"), DatasourceKind.MediaServer, "Emby")
        override val capabilities = DatasourceCapabilities()
        override suspend fun testConnection(request: me.paxton.yanamix.datasource.api.DatasourceConnectionRequest) = error("unused")
        override suspend fun authenticate(request: me.paxton.yanamix.datasource.api.DatasourceAuthRequest) = error("unused")
        override suspend fun restoreSession(session: DatasourceAuthSession) = error("unused")
        override suspend fun logout(session: DatasourceAuthSession) = error("unused")
        override suspend fun libraries(session: DatasourceAuthSession, query: me.paxton.yanamix.domain.media.LibraryQuery) = error("unused")
        override suspend fun browse(session: DatasourceAuthSession, query: me.paxton.yanamix.domain.media.MediaQuery) = error("unused")
        override suspend fun latest(session: DatasourceAuthSession, query: me.paxton.yanamix.domain.media.MediaQuery) = error("unused")
        override suspend fun search(session: DatasourceAuthSession, query: me.paxton.yanamix.domain.media.SearchQuery) = error("unused")
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef) = error("unused")
        override suspend fun personDetails(session: DatasourceAuthSession, ref: me.paxton.yanamix.domain.id.PersonRef) = error("unused")
        override suspend fun genres(session: DatasourceAuthSession, query: me.paxton.yanamix.domain.media.GenreQuery) = error("unused")
        override suspend fun watchHistory(session: DatasourceAuthSession, query: me.paxton.yanamix.domain.media.MediaQuery) = error("unused")
        override suspend fun favorites(session: DatasourceAuthSession, query: me.paxton.yanamix.domain.media.MediaQuery) = error("unused")
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, isFavorite: Boolean) = error("unused")
        override fun playbackReporter(session: DatasourceAuthSession) = null
    }

    private fun playback(
        sources: List<DatasourcePlaybackSource> = listOf(source()),
    ): DatasourcePlayback = DatasourcePlayback(
        serverId = serverId,
        mediaId = ref.mediaId,
        duration = 42.minutes,
        sources = sources,
        playSessionId = "session-secret",
    )

    private suspend fun write(playback: DatasourcePlayback) {
        store.write(ref, userId, playback, playback.toPlayerMedia())
    }

    private fun DatasourcePlayback.toPlayerMedia(): PlayerMedia = PlayerMedia(
        id = mediaId.value,
        duration = duration,
        sources = sources.map { source ->
            PlayerMediaSource(
                id = source.id,
                uri = source.uri,
                delivery = when (source.delivery) {
                    PlaybackDelivery.Direct -> PlayerMediaDelivery.Direct
                    PlaybackDelivery.Transcoded -> PlayerMediaDelivery.Transcoded
                },
                container = source.container,
                path = source.path,
                sizeBytes = source.sizeBytes,
                requiredHttpHeaders = source.requiredHttpHeaders,
                tracks = PlayerTracks(
                    video = source.videoTracks.map { track ->
                        PlayerVideoTrack(
                            id = track.id,
                            codec = track.codec,
                            width = track.width,
                            height = track.height,
                            bitrate = track.bitRate?.toLong(),
                            bitDepth = track.bitDepth,
                            videoRange = track.videoRange,
                            videoRangeType = track.videoRangeType,
                            frameRate = track.frameRate,
                            title = track.title,
                        )
                    },
                    audio = source.audioTracks.map { track ->
                        PlayerAudioTrack(
                            id = track.id,
                            codec = track.codec,
                            language = track.language,
                            channels = track.channels,
                            channelLayout = track.channelLayout,
                            isDefault = track.isDefault,
                        )
                    },
                    subtitles = source.subtitleTracks.map { track ->
                        PlayerSubtitleTrack(
                            id = track.id,
                            codec = track.codec,
                            language = track.language,
                            url = track.url,
                            isExternal = track.external,
                        )
                    },
                ),
            )
        },
    )

    private fun source(
        id: String = "file-1:direct",
        mediaSourceId: String? = "file-1",
        container: String = "mkv",
        delivery: PlaybackDelivery = PlaybackDelivery.Direct,
    ): DatasourcePlaybackSource = DatasourcePlaybackSource(
                id = id,
                mediaSourceId = mediaSourceId,
                // 会话性字段：全部刻意填上可识别的值，好让上面那条「不得落盘」的断言真的有东西可查。
                uri = "https://stream.example.test/videos/1/stream.mkv?token=secret-token",
                delivery = delivery,
                requiredHttpHeaders = mapOf("X-Emby-Token" to "secret-token"),
                // 文件固有字段：这些才该落盘。
                container = container,
                path = "/media/movies/example.mkv",
                sizeBytes = 8_589_934_592L,
                videoTracks = listOf(
                        DatasourceVideoTrack(
                            id = "v1",
                            codec = "hevc",
                            width = 3840,
                            height = 2160,
                            bitRate = 15_000_000,
                            bitDepth = 10,
                            videoRange = "HDR",
                            videoRangeType = "HDR10",
                            frameRate = 23.976,
                            title = "1080p HEVC 国语内嵌",
                        ),
                    ),
                audioTracks = listOf(
                        DatasourceAudioTrack(
                            id = "a1",
                            codec = "truehd",
                            language = "chi",
                            channels = 8,
                            channelLayout = "7.1",
                            isDefault = true,
                        ),
                    ),
                subtitleTracks = listOf(
                        DatasourceSubtitleTrack(
                            id = "s1",
                            codec = "ass",
                            language = "chi",
                            // 会话性：字幕下发地址，同样不得落盘。
                            url = "https://stream.example.test/subtitle-delivery/1.ass",
                            external = true,
                        ),
                    ),
            )

}
