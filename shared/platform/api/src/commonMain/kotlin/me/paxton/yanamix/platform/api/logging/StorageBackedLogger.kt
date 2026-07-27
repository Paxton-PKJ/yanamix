package me.paxton.yanamix.platform.api.logging

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 增强版 AppLogger,同时写入日志存储。
 * 包装现有 logger,在记录日志的同时保存到 LogStorage 供查看。
 */
class StorageBackedLogger(
    private val delegate: AppLogger,
    private val storage: InMemoryLogStorage,
    private val scope: CoroutineScope,
) : AppLogger {
    override fun log(
        level: LogLevel,
        tag: String,
        message: String,
        cause: Throwable?,
        context: LogContext?,
    ) {
        // 先写入底层 logger（输出到控制台/logcat）
        delegate.log(level, tag, message, cause, context)

        // 异步写入存储，不阻塞日志调用
        scope.launch(Dispatchers.Default) {
            storage.append(
                LogEntry(
                    timestamp = System.currentTimeMillis(),
                    level = level,
                    tag = tag,
                    message = message,
                    throwableMessage = cause?.let { "${it::class.simpleName}: ${it.message}" },
                    context = context,
                )
            )
        }
    }
}
