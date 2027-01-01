package me.paxton.yanamix.appshell

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import app.cash.sqldelight.db.SqlDriver
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.appshell.di.platformFakeModule
import me.paxton.yanamix.appshell.di.FakeAppFileSystem
import me.paxton.yanamix.appshell.di.FakeAppLogger
import me.paxton.yanamix.appshell.di.FakeNetworkMonitor
import me.paxton.yanamix.appshell.di.FakePlatformServices
import me.paxton.yanamix.appshell.di.FakeSecureStorage
import me.paxton.yanamix.appshell.di.FakeSettingsStore
import me.paxton.yanamix.appshell.di.FakeSystemLanguageProvider
import me.paxton.yanamix.appshell.di.FakeTokenStore
import me.paxton.yanamix.appshell.diagnostics.LibraryInteractionFixture
import me.paxton.yanamix.data.dataRealServerModule
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.data.sync.PendingOperationSynchronizer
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
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.feature.library.LibraryStateHolder
import org.koin.compose.getKoin
import org.koin.core.Koin
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose
import org.koin.dsl.binds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, androidx.compose.ui.InternalComposeUiApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AppLifetimeTest {
    private interface ResourceAlias
    private class EagerResource(var closed: Int = 0) : ResourceAlias

    @Test
    fun fakePlatformResolvesOptionalConstructorDefaultsWithoutStringBinding() {
        val application = createTestYanamixApplication(platformModule = platformFakeModule)
        try {
            val koin = application.koin
            val platform = koin.get<PlatformServices>()
            assertEquals("en", platform.systemLanguageProvider.currentLanguageTag())
            assertSame(platform.systemLanguageProvider, koin.get<SystemLanguageProvider>())
            assertSame(platform.tokenStore, koin.get<TokenStore>())
            assertSame(platform.settingsStore, koin.get<SettingsStore>())
            assertSame(platform.secureStorage, koin.get<SecureStorage>())
            assertSame(platform.systemAppearanceProvider, koin.get<SystemAppearanceProvider>())
            assertSame(platform.networkMonitor, koin.get<NetworkMonitor>())
            assertSame(platform.fileSystem, koin.get<AppFileSystem>())
            assertSame(platform.logger, koin.get<AppLogger>())
            assertSame(platform.crashReporter, koin.get<CrashReporter>())
        } finally {
            application.close()
        }
    }

    @Test
    fun fullAppParameterChangeRetainsRealSynchronizerSettingsAndDriver() = runDesktopComposeUiTest {
        val directory = Files.createTempDirectory("app-container-lifetime-")
        val created = IntArray(5)
        val platformCreations = AtomicInteger()
        val revision = mutableStateOf(0)
        var observedRevision = -1
        var currentKoin: Koin? = null
        // A runtime proxy avoids adding the datasource API to this module's compile dependencies.
        // This fixture has no servers or queued writes; invoking the datasource is a test failure.
        val datasourceType = Class.forName("me.paxton.yanamix.datasource.api.MediaDatasource")
        val datasourceRequests = AtomicInteger()
        val datasource = Proxy.newProxyInstance(datasourceType.classLoader, arrayOf(datasourceType)) { proxy, method, arguments ->
            when (method.name) {
                "toString" -> "Unused test datasource"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === arguments?.firstOrNull()
                else -> {
                    datasourceRequests.incrementAndGet()
                    error("Unexpected datasource request: ${method.name}")
                }
            }
        }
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
        // Match production's eager PlatformServices root and interface aliases. A module that
        // includes platformFakeModule would load its AppFileSystem after this test's override.
        val platform = module {
            single<PlatformServices>(createdAtStart = true) {
                platformCreations.incrementAndGet()
                FakePlatformServices(
                    tokenStore = FakeTokenStore(),
                    secureStorage = FakeSecureStorage(),
                    settingsStore = FakeSettingsStore(),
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
        val datasourceModule = module {
            single { datasource } binds arrayOf(datasourceType.kotlin)
            single<me.paxton.yanamix.domain.image.ImageRequestPolicy> {
                me.paxton.yanamix.appshell.image.TestImageRequestPolicy
            }
        }
        fun backend() = module {
            includes(fakePlayerBackendModule)
            repeat(5) { index ->
                single(named("eager-$index"), createdAtStart = true) {
                    created[index]++
                    EagerResource()
                }
            }
        }
        try {
            setContent {
                val value = revision.value
                YanamixApp(
                    platformModule = platform,
                    dataModule = dataRealServerModule,
                    datasourceModule = datasourceModule,
                    playerBackendModule = backend(),
                    playerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake().copy(stageDescription = value.toString()),
                    platformDiagnosticsConfig = PlatformDiagnosticsConfig.fake(),
                    windowOverlay = {
                        val koin = getKoin()
                        SideEffect { currentKoin = koin; observedRevision = value }
                    },
                )
            }
            waitForIdle()
            mainClock.advanceTimeBy(1_100)
            waitUntil { currentKoin != null }
            val original = currentKoin!!
            val synchronizer = original.get<PendingOperationSynchronizer>()
            val settings = original.get<SettingsRepository>()
            val driver = original.get<SqlDriver>()
            assertSame(fileSystem, original.get<PlatformServices>().fileSystem)
            assertSame(fileSystem, original.get<AppFileSystem>())
            runOnUiThread { revision.value++ }
            waitUntil { observedRevision == 1 }
            assertSame(original, currentKoin)
            assertSame(synchronizer, currentKoin!!.get<PendingOperationSynchronizer>())
            assertSame(settings, currentKoin!!.get<SettingsRepository>())
            assertSame(driver, currentKoin!!.get<SqlDriver>())
            assertEquals(listOf(1, 1, 1, 1, 1), created.toList())
            assertEquals(1, platformCreations.get())
            assertEquals(0, datasourceRequests.get())
        } finally {
            runOnUiThread { scene.setContent {} }
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    // Before the fix, KoinApplication creates eager instances before its remember lookup.
    // The new context API is absent in the old source; restoring that implementation must make
    // the creation-count assertions fail when the observed parameter changes.
    @Test
    fun parameterRecompositionCreatesEachEagerResourceOnlyOnce() = runDesktopComposeUiTest {
        val created = IntArray(5)
        val parameter = mutableStateOf(0)
        var observedParameter = -1
        var firstKoin: Koin? = null
        var currentKoin: Koin? = null
        val resources = module {
            repeat(5) { index ->
                single(named("eager-$index"), createdAtStart = true) {
                    created[index]++
                    EagerResource()
                } onClose { it?.let { resource -> resource.closed++ } }
            }
        }
        var applicationCreations = 0
        setContent {
            val revision = parameter.value
            YanamixApplicationContext(application = null, createApplication = {
                applicationCreations++
                createTestYanamixApplication(playerBackendModule = resources)
            }) {
                val koin = getKoin()
                SideEffect { currentKoin = koin; observedParameter = revision }
            }
        }
        waitForIdle()
        firstKoin = currentKoin
        val instances = (0..4).map { firstKoin!!.get<EagerResource>(named("eager-$it")) }
        runOnUiThread { parameter.value++ }
        waitForIdle()
        assertEquals(1, observedParameter)
        assertEquals(1, applicationCreations)
        assertEquals(listOf(1, 1, 1, 1, 1), created.toList())
        assertSame(firstKoin, currentKoin)
        runOnUiThread { scene.setContent {} }
        waitForIdle()
        assertEquals(listOf(1, 1, 1, 1, 1), instances.map { it.closed })
    }

    @Test
    fun sharedModuleDefinitionsDoNotShareInstancesOrCloseAnotherApplication() {
        fun included() = module {
            single(createdAtStart = true) { EagerResource() }
                .onClose { it?.let { resource -> resource.closed++ } } binds arrayOf(ResourceAlias::class)
        }
        fun definition() = module { includes(included()) }
        val first = createTestYanamixApplication(playerBackendModule = definition())
        val second = createTestYanamixApplication(playerBackendModule = definition())
        val firstResource = first.koin.get<EagerResource>()
        val secondResource = second.koin.get<EagerResource>()
        try {
            assertNotSame(firstResource, secondResource)
            assertSame(firstResource, first.koin.get<ResourceAlias>())
            assertSame(secondResource, second.koin.get<ResourceAlias>())
            first.close()
            assertEquals(1, firstResource.closed)
            assertEquals(0, secondResource.closed)
            assertSame(secondResource, second.koin.get<EagerResource>())
        } finally {
            first.close()
            second.close()
        }
        assertEquals(1, secondResource.closed)
    }

    @Test
    fun factoryGetterModulesReturnDistinctInstancesOnEachAccess() {
        assertNotSame(me.paxton.yanamix.data.danmaku.danmakuModule, me.paxton.yanamix.data.danmaku.danmakuModule)
        assertNotSame(
            me.paxton.yanamix.danmaku.source.dandanplay.dandanplayModule,
            me.paxton.yanamix.danmaku.source.dandanplay.dandanplayModule,
        )
        assertNotSame(
            me.paxton.yanamix.danmaku.source.dandanplaycompatible.dandanplayCompatibleModule,
            me.paxton.yanamix.danmaku.source.dandanplaycompatible.dandanplayCompatibleModule,
        )
        assertNotSame(platformFakeModule, platformFakeModule)
    }

    @Test
    fun prebuiltYanamixAppOverloadReusesContainerWithoutClosingOnDispose() = runDesktopComposeUiTest {
        val directory = Files.createTempDirectory("app-prebuilt-overload-")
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
        val platform = module {
            single<PlatformServices>(createdAtStart = true) {
                FakePlatformServices(
                    tokenStore = FakeTokenStore(),
                    secureStorage = FakeSecureStorage(),
                    settingsStore = FakeSettingsStore(),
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
            single { me.paxton.yanamix.data.image.ServerTokenResolver(get(), get()) }
            single<me.paxton.yanamix.domain.image.ImageRequestPolicy> {
                me.paxton.yanamix.appshell.image.TestImageRequestPolicy
            }
            single<SqlDriver> {
                app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver(
                    app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver.IN_MEMORY,
                )
            }
            single {
                me.paxton.yanamix.data.cache.SqlCacheLifecycle(
                    me.paxton.yanamix.data.cache.YanamixCache(get<SqlDriver>()),
                )
            }
        }
        val application = createTestYanamixApplication(
            platformModule = platform,
            playerBackendModule = module {
                includes(fakePlayerBackendModule)
                single(createdAtStart = true) { EagerResource() } onClose { it?.let { resource -> resource.closed++ } }
            },
        )
        val resource = application.koin.get<EagerResource>()
        var observedKoin: Koin? = null
        try {
            setContent {
                YanamixApp(
                    application = application,
                    hasRealDataSource = false,
                    playerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
                    platformDiagnosticsConfig = PlatformDiagnosticsConfig.fake(),
                    windowOverlay = {
                        val koin = getKoin()
                        SideEffect { observedKoin = koin }
                    },
                )
            }
            waitForIdle()
            mainClock.advanceTimeBy(1_100)
            waitUntil { observedKoin != null }
            assertSame(application.koin, observedKoin)
            runOnUiThread { scene.setContent {} }
            waitForIdle()
            assertEquals(0, resource.closed)
            assertSame(resource, application.koin.get<EagerResource>())
        } finally {
            application.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
        }
        assertEquals(1, resource.closed)
    }

    @Test
    fun activityCompositionDoesNotOwnApplicationContainer() = runDesktopComposeUiTest {
        val application = createTestYanamixApplication(playerBackendModule = module {
            single(createdAtStart = true) { EagerResource() } onClose { it?.let { resource -> resource.closed++ } }
        })
        val resource = application.koin.get<EagerResource>()
        try {
            setContent {
                YanamixApplicationContext(application, createApplication = { error("Application must be reused") }) {}
            }
            waitForIdle()
            runOnUiThread { scene.setContent {} }
            waitForIdle()
            assertEquals(0, resource.closed)
            assertSame(resource, application.koin.get<EagerResource>())
        } finally {
            application.close()
        }
        assertEquals(1, resource.closed)
    }

    @Test
    fun replacingServerGenerationCancelsOldHolderCollectors() = runDesktopComposeUiTest {
        val fixture = LibraryInteractionFixture().also { it.releaseInitialData() }
        val eventSource = MutableSharedFlow<DataChangeEvent>()
        val bus = object : DataChangeBus {
            override val events = eventSource
            override fun emit(event: DataChangeEvent) { check(eventSource.tryEmit(event)) }
        }
        val parent = CoroutineScope(SupervisorJob())
        val server = mutableStateOf(fixture.serverId)
        var currentScope: CoroutineScope? = null
        var currentHolder: LibraryStateHolder? = null
        try {
            setContent {
                val scope = rememberHolderScope(parent, "Library", server.value, onFailure = { _, failure -> throw failure })
                val holder = remember(scope) {
                    LibraryStateHolder(
                        mediaRepo = fixture.repository,
                        categoryPreferenceRepo = fixture.preferences,
                        serverId = server.value,
                        scope = scope,
                        dataChangeBus = bus,
                    )
                }
                SideEffect { currentScope = scope; currentHolder = holder }
            }
            waitForIdle()
            waitUntil { eventSource.subscriptionCount.value == 1 }
            val oldScope = currentScope!!
            val oldHolder = currentHolder!!
            val oldCollector = oldScope.launch { awaitCancellation() }
            runOnUiThread { server.value = ServerId("replacement-server") }
            waitForIdle()
            assertFalse(oldScope.coroutineContext[Job]!!.isActive, "The old server's Holder generation must be cancelled")
            runBlocking { oldScope.coroutineContext[Job]!!.join() }
            waitUntil { eventSource.subscriptionCount.value == 1 }
            assertTrue(oldCollector.isCancelled)
            assertNotSame(oldHolder, currentHolder)
            assertNotSame(oldScope, currentScope)
            assertTrue(currentScope!!.coroutineContext[Job]!!.isActive)
        } finally {
            parent.coroutineContext[Job]!!.cancel()
            runBlocking { parent.coroutineContext[Job]!!.join() }
            fixture.close()
        }
        assertFalse(currentScope!!.coroutineContext[Job]!!.isActive)
        assertEquals(0, eventSource.subscriptionCount.value)
    }

    @Test
    fun failingPageCancelsItsGenerationAndKeepsOtherPagesAndApplicationAlive() = runTest {
        val failures = mutableListOf<Pair<String, Throwable>>()
        val application = OwnedAppScope(this, "AppShell", cancelOnFailure = false) { page, failure -> failures += page to failure }
        val library = OwnedAppScope(application, "Library") { page, failure -> failures += page to failure }
        val favorites = OwnedAppScope(application, "Favorites") { page, failure -> failures += page to failure }
        val collector = library.launch { awaitCancellation() }
        val error = IllegalStateException("storage failed", IllegalArgumentException("original cause"))
        library.launch { throw error }
        runCurrent()
        assertSame(error, failures.single().second)
        assertEquals("Library", failures.single().first)
        assertTrue(collector.isCancelled)
        assertFalse(library.coroutineContext[Job]!!.isActive)
        assertTrue(application.coroutineContext[Job]!!.isActive)
        var actionRan = false
        favorites.launch { actionRan = true }
        runCurrent()
        assertTrue(actionRan)
        favorites.launch { throw CancellationException("normal cancellation") }
        runCurrent()
        assertEquals(1, failures.size)
        assertTrue(favorites.coroutineContext[Job]!!.isActive)
        application.close()
        assertFalse(favorites.coroutineContext[Job]!!.isActive)
    }

    @Test
    fun sameServerSessionGenerationSwitchInvalidatesRootHoldersWithoutExtraFetchesOnSameAccountTabSwitch() = runDesktopComposeUiTest {
        val application = createTestYanamixApplication()
        val koin = application.koin
        val serverId = ServerId("server-session-switch")
        val profile = me.paxton.yanamix.domain.server.ServerProfile(
            id = serverId,
            name = "Home Emby",
            baseUrl = "https://emby.example.com",
            type = me.paxton.yanamix.domain.server.ServerType.Emby,
            loggedIn = true,
        )
        val sessionGeneration = kotlinx.coroutines.flow.MutableStateFlow(0L)
        val libraryObserveCalls = AtomicInteger(0)
        val suggestionCalls = AtomicInteger(0)
        val baseMediaRepo = koin.get<me.paxton.yanamix.domain.repository.MediaRepository>()
        val wrappedMediaRepo = object : me.paxton.yanamix.domain.repository.MediaRepository by baseMediaRepo {
            override fun observeSessionGeneration(serverId: ServerId) = sessionGeneration

            override fun observeLibraries(query: me.paxton.yanamix.domain.media.LibraryQuery) =
                baseMediaRepo.observeLibraries(query).also { libraryObserveCalls.incrementAndGet() }

            override suspend fun searchSuggestions(query: me.paxton.yanamix.domain.media.SearchSuggestionQuery) =
                baseMediaRepo.searchSuggestions(query).also { suggestionCalls.incrementAndGet() }
        }
        val appScope = CoroutineScope(SupervisorJob())
        val activeTabIndex = mutableStateOf(0)
        val serverCardDetailsCacheStore = me.paxton.yanamix.feature.servermanagement.ServerCardDetailsCacheStoreImpl(koin.get())
        val snackbarManager = me.paxton.yanamix.ui.foundation.component.AppSnackbarManager()
        val inMemoryDriver = app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver(
            app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver.IN_MEMORY,
        )
        val cacheCleaner = me.paxton.yanamix.data.cache.CacheCleaner(
            sqlCacheLifecycle = me.paxton.yanamix.data.cache.SqlCacheLifecycle(
                me.paxton.yanamix.data.cache.YanamixCache(inMemoryDriver),
            ),
            sqlCacheSizeBytes = { 0L },
            imageDiskCacheSizeBytes = { 0L },
            playerDiskCacheSizeBytes = { 0L },
            serverCardDetailsCacheSizeBytes = { 0L },
            danmakuFontSizeBytes = { 0L },
            iconPackSizeBytes = { 0L },
            clearImageMemoryCache = {},
            clearImageDiskCache = {},
            clearFailedImageState = {},
        )
        val settingsWriteErrors = me.paxton.yanamix.feature.settings.SettingsWriteErrors(logger = koin.get()) {}
        var capturedHolders: AppRootPageHolders? = null
        try {
            setContent {
                // Reading activeTabIndex simulates switching tabs within the same account.
                @Suppress("UNUSED_VARIABLE")
                val tab = activeTabIndex.value
                val holders = rememberAppRootPageHolders(
                    appScope = appScope,
                    reportScopeFailure = { _, failure -> throw failure },
                    serverRepo = koin.get(),
                    mediaRepo = wrappedMediaRepo,
                    libraryCategoryPreferenceRepo = koin.get(),
                    settingsStore = koin.get(),
                    serverCardDetailsCacheStore = serverCardDetailsCacheStore,
                    snackbarManager = snackbarManager,
                    activeServer = profile,
                    dataChangeBus = koin.get(),
                    libraryWorkloadDiagnostics = null,
                    aggregateContentUseCase = koin.get(),
                    aggregationEnabled = false,
                    settingsRepository = koin.get(),
                    cacheCleaner = cacheCleaner,
                    settingsWriteErrors = settingsWriteErrors,
                )
                SideEffect { capturedHolders = holders }
            }
            waitForIdle()
            val initialHolders = capturedHolders!!
            val initialLibrary = initialHolders.libraryHolder!!
            val initialSearch = initialHolders.searchHolder.value!!
            val initialFavorites = initialHolders.favoritesHolder.value!!
            waitUntil { libraryObserveCalls.get() >= 1 && suggestionCalls.get() >= 1 }
            waitForIdle()
            val librariesBeforeTabSwitch = libraryObserveCalls.get()
            val suggestionsBeforeTabSwitch = suggestionCalls.get()

            // Same-account tab switches must reuse existing holders with zero extra fetches.
            runOnUiThread { activeTabIndex.value = 1 }
            waitForIdle()
            runOnUiThread { activeTabIndex.value = 2 }
            waitForIdle()
            val afterTabHolders = capturedHolders!!
            assertSame(initialLibrary, afterTabHolders.libraryHolder)
            assertSame(initialSearch, afterTabHolders.searchHolder.value)
            assertSame(initialFavorites, afterTabHolders.favoritesHolder.value)
            assertEquals(librariesBeforeTabSwitch, libraryObserveCalls.get(), "Same-account tab switch must not re-fetch libraries")
            assertEquals(suggestionsBeforeTabSwitch, suggestionCalls.get(), "Same-account tab switch must not re-fetch suggestions")

            // Real same-server session switch invalidates loaded root holders even with no new user request.
            sessionGeneration.value = 1L
            waitUntil { capturedHolders?.libraryHolder !== initialLibrary }
            waitForIdle()
            val afterSwitchHolders = capturedHolders!!
            assertNotSame(initialLibrary, afterSwitchHolders.libraryHolder)
            assertNotSame(initialSearch, afterSwitchHolders.searchHolder.value)
            assertNotSame(initialFavorites, afterSwitchHolders.favoritesHolder.value)
        } finally {
            appScope.coroutineContext[Job]!!.cancel()
            runBlocking { appScope.coroutineContext[Job]!!.join() }
            application.close()
        }
    }

    private class TestLogStorage : me.paxton.yanamix.platform.api.logging.LogStorage {
        val changesFlow = MutableSharedFlow<Unit>(
            replay = 1,
            onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
        ).apply { tryEmit(Unit) }

        override val changes = changesFlow

        override suspend fun readRecentLogs(
            maxCount: Int,
            minLevel: me.paxton.yanamix.platform.api.logging.LogLevel?,
        ): List<me.paxton.yanamix.platform.api.logging.LogEntry> = emptyList()

        override suspend fun readLogsByTag(
            tag: String,
            maxCount: Int,
            minLevel: me.paxton.yanamix.platform.api.logging.LogLevel?,
        ): List<me.paxton.yanamix.platform.api.logging.LogEntry> = emptyList()

        override suspend fun clearAllLogs() = Unit

        override suspend fun getLogCount(): Long = 0L
    }

    @Test
    fun detachedLogViewerRekeyingAndDisposalCancelsInitializedCollectors() = runDesktopComposeUiTest {
        val appScope = CoroutineScope(SupervisorJob())
        val mpvStoreScope = CoroutineScope(SupervisorJob())
        val firstStorage = TestLogStorage()
        val secondStorage = TestLogStorage()
        val logStorageState = mutableStateOf<me.paxton.yanamix.platform.api.logging.LogStorage?>(firstStorage)
        val mpvLogStoreState = mutableStateOf<me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore?>(
            me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore(mpvStoreScope),
        )
        val rendererState = mutableStateOf<DetachedWindowRenderer?>({})
        var capturedState: AppDetachedLogViewerState? = null
        try {
            setContent {
                val state = rememberAppDetachedLogViewerState(
                    appScope = appScope,
                    logStorage = logStorageState.value,
                    mpvLogStore = mpvLogStoreState.value,
                    detachedWindowRenderer = rendererState.value,
                    onFailure = { _, failure -> throw failure },
                )
                SideEffect { capturedState = state }
            }
            waitForIdle()
            val initialState = assertNotNull(capturedState)
            val firstHolder = assertNotNull(initialState.holder)
            assertFalse(firstHolder.isInitialized(), "Detached log viewer holder must remain lazy until opened")
            assertEquals(0, firstStorage.changesFlow.subscriptionCount.value)

            runOnUiThread { initialState.detachedState.value = true }
            waitForIdle()
            waitUntil { firstStorage.changesFlow.subscriptionCount.value == 1 }
            assertTrue(firstHolder.isInitialized())
            assertNotNull(firstHolder.value.mpv)

            // Re-keying logStorage must cancel the previous generation's collector and start a fresh one.
            runOnUiThread { logStorageState.value = secondStorage }
            waitForIdle()
            waitUntil {
                firstStorage.changesFlow.subscriptionCount.value == 0 &&
                    secondStorage.changesFlow.subscriptionCount.value == 1
            }
            val secondHolder = assertNotNull(capturedState.holder)
            assertNotSame(firstHolder, secondHolder)
            assertTrue(appScope.coroutineContext[Job]!!.isActive)

            // Clearing detachedWindowRenderer must cancel the active generation and return a null holder.
            runOnUiThread { rendererState.value = null }
            waitForIdle()
            waitUntil { secondStorage.changesFlow.subscriptionCount.value == 0 }
            assertNull(capturedState.holder)

            // Restoring detachedWindowRenderer recreates the holder generation.
            runOnUiThread { rendererState.value = {} }
            waitForIdle()
            waitUntil { secondStorage.changesFlow.subscriptionCount.value == 1 }

            // Disposing the composition must cancel the current generation without cancelling appScope.
            runOnUiThread { scene.setContent {} }
            waitForIdle()
            waitUntil { secondStorage.changesFlow.subscriptionCount.value == 0 }
            assertTrue(appScope.coroutineContext[Job]!!.isActive)
            assertTrue(appScope.coroutineContext[Job]!!.children.none { it.isActive })
        } finally {
            appScope.coroutineContext[Job]!!.cancel()
            mpvStoreScope.coroutineContext[Job]!!.cancel()
            runBlocking {
                appScope.coroutineContext[Job]!!.join()
                mpvStoreScope.coroutineContext[Job]!!.join()
            }
        }
    }

    @Test
    fun detachedLogViewerReturnsNullHolderWhenLogStorageIsNull() = runDesktopComposeUiTest {
        val appScope = CoroutineScope(SupervisorJob())
        var capturedState: AppDetachedLogViewerState? = null
        try {
            setContent {
                val state = rememberAppDetachedLogViewerState(
                    appScope = appScope,
                    logStorage = null,
                    mpvLogStore = null,
                    detachedWindowRenderer = {},
                    onFailure = { _, failure -> throw failure },
                )
                SideEffect { capturedState = state }
            }
            waitForIdle()
            val state = assertNotNull(capturedState)
            assertNull(state.holder)
            runOnUiThread { state.detachedState.value = true }
            waitForIdle()
            assertNull(capturedState.holder)
            runOnUiThread { scene.setContent {} }
            waitForIdle()
            assertTrue(appScope.coroutineContext[Job]!!.children.none { it.isActive })
        } finally {
            appScope.coroutineContext[Job]!!.cancel()
            runBlocking { appScope.coroutineContext[Job]!!.join() }
        }
    }
}
