package me.paxton.yanamix.appshell

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import coil3.ColorImage
import coil3.ImageLoader
import coil3.memory.MemoryCache
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.appshell.di.FakeAppFileSystem
import me.paxton.yanamix.appshell.di.FakeAppLogger
import me.paxton.yanamix.appshell.di.FakeNetworkMonitor
import me.paxton.yanamix.appshell.di.FakePlatformServices
import me.paxton.yanamix.appshell.di.FakeSecureStorage
import me.paxton.yanamix.appshell.di.FakeSettingsStore
import me.paxton.yanamix.appshell.di.FakeSystemLanguageProvider
import me.paxton.yanamix.appshell.di.FakeTokenStore
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.dataRealServerModule
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.settings.MediaImageQuality
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.appearance.FixedSystemAppearanceProvider
import me.paxton.yanamix.platform.api.appearance.SystemAppearanceProvider
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.logging.NoopCrashReporter
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.storage.SecureStorage
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import me.paxton.yanamix.ui.foundation.image.LocalImageLoader
import org.koin.compose.getKoin
import org.koin.core.Koin
import org.koin.dsl.binds
import org.koin.dsl.module

@OptIn(ExperimentalTestApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class AppMediaImageQualityCacheTest {
    @Test
    fun coldStartWithDelayedNonDefaultMediaImageQualityPreservesSqlAndMemoryCaches() = runDesktopComposeUiTest {
        val backingStore = FakeSettingsStore().also { store ->
            runBlocking {
                store.writeString(SettingsRepository.KeyMediaImageQuality, MediaImageQuality.High.name)
            }
        }
        val enteredQualityRead = CompletableDeferred<Unit>()
        val releaseQualityRead = CompletableDeferred<Unit>()
        val delayedSettingsStore = object : SettingsStore by backingStore {
            override suspend fun readString(key: String): String? {
                if (key == SettingsRepository.KeyMediaImageQuality) {
                    enteredQualityRead.complete(Unit)
                    releaseQualityRead.await()
                }
                return backingStore.readString(key)
            }
        }

        val directory = Files.createTempDirectory("app-quality-cold-start-")
        val koinRef = AtomicReference<Koin>()
        val imageLoaderRef = AtomicReference<ImageLoader>()
        try {
            setContent {
                YanamixApp(
                    platformModule = testPlatformModule(directory, delayedSettingsStore),
                    dataModule = dataRealServerModule,
                    datasourceModule = testDatasourceModule(),
                    playerBackendModule = fakePlayerBackendModule,
                    playerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
                    platformDiagnosticsConfig = PlatformDiagnosticsConfig.fake(),
                    windowOverlay = {
                        val koin = getKoin()
                        val loader = LocalImageLoader.current
                        SideEffect {
                            koinRef.set(koin)
                            imageLoaderRef.set(loader)
                        }
                    },
                )
            }

            waitUntil { enteredQualityRead.isCompleted && koinRef.get() != null && imageLoaderRef.get() != null }
            waitForIdle()

            val koin = koinRef.get()
            val settingsRepository = koin.get<SettingsRepository>()
            val sqlCache = koin.get<YanamixCache>()
            val memoryCache = assertNotNull(imageLoaderRef.get().memoryCache, "Expected Coil memoryCache")
            val memoryKey = MemoryCache.Key("cold-start-thumb")

            // Seed both SQLite media cache and Coil memory cache while SettingsRepository hydration is still in flight.
            sqlCache.cachedLibraryQueries.insertOrReplace(
                "libraries:cold-start",
                "srv-1",
                "usr-1",
                "lib-1",
                "Movies",
                "Movie",
                1L,
            )
            memoryCache[memoryKey] = MemoryCache.Value(
                image = ColorImage(color = 0xFF3366AA.toInt(), width = 1, height = 1),
            )
            assertEquals(1L, sqlCache.cachedLibraryQueries.countAll().executeAsOne())
            assertNotNull(memoryCache[memoryKey])

            // Release the delayed SettingsStore read returning MediaImageQuality.High.
            releaseQualityRead.complete(Unit)
            runBlocking { settingsRepository.awaitLoaded() }
            waitUntil { settingsRepository.mediaImageQuality.value == MediaImageQuality.High }
            mainClock.advanceTimeBy(1_200)
            waitForIdle()

            assertEquals(MediaImageQuality.High, settingsRepository.mediaImageQuality.value)
            assertEquals(
                1L,
                sqlCache.cachedLibraryQueries.countAll().executeAsOne(),
                "Cold start hydration of non-default MediaImageQuality must not clear SQLite media cache",
            )
            assertNotNull(
                memoryCache[memoryKey],
                "Cold start hydration of non-default MediaImageQuality must not clear image memory cache",
            )
        } finally {
            runOnUiThread { scene.setContent {} }
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    @Test
    fun changingMediaImageQualityAfterStartupClearsSqlAndMemoryCaches() = runDesktopComposeUiTest {
        val backingStore = FakeSettingsStore().also { store ->
            runBlocking {
                store.writeString(SettingsRepository.KeyMediaImageQuality, MediaImageQuality.High.name)
            }
        }
        val directory = Files.createTempDirectory("app-quality-change-")
        val koinRef = AtomicReference<Koin>()
        val imageLoaderRef = AtomicReference<ImageLoader>()
        try {
            setContent {
                YanamixApp(
                    platformModule = testPlatformModule(directory, backingStore),
                    dataModule = dataRealServerModule,
                    datasourceModule = testDatasourceModule(),
                    playerBackendModule = fakePlayerBackendModule,
                    playerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
                    platformDiagnosticsConfig = PlatformDiagnosticsConfig.fake(),
                    windowOverlay = {
                        val koin = getKoin()
                        val loader = LocalImageLoader.current
                        SideEffect {
                            koinRef.set(koin)
                            imageLoaderRef.set(loader)
                        }
                    },
                )
            }

            waitUntil { koinRef.get() != null && imageLoaderRef.get() != null }
            val koin = koinRef.get()
            val settingsRepository = koin.get<SettingsRepository>()
            runBlocking { settingsRepository.awaitLoaded() }
            waitUntil { settingsRepository.mediaImageQuality.value == MediaImageQuality.High }
            waitForIdle()

            val sqlCache = koin.get<YanamixCache>()
            val memoryCache = assertNotNull(imageLoaderRef.get().memoryCache, "Expected Coil memoryCache")
            val memoryKey = MemoryCache.Key("post-startup-thumb")

            sqlCache.cachedLibraryQueries.insertOrReplace(
                "libraries:post-startup",
                "srv-1",
                "usr-1",
                "lib-1",
                "Movies",
                "Movie",
                1L,
            )
            memoryCache[memoryKey] = MemoryCache.Value(
                image = ColorImage(color = 0xFF3366AA.toInt(), width = 1, height = 1),
            )
            assertEquals(1L, sqlCache.cachedLibraryQueries.countAll().executeAsOne())
            assertNotNull(memoryCache[memoryKey])

            // User changes quality tier after startup -> must clear both SQLite cache and image memory cache.
            runBlocking {
                settingsRepository.setMediaImageQuality(MediaImageQuality.Low)
            }
            waitUntil {
                sqlCache.cachedLibraryQueries.countAll().executeAsOne() == 0L &&
                    memoryCache[memoryKey] == null
            }

            assertEquals(0L, sqlCache.cachedLibraryQueries.countAll().executeAsOne())
            assertNull(memoryCache[memoryKey])
        } finally {
            runOnUiThread { scene.setContent {} }
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    private fun testPlatformModule(directory: java.nio.file.Path, settingsStore: SettingsStore) = module {
        val fileSystem = object : AppFileSystem by FakeAppFileSystem() {
            override val directories = AppDirectories(
                cache = FileRef(directory.resolve("cache").toString()),
                database = FileRef(directory.resolve("database").toString()),
                settings = FileRef(directory.resolve("settings").toString()),
                downloads = FileRef(directory.resolve("downloads").toString()),
                fonts = FileRef(directory.resolve("fonts").toString()),
                logs = FileRef(directory.resolve("logs").toString()),
            )
        }
        single<PlatformServices>(createdAtStart = true) {
            FakePlatformServices(
                tokenStore = FakeTokenStore(),
                secureStorage = FakeSecureStorage(),
                settingsStore = settingsStore,
                systemLanguageProvider = FakeSystemLanguageProvider(),
                systemAppearanceProvider = FixedSystemAppearanceProvider(),
                networkMonitor = FakeNetworkMonitor(),
                fileSystem = fileSystem,
                logger = FakeAppLogger(),
                crashReporter = NoopCrashReporter,
            )
        }
        single<TokenStore> { get<PlatformServices>().tokenStore }
        single<SecureStorage> { get<PlatformServices>().secureStorage }
        single<SettingsStore> { get<PlatformServices>().settingsStore }
        single<SystemLanguageProvider> { get<PlatformServices>().systemLanguageProvider }
        single<SystemAppearanceProvider> { get<PlatformServices>().systemAppearanceProvider }
        single<NetworkMonitor> { get<PlatformServices>().networkMonitor }
        single<AppFileSystem> { get<PlatformServices>().fileSystem }
        single<AppLogger> { get<PlatformServices>().logger }
        single<CrashReporter> { get<PlatformServices>().crashReporter }
    }

    private fun testDatasourceModule() = module {
        val datasourceType = Class.forName("me.paxton.yanamix.datasource.api.MediaDatasource")
        val datasource = Proxy.newProxyInstance(datasourceType.classLoader, arrayOf(datasourceType)) { proxy, method, arguments ->
            when (method.name) {
                "toString" -> "Unused test datasource"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === arguments?.firstOrNull()
                else -> error("Unexpected datasource request: ${method.name}")
            }
        }
        single { datasource } binds arrayOf(datasourceType.kotlin)
        single<me.paxton.yanamix.domain.image.ImageRequestPolicy> {
            me.paxton.yanamix.appshell.image.TestImageRequestPolicy
        }
    }
}
