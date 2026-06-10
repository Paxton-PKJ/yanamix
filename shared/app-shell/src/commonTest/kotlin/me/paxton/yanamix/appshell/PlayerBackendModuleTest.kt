package me.paxton.yanamix.appshell

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertSame
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayerFactory
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin

class PlayerBackendModuleTest {
    @AfterTest
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun fakePlayerBackendModuleProvidesFakeFactory() {
        val koin = startKoin { modules(fakePlayerBackendModule) }.koin

        assertIs<FakeMediaPlayerFactory>(koin.get<MediaPlayerFactory>())
    }

    @Test
    fun mediaPlayerBackendModuleUsesProvidedFactory() {
        val factory = MarkerMediaPlayerFactory()
        val koin = startKoin { modules(mediaPlayerBackendModule { factory }) }.koin

        assertSame(factory, koin.get<MediaPlayerFactory>())
    }

    private class MarkerMediaPlayerFactory : MediaPlayerFactory {
        override val capabilities: PlayerCapabilities = FakeMediaPlayerFactory().capabilities

        override suspend fun createPlayer(): MediaPlayer = error("Marker factory is only resolved by DI tests.")
    }
}
