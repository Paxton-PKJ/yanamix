package me.paxton.yanamix.data.cache

import app.cash.sqldelight.Query
import app.cash.sqldelight.Transacter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.JdbcDriver
import app.cash.sqldelight.driver.jdbc.JdbcPreparedStatement
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.util.Properties
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.getOrSet
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel

/**
 * 桌面缓存库驱动：写事务用 `BEGIN IMMEDIATE`，事务写入与事务外写入经**同一把公平写锁**排队，
 * 并在事务/语句结束时关闭连接。决策与保证边界见 ADR-0073，契约测试见 `SerializedWriteSqliteDriverTest`。
 *
 * 只支持**文件数据库**（构造参数即文件），因为本实现的前提是「同一进程内的多个线程经这一个驱动实例
 * 访问同一个库文件」；内存库每连接一个独立数据库，语义不等价。
 *
 * 与 SQLDelight 2.0.2 `JdbcSqliteDriver`（文件分支）的三处有意差异：
 * 1. `BEGIN IMMEDIATE` 取代字面量 `BEGIN TRANSACTION`（读后写不再有升级窗口）；
 * 2. 最外层事务结束时**关闭并移除**连接，而不是把连接留在打开它的线程上；
 * 3. 失败路径统一清理（关闭连接、移除引用、复位线程事务状态、释放写锁），
 *    提交失败不再把线程永久留在一个仍打开的事务上。
 *
 * 维护要求（ADR-0073）：升级 SQLDelight 或 sqlite-jdbc 后必须重跑本驱动的契约测试。
 */
internal class SerializedWriteSqliteDriver(
    databaseFile: File,
    private val logger: AppLogger,
    private val properties: Properties = Properties(),
    /**
     * WAL 锚连接开关（ADR-0074），默认关闭。
     *
     * 关闭只表示**不主动配置 WAL、不创建锚连接**，不会把已经是 WAL 的库改回 DELETE——日志模式持久在
     * 库文件里，不是连接级开关。因此回滚日志契约测试必须用独立新建的回滚日志库，不能复用生产工厂
     * 已经切到 WAL 的库。
     */
    private val walAnchor: Boolean = false,
    /**
     * 单调时间源接缝：默认 [System.nanoTime]，生产只有这一个取值。
     *
     * 为什么需要它：持锁时长与等待时长都用它在采样点之间做差，而真实墙钟下这两个值**可以合法地为 0**
     * （毫秒换算后）。若测试只能依赖真实时间，就无法区分「计时起点丢失（hold 被算成 0）」与「这次持锁
     * 真的不足一毫秒」——前者是缺陷，后者不是。注入后可给定明确区间做确定性断言。
     *
     * **必须排在 [connect] 之前**：`connect` 是尾随 lambda，把它挤到非末位会破坏所有既有调用点
     * （生产工厂与迁移测试都靠尾随 lambda 传接缝）。
     */
    private val nanoTime: () -> Long = System::nanoTime,
    /**
     * 连接创建接缝：生产走 [DriverManager]，测试注入 JDBC 代理以制造关闭故障并观测连接生命周期。
     * 生产只有这一个取值，故不是故障开关（工单 §4）。
     */
    private val connect: (String, Properties) -> Connection = ::openSqliteConnection,
) : JdbcDriver(), ReadSnapshotSqlDriver {
    private val url = "jdbc:sqlite:${databaseFile.absolutePath}"
    private val connections = ThreadLocal<Connection>()
    private val readTransactionConnection = ThreadLocal<Connection?>()
    private val listeners = linkedMapOf<String, MutableSet<Query.Listener>>()

    /** 应用级写锁。公平：等待者按到达顺序获得，避免长等待者被后来者反复插队。无等待超时。 */
    private val writeLock = ReentrantLock(true)

    /** 本次持锁的排队取样（按线程保存：等待者与持锁者不是同一线程）。 */
    private val lockObservation = ThreadLocal<WriteLockObservation?>()

    /** 测试接缝：写锁是否配置为公平锁（生产恒为 true，见 ADR-0073）。 */
    internal val writeLockIsFair: Boolean get() = writeLock.isFair

    /**
     * WAL 锚连接（ADR-0074）：构造期完成「请求 WAL → 读回实际模式 → 完整走一次读取」之后就绪，此后保持
     * **闲置**，直到 [close] 或进程结束。
     *
     * 它不进 [connections]、不参与任何业务事务或业务查询，[getConnection] 也从不返回它。存在的意义只有
     * 一个：让本进程始终有一条已就绪的连接，使业务短连接结束时不再反复成为「最后一条连接」而被 SQLite
     * 顺手清理掉 WAL 文件。
     */
    private var anchorConnection: Connection? = null

    /**
     * 锚连接关闭的**保存结果**。非 null 表示释放未确认：引用已移除、禁止复用，但既不重试也不再声称成功
     * ——之后每次 [close] 都据实重报这次失败（ADR-0074）。
     */
    private var anchorCloseFailure: Throwable? = null

    /** 测试接缝：当前持有的 WAL 锚连接；未开启锚连接、或已被 [close] 移除时为 null。 */
    internal val anchorConnectionOrNull: Connection? get() = anchorConnection

    init {
        if (walAnchor) anchorConnection = openWalAnchor()
    }

    /**
     * 关闭锚连接。
     *
     * **调用前提**（由调用方保证，本方法不检查）：该实例没有在途操作，不与业务读写并发调用。本方法不取消
     * 业务任务、也不等待其它调用方。
     *
     * - 没有锚连接时（[walAnchor] 为 false，或此前已确认关闭）是纯 no-op，与 SQLDelight 2.0.2 对文件
     *   数据库的 `JdbcSqliteDriver.close()` 行为一致；
     * - 关闭失败时抛出原异常，并把该结果保存下来：**引用先移除再关闭**，因此失败的连接绝不会再被任何路径
     *   复用；重复调用只重报这次失败，既不伪装成功也不隐式重试。
     *
     * 本阶段不接入应用退出流程（没有统一的 shutdown 排序），生产装配成功后锚连接按进程生命周期持有；
     * 见 ADR-0074。
     */
    override fun close() {
        anchorCloseFailure?.let { throw it }
        val connection = anchorConnection ?: return
        anchorConnection = null
        try {
            connection.close()
        } catch (failure: Throwable) {
            anchorCloseFailure = failure
            throw failure
        }
    }

    // ---------- 锚连接初始化 ----------

    /**
     * 取得并初始化锚连接：请求 WAL → 读回**实际**模式 → 完整走一次读取 → 就绪。
     *
     * 一次不重试、不自动改成另一种模式：连接创建失败（connect 尚未返回）只记录并抛原异常；connect 返回后
     * 任何一步失败都尝试关闭该连接（关闭异常 suppressed 到原异常），再抛原异常。
     *
     * 顺序要求：**先完成锚读取，再记「已就绪」**——不能先宣布就绪，再执行可能失败的读取。
     */
    private fun openWalAnchor(): Connection {
        val connection = try {
            connect(url, properties)
        } catch (failure: Throwable) {
            logJournalModeFailure(failure, actualJournalMode = null, releaseUnconfirmed = false)
            throw failure
        }

        var actualJournalMode: String? = null
        try {
            actualJournalMode = connection.requestWalJournalMode()
            connection.completeAnchorRead()
            val mode = actualJournalMode
            when {
                // 模式判断不区分大小写：SQLite 返回的是小写，但不把它当作可以依赖的约定。
                mode != null && mode.equals(JOURNAL_MODE_WAL, ignoreCase = true) -> logJournalModeReady(mode)
                mode != null && mode.lowercase() in PERSISTENT_ROLLBACK_JOURNAL_MODES -> logJournalModeFallback(mode)
                else -> throw IllegalStateException(unsupportedJournalModeMessage(mode))
            }
            return connection
        } catch (failure: Throwable) {
            val closeFailure = closeAnchorConnection(connection)
            failure.attachSuppressed(closeFailure)
            logJournalModeFailure(failure, actualJournalMode, releaseUnconfirmed = closeFailure != null)
            throw failure
        }
    }

    /**
     * `PRAGMA journal_mode=WAL`，返回 SQLite 实际给出的模式。
     *
     * 无结果或空值一律返回 null——**不用 `delete` 或 `wal` 冒充**：模式判断只认读到的值，读不到就是读不到。
     */
    private fun Connection.requestWalJournalMode(): String? =
        prepareStatement(REQUEST_WAL_JOURNAL_MODE).use { statement ->
            statement.executeQuery().use { rows -> if (rows.next()) rows.getString(1) else null }
        }

    /**
     * 完整走完一次读取：语句与游标都要正常结束并关闭。
     *
     * INFO：打开 WAL 数据库后完成一次读取，WAL 文件生命周期才按预期保持；只执行 pragma 不读，短连接结束
     * 时仍会走「最后一条连接」的清理路径。因此这一步不是可选的装饰，也不能留下活动游标——未结束的读事务
     * 会阻挡 checkpoint 回填与 WAL 重置。
     */
    private fun Connection.completeAnchorRead() {
        prepareStatement(ANCHOR_READ).use { statement ->
            statement.executeQuery().use { rows -> rows.next() }
        }
    }

    /** 一次尝试，不新增重试。 */
    private fun closeAnchorConnection(connection: Connection): Throwable? = try {
        connection.close()
        null
    } catch (failure: Throwable) {
        failure
    }

    override fun getConnection(): Connection = connections.getOrSet { connect(url, properties) }

    override fun closeConnection(connection: Connection) {
        // ConnectionManager 的接口实现。本驱动自己的语句路径统一走 releaseConnection 以便处置关闭异常；
        // 走到这里说明有路径绕过了自有实现，关闭失败必须如实记 Error，不能静默丢弃。
        releaseConnection(connection)?.let { failure ->
            logWriteFailure(phase = PHASE_CLOSE, outcome = OUTCOME_UNCONFIRMED, error = failure)
        }
    }

    // ---------- 只读快照事务 ----------

    /**
     * 在非阻塞只读快照事务内执行 [body]（`PRAGMA query_only = ON` + `BEGIN DEFERRED TRANSACTION`）。
     *
     * - 不获取 [writeLock]，允许与在途写事务在 WAL 模式下并发读取同一快照；
     * - 当前线程若已处于外层只读事务或写事务中，则直接复用外层事务与连接；
     * - 事务结束（正常返回或异常抛出）时一律结束事务并关闭连接，不留长活读游标阻挡 WAL checkpoint（ADR-0074）；
     * - 活动只读事务内禁止任何写语句（[execute]）或写事务（[newTransaction] / [beginTransaction]）。
     */
    override fun <R> withReadTransaction(body: () -> R): R {
        if (readTransactionConnection.get() != null || transaction != null) {
            return body()
        }
        val connection = connect(url, properties)
        var transactionStarted = false
        var bodyFailure: Throwable? = null
        try {
            connection.prepareStatement(ENABLE_QUERY_ONLY).use(PreparedStatement::execute)
            connection.prepareStatement(BEGIN_DEFERRED_TRANSACTION).use(PreparedStatement::execute)
            transactionStarted = true
            readTransactionConnection.set(connection)
            return body()
        } catch (error: Throwable) {
            bodyFailure = error
            throw error
        } finally {
            readTransactionConnection.remove()
            val endFailure = if (transactionStarted) {
                if (bodyFailure == null) endReadTransactionStatement(connection) else rollbackStatement(connection)
            } else {
                null
            }
            val closeFailure = closeReadConnection(connection)
            if (bodyFailure != null) {
                bodyFailure.attachSuppressed(endFailure)
                bodyFailure.attachSuppressed(closeFailure)
            } else {
                if (endFailure != null) {
                    logReadFailure(phase = PHASE_COMMIT, error = endFailure, additionalCloseFailure = closeFailure)
                } else if (closeFailure != null) {
                    logReadFailure(phase = PHASE_CLOSE, error = closeFailure)
                }
            }
        }
    }

    // ---------- 事务 ----------

    override fun newTransaction(): QueryResult<Transacter.Transaction> {
        check(readTransactionConnection.get() == null) {
            "Cannot start a write transaction inside an active read-only snapshot transaction."
        }
        return super.newTransaction()
    }

    override fun Connection.beginTransaction() {
        check(readTransactionConnection.get() == null) {
            "Cannot start a write transaction inside an active read-only snapshot transaction."
        }
        // 只有最外层事务会走到这里（JdbcDriver.newTransaction 仅在 enclosing == null 时调用），
        // 因此下面的失败复位与解锁都只作用于最外层。
        //
        // autoCommit 前置检查也在清理范围内：它失败时父类已经设好事务对象，连接也已经建出来了，
        // 不清就会留下「线程停在一个打不开的事务上 + 连接引用不清理」的状态。
        var beginFailure: Throwable? = null
        var writeLockAcquired = false
        try {
            check(autoCommit) {
                "Expected autoCommit to be true by default. For compatibility with SQLDelight make sure it is " +
                    "set to true when returning a connection from [JdbcDriver.getConnection()]"
            }
            acquireWriteLock()
            writeLockAcquired = true
            prepareStatement(BEGIN_IMMEDIATE_TRANSACTION).use(PreparedStatement::execute)
        } catch (error: Throwable) {
            beginFailure = error
        }
        if (beginFailure == null) return

        val closeFailure = releaseConnection(this)
        transaction = null
        // 只有本次**确实取得**过写锁才释放：检查在取锁之前失败时无条件 unlock 会抛 IllegalMonitorStateException，
        // 顶替掉真正的失败原因。
        if (writeLockAcquired) releaseWriteLock()
        logWriteFailure(
            phase = PHASE_BEGIN,
            outcome = OUTCOME_SQL_FAILED,
            error = beginFailure,
            additionalFailures = listOfNotNull(
                closeFailure?.let { AdditionalFailure(PHASE_CLOSE, OUTCOME_SQL_FAILED, it) },
            ),
        )
        throw beginFailure.apply { attachSuppressed(closeFailure) }
    }

    override fun Connection.endTransaction() {
        var commitFailure: Throwable? = null
        try {
            prepareStatement(END_TRANSACTION).use(PreparedStatement::execute)
        } catch (error: Throwable) {
            commitFailure = error
        }

        if (commitFailure != null) {
            // 提交失败：不通知、不 afterCommit（异常抛出后 SQLDelight 的 postTransactionCleanup 不会执行到
            // 通知分支）。回滚只尝试一次，不做补偿重试。
            val rollbackFailure = rollbackStatement(this)
            val closeFailure = releaseConnection(this)
            transaction = null
            releaseWriteLock()
            logWriteFailure(
                phase = PHASE_COMMIT,
                outcome = OUTCOME_SQL_FAILED,
                error = commitFailure,
                additionalFailures = listOfNotNull(
                    rollbackFailure?.let { AdditionalFailure(PHASE_ROLLBACK, OUTCOME_UNCONFIRMED, it) },
                    closeFailure?.let { AdditionalFailure(PHASE_CLOSE, OUTCOME_SQL_FAILED, it) },
                ),
            )
            throw commitFailure.apply {
                attachSuppressed(rollbackFailure)
                attachSuppressed(closeFailure)
            }
        }

        // 提交已经成功。此后的关闭失败属于**资源清理失败**，不是提交失败：不回滚、不抛，
        // 让 SQLDelight 照常执行通知与 afterCommit。
        val closeFailure = releaseConnection(this)
        transaction = null
        releaseWriteLock()
        if (closeFailure != null) {
            logWriteFailure(phase = PHASE_CLOSE, outcome = OUTCOME_COMMITTED, error = closeFailure)
        }
    }

    override fun Connection.rollbackTransaction() {
        val rollbackFailure = rollbackStatement(this)
        val closeFailure = releaseConnection(this)
        transaction = null
        releaseWriteLock()

        // 本方法**从不抛出**：它由 SQLDelight 在 finally 里调用，抛出会顶替事务体的原异常（ADR-0073 §7）。
        val rollbackOutcome = if (rollbackFailure == null) OUTCOME_ROLLED_BACK else OUTCOME_UNCONFIRMED
        when {
            rollbackFailure != null -> logWriteFailure(
                phase = PHASE_ROLLBACK,
                outcome = rollbackOutcome,
                error = rollbackFailure,
                additionalFailures = listOfNotNull(
                    closeFailure?.let { AdditionalFailure(PHASE_CLOSE, rollbackOutcome, it) },
                ),
            )

            closeFailure != null ->
                logWriteFailure(phase = PHASE_CLOSE, outcome = OUTCOME_ROLLED_BACK, error = closeFailure)
        }
    }

    // ---------- 事务外语句 ----------

    override fun execute(
        identifier: Int?,
        sql: String,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<Long> {
        check(readTransactionConnection.get() == null) {
            "Cannot execute a write statement inside an active read-only snapshot transaction."
        }
        if (transaction != null) return super.execute(identifier, sql, parameters, binders)
        return withStandaloneConnection(holdWriteLock = true) { connection ->
            QueryResult.Value(
                connection.prepareStatement(sql).use { statement ->
                    JdbcPreparedStatement(statement).apply { if (binders != null) binders() }.execute()
                },
            )
        }
    }

    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> {
        readTransactionConnection.get()?.let { connection ->
            return connection.prepareStatement(sql).use { statement ->
                JdbcPreparedStatement(statement)
                    .apply { if (binders != null) binders() }
                    .executeQuery(mapper)
            }
        }
        // 读不取写锁：本单只串行化写入（ADR-0073 §3）。
        if (transaction != null) return super.executeQuery(identifier, sql, mapper, parameters, binders)
        return withStandaloneConnection(holdWriteLock = false) { connection ->
            JdbcPreparedStatement(connection.prepareStatement(sql))
                .apply { if (binders != null) binders() }
                .executeQuery(mapper)
        }
    }

    /**
     * 事务外语句的完整生命周期：建连接 →（写语句）取写锁 → 执行 → 关闭并移除连接 → 释放写锁。
     *
     * 结果判断分开：SQL 失败时关闭异常只作**附加**异常；SQL 成功时关闭失败记 Error 但**不**把清理失败
     * 报成 SQL 失败——自动提交的写入已经完成，SQLDelight 随后的变更通知必须照常发出。
     */
    private fun <T> withStandaloneConnection(holdWriteLock: Boolean, block: (Connection) -> T): T {
        val connection = getConnection()
        if (holdWriteLock) acquireWriteLock()

        var sqlFailure: Throwable? = null
        try {
            return block(connection)
        } catch (error: Throwable) {
            sqlFailure = error
            throw error
        } finally {
            val closeFailure = releaseConnection(connection)
            if (holdWriteLock) releaseWriteLock()
            if (closeFailure != null) {
                sqlFailure?.attachSuppressed(closeFailure)
                logWriteFailure(
                    phase = PHASE_CLOSE,
                    outcome = if (sqlFailure == null) OUTCOME_COMMITTED else OUTCOME_SQL_FAILED,
                    error = closeFailure,
                )
            }
        }
    }

    // ---------- 写锁 ----------

    /**
     * 取得写锁并记录本次排队取样。
     *
     * 竞争信号来自「到达时锁已被持有」这一取样：**没有阈值**，但存在竞态——它是采样观测，
     * 不是完整排队审计，也不参与锁的获取与释放。不使用可插队的无参 `tryLock()`。
     */
    private fun acquireWriteLock() {
        val lockedOnArrival = writeLock.isLocked
        val queuedOnArrival = writeLock.queueLength
        val startNanos = nanoTime()
        writeLock.lock()
        val acquiredAtNanos = nanoTime()
        // 每次成功取得写锁都保存起点，**不只在有竞争时**：否则「从未等待过的持锁者」在释放时没有
        // 可比对的起点，它的持锁时长只能被当成 0（工单 §4.2）。保存状态本身不产生日志。
        lockObservation.set(
            WriteLockObservation(
                contendedOnArrival = lockedOnArrival,
                queuedOnArrival = queuedOnArrival,
                waitedNanos = acquiredAtNanos - startNanos,
                acquiredAtNanos = acquiredAtNanos,
            ),
        )
    }

    /**
     * 释放写锁并（按需）记录本次持锁区间。
     *
     * 处理顺序（工单 §4.3）：先取释放前采样 → 保持原有清理与解锁 → 清除当前线程观测状态 → **解锁之后**
     * 才发日志。原因是日志可能阻塞，放在解锁前会把「写日志」算进持锁时间，也会占着锁不放。
     *
     * 角色决策表（两个取样合起来决定记不记、记成什么）：
     *
     * | 到达时有竞争 | 释放前有等待者 | 记录 |
     * |---|---|---|
     * | 否 | 否 | 不记 |
     * | 是 | 否 | 一条 waiter |
     * | 否 | 是 | 一条 holder |
     * | 是 | 是 | 一条 waiter（保留 waiting），不另记 holder |
     *
     * 第四行是关键：既等待过、又挡住了后继的操作**仍记 waiter**——等待信息只能由它保留，而「它挡住了别人」
     * 已经由 waiting 字段表达。每个**持锁区间**最多一条，不是整个业务请求最多一条（一个请求可能含多个写入
     * 区间）。waiter / holder 是**本条采样记录**的角色，不是线程的永久身份。
     */
    private fun releaseWriteLock() {
        val record = lockObservation.get()
        // 释放前的等待者数量：在 unlock **之前**取样（解锁后队列会被唤醒，取样值就失真了）。
        val waitingOnRelease = writeLock.queueLength
        // 持锁区间同样在 unlock 之前取样：解锁是本次持锁的终点，取样晚于它会把唤醒成本算进来。
        val holdNanos = if (record == null) 0L else nanoTime() - record.acquiredAtNanos
        try {
            writeLock.unlock()
        } finally {
            lockObservation.remove()
        }

        if (record == null) return
        when {
            record.contendedOnArrival ->
                logWaiterObservation(record, waitersOnRelease = waitingOnRelease, holdNanos = holdNanos)

            waitingOnRelease > 0 ->
                logHolderObservation(waitersOnRelease = waitingOnRelease, holdNanos = holdNanos)

            else -> Unit
        }
    }

    // ---------- 连接清理 ----------

    /**
     * 关闭连接并移除线程引用，返回关闭异常（成功为 null）。
     *
     * **引用移除在 finally 中完成**：关闭抛异常时也绝不把状态不可信的连接再次交给 [getConnection]。
     * 但「引用已清理」不等于「底层资源已释放」——关闭抛异常时底层可能仍开着，日志如实这样写。
     */
    private fun releaseConnection(connection: Connection): Throwable? {
        var failure: Throwable? = null
        try {
            if (connections.get() !== connection) {
                // 保留 2.0.2 的线程归属检查：连接只能由打开它的线程关闭。
                throw IllegalStateException("Connections must be closed on the thread that opened them")
            }
            connection.close()
        } catch (error: Throwable) {
            failure = error
        } finally {
            if (connections.get() === connection) connections.remove()
        }
        return failure
    }

    /** 一次尝试，不新增重试循环。 */
    private fun rollbackStatement(connection: Connection): Throwable? = try {
        connection.prepareStatement(ROLLBACK_TRANSACTION).use(PreparedStatement::execute)
        null
    } catch (error: Throwable) {
        error
    }

    private fun endReadTransactionStatement(connection: Connection): Throwable? = try {
        connection.prepareStatement(END_TRANSACTION).use(PreparedStatement::execute)
        null
    } catch (error: Throwable) {
        error
    }

    private fun closeReadConnection(connection: Connection): Throwable? = try {
        connection.close()
        null
    } catch (error: Throwable) {
        error
    }

    private fun Throwable.attachSuppressed(additional: Throwable?) {
        if (additional == null || additional === this) return
        addSuppressed(additional)
    }

    // ---------- 监听（与 2.0.2 同形：同步保护的集合，复制后在集合锁外回调） ----------

    override fun addListener(vararg queryKeys: String, listener: Query.Listener) {
        synchronized(listeners) {
            queryKeys.forEach { listeners.getOrPut(it) { linkedSetOf() }.add(listener) }
        }
    }

    override fun removeListener(vararg queryKeys: String, listener: Query.Listener) {
        synchronized(listeners) {
            queryKeys.forEach { listeners[it]?.remove(listener) }
        }
    }

    override fun notifyListeners(vararg queryKeys: String) {
        val listenersToNotify = linkedSetOf<Query.Listener>()
        synchronized(listeners) {
            queryKeys.forEach { listeners[it]?.let(listenersToNotify::addAll) }
        }
        listenersToNotify.forEach(Query.Listener::queryResultsChanged)
    }

    // ---------- 日志 ----------

    private fun logWaiterObservation(
        observation: WriteLockObservation,
        waitersOnRelease: Int,
        holdNanos: Long,
    ) {
        val waitMs = observation.waitedNanos / NANOS_PER_MILLI
        val holdMs = holdNanos / NANOS_PER_MILLI
        logger.log(
            level = LogLevel.Verbose,
            tag = LOG_TAG,
            // message 原文一字不改（ADR-0073 §8 已发布的口径与用户已读过的形态）。
            message = when (AppLanguageSettings.lockedDisplayLanguage) {
                AppDisplayLanguage.SimplifiedChinese ->
                    "数据库写入排队：wait=${waitMs}ms; queued=${observation.queuedOnArrival}; " +
                        "hold=${holdMs}ms; waiting=$waitersOnRelease"
                else ->
                    "Database write queued: wait=${waitMs}ms; queued=${observation.queuedOnArrival}; " +
                        "hold=${holdMs}ms; waiting=$waitersOnRelease"
            },
            context = LogContext(
                // domain 留空：驱动层无从知道自己服务于哪个业务域（同 LogContext.domain 对传输层的理由）。
                domain = null,
                operation = writeOperation(),
                extras = mapOf(
                    LogContext.EXTRA_DB_WRITE_ROLE to LogContext.DB_WRITE_ROLE_WAITER,
                    LogContext.EXTRA_DB_WRITE_WAIT_MS to waitMs.toString(),
                    LogContext.EXTRA_DB_WRITE_QUEUED to observation.queuedOnArrival.toString(),
                    LogContext.EXTRA_DB_WRITE_HOLD_MS to holdMs.toString(),
                    LogContext.EXTRA_DB_WRITE_WAITING to waitersOnRelease.toString(),
                ),
            ),
        )
    }

    /**
     * 持锁方记录：本次到达时**没有**竞争，但释放前已有等待者——即「这条写挡住了别人」。
     *
     * 为什么需要它（工单 §4.1）：DB.1 只在「到达时锁已被占用」时记录，于是**从未等待过的持锁者**一条
     * 日志都不产生，无从看出是谁挡住了后来者；可观测性只覆盖了队列的一侧。
     *
     * **不伪造没有采集意义的字段**：`wait_ms`（本次根本没等）与 `queued`（到达时队列为空）都不写。
     *
     * 它**不是**完整的阻塞审计，文档与使用都不得据此推断：并非所有竞争都必然被记录（两个取样都无信号时
     * 不记）、日志在解锁后才落盘（前后顺序可能与锁顺序不同）、一条 waiter 后面相邻的 holder 不必然是
     * 挡它的那一个、waiter 的全部等待时间也不等于某一条 holder 的持锁时间。
     */
    private fun logHolderObservation(waitersOnRelease: Int, holdNanos: Long) {
        val holdMs = holdNanos / NANOS_PER_MILLI
        logger.log(
            level = LogLevel.Verbose,
            tag = LOG_TAG,
            // 新文案：走当前应用展示语言分支，不硬编码单一语言（AGENTS 全局 i18n 前提）。
            message = when (AppLanguageSettings.lockedDisplayLanguage) {
                AppDisplayLanguage.SimplifiedChinese ->
                    "数据库写入持锁：hold=${holdMs}ms; waiting=$waitersOnRelease"
                else ->
                    "Database write held the lock: hold=${holdMs}ms; waiting=$waitersOnRelease"
            },
            context = LogContext(
                domain = null,
                operation = writeOperation(),
                extras = mapOf(
                    LogContext.EXTRA_DB_WRITE_ROLE to LogContext.DB_WRITE_ROLE_HOLDER,
                    LogContext.EXTRA_DB_WRITE_HOLD_MS to holdMs.toString(),
                    LogContext.EXTRA_DB_WRITE_WAITING to waitersOnRelease.toString(),
                ),
            ),
        )
    }

    /**
     * 写入失败日志。BEGIN / COMMIT 记 Warning（写没能完成，属可预期的失败面），
     * rollback / close 记 Error（回滚或资源释放未完成，属需要排查的缺陷面）；
     * 关闭异常一律另记一条 Error，绝不只体现在排队 Verbose 里。
     */
    private fun logWriteFailure(
        phase: String,
        outcome: String,
        error: Throwable,
        additionalFailures: List<AdditionalFailure> = emptyList(),
    ) {
        // 回滚失败**且**连接也关不掉时，必须明确「回滚及资源释放未确认」：此时不能宣称底层数据库已恢复。
        val resourcesUnconfirmed = phase == PHASE_ROLLBACK && additionalFailures.any { it.phase == PHASE_CLOSE }
        logWriteFailureEntry(phase, outcome, error, resourcesUnconfirmed)
        additionalFailures.forEach { additional ->
            logWriteFailureEntry(additional.phase, additional.outcome, additional.error, resourcesUnconfirmed = false)
        }
    }

    private fun logWriteFailureEntry(
        phase: String,
        outcome: String,
        error: Throwable,
        resourcesUnconfirmed: Boolean,
    ) {
        val description = "${error::class.simpleName}: ${error.message}"
        logger.log(
            level = when (phase) {
                PHASE_BEGIN, PHASE_COMMIT -> LogLevel.Warning
                else -> LogLevel.Error
            },
            tag = LOG_TAG,
            message = when (AppLanguageSettings.lockedDisplayLanguage) {
                AppDisplayLanguage.SimplifiedChinese -> buildString {
                    append("数据库写入 ").append(phase).append(" 失败：outcome=").append(outcome)
                    if (resourcesUnconfirmed) append("（回滚及资源释放未确认）")
                    append("; ").append(description)
                }

                else -> buildString {
                    append("Database write ").append(phase).append(" failed: outcome=").append(outcome)
                    if (resourcesUnconfirmed) append(" (rollback and resource release unconfirmed)")
                    append("; ").append(description)
                }
            },
            cause = error,
            context = LogContext(
                domain = null,
                operation = writeOperation(),
                extras = mapOf(
                    LogContext.EXTRA_DB_WRITE_PHASE to phase,
                    LogContext.EXTRA_DB_WRITE_OUTCOME to outcome,
                ),
            ),
        )
    }

    private fun writeOperation(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> "数据库写入"
        else -> "Database write"
    }

    private fun logReadFailure(
        phase: String,
        error: Throwable,
        additionalCloseFailure: Throwable? = null,
    ) {
        logReadFailureEntry(phase = phase, error = error)
        if (additionalCloseFailure != null) {
            logReadFailureEntry(phase = PHASE_CLOSE, error = additionalCloseFailure)
        }
    }

    private fun logReadFailureEntry(phase: String, error: Throwable) {
        val description = "${error::class.simpleName}: ${error.message}"
        logger.log(
            level = LogLevel.Error,
            tag = LOG_TAG,
            message = when (AppLanguageSettings.lockedDisplayLanguage) {
                AppDisplayLanguage.SimplifiedChinese ->
                    "数据库只读事务 $phase 失败：$description"
                else ->
                    "Database read transaction $phase failed: $description"
            },
            cause = error,
            context = LogContext(
                domain = null,
                operation = readOperation(),
                extras = mapOf(LogContext.EXTRA_DB_WRITE_PHASE to phase),
            ),
        )
    }

    private fun readOperation(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> "数据库读取"
        else -> "Database read"
    }

    // ---------- 日志：日志模式 ----------

    /**
     * WAL 就绪：**每个驱动实例恰好一条 Info**。
     *
     * 它只说明锚连接已就绪，**不表示随后可能失败的 schema 初始化已经成功**；`journal_size_limit` 在这里
     * 报的是**配置值**（连接属性是否真的生效由契约测试读回验证）。
     */
    private fun logJournalModeReady(actualJournalMode: String) {
        val journalSizeLimit = properties.getProperty(SQLITE_JOURNAL_SIZE_LIMIT_PROPERTY)
        logger.log(
            level = LogLevel.Info,
            tag = LOG_TAG,
            message = when (AppLanguageSettings.lockedDisplayLanguage) {
                AppDisplayLanguage.SimplifiedChinese -> buildString {
                    append("数据库日志模式：锚连接已就绪；journal_mode=").append(actualJournalMode)
                    if (journalSizeLimit != null) append("；journal_size_limit=").append(journalSizeLimit)
                }

                else -> buildString {
                    append("Database journal mode: anchor connection ready; journal_mode=").append(actualJournalMode)
                    if (journalSizeLimit != null) append("; journal_size_limit=").append(journalSizeLimit)
                }
            },
            context = LogContext(
                domain = null,
                operation = journalModeOperation(),
                extras = mapOf(LogContext.EXTRA_DB_JOURNAL_MODE to actualJournalMode),
            ),
        )
    }

    /**
     * 明确回退：读到已支持的持久回滚日志模式。构造成功、继续运行，但风险必须写在日志里——
     * 「悄悄退回了回滚日志」与「真的是 WAL」不能只靠推测区分。
     */
    private fun logJournalModeFallback(actualJournalMode: String) {
        logger.log(
            level = LogLevel.Error,
            tag = LOG_TAG,
            message = when (AppLanguageSettings.lockedDisplayLanguage) {
                AppDisplayLanguage.SimplifiedChinese ->
                    "数据库日志模式回退：请求 journal_mode=$JOURNAL_MODE_WAL，实际 $actualJournalMode；" +
                        "继续以回滚日志运行——写入协调仍有效，但读者阻挡提交的风险仍在"

                else ->
                    "Database journal mode fallback: requested journal_mode=$JOURNAL_MODE_WAL, " +
                        "actual $actualJournalMode; continuing with a rollback journal — write coordination " +
                        "still applies, but readers can still block commits"
            },
            context = LogContext(
                domain = null,
                operation = journalModeOperation(),
                extras = mapOf(LogContext.EXTRA_DB_JOURNAL_MODE to actualJournalMode),
            ),
        )
    }

    /**
     * 初始化失败：Error 一条，cause 为原异常。
     *
     * **模式确实读到过才写 `db.journal_mode`**：没读到就不写这个键，绝不用默认值顶替。
     * [releaseUnconfirmed] 为真表示锚连接关闭也失败了——此时「引用已清理」与「底层资源已释放」必须分开说。
     */
    private fun logJournalModeFailure(
        failure: Throwable,
        actualJournalMode: String?,
        releaseUnconfirmed: Boolean,
    ) {
        val description = "${failure::class.simpleName}: ${failure.message}"
        logger.log(
            level = LogLevel.Error,
            tag = LOG_TAG,
            message = when (AppLanguageSettings.lockedDisplayLanguage) {
                AppDisplayLanguage.SimplifiedChinese -> buildString {
                    append("数据库日志模式初始化失败")
                    if (releaseUnconfirmed) append("（锚连接释放未确认）")
                    append("：").append(description)
                }

                else -> buildString {
                    append("Database journal mode initialization failed")
                    if (releaseUnconfirmed) append(" (anchor connection release unconfirmed)")
                    append(": ").append(description)
                }
            },
            cause = failure,
            context = LogContext(
                domain = null,
                operation = journalModeOperation(),
                extras = actualJournalMode?.let { mapOf(LogContext.EXTRA_DB_JOURNAL_MODE to it) },
            ),
        )
    }

    /**
     * `off` / `memory` / 未知值 / 无有效返回的理由：本库要求**持久且可恢复**的日志模式，
     * 这些结果不满足该约束，因此不能笼统当成安全回退（依据是持久性与恢复契约，不是任意配置上限）。
     */
    private fun unsupportedJournalModeMessage(actualJournalMode: String?): String {
        val supportedModes = (PERSISTENT_ROLLBACK_JOURNAL_MODES + JOURNAL_MODE_WAL).sorted().joinToString("/")
        return when (AppLanguageSettings.lockedDisplayLanguage) {
            AppDisplayLanguage.SimplifiedChinese ->
                "数据库日志模式不受支持：实际 journal_mode=${actualJournalMode ?: "无有效返回"}；" +
                    "本库要求持久且可恢复的日志模式（$supportedModes），不自动改成另一种模式重试"

            else ->
                "Unsupported database journal mode: actual journal_mode=" +
                    "${actualJournalMode ?: "no valid result"}; this database requires a persistent, " +
                    "recoverable journal mode ($supportedModes)"
        }
    }

    private fun journalModeOperation(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> "数据库日志模式"
        else -> "Database journal mode"
    }

    private class WriteLockObservation(
        val contendedOnArrival: Boolean,
        val queuedOnArrival: Int,
        val waitedNanos: Long,
        val acquiredAtNanos: Long,
    )

    private class AdditionalFailure(val phase: String, val outcome: String, val error: Throwable)

    private companion object {
        const val LOG_TAG = "SerializedWriteSqliteDriver"
        const val BEGIN_IMMEDIATE_TRANSACTION = "BEGIN IMMEDIATE TRANSACTION"
        const val BEGIN_DEFERRED_TRANSACTION = "BEGIN DEFERRED TRANSACTION"
        const val ENABLE_QUERY_ONLY = "PRAGMA query_only = ON"
        const val END_TRANSACTION = "END TRANSACTION"
        const val ROLLBACK_TRANSACTION = "ROLLBACK TRANSACTION"
        const val REQUEST_WAL_JOURNAL_MODE = "PRAGMA journal_mode=WAL"

        /**
         * 锚连接的完整读取。**必须真正走完并关闭游标**：它既让 WAL 文件的保留行为按预期生效
         * （实验：只执行 pragma 不读时短连接关闭后 `-wal` 不保留），又必须不留活动读快照
         * （未结束的读事务会阻挡 checkpoint 回填与 WAL 重置）。
         */
        const val ANCHOR_READ = "SELECT count(*) FROM sqlite_master"
        const val JOURNAL_MODE_WAL = "wal"

        /** 已支持的持久回滚日志模式：仍满足持久与恢复契约，可以继续运行（记 Error）。 */
        val PERSISTENT_ROLLBACK_JOURNAL_MODES = setOf("delete", "truncate", "persist")
        const val PHASE_BEGIN = "begin"
        const val PHASE_COMMIT = "commit"
        const val PHASE_ROLLBACK = "rollback"
        const val PHASE_CLOSE = "close"
        const val OUTCOME_COMMITTED = "committed"
        const val OUTCOME_ROLLED_BACK = "rolled_back"
        const val OUTCOME_SQL_FAILED = "sql_failed"
        const val OUTCOME_UNCONFIRMED = "unconfirmed"
        const val NANOS_PER_MILLI = 1_000_000L
    }
}

/** 生产唯一的连接创建实现；[SerializedWriteSqliteDriver] 与生产工厂的接缝默认值都用它。 */
internal fun openSqliteConnection(url: String, properties: Properties): Connection =
    DriverManager.getConnection(url, properties)
