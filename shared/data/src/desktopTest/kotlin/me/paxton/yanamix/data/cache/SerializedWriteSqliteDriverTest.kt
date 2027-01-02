package me.paxton.yanamix.data.cache

import app.cash.sqldelight.Query
import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.Properties
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.InMemoryLogStorage
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.StorageBackedLogger
import me.paxton.yanamix.platform.api.logging.currentRequestId
import me.paxton.yanamix.platform.api.logging.currentTraceId
import me.paxton.yanamix.platform.api.logging.withTraceContext

/**
 * `SerializedWriteSqliteDriver` 的驱动契约测试（ADR-0073）。
 *
 * 覆盖面按工单 §4 的 T1–T21 组织，方法名前的 `tN` 即编号；T14 在 `DesktopCacheMigrationTest`。
 * 三条纪律：
 * 1. 全部用**真实临时文件数据库**，不用内存库替代并发验证（内存库每连接一个独立数据库，语义不等价）。
 * 2. 事务一律经 `TransacterImpl`（`ProbeTransacter` / `YanamixCache`），不测裸 JDBC。
 * 3. 时序一律用门闩、探针与已知状态，不用 sleep/delay 制造交错；所有等待上限只把卡死转成可诊断失败。
 */
class SerializedWriteSqliteDriverTest {
    // ---------- T1：同一驱动上的读后写事务与事务外写 ----------

    /**
     * T1：读后写事务与同驱动自动提交写并发，两者都成功且数据都在。
     * 骨架（延迟 BEGIN + 无应用级写锁）上事务外写会在事务持 SHARED 期间取得 RESERVED，
     * 使事务的写升级被 SQLITE_BUSY 拒绝——本用例因此为红。
     */
    @Test
    fun t1SameDriverTransactionAndAutocommitWriteBothSucceed() {
        val harness = DriverHarness.create("t1")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            val transactionInside = CountDownLatch(1)
            val releaseTransaction = CountDownLatch(1)
            val autocommitReachedSqlite = CountDownLatch(1)
            harness.beforeStatement = { sql ->
                if (sql.contains("from-autocommit")) autocommitReachedSqlite.countDown()
            }
            val transactionExecutor = namedDaemonExecutor("db1-t1-transaction")
            val autocommitExecutor = namedDaemonExecutor("db1-t1-autocommit")
            try {
                val transaction = transactionExecutor.submit(Callable {
                    transacter.transaction {
                        transacter.count()
                        transactionInside.countDown()
                        check(releaseTransaction.await(30, TimeUnit.SECONDS)) { "T1 事务未被放行" }
                        transacter.insert("from-transaction")
                    }
                })
                assertTrue(transactionInside.await(30, TimeUnit.SECONDS), "事务必须已开始")

                val autocommit = autocommitExecutor.submit(Callable {
                    harness.driver.execute(
                        null,
                        "INSERT INTO $PROBE_TABLE(value) VALUES ('from-autocommit')",
                        0,
                        null,
                    )
                })
                assertFalse(
                    autocommitReachedSqlite.await(300, TimeUnit.MILLISECONDS),
                    "事务未结束前，同驱动的事务外写不得越过应用级写锁触达 SQLite",
                )

                releaseTransaction.countDown()
                transaction.get(30, TimeUnit.SECONDS)
                autocommit.get(30, TimeUnit.SECONDS)
                assertEquals(setOf("from-transaction", "from-autocommit"), harness.probeValues().toSet())
            } finally {
                releaseTransaction.countDown()
                transactionExecutor.shutdownNow()
                autocommitExecutor.shutdownNow()
            }
        } finally {
            harness.close()
        }
    }

    // ---------- T2：IMMEDIATE 阻止读后写升级冲突 ----------

    /**
     * T2：读后写事务与外部写者并发。事务在 BEGIN 处就持有写锁，外部写者的 `BEGIN IMMEDIATE`
     * 必须被拒绝；骨架的延迟 BEGIN 下外部写者能拿到 RESERVED（本用例红）。
     */
    @Test
    fun t2TransactionBeginTakesWriteLockSoExternalWriterIsRejected() {
        val harness = DriverHarness.create("t2", properties = testProperties(busyTimeoutMs = 150))
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            val transactionInside = CountDownLatch(1)
            val releaseTransaction = CountDownLatch(1)
            val executor = namedDaemonExecutor("db1-t2-transaction")
            try {
                val transaction = executor.submit(Callable {
                    transacter.transaction {
                        transacter.count()
                        transactionInside.countDown()
                        check(releaseTransaction.await(30, TimeUnit.SECONDS)) { "T2 事务未被放行" }
                        harness.driver.execute(
                            null,
                            "INSERT INTO $PROBE_TABLE(value) VALUES ('from-transaction')",
                            0,
                            null,
                        )
                    }
                })
                assertTrue(transactionInside.await(30, TimeUnit.SECONDS), "事务必须已开始")

                val externalFailure = assertFailsWith<SQLException>("外部写者必须被 IMMEDIATE 挡住") {
                    DriverManager.getConnection(harness.jdbcUrl, externalProperties()).use { external ->
                        external.prepareStatement("BEGIN IMMEDIATE TRANSACTION").use { it.execute() }
                    }
                }
                assertTrue(
                    externalFailure.message.orEmpty().contains("SQLITE_BUSY"),
                    "外部写者应拿到 BUSY，实际：${externalFailure.message}",
                )

                releaseTransaction.countDown()
                transaction.get(30, TimeUnit.SECONDS)
                assertEquals(listOf("from-transaction"), harness.probeValues())
            } finally {
                releaseTransaction.countDown()
                executor.shutdownNow()
            }
        } finally {
            harness.close()
        }
    }

    // ---------- T3：打开的事务阻挡事务外写入 ----------

    /**
     * T3：事务持有期间事务外写入必须等驱动锁，事务结束后成功——而不是等 SQLite 的 busy timeout 后失败。
     * 库的 busy_timeout 压到 30ms：若写入没有经过驱动排队，它会直接 BUSY 失败。
     */
    @Test
    fun t3OpenTransactionBlocksStandaloneWriteUntilItCommits() {
        val harness = DriverHarness.create("t3", properties = testProperties(busyTimeoutMs = 30))
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            val transactionInside = CountDownLatch(1)
            val releaseTransaction = CountDownLatch(1)
            val standaloneReachedSqlite = CountDownLatch(1)
            harness.beforeStatement = { sql ->
                if (sql.contains("standalone")) standaloneReachedSqlite.countDown()
            }
            val transactionExecutor = namedDaemonExecutor("db1-t3-transaction")
            val standaloneExecutor = namedDaemonExecutor("db1-t3-standalone")
            try {
                val transaction = transactionExecutor.submit(Callable {
                    transacter.transaction {
                        transacter.insert("transaction")
                        transactionInside.countDown()
                        check(releaseTransaction.await(30, TimeUnit.SECONDS)) { "T3 事务未被放行" }
                    }
                })
                assertTrue(transactionInside.await(30, TimeUnit.SECONDS), "事务必须已开始")

                val standalone = standaloneExecutor.submit(Callable {
                    harness.driver.execute(
                        null,
                        "INSERT INTO $PROBE_TABLE(value) VALUES ('standalone')",
                        0,
                        null,
                    )
                })
                assertFalse(
                    standaloneReachedSqlite.await(300, TimeUnit.MILLISECONDS),
                    "事务持有期间事务外写不得触达 SQLite",
                )

                releaseTransaction.countDown()
                transaction.get(30, TimeUnit.SECONDS)
                // 关键断言：不是 busy timeout 失败，而是等锁后成功。
                standalone.get(30, TimeUnit.SECONDS)
                assertEquals(setOf("transaction", "standalone"), harness.probeValues().toSet())
            } finally {
                releaseTransaction.countDown()
                transactionExecutor.shutdownNow()
                standaloneExecutor.shutdownNow()
            }
        } finally {
            harness.close()
        }
    }

    // ---------- T4：打开的事务阻挡另一事务 ----------

    /** T4：另一事务在**入口**就被挡住（BEGIN 之前），而不是在执行语句时被 SQLite 拒绝。 */
    @Test
    fun t4OpenTransactionBlocksAnotherTransactionAtItsEntry() {
        val harness = DriverHarness.create("t4", properties = testProperties(busyTimeoutMs = 30))
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            val firstInside = CountDownLatch(1)
            val releaseFirst = CountDownLatch(1)
            val secondReachedSqlite = CountDownLatch(1)
            harness.beforeStatement = { sql ->
                if (sql.contains("'second'")) secondReachedSqlite.countDown()
            }
            val firstExecutor = namedDaemonExecutor("db1-t4-first")
            val secondExecutor = namedDaemonExecutor("db1-t4-second")
            try {
                val first = firstExecutor.submit(Callable {
                    transacter.transaction {
                        harness.driver.execute(null, "INSERT INTO $PROBE_TABLE(value) VALUES ('first')", 0, null)
                        firstInside.countDown()
                        check(releaseFirst.await(30, TimeUnit.SECONDS)) { "T4 事务未被放行" }
                    }
                })
                assertTrue(firstInside.await(30, TimeUnit.SECONDS), "第一个事务必须已开始")

                val second = secondExecutor.submit(Callable {
                    transacter.transaction {
                        harness.driver.execute(null, "INSERT INTO $PROBE_TABLE(value) VALUES ('second')", 0, null)
                    }
                })
                assertFalse(
                    secondReachedSqlite.await(300, TimeUnit.MILLISECONDS),
                    "第二个事务不得越过应用级写锁执行任何语句",
                )

                releaseFirst.countDown()
                first.get(30, TimeUnit.SECONDS)
                second.get(30, TimeUnit.SECONDS)
                assertEquals(setOf("first", "second"), harness.probeValues().toSet())
            } finally {
                releaseFirst.countDown()
                firstExecutor.shutdownNow()
                secondExecutor.shutdownNow()
            }
        } finally {
            harness.close()
        }
    }

    // ---------- T5：提交失败（延迟外键）后的状态复位 ----------

    /** T5：延迟外键让 COMMIT 真实失败；原约束异常保留，状态复位、连接关闭，后续写入恢复。 */
    @Test
    fun t5DeferredForeignKeyCommitFailureKeepsConstraintErrorAndRestoresWriting() {
        val harness = DriverHarness.create(
            "t5",
            properties = testProperties(busyTimeoutMs = 150, foreignKeys = true),
        )
        try {
            harness.createProbeSchema()
            harness.driver.executeSql("CREATE TABLE parent(id INTEGER PRIMARY KEY)")
            harness.driver.executeSql(
                "CREATE TABLE child(id INTEGER PRIMARY KEY, pid INTEGER REFERENCES parent(id) " +
                    "DEFERRABLE INITIALLY DEFERRED)",
            )
            val transacter = ProbeTransacter(harness.driver)

            val failure = assertFailsWith<SQLException> {
                transacter.transaction {
                    harness.driver.execute(null, "INSERT INTO child(pid) VALUES (999)", 0, null)
                }
            }
            assertTrue(
                failure.message.orEmpty().contains("FOREIGN KEY"),
                "提交失败必须报出真实约束异常，实际：${failure.message}",
            )

            // 连接确已关闭（关闭成功路径的唯一可靠断言）。
            assertTrue(harness.realConnections.last().isClosed, "提交失败后连接必须已关闭")

            // 状态复位：同一线程的后续写入必须真的落库。
            transacter.insert("after-commit-failure")
            assertEquals(listOf("after-commit-failure"), harness.probeValues())

            // 其它线程同样恢复。
            val other = namedDaemonExecutor("db1-t5-other")
            try {
                other.submit(Callable {
                    harness.driver.execute(
                        null,
                        "INSERT INTO $PROBE_TABLE(value) VALUES ('other-thread')",
                        0,
                        null,
                    )
                }).get(30, TimeUnit.SECONDS)
            } finally {
                other.shutdownNow()
            }
            assertEquals(setOf("after-commit-failure", "other-thread"), harness.probeValues().toSet())
        } finally {
            harness.close()
        }
    }

    // ---------- T6：长读阻挡 COMMIT ----------

    /** T6：外部长读让 COMMIT 真实报 BUSY；失败事务的数据不可见，读者释放后读写恢复。 */
    @Test
    fun t6LongExternalReaderMakesCommitFailThenWritingResumes() {
        val harness = DriverHarness.create("t6", properties = testProperties(busyTimeoutMs = 150))
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            val reader = DriverManager.getConnection(harness.jdbcUrl, externalProperties())
            try {
                reader.prepareStatement("BEGIN TRANSACTION").use { it.execute() }
                reader.prepareStatement("SELECT COUNT(*) FROM $PROBE_TABLE").use { statement ->
                    statement.executeQuery().use { it.next() }
                }

                val failure = assertFailsWith<SQLException> {
                    transacter.transaction { transacter.insert("blocked-by-reader") }
                }
                assertTrue(
                    failure.message.orEmpty().contains("locked"),
                    "读者阻挡时提交必须报 BUSY，实际：${failure.message}",
                )

                // 失败事务的数据不可见（读者仍在读事务内，读得到旧快照）。
                assertEquals(emptyList(), harness.probeValues())
            } finally {
                reader.prepareStatement("ROLLBACK TRANSACTION").use { it.execute() }
                reader.close()
            }

            transacter.insert("after-reader-release")
            assertEquals(listOf("after-reader-release"), harness.probeValues())

            // 另一线程也必须能立刻拿到写锁：提交失败路径释放写锁不能只在「同线程可重入」下看起来正常
            // （同线程复取同一把 ReentrantLock 永远成功，观察不到泄漏）。
            val other = namedDaemonExecutor("db1-t6-other")
            try {
                other.submit(Callable {
                    harness.driver.execute(
                        null,
                        "INSERT INTO $PROBE_TABLE(value) VALUES ('other-thread')",
                        0,
                        null,
                    )
                }).get(30, TimeUnit.SECONDS)
            } finally {
                other.shutdownNow()
            }
            assertEquals(setOf("after-reader-release", "other-thread"), harness.probeValues().toSet())
        } finally {
            harness.close()
        }
    }

    // ---------- T7：回滚失败不覆盖事务体异常 ----------

    /** T7：事务体先手动结束底层事务再抛异常，使驱动回滚失败；原异常保留，资源与锁都得到清理。 */
    @Test
    fun t7RollbackFailureKeepsBodyExceptionAndReleasesResources() {
        val harness = DriverHarness.create("t7")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)

            val failure = assertFailsWith<IllegalStateException> {
                transacter.transaction {
                    harness.driver.execute(
                        null,
                        "INSERT INTO $PROBE_TABLE(value) VALUES ('committed-early')",
                        0,
                        null,
                    )
                    // 手动结束底层事务：之后的 ROLLBACK TRANSACTION 必然失败。
                    harness.driver.execute(null, "END TRANSACTION", 0, null)
                    error("original body failure")
                }
            }
            assertEquals("original body failure", failure.message, "事务体异常不得被回滚异常顶替")

            val rollbackLogs = harness.logger.phase("rollback")
            assertTrue(rollbackLogs.isNotEmpty(), "回滚失败必须有日志证据")
            assertTrue(rollbackLogs.any { it.level == LogLevel.Error }, "回滚失败必须记 Error")

            assertTrue(harness.realConnections.last().isClosed, "回滚失败后仍必须尝试关闭并确认关闭")

            // 写锁必须已释放：另一线程能立即写入。
            val other = namedDaemonExecutor("db1-t7-other")
            try {
                other.submit(Callable { transacter.insert("after-rollback-failure") }).get(30, TimeUnit.SECONDS)
            } finally {
                other.shutdownNow()
            }
            assertEquals(listOf("committed-early", "after-rollback-failure"), harness.probeValues())
        } finally {
            harness.close()
        }
    }

    // ---------- T8：BEGIN 失败 ----------

    /** T8：外部连接持写锁导致 BEGIN 失败；原异常保留、状态复位、锁与引用清理，外部释放后写入恢复。 */
    @Test
    fun t8ExternalWriteLockFailsBeginAndStateIsRestored() {
        val harness = DriverHarness.create("t8", properties = testProperties(busyTimeoutMs = 150))
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            val blocker = DriverManager.getConnection(harness.jdbcUrl, externalProperties())
            try {
                blocker.prepareStatement("BEGIN IMMEDIATE TRANSACTION").use { it.execute() }

                val failure = assertFailsWith<SQLException> {
                    transacter.transaction {
                        harness.driver.execute(
                            null,
                            "INSERT INTO $PROBE_TABLE(value) VALUES ('never-executed')",
                            0,
                            null,
                        )
                    }
                }
                assertTrue(
                    failure.message.orEmpty().contains("SQLITE_BUSY"),
                    "BEGIN 必须因外部写锁失败，实际：${failure.message}",
                )
                assertTrue(
                    harness.statements.none { it.contains("never-executed") },
                    "BEGIN 失败时事务体不得执行任何语句",
                )
                assertTrue(
                    harness.logger.phase("begin").any { it.level == LogLevel.Warning },
                    "BEGIN 失败必须留 Warning",
                )
            } finally {
                blocker.prepareStatement("ROLLBACK TRANSACTION").use { it.execute() }
                blocker.close()
            }

            transacter.insert("after-begin-failure")
            assertEquals(listOf("after-begin-failure"), harness.probeValues())

            // 写锁已释放：另一线程不会被残留加锁挡住。
            val other = namedDaemonExecutor("db1-t8-other")
            try {
                other.submit(Callable {
                    harness.driver.execute(
                        null,
                        "INSERT INTO $PROBE_TABLE(value) VALUES ('other-thread')",
                        0,
                        null,
                    )
                }).get(30, TimeUnit.SECONDS)
            } finally {
                other.shutdownNow()
            }
            assertEquals(setOf("after-begin-failure", "other-thread"), harness.probeValues().toSet())
        } finally {
            harness.close()
        }
    }

    // ---------- T9：嵌套事务 ----------

    /** T9a：嵌套事务只完成一次最外层提交，全程复用同一个连接。 */
    @Test
    fun t9aNestedTransactionCommitsBothLevelsOnOneConnection() {
        val harness = DriverHarness.create("t9a")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            val connectionsBefore = harness.createdConnections.get()

            transacter.transaction {
                harness.driver.execute(null, "INSERT INTO $PROBE_TABLE(value) VALUES ('outer')", 0, null)
                transacter.transaction {
                    harness.driver.execute(null, "INSERT INTO $PROBE_TABLE(value) VALUES ('inner')", 0, null)
                }
            }

            assertEquals(setOf("outer", "inner"), harness.probeValues().toSet())
            assertEquals(
                connectionsBefore + 1,
                harness.createdConnections.get(),
                "嵌套事务必须复用同一连接，不得在内层结束时关闭连接",
            )
        } finally {
            harness.close()
        }
    }

    /** T9b：内层失败时最外层整体回滚（SQLDelight 的 childrenSuccessful 语义），连接同样只开一个。 */
    @Test
    fun t9bInnerTransactionFailureRollsBackTheWholeOutermostTransaction() {
        val harness = DriverHarness.create("t9b")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            val connectionsBefore = harness.createdConnections.get()

            transacter.transaction {
                harness.driver.execute(null, "INSERT INTO $PROBE_TABLE(value) VALUES ('outer')", 0, null)
                runCatching {
                    transacter.transaction {
                        harness.driver.execute(null, "INSERT INTO $PROBE_TABLE(value) VALUES ('inner')", 0, null)
                        error("inner failure")
                    }
                }
            }

            assertEquals(emptyList(), harness.probeValues(), "内层失败必须让最外层整体回滚")
            assertEquals(connectionsBefore + 1, harness.createdConnections.get())
        } finally {
            harness.close()
        }
    }

    // ---------- T10：监听与查询 Flow ----------

    /** T10：新驱动上的 SQLDelight 查询 Flow 在写入后重新发射。 */
    @Test
    fun t10QueryFlowReemitsAfterWriteThroughDriver() {
        val harness = DriverHarness.create("t10")
        try {
            val cache = YanamixCache(harness.driver)
            YanamixCache.Schema.create(harness.driver)
            val executor = namedDaemonExecutor("db1-t10-collector")
            val scope = CoroutineScope(Job() + executor.asCoroutineDispatcher())
            val emissions = CopyOnWriteArrayList<Long>()
            val firstEmission = CountDownLatch(1)
            val secondEmission = CountDownLatch(1)
            try {
                val job = scope.launch {
                    cache.cachedLibraryQueries.countAll()
                        .asFlow()
                        .mapToList(executor.asCoroutineDispatcher())
                        .collect { rows ->
                            emissions += rows.first()
                            firstEmission.countDown()
                            if (emissions.size > 1) secondEmission.countDown()
                        }
                }
                assertTrue(firstEmission.await(30, TimeUnit.SECONDS), "订阅必须立即收到首帧")
                assertEquals(listOf(0L), emissions.toList())

                cache.transaction {
                    cache.cachedLibraryQueries.insertOrReplace("t10-key", "s", "u", "l", "name", "Movie", 1L)
                }

                assertTrue(secondEmission.await(30, TimeUnit.SECONDS), "写入后查询必须重新发射")
                assertEquals(1L, emissions.last())
                job.cancel()
            } finally {
                scope.cancel()
                executor.shutdownNow()
            }
        } finally {
            harness.close()
        }
    }

    // ---------- T11：最外层事务结束后关闭连接 ----------

    /** T11：最外层正常提交与正常回滚后连接都被关闭，且不残留在打开它的线程上（后续操作必然新建连接）。 */
    @Test
    fun t11OutermostCommitAndRollbackCloseTheirConnections() {
        val harness = DriverHarness.create("t11")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)

            transacter.transaction { transacter.insert("committed") }
            assertTrue(harness.realConnections.last().isClosed, "正常提交后连接必须已关闭")
            val afterCommit = harness.createdConnections.get()
            transacter.insert("after-commit")
            assertEquals(
                afterCommit + 1,
                harness.createdConnections.get(),
                "提交后线程上不得残留连接引用，后续操作必须新建连接",
            )

            transacter.transaction {
                transacter.insert("rolled-back")
                rollback()
            }
            assertTrue(harness.realConnections.last().isClosed, "正常回滚后连接必须已关闭")
            val afterRollback = harness.createdConnections.get()
            transacter.insert("after-rollback")
            assertEquals(afterRollback + 1, harness.createdConnections.get())

            assertEquals(listOf("committed", "after-commit", "after-rollback"), harness.probeValues())
        } finally {
            harness.close()
        }
    }

    // ---------- T12：排队观测日志 ----------

    /** T12a：无竞争的受控用例不记排队日志。 */
    @Test
    fun t12aUncontendedWritesLogNoQueueObservation() {
        val harness = DriverHarness.create("t12a")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)

            transacter.transaction { transacter.insert("uncontended") }
            transacter.insert("standalone")

            assertEquals(
                emptyList(),
                harness.logger.entries.filter { it.level == LogLevel.Verbose },
                "无竞争时不得产生排队观测日志",
            )
        } finally {
            harness.close()
        }
    }

    /** T12b：有竞争时记录等待与持锁信息，字段为数字且口径是估算。 */
    @Test
    fun t12bContendedWriteLogsQueueObservation() {
        val harness = DriverHarness.create("t12b")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            val inside = CountDownLatch(1)
            val release = CountDownLatch(1)
            val holder = namedDaemonExecutor("db1-t12b-holder")
            val waiter = namedDaemonExecutor("db1-t12b-waiter")
            try {
                val holding = holder.submit(Callable {
                    transacter.transaction {
                        transacter.insert("holder")
                        inside.countDown()
                        check(release.await(30, TimeUnit.SECONDS)) { "T12b 持锁事务未被放行" }
                    }
                })
                assertTrue(inside.await(30, TimeUnit.SECONDS), "持锁事务必须已开始")

                val waiting = waiter.submit(Callable { transacter.insert("waiter") })
                assertFailsWith<TimeoutException> { waiting.get(200, TimeUnit.MILLISECONDS) }
                release.countDown()
                holding.get(30, TimeUnit.SECONDS)
                waiting.get(30, TimeUnit.SECONDS)

                val observations = harness.logger.entries.filter { it.level == LogLevel.Verbose }
                // DB.3 起不再只记一条：等待者记一条 waiter，而**持锁方释放前确有等待者**，也记一条 holder。
                // 本用例原封不动地保留 waiter 那一侧的全部断言（它才是 DB.1 的契约），另在 L2/L3 里
                // 单独覆盖角色划分与去重。
                assertEquals(
                    2,
                    observations.size,
                    "DB.3 后两侧各记一条：等待者 waiter + 释放前有等待者的 holder: " +
                        observations.map { "${it.message}|${it.context?.extras}" },
                )
                val observation = assertNotNull(
                    observations.singleOrNull {
                        it.context?.extras?.get(LogContext.EXTRA_DB_WRITE_ROLE) == DRIVER_ROLE_WAITER
                    },
                    "等待者必须记 waiter: " + observations.map { it.message },
                )
                assertEquals(DRIVER_LOG_TAG, observation.tag)
                val extras = assertNotNull(observation.context?.extras, "排队观测必须带 extras")
                val waitMs = assertNotNull(
                    extras[LogContext.EXTRA_DB_WRITE_WAIT_MS]?.toLongOrNull(),
                    "db.write.wait_ms 必须是数字：${extras[LogContext.EXTRA_DB_WRITE_WAIT_MS]}",
                )
                val holdMs = assertNotNull(
                    extras[LogContext.EXTRA_DB_WRITE_HOLD_MS]?.toLongOrNull(),
                    "db.write.hold_ms 必须是数字：${extras[LogContext.EXTRA_DB_WRITE_HOLD_MS]}",
                )
                assertTrue(waitMs >= 0 && holdMs >= 0, "耗时不得为负：wait=$waitMs hold=$holdMs")
                assertNotNull(
                    extras[LogContext.EXTRA_DB_WRITE_QUEUED]?.toIntOrNull(),
                    "db.write.queued 必须是数字：${extras[LogContext.EXTRA_DB_WRITE_QUEUED]}",
                )
                assertNotNull(
                    extras[LogContext.EXTRA_DB_WRITE_WAITING]?.toIntOrNull(),
                    "db.write.waiting 必须是数字：${extras[LogContext.EXTRA_DB_WRITE_WAITING]}",
                )
            } finally {
                release.countDown()
                holder.shutdownNow()
                waiter.shutdownNow()
            }
        } finally {
            harness.close()
        }
    }

    // ---------- L1–L6：持锁角色观测（DB.3，ADR-0073 §8） ----------

    /**
     * L1：无竞争的写入**不产生任何排队日志**，即使驱动现在为每次持锁都保存了计时起点。
     *
     * 与 T12a 同一断言，但目的不同：T12a 钉的是 DB.1 的「无竞争不记」，本用例钉的是 DB.3 加的
     * 「所有持锁区间都保存起点」（工单 §4.2）**没有**把保存状态变成必产日志。后半段再加一层：
     * 同一线程紧接着的第二次写入也不得继承上一次的观测状态。
     */
    @Test
    fun l1UncontendedWritesStaySilentAndDoNotInheritPreviousObservation() {
        val harness = DriverHarness.create("l1")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)

            transacter.transaction { transacter.insert("first") }
            transacter.insert("second")
            transacter.transaction { transacter.insert("third") }

            assertEquals(
                emptyList(),
                harness.logger.entries.filter { it.level == LogLevel.Verbose },
                "无竞争时不得产生排队观测日志——保存计时起点不等于必须记日志",
            )
            assertEquals(listOf("first", "second", "third"), harness.probeValues())
        } finally {
            harness.close()
        }
    }

    /**
     * L2：双写者竞争。A 先持锁，B 已确认进入同一把锁的等待队列，然后放行 A。
     *
     * 断言取自**操作完成之后**的日志集合，不依赖日志落盘顺序（日志在解锁后发出，顺序可能与锁顺序不同）。
     * A 从未等待过但确实挡住了 B ⇒ holder；B 等待过 ⇒ waiter。
     */
    @Test
    fun l2BlockedWaiterAndBlockingHolderEachLogOnceWithTheirOwnRole() {
        val harness = DriverHarness.create("l2")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            val inside = CountDownLatch(1)
            val release = CountDownLatch(1)
            val holder = namedDaemonExecutor("db3-l2-holder")
            try {
                val holding = holder.submit(Callable {
                    transacter.transaction {
                        transacter.insert("holder")
                        inside.countDown()
                        check(release.await(30, TimeUnit.SECONDS)) { "L2 持锁事务未被放行" }
                    }
                })
                assertTrue(inside.await(30, TimeUnit.SECONDS), "持锁事务必须已开始")

                val waiter = startWriterParkedOnWriteLock(harness, "db3-l2-waiter") {
                    transacter.insert("waiter")
                }
                release.countDown()
                holding.get(30, TimeUnit.SECONDS)
                waiter.join(30_000)
                assertFalse(waiter.isAlive, "等待者必须已完成")

                val observations = lockObservations(harness)
                assertEquals(
                    2,
                    observations.size,
                    "A 与 B 各恰一条角色记录: " + observations.map { "${it.role}|${it.entry.message}" },
                )
                val holderLog = assertNotNull(observations.singleOrNull { it.role == DRIVER_ROLE_HOLDER }, "A 必须记 holder")
                val waiterLog = assertNotNull(observations.singleOrNull { it.role == DRIVER_ROLE_WAITER }, "B 必须记 waiter")

                val holderExtras = assertNotNull(holderLog.entry.context?.extras)
                val waiterExtras = assertNotNull(waiterLog.entry.context?.extras)
                val waiting = assertNotNull(
                    holderExtras[LogContext.EXTRA_DB_WRITE_WAITING]?.toIntOrNull(),
                    "holder 的 db.write.waiting 必须是数字：${holderExtras[LogContext.EXTRA_DB_WRITE_WAITING]}",
                )
                assertTrue(waiting >= 1, "A 释放前至少已有一个等待者，实际 waiting=$waiting")
                assertNotNull(
                    holderExtras[LogContext.EXTRA_DB_WRITE_HOLD_MS]?.toLongOrNull(),
                    "holder 的 db.write.hold_ms 必须是数字：${holderExtras[LogContext.EXTRA_DB_WRITE_HOLD_MS]}",
                )

                // waiter 原有字段与文案一字不变（工单 §4.4）。
                assertNotNull(waiterExtras[LogContext.EXTRA_DB_WRITE_WAIT_MS]?.toLongOrNull())
                assertNotNull(waiterExtras[LogContext.EXTRA_DB_WRITE_QUEUED]?.toIntOrNull())
                assertNotNull(waiterExtras[LogContext.EXTRA_DB_WRITE_HOLD_MS]?.toLongOrNull())
                assertNotNull(waiterExtras[LogContext.EXTRA_DB_WRITE_WAITING]?.toIntOrNull())
                assertTrue(
                    waiterLog.entry.message.startsWith("数据库写入排队：wait="),
                    "waiter 的 message 必须保持 DB.1 原文，实际=${waiterLog.entry.message}",
                )
                // holder 不伪造没有采集意义的 wait/queued（工单 §4.4）。
                assertNull(holderExtras[LogContext.EXTRA_DB_WRITE_WAIT_MS], "holder 未等待过，不得写入 wait_ms")
                assertNull(holderExtras[LogContext.EXTRA_DB_WRITE_QUEUED], "holder 不得写入 queued（到达时无竞争）")

                for (log in observations) {
                    assertEquals(LogLevel.Verbose, log.entry.level, "两种角色都保持 Verbose")
                    assertEquals(DRIVER_LOG_TAG, log.entry.tag)
                    assertNull(log.entry.context?.domain, "驱动层日志 domain 留空")
                }
                assertEquals(setOf("holder", "waiter"), harness.probeValues().toSet())
            } finally {
                release.countDown()
                holder.shutdownNow()
            }
        } finally {
            harness.close()
        }
    }

    /**
     * L3：三方链式竞争。
     *
     * A 持锁 → B、C **依次确认已停在写锁上**（不把「先启动线程」当「先进入队列」）→ 放行 A →
     * B 获锁后保持到测试确认 C 仍在等待，再放行 B。
     *
     * 角色决策表（工单 §4.3）的第三种与第四种同时被覆盖：
     * - A：无到达竞争、释放时有等待者 ⇒ 一条 holder；
     * - B：有到达竞争、释放时也有等待者 ⇒ **仍记 waiter**（只记这一条），保留 waiting，
     *   不因「它也挡住了 C」而再记一条 holder；
     * - C：有到达竞争 ⇒ 一条 waiter。
     */
    @Test
    fun l3ChainedContentionRecordsOneRolePerHoldWithoutDoubleCounting() {
        val harness = DriverHarness.create("l3")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            val aInside = CountDownLatch(1)
            val releaseA = CountDownLatch(1)
            val bInside = CountDownLatch(1)
            val releaseB = CountDownLatch(1)
            val holder = namedDaemonExecutor("db3-l3-A")
            try {
                val a = holder.submit(Callable {
                    transacter.transaction {
                        transacter.insert("A")
                        aInside.countDown()
                        check(releaseA.await(30, TimeUnit.SECONDS)) { "L3 A 未被放行" }
                    }
                })
                assertTrue(aInside.await(30, TimeUnit.SECONDS), "A 必须已持锁")

                val b = startWriterParkedOnWriteLock(harness, "db3-l3-B") {
                    transacter.transaction {
                        transacter.insert("B")
                        bInside.countDown()
                        check(releaseB.await(30, TimeUnit.SECONDS)) { "L3 B 未被放行" }
                    }
                }
                val c = startWriterParkedOnWriteLock(harness, "db3-l3-C") {
                    transacter.insert("C")
                }

                releaseA.countDown()
                a.get(30, TimeUnit.SECONDS)
                // B 获锁后必须停在事务体内——此时 C 仍在等待，B 释放前会取样到它。
                assertTrue(bInside.await(30, TimeUnit.SECONDS), "B 必须已取得写锁并进入事务体")
                assertTrue(c.isAlive, "C 必须仍在等待（B 尚未释放）")

                releaseB.countDown()
                b.join(30_000)
                c.join(30_000)
                assertFalse(b.isAlive, "B 必须已完成")
                assertFalse(c.isAlive, "C 必须已完成")

                val observations = lockObservations(harness)
                assertEquals(
                    3,
                    observations.size,
                    "三个持锁区间各恰一条：A=holder、B=waiter、C=waiter，不得双记或按落盘顺序推断角色: " +
                        observations.map { "${it.role}|${it.entry.message}|${it.entry.context?.extras}" },
                )
                assertEquals(1, observations.count { it.role == DRIVER_ROLE_HOLDER }, "只有 A 是 holder")
                assertEquals(2, observations.count { it.role == DRIVER_ROLE_WAITER }, "B 与 C 都是 waiter")

                // 每个持锁区间最多一条：B 既等待过又挡住了 C，仍然只有一条（角色是**本条采样记录**的，
                // 不是线程的永久身份）。
                val bWaiting = observations
                    .filter { it.role == DRIVER_ROLE_WAITER }
                    .mapNotNull { it.entry.context?.extras?.get(LogContext.EXTRA_DB_WRITE_WAITING)?.toIntOrNull() }
                assertTrue(
                    bWaiting.any { it >= 1 },
                    "B 释放前确有等待者（C），waiting 必须保留下来，实际=$bWaiting",
                )

                assertEquals(setOf("A", "B", "C"), harness.probeValues().toSet(), "三者都必须真的落库")
            } finally {
                releaseA.countDown()
                releaseB.countDown()
                holder.shutdownNow()
            }
        } finally {
            harness.close()
        }
    }

    /**
     * L4：持锁计时不是零值兜底。
     *
     * 用可控单调时间源给 A 一个**明确、非零**的持锁区间，验证 holder 的 hold_ms 就是该区间换算结果；
     * 同时验证 waiter 的 wait_ms 取自「到达 → 获得」这一段，与 hold_ms 使用的是不同的起止点。
     *
     * 为什么必须用注入时钟：真实墙钟下一次持锁**可以合法地不足一毫秒**（换算后 hold_ms=0），
     * 那样就无法区分「起点丢失被算成 0」与「真的很快」——前者是缺陷，后者不是。
     */
    @Test
    fun l4HolderAndWaiterTimingsUseTheirOwnStartPointsNotZeroFallback() {
        val clock = SteppedNanoTime()
        val harness = DriverHarness.create("l4", nanoTime = clock::now)
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            val aInside = CountDownLatch(1)
            val releaseA = CountDownLatch(1)
            val bInside = CountDownLatch(1)
            val releaseB = CountDownLatch(1)
            val holder = namedDaemonExecutor("db3-l4-A")
            try {
                val a = holder.submit(Callable {
                    transacter.transaction {
                        transacter.insert("A")
                        aInside.countDown()
                        check(releaseA.await(30, TimeUnit.SECONDS)) { "L4 A 未被放行" }
                    }
                })
                assertTrue(aInside.await(30, TimeUnit.SECONDS), "A 必须已持锁")

                // 时间线（时钟只在显式 advance 时前进，故每个区间都是确定的）：
                //   t=0            A 取得写锁（A 的 acquiredAtNanos）
                //   t=PRE          B 到达并停在写锁上（B 的到达时刻）
                //   t=PRE+WAIT     A 释放（A 的释放前采样；B 随即获得锁）
                //   t=PRE+WAIT+BHOLD  B 释放（B 的释放前采样）
                // ⇒ A 的 hold = PRE+WAIT；B 的 wait = WAIT；B 的 hold = BHOLD。
                // 三个值两两不等，故任何一种「用错起止点」的写法都会被打出来。
                clock.advance(PRE_WAIT_NANOS)

                val b = startWriterParkedOnWriteLock(harness, "db3-l4-B") {
                    transacter.transaction {
                        transacter.insert("B")
                        bInside.countDown()
                        check(releaseB.await(30, TimeUnit.SECONDS)) { "L4 B 未被放行" }
                    }
                }
                // B 已停在写锁上：推 B 的等待区间，然后放行 A。
                clock.advance(WAITER_WAIT_NANOS)
                releaseA.countDown()

                // B 拿到锁并停在事务体内：再推一段，作为 **B 自己的持锁区间**。
                // 这一步是必须的：B 既等待过、又持过锁，故它的记录里 wait 与 hold 同时存在——
                // 只有这样的参与者才能分辨「hold 用了等待的起点」这种错（A 从到达即获得，两者的
                // 起点重合，看不出区别）。
                assertTrue(bInside.await(30, TimeUnit.SECONDS), "B 必须已取得写锁")
                clock.advance(WAITER_HOLD_NANOS)
                releaseB.countDown()

                b.join(30_000)
                assertFalse(b.isAlive, "B 必须已完成")

                val observations = lockObservations(harness)
                val holderLog = assertNotNull(
                    observations.singleOrNull { it.role == DRIVER_ROLE_HOLDER },
                    "A 无到达竞争、释放时有 B 等待 ⇒ 恰一条 holder: " +
                        observations.map { "${it.role}|${it.entry.context?.extras}" },
                )
                val waiterLog = assertNotNull(
                    observations.singleOrNull { it.role == DRIVER_ROLE_WAITER },
                    "B 有到达竞争 ⇒ 一条 waiter",
                )

                val holderExtras = assertNotNull(holderLog.entry.context?.extras)
                assertEquals(
                    (PRE_WAIT_NANOS + WAITER_WAIT_NANOS) / 1_000_000L,
                    assertNotNull(holderExtras[LogContext.EXTRA_DB_WRITE_HOLD_MS]).toLong(),
                    "holder 的 hold_ms 必须等于实际持锁区间的换算结果（获得锁 → 释放前采样）——" +
                        "不能拿「未保存起点」的 0 顶替；extras=${holderExtras}",
                )

                val waiterExtras = assertNotNull(waiterLog.entry.context?.extras)
                assertEquals(
                    WAITER_WAIT_NANOS / 1_000_000L,
                    assertNotNull(waiterExtras[LogContext.EXTRA_DB_WRITE_WAIT_MS]).toLong(),
                    "waiter 的 wait_ms 必须取自「到达 → 获得」这一段（$WAITER_WAIT_NANOS ns），" +
                        "不得把持锁时长算成等待时长",
                )
                assertEquals(
                    WAITER_HOLD_NANOS / 1_000_000L,
                    assertNotNull(waiterExtras[LogContext.EXTRA_DB_WRITE_HOLD_MS]).toLong(),
                    "waiter 的 hold_ms 必须取自「获得 → 释放前采样」（$WAITER_HOLD_NANOS ns）——" +
                        "B 既等待过又持过锁，若把等待时长从 hold 里减掉（即用等待起点当持锁起点），" +
                        "这里会读出 ${(WAITER_HOLD_NANOS - WAITER_WAIT_NANOS) / 1_000_000L}",
                )
                assertNotEquals(
                    waiterExtras[LogContext.EXTRA_DB_WRITE_WAIT_MS],
                    waiterExtras[LogContext.EXTRA_DB_WRITE_HOLD_MS],
                    "B 的等待与持锁是两个不同长度的区间，相等说明用了同一对起止点",
                )
            } finally {
                releaseA.countDown()
                releaseB.countDown()
                holder.shutdownNow()
            }
        } finally {
            harness.close()
        }
    }

    /**
     * L5：上下文不串味。
     *
     * A、B 各自在不同 trace 下写入，A 的 holder 记录归 A、B 的 waiter 记录归 B；两者都不带 HTTP
     * requestId（本地写入不在任何 `withNewRequest` 作用域内，**为空是正确行为**，不是缺陷）。
     */
    @Test
    fun l5RoleLogsKeepTheirOwnTraceAndCarryNoHttpRequestId() = runTest {
        // 走**生产**的 StorageBackedLogger + InMemoryLogStorage，而不是让测试日志替身手工补字段：
        // 要证明的正是「驱动侧的日志确实被生产捕获路径记下了正确的 trace/request」，替身补字段只能
        // 证明测试自己会填。flush() 用可控信号（同一执行器上的空任务）代替固定延迟。
        val harness = DriverHarness.create("l5", storageBackedLogging = true)
        val capture = assertNotNull(harness.capture)
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            val inside = CountDownLatch(1)
            val release = CountDownLatch(1)
            val holder = namedDaemonExecutor("db3-l5-holder")
            try {
                val holding = holder.submit(Callable {
                    // 持锁方的 trace 用 withNewRequest 的对偶 withTraceContext（非 suspend）设入：
                    // 生产里本地写库本就不在 HTTP 请求作用域内，此处只把**业务 trace** 设进去，
                    // requestId 留 null —— 正是要断言「驱动不会凭空补上 requestId」。
                    withTraceContext(HOLDER_TRACE_ID, null) {
                        transacter.transaction {
                            transacter.insert("holder")
                            inside.countDown()
                            check(release.await(30, TimeUnit.SECONDS)) { "L5 持锁事务未被放行" }
                        }
                    }
                })
                assertTrue(inside.await(30, TimeUnit.SECONDS), "持锁事务必须已开始")

                val waiter = startWriterParkedOnWriteLock(harness, "db3-l5-waiter") {
                    // 等待者自己的 trace：非 suspend 的协程外线程用 withTraceContext 设入（与 Ktor
                    // 拦截器同一手法），证明记录跟着**写它那次操作**走，而不是被上一次使用者留下。
                    // 这里不用 runBlocking——`insert` 本身不是 suspend 函数，直接调用即可。
                    withTraceContext(WAITER_TRACE_ID, null) {
                        transacter.insert("waiter")
                    }
                }
                release.countDown()
                holding.get(30, TimeUnit.SECONDS)
                waiter.join(30_000)
                assertFalse(waiter.isAlive)
                capture.finishWrites()

                val recorded = capture.storage.readRecentLogs(maxCount = 100)
                val viaDelegate = harness.recording.entries.map { "${it.threadName}|${it.message}" }
                val holderLog = assertNotNull(
                    recorded.singleOrNull { it.context?.extras?.get(LogContext.EXTRA_DB_WRITE_ROLE) == DRIVER_ROLE_HOLDER },
                    "A 的 holder 记录应已落入生产日志存储: " + recorded.map { "${it.message}|${it.traceId}" } +
                        "；delegate 侧条目=" + viaDelegate,
                )
                val waiterLog = assertNotNull(
                    recorded.singleOrNull { it.context?.extras?.get(LogContext.EXTRA_DB_WRITE_ROLE) == DRIVER_ROLE_WAITER },
                    "B 的 waiter 记录应已落入生产日志存储",
                )
                assertEquals(HOLDER_TRACE_ID, holderLog.traceId, "A 的 holder 记录必须归 A 的 trace")
                assertEquals(WAITER_TRACE_ID, waiterLog.traceId, "B 的 waiter 记录必须归 B 的 trace")
                // 本地写库不在任何 withNewRequest 作用域内：**requestId 为空是正确行为**（并非捕获丢失）。
                assertNull(holderLog.requestId, "holder 记录不得凭空获得 HTTP requestId")
                assertNull(waiterLog.requestId, "waiter 记录不得凭空获得 HTTP requestId")
            } finally {
                release.countDown()
                holder.shutdownNow()
            }
        } finally {
            harness.close()
        }
    }

    /**
     * L6：失败后的观测清理。
     *
     * 复用 T5 的「延迟外键让 COMMIT 失败」夹具：失败路径照常释放写锁并清除观测状态，
     * 后续写入继续工作且**不把上一笔的持锁起点带进来**（否则第二次写入会被算成一段超长持锁）。
     */
    @Test
    fun l6FailedWriteClearsObservationAndNextWriteStartsFresh() {
        val harness = DriverHarness.create(
            "l6",
            properties = testProperties(busyTimeoutMs = 150, foreignKeys = true),
        )
        try {
            harness.createProbeSchema()
            harness.driver.executeSql("CREATE TABLE parent(id INTEGER PRIMARY KEY)")
            harness.driver.executeSql(
                "CREATE TABLE child(id INTEGER PRIMARY KEY, pid INTEGER REFERENCES parent(id) " +
                    "DEFERRABLE INITIALLY DEFERRED)",
            )
            val transacter = ProbeTransacter(harness.driver)
            val release = CountDownLatch(1)
            val inside = CountDownLatch(1)
            val holder = namedDaemonExecutor("db3-l6-holder")
            try {
                // A：提交必然失败（延迟外键），且期间 B 已进入等待 ⇒ A 释放前会取样到等待者。
                val failing = holder.submit(Callable {
                    assertFailsWith<SQLException> {
                        transacter.transaction {
                            harness.driver.execute(null, "INSERT INTO child(pid) VALUES (999)", 0, null)
                            inside.countDown()
                            check(release.await(30, TimeUnit.SECONDS)) { "L6 失败事务未被放行" }
                        }
                    }
                })
                assertTrue(inside.await(30, TimeUnit.SECONDS), "失败事务必须已持锁")

                // B：先入队等待，失败路径一旦释放写锁它即可继续。
                val after = namedDaemonExecutor("db3-l6-after")
                try {
                    val b = after.submit(Callable {
                        runCatching { transacter.insert("after-failure") }
                    })
                    release.countDown()
                    failing.get(30, TimeUnit.SECONDS)
                    b.get(30, TimeUnit.SECONDS)
                } finally {
                    after.shutdownNow()
                }

                // 失败路径的观测不得残留：后续同线程写入必须重新开始计时，而不是继承失败那笔。
                harness.recording.clear()
                transacter.insert("fresh")
                assertEquals(
                    emptyList(),
                    harness.recording.entries.filter { it.level == LogLevel.Verbose },
                    "失败之后的**无竞争**写入不得产生角色记录——上一笔的观测状态必须已清除",
                )
                assertEquals(setOf("after-failure", "fresh"), harness.probeValues().toSet())
            } finally {
                release.countDown()
                holder.shutdownNow()
            }
        } finally {
            harness.close()
        }
    }

    // ---------- T13：生产装配 ----------

    /** T13：生产工厂产出的驱动在 BEGIN 处就持有写锁——事务尚未执行任何语句时外部 BEGIN IMMEDIATE 即被拒。 */
    @Test
    fun t13ProductionFactoryDriverTakesWriteLockAtBegin() {
        val directory = createTempDirectory("db1-t13")
        val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), RecordingLogger())
        try {
            assertIs<SerializedWriteSqliteDriver>(driver, "生产工厂必须产出 SerializedWriteSqliteDriver")
            val cache = YanamixCache(driver)
            val inside = CountDownLatch(1)
            val release = CountDownLatch(1)
            val executor = namedDaemonExecutor("db1-t13-transaction")
            try {
                val transaction = executor.submit(Callable {
                    cache.transaction {
                        inside.countDown()
                        check(release.await(30, TimeUnit.SECONDS)) { "T13 事务未被放行" }
                    }
                })
                assertTrue(inside.await(30, TimeUnit.SECONDS), "事务必须已开始")

                val blocked = assertFailsWith<SQLException>("事务一开始就必须占住写锁") {
                    DriverManager.getConnection(databaseUrl(directory), externalProperties()).use { external ->
                        external.prepareStatement("BEGIN IMMEDIATE TRANSACTION").use { it.execute() }
                    }
                }
                assertTrue(
                    blocked.message.orEmpty().contains("SQLITE_BUSY"),
                    "外部 BEGIN IMMEDIATE 应拿到 BUSY，实际：${blocked.message}",
                )

                release.countDown()
                transaction.get(30, TimeUnit.SECONDS)
            } finally {
                release.countDown()
                executor.shutdownNow()
            }
        } finally {
            driver.close()
        }
    }

    // ---------- E1：BEGIN 前的 autoCommit 检查失败 ----------

    /**
     * E1a：`getAutoCommit()` 返回 false。检查失败与 BEGIN 失败同属「最外层事务没能开始」，
     * 必须走同一套清理：关闭并移除业务连接、复位事务状态、只在**确实取得**写锁时才释放。
     */
    @Test
    fun e1aAutoCommitFalseFailsBeginWithFullCleanup() {
        assertAutoCommitCheckFailure(AutoCommitBehavior.RETURN_FALSE) { failure ->
            assertTrue(
                failure.message.orEmpty().contains("Expected autoCommit to be true"),
                "主要异常必须是 autoCommit 前置检查失败，实际：${failure.message}",
            )
        }
    }

    /** E1b：`getAutoCommit()` 直接抛异常——同样按 BEGIN 失败清理，异常不被吞掉也不被顶替。 */
    @Test
    fun e1bAutoCommitGetterFailureFailsBeginWithFullCleanup() {
        assertAutoCommitCheckFailure(AutoCommitBehavior.THROW) { failure ->
            assertTrue(
                failure.message.orEmpty().contains(AUTO_COMMIT_FAILURE_MESSAGE),
                "主要异常必须是 getter 抛出的原异常，实际：${failure.message}",
            )
        }
    }

    private fun assertAutoCommitCheckFailure(
        behavior: AutoCommitBehavior,
        assertExpectedFailure: (Throwable) -> Unit,
    ) {
        val harness = DriverHarness.create("e1-${behavior.name.lowercase()}")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            harness.autoCommitBehavior = behavior

            val failure = assertFailsWith<Throwable> {
                transacter.transaction { transacter.insert("never-executed") }
            }
            assertExpectedFailure(failure)
            assertFalse(
                failure is IllegalMonitorStateException,
                "检查失败时并未取得写锁，不得无条件 unlock：${failure::class.simpleName}",
            )
            assertTrue(
                harness.statements.none { it.contains("never-executed") },
                "检查失败时事务体不得执行任何语句",
            )
            assertTrue(harness.realConnections.last().isClosed, "检查失败后业务连接必须已关闭")

            // 引用已清理：后续操作必须新建连接，而不是复用一个状态不可信的连接。
            harness.autoCommitBehavior = AutoCommitBehavior.NORMAL
            val before = harness.createdConnections.get()
            transacter.insert("after-auto-commit-failure")
            assertEquals(before + 1, harness.createdConnections.get(), "引用必须已移除，后续操作必须新建连接")
            assertEquals(listOf("after-auto-commit-failure"), harness.probeValues())

            // 写锁未泄漏：另一线程必须能立刻拿到锁（同线程复取可重入，观察不到泄漏）。
            val other = namedDaemonExecutor("db1-e1-other")
            try {
                other.submit(Callable { transacter.insert("other-thread") }).get(30, TimeUnit.SECONDS)
            } finally {
                other.shutdownNow()
            }
            assertEquals(setOf("after-auto-commit-failure", "other-thread"), harness.probeValues().toSet())

            // 事务状态已复位：下一次最外层事务必须真的 BEGIN 并提交（残留事务对象会让它走嵌套分支）。
            transacter.transaction { transacter.insert("after-auto-commit-failure-tx") }
            assertTrue(
                harness.probeValues().contains("after-auto-commit-failure-tx"),
                "检查失败后必须复位线程事务状态，后续事务要能真正提交",
            )
            assertTrue(
                harness.logger.phase("begin").any { it.level == LogLevel.Warning },
                "检查失败必须留 Warning(phase=begin)",
            )
        } finally {
            harness.close()
        }
    }

    // ---------- T15：公平性与多等待者顺序 ----------

    /**
     * T15：生产写锁是公平锁，且已确认进入队列的两个等待者按进入顺序获得锁。
     *
     * 公平性由**配置断言**捕获（非公平锁的行为差异是概率性的，不能靠饥饿现象证明）；
     * 队列顺序由「B 已被确认停在同一把锁上，之后才启动 C」保证——不把线程启动顺序当作入队顺序。
     */
    @Test
    fun t15WriteLockIsFairAndConfirmedWaitersAcquireInOrder() {
        val harness = DriverHarness.create("t15")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            assertTrue(harness.driver.writeLockIsFair, "生产写锁必须配置为公平锁")

            val inside = CountDownLatch(1)
            val release = CountDownLatch(1)
            val completedInOrder = CopyOnWriteArrayList<String>()
            val holder = namedDaemonExecutor("db1-t15-holder")
            try {
                val holding = holder.submit(Callable {
                    transacter.transaction {
                        inside.countDown()
                        check(release.await(30, TimeUnit.SECONDS)) { "T15 持锁事务未被放行" }
                        completedInOrder += "A"
                    }
                })
                assertTrue(inside.await(30, TimeUnit.SECONDS), "持锁事务必须已开始")

                val writerB = startWriterParkedOnWriteLock(harness, "db1-t15-B") {
                    transacter.transaction {
                        harness.driver.execute(null, "INSERT INTO $PROBE_TABLE(value) VALUES ('B')", 0, null)
                        completedInOrder += "B"
                    }
                }
                val writerC = startWriterParkedOnWriteLock(harness, "db1-t15-C") {
                    harness.driver.execute(null, "INSERT INTO $PROBE_TABLE(value) VALUES ('C')", 0, null)
                    completedInOrder += "C"
                }

                release.countDown()
                holding.get(30, TimeUnit.SECONDS)
                writerB.join(30_000)
                writerC.join(30_000)
                assertFalse(writerB.isAlive, "B 必须已完成")
                assertFalse(writerC.isAlive, "C 必须已完成")

                assertEquals(listOf("A", "B", "C"), completedInOrder.toList(), "等待者必须按入队顺序获得写锁")
                assertEquals(setOf("B", "C"), harness.probeValues().toSet())
            } finally {
                release.countDown()
                holder.shutdownNow()
            }
        } finally {
            harness.close()
        }
    }

    // ---------- T16：事务外 SQL 后关闭失败 ----------

    /** T16a：事务外写入成功后关闭失败——写入结果保留、有 Error 日志、引用移除、通知照常。 */
    @Test
    fun t16aCloseFailureAfterStandaloneWriteKeepsTheWriteAndNotifies() {
        val harness = DriverHarness.create("t16a")
        try {
            harness.createProbeSchema()
            val notifications = AtomicInteger()
            harness.driver.addListener(PROBE_TABLE, listener = countingListener(notifications))
            harness.closeBehavior = CloseBehavior.THROW_AFTER_REAL_CLOSE

            ProbeTransacter(harness.driver).insert("standalone-write")

            assertTrue(harness.realConnections.last().isClosed, "注入的是「已关闭后再抛」：底层连接确已关闭")
            assertEquals(1, notifications.get(), "关闭失败不得阻断 SQLDelight 随后的变更通知")
            assertEquals(listOf("standalone-write"), harness.probeValues())
            assertCloseFailureRecorded(harness, outcome = OUTCOME_COMMITTED)

            // 引用已移除：后续操作必须新建连接。
            harness.closeBehavior = CloseBehavior.NORMAL
            val before = harness.createdConnections.get()
            ProbeTransacter(harness.driver).insert("after-close-failure")
            assertEquals(before + 1, harness.createdConnections.get())
            assertEquals(setOf("standalone-write", "after-close-failure"), harness.probeValues().toSet())
        } finally {
            harness.close()
        }
    }

    /** T16b：事务外查询成功后关闭失败——查询结果保留、有 Error 日志、后续查询新建连接。 */
    @Test
    fun t16bCloseFailureAfterStandaloneQueryKeepsTheResult() {
        val harness = DriverHarness.create("t16b")
        try {
            harness.createProbeSchema()
            harness.driver.executeSql("INSERT INTO $PROBE_TABLE(value) VALUES ('seeded')")
            harness.closeBehavior = CloseBehavior.THROW_AFTER_REAL_CLOSE

            assertEquals(1L, harness.driver.queryLong("SELECT COUNT(*) FROM $PROBE_TABLE"))

            assertTrue(harness.realConnections.last().isClosed)
            assertCloseFailureRecorded(harness, outcome = OUTCOME_COMMITTED)

            harness.closeBehavior = CloseBehavior.NORMAL
            val before = harness.createdConnections.get()
            assertEquals(1L, harness.driver.queryLong("SELECT COUNT(*) FROM $PROBE_TABLE"))
            assertEquals(before + 1, harness.createdConnections.get())
        } finally {
            harness.close()
        }
    }

    /** T16c：SQL 自身失败叠加关闭失败——SQL 异常是主要异常，关闭异常只作附加，不被顶替。 */
    @Test
    fun t16cCloseFailureDoesNotReplaceStandaloneSqlException() {
        val harness = DriverHarness.create("t16c")
        try {
            harness.createProbeSchema()
            harness.closeBehavior = CloseBehavior.THROW_WITHOUT_CLOSE

            val failure = assertFailsWith<SQLException> {
                harness.driver.execute(null, "INSERT INTO missing_table(value) VALUES (1)", 0, null)
            }
            assertTrue(
                failure.message.orEmpty().contains("missing_table"),
                "主要异常必须是 SQL 失败，实际：${failure.message}",
            )
            assertTrue(
                failure.suppressed.any { it.message.orEmpty().contains(CLOSE_FAILURE_MESSAGE) },
                "关闭异常必须作为附加异常保留：${failure.suppressed.map { it.message }}",
            )
            assertCloseFailureRecorded(harness, outcome = OUTCOME_SQL_FAILED)

            // 注入的是「关闭前即抛」：不得断言底层已关闭，只能断言引用已移除、禁止复用。
            harness.closeBehavior = CloseBehavior.NORMAL
            harness.releaseLeakedConnections()
            val before = harness.createdConnections.get()
            harness.driver.executeSql("INSERT INTO $PROBE_TABLE(value) VALUES ('after-close-failure')")
            assertEquals(before + 1, harness.createdConnections.get(), "关闭失败的连接不得再次被复用")
            assertEquals(listOf("after-close-failure"), harness.probeValues())
        } finally {
            harness.close()
        }
    }

    // ---------- T17：BEGIN 失败叠加关闭失败 ----------

    /** T17：BEGIN 异常保留（关闭异常只作附加），状态与引用清理、写锁释放，之后写入继续。 */
    @Test
    fun t17CloseFailureDoesNotReplaceBeginException() {
        val harness = DriverHarness.create("t17", properties = testProperties(busyTimeoutMs = 150))
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            val blocker = DriverManager.getConnection(harness.jdbcUrl, externalProperties())
            try {
                blocker.prepareStatement("BEGIN IMMEDIATE TRANSACTION").use { it.execute() }
                harness.closeBehavior = CloseBehavior.THROW_WITHOUT_CLOSE

                val failure = assertFailsWith<SQLException> {
                    transacter.transaction {
                        harness.driver.execute(
                            null,
                            "INSERT INTO $PROBE_TABLE(value) VALUES ('never-executed')",
                            0,
                            null,
                        )
                    }
                }
                assertTrue(
                    failure.message.orEmpty().contains("SQLITE_BUSY"),
                    "主要异常必须是 BEGIN 失败，实际：${failure.message}",
                )
                assertTrue(
                    failure.suppressed.any { it.message.orEmpty().contains(CLOSE_FAILURE_MESSAGE) },
                    "关闭异常必须作为附加异常：${failure.suppressed.map { it.message }}",
                )
                assertTrue(harness.logger.phase("begin").any { it.level == LogLevel.Warning })
                assertCloseFailureRecorded(harness, outcome = OUTCOME_SQL_FAILED)
            } finally {
                blocker.prepareStatement("ROLLBACK TRANSACTION").use { it.execute() }
                blocker.close()
            }

            harness.closeBehavior = CloseBehavior.NORMAL
            harness.releaseLeakedConnections()

            // 写锁必须已释放：另一线程能拿到锁并写入。
            val other = namedDaemonExecutor("db1-t17-other")
            try {
                other.submit(Callable { transacter.insert("after-begin-failure") }).get(30, TimeUnit.SECONDS)
            } finally {
                other.shutdownNow()
            }
            assertEquals(listOf("after-begin-failure"), harness.probeValues())
        } finally {
            harness.close()
        }
    }

    // ---------- T18：COMMIT 失败叠加关闭失败 ----------

    /** T18a：关闭前即抛异常——COMMIT 异常保留，关闭异常附加，afterCommit 不运行、不发通知。 */
    @Test
    fun t18aCommitFailureWithCloseFailureKeepsCommitExceptionAndRemovesReference() {
        assertCommitFailureWithCloseFailure(CloseBehavior.THROW_WITHOUT_CLOSE, underlyingClosed = false)
    }

    /** T18b：底层已关闭后抛异常——同样保留 COMMIT 异常；两者必须分开断言。 */
    @Test
    fun t18bCommitFailureWithCloseFailureAfterRealCloseKeepsCommitException() {
        assertCommitFailureWithCloseFailure(CloseBehavior.THROW_AFTER_REAL_CLOSE, underlyingClosed = true)
    }

    private fun assertCommitFailureWithCloseFailure(behavior: CloseBehavior, underlyingClosed: Boolean) {
        val harness = DriverHarness.create(
            "t18-${behavior.name.lowercase()}",
            properties = testProperties(busyTimeoutMs = 150, foreignKeys = true),
        )
        try {
            harness.createProbeSchema()
            harness.driver.executeSql("CREATE TABLE parent(id INTEGER PRIMARY KEY)")
            harness.driver.executeSql(
                "CREATE TABLE child(id INTEGER PRIMARY KEY, pid INTEGER REFERENCES parent(id) " +
                    "DEFERRABLE INITIALLY DEFERRED)",
            )
            val notifications = AtomicInteger()
            harness.driver.addListener("child", listener = countingListener(notifications))
            val transacter = ProbeTransacter(harness.driver)
            var afterCommitRuns = 0

            val failure = assertFailsWith<SQLException> {
                transacter.transaction {
                    harness.driver.execute(null, "INSERT INTO child(pid) VALUES (777)", 0, null)
                    afterCommit { afterCommitRuns++ }
                    harness.closeBehavior = behavior
                }
            }
            assertTrue(
                failure.message.orEmpty().contains("FOREIGN KEY"),
                "主要异常必须是提交失败，实际：${failure.message}",
            )
            assertTrue(
                failure.suppressed.any { it.message.orEmpty().contains(CLOSE_FAILURE_MESSAGE) },
                "关闭异常必须作为附加异常：${failure.suppressed.map { it.message }}",
            )
            assertEquals(0, afterCommitRuns, "提交失败不得运行 afterCommit")
            assertEquals(0, notifications.get(), "提交失败不得发成功通知")
            assertEquals(0L, harness.driver.countRows("child"), "失败事务的数据不得留下")

            val lastConnection = harness.realConnections.last()
            if (underlyingClosed) {
                assertTrue(lastConnection.isClosed, "已确认底层连接关闭")
            } else {
                assertFalse(lastConnection.isClosed, "「关闭前即抛」路径不能断言底层已关闭")
            }

            // 状态与引用清理、写锁释放：清掉注入后同线程与其它线程都能继续写。
            harness.closeBehavior = CloseBehavior.NORMAL
            harness.releaseLeakedConnections()
            transacter.insert("after-commit-failure")
            assertEquals(listOf("after-commit-failure"), harness.probeValues())
            val other = namedDaemonExecutor("db1-t18-other")
            try {
                other.submit(Callable { transacter.insert("other-thread") }).get(30, TimeUnit.SECONDS)
            } finally {
                other.shutdownNow()
            }
            assertEquals(setOf("after-commit-failure", "other-thread"), harness.probeValues().toSet())
        } finally {
            harness.close()
        }
    }

    // ---------- T19：提交成功后的关闭失败 ----------

    /** T19：提交成功、随后关闭失败——不得报成提交失败，数据必须已在库中，通知与 afterCommit 照常。 */
    @Test
    fun t19CloseFailureAfterCommittedTransactionDoesNotFakeCommitFailure() {
        val harness = DriverHarness.create("t19")
        try {
            harness.createProbeSchema()
            val notifications = AtomicInteger()
            harness.driver.addListener(PROBE_TABLE, listener = countingListener(notifications))
            val transacter = ProbeTransacter(harness.driver)
            var afterCommitRuns = 0

            transacter.transaction {
                transacter.insert("committed")
                afterCommit { afterCommitRuns++ }
                harness.closeBehavior = CloseBehavior.THROW_AFTER_REAL_CLOSE
            }

            assertEquals(1, afterCommitRuns, "提交成功后必须照常运行 afterCommit")
            assertEquals(1, notifications.get(), "提交成功后必须照常发查询通知")

            // 已提交数据由独立连接可见，且用新驱动重新打开该文件后仍在。
            assertEquals(listOf("committed"), harness.probeValues())
            assertEquals(listOf("committed"), harness.probeValuesWithFreshDriver())

            // 不得执行补偿 ROLLBACK。
            assertTrue(
                harness.statements.none { it.contains("ROLLBACK") },
                "已提交后不得尝试回滚：${harness.statements}",
            )
            assertCloseFailureRecorded(harness, outcome = OUTCOME_COMMITTED)

            // 后续操作创建新连接。
            harness.closeBehavior = CloseBehavior.NORMAL
            val before = harness.createdConnections.get()
            transacter.insert("after-close-failure")
            assertEquals(before + 1, harness.createdConnections.get())
            assertEquals(setOf("committed", "after-close-failure"), harness.probeValues().toSet())
        } finally {
            harness.close()
        }
    }

    // ---------- T20：回滚与关闭失败组合 ----------

    /** T20a：普通事务体异常，回滚成功但关闭失败——原异常保留，引用清理、锁释放。 */
    @Test
    fun t20aRollbackSuccessWithCloseFailureKeepsBodyException() {
        val harness = DriverHarness.create("t20a")
        try {
            harness.createProbeSchema()
            harness.closeBehavior = CloseBehavior.THROW_WITHOUT_CLOSE
            val transacter = ProbeTransacter(harness.driver)

            val failure = assertFailsWith<IllegalStateException> {
                transacter.transaction {
                    transacter.insert("rolled-back")
                    error("body failure")
                }
            }
            assertEquals("body failure", failure.message)
            assertCloseFailureRecorded(harness, outcome = OUTCOME_ROLLED_BACK)
            assertEquals(emptyList(), harness.probeValues(), "回滚成功的数据不得留下")

            // 只断言引用已清理，不断言底层连接确定关闭（注入的是「关闭前即抛」）。
            harness.closeBehavior = CloseBehavior.NORMAL
            harness.releaseLeakedConnections()
            val before = harness.createdConnections.get()
            transacter.insert("after-close-failure")
            assertEquals(before + 1, harness.createdConnections.get())
            assertEquals(listOf("after-close-failure"), harness.probeValues())
        } finally {
            harness.close()
        }
    }

    /** T20b：普通事务体异常，回滚与关闭都失败——原异常保留，日志明确「回滚及资源释放未确认」。 */
    @Test
    fun t20bRollbackAndCloseFailureBothKeepBodyException() {
        val harness = DriverHarness.create("t20b")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            harness.closeBehavior = CloseBehavior.THROW_WITHOUT_CLOSE

            val failure = assertFailsWith<IllegalStateException> {
                transacter.transaction {
                    harness.driver.execute(
                        null,
                        "INSERT INTO $PROBE_TABLE(value) VALUES ('committed-early')",
                        0,
                        null,
                    )
                    harness.driver.execute(null, "END TRANSACTION", 0, null)
                    error("body failure")
                }
            }
            assertEquals("body failure", failure.message)

            val rollbackLogs = harness.logger.phase("rollback")
            assertTrue(rollbackLogs.any { it.level == LogLevel.Error }, "回滚失败必须记 Error")
            assertCloseFailureRecorded(harness, outcome = OUTCOME_UNCONFIRMED)

            harness.closeBehavior = CloseBehavior.NORMAL
            harness.releaseLeakedConnections()
            // 引用与锁都已清理：后续写入能继续。
            transacter.insert("after-unconfirmed-rollback")
            assertTrue(harness.probeValues().contains("after-unconfirmed-rollback"))
        } finally {
            harness.close()
        }
    }

    // ---------- T21：显式回滚契约 ----------

    /** T21：`rollback()` 不提交、`transactionWithResult` 的 `rollback(value)` 返回指定值、不跑 afterCommit。 */
    @Test
    fun t21ExplicitRollbackDoesNotCommitAndReturnsGivenValue() {
        val harness = DriverHarness.create("t21")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            var afterCommitRuns = 0

            transacter.transaction {
                transacter.insert("explicit-rollback")
                afterCommit { afterCommitRuns++ }
                rollback()
            }
            assertEquals(emptyList(), harness.probeValues(), "显式回滚不得提交")
            assertTrue(harness.realConnections.last().isClosed, "显式回滚后连接必须已关闭")

            val returned = transacter.transactionWithResult {
                transacter.insert("rollback-with-value")
                afterCommit { afterCommitRuns++ }
                rollback(42)
            }
            assertEquals(42, returned, "rollback(value) 必须按 SQLDelight 契约返回指定值")
            assertEquals(0, afterCommitRuns, "显式回滚不得运行 afterCommit")
            assertEquals(emptyList(), harness.probeValues())

            transacter.insert("after-explicit-rollback")
            assertEquals(listOf("after-explicit-rollback"), harness.probeValues())
        } finally {
            harness.close()
        }
    }

    // ---------- 只读快照事务（withReadTransaction） ----------

    @Test
    fun readTransactionPinsSingleConnectionWithBeginDeferredAndQueryOnlyAndClosesOnSuccessAndFailure() {
        val harness = DriverHarness.create("read-tx-lifecycle")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            transacter.insert("seed")

            val connectionsBefore = harness.createdConnections.get()
            harness.statements.clear()
            val result = transacter.withReadTransaction {
                val outerCount = transacter.count()
                val nestedCount = transacter.withReadTransaction {
                    transacter.count()
                }
                outerCount to nestedCount
            }
            assertEquals(1L to 1L, result)
            assertEquals(
                connectionsBefore + 1,
                harness.createdConnections.get(),
                "Top-level and nested withReadTransaction must reuse one pinned connection",
            )
            assertTrue(
                harness.statements.any { it.equals("PRAGMA query_only = ON", ignoreCase = true) },
                "Read transaction must enable PRAGMA query_only = ON; statements=${harness.statements}",
            )
            assertTrue(
                harness.statements.any { it.equals("BEGIN DEFERRED TRANSACTION", ignoreCase = true) },
                "Read transaction must start with BEGIN DEFERRED TRANSACTION; statements=${harness.statements}",
            )
            assertFalse(
                harness.statements.any { it.contains("BEGIN IMMEDIATE", ignoreCase = true) },
                "Read transaction must never use BEGIN IMMEDIATE; statements=${harness.statements}",
            )
            assertTrue(
                harness.realConnections.all { it.isClosed },
                "Read transaction connection must be closed on normal return",
            )

            // Exception path must also rollback and close the pinned connection.
            val beforeFailure = harness.createdConnections.get()
            assertFailsWith<IllegalArgumentException> {
                transacter.withReadTransaction {
                    transacter.count()
                    throw IllegalArgumentException("simulated read body failure")
                }
            }
            assertEquals(beforeFailure + 1, harness.createdConnections.get())
            assertTrue(
                harness.realConnections.all { it.isClosed },
                "Read transaction connection must be closed on exception path",
            )
            // Subsequent read and write still succeed cleanly.
            assertEquals(1L, transacter.withReadTransaction { transacter.count() })
        } finally {
            harness.close()
        }
    }

    @Test
    fun readTransactionRejectsWriteStatementAndWriteTransactionWithoutAcquiringWriteLock() {
        val harness = DriverHarness.create("read-tx-reject-writes")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)
            transacter.insert("initial")

            // Direct execute() inside withReadTransaction must fail immediately.
            assertFailsWith<IllegalStateException> {
                transacter.withReadTransaction {
                    transacter.insert("forbidden-standalone")
                }
            }
            // Nested write transaction() inside withReadTransaction must fail immediately.
            assertFailsWith<IllegalStateException> {
                transacter.withReadTransaction {
                    transacter.transaction {
                        transacter.insert("forbidden-tx")
                    }
                }
            }

            assertTrue(
                harness.realConnections.all { it.isClosed },
                "Failed read transactions must close their connections",
            )
            assertEquals(listOf("initial"), harness.probeValues(), "Rejected writes must not mutate database")

            // Driver writeLock and thread transaction state must remain intact for subsequent writes.
            transacter.transaction {
                transacter.insert("after-rejection")
            }
            assertEquals(setOf("initial", "after-rejection"), harness.probeValues().toSet())
        } finally {
            harness.close()
        }
    }

    @Test
    fun readTransactionCompletesWithoutBlockingWhileWriterHoldsWriteLockInWalMode() {
        val directory = createTempDirectory("db1-read-tx-nonblocking")
        val logger = RecordingLogger()
        val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), logger)
        val writerExecutor = namedDaemonExecutor("db1-read-tx-writer")
        val readerExecutor = namedDaemonExecutor("db1-read-tx-reader")
        val writerHoldingLock = CountDownLatch(1)
        val releaseWriter = CountDownLatch(1)
        try {
            val transacter = ProbeTransacter(driver)
            driver.executeSql("CREATE TABLE IF NOT EXISTS $PROBE_TABLE(id INTEGER PRIMARY KEY AUTOINCREMENT, value TEXT NOT NULL)")
            transacter.insert("committed-before-writer")

            val writer = writerExecutor.submit(Callable {
                transacter.transaction {
                    transacter.insert("uncommitted-in-writer")
                    writerHoldingLock.countDown()
                    check(releaseWriter.await(30, TimeUnit.SECONDS)) { "writer was not released" }
                }
            })
            assertTrue(writerHoldingLock.await(30, TimeUnit.SECONDS), "Writer must be holding writeLock")

            // Reader must complete while writer is still holding writeLock, and see pre-commit WAL snapshot.
            val reader = readerExecutor.submit(Callable {
                transacter.withReadTransaction {
                    val firstCount = transacter.count()
                    val secondCount = transacter.count()
                    firstCount to secondCount
                }
            })
            assertEquals(
                1L to 1L,
                reader.get(5, TimeUnit.SECONDS),
                "Read transaction must complete without blocking on writeLock and read pre-commit WAL snapshot",
            )

            releaseWriter.countDown()
            writer.get(30, TimeUnit.SECONDS)
            assertEquals(2L, transacter.withReadTransaction { transacter.count() })
        } finally {
            releaseWriter.countDown()
            writerExecutor.shutdownNow()
            readerExecutor.shutdownNow()
            driver.close()
        }
    }

    @Test
    fun readTransactionInsideActiveWriteTransactionReusesEnclosingTransaction() {
        val harness = DriverHarness.create("read-tx-inside-write-tx")
        try {
            harness.createProbeSchema()
            val transacter = ProbeTransacter(harness.driver)

            val seenCount = transacter.transactionWithResult {
                transacter.insert("in-flight-write")
                transacter.withReadTransaction {
                    transacter.count()
                }
            }
            assertEquals(1L, seenCount, "Nested withReadTransaction inside write transaction must see uncommitted write")
            assertTrue(harness.realConnections.all { it.isClosed })
        } finally {
            harness.close()
        }
    }
}

// ---------- 测试基础设施 ----------

private const val PROBE_TABLE = "probe"
private const val DRIVER_LOG_TAG = "SerializedWriteSqliteDriver"
private const val CLOSE_FAILURE_MESSAGE = "injected close failure"
private const val AUTO_COMMIT_FAILURE_MESSAGE = "injected autoCommit failure"
private const val OUTCOME_COMMITTED = "committed"
private const val OUTCOME_ROLLED_BACK = "rolled_back"
private const val OUTCOME_SQL_FAILED = "sql_failed"
private const val OUTCOME_UNCONFIRMED = "unconfirmed"

/** 角色取值取自生产常量，不在测试里重抄字面量。 */
private const val DRIVER_ROLE_WAITER = LogContext.DB_WRITE_ROLE_WAITER
private const val DRIVER_ROLE_HOLDER = LogContext.DB_WRITE_ROLE_HOLDER

/**
 * L4 的确定区间：A 获得锁之后、B 到达之前推 4ms；B 到达之后、A 释放之前再推 3ms。
 * A 的持锁 = 7ms，B 的等待 = 3ms——两者都不为 0 且**互不相等**，故「用错起点」必然可辨。
 */
private const val PRE_WAIT_NANOS = 4_000_000L
private const val WAITER_WAIT_NANOS = 3_000_000L

/** L4：B 获得写锁之后、释放之前再推一段，作为 **B 自己的持锁区间**（与它的等待区间等长会让断言失去分辨力）。 */
private const val WAITER_HOLD_NANOS = 9_000_000L

private const val HOLDER_TRACE_ID = "db3-l5-holder-trace"
private const val WAITER_TRACE_ID = "db3-l5-waiter-trace"

/** 关闭行为注入：正常关闭 / 底层已关闭后再抛 / 关闭前即抛（底层不关闭）。 */
private enum class CloseBehavior { NORMAL, THROW_AFTER_REAL_CLOSE, THROW_WITHOUT_CLOSE }

/** `getAutoCommit()` 注入：正常 / 返回 false / 直接抛异常（对应 E1 的两种场景）。 */
private enum class AutoCommitBehavior { NORMAL, RETURN_FALSE, THROW }

private data class RecordedLog(
    val level: LogLevel,
    val tag: String,
    val message: String,
    val cause: Throwable?,
    val context: LogContext?,
    /**
     * 记录时的线程名与 trace/request。生产里 `traceId` / `requestId` 由 [StorageBackedLogger] 在
     * `log()` 的**同步段**从调用线程的 ThreadLocal 读出（见其 KDoc），替身必须同样在调用线程上捕获，
     * 否则「日志归谁」这件事只能靠测试自己补字段，证明不了驱动侧真的写对了。
     */
    val threadName: String = Thread.currentThread().name,
    val threadTraceId: String? = null,
    val threadRequestId: String? = null,
)

private class RecordingLogger : AppLogger {
    private val recorded = CopyOnWriteArrayList<RecordedLog>()

    override fun log(
        level: LogLevel,
        tag: String,
        message: String,
        cause: Throwable?,
        context: LogContext?,
    ) {
        recorded += RecordedLog(
            level = level,
            tag = tag,
            message = message,
            cause = cause,
            context = context,
            threadTraceId = currentTraceId(),
            threadRequestId = currentRequestId(),
        )
    }

    val entries: List<RecordedLog> get() = recorded.toList()

    /** 清空已记录条目（L6 用它在失败路径之后划一条分界线）。 */
    fun clear() {
        recorded.clear()
    }

    fun phase(phase: String): List<RecordedLog> =
        entries.filter { it.context?.extras?.get(LogContext.EXTRA_DB_WRITE_PHASE) == phase }
}

/**
 * 生产日志路径的替身：真正的 [StorageBackedLogger] + 内存 [LogSink]。
 *
 * 存在的理由（工单 L5）：`traceId` / `requestId` 的捕获发生在 [StorageBackedLogger.log] 的同步段，
 * 用测试替身手工补这两个字段**验证不到**这条生产路径——它可能在某次重构里被挪进 `launch` 而谁也发现不了。
 *
 * 两个生产者都已退出后，通过生产日志器的关闭协议排空全部已接收的写入。
 */
private class StorageBackedCapture(delegate: RecordingLogger) {
    val storage = InMemoryLogStorage()

    private val job = Job()
    val logger = StorageBackedLogger(delegate, storage, CoroutineScope(job))

    // The immediate child is now the logger's lifetime job. Joining it without first
    // completing it would wait for the very shutdown this test owns.
    fun finishWrites() = runBlocking { logger.close() }

    fun close() {
        job.cancel()
    }
}

/**
 * 驱动夹具：真实临时文件库 + 连接创建接缝 + 关闭故障注入 + 语句观测。
 *
 * 连接代理是测试侧 JDBC 委托，生产侧没有任何故障开关（工单 §4「故障注入使用最小内部连接创建接缝
 * 和测试侧 JDBC 委托／代理，不增加生产故障开关」）。
 */
private class DriverHarness private constructor(
    val database: File,
    properties: Properties,
    nanoTime: () -> Long,
    val recording: RecordingLogger,
    /** 非 null 时日志走**生产**的 [StorageBackedLogger] 路径（另见 [StorageBackedCapture]）。 */
    val capture: StorageBackedCapture?,
) {
    /**
     * 记录型 logger。启用 [capture] 时它是 [StorageBackedLogger] 的 **delegate**——生产 logger 在
     * `log()` 同步段先调 delegate，故这里仍能看到全部条目；`capture.storage` 则另外证明**生产捕获路径**
     * 也拿到了正确的 trace / request。
     */
    val logger: RecordingLogger = recording

    /** 交给驱动的 logger：启用 capture 时走**生产**的 StorageBackedLogger，否则就是轻量替身。 */
    private val driverLogger: AppLogger = capture?.logger ?: recording

    val realConnections = CopyOnWriteArrayList<Connection>()
    val createdConnections = AtomicInteger()
    val statements = CopyOnWriteArrayList<String>()

    @Volatile
    var closeBehavior: CloseBehavior = CloseBehavior.NORMAL

    @Volatile
    var autoCommitBehavior: AutoCommitBehavior = AutoCommitBehavior.NORMAL

    @Volatile
    var beforeStatement: ((String) -> Unit)? = null

    /** 连接创建信号：连接真正建立后、越过写锁之前触发（供确认「线程已进入驱动」）。 */
    val connectionCreated = ConcurrentHashMap<String, CountDownLatch>()

    val jdbcUrl: String get() = "jdbc:sqlite:${database.absolutePath}"

    val driver: SerializedWriteSqliteDriver = SerializedWriteSqliteDriver(
        databaseFile = database,
        logger = driverLogger,
        properties = properties,
        nanoTime = nanoTime,
    ) { url, connectionProperties ->
        val real = DriverManager.getConnection(url, connectionProperties)
        realConnections += real
        createdConnections.incrementAndGet()
        connectionCreated[Thread.currentThread().name]?.countDown()
        proxiedConnection(real)
    }

    private fun proxiedConnection(real: Connection): Connection =
        Proxy.newProxyInstance(
            Connection::class.java.classLoader,
            arrayOf(Connection::class.java),
        ) { _, method, args ->
            handleConnectionCall(real, method, args)
        } as Connection

    private fun handleConnectionCall(real: Connection, method: Method, args: Array<Any?>?): Any? {
        if (method.name == "getAutoCommit") {
            when (autoCommitBehavior) {
                AutoCommitBehavior.NORMAL -> Unit
                AutoCommitBehavior.RETURN_FALSE -> return false
                AutoCommitBehavior.THROW -> throw SQLException(AUTO_COMMIT_FAILURE_MESSAGE)
            }
        }
        if (method.name == "prepareStatement" || method.name == "prepareCall") {
            val sql = args?.firstOrNull() as? String
            if (sql != null) {
                statements += sql
                beforeStatement?.invoke(sql)
            }
        }
        if (method.name == "close") {
            when (closeBehavior) {
                CloseBehavior.NORMAL -> {
                    real.close()
                    return null
                }

                CloseBehavior.THROW_AFTER_REAL_CLOSE -> {
                    real.close()
                    throw SQLException(CLOSE_FAILURE_MESSAGE)
                }

                CloseBehavior.THROW_WITHOUT_CLOSE -> throw SQLException(CLOSE_FAILURE_MESSAGE)
            }
        }
        return try {
            method.invoke(real, *(args ?: emptyArray()))
        } catch (error: InvocationTargetException) {
            throw error.targetException
        }
    }

    fun createProbeSchema() {
        driver.executeSql("CREATE TABLE $PROBE_TABLE(id INTEGER PRIMARY KEY AUTOINCREMENT, value TEXT NOT NULL)")
    }

    /** 用独立连接读回数据：驱动自己的连接在每次操作后都已关闭。 */
    fun probeValues(): List<String> = DriverManager.getConnection(jdbcUrl, externalProperties()).use { external ->
        external.prepareStatement("SELECT value FROM $PROBE_TABLE ORDER BY id").use { statement ->
            statement.executeQuery().use { rows ->
                buildList { while (rows.next()) add(rows.getString(1)) }
            }
        }
    }

    /** 用一个全新的驱动实例重新打开同一个数据库文件读取。 */
    fun probeValuesWithFreshDriver(): List<String> {
        val fresh = SerializedWriteSqliteDriver(database, RecordingLogger())
        return try {
            fresh.queryStrings("SELECT value FROM $PROBE_TABLE ORDER BY id")
        } finally {
            fresh.close()
        }
    }

    /** 释放被注入故障故意留下的真实连接（「关闭前即抛」路径），不污染后续用例。 */
    fun releaseLeakedConnections() {
        realConnections.forEach { connection ->
            runCatching { if (!connection.isClosed) connection.close() }
        }
    }

    fun close() {
        releaseLeakedConnections()
        capture?.close()
    }

    companion object {
        fun create(
            name: String,
            properties: Properties = testProperties(),
            // 默认真实单调时钟；只有需要给持锁区间一个**确定**数值的用例（L4）才注入可控时间源。
            nanoTime: () -> Long = System::nanoTime,
            // 走生产 StorageBackedLogger 路径（L5 的上下文捕获证据），默认走轻量替身。
            storageBackedLogging: Boolean = false,
        ): DriverHarness {
            val directory = createTempDirectory("db1-$name")
            val recording = RecordingLogger()
            val capture = if (storageBackedLogging) StorageBackedCapture(recording) else null
            return DriverHarness(
                database = directory.resolve("yanamix_cache.db").toFile(),
                properties = properties,
                nanoTime = nanoTime,
                recording = recording,
                capture = capture,
            )
        }
    }
}

/** 写锁角色记录：从日志中提取 [LogContext.EXTRA_DB_WRITE_ROLE] 非空的条目。 */
private data class RoleLog(val role: String, val entry: RecordedLog)

private fun lockObservations(harness: DriverHarness): List<RoleLog> = harness.recording.entries
    .mapNotNull { entry ->
        entry.context?.extras?.get(LogContext.EXTRA_DB_WRITE_ROLE)?.let { RoleLog(it, entry) }
    }

/**
 * 可推进的单调时间源：只在测试显式调用 [advance] 时前进。
 *
 * 用途是给持锁 / 等待区间一个**确定**数值。真实墙钟下这两个值可以合法地不足一毫秒（换算后为 0），
 * 那样无法区分「起点丢失」与「真的很快」。
 */
private class SteppedNanoTime {
    private val current = java.util.concurrent.atomic.AtomicLong(0L)

    fun now(): Long = current.get()

    fun advance(deltaNanos: Long) {
        current.addAndGet(deltaNanos)
    }
}

// ---------- 通用辅助 ----------

private fun testProperties(busyTimeoutMs: Int = 200, foreignKeys: Boolean = false): Properties =
    Properties().apply {
        setProperty("busy_timeout", busyTimeoutMs.toString())
        if (foreignKeys) setProperty("foreign_keys", "true")
    }

private fun externalProperties(): Properties = testProperties(busyTimeoutMs = 200)

private fun databaseUrl(directory: Path): String = "jdbc:sqlite:${directory.resolve("yanamix_cache.db").toAbsolutePath()}"

private fun namedDaemonExecutor(name: String): ExecutorService =
    Executors.newSingleThreadExecutor(namedDaemonThread(name))

/**
 * 具名**守护**线程工厂。守护是必需的：断言失败时可能有线程仍停在锁或门闩上，
 * 非守护线程会让测试 worker 的 JVM 永远退不出去（2026-09-25 实测过一次整个构建挂死）。
 */
private fun namedDaemonThread(name: String): ThreadFactory = ThreadFactory { runnable ->
    Thread(runnable, name).apply { isDaemon = true }
}

private fun countingListener(counter: AtomicInteger): Query.Listener = object : Query.Listener {
    override fun queryResultsChanged() {
        counter.incrementAndGet()
    }
}

/**
 * 启动一个只做一次写入的线程，并**确认它已停在驱动的写锁上**后才返回。
 *
 * 依据：该线程越过连接创建接缝之后，唯一可能 park 的位置就是驱动的 `ReentrantLock.lock()`
 * （写锁之外的路径不 park）。因此「已越过接缝 + 线程处于 WAITING」合起来是可靠的入队信号，
 * 不把线程启动顺序当成入队顺序。
 */
private fun startWriterParkedOnWriteLock(
    harness: DriverHarness,
    threadName: String,
    body: () -> Unit,
): Thread {
    val created = CountDownLatch(1)
    harness.connectionCreated[threadName] = created
    // 线程体失败必须被**记下来**再沿用原有诊断路径：否则测试体抛出的异常会被静默吞掉，只剩
    // 「未创建连接 / 未停在写锁上」这种间接症状，真实原因（例如 body 里某一步先抛了）无从看到。
    val bodyFailure = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
    val thread = Thread(
        {
            runCatching { body() }.onFailure { bodyFailure.set(it) }
        },
        threadName,
    ).apply { isDaemon = true }
    thread.start()
    check(created.await(30, TimeUnit.SECONDS)) {
        "线程 $threadName 未创建连接；线程体异常=${bodyFailure.get()?.toString() ?: "无"}"
    }

    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
    while (thread.state != Thread.State.WAITING && System.nanoTime() < deadline) {
        Thread.sleep(2)
    }
    check(thread.state == Thread.State.WAITING) {
        "线程 $threadName 未停在写锁上，状态=${thread.state}；" +
            "线程体异常=${bodyFailure.get()?.toString() ?: "无"}"
    }
    return thread
}

private fun SqlDriver.executeSql(sql: String) {
    execute(null, sql, 0, null)
}

private fun SqlDriver.queryLong(sql: String): Long = executeQuery(
    identifier = null,
    sql = sql,
    mapper = { cursor ->
        cursor.next().value
        QueryResult.Value(cursor.getLong(0) ?: 0L)
    },
    parameters = 0,
    binders = null,
).value

private fun SqlDriver.queryStrings(sql: String): List<String> = executeQuery(
    identifier = null,
    sql = sql,
    mapper = { cursor ->
        QueryResult.Value(buildList { while (cursor.next().value) add(cursor.getString(0).orEmpty()) })
    },
    parameters = 0,
    binders = null,
).value

private fun SqlDriver.countRows(table: String): Long = queryLong("SELECT COUNT(*) FROM $table")

private fun assertCloseFailureRecorded(harness: DriverHarness, outcome: String): List<RecordedLog> {
    val closeLogs = harness.logger.phase("close")
    assertTrue(closeLogs.isNotEmpty(), "关闭失败必须留 phase=close 日志")
    assertTrue(closeLogs.all { it.level == LogLevel.Error }, "关闭失败必须记 Error：${closeLogs.map { it.level }}")
    val extras = assertNotNull(closeLogs.first().context?.extras)
    assertEquals(
        outcome,
        extras[LogContext.EXTRA_DB_WRITE_OUTCOME],
        "关闭失败日志必须写明结果状态；实际日志：${closeLogs.first().message}",
    )
    assertEquals(DRIVER_LOG_TAG, closeLogs.first().tag)
    return closeLogs
}

/** 事务经 `TransacterImpl`；写入语句同时触发 SQLDelight 的变更通知，与生产路径同形。 */
private class ProbeTransacter(driver: SqlDriver) : TransacterImpl(driver) {
    fun insert(value: String) {
        driver.execute(null, "INSERT INTO $PROBE_TABLE(value) VALUES (?)", 1) { bindString(0, value) }
        notifyQueries(PROBE_QUERY_ID) { it(PROBE_TABLE) }
    }

    fun count(): Long = driver.queryLong("SELECT COUNT(*) FROM $PROBE_TABLE")

    private companion object {
        const val PROBE_QUERY_ID = 1
    }
}
