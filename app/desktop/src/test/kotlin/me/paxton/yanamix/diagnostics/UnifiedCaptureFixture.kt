package me.paxton.yanamix.diagnostics

import java.awt.EventQueue
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import jdk.jfr.consumer.RecordingStream
import me.paxton.yanamix.platform.desktop.DesktopAppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.videoplayer.api.diagnostics.DiagnosticPlayerTrace

internal object UnifiedCaptureFixture {
    @JvmStatic
    fun main(args: Array<String>) {
        val directory = Path.of(args[0])
        System.setProperty(UNIFIED_CAPTURE_MODE, args.getOrElse(1) { "full" })
        System.setProperty(UNIFIED_CAPTURE_DIR, directory.toString())
        UnifiedCapture.start(directory).use { capture ->
            // Resolve the actual dependency bytecode under -Xverify:all, not a lookalike fixture.
            for (name in listOf("org.jetbrains.skiko.SkiaLayer", "org.jetbrains.skiko.redrawer.Direct3DRedrawer")) {
                Class.forName(name, false, javaClass.classLoader).declaredMethods
            }
            val frame = CountDownLatch(1)
            val dispatcher = org.jetbrains.skiko.FrameDispatcher(kotlinx.coroutines.Dispatchers.Default) { frame.countDown() }
            dispatcher.scheduleFrame()
            frame.await()
            dispatcher.cancel()
            recordActualWindowAndHiddenCallback(directory)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val dispatched = CountDownLatch(1)
            EventQueue.invokeLater { entered.countDown(); release.await() }
            entered.await()
            EventQueue.invokeLater { dispatched.countDown() }
            release.countDown()
            dispatched.await()
            java.awt.Toolkit.getDefaultToolkit().systemEventQueue.postEvent(java.awt.event.KeyEvent(
                java.awt.Canvas(), java.awt.event.KeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0,
                java.awt.event.KeyEvent.VK_F8, java.awt.event.KeyEvent.CHAR_UNDEFINED,
            ))
            EventQueue.invokeAndWait { /* Ensure preceding dispatch event has committed. */ }
            Files.writeString(directory.resolve("fixture-io.txt"), "synthetic IO")
            check(Files.readString(directory.resolve("fixture-io.txt")) == "synthetic IO")
            DesktopAppLogger.log(LogLevel.Info, "UnifiedFixture", "synthetic-app-log", null, null)
            DiagnosticPlayerTrace.engineLog("fixture", "synthetic", "info", "synthetic-engine-log")
            val id = DiagnosticPlayerTrace.begin("fixture.emit", "synthetic-event")
            DiagnosticPlayerTrace.end("fixture.emit", "synthetic-event", id, true)
            capture.markClock()
            System.gc()
            capture.markClock()
        }
        println("UNIFIED_FIXTURE_COMPLETED")
    }

    private fun recordActualWindowAndHiddenCallback(directory: Path) {
        val showing = CountDownLatch(1)
        val hidden = CountDownLatch(1)
        val rendered = CountDownLatch(1)
        val streamFailure = AtomicReference<Throwable?>()
        var window: java.awt.Frame? = null
        var layer: org.jetbrains.skiko.SkiaLayer? = null
        RecordingStream().use { stream ->
            stream.enable("yanamix.DispatcherStep").withoutStackTrace()
            stream.onEvent("yanamix.DispatcherStep") { event ->
                if (event.getString("step") == "visibility_gate") {
                    if (event.getBoolean("showing")) showing.countDown() else hidden.countDown()
                }
            }
            stream.onError { failure -> streamFailure.set(failure); showing.countDown(); hidden.countDown() }
            stream.startAsync()
            try {
                EventQueue.invokeAndWait {
                    val nativeLayer = org.jetbrains.skiko.SkiaLayer()
                    layer = nativeLayer
                    nativeLayer.renderDelegate = object : org.jetbrains.skiko.SkikoRenderDelegate {
                        override fun onRender(canvas: org.jetbrains.skia.Canvas, width: Int, height: Int, nanoTime: Long) {
                            canvas.clear(0xFF224466.toInt())
                            rendered.countDown()
                        }
                    }
                    window = java.awt.Frame("Controlled scheduler probe fixture").apply {
                        add(nativeLayer)
                        setSize(640, 360)
                        isVisible = true
                    }
                    check(nativeLayer.renderApi == org.jetbrains.skiko.GraphicsApi.DIRECT3D)
                    Files.writeString(directory.resolve("fixture-window-identity.txt"), System.identityHashCode(window).toString())
                    nativeLayer.needRedraw()
                }
                rendered.await()
                showing.await()
                check(streamFailure.get() == null) { "JFR stream failed: ${streamFailure.get()}" }
                EventQueue.invokeAndWait { checkNotNull(window).isVisible = false }
                EventQueue.invokeAndWait {
                    val nativeLayer = checkNotNull(layer)
                    val redrawer = nativeLayer.javaClass.getMethod("getRedrawer\$skiko").invoke(nativeLayer)
                    val field = redrawer.javaClass.getDeclaredField("frameDispatcher").apply { isAccessible = true }
                    (field.get(redrawer) as org.jetbrains.skiko.FrameDispatcher).scheduleFrame()
                }
                hidden.await()
                check(streamFailure.get() == null) { "JFR stream failed: ${streamFailure.get()}" }
                EventQueue.invokeAndWait { /* drain root window events before closing the fixture */ }
            } finally {
                EventQueue.invokeAndWait { layer?.dispose(); window?.dispose() }
            }
        }
    }
}
