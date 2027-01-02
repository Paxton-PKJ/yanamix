package me.paxton.yanamix

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel

class DesktopProcessScopeTest {
    private data class CapturedLog(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
    )

    private class RecordingAppLogger : AppLogger {
        val records = CopyOnWriteArrayList<CapturedLog>()
        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            records += CapturedLog(level, tag, message, cause)
        }
    }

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
    fun defaultHandlerReportsUncaughtFailureToAppLoggerAndIgnoresCancellation() = runBlocking {
        val lateBound = LateBoundAppLogger()
        val recorder = RecordingAppLogger()
        val scope = createDesktopProcessScope(dispatcher = Dispatchers.Default, logger = lateBound)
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

            // Emit an uncaught failure BEFORE Koin binds the real AppLogger to verify pre-bind buffering.
            val failingJob = scope.launch {
                throw IllegalStateException("early boom in desktop processScope")
            }
            failingJob.join()

            lateBound.bind(recorder)

            assertEquals(1, recorder.records.size, "Pre-bind failure must replay to AppLogger on bind")
            val record = recorder.records.single()
            assertEquals(LogLevel.Error, record.level)
            assertEquals("DesktopProcessScope", record.tag)
            assertTrue(record.message.contains("early boom in desktop processScope"))
            assertIs<IllegalStateException>(record.cause)
            assertFalse(siblingCancelled.isCompleted, "Sibling coroutine must stay active on SupervisorJob scope.")

            scope.cancel()
            siblingCancelled.await()
            assertEquals(
                1,
                recorder.records.size,
                "CancellationException from scope.cancel() must not log an error to AppLogger.",
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun routesUncaughtFailureToAppLoggerAndCrashReporterWhenAvailable() = runBlocking {
        val logged = CopyOnWriteArrayList<Triple<LogLevel, String, Throwable?>>()
        val recorded = CopyOnWriteArrayList<Pair<Throwable, Map<String, String>>>()
        val logger = object : AppLogger {
            override fun log(
                level: LogLevel,
                tag: String,
                message: String,
                cause: Throwable?,
                context: LogContext?,
            ) {
                logged += Triple(level, message, cause)
            }
        }
        val crashReporter = object : CrashReporter {
            override fun record(error: Throwable, context: Map<String, String>) {
                recorded += error to context
            }
        }
        val scope = createDesktopProcessScope(
            dispatcher = Dispatchers.Default,
            loggerProvider = { logger },
            crashReporterProvider = { crashReporter },
        )
        try {
            val boom = IllegalStateException("di-routed-failure")
            val failingJob = scope.launch { throw boom }
            failingJob.join()

            assertEquals(1, logged.size)
            assertEquals(LogLevel.Error, logged.single().first)
            assertTrue("di-routed-failure" in logged.single().second)
            assertSame(boom, logged.single().third)

            assertEquals(1, recorded.size)
            assertSame(boom, recorded.single().first)
            assertEquals("desktop_process_scope", recorded.single().second["source"])

            val cancelJob = scope.launch { throw CancellationException("normal-cancel") }
            cancelJob.join()
            assertEquals(1, logged.size)
            assertEquals(1, recorded.size)
        } finally {
            scope.cancel()
        }
    }
}
