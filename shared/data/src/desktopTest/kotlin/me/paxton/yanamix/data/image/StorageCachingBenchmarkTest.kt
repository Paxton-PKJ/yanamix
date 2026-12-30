package me.paxton.yanamix.data.image

import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.data.media.readStoredSession
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.server.ServerRecordStore
import me.paxton.yanamix.data.server.ServerRecordsDto
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.platform.api.storage.CachingTokenStore
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

/**
 * Before-and-after benchmark and regression test for credential/record caching across:
 * - 47 concurrent image requests across 10 servers (matching LibraryAppColdStartupTest's multi-image workload)
 * - 5 media session reads via [readStoredSession]
 * - 4 danmaku credential reads (2 keys per request, matching DandanplayClient.executeLogged)
 */
class StorageCachingBenchmarkTest {
    @Test
    fun cachingEliminatesRepeatedCredentialReadsAndJsonDecodesUnderConcurrentWorkload() = runBlocking {
        val serverCount = 10
        val imageRequestCount = 47
        val mediaReadCount = 5
        val danmakuRequestCount = 4
        val simulatedBackendDelayMs = 15L

        val serversJson = buildString {
            append("""{"servers":[""")
            repeat(serverCount) { index ->
                if (index > 0) append(",")
                append(
                    """{"id":"server-$index","name":"Server $index","baseUrl":"https://server-$index.example.test","type":"Emby","session":{"sessionId":"session-$index","userId":"user-$index","userName":"User $index"}}""",
                )
            }
            append("]}")
        }

        val initialTokens = buildMap {
            repeat(serverCount) { index ->
                put(RealServerRepository.tokenKey(ServerId("server-$index")), "token-server-$index")
            }
            put("danmaku.dandanplay.appId", "dandan-app-id")
            put("danmaku.dandanplay.appSecret", "dandan-app-secret")
        }

        val imageUrls = List(imageRequestCount) { index ->
            val serverIndex = index % serverCount
            "https://server-$serverIndex.example.test/Items/$index/Images/Primary"
        }

        // --- Baseline (uncached TokenStore + uncached JSON decode per request) ---
        val baselineDelegate = DelayedTokenStore(initialTokens, simulatedBackendDelayMs)
        val baselineJsonDecodes = AtomicInteger(0)
        val baselineNanos = measureNanoTime {
            val imageJobs = imageUrls.map { url ->
                async(Dispatchers.Default) {
                    baselineJsonDecodes.incrementAndGet()
                    val records = ServerRecordStore.json.decodeFromString(ServerRecordsDto.serializer(), serversJson).servers
                    val owner = records.first { url.startsWith(it.baseUrl) }
                    val token = baselineDelegate.read(RealServerRepository.tokenKey(ServerId(owner.id)))
                    assertNotNull(token)
                }
            }
            val mediaJobs = List(mediaReadCount) { index ->
                async(Dispatchers.Default) {
                    baselineJsonDecodes.incrementAndGet()
                    val records = ServerRecordStore.json.decodeFromString(ServerRecordsDto.serializer(), serversJson).servers
                    val serverId = ServerId("server-${index % serverCount}")
                    val owner = records.first { it.id == serverId.value }
                    val token = baselineDelegate.read(RealServerRepository.tokenKey(ServerId(owner.id)))
                    assertNotNull(token)
                }
            }
            val danmakuJobs = List(danmakuRequestCount) {
                async(Dispatchers.Default) {
                    assertNotNull(baselineDelegate.read("danmaku.dandanplay.appId"))
                    assertNotNull(baselineDelegate.read("danmaku.dandanplay.appSecret"))
                }
            }
            (imageJobs + mediaJobs + danmakuJobs).awaitAll()
        }

        val expectedUncachedTokenReads = imageRequestCount + mediaReadCount + danmakuRequestCount * 2
        val expectedUncachedJsonDecodes = imageRequestCount + mediaReadCount
        assertEquals(expectedUncachedTokenReads, baselineDelegate.readCount.get())
        assertEquals(expectedUncachedJsonDecodes, baselineJsonDecodes.get())

        // --- Optimized (CachingTokenStore + raw-keyed ServerRecordStore + ServerTokenResolver index) ---
        ServerRecordStore.resetDecodeCacheForTest()
        val settingsStore = InMemorySettingsStore(mutableMapOf(ServerRecordStore.serversKey to serversJson))
        val cachedDelegate = DelayedTokenStore(initialTokens, simulatedBackendDelayMs)
        val cachingTokenStore = CachingTokenStore(cachedDelegate)
        try {
            val resolver = ServerTokenResolver(settingsStore, cachingTokenStore)

            // Warm one initial pass so the steady-state measurement reflects warm cache behavior,
            // while still verifying cold single-flight coalescing across all unique keys.
            val coldAndConcurrentNanos = measureNanoTime {
                val imageJobs = imageUrls.map { url ->
                    async(Dispatchers.Default) {
                        val resolution = resolver.resolveRequest(url)
                        assertIs<ServerImageRequestResolution.Authenticated>(resolution)
                    }
                }
                val mediaJobs = List(mediaReadCount) { index ->
                    async(Dispatchers.Default) {
                        val session = readStoredSession(ServerId("server-${index % serverCount}"), settingsStore, cachingTokenStore)
                        assertNotNull(session)
                    }
                }
                val danmakuJobs = List(danmakuRequestCount) {
                    async(Dispatchers.Default) {
                        assertEquals("dandan-app-id", cachingTokenStore.read("danmaku.dandanplay.appId"))
                        assertEquals("dandan-app-secret", cachingTokenStore.read("danmaku.dandanplay.appSecret"))
                    }
                }
                (imageJobs + mediaJobs + danmakuJobs).awaitAll()
            }

            val coldDelegateReads = cachedDelegate.readCount.get()
            val coldJsonDecodes = ServerRecordStore.jsonDecodeCountForTest()

            // Steady-state second pass: zero additional backend token reads and zero additional JSON decodes.
            val warmNanos = measureNanoTime {
                val imageJobs = imageUrls.map { url ->
                    async(Dispatchers.Default) {
                        assertIs<ServerImageRequestResolution.Authenticated>(resolver.resolveRequest(url))
                    }
                }
                val mediaJobs = List(mediaReadCount) { index ->
                    async(Dispatchers.Default) {
                        assertNotNull(readStoredSession(ServerId("server-${index % serverCount}"), settingsStore, cachingTokenStore))
                    }
                }
                val danmakuJobs = List(danmakuRequestCount) {
                    async(Dispatchers.Default) {
                        assertEquals("dandan-app-id", cachingTokenStore.read("danmaku.dandanplay.appId"))
                        assertEquals("dandan-app-secret", cachingTokenStore.read("danmaku.dandanplay.appSecret"))
                    }
                }
                (imageJobs + mediaJobs + danmakuJobs).awaitAll()
            }

            val warmAdditionalTokenReads = cachedDelegate.readCount.get() - coldDelegateReads
            val warmAdditionalJsonDecodes = ServerRecordStore.jsonDecodeCountForTest() - coldJsonDecodes

            val baselineMs = baselineNanos / 1_000_000.0
            val coldCachedMs = coldAndConcurrentNanos / 1_000_000.0
            val warmCachedMs = warmNanos / 1_000_000.0
            println(
                ("[storage-cache-benchmark] baselineMs=%.2f coldCachedMs=%.2f warmCachedMs=%.2f " +
                    "baselineTokenReads=%d coldTokenReads=%d warmAdditionalTokenReads=%d " +
                    "baselineJsonDecodes=%d coldJsonDecodes=%d warmAdditionalJsonDecodes=%d")
                    .format(
                        baselineMs,
                        coldCachedMs,
                        warmCachedMs,
                        baselineDelegate.readCount.get(),
                        coldDelegateReads,
                        warmAdditionalTokenReads,
                        baselineJsonDecodes.get(),
                        coldJsonDecodes,
                        warmAdditionalJsonDecodes,
                    ),
            )

            // Regression assertions: fail immediately if single-flight token caching or raw-keyed record caching regresses.
            val uniqueTokenKeys = serverCount + 2
            assertEquals(
                uniqueTokenKeys,
                coldDelegateReads,
                "Concurrent cold misses must coalesce to exactly 1 delegate read per unique key",
            )
            assertEquals(0, warmAdditionalTokenReads, "Steady-state warm requests must perform 0 delegate token reads")
            assertTrue(
                coldJsonDecodes <= imageRequestCount + mediaReadCount && warmAdditionalJsonDecodes == 0,
                "Warm requests with unchanged emby.servers must perform 0 JSON decodes (cold=$coldJsonDecodes, warmAdditional=$warmAdditionalJsonDecodes)",
            )
            assertTrue(
                warmCachedMs < baselineMs,
                "Warm cached workload ($warmCachedMs ms) must be faster than uncached baseline ($baselineMs ms)",
            )
        } finally {
            cachingTokenStore.close()
        }
    }

    private class DelayedTokenStore(
        private val tokens: Map<String, String>,
        private val delayMs: Long,
    ) : TokenStore {
        val readCount = AtomicInteger(0)

        override suspend fun read(key: String): String? {
            readCount.incrementAndGet()
            delay(delayMs)
            return tokens[key]
        }

        override suspend fun write(key: String, value: String?) = error("Read-only benchmark store")
    }

    private class InMemorySettingsStore(
        private val strings: MutableMap<String, String>,
    ) : SettingsStore {
        override suspend fun readString(key: String): String? = strings[key]
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = null
        override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
    }
}
