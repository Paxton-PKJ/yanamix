package me.paxton.yanamix.platform.api.logging

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import me.paxton.yanamix.platform.api.storage.SettingsStore

/** Keeps producer shutdown ahead of the disk drain, regardless of DI definition disposal order. */
class PlatformLogResources(
    logsDirectory: File,
    delegate: AppLogger,
    onFailure: (String, Throwable) -> Unit = ::reportLogStorageFailureToStderr,
    defaultMinLevel: LogLevel = LogLevel.Verbose,
    settingsStore: SettingsStore? = null,
) {
    private val job = SupervisorJob()
    private val exceptionHandler = CoroutineExceptionHandler { _, failure ->
        if (failure !is CancellationException) {
            onFailure("Uncaught failure in PlatformLogResources background scope", failure)
        }
    }
    internal val scope = CoroutineScope(job + Dispatchers.IO + exceptionHandler)
    val levelController = LogLevelController(
        defaultLevel = defaultMinLevel,
        settingsStore = settingsStore,
        onFailure = onFailure,
    )
    val storage = PersistentLogStorage(
        logsDirectory = logsDirectory,
        scope = scope,
        onFailure = onFailure,
    )
    val logger = StorageBackedLogger(
        delegate = delegate,
        sink = storage,
        scope = scope,
        levelController = levelController,
    )

    init {
        if (settingsStore != null) {
            scope.launch(Dispatchers.IO) {
                levelController.loadPersistedOverride()
            }
        }
    }

    /**
     * Bounded best-effort flush for crash shutdown paths: waits up to [timeoutMillis] for queued
     * disk writes without hanging or throwing on the crashing thread.
     */
    fun flushBestEffort(timeoutMillis: Long = DEFAULT_CRASH_FLUSH_TIMEOUT_MILLIS) {
        if (timeoutMillis <= 0L) return
        try {
            runBlocking {
                withTimeoutOrNull(timeoutMillis) {
                    storage.flushToDisk()
                }
            }
        } catch (_: Throwable) {
            // Never throw during crash teardown.
        }
    }

    fun close() = runBlocking {
        try {
            logger.close()
            storage.close()
        } finally {
            job.cancelAndJoin()
        }
    }

    companion object {
        /**
         * Bounded wait for draining pending disk log lines during an uncaught crash before
         * delegating to the OS default handler (short enough to avoid ANR/teardown hangs).
         */
        const val DEFAULT_CRASH_FLUSH_TIMEOUT_MILLIS: Long = 500L
    }
}
