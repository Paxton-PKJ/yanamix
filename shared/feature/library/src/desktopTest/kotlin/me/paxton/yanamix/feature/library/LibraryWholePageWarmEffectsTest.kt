package me.paxton.yanamix.feature.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import coil3.decode.DataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import androidx.compose.runtime.MutableState
import me.paxton.yanamix.ui.foundation.image.ImageDecodeClass
import me.paxton.yanamix.ui.foundation.image.ImagePreloadExecutor
import me.paxton.yanamix.ui.foundation.image.ImagePreloadRequest
import me.paxton.yanamix.ui.foundation.image.ImagePreloadResult
import me.paxton.yanamix.ui.foundation.image.ImagePreloadRole
import me.paxton.yanamix.ui.foundation.image.ImageRequestIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class LibraryWholePageWarmEffectsTest {
    @Test
    fun completionsAdvanceTheWholePageWithoutRecomposingItsCallerOrRestartingTheActiveRail() = runDesktopComposeUiTest {
        val ledger = mutableStateOf(LibraryWarmLedger())
        val heroReady = mutableStateOf(false)
        val reports = mutableStateMapOf("visible" to setOf("v"))
        val executor = ControlledExecutor()
        val units = listOf(unit("visible", "v"), unit("background", "b1", "b2"), unit("last", "c"))
        var parentCommits = 0
        setContent {
            SideEffect { parentCommits++ }
            val list = rememberLazyListState()
            LazyColumn(state = list, modifier = Modifier.height(100.dp)) {
                item(key = "visible") { Box(Modifier.height(200.dp)) }
            }
            LibraryWholePageWarmEffects(list, units, reports, heroReady, ledger, 0, false, executor)
        }
        waitForIdle()
        val initialCommits = runOnIdle { parentCommits }
        runOnIdle { heroReady.value = true }
        waitForIdle()
        runOnIdle { assertTrue(executor.requests.isEmpty(), "Unresolved visible images must pause background work") }
        runOnIdle { ledger.value = ledger.value.markSuccess("v") }
        waitUntil { executor.requests.size == 2 }
        runOnIdle {
            assertEquals(listOf("b1", "b2"), executor.requests.map { it.url })
            executor.gates.getValue("b1").single().complete(success("b1"))
        }
        waitForIdle()
        runOnIdle {
            assertFalse("b1" in ledger.value.successfulRequestKeys, "In-progress unit completions must stay batched until the unit completes or cancels")
            assertEquals(initialCommits, parentCommits, "Image results must not recompose the page's caller")
            assertEquals(2, executor.requests.size, "Completing one image must not restart its unfinished sibling")
            assertTrue(executor.cancelled.isEmpty())
            executor.gates.getValue("b2").single().complete(success("b2"))
        }
        waitUntil { executor.requests.size == 3 }
        runOnIdle {
            assertEquals(setOf("v", "b1", "b2"), ledger.value.successfulRequestKeys)
            assertEquals("c", executor.requests.last().url)
            assertTrue(executor.requests.all { it.role == ImagePreloadRole.VerticalSpeculative && it.widthPx == 180 && it.heightPx == 100 && !it.fullSize })
            executor.gates.getValue("c").single().complete(ImagePreloadResult.Failure(null, null))
        }
        waitUntil { "c" in ledger.value.failedRequestKeys }
        waitForIdle()
        runOnIdle {
            assertEquals(setOf("v", "b1", "b2", "c"), ledger.value.completedRequestKeys)
            assertEquals(initialCommits, parentCommits)
        }
    }

    @Test
    fun visiblePreemptionRefreshAndOwnerDisposalRetainTheirExistingBehavior() = runDesktopComposeUiTest {
        val ledger = mutableStateOf(LibraryWarmLedger())
        val heroReady = mutableStateOf(false)
        val refreshing = mutableStateOf(false)
        val reports = mutableStateMapOf("visible" to emptySet<String>())
        val executor = ControlledExecutor()
        val units = listOf(unit("visible", "v"), unit("background", "b"))
        setContent {
            val list = rememberLazyListState()
            LazyColumn(state = list, modifier = Modifier.height(100.dp)) {
                item(key = "visible") { Box(Modifier.height(200.dp)) }
            }
            LibraryWholePageWarmEffects(list, units, reports, heroReady, ledger, 0, refreshing.value, executor)
        }
        waitForIdle()
        runOnIdle { heroReady.value = true }
        waitUntil { executor.requests.size == 1 }
        runOnIdle { reports["visible"] = setOf("v") }
        waitUntil { executor.cancelled == listOf("v") }
        runOnIdle {
            assertFalse("v" in ledger.value.completedRequestKeys, "Cancellation is not a terminal image result")
            ledger.value = ledger.value.markSuccess("v")
        }
        waitUntil { executor.requests.size == 2 }
        runOnIdle { executor.gates.getValue("b").single().complete(ImagePreloadResult.Failure(null, null)) }
        waitUntil { "b" in ledger.value.failedRequestKeys }
        runOnIdle { refreshing.value = true }
        waitUntil { executor.requests.size == 3 }
        runOnIdle {
            assertTrue("v" in ledger.value.successfulRequestKeys)
            assertFalse("b" in ledger.value.failedRequestKeys)
        }
        setContent {}
        waitUntil { executor.cancelled == listOf("v", "b") }
    }

    @Test
    fun backgroundUnitNeverExceedsMaxConcurrentPreloads() = runDesktopComposeUiTest {
        val ledger = mutableStateOf(LibraryWarmLedger())
        val heroReady = mutableStateOf(false)
        val reports = mutableStateMapOf("visible" to setOf("v"))
        val executor = ControlledExecutor()
        val itemKeys = (1..20).map { "item-$it" }
        val units = listOf(unit("visible", "v"), unit("rail-20", *itemKeys.toTypedArray()))
        setContent {
            val list = rememberLazyListState()
            LazyColumn(state = list, modifier = Modifier.height(100.dp)) {
                item(key = "visible") { Box(Modifier.height(200.dp)) }
            }
            LibraryWholePageWarmEffects(
                verticalListState = list,
                warmUnits = units,
                visibleRequestsByUnit = reports,
                recommendationVisibleReady = heroReady,
                ledger = ledger,
                identityRevision = 0,
                isRefreshing = false,
                preloadExecutor = executor,
                maxConcurrentPreloads = 3,
            )
        }
        waitForIdle()
        runOnIdle {
            heroReady.value = true
            ledger.value = ledger.value.markSuccess("v")
        }
        waitUntil { executor.inFlightCount.get() == 3 }
        waitForIdle()
        runOnIdle {
            assertEquals(3, executor.requests.size, "Only maxConcurrentPreloads requests may start initially")
            assertEquals(3, executor.maxInFlightCount.get())
        }
        for (key in itemKeys) {
            waitUntil { executor.gates[key]?.isNotEmpty() == true }
            runOnIdle {
                assertTrue(
                    executor.inFlightCount.get() <= 3,
                    "In-flight preloads exceeded cap: ${executor.inFlightCount.get()}",
                )
                executor.gates.getValue(key).single().complete(success(key))
            }
            waitForIdle()
        }
        runOnIdle {
            assertEquals(3, executor.maxInFlightCount.get())
            assertEquals(20, executor.requests.size)
            assertEquals(itemKeys.toSet() + "v", ledger.value.successfulRequestKeys)
            assertTrue(executor.requests.all { it.role == ImagePreloadRole.VerticalSpeculative })
        }
    }

    @Test
    fun completingMultiItemRailCommitsLedgerOnce() = runDesktopComposeUiTest {
        val ledger = CountingMutableState(mutableStateOf(LibraryWarmLedger()))
        val heroReady = mutableStateOf(false)
        val reports = mutableStateMapOf("visible" to setOf("v"))
        val executor = ControlledExecutor()
        val itemKeys = (1..50).map { "item-$it" }
        val units = listOf(unit("visible", "v"), unit("rail-50", *itemKeys.toTypedArray()))
        var parentCommits = 0
        setContent {
            SideEffect { parentCommits++ }
            val list = rememberLazyListState()
            LazyColumn(state = list, modifier = Modifier.height(100.dp)) {
                item(key = "visible") { Box(Modifier.height(200.dp)) }
            }
            LibraryWholePageWarmEffects(list, units, reports, heroReady, ledger, 0, false, executor)
        }
        waitForIdle()
        val initialCommits = runOnIdle { parentCommits }
        runOnIdle {
            heroReady.value = true
            ledger.value = ledger.value.markSuccess("v")
        }
        waitUntil { executor.inFlightCount.get() == DEFAULT_MAX_CONCURRENT_LIBRARY_PRELOADS }
        waitForIdle()
        val writesBeforeRail = ledger.writeCount.get()
        val readsBeforeRail = ledger.readCount.get()
        for ((index, key) in itemKeys.withIndex()) {
            waitUntil { executor.gates[key]?.isNotEmpty() == true }
            runOnIdle { executor.gates.getValue(key).single().complete(success(key)) }
            waitForIdle()
            if (index < itemKeys.lastIndex) {
                runOnIdle {
                    assertEquals(
                        writesBeforeRail,
                        ledger.writeCount.get(),
                        "Ledger must not commit mid-rail after item ${index + 1}",
                    )
                }
            }
        }
        runOnIdle {
            val writesDuringRail = ledger.writeCount.get() - writesBeforeRail
            val readsDuringRail = ledger.readCount.get() - readsBeforeRail
            val planInvocationsDuringRail = readsDuringRail - writesDuringRail
            assertEquals(DEFAULT_MAX_CONCURRENT_LIBRARY_PRELOADS, executor.maxInFlightCount.get())
            assertEquals(1, writesDuringRail, "Completing a 50-item rail must trigger one batched ledger commit")
            assertEquals(1, planInvocationsDuringRail, "Completing a 50-item rail must trigger one warm-plan recalculation")
            assertEquals(initialCommits, parentCommits)
            assertEquals(itemKeys.toSet() + "v", ledger.value.successfulRequestKeys)
        }
    }

    @Test
    fun visiblePreemptionFlushesCompletedKeysAndLeavesCancelledKeysUnmarked() = runDesktopComposeUiTest {
        val ledger = mutableStateOf(LibraryWarmLedger())
        val heroReady = mutableStateOf(false)
        val reports = mutableStateMapOf("visible" to setOf("v1"))
        val executor = ControlledExecutor()
        val units = listOf(
            unit("visible", "v1", "v2"),
            unit("background", "b1", "b2", "b3", "b4", "b5", "b6"),
        )
        setContent {
            val list = rememberLazyListState()
            LazyColumn(state = list, modifier = Modifier.height(100.dp)) {
                item(key = "visible") { Box(Modifier.height(200.dp)) }
            }
            LibraryWholePageWarmEffects(
                verticalListState = list,
                warmUnits = units,
                visibleRequestsByUnit = reports,
                recommendationVisibleReady = heroReady,
                ledger = ledger,
                identityRevision = 0,
                isRefreshing = false,
                preloadExecutor = executor,
                maxConcurrentPreloads = 2,
            )
        }
        waitForIdle()
        runOnIdle {
            heroReady.value = true
            ledger.value = ledger.value.markSuccess("v1")
        }
        // First unit is "visible" containing unresolved "v2"; resolve it so "background" starts.
        waitUntil { executor.gates["v2"]?.isNotEmpty() == true }
        runOnIdle { executor.gates.getValue("v2").single().complete(success("v2")) }
        waitUntil { executor.gates["b1"]?.isNotEmpty() == true && executor.gates["b2"]?.isNotEmpty() == true }
        runOnIdle {
            executor.gates.getValue("b1").single().complete(success("b1"))
            executor.gates.getValue("b2").single().complete(ImagePreloadResult.Failure(null, null))
        }
        waitUntil { executor.gates["b3"]?.isNotEmpty() == true && executor.gates["b4"]?.isNotEmpty() == true }
        waitForIdle()
        runOnIdle {
            assertFalse("b1" in ledger.value.completedRequestKeys, "Completed keys remain buffered until unit finishes or cancels")
            assertFalse("b2" in ledger.value.completedRequestKeys)
            // Preempt background unit with a newly visible unresolved request.
            reports["visible"] = setOf("v1", "b6")
        }
        waitUntil { executor.cancelled.toSet() == setOf("b3", "b4") }
        waitForIdle()
        runOnIdle {
            assertTrue("b1" in ledger.value.successfulRequestKeys, "Completed success must be flushed on cancellation")
            assertTrue("b2" in ledger.value.failedRequestKeys, "Completed failure must be flushed on cancellation")
            assertFalse("b3" in ledger.value.completedRequestKeys, "Cancelled in-flight request must remain unmarked")
            assertFalse("b4" in ledger.value.completedRequestKeys, "Cancelled in-flight request must remain unmarked")
            assertFalse("b5" in ledger.value.completedRequestKeys, "Pending request must remain unmarked")
            assertFalse("b6" in ledger.value.completedRequestKeys, "Pending request must remain unmarked")
            // Resolve the newly visible item so background warming resumes with remaining items only.
            ledger.value = ledger.value.markSuccess("b6")
        }
        for (key in listOf("b3", "b4", "b5")) {
            waitUntil { executor.gates[key]?.any { !it.isCompleted } == true }
            runOnIdle {
                executor.gates.getValue(key).last().complete(success(key))
            }
            waitForIdle()
        }
        runOnIdle {
            assertEquals(1, executor.requests.count { it.url == "b1" }, "Flushed success must not be re-executed")
            assertEquals(1, executor.requests.count { it.url == "b2" }, "Flushed failure must not be re-executed")
            assertEquals(setOf("v1", "v2", "b1", "b3", "b4", "b5", "b6"), ledger.value.successfulRequestKeys)
            assertEquals(setOf("b2"), ledger.value.failedRequestKeys)
            assertEquals(2, executor.maxInFlightCount.get())
        }
    }

    @Test
    fun manualRefreshWhileUnitInFlightReopensLocalFailuresWhenUnitCompletes() = runDesktopComposeUiTest {
        val ledger = mutableStateOf(LibraryWarmLedger())
        val heroReady = mutableStateOf(false)
        val refreshing = mutableStateOf(false)
        val reports = mutableStateMapOf("visible" to setOf("v"))
        val executor = ControlledExecutor()
        val units = listOf(
            unit("visible", "v"),
            unit("background", "s", "a", "b"),
        )
        setContent {
            val list = rememberLazyListState()
            LazyColumn(state = list, modifier = Modifier.height(100.dp)) {
                item(key = "visible") { Box(Modifier.height(200.dp)) }
            }
            LibraryWholePageWarmEffects(
                verticalListState = list,
                warmUnits = units,
                visibleRequestsByUnit = reports,
                recommendationVisibleReady = heroReady,
                ledger = ledger,
                identityRevision = 0,
                isRefreshing = refreshing.value,
                preloadExecutor = executor,
            )
        }
        waitForIdle()
        runOnIdle {
            heroReady.value = true
            ledger.value = ledger.value.markSuccess("v")
        }
        waitUntil {
            executor.gates["s"]?.isNotEmpty() == true &&
                executor.gates["a"]?.isNotEmpty() == true &&
                executor.gates["b"]?.isNotEmpty() == true
        }
        runOnIdle {
            executor.gates.getValue("s").single().complete(success("s"))
            executor.gates.getValue("a").single().complete(ImagePreloadResult.Failure(null, null))
        }
        waitForIdle()
        runOnIdle {
            assertFalse("s" in ledger.value.completedRequestKeys, "Success must stay buffered while sibling b is pending")
            assertFalse("a" in ledger.value.completedRequestKeys, "Failure must stay buffered while sibling b is pending")
            // Trigger manual refresh before the unit commits its local batch.
            refreshing.value = true
        }
        waitForIdle()
        runOnIdle {
            executor.gates.getValue("b").single().complete(success("b"))
        }
        waitUntil { executor.gates["a"]?.size == 2 }
        runOnIdle {
            assertEquals(setOf("v", "s", "b"), ledger.value.successfulRequestKeys)
            assertFalse("a" in ledger.value.failedRequestKeys, "Pre-refresh failure must not be committed into ledger")
            assertEquals(1, executor.requests.count { it.url == "s" }, "Already-succeeded key must not be re-requested")
            assertEquals(1, executor.requests.count { it.url == "b" }, "Already-succeeded key must not be re-requested")
            executor.gates.getValue("a").last().complete(success("a"))
        }
        waitUntil { "a" in ledger.value.successfulRequestKeys }
        runOnIdle {
            assertEquals(setOf("v", "s", "a", "b"), ledger.value.successfulRequestKeys)
            assertTrue(ledger.value.failedRequestKeys.isEmpty())
            assertEquals(2, executor.requests.count { it.url == "a" })
            assertEquals(1, executor.requests.count { it.url == "s" })
            assertEquals(1, executor.requests.count { it.url == "b" })
        }
    }

    @Test
    fun manualRefreshWhileUnitInFlightReopensLocalFailuresWhenPreemptedByVisibleRequest() = runDesktopComposeUiTest {
        val ledger = mutableStateOf(LibraryWarmLedger())
        val heroReady = mutableStateOf(false)
        val refreshing = mutableStateOf(false)
        val reports = mutableStateMapOf("visible" to setOf("v"))
        val executor = ControlledExecutor()
        val units = listOf(
            unit("visible", "v"),
            unit("background", "s", "a", "b", "p"),
        )
        setContent {
            val list = rememberLazyListState()
            LazyColumn(state = list, modifier = Modifier.height(100.dp)) {
                item(key = "visible") { Box(Modifier.height(200.dp)) }
            }
            LibraryWholePageWarmEffects(
                verticalListState = list,
                warmUnits = units,
                visibleRequestsByUnit = reports,
                recommendationVisibleReady = heroReady,
                ledger = ledger,
                identityRevision = 0,
                isRefreshing = refreshing.value,
                preloadExecutor = executor,
                maxConcurrentPreloads = 3,
            )
        }
        waitForIdle()
        runOnIdle {
            heroReady.value = true
            ledger.value = ledger.value.markSuccess("v")
        }
        waitUntil {
            executor.gates["s"]?.isNotEmpty() == true &&
                executor.gates["a"]?.isNotEmpty() == true &&
                executor.gates["b"]?.isNotEmpty() == true
        }
        runOnIdle {
            executor.gates.getValue("s").single().complete(success("s"))
            executor.gates.getValue("a").single().complete(ImagePreloadResult.Failure(null, null))
        }
        waitUntil { executor.gates["p"]?.isNotEmpty() == true }
        waitForIdle()
        runOnIdle {
            assertFalse("s" in ledger.value.completedRequestKeys)
            assertFalse("a" in ledger.value.completedRequestKeys)
            refreshing.value = true
        }
        waitForIdle()
        runOnIdle {
            // Preempt the background unit while b and p are still in flight.
            reports["visible"] = setOf("v", "p")
        }
        waitUntil { executor.cancelled.toSet() == setOf("b", "p") }
        waitForIdle()
        runOnIdle {
            assertTrue("s" in ledger.value.successfulRequestKeys, "Completed success must be flushed on preemption")
            assertFalse("a" in ledger.value.failedRequestKeys, "Pre-refresh failure must not be committed on preemption")
            assertFalse("b" in ledger.value.completedRequestKeys, "Cancelled in-flight request must stay unmarked")
            ledger.value = ledger.value.markSuccess("p")
        }
        waitUntil { executor.gates["a"]?.size == 2 && executor.gates["b"]?.size == 2 }
        runOnIdle {
            assertEquals(1, executor.requests.count { it.url == "s" }, "Already-succeeded key must not be re-requested")
            executor.gates.getValue("a").last().complete(success("a"))
            executor.gates.getValue("b").last().complete(success("b"))
        }
        waitUntil { setOf("a", "b").all { it in ledger.value.successfulRequestKeys } }
        runOnIdle {
            assertEquals(setOf("v", "s", "a", "b", "p"), ledger.value.successfulRequestKeys)
            assertTrue(ledger.value.failedRequestKeys.isEmpty())
            assertEquals(1, executor.requests.count { it.url == "s" })
            assertEquals(2, executor.requests.count { it.url == "a" })
            assertEquals(2, executor.requests.count { it.url == "b" })
        }
    }

    private fun unit(key: String, vararg images: String) = LibraryWarmUnit(key,
        images.map { LibraryWarmRequest(it, it, false, 180, 100) })

    private fun success(key: String) = ImagePreloadResult.Success(
        ImageRequestIdentity.public(key, key, ImageDecodeClass.Constrained), DataSource.DISK,
    )

    private class CountingMutableState<T>(
        private val delegate: MutableState<T>,
    ) : MutableState<T> {
        val readCount = AtomicInteger(0)
        val writeCount = AtomicInteger(0)

        override var value: T
            get() {
                readCount.incrementAndGet()
                return delegate.value
            }
            set(value) {
                writeCount.incrementAndGet()
                delegate.value = value
            }

        override fun component1(): T = value
        override fun component2(): (T) -> Unit = { value = it }
    }

    private class ControlledExecutor : ImagePreloadExecutor {
        val requests = CopyOnWriteArrayList<ImagePreloadRequest>()
        val gates = ConcurrentHashMap<String, CopyOnWriteArrayList<CompletableDeferred<ImagePreloadResult>>>()
        val cancelled = CopyOnWriteArrayList<String>()
        val inFlightCount = AtomicInteger(0)
        val maxInFlightCount = AtomicInteger(0)

        override suspend fun execute(request: ImagePreloadRequest): ImagePreloadResult {
            val active = inFlightCount.incrementAndGet()
            maxInFlightCount.accumulateAndGet(active, ::maxOf)
            requests += request
            val gate = CompletableDeferred<ImagePreloadResult>()
            gates.getOrPut(request.url) { CopyOnWriteArrayList() }.add(gate)
            return try {
                gate.await()
            } catch (error: CancellationException) {
                cancelled += request.url
                throw error
            } finally {
                inFlightCount.decrementAndGet()
            }
        }
    }
}
