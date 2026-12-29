package me.paxton.yanamix.platform.api.logging

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.File

/**
 * 应用日志持久化存储：**查看器只读本次内存，磁盘完整持久保存**（ADR-0071 决策 8）。
 *
 * ## 职责分离（推翻 ADR-0071 决策 3/4 混合读取）
 *
 * - **查看器（实时窗口）**：只读本进程内存缓冲（[memory]，默认 2000 条）。
 *   当本进程运行产生超过 2000 条日志后，较早的条目会从内存环形缓冲中被淘汰，在查看器中不再可见。
 * - **磁盘文件（完整档案）**：本进程写入的所有日志通过 [LaunchLogFileStore] 持续追加落盘到
 *   独立文件 `app-log-<yyyyMMdd-HHmmss>.txt` 中。单次会话内不滚动、不限大小、不自动清理。
 *   需要排查完整生命周期或已从查看器淘汰的历史日志时，查看磁盘文件即可。
 * - **清空操作**：[clearAllLogs] 仅清空内存环形缓冲并发送变更信号，磁盘上的日志文件一律不动。
 *
 * ## 双写均不阻塞调用方
 *
 * [append] 同时交给内存缓冲（立即更新序号、发变更信号）与磁盘异步队列（后台批量落盘）。
 * 两者均不等 IO，满足 [LogSink.append] 契约。
 */
class PersistentLogStorage(
    logsDirectory: File,
    scope: CoroutineScope,
    private val memory: InMemoryLogStorage = InMemoryLogStorage(maxCapacity = DEFAULT_MEMORY_CAPACITY),
    launchTimestamp: Long = System.currentTimeMillis(),
    onFailure: (String, Throwable) -> Unit = ::reportLogStorageFailureToStderr,
) : LogStorage, LogSink {
    private val job = SupervisorJob(scope.coroutineContext[Job])
    private val scope = CoroutineScope(scope.coroutineContext + job)

    private val files = LaunchLogFileStore(
        directory = logsDirectory,
        scope = this.scope,
        launchTimestamp = launchTimestamp,
        onFailure = onFailure,
    )

    internal val currentLogFile: File get() = files.currentFile

    private val _changes = MutableSharedFlow<Unit>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    ).apply { tryEmit(Unit) }
    override val changes: Flow<Unit> = _changes.asSharedFlow()

    override suspend fun append(entry: LogEntry) {
        val sequencedEntry = memory.appendAndAssignSequence(entry)
        files.enqueue(sequencedEntry)
        _changes.tryEmit(Unit)
    }

    override suspend fun readRecentLogs(maxCount: Int, minLevel: LogLevel?): List<LogEntry> =
        memory.readRecentLogs(maxCount = maxCount, minLevel = minLevel)

    override suspend fun readLogsByTag(tag: String, maxCount: Int, minLevel: LogLevel?): List<LogEntry> =
        memory.readLogsByTag(tag = tag, maxCount = maxCount, minLevel = minLevel)

    override suspend fun clearAllLogs() {
        memory.clearAllLogs()
        _changes.tryEmit(Unit)
    }

    override suspend fun getLogCount(): Long = memory.getLogCount()

    /** 等待当前积压全部落盘。供测试与关停使用；正常写入路径不调用。 */
    suspend fun flushToDisk() = files.flush()

    /** Close after the logger producer has drained; keep all accepted disk writes. */
    suspend fun close() {
        try {
            files.close()
        } finally {
            job.cancelAndJoin()
        }
    }

    /**
     * 读取本进程已落盘的日志。供测试验证落盘契约。
     */
    internal suspend fun readThisSession(maxCount: Int = 1000): List<LogEntry> =
        files.readThisSession(maxCount)

    companion object {
        /**
         * 内存缓冲默认条数，取 2000——与两处生产 DI 保持一致。
         */
        const val DEFAULT_MEMORY_CAPACITY = 2000
    }
}
