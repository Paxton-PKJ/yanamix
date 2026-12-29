package me.paxton.yanamix.platform.api.logging

import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking

class PlatformLogResourcesTest {
    @Test
    fun closingResourcesDrainsAcceptedLogsBeforeStoppingTheDiskWorker() {
        val directory = createTempDirectory("platform-log-close-").toFile()
        val resources = PlatformLogResources(directory, SilentLogger)
        try {
            repeat(5) { resources.logger.log(LogLevel.Info, "close-test", "entry-$it") }
            resources.close()
            resources.close()
            val lines = resources.storage.currentLogFile.readLines()
            assertEquals(5, lines.size)
            repeat(5) { index -> assertTrue(lines.any { "entry-$index" in it }) }
        } finally {
            resources.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun loggerCloseWaitsForAcceptedAppendAndDoesNotCancelTheCaller() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val appended = CompletableDeferred<Unit>()
        val parent = SupervisorJob()
        val scope = CoroutineScope(parent + Dispatchers.Default)
        val logger = StorageBackedLogger(SilentLogger, object : LogSink {
            override suspend fun append(entry: LogEntry) {
                entered.complete(Unit)
                release.await()
                appended.complete(Unit)
            }
        }, scope)
        try {
            logger.log(LogLevel.Info, "close-test", "pending")
            entered.await()
            val closing = async(start = CoroutineStart.UNDISPATCHED) { logger.close() }
            assertFalse(closing.isCompleted)
            release.complete(Unit)
            closing.await()
            assertTrue(appended.isCompleted)
            assertTrue(parent.isActive)
        } finally {
            release.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun storageCloseDrainsDiskAndKeepsTheInjectedScopeActive() = runBlocking {
        val directory = createTempDirectory("log-storage-close-").toFile()
        val parent = SupervisorJob()
        val scope = CoroutineScope(parent + Dispatchers.IO)
        val storage = PersistentLogStorage(directory, scope)
        try {
            storage.append(LogEntry(timestamp = 1L, level = LogLevel.Info, tag = "close-test", message = "pending"))
            storage.close()
            assertEquals(1, storage.currentLogFile.readLines().size)
            assertTrue(parent.isActive)
        } finally {
            storage.close()
            scope.cancel()
            directory.deleteRecursively()
        }
    }

    private object SilentLogger : AppLogger {
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
    }
}
