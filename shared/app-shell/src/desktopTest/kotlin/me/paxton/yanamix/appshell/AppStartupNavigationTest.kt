package me.paxton.yanamix.appshell

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import coil3.ImageLoader
import coil3.disk.DiskCache
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.appshell.di.FakeSettingsStore
import me.paxton.yanamix.appshell.image.AppImageRuntime
import me.paxton.yanamix.appshell.image.AppImageRuntimeOwner
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.data.fake.FakeServerRepository
import me.paxton.yanamix.data.settings.RealSettingsRepository
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.ImageSizeTierProvider
import me.paxton.yanamix.domain.settings.MediaImageQuality
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore

@OptIn(ExperimentalTestApi::class)
class AppStartupNavigationTest {
    private class RecordingLogger : AppLogger {
        data class Entry(val level: LogLevel, val tag: String, val message: String, val cause: Throwable?)

        val entries = mutableListOf<Entry>()

        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            entries.add(Entry(level, tag, message, cause))
        }
    }

    @Test
    fun startupNavigationReachesLibraryAndMarksPreferenceReadyWhenReadBooleanThrows() = runDesktopComposeUiTest {
        val activeServer = ServerProfile(
            id = ServerId("srv-1"),
            name = "Test Emby",
            baseUrl = "https://emby.example.com",
        )
        val logger = RecordingLogger()
        val failingSettings = object : SettingsStore by FakeSettingsStore() {
            override suspend fun readBoolean(key: String): Boolean? {
                throw IllegalArgumentException("Corrupted boolean value in settings.properties")
            }
        }
        val servers = object : ServerRepository by FakeServerRepository() {
            override suspend fun activeServer(): DomainResult<ServerProfile?> =
                DomainResult.Success(activeServer)
        }
        val navRef = AtomicReference<AppNavigationState>()
        val observed = AtomicReference<AppStartupNavigation>()

        setContent {
            val scope = rememberCoroutineScope()
            val nav = remember(scope) { AppNavigationState(scope).also(navRef::set) }
            val runtimeOwner = remember(scope) {
                AppImageRuntimeOwner(scope, Dispatchers.Unconfined) {
                    object : AppImageRuntime {
                        override val imageLoader: ImageLoader get() = error("Unused")
                        override val diskCache: DiskCache get() = error("Unused")
                        override fun close() = Unit
                    }
                }.also { it.start() }
            }
            val settingsRepository = remember(scope) { RealSettingsRepository(failingSettings, scope, logger) }
            observed.set(
                rememberAppStartupNavigation(
                    nav = nav,
                    settingsStore = failingSettings,
                    settingsRepository = settingsRepository,
                    serverRepo = servers,
                    imageRuntimeOwner = runtimeOwner,
                    diagnosticScenario = null,
                    startupProbe = null,
                    logger = logger,
                ),
            )
        }

        mainClock.advanceTimeBy(1_200)
        waitForIdle()

        val nav = navRef.get()
        assertEquals(AppRoute.Library, nav.currentRoute.value)
        assertEquals(activeServer, nav.activeServer.value)
        val navigation = observed.get()
        assertTrue(navigation.sideNavigationExpandedPreferenceReady)
        assertNull(navigation.sideNavigationExpandedPreferenceState.value)
        assertTrue(
            logger.entries.any {
                it.level == LogLevel.Warning &&
                    it.tag == "AppStartupNavigation" &&
                    it.cause is IllegalArgumentException
            },
        )
    }

    @Test
    fun startupNavigationReachesServerManagementWhenReadBooleanThrowsIoErrorAndNoActiveServer() = runDesktopComposeUiTest {
        val failingSettings = object : SettingsStore by FakeSettingsStore() {
            override suspend fun readBoolean(key: String): Boolean? {
                throw IOException("Disk read failure")
            }
        }
        val servers = object : ServerRepository by FakeServerRepository() {
            override suspend fun activeServer(): DomainResult<ServerProfile?> =
                DomainResult.Success(null)
        }
        val navRef = AtomicReference<AppNavigationState>()
        val observed = AtomicReference<AppStartupNavigation>()

        setContent {
            val scope = rememberCoroutineScope()
            val nav = remember(scope) { AppNavigationState(scope).also(navRef::set) }
            val runtimeOwner = remember(scope) {
                AppImageRuntimeOwner(scope, Dispatchers.Unconfined) {
                    object : AppImageRuntime {
                        override val imageLoader: ImageLoader get() = error("Unused")
                        override val diskCache: DiskCache get() = error("Unused")
                        override fun close() = Unit
                    }
                }.also { it.start() }
            }
            val settingsRepository = remember(scope) { RealSettingsRepository(failingSettings, scope) }
            observed.set(
                rememberAppStartupNavigation(
                    nav = nav,
                    settingsStore = failingSettings,
                    settingsRepository = settingsRepository,
                    serverRepo = servers,
                    imageRuntimeOwner = runtimeOwner,
                    diagnosticScenario = null,
                    startupProbe = null,
                ),
            )
        }

        mainClock.advanceTimeBy(1_200)
        waitForIdle()

        assertEquals(AppRoute.ServerManagement, navRef.get().currentRoute.value)
        val navigation = observed.get()
        assertTrue(navigation.sideNavigationExpandedPreferenceReady)
        assertNull(navigation.sideNavigationExpandedPreferenceState.value)
    }

    @Test
    fun readSideNavigationExpandedPreferenceRethrowsCancellationException() = runBlocking {
        val cancellingSettings = object : SettingsStore by FakeSettingsStore() {
            override suspend fun readBoolean(key: String): Boolean? {
                throw CancellationException("Startup cancelled")
            }
        }
        assertFailsWith<CancellationException> {
            readSideNavigationExpandedPreference(cancellingSettings)
        }
        Unit
    }

    @Test
    fun startupNavigationWaitsForSettingsHydrationBeforeEnteringLibrarySoImageSizeTierProviderReturnsPersistedTier() =
        runDesktopComposeUiTest {
            val activeServer = ServerProfile(
                id = ServerId("srv-1"),
                name = "Test Emby",
                baseUrl = "https://emby.example.com",
            )
            val backing = FakeSettingsStore().also { store ->
                runBlocking {
                    store.writeString(SettingsRepository.KeyMediaImageQuality, MediaImageQuality.High.name)
                }
            }
            val enteredQualityRead = CompletableDeferred<Unit>()
            val releaseQualityRead = CompletableDeferred<Unit>()
            val delayedSettings = object : SettingsStore by backing {
                override suspend fun readString(key: String): String? {
                    if (key == SettingsRepository.KeyMediaImageQuality) {
                        enteredQualityRead.complete(Unit)
                        releaseQualityRead.await()
                    }
                    return backing.readString(key)
                }
            }
            val servers = object : ServerRepository by FakeServerRepository() {
                override suspend fun activeServer(): DomainResult<ServerProfile?> =
                    DomainResult.Success(activeServer)
            }
            val navRef = AtomicReference<AppNavigationState>()
            val tierProviderRef = AtomicReference<ImageSizeTierProvider>()

            setContent {
                val scope = rememberCoroutineScope()
                val nav = remember(scope) { AppNavigationState(scope).also(navRef::set) }
                val settingsRepository = remember(scope) {
                    RealSettingsRepository(delayedSettings, scope).also { repo ->
                        tierProviderRef.set(ImageSizeTierProvider { repo.mediaImageQuality.value })
                    }
                }
                val runtimeOwner = remember(scope) {
                    AppImageRuntimeOwner(scope, Dispatchers.Unconfined) {
                        object : AppImageRuntime {
                            override val imageLoader: ImageLoader get() = error("Unused")
                            override val diskCache: DiskCache get() = error("Unused")
                            override fun close() = Unit
                        }
                    }.also { it.start() }
                }
                rememberAppStartupNavigation(
                    nav = nav,
                    settingsStore = delayedSettings,
                    settingsRepository = settingsRepository,
                    serverRepo = servers,
                    imageRuntimeOwner = runtimeOwner,
                    diagnosticScenario = null,
                    startupProbe = null,
                )
            }

            waitUntil { enteredQualityRead.isCompleted }
            mainClock.advanceTimeBy(1_500)
            waitForIdle()

            assertEquals(
                AppRoute.Splash,
                navRef.get().currentRoute.value,
                "Startup navigation must stay on Splash until SettingsRepository finishes loading",
            )

            releaseQualityRead.complete(Unit)
            waitUntil { navRef.get().currentRoute.value == AppRoute.Library }
            waitForIdle()

            assertEquals(AppRoute.Library, navRef.get().currentRoute.value)
            assertEquals(
                MediaImageQuality.High,
                tierProviderRef.get().current(),
                "First ImageSizeTierProvider.current() read after entering Library must return persisted tier",
            )
        }
}
