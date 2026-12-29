package me.paxton.yanamix.data

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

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
}
