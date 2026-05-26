package me.paxton.yanamix.data

import me.paxton.yanamix.data.fake.FakeMediaRepository
import me.paxton.yanamix.data.fake.FakePlaybackHistoryRepository
import me.paxton.yanamix.data.fake.FakeServerRepository
import me.paxton.yanamix.data.playback.FakePlaybackUseCase
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.PlaybackHistoryRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.bind
import org.koin.dsl.module

val dataFakeModule = module {
    singleOf(::FakeServerRepository) bind ServerRepository::class
    singleOf(::FakeMediaRepository) bind MediaRepository::class
    single {
        val historyRepo: FakePlaybackHistoryRepository = get()
        FakePlaybackUseCase(onHistoryUpsert = { historyRepo.upsert(it) })
    } bind PlaybackUseCase::class
    singleOf(::FakePlaybackHistoryRepository) bind PlaybackHistoryRepository::class
}
