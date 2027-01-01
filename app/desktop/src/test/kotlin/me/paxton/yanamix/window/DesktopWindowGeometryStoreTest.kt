package me.paxton.yanamix.window

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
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

    @Test
    fun loadSizeAndLoadGeometryDoNotBlockDuringStalledWrite() {
        val dir = Files.createTempDirectory("yanamix-window-geometry-nonblocking-test").toFile()
        try {
            val file = File(dir, "window-geometry.properties")
            val stallNextWrite = AtomicBoolean(false)
            val writeEntered = CountDownLatch(1)
            val releaseWrite = CountDownLatch(1)
            val writer = AtomicFileWriter(
                writeAndSync = { tempPath, write ->
                    if (stallNextWrite.compareAndSet(true, false)) {
                        writeEntered.countDown()
                        assertTrue(
                            releaseWrite.await(5, TimeUnit.SECONDS),
                            "Stalled write was not released in time",
                        )
                    }
                    Files.newOutputStream(tempPath).use(write)
                },
                isWindows = false,
            )
            val store = DesktopWindowGeometryFileStore(
                storeFileProvider = { file },
                atomicFileWriter = writer,
            )

            val minimum = DpSize(400.dp, 300.dp)
            val initialMainSize = DpSize(1280.dp, 720.dp)
            val initialLogSize = DpSize(720.dp, 900.dp)
            val initialLogPos = WindowPosition(140.dp, 90.dp)

            store.saveSize(initialMainSize, DesktopWindowGeometryStore.MainWindowKey)
            store.saveGeometry(initialLogSize, initialLogPos, DesktopWindowGeometryStore.LogViewerWindowKey)

            val updatedMainSize = DpSize(1500.dp, 860.dp)
            stallNextWrite.set(true)
            val writerFailure = AtomicReference<Throwable?>(null)
            val writerThread = Thread {
                try {
                    store.saveSize(updatedMainSize, DesktopWindowGeometryStore.MainWindowKey)
                } catch (t: Throwable) {
                    writerFailure.set(t)
                }
            }.apply { start() }

            try {
                assertTrue(writeEntered.await(5, TimeUnit.SECONDS), "Background write did not enter AtomicFileWriter")

                val observedMain = AtomicReference<DpSize?>()
                val observedLog = AtomicReference<Pair<DpSize?, Pair<Float, Float>?>?>()
                val readerFailure = AtomicReference<Throwable?>(null)
                val readerFinished = CountDownLatch(1)
                val readerThread = Thread {
                    try {
                        observedMain.set(store.loadSize(minimum, DesktopWindowGeometryStore.MainWindowKey))
                        observedLog.set(store.loadGeometry(minimum, DesktopWindowGeometryStore.LogViewerWindowKey))
                    } catch (t: Throwable) {
                        readerFailure.set(t)
                    } finally {
                        readerFinished.countDown()
                    }
                }.apply { start() }

                val completedWithoutWaitingForWrite = readerFinished.await(1, TimeUnit.SECONDS)
                releaseWrite.countDown()
                writerThread.join(5_000)
                readerThread.join(5_000)

                assertNull(writerFailure.get(), "Writer thread threw unexpectedly: ${writerFailure.get()}")
                assertNull(readerFailure.get(), "Reader thread threw unexpectedly: ${readerFailure.get()}")
                assertTrue(
                    completedWithoutWaitingForWrite,
                    "loadSize/loadGeometry must return from cached snapshot without blocking on an active write",
                )
                assertEquals(initialMainSize, observedMain.get())
                assertEquals(initialLogSize to (140f to 90f), observedLog.get())
                assertEquals(updatedMainSize, store.loadSize(minimum, DesktopWindowGeometryStore.MainWindowKey))
            } finally {
                releaseWrite.countDown()
                writerThread.join(5_000)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun missingFileOnStartupCachesEmptySnapshotWithoutRepeatedDiskChecks() {
        val dir = Files.createTempDirectory("yanamix-window-geometry-missing-test").toFile()
        try {
            val file = File(dir, "window-geometry.properties")
            val providerCalls = AtomicInteger(0)
            val store = DesktopWindowGeometryFileStore(
                storeFileProvider = {
                    providerCalls.incrementAndGet()
                    file
                },
                atomicFileWriter = AtomicFileWriter(isWindows = false),
            )
            val minimum = DpSize(400.dp, 300.dp)

            assertNull(store.loadSize(minimum, DesktopWindowGeometryStore.MainWindowKey))
            assertEquals(null to null, store.loadGeometry(minimum, DesktopWindowGeometryStore.LogViewerWindowKey))
            assertNull(store.loadSize(minimum, DesktopWindowGeometryStore.MainWindowKey))
            assertEquals(1, providerCalls.get(), "Missing file must be cached as an empty snapshot after first load")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun concurrentMainAndDetachedWindowWritesPreserveAllKeys() {
        val dir = Files.createTempDirectory("yanamix-window-geometry-concurrent-test").toFile()
        try {
            val file = File(dir, "window-geometry.properties")
            val store = DesktopWindowGeometryFileStore(
                storeFileProvider = { file },
                atomicFileWriter = AtomicFileWriter(isWindows = false),
            )
            val minimum = DpSize(400.dp, 300.dp)
            val iterations = 25
            val startGate = CountDownLatch(1)
            val mainFailure = AtomicReference<Throwable?>(null)
            val detachedFailure = AtomicReference<Throwable?>(null)

            val mainWriter = Thread {
                try {
                    assertTrue(startGate.await(5, TimeUnit.SECONDS))
                    for (i in 1..iterations) {
                        store.saveSize(
                            DpSize((1000 + i).dp, (700 + i).dp),
                            DesktopWindowGeometryStore.MainWindowKey,
                        )
                    }
                } catch (t: Throwable) {
                    mainFailure.set(t)
                }
            }
            val detachedWriter = Thread {
                try {
                    assertTrue(startGate.await(5, TimeUnit.SECONDS))
                    for (i in 1..iterations) {
                        store.saveGeometry(
                            DpSize((600 + i).dp, (500 + i).dp),
                            WindowPosition((50 + i).dp, (40 + i).dp),
                            DesktopWindowGeometryStore.LogViewerWindowKey,
                        )
                    }
                } catch (t: Throwable) {
                    detachedFailure.set(t)
                }
            }

            mainWriter.start()
            detachedWriter.start()
            startGate.countDown()
            mainWriter.join(10_000)
            detachedWriter.join(10_000)

            assertNull(mainFailure.get(), "Main window writer failed: ${mainFailure.get()}")
            assertNull(detachedFailure.get(), "Detached window writer failed: ${detachedFailure.get()}")

            val expectedMainSize = DpSize((1000 + iterations).dp, (700 + iterations).dp)
            val expectedLogSize = DpSize((600 + iterations).dp, (500 + iterations).dp)
            val expectedLogPos = (50 + iterations).toFloat() to (40 + iterations).toFloat()

            // Verify both cached snapshot and fresh disk reload preserve all keys.
            assertEquals(expectedMainSize, store.loadSize(minimum, DesktopWindowGeometryStore.MainWindowKey))
            assertEquals(
                expectedLogSize to expectedLogPos,
                store.loadGeometry(minimum, DesktopWindowGeometryStore.LogViewerWindowKey),
            )

            val reloadedStore = DesktopWindowGeometryFileStore(
                storeFileProvider = { file },
                atomicFileWriter = AtomicFileWriter(isWindows = false),
            )
            assertEquals(expectedMainSize, reloadedStore.loadSize(minimum, DesktopWindowGeometryStore.MainWindowKey))
            assertEquals(
                expectedLogSize to expectedLogPos,
                reloadedStore.loadGeometry(minimum, DesktopWindowGeometryStore.LogViewerWindowKey),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun failedWriteLeavesCachedSnapshotIntactWithoutDiskReload() {
        val dir = Files.createTempDirectory("yanamix-window-geometry-failed-snapshot-test").toFile()
        try {
            val file = File(dir, "window-geometry.properties")
            val failWrite = AtomicBoolean(false)
            val providerCalls = AtomicInteger(0)
            val writer = AtomicFileWriter(
                writeAndSync = { tempPath, write ->
                    if (failWrite.get()) {
                        throw IOException("Simulated write failure")
                    }
                    Files.newOutputStream(tempPath).use(write)
                },
                isWindows = false,
            )
            val store = DesktopWindowGeometryFileStore(
                storeFileProvider = {
                    providerCalls.incrementAndGet()
                    file
                },
                atomicFileWriter = writer,
            )
            val minimum = DpSize(400.dp, 300.dp)
            val initialMain = DpSize(1280.dp, 720.dp)
            val initialLog = DpSize(720.dp, 900.dp)
            val initialPos = WindowPosition(100.dp, 80.dp)

            store.saveSize(initialMain, DesktopWindowGeometryStore.MainWindowKey)
            store.saveGeometry(initialLog, initialPos, DesktopWindowGeometryStore.LogViewerWindowKey)

            failWrite.set(true)
            store.saveSize(DpSize(1920.dp, 1080.dp), DesktopWindowGeometryStore.MainWindowKey)
            failWrite.set(false)

            val callsBeforeRead = providerCalls.get()
            assertEquals(initialMain, store.loadSize(minimum, DesktopWindowGeometryStore.MainWindowKey))
            assertEquals(
                initialLog to (100f to 80f),
                store.loadGeometry(minimum, DesktopWindowGeometryStore.LogViewerWindowKey),
            )
            assertEquals(
                callsBeforeRead,
                providerCalls.get(),
                "Reads after a failed write must serve the intact in-memory snapshot without hitting disk",
            )
        } finally {
            dir.deleteRecursively()
        }
    }
}
