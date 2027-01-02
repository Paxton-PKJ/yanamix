package me.paxton.yanamix.platform.api.logging

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.storage.SettingsStore

class StorageBackedLoggerGateTest {
    @Test
    fun dropsEntriesBelowMinLevelBeforeDelegateOrSinkAndAppliesRuntimeChangesImmediately() = runBlocking {
        val delegate = RecordingLogger()
        val sinkEntries = CopyOnWriteArrayList<LogEntry>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = LogLevelController(defaultLevel = LogLevel.Info)
        val logger = StorageBackedLogger(
            delegate = delegate,
            sink = object : LogSink {
                override suspend fun append(entry: LogEntry) {
                    sinkEntries += entry
                }
            },
            scope = scope,
            levelController = controller,
        )
        try {
            withNewTrace {
                logger.log(LogLevel.Verbose, "Http", "verbose-dropped")
                logger.log(LogLevel.Debug, "Cache", "debug-dropped")
                logger.log(LogLevel.Info, "Sync", "info-kept")
                logger.log(LogLevel.Warning, "Sync", "warn-kept")
                logger.log(LogLevel.Error, "Sync", "error-kept")
            }

            // 立即下调到 Verbose，无需重启即放行
            controller.setMinLevel(LogLevel.Verbose)
            logger.log(LogLevel.Verbose, "Http", "verbose-kept")

            // 立即上调到 Warning，拦截 Info
            controller.setMinLevel(LogLevel.Warning)
            logger.log(LogLevel.Info, "Sync", "info-dropped")
            logger.log(LogLevel.Warning, "Sync", "warn-kept-2")

            logger.close()

            val expectedMessages = listOf("info-kept", "warn-kept", "error-kept", "verbose-kept", "warn-kept-2")
            assertEquals(expectedMessages, delegate.entries.map { it.second })
            assertEquals(expectedMessages.toSet(), sinkEntries.map { it.message }.toSet())
            assertEquals(expectedMessages.size, sinkEntries.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun levelControllerLoadsPersistsAndRevertsDiagnosticVerboseOverride() = runBlocking {
        val settings = InMemorySettingsStore()
        val controller = LogLevelController(
            defaultLevel = LogLevel.Info,
            settingsStore = settings,
        )

        assertEquals(LogLevel.Info, controller.currentLevel)
        assertFalse(controller.diagnosticVerboseEnabled.value)

        // 开启诊断 Verbose 覆盖并持久化
        assertTrue(controller.setDiagnosticVerboseEnabled(true))
        assertEquals(LogLevel.Verbose, controller.currentLevel)
        assertTrue(controller.diagnosticVerboseEnabled.value)
        assertEquals(true, settings.readBoolean(LogLevelController.DIAGNOSTIC_VERBOSE_OVERRIDE_KEY))

        // 模拟重启后新控制器从 SettingsStore 加载持久化覆盖
        val restarted = LogLevelController(
            defaultLevel = LogLevel.Info,
            settingsStore = settings,
        )
        assertEquals(LogLevel.Info, restarted.currentLevel)
        restarted.loadPersistedOverride()
        assertEquals(LogLevel.Verbose, restarted.currentLevel)
        assertTrue(restarted.diagnosticVerboseEnabled.value)

        // 关闭覆盖后干净恢复为默认 Info
        assertTrue(restarted.setDiagnosticVerboseEnabled(false))
        assertEquals(LogLevel.Info, restarted.currentLevel)
        assertFalse(restarted.diagnosticVerboseEnabled.value)
        assertEquals(false, settings.readBoolean(LogLevelController.DIAGNOSTIC_VERBOSE_OVERRIDE_KEY))
    }

    @Test
    fun setDiagnosticVerboseEnabledCatchesPersistenceFailureAppliesInMemoryOverrideAndReportsFailure() = runBlocking {
        val reportedFailures = CopyOnWriteArrayList<Pair<String, Throwable>>()
        val failingStore = object : SettingsStore {
            override suspend fun readString(key: String): String? = null
            override suspend fun writeString(key: String, value: String?) = Unit
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) {
                throw IllegalStateException("disk full")
            }
        }
        val controller = LogLevelController(
            defaultLevel = LogLevel.Info,
            settingsStore = failingStore,
            onFailure = { message, error -> reportedFailures += message to error },
        )

        val persisted = controller.setDiagnosticVerboseEnabled(true)

        assertFalse(persisted, "持久化失败时应返回 false")
        assertEquals(LogLevel.Verbose, controller.currentLevel, "持久化失败仍应立即应用内存态 Verbose 级别")
        assertTrue(controller.diagnosticVerboseEnabled.value)
        assertEquals(1, reportedFailures.size)
        assertTrue(reportedFailures.single().second is IllegalStateException)
    }

    @Test
    fun setDiagnosticVerboseEnabledRethrowsCancellationException() = runBlocking {
        val reportedFailures = CopyOnWriteArrayList<Pair<String, Throwable>>()
        val cancellingStore = object : SettingsStore {
            override suspend fun readString(key: String): String? = null
            override suspend fun writeString(key: String, value: String?) = Unit
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) {
                throw CancellationException("cancelled write")
            }
        }
        val controller = LogLevelController(
            defaultLevel = LogLevel.Info,
            settingsStore = cancellingStore,
            onFailure = { message, error -> reportedFailures += message to error },
        )

        assertFailsWith<CancellationException> {
            controller.setDiagnosticVerboseEnabled(true)
        }
        assertTrue(reportedFailures.isEmpty(), "CancellationException 不应走 onFailure")
        assertEquals(LogLevel.Info, controller.currentLevel)
    }

    @Test
    fun releaseDefaultKeepsInMemoryRingBufferFreeOfVerboseTrafficWhilePreservingWarningsAndErrors() = runBlocking {
        val directory = createTempDirectory("platform-log-gate-").toFile()
        val resources = PlatformLogResources(
            logsDirectory = directory,
            delegate = SilentLogger,
            defaultMinLevel = LogLevel.Info,
        )
        try {
            repeat(5) { idx ->
                resources.logger.log(LogLevel.Warning, "Playback", "warning-$idx")
                resources.logger.log(LogLevel.Error, "Playback", "error-$idx")
            }
            // 发送远超 2000 条内存环容量的 Verbose 与 Debug 流量
            repeat(2500) { idx ->
                resources.logger.log(LogLevel.Verbose, "EmbyHttp", "http-verbose-$idx")
                resources.logger.log(LogLevel.Debug, "Cache", "cache-debug-$idx")
            }

            resources.close()

            val recent = resources.storage.readRecentLogs(maxCount = PersistentLogStorage.DEFAULT_MEMORY_CAPACITY)
            assertFalse(recent.any { it.level == LogLevel.Verbose }, "Release 默认门控下内存环不得出现 Verbose 日志")
            assertFalse(recent.any { it.level == LogLevel.Debug }, "Release 默认门控下内存环不得出现 Debug 日志")
            assertEquals(5, recent.count { it.level == LogLevel.Warning }, "5 条 Warning 必须完整保留在内存环中")
            assertEquals(5, recent.count { it.level == LogLevel.Error }, "5 条 Error 必须完整保留在内存环中")
            assertEquals(10L, resources.storage.getLogCount())
        } finally {
            resources.close()
            directory.deleteRecursively()
        }
    }

    private object SilentLogger : AppLogger {
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
    }

    private class RecordingLogger : AppLogger {
        val entries = CopyOnWriteArrayList<Pair<LogLevel, String>>()

        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            entries += level to message
        }
    }

    private class InMemorySettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()

        override suspend fun readString(key: String): String? = strings[key]

        override suspend fun writeString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }

        override suspend fun readBoolean(key: String): Boolean? = booleans[key]

        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) booleans.remove(key) else booleans[key] = value
        }
    }
}
