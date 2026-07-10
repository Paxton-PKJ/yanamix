package me.paxton.yanamix.appshell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult

@OptIn(ExperimentalCoroutinesApi::class)
class SidebarServerMutationQueueTest {
    @Test
    fun submittedMutationsExecuteInSubmissionOrder() = runTest {
        val firstStarted = CompletableDeferred<Unit>()
        val continueFirst = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val queue = SidebarServerMutationQueue(backgroundScope)

        queue.submit(
            SidebarServerMutationCommand(
                execute = {
                    events += "first-started"
                    firstStarted.complete(Unit)
                    continueFirst.await()
                    events += "first-finished"
                    DomainResult.Success(Unit)
                },
                onSuccess = { events += "first-success" },
                onFailure = { error("first should succeed") },
            ),
        )
        firstStarted.await()
        queue.submit(
            SidebarServerMutationCommand(
                execute = {
                    events += "second-executed"
                    DomainResult.Success(Unit)
                },
                onSuccess = { events += "second-success" },
                onFailure = { error("second should succeed") },
            ),
        )
        runCurrent()

        assertEquals(listOf("first-started"), events)
        continueFirst.complete(Unit)
        runCurrent()
        assertEquals(
            listOf("first-started", "first-finished", "first-success", "second-executed", "second-success"),
            events,
        )
    }

    @Test
    fun failureDiscardsQueuedMutationsThatDependOnOptimisticState() = runTest {
        val firstStarted = CompletableDeferred<Unit>()
        val continueFirst = CompletableDeferred<Unit>()
        var secondExecuted = false
        val failures = mutableListOf<String>()
        val queue = SidebarServerMutationQueue(backgroundScope)

        queue.submit(
            SidebarServerMutationCommand(
                execute = {
                    firstStarted.complete(Unit)
                    continueFirst.await()
                    DomainResult.Failure(DomainError.ExternalFailure("remove failed", "disk unavailable"))
                },
                onSuccess = { error("first should fail") },
                onFailure = { failures += it.message },
            ),
        )
        firstStarted.await()
        queue.submit(
            SidebarServerMutationCommand(
                execute = {
                    secondExecuted = true
                    DomainResult.Success(Unit)
                },
                onSuccess = {},
                onFailure = {},
            ),
        )
        continueFirst.complete(Unit)
        runCurrent()

        assertEquals(listOf("remove failed"), failures)
        assertFalse(secondExecuted)
    }
}
