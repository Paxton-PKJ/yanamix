package me.paxton.yanamix.datasource.emby.http

import io.ktor.client.HttpClient
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Lazy ownership with a shared creation/close gate, so shutdown cannot leak a late first client. */
internal class OwnedEmbyTransport(private val create: () -> HttpClient) {
    private val mutex = Mutex()
    private var client: HttpClient? = null
    private var closed = false

    fun get(): HttpClient = runBlocking {
        mutex.withLock {
            check(!closed) { "Emby transport is closed" }
            client ?: create().also { client = it }
        }
    }

    fun close() = runBlocking {
        mutex.withLock {
            if (!closed) {
                closed = true
                client?.close()
                client = null
            }
        }
    }
}
