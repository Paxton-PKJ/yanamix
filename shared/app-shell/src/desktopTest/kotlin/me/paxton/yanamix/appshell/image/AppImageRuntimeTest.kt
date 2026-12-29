package me.paxton.yanamix.appshell.image

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import io.ktor.client.HttpClient
import java.awt.EventQueue
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.appshell.di.FakeSettingsStore
import me.paxton.yanamix.appshell.di.FakeTokenStore
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.ui.foundation.image.LocalImageLoader
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class AppImageRuntimeTest {
    @Test
    fun productionGateKeepsSplashResponsiveAndConsumersAbsentUntilBackgroundFactoryReturns() = runDesktopComposeUiTest {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val consumerCalls = AtomicInteger()
        val closed = AtomicInteger()
        val factoryOnEdt = AtomicReference<Boolean>()
        val compositionThread = AtomicReference<Thread>()
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE).build()
        val runtime = object : AppImageRuntime {
            override val imageLoader = loader
            override val diskCache: DiskCache get() = error("Unused")
            override fun close() { closed.incrementAndGet(); loader.shutdown() }
        }
        val factory = AppImageRuntimeFactory {
            calls.incrementAndGet()
            factoryOnEdt.set(EventQueue.isDispatchThread())
            entered.complete(Unit)
            assertFalse(EventQueue.isDispatchThread(), "Runtime factory must run off the EDT")
            assertFalse(Thread.currentThread() === compositionThread.get(), "Runtime factory must not block the composition thread")
            release.await()
            runtime
        }
        val recompose = mutableStateOf(0)
        val shown = mutableStateOf(true)
        val seenLoaders = mutableListOf<ImageLoader?>()
        val input = AppImageRuntimeInput(PlatformContext.INSTANCE, "unused", ServerTokenResolver(FakeSettingsStore(), FakeTokenStore()), null, null, TestImageRequestPolicy)
        try {
            setContent {
                if (shown.value) CompositionLocalProvider(LocalAppImageRuntimeFactory provides factory) {
                    compositionThread.set(Thread.currentThread())
                    val owner = rememberAppImageRuntimeOwner(input)
                    val ready = appImageRuntimeOrSplash(owner, splash = { BasicText("splash ${recompose.value}") })
                    if (ready != null) CompositionLocalProvider(LocalImageLoader provides ready.imageLoader) {
                        repeat(2) {
                            val shared = LocalImageLoader.current
                            SideEffect { consumerCalls.incrementAndGet(); seenLoaders += shared }
                        }
                        BasicText("content ${recompose.value}")
                    }
                }
            }
            runBlocking { entered.await() }
            waitForIdle()
            assertFalse(factoryOnEdt.get())
            onNodeWithText("splash 0").assertExists()
            assertEquals(0, consumerCalls.get())
            runOnUiThread { recompose.value++ }
            waitForIdle()
            onNodeWithText("splash 1").assertExists()
            assertEquals(1, calls.get())
            release.countDown()
            waitUntil { consumerCalls.get() > 0 }
            onNodeWithText("content 1").assertExists()
            onNodeWithText("splash 1").assertDoesNotExist()
            runOnUiThread { recompose.value++ }
            waitForIdle()
            assertTrue(seenLoaders.size >= 2)
            assertTrue(seenLoaders.all { it === loader })
            assertEquals(1, calls.get())
            runOnUiThread { shown.value = false }
            waitForIdle()
            assertEquals(1, closed.get())
        } finally {
            release.countDown()
        }
    }

    @Test
    fun constructionFailureClosesEveryPreviouslyAcquiredResource() {
        val client = HttpClient()
        val directory = Files.createTempDirectory("image-runtime-failure-")
        val actualDisk = DiskCache.Builder().directory(directory.toString().toPath()).build()
        val diskCloses = AtomicInteger()
        val disk = object : DiskCache by actualDisk {
            override fun shutdown() { diskCloses.incrementAndGet(); actualDisk.shutdown() }
        }
        val failure = IllegalStateException("loader failed")
        try {
            assertSame(failure, assertFailsWith<IllegalStateException> {
                buildAppImageRuntime({ client }, { disk }) { _, _ -> throw failure }
            })
            runBlocking { client.coroutineContext[Job]!!.join() }
            assertFalse(client.coroutineContext[Job]!!.isActive)
            assertEquals(1, diskCloses.get())
        } finally { actualDisk.shutdown(); client.close(); deleteDirectory(directory) }
    }

    @Test
    fun successfulRuntimeOwnsLoaderDiskAndClient() {
        val client = HttpClient()
        val directory = Files.createTempDirectory("image-runtime-close-")
        val actualDisk = DiskCache.Builder().directory(directory.toString().toPath()).build()
        val closes = mutableListOf<String>()
        val disk = object : DiskCache by actualDisk {
            override fun shutdown() { closes += "disk"; actualDisk.shutdown() }
        }
        val actualLoader = ImageLoader.Builder(PlatformContext.INSTANCE).diskCache(disk).build()
        val loader = object : ImageLoader by actualLoader {
            override fun shutdown() { closes += "loader"; actualLoader.shutdown() }
        }
        try {
            val runtime = buildAppImageRuntime({ client }, { disk }) { _, _ -> loader }
            assertSame(loader, runtime.imageLoader)
            assertSame(disk, runtime.diskCache)
            runtime.close()
            runBlocking { client.coroutineContext[Job]!!.join() }
            assertEquals(listOf("loader", "disk"), closes)
            assertFalse(client.coroutineContext[Job]!!.isActive)
        } finally { actualLoader.shutdown(); actualDisk.shutdown(); client.close(); deleteDirectory(directory) }
    }

    @Test
    fun diskConstructionFailureClosesClient() {
        val client = HttpClient()
        val failure = IllegalStateException("disk failed")
        try {
            assertSame(failure, assertFailsWith<IllegalStateException> {
                buildAppImageRuntime({ client }, { throw failure }) { _, _ -> error("must not construct loader") }
            })
            runBlocking { client.coroutineContext[Job]!!.join() }
            assertFalse(client.coroutineContext[Job]!!.isActive)
        } finally { client.close() }
    }

    @Test
    fun diskConstructionFailureKeepsOriginalCauseWhenClientCleanupFails() {
        val client = HttpClient()
        val constructionFailure = IllegalStateException("disk construction failed")
        val cleanupFailure = IllegalStateException("client cleanup failed")
        try {
            val thrown = assertFailsWith<IllegalStateException> {
                buildAppImageRuntime(
                    createClient = { client },
                    createDiskCache = { throw constructionFailure },
                    closeClient = { it.close(); throw cleanupFailure },
                    createLoader = { _, _ -> error("must not construct loader") },
                )
            }
            assertSame(constructionFailure, thrown)
            assertEquals(listOf(cleanupFailure), thrown.suppressed.toList())
            assertFalse(client.coroutineContext[Job]!!.isActive)
        } finally { client.close() }
    }

    @Test
    fun loaderConstructionFailureKeepsOriginalCauseAndAttemptsAllFailingCleanups() {
        val client = HttpClient()
        val directory = Files.createTempDirectory("image-runtime-failing-cleanup-")
        val actualDisk = DiskCache.Builder().directory(directory.toString().toPath()).build()
        val releases = mutableListOf<String>()
        val constructionFailure = IllegalStateException("loader construction failed")
        val diskFailure = IllegalStateException("disk cleanup failed")
        val clientFailure = IllegalStateException("client cleanup failed")
        val disk = object : DiskCache by actualDisk {
            override fun shutdown() { releases += "disk"; actualDisk.shutdown(); throw diskFailure }
        }
        try {
            val thrown = assertFailsWith<IllegalStateException> {
                buildAppImageRuntime(
                    createClient = { client }, createDiskCache = { disk },
                    closeClient = { releases += "client"; it.close(); throw clientFailure },
                    createLoader = { _, _ -> throw constructionFailure },
                )
            }
            assertSame(constructionFailure, thrown)
            assertEquals(listOf(diskFailure, clientFailure), thrown.suppressed.toList())
            assertEquals(listOf("disk", "client"), releases)
            assertFalse(client.coroutineContext[Job]!!.isActive)
        } finally { actualDisk.shutdown(); client.close(); deleteDirectory(directory) }
    }

    @Test
    fun runtimeCloseKeepsFirstFailureAndAttemptsEveryRelease() {
        val client = HttpClient()
        val directory = Files.createTempDirectory("image-runtime-all-cleanups-fail-")
        val actualDisk = DiskCache.Builder().directory(directory.toString().toPath()).build()
        val actualLoader = ImageLoader.Builder(PlatformContext.INSTANCE).diskCache(actualDisk).build()
        val releases = mutableListOf<String>()
        val loaderFailure = IllegalStateException("loader cleanup failed")
        val diskFailure = IllegalStateException("disk cleanup failed")
        val clientFailure = IllegalStateException("client cleanup failed")
        val disk = object : DiskCache by actualDisk {
            override fun shutdown() { releases += "disk"; actualDisk.shutdown(); throw diskFailure }
        }
        val loader = object : ImageLoader by actualLoader {
            override fun shutdown() { releases += "loader"; actualLoader.shutdown(); throw loaderFailure }
        }
        try {
            val runtime = buildAppImageRuntime(
                createClient = { client }, createDiskCache = { disk },
                closeClient = { releases += "client"; it.close(); throw clientFailure },
                createLoader = { _, _ -> loader },
            )
            val thrown = assertFailsWith<IllegalStateException> { runtime.close() }
            assertSame(loaderFailure, thrown)
            assertEquals(listOf(diskFailure, clientFailure), thrown.suppressed.toList())
            assertEquals(listOf("loader", "disk", "client"), releases)
            assertFalse(client.coroutineContext[Job]!!.isActive)
        } finally { actualLoader.shutdown(); actualDisk.shutdown(); client.close(); deleteDirectory(directory) }
    }

    private fun deleteDirectory(directory: java.nio.file.Path) {
        Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach {
            check(it.toAbsolutePath().startsWith(directory.toAbsolutePath()))
            Files.delete(it)
        } }
    }
}
