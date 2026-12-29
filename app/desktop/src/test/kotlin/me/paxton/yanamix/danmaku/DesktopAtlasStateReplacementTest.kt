package me.paxton.yanamix.danmaku

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.platform.LocalFontFamilyResolver
import java.util.concurrent.atomic.AtomicReference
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
import me.paxton.yanamix.danmaku.ui.LocalDanmakuTextRendererProbe
import me.paxton.yanamix.danmaku.ui.LocalDanmakuWidthPreparationResolver
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopAtlasStateReplacementTest {
    private data class Observed(val state: DanmakuHostState, val frame: DanmakuTextRendererFrame)

    @Test(timeout = 300_000)
    fun replacingEqualGenerationStateRetiresTheOldHostRendererWithoutTracing() = runBlocking {
        assertNull(System.getProperty("yanamix.experiment.danmakuTraceDir"))
        assertNull(System.getProperty("yanamix.experiment.danmakuTextRenderer"))
        fun state(id: String) = DanmakuHostState().apply {
            repopulate(listOf(Danmaku(id, "state-replacement", 60_000L, 0xFFFFFF,
                "实际未来文本 $id", DanmakuLocation.ROLLING)), 0L, enterFromRightEdge = true)
        }
        val firstState = state("first")
        val secondState = state("second")
        val selected = mutableStateOf(firstState)
        val applied = AtomicReference<DanmakuHostState?>()
        val frames = Channel<Observed>(Channel.CONFLATED)
        val disposed = LinkedHashSet<Long>()
        val workers = LinkedHashMap<Long, Thread>()
        val probe = object : DanmakuTextRendererProbe {
            override fun onFrame(frame: DanmakuTextRendererFrame) {
                Thread.getAllStackTraces().keys.firstOrNull { it.id == frame.workerThreadId }?.let { workers[it.id] = it }
                applied.get()?.let { frames.trySend(Observed(it, frame)) }
            }
            override fun onClosed(frame: DanmakuTextRendererFrame) { disposed += frame.instance }
            override fun onFailure(cause: Throwable) { frames.close(cause) }
        }
        suspend fun frameFor(state: DanmakuHostState): DanmakuTextRendererFrame {
            while (true) {
                val observed = frames.receive()
                if (observed.state === state) return observed.frame
            }
        }
        val window = withContext(Dispatchers.Swing) {
            ComposeWindow().apply {
                setSize(640, 480)
                setContent {
                    val current = selected.value
                    CompositionLocalProvider(
                        LocalDanmakuTextRendererProbe provides probe,
                        LocalDanmakuWidthPreparationResolver provides LocalFontFamilyResolver.current,
                    ) {
                        Box(Modifier.fillMaxSize()) { DanmakuHost(current) }
                    }
                    SideEffect { applied.set(current) }
                }
                isVisible = true
            }
        }
        try {
            val first = frameFor(firstState)
            withContext(Dispatchers.Swing) { selected.value = secondState }
            val second = frameFor(secondState)
            assertNotEquals(first.instance, second.instance,
                "A different Host State must not inherit the previous request owner or renderer failure")
            withContext(Dispatchers.Swing) { assertTrue(first.instance in disposed) }
        } finally {
            withContext(NonCancellable + Dispatchers.Swing) { window.dispose() }
            withContext(NonCancellable + Dispatchers.IO) { workers.values.forEach { it.join() } }
            frames.close()
        }
        workers.values.forEach { assertFalse(it.isAlive) }
    }
}
