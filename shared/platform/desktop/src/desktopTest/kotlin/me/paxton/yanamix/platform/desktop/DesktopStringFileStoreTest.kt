package me.paxton.yanamix.platform.desktop

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.platform.api.file.AtomicFileWriter
import me.paxton.yanamix.platform.api.storage.CachingTokenStore
import me.paxton.yanamix.platform.api.storage.SettingsStoreEntry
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

    @Test
    fun injectedTempWriteFailureLeavesPriorSettingsIntactAndRemovesTempFile() = runBlocking {
        val dir = createTempDirectory("yanamix-string-store-write-fail").toFile()
        try {
            val file = File(dir, "settings.properties")
            val shouldFail = AtomicBoolean(false)
            val createdTemps = mutableListOf<Path>()
            val writer = AtomicFileWriter(
                createTempFile = { parentDir, prefix, suffix ->
                    Files.createTempFile(parentDir, prefix, suffix).also(createdTemps::add)
                },
                writeAndSync = { tempPath, write ->
                    if (shouldFail.get()) {
                        Files.writeString(tempPath, "partial-corrupted=tru")
                        throw IOException("Simulated temp-file write failure")
                    }
                    AtomicFileWriter.Default.let {
                        Files.newOutputStream(tempPath).use(write)
                    }
                },
            )
            val store = DesktopStringFileStore(file, writer)
            store.write("emby.servers", """{"servers":[{"id":"s1"}]}""")
            store.write("theme.mode", "dark")

            shouldFail.set(true)
            assertFailsWith<IOException> {
                store.write("theme.mode", "light")
            }

            // In-memory snapshot remains unchanged after failed write.
            assertEquals("dark", store.read("theme.mode"))
            assertEquals("""{"servers":[{"id":"s1"}]}""", store.read("emby.servers"))

            // On-disk settings.properties remains intact and no temp files are left behind.
            val reloaded = DesktopStringFileStore(file)
            assertEquals("dark", reloaded.read("theme.mode"))
            assertEquals("""{"servers":[{"id":"s1"}]}""", reloaded.read("emby.servers"))
            assertTrue(createdTemps.all { !Files.exists(it) }, "Leftover temp files must be deleted")
            assertEquals(listOf("settings.properties"), dir.list()?.toList())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun injectedMoveFailureLeavesPriorSettingsIntactAndRemovesTempFile() = runBlocking {
        val dir = createTempDirectory("yanamix-string-store-move-fail").toFile()
        try {
            val file = File(dir, "settings.properties")
            val shouldFailMove = AtomicBoolean(false)
            val createdTemps = mutableListOf<Path>()
            val writer = AtomicFileWriter(
                createTempFile = { parentDir, prefix, suffix ->
                    Files.createTempFile(parentDir, prefix, suffix).also(createdTemps::add)
                },
                moveFile = { source, target, options ->
                    if (shouldFailMove.get()) {
                        throw IOException("Simulated atomic move failure")
                    }
                    Files.move(source, target, *options)
                },
                isWindows = false,
            )
            val store = DesktopStringFileStore(file, writer)
            store.write("emby.servers", """{"servers":[{"id":"s1"}]}""")

            shouldFailMove.set(true)
            assertFailsWith<IOException> {
                store.write("emby.servers", """{"servers":[{"id":"s2"}]}""")
            }

            assertEquals("""{"servers":[{"id":"s1"}]}""", store.read("emby.servers"))
            val reloaded = DesktopStringFileStore(file)
            assertEquals("""{"servers":[{"id":"s1"}]}""", reloaded.read("emby.servers"))
            assertTrue(createdTemps.all { !Files.exists(it) }, "Leftover temp files must be deleted")
            assertEquals(listOf("settings.properties"), dir.list()?.toList())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun desktopSettingsStoreReadBooleanReturnsNullForMalformedOrTruncatedValues() = runBlocking {
        val dir = createTempDirectory("yanamix-settings-boolean").toFile()
        try {
            val file = File(dir, "settings.properties")
            file.writeText(
                """
                valid.true=true
                valid.false=false
                truncated=tru
                empty=
                invalid.word=yes
                invalid.number=1
                """.trimIndent(),
            )
            val settingsStore = DesktopSettingsStore(file, AtomicFileWriter.Default)

            assertEquals(true, settingsStore.readBoolean("valid.true"))
            assertEquals(false, settingsStore.readBoolean("valid.false"))
            assertNull(settingsStore.readBoolean("truncated"))
            assertNull(settingsStore.readBoolean("empty"))
            assertNull(settingsStore.readBoolean("invalid.word"))
            assertNull(settingsStore.readBoolean("invalid.number"))
            assertNull(settingsStore.readBoolean("missing"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun desktopSettingsStoreWriteBatchCommitsInSingleFlushAndLeavesStorageUnchangedOnFailure() = runBlocking {
        val dir = createTempDirectory("yanamix-settings-batch").toFile()
        try {
            val file = File(dir, "settings.properties")
            val shouldFail = AtomicBoolean(false)
            val flushCount = AtomicInteger(0)
            val writer = AtomicFileWriter(
                writeAndSync = { tempPath, write ->
                    flushCount.incrementAndGet()
                    if (shouldFail.get()) {
                        throw IOException("Simulated batch write failure")
                    }
                    Files.newOutputStream(tempPath).use(write)
                },
            )
            val settingsStore = DesktopSettingsStore(file, writer)

            settingsStore.writeBatch(
                listOf(
                    SettingsStoreEntry.StringEntry("selected_palette", "Green"),
                    SettingsStoreEntry.BooleanEntry("dynamic_color_enabled", false),
                    SettingsStoreEntry.StringEntry("obsolete_key", "old"),
                ),
            )
            assertEquals(1, flushCount.get(), "writeBatch must flush atomically in a single file write")
            assertEquals("Green", settingsStore.readString("selected_palette"))
            assertEquals(false, settingsStore.readBoolean("dynamic_color_enabled"))
            assertEquals("old", settingsStore.readString("obsolete_key"))

            // Empty batch performs zero flushes
            settingsStore.writeBatch(emptyList())
            assertEquals(1, flushCount.get())

            // Failing batch leaves both in-memory snapshot and on-disk file unchanged
            shouldFail.set(true)
            assertFailsWith<IOException> {
                settingsStore.writeBatch(
                    listOf(
                        SettingsStoreEntry.StringEntry("selected_palette", "Purple"),
                        SettingsStoreEntry.BooleanEntry("dynamic_color_enabled", true),
                        SettingsStoreEntry.StringEntry("obsolete_key", null),
                    ),
                )
            }
            assertEquals(2, flushCount.get())
            assertEquals("Green", settingsStore.readString("selected_palette"))
            assertEquals(false, settingsStore.readBoolean("dynamic_color_enabled"))
            assertEquals("old", settingsStore.readString("obsolete_key"))

            val reloaded = DesktopSettingsStore(file, AtomicFileWriter.Default)
            assertEquals("Green", reloaded.readString("selected_palette"))
            assertEquals(false, reloaded.readBoolean("dynamic_color_enabled"))
            assertEquals("old", reloaded.readString("obsolete_key"))
        } finally {
            dir.deleteRecursively()
        }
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
