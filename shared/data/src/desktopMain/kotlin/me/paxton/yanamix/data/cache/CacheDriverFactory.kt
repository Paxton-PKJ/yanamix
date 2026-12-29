package me.paxton.yanamix.data.cache

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import java.io.File
import java.sql.Connection
import java.util.Properties
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.logging.AppLogger
import org.koin.core.scope.Scope

actual fun Scope.createCacheDriver(databaseDirPath: String): SqlDriver =
    createDesktopCacheDriver(databaseDirPath, get<PlatformServices>().logger)

/**
 * sqlite-jdbc 的连接属性键：日志保留空间上限（SQLite `journal_size_limit`）。
 *
 * 这是**连接属性**而不是驱动初始化语句，锚连接与每条业务短连接都会由 sqlite-jdbc 各自下发一次。
 */
internal const val SQLITE_JOURNAL_SIZE_LIMIT_PROPERTY = "journal_size_limit"

/**
 * 桌面缓存库的日志保留空间上限（字节，512 KiB）。
 *
 * **目的**：大事务之后，回滚日志或 WAL 文件在磁盘上保留的空间可以回收，本值限定其保留高水位。
 * 它**不是**日志文件的实时大小上限，也不会截断仍然需要的数据：
 *
 * - WAL 通常复用同一个文件，**不在每次 checkpoint 之后立即缩小**；
 * - 收缩发生在「内容已完成 checkpoint + 没有读者阻挡重置 + 写者实际重置或复用 WAL」这些条件同时
 *   成立之后，随后的事务本身仍可能再次让文件增长；
 * - 存在长读者时，即使执行过 PASSIVE checkpoint，文件也可能继续增长；
 * - 频繁收缩与随后重新增长也有成本，因此这里选的是一个折中值而非「越小越好」。
 *
 * **取值依据**：512 KiB 参考已核对的 Android 框架默认值（`db_default_journal_size_limit`）。
 * 这是本项目选择的初始策略，不代表各 Android 设备都采用同一个值，也不代表它已被证明是桌面端最优。
 *
 * 规划期实验（`build/sqlite-concurrency-spike/`）在特定负载下观测到 0.01–4.14 MB 的 WAL 文件大小，
 * 那是**该实验条件下**的样本，不构成正常运行时的文件大小保证。
 */
internal const val DESKTOP_CACHE_JOURNAL_SIZE_LIMIT_BYTES = 524_288L

/**
 * 桌面缓存库驱动的生产装配。抽成独立函数是为了让「生产真的用 [SerializedWriteSqliteDriver]」
 * 这条断言能经过真实装配路径（见 ADR-0073）。建库与 `.sqm` 迁移仍在调用方线程执行——DB.1b 已
 * 明确不动启动调度，本单不顺带改动。
 *
 * [connect] 是测试用的连接创建接缝，默认即生产唯一取值（[DriverManager]）；生产调用点不传它，
 * 因此不是故障开关。
 */
internal fun createDesktopCacheDriver(
    databaseDirPath: String,
    logger: AppLogger,
    connect: (String, Properties) -> Connection = ::openSqliteConnection,
): SqlDriver {
    val dir = File(databaseDirPath)
    if (!dir.exists()) dir.mkdirs()
    val dbFile = File(dir, "yanamix_cache.db")
    // 必须在构造驱动**之前**判断：锚连接会打开同一个库文件，可能把它创建出来。
    val databaseExisted = dbFile.exists()
    val driver = SerializedWriteSqliteDriver(
        databaseFile = dbFile,
        logger = logger,
        properties = Properties().apply {
            setProperty(SQLITE_JOURNAL_SIZE_LIMIT_PROPERTY, DESKTOP_CACHE_JOURNAL_SIZE_LIMIT_BYTES.toString())
        },
        walAnchor = true,
        connect = connect,
    )
    // 构造失败清理：schema、迁移或 user_version 校验失败时，锚连接已经取得，必须在这里释放。
    // 初始化原异常保留，关闭异常只作 suppressed；不删除主库/WAL/SHM 来掩盖失败，也不靠关闭驱动
    // 去撤销已经成功提交的迁移或模式切换。
    try {
        initializeDesktopCacheSchema(driver, databaseExisted)
        return driver
    } catch (failure: Throwable) {
        try {
            driver.close()
        } catch (closeFailure: Throwable) {
            if (closeFailure !== failure) failure.addSuppressed(closeFailure)
        }
        throw failure
    }
}

internal fun initializeDesktopCacheSchema(driver: SqlDriver, databaseExisted: Boolean) {
    val targetVersion = YanamixCache.Schema.version
    if (!databaseExisted) {
        YanamixCache(driver).transaction {
            YanamixCache.Schema.create(driver)
            driver.writeUserVersion(targetVersion)
        }
        return
    }

    val storedVersion = driver.readUserVersion()
    // Legacy Desktop databases predate native SQLDelight migrations and never wrote user_version.
    val oldVersion = if (storedVersion == 0L) 1L else storedVersion
    check(oldVersion <= targetVersion) {
        "Database version $oldVersion is newer than supported version $targetVersion"
    }
    if (oldVersion == targetVersion) {
        if (storedVersion != targetVersion) driver.writeUserVersion(targetVersion)
        return
    }

    YanamixCache(driver).transaction {
        YanamixCache.Schema.migrate(driver, oldVersion, targetVersion)
        driver.writeUserVersion(targetVersion)
    }
}

private fun SqlDriver.readUserVersion(): Long = executeQuery(
    identifier = null,
    sql = "PRAGMA user_version",
    mapper = { cursor ->
        cursor.next().value
        QueryResult.Value(cursor.getLong(0) ?: 0L)
    },
    parameters = 0,
    binders = null,
).value

private fun SqlDriver.writeUserVersion(version: Long) {
    execute(
        identifier = null,
        sql = "PRAGMA user_version = $version",
        parameters = 0,
        binders = null,
    )
}
