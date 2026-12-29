package me.paxton.yanamix.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.data.aggregation.AggregateContentUseCase
import me.paxton.yanamix.data.aggregation.EvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.FindSameMediaAcrossServersUseCase
import me.paxton.yanamix.data.aggregation.RealAggregateContentUseCase
import me.paxton.yanamix.data.aggregation.RealEvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.RealFindSameMediaAcrossServersUseCase
import me.paxton.yanamix.data.fake.FakeMediaRepository
import me.paxton.yanamix.data.fake.FakePlaybackHistoryRepository
import me.paxton.yanamix.data.fake.FakeIconPackRepository
import me.paxton.yanamix.data.fake.FakeLibraryCategoryPreferenceRepository
import me.paxton.yanamix.data.fake.FakeServerRepository
import me.paxton.yanamix.data.fake.FakeTrackSelectionRepository
import me.paxton.yanamix.data.media.FakeMediaUserDataUseCase
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.media.RealDataChangeBus
import me.paxton.yanamix.data.playback.CachedPlaybackTracksSource
import me.paxton.yanamix.data.playback.FakePlaybackUseCase
import me.paxton.yanamix.data.playback.NoopSeekPreviewProvider
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.RealResolvePlaybackTargetUseCase
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.data.playback.SeekPreviewProvider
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
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import org.koin.dsl.bind
import org.koin.dsl.binds
import org.koin.dsl.module
import org.koin.dsl.onClose

/** Explicit test composition; production modules never include this module. */
val dataFakeModule get() = module {
    single { FakeDataResources() } onClose { it?.close() }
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
            scope = get<FakeDataResources>().scope,
        )
    } onClose { it?.close() }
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

/** Owns the test settings workers without exposing the production driver's internal owner. */
internal class FakeDataResources {
    private val job = SupervisorJob()
    val scope = CoroutineScope(job + Dispatchers.IO)

    fun close() {
        runBlocking { job.cancelAndJoin() }
    }
}
