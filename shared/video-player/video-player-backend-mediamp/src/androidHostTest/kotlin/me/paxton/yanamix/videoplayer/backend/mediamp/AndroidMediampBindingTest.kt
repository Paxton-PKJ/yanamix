package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertIs
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import org.koin.dsl.koinApplication

class AndroidMediampBindingTest {
    @Test
    fun productionModuleResolvesExoFactoryWithoutStartingAndroidServices() {
        val container = koinApplication { modules(mediampPlayerBackendModule()) }
        try {
            assertIs<AndroidMediampMediaPlayerFactory>(container.koin.get<MediaPlayerFactory>())
        } finally {
            container.close()
        }
    }
}
