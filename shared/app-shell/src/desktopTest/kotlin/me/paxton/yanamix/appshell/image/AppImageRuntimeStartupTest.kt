package me.paxton.yanamix.appshell.image

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import app.cash.sqldelight.db.SqlDriver
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.PlatformContext
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.appshell.YanamixApp
import me.paxton.yanamix.appshell.PlayerBackendDiagnosticsConfig
import me.paxton.yanamix.appshell.PlatformDiagnosticsConfig
import me.paxton.yanamix.appshell.fakePlayerBackendModule
import me.paxton.yanamix.appshell.NavId
import me.paxton.yanamix.appshell.appNavigationItems
import me.paxton.yanamix.appshell.resolveAppShellStrings
import me.paxton.yanamix.appshell.di.*
import me.paxton.yanamix.appshell.diagnostics.LibraryInteractionFixture
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.dataFakeModule
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.createCacheDriver
import me.paxton.yanamix.data.fake.FakeServerRepository
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.domain.image.ImageRequestPolicy
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.repository.*
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.foundation.image.LocalImageLoader
import me.paxton.yanamix.ui.foundation.image.LocalImagePageScope
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class AppImageRuntimeStartupTest {
    @Test
    fun fullAppReadsStartupInputsDuringRuntimeConstructionAndRetainsItsLoaderAcrossRecomposition() = runStartupScenario()

    @Test
    fun ownerReplacementPreservesSettingsSubpageAndActiveServer() = runStartupScenario(replaceAfterNavigation = true)

    @Test
    fun ownerReplacementDuringInitialStartupReusesReadsAndAwaitsNewOwner() = runStartupScenario(replaceBeforeReady = true)

    private fun runStartupScenario(replaceBeforeReady: Boolean = false, replaceAfterNavigation: Boolean = false) = runDesktopComposeUiTest {
        val directory = Files.createTempDirectory("app-runtime-startup-")
        val fixture = LibraryInteractionFixture()
        fixture.releaseInitialData()
        val driver = AtomicReference<SqlDriver>()
        val calls = AtomicInteger()
        val preferenceReads = AtomicInteger()
        val serverReads = AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val replacementEntered = CompletableDeferred<Unit>()
        val replacementRelease = CompletableDeferred<Unit>()
        val closed = AtomicInteger()
        val routeScope = AtomicReference<String>()
        val resolvedServer = AtomicReference<me.paxton.yanamix.domain.id.ServerId>()
        val built = AtomicReference<AppImageRuntime>()
        val consumed = AtomicReference<ImageLoader>()
        val recompose = mutableStateOf(0)
        val backingSettings = FakeSettingsStore()
        val settings = object : SettingsStore by backingSettings {
            override suspend fun readBoolean(key: String): Boolean? {
                if (key == "navigation.sideNavigation.expanded") preferenceReads.incrementAndGet()
                return backingSettings.readBoolean(key)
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
        val servers = object : ServerRepository by FakeServerRepository() {
            override suspend fun activeServer(): DomainResult<me.paxton.yanamix.domain.server.ServerProfile?> {
                serverReads.incrementAndGet()
                return DomainResult.Success(fixture.server)
            }
            override suspend fun servers() = DomainResult.Success(listOf(fixture.server))
            override suspend fun sidebarServers() = DomainResult.Success(emptyList<me.paxton.yanamix.domain.server.ServerProfile>())
            override suspend fun currentUser(serverId: me.paxton.yanamix.domain.id.ServerId): DomainResult<me.paxton.yanamix.domain.server.AuthenticatedUser?> {
                resolvedServer.set(serverId)
                return DomainResult.Success(null)
            }
        }
        val isolated = module {
            single<PlatformServices> { FakePlatformServices(
                tokenStore = FakeTokenStore(), secureStorage = FakeSecureStorage(), settingsStore = settings,
                systemLanguageProvider = FakeSystemLanguageProvider("zh-CN"),
                systemAppearanceProvider = me.paxton.yanamix.platform.api.appearance.FixedSystemAppearanceProvider(),
                networkMonitor = FakeNetworkMonitor(), fileSystem = fileSystem, logger = FakeAppLogger(),
                crashReporter = me.paxton.yanamix.platform.api.logging.NoopCrashReporter,
            ) }
            single<AppFileSystem> { fileSystem }
            single<me.paxton.yanamix.platform.api.system.SystemLanguageProvider> { get<PlatformServices>().systemLanguageProvider }
            single<SettingsStore> { settings }
            single<TokenStore> { get<PlatformServices>().tokenStore }
            single<AppLogger> { get<PlatformServices>().logger }
            single<ServerRepository> { servers }
            single<MediaRepository> { fixture.repository }
            single<LibraryCategoryPreferenceRepository> { fixture.preferences }
            single<DataChangeBus> { fixture.bus }
            single { ServerTokenResolver(get(), get()) }
            single<ImageRequestPolicy> { TestImageRequestPolicy }
            single<SqlDriver> { createCacheDriver(fileSystem.directories.database.value).also(driver::set) }
            single { SqlCacheLifecycle(YanamixCache(get<SqlDriver>())) }
        }
        fun own(runtime: AppImageRuntime) = object : AppImageRuntime by runtime {
            override fun close() { closed.incrementAndGet(); runtime.close() }
        }
        val factory = AppImageRuntimeFactory { input ->
            assertSame(TestImageRequestPolicy, input.requestPolicy)
            calls.incrementAndGet()
            entered.complete(Unit)
            release.await()
            own(createAppImageRuntime(input)).also(built::set)
        }
        val replacement = AppImageRuntimeFactory { input ->
            assertSame(TestImageRequestPolicy, input.requestPolicy)
            calls.incrementAndGet()
            replacementEntered.complete(Unit)
            replacementRelease.await()
            own(createAppImageRuntime(input)).also(built::set)
        }
        val selectedFactory = mutableStateOf(factory)
        try {
            setContent {
                CompositionLocalProvider(LocalAppImageRuntimeFactory provides selectedFactory.value) {
                    YanamixApp(
                        platformModule = isolated,
                        dataModule = dataFakeModule,
                        datasourceModule = null,
                        playerBackendModule = fakePlayerBackendModule,
                        playerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
                        platformDiagnosticsConfig = PlatformDiagnosticsConfig.fake(),
                        uiFormFactor = UiFormFactor.Desktop,
                        windowOverlay = {
                            val loader = LocalImageLoader.current
                            val pageScope = LocalImagePageScope.current
                            assertSame(loader, SingletonImageLoader.get(PlatformContext.INSTANCE))
                            val revision = recompose.value
                            SideEffect { check(revision >= 0); consumed.set(loader); routeScope.set(pageScope) }
                        },
                    )
                }
            }
            runBlocking { entered.await() }
            waitForIdle()
            assertEquals(1, calls.get())
            assertEquals(1, preferenceReads.get(), "Preferences must run before runtime is ready")
            assertEquals(1, serverReads.get(), "Server selection must run before runtime is ready")
            assertTrue(fixture.repository.queries.isEmpty(), "Library must not initialize during the image gate")
            assertEquals(null, consumed.get(), "No image consumer may observe a fallback loader")
            if (replaceBeforeReady) {
                runOnUiThread { selectedFactory.value = replacement }
                waitForIdle()
                runBlocking { replacementEntered.await() }
                waitForIdle()
                assertEquals(1, preferenceReads.get(), "Pending startup must reuse its preference result")
                assertEquals(1, serverReads.get(), "Pending startup must reuse its selected server")
                assertEquals(null, consumed.get())
                replacementRelease.complete(Unit)
            }
            // Exhaust the existing minimum while construction is still held. Runtime readiness
            // must not restart that one-second product delay or recreate the navigation state.
            mainClock.advanceTimeBy(1_100)
            release.complete(Unit)
            while (onAllNodes(hasText(fixture.libraries[0].name)).fetchSemanticsNodes().isEmpty()) {
                mainClock.advanceTimeByFrame()
                Thread.yield()
            }
            assertSame(built.get().imageLoader, consumed.get())
            assertEquals(fixture.serverId, resolvedServer.get())
            if (replaceAfterNavigation) {
                val settingsLabel = appNavigationItems(null, false, null, runBlocking { resolveAppShellStrings() }).first { it.id == NavId.Settings }.label
                onNode(hasContentDescription(settingsLabel) and hasClickAction()).performClick()
                onNode(hasText("关于")).performScrollTo().performClick()
                waitUntil { routeScope.get() == "About" }
                val oldRuntime = built.get()
                runOnUiThread { selectedFactory.value = replacement }
                waitForIdle()
                runBlocking { replacementEntered.await() }
                waitForIdle()
                assertEquals(1, closed.get(), "Replaced runtime must close")
                replacementRelease.complete(Unit)
                waitUntil { consumed.get() !== oldRuntime.imageLoader }
                waitForIdle()
                assertEquals("About", routeScope.get(), "Runtime replacement must preserve the subpage route")
                assertEquals(1, preferenceReads.get(), "Runtime replacement must not repeat startup reads")
                assertEquals(1, serverReads.get(), "Runtime replacement must preserve the active server")
                assertEquals(fixture.serverId, resolvedServer.get())
                assertSame(built.get().imageLoader, SingletonImageLoader.get(PlatformContext.INSTANCE))
            }
            runOnUiThread { recompose.value++ }
            waitForIdle()
            assertEquals(if (replaceBeforeReady || replaceAfterNavigation) 2 else 1, calls.get())
            assertEquals(1, preferenceReads.get(), "Startup navigation must not rerun after readiness")
            assertEquals(1, serverReads.get())
            assertSame(built.get().imageLoader, consumed.get())
        } finally {
            release.complete(Unit)
            replacementRelease.complete(Unit)
            runOnUiThread { scene.setContent {} }
            driver.get()?.close()
            fixture.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach {
                check(it.toAbsolutePath().startsWith(directory.toAbsolutePath()))
                Files.delete(it)
            } }
        }
    }
}
