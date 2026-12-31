package me.paxton.yanamix.platform.api.logging

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking

/** Keeps producer shutdown ahead of the disk drain, regardless of DI definition disposal order. */
class PlatformLogResources(
    logsDirectory: File,
    delegate: AppLogger,
    onFailure: (String, Throwable) -> Unit = ::reportLogStorageFailureToStderr,
) {
    private val job = SupervisorJob()
    private val exceptionHandler = CoroutineExceptionHandler { _, failure ->
        if (failure !is CancellationException) {
            onFailure("Uncaught failure in PlatformLogResources background scope", failure)
        }
    }
    internal val scope = CoroutineScope(job + Dispatchers.IO + exceptionHandler)
    val storage = PersistentLogStorage(
        logsDirectory = logsDirectory,
        scope = scope,
        onFailure = onFailure,
    )
    val logger = StorageBackedLogger(delegate, storage, scope)

    fun close() = runBlocking {
        try {
            logger.close()
            storage.close()
        } finally {
            job.cancelAndJoin()
        }
    }
}
