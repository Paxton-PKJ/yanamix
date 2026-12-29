package me.paxton.yanamix.platform.api.logging

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 基于内存环形缓冲区的日志存储实现。
 * 只保留最近的 N 条日志，适合轻量级日志查看场景。
 * 线程安全，使用 Mutex 保护并发访问。
 */
class InMemoryLogStorage(
    private val maxCapacity: Int = 5000,
) : LogStorage, LogSink {
    private val buffer = ArrayDeque<LogEntry>(maxCapacity.coerceAtMost(5000))
    private val mutex = Mutex()
    private var nextSequence = 0L

    /**
     * 变更信号载体。`replay = 1` 使**订阅者一订阅就立刻收到一条**（初始由 [MutableSharedFlow.tryEmit] 预置，
     * 之后是最近一次变更），从而满足 [LogStorage.changes] 的「订阅即得一次」契约——消费方无需在订阅前自己
     * 先读一次，也就没有「读完与订阅上之间丢信号」的窗口。
     *
     * [BufferOverflow.DROP_OLDEST] 使 [tryEmit] 恒成功且永不挂起——写日志路径不能因为「没有订阅者消费得够
     * 快」而阻塞或丢失日志本身（条目已在 buffer 里，这里丢掉的只是重复的「该刷新了」提示，合并成一次即可）。
     */
    private val _changes = MutableSharedFlow<Unit>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    ).apply { tryEmit(Unit) }
    override val changes: Flow<Unit> = _changes.asSharedFlow()

    /**
     * 添加一条日志到缓冲区。当容量超过限制时，自动移除最旧的条目。
     */
    override suspend fun append(entry: LogEntry) {
        appendAndAssignSequence(entry)
    }

    /**
     * 为条目分配当前内存视图中的身份并写入缓冲区。序号分配与缓冲区写入共用同一把锁，
     * 因此并发 append 仍严格保持唯一、单调的写入序列。
     */
    internal suspend fun appendAndAssignSequence(entry: LogEntry): LogEntry {
        val sequencedEntry = mutex.withLock {
            val assigned = entry.copy(sequence = nextSequence++)
            if (buffer.size >= maxCapacity) {
                buffer.removeFirst()
            }
            buffer.addLast(assigned)
            assigned
        }
        // 在锁外发射：订阅者收到信号会立刻回来 readRecentLogs（同一把锁），锁内发射对
        // MutableSharedFlow 而言虽不会重入死锁，但会把消费方的读取延后到本次写入之外，语义更干净。
        notifyChanged()
        return sequencedEntry
    }

    /**
     * 为从磁盘恢复的条目分配序号，但不把历史灌入当前进程的环形缓冲区。
     * PersistentLogStorage 用它与实时 append 共享同一计数器，避免两段各自编号后相撞。
     */
    internal suspend fun assignSequence(entry: LogEntry): LogEntry = mutex.withLock {
        entry.copy(sequence = nextSequence++)
    }

    override suspend fun readRecentLogs(maxCount: Int, minLevel: LogLevel?): List<LogEntry> = mutex.withLock {
        buffer.asReversed()
            .asSequence()
            .filter { minLevel == null || it.level >= minLevel }
            .take(maxCount)
            .toList()
    }

    override suspend fun readLogsByTag(tag: String, maxCount: Int, minLevel: LogLevel?): List<LogEntry> = mutex.withLock {
        buffer.asReversed()
            .asSequence()
            .filter { it.tag == tag }
            .filter { minLevel == null || it.level >= minLevel }
            .take(maxCount)
            .toList()
    }

    override suspend fun clearAllLogs() {
        mutex.withLock {
            buffer.clear()
        }
        notifyChanged()
    }

    override suspend fun getLogCount(): Long = mutex.withLock {
        buffer.size.toLong()
    }

    private fun notifyChanged() {
        _changes.tryEmit(Unit)
    }
}
