package me.paxton.yanamix.window

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.platform.api.file.AtomicFileWriter

class DesktopWindowGeometryStoreTest {
    @Test
    fun failedWriteAndMovePreserveExistingMainAndLogViewerGeometryAndCleanTempFiles() {
        val dir = Files.createTempDirectory("yanamix-window-geometry-test").toFile()
        try {
            val file = File(dir, "window-geometry.properties")
            val failTempWrite = AtomicBoolean(false)
            val failMove = AtomicBoolean(false)
            val createdTemps = mutableListOf<Path>()
            val writer = AtomicFileWriter(
                createTempFile = { parentDir, prefix, suffix ->
                    Files.createTempFile(parentDir, prefix, suffix).also(createdTemps::add)
                },
                writeAndSync = { tempPath, write ->
                    if (failTempWrite.get()) {
                        Files.writeString(tempPath, "widthDp=9999")
                        throw IOException("Simulated temp-file write failure")
                    }
                    Files.newOutputStream(tempPath).use(write)
                },
                moveFile = { source, target, options ->
                    if (failMove.get()) {
                        throw IOException("Simulated atomic move failure")
                    }
                    Files.move(source, target, *options)
                },
                isWindows = false,
            )
            val store = DesktopWindowGeometryFileStore(
                storeFileProvider = { file },
                atomicFileWriter = writer,
            )

            val minimum = DpSize(400.dp, 300.dp)
            val initialMainSize = DpSize(1280.dp, 720.dp)
            val initialLogSize = DpSize(900.dp, 600.dp)
            val initialLogPos = WindowPosition(120.dp, 80.dp)

            store.saveSize(initialMainSize, DesktopWindowGeometryStore.MainWindowKey)
            store.saveGeometry(initialLogSize, initialLogPos, DesktopWindowGeometryStore.LogViewerWindowKey)

            assertEquals(initialMainSize, store.loadSize(minimum, DesktopWindowGeometryStore.MainWindowKey))
            assertEquals(
                initialLogSize to (120f to 80f),
                store.loadGeometry(minimum, DesktopWindowGeometryStore.LogViewerWindowKey),
            )

            // Inject a mid-write failure when updating the main window: both main and log-viewer entries must remain intact.
            failTempWrite.set(true)
            store.saveSize(DpSize(1600.dp, 900.dp), DesktopWindowGeometryStore.MainWindowKey)
            failTempWrite.set(false)

            assertEquals(initialMainSize, store.loadSize(minimum, DesktopWindowGeometryStore.MainWindowKey))
            assertEquals(
                initialLogSize to (120f to 80f),
                store.loadGeometry(minimum, DesktopWindowGeometryStore.LogViewerWindowKey),
            )

            // Inject a move failure when updating the log-viewer window: both entries must remain intact.
            failMove.set(true)
            store.saveGeometry(
                DpSize(1024.dp, 768.dp),
                WindowPosition(300.dp, 200.dp),
                DesktopWindowGeometryStore.LogViewerWindowKey,
            )
            failMove.set(false)

            assertEquals(initialMainSize, store.loadSize(minimum, DesktopWindowGeometryStore.MainWindowKey))
            assertEquals(
                initialLogSize to (120f to 80f),
                store.loadGeometry(minimum, DesktopWindowGeometryStore.LogViewerWindowKey),
            )
            assertTrue(createdTemps.all { !Files.exists(it) }, "Leftover temp files must be removed on failure")
            assertEquals(listOf("window-geometry.properties"), dir.list()?.toList())
        } finally {
            dir.deleteRecursively()
        }
    }
}
