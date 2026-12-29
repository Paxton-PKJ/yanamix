package me.paxton.yanamix.appshell.image

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.appshell.di.FakeSettingsStore
import me.paxton.yanamix.appshell.di.FakeTokenStore
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.ui.foundation.image.LocalImageLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

@OptIn(ExperimentalTestApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class AppImageSingletonTest {
    @Test
    fun initializedSingletonFollowsOwnerReplacementAndRootRemount() = runDesktopComposeUiTest {
        val first = Runtime()
        val second = Runtime()
        val third = Runtime()
        val selectedFactory = mutableStateOf(AppImageRuntimeFactory { first })
        val shown = mutableStateOf(true)
        val current = AtomicReference<ImageLoader>()
        val input = AppImageRuntimeInput(PlatformContext.INSTANCE, "unused", ServerTokenResolver(FakeSettingsStore(), FakeTokenStore()), null, null, TestImageRequestPolicy)
        val image = Files.createTempFile("singleton-runtime-", ".png")
        ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB), "png", image.toFile())
        fun assertUsable(loader: ImageLoader) {
            assertIs<SuccessResult>(runBlocking {
                loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(image.toString()).build())
            })
        }
        try {
            setContent {
                if (shown.value) CompositionLocalProvider(LocalAppImageRuntimeFactory provides selectedFactory.value) {
                    val owner = rememberAppImageRuntimeOwner(input)
                    val runtime = appImageRuntimeOrSplash(owner, { BasicText("splash") })
                    if (runtime != null) CompositionLocalProvider(LocalImageLoader provides runtime.imageLoader) {
                        // Read during composition, as default Coil consumers do, after a prior
                        // get has materialized the singleton. setSafe cannot replace this value.
                        val singleton = SingletonImageLoader.get(PlatformContext.INSTANCE)
                        assertSame(LocalImageLoader.current, singleton)
                        current.set(singleton)
                    }
                }
            }
            waitUntil { current.get() === first.imageLoader }
            assertUsable(current.get())
            runOnUiThread { selectedFactory.value = AppImageRuntimeFactory { second } }
            waitUntil { current.get() === second.imageLoader }
            assertEquals(1, first.closes.get())
            assertSame(second.imageLoader, SingletonImageLoader.get(PlatformContext.INSTANCE))
            assertUsable(current.get())
            runOnUiThread { shown.value = false }
            waitForIdle()
            assertEquals(1, second.closes.get())
            runOnUiThread { selectedFactory.value = AppImageRuntimeFactory { third }; shown.value = true }
            waitUntil { current.get() === third.imageLoader }
            assertSame(third.imageLoader, SingletonImageLoader.get(PlatformContext.INSTANCE))
            assertUsable(current.get())
            runOnUiThread { shown.value = false }
            waitForIdle()
            assertEquals(1, third.closes.get())
        } finally {
            runOnUiThread { scene.setContent {} }
            listOf(first, second, third).forEach { it.imageLoader.shutdown() }
            Files.delete(image)
        }
    }

    @Test
    fun staleDisposalCannotClearNewOwnerAndAbandonmentRestoresLiveRegistration() = runDesktopComposeUiTest {
        val first = Runtime()
        val second = Runtime()
        val abandoned = Runtime()
        try {
            runOnUiThread {
                val oldRegistration = AppImageSingletonRegistration(first.imageLoader)
                assertSame(first.imageLoader, SingletonImageLoader.get(PlatformContext.INSTANCE))
                val latest = AppImageSingletonRegistration(second.imageLoader)
                first.close()
                oldRegistration.close()
                assertSame(second.imageLoader, SingletonImageLoader.get(PlatformContext.INSTANCE))
                val speculative = AppImageSingletonRegistration(abandoned.imageLoader)
                speculative.onAbandoned()
                abandoned.close()
                assertSame(second.imageLoader, SingletonImageLoader.get(PlatformContext.INSTANCE))
                latest.close()
                second.close()
                oldRegistration.close()
            }
            assertEquals(1, first.closes.get())
            assertEquals(1, second.closes.get())
            assertEquals(1, abandoned.closes.get())
        } finally { listOf(first, second, abandoned).forEach { it.imageLoader.shutdown() } }
    }

    private class Runtime : AppImageRuntime {
        override val imageLoader = ImageLoader.Builder(PlatformContext.INSTANCE).build()
        override val diskCache: DiskCache get() = error("Unused")
        val closes = AtomicInteger()
        override fun close() { closes.incrementAndGet(); imageLoader.shutdown() }
    }
}
