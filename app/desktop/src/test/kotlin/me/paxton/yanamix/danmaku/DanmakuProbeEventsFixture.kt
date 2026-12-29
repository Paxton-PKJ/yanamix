package me.paxton.yanamix.danmaku

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import jdk.jfr.consumer.RecordingStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.ui.DanmakuHost
import me.paxton.yanamix.danmaku.ui.DanmakuHostState
import me.paxton.yanamix.danmaku.ui.LocalDanmakuFrameSource
import me.paxton.yanamix.diagnostics.UNIFIED_CAPTURE_DIR
import me.paxton.yanamix.diagnostics.UNIFIED_CAPTURE_MODE
import me.paxton.yanamix.diagnostics.UnifiedCapture

/** Separate JVM: the capture property must exist before atlas/pulse classes initialize. Synthetic window and data only. */
internal object DanmakuProbeEventsFixture {
    @JvmStatic
    fun main(args: Array<String>) = runBlocking {
        val directory = Path.of(args[0])
        System.setProperty(UNIFIED_CAPTURE_MODE, "light")
        System.setProperty(UNIFIED_CAPTURE_DIR, directory.toString())
        UnifiedCapture.start(directory, installAwt = false).use {
            // Wait on real committed events rather than a duration: two first draws and a further hot frame.
            val firstDraws = CountDownLatch(2)
            val hotFrame = CountDownLatch(1)
            val failure = AtomicReference<Throwable?>()
            RecordingStream().use { stream ->
                stream.enable("yanamix.DanmakuAtlasFirstDraw").withoutStackTrace()
                stream.enable("yanamix.DanmakuAtlasFrame").withoutStackTrace()
                stream.onEvent("yanamix.DanmakuAtlasFirstDraw") { firstDraws.countDown() }
                stream.onEvent("yanamix.DanmakuAtlasFrame") { if (firstDraws.count == 0L && it.getInt("hotPasses") > 0) hotFrame.countDown() }
                stream.onError { cause -> failure.set(cause); firstDraws.countDown(); firstDraws.countDown(); hotFrame.countDown() }
                stream.startAsync()
                val state = DanmakuHostState()
                val data = (0 until 400).map { Danmaku(id = "probe-$it", providerId = "controlled",
                    playTimeMs = it * 100L, text = "探针 PROBE $it", color = 0xFFFFFF, location = DanmakuLocation.ROLLING) }
                val owner = withContext(Dispatchers.Swing) { DesktopDanmakuFrameSourceOwner() }
                val window = withContext(Dispatchers.Swing) {
                    state.repopulate(data, 5_000L, enterFromRightEdge = true)
                    state.setPaused(false)
                    val created = ComposeWindow()
                    created.apply {
                        setSize(960, 540)
                        setContent {
                            val source = rememberDesktopDanmakuFrameSource(created, mainWindowContainsPlayer = true, owner = owner)
                            CompositionLocalProvider(LocalDanmakuFrameSource provides source) {
                                Box(Modifier.fillMaxSize().background(Color.Black)) { DanmakuHost(state, fontFamily = FontFamily.SansSerif, bold = false) }
                            }
                        }
                        isVisible = true
                    }
                }
                try {
                    withContext(Dispatchers.IO) { firstDraws.await(); hotFrame.await() }
                    check(failure.get() == null) { "JFR stream failed: ${failure.get()}" }
                } finally {
                    withContext(Dispatchers.Swing) { owner.requestClose { window.dispose() } }
                }
            }
        }
        println("DANMAKU_PROBE_FIXTURE_COMPLETED")
    }
}
