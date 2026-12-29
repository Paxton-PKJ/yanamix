package me.paxton.yanamix.data.cache

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel

class DesktopSharedGcRootsConnectionTest {
    private companion object {
        const val CREATE = "CREATE TEMP TABLE Ct5bRoots (media_id TEXT NOT NULL PRIMARY KEY) WITHOUT ROWID"
        const val DROP = "DROP TABLE temp.Ct5bRoots"
        const val TEMP_COUNT = "SELECT count(*) FROM sqlite_temp_master WHERE name='Ct5bRoots'"
        const val DELETE_ORPHANS = "DELETE FROM Ct5bProbe WHERE media_id NOT IN (SELECT media_id FROM temp.Ct5bRoots)"
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
        }
    }

    private inner class Fixture : AutoCloseable {
        val directory: Path = createTempDirectory("ct5b-contract-")
        val driver: SqlDriver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), logger)
        val cache = YanamixCache(driver)
        init {
            assertIs<SerializedWriteSqliteDriver>(driver)
            // Test-only persistent table, not part of application schema/migrations.
            driver.exec("CREATE TABLE Ct5bProbe (media_id TEXT NOT NULL PRIMARY KEY)")
            cache.transaction {
                driver.exec("INSERT INTO Ct5bProbe(media_id) VALUES (?)", "keep")
                driver.exec("INSERT INTO Ct5bProbe(media_id) VALUES (?)", "orphan")
            }
            println("CT5B_TEST_DATABASE=${directory.toAbsolutePath()}")
        }
        override fun close() = driver.close()
    }

    private class RecordingDriver(
        private val delegate: SqlDriver,
        private val dropFailure: Throwable? = null,
    ) : SqlDriver by delegate {
        val statements = mutableListOf<String>()
        override fun execute(
            identifier: Int?, sql: String, parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            statements += sql
            if (sql == DROP && dropFailure != null) throw dropFailure
            return delegate.execute(identifier, sql, parameters, binders)
        }
    }

    private fun SqlDriver.exec(sql: String, vararg values: String) {
        execute(null, sql, values.size) {
            values.forEachIndexed { index, value -> bindString(index, value) }
        }.value
    }

    private fun SqlDriver.number(sql: String): Long = executeQuery(
        identifier = null, sql = sql,
        mapper = { cursor ->
            check(cursor.next().value) { "Expected a scalar row: $sql" }
            QueryResult.Value(requireNotNull(cursor.getLong(0)))
        }, parameters = 0, binders = null,
    ).value

    private fun SqlDriver.root(): String = executeQuery(
        identifier = null, sql = "SELECT media_id FROM temp.Ct5bRoots",
        mapper = { cursor ->
            check(cursor.next().value)
            val value = requireNotNull(cursor.getString(0))
            check(!cursor.next().value) { "Expected exactly one root" }
            QueryResult.Value(value)
        }, parameters = 0, binders = null,
    ).value

    // This helper deliberately opens no transaction and catches no business error.
    // A failure MUST propagate through the owning SQLDelight transaction.
    // No DROP in finally: normal DROP errors must not replace an earlier body error.
    private fun <T> withRoots(driver: SqlDriver, root: String = "keep", body: () -> T): T {
        check(driver.currentTransaction() != null) { "CT5b requires an existing transaction" }
        driver.exec(CREATE)
        driver.exec("INSERT INTO temp.Ct5bRoots(media_id) VALUES (?)", root)
        val result = body()
        driver.exec(DROP)
        return result
    }

    @Test
    fun standaloneTempCreationIsNotVisibleToTheNextStandaloneStatement() = Fixture().use { f ->
        f.driver.exec(CREATE)
        // A standalone statement closes its business connection; the anchor is not that connection.
        assertEquals(0L, f.driver.number(TEMP_COUNT))
        assertEquals(2L, f.driver.number("SELECT count(*) FROM Ct5bProbe"))
    }

    @Test
    fun helperRejectsMissingTransactionBeforeExecutingAnySql() = Fixture().use { f ->
        val recorder = RecordingDriver(f.driver)
        assertFailsWith<IllegalStateException> { withRoots(recorder) { error("Must not execute") } }
        assertTrue(recorder.statements.isEmpty())
        assertEquals(0L, f.driver.number(TEMP_COUNT))
    }

    @Test
    fun tempRootIsVisibleInsideTransactionAndDeletionCommits() = Fixture().use { f ->
        f.cache.transaction {
            val result = withRoots(f.driver) {
                assertEquals("keep", f.driver.root())
                f.driver.exec(DELETE_ORPHANS)
                assertEquals(1L, f.driver.number("SELECT count(*) FROM Ct5bProbe"))
                "body-result"
            }
            assertEquals("body-result", result)
            assertEquals(0L, f.driver.number(TEMP_COUNT))
        }
        assertEquals(1L, f.driver.number("SELECT count(*) FROM Ct5bProbe WHERE media_id='keep'"))
        assertEquals(0L, f.driver.number("SELECT count(*) FROM Ct5bProbe WHERE media_id='orphan'"))
        assertEquals(0L, f.driver.number(TEMP_COUNT))
    }

    @Test
    fun sequentialCallsInsideOneOuterTransactionDoNotRetainEarlierRoots() = Fixture().use { f ->
        f.cache.transaction {
            withRoots(f.driver, "first") { assertEquals("first", f.driver.root()) }
            assertEquals(0L, f.driver.number(TEMP_COUNT))
            withRoots(f.driver, "second") { assertEquals("second", f.driver.root()) }
            assertEquals(0L, f.driver.number(TEMP_COUNT))
        }
    }

    @Test
    fun nestedSqlDelightTransactionUsesTheOuterTempNamespace() = Fixture().use { f ->
        f.cache.transaction {
            withRoots(f.driver) {
                f.cache.transaction { assertEquals("keep", f.driver.root()) }
                assertEquals("keep", f.driver.root())
            }
            assertEquals(0L, f.driver.number(TEMP_COUNT))
        }
    }

    @Test
    fun bodyFailureRollsBackDeletionAndDoesNotAttemptDrop() = Fixture().use { f ->
        val marker = IllegalStateException("body-marker")
        val recorder = RecordingDriver(f.driver)
        val caught = assertFailsWith<IllegalStateException> {
            f.cache.transaction {
                withRoots(recorder) {
                    recorder.exec(DELETE_ORPHANS)
                    throw marker
                }
            }
        }
        assertSame(marker, caught)
        assertEquals(0, recorder.statements.count { it == DROP })
        assertEquals(2L, f.driver.number("SELECT count(*) FROM Ct5bProbe"))
        assertEquals(0L, f.driver.number(TEMP_COUNT))
        f.cache.transaction { withRoots(f.driver) { assertEquals("keep", f.driver.root()) } }
    }

    @Test
    fun cancellationRollsBackDeletionAndLeavesNextTransactionUsable() = Fixture().use { f ->
        val marker = CancellationException("cancel-marker")
        val caught = assertFailsWith<CancellationException> {
            f.cache.transaction {
                withRoots(f.driver) {
                    f.driver.exec(DELETE_ORPHANS)
                    throw marker
                }
            }
        }
        assertSame(marker, caught)
        assertEquals(2L, f.driver.number("SELECT count(*) FROM Ct5bProbe"))
        assertEquals(0L, f.driver.number(TEMP_COUNT))
        f.cache.transaction { withRoots(f.driver) { assertEquals("keep", f.driver.root()) } }
    }

    @Test
    fun dropFailureRollsBackDeletionAndPreservesTheDropError() = Fixture().use { f ->
        val marker = IllegalStateException("drop-marker")
        val recorder = RecordingDriver(f.driver, marker)
        val caught = assertFailsWith<IllegalStateException> {
            f.cache.transaction { withRoots(recorder) { recorder.exec(DELETE_ORPHANS) } }
        }
        assertSame(marker, caught)
        assertEquals(1, recorder.statements.count { it == DROP })
        assertEquals(2L, f.driver.number("SELECT count(*) FROM Ct5bProbe"))
        assertEquals(0L, f.driver.number(TEMP_COUNT))
        f.cache.transaction { withRoots(f.driver) { assertEquals("keep", f.driver.root()) } }
    }

    @Test
    fun failureAfterSuccessfulDropStillRollsBackTheOuterTransaction() = Fixture().use { f ->
        val marker = IllegalStateException("after-drop-marker")
        val caught = assertFailsWith<IllegalStateException> {
            f.cache.transaction {
                withRoots(f.driver) { f.driver.exec(DELETE_ORPHANS) }
                assertEquals(0L, f.driver.number(TEMP_COUNT))
                throw marker
            }
        }
        assertSame(marker, caught)
        assertEquals(2L, f.driver.number("SELECT count(*) FROM Ct5bProbe"))
        assertEquals(0L, f.driver.number(TEMP_COUNT))
    }

    @Test
    fun catchingBodyFailureInsideOwnerTransactionDoesNotMagicallyCleanTempState() = Fixture().use { f ->
        val marker = IllegalStateException("must-propagate-marker")
        val caught = assertFailsWith<IllegalStateException> {
            f.cache.transaction {
                try {
                    withRoots(f.driver) { throw marker }
                } catch (error: IllegalStateException) {
                    assertSame(marker, error)
                    // Deliberately proves a restriction, not a recovery policy.
                    assertEquals(1L, f.driver.number(TEMP_COUNT))
                    throw error
                }
            }
        }
        assertSame(marker, caught)
        assertEquals(0L, f.driver.number(TEMP_COUNT))
    }

    @Test
    fun anotherDriverCannotSeeOrCollideWithTheFirstDriversTempTable() = Fixture().use { f ->
        val other = createDesktopCacheDriver(f.directory.toAbsolutePath().toString(), logger)
        try {
            f.cache.transaction {
                withRoots(f.driver, "first-driver") {
                    assertEquals("first-driver", f.driver.root())
                    assertEquals(0L, other.number(TEMP_COUNT))
                }
            }
            YanamixCache(other).transaction {
                withRoots(other, "second-driver") { assertEquals("second-driver", other.root()) }
            }
            assertEquals(0L, other.number(TEMP_COUNT))
        } finally {
            other.close()
        }
    }
}
