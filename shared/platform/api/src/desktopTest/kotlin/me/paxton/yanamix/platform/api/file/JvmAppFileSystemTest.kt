package me.paxton.yanamix.platform.api.file

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class JvmAppFileSystemTest {
    private class TestJvmAppFileSystem(root: File) : JvmAppFileSystem() {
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
}
