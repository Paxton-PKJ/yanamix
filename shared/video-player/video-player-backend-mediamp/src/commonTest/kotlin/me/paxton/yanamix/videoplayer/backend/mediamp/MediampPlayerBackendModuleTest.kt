package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerResult
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import kotlin.test.AfterTest
import kotlin.test.assertIs

class MediampPlayerBackendModuleTest {
    @AfterTest
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun moduleProvidesMediaPlayerFactory() {
        val koin = startKoin { modules(mediampPlayerBackendModule()) }.koin
        val factory = koin.get<MediaPlayerFactory>()
        kotlin.test.assertSame(factory, koin.get<MediaPlayerFactory>())
    }

    @Test
    fun unavailableFactoryDisablesCapabilitiesAndFailsExplicitly() = runTest {
        val factory = UnavailableMediampMediaPlayerFactory(reason = "test platform")
        assertEquals(false, factory.capabilities.supportsSurfaceBinding)
        assertEquals(false, factory.capabilities.supportsSeek)
        assertTrue(factory.capabilities.surfaceCapabilities.supportedHosts.isEmpty())

        val player = factory.createPlayer()
        val result = player.load(PlayerMedia(id = "m1", sources = emptyList()), null)
        assertIs<PlayerResult.Failure>(result)
        assertIs<PlayerError.UnsupportedOperation>(result.error)
        assertTrue(result.error.message.contains("test platform"))

        assertIs<PlayerResult.Success<Unit>>(player.release())
        assertNull((player.load(PlayerMedia(id = "m2", sources = emptyList()), null) as? PlayerResult.Success<*>))
    }
}
