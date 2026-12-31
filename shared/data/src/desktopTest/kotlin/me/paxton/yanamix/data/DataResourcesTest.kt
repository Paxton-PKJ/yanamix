package me.paxton.yanamix.data

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel

class DataResourcesTest {
    @Test
    fun oneDriverIsClosedOnlyAfterAllWorkersFinishTheirCleanup() = runBlocking {
        val resources = DataResources()
        val delegate = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val entered = CompletableDeferred<Unit>()
        val cleaned = CompletableDeferred<Unit>()
        var creates = 0
        var closes = 0
        val driver = object : SqlDriver by delegate {
            override fun close() {
                assertTrue(cleaned.isCompleted, "Worker SQL cleanup must precede driver close")
                closes++
                delegate.close()
            }
        }
        try {
            assertSame(driver, resources.driver { creates++; driver })
            assertSame(driver, resources.driver { error("A second driver must never be created") })
            resources.scope.launch {
                try {
                    entered.complete(Unit)
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        driver.execute(null, "CREATE TABLE cleanup (id INTEGER)", 0).value
                        cleaned.complete(Unit)
                    }
                }
            }
            entered.await()
            resources.close()
            resources.close()
            assertEquals(1, creates)
            assertEquals(1, closes)
        } finally {
            resources.close()
        }
    }

    @Test
    fun uncaughtFailureOnScopeIsLoggedWithoutCancellingSiblingWorkers() = runBlocking {
        val logged = CopyOnWriteArrayList<Triple<LogLevel, String, Throwable?>>()
        val failureLogged = CompletableDeferred<Unit>()
        val logger = object : AppLogger {
            override fun log(
                level: LogLevel,
                tag: String,
                message: String,
                cause: Throwable?,
                context: LogContext?,
            ) {
                logged += Triple(level, tag, cause)
                if (level == LogLevel.Error && tag == "DataResources") {
                    failureLogged.complete(Unit)
                }
            }
        }
        val resources = DataResources(logger = logger)
        val siblingEntered = CompletableDeferred<Unit>()
        val siblingProceed = CompletableDeferred<Unit>()
        val siblingCompleted = CompletableDeferred<Unit>()
        try {
            val siblingJob = resources.scope.launch {
                siblingEntered.complete(Unit)
                siblingProceed.await()
                siblingCompleted.complete(Unit)
            }
            siblingEntered.await()

            val failingJob = resources.scope.launch {
                throw IllegalStateException("background worker failure")
            }
            failingJob.join()
            failureLogged.await()

            assertTrue(siblingJob.isActive, "Uncaught failure in one worker must not cancel sibling workers.")
            assertTrue(
                logged.any { (level, tag, cause) ->
                    level == LogLevel.Error &&
                        tag == "DataResources" &&
                        cause is IllegalStateException &&
                        cause.message == "background worker failure"
                },
                "Uncaught coroutine failure must be logged through AppLogger.",
            )

            siblingProceed.complete(Unit)
            siblingCompleted.await()

            val errorCountBeforeClose = logged.count { it.first == LogLevel.Error }
            val cancelledWorkerStarted = CompletableDeferred<Unit>()
            resources.scope.launch {
                cancelledWorkerStarted.complete(Unit)
                awaitCancellation()
            }
            cancelledWorkerStarted.await()

            resources.close()
            assertEquals(
                errorCountBeforeClose,
                logged.count { it.first == LogLevel.Error },
                "CancellationException during close() must not be logged as an error.",
            )
            assertFalse(logged.any { it.third is CancellationException })
        } finally {
            resources.close()
        }
    }
}
