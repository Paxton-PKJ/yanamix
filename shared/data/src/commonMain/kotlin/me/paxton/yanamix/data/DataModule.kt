package me.paxton.yanamix.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlin.coroutines.EmptyCoroutineContext
import me.paxton.yanamix.data.experiment.StorageDispatcherExperiment
import me.paxton.yanamix.data.aggregation.AggregateContentUseCase
import me.paxton.yanamix.data.aggregation.EvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.FindSameMediaAcrossServersUseCase
import me.paxton.yanamix.data.aggregation.RealAggregateContentUseCase
import me.paxton.yanamix.data.aggregation.RealEvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.RealFindSameMediaAcrossServersUseCase
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.createCacheDriver
import me.paxton.yanamix.data.fake.FakeMediaRepository
import me.paxton.yanamix.data.fake.FakePlaybackHistoryRepository
import me.paxton.yanamix.data.fake.FakeIconPackRepository
import me.paxton.yanamix.data.fake.FakeLibraryCategoryPreferenceRepository
import me.paxton.yanamix.data.fake.FakeServerRepository
import me.paxton.yanamix.data.fake.FakeTrackSelectionRepository
import me.paxton.yanamix.data.icon.RealIconPackRepository
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.data.media.CachingMediaRepository
import me.paxton.yanamix.data.media.CacheInFlightCoordinator
import me.paxton.yanamix.data.media.stableLogId
import me.paxton.yanamix.data.media.FakeMediaUserDataUseCase
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.media.RealDataChangeBus
import me.paxton.yanamix.data.media.RealMediaUserDataUseCase
import me.paxton.yanamix.data.playback.CachedPlaybackTracksSource
import me.paxton.yanamix.data.playback.FakePlaybackUseCase
import me.paxton.yanamix.data.playback.NoopSeekPreviewProvider
import me.paxton.yanamix.data.playback.PlaybackTracksCacheStore
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.RealPlaybackUseCase
import me.paxton.yanamix.data.playback.RealResolvePlaybackTargetUseCase
import me.paxton.yanamix.data.playback.RealSeekPreviewProvider
import me.paxton.yanamix.data.playback.RealTrackSelectionRepository
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.data.playback.SeekPreviewProvider
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.settings.RealLibraryCategoryPreferenceRepository
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.settings.ImageSizeTierProvider
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.IconPackRepository
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.PlaybackHistoryRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.playback.resolver.DefaultPlaybackResolver
import me.paxton.yanamix.playback.resolver.PlaybackResolver
import me.paxton.yanamix.playback.session.DefaultPlaybackSessionManager
import me.paxton.yanamix.playback.session.PlaybackSessionManager
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import org.koin.dsl.bind
import org.koin.dsl.binds
import org.koin.dsl.module

val dataFakeModule = module {
    // App-scoped mutation bus. Fakes don't emit, but holders still subscribe, so the binding
    // must exist here too (see ADR-0041).
    single { RealDataChangeBus() } bind DataChangeBus::class
    single { FakeServerRepository() } bind ServerRepository::class
    single { FakeIconPackRepository() } bind IconPackRepository::class
    single { FakeMediaRepository() } binds arrayOf(MediaRepository::class, CachedMediaSummarySource::class)
    single { FakeMediaUserDataUseCase() } bind MediaUserDataUseCase::class
    single { FakeTrackSelectionRepository() } bind TrackSelectionRepository::class
    single {
        FakeLibraryCategoryPreferenceRepository()
    } bind LibraryCategoryPreferenceRepository::class
    single {
        SettingsRepository(
            store = get<SettingsStore>(),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        )
    }
    // 图片档位提供者：把 SettingsRepository.mediaImageQuality 暴露为 domain 抽象供数据源层同步读取
    // （datasource:emby 只依赖此抽象，不依赖 shared:data，见 ADR-0030 v1.10）。current() 读 StateFlow.value，无挂起。
    single<ImageSizeTierProvider> {
        val settings = get<SettingsRepository>()
        ImageSizeTierProvider { settings.mediaImageQuality.value }
    }
    single {
        RealResolvePlaybackTargetUseCase(mediaRepository = get())
    } bind ResolvePlaybackTargetUseCase::class
    single {
        val historyRepo: FakePlaybackHistoryRepository = get()
        FakePlaybackUseCase(onHistoryUpsert = { historyRepo.upsert(it) })
        // 与生产装配同时绑两个接口（ADR-0057）：详情页注入的是 CachedPlaybackTracksSource，
        // fake 分支若不绑，fake 环境下该注入点会直接找不到实现。
    } binds arrayOf(PlaybackUseCase::class, CachedPlaybackTracksSource::class)
    single { FakePlaybackHistoryRepository() } bind PlaybackHistoryRepository::class
    // 假数据装配没有真实服务器会话，预览缩略图恒不可用（只显示悬停时间）。
    single { NoopSeekPreviewProvider } bind SeekPreviewProvider::class
    // 聚合用例（ADR-0042）：Real 实现纯组合 MediaRepository + ServerRepository，对 fake 仓库同样适用，
    // 无需单独的 fake 用例。fake 服务器默认不参与聚合，故聚合结果默认为空分区，符合空态预期。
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
}

val dataRealServerModule = module {
    // App-scoped mutation bus shared by every writer (media/user-data/session) and reader (holders).
    // See ADR-0041.
    single { RealDataChangeBus() } bind DataChangeBus::class
    single { DefaultPlaybackResolver() } bind PlaybackResolver::class
    single {
        DefaultPlaybackSessionManager(
            dataChangeBus = get<DataChangeBus>(),
        )
    } bind PlaybackSessionManager::class
    single {
        SettingsRepository(
            store = get<SettingsStore>(),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        )
    }
    // 图片档位提供者：把 SettingsRepository.mediaImageQuality 暴露为 domain 抽象供数据源层同步读取
    // （datasource:emby 只依赖此抽象，不依赖 shared:data，见 ADR-0030 v1.10）。current() 读 StateFlow.value，无挂起。
    single<ImageSizeTierProvider> {
        val settings = get<SettingsRepository>()
        ImageSizeTierProvider { settings.mediaImageQuality.value }
    }
    single {
        val platformServices = get<me.paxton.yanamix.platform.api.PlatformServices>()
        val cacheDir = platformServices.fileSystem.directories.cache.value
        val driver = createCacheDriver(cacheDir)
        YanamixCache(driver)
    }
    single { SqlCacheLifecycle(get<YanamixCache>()) }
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
        )
    } bind IconPackRepository::class
    single {
        RealServerRepository(
            datasource = get(),
            settingsStore = get<SettingsStore>(),
            tokenStore = get<TokenStore>(),
            invalidateServerCache = get<SqlCacheLifecycle>()::invalidateServer,
            invalidateInFlightCache = { serverId ->
                get<CacheInFlightCoordinator>().invalidateServer(serverId.value)
            },
        )
    } bind ServerRepository::class
    single {
        CachingMediaRepository(
            datasource = get(),
            cache = get<YanamixCache>(),
            settingsStore = get<SettingsStore>(),
            tokenStore = get<TokenStore>(),
            refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            dataChangeBus = get<DataChangeBus>(),
            inFlightCoordinator = get<CacheInFlightCoordinator>(),
            logger = getOrNull(),
            // 生产值为 Dispatchers.IO（ADR-0051）。StorageDispatcherExperiment 是临时 A/B 装置，
            // 缺省不生效；用完随其它实验装置一并删除（见 docs/stage-follow-ups.md）。
            storageContext = if (StorageDispatcherExperiment.forceCallerThread) {
                EmptyCoroutineContext
            } else {
                Dispatchers.IO
            },
        )
    } binds arrayOf(MediaRepository::class, CachedMediaSummarySource::class)
    single {
        RealMediaUserDataUseCase(
            datasource = get(),
            settingsStore = get<SettingsStore>(),
            tokenStore = get<TokenStore>(),
            dataChangeBus = get<DataChangeBus>(),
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
            // 播放信息文件固有部分的缓存（ADR-0057）。真实 app 走 SQL；fake 分支不注入（见下方 fake module），
            // 那里返回 NotFound 是真实答复而非降级。
            playbackTracksCache = PlaybackTracksCacheStore(
                cache = get<YanamixCache>(),
                logger = getOrNull<AppLogger>(),
            ),
            playbackCacheCoordinator = get<CacheInFlightCoordinator>(),
        )
    } binds arrayOf(PlaybackUseCase::class, CachedPlaybackTracksSource::class)
    single { FakePlaybackHistoryRepository() } bind PlaybackHistoryRepository::class
    // 进度条悬停预览缩略图（只读元数据 + 图片 URL，不建播放会话）。
    single {
        RealSeekPreviewProvider(
            datasource = get(),
            settingsStore = get<SettingsStore>(),
            tokenStore = get<TokenStore>(),
        )
    } bind SeekPreviewProvider::class
}
