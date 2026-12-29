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
    fun onlyTransientFailuresAreEligibleForAutomaticContentRetry() {
        assertTrue(partition(DomainError.NetworkFailure("offline")).hasRetryableContentFailure())
        assertTrue(partition(DomainError.ResponseFailure("server", statusCode = 503)).hasRetryableContentFailure())
        assertFalse(partition(DomainError.ResponseFailure("client", statusCode = 404)).hasRetryableContentFailure())
        assertFalse(partition(DomainError.ResponseFailure("unknown")).hasRetryableContentFailure())
        assertFalse(partition(DomainError.StorageFailure("disk failed")).hasRetryableContentFailure())
        assertFalse(partition(DomainError.ExternalFailure("unknown external failure")).hasRetryableContentFailure())
        assertFalse(partition(DomainError.Unauthorized("unauthorized")).hasRetryableContentFailure())
        assertFalse(partition(DomainError.NotFound("missing")).hasRetryableContentFailure())
        assertFalse(partition(DomainError.Unsupported("unsupported")).hasRetryableContentFailure())
        assertFalse(partition(DomainError.Validation("invalid")).hasRetryableContentFailure())
    }

    @Test
    fun domainFailureRetryCountsOnlyTransientFailures() = runTest {
        suspend fun attemptsFor(error: DomainError): Int {
            var calls = 0
            retryContentLoad(
                initialFailureCount = 0,
                isRetryableFailure = { partition(error).hasRetryableContentFailure() },
                delay = {},
            ) {
                calls += 1
                partition(error)
            }
            return calls
        }

        assertEquals(RetrySpec.maxRetries, attemptsFor(DomainError.NetworkFailure("offline")))
        assertEquals(RetrySpec.maxRetries, attemptsFor(DomainError.ResponseFailure("server", statusCode = 503)))
        assertEquals(1, attemptsFor(DomainError.ResponseFailure("client", statusCode = 404)))
        assertEquals(1, attemptsFor(DomainError.StorageFailure("disk failed")))
    }

    private fun partition(error: DomainError): ServerPartition<String> = ServerPartition(
        server = ServerProfile(ServerId("server"), "Server", "https://example.invalid"),
        items = emptyList(),
        status = PartitionStatus.Degraded(error),
    )
}
