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
        waitUntil { "b1" in ledger.value.successfulRequestKeys }
        waitForIdle()
        runOnIdle {
            assertEquals(initialCommits, parentCommits, "Image results must not recompose the page's caller")
            assertEquals(2, executor.requests.size, "Completing one image must not restart its unfinished sibling")
            assertTrue(executor.cancelled.isEmpty())
            executor.gates.getValue("b2").single().complete(success("b2"))
        }
        waitUntil { executor.requests.size == 3 }
        runOnIdle {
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

    private fun unit(key: String, vararg images: String) = LibraryWarmUnit(key,
        images.map { LibraryWarmRequest(it, it, false, 180, 100) })

    private fun success(key: String) = ImagePreloadResult.Success(
        ImageRequestIdentity.public(key, key, ImageDecodeClass.Constrained), DataSource.DISK,
    )

    private class ControlledExecutor : ImagePreloadExecutor {
        val requests = CopyOnWriteArrayList<ImagePreloadRequest>()
        val gates = ConcurrentHashMap<String, CopyOnWriteArrayList<CompletableDeferred<ImagePreloadResult>>>()
        val cancelled = CopyOnWriteArrayList<String>()
        override suspend fun execute(request: ImagePreloadRequest): ImagePreloadResult {
            requests += request
            val gate = CompletableDeferred<ImagePreloadResult>()
            gates.getOrPut(request.url) { CopyOnWriteArrayList() }.add(gate)
            try { return gate.await() }
            catch (error: CancellationException) { cancelled += request.url; throw error }
        }
    }
}
