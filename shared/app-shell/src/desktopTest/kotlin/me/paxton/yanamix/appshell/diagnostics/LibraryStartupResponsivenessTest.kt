package me.paxton.yanamix.appshell.diagnostics

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.intercept.Interceptor
import coil3.request.SuccessResult
import java.awt.EventQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import java.lang.management.ManagementFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.theme.ThemeMode
import me.paxton.yanamix.ui.foundation.theme.resolveColorScheme
import me.paxton.yanamix.ui.foundation.theme.animateColorSchemeAsState
import androidx.compose.ui.graphics.Color
import me.paxton.yanamix.feature.library.LibraryRoute
import me.paxton.yanamix.feature.library.LibraryStateHolder
import me.paxton.yanamix.feature.library.LibraryUiState
import me.paxton.yanamix.feature.library.LibraryWorkloadDiagnostics
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalInputMode
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationItem
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationScaffold
import me.paxton.yanamix.ui.foundation.image.FailedImageRegistry
import me.paxton.yanamix.ui.foundation.image.ImageSourceIdentity
import me.paxton.yanamix.ui.foundation.image.ImageSourceIdentityResolver
import me.paxton.yanamix.ui.foundation.image.ImageSourceResolution
import me.paxton.yanamix.ui.foundation.image.LocalFailedImageRegistry
import me.paxton.yanamix.ui.foundation.image.LocalImageLoader
import me.paxton.yanamix.ui.foundation.image.LocalImageSourceIdentityResolver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.minutes

/** Agent-run production UI replay. Test scene is not a native app window or GPU-present measurement. */
@OptIn(ExperimentalTestApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class LibraryStartupResponsivenessTest {
    // Compose 1.12 v2 wraps the entire replay in a second runTest with a one-minute
    // default, independent of the inner testTimeout. The hosted replay reached its
    // final interaction and cleanup at 64–73 s. Keep the existing five-minute
    // controlled-graphics budget for this replay only, with the same v2 dispatcher.
    private fun runFullReplay(block: suspend DesktopComposeUiTest.() -> Unit) =
        kotlinx.coroutines.test.runTest(timeout = 5.minutes) {
            val ui = DesktopComposeUiTest(width = 1100, height = 760, useStandardTestDispatcherForComposition = true)
            ui.runTest { ui.block() }
        }

    @Test
    fun productionHolderPageReceivesPointerReplayAndRestoresAfterReentry() = runFullReplay {
        withReplay { fixture, holder, trace, imageResults ->
            trace.record("first-pass", "begin")
            assertTrue(holder.state.value is LibraryUiState.Loading)
            runOnUiThread { fixture.releaseInitialData() }
            waitUntil { holder.state.value is LibraryUiState.Content }
            waitForIdle()
            val initial = holder.state.value as LibraryUiState.Content
            assertEquals(3, initial.sections.size)
            assertTrue(initial.watchHistoryItems.any { it.type == MediaType.Episode })
            fixture.repository.queries.forEach { query ->
                assertEquals(
                    if (query.libraryId == null) setOf(MediaType.Movie, MediaType.Episode) else setOf(MediaType.Movie, MediaType.Series),
                    query.mediaTypes,
                )
            }
            waitUntil { imageResults.get() > 0 }
            val writesBefore = fixture.preferences.writes.get()
            val startsBefore = fixture.repository.collectionStarts.get()
            val firstTitle = initial.latestItems[0].title
            val secondTitle = initial.latestItems[1].title

            val firstHero = onNode(hero(firstTitle)).fetchSemanticsNode().boundsInRoot.center
            runWithoutImplicitWait { trace.enqueue(scene, "hover-first-hero", firstHero, moveOnly = true) }.join()
            waitForIdle()
            trace.assertReceived("hover-first-hero", PointerEventType.Enter)
            // Real hover-revealed next/previous controls, not a direct pager-state mutation.
            replayClick(trace, "first-next", hasContentDescription("下一页") and hasClickAction())
            waitUntil { onAllNodes(hasContentDescription(secondTitle)).fetchSemanticsNodes().isNotEmpty() }
            onNode(hero(secondTitle)).assertExists()
            trace.record("first-next", "state-verified")
            replayClick(trace, "first-previous", hasContentDescription("上一页") and hasClickAction())
            onNode(hero(firstTitle)).assertExists()
            replayClick(trace, "first-media-click", hero(firstTitle))
            assertTrue(trace.events.any { it.action == "first-media-click" && it.point == "media-clicked" && it.onEdt })

            val list = onNode(verticalScroll()).fetchSemanticsNode()
            val scrollAxis = requireNotNull(list.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange))
            val beforeScroll = scrollAxis.value()
            replayScroll(trace, "first-scroll-down", list.boundsInRoot.center, 480f)
            waitUntil { scrollAxis.value() > beforeScroll }
            trace.record("first-scroll-down", "state-observed")
            replayScroll(trace, "first-scroll-up", list.boundsInRoot.center, -480f)
            waitUntil { scrollAxis.value() <= beforeScroll }
            trace.record("first-scroll-up", "state-observed")

            replayClick(trace, "open-categories", hasText("媒体库") and hasClickAction())
            onNodeWithText("媒体库管理").assertExists()
            // Dialog has a separate Compose root; main-root pointer observer is not its receiver.
            replayClick(trace, "close-categories", hasText("关闭") and hasClickAction(), observeInMainRoot = false)
            onNodeWithText("媒体库管理").assertDoesNotExist()
            assertEquals(writesBefore, fixture.preferences.writes.get(), "Unchanged category dialog must not save")

            replayClick(trace, "choose-second-before-leave", clickLabel("跳到第2页"))
            trace.record("first-pass", "end")
            replayClick(trace, "leave-library", hasText("回放设置") and hasClickAction())
            onNodeWithText("隔离设置占位").assertExists()
            replayClick(trace, "reenter-library", hasText("回放媒体库") and hasClickAction())
            onNode(hero(secondTitle)).assertExists()
            assertEquals(startsBefore, fixture.repository.collectionStarts.get(), "Reentry must retain the existing Holder collectors")
            trace.record("reentry-pass", "begin")
            replayClick(trace, "reentry-reset-first", clickLabel("跳到第1页"))
            val reentryHero = onNode(hero(firstTitle)).fetchSemanticsNode().boundsInRoot.center
            runWithoutImplicitWait { trace.enqueue(scene, "hover-reentry-hero", reentryHero, moveOnly = true) }.join()
            waitForIdle()
            replayClick(trace, "reentry-next", hasContentDescription("下一页") and hasClickAction())
            onNode(hero(secondTitle)).assertExists()
            replayClick(trace, "reentry-previous", hasContentDescription("上一页") and hasClickAction())
            onNode(hero(firstTitle)).assertExists()
            replayClick(trace, "reentry-media-click", hero(firstTitle))
            assertTrue(trace.events.any { it.action == "reentry-media-click" && it.point == "media-clicked" && it.onEdt })
            val returnedList = onNode(verticalScroll()).fetchSemanticsNode()
            val returnedAxis = requireNotNull(returnedList.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange))
            val returnedScroll = returnedAxis.value()
            replayScroll(trace, "reentry-scroll-down", returnedList.boundsInRoot.center, 480f)
            waitUntil { returnedAxis.value() > returnedScroll }
            replayScroll(trace, "reentry-scroll-up", returnedList.boundsInRoot.center, -480f)
            waitUntil { returnedAxis.value() <= returnedScroll }
            replayClick(trace, "reentry-open-categories", hasText("媒体库") and hasClickAction())
            onNodeWithText("媒体库管理").assertExists()
            replayClick(trace, "reentry-close-categories", hasText("关闭") and hasClickAction(), observeInMainRoot = false)
            onNodeWithText("媒体库管理").assertDoesNotExist()
            assertEquals(writesBefore, fixture.preferences.writes.get())
            trace.record("reentry-pass", "end")

            val updatedTitle = runOnUiThread { fixture.emitUpdatedSection() }
            waitUntil { (holder.state.value as? LibraryUiState.Content)?.sections?.first()?.items?.first()?.title == updatedTitle }
            replayClick(trace, "click-after-resource-update", clickLabel("跳到第1页"))
            runOnUiThread { fixture.emitMetadataFailure() }
            waitUntil { holder.state.value is LibraryUiState.Partial }
            replayClick(trace, "click-during-partial", clickLabel("跳到第2页"))
            onNode(hero(secondTitle)).assertExists()
            // A new revalidation cycle must be observed before success may clear the retained failure.
            runOnUiThread { fixture.beginMetadataRevalidation() }
            waitForIdle()
            runOnUiThread { fixture.clearMetadataFailure() }
            waitUntil { holder.state.value is LibraryUiState.Content }
            assertTrue(trace.draws.get() > 0)
            assertTrue(trace.spans.any { it.phase == "library.load/content-commit" })
            fixture.repository.queries.forEach { assertEquals(fixture.serverId, it.serverId) }
            trace.report()
        }
    }

    @Test
    fun queuedPointerDoesNotBypassBlockedUiAndIsReceivedAfterRelease() = runDesktopComposeUiTest(width = 1100, height = 760) {
        withReplay { fixture, holder, trace, _ ->
            runOnUiThread { fixture.releaseInitialData() }
            waitUntil { holder.state.value is LibraryUiState.Content }
            waitForIdle()
            val target = onNode(clickLabel("跳到第2页")).fetchSemanticsNode().boundsInRoot.center
            val secondTitle = (holder.state.value as LibraryUiState.Content).latestItems[1].title
            val gate = LibraryInputTrace.UiGate()
            trace.recommendationGate.set(gate)
            val drained = CompletableFuture<Unit>()
            // Trigger the real section collector and recommendation path before queueing input.
            EventQueue.invokeLater { fixture.emitUpdatedSection() }
            gate.entered.await()
            try {
                val pending = runWithoutImplicitWait { trace.enqueue(scene, "blocked-next", target) }
                assertFalse(pending.isDone)
                assertFalse(trace.events.any { it.action == "blocked-next" && it.point == "dispatch-started" })
                assertFalse(trace.events.any { it.action == "blocked-next" && it.point.startsWith("pointer-received/") })
                gate.release.countDown()
                pending.join()
                waitForIdle()
                onNode(hero(secondTitle)).assertExists()
                trace.assertReceived("blocked-next")
            trace.record("blocked-next", "state-observed")
                val releasedAt = trace.events.single { it.action == "negative-control" && it.point == "recommendation-boundary-released" }.nanos
                val dispatchedAt = trace.events.single { it.action == "blocked-next" && it.point == "dispatch-started" }.nanos
                assertTrue(dispatchedAt >= releasedAt, "Actual pointer delivery must occur after the Holder UI gate releases")
            } finally {
                gate.release.countDown()
                EventQueue.invokeLater { drained.complete(Unit) }
                drained.join()
            }
            trace.report()
        }
    }

    @Test
    fun navigationInputCanBeQueuedWhileInitialContentArrives() = runDesktopComposeUiTest(width = 1100, height = 760) {
        withReplay { fixture, holder, trace, _ ->
            assertTrue(holder.state.value is LibraryUiState.Loading)
            val target = onNode(hasText("回放设置") and hasClickAction()).fetchSemanticsNode().boundsInRoot.center
            trace.record("initial-load-navigation", "release-data")
            EventQueue.invokeLater { fixture.releaseInitialData() }
            // No waitForIdle between first data emission and input queueing.
            runWithoutImplicitWait { trace.enqueue(scene, "initial-load-navigation", target) }.join()
            waitForIdle()
            onNodeWithText("隔离设置占位").assertExists()
            trace.assertReceived("initial-load-navigation")
            waitUntil { holder.state.value is LibraryUiState.Content }
            replayClick(trace, "return-after-initial-load", hasText("回放媒体库") and hasClickAction())
            assertTrue(trace.spans.any { it.phase == "library.load/content-commit" })
            trace.record("initial-load-navigation", "state-verified")
            trace.report()
        }
    }

    private suspend fun DesktopComposeUiTest.withReplay(
        block: suspend DesktopComposeUiTest.(LibraryInteractionFixture, LibraryStateHolder, LibraryInputTrace, AtomicInteger) -> Unit,
    ) {
        val fixture = LibraryInteractionFixture()
        val owner = SupervisorJob()
        val scope = CoroutineScope(owner + EdtDispatcher)
        val trace = LibraryInputTrace()
        val gcBefore = ManagementFactory.getGarbageCollectorMXBeans().sumOf { it.collectionTime.coerceAtLeast(0) }
        val imageResults = AtomicInteger()
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE)
            .components {
                add(Interceptor { chain ->
                    val result = chain.proceed()
                    if (result is SuccessResult) {
                        imageResults.incrementAndGet()
                        check(result.image.width == 960 && result.image.height == 540)
                    }
                    result
                })
            }.build()
        val holder = runOnUiThread {
            LibraryStateHolder(
                mediaRepo = fixture.repository, categoryPreferenceRepo = fixture.preferences,
                serverId = fixture.serverId, scope = scope, dataChangeBus = fixture.bus,
                diagnostics = LibraryWorkloadDiagnostics(System::nanoTime, trace::span),
            )
        }
        try {
            setContent {
                val stateHolder = rememberSaveableStateHolder()
                var libraryVisible by remember { mutableStateOf(true) }
                var backdrop by remember { mutableStateOf<String?>(null) }
                var seed by remember { mutableStateOf<Color?>(null) }
                CompositionLocalProvider(
                    LocalInputMode provides InputMode.Pointer,
                    LocalImageLoader provides loader,
                    LocalFailedImageRegistry provides remember { FailedImageRegistry() },
                    LocalImageSourceIdentityResolver provides ImageSourceIdentityResolver { url ->
                        check(url == fixture.imageFile.toUri().toString()) { "Unexpected image/network request" }
                        ImageSourceResolution.Ready(ImageSourceIdentity.Public(url, "synthetic-image-v1"))
                    },
                ) {
                    val targetScheme = remember(seed, libraryVisible) {
                        resolveColorScheme(ThemeMode.Light, false, if (libraryVisible) seed else null, false)
                    }
                    MaterialTheme(colorScheme = animateColorSchemeAsState(targetScheme)) {
                        trace.compositions.incrementAndGet()
                        YanamixNavigationScaffold(
                            layout = YanamixNavigationLayout.Side,
                            items = listOf(
                                YanamixNavigationItem("library", "回放媒体库", Icons.Default.Home, libraryVisible),
                                YanamixNavigationItem("settings", "回放设置", Icons.Default.Settings, !libraryVisible),
                            ),
                            compactItems = emptyList(),
                            modifier = Modifier.pointerInput(trace) {
                                awaitPointerEventScope {
                                    while (true) trace.received(awaitPointerEvent(PointerEventPass.Initial))
                                }
                            },
                            onItemSelected = { libraryVisible = it == "library"; if (libraryVisible) holder.onVisible() },
                            frostedBackdropUrl = if (libraryVisible) backdrop else null,
                        ) { padding ->
                            Box(Modifier.fillMaxSize().padding(padding)
                                .layout { measurable, constraints ->
                                    trace.measures.incrementAndGet()
                                    val placeable = measurable.measure(constraints)
                                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                                }
                                .drawWithContent { trace.drawn(); drawContent() }) {
                                if (libraryVisible) stateHolder.SaveableStateProvider("library") {
                                    LibraryRoute(
                                        holder = holder, server = fixture.server,
                                        onMediaClick = { trace.recordCurrent("media-clicked") }, onWatchHistoryClick = { _, _ -> }, onLibraryClick = {},
                                        dynamicThemeEnabled = true, frostedPageBackgroundEnabled = true,
                                        onSceneSeedChange = { if (it != null) seed = it }, onPageBackdropChange = { backdrop = it },
                                    )
                                } else Text("隔离设置占位")
                            }
                        }
                    }
                }
            }
            block(fixture, holder, trace, imageResults)
            println("[library-interaction] gc-wall-ms=${ManagementFactory.getGarbageCollectorMXBeans().sumOf { it.collectionTime.coerceAtLeast(0) } - gcBefore}; image-results=${imageResults.get()}; source=synthetic-PNG-960x540")
        } finally {
            setContent {}
            owner.cancelAndJoin()
            loader.shutdown()
            fixture.close()
            println("[library-interaction] cleanup=owner-cancelled-and-joined,loader-shutdown,fixture-deleted")
        }
    }

    private fun DesktopComposeUiTest.replayClick(trace: LibraryInputTrace, action: String, matcher: SemanticsMatcher, observeInMainRoot: Boolean = true) {
        val target = onNode(matcher).fetchSemanticsNode().boundsInRoot.center
        val pending = runWithoutImplicitWait { trace.enqueue(scene, action, target) }
        pending.join()
        waitForIdle()
        if (observeInMainRoot) trace.assertReceived(action)
        trace.record(action, "observation-barrier")
    }

    private fun DesktopComposeUiTest.replayScroll(trace: LibraryInputTrace, action: String, target: Offset, delta: Float) {
        runWithoutImplicitWait { trace.enqueue(scene, action, target, Offset(0f, delta)) }.join()
        waitForIdle()
        trace.assertReceived(action, PointerEventType.Scroll)
    }

    private fun clickLabel(label: String) = SemanticsMatcher("click label $label") {
        val languageLabel = if (AppLanguageSettings.lockedDisplayLanguage == AppDisplayLanguage.SimplifiedChinese) label
            else when (label) { "跳到第1页" -> "Go to page 1"; "跳到第2页" -> "Go to page 2"; else -> error("Unknown test page label") }
        it.config.getOrNull(SemanticsActions.OnClick)?.label == languageLabel
    }
    private fun verticalScroll() = hasScrollAction() and SemanticsMatcher("vertical scrolling") {
        it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
    }
    private fun hasContentDescription(text: String) = SemanticsMatcher("content $text") {
        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(text) == true
    }
    private fun hero(title: String) = hasContentDescription(title) and hasClickAction()

    /** Test-only UI scope uses the same Swing event thread as runDesktopComposeUiTest. */
    private object EdtDispatcher : CoroutineDispatcher() {
        override fun isDispatchNeeded(context: CoroutineContext) = !EventQueue.isDispatchThread()
        override fun dispatch(context: CoroutineContext, block: Runnable) = EventQueue.invokeLater(block)
    }
}
