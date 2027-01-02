package me.paxton.yanamix.data

import app.cash.sqldelight.Query
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.media.CachingMediaRepository
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.media.RealMediaUserDataUseCase
import me.paxton.yanamix.data.media.SharedScopeMediaGc
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackTracksCacheStore
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.PreparedPlayback
import me.paxton.yanamix.data.playback.RealPlaybackUseCase
import me.paxton.yanamix.data.server.AuthSessionLifecycle
import me.paxton.yanamix.data.sync.PendingOperationInput
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.data.sync.PendingOperationSynchronizer
import me.paxton.yanamix.data.sync.SyncQueueObserver
import me.paxton.yanamix.data.settings.SettingsRepository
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
import me.paxton.yanamix.datasource.api.DatasourcePlaybackSource
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.datasource.api.PlaybackDelivery
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerLoginRequest
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.server.UserProfile
import me.paxton.yanamix.domain.server.serverCardDetailsCacheKey
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.appearance.FixedSystemAppearanceProvider
import me.paxton.yanamix.platform.api.appearance.SystemAppearanceProvider
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.NoopCrashReporter
import me.paxton.yanamix.platform.api.logging.currentTraceId
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.storage.SecureStorage
import me.paxton.yanamix.platform.api.storage.SecureStorageKey
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import me.paxton.yanamix.playback.session.PlaybackProgressReportReason
import me.paxton.yanamix.playback.session.PlaybackSessionManager
import me.paxton.yanamix.playback.session.PlaybackSessionPrepareRequest
import me.paxton.yanamix.playback.session.PreparedPlaybackSession
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.dsl.koinApplication

class DataModuleTest {
    @Test
    fun closingProductionApplicationStopsTheConsumerWithoutClosingAnInjectedDriver() {
        val (driver, cache) = inMemoryCache()
        val application = koinApplication {
            modules(productionSupportModule(), dataRealServerModule, module {
                single<SqlDriver> { driver }
                single { cache }
            })
        }
        try {
            val worker = application.koin.get<PendingOperationSynchronizer>().start()
            application.koin.get<SyncQueueObserver>()
            application.close()
            // Before the fix stopKoin never cancelled either long-lived data scope.
            assertTrue(worker.isCompleted, "The consumer must finish before container close returns")
            assertEquals(0L, cache.pendingOperationQueries.countPending().executeAsOne())
        } finally {
            application.close()
            driver.close()
        }
    }

    @Test
    fun productionModuleCreatesEveryDataLifecycleDefinitionAtApplicationStart() {
        // This is not a coverage checklist. P4c already taught us that behavior tests can manually
        // construct a synchronizer while production never constructs the lazy Koin definition, so
        // the queue looked green but had no consumer. Keep the concrete startup gate next to the
        // module metadata instead of introducing a reflective scan of every Koin definition.
        assertProductionLifecycleDefinition(PendingOperationSynchronizer::class)
        // SettingsRepository.init launches loadFromStore(); it is the other data-module definition
        // with a construction-time lifecycle side effect and therefore has the same gate.
        assertProductionLifecycleDefinition(SettingsRepository::class)
    }

    private fun assertProductionLifecycleDefinition(type: kotlin.reflect.KClass<*>) {
        assertTrue(
            dataRealServerModule.eagerInstances.any { it.beanDefinition.primaryType == type },
            "Production data module must eagerly create lifecycle definition ${type.simpleName}.",
        )
    }

    @OptIn(org.koin.core.annotation.KoinInternalApi::class)
    @Test
    fun productionModuleDefinesSyncQueueObserverLazily() {
        // ADR-0072 decision C: the sync centre's single state source. Its SQL subscription is Eagerly
        // shared *within its own scope*, but the definition itself must stay lazy — the shell resolves
        // it (nav badge + side sheet), so nothing should subscribe to the queue at application start.
        //
        // `Module.mappings` is @KoinInternalApi (Koin 4.0.3): it is the only way to assert "defined but
        // not eager" without *resolving* the definition, and resolving it would construct the observer
        // and need a real cache + driver. The opt-in is deliberate and local to this assertion; if a
        // Koin upgrade moves it, the fix is to re-point this single read, not to drop the gate.
        val defined = dataRealServerModule.mappings.values.any {
            it.beanDefinition.primaryType == SyncQueueObserver::class
        }
        assertTrue(
            defined,
            "Production data module must define SyncQueueObserver (ADR-0072 decision C).",
        )
        assertFalse(
            dataRealServerModule.eagerInstances.any { it.beanDefinition.primaryType == SyncQueueObserver::class },
            "SyncQueueObserver must stay lazy: the shell resolves it, it is not created at application start.",
        )
    }

    @Test
    fun productionDataEagerDefinitionsRemainAnExplicitKnownSet() {
        assertEquals(
            setOf(PendingOperationSynchronizer::class, SettingsRepository::class),
            dataRealServerModule.eagerInstances.map { it.beanDefinition.primaryType }.toSet(),
            "Keep the startup lifecycle list explicit; this is a regression gate, not a reflective scanner.",
        )
    }

    @Test
    fun realServerModuleUsesRealMediaRepositoryWhenPlatformAndDatasourceAreProvided() {
        val koin = startKoin { modules(productionSupportModule(), dataRealServerModule) }.koin
        try {
            assertIs<CachingMediaRepository>(koin.get<MediaRepository>())
            assertIs<RealMediaUserDataUseCase>(koin.get<MediaUserDataUseCase>())
            assertIs<RealPlaybackUseCase>(koin.get<me.paxton.yanamix.data.playback.PlaybackUseCase>())
            assertNull(koin.getOrNull<me.paxton.yanamix.domain.repository.PlaybackHistoryRepository>())
        } finally {
            stopKoin()
        }
    }

    @Test
    fun realPlaybackUseCaseReceivesPlaybackSeriesDetailCacheFromKoin() = runTest {
        val serverId = ServerId("server-1")
        val seriesId = MediaId("series-1")
        val ep1Ref = MediaRef(serverId, MediaId("ep-1"))
        val ep2Ref = MediaRef(serverId, MediaId("ep-2"))
        val seriesRef = MediaRef(serverId, seriesId)
        val episodes = listOf(
            EpisodeSummary(id = ep1Ref.mediaId, title = "Episode 1", seasonNumber = 1, episodeNumber = 1),
            EpisodeSummary(id = ep2Ref.mediaId, title = "Episode 2", seasonNumber = 1, episodeNumber = 2),
        )
        val datasource = PlaybackCapableFakeDatasource(
            detailsByRef = mapOf(
                ep1Ref to MediaDetail(ref = ep1Ref, title = "Episode 1", type = MediaType.Episode, seriesId = seriesId),
                ep2Ref to MediaDetail(ref = ep2Ref, title = "Episode 2", type = MediaType.Episode, seriesId = seriesId),
                seriesRef to MediaDetail(ref = seriesRef, title = "Series", type = MediaType.Series, episodes = episodes),
            ),
        )
        val (driver, cache) = inMemoryCache()
        val koin = startKoin {
            modules(
                productionSupportModule(),
                dataRealServerModule,
                module {
                    single<MediaDatasource> { datasource }
                    single<SqlDriver> { driver }
                    single { cache }
                },
            )
        }.koin
        try {
            assertSame(cache, koin.get<YanamixCache>())
            assertSame(driver, koin.get<SqlDriver>())
            koin.get<SettingsStore>().writeString(
                "emby.servers",
                "{\"servers\":[{\"id\":\"server-1\",\"name\":\"One\",\"baseUrl\":\"https://one.example.test\",\"type\":\"Emby\"," +
                    "\"session\":{\"sessionId\":\"session-1\",\"userId\":\"user-1\",\"userName\":\"Demo\"}}]}",
            )
            koin.get<TokenStore>().write(
                me.paxton.yanamix.data.server.RealServerRepository.tokenKey(serverId),
                "token-1",
            )

            val playbackUseCase = assertIs<RealPlaybackUseCase>(koin.get<PlaybackUseCase>())
            val first = assertIs<DomainResult.Success<PreparedPlayback>>(
                playbackUseCase.prepare(PlaybackPrepareRequest(ep1Ref, resume = false)),
            ).value
            assertEquals(0, first.media.episodeContext?.currentIndex)
            assertEquals(1, datasource.detailRefs.count { it == seriesRef })
            // Cold-cache prepare fetched series and wrote it back through PlaybackSeriesDetailCache.
            assertIs<DomainResult.Success<MediaDetail>>(koin.get<CachedMediaSummarySource>().cachedDetail(seriesRef))

            val second = assertIs<DomainResult.Success<PreparedPlayback>>(
                playbackUseCase.prepare(PlaybackPrepareRequest(ep2Ref, resume = false)),
            ).value
            assertEquals(1, second.media.episodeContext?.currentIndex)
            // Warm-cache switch reused PlaybackSeriesDetailCache with zero additional series fetches.
            assertEquals(1, datasource.detailRefs.count { it == seriesRef })
        } finally {
            koin.get<PendingOperationSynchronizer>().stop()
            stopKoin()
            driver.close()
        }
    }

    @Test
    fun productionModuleSharesAuthSessionLifecycleBetweenServerRepositoryAndPlaybackUseCase() = runTest {
        val serverId = ServerId("server-1")
        val movieRef = MediaRef(serverId, MediaId("movie-1"))
        val datasource = PlaybackCapableFakeDatasource(
            detailsByRef = mapOf(
                movieRef to MediaDetail(ref = movieRef, title = "Movie 1", type = MediaType.Movie),
            ),
        )
        val (driver, cache) = inMemoryCache()
        val pausedInInstallCheck = CompletableDeferred<Unit>()
        val releaseInstallCheck = CompletableDeferred<Unit>()
        var tokenReadCount = 0
        val gatedTokenStore = object : TokenStore {
            private val values = mutableMapOf<String, String>()
            override suspend fun read(key: String): String? {
                val sampled = values[key]
                tokenReadCount += 1
                if (tokenReadCount == 3) {
                    pausedInInstallCheck.complete(Unit)
                    releaseInstallCheck.await()
                }
                return sampled
            }

            override suspend fun write(key: String, value: String?) {
                if (value == null) values.remove(key) else values[key] = value
            }
        }
        val koin = startKoin {
            modules(
                productionSupportModule(),
                dataRealServerModule,
                module {
                    single<MediaDatasource> { datasource }
                    single<TokenStore> { gatedTokenStore }
                    single<SqlDriver> { driver }
                    single { cache }
                },
            )
        }.koin
        try {
            assertSame(cache, koin.get<YanamixCache>())
            assertSame(driver, koin.get<SqlDriver>())
            assertSame(gatedTokenStore, koin.get<TokenStore>())
            val authLifecycle = koin.get<AuthSessionLifecycle>()
            val initialVersion = authLifecycle.currentVersion(serverId)

            koin.get<SettingsStore>().writeString(
                "emby.servers",
                "{\"servers\":[{\"id\":\"server-1\",\"name\":\"One\",\"baseUrl\":\"https://one.example.test\",\"type\":\"Emby\"," +
                    "\"session\":{\"sessionId\":\"session-1\",\"userId\":\"user-1\",\"userName\":\"Demo\"}}]}",
            )
            gatedTokenStore.write(
                me.paxton.yanamix.data.server.RealServerRepository.tokenKey(serverId),
                "token-1",
            )

            val playbackUseCase = assertIs<RealPlaybackUseCase>(koin.get<PlaybackUseCase>())
            val prepareDeferred = async {
                playbackUseCase.prepare(PlaybackPrepareRequest(movieRef, resume = false))
            }
            pausedInInstallCheck.await()

            val logoutResult = koin.get<me.paxton.yanamix.domain.repository.ServerRepository>().logout(serverId)
            assertIs<DomainResult.Success<Unit>>(logoutResult)
            assertTrue(authLifecycle.currentVersion(serverId) > initialVersion)

            releaseInstallCheck.complete(Unit)
            val prepareResult = assertIs<DomainResult.Failure>(prepareDeferred.await())
            assertIs<PlaybackError.AuthenticationExpired>(prepareResult.error)
        } finally {
            koin.get<PendingOperationSynchronizer>().stop()
            stopKoin()
            driver.close()
        }
    }

    /**
     * 播放进度入队必须自建 trace（日志分组系列 `.10`）。
     *
     * 这是**生产接线**断言，不是行为断言：`DataModule` 里 `progressSink` 那个 lambda 就是进度入队的
     * 唯一生产入口，它的 lambda 体此前没包 `withNewTrace`，真机上表现为 4 条 `kind=SetProgress` 的
     * 「本地操作已入队」素行（无操作节点）。收藏（`CachingMediaRepository.setFavorite`）与已看
     * （`RealMediaUserDataUseCase.writeWatchState`）两处写入口在 `.8` 已修，进度这处当时漏了——
     * 修的时候 grep 的是 `.enqueue(`，而进度走的是另一个函数名 `enqueueProgress(`。
     *
     * 因此断言必须经 `PlaybackSessionManager`（Koin 定义内的 `PlaybackProgressSink` lambda）这条
     * 真实路径产生，而不是另建一个 sink 直接调 store——后者会把「模块里那个 lambda 到底怎么写的」
     * 整个绕过去，恰好是本次缺陷的形态。红态：入队日志 `traceId` 为 null。
     */
    @Test
    fun progressEnqueueLogOpensATrace() = runTest {
        val logger = RecordingAppLogger()
        // 内存库替身：本测试会**真的写入**一行待发操作。落进生产装配的
        // `build/test-database/yanamix_cache.db` 会跨次运行残留，被下一轮启动的同步器捞出来重发。
        // Koin 的同类型单例按注册顺序后者覆盖前者，故这个 module 必须排在 dataRealServerModule 之后；
        // 顺序写错时测试照样绿、但已经污染了文件库，故用 assertSame 把覆盖生效钉住。
        val (driver, cache) = inMemoryCache()
        val koin = startKoin {
            modules(
                productionSupportModule(logger),
                dataRealServerModule,
                module {
                    single<SqlDriver> { driver }
                    single { cache }
                },
            )
        }.koin
        try {
            assertSame(
                cache,
                koin.get<YanamixCache>(),
                "内存缓存替身必须覆盖生产文件库，否则本测试会把待发操作写进 build/test-database",
            )
            assertSame(
                driver,
                koin.get<SqlDriver>(),
                "SqlDriver 绑定必须同步覆盖：SharedScopeMediaGc 与缓存必须共用这一个内存 driver",
            )
            val manager = koin.get<PlaybackSessionManager>()
            val prepared = assertIs<DomainResult.Success<PreparedPlaybackSession>>(
                manager.prepare(
                    PlaybackSessionPrepareRequest(
                        ref = MediaRef(ServerId("server-1"), MediaId("media-1")),
                        userId = UserId("user-1"),
                        media = PlayerMedia(
                            id = "media-1",
                            sources = listOf(PlayerMediaSource(id = "source-1", uri = "https://example.test/video")),
                            duration = 30.minutes,
                        ),
                        reporter = null,
                    ),
                ),
            )
            // Checkpoint 而非 Periodic：跳过最小上报间隔门槛，只走入队这一段。
            val reported = manager.reportProgress(
                session = prepared.value.ref,
                position = 5.minutes,
                reason = PlaybackProgressReportReason.Checkpoint,
            )
            assertIs<DomainResult.Success<Unit>>(reported)

            val enqueued = logger.entries.single {
                it.context?.extras?.get(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS) ==
                    LogContext.PENDING_OPERATION_STATUS_ENQUEUED
            }
            assertNotNull(
                enqueued.traceId,
                "进度入队日志必须带 traceId：为 null 时它在查看器里是没有操作节点的素行——${enqueued.message}",
            )
        } finally {
            // 本测试是文件里唯一真正入队的一个：入队后同步器的消费协程会一直追这行（重试、记日志），
            // 而它挂在构造时传入的 scope 上、不随 stopKoin 结束。显式停下，免得它活过整个测试 JVM。
            koin.get<PendingOperationSynchronizer>().stop()
            stopKoin()
        }
    }

    @Test
    fun stopEnqueueLogOpensATrace() = runTest {
        val logger = RecordingAppLogger()
        val (driver, cache) = inMemoryCache()
        val koin = startKoin {
            modules(
                productionSupportModule(logger),
                dataRealServerModule,
                module {
                    single<SqlDriver> { driver }
                    single { cache }
                },
            )
        }.koin
        try {
            assertSame(cache, koin.get<YanamixCache>())
            assertSame(driver, koin.get<SqlDriver>())
            val manager = koin.get<PlaybackSessionManager>()
            val prepared = assertIs<DomainResult.Success<PreparedPlaybackSession>>(
                manager.prepare(
                    PlaybackSessionPrepareRequest(
                        ref = MediaRef(ServerId("server-1"), MediaId("media-stop-trace")),
                        userId = UserId("user-1"),
                        media = PlayerMedia(
                            id = "media-stop-trace",
                            sources = listOf(PlayerMediaSource(id = "source-1", uri = "https://example.test/video")),
                            duration = 30.minutes,
                        ),
                        reporter = null,
                    ),
                ),
            )
            // Offline start failure + actual local playback progress -> stop enqueues ReportStop inside withNewTrace.
            manager.reportStarted(prepared.value.ref, 1.minutes)
            assertIs<DomainResult.Success<Unit>>(
                manager.reportProgress(prepared.value.ref, 2.minutes, PlaybackProgressReportReason.Checkpoint),
            )
            assertIs<DomainResult.Success<Unit>>(manager.reportStopped(prepared.value.ref, 5.minutes))

            val enqueued = logger.entries.single {
                it.context?.extras?.get(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS) ==
                    LogContext.PENDING_OPERATION_STATUS_ENQUEUED &&
                    it.context?.extras?.get(LogContext.EXTRA_PENDING_OPERATION_KIND) ==
                    PendingOperationKind.ReportStop.name
            }
            assertNotNull(
                enqueued.traceId,
                "停止入队日志必须带 traceId——${enqueued.message}",
            )
            assertEquals("上报播放停止", enqueued.context?.operation)
        } finally {
            koin.get<PendingOperationSynchronizer>().stop()
            stopKoin()
        }
    }

    /**
     * 分支 2 第 4 项：删除服务器经生产装配的 `discardPendingOperations` 回调丢弃队列，内存阻塞集也必须一起清掉。
     * 修复前回调只调 `PendingOperationStore.deleteByServer`，SQL 行没了而 `blockedServers` 仍含该服务器：
     * 角标停在 Critical，同步中心却因无行不显示分组，只能重启。
     *
     * 同步器是生产 `createdAtStart` 实例：Koin 启动前先在内存库写入一条持久 Blocked 行，由它 `start()` 时
     * 的 `restoreBlockedServers` 恢复阻塞集；仓储回调是 dataRealServerModule 里的生产 lambda。
     */
    @Test
    fun productionServerDeletionClearsSynchronizerBlockedState() = runTest {
        val (driver, cache) = inMemoryCache()
        PendingOperationStore(cache).apply {
            val row = enqueue(PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetFavorite, "true"))
            markInFlight(row.id)
            markBlocked(row.id, errorKind = "Blocked", errorDetail = "expired")
        }
        val koin = startKoin {
            modules(
                productionSupportModule(),
                dataRealServerModule,
                module {
                    single<SqlDriver> { driver }
                    single { cache }
                },
            )
        }.koin
        val synchronizer = koin.get<PendingOperationSynchronizer>()
        try {
            assertSame(cache, koin.get<YanamixCache>())
            // 生产同步器在 Dispatchers.IO 上启动；等它从持久行恢复出阻塞集（StateFlow 发射，不计时）。
            withContext(kotlinx.coroutines.Dispatchers.Default) {
                synchronizer.blockedServers.first { it.isNotEmpty() }
            }
            assertEquals(setOf("server-1"), synchronizer.blockedServers.value)
            val settings = koin.get<SettingsStore>()
            settings.writeString(
                "emby.servers",
                "{\"servers\":[{\"id\":\"server-1\",\"name\":\"One\",\"baseUrl\":\"https://one.example.test\",\"type\":\"Emby\"," +
                    "\"session\":{\"sessionId\":\"session-1\",\"userId\":\"user-1\",\"userName\":\"Demo\"}}]}",
            )
            koin.get<TokenStore>().write(
                me.paxton.yanamix.data.server.RealServerRepository.tokenKey(ServerId("server-1")),
                "token-1",
            )
            val deleted = koin.get<me.paxton.yanamix.domain.repository.ServerRepository>().deleteServer(ServerId("server-1"))

            assertIs<DomainResult.Success<Unit>>(deleted)
            assertTrue(koin.get<PendingOperationStore>().pendingOperations().isEmpty())
            assertEquals(emptySet(), synchronizer.blockedServers.value)
        } finally {
            synchronizer.stop()
            stopKoin()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun productionModuleClearsTrackSelectionsOnServerDeleteAndNotifiesObserversOnSessionChanges() = runTest {
        val (driver, cache) = inMemoryCache()
        val authDatasource = object : MediaDatasource by FakeDatasource() {
            override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> =
                DatasourceResult.Success(
                    DatasourceAuthSession(
                        sessionId = "session-${request.username}",
                        serverId = request.serverId,
                        serverUrl = request.serverUrl,
                        user = me.paxton.yanamix.datasource.api.DatasourceUser(
                            id = UserId("user-${request.username}"),
                            displayName = request.username,
                        ),
                        authState = me.paxton.yanamix.datasource.api.DatasourceAuthState.Authenticated,
                        accessToken = "token-${request.username}",
                    ),
                )
        }
        val koin = startKoin {
            modules(
                productionSupportModule(),
                dataRealServerModule,
                module {
                    single<MediaDatasource> { authDatasource }
                    single<SqlDriver> { driver }
                    single { cache }
                },
            )
        }.koin
        try {
            assertSame(cache, koin.get<YanamixCache>())
            assertSame(driver, koin.get<SqlDriver>())
            val serverRepo = koin.get<ServerRepository>()
            val trackSelectionRepo = koin.get<TrackSelectionRepository>()
            val serverUrl = "https://tracks-di.example.test"

            val aliceLogin = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                serverRepo.login(ServerLoginRequest(serverUrl, "alice", "pw")),
            )
            val serverId = aliceLogin.value.server.id
            val ref = MediaRef(serverId, MediaId("media-1"))
            val aliceSelection = UserTrackSelection(audioTrackId = "a1", preferredSourceId = "source-alice")
            val bobSelection = UserTrackSelection(audioTrackId = "b2", preferredSourceId = "source-bob")
            assertIs<DomainResult.Success<Unit>>(trackSelectionRepo.set(ref, aliceSelection))

            assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                serverRepo.login(ServerLoginRequest(serverUrl, "bob", "pw")),
            )
            assertIs<DomainResult.Success<Unit>>(
                trackSelectionRepo.update(ref) { existing ->
                    (existing ?: UserTrackSelection()).copy(
                        audioTrackId = bobSelection.audioTrackId,
                        preferredSourceId = bobSelection.preferredSourceId,
                    )
                },
            )

            // Switch back to Alice and start observing.
            assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                serverRepo.login(ServerLoginRequest(serverUrl, "alice", "pw")),
            )
            val emissions = mutableListOf<UserTrackSelection?>()
            val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
                trackSelectionRepo.observe(ref).toList(emissions)
            }
            runCurrent()
            assertEquals(listOf<UserTrackSelection?>(aliceSelection), emissions)

            // Switch to Bob -> observer re-emits Bob's selection.
            assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                serverRepo.login(ServerLoginRequest(serverUrl, "bob", "pw")),
            )
            runCurrent()
            assertEquals(listOf<UserTrackSelection?>(aliceSelection, bobSelection), emissions)

            // Logout -> observer re-emits null.
            assertIs<DomainResult.Success<Unit>>(serverRepo.logout(serverId))
            runCurrent()
            assertEquals(listOf<UserTrackSelection?>(aliceSelection, bobSelection, null), emissions)

            // Login back as Alice -> observer re-emits Alice's selection.
            assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                serverRepo.login(ServerLoginRequest(serverUrl, "alice", "pw")),
            )
            runCurrent()
            assertEquals(listOf<UserTrackSelection?>(aliceSelection, bobSelection, null, aliceSelection), emissions)

            // Delete server -> observer re-emits null and all persisted selections are removed.
            assertIs<DomainResult.Success<Unit>>(serverRepo.deleteServer(serverId))
            runCurrent()
            assertEquals(null, emissions.last())
            collector.cancel()

            // Re-adding the same server URL produces the same ServerId, but deleted selections stay gone.
            val reAdded = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                serverRepo.login(ServerLoginRequest(serverUrl, "alice", "pw")),
            )
            assertEquals(serverId, reAdded.value.server.id)
            assertNull(assertIs<DomainResult.Success<UserTrackSelection?>>(trackSelectionRepo.get(ref)).value)

            val reAddedBob = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                serverRepo.login(ServerLoginRequest(serverUrl, "bob", "pw")),
            )
            assertEquals(serverId, reAddedBob.value.server.id)
            assertNull(assertIs<DomainResult.Success<UserTrackSelection?>>(trackSelectionRepo.get(ref)).value)
        } finally {
            koin.get<PendingOperationSynchronizer>().stop()
            stopKoin()
            driver.close()
        }
    }

    /**
     * 生产装配断言（ADR-0051 v1.2）：队列、缓存清理、播放信息缓存三处的 `storageContext`
     * 必须是 `Dispatchers.IO`，而不是「留空 = 跑在调用方线程上」——留空时后者是静默的，
     * 只有把语句实际执行的线程名钉住才守得住。
     *
     * 三个入口都取**生产装配**里的真实实例，从一个具名单线程「界面」线程发起调用；
     * 任何一处漏传 storageContext，它的语句就会落在 `yanamix-datamodule-caller` 上。
     *
     * `PlaybackTracksCacheStore` 的取法选了「在 DataModule 里改成独立 single 再注入」这一种；
     * 另一种（经生产路径触发写入）要求 FakeDatasource 返回真实的 `DatasourcePlayback`，
     * 会把这条与播放协商无关的装配断言绑到协商细节上。
     */
    @Test
    fun productionStorageWritesLeaveTheCallerThread() = runTest {
        val threads = java.util.concurrent.CopyOnWriteArrayList<String>()
        // 驱动取生产桌面驱动而非单连接内存 JdbcSqliteDriver：dataRealServerModule 会随 createdAtStart
        // 在 Dispatchers.IO 上启动 PendingOperationSynchronizer；store.enqueue 提交后立即唤醒同步器
        // 在后台开事务（markBlocked），与下一行 lifecycle.invalidateServer 的清理事务并发。内存驱动所有
        // 线程共享同一条无锁连接，并发开启事务会触发 SQLITE_ERROR (cannot start a transaction within a transaction)；
        // 生产桌面驱动按事务串行化且不切线程（ADR-0073），既消除伪并发碰撞又保持线程名记录语义一致。
        val directory = kotlin.io.path.createTempDirectory("datamodule-storage-")
        val rawDriver = me.paxton.yanamix.data.cache.createDesktopCacheDriver(directory.toString(), TestLogger())
        val cacheDriver = RecordingStatementDriver(threads).wrap(rawDriver)
        val cache = YanamixCache(cacheDriver)
        val koin = startKoin {
            modules(
                productionSupportModule(),
                dataRealServerModule,
                module {
                    single<SqlDriver> { cacheDriver }
                    single { cache }
                },
            )
        }.koin
        val callerExecutor = Executors.newSingleThreadExecutor { Thread(it, "yanamix-datamodule-caller") }
        try {
            assertSame(
                cache,
                koin.get<YanamixCache>(),
                "测试缓存替身必须覆盖默认文件库，否则本测试会写进 build/test-database",
            )
            assertSame(
                cacheDriver,
                koin.get<SqlDriver>(),
                "SqlDriver 绑定必须同步覆盖：线程断言必须经过这一个被记录的 driver",
            )
            val store = koin.get<PendingOperationStore>()
            val lifecycle = koin.get<SqlCacheLifecycle>()
            val tracksStore = koin.get<PlaybackTracksCacheStore>()
            val caller = callerExecutor.asCoroutineDispatcher()

            threads.clear()
            withContext(caller) {
                store.enqueue(
                    PendingOperationInput(
                        serverId = "server-1",
                        userId = "user-1",
                        entityId = "media-1",
                        kind = PendingOperationKind.SetFavorite,
                        payload = "true",
                    ),
                )
                lifecycle.invalidateServer(ServerId("server-1"))
                tracksStore.write(
                    ref = MediaRef(ServerId("server-1"), MediaId("media-1")),
                    userId = UserId("user-1"),
                    playback = DatasourcePlayback(
                        serverId = ServerId("server-1"),
                        mediaId = MediaId("media-1"),
                        sources = listOf(
                            DatasourcePlaybackSource(
                                id = "source-1",
                                uri = "https://example.test/video",
                                delivery = PlaybackDelivery.Direct,
                                mediaSourceId = "file-1",
                            ),
                        ),
                        duration = 30.minutes,
                        playSessionId = "session-1",
                    ),
                    media = PlayerMedia(
                        id = "media-1",
                        sources = listOf(PlayerMediaSource(id = "source-1", uri = "https://example.test/video")),
                        duration = 30.minutes,
                    ),
                )
            }

            assertTrue(threads.isNotEmpty(), "本用例必须真的产生语句，否则线程断言是空转")
            assertTrue(
                threads.all { it.startsWith("DefaultDispatcher-worker") },
                "生产存储上下文必须是 Dispatchers.IO；实际线程：$threads",
            )
            assertTrue(
                "yanamix-datamodule-caller" !in threads,
                "三处 storageContext 任何一处漏传都会让语句落回调用方线程：$threads",
            )
        } finally {
            // 本测试真的入队了一行：同步器的消费协程挂在构造时传入的 scope 上、不随 stopKoin 结束。
            koin.get<PendingOperationSynchronizer>().stop()
            callerExecutor.shutdown()
            stopKoin()
            // 显式关闭生产桌面驱动，释放其持有的 WAL 锚连接后再清理临时目录。
            try {
                rawDriver.close()
            } finally {
                directory.toFile().deleteRecursively()
            }
        }
    }

    /**
     * CT.5d 生产接线断言：DI 解析出的 SharedScopeMediaGc 必须与缓存共用同一个 SqlDriver，
     * 且共享根清理的查询通知只在该驱动的**外层提交之后**发生。
     *
     * 为什么把「同 driver」做成可失败断言而不是只比对象：组件在已有事务内执行 `CREATE TEMP`，
     * 其前置检查看的是**它自己那条连接**是否开着事务。若 DI 曾经另建 driver，这里在 `cache.transaction`
     * 内调用组件会直接抛「必须在已有事务内执行」——不需要另造独立组件，也就绕不开 DI。
     *
     * 驱动取**生产桌面驱动**而不是内存 `JdbcSqliteDriver`：本用例的真实并发方是 `dataRealServerModule`
     * 的 `createdAtStart` 同步器——它在自己的线程上对本驱动做启动与排空事务。内存驱动版本曾分别观察到
     * `SQLITE_LOCKED (database table is locked)` 和一次「提交后 countAll 监听器应恰好收到一次通知」
     * 断言失败（`expected:<1> but was:<0>`）；通知异常的根因未确认，也未证明两者同源。
     * 当前测试用生产桌面驱动验证「同 driver」与「提交后通知」这两个契约：该驱动的写队列按事务串行化
     * （ADR-0073），与生产路径的串行化语义一致；不据此宣称历史异常已确定性修复。
     */
    @Test
    fun productionSharedGcUsesTheCacheDriverAndDefersNotifications() = runTest {
        val directory = kotlin.io.path.createTempDirectory("ct5d-")
        val driver = me.paxton.yanamix.data.cache.createDesktopCacheDriver(directory.toString(), TestLogger())
        val cache = YanamixCache(driver)
        val koin = startKoin {
            modules(
                productionSupportModule(),
                dataRealServerModule,
                module {
                    single<SqlDriver> { driver }
                    single { cache }
                },
            )
        }.koin
        val countAll = cache.cachedMediaItemQueries.countAll()
        val listener = CountAllListener()
        countAll.addListener(listener)
        try {
            assertSame(driver, koin.get<SqlDriver>(), "本地 driver 必须就是 Koin 的 SqlDriver")
            assertSame(cache, koin.get<YanamixCache>(), "本地 cache 必须就是 Koin 的 YanamixCache")
            val sharedGc = koin.get<SharedScopeMediaGc>()
            val scope = CacheScope(ServerId("server-1"), UserId("user-1"))

            cache.transaction {
                driver.execute(
                    identifier = null,
                    sql = "INSERT INTO CachedMediaContributionCommit (commit_id) VALUES (?)",
                    parameters = 1,
                ) { bindLong(0, 1L) }.value
                driver.execute(
                    identifier = null,
                    sql = "INSERT INTO CachedMediaItem " +
                        "(server_id, user_id, media_id, title, type, aggregate_version, " +
                        "projected_commit_id, cached_at_epoch_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    parameters = 8,
                ) {
                    bindString(0, "server-1")
                    bindString(1, "user-1")
                    bindString(2, "ct5d-orphan")
                    bindString(3, "orphan")
                    bindString(4, "Movie")
                    bindLong(5, 1L)
                    bindLong(6, 1L)
                    bindLong(7, 1L)
                }.value
                // 无根条目 + 空详情保护集：共享根集合里没有它，应在本次事务内被删除。
                sharedGc.deleteUnreferencedMediaRows(scope, emptyList())
                assertEquals(0, listener.calls, "提交前不得发查询通知")
            }
            assertEquals(1, listener.calls, "提交后 countAll 监听器应恰好收到一次通知")
            assertEquals(0L, countAll.executeAsOne(), "无根条目必须在同一事务内被清理")
        } finally {
            countAll.removeListener(listener)
            koin.get<PendingOperationSynchronizer>().stop()
            stopKoin()
            // 本用例显式关闭生产桌面驱动，释放其持有的锚连接。
            driver.close()
        }
    }

    private class CountAllListener : Query.Listener {
        var calls = 0

        override fun queryResultsChanged() {
            calls += 1
        }
    }

    private class RecordingStatementDriver(
        private val threads: java.util.concurrent.CopyOnWriteArrayList<String>,
    ) {
        fun wrap(delegate: app.cash.sqldelight.db.SqlDriver): app.cash.sqldelight.db.SqlDriver =
            object : app.cash.sqldelight.db.SqlDriver by delegate {
                override fun execute(
                    identifier: Int?,
                    sql: String,
                    parameters: Int,
                    binders: (app.cash.sqldelight.db.SqlPreparedStatement.() -> Unit)?,
                ): app.cash.sqldelight.db.QueryResult<Long> {
                    threads += Thread.currentThread().name
                    return delegate.execute(identifier, sql, parameters, binders)
                }

                override fun <R> executeQuery(
                    identifier: Int?,
                    sql: String,
                    mapper: (app.cash.sqldelight.db.SqlCursor) -> app.cash.sqldelight.db.QueryResult<R>,
                    parameters: Int,
                    binders: (app.cash.sqldelight.db.SqlPreparedStatement.() -> Unit)?,
                ): app.cash.sqldelight.db.QueryResult<R> {
                    threads += Thread.currentThread().name
                    return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
                }
            }
    }

    @Test
    fun realServerRepositoryClearsServerCardDetailsCacheOnLogoutLoginAndDelete() = runTest {
        val serverId = ServerId("server-1")
        val cacheKey = serverCardDetailsCacheKey(serverId)
        val (driver, cache) = inMemoryCache()
        val authDatasource = object : MediaDatasource by FakeDatasource() {
            override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> =
                DatasourceResult.Success(
                    DatasourceAuthSession(
                        sessionId = "session-new",
                        serverId = serverId,
                        serverUrl = request.serverUrl,
                        user = DatasourceUser(UserId("user-2"), request.username),
                        authState = DatasourceAuthState.Authenticated,
                        accessToken = "token-new",
                    ),
                )
        }
        val koin = startKoin {
            modules(
                productionSupportModule(),
                dataRealServerModule,
                module {
                    single<MediaDatasource> { authDatasource }
                    single<SqlDriver> { driver }
                    single { cache }
                },
            )
        }.koin
        try {
            val settingsStore = koin.get<SettingsStore>()
            val tokenStore = koin.get<TokenStore>()
            val serverRepo = koin.get<ServerRepository>()
            settingsStore.writeString(
                "emby.servers",
                "{\"servers\":[{\"id\":\"server-1\",\"name\":\"One\",\"baseUrl\":\"https://one.example.test\",\"type\":\"Emby\"," +
                    "\"session\":{\"sessionId\":\"session-1\",\"userId\":\"user-1\",\"userName\":\"Alice\"}}]}",
            )
            tokenStore.write(
                me.paxton.yanamix.data.server.RealServerRepository.tokenKey(serverId),
                "token-1",
            )

            // Verify ServerRecordDto.toProfile populates loggedInUserId.
            val initialServers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                serverRepo.servers(),
            ).value
            assertEquals(UserId("user-1"), initialServers.single().loggedInUserId)

            // 1. logout clears server card details cache via onSessionCleared / onSessionIdentityChanged.
            settingsStore.writeString(cacheKey, """{"serverId":"server-1","userId":"user-1","cachedAt":1}""")
            assertIs<DomainResult.Success<Unit>>(serverRepo.logout(serverId))
            assertNull(settingsStore.readString(cacheKey))

            // 2. login (account switch on same ServerId) clears server card details cache via onSessionIdentityChanged.
            settingsStore.writeString(cacheKey, """{"serverId":"server-1","userId":"user-1","cachedAt":2}""")
            val loggedIn = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                serverRepo.login(
                    ServerLoginRequest(
                        serverUrl = "https://one.example.test",
                        username = "Bob",
                        password = "secret",
                    ),
                ),
            ).value
            assertEquals(UserId("user-2"), loggedIn.server.loggedInUserId)
            assertNull(settingsStore.readString(cacheKey))

            // 3. deleteServer clears server card details cache via invalidateServerCache / onSessionIdentityChanged.
            settingsStore.writeString(cacheKey, """{"serverId":"server-1","userId":"user-2","cachedAt":3}""")
            assertIs<DomainResult.Success<Unit>>(serverRepo.deleteServer(serverId))
            assertNull(settingsStore.readString(cacheKey))
        } finally {
            koin.get<PendingOperationSynchronizer>().stop()
            stopKoin()
            driver.close()
        }
    }

    /**
     * 内存库替身：cache 与其 SqlDriver 必须成对覆盖（CT.5d）。只覆盖 cache 时，解析
     * SharedScopeMediaGc 会经 `get<SqlDriver>()` 创建生产文件库 `build/test-database`。
     */
    private fun inMemoryCache(): Pair<app.cash.sqldelight.db.SqlDriver, YanamixCache> {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        return driver to YanamixCache(driver)
    }

    // 生产 module 的运行前提（平台服务 + datasource）。抽成函数以便按测试需要替换其中的替身
    // （如把 AppLogger 换成可读回日志的 RecordingAppLogger）——dataRealServerModule 本身不动。
    private fun productionSupportModule(logger: AppLogger = TestLogger()) = module {
        single { FakeDatasource() } bind MediaDatasource::class
        single { MemorySettingsStore() } bind SettingsStore::class
        single { TestSystemLanguageProvider() } bind SystemLanguageProvider::class
        single { FixedSystemAppearanceProvider() } bind SystemAppearanceProvider::class
        single { MemoryTokenStore() } bind TokenStore::class
        single { MemorySecureStorage() } bind SecureStorage::class
        single { TestNetworkMonitor() } bind NetworkMonitor::class
        single { TestFileSystem() } bind AppFileSystem::class
        single { logger } bind AppLogger::class
        single { NoopCrashReporter } bind CrashReporter::class
        single {
            TestPlatformServices(
                tokenStore = get(),
                secureStorage = get(),
                settingsStore = get(),
                systemLanguageProvider = get(),
                systemAppearanceProvider = get(),
                networkMonitor = get(),
                fileSystem = get(),
                logger = get(),
                crashReporter = get(),
            )
        } bind PlatformServices::class
        single { FakeMediaPlayerFactory() } bind MediaPlayerFactory::class
    }

    private class FakeDatasource : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("emby"), DatasourceKind.MediaServer, "Emby")
        override val capabilities = DatasourceCapabilities()

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> = unsupported()
        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> = DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> = unsupported()
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> = unsupported()
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> = unsupported()
        override suspend fun personDetails(
            session: DatasourceAuthSession,
            ref: me.paxton.yanamix.domain.id.PersonRef,
        ): DatasourceResult<me.paxton.yanamix.domain.media.PersonDetail> = unsupported()
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> = unsupported()
        override suspend fun playback(
            session: DatasourceAuthSession,
            request: DatasourcePlaybackRequest,
        ): DatasourceResult<DatasourcePlayback> = unsupported()
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null

        private fun unsupported(): DatasourceResult.Failure = DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))
    }

    private class PlaybackCapableFakeDatasource(
        private val detailsByRef: Map<MediaRef, MediaDetail>,
    ) : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("emby"), DatasourceKind.MediaServer, "Emby")
        override val capabilities = DatasourceCapabilities()
        val detailRefs = mutableListOf<MediaRef>()

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> = unsupported()
        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> = DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> = unsupported()
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> = unsupported()
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
            detailRefs += ref
            return detailsByRef[ref]?.let { DatasourceResult.Success(it) } ?: unsupported()
        }
        override suspend fun personDetails(
            session: DatasourceAuthSession,
            ref: me.paxton.yanamix.domain.id.PersonRef,
        ): DatasourceResult<me.paxton.yanamix.domain.media.PersonDetail> = unsupported()
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> = unsupported()
        override suspend fun playback(
            session: DatasourceAuthSession,
            request: DatasourcePlaybackRequest,
        ): DatasourceResult<DatasourcePlayback> = DatasourceResult.Success(
            DatasourcePlayback(
                serverId = request.ref.serverId,
                mediaId = request.ref.mediaId,
                sources = listOf(
                    DatasourcePlaybackSource(
                        id = "source-1",
                        uri = "https://example.test/${request.ref.mediaId.value}.mp4",
                        delivery = PlaybackDelivery.Direct,
                        mediaSourceId = "file-1",
                    ),
                ),
                duration = 24.minutes,
                playSessionId = "play-session-1",
            ),
        )
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null

        private fun unsupported(): DatasourceResult.Failure = DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))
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

    private class TestSystemLanguageProvider : SystemLanguageProvider {
        override fun currentLanguageTag(): String = "en"
    }

    private class MemorySecureStorage : SecureStorage {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: SecureStorageKey): String? = values[key.value]
        override suspend fun write(key: SecureStorageKey, value: String?) {
            if (value == null) values.remove(key.value) else values[key.value] = value
        }
        override suspend fun remove(key: SecureStorageKey) {
            values.remove(key.value)
        }
    }

    private class TestNetworkMonitor : NetworkMonitor {
        private val mutableState = MutableStateFlow(NetworkState(isOnline = true))
        override val state: StateFlow<NetworkState> = mutableState.asStateFlow()
    }

    private class TestFileSystem : AppFileSystem {
        override val directories: AppDirectories = AppDirectories(
            cache = FileRef("build/test-cache"),
            database = FileRef("build/test-database"),
            settings = FileRef("build/test-settings"),
            downloads = FileRef("build/test-downloads"),
            fonts = FileRef("build/test-fonts"),
            logs = FileRef("build/test-logs"),
        )

        override suspend fun exists(file: FileRef): Boolean = false
        override suspend fun readBytes(file: FileRef): ByteArray = ByteArray(0)
        override suspend fun writeBytes(file: FileRef, bytes: ByteArray) = Unit
        override suspend fun delete(file: FileRef) = Unit
        override suspend fun deleteRecursively(directory: FileRef, allowedRoot: FileRef) = Unit
        override suspend fun createDirectories(directory: FileRef) = Unit
        override suspend fun moveAtomically(source: FileRef, target: FileRef) = Unit
    }

    private class TestLogger : AppLogger {
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
    }

    // traceId 不在 AppLogger.log() 签名里（生产由 StorageBackedLogger 在 log() 里同步捕获当前
    // 协程上下文/线程的值），故替身必须自己调 currentTraceId() 才能断言「这条日志有没有操作节点」。
    private class RecordingAppLogger : AppLogger {
        data class Entry(
            val message: String,
            val traceId: String?,
            val context: LogContext?,
        )

        // The synchronizer can log from a worker while the assertion iterates its snapshot.
        private val recorded = MutableStateFlow<List<Entry>>(emptyList())
        val entries: List<Entry> get() = recorded.value

        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            val entry = Entry(message, currentTraceId(), context)
            recorded.update { it + entry }
        }
    }

    private class TestPlatformServices(
        override val tokenStore: TokenStore,
        override val secureStorage: SecureStorage,
        override val settingsStore: SettingsStore,
        override val systemLanguageProvider: SystemLanguageProvider,
        override val systemAppearanceProvider: SystemAppearanceProvider,
        override val networkMonitor: NetworkMonitor,
        override val fileSystem: AppFileSystem,
        override val logger: AppLogger,
        override val crashReporter: CrashReporter,
    ) : PlatformServices

    private class FakeMediaPlayerFactory : MediaPlayerFactory {
        override val capabilities: PlayerCapabilities = PlayerCapabilities()
        override suspend fun createPlayer(): MediaPlayer = error("not needed")
    }
}
