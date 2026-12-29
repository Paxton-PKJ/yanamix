package me.paxton.yanamix.data

import app.cash.sqldelight.db.SqlDriver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Owns the data workers and their driver together, independently of Koin's definition close order. */
internal class DataResources {
    private val job = SupervisorJob()
    val scope = CoroutineScope(job + Dispatchers.IO)
    private var driver: SqlDriver? = null
    private val driverMutex = Mutex()

    // Driver creation is performed by the single SqlDriver definition, never by individual consumers.
    fun driver(create: () -> SqlDriver): SqlDriver = runBlocking {
        driverMutex.withLock {
            check(job.isActive) { "Data resources are closed" }
            driver ?: create().also { driver = it }
        }
    }

    fun close() {
        // Cancellation must finish (including SQL listener removal and worker finally blocks) before
        // closing the connection. All owned workers use IO, so joining does not depend on the UI thread.
        runBlocking {
            job.cancelAndJoin()
            driverMutex.withLock {
                driver?.also { driver = null }?.close()
            }
        }
    }
}
