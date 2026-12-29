package me.paxton.yanamix.danmaku

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import java.awt.GraphicsEnvironment
import java.awt.event.WindowEvent
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import me.paxton.yanamix.diagnostics.UNIFIED_CAPTURE_MODE
import me.paxton.yanamix.diagnostics.UnifiedCapture
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopDanmakuWindowLifecycleTest {
    // Existing controlled-graphics budget, never a user playback/capture limit.
    @Test(timeout = 300_000)
    fun systemWindowCloseCompletesCaptureThroughComposeApplicationDisposal() = runWindow(systemClose = true)

    @Test(timeout = 300_000)
    fun contentCloseCompletesCaptureThroughComposeApplicationDisposal() = runWindow(systemClose = false)

    private fun runWindow(systemClose: Boolean) {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        assumeFalse(GraphicsEnvironment.isHeadless())
        val directory = Path.of("build/window-close-fixtures", UUID.randomUUID().toString()).toAbsolutePath()
        Files.createDirectories(directory)
        val keys = listOf(DANMAKU_FRAME_SOURCE, DANMAKU_FRAME_SOURCE_FAILURE, UNIFIED_CAPTURE_MODE,
            "yanamix.experiment.danmakuTraceDir", "yanamix.experiment.danmakuCheckpoints")
        val before = keys.associateWith(System::getProperty)
        keys.forEach(System::clearProperty)
        System.setProperty(UNIFIED_CAPTURE_MODE, "light")
        val failure = AtomicReference<Throwable?>()
        var nativePulse = 0L
        var nativeCloseCallback = false
        try {
            UnifiedCapture.start(directory, installAwt = false).use {
                application(exitProcessOnExit = false) {
                    val lifetime = remember { DesktopDanmakuFrameSourceOwner() }
                    DisposableEffect(lifetime) { onDispose { lifetime.close() } }
                    Window(title = "VBlank Compose close controlled fixture", onCloseRequest = {
                        nativeCloseCallback = true
                        lifetime.requestClose { exitApplication() }
                    }) {
                        val source = rememberDesktopDanmakuFrameSource(window, mainWindowContainsPlayer = true, owner = lifetime)
                        assertTrue(source is WindowVBlankFrameSource, "Unset property must bind the default window VBlank source")
                        LaunchedEffect(source) {
                            try {
                                withFrameNanos {} // The actual Compose window has started producing frames.
                                source.withFrameNanos { nativePulse = it }
                                if (systemClose) window.dispatchEvent(WindowEvent(window, WindowEvent.WINDOW_CLOSING))
                                else lifetime.requestClose { exitApplication() }
                            } catch (cause: Throwable) {
                                failure.set(cause)
                                lifetime.requestClose { exitApplication() }
                            }
                        }
                    }
                }
            }
            assertNull(failure.get())
            assertTrue(nativePulse > 0)
            assertEquals(systemClose, nativeCloseCallback)
            val receipt = Properties().apply { Files.newBufferedReader(directory.resolve("runtime.properties")).use(::load) }
            assertEquals("completed", receipt.getProperty("state"))
            assertEquals("vblank", receipt.getProperty("danmaku_frame_source"))
            assertEquals("System.nanoTime-at-DXGI-VBlank-wait-return", receipt.getProperty("frame_time_domain"))
            assertNull(receipt.getProperty("danmaku_frame_source_failure"))
            Files.writeString(directory.resolve("result.txt"), "system_close=$systemClose\nstate=completed\nactual_native_pulse=true\n")
        } finally {
            before.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
        }
    }
}
