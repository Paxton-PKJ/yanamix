package me.paxton.yanamix.data.retry

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.retry.RetrySpec
import me.paxton.yanamix.domain.retry.hasRetryableContentFailure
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
    fun automaticRetryCountsTheInitialFanOutFailureInTheBudget() = runTest {
        val delays = mutableListOf<Duration>()
        var calls = 0

        val result = retryContentLoad(
            initialFailureCount = 1,
            isRetryableFailure = { true },
            delay = { delays += it },
        ) {
            calls++
            "failure-$calls"
        }

        assertEquals(RetrySpec.maxRetries - 1, calls)
        assertEquals("failure-$calls", result)
        assertEquals((1 until RetrySpec.maxRetries).map(RetrySpec::delayFor), delays)
    }

    @Test
    fun cancellationDuringBackoffPropagatesWithoutStartingTheNextRead() = runTest {
        val cancellation = CancellationException("superseded")
        var calls = 0

        val thrown = assertFailsWith<CancellationException> {
            retryContentLoad(
                initialFailureCount = 1,
                isRetryableFailure = { true },
                delay = { throw cancellation },
            ) {
                calls++
                "failure"
            }
        }

        assertSame(cancellation, thrown)
        assertEquals(0, calls)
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

    @Test
    fun http408And429ResponseFailuresAreEligibleForAutomaticContentRetry() = runTest {
        assertTrue(partition(DomainError.ResponseFailure("timeout", statusCode = 408)).hasRetryableContentFailure())
        assertTrue(partition(DomainError.ResponseFailure("rate limited", statusCode = 429)).hasRetryableContentFailure())
        assertFalse(partition(DomainError.ResponseFailure("bad request", statusCode = 400)).hasRetryableContentFailure())
        assertFalse(partition(DomainError.ResponseFailure("not found", statusCode = 404)).hasRetryableContentFailure())
        assertFalse(partition(DomainError.ResponseFailure("no status", statusCode = null)).hasRetryableContentFailure())

        suspend fun attemptsFor(statusCode: Int?): Int {
            var calls = 0
            retryContentLoad(
                initialFailureCount = 0,
                isRetryableFailure = { it.hasRetryableContentFailure() },
                delay = {},
            ) {
                calls += 1
                partition(DomainError.ResponseFailure("http-$statusCode", statusCode = statusCode))
            }
            return calls
        }

        assertEquals(RetrySpec.maxRetries, attemptsFor(408))
        assertEquals(RetrySpec.maxRetries, attemptsFor(429))
        assertEquals(1, attemptsFor(400))
        assertEquals(1, attemptsFor(404))
        assertEquals(1, attemptsFor(null))
    }

    private fun partition(error: DomainError): ServerPartition<String> = ServerPartition(
        server = ServerProfile(ServerId("server"), "Server", "https://example.invalid"),
        items = emptyList(),
        status = PartitionStatus.Degraded(error),
    )
}
