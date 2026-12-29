package me.paxton.yanamix.datasource.emby

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.domain.id.ServerId

/**
 * 默认传输下，同一台服务器的并发 API 请求不能被引擎静默排队。
 *
 * 每次调用各建一个 Ktor 客户端时，每个 OkHttp `Dispatcher` 只承载一两个请求，碰不到它默认的
 * 「每 host 5 个、总计 64 个」上限；改为共用一个客户端后，这两个上限会变成真实的排队点。
 * 服务端在全部 [ParallelCalls] 个请求到齐之前不回任何响应：若仍有低于该数的并发上限，到达数会停在
 * 上限处，测试由 `runTest` 的默认超时判失败，而不是靠本测试自定的等待时长。
 */
class EmbyDatasourceTransportConcurrencyTest {
    @Test
    fun defaultTransportDoesNotQueueConcurrentRequestsToOneServer() = runTest {
        val arrived = CountDownLatch(ParallelCalls)
        val release = CountDownLatch(1)
        val inFlight = AtomicInteger()
        val peakInFlight = AtomicInteger()
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.executor = executor
        server.createContext("/System/Info/Public") { exchange ->
            val now = inFlight.incrementAndGet()
            peakInFlight.accumulateAndGet(now) { previous, current -> maxOf(previous, current) }
            arrived.countDown()
            release.await()
            val body = """{"ServerName":"concurrency","Version":"4.8.0.0"}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
            inFlight.decrementAndGet()
        }
        server.start()
        try {
            val datasource = EmbyDatasource(clientProfile = EmbyClientProfile(deviceId = "concurrency-test", version = "test"))
            val request = DatasourceConnectionRequest(
                serverId = ServerId("concurrency"),
                serverUrl = "http://127.0.0.1:${server.address.port}",
            )
            val results = withContext(Dispatchers.IO) {
                coroutineScope {
                    val calls = List(ParallelCalls) { async { datasource.testConnection(request) } }
                    runInterruptible { arrived.await() }
                    release.countDown()
                    calls.awaitAll()
                }
            }
            assertEquals(List(ParallelCalls) { DatasourceResult.Success(Unit) }, results)
            assertEquals(ParallelCalls, peakInFlight.get(), "All requests must be in flight together")
        } finally {
            release.countDown()
            server.stop(0)
            executor.shutdownNow()
        }
    }

    private companion object {
        /** OkHttp 默认每 host 并发上限是 5；取一个更大的数，才能让该上限一旦生效就必然暴露。 */
        const val ParallelCalls = 8
    }
}
