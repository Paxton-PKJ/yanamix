package me.paxton.yanamix.platform.api.logging

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 基于内存环形缓冲区的日志存储实现。
 * 只保留最近的 N 条日志，适合轻量级日志查看场景。
 * 线程安全，使用 Mutex 保护并发访问。
 */
class InMemoryLogStorage(
    private val maxCapacity: Int = 5000,
) : LogStorage {
    private val buffer = ArrayDeque<LogEntry>(maxCapacity.coerceAtMost(5000))
    private val mutex = Mutex()

    /**
     * 添加一条日志到缓冲区。当容量超过限制时，自动移除最旧的条目。
     */
    suspend fun append(entry: LogEntry) = mutex.withLock {
        if (buffer.size >= maxCapacity) {
            buffer.removeFirst()
        }
        buffer.addLast(entry)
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

    override suspend fun clearAllLogs() = mutex.withLock {
        buffer.clear()
    }

    override suspend fun getLogCount(): Long = mutex.withLock {
        buffer.size.toLong()
    }
}
