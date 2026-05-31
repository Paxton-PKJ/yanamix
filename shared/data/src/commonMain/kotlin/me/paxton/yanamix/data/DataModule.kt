package me.paxton.yanamix.data

import me.paxton.yanamix.data.fake.FakeMediaRepository
import me.paxton.yanamix.data.fake.FakePlaybackHistoryRepository
import me.paxton.yanamix.data.fake.FakeServerRepository
import me.paxton.yanamix.data.media.RealMediaRepository
import me.paxton.yanamix.data.playback.FakePlaybackUseCase
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.PlaybackHistoryRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import org.koin.dsl.bind
import org.koin.dsl.module

val dataFakeModule = module {
    single { FakeServerRepository() } bind ServerRepository::class
    single { FakeMediaRepository() } bind MediaRepository::class
    single {
        val historyRepo: FakePlaybackHistoryRepository = get()
        FakePlaybackUseCase(onHistoryUpsert = { historyRepo.upsert(it) })
    } bind PlaybackUseCase::class
    single { FakePlaybackHistoryRepository() } bind PlaybackHistoryRepository::class
}

val dataRealServerModule = module {
    single {
        RealServerRepository(
            datasource = get(),
            settingsStore = get<SettingsStore>(),
            tokenStore = get<TokenStore>(),
        )
    } bind ServerRepository::class
    single {
        RealMediaRepository(
            datasource = get(),
            settingsStore = get<SettingsStore>(),
            tokenStore = get<TokenStore>(),
        )
    } bind MediaRepository::class
    single {
        val historyRepo: FakePlaybackHistoryRepository = get()
        FakePlaybackUseCase(onHistoryUpsert = { historyRepo.upsert(it) })
    } bind PlaybackUseCase::class
    single { FakePlaybackHistoryRepository() } bind PlaybackHistoryRepository::class
}
