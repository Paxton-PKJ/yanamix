package me.paxton.yanamix.appshell.diagnostics

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import app.cash.sqldelight.db.SqlDriver
import coil3.ImageLoader
import java.awt.EventQueue
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.UUID
import jdk.jfr.Recording
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import me.paxton.yanamix.appshell.YanamixApp
import me.paxton.yanamix.appshell.PlayerBackendDiagnosticsConfig
import me.paxton.yanamix.appshell.PlatformDiagnosticsConfig
import me.paxton.yanamix.appshell.fakePlayerBackendModule
import me.paxton.yanamix.appshell.NavId
import me.paxton.yanamix.appshell.appNavigationItems
import me.paxton.yanamix.appshell.resolveAppShellStrings
import me.paxton.yanamix.appshell.di.FakeAppFileSystem
import me.paxton.yanamix.appshell.di.FakeAppLogger
import me.paxton.yanamix.appshell.di.FakeNetworkMonitor
import me.paxton.yanamix.appshell.di.FakePlatformServices
import me.paxton.yanamix.appshell.di.FakeSecureStorage
import me.paxton.yanamix.appshell.di.FakeSettingsStore
import me.paxton.yanamix.appshell.di.FakeSystemLanguageProvider
import me.paxton.yanamix.appshell.di.FakeTokenStore
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.dataFakeModule
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.createCacheDriver
import me.paxton.yanamix.data.fake.FakeServerRepository
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.appearance.FixedSystemAppearanceProvider
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.NoopCrashReporter
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.foundation.image.LocalImageLoader
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertEquals

/** Cold App composition and real EDT delivery; no production profile, HTTP or native-window claim. */
@OptIn(ExperimentalTestApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class LibraryAppColdStartupTest {
    @Test
    fun fullApplicationColdStartupKeepsEdtResponsive() = runApplicationStartup(verifyRootLifecycle = false)

    @Test
    fun unvisitedRootPagesInitializeOnceOnFirstVisit() = runApplicationStartup(verifyRootLifecycle = true)

    internal fun runNavigationStartup(blocked: Boolean) = runApplicationStartup(false, blocked)

    private fun runStartupComposeUiTest(verifyRootLifecycle: Boolean, block: suspend DesktopComposeUiTest.() -> Unit) {
        if (verifyRootLifecycle) {
            runControlledGraphicsReplay(width = 1100, height = 760, block = block)
        } else {
            runDesktopComposeUiTest(width = 1100, height = 760) { block() }
        }
    }

    private fun runApplicationStartup(verifyRootLifecycle: Boolean, navigationScenario: Boolean? = null) = withStartupRecording {
        val maxima = mutableListOf<Double>()
        val visibleMaxima = mutableListOf<Double>()
        val fixtureCase = System.getenv("YANAMIX_STARTUP_FIXTURE_CASE") ?: "full"
        require(fixtureCase in setOf("full", "no-images", "multi-image")) { "Unknown startup fixture case: $fixtureCase" }
        println("[startup-cold-fixture] case=$fixtureCase")
        var exportFailure: Throwable? = null
        try { repeat(if (verifyRootLifecycle || navigationScenario != null) 1 else 2) { pass ->
            runStartupComposeUiTest(verifyRootLifecycle) {
                val fixture = LibraryInteractionFixture(distinctImages = fixtureCase == "multi-image")
                fixture.releaseInitialData()
                val mediaRepository = if (fixtureCase == "no-images") {
                    object : MediaRepository by fixture.repository {
                        override fun observeBrowse(query: MediaQuery) = fixture.repository.observeBrowse(query).map { resource ->
                            resource.copy(value = resource.value?.map { it.copy(images = emptyList()) })
                        }
                        override fun observeWatchHistory(query: MediaQuery) = fixture.repository.observeWatchHistory(query).map { resource ->
                            resource.copy(value = resource.value?.map { it.copy(images = emptyList()) })
                        }
                    }
                } else fixture.repository
                val directory = Files.createTempDirectory("yanamix-app-cold-start-").toAbsolutePath()
                val driver = AtomicReference<SqlDriver>()
                val activeImageLoader = AtomicReference<ImageLoader>()
                // Historical cold measurements stay uninstrumented by default; opt-in must
                // inject an actual sink. The independent navigation fixture always injects one.
                val probeSink = if (navigationScenario != null) resolveDesktopLibraryStartupProbe() ?: DesktopLibraryStartupProbe(
                    directory.resolve("probe"), "true", directory.resolve("probe").toString(),
                ) else resolveDesktopLibraryStartupProbe()
                val drawGate = AtomicReference<LibraryInputTrace.UiGate?>()
                val startupProbe = probeSink?.let { sink ->
                    object : LibraryStartupProbe by sink {
                        override fun recordSpan(phase: String, startNanos: Long, endNanos: Long) {
                            sink.recordSpan(phase, startNanos, endNanos)
                            if (phase == "navigation.shell.draw") drawGate.getAndSet(null)?.let { gate ->
                                check(EventQueue.isDispatchThread())
                                gate.entered.countDown()
                                gate.release.await()
                            }
                        }
                    }
                }
                val redraw = mutableIntStateOf(0)
                val settingsReads = ConcurrentLinkedQueue<String>()
                val backingSettings = FakeSettingsStore()
                if (fixtureCase == "multi-image") runBlocking {
                    // Ten synthetic owners exercise the observed metadata parsing path. All media
                    // remain local PNGs; these reserved hosts are never requested and have no token.
                    backingSettings.writeString("emby.servers", """{"servers":[${(0 until 10).joinToString(",") {
                        """{"id":"synthetic-$it","name":"synthetic-$it","type":"Emby","baseUrl":"https://synthetic-$it.invalid:443","session":{"userId":"synthetic-user-$it","userName":"synthetic-user-$it"}}"""
                    }}]}""")
                }
                val measuredSettings = object : SettingsStore by backingSettings {
                    override suspend fun readString(key: String): String? {
                        settingsReads += key
                        return backingSettings.readString(key)
                    }
                    override suspend fun readBoolean(key: String): Boolean? {
                        settingsReads += key
                        return backingSettings.readBoolean(key)
                    }
                }
                val trace = LibraryInputTrace()
                val sequence = AtomicInteger()
                val pending = ConcurrentLinkedQueue<CompletableFuture<Unit>>()
                val sampler = Executors.newSingleThreadScheduledExecutor { runnable ->
                    Thread(runnable, "startup-input-sampler-$pass").apply { isDaemon = true }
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
                val serverRepository = object : ServerRepository by FakeServerRepository() {
                    override suspend fun activeServer() = DomainResult.Success(fixture.server)
                    override suspend fun servers() = DomainResult.Success(listOf(fixture.server))
                    override suspend fun sidebarServers() = DomainResult.Success(
                        if (navigationScenario == null) emptyList() else listOf(fixture.server),
                    )
                    override suspend fun server(id: ServerId) = DomainResult.Success(fixture.server)
                    override suspend fun currentUser(serverId: ServerId) = DomainResult.Success(null)
                }
                val isolatedModule = module {
                    single<PlatformServices> {
                        FakePlatformServices(
                            tokenStore = FakeTokenStore(), secureStorage = FakeSecureStorage(),
                            settingsStore = measuredSettings,
                            systemLanguageProvider = FakeSystemLanguageProvider("zh-CN"),
                            systemAppearanceProvider = FixedSystemAppearanceProvider(),
                            networkMonitor = FakeNetworkMonitor(), fileSystem = fileSystem,
                            logger = FakeAppLogger(), crashReporter = NoopCrashReporter,
                        )
                    }
                    single<AppFileSystem> { fileSystem }
                    single<SystemLanguageProvider> { get<PlatformServices>().systemLanguageProvider }
                    single<SettingsStore> { get<PlatformServices>().settingsStore }
                    single<TokenStore> { get<PlatformServices>().tokenStore }
                    single<AppLogger> { get<PlatformServices>().logger }
                    single<ServerRepository> { serverRepository }
                    single<MediaRepository> { mediaRepository }
                    single<LibraryCategoryPreferenceRepository> { fixture.preferences }
                    single<DataChangeBus> { fixture.bus }
                    // The fake data module has no image-auth or SQL binding. Supply the same
                    // public production factories, with only in-memory settings and temp paths.
                    single { ServerTokenResolver(get(), get()) }
                    single<me.paxton.yanamix.domain.image.ImageRequestPolicy> {
                        me.paxton.yanamix.appshell.image.TestImageRequestPolicy
                    }
                    single<SqlDriver> {
                        createCacheDriver(fileSystem.directories.database.value).also(driver::set)
                    }
                    single { SqlCacheLifecycle(YanamixCache(get<SqlDriver>())) }
                }
                try {
                    // The opt-in probe intentionally requests frames forever. Auto-idle cannot
                    // drain it; explicitly advance frames to semantic readiness instead.
                    if (startupProbe != null) mainClock.autoAdvance = false
                    setContent {
                        if (navigationScenario != true) remember {
                            // 16ms is an explicit input sampling cadence, matching the Compose
                            // test clock tick. It is not a timeout or a product response budget.
                            sampler.scheduleAtFixedRate({
                                pending += trace.enqueue(
                                    scene, "cold-$pass-${sequence.incrementAndGet()}",
                                    Offset(2f, 2f), moveOnly = true,
                                )
                            }, 0, 16, TimeUnit.MILLISECONDS)
                        }
                        Box(Modifier.fillMaxSize().drawWithContent { redraw.intValue; trace.drawn(); drawContent() }.pointerInput(trace) {
                            awaitPointerEventScope {
                                while (true) trace.received(awaitPointerEvent(PointerEventPass.Initial))
                            }
                        }) {
                            YanamixApp(
                                platformModule = isolatedModule,
                                dataModule = dataFakeModule,
                                datasourceModule = null,
                                playerBackendModule = fakePlayerBackendModule,
                                playerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
                                platformDiagnosticsConfig = PlatformDiagnosticsConfig.fake(),
                                inputMode = InputMode.Pointer,
                                uiFormFactor = UiFormFactor.Desktop,
                                startupProbe = startupProbe,
                                windowOverlay = {
                                    val imageLoader = LocalImageLoader.current
                                    SideEffect { activeImageLoader.set(imageLoader) }
                                },
                            )
                        }
                    }
                    // App's existing Splash minimum is itself 1000ms, the test API's default
                    // waitUntil cutoff. Wait for actual library content without that cutoff;
                    // the recorded input queue delays, not readiness time, determine the verdict.
                    println("[startup-cold-ready] pass=$pass virtual-ms=${mainClock.currentTime} queries=${fixture.repository.queries.size}")
                    println(onRoot().printToString())
                    while (onAllNodes(hasText(fixture.libraries[0].name)).fetchSemanticsNodes().isEmpty()) {
                        // Match the declared test input cadence; no readiness deadline. The
                        // test API multiplies timeoutMillis by 1e6, so Long.MAX_VALUE overflows.
                        mainClock.advanceTimeByFrame()
                        if (navigationScenario == null) Thread.sleep(16)
                    }
                    println("[startup-cold-ready] pass=$pass content-visible virtual-ms=${mainClock.currentTime}")
                    val contentVisibleNanos = System.nanoTime()
                    trace.record("startup-$pass", "library-content-visible")
                    assertTrue(driver.get() != null, "The full app must actually initialize its temporary SQL driver")
                    assertTrue(fixture.repository.queries.isNotEmpty(), "Production Library Holder must load the synthetic repository")
                    if (navigationScenario != null) {
                        waitForIdle() // Install real pointer effects before the controlled, post-ready draw gate.
                        val contentBounds = onNode(hasText(fixture.libraries[0].name)).fetchSemanticsNode().boundsInRoot
                        val sidebarBounds = onAllNodes(hasContentDescription(fixture.server.name, substring = true) and hasClickAction())
                            .fetchSemanticsNodes().map { it.boundsInRoot }.first { it.left < contentBounds.left }
                        assertTrue(sidebarBounds.width > 0 && sidebarBounds.height > 0)
                        assertTrue(contentBounds.width > 0 && contentBounds.height > 0)
                        println("[navigation-bounds] sidebar=$sidebarBounds library-content=$contentBounds")
                        val labels = appNavigationItems(null, false, null, runBlocking { resolveAppShellStrings() }).associate { it.id to it.label }
                        val settingsTarget = onNode(hasContentDescription(labels.getValue(NavId.Settings)) and hasClickAction())
                            .fetchSemanticsNode().boundsInRoot.center
                        val gate = LibraryInputTrace.UiGate()
                        val held = CompletableFuture<Unit>()
                        val delivery = CompletableFuture<Unit>()
                        val controller = Executors.newSingleThreadExecutor()
                        val action = if (navigationScenario) "navigation-controlled-click" else "navigation-click"
                        val controllerTask = controller.submit {
                            try {
                                if (navigationScenario) gate.entered.await()
                                val input = trace.enqueue(scene, action, settingsTarget)
                                if (navigationScenario) {
                                    assertTrue(trace.events.none { it.action == action && it.point == "dispatch-started" })
                                    assertTrue(trace.events.none { it.action == action && it.point.startsWith("pointer-received/") })
                                    assertTrue(!input.isDone)
                                    trace.record(action, "held-before-release")
                                    held.complete(Unit)
                                }
                                gate.release.countDown()
                                input.join()
                                delivery.complete(Unit)
                            } catch (error: Throwable) {
                                held.completeExceptionally(error)
                                delivery.completeExceptionally(error)
                            } finally {
                                gate.release.countDown()
                            }
                        }
                        try {
                            if (navigationScenario) {
                                drawGate.set(gate)
                                runOnUiThread { redraw.intValue++ }
                            }
                            waitForIdle()
                            if (navigationScenario) held.join()
                            delivery.join()
                            waitForIdle()
                            trace.assertReceived(action)
                            while (settingsReads.none { it == "playback.preferredAudioLanguage" } ||
                                onAllNodes(hasText(fixture.libraries[0].name)).fetchSemanticsNodes().isNotEmpty()) {
                                mainClock.advanceTimeByFrame()
                                waitForIdle()
                            }
                            assertTrue(settingsReads.any { it == "playback.preferredAudioLanguage" }, "Real Settings route must initialize after the pointer click")
                            trace.record(action, "settings-route-observed")
                            val libraryTarget = onNode(hasContentDescription(labels.getValue(NavId.Library)) and hasClickAction())
                                .fetchSemanticsNode().boundsInRoot.center
                            trace.enqueue(scene, "navigation-return-library", libraryTarget).join()
                            waitForIdle()
                            trace.assertReceived("navigation-return-library")
                            while (onAllNodes(hasText(fixture.libraries[0].name)).fetchSemanticsNodes().isEmpty()) {
                                mainClock.advanceTimeByFrame()
                                waitForIdle()
                            }
                            assertTrue(onAllNodes(hasText(fixture.libraries[0].name)).fetchSemanticsNodes().isNotEmpty())
                            trace.record("navigation-return-library", "library-content-observed")
                        } finally {
                            drawGate.set(null)
                            gate.release.countDown()
                            controllerTask.cancel(true)
                            controller.shutdownNow()
                            controller.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)
                        }
                        val spans = requireNotNull(probeSink).snapshot().spans()
                        for (stage in listOf("navigation.shell", "navigation.entry", "navigation.sidebar")) {
                            for (operation in listOf("composition", "measure", "place", "draw", "positioned")) {
                                val measured = spans.filter { it.phase == "$stage.$operation" }
                                assertTrue(measured.isNotEmpty(), "Missing $stage.$operation")
                                assertTrue(measured.all { it.endNanos >= it.startNanos })
                                if (operation == "positioned") assertTrue(measured.all { it.endNanos == it.startNanos })
                                println("[navigation-stage] controlled=$navigationScenario phase=$stage.$operation count=${measured.size} first-start=${measured.first().startNanos} first-ns=${measured.first().endNanos-measured.first().startNanos} total-ns=${measured.sumOf { it.endNanos-it.startNanos }}")
                            }
                            val composition = spans.first { it.phase == "$stage.composition" }
                            assertTrue(composition.endNanos <= spans.first { it.phase == "$stage.measure" }.startNanos)
                        }
                        assertTrue(spans.any { it.phase.startsWith("library.") }, "Production Library diagnostics must share the probe")
                        for (phase in listOf(
                            "navigation.sidebar.compose-call", "navigation.sidebar.list-state.setup",
                            "navigation.sidebar.reorder-item.compose-call", "navigation.sidebar.accessibility-actions.build",
                            "navigation.sidebar.server-content.compose-call",
                        )) {
                            val measured = spans.filter { it.phase == phase }
                            assertTrue(measured.isNotEmpty(), "Missing synchronous $phase")
                            assertTrue(measured.all { it.endNanos >= it.startNanos })
                        }
                    }
                    if (!verifyRootLifecycle && fixtureCase == "multi-image") {
                        assertEquals(47, (fixture.sections.flatten() + fixture.continuing)
                            .flatMap { it.images }.map { it.url }.toSet().size)
                        // Thirty seconds is the user's reported stabilization window, used only as
                        // an observation duration. It does not bound readiness or production work.
                        val observationNanos = TimeUnit.SECONDS.toNanos(30)
                        val down = "startup-scroll-down-$pass"
                        val up = "startup-scroll-up-$pass"
                        pending += trace.enqueue(scene, down, Offset(800f, 600f), scroll = Offset(0f, 4f))
                        var scrolledUp = false
                        while (System.nanoTime() - contentVisibleNanos < observationNanos) {
                            if (!scrolledUp && System.nanoTime() - contentVisibleNanos >= observationNanos / 2) {
                                pending += trace.enqueue(scene, up, Offset(800f, 600f), scroll = Offset(0f, -4f))
                                scrolledUp = true
                            }
                            mainClock.advanceTimeByFrame()
                            Thread.sleep(16)
                        }
                        pending.forEach { it.join() }
                        trace.assertReceived(down, PointerEventType.Scroll)
                        trace.assertReceived(up, PointerEventType.Scroll)
                        // Use one event snapshot while the input sampler is still active; otherwise
                        // a newly dispatched action could be absent from an earlier starts snapshot.
                        val contentEvents = trace.events.toList()
                        val starts = contentEvents.filter { it.point == "submitted" }.associateBy { it.action }
                        val afterContent = contentEvents.filter { it.point == "dispatch-started" }
                            .filter { starts.getValue(it.action).nanos >= contentVisibleNanos }
                            .maxOf { (it.nanos - starts.getValue(it.action).nanos) / 1_000_000.0 }
                        val metadataReads = settingsReads.count { it == "emby.servers" }
                        assertTrue(metadataReads > 0, "The full App must execute the production image resolver")
                        println("[startup-content-window] pass=$pass duration-seconds=30 images=47 owners=10 metadata-reads=$metadataReads max-queue-ms=$afterContent")
                    }
                    if (verifyRootLifecycle) {
                        // Finish timing the startup window before testing first visits to other pages.
                        sampler.shutdown()
                        sampler.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)
                        pending.forEach { it.join() }
                        fun pageReads() = settingsReads.filter {
                            it == "search.results.displayStyle" || it.startsWith("favorites.") ||
                                it == "playback.preferredAudioLanguage" || it == "playback.preferredSubtitleLanguage"
                        }
                        println("[startup-root-init] before-visits=${pageReads()}")
                        assertTrue(pageReads().isEmpty(), "Unvisited root pages initialized during Library startup: ${pageReads()}")
                        val labels = appNavigationItems(null, false, null, runBlocking { resolveAppShellStrings() }).associate { it.id to it.label }
                        val libraryLabel = labels.getValue(NavId.Library)
                        val pages = listOf(
                            labels.getValue(NavId.Search) to "search.results.displayStyle",
                            labels.getValue(NavId.Favorites) to "favorites.",
                            labels.getValue(NavId.Settings) to "playback.preferredAudioLanguage",
                        )
                        pages.forEach { (label, key) ->
                            fun readCount() = settingsReads.count { it.startsWith(key) }
                            val target = hasContentDescription(label) and hasClickAction()
                            onNode(target).performClick()
                            waitForIdle()
                            val first = readCount()
                            assertTrue(first > 0, "First $label visit must actually initialize its Holder")
                            onNode(hasContentDescription(libraryLabel) and hasClickAction()).performClick()
                            waitForIdle()
                            onNode(target).performClick()
                            waitForIdle()
                            assertEquals(first, readCount(), "$label reentry must retain the existing Holder")
                            onNode(hasContentDescription(libraryLabel) and hasClickAction()).performClick()
                            waitForIdle()
                            println("[startup-root-init] page=$label initial-reads=$first reentry-reads=${readCount()}")
                        }
                    }
                } finally {
                    try {
                        sampler.shutdown()
                        // Join every submitted input before disposing the scene. No wall-clock cutoff.
                        sampler.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)
                        pending.forEach { it.join() }
                        val drained = CompletableFuture<Unit>()
                        EventQueue.invokeLater { drained.complete(Unit) }
                        drained.join()
                        val starts = trace.events.filter { it.point == "submitted" }.associateBy { it.action }
                        val queues = trace.events.filter { it.point == "dispatch-started" }.map { event ->
                            (event.nanos - starts.getValue(event.action).nanos) / 1_000_000.0
                        }
                        if (navigationScenario == null || queues.isNotEmpty()) {
                            maxima += queues.maxOrNull() ?: error("No startup inputs were measured")
                            val firstDraw = trace.events.first { it.point == "draw" }.nanos
                            visibleMaxima += trace.events.filter { it.point == "dispatch-started" }
                                .filter { starts.getValue(it.action).nanos >= firstDraw }
                                .maxOf { (it.nanos - starts.getValue(it.action).nanos) / 1_000_000.0 }
                            println("[startup-cold] pass=$pass actions=${queues.size} max-queue-ms=${maxima.last()}")
                            println("[startup-cold-visible] pass=$pass first-draw=$firstDraw max-queue-ms=${visibleMaxima.last()}")
                        }
                        trace.report()
                        probeSink?.let { sink ->
                            println("[startup-probe-sink] spans=${sink.snapshot().spanCount} frames=${sink.snapshot().frameCount}")
                        }
                    } finally {
                        try {
                            // Dispose synchronously without waiting for a failed composition to become idle.
                            runOnUiThread { scene.setContent {} }
                            activeImageLoader.get()?.let { loader ->
                                loader.shutdown()
                                loader.diskCache?.shutdown()
                            }
                            driver.get()?.close()
                            fixture.close()
                        } finally {
                            try {
                                // Each pass owns its sink. Export after measurement and owner cleanup,
                                // including assertion failures, before deleting fixture-local output.
                                probeSink?.let { sink ->
                                    try {
                                        println("[startup-probe-export] pass=$pass path=${sink.exportOnce()}")
                                    } catch (error: Throwable) {
                                        // Defer export errors until the original assertions finish.
                                        // A business/measurement failure stays primary, with IO suppressed.
                                        val previous = exportFailure
                                        if (previous == null) exportFailure = error else previous.addSuppressed(error)
                                        println("[startup-probe-export-failed] pass=$pass type=${error::class.simpleName}")
                                    }
                                }
                            } finally {
                                Files.walk(directory).use { paths ->
                                    paths.sorted(Comparator.reverseOrder()).forEach { path ->
                                        check(path.toAbsolutePath().startsWith(directory))
                                        Files.delete(path)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        // The captured first interactive window had a maximum gap of 193.266ms.
        // Use that observed jank scale only as this experiment's detector, after first draw;
        // the earlier 850.780ms cutoff missed a measured 728ms input stall. No product SLO.
        if (!verifyRootLifecycle && navigationScenario == null) {
            assertTrue(visibleMaxima.all { it < 193.266 }, "Observed post-draw startup-scale EDT stall: cold/warm queue maxima=$visibleMaxima ms; including pre-draw=$maxima ms")
        }
        } catch (error: Throwable) {
            exportFailure?.let(error::addSuppressed)
            throw error
        }
        exportFailure?.let { throw it }
    }

    private fun withStartupRecording(block: () -> Unit) {
        println("[startup-cold-runtime] vendor=${System.getProperty("java.vendor")} version=${System.getProperty("java.runtime.version")} heap-max-bytes=${Runtime.getRuntime().maxMemory()}")
        val vm = java.lang.management.ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean::class.java)
        println("[startup-cold-tier] enabled=${vm.getVMOption("TieredCompilation").value} stop-level=${vm.getVMOption("TieredStopAtLevel").value}")
        val recordingEnabled = System.getenv("YANAMIX_STARTUP_JFR")?.toBooleanStrict() ?: false
        println("[startup-cold-jfr] enabled=$recordingEnabled")
        if (!recordingEnabled) {
            println("[startup-cold-clock] epoch-ms=${System.currentTimeMillis()} nanos=${System.nanoTime()}")
            block()
            return
        }
        Recording().use { recording ->
            // Explicit event allowlist: no environment variables, arguments, HTTP or user data.
            recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(10))
            recording.enable("jdk.NativeMethodSample").withPeriod(Duration.ofMillis(20))
            recording.enable("jdk.ClassLoad").withStackTrace()
            recording.enable("jdk.GCPhasePause")
            recording.enable("jdk.ObjectAllocationSample")
            recording.start()
            println("[startup-cold-clock] epoch-ms=${System.currentTimeMillis()} nanos=${System.nanoTime()}")
            try {
                block()
            } finally {
                recording.stop()
                val output = Path.of("build", "startup-cold", "${UUID.randomUUID()}.jfr").toAbsolutePath()
                Files.createDirectories(output.parent)
                recording.dump(output)
                println("[startup-cold-jfr] path=$output")
            }
        }
    }
}
