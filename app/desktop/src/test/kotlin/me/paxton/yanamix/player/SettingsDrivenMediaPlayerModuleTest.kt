package me.paxton.yanamix.player

import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory

class SettingsDrivenMediaPlayerModuleTest {
    @Test
    fun productionSettingsSubscriptionIsCreatedAtApplicationStart() {
        // This gate exists because P4c proved that manually constructing lifecycle components in
        // tests says nothing about whether the production Koin graph ever creates them.
        val module = settingsDrivenMediaPlayerModule(
            diskCacheDir = "build/test-player-cache",
            mediampFactoryFor = { _, _, _ -> error("metadata-only test") },
            mpvFactory = { _ -> error("metadata-only test") },
            overrideChoice = null,
            onBackendActivated = {},
            observeScope = CoroutineScope(EmptyCoroutineContext),
        )

        assertTrue(module.eagerInstances.any { it.beanDefinition.primaryType == MediaPlayerFactory::class })
    }
}
