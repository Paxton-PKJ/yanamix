package me.paxton.yanamix.data.image

import java.awt.EventQueue
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class ServerTokenResolverThreadingTest {
    @Test
    fun concurrentImageRequestsLeaveEdtAvailableWhileCpuWorkIsQueued() = runBlocking {
        val edt = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = EventQueue.invokeLater(block)
        }
        val scope = CoroutineScope(SupervisorJob() + edt)
        val cpuScheduler = TestCoroutineScheduler()
        val normalized = mutableListOf<String>()
        var settingsReads = 0
        var tokenReads = 0
        val settings = object : SettingsStore {
            override suspend fun readString(key: String): String {
                assertTrue(EventQueue.isDispatchThread(), "Settings read retains the caller context")
                settingsReads++
                return """{"servers":[
                    {"id":"root","name":"root","type":"Emby","baseUrl":"https://example.test","session":{"userId":"root-user","userName":"root-user"}},
                    {"id":"emby","name":"emby","type":"Emby","baseUrl":"https://example.test/emby","session":{"userId":"emby-user","userName":"emby-user"}}
                ]}"""
            }
            override suspend fun writeString(key: String, value: String?) = error("Read-only fixture")
            override suspend fun readBoolean(key: String): Boolean? = error("Unused")
            override suspend fun writeBoolean(key: String, value: Boolean?) = error("Read-only fixture")
        }
        val tokens = object : TokenStore {
            override suspend fun read(key: String): String {
                assertTrue(EventQueue.isDispatchThread(), "Token read retains the caller context")
                tokenReads++
                assertEquals("emby.token.emby", key)
                return "token"
            }
            override suspend fun write(key: String, value: String?) = error("Read-only fixture")
        }
        val resolver = ServerTokenResolver(settings, tokens, StandardTestDispatcher(cpuScheduler)) { url ->
            assertFalse(EventQueue.isDispatchThread(), "Real URL normalization must leave the EDT")
            normalized += url
            urlOwnershipPrefix(url)
        }
        try {
            val urls = List(3) { "https://example.test/emby/Items/$it/Images/Primary" }
            val requests = urls.map { scope.async { resolver.resolveRequest(it) } }
            var inputReceived = false
            withContext(edt) { inputReceived = true }

            assertTrue(inputReceived, "A later UI event is consumed while parsing remains queued")
            assertEquals(3, settingsReads)
            assertTrue(requests.all { it.isActive }, "Each request must suspend before CPU parsing")
            assertEquals(0, tokenReads)
            assertTrue(normalized.isEmpty())

            cpuScheduler.runCurrent()
            requests.forEach { request ->
                val auth = assertIs<ServerImageRequestResolution.Authenticated>(request.await()).auth
                assertEquals("emby", auth.serverId.value)
                assertEquals("emby-user", auth.userId.value)
            }
            assertEquals(3, tokenReads)
            urls.forEach { assertEquals(1, normalized.count { value -> value == it }) }
            assertEquals(1, normalized.count { it == "https://example.test" })
            assertEquals(1, normalized.count { it == "https://example.test/emby" })
        } finally {
            scope.cancel()
        }
    }
}
