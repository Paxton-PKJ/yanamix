package me.paxton.yanamix.danmaku

import com.sun.jna.platform.win32.User32
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import me.paxton.yanamix.diagnostics.UNIFIED_CAPTURE_MODE
import me.paxton.yanamix.diagnostics.UnifiedCapture
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopDanmakuFrameSourceOwnerTest {
    // The existing controlled-window test termination budget; no application timeout.
    @Test(timeout = 300_000)
    fun closeRequestCancelsNativeWaitBeforeWindowDisposalAndCompletesCapture() {
        val result = runFixture(declareClose = true)
        assertEquals("completed", result.receipt.getProperty("state"), result.captureFailure.toString())
        assertNull(result.captureFailure)
        assertNull(result.receipt.getProperty("danmaku_frame_source_failure"))
        assertIs<CancellationException>(result.callerFailure)
        assertReleaseOwnership(result)
    }

    @Test(timeout = 300_000)
    fun invalidWindowWithoutCloseRequestStillReportsNativeFailureToCapture() {
        val result = runFixture(declareClose = false)
        assertEquals("failed", result.receipt.getProperty("state"))
        assertNotNull(result.captureFailure)
        assertTrue(result.receipt.getProperty("danmaku_frame_source_failure").contains("MonitorFromWindow returned no monitor"))
        assertIs<IllegalStateException>(result.callerFailure)
        assertIs<IllegalStateException>(result.nativeFailure)
        assertEquals("MonitorFromWindow returned no monitor", result.nativeFailure.message)
        assertReleaseOwnership(result)
    }

    private fun assertReleaseOwnership(result: FixtureResult) {
        assertEquals(result.driverThread, result.releaseThread, "COM resources must be released by the owning worker")
        assertTrue(result.driverThread != result.uiThread)
        assertEquals("vblank", result.receipt.getProperty("danmaku_frame_source"))
    }

    private fun runFixture(declareClose: Boolean): FixtureResult {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        assumeFalse(GraphicsEnvironment.isHeadless())
        val directory = Path.of("build/window-close-fixtures", UUID.randomUUID().toString()).toAbsolutePath()
        Files.createDirectories(directory)
        val managed = listOf(DANMAKU_FRAME_SOURCE, DANMAKU_FRAME_SOURCE_FAILURE, UNIFIED_CAPTURE_MODE,
            "yanamix.experiment.danmakuTraceDir", "yanamix.experiment.danmakuCheckpoints")
        val old = managed.associateWith(System::getProperty)
        managed.forEach(System::clearProperty)
        System.setProperty(DANMAKU_FRAME_SOURCE, "vblank")
        System.setProperty(UNIFIED_CAPTURE_MODE, "light")
        val releaseQuery = CountDownLatch(1)
        val queryBlocked = CompletableDeferred<Unit>()
        val driverReleased = CompletableDeferred<Unit>()
        val driverCreated = AtomicBoolean()
        val nativeFailure = AtomicReference<Throwable?>()
        var driverThread = 0L
        var releaseThread = 0L
        var uiThread = 0L
        var window: Frame? = null
        var owner: DesktopDanmakuFrameSourceOwner? = null
        var capture: UnifiedCapture? = null
        try {
            capture = UnifiedCapture.start(directory, installAwt = false)
            return runBlocking {
                supervisorScope {
                    val callers = this
                    try {
                        val source = withContext(Dispatchers.Swing) {
                            uiThread = Thread.currentThread().id
                            val visible = Frame("VBlank close controlled fixture").apply {
                                setSize(640, 360); setLocationRelativeTo(null); isVisible = true
                            }
                            window = visible
                            val lifetime = DesktopDanmakuFrameSourceOwner(createWindowSource = { bound ->
                                WindowVBlankFrameSource(bound) { handle, id ->
                                    driverThread = Thread.currentThread().id
                                    val native = WindowsVBlankDriver(handle, id)
                                    driverCreated.set(true)
                                    object : BlockingFramePulse {
                                        var first = true
                                        override fun awaitPulse(): Long {
                                            if (first) first = false else {
                                                // Hold the next real MonitorFromWindow query until the
                                                // production close action has invalidated the real HWND.
                                                queryBlocked.complete(Unit)
                                                releaseQuery.await()
                                                // WWindowPeer disposal may return before Win32 destroys
                                                // the HWND. Use the actual platform state, not a sleep.
                                                while (User32.INSTANCE.IsWindow(handle)) Thread.yield()
                                            }
                                            return try { native.awaitPulse() } catch (failure: Throwable) {
                                                nativeFailure.set(failure)
                                                throw failure
                                            }
                                        }
                                        override fun close() {
                                            try { native.close() } finally {
                                                releaseThread = Thread.currentThread().id
                                                driverReleased.complete(Unit)
                                            }
                                        }
                                    }
                                }
                            })
                            owner = lifetime
                            lifetime.sourceFor(visible, mainWindowContainsPlayer = true).also { it.withFrameNanos {} }
                        }
                        queryBlocked.await()
                        val pending = withContext(Dispatchers.Swing) {
                            callers.async(Dispatchers.Swing, start = CoroutineStart.UNDISPATCHED) {
                                source.withFrameNanos { error("The closing window must not receive another callback") }
                            }
                        }
                        withContext(Dispatchers.Swing) {
                            val dispose = {
                                checkNotNull(window).dispose()
                                releaseQuery.countDown()
                            }
                            if (declareClose) checkNotNull(owner).requestClose(dispose) else dispose()
                        }
                        driverReleased.await()
                        val callerFailure = runCatching { pending.await() }.exceptionOrNull()
                        val captureFailure = runCatching { checkNotNull(capture).close() }.exceptionOrNull()
                        val receipt = Properties().apply { Files.newBufferedReader(directory.resolve("runtime.properties")).use(::load) }
                        Files.writeString(directory.resolve("result.txt"),
                            "declared_close=$declareClose\nstate=${receipt.getProperty("state")}\n" +
                                "native_query_failure=${nativeFailure.get()}\ncaller_failure=$callerFailure\n" +
                                "driver_thread=$driverThread\nrelease_thread=$releaseThread\nui_thread=$uiThread\n")
                        FixtureResult(receipt, nativeFailure.get(), callerFailure, captureFailure, driverThread, releaseThread, uiThread)
                    } finally {
                        releaseQuery.countDown()
                        withContext(NonCancellable + Dispatchers.Swing) {
                            owner?.close()
                            window?.dispose()
                        }
                        if (driverCreated.get()) withContext(NonCancellable) { driverReleased.await() }
                    }
                }
            }
        } finally {
            releaseQuery.countDown()
            try { capture?.close() } finally {
                old.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
            }
        }
    }

    private data class FixtureResult(
        val receipt: Properties,
        val nativeFailure: Throwable?,
        val callerFailure: Throwable?,
        val captureFailure: Throwable?,
        val driverThread: Long,
        val releaseThread: Long,
        val uiThread: Long,
    )
}
