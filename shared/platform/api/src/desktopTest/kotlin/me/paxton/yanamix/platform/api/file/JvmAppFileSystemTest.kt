package me.paxton.yanamix.platform.api.file

import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.CopyOption
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class JvmAppFileSystemTest {
    private class TestJvmAppFileSystem(
        root: File,
        atomicFileWriter: AtomicFileWriter = AtomicFileWriter.Default,
    ) : JvmAppFileSystem(atomicFileWriter) {
        override val directories: AppDirectories = AppDirectories(
            cache = FileRef(File(root, "cache").absolutePath),
            database = FileRef(File(root, "database").absolutePath),
            settings = FileRef(File(root, "settings").absolutePath),
            downloads = FileRef(File(root, "downloads").absolutePath),
            fonts = FileRef(File(root, "fonts").absolutePath),
            logs = FileRef(File(root, "logs").absolutePath),
        )
    }

    @Test
    fun concurrentCreateDirectoriesAndFirstWriteBytesSucceedWithoutMkdirsRaceFailure() {
        val tempRoot = Files.createTempDirectory("jvm-app-fs-race-test").toFile()
        val fileSystem = TestJvmAppFileSystem(tempRoot)
        val threadCount = 4
        val executor = Executors.newFixedThreadPool(threadCount)
        try {
            repeat(25) { round ->
                val targetDir = File(tempRoot, "cache/icon-packs/pack-1/staging-$round")
                val barrier = CyclicBarrier(threadCount)
                val futures = (0 until threadCount).map { worker ->
                    executor.submit {
                        barrier.await()
                        runBlocking {
                            fileSystem.createDirectories(FileRef(targetDir.absolutePath))
                            val targetFile = File(targetDir, "icon-$worker.png")
                            fileSystem.writeBytes(FileRef(targetFile.absolutePath), byteArrayOf(worker.toByte(), round.toByte()))
                        }
                    }
                }
                futures.forEach { it.get() }
                assertTrue(targetDir.isDirectory, "Expected target directory to exist after round $round")
                (0 until threadCount).forEach { worker ->
                    val targetFile = File(targetDir, "icon-$worker.png")
                    assertTrue(targetFile.isFile, "Expected icon-$worker.png to exist in round $round")
                    assertContentEquals(byteArrayOf(worker.toByte(), round.toByte()), targetFile.readBytes())
                }
            }
        } finally {
            executor.shutdownNow()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun createDirectoriesStillFailsWhenPathOrParentIsRegularFile() = runBlocking {
        val tempRoot = Files.createTempDirectory("jvm-app-fs-file-conflict-test").toFile()
        val fileSystem = TestJvmAppFileSystem(tempRoot)
        try {
            val regularFile = File(tempRoot, "occupied").apply { writeText("not a dir") }
            val samePathError = assertFailsWith<IllegalStateException> {
                fileSystem.createDirectories(FileRef(regularFile.absolutePath))
            }
            assertTrue(samePathError.message.orEmpty().contains("Path is not a directory"))

            val childUnderFile = File(regularFile, "nested")
            val parentFileError = assertFailsWith<IllegalStateException> {
                fileSystem.createDirectories(FileRef(childUnderFile.absolutePath))
            }
            assertTrue(parentFileError.message.orEmpty().contains("Failed to create directory"))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun writeBytesStagesInSameDirectoryTempFileAndReplacesAtomically() = runBlocking {
        val tempRoot = Files.createTempDirectory("jvm-app-fs-atomic-test").toFile()
        val createdTemps = mutableListOf<Path>()
        val observedOptions = mutableListOf<List<CopyOption>>()
        val writer = AtomicFileWriter(
            createTempFile = { parentDir, prefix, suffix ->
                Files.createTempFile(parentDir, prefix, suffix).also(createdTemps::add)
            },
            moveFile = { source, target, options ->
                observedOptions.add(options.toList())
                Files.move(source, target, *options)
            },
        )
        val fileSystem = TestJvmAppFileSystem(tempRoot, writer)
        try {
            val target = File(tempRoot, "settings/payload.bin")
            val targetRef = FileRef(target.absolutePath)
            fileSystem.writeBytes(targetRef, "initial-payload".encodeToByteArray())
            fileSystem.writeBytes(targetRef, "updated-payload".encodeToByteArray())

            assertContentEquals("updated-payload".encodeToByteArray(), target.readBytes())
            assertEquals(2, createdTemps.size)
            createdTemps.forEach { temp ->
                assertEquals(target.parentFile.toPath().toAbsolutePath().normalize(), temp.parent)
                assertFalse(Files.exists(temp), "Temp file should not remain after move: $temp")
            }
            assertTrue(
                observedOptions.all {
                    StandardCopyOption.REPLACE_EXISTING in it && StandardCopyOption.ATOMIC_MOVE in it
                },
            )
            assertEquals(listOf("payload.bin"), target.parentFile.list()?.toList())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun writeBytesFailureDuringTempWriteOrMovePreservesPriorBytesAndDeletesTempFile() = runBlocking {
        val tempRoot = Files.createTempDirectory("jvm-app-fs-failure-test").toFile()
        try {
            val target = File(tempRoot, "settings/payload.bin")
            val targetRef = FileRef(target.absolutePath)
            val originalBytes = "prior-valid-bytes".encodeToByteArray()
            TestJvmAppFileSystem(tempRoot).writeBytes(targetRef, originalBytes)

            val writeFailingTemps = mutableListOf<Path>()
            val writeFailingFs = TestJvmAppFileSystem(
                tempRoot,
                AtomicFileWriter(
                    createTempFile = { parentDir, prefix, suffix ->
                        Files.createTempFile(parentDir, prefix, suffix).also(writeFailingTemps::add)
                    },
                    writeAndSync = { tempPath, _ ->
                        Files.write(tempPath, "partial-corrupt".encodeToByteArray())
                        throw IOException("Simulated mid-write disk error")
                    },
                ),
            )
            assertFailsWith<IOException> {
                writeFailingFs.writeBytes(targetRef, "new-bytes".encodeToByteArray())
            }
            assertContentEquals(originalBytes, target.readBytes())
            assertEquals(1, writeFailingTemps.size)
            assertFalse(Files.exists(writeFailingTemps.single()), "Temp file must be deleted on write failure")
            assertEquals(listOf("payload.bin"), target.parentFile.list()?.toList())

            val moveFailingTemps = mutableListOf<Path>()
            val moveFailingFs = TestJvmAppFileSystem(
                tempRoot,
                AtomicFileWriter(
                    createTempFile = { parentDir, prefix, suffix ->
                        Files.createTempFile(parentDir, prefix, suffix).also(moveFailingTemps::add)
                    },
                    moveFile = { _, _, _ ->
                        throw IOException("Simulated move failure")
                    },
                    isWindows = false,
                ),
            )
            assertFailsWith<IOException> {
                moveFailingFs.writeBytes(targetRef, "new-bytes".encodeToByteArray())
            }
            assertContentEquals(originalBytes, target.readBytes())
            assertEquals(1, moveFailingTemps.size)
            assertFalse(Files.exists(moveFailingTemps.single()), "Temp file must be deleted on move failure")
            assertEquals(listOf("payload.bin"), target.parentFile.list()?.toList())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun atomicMoveNotSupportedFallsBackToReplaceExisting() {
        val tempRoot = Files.createTempDirectory("jvm-app-fs-fallback-test").toFile()
        val observedOptions = mutableListOf<List<CopyOption>>()
        val writer = AtomicFileWriter(
            moveFile = { source, target, options ->
                observedOptions.add(options.toList())
                if (StandardCopyOption.ATOMIC_MOVE in options) {
                    throw AtomicMoveNotSupportedException(source.toString(), target.toString(), "unsupported")
                }
                Files.move(source, target, *options)
            },
        )
        try {
            val target = File(tempRoot, "fallback.bin")
            target.writeBytes("before".encodeToByteArray())
            writer.writeBytes(target, "after".encodeToByteArray())

            assertContentEquals("after".encodeToByteArray(), target.readBytes())
            assertEquals(2, observedOptions.size)
            assertEquals(
                listOf(StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE),
                observedOptions[0],
            )
            assertEquals(
                listOf(StandardCopyOption.REPLACE_EXISTING),
                observedOptions[1],
            )
            assertEquals(listOf("fallback.bin"), tempRoot.list()?.toList())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun windowsTransientLockFailureRetriesWithBoundedBackoffAndSucceeds() {
        val tempRoot = Files.createTempDirectory("jvm-app-fs-win-retry-ok").toFile()
        val sleepDelays = mutableListOf<Long>()
        var attempts = 0
        val writer = AtomicFileWriter(
            moveFile = { source, target, options ->
                attempts++
                when (attempts) {
                    1 -> throw AccessDeniedException(target.toString())
                    2 -> throw FileSystemException(source.toString(), target.toString(), "The process cannot access the file")
                    else -> Files.move(source, target, *options)
                }
            },
            sleep = { delayMs -> sleepDelays.add(delayMs) },
            isWindows = true,
            retryDelaysMs = longArrayOf(10L, 25L, 50L),
        )
        try {
            val target = File(tempRoot, "locked.bin")
            target.writeBytes("old".encodeToByteArray())
            writer.writeBytes(target, "new".encodeToByteArray())

            assertContentEquals("new".encodeToByteArray(), target.readBytes())
            assertEquals(3, attempts)
            assertEquals(listOf(10L, 25L), sleepDelays)
            assertEquals(listOf("locked.bin"), tempRoot.list()?.toList())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun windowsTransientLockFailureExhaustsRetriesPreservesTargetAndCleansTempFile() {
        val tempRoot = Files.createTempDirectory("jvm-app-fs-win-retry-exhaust").toFile()
        val sleepDelays = mutableListOf<Long>()
        var attempts = 0
        val writer = AtomicFileWriter(
            moveFile = { _, target, _ ->
                attempts++
                throw AccessDeniedException(target.toString())
            },
            sleep = { delayMs -> sleepDelays.add(delayMs) },
            isWindows = true,
            retryDelaysMs = longArrayOf(5L, 15L),
        )
        try {
            val target = File(tempRoot, "locked.bin")
            target.writeBytes("original".encodeToByteArray())

            assertFailsWith<AccessDeniedException> {
                writer.writeBytes(target, "replacement".encodeToByteArray())
            }
            assertContentEquals("original".encodeToByteArray(), target.readBytes())
            assertEquals(3, attempts)
            assertEquals(listOf(5L, 15L), sleepDelays)
            assertEquals(listOf("locked.bin"), tempRoot.list()?.toList())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun nonWindowsAccessDeniedDoesNotRetry() {
        val tempRoot = Files.createTempDirectory("jvm-app-fs-nonwin-noretry").toFile()
        val sleepDelays = mutableListOf<Long>()
        var attempts = 0
        val writer = AtomicFileWriter(
            moveFile = { _, target, _ ->
                attempts++
                throw AccessDeniedException(target.toString())
            },
            sleep = { delayMs -> sleepDelays.add(delayMs) },
            isWindows = false,
            retryDelaysMs = longArrayOf(5L, 15L),
        )
        try {
            val target = File(tempRoot, "readonly.bin")
            target.writeBytes("original".encodeToByteArray())

            assertFailsWith<AccessDeniedException> {
                writer.writeBytes(target, "replacement".encodeToByteArray())
            }
            assertEquals(1, attempts)
            assertTrue(sleepDelays.isEmpty())
            assertContentEquals("original".encodeToByteArray(), target.readBytes())
            assertEquals(listOf("readonly.bin"), tempRoot.list()?.toList())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun moveAtomicallyReplacesFileWithoutTempFileOrFsync() = runBlocking {
        val tempRoot = Files.createTempDirectory("jvm-app-fs-move-file-test").toFile()
        val observedOptions = mutableListOf<List<CopyOption>>()
        val writer = AtomicFileWriter(
            createTempFile = { _, _, _ -> error("moveAtomically must not create temporary files") },
            writeAndSync = { _, _ -> error("moveAtomically must not rewrite or call FileChannel.force") },
            moveFile = { source, target, options ->
                observedOptions.add(options.toList())
                Files.move(source, target, *options)
            },
        )
        val fileSystem = TestJvmAppFileSystem(tempRoot, writer)
        try {
            val source = File(tempRoot, "cache/staging/icon.png").apply {
                parentFile.mkdirs()
                writeBytes("staged-bytes".encodeToByteArray())
            }
            val target = File(tempRoot, "cache/gen/icon.png").apply {
                parentFile.mkdirs()
                writeBytes("previous-bytes".encodeToByteArray())
            }

            fileSystem.moveAtomically(FileRef(source.absolutePath), FileRef(target.absolutePath))

            assertFalse(source.exists(), "Source file should no longer exist after moveAtomically")
            assertTrue(target.isFile, "Target file should exist after moveAtomically")
            assertContentEquals("staged-bytes".encodeToByteArray(), target.readBytes())
            assertEquals(1, observedOptions.size)
            assertEquals(
                listOf(StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE),
                observedOptions.single(),
            )
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun moveAtomicallyMovesNonEmptyDirectoryOnSameVolume() = runBlocking {
        val tempRoot = Files.createTempDirectory("jvm-app-fs-move-dir-test").toFile()
        val fileSystem = TestJvmAppFileSystem(tempRoot)
        try {
            val sourceDir = File(tempRoot, "cache/icon-packs/pack-1")
            val nestedFile = File(sourceDir, "gen-1/icon-a.png").apply {
                parentFile.mkdirs()
                writeBytes("nested-icon".encodeToByteArray())
            }
            val retiredDir = File(tempRoot, "cache/icon-packs/.retiring-1")

            fileSystem.moveAtomically(FileRef(sourceDir.absolutePath), FileRef(retiredDir.absolutePath))

            assertFalse(sourceDir.exists(), "Original pack directory should no longer exist after retiring move")
            assertFalse(nestedFile.exists())
            val retiredNested = File(retiredDir, "gen-1/icon-a.png")
            assertTrue(retiredNested.isFile, "Nested file should be moved inside retired directory")
            assertContentEquals("nested-icon".encodeToByteArray(), retiredNested.readBytes())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun moveAtomicallyFallsBackOnAtomicMoveNotSupportedAndRetriesWindowsTransientLock() = runBlocking {
        val tempRoot = Files.createTempDirectory("jvm-app-fs-move-retry-test").toFile()
        val observedOptions = mutableListOf<List<CopyOption>>()
        val sleepDelays = mutableListOf<Long>()
        var attempts = 0
        val writer = AtomicFileWriter(
            createTempFile = { _, _, _ -> error("moveAtomically must not create temporary files") },
            writeAndSync = { _, _ -> error("moveAtomically must not rewrite or call FileChannel.force") },
            moveFile = { source, target, options ->
                observedOptions.add(options.toList())
                attempts++
                when (attempts) {
                    1 -> throw AtomicMoveNotSupportedException(source.toString(), target.toString(), "unsupported")
                    2 -> throw AccessDeniedException(target.toString())
                    else -> Files.move(source, target, *options)
                }
            },
            sleep = { delayMs -> sleepDelays.add(delayMs) },
            isWindows = true,
            retryDelaysMs = longArrayOf(10L, 25L),
        )
        val fileSystem = TestJvmAppFileSystem(tempRoot, writer)
        try {
            val source = File(tempRoot, "staging/icon.png").apply {
                parentFile.mkdirs()
                writeBytes("moved-bytes".encodeToByteArray())
            }
            val target = File(tempRoot, "final/icon.png")

            fileSystem.moveAtomically(FileRef(source.absolutePath), FileRef(target.absolutePath))

            assertFalse(source.exists())
            assertContentEquals("moved-bytes".encodeToByteArray(), target.readBytes())
            assertEquals(3, attempts)
            assertEquals(listOf(10L), sleepDelays)
            assertEquals<List<List<CopyOption>>>(
                listOf(
                    listOf(StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE),
                    listOf(StandardCopyOption.REPLACE_EXISTING),
                    listOf(StandardCopyOption.REPLACE_EXISTING),
                ),
                observedOptions,
            )
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
