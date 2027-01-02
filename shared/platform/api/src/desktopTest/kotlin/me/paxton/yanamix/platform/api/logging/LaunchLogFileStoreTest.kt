package me.paxton.yanamix.platform.api.logging

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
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
     * 单文件未达到滚动字节上限（默认 2 MiB）时保持单文件不滚动，且所有条目完整保留。
     */
    @Test
    fun belowFileCapStaysInSingleFile() = runTest {
        val directory = tempDirectory()
        val store = LaunchLogFileStore(directory = directory, scope = newScope())

        repeat(5000) { index ->
            store.enqueue(entry("大量日志-$index", timestamp = index.toLong()))
            if ((index + 1) % 500 == 0) {
                store.flush()
            }
        }
        store.flush()

        val files = directory.listFiles().orEmpty()
        assertEquals(1, files.size, "未达单文件上限时不应滚动产生多个文件，实际: ${files.map { it.name }}")

        val restored = store.readThisSession(maxCount = 6000)
        assertEquals(5000, restored.size, "所有写入的日志必须全部完整保留")
        assertEquals("大量日志-0", restored.first().message)
        assertEquals("大量日志-4999", restored.last().message)
        assertEquals(5000L, store.persistedCount)
        assertEquals(0L, store.failedWriteCount)
        assertEquals(0L, store.droppedCount)
    }

    /**
     * 单文件达到配置的字节上限时，滚动到 app-log-<timestamp>-part<n>.txt，
     * 且 readThisSession 能跨段按顺序读回全部条目。
     */
    @Test
    fun rotatesToNumberedPartsWhenExceedingMaxFileBytes() = runTest {
        val directory = tempDirectory()
        val payload = "x".repeat(80)
        val store = LaunchLogFileStore(
            directory = directory,
            scope = newScope(),
            launchTimestamp = 1_700_000_000_000L,
            maxFileBytes = 250L,
            maxRetentionFiles = 10,
            maxRetentionBytes = 100_000L,
        )

        repeat(8) { index ->
            store.enqueue(entry("rot-$index-$payload", timestamp = index.toLong()))
        }
        store.flush()

        val managedFiles = directory.listFiles().orEmpty()
            .filter { it.isFile && it.name.startsWith("app-log-") && it.name.endsWith(".txt") }
            .sortedBy { it.name }

        assertTrue(managedFiles.size >= 3, "超出 250 字节单文件上限后应发生多次滚动，实际文件: ${managedFiles.map { it.name }}")
        assertTrue(managedFiles.any { it.name.contains("-part2.txt") }, "应生成 -part2.txt，实际: ${managedFiles.map { it.name }}")
        assertTrue(managedFiles.any { it.name.contains("-part3.txt") }, "应生成 -part3.txt，实际: ${managedFiles.map { it.name }}")
        assertTrue(managedFiles.all { it.length() <= 250L }, "每个滚动段均不得超过 250 字节，实际: ${managedFiles.map { it.name to it.length() }}")

        val restored = store.readThisSession(maxCount = 20)
        assertEquals((0 until 8).map { "rot-$it-$payload" }, restored.map { it.message })
    }

    /**
     * 启动清理仅针对 app-log-*.txt，按从旧到新删除最旧文件以满足最大文件数与总字节预算，
     * 同时不触碰无关文件、旧格式文件或子目录。
     */
    @Test
    fun startupRetentionPruningRespectsFileCountAndByteBudgetsWithoutTouchingUnrelatedEntries() = runTest {
        val directory = tempDirectory()
        directory.mkdirs()

        // 预置 5 个历史托管日志文件（各 100 字节，共 500 字节）
        val managed = (1..5).map { idx ->
            File(directory, "app-log-20260101-00000$idx.txt").apply {
                writeText("a".repeat(100))
                setLastModified(idx * 10_000L)
            }
        }
        // 无关文件、旧格式文件与同名模式子目录
        val legacyFile = File(directory, "app-log.txt").apply { writeText("legacy\n") }
        val unrelatedFile = File(directory, "notes.txt").apply { writeText("keep me\n") }
        val managedSubdir = File(directory, "app-log-20260101-000000.txt").apply { mkdirs() }
        val nestedFile = File(managedSubdir, "inside.txt").apply { writeText("nested\n") }

        val store = LaunchLogFileStore(
            directory = directory,
            scope = newScope(),
            launchTimestamp = 1_700_000_000_000L,
            maxRetentionFiles = 3,
            maxRetentionBytes = 250L,
        )
        store.flush()

        // 500 字节 > 250 字节，必须按最旧优先删到 <= 250 字节（最多保留最新的 2 个：#4 和 #5，共 200 字节）
        assertFalse(managed[0].exists(), "最旧的托管日志 #1 应被删除")
        assertFalse(managed[1].exists(), "托管日志 #2 应被删除")
        assertFalse(managed[2].exists(), "托管日志 #3 应被删除以满足总字节上限")
        assertTrue(managed[3].exists(), "较新的托管日志 #4 应保留")
        assertTrue(managed[4].exists(), "最新的托管日志 #5 应保留")

        val remainingManaged = directory.listFiles().orEmpty()
            .filter { it.isFile && it.name.startsWith("app-log-") && it.name.endsWith(".txt") }
        assertTrue(remainingManaged.size <= 3)
        assertTrue(remainingManaged.sumOf { it.length() } <= 250L)

        // 无关文件与子目录毫发无伤
        assertTrue(legacyFile.exists() && legacyFile.readText() == "legacy\n")
        assertTrue(unrelatedFile.exists() && unrelatedFile.readText() == "keep me\n")
        assertTrue(managedSubdir.isDirectory && nestedFile.exists())
    }

    /**
     * 单次长会话内持续滚动时触发留存清理，使目录文件数与总字节数始终受控。
     */
    @Test
    fun rotationTriggersRetentionPruningWithinLongRunningSession() = runTest {
        val directory = tempDirectory()
        val payload = "p".repeat(80)
        val store = LaunchLogFileStore(
            directory = directory,
            scope = newScope(),
            launchTimestamp = 1_700_000_000_000L,
            maxFileBytes = 200L,
            maxRetentionFiles = 3,
            maxRetentionBytes = 500L,
        )

        repeat(20) { index ->
            store.enqueue(entry("session-$index-$payload", timestamp = index.toLong()))
        }
        store.flush()

        val remaining = directory.listFiles().orEmpty()
            .filter { it.isFile && it.name.startsWith("app-log-") && it.name.endsWith(".txt") }
        assertTrue(remaining.size <= 3, "滚动清理后文件数不得超过 3，实际: ${remaining.map { it.name }}")
        assertTrue(remaining.sumOf { it.length() } <= 500L, "滚动清理后总字节数不得超过 500，实际: ${remaining.sumOf { it.length() }}")
        assertTrue(store.currentFile.exists(), "当前活跃文件不得被留存清理删除")
    }

    /**
     * 有界队列溢出时：enqueue 绝不阻塞，原子累计 droppedCount，按节流周期经 onFailure 上报
     * （不递归调用 AppLogger），且 flush() 与 close() 均干净完成。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun boundedChannelOverflowDropsWithoutBlockingAndReportsRateLimitedSummary() = runTest {
        val directory = tempDirectory()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val workerScope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        val nowMs = AtomicLong(1_000L)
        val failures = CopyOnWriteArrayList<Pair<String, Throwable>>()

        val store = LaunchLogFileStore(
            directory = directory,
            scope = workerScope,
            queueCapacity = 4,
            dropReportIntervalMs = 5_000L,
            ioDispatcher = dispatcher,
            clock = { nowMs.get() },
            onFailure = { message, error -> failures += message to error },
        )

        // worker 尚未调度，队列容量 4：前 4 条入队，后 6 条被非阻塞丢弃
        repeat(10) { index ->
            store.enqueue(entry("burst-$index", timestamp = index.toLong()))
        }

        assertEquals(6L, store.droppedCount, "容量 4 写入 10 条应丢弃 6 条")
        // 首次丢弃立即上报 1 次，同节流窗口内的后续 5 次丢弃被合并
        assertEquals(1, failures.size, "同节流窗口内应只上报 1 次丢弃摘要，实际: $failures")
        assertContains(failures.single().first, "队列已满")

        // 推进时钟跨过节流窗口后再触发 1 次丢弃，应上报合并后的增量摘要
        nowMs.addAndGet(5_000L)
        store.enqueue(entry("burst-10", timestamp = 10L))
        assertEquals(7L, store.droppedCount)
        assertEquals(2, failures.size, "跨节流窗口后应再次上报丢弃摘要，实际: $failures")
        assertContains(failures[1].first, "已丢弃 6 条")
        assertContains(failures[1].first, "累计丢弃 7 条")

        // 推进同一窗口内最后 1 次丢弃，将在 close() 时补报
        store.enqueue(entry("burst-11", timestamp = 11L))
        assertEquals(8L, store.droppedCount)
        assertEquals(2, failures.size)

        // 调度后台协程消费已入队的 4 条，flush() 与 close() 必须干净完成不挂死
        advanceUntilIdle()
        store.flush()
        assertEquals(4L, store.persistedCount)
        assertEquals(0L, store.failedWriteCount)

        store.close()
        assertEquals(3, failures.size, "close() 应补报窗口内尚未上报的丢弃计数")
        assertContains(failures[2].first, "已丢弃 1 条")
        assertContains(failures[2].first, "累计丢弃 8 条")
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
        assertEquals(0L, store.persistedCount, "失败批次不得计入成功落盘计数")
        assertEquals(1L, store.failedWriteCount, "失败批次必须计入失败写入计数")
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

    @Test
    fun appLogRetentionLeavesMpvLogSnapshotsInSameDirectoryUntouched() = runTest {
        val directory = tempDirectory()
        directory.mkdirs()

        val oldAppLogs = (1..4).map { idx ->
            File(directory, "app-log-20260101-00000$idx.txt").apply {
                writeText("a".repeat(100))
                setLastModified(idx * 10_000L)
            }
        }
        val mpvSnapshots = (1..3).map { idx ->
            File(directory, "mpv-log-20260101-00000$idx.txt").apply {
                writeText("m".repeat(100))
                setLastModified(idx * 1_000L)
            }
        }

        val store = LaunchLogFileStore(
            directory = directory,
            scope = newScope(),
            launchTimestamp = 1_700_000_000_000L,
            maxRetentionFiles = 2,
            maxRetentionBytes = 250L,
        )
        store.flush()

        assertFalse(oldAppLogs[0].exists())
        assertFalse(oldAppLogs[1].exists())
        assertTrue(oldAppLogs[2].exists())
        assertTrue(oldAppLogs[3].exists())
        mpvSnapshots.forEach { snapshot ->
            assertTrue(snapshot.exists(), "LaunchLogFileStore retention must not delete ${snapshot.name}")
        }
    }
}
