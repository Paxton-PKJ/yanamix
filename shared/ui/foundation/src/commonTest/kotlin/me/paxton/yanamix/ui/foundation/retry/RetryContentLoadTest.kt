package me.paxton.yanamix.ui.foundation.retry

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile

class RetryContentLoadTest {
    @Test
    fun succeedsImmediatelyWithoutDelay() = runTest {
        val delays = mutableListOf<Duration>()
        var calls = 0

        val result = retryContentLoad(
            initialFailureCount = 0,
            isRetryableFailure = { it == "failure" },
            delay = { delays += it },
        ) {
            calls++
            "success"
        }

        assertEquals("success", result)
        assertEquals(1, calls)
        assertEquals(emptyList(), delays)
    }

    @Test
    fun initialFailureWaitsBeforeRetryingAndUsesExistingBudget() = runTest {
        val delays = mutableListOf<Duration>()
        var calls = 0

        val result = retryContentLoad(
            initialFailureCount = 1,
            isRetryableFailure = { it == "failure" },
            delay = { delays += it },
        ) {
            calls++
            if (calls == 1) "failure" else "success"
        }

        assertEquals("success", result)
        assertEquals(2, calls)
        assertEquals(listOf(RetrySpec.delayFor(1), RetrySpec.delayFor(2)), delays)
    }

    @Test
    fun deterministicFailureStopsWithoutAnotherDelay() = runTest {
        val delays = mutableListOf<Duration>()
        var calls = 0

        val result = retryContentLoad(
            initialFailureCount = 0,
            isRetryableFailure = { it == "retryable" },
            delay = { delays += it },
        ) {
            calls++
            "deterministic"
        }

        assertEquals("deterministic", result)
        assertEquals(1, calls)
        assertEquals(emptyList(), delays)
    }

    @Test
    fun returnsLastFailureWhenBudgetIsExhausted() = runTest {
        val delays = mutableListOf<Duration>()
        var calls = 0

        val result = retryContentLoad(
            initialFailureCount = 0,
            isRetryableFailure = { true },
            delay = { delays += it },
        ) {
            calls++
            "failure-$calls"
        }

        assertEquals("failure-${RetrySpec.maxRetries}", result)
        assertEquals(RetrySpec.maxRetries, calls)
        assertEquals(
            (1 until RetrySpec.maxRetries).map(RetrySpec::delayFor),
            delays,
        )
    }

    @Test
    fun onlyExternalFailureIsEligibleForAutomaticContentRetry() {
        assertTrue(partition(DomainError.ExternalFailure("offline")).hasRetryableContentFailure())
        assertFalse(partition(DomainError.Unauthorized("unauthorized")).hasRetryableContentFailure())
        assertFalse(partition(DomainError.NotFound("missing")).hasRetryableContentFailure())
        assertFalse(partition(DomainError.Unsupported("unsupported")).hasRetryableContentFailure())
        assertFalse(partition(DomainError.Validation("invalid")).hasRetryableContentFailure())
    }

    private fun partition(error: DomainError): ServerPartition<String> = ServerPartition(
        server = ServerProfile(ServerId("server"), "Server", "https://example.invalid"),
        items = emptyList(),
        status = PartitionStatus.Degraded(error),
    )
}
