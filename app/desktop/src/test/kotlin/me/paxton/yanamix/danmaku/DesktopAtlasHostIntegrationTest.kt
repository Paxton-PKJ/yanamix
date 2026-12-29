package me.paxton.yanamix.danmaku

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.ui.DanmakuHost
import me.paxton.yanamix.danmaku.ui.DanmakuHostState
import me.paxton.yanamix.danmaku.ui.DanmakuTextRendererFrame
import me.paxton.yanamix.danmaku.ui.DanmakuTextRendererProbe
import me.paxton.yanamix.danmaku.ui.LocalDanmakuFrameSource
import me.paxton.yanamix.danmaku.ui.LocalDanmakuTextRendererProbe
import org.jetbrains.skiko.SkiaLayer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Real production Host/default factory on its actual UI owner; no formal app, profile, server or media. */
class DesktopAtlasHostIntegrationTest {
    @Test(timeout = 300_000) // Existing controlled-graphics termination budget.
    fun ordinaryHostUsesAtlasAcrossGenerationsResizeAndClose() = runBlocking {
        org.junit.Assume.assumeFalse(
            "The Windows runner has no hardware display for Direct3D and monitor VBlank",
            System.getenv("YANAMIX_TEST_VIRTUAL_DISPLAY") == "true",
        )
        check(System.getProperty("os.name").startsWith("Windows") && !GraphicsEnvironment.isHeadless())
        assertNull(System.getProperty("yanamix.experiment.danmakuTextRenderer"), "This fixture verifies ordinary startup without a renderer override")
        val frames = Channel<DanmakuTextRendererFrame>(Channel.CONFLATED)
        val workers = LinkedHashMap<Long, Thread>()
        val disposed = LinkedHashSet<Long>()
        val probe = object : DanmakuTextRendererProbe {
            override fun onFrame(frame: DanmakuTextRendererFrame) {
                if (frame.workerThreadId != 0L && frame.workerThreadId !in workers) {
                    Thread.getAllStackTraces().keys.firstOrNull { it.id == frame.workerThreadId }?.let { workers[it.id] = it }
                }
                frames.trySend(frame)
            }
            override fun onClosed(frame: DanmakuTextRendererFrame) { disposed += frame.instance }
            override fun onFailure(cause: Throwable) { frames.close(cause) }
        }
        suspend fun awaitFrame(predicate: (DanmakuTextRendererFrame) -> Boolean): DanmakuTextRendererFrame {
            while (true) { val frame = frames.receive(); if (predicate(frame)) return frame }
        }
        val state = DanmakuHostState()
        val family = mutableStateOf<FontFamily>(FontFamily.SansSerif)
        val bold = mutableStateOf(false)
        val density = mutableStateOf(Density(1f))
        val data = (0 until 2_000).map { Danmaku(id = "atlas-host-$it", providerId = "controlled",
            playTimeMs = it * 100L, text = "弹幕 FRAME $it", color = 0xFFFFFF, location = DanmakuLocation.ROLLING) }
        var lifetime: DesktopDanmakuFrameSourceOwner? = null
        val window = withContext(Dispatchers.Swing) {
            val owner = DesktopDanmakuFrameSourceOwner().also { lifetime = it }
            val created = ComposeWindow()
            state.repopulate(data, 5_000L, enterFromRightEdge = true)
            state.setPaused(false)
            created.apply {
                setSize(1280, 800)
                setContent {
                    val source = rememberDesktopDanmakuFrameSource(created, mainWindowContainsPlayer = true, owner = owner)
                    CompositionLocalProvider(LocalDanmakuFrameSource provides source, LocalDanmakuTextRendererProbe provides probe,
                        LocalDensity provides density.value) {
                        Box(Modifier.fillMaxSize().background(Color.Black)) {
                            DanmakuHost(state, fontFamily = family.value, bold = bold.value)
                        }
                    }
                }
                isVisible = true
            }
        }
        try {
            assertEquals("atlas", frames.receive().renderer)
            val first = awaitFrame { it.hotPasses > 0 && it.resident > 0 }
            assertTrue(first.instance > 0 && first.workerThreadId > 0)
            assertEquals("DIRECT3D", withContext(Dispatchers.Swing) { renderApi(window) })
            withContext(Dispatchers.Swing) { family.value = FontFamily.Monospace; bold.value = true }
            val font = awaitFrame { it.instance != first.instance && it.hotPasses > 0 && it.resident > 0 }
            withContext(Dispatchers.Swing) {
                assertTrue(first.instance in disposed)
                state.repopulate(data.map { it.copy(id = "new-${it.id}", text = "新字体 🙂 ${it.id}") }, state.currentPositionMs, enterFromRightEdge = true)
            }
            val dataFrame = awaitFrame { it.instance != font.instance && it.hotPasses > 0 && it.resident > 0 }
            withContext(Dispatchers.Swing) { density.value = Density(1.25f) }
            val dpi = awaitFrame { it.instance != dataFrame.instance && it.hotPasses > 0 && it.resident > 0 }
            withContext(Dispatchers.Swing) { state.setPaused(true); state.updateConfig(state.config.copy(opacity = .85f)) }
            val stable = awaitFrame { it.instance == dpi.instance && it.resident > 0 && it.ready == it.resident }
            withContext(Dispatchers.Swing) { window.setSize(1600, 900) }
            val resized = awaitFrame { it.instance == stable.instance && it.captures > stable.captures && it.ready == it.resident && it.resident > 0 }
            assertNotEquals(0L, resized.hotPasses)
        } finally {
            withContext(NonCancellable + Dispatchers.Swing) { lifetime?.requestClose { window.dispose() } }
            withContext(NonCancellable + Dispatchers.IO) { workers.values.forEach { it.join() } }
            frames.close()
        }
        assertTrue(disposed.isNotEmpty())
        assertTrue(workers.isNotEmpty())
        workers.values.forEach { assertFalse(it.isAlive, "Every owned generation's CPU worker must terminate") }
    }

    private fun renderApi(component: Component): String? {
        if (component is SkiaLayer) return component.renderApi.toString()
        if (component is Container) component.components.forEach { renderApi(it)?.let { value -> return value } }
        return null
    }
}
