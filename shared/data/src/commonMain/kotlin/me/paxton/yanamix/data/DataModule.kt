package me.paxton.yanamix.data

import app.cash.sqldelight.db.SqlDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.aggregation.AggregateContentUseCase
import me.paxton.yanamix.data.aggregation.EvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.FindSameMediaAcrossServersUseCase
import me.paxton.yanamix.data.aggregation.RealAggregateContentUseCase
import me.paxton.yanamix.data.aggregation.RealEvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.RealFindSameMediaAcrossServersUseCase
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.data.sync.PendingOperationSynchronizer
import me.paxton.yanamix.data.sync.SessionProgressEnqueueOutcome
import me.paxton.yanamix.data.sync.StopConfirmationKey
import me.paxton.yanamix.data.sync.SyncQueueObserver
import me.paxton.yanamix.data.sync.enqueueProgressForSessionIfCurrent
import me.paxton.yanamix.data.sync.enqueueStopIfCurrent
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.createCacheDriver
import me.paxton.yanamix.data.icon.RealIconPackRepository
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.data.media.CachingMediaRepository
import me.paxton.yanamix.data.media.CacheInFlightCoordinator
import me.paxton.yanamix.data.media.SharedScopeMediaGc
import me.paxton.yanamix.data.media.stableLogId
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.media.RealDataChangeBus
import me.paxton.yanamix.data.media.RealMediaUserDataUseCase
import me.paxton.yanamix.data.playback.CachedPlaybackTracksSource
import me.paxton.yanamix.data.playback.PlaybackSeriesDetailCache
import me.paxton.yanamix.data.playback.PlaybackTracksCacheStore
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.RealPlaybackUseCase
import me.paxton.yanamix.data.playback.RealResolvePlaybackTargetUseCase
import me.paxton.yanamix.data.playback.RealSeekPreviewProvider
import me.paxton.yanamix.data.playback.RealTrackSelectionRepository
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.data.playback.SeekPreviewProvider
import me.paxton.yanamix.data.server.AuthSessionLifecycle
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.settings.RealLibraryCategoryPreferenceRepository
import me.paxton.yanamix.data.settings.RealSettingsRepository
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.settings.ImageSizeTierProvider
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.IconPackRepository
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.server.serverCardDetailsCacheKey
import me.paxton.yanamix.playback.resolver.DefaultPlaybackResolver
import me.paxton.yanamix.playback.resolver.PlaybackResolver
import me.paxton.yanamix.playback.session.DefaultPlaybackSessionManager
import me.paxton.yanamix.playback.session.PlaybackProgressSink
import me.paxton.yanamix.playback.session.PlaybackSessionManager
import me.paxton.yanamix.playback.session.PlaybackStopReceipt
import me.paxton.yanamix.playback.session.PlaybackStopSink
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import org.koin.dsl.bind
import org.koin.dsl.binds
import org.koin.dsl.module
import org.koin.dsl.onClose

val dataRealServerModule get() = module {
    single { DataResources(logger = getOrNull()) } onClose { it?.close() }
    // App-scoped mutation bus shared by every writer (media/user-data/session) and reader (holders).
    // See ADR-0041.
    single { RealDataChangeBus() } bind DataChangeBus::class
    single { DefaultPlaybackResolver() } bind PlaybackResolver::class
    single {
        DefaultPlaybackSessionManager(
            dataChangeBus = get<DataChangeBus>(),
            progressSink = object : PlaybackProgressSink {
                override suspend fun enqueue(
                    report: me.paxton.yanamix.datasource.api.PlaybackProgressReport,
                ): me.paxton.yanamix.domain.error.DomainResult<Unit> = enqueue(report, clientPlaybackSessionId = null)

                override suspend fun enqueue(
                    report: me.paxton.yanamix.datasource.api.PlaybackProgressReport,
                    clientPlaybackSessionId: String?,
                ): me.paxton.yanamix.domain.error.DomainResult<Unit> =
                    // 进度入队是本地用户状态的第三处写入口（另两处：CachingMediaRepository.setFavorite、
                    // RealMediaUserDataUseCase.writeWatchState）。它不包 trace 时，入队日志没有操作节点，
                    // 在查看器里就是一条「本地操作已入队」素行——真机实测剩 4 条，全是 kind=SetProgress。
                    // 此前漏掉的原因：排查时按「enqueue 这个函数名的调用点」搜，而进度走的是另一个函数名
                    // enqueueProgress，前者的字面量搜不到它。
                    // 注：本注释刻意不写出那两个带括号的调用形态，免得下次同款 grep 被这行命中。
                    withNewTrace {
                        when (
                            get<PendingOperationStore>().enqueueProgressForSessionIfCurrent(
                                report = report,
                                clientPlaybackSessionId = clientPlaybackSessionId,
                            )
                        ) {
                            SessionProgressEnqueueOutcome.ServerDeleted ->
                                me.paxton.yanamix.domain.error.DomainResult.Failure(
                                    me.paxton.yanamix.domain.error.DomainError.Unauthorized(
                                        "No active Emby session for server: ${report.serverId.value}",
                                    ),
                                )
                            is SessionProgressEnqueueOutcome.Enqueued,
                            SessionProgressEnqueueOutcome.Suppressed,
                            -> me.paxton.yanamix.domain.error.DomainResult.Success(Unit)
                        }
                    }
            },
            stopSink = object : PlaybackStopSink {
                override suspend fun enqueue(
                    report: me.paxton.yanamix.datasource.api.PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                ): me.paxton.yanamix.domain.error.DomainResult<PlaybackStopReceipt> =
                    enqueue(
                        report = report,
                        clientPlaybackSessionId = clientPlaybackSessionId,
                        expectConfirmation = false,
                    )

                override suspend fun enqueue(
                    report: me.paxton.yanamix.datasource.api.PlaybackStopReport,
                    clientPlaybackSessionId: String?,
                    expectConfirmation: Boolean,
                ): me.paxton.yanamix.domain.error.DomainResult<PlaybackStopReceipt> =
                    // Local terminal persistence uses minimal NonCancellable so page exit / route
                    // teardown does not drop the SQLite write, while remote confirmation below
                    // remains strictly cancellable.
                    withContext(NonCancellable) {
                        withNewTrace {
                            val synchronizer = get<PendingOperationSynchronizer>()
                            val record = get<PendingOperationStore>().enqueueStopIfCurrent(
                                report = report,
                                clientPlaybackSessionId = clientPlaybackSessionId,
                                onCommitted = { committed ->
                                    if (expectConfirmation) {
                                        synchronizer.registerExpectedStopConfirmation(
                                            operationId = committed.id,
                                            serverId = committed.serverId,
                                            userId = committed.userId,
                                        )
                                    }
                                },
                            )
                            if (record == null) {
                                me.paxton.yanamix.domain.error.DomainResult.Failure(
                                    me.paxton.yanamix.domain.error.DomainError.Unauthorized(
                                        "No active Emby session for server: ${report.serverId.value}",
                                    ),
                                )
                            } else {
                                me.paxton.yanamix.domain.error.DomainResult.Success(
                                    PlaybackStopReceipt(
                                        operationId = record.id,
                                        serverId = me.paxton.yanamix.domain.id.ServerId(record.serverId),
                                        userId = me.paxton.yanamix.domain.id.UserId(record.userId),
                                        clientPlaybackSessionId = clientPlaybackSessionId,
                                    ),
                                )
                            }
                        }
                    }

                override suspend fun awaitConfirmation(
                    receipt: PlaybackStopReceipt,
                ): me.paxton.yanamix.domain.error.DomainResult<Unit> =
                    get<PendingOperationSynchronizer>().awaitStopConfirmation(
                        StopConfirmationKey(
                            operationId = receipt.operationId,
                            serverId = receipt.serverId.value,
                            userId = receipt.userId.value,
                            clientPlaybackSessionId = receipt.clientPlaybackSessionId,
                        ),
                    )

                override fun cancelConfirmation(receipt: PlaybackStopReceipt) {
                    get<PendingOperationSynchronizer>().cancelExpectedStopConfirmation(receipt.operationId)
                }

                override suspend fun releaseSession(
                    serverId: me.paxton.yanamix.domain.id.ServerId,
                    userId: me.paxton.yanamix.domain.id.UserId,
                    mediaId: me.paxton.yanamix.domain.id.MediaId,
                    clientPlaybackSessionId: String,
                ) {
                    withContext(NonCancellable) {
                        get<PendingOperationStore>().releaseTerminatedPlaybackSession(
                            serverId = serverId.value,
                            userId = userId.value,
                            entityId = mediaId.value,
                            clientPlaybackSessionId = clientPlaybackSessionId,
                        )
                    }
                }
            },
        )
    } bind PlaybackSessionManager::class
    // SettingsRepository launches loadFromStore() from init. Keep its lifecycle explicit at the
    // application boundary: settings must be created by the production module, not only when a
    // particular screen happens to resolve a theme dependency.
    single<SettingsRepository>(createdAtStart = true) {
        RealSettingsRepository(
            store = get<SettingsStore>(),
            scope = get<DataResources>().scope,
            logger = getOrNull(),
        )
    } onClose { (it as? RealSettingsRepository)?.close() }
    // 图片档位提供者：把 SettingsRepository.mediaImageQuality 暴露为 domain 抽象供数据源层同步读取
    // （datasource:emby 只依赖此抽象，不依赖 shared:data，见 ADR-0030 v1.10）。current() 读 StateFlow.value，无挂起。
    single<ImageSizeTierProvider> {
        val settings = get<SettingsRepository>()
        ImageSizeTierProvider { settings.mediaImageQuality.value }
    }
    // 唯一 SqlDriver（CT.5d）：YanamixCache 与 SharedScopeMediaGc 必须共用同一个实例——同一路径的
    // 两个 driver 各自开连接，不构成同一条事务。工厂只在这里调用一次，初始化与迁移仍由它完成。
    single<SqlDriver> {
        val platformServices = get<me.paxton.yanamix.platform.api.PlatformServices>()
        val databaseDir = platformServices.fileSystem.directories.database.value
        get<DataResources>().driver { createCacheDriver(databaseDir) }
    }
    single { YanamixCache(get<SqlDriver>()) }
    single { SharedScopeMediaGc(get<SqlDriver>()) }
    // 两处 storageContext 的生产值都是 Dispatchers.IO（ADR-0051 v1.2）：队列写入口与缓存清理
    // 都由页面 Holder / LaunchedEffect 发起，即 Compose 主线程调度器。
    single {
        SqlCacheLifecycle(
            sqlCache = get<YanamixCache>(),
            storageContext = Dispatchers.IO,
            inFlightCoordinator = get<CacheInFlightCoordinator>(),
        )
    }
    single { AuthSessionLifecycle() }
    single {
        PendingOperationStore(
            cache = get<YanamixCache>(),
            logger = getOrNull(),
            storageContext = Dispatchers.IO,
            sqlCacheLifecycle = get<SqlCacheLifecycle>(),
        )
    }
    single(createdAtStart = true) {
        PendingOperationSynchronizer(
            store = get<PendingOperationStore>(),
            datasource = get(),
            settingsStore = get<SettingsStore>(),
            tokenStore = get<TokenStore>(),
            networkMonitor = get<me.paxton.yanamix.platform.api.PlatformServices>().networkMonitor,
            scope = get<DataResources>().scope,
            logger = getOrNull(),
            dataChangeBus = get<DataChangeBus>(),
        ).also { it.start() }
    } onClose { it?.close() }
    // ADR-0072 决策 C：同步中心唯一状态源。无 createdAtStart——Koin 的 single 在首次被解析时
    // 才构造，构造那一刻起 SQL 订阅随 SharingStarted.Eagerly 常驻（.4 的生产接线断言届时补）。
    single {
        SyncQueueObserver(
            cache = get<YanamixCache>(),
            blockedServers = get<PendingOperationSynchronizer>().blockedServers,
            networkState = get<me.paxton.yanamix.platform.api.PlatformServices>().networkMonitor.state,
            scope = get<DataResources>().scope,
            // 生产值 Dispatchers.IO（同 storageContext，ADR-0051）
            context = Dispatchers.IO,
            logger = getOrNull(),
        )
    } onClose { it?.close() }
    single {
        val logger = getOrNull<me.paxton.yanamix.platform.api.logging.AppLogger>()
        CacheInFlightCoordinator { event ->
            logger?.log(
                level = me.paxton.yanamix.platform.api.logging.LogLevel.Debug,
                tag = "CacheInFlightCoordinator",
                message = "缓存请求协调: ${event.coordination}",
                context = me.paxton.yanamix.platform.api.logging.LogContext(
                    domain = me.paxton.yanamix.platform.api.logging.LogDomain.Library,
                    extras = buildMap {
                        put(me.paxton.yanamix.platform.api.logging.LogContext.EXTRA_CACHE_IDENTITY, event.identity.stableLogId())
                        put(me.paxton.yanamix.platform.api.logging.LogContext.EXTRA_CACHE_KIND, event.identity.kind)
                        put(me.paxton.yanamix.platform.api.logging.LogContext.EXTRA_CACHE_INTENT, event.intent.name)
                        put(me.paxton.yanamix.platform.api.logging.LogContext.EXTRA_CACHE_GENERATION, event.generation.toString())
                        put(me.paxton.yanamix.platform.api.logging.LogContext.EXTRA_CACHE_COORDINATION, event.coordination)
                        event.rejection?.let {
                            put(me.paxton.yanamix.platform.api.logging.LogContext.EXTRA_CACHE_COMMIT, "rejected")
                            put(me.paxton.yanamix.platform.api.logging.LogContext.EXTRA_CACHE_COMMIT_REJECTION, it)
                        }
                    },
                ),
            )
        }
    }
    single {
        ServerTokenResolver(
            settingsStore = get<SettingsStore>(),
            tokenStore = get<TokenStore>(),
        )
    }
    single {
        RealIconPackRepository(
            settingsStore = get<SettingsStore>(),
            fileSystem = get<me.paxton.yanamix.platform.api.PlatformServices>().fileSystem,
            serverRepository = get(),
            logger = get(),
        )
    }.onClose { it?.close() } bind IconPackRepository::class
    single {
        val settingsStore = get<SettingsStore>()
        RealServerRepository(
            datasource = get(),
            settingsStore = settingsStore,
            tokenStore = get<TokenStore>(),
            invalidateServerCache = { serverId ->
                get<SqlCacheLifecycle>().invalidateServer(serverId)
                settingsStore.writeString(serverCardDetailsCacheKey(serverId), null)
            },
            invalidateInFlightCache = { serverId ->
                get<CacheInFlightCoordinator>().invalidateServer(serverId.value)
            },
            // 经同步器丢弃：同一入口删除 SQL 行并清除内存阻塞集，避免删除后角标仍停在 Blocked（分支 2 第 4 项）。
            discardPendingOperations = { serverId ->
                get<PendingOperationSynchronizer>().discardServer(serverId)
            },
            cpuDispatcher = Dispatchers.Default,
            onSessionCleared = { serverId ->
                get<PendingOperationSynchronizer>().onSessionCleared(serverId)
                settingsStore.writeString(serverCardDetailsCacheKey(serverId), null)
            },
            onSessionUpdated = { serverId ->
                get<PendingOperationSynchronizer>().onSessionUpdated(serverId)
                get<CachingMediaRepository>().onSessionUpdated(serverId)
            },
            onSessionIdentityChanged = { serverId ->
                get<CachingMediaRepository>().onSessionChanged(serverId)
                get<RealTrackSelectionRepository>().onSessionChanged(serverId)
                settingsStore.writeString(serverCardDetailsCacheKey(serverId), null)
            },
            clearTrackSelections = { serverId ->
                get<RealTrackSelectionRepository>().clearServer(serverId)
            },
            authSessionLifecycle = get<AuthSessionLifecycle>(),
            logger = getOrNull(),
        )
    } bind ServerRepository::class
    single {
        CachingMediaRepository(
            datasource = get(),
            sqlCacheLifecycle = get<SqlCacheLifecycle>(),
            sharedScopeMediaGc = get<SharedScopeMediaGc>(),
            settingsStore = get<SettingsStore>(),
            tokenStore = get<TokenStore>(),
            refreshScope = get<DataResources>().scope,
            dataChangeBus = get<DataChangeBus>(),
            inFlightCoordinator = get<CacheInFlightCoordinator>(),
            pendingOperationStore = get<PendingOperationStore>(),
            logger = getOrNull(),
            // 生产值 Dispatchers.IO（ADR-0051）
            storageContext = Dispatchers.IO,
            authSessionLifecycle = get<AuthSessionLifecycle>(),
        )
    } binds arrayOf(MediaRepository::class, CachedMediaSummarySource::class, PlaybackSeriesDetailCache::class)
    single {
        RealMediaUserDataUseCase(
            settingsStore = get<SettingsStore>(),
            tokenStore = get<TokenStore>(),
            dataChangeBus = get<DataChangeBus>(),
            pendingOperationStore = get<PendingOperationStore>(),
        )
    } bind MediaUserDataUseCase::class
    single {
        RealAggregateContentUseCase(
            mediaRepository = get(),
            serverRepository = get(),
            categoryPreferenceRepo = get(),
        )
    } bind AggregateContentUseCase::class
    single {
        RealFindSameMediaAcrossServersUseCase(
            mediaRepository = get(),
            serverRepository = get(),
        )
    } bind FindSameMediaAcrossServersUseCase::class
    single {
        RealEvaluateCrossServerEpisodeCopiesUseCase(
            mediaRepository = get(),
            playbackUseCase = get(),
            trackSelectionRepository = get(),
            settingsStore = get<SettingsStore>(),
            systemLanguageProvider = get<SystemLanguageProvider>(),
        )
    } bind EvaluateCrossServerEpisodeCopiesUseCase::class
    single {
        RealTrackSelectionRepository(settingsStore = get<SettingsStore>())
    } bind TrackSelectionRepository::class
    single {
        RealLibraryCategoryPreferenceRepository(
            settingsStore = get<SettingsStore>(),
            dataChangeBus = get<DataChangeBus>(),
        )
    } bind LibraryCategoryPreferenceRepository::class
    single {
        RealResolvePlaybackTargetUseCase(mediaRepository = get())
    } bind ResolvePlaybackTargetUseCase::class
    // 播放信息文件固有部分的缓存（ADR-0057）。真实 app 走 SQL；fake 分支不注入（见 dataFakeModule），
    // 那里返回 NotFound 是真实答复而非降级。
    // 单独成 definition 而非内联在 RealPlaybackUseCase 里：生产装配的 storageContext 需要被单独取出断言
    // （DataModuleTest），内联时没有可解析的句柄。生产值 Dispatchers.IO（ADR-0051 v1.2）。
    single {
        PlaybackTracksCacheStore(
            cache = get<YanamixCache>(),
            logger = getOrNull<AppLogger>(),
            storageContext = Dispatchers.IO,
            sqlCacheLifecycle = get<SqlCacheLifecycle>(),
        )
    }
    single {
        RealPlaybackUseCase(
            datasource = get(),
            settingsStore = get<SettingsStore>(),
            systemLanguageProvider = get<SystemLanguageProvider>(),
            tokenStore = get<TokenStore>(),
            resolver = get<PlaybackResolver>(),
            sessionManager = get<PlaybackSessionManager>(),
            playerFactory = get<MediaPlayerFactory>(),
            trackSelectionRepository = get<TrackSelectionRepository>(),
            playbackTracksCache = get<PlaybackTracksCacheStore>(),
            playbackCacheCoordinator = get<CacheInFlightCoordinator>(),
            cache = get<YanamixCache>(),
            storageContext = Dispatchers.IO,
            sqlCacheLifecycle = get<SqlCacheLifecycle>(),
            pendingOperationStore = get<PendingOperationStore>(),
            seriesDetailCache = get<PlaybackSeriesDetailCache>(),
            authSessionLifecycle = get<AuthSessionLifecycle>(),
        )
    } binds arrayOf(PlaybackUseCase::class, CachedPlaybackTracksSource::class)
    // 进度条悬停预览缩略图（只读元数据 + 图片 URL，不建播放会话）。
    single {
        RealSeekPreviewProvider(
            datasource = get(),
            settingsStore = get<SettingsStore>(),
            tokenStore = get<TokenStore>(),
        )
    } bind SeekPreviewProvider::class
}
