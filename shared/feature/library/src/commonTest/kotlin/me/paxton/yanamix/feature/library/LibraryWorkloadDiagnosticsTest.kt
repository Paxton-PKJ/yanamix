package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

/**
 * 诊断接缝自身的行为：精确时钟范围、可空结果只执行一次、异常/取消保真、标记形状。
 * 这些测试不启动 Holder、窗口、网络或图片解码。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryWorkloadDiagnosticsTest {
    @Test
    fun measureRecordsExactClockRangeAndPreservesResult() {
        var now = 10L
        val recorded = mutableListOf<Triple<String, Long, Long>>()
        val diagnostics = LibraryWorkloadDiagnostics({ now }, { phase, start, end ->
            recorded += Triple(phase, start, end)
        })

        val result = diagnostics.measure("projection") {
            now = 30L
            "done"
        }

        assertEquals("done", result)
        assertEquals(listOf(Triple("projection", 10L, 30L)), recorded)
    }

    @Test
    fun nullableResultIsExecutedOnlyOnce() {
        var executions = 0
        val recorded = mutableListOf<Triple<String, Long, Long>>()
        var now = 0L
        val diagnostics = LibraryWorkloadDiagnostics({ now++ }, { phase, start, end ->
            recorded += Triple(phase, start, end)
        })

        val result = diagnostics.measure("nullable") {
            executions += 1
            null
        }

        assertNull(result)
        assertEquals(1, executions, "合法 null 结果不得触发第二次执行")
        assertEquals(1, recorded.size)
        assertEquals("nullable", recorded.single().first)
    }

    @Test
    fun syncExceptionIsRecordedAndPropagatedUnchanged() {
        var now = 1L
        val recorded = mutableListOf<Triple<String, Long, Long>>()
        val diagnostics = LibraryWorkloadDiagnostics({ now }, { phase, start, end ->
            recorded += Triple(phase, start, end)
        })
        val failure = IllegalStateException("projection failed")

        val thrown = assertFailsWith<IllegalStateException> {
            diagnostics.measure("projection") {
                now = 7L
                throw failure
            }
        }

        assertTrue(thrown === failure, "必须原样传播原异常，不得包装")
        assertEquals(listOf(Triple("projection", 1L, 7L)), recorded)
    }

    @Test
    fun suspendRangeRecordsNormalCompletion() = runTest {
        var now = 100L
        val recorded = mutableListOf<Triple<String, Long, Long>>()
        val diagnostics = LibraryWorkloadDiagnostics({ now }, { phase, start, end ->
            recorded += Triple(phase, start, end)
        })

        val result = diagnostics.measureSuspend("read") {
            now = 140L
            "value"
        }

        assertEquals("value", result)
        assertEquals(listOf(Triple("read", 100L, 140L)), recorded)
    }

    @Test
    fun suspendRangeRecordsCancellationAndPropagatesIt() = runTest {
        var now = 5L
        val recorded = mutableListOf<Triple<String, Long, Long>>()
        val diagnostics = LibraryWorkloadDiagnostics({ now }, { phase, start, end ->
            recorded += Triple(phase, start, end)
        })
        val entered = CompletableDeferred<Unit>()

        val job = launch {
            diagnostics.measureSuspend("observation") {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()
        now = 9L
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertEquals(listOf(Triple("observation", 5L, 9L)), recorded)
    }

    @Test
    fun markerIsZeroLengthAndEmissionNameIsExplicit() {
        var now = 42L
        val recorded = mutableListOf<Triple<String, Long, Long>>()
        val diagnostics = LibraryWorkloadDiagnostics({ now }, { phase, start, end ->
            recorded += Triple(phase, start, end)
        })

        diagnostics.marker(LibraryWorkloadPhases.LoadBegin)
        now = 50L
        diagnostics.marker(LibraryWorkloadPhases.emission(LibraryWorkloadPhases.BrowseObservation))

        assertEquals(
            listOf(
                Triple(LibraryWorkloadPhases.LoadBegin, 42L, 42L),
                Triple("library.browse/observation/emission", 50L, 50L),
            ),
            recorded,
        )
    }
}
