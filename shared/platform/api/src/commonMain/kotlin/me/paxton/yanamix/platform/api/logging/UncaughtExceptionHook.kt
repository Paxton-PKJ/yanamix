package me.paxton.yanamix.platform.api.logging

import java.util.concurrent.atomic.AtomicReference

/**
 * Chaining [Thread.UncaughtExceptionHandler] that records uncaught crashes via [crashReporterProvider],
 * performs a bounded best-effort flush of persisted logs, guards against recursive crashes,
 * and delegates to [previousHandler].
 */
class CrashUncaughtExceptionHandler(
    private val crashReporterProvider: () -> CrashReporter,
    private val platformId: String,
    private val flushLogs: () -> Unit = {},
    private val previousHandler: Thread.UncaughtExceptionHandler? = null,
    private val onInternalFailure: (String, Throwable) -> Unit = ::reportCrashWriterFailureToStderr,
) : Thread.UncaughtExceptionHandler {
    constructor(
        crashReporter: CrashReporter,
        platformId: String,
        flushLogs: () -> Unit = {},
        previousHandler: Thread.UncaughtExceptionHandler? = null,
        onInternalFailure: (String, Throwable) -> Unit = ::reportCrashWriterFailureToStderr,
    ) : this(
        crashReporterProvider = { crashReporter },
        platformId = platformId,
        flushLogs = flushLogs,
        previousHandler = previousHandler,
        onInternalFailure = onInternalFailure,
    )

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
                crashReporterProvider().record(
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
 * handler. Returns a handle that allows late-binding [PlatformLogResources] and [CrashReporter]
 * after DI initialization completes, as well as restoring the previously installed handler.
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
    val crashReporterRef = AtomicReference(crashReporter)
    val logResourcesRef = AtomicReference(platformLogResources)
    val installed = CrashUncaughtExceptionHandler(
        crashReporterProvider = { crashReporterRef.get() },
        platformId = platformId,
        flushLogs = { logResourcesRef.get()?.flushBestEffort(flushTimeoutMillis) },
        previousHandler = previous,
    )
    setDefaultHandler(installed)
    return InstalledUncaughtExceptionHandler(
        installed = installed,
        previous = previous,
        crashReporterRef = crashReporterRef,
        logResourcesRef = logResourcesRef,
    )
}

class InstalledUncaughtExceptionHandler internal constructor(
    val installed: Thread.UncaughtExceptionHandler,
    val previous: Thread.UncaughtExceptionHandler?,
    private val crashReporterRef: AtomicReference<CrashReporter>,
    private val logResourcesRef: AtomicReference<PlatformLogResources?>,
) {
    constructor(
        installed: Thread.UncaughtExceptionHandler,
        previous: Thread.UncaughtExceptionHandler?,
    ) : this(
        installed = installed,
        previous = previous,
        crashReporterRef = AtomicReference(NoopCrashReporter),
        logResourcesRef = AtomicReference(null),
    )

    fun bindPlatformLogResources(platformLogResources: PlatformLogResources?) {
        logResourcesRef.set(platformLogResources)
    }

    fun bindCrashReporter(crashReporter: CrashReporter) {
        crashReporterRef.set(crashReporter)
    }

    fun restore(
        getDefaultHandler: () -> Thread.UncaughtExceptionHandler? = Thread::getDefaultUncaughtExceptionHandler,
        setDefaultHandler: (Thread.UncaughtExceptionHandler?) -> Unit = Thread::setDefaultUncaughtExceptionHandler,
    ) {
        if (getDefaultHandler() === installed) {
            setDefaultHandler(previous)
        }
    }
}
