package me.paxton.yanamix.platform.api.logging

/**
 * Chaining [Thread.UncaughtExceptionHandler] that records uncaught crashes via [crashReporter],
 * performs a bounded best-effort flush of persisted logs, guards against recursive crashes,
 * and delegates to [previousHandler].
 */
class CrashUncaughtExceptionHandler(
    private val crashReporter: CrashReporter,
    private val platformId: String,
    private val flushLogs: () -> Unit = {},
    private val previousHandler: Thread.UncaughtExceptionHandler? = null,
    private val onInternalFailure: (String, Throwable) -> Unit = ::reportCrashWriterFailureToStderr,
) : Thread.UncaughtExceptionHandler {
    private val handling = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        if (handling.get() == true) {
            return
        }
        handling.set(true)
        try {
            try {
                @Suppress("DEPRECATION")
                val threadId = thread.id.toString()
                crashReporter.record(
                    error = throwable,
                    context = mapOf(
                        "source" to "uncaught_exception",
                        "platform" to platformId,
                        "thread" to thread.name,
                        "thread_id" to threadId,
                    ),
                )
            } catch (recordFailure: Throwable) {
                runCatching {
                    onInternalFailure("Failed to record uncaught exception", recordFailure)
                }
            }
            try {
                flushLogs()
            } catch (flushFailure: Throwable) {
                runCatching {
                    onInternalFailure("Failed to flush logs after uncaught exception", flushFailure)
                }
            }
        } finally {
            try {
                previousHandler?.uncaughtException(thread, throwable)
            } finally {
                handling.set(false)
            }
        }
    }
}

/**
 * Installs a chaining [CrashUncaughtExceptionHandler] as the JVM default uncaught exception
 * handler. Returns the previously installed handler so callers with explicit teardown can
 * restore it if desired.
 */
fun installUncaughtExceptionHandler(
    crashReporter: CrashReporter,
    platformId: String,
    platformLogResources: PlatformLogResources? = null,
    flushTimeoutMillis: Long = PlatformLogResources.DEFAULT_CRASH_FLUSH_TIMEOUT_MILLIS,
    getDefaultHandler: () -> Thread.UncaughtExceptionHandler? = Thread::getDefaultUncaughtExceptionHandler,
    setDefaultHandler: (Thread.UncaughtExceptionHandler?) -> Unit = Thread::setDefaultUncaughtExceptionHandler,
): InstalledUncaughtExceptionHandler {
    val previous = getDefaultHandler()
    val installed = CrashUncaughtExceptionHandler(
        crashReporter = crashReporter,
        platformId = platformId,
        flushLogs = { platformLogResources?.flushBestEffort(flushTimeoutMillis) },
        previousHandler = previous,
    )
    setDefaultHandler(installed)
    return InstalledUncaughtExceptionHandler(installed = installed, previous = previous)
}

class InstalledUncaughtExceptionHandler(
    val installed: Thread.UncaughtExceptionHandler,
    val previous: Thread.UncaughtExceptionHandler?,
) {
    fun restore(
        getDefaultHandler: () -> Thread.UncaughtExceptionHandler? = Thread::getDefaultUncaughtExceptionHandler,
        setDefaultHandler: (Thread.UncaughtExceptionHandler?) -> Unit = Thread::setDefaultUncaughtExceptionHandler,
    ) {
        if (getDefaultHandler() === installed) {
            setDefaultHandler(previous)
        }
    }
}
