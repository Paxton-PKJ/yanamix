package me.paxton.yanamix.platform.api.logging

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class UncaughtExceptionHookTest {

    @Test
    fun hookRecordsCrashFlushesLogsAndChainsToPreviousHandler() {
        val dir = createTempDirectory("uncaught-hook-chain-").toFile()
        val resources = PlatformLogResources(dir, SilentLogger)
        try {
            val recorded = CopyOnWriteArrayList<Pair<Throwable, Map<String, String>>>()
            val reporter = object : CrashReporter {
                override fun record(error: Throwable, context: Map<String, String>) {
                    recorded += error to context
                }
            }
            val previousCalls = CopyOnWriteArrayList<Pair<Thread, Throwable>>()
            val previousHandler = Thread.UncaughtExceptionHandler { thread, throwable ->
                previousCalls += thread to throwable
            }

            var currentDefault: Thread.UncaughtExceptionHandler? = previousHandler
            val handle = installUncaughtExceptionHandler(
                crashReporter = reporter,
                platformId = "desktop",
                platformLogResources = resources,
                getDefaultHandler = { currentDefault },
                setDefaultHandler = { currentDefault = it },
            )

            resources.logger.log(LogLevel.Info, "hook-test", "queued-before-crash")
            val boom = IllegalStateException("fatal-uncaught")
            val currentThread = Thread.currentThread()
            currentDefault!!.uncaughtException(currentThread, boom)

            assertEquals(1, recorded.size)
            assertSame(boom, recorded.single().first)
            assertEquals("uncaught_exception", recorded.single().second["source"])
            assertEquals("desktop", recorded.single().second["platform"])
            assertEquals(currentThread.name, recorded.single().second["thread"])

            assertEquals(1, previousCalls.size)
            assertSame(currentThread, previousCalls.single().first)
            assertSame(boom, previousCalls.single().second)

            handle.restore(
                getDefaultHandler = { currentDefault },
                setDefaultHandler = { currentDefault = it },
            )
            assertSame(previousHandler, currentDefault)
        } finally {
            resources.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun hookGuardsAgainstRecursiveCrashes() {
        val recordCount = AtomicInteger(0)
        val previousCount = AtomicInteger(0)
        lateinit var handler: CrashUncaughtExceptionHandler

        val recursiveReporter = object : CrashReporter {
            override fun record(error: Throwable, context: Map<String, String>) {
                recordCount.incrementAndGet()
                // Simulate a recursive crash triggered while recording the first crash.
                handler.uncaughtException(Thread.currentThread(), RuntimeException("recursive-record-crash"))
            }
        }
        val recursivePrevious = Thread.UncaughtExceptionHandler { thread, throwable ->
            previousCount.incrementAndGet()
            // Simulate a previous handler chaining back into our handler.
            handler.uncaughtException(thread, throwable)
        }

        handler = CrashUncaughtExceptionHandler(
            crashReporter = recursiveReporter,
            platformId = "android-mobile",
            previousHandler = recursivePrevious,
        )

        handler.uncaughtException(Thread.currentThread(), IllegalStateException("initial-crash"))

        assertEquals(1, recordCount.get(), "Recursive invocation during record must be suppressed")
        assertEquals(1, previousCount.get(), "Recursive invocation through previousHandler must be suppressed")

        // After the first crash completes, the handler must still work for subsequent crashes.
        handler.uncaughtException(Thread.currentThread(), IllegalStateException("second-crash"))
        assertEquals(2, recordCount.get())
        assertEquals(2, previousCount.get())
        assertTrue(recordCount.get() == 2)
    }

    @Test
    fun hookRecordsPreDiStartupCrashAndFlushesLogsAfterLateBindingPlatformLogResources() {
        val dir = createTempDirectory("uncaught-hook-late-bind-").toFile()
        val resources = PlatformLogResources(dir, SilentLogger)
        try {
            val earlyReporter = FileCrashReporter(logsDirectory = dir, platformId = "android-tv")
            val diRecorded = CopyOnWriteArrayList<Throwable>()
            val diReporter = object : CrashReporter {
                override fun record(error: Throwable, context: Map<String, String>) {
                    diRecorded += error
                }
            }

            var currentDefault: Thread.UncaughtExceptionHandler? = null
            val handle = installUncaughtExceptionHandler(
                crashReporter = earlyReporter,
                platformId = "android-tv",
                getDefaultHandler = { currentDefault },
                setDefaultHandler = { currentDefault = it },
            )

            // Simulate a fatal crash during pre-DI startup before PlatformLogResources exists.
            val startupBoom = IllegalStateException("koin-bootstrap-failed")
            currentDefault!!.uncaughtException(Thread.currentThread(), startupBoom)

            val crashFiles = dir.listFiles()?.filter { it.name.startsWith("crash-") && it.name.endsWith(".txt") }.orEmpty()
            assertEquals(1, crashFiles.size, "Expected pre-DI startup crash to be written to logsDirectory")
            val crashContent = crashFiles.single().readText(Charsets.UTF_8)
            assertTrue("platform: android-tv" in crashContent)
            assertTrue("koin-bootstrap-failed" in crashContent)

            // Now bind DI-managed CrashReporter and PlatformLogResources after DI completes.
            handle.bindCrashReporter(diReporter)
            handle.bindPlatformLogResources(resources)

            // Enqueue directly into storage so the entry is deterministically queued before
            // uncaughtException() triggers flushBestEffort() (without pre-flushing or closing).
            runBlocking {
                resources.storage.append(
                    LogEntry(
                        timestamp = System.currentTimeMillis(),
                        level = LogLevel.Error,
                        tag = "late-bind-test",
                        message = "queued-after-di",
                    ),
                )
            }
            val runtimeBoom = RuntimeException("post-di-crash")
            currentDefault!!.uncaughtException(Thread.currentThread(), runtimeBoom)

            assertEquals(1, diRecorded.size)
            assertSame(runtimeBoom, diRecorded.single())
            val appLogFiles = dir.listFiles()?.filter { it.name.startsWith("app-log-") && it.name.endsWith(".txt") }.orEmpty()
            assertTrue(
                appLogFiles.any { "queued-after-di" in it.readText(Charsets.UTF_8) },
                "Expected late-bound PlatformLogResources to flush queued logs on uncaught exception",
            )
        } finally {
            resources.close()
            dir.deleteRecursively()
        }
    }

    private object SilentLogger : AppLogger {
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
    }
}
