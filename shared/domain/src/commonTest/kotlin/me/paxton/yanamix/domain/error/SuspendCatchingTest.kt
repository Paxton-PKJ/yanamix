package me.paxton.yanamix.domain.error

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException

class SuspendCatchingTest {
    private class CustomCancellationException(message: String) : CancellationException(message)

    @Test
    fun returnsSuccessForNormalValue() {
        val result = runSuspendCatching { 42 }
        assertTrue(result.isSuccess)
        assertEquals(42, result.getOrNull())
    }

    @Test
    fun wrapsNonCancellationExceptionInFailure() {
        val failure = IllegalStateException("storage failed")
        val result = runSuspendCatching<Int> { throw failure }
        assertTrue(result.isFailure)
        assertSame(failure, result.exceptionOrNull())
    }

    @Test
    fun rethrowsCancellationException() {
        val cancellation = CancellationException("job cancelled")
        val thrown = assertFailsWith<CancellationException> {
            runSuspendCatching<Unit> { throw cancellation }
        }
        assertSame(cancellation, thrown)
    }

    @Test
    fun rethrowsCancellationExceptionSubclasses() {
        val cancellation = CustomCancellationException("custom cancel")
        val thrown = assertFailsWith<CustomCancellationException> {
            runSuspendCatching<Unit> { throw cancellation }
        }
        assertSame(cancellation, thrown)
    }
}
