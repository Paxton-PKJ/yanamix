package me.paxton.yanamix.data.player

import me.paxton.yanamix.platform.api.storage.SettingsStore
import org.koin.dsl.bind
import org.koin.dsl.module

val playerInteractionModule get() = module {
    single {
        RealPlayerInteractionSettingsRepository(settingsStore = get<SettingsStore>(), logger = getOrNull())
    } bind PlayerInteractionSettingsRepository::class
}
