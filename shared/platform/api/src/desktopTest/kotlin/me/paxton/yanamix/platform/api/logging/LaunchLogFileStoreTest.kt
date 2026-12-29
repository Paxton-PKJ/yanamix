package me.paxton.yanamix.platform.api.logging

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [LaunchLogFileStore] 的落盘、多启动隔离、同秒防撞与失败上报契约。
 */
class LaunchLogFileStoreTest {

    private val scopes = mutableListOf<CoroutineScope>()
    private val directories = mutableListOf<File>()

    @AfterTest
    fun tearDown() {
        scopes.forEach { it.cancel() }
        directories.forEach { it.deleteRecursively() }
    }

    private fun tempDirectory(): File =
        File(System.getProperty("java.io.tmpdir"), "yanamix-log-test-${System.nanoTime()}")
            .also { directories += it }

    private fun newScope(): CoroutineScope = CoroutineScope(SupervisorJob()).also { scopes += it }

    private fun entry(message: String, timestamp: Long = 1L) = LogEntry(
        timestamp = timestamp,
        level = LogLevel.Info,
        tag = "Test",
        message = message,
    )

    /**
     * 单条日志实测平均字节数闸门。
     */
    @Test
    fun encodedEntrySizeMatchesTheCapacityAssumption() {
        val httpRequest = LogEntry(
            timestamp = 1_717_000_000_000L,
            level = LogLevel.Verbose,
            tag = "EmbyImageHttp",
            message = "GET http://192.168.1.10:8096/Items/a1b2c3d4e5f6/Images/Primary?maxWidth=400&tag=9f8e7d → 200",
            context = LogContext(extras = mapOf(LogContext.EXTRA_HTTP_STATUS to "200")),
            traceId = "6f4a2c8e1b0d",
            requestId = "3a9f7c2e",
            pageScope = "Library",
        )
        val cacheHit = LogEntry(
            timestamp = 1_717_000_000_001L,
            level = LogLevel.Debug,
            tag = "CachingMediaRepository",
            message = "获取继续观看 → 命中缓存（陈旧），后台回源刷新",
            context = LogContext(
                domain = LogDomain.Library,
                operation = "获取继续观看",
                extras = mapOf(
                    LogContext.EXTRA_CACHE_RESULT to LogContext.CACHE_RESULT_HIT_STALE,
                    LogContext.EXTRA_SERVER_NAME to "家庭影院",
                ),
            ),
            traceId = "6f4a2c8e1b0d",
            pageScope = "Library",
        )
        val plainOperation = LogEntry(
            timestamp = 1_717_000_000_002L,
            level = LogLevel.Info,
            tag = "RealServerRepository",
            message = "恢复会话成功",
            context = LogContext(domain = LogDomain.Server, operation = "恢复会话"),
        )

        val samples = listOf(httpRequest, cacheHit, plainOperation)
        val sizes = samples.map { (LogEntryLineCodec.encode(it).toByteArray().size + 1).toLong() }
        val average = sizes.sum() / sizes.size

        assertTrue(
            average <= LaunchLogFileStore.MEASURED_ENTRY_BYTES,
            "实测平均 $average 字节已超过 MEASURED_ENTRY_BYTES=${LaunchLogFileStore.MEASURED_ENTRY_BYTES}，" +
                "须复核容量论证。各样本：$sizes",
        )
        assertTrue(
            average >= LaunchLogFileStore.MEASURED_ENTRY_BYTES / 4,
            "实测平均 $average 字节远小于常量 ${LaunchLogFileStore.MEASURED_ENTRY_BYTES}，常量疑似虚高",
        )
    }

    /**
     * 旧文件原样保留、新文件独立。
     */
    @Test
    fun entriesSurviveANewStoreOverTheSameDirectory() = runTest {
        val directory = tempDirectory()
        val writer = LaunchLogFileStore(directory = directory, scope = newScope(), launchTimestamp = 1_000_000L)

        writer.enqueue(entry("第一条", timestamp = 10L))
        writer.enqueue(entry("第二条", timestamp = 20L))
        writer.flush()

        val firstFile = writer.currentFile
        val firstBytes = firstFile.readBytes()

        // 换一个全新实例，注入不同启动时刻
        val reader = LaunchLogFileStore(directory = directory, scope = newScope(), launchTimestamp = 2_000_000L)
        reader.enqueue(entry("新启动的第一条", timestamp = 30L))
        reader.flush()

        // 旧文件原样保留
        assertTrue(firstFile.exists(), "旧启动文件必须依然存在")
        assertEquals(firstBytes.toList(), firstFile.readBytes().toList(), "旧启动文件内容不得被改动")
        // 新文件独立写入
        assertEquals(listOf("新启动的第一条"), reader.readThisSession(maxCount = 10).map { it.message })
    }

    /**
     * 同目录两次构造（模拟两次启动，注入不同启动时刻），各写数条 →
     * 目录下两个文件、内容互不混入、旧文件字节数不变。
     */
    @Test
    fun eachLaunchWritesItsOwnFile() = runTest {
        val directory = tempDirectory()
        val launch1 = LaunchLogFileStore(directory = directory, scope = newScope(), launchTimestamp = 1_000_000L)
        launch1.enqueue(entry("启动1-条目1", timestamp = 100L))
        launch1.enqueue(entry("启动1-条目2", timestamp = 200L))
        launch1.flush()

        val file1 = launch1.currentFile
        val bytes1 = file1.length()
        assertTrue(file1.exists())

        val launch2 = LaunchLogFileStore(directory = directory, scope = newScope(), launchTimestamp = 2_000_000L)
        launch2.enqueue(entry("启动2-条目1", timestamp = 300L))
        launch2.flush()

        val file2 = launch2.currentFile
        assertTrue(file2.exists())
        assertEquals(bytes1, file1.length(), "旧文件字节数不得改变")

        val entries1 = launch1.readThisSession(100).map { it.message }
        val entries2 = launch2.readThisSession(100).map { it.message }

        assertEquals(listOf("启动1-条目1", "启动1-条目2"), entries1)
        assertEquals(listOf("启动2-条目1"), entries2)
    }

    /**
     * 同一秒内两次启动撞名时追加 -1/-2 后缀，不覆盖。
     */
    @Test
    fun sameSecondLaunchDoesNotOverwrite() = runTest {
        val directory = tempDirectory()
        val sameSecondTimestamp = 1_700_000_000_000L

        val launch1 = LaunchLogFileStore(directory = directory, scope = newScope(), launchTimestamp = sameSecondTimestamp)
        launch1.enqueue(entry("同秒第一次启动"))
        launch1.flush()

        val launch2 = LaunchLogFileStore(directory = directory, scope = newScope(), launchTimestamp = sameSecondTimestamp)
        launch2.enqueue(entry("同秒第二次启动"))
        launch2.flush()

        val launch3 = LaunchLogFileStore(directory = directory, scope = newScope(), launchTimestamp = sameSecondTimestamp)
        launch3.enqueue(entry("同秒第三次启动"))
        launch3.flush()

        val files = directory.listFiles().orEmpty().sortedBy { it.name }
        assertEquals(3, files.size, "同秒启动应创建 3 个独立文件，实际: ${files.map { it.name }}")
        assertTrue(launch1.currentFile.exists())
        assertTrue(launch2.currentFile.exists())
        assertTrue(launch3.currentFile.exists())
        assertTrue(launch2.currentFile.name.endsWith("-1.txt"))
        assertTrue(launch3.currentFile.name.endsWith("-2.txt"))

        assertEquals(listOf("同秒第一次启动"), launch1.readThisSession(10).map { it.message })
        assertEquals(listOf("同秒第二次启动"), launch2.readThisSession(10).map { it.message })
        assertEquals(listOf("同秒第三次启动"), launch3.readThisSession(10).map { it.message })
    }

    /**
     * 一次运行内不滚动、不限大小：写入大量条目（远超旧的 1 MB 门槛），仍是单文件、条目不丢。
     */
    @Test
    fun noRotationWithinALaunch() = runTest {
        val directory = tempDirectory()
        val store = LaunchLogFileStore(directory = directory, scope = newScope())

        // 写入 5000 条（按实测单条 256 字节计算已超 1.2 MB，旧方案 1 MB 必发生滚动）
        repeat(5000) { index ->
            store.enqueue(entry("大量日志-$index", timestamp = index.toLong()))
        }
        store.flush()

        val files = directory.listFiles().orEmpty()
        assertEquals(1, files.size, "单次会话内不应滚动产生多个文件，实际: ${files.map { it.name }}")

        val restored = store.readThisSession(maxCount = 6000)
        assertEquals(5000, restored.size, "所有写入的日志必须全部完整保留，不得被滚动淘汰")
        assertEquals("大量日志-0", restored.first().message)
        assertEquals("大量日志-4999", restored.last().message)
    }

    /**
     * 目录下预置旧格式文件 app-log.txt / app-log.1.txt / app-log.prev-session.txt，
     * 新构造后三者字节数不变、不被读入。
     */
    @Test
    fun legacyFilesAreLeftUntouched() = runTest {
        val directory = tempDirectory()
        directory.mkdirs()

        val legacyCurrent = File(directory, "app-log.txt").apply { writeText("legacy current\n") }
        val legacyPrevious = File(directory, "app-log.1.txt").apply { writeText("legacy previous\n") }
        val legacyPrevSession = File(directory, "app-log.prev-session.txt").apply { writeText("legacy prev session\n") }

        val initialBytes = listOf(legacyCurrent.length(), legacyPrevious.length(), legacyPrevSession.length())

        val store = LaunchLogFileStore(directory = directory, scope = newScope())
        store.enqueue(entry("新格式日志"))
        store.flush()

        val currentBytes = listOf(legacyCurrent.length(), legacyPrevious.length(), legacyPrevSession.length())
        assertEquals(initialBytes, currentBytes, "旧格式文件字节数不得发生任何变化")

        val logs = store.readThisSession(100)
        assertEquals(listOf("新格式日志"), logs.map { it.message }, "新实例只读本进程文件，绝不读入旧格式文件")
    }

    /** 读取超出 maxCount 时保留最新的。 */
    @Test
    fun readKeepsNewestWhenExceedingMaxCount() = runTest {
        val directory = tempDirectory()
        val store = LaunchLogFileStore(directory = directory, scope = newScope())

        repeat(50) { index -> store.enqueue(entry("条目-$index", timestamp = index.toLong())) }
        store.flush()

        val restored = store.readThisSession(maxCount = 5)

        assertEquals(listOf(45L, 46L, 47L, 48L, 49L), restored.map { it.timestamp })
    }

    /**
     * 落盘失败不静默吞掉，且不经过 AppLogger。
     */
    @Test
    fun writeFailureIsReportedWithoutGoingThroughAppLogger() = runTest {
        val parent = tempDirectory()
        parent.mkdirs()
        val blocked = File(parent, "logs")
        blocked.writeText("我是一个文件，不是目录")

        val failures = mutableListOf<Pair<String, Throwable>>()
        val store = LaunchLogFileStore(
            directory = blocked,
            scope = newScope(),
            onFailure = { message, error -> failures += message to error },
        )

        store.enqueue(entry("这条写不进去"))
        store.flush()

        assertEquals(1, failures.size, "落盘失败必须上报恰好一次，实际 ${failures.size} 次")
        assertContains(failures.single().first, "写入日志文件失败")
    }

    /**
     * 取消不是失败。
     */
    @Test
    fun cancellationIsNotReportedAsFailure() = runTest {
        val directory = tempDirectory()
        val failures = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob())
        val store = LaunchLogFileStore(
            directory = directory,
            scope = scope,
            onFailure = { message, _ -> failures += message },
        )

        store.enqueue(entry("取消前写入的一条"))
        store.flush()

        val drainJobs = scope.coroutineContext[Job]?.children?.toList().orEmpty()
        assertEquals(1, drainJobs.size, "存储应恰好持有一个写入协程")
        scope.cancel()
        drainJobs.forEach { it.join() }

        assertTrue(failures.isEmpty(), "取消被误报为落盘失败：$failures")
    }

    /** 目录不存在时首次写入自行建立。 */
    @Test
    fun missingDirectoryIsCreatedOnFirstWrite() = runTest {
        val directory = File(tempDirectory(), "nested/logs")
        assertFalse(directory.exists())
        val failures = mutableListOf<String>()
        val store = LaunchLogFileStore(
            directory = directory,
            scope = newScope(),
            onFailure = { message, _ -> failures += message },
        )

        store.enqueue(entry("建目录"))
        store.flush()

        assertTrue(failures.isEmpty(), "不应有失败上报：$failures")
        assertEquals(listOf("建目录"), store.readThisSession(maxCount = 10).map { it.message })
    }
}
