package me.paxton.yanamix.data.danmaku

import me.paxton.yanamix.danmaku.api.DanmakuProvider
import me.paxton.yanamix.data.DataResources
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import org.koin.dsl.bind
import org.koin.dsl.module

val danmakuModule get() = module {
    single {
        RealDanmakuSettingsRepository(settingsStore = get<SettingsStore>(), logger = getOrNull())
    } bind DanmakuSettingsRepository::class

    single {
        RealDanmakuFontStore(fileSystem = get<AppFileSystem>())
    } bind DanmakuFontStore::class

    single {
        RealDanmakuUseCase(
            providers = getAll<DanmakuProvider>(),
            settingsRepository = get(),
            logger = getOrNull(),
            fetchScope = getOrNull<DataResources>()?.scope,
        )
    } bind DanmakuUseCase::class
}
