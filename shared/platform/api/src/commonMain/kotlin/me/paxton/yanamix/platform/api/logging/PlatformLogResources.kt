package me.paxton.yanamix.platform.api.logging

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking

/** Keeps producer shutdown ahead of the disk drain, regardless of DI definition disposal order. */
class PlatformLogResources(logsDirectory: File, delegate: AppLogger) {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    val storage = PersistentLogStorage(logsDirectory, scope)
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
