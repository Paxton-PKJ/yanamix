package me.paxton.yanamix

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class DesktopProcessScopeTest {
    @Test
    fun reportsUncaughtFailurePreservesSiblingsAndIgnoresCancellation() = runBlocking {
        val failures = CopyOnWriteArrayList<Throwable>()
        val reported = CompletableDeferred<Throwable>()
        val scope = createDesktopProcessScope(
            dispatcher = Dispatchers.Default,
            onFailure = { failure ->
                failures += failure
                reported.complete(failure)
            },
        )
        val siblingStarted = CompletableDeferred<Unit>()
        val siblingCancelled = CompletableDeferred<Unit>()
        try {
            scope.launch {
                siblingStarted.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    siblingCancelled.complete(Unit)
                }
            }
            siblingStarted.await()

            val failingJob = scope.launch {
                throw IllegalStateException("boom in desktop processScope")
            }
            failingJob.join()

            val failure = reported.await()
            assertIs<IllegalStateException>(failure)
            assertEquals("boom in desktop processScope", failure.message)
            assertFalse(siblingCancelled.isCompleted, "Sibling coroutine must stay active on SupervisorJob scope.")

            val failuresBeforeCancel = failures.size
            scope.cancel()
            siblingCancelled.await()
            assertEquals(
                failuresBeforeCancel,
                failures.size,
                "CancellationException from scope.cancel() must not be reported as an error.",
            )
            assertFalse(failures.any { it is CancellationException })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun defaultHandlerReportsUncaughtFailureToStderrAndIgnoresCancellation() = runBlocking {
        val originalErr = System.err
        val captured = ByteArrayOutputStream()
        val scope = createDesktopProcessScope(dispatcher = Dispatchers.Default)
        val siblingStarted = CompletableDeferred<Unit>()
        val siblingCancelled = CompletableDeferred<Unit>()
        try {
            System.setErr(PrintStream(captured, true, Charsets.UTF_8))

            scope.launch {
                siblingStarted.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    siblingCancelled.complete(Unit)
                }
            }
            siblingStarted.await()

            val failingJob = scope.launch {
                throw IllegalStateException("stderr boom in desktop processScope")
            }
            failingJob.join()

            val outputAfterFailure = captured.toString(Charsets.UTF_8)
            assertTrue(
                outputAfterFailure.contains("stderr boom in desktop processScope"),
                "Default handler must report uncaught failure to System.err; got: $outputAfterFailure",
            )
            assertFalse(siblingCancelled.isCompleted, "Sibling coroutine must stay active on SupervisorJob scope.")

            scope.cancel()
            siblingCancelled.await()
            val outputAfterCancel = captured.toString(Charsets.UTF_8)
            assertEquals(
                outputAfterFailure,
                outputAfterCancel,
                "CancellationException from scope.cancel() must not write to System.err.",
            )
        } finally {
            scope.cancel()
            System.setErr(originalErr)
        }
    }
}
