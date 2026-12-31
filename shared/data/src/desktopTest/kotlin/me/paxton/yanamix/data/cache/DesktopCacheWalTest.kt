package me.paxton.yanamix.data.cache

import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.util.Properties
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel

/**
 * DB.2（ADR-0074）契约测试：WAL 锚连接、日志模式结果、`journal_size_limit`、显式关闭与工厂失败清理。
 *
 * 覆盖面按工单 §4 的 W1–W13 组织，方法名前的 `wN` 即编号（E1 在 `SerializedWriteSqliteDriverTest`）。
 *
 * 四条纪律：
 * 1. 全部用**真实独立临时文件库**；生产路径用例必须经 [createDesktopCacheDriver]，不自己拼驱动装配。
 * 2. 不复用别的用例已经改过 journal mode 的文件；回滚日志场景一律新建独立库。
 * 3. 文件断言只在操作**明确完成之后**做，不用 sleep 等；需要交错时用门闩与明确状态。
 * 4. 失败注入一律经现有 connect 接缝 + 测试侧 JDBC 代理，生产侧没有任何故障开关。
 */
class DesktopCacheWalTest {
    // ---------- W1：生产新库以 WAL 运行 ----------

    /**
     * W1：生产工厂在全新目录上建库后，**外部连接**读回 `journal_mode` 为 wal，锚连接与业务连接读回的
     * `journal_size_limit` 都是配置值，且每个驱动实例恰好一条「锚连接已就绪」的 Info。
     */
    @Test
    fun w1ProductionFactoryCreatesNewDatabaseInWalWithConfiguredJournalSizeLimit() {
        val directory = createTempDirectory("db2-w1")
        val logger = WalRecordingLogger()
        val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), logger)
        try {
            assertIs<SerializedWriteSqliteDriver>(driver, "生产工厂必须产出 SerializedWriteSqliteDriver")

            externalConnection(directory).use { external ->
                assertEquals("wal", external.journalMode(), "生产建的新库必须真的落在 WAL 模式")
            }

            val anchor = assertNotNull(driver.anchorConnectionOrNull, "生产装配必须持有一条就绪的锚连接")
            assertEquals(
                WAL_JOURNAL_SIZE_LIMIT,
                anchor.singleLong("PRAGMA journal_size_limit"),
                "锚连接必须带 journal_size_limit 连接属性",
            )
            assertEquals(
                WAL_JOURNAL_SIZE_LIMIT,
                driver.singleLong("PRAGMA journal_size_limit"),
                "业务连接同样必须带 journal_size_limit 连接属性",
            )

            val infoLogs = logger.entries.filter { it.level == LogLevel.Info }
            assertEquals(1, infoLogs.size, "WAL 就绪必须恰好记一条 Info：${infoLogs.map { it.message }}")
            val ready = infoLogs.single()
            assertEquals(WAL_LOG_TAG, ready.tag)
            assertNull(ready.context?.domain, "驱动层无从知道自己服务于哪个业务域")
            assertEquals(
                WAL_LOG_MODE,
                ready.context?.extras?.get(LogContext.EXTRA_DB_JOURNAL_MODE),
                "Info 必须写明实际读到的日志模式",
            )
            assertTrue(
                ready.message.contains(WAL_JOURNAL_SIZE_LIMIT.toString()),
                "Info 必须写明 journal_size_limit 配置值，实际：${ready.message}",
            )
            assertNull(ready.cause)
        } finally {
            driver.close()
        }
    }

    // ---------- W2：旧回滚日志库与迁移 ----------

    /**
     * W2a：一个**当前版本的回滚日志库**被生产工厂重新打开后切到 WAL，数据与 `user_version` 不变。
     */
    @Test
    fun w2aProductionFactoryConvertsExistingRollbackJournalDatabaseToWal() {
        val directory = createTempDirectory("db2-w2a")
        val database = directory.resolve(CACHE_DATABASE_FILE_NAME)
        // 独立新库 + 当前 schema + 回滚日志模式（JdbcSqliteDriver 不设置 journal_mode，即 SQLite 默认）。
        JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}").use { setup ->
            initializeDesktopCacheSchema(setup, databaseExisted = false)
            setup.execute(
                null,
                "INSERT INTO CacheMetadata(cache_key, server_id, user_id, family_key, last_refresh_epoch_ms)" +
                    " VALUES ('db2-w2a', 's', 'u', 'browse', 1234)",
                0,
                null,
            )
        }
        externalConnection(directory).use { external ->
            assertEquals("delete", external.journalMode(), "前置：该库在工厂打开前必须是回滚日志模式")
        }

        val logger = WalRecordingLogger()
        val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), logger)
        try {
            assertIs<SerializedWriteSqliteDriver>(driver)
            externalConnection(directory).use { external ->
                assertEquals("wal", external.journalMode(), "既有回滚日志库必须被切到 WAL")
            }
            assertEquals(16L, driver.singleLong("PRAGMA user_version"), "user_version 不得因切 WAL 或迁移变化")
            assertEquals(1L, driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = 'db2-w2a'"))
            assertEquals(1234L, driver.singleLong("SELECT last_refresh_epoch_ms FROM CacheMetadata"))
            assertEquals(1, logger.entries.count { it.level == LogLevel.Info }, "切到 WAL 必须记一条就绪 Info")
        } finally {
            driver.close()
        }
    }

    /**
     * W2b：**新库分支**必须真的走「建库」而不是「迁移」。
     *
     * 这条断言的作用是钉住 `databaseExisted` 的计算时机：若它在驱动构造**之后**才算，锚连接已经把库文件
     * 创建出来，工厂就会按「旧库」处理——`readUserVersion` 读到 0、按遗留 v1 处理、对一张空库跑 `.sqm`
     * 迁移，于是必然以 `no such table` 失败。因此「新库构造必须成功且给出完整 schema」本身就能识别该错误，
     * 不需要额外断言表数量。
     */
    @Test
    fun w2bBrandNewDirectoryTakesTheCreateBranchNotTheMigrationBranch() {
        val directory = createTempDirectory("db2-w2b")
        val database = directory.resolve(CACHE_DATABASE_FILE_NAME)
        assertFalse(database.toFile().exists(), "前置：目录里不得已有库文件")

        val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), WalRecordingLogger())
        try {
            assertEquals(16L, driver.singleLong("PRAGMA user_version"))
            assertEquals(0L, driver.singleLong("SELECT COUNT(*) FROM CacheMetadata"), "新建库不得有数据行")
            externalConnection(directory).use { external ->
                assertEquals("wal", external.journalMode(), "新建库必须直接落在 WAL 模式")
            }
        } finally {
            driver.close()
        }

        // 与「直接 create」的参照库逐对象比对 sqlite_master：重放 .sqm 迁移链虽然也可能凑出可用 schema，
        // 但那不是「新库用 Schema.create 建出来」这件事本身，两者不得被当成等价。
        val reference = createTempDirectory("db2-w2b-reference")
        SerializedWriteSqliteDriver(
            databaseFile = reference.resolve(CACHE_DATABASE_FILE_NAME).toFile(),
            logger = WalRecordingLogger(),
        ).use { referenceDriver ->
            initializeDesktopCacheSchema(referenceDriver, databaseExisted = false)
        }
        assertEquals(
            schemaSnapshot(reference),
            schemaSnapshot(directory),
            "新库的 schema 必须由 Schema.create 产出，而不是由迁移链重放出来",
        )
    }

    /**
     * W2c：一个 **schema 11 的回滚日志库** 经生产工厂打开后，顺序走完 11→12（11.sqm）→13（12.sqm）
     * 并切到 WAL，保留既有数据，PR #29 索引与 PR #36 引用表/索引全部生效且 `PRAGMA integrity_check == ok`。
     */
    @Test
    fun w2cProductionFactoryMigratesSchemaElevenRollbackDatabaseToSchemaThirteenInWal() {
        val directory = createTempDirectory("db2-w2c-v11-to-v13")
        val database = directory.resolve(CACHE_DATABASE_FILE_NAME)
        Files.copy(File("src/commonMain/sqldelight/databases/1.db").toPath(), database)
        JdbcSqliteDriver("jdbc:sqlite:${database.toAbsolutePath()}").use { setup ->
            YanamixCache.Schema.migrate(setup, 1L, 11L)
            setup.execute(null, "PRAGMA user_version = 11", 0, null)
            setup.execute(
                null,
                "INSERT INTO CacheMetadata(cache_key, server_id, user_id, family_key, last_refresh_epoch_ms)" +
                    " VALUES ('db2-w2c', 's', 'u', 'browse', 5678)",
                0,
                null,
            )
            setup.execute(
                null,
                "INSERT INTO CachedMediaDetail(server_id, user_id, media_id, payload, payload_version, cached_at_epoch_ms)" +
                    " VALUES ('s', 'u', 'detail-1', '{}', ${CachedMediaDetailPayload.VERSION}, 5678)",
                0,
                null,
            )
        }
        externalConnection(directory).use { external ->
            assertEquals("delete", external.journalMode(), "前置：schema 11 库在工厂打开前必须是回滚日志模式")
        }

        val logger = WalRecordingLogger()
        val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), logger)
        try {
            assertIs<SerializedWriteSqliteDriver>(driver)
            externalConnection(directory).use { external ->
                assertEquals("wal", external.journalMode(), "迁移后的 schema 13 库必须运行在 WAL 模式")
            }
            assertEquals(16L, driver.singleLong("PRAGMA user_version"))
            assertEquals("ok", driver.singleString("PRAGMA integrity_check"))
            assertEquals(1L, driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = 'db2-w2c'"))
            assertEquals(1L, driver.singleLong("SELECT COUNT(*) FROM CachedMediaDetail WHERE media_id = 'detail-1'"))
            assertEquals(
                1L,
                driver.singleLong("SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = 'CachedQueryResult_scope_key_pos_idx'"),
            )
            assertEquals(
                1L,
                driver.singleLong("SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = 'CachedMediaImage_scope_source_idx'"),
            )
            assertEquals(
                1L,
                driver.singleLong("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'CachedMediaDetailRef'"),
            )
            assertEquals(
                1L,
                driver.singleLong("SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = 'CachedMediaDetailRef_scope_version_ref_idx'"),
            )
            assertEquals(
                1L,
                driver.singleLong("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'CachedPersonDetailRef'"),
            )
            assertEquals(
                1L,
                driver.singleLong("SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = 'CachedPersonDetailRef_scope_version_kind_ref_idx'"),
            )
            assertEquals(
                1L,
                driver.singleLong("SELECT COUNT(*) FROM sqlite_master WHERE type = 'trigger' AND name = 'CachedPersonDetail_after_delete_cleanup_refs'"),
            )
            assertEquals(1, logger.entries.count { it.level == LogLevel.Info }, "切到 WAL 必须记一条就绪 Info")
        } finally {
            driver.close()
        }
    }

    // ---------- W3：读事务不再阻挡普通提交 ----------

    /**
     * W3a：WAL 模式下，外部连接保持的读快照**不阻挡**驱动提交；该读者看不到新行，结束读事务后能看到。
     */
    @Test
    fun w3aExternalReadSnapshotDoesNotBlockDriverCommitInWalMode() {
        val directory = createTempDirectory("db2-w3a")
        val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), WalRecordingLogger())
        val reader = externalConnection(directory)
        try {
            driver.execute(null, "CREATE TABLE $PROBE_TABLE(id INTEGER PRIMARY KEY AUTOINCREMENT, value)", 0, null)
            val transacter = WalProbeTransacter(driver)

            reader.prepareStatement("BEGIN TRANSACTION").use { it.execute() }
            assertEquals(0L, reader.singleLong("SELECT COUNT(*) FROM $PROBE_TABLE"), "读事务必须先建立快照")

            transacter.transaction { transacter.insert("committed-while-reader-open") }

            assertEquals(
                0L,
                reader.singleLong("SELECT COUNT(*) FROM $PROBE_TABLE"),
                "原读事务必须仍看到自己的快照，看不到提交后的新行",
            )
            reader.prepareStatement("COMMIT").use { it.execute() }
            assertEquals(
                1L,
                reader.singleLong("SELECT COUNT(*) FROM $PROBE_TABLE"),
                "结束读事务后的新查询必须看到已提交的行",
            )
        } finally {
            runCatching { reader.prepareStatement("ROLLBACK TRANSACTION").use { it.execute() } }
            reader.close()
            driver.close()
        }
    }

    /**
     * W3b：同一场景在**回滚日志骨架**上必须复现「提交被读者挡住」。
     *
     * 没有这条对照，W3a 的绿就可能只是「这个场景本来就绿」。库是独立新建的——生产工厂已经切到 WAL，
     * 不能拿它当回滚日志库用（`walAnchor=false` 也不会把 WAL 改回 delete）。
     */
    @Test
    fun w3bRollbackJournalSkeletonReproducesBlockedCommit() {
        val directory = createTempDirectory("db2-w3b")
        val driver = SerializedWriteSqliteDriver(
            databaseFile = directory.resolve(CACHE_DATABASE_FILE_NAME).toFile(),
            logger = WalRecordingLogger(),
            properties = testProperties(busyTimeoutMs = 150),
        )
        val reader = externalConnection(directory)
        try {
            driver.execute(null, "CREATE TABLE $PROBE_TABLE(id INTEGER PRIMARY KEY AUTOINCREMENT, value)", 0, null)
            val transacter = WalProbeTransacter(driver)
            assertEquals("delete", reader.journalMode(), "前置：该库必须是回滚日志模式")

            reader.prepareStatement("BEGIN TRANSACTION").use { it.execute() }
            assertEquals(0L, reader.singleLong("SELECT COUNT(*) FROM $PROBE_TABLE"))

            val failure = assertFailsWith<SQLException> {
                transacter.transaction { transacter.insert("blocked-by-reader") }
            }
            assertTrue(
                failure.message.orEmpty().contains("locked"),
                "回滚日志下读者阻挡提交必须报 BUSY，实际：${failure.message}",
            )
            assertEquals(emptyList(), probeValues(reader), "失败事务的数据不得可见")
        } finally {
            reader.prepareStatement("ROLLBACK TRANSACTION").use { it.execute() }
            reader.close()
        }

        // 读者释放后驱动必须恢复；确认「失败」不是驱动被卡住。
        val transacter = WalProbeTransacter(driver)
        transacter.insert("after-reader-release")
        externalConnection(directory).use { external ->
            assertEquals(listOf("after-reader-release"), probeValues(external))
        }
        driver.close()
    }

    // ---------- W4：短连接结束后 WAL 保持 ----------

    /**
     * W4：锚连接存在时，业务**短连接**一笔笔关掉之后 `-wal` 仍然存在且非空。
     *
     * 「业务短连接已关闭」由连接创建接缝直接观测（每条业务连接在操作结束时都被关掉），而不是靠文件
     * 现象反推；测试自身不持有任何外部常驻连接，因此不可能有别的连接冒充锚连接。
     */
    @Test
    fun w4WalSurvivesBusinessShortConnectionClose() {
        val directory = createTempDirectory("db2-w4")
        val connect = RecordingConnect()
        val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), WalRecordingLogger(), connect)
        try {
            assertIs<SerializedWriteSqliteDriver>(driver)
            val transacter = WalProbeTransacter(driver)
            driver.execute(null, "CREATE TABLE $PROBE_TABLE(id INTEGER PRIMARY KEY AUTOINCREMENT, value)", 0, null)
            transacter.transaction { transacter.insert("from-transaction") }
            assertTrue(
                walFile(directory).let { it.exists() && it.length() > 0L },
                "第一笔实际写入之后 -wal 必须存在且非空",
            )

            driver.execute(null, "INSERT INTO $PROBE_TABLE(value) VALUES ('from-autocommit')", 0, null)
            assertEquals(2L, driver.singleLong("SELECT COUNT(*) FROM $PROBE_TABLE"))

            val anchor = assertNotNull(driver.anchorConnectionOrNull)
            val businessConnections = connect.created.filter { it !== anchor }
            assertTrue(
                businessConnections.size >= 3,
                "建表、事务写、自动提交写与查询都必须走业务短连接，实际 ${businessConnections.size} 条",
            )
            assertTrue(
                businessConnections.all { it.isClosed },
                "业务短连接必须在各自操作结束时关闭。全部连接（下标=是否已关闭）：" +
                    "${connect.created.mapIndexed { index, connection -> "$index=${connection.isClosed}" }}；" +
                    "锚连接在下标 ${connect.created.indexOf(anchor)}",
            )
            assertFalse(anchor.isClosed, "锚连接必须保持打开——它正是 -wal 没有被清掉的原因")
            assertTrue(
                walFile(directory).let { it.exists() && it.length() > 0L },
                "全部业务短连接关闭后 -wal 必须仍在",
            )
        } finally {
            driver.close()
        }
    }

    // ---------- W5：锚连接不钉住快照 ----------

    /**
     * W5：锚连接就绪后保持闲置，不保留任何读事务——因此一次 PASSIVE checkpoint 能完整回填。
     *
     * `busy=0` 单独不足以说明 checkpoint 完成（它在无事可做时同样返回 0），必须同时要求
     * `log > 0` 且 `checkpointed == log`。
     */
    @Test
    fun w5IdleAnchorDoesNotPinASnapshot() {
        val directory = createTempDirectory("db2-w5")
        val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), WalRecordingLogger())
        try {
            driver.execute(null, "CREATE TABLE $PROBE_TABLE(id INTEGER PRIMARY KEY AUTOINCREMENT, value)", 0, null)
            val transacter = WalProbeTransacter(driver)
            transacter.transaction {
                repeat(20) { index -> transacter.insert("row-$index") }
            }
            assertTrue(walFile(directory).length() > 0L, "前置：必须有确实落在 WAL 里的写入内容")

            externalConnection(directory).use { external ->
                val (busy, log, checkpointed) = external.walCheckpointPassive()
                assertEquals(0, busy, "锚连接闲置时 checkpoint 不得被挡住")
                assertTrue(log > 0, "前置：WAL 里必须有帧，否则 checkpointed==log 是空断言")
                assertEquals(log, checkpointed, "锚连接不得钉住快照：PASSIVE checkpoint 必须全部回填")
            }

            assertEquals(20L, driver.singleLong("SELECT COUNT(*) FROM $PROBE_TABLE"), "回填后数据必须完整")
        } finally {
            driver.close()
        }
    }

    // ---------- W6：满足重置条件后收缩保留空间 ----------

    /**
     * W6：`journal_size_limit` 约束的是「重置之后**留在文件系统上**的大小」，不是实时上限。
     *
     * 因此本用例的顺序是：大事务把 WAL 顶到上限之上 → 无读者、无写者时 PASSIVE checkpoint 全部回填 →
     * 再写一笔**明显小于上限**的小事务（写者此时会重置并复用 WAL）→ 此时的保留大小必须受上限约束。
     *
     * 不使用 TRUNCATE checkpoint 替 `journal_size_limit` 完成目标：那样测的是 checkpoint 的截断能力，
     * 而不是连接属性是否生效。也不把「任意大删除后的下一笔写入必然缩回上限」写成本用例的结论。
     */
    @Test
    fun w6JournalSizeLimitBoundsRetainedWalAfterResetConditions() {
        val directory = createTempDirectory("db2-w6")
        val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), WalRecordingLogger())
        try {
            val pageSize = driver.singleLong("PRAGMA page_size")
            val autoCheckpointFrames = driver.singleLong("PRAGMA wal_autocheckpoint")
            assertTrue(pageSize > 0L, "前置：必须能读到真实 page_size")
            assertTrue(autoCheckpointFrames > 0L, "前置：自动 checkpoint 必须处于启用状态")

            driver.execute(null, "CREATE TABLE $PROBE_TABLE(id INTEGER PRIMARY KEY AUTOINCREMENT, value)", 0, null)
            val transacter = WalProbeTransacter(driver)
            // 帧数取「上限的 2 倍」：明确高于上限，又明显低于自动 checkpoint 阈值（默认 1000 帧）。
            val frames = (WAL_JOURNAL_SIZE_LIMIT / pageSize * 2).toInt()
            val payload = ByteArray(pageSize.toInt()) { index -> (index % 251).toByte() }
            transacter.transaction {
                repeat(frames) { transacter.insertBlob(payload) }
            }

            val grown = walFile(directory).length()
            assertTrue(
                grown > WAL_JOURNAL_SIZE_LIMIT,
                "前置：单个大事务后 -wal（$grown）必须明确大于上限 $WAL_JOURNAL_SIZE_LIMIT" +
                    "（page_size=$pageSize autocheckpoint=$autoCheckpointFrames）",
            )

            externalConnection(directory).use { external ->
                val (busy, log, checkpointed) = external.walCheckpointPassive()
                assertEquals(0, busy, "无读者无写者时 checkpoint 不得被挡住")
                assertEquals(log, checkpointed, "必须确认全部帧已回填后再看收缩")
            }

            transacter.insert("small-write")
            val retained = walFile(directory).length()
            assertTrue(
                retained <= WAL_JOURNAL_SIZE_LIMIT,
                "重置后留在文件系统上的 -wal（$retained）必须受 journal_size_limit=$WAL_JOURNAL_SIZE_LIMIT 约束" +
                    "（收缩前 $grown）",
            )
            assertEquals((frames + 1).toLong(), driver.singleLong("SELECT COUNT(*) FROM $PROBE_TABLE"), "数据必须完整")
        } finally {
            driver.close()
        }
    }

    // ---------- W6b：长读者存在时允许超过上限 ----------

    /**
     * W6b：读者未结束时，checkpoint 无法完成所需回填、WAL 也允许继续长到上限之上；读者释放后才恢复。
     * 全程只验证「数据完整 + 没有强制截断」，不要求读者在时文件必须缩回。
     */
    @Test
    fun w6bWalMayExceedTheLimitWhileALongReaderExists() {
        val directory = createTempDirectory("db2-w6b")
        val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), WalRecordingLogger())
        val reader = externalConnection(directory)
        try {
            val pageSize = driver.singleLong("PRAGMA page_size")
            val payload = ByteArray(pageSize.toInt()) { index -> (index % 97).toByte() }
            driver.execute(null, "CREATE TABLE $PROBE_TABLE(id INTEGER PRIMARY KEY AUTOINCREMENT, value)", 0, null)
            val transacter = WalProbeTransacter(driver)
            transacter.transaction { transacter.insertBlob(payload) }

            reader.prepareStatement("BEGIN TRANSACTION").use { it.execute() }
            assertEquals(1L, reader.singleLong("SELECT COUNT(*) FROM $PROBE_TABLE"), "前置：读快照必须先建立")

            val frames = (WAL_JOURNAL_SIZE_LIMIT / pageSize * 2).toInt()
            transacter.transaction {
                repeat(frames) { transacter.insertBlob(payload) }
            }
            val grown = walFile(directory).length()
            assertTrue(grown > WAL_JOURNAL_SIZE_LIMIT, "读者在时 WAL 允许长到上限之上，实际 $grown")

            externalConnection(directory).use { external ->
                val (busy, log, checkpointed) = external.walCheckpointPassive()
                assertTrue(
                    busy != 0 || checkpointed < log,
                    "受读快照影响，PASSIVE checkpoint 必须无法完成所需回填：busy=$busy log=$log checkpointed=$checkpointed",
                )
            }

            // 读者仍在：继续写入必须成功，但不要求文件缩回上限。
            transacter.insertBlob(payload)
            assertTrue(walFile(directory).length() > WAL_JOURNAL_SIZE_LIMIT, "读者未释放时不得强制收缩")

            reader.prepareStatement("COMMIT").use { it.execute() }
            reader.close()

            externalConnection(directory).use { external ->
                val (busy, log, checkpointed) = external.walCheckpointPassive()
                assertEquals(0, busy, "读者释放后 checkpoint 不得再被挡住")
                assertEquals(log, checkpointed, "读者释放后必须能全部回填")
            }
            transacter.insert("after-reader-release")
            val retained = walFile(directory).length()
            assertTrue(
                retained <= WAL_JOURNAL_SIZE_LIMIT,
                "读者释放并完成回填后，保留大小必须恢复受上限约束，实际 $retained（收缩前 $grown）",
            )
            assertEquals((frames + 3).toLong(), driver.singleLong("SELECT COUNT(*) FROM $PROBE_TABLE"), "数据必须完整")
        } finally {
            runCatching { reader.prepareStatement("ROLLBACK TRANSACTION").use { it.execute() } }
            runCatching { reader.close() }
            driver.close()
        }
    }

    // ---------- W7：静止 WAL 文件快照重开 ----------

    /**
     * W7：在**静止**条件下把 `.db` 与 `-wal` 一起复制到独立目录后，副本能重新打开并看到那些只存在于
     * WAL 里的已提交内容。
     *
     * 能力边界（交付说明同样写明）：这不是「应用运行中任意时刻顺序复制文件」的安全证明，也不是真实
     * 崩溃恢复或断电测试——进程从未非正常退出过。副本不复制 `-shm`（那是可重建的共享索引）。
     */
    @Test
    fun w7QuiescentWalSnapshotReopensWithDataThatStillLivesInTheLog() {
        val source = createTempDirectory("db2-w7-source")
        val driver = createDesktopCacheDriver(source.toAbsolutePath().toString(), WalRecordingLogger())
        try {
            driver.execute(null, "CREATE TABLE $PROBE_TABLE(id INTEGER PRIMARY KEY AUTOINCREMENT, value)", 0, null)
            val transacter = WalProbeTransacter(driver)
            transacter.transaction { transacter.insert("checkpointed-base") }

            // 基础状态先全部回填进主库，之后写进去的标记行就只存在于 WAL 里。
            externalConnection(source).use { external ->
                val (busy, log, checkpointed) = external.walCheckpointPassive()
                assertEquals(0, busy)
                assertEquals(log, checkpointed, "基础状态必须先完成回填")
            }
            transacter.transaction { transacter.insert("wal-only-marker") }
            assertTrue(walFile(source).length() > 0L, "标记行必须确实落在 WAL 里")

            // 静止：此后不再有任何读写、checkpoint、close 或其它连接活动，直到复制完成。
            val snapshot = createTempDirectory("db2-w7-snapshot")
            copyFile(source.resolve(CACHE_DATABASE_FILE_NAME), snapshot.resolve(CACHE_DATABASE_FILE_NAME))
            copyFile(walFile(source).toPath(), snapshot.resolve("$CACHE_DATABASE_FILE_NAME-wal"))
            assertFalse(snapshot.resolve("$CACHE_DATABASE_FILE_NAME-shm").toFile().exists(), "副本不得带 SHM")

            val restored = createDesktopCacheDriver(snapshot.toAbsolutePath().toString(), WalRecordingLogger())
            try {
                assertEquals(16L, restored.singleLong("PRAGMA user_version"))
                assertEquals(
                    listOf("checkpointed-base", "wal-only-marker"),
                    probeValues(restored),
                    "只存在于 WAL 里的已提交内容必须随快照一起恢复",
                )
                externalConnection(snapshot).use { external ->
                    assertEquals("wal", external.journalMode(), "副本仍应是 WAL 库")
                }
                WalProbeTransacter(restored).insert("written-after-restore")
                assertEquals(
                    listOf("checkpointed-base", "wal-only-marker", "written-after-restore"),
                    probeValues(restored),
                )
            } finally {
                restored.close()
            }

            // 对照：只复制主库时标记行确实不在——用它证明上面那条标记「确实还没被合并进主库」。
            val mainOnly = createTempDirectory("db2-w7-main-only")
            copyFile(source.resolve(CACHE_DATABASE_FILE_NAME), mainOnly.resolve(CACHE_DATABASE_FILE_NAME))
            val mainOnlyDriver = createDesktopCacheDriver(mainOnly.toAbsolutePath().toString(), WalRecordingLogger())
            try {
                assertEquals(
                    listOf("checkpointed-base"),
                    probeValues(mainOnlyDriver),
                    "标记行若已出现在只复制主库的副本里，说明它早就被 checkpoint 合并，本用例的 WAL 前提不成立",
                )
            } finally {
                mainOnlyDriver.close()
            }
        } finally {
            driver.close()
        }
    }

    // ---------- W8：明确回退 ----------

    /**
     * W8a：锚连接读到**持久回滚日志模式**（delete/truncate/persist）时构造仍成功、锚连接保留，
     * 但必须记 Error 说明请求模式与实际情况，且**不得**记 WAL 就绪的 Info。
     */
    @Test
    fun w8aPersistentRollbackJournalResultKeepsRunningAndReportsError() {
        val directory = createTempDirectory("db2-w8a")
        val database = directory.resolve(CACHE_DATABASE_FILE_NAME).toFile()
        val logger = WalRecordingLogger()
        // 注入：把驱动的 PRAGMA journal_mode=WAL 改写成只查询，于是实际模式是 delete。
        val connect = RecordingConnect(rewriteSql = { sql -> if (sql == REQUEST_WAL_SQL) QUERY_JOURNAL_MODE_SQL else sql })
        val driver = SerializedWriteSqliteDriver(
            databaseFile = database,
            logger = logger,
            properties = walTestProperties(),
            walAnchor = true,
            connect = connect,
        )
        try {
            assertNotNull(driver.anchorConnectionOrNull, "明确回退时锚连接必须保留")
            assertEquals("delete", externalJournalMode(directory))
            assertEquals("delete", driver.singleString("PRAGMA journal_mode"), "驱动业务连接必须复用同一日志模式")

            val errors = logger.entries.filter { it.level == LogLevel.Error }
            assertEquals(1, errors.size, "明确回退必须记一条 Error：${logger.entries.map { it.message }}")
            assertEquals(
                "delete",
                errors.single().context?.extras?.get(LogContext.EXTRA_DB_JOURNAL_MODE),
                "Error 必须写明实际模式",
            )
            assertTrue(
                errors.single().message.contains(WAL_LOG_MODE),
                "Error 必须写明请求的是哪种模式，实际：${errors.single().message}",
            )
            assertEquals(0, logger.entries.count { it.level == LogLevel.Info }, "回退不得记 WAL 就绪 Info")

            // 后续事务与查询照常工作，且这个库确实没有 WAL 文件。
            driver.execute(null, "CREATE TABLE $PROBE_TABLE(id INTEGER PRIMARY KEY AUTOINCREMENT, value)", 0, null)
            val transacter = WalProbeTransacter(driver)
            transacter.transaction { transacter.insert("rollback-journal-write") }
            assertEquals(1L, driver.singleLong("SELECT COUNT(*) FROM $PROBE_TABLE"))
            assertFalse(walFile(directory).exists(), "回滚日志模式下不得出现 -wal 文件")
        } finally {
            driver.close()
        }
    }

    /**
     * W8b：`off` / `memory` / 未知值 / 无有效返回都不满足本库的持久可恢复要求，必须清理并报错，
     * **不得**按可用回滚模式继续运行。
     */
    @Test
    fun w8bUnsupportedJournalModesFailConstructionInsteadOfFallingBack() {
        val cases = listOf(
            UnsupportedJournalModeCase("off", "PRAGMA journal_mode=off", "off"),
            UnsupportedJournalModeCase("memory", "PRAGMA journal_mode=memory", "memory"),
            UnsupportedJournalModeCase("unknown-value", "SELECT 'bogus'", "bogus"),
            UnsupportedJournalModeCase("no-result", "SELECT 1 WHERE 0", null),
        )
        cases.forEach { case ->
            val directory = createTempDirectory("db2-w8b-${case.label}")
            val logger = WalRecordingLogger()
            val connect = RecordingConnect(rewriteSql = { sql -> if (sql == REQUEST_WAL_SQL) case.sql else sql })
            val failure = assertFailsWith<IllegalStateException>("日志模式 ${case.label} 不得被当作可用回退") {
                SerializedWriteSqliteDriver(
                    databaseFile = directory.resolve(CACHE_DATABASE_FILE_NAME).toFile(),
                    logger = logger,
                    properties = walTestProperties(),
                    walAnchor = true,
                    connect = connect,
                )
            }
            assertTrue(
                failure.message.orEmpty().contains("journal_mode"),
                "错误信息必须说明是日志模式问题（${case.label}）：${failure.message}",
            )
            case.actualValue?.let { actual ->
                assertTrue(
                    failure.message.orEmpty().contains(actual),
                    "错误信息必须写明实际读到的结果（${case.label}）：${failure.message}",
                )
            }
            assertTrue(
                connect.created.all { it.isClosed },
                "不支持的日志模式必须清理已取得的锚连接（${case.label}）",
            )
            val errors = logger.entries.filter { it.level == LogLevel.Error }
            assertEquals(1, errors.size, "不支持的日志模式必须恰好一条 Error（${case.label}）")
            if (case.actualValue == null) {
                assertFalse(
                    errors.single().context?.extras?.containsKey(LogContext.EXTRA_DB_JOURNAL_MODE) == true,
                    "没有有效返回时不得伪造 db.journal_mode（${case.label}）",
                )
            } else {
                assertEquals(
                    case.actualValue,
                    errors.single().context?.extras?.get(LogContext.EXTRA_DB_JOURNAL_MODE),
                    "Error 必须写明实际读到的模式（${case.label}）",
                )
            }
            assertEquals(0, logger.entries.count { it.level == LogLevel.Info }, "不得记 WAL 就绪 Info（${case.label}）")
        }
    }

    // ---------- W9：切换失败与锚读取失败 ----------

    /**
     * W9a：外部写者持 `BEGIN IMMEDIATE` 时 `PRAGMA journal_mode=WAL` 真实失败——原异常保留、
     * 锚连接被尝试关闭、记 Error、不走回退；阻挡解除后新的构造能正常完成。
     */
    @Test
    fun w9aWalSwitchFailureKeepsOriginalExceptionAndCleansUpAnchor() {
        val directory = createTempDirectory("db2-w9a")
        val database = directory.resolve(CACHE_DATABASE_FILE_NAME)
        createRollbackJournalDatabase(database)
        val blocker = externalConnection(directory)
        val connect = RecordingConnect()
        val logger = WalRecordingLogger()
        try {
            blocker.prepareStatement("BEGIN IMMEDIATE TRANSACTION").use { it.execute() }

            val failure = assertFailsWith<SQLException> {
                SerializedWriteSqliteDriver(
                    databaseFile = database.toFile(),
                    logger = logger,
                    properties = walTestProperties(busyTimeoutMs = 150),
                    walAnchor = true,
                    connect = connect,
                )
            }
            assertTrue(
                failure.message.orEmpty().contains("locked"),
                "切换 WAL 失败必须报出真实锁错误，实际：${failure.message}",
            )
            assertEquals(1, connect.created.size, "切换失败时只应取得这一条锚连接")
            assertTrue(connect.created.single().isClosed, "已取得的锚连接必须被关闭")
            val errors = logger.entries.filter { it.level == LogLevel.Error }
            assertTrue(errors.isNotEmpty(), "切换失败必须记 Error")
            assertTrue(errors.any { it.cause != null }, "Error 必须携带原异常")
            assertEquals(0, logger.entries.count { it.level == LogLevel.Info }, "失败时不得记 WAL 就绪 Info")
            assertFalse(
                errors.any { it.context?.extras?.containsKey(LogContext.EXTRA_DB_JOURNAL_MODE) == true },
                "模式还没读到，不得伪造 db.journal_mode",
            )
        } finally {
            blocker.prepareStatement("ROLLBACK TRANSACTION").use { it.execute() }
            blocker.close()
        }

        // 阻挡解除后，新的构造必须能正常完成。
        val driver = SerializedWriteSqliteDriver(
            databaseFile = database.toFile(),
            logger = WalRecordingLogger(),
            properties = walTestProperties(),
            walAnchor = true,
        )
        try {
            assertNotNull(driver.anchorConnectionOrNull)
        } finally {
            driver.close()
        }
    }

    /**
     * W9b：`PRAGMA journal_mode=WAL` 成功、后续**锚读取**失败——同样保留原异常、清理锚连接、记 Error，
     * 不转换成「返回非 wal」的回退；故障解除后新的构造能正常完成。
     */
    @Test
    fun w9bAnchorReadFailureKeepsOriginalExceptionAndCleansUpAnchor() {
        val directory = createTempDirectory("db2-w9b")
        val database = directory.resolve(CACHE_DATABASE_FILE_NAME).toFile()
        val logger = WalRecordingLogger()
        val connect = RecordingConnect(rewriteSql = { sql -> if (sql == ANCHOR_READ_SQL) FAILING_READ_SQL else sql })

        val failure = assertFailsWith<SQLException> {
            SerializedWriteSqliteDriver(
                databaseFile = database,
                logger = logger,
                properties = walTestProperties(),
                walAnchor = true,
                connect = connect,
            )
        }
        assertTrue(
            failure.message.orEmpty().contains("no such table"),
            "主要异常必须来自失败的锚读取，实际：${failure.message}",
        )
        assertTrue(connect.created.single().isClosed, "锚读取失败必须关闭已取得的锚连接")
        val errors = logger.entries.filter { it.level == LogLevel.Error }
        assertSame(failure, errors.firstOrNull()?.cause, "Error 必须携带原异常")
        assertEquals(0, logger.entries.count { it.level == LogLevel.Info }, "失败时不得记 WAL 就绪 Info")

        val driver = SerializedWriteSqliteDriver(
            databaseFile = database,
            logger = WalRecordingLogger(),
            properties = walTestProperties(),
            walAnchor = true,
        )
        try {
            assertNotNull(driver.anchorConnectionOrNull, "故障解除后必须能正常建立锚连接")
        } finally {
            driver.close()
        }
    }

    /**
     * W9c：锚读取的**关闭**失败同样算初始化失败；叠加连接关闭失败时，原异常保留、关闭异常只作附加，
     * 保证「资源释放未确认」不会被读成「读取成功」。
     */
    @Test
    fun w9cAnchorReadCloseFailureAndConnectionCloseFailureBothSurface() {
        val directory = createTempDirectory("db2-w9c")
        val database = directory.resolve(CACHE_DATABASE_FILE_NAME).toFile()
        val logger = WalRecordingLogger()
        val connect = RecordingConnect(
            resultSetCloseFailure = ANCHOR_READ_SQL to READ_CLOSE_FAILURE_MESSAGE,
            closeFailure = CloseFailureInjection(SQLException(CONNECTION_CLOSE_FAILURE_MESSAGE), reallyClose = false),
        )

        val failure = assertFailsWith<SQLException> {
            SerializedWriteSqliteDriver(
                databaseFile = database,
                logger = logger,
                properties = walTestProperties(),
                walAnchor = true,
                connect = connect,
            )
        }
        assertTrue(
            failure.message.orEmpty().contains(READ_CLOSE_FAILURE_MESSAGE),
            "主要异常必须是读取关闭失败，实际：${failure.message}",
        )
        assertTrue(
            failure.suppressed.any { it.message.orEmpty().contains(CONNECTION_CLOSE_FAILURE_MESSAGE) },
            "连接关闭失败必须作为附加异常保留：${failure.suppressed.map { it.message }}",
        )
        assertEquals(1, connect.created.size)
        assertFalse(
            connect.created.single().isClosed,
            "注入的是「关闭前即抛」：不得断言底层已关闭，只能断言引用不会被复用",
        )
        assertEquals(0, logger.entries.count { it.level == LogLevel.Info })
        assertTrue(logger.entries.any { it.level == LogLevel.Error && it.cause === failure })
        // 注入的是「关闭前即抛」，测试持有真实连接并在这里真正清理，不污染测试进程。
        connect.realConnections.forEach { runCatching { if (!it.isClosed) it.close() } }
    }

    // ---------- W10：显式关闭成功 ----------

    /**
     * W10：调用方在没有在途操作的前提下 `close()`，锚连接确已关闭；在这种**受控的「最后一条连接
     * 正常关闭」**条件下，SQLite 会清理掉 WAL 与 SHM；重复调用是 no-op。
     */
    @Test
    fun w10ExplicitCloseReleasesTheAnchorAndCleansUpLogFiles() {
        val directory = createTempDirectory("db2-w10")
        val driver = createDesktopCacheDriver(directory.toAbsolutePath().toString(), WalRecordingLogger())
        assertIs<SerializedWriteSqliteDriver>(driver)
        val anchor = assertNotNull(driver.anchorConnectionOrNull)
        try {
            val transacter = WalProbeTransacter(driver)
            driver.execute(null, "CREATE TABLE $PROBE_TABLE(id INTEGER PRIMARY KEY AUTOINCREMENT, value)", 0, null)
            transacter.transaction { transacter.insert("before-close") }
            assertEquals(1L, driver.singleLong("SELECT COUNT(*) FROM $PROBE_TABLE"))
            assertTrue(walFile(directory).exists(), "前置：关闭前 -wal 必须存在")

            // 此刻没有任何在途操作、没有任何其它连接或游标，符合 close() 的调用前提。
            driver.close()

            assertTrue(anchor.isClosed, "close() 必须关闭锚连接")
            assertNull(driver.anchorConnectionOrNull, "锚连接引用必须被移除")
            assertFalse(walFile(directory).exists(), "受控条件下最后一个连接正常关闭应清理 -wal")
            assertFalse(shmFile(directory).exists(), "受控条件下最后一个连接正常关闭应清理 -shm")

            driver.close() // 重复调用是 no-op，不得抛出。
        } finally {
            runCatching { driver.close() }
        }
    }

    // ---------- W11：工厂 schema 初始化失败 ----------

    /**
     * W11：锚连接已就绪、`initializeDesktopCacheSchema` 失败时，工厂必须关闭驱动（释放锚连接）
     * 并保留初始化原异常；叠加关闭失败时关闭异常只作附加。不得删除库文件，也不假定日志模式已回退。
     */
    @Test
    fun w11FactoryClosesDriverWhenSchemaInitializationFails() {
        val directory = createTempDirectory("db2-w11")
        val database = directory.resolve(CACHE_DATABASE_FILE_NAME)
        createDatabaseWithFutureUserVersion(database)

        val logger = WalRecordingLogger()
        val connect = RecordingConnect()
        val failure = assertFailsWith<IllegalStateException> {
            createDesktopCacheDriver(directory.toAbsolutePath().toString(), logger, connect)
        }
        assertTrue(
            failure.message.orEmpty().contains("newer than supported version"),
            "必须保留初始化原异常，实际：${failure.message}",
        )
        assertTrue(connect.created.isNotEmpty(), "前置：锚连接必须已经取得")
        assertTrue(connect.created.all { it.isClosed }, "工厂失败时必须释放锚连接与已建立的业务连接")
        assertTrue(
            logger.entries.any { it.level == LogLevel.Info },
            "锚连接的 Info 只说明锚连接就绪，不表示 schema 初始化成功——它本来就该已经发过",
        )
        assertTrue(database.toFile().exists(), "不得靠删除数据库文件掩盖失败")

        // 叠加关闭失败：原初始化异常保留，关闭异常只作附加。
        val closeFailureConnect = RecordingConnect(
            closeFailure = CloseFailureInjection(SQLException(CONNECTION_CLOSE_FAILURE_MESSAGE), reallyClose = false),
        )
        val withCloseFailure = assertFailsWith<IllegalStateException> {
            createDesktopCacheDriver(directory.toAbsolutePath().toString(), WalRecordingLogger(), closeFailureConnect)
        }
        assertTrue(
            withCloseFailure.message.orEmpty().contains("newer than supported version"),
            "关闭失败不得顶替初始化原异常，实际：${withCloseFailure.message}",
        )
        assertTrue(
            withCloseFailure.suppressed.any { it.message.orEmpty().contains(CONNECTION_CLOSE_FAILURE_MESSAGE) },
            "关闭失败必须作为附加异常：${withCloseFailure.suppressed.map { it.message }}",
        )
        // 注入的是「关闭前即抛」，测试自己负责把真实连接关掉，不污染后续用例。
        closeFailureConnect.realConnections.forEach { runCatching { if (!it.isClosed) it.close() } }
    }

    // ---------- W12：显式关闭异常 ----------

    /**
     * W12a：底层已关闭、随后抛异常——原关闭异常上抛、不记录「已释放」为成功、引用不再可用、
     * 重复 close 不伪装成功也不重试。
     */
    @Test
    fun w12aCloseFailureAfterRealCloseIsReportedAndNotRetried() {
        val directory = createTempDirectory("db2-w12a")
        val connect = RecordingConnect(
            closeFailure = CloseFailureInjection(SQLException(CONNECTION_CLOSE_FAILURE_MESSAGE), reallyClose = true),
        )
        val driver = SerializedWriteSqliteDriver(
            databaseFile = directory.resolve(CACHE_DATABASE_FILE_NAME).toFile(),
            logger = WalRecordingLogger(),
            properties = walTestProperties(),
            walAnchor = true,
            connect = connect,
        )
        val anchor = assertNotNull(driver.anchorConnectionOrNull)
        val closeAttemptsBefore = connect.closeAttempts.get()

        val failure = assertFailsWith<SQLException> { driver.close() }
        assertTrue(failure.message.orEmpty().contains(CONNECTION_CLOSE_FAILURE_MESSAGE))
        assertTrue(anchor.isClosed, "注入的是「已关闭后再抛」：底层连接确已关闭")
        assertNull(driver.anchorConnectionOrNull, "关闭失败后引用必须已移除，不得再被复用")

        val repeated = assertFailsWith<SQLException> { driver.close() }
        assertSame(failure, repeated, "重复 close 必须重报保存下来的失败，不得伪装成功")
        assertEquals(
            closeAttemptsBefore + 1,
            connect.closeAttempts.get(),
            "重复 close 不得隐式重试关闭",
        )
    }

    /**
     * W12b：底层未关闭就抛异常——同样上抛原异常、移除引用，但**不能**声称底层已释放；
     * 测试持有原始连接并在 finally 中真正清理。
     */
    @Test
    fun w12bCloseFailureWithoutRealCloseRemovesReferenceAndReportsUnconfirmed() {
        val directory = createTempDirectory("db2-w12b")
        val connect = RecordingConnect(
            closeFailure = CloseFailureInjection(SQLException(CONNECTION_CLOSE_FAILURE_MESSAGE), reallyClose = false),
        )
        val driver = SerializedWriteSqliteDriver(
            databaseFile = directory.resolve(CACHE_DATABASE_FILE_NAME).toFile(),
            logger = WalRecordingLogger(),
            properties = walTestProperties(),
            walAnchor = true,
            connect = connect,
        )
        val anchor = assertNotNull(driver.anchorConnectionOrNull)
        try {
            val failure = assertFailsWith<SQLException> { driver.close() }
            assertTrue(failure.message.orEmpty().contains(CONNECTION_CLOSE_FAILURE_MESSAGE))
            assertFalse(anchor.isClosed, "「关闭前即抛」路径不能声明底层资源已释放")
            assertNull(driver.anchorConnectionOrNull, "引用必须已移除，不得再作为可用锚连接")

            val repeated = assertFailsWith<SQLException> { driver.close() }
            assertSame(failure, repeated, "重复 close 不得把上次未确认的释放伪装成成功")
            assertEquals(1, connect.closeAttempts.get(), "重复 close 不得隐式重试")

            // 关闭锚连接之后驱动仍可用：走业务短连接与写队列，只是不再有锚连接保证。
            driver.execute(null, "CREATE TABLE $PROBE_TABLE(id INTEGER PRIMARY KEY AUTOINCREMENT, value)", 0, null)
            val transacter = WalProbeTransacter(driver)
            transacter.transaction { transacter.insert("after-anchor-close") }
            assertEquals(1L, driver.singleLong("SELECT COUNT(*) FROM $PROBE_TABLE"))
        } finally {
            // 锚连接是通过带故障注入的接缝取得的：真正清理要用底层连接，否则会再次触发注入的关闭异常。
            connect.realConnections.forEach { runCatching { if (!it.isClosed) it.close() } }
        }
    }

    // ---------- W13：已有 WAL 库再次打开 ----------

    /**
     * W13：正常关闭后重新经生产工厂打开一个已有 WAL 库——数据、版本、配置保持不变，
     * 不需要先改回 DELETE；`walAnchor=false` 也不会把已持久化的 WAL 撤销。
     */
    @Test
    fun w13ReopeningAnExistingWalDatabaseKeepsModeDataAndSettings() {
        val directory = createTempDirectory("db2-w13")
        createDesktopCacheDriver(directory.toAbsolutePath().toString(), WalRecordingLogger()).use { first ->
            first.execute(null, "CREATE TABLE $PROBE_TABLE(id INTEGER PRIMARY KEY AUTOINCREMENT, value)", 0, null)
            first.execute(null, "INSERT INTO $PROBE_TABLE(value) VALUES ('persisted')", 0, null)
        }

        val second = createDesktopCacheDriver(directory.toAbsolutePath().toString(), WalRecordingLogger())
        try {
            assertEquals(listOf("persisted"), probeValues(second))
            assertEquals(16L, second.singleLong("PRAGMA user_version"))
            assertEquals(WAL_JOURNAL_SIZE_LIMIT, second.singleLong("PRAGMA journal_size_limit"))
            externalConnection(directory).use { external ->
                assertEquals("wal", external.journalMode())
            }
        } finally {
            second.close()
        }

        // walAnchor=false 只表示「不主动配置 WAL」，不是「改回 DELETE」。
        val plain = SerializedWriteSqliteDriver(
            databaseFile = directory.resolve(CACHE_DATABASE_FILE_NAME).toFile(),
            logger = WalRecordingLogger(),
        )
        try {
            assertEquals("wal", plain.singleString("PRAGMA journal_mode"))
        } finally {
            plain.close()
        }
    }

    // ---------- 夹具与辅助 ----------

    /** 建一个「当前版本的回滚日志库」（不带 schema，只用来当既有库）：工厂会按已有库处理。 */
    private fun createRollbackJournalDatabase(path: Path) {
        DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}").use { connection ->
            connection.prepareStatement("CREATE TABLE placeholder(x INTEGER)").use { it.execute() }
        }
    }

    /** 建一个 `user_version` 高于当前版本的库：工厂必然在 schema 版本校验那一步失败。 */
    private fun createDatabaseWithFutureUserVersion(path: Path) {
        DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}").use { connection ->
            connection.prepareStatement("CREATE TABLE placeholder(x INTEGER)").use { it.execute() }
            connection
                .prepareStatement("PRAGMA user_version = ${YanamixCache.Schema.version + 1}")
                .use { it.execute() }
        }
    }

    private fun copyFile(from: Path, to: Path) {
        Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun probeValues(connection: Connection): List<String> =
        connection.prepareStatement("SELECT value FROM $PROBE_TABLE ORDER BY id").use { statement ->
            statement.executeQuery().use { rows ->
                buildList { while (rows.next()) add(rows.getString(1)) }
            }
        }
}

// ---------- 测试基础设施 ----------

private const val PROBE_TABLE = "probe"
private const val WAL_LOG_TAG = "SerializedWriteSqliteDriver"
private const val CACHE_DATABASE_FILE_NAME = "yanamix_cache.db"
private const val WAL_LOG_MODE = "wal"
private const val REQUEST_WAL_SQL = "PRAGMA journal_mode=WAL"
private const val QUERY_JOURNAL_MODE_SQL = "PRAGMA journal_mode"
private const val ANCHOR_READ_SQL = "SELECT count(*) FROM sqlite_master"
private const val FAILING_READ_SQL = "SELECT * FROM table_that_does_not_exist"
private const val READ_CLOSE_FAILURE_MESSAGE = "injected result set close failure"
private const val CONNECTION_CLOSE_FAILURE_MESSAGE = "injected connection close failure"
private const val WAL_JOURNAL_SIZE_LIMIT = DESKTOP_CACHE_JOURNAL_SIZE_LIMIT_BYTES

private data class WalLogEntry(
    val level: LogLevel,
    val tag: String,
    val message: String,
    val cause: Throwable?,
    val context: LogContext?,
)

private class WalRecordingLogger : AppLogger {
    private val recorded = CopyOnWriteArrayList<WalLogEntry>()

    override fun log(
        level: LogLevel,
        tag: String,
        message: String,
        cause: Throwable?,
        context: LogContext?,
    ) {
        recorded += WalLogEntry(level, tag, message, cause, context)
    }

    val entries: List<WalLogEntry> get() = recorded.toList()
}

private fun walTestProperties(busyTimeoutMs: Int = 200): Properties = Properties().apply {
    setProperty(SQLITE_JOURNAL_SIZE_LIMIT_PROPERTY, DESKTOP_CACHE_JOURNAL_SIZE_LIMIT_BYTES.toString())
    setProperty("busy_timeout", busyTimeoutMs.toString())
}

private fun testProperties(busyTimeoutMs: Int = 200): Properties = Properties().apply {
    setProperty("busy_timeout", busyTimeoutMs.toString())
}

private fun databaseUrl(directory: Path): String =
    "jdbc:sqlite:${directory.resolve(CACHE_DATABASE_FILE_NAME).toAbsolutePath()}"

private fun walFile(directory: Path): File = directory.resolve("$CACHE_DATABASE_FILE_NAME-wal").toFile()

private fun shmFile(directory: Path): File = directory.resolve("$CACHE_DATABASE_FILE_NAME-shm").toFile()

/** 外部连接：只在用例里做观测（读模式、checkpoint、快照），不参与驱动内部路径。 */
private fun externalConnection(directory: Path): Connection =
    DriverManager.getConnection(databaseUrl(directory))

private fun schemaSnapshot(directory: Path): List<String> =
    externalConnection(directory).use { connection ->
        connection.prepareStatement(
            "SELECT type, name, coalesce(sql, '') FROM sqlite_master ORDER BY type, name",
        ).use { statement ->
            statement.executeQuery().use { rows ->
                buildList {
                    while (rows.next()) {
                        add("${rows.getString(1)} ${rows.getString(2)} :: ${rows.getString(3)}")
                    }
                }
            }
        }
    }

private fun externalJournalMode(directory: Path): String =
    externalConnection(directory).use { it.journalMode() }

private data class UnsupportedJournalModeCase(val label: String, val sql: String, val actualValue: String?)

/**
 * 关闭故障注入。[reallyClose] 决定底层连接真实状态：true = 已关闭后再抛（可以断言 isClosed），
 * false = 关闭前即抛（只能断言引用已移除、禁止复用）。
 */
private data class CloseFailureInjection(val failure: Throwable, val reallyClose: Boolean)

private fun Connection.journalMode(): String =
    prepareStatement(QUERY_JOURNAL_MODE_SQL).use { statement ->
        statement.executeQuery().use { rows ->
            check(rows.next()) { "PRAGMA journal_mode 必须返回一行" }
            rows.getString(1)
        }
    }

private fun Connection.singleLong(sql: String): Long = prepareStatement(sql).use { statement ->
    statement.executeQuery().use { rows ->
        check(rows.next()) { "Expected one row from: $sql" }
        rows.getLong(1)
    }
}

private fun Connection.walCheckpointPassive(): Triple<Int, Int, Int> =
    prepareStatement("PRAGMA wal_checkpoint(PASSIVE)").use { statement ->
        statement.executeQuery().use { rows ->
            check(rows.next()) { "wal_checkpoint 必须返回一行三列" }
            Triple(rows.getInt(1), rows.getInt(2), rows.getInt(3))
        }
    }

private fun SqlDriver.singleLong(sql: String): Long = executeQuery(
    identifier = null,
    sql = sql,
    mapper = { cursor ->
        cursor.next().value
        QueryResult.Value(cursor.getLong(0) ?: error("Expected Long from: $sql"))
    },
    parameters = 0,
    binders = null,
).value

private fun SqlDriver.singleString(sql: String): String = executeQuery(
    identifier = null,
    sql = sql,
    mapper = { cursor ->
        cursor.next().value
        QueryResult.Value(cursor.getString(0) ?: error("Expected String from: $sql"))
    },
    parameters = 0,
    binders = null,
).value

private fun probeValues(driver: SqlDriver): List<String> = driver.executeQuery(
    identifier = null,
    sql = "SELECT value FROM $PROBE_TABLE ORDER BY id",
    mapper = { cursor ->
        QueryResult.Value(buildList { while (cursor.next().value) add(cursor.getString(0).orEmpty()) })
    },
    parameters = 0,
    binders = null,
).value

/** 事务经 `TransacterImpl`，与生产路径同形；写入语句同时触发 SQLDelight 的变更通知。 */
private class WalProbeTransacter(driver: SqlDriver) : TransacterImpl(driver) {
    fun insert(value: String) {
        driver.execute(null, "INSERT INTO $PROBE_TABLE(value) VALUES (?)", 1) { bindString(0, value) }
        notifyQueries(PROBE_QUERY_ID) { it(PROBE_TABLE) }
    }

    fun insertBlob(value: ByteArray) {
        driver.execute(null, "INSERT INTO $PROBE_TABLE(value) VALUES (?)", 1) { bindBytes(0, value) }
        notifyQueries(PROBE_QUERY_ID) { it(PROBE_TABLE) }
    }

    private companion object {
        const val PROBE_QUERY_ID = 1
    }
}

/**
 * 可配置的连接创建接缝（测试侧 JDBC 代理）：按需改写 SQL、注入关闭故障、记录真实连接与关闭次数。
 *
 * 生产侧没有对应物——驱动与工厂都只有 `DriverManager` 一个取值，故障注入全部来自测试。
 */
private class RecordingConnect(
    private val rewriteSql: ((String) -> String)? = null,
    /** (语句 SQL, 消息)：命中该语句时，其 ResultSet 的 close() 抛异常。 */
    private val resultSetCloseFailure: Pair<String, String>? = null,
    private val closeFailure: CloseFailureInjection? = null,
) : (String, Properties) -> Connection {
    /** 交给驱动的那些连接（代理）。与驱动持有的锚连接按**身份**比较时必须用这个列表。 */
    val created = CopyOnWriteArrayList<Connection>()

    /** 底层真实连接：测试自己要清理泄漏连接时用它，否则会再次触发注入的关闭故障。 */
    val realConnections = CopyOnWriteArrayList<Connection>()
    val closeAttempts = AtomicInteger()

    override fun invoke(url: String, properties: Properties): Connection {
        val real = DriverManager.getConnection(url, properties)
        realConnections += real
        val proxy = proxiedConnection(real)
        created += proxy
        return proxy
    }

    private fun proxiedConnection(real: Connection): Connection =
        Proxy.newProxyInstance(
            Connection::class.java.classLoader,
            arrayOf(Connection::class.java),
        ) { _, method, args -> handleConnectionCall(real, method, args) } as Connection

    private fun handleConnectionCall(real: Connection, method: Method, args: Array<Any?>?): Any? {
        if (method.name == "close" && closeFailure != null) {
            closeAttempts.incrementAndGet()
            // 两种注入必须分开：「已关闭后再抛」与「关闭前即抛」在底层资源状态上完全不同，
            // 断言也必须分开（同 DB.1 的 THROW_AFTER_REAL_CLOSE / THROW_WITHOUT_CLOSE）。
            if (closeFailure.reallyClose) real.close()
            throw closeFailure.failure
        }
        if (method.name == "prepareStatement" && args?.size == 1 && args[0] is String) {
            val sql = args[0] as String
            val rewritten = rewriteSql?.invoke(sql) ?: sql
            val statement = real.prepareStatement(rewritten)
            return if (resultSetCloseFailure?.first == sql) {
                statementWithFailingResultSetClose(statement, resultSetCloseFailure.second)
            } else {
                statement
            }
        }
        return try {
            method.invoke(real, *(args ?: emptyArray()))
        } catch (error: InvocationTargetException) {
            throw error.targetException
        }
    }

    private fun statementWithFailingResultSetClose(statement: PreparedStatement, message: String): PreparedStatement =
        Proxy.newProxyInstance(
            PreparedStatement::class.java.classLoader,
            arrayOf(PreparedStatement::class.java),
        ) { _, method, args ->
            if (method.name == "executeQuery") {
                val rows = method.invoke(statement, *(args ?: emptyArray())) as ResultSet
                resultSetWithFailingClose(rows, message)
            } else {
                try {
                    method.invoke(statement, *(args ?: emptyArray()))
                } catch (error: InvocationTargetException) {
                    throw error.targetException
                }
            }
        } as PreparedStatement

    private fun resultSetWithFailingClose(rows: ResultSet, message: String): ResultSet =
        Proxy.newProxyInstance(
            ResultSet::class.java.classLoader,
            arrayOf(ResultSet::class.java),
        ) { _, method, args ->
            if (method.name == "close") throw SQLException(message)
            try {
                method.invoke(rows, *(args ?: emptyArray()))
            } catch (error: InvocationTargetException) {
                throw error.targetException
            }
        } as ResultSet
}
