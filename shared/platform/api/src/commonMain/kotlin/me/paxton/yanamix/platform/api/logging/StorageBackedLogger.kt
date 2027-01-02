package me.paxton.yanamix.platform.api.logging

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 增强版 AppLogger,同时写入日志存储。
 * 包装现有 logger,在记录日志的同时保存到 LogStorage 供查看。
 */
class StorageBackedLogger(
    private val delegate: AppLogger,
    private val sink: LogSink,
    scope: CoroutineScope,
    private val minLevelProvider: () -> LogLevel = { LogLevel.Verbose },
    private val maxStackTraceLines: Int = StackTraceFormatter.DEFAULT_LOG_MAX_LINES,
    private val maxStackTraceChars: Int = StackTraceFormatter.DEFAULT_LOG_MAX_CHARS,
) : AppLogger {
    constructor(
        delegate: AppLogger,
        sink: LogSink,
        scope: CoroutineScope,
        levelController: LogLevelController,
        maxStackTraceLines: Int = StackTraceFormatter.DEFAULT_LOG_MAX_LINES,
        maxStackTraceChars: Int = StackTraceFormatter.DEFAULT_LOG_MAX_CHARS,
    ) : this(
        delegate = delegate,
        sink = sink,
        scope = scope,
        minLevelProvider = { levelController.currentLevel },
        maxStackTraceLines = maxStackTraceLines,
        maxStackTraceChars = maxStackTraceChars,
    )

    private val job = SupervisorJob(scope.coroutineContext[Job])
    private val scope = CoroutineScope(scope.coroutineContext + job)

    /** Finish already accepted appends without cancelling the caller's scope. */
    suspend fun close() {
        job.complete()
        job.join()
    }

    override fun log(
        level: LogLevel,
        tag: String,
        message: String,
        cause: Throwable?,
        context: LogContext?,
    ) {
        if (level < minLevelProvider()) return

        val redactedMessage = LogRedactor.redact(message)
        val redactedContext = LogRedactor.redactContext(context)
        val redactedCause = cause?.let(LogRedactor::redactThrowable)
        val redactedThrowableMessage = cause?.let {
            "${it::class.simpleName}: ${LogRedactor.redactNullable(it.message)}"
        }

        // 先写入底层 logger（输出到控制台/logcat）
        delegate.log(level, tag, redactedMessage, redactedCause, redactedContext)

        // 关键：traceId / requestId / pageScope 存放在调用方线程的 ThreadLocal（经协程 asContextElement
        // 镜像），而 storage.append 在 Dispatchers.Default 上异步执行——切线程后 ThreadLocal 已丢失。
        // 因此必须在此同步段（调用方线程）先捕获，再交给 launch。
        // timestamp 同样在此捕获：若放到 launch 内取值，重定向跳转等紧邻日志的先后顺序会失真。
        val traceId = currentTraceId()
        val requestId = currentRequestId()
        val pageScope = currentPageScope()
        val timestamp = System.currentTimeMillis()

        // 异步写入存储，不阻塞日志调用
        scope.launch(Dispatchers.Default) {
            val stackTrace = if (redactedCause != null && (level == LogLevel.Warning || level == LogLevel.Error)) {
                StackTraceFormatter.formatBounded(
                    throwable = redactedCause,
                    maxLines = maxStackTraceLines,
                    maxChars = maxStackTraceChars,
                    alreadyRedacted = true,
                )
            } else {
                null
            }
            sink.append(
                LogEntry(
                    timestamp = timestamp,
                    level = level,
                    tag = tag,
                    message = redactedMessage,
                    throwableMessage = redactedThrowableMessage,
                    context = redactedContext,
                    traceId = traceId,
                    requestId = requestId,
                    pageScope = pageScope,
                    stackTrace = stackTrace,
                )
            )
        }
    }
}
