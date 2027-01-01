package me.paxton.yanamix.player

import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.data.player.BackwardCacheCapacity
import me.paxton.yanamix.data.player.ForwardCacheCapacity
import me.paxton.yanamix.data.player.ForwardCacheDuration
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.PlayerCacheStorageChoice
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.data.player.TempFileCacheLimit
import me.paxton.yanamix.data.player.playerCacheSettingsModule
import me.paxton.yanamix.data.player.playerEngineSettingsModule
import me.paxton.yanamix.data.player.playerInteractionModule
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import me.paxton.yanamix.videoplayer.api.PlayerCacheStorage
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.PlayerVolumeState
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSink
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore
import me.paxton.yanamix.videoplayer.backend.mediamp.mediampMediaPlayerFactory
import org.koin.dsl.koinApplication
import org.koin.dsl.module

class SettingsDrivenMediaPlayerModuleTest {
    @Test
    fun eachNewPlayerUsesCurrentSettingsAndTheSameLogStore() = runBlocking {
        val parent = SupervisorJob()
        val scope = CoroutineScope(parent + Dispatchers.Unconfined)
        val logStore = MpvLogStore(scope)
        val store = MemorySettingsStore(mutableMapOf("player.backend" to "mpv"))
        val creations = mutableListOf<Creation>()
        val expectedCapabilities = PlayerCapabilities(supportsExternalSubtitles = true)
        val application = koinApplication {
            modules(
                module { single<SettingsStore> { store } },
                playerCacheSettingsModule(PlayerCacheOptions.Desktop),
                playerEngineSettingsModule,
                playerInteractionModule,
                settingsDrivenMediaPlayerModule(
                    diskCacheDir = "test-player-cache",
                    logSink = logStore,
                    mediampFactoryFor = { cache, engine, flow, sink, volume ->
                        object : MediaPlayerFactory {
                            override val capabilities = expectedCapabilities
                            override suspend fun createPlayer(): MediaPlayer {
                                val player = playerIdentity()
                                creations += Creation(cache, engine, flow, sink, volume, player)
                                sink.beginSession("player-${creations.size}")
                                sink.write(40, "factory", "player-${creations.size}", creations.size.toLong())
                                return player
                            }
                        }
                    },
                ),
            )
        }
        try {
            val factory = application.koin.get<MediaPlayerFactory>()
            assertSame(factory, application.koin.get<SettingsDrivenMediaPlayerFactory>())
            val cacheRepository = application.koin.get<PlayerCacheSettingsRepository>()
            val engineRepository = application.koin.get<PlayerEngineSettingsRepository>()
            val interactionRepository = application.koin.get<PlayerInteractionSettingsRepository>()
            val initialEngine = PlayerEngineSettings(mpvOptionsText = "hwdec=auto-safe")
            engineRepository.setSettings(initialEngine)
            interactionRepository.setConfig(
                PlayerInteractionConfig(desktopVolumePercent = 65, desktopMuted = true),
            )

            assertEquals(expectedCapabilities, factory.capabilities)
            val firstPlayer = factory.createPlayer()
            val first = creations.single()
            assertEquals(PlayerVolumeState(volumePercent = 65, isMuted = true), first.initialVolume)
            val defaults = PlayerCacheOptions.Desktop.defaults
            assertEquals(
                PlayerCacheSettings(
                    forwardDuration = defaults.forwardDuration.duration,
                    storage = PlayerCacheStorage.Memory(defaults.forwardCapacity.bytes, defaults.backwardCapacity.bytes),
                    diskCacheDir = "test-player-cache",
                ),
                first.cache,
            )
            assertEquals(initialEngine, first.engine)
            assertSame(logStore, first.logSink)
            assertSame(firstPlayer, first.player)

            val updatedEngine = PlayerEngineSettings(
                videoEnhancementMode = VideoEnhancementMode.Quality,
                mpvOptionsText = "hwdec=no\nscale=ewa_lanczossharp",
            )
            val initialObserved = CompletableDeferred<PlayerEngineSettings>()
            val updateObserved = CompletableDeferred<PlayerEngineSettings>()
            val collection = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                first.engineFlow.collect {
                    if (it == initialEngine) initialObserved.complete(it)
                    if (it == updatedEngine) updateObserved.complete(it)
                }
            }
            try {
                assertEquals(initialEngine, initialObserved.await())
                cacheRepository.setConfig(
                    defaults.copy(
                        forwardDuration = ForwardCacheDuration.Min8,
                        storage = PlayerCacheStorageChoice.TempFile,
                        forwardCapacity = ForwardCacheCapacity.Mib1024,
                        backwardCapacity = BackwardCacheCapacity.Mib512,
                        tempFileLimit = TempFileCacheLimit.Gib8,
                    ),
                )
                engineRepository.setSettings(updatedEngine)
                assertEquals(updatedEngine, updateObserved.await(), "The existing instance must receive the engine settings flow")
                assertEquals(1, creations.size, "Writing settings must not replace the current player")
                assertEquals(initialEngine, first.engine, "Construction options remain a snapshot")
                assertEquals(expectedCapabilities, factory.capabilities)

                val secondPlayer = factory.createPlayer()
                val second = creations.last()
                assertEquals(2, creations.size)
                assertNotSame(firstPlayer, secondPlayer)
                assertSame(secondPlayer, second.player)
                assertEquals(updatedEngine, second.engine)
                assertEquals(updatedEngine, second.engineFlow.first())
                assertEquals(
                    PlayerCacheSettings(
                        forwardDuration = ForwardCacheDuration.Min8.duration,
                        storage = PlayerCacheStorage.TempFile(TempFileCacheLimit.Gib8.bytes),
                        diskCacheDir = "test-player-cache",
                    ),
                    second.cache,
                )
                assertSame(logStore, second.logSink)
                assertEquals(expectedCapabilities, factory.capabilities)
                logStore.changes.first { logStore.snapshot().totalCount == 2 }
                val logs = logStore.snapshot()
                assertEquals(listOf("player-2", "player-1"), logs.entries.map { it.line })
                assertEquals(listOf("player-1", "player-2"), logs.sessions.map { it.label })
                assertTrue("player.backend" !in store.readKeys)
                assertTrue("player.backend" !in store.writeKeys)
                assertEquals("mpv", store.values["player.backend"])
            } finally {
                collection.cancelAndJoin()
            }
            application.close()
            assertTrue(parent.isActive, "Closing Koin must leave the caller-owned log scope active")
        } finally {
            application.close()
            scope.cancel()
        }
    }

    @Test
    fun productionModuleUsesMediampCapabilitiesAndIgnoresLegacyBackendKey() = runBlocking {
        val store = MemorySettingsStore(mutableMapOf("player.backend" to "mpv"))
        val application = koinApplication {
            modules(
                module { single<SettingsStore> { store } },
                playerCacheSettingsModule(PlayerCacheOptions.Desktop),
                playerEngineSettingsModule,
                settingsDrivenMediaPlayerModule(diskCacheDir = "test-player-cache", logSink = MpvLogSink.Noop),
            )
        }
        try {
            val factory = application.koin.get<MediaPlayerFactory>()
            assertEquals(mediampMediaPlayerFactory().capabilities, factory.capabilities)
            assertTrue(store.readKeys.isEmpty(), "Capabilities must not read persisted backend or engine settings")
            assertTrue(store.writeKeys.isEmpty(), "Resolving the factory must not migrate or rewrite the old backend key")
            assertEquals("mpv", store.values["player.backend"])
        } finally {
            application.close()
        }
    }

    private data class Creation(
        val cache: PlayerCacheSettings,
        val engine: PlayerEngineSettings,
        val engineFlow: Flow<PlayerEngineSettings>,
        val logSink: MpvLogSink,
        val initialVolume: PlayerVolumeState?,
        val player: MediaPlayer,
    )

    // Only identity is needed here: production settings and Koin are real, native player creation is the seam.
    private fun playerIdentity(): MediaPlayer = Proxy.newProxyInstance(
        MediaPlayer::class.java.classLoader,
        arrayOf(MediaPlayer::class.java),
    ) { _, method, _ -> error("Unexpected player operation: ${method.name}") } as MediaPlayer

    private class MemorySettingsStore(
        val values: MutableMap<String, String> = mutableMapOf(),
    ) : SettingsStore {
        val readKeys = mutableListOf<String>()
        val writeKeys = mutableListOf<String>()

        override suspend fun readString(key: String): String? {
            readKeys += key
            return values[key]
        }

        override suspend fun writeString(key: String, value: String?) {
            writeKeys += key
            if (value == null) values.remove(key) else values[key] = value
        }

        override suspend fun readBoolean(key: String): Boolean? = readString(key)?.toBooleanStrictOrNull()
        override suspend fun writeBoolean(key: String, value: Boolean?) = writeString(key, value?.toString())
    }
}
