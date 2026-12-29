package me.paxton.yanamix.datasource.emby.http

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import java.awt.EventQueue
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import me.paxton.yanamix.datasource.api.DatasourceResult

class EmbyHttpClientInitializationTest {
    private val profile = EmbyClientProfile(deviceId = "initialization-test", version = "test")
    private val request = EmbyRequest.get(EmbyEndpoint.publicSystemInfo)

    @Test
    fun constructingClientAndResolvingUrlsDoesNotCreateTransport() {
        val client = EmbyHttpClient(
            rawBaseUrl = "https://example.test/emby/", clientProfile = profile,
            defaultKtorClient = { error("A URL-only client must not initialize transport") },
        )
        assertEquals("https://example.test/emby/System/Info/Public", client.buildUrl(request).toString())
        assertEquals("https://example.test/image.png", client.resolveUrl("/image.png"))
    }

    @Test
    fun concurrentFirstRequestsInitializeOnceOffEdtWhileUiEventsContinue() = runBlocking {
        val edt = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = EventQueue.invokeLater(block)
        }
        val scope = CoroutineScope(SupervisorJob() + edt)
        val cpu = TestCoroutineScheduler()
        var transport: HttpClient? = null
        var creations = 0
        try {
            val client = withContext(edt) {
                EmbyHttpClient(
                    rawBaseUrl = "https://example.test", clientProfile = profile,
                    initializationDispatcher = StandardTestDispatcher(cpu),
                    defaultKtorClient = {
                        assertFalse(EventQueue.isDispatchThread(), "Actual Ktor construction must leave the EDT")
                        creations++
                        HttpClient(MockEngine { respond("ok", HttpStatusCode.OK) }).also { transport = it }
                    },
                )
            }
            val requests = listOf(
                scope.async { client.sendUnit(request) },
                scope.async { client.sendWithServerDate<String>(request) },
            )
            var received = false
            withContext(edt) { received = true }
            assertTrue(received)
            assertTrue(requests.all { it.isActive }, "Initialization is queued while the next UI event executes")
            assertEquals(0, creations)
            cpu.runCurrent()
            requests.forEach { assertIs<DatasourceResult.Success<*>>(it.await()) }
            assertEquals(1, creations, "Concurrent sends on one wrapper must share its initialized transport")
        } finally {
            scope.cancel()
            cpu.runCurrent()
            scope.coroutineContext[Job]!!.join()
            transport?.close()
            transport?.coroutineContext?.get(Job)?.join()
        }
    }

    @Test
    fun cancellationBeforeInitializationDoesNotCreateTransport() = runTest {
        var creations = 0
        val client = EmbyHttpClient(
            rawBaseUrl = "https://example.test", clientProfile = profile,
            initializationDispatcher = StandardTestDispatcher(testScheduler),
            defaultKtorClient = { creations++; error("Cancelled initialization must not run") },
        )
        val pending = async(start = CoroutineStart.UNDISPATCHED) { client.sendUnit(request) }
        assertTrue(pending.isActive)
        pending.cancel()
        testScheduler.runCurrent()
        assertFailsWith<CancellationException> { pending.await() }
        assertEquals(0, creations)
    }

    @Test
    fun initializationFailureStillPropagatesFromBothRequestEntryPoints() = runTest {
        val client = EmbyHttpClient(
            rawBaseUrl = "https://example.test", clientProfile = profile,
            defaultKtorClient = { throw IllegalStateException("Synthetic initialization failure") },
        )
        assertEquals("Synthetic initialization failure", assertFailsWith<IllegalStateException> {
            client.sendUnit(request)
        }.message)
        assertEquals("Synthetic initialization failure", assertFailsWith<IllegalStateException> {
            client.sendWithServerDate<String>(request)
        }.message)
    }
}
