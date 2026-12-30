package me.paxton.yanamix.platform.desktop

import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.platform.api.storage.CachingTokenStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import org.koin.core.annotation.KoinInternalApi

class DesktopStringFileStoreTest {
    @Test
    fun concurrentReadsRunLockFreeAndServeSnapshotValues() = runBlocking {
        val dir = createTempDirectory("yanamix-string-store-concurrent").toFile()
        val file = File(dir, "settings.properties")
        val store = DesktopStringFileStore(file)

        store.write("emby.servers", """{"servers":[{"id":"s1"}]}""")
        store.write("theme.mode", "dark")

        // Delete the backing file after snapshot is warm: lock-free reads must serve from memory without disk I/O.
        assertTrue(file.delete())

        val readerCount = 32
        val readyCount = AtomicInteger(0)
        val allReady = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        val jobs = List(readerCount) { index ->
            async(Dispatchers.Default) {
                if (readyCount.incrementAndGet() == readerCount) {
                    allReady.complete(Unit)
                }
                go.await()
                val key = if (index % 2 == 0) "emby.servers" else "theme.mode"
                key to store.read(key)
            }
        }
        allReady.await()
        go.complete(Unit)

        val results = jobs.awaitAll()
        results.forEach { (key, value) ->
            val expected = if (key == "emby.servers") """{"servers":[{"id":"s1"}]}""" else "dark"
            assertEquals(expected, value)
        }
    }

    @Test
    fun writesPersistSafelyToSettingsPropertiesAndSurviveReload() = runBlocking {
        val dir = createTempDirectory("yanamix-string-store-persist").toFile()
        val file = File(dir, "settings.properties")
        val store = DesktopStringFileStore(file)

        assertNull(store.read("missing"))
        store.write("k1", "v1")
        store.write("k2", "v2")
        store.write("k1", "v1-updated")
        store.write("k2", null)

        assertEquals("v1-updated", store.read("k1"))
        assertNull(store.read("k2"))
        assertTrue(file.exists())

        val reloaded = DesktopStringFileStore(file)
        assertEquals("v1-updated", reloaded.read("k1"))
        assertNull(reloaded.read("k2"))
    }

    @OptIn(KoinInternalApi::class)
    @Test
    fun desktopPlatformModuleBindsCachingTokenStore() {
        val module = desktopPlatformModule()
        val tokenStoreFactory = module.mappings.values.firstOrNull { factory ->
            factory.beanDefinition.primaryType == CachingTokenStore::class &&
                TokenStore::class in factory.beanDefinition.secondaryTypes
        }
        assertTrue(
            tokenStoreFactory != null,
            "desktopPlatformModule must wrap DesktopTokenStore with CachingTokenStore",
        )
        assertTrue(
            tokenStoreFactory.beanDefinition.callbacks.onClose != null,
            "desktopPlatformModule must register onClose lifecycle hook for CachingTokenStore",
        )
    }
}
