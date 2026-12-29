package me.paxton.yanamix.platform.api.logging

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [PersistentLogStorage] 的核心契约：**查看器只读本次内存，磁盘完整持久保存**（ADR-0071 决策 8）。
 */
class PersistentLogStorageTest {

    private val scopes = mutableListOf<CoroutineScope>()
    private val directories = mutableListOf<File>()

    @AfterTest
    fun tearDown() {
        scopes.forEach { it.cancel() }
        directories.forEach { it.deleteRecursively() }
    }

    private fun tempDirectory(): File =
        File(System.getProperty("java.io.tmpdir"), "yanamix-persistent-log-${System.nanoTime()}")
            .also { directories += it }

    private fun newScope(): CoroutineScope = CoroutineScope(SupervisorJob()).also { scopes += it }

    private fun storage(
        directory: File,
        memoryCapacity: Int = 100,
        launchTimestamp: Long = System.currentTimeMillis(),
        onFailure: (String, Throwable) -> Unit = { message, error -> throw AssertionError("$message: $error") },
    ) = PersistentLogStorage(
        logsDirectory = directory,
        scope = newScope(),
        memory = InMemoryLogStorage(maxCapacity = memoryCapacity),
        launchTimestamp = launchTimestamp,
        onFailure = onFailure,
    )

    private fun entry(
        message: String,
        timestamp: Long = 1L,
        level: LogLevel = LogLevel.Info,
        tag: String = "Test",
    ) = LogEntry(timestamp = timestamp, level = level, tag = tag, message = message)

    /**
     * 重建实例后，新实例查看器只读本进程内存（为空），但旧实例写盘的文件在磁盘上原样存活。
     */
    @Test
    fun logsSurviveStorageRecreation() = runTest {
        val directory = tempDirectory()

        val first = storage(directory, launchTimestamp = 1_000_000L)
        first.append(entry("重启前写的第一条", timestamp = 10L))
        first.append(entry("重启前写的第二条", timestamp = 20L))
        first.flushToDisk()

        val firstFile = first.currentLogFile
        assertTrue(firstFile.exists())
        val firstBytes = firstFile.readBytes()

        // 新实例模拟重启后新进程，查看器只读本进程内存
        val second = storage(directory, launchTimestamp = 2_000_000L)
        val logs = second.readRecentLogs(maxCount = 100)

        assertTrue(logs.isEmpty(), "新实例查看器只读本进程内存，不读上次磁盘文件")
        assertEquals(0L, second.getLogCount(), "新实例日志条数初始应为 0")

        // 验证上次磁盘文件原样存在
        assertTrue(firstFile.exists(), "旧日志文件必须依然留在磁盘上")
        assertEquals(firstBytes.toList(), firstFile.readBytes().toList(), "旧日志文件内容不得被改动")
    }

    /**
     * **主判据**：目录里预置一个上次启动的文件（含若干条），新构造 PersistentLogStorage 后
     * readRecentLogs 只返回本进程 append 的，绝不混入上次启动的文件条目。
     */
    @Test
    fun viewerNeverReadsPreviousLaunchFile() = runTest {
        val directory = tempDirectory()
        directory.mkdirs()

        // 预置上次启动的日志文件
        val prevFile = File(directory, "app-log-20260101-000000.txt")
        prevFile.writeText(
            buildString {
                append(LogEntryLineCodec.encode(entry("上次启动的遗留日志-1", timestamp = 10L)))
                append('\n')
                append(LogEntryLineCodec.encode(entry("上次启动的遗留日志-2", timestamp = 20L)))
                append('\n')
            },
        )

        val store = storage(directory, launchTimestamp = 2_000_000L)
        store.append(entry("本次启动写入的日志", timestamp = 30L))
        store.flushToDisk()

        val recentLogs = store.readRecentLogs(maxCount = 100)

        assertEquals(
            listOf("本次启动写入的日志"),
            recentLogs.map { it.message },
            "查看器只读本次进程内存，绝不得读入上次启动文件的条目",
        )
        assertEquals(1L, store.getLogCount(), "条数统计只反映本进程日志")
    }

    /**
     * 「订阅即得一次」——[LogStorage.changes] 契约。
     */
    @Test
    fun subscribingAloneYieldsOneSignalOnFreshStorage() = runTest {
        val store = storage(tempDirectory())

        val firstSignal = launch { store.changes.first() }

        firstSignal.join()
        assertEquals(0L, store.getLogCount())
    }

    /** 订阅时那条 replay 之外，append 必须再发一条。 */
    @Test
    fun appendEmitsChangeSignal() = runTest {
        val store = storage(tempDirectory())
        val signals = mutableListOf<Unit>()

        val collector = launch { store.changes.collect { signals += it } }
        yield()
        assertEquals(1, signals.size, "订阅应先收到一条 replay 信号")

        store.append(entry("新日志"))
        yield()
        collector.cancel()

        assertTrue(signals.size >= 2, "append 应额外发出信号，实际共 ${signals.size} 条")
    }

    /**
     * 清空只清内存，磁盘文件一律不动。
     */
    @Test
    fun clearAllLogsRemovesBothMemoryAndDisk() = runTest {
        val directory = tempDirectory()
        val store = storage(directory)
        store.append(entry("写入一条日志", timestamp = 10L))
        store.flushToDisk()
        assertEquals(1L, store.getLogCount())

        val logFile = store.currentLogFile
        assertTrue(logFile.exists())
        val fileBytesBeforeClear = logFile.readBytes()

        store.clearAllLogs()

        // 内存已清空
        assertTrue(store.readRecentLogs(maxCount = 100).isEmpty(), "清空后查看器读不到日志")
        assertEquals(0L, store.getLogCount(), "清空后条数应为 0")

        // 磁盘文件依然存在且内容未变
        assertTrue(logFile.exists(), "清空只清内存，磁盘文件必须保留")
        assertEquals(fileBytesBeforeClear.toList(), logFile.readBytes().toList(), "磁盘文件内容不得被清空修改")
    }

    /**
     * clearAllLogs 独立测试（验证 clearKeepsFilesOnDisk）：
     * clearAllLogs 后内存空、readRecentLogs 空，但本次文件仍在且内容不变。
     */
    @Test
    fun clearKeepsFilesOnDisk() = runTest {
        val directory = tempDirectory()
        val store = storage(directory)
        store.append(entry("保存在磁盘上的日志", timestamp = 100L))
        store.flushToDisk()

        val file = store.currentLogFile
        val bytes = file.readBytes()

        store.clearAllLogs()

        assertEquals(0L, store.getLogCount())
        assertTrue(store.readRecentLogs(maxCount = 50).isEmpty())
        assertTrue(file.exists())
        assertEquals(bytes.toList(), file.readBytes().toList(), "clearAllLogs 绝不得删除或改动磁盘文件")
    }

    /** 等级筛选只作用于内存段（查看器）。 */
    @Test
    fun minLevelFilterAppliesToBothSegments() = runTest {
        val directory = tempDirectory()
        val first = storage(directory, launchTimestamp = 1_000_000L)
        first.append(entry("上次进程的 Error", level = LogLevel.Error))
        first.flushToDisk()

        val second = storage(directory, launchTimestamp = 2_000_000L)
        second.append(entry("本次进程的 Debug", level = LogLevel.Debug))
        second.append(entry("本次进程的 Error", level = LogLevel.Error))
        second.flushToDisk()

        val errors = second.readRecentLogs(maxCount = 100, minLevel = LogLevel.Error)

        assertEquals(listOf("本次进程的 Error"), errors.map { it.message })
    }

    /** 标签筛选只作用于内存段（查看器）。 */
    @Test
    fun tagFilterAppliesToBothSegments() = runTest {
        val directory = tempDirectory()
        val first = storage(directory, launchTimestamp = 1_000_000L)
        first.append(entry("上次进程的 Network", tag = "Network"))
        first.flushToDisk()

        val second = storage(directory, launchTimestamp = 2_000_000L)
        second.append(entry("本次进程的 Network", tag = "Network"))
        second.append(entry("本次进程的 Cache", tag = "Cache"))
        second.flushToDisk()

        val networkLogs = second.readLogsByTag(tag = "Network", maxCount = 100)

        assertEquals(listOf("本次进程的 Network"), networkLogs.map { it.message })
    }

    /**
     * 写入路径不因落盘失败而中断，且失败不静默吞掉、不经过 AppLogger。
     */
    @Test
    fun diskFailureIsReportedAndDoesNotBreakInMemoryLogging() = runTest {
        val parent = tempDirectory()
        parent.mkdirs()
        val blocked = File(parent, "logs")
        blocked.writeText("我是一个文件，不是目录")

        val failures = mutableListOf<String>()
        val store = storage(blocked, onFailure = { message, _ -> failures += message })

        store.append(entry("落盘会失败，但内存必须仍然可读"))
        store.flushToDisk()

        assertEquals(
            listOf("落盘会失败，但内存必须仍然可读"),
            store.readRecentLogs(maxCount = 10).map { it.message },
            "落盘失败不得影响内存日志",
        )
        assertTrue(failures.isNotEmpty(), "落盘失败必须上报，不得静默吞掉")
        assertContains(failures.first(), "写入日志文件失败")
    }

    /**
     * 落盘失败的上报不得再次触发落盘。
     */
    @Test
    fun diskFailureReportingDoesNotRecurse() = runTest {
        val parent = tempDirectory()
        parent.mkdirs()
        val blocked = File(parent, "logs")
        blocked.writeText("我是一个文件，不是目录")

        var failureReports = 0
        val store = storage(blocked, onFailure = { _, _ -> failureReports += 1 })

        store.append(entry("触发一次落盘失败"))
        store.flushToDisk()

        assertEquals(1, failureReports, "一次落盘失败应恰好上报一次，实际 $failureReports 次（疑似递归）")
    }

    /**
     * 核心断言：内存段满后旧条目被淘汰（查看器不可见），但磁盘上依然完整保留所有 20 条。
     */
    @Test
    fun entriesEvictedFromMemoryRemainOnDisk() = runTest {
        val directory = tempDirectory()
        val store = storage(directory, memoryCapacity = 5)
        repeat(20) { index -> store.append(entry("条目-$index", timestamp = index.toLong())) }
        store.flushToDisk()

        // 本进程内存（查看器）只剩被淘汰后保留的最新 5 条
        val viewerLogs = store.readRecentLogs(maxCount = 100)
        assertEquals(5, viewerLogs.size, "内存容量为 5 时，查看器只能看到最新的 5 条")
        assertEquals("条目-19", viewerLogs.first().message)
        assertEquals("条目-15", viewerLogs.last().message)

        // 磁盘上完整保留全部 20 条
        val diskLogs = store.readThisSession(maxCount = 100)
        assertEquals(20, diskLogs.size, "被内存淘汰的条目必须全部保留在磁盘文件中")
        assertEquals("条目-0", diskLogs.first().message)
        assertEquals("条目-19", diskLogs.last().message)
    }

    /**
     * 目录下预置旧格式文件 app-log.txt / app-log.1.txt / app-log.prev-session.txt，
     * 新构造后三者字节数不变、不被读入。
     */
    @Test
    fun legacyFilesAreLeftUntouched() = runTest {
        val directory = tempDirectory()
        directory.mkdirs()

        val f1 = File(directory, "app-log.txt").apply { writeText("legacy 1\n") }
        val f2 = File(directory, "app-log.1.txt").apply { writeText("legacy 2\n") }
        val f3 = File(directory, "app-log.prev-session.txt").apply { writeText("legacy 3\n") }
        val initialBytes = listOf(f1.length(), f2.length(), f3.length())

        val store = storage(directory)
        store.append(entry("本次日志"))
        store.flushToDisk()

        val afterBytes = listOf(f1.length(), f2.length(), f3.length())
        assertEquals(initialBytes, afterBytes, "旧格式文件字节数不得改变")

        val logs = store.readRecentLogs(maxCount = 100)
        assertEquals(listOf("本次日志"), logs.map { it.message }, "查看器绝不读取旧格式文件")
    }

    /** 空目录（首次运行）不报错、不发假信号内容。 */
    @Test
    fun freshInstallReadsEmptyWithoutFailure() = runTest {
        val store = storage(tempDirectory())

        assertTrue(store.readRecentLogs(maxCount = 100).isEmpty())
        assertEquals(0L, store.getLogCount())
        assertFalse(store.readLogsByTag("Any", maxCount = 10).isNotEmpty())
    }
}
