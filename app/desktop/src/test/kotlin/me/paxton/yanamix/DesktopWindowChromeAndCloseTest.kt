package me.paxton.yanamix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import me.paxton.yanamix.appshell.DesktopWindowChromeContentTopPadding
import me.paxton.yanamix.window.DesktopWindowGeometryFileStore
import me.paxton.yanamix.window.DesktopWindowGeometryStore
import me.paxton.yanamix.window.loadDesktopAppIconPainter

class DesktopWindowChromeAndCloseTest {
    @Test
    fun customTitleBarStaysInactiveWhenInstallReturnsNull() {
        val observedActive = mutableListOf<Boolean>()
        val scene = ImageComposeScene(width = 100, height = 100) {
            val active = rememberCustomTitleBarActive(
                key = "linux-window",
                install = { null },
            )
            observedActive += active
        }
        try {
            scene.render(0L)
            scene.render(16_000_000L)
        } finally {
            scene.close()
        }

        assertTrue(observedActive.isNotEmpty())
        assertTrue(observedActive.all { !it }, "Custom titlebar must remain inactive when install returns null")
        assertEquals(0.dp, resolveDesktopWindowContentTopPadding(customTitleBarActive = false))
    }

    @Test
    fun customTitleBarStaysInactiveAndReportsFailureWhenInstallThrows() {
        val failures = mutableListOf<Throwable>()
        val observedActive = mutableListOf<Boolean>()
        val scene = ImageComposeScene(width = 100, height = 100) {
            val active = rememberCustomTitleBarActive(
                key = "windows-fallback",
                install = { throw IllegalStateException("Simulated Win32 hook failure") },
                onInstallFailure = { failures += it },
            )
            observedActive += active
        }
        try {
            scene.render(0L)
            scene.render(16_000_000L)
        } finally {
            scene.close()
        }

        assertEquals(1, failures.size)
        assertTrue(observedActive.all { !it }, "Custom titlebar must remain inactive when install throws")
        assertEquals(0.dp, resolveDesktopWindowContentTopPadding(customTitleBarActive = false))
    }

    @Test
    fun customTitleBarBecomesActiveForHandleAndResetsOnDispose() {
        var mounted by mutableStateOf(true)
        var latestActive = false
        var closeCount = 0
        var cleanupCount = 0

        val scene = ImageComposeScene(width = 100, height = 100) {
            if (mounted) {
                latestActive = rememberCustomTitleBarActive(
                    key = "windows-active",
                    install = { AutoCloseable { closeCount++ } },
                    onDisposeCleanup = { cleanupCount++ },
                )
            }
        }
        try {
            scene.render(0L)
            scene.render(16_000_000L)
            assertTrue(latestActive, "Custom titlebar should be active when install returns a handle")
            assertEquals(
                DesktopWindowChromeContentTopPadding,
                resolveDesktopWindowContentTopPadding(customTitleBarActive = latestActive),
            )
            assertEquals(0, closeCount)

            mounted = false
            scene.render(32_000_000L)
            assertEquals(1, closeCount, "Handle must be closed on dispose")
            assertEquals(1, cleanupCount, "Dispose cleanup must run on dispose")
        } finally {
            scene.close()
        }
    }

    @Test
    fun customTitleBarResetsToFalseWhenKeyChangesToFallback() {
        var windowKey by mutableStateOf("windows-active")
        var latestActive = false
        var closeCount = 0

        val scene = ImageComposeScene(width = 100, height = 100) {
            latestActive = rememberCustomTitleBarActive(
                key = windowKey,
                install = {
                    if (windowKey == "windows-active") {
                        AutoCloseable { closeCount++ }
                    } else {
                        null
                    }
                },
            )
        }
        try {
            scene.render(0L)
            scene.render(16_000_000L)
            assertTrue(latestActive)

            windowKey = "fallback"
            scene.render(32_000_000L)
            scene.render(48_000_000L)
            assertFalse(latestActive, "Custom titlebar must reset to inactive when re-keyed to null handle")
            assertEquals(1, closeCount)
        } finally {
            scene.close()
        }
    }

    @Test
    fun requestDesktopApplicationClosePersistsWindowSizeBeforeExit() {
        val dir = Files.createTempDirectory("yanamix-close-size-test").toFile()
        try {
            val file = File(dir, "window-geometry.properties")
            val store = DesktopWindowGeometryFileStore(storeFileProvider = { file })
            val resized = DpSize(1440.dp, 900.dp)
            val events = mutableListOf<String>()

            requestDesktopApplicationClose(
                requestDanmakuClose = { onComplete ->
                    events += "danmaku-close"
                    onComplete()
                },
                markCloseRequested = { events += "mark-close" },
                saveWindowSize = {
                    events += "save-size"
                    store.saveSize(resized, DesktopWindowGeometryStore.MainWindowKey)
                },
                exitApplication = { events += "exit" },
            )

            assertEquals(listOf("danmaku-close", "mark-close", "save-size", "exit"), events)
            assertEquals(
                resized,
                store.loadSize(DpSize(360.dp, 480.dp), DesktopWindowGeometryStore.MainWindowKey),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun desktopAppIconLoadsPainterAndDistributionIconsHaveValidHeaders() {
        val painter = loadDesktopAppIconPainter()
        assertNotNull(painter, "Desktop app icon painter should load from classpath resources")
        assertTrue(painter.intrinsicSize.width > 0f, "Expected positive icon width")
        assertTrue(painter.intrinsicSize.height > 0f, "Expected positive icon height")

        val iconsDir = File("src/main/resources/icons")
        val png = File(iconsDir, "yanamix.png")
        val ico = File(iconsDir, "yanamix.ico")
        val icns = File(iconsDir, "yanamix.icns")

        assertTrue(png.isFile, "Missing Linux/runtime icon: ${png.path}")
        assertTrue(ico.isFile, "Missing Windows icon: ${ico.path}")
        assertTrue(icns.isFile, "Missing macOS icon: ${icns.path}")

        val pngBytes = png.readBytes()
        assertEquals(0x89.toByte(), pngBytes[0])
        assertEquals('P'.code.toByte(), pngBytes[1])
        assertEquals('N'.code.toByte(), pngBytes[2])
        assertEquals('G'.code.toByte(), pngBytes[3])

        val icoBytes = ico.readBytes()
        assertEquals(0x00.toByte(), icoBytes[0])
        assertEquals(0x00.toByte(), icoBytes[1])
        assertEquals(0x01.toByte(), icoBytes[2])
        assertEquals(0x00.toByte(), icoBytes[3])

        val icnsBytes = icns.readBytes()
        assertEquals("icns", String(icnsBytes, 0, 4, Charsets.US_ASCII))
    }
}
