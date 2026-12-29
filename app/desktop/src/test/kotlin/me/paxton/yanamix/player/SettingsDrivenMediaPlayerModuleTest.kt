package me.paxton.yanamix.player

import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.data.player.PlayerBackendChoice
import me.paxton.yanamix.data.player.PlayerBackendSettingsRepository
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.data.player.RealPlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.RealPlayerEngineSettingsRepository
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import org.koin.dsl.koinApplication
import org.koin.dsl.module

class SettingsDrivenMediaPlayerModuleTest {
    @Test
    fun closingApplicationCancelsTheFactorySubscriptionButKeepsCallerScopeActive() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val parent = SupervisorJob()
        val scope = CoroutineScope(parent + Dispatchers.Unconfined)
        val settings = object : SettingsStore {
            override suspend fun readString(key: String): String? = null
            override suspend fun writeString(key: String, value: String?) = Unit
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val backend = object : PlayerBackendSettingsRepository {
            override suspend fun getBackend() = PlayerBackendChoice.Mediamp
            override suspend fun setBackend(choice: PlayerBackendChoice) = Unit
            override fun observeBackend() = flow<PlayerBackendChoice> {
                entered.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
        }
        val application = koinApplication {
            modules(
                module {
                    single<PlayerBackendSettingsRepository> { backend }
                    single<PlayerCacheSettingsRepository> { RealPlayerCacheSettingsRepository(settings, PlayerCacheOptions.Desktop) }
                    single<PlayerEngineSettingsRepository> { RealPlayerEngineSettingsRepository(settings) }
                },
                settingsDrivenMediaPlayerModule(
                    diskCacheDir = "build/test-player-cache",
                    mediampFactoryFor = { _, _, _ -> error("No player should be created") },
                    mpvFactory = { error("No player should be created") },
                    overrideChoice = null,
                    onBackendActivated = {},
                    observeScope = scope,
                ),
            )
        }
        try {
            assertTrue(entered.isCompleted, "The eager factory must subscribe during container startup")
            application.close()
            // Before onClose was wired the flow continued collecting in the injected app scope.
            assertTrue(cancelled.isCompleted)
            assertTrue(parent.isActive)
        } finally {
            application.close()
            scope.cancel()
        }
    }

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
