package me.paxton.yanamix.appshell

import me.paxton.yanamix.appshell.di.platformFakeModule
import me.paxton.yanamix.data.dataFakeModule
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayerFactory
import org.koin.core.KoinApplication
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module

internal fun mediaPlayerBackendModule(factory: () -> MediaPlayerFactory): Module = module {
    single { factory() } bind MediaPlayerFactory::class
}

internal val fakePlayerBackendModule: Module
    get() = mediaPlayerBackendModule { FakeMediaPlayerFactory() }

/** An explicit test entry that exercises the same application ownership as platform entries. */
internal fun createTestYanamixApplication(
    platformModule: Module = platformFakeModule,
    playerBackendModule: Module = fakePlayerBackendModule,
    uiFormFactor: UiFormFactor = UiFormFactor.Handheld,
): KoinApplication = createYanamixApplication(
    platformModule = platformModule,
    dataModule = dataFakeModule,
    datasourceModule = null,
    playerBackendModule = playerBackendModule,
    uiFormFactor = uiFormFactor,
)
