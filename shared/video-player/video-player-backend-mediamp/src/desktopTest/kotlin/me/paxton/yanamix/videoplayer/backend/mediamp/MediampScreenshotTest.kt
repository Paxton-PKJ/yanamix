package me.paxton.yanamix.videoplayer.backend.mediamp

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import javax.imageio.ImageIO
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogLevel
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogger

/**
 * 截图产物的**受控验证**：用一个可编程的 writer 覆盖上游公开 API 表达不出来的失败面。
 *
 * 为什么必须这样测：上游 `Screenshots.takeScreenshot` 返回 `Unit`，把底层 `Boolean` 丢掉了——「调用返回」
 * 完全可能是「什么都没写」。而真正的调用方（PlayerRoute）只应该拿到「有可解码 PNG」或「局部失败」两种结果。
 * 本类逐条固定这两条边界：不产物 / 空文件 / 损坏 PNG / writer 抛错 / 取消 / 有效 PNG，以及每条路径上
 * 临时文件都必须被清掉。
 *
 * 不访问网络、不创建 mpv 实例：这里不测 native（那由 runtime 用例负责），只测「产物判定的语义」。
 */
class MediampScreenshotTest {

    @Test
    fun writerThatProducesNoFileFailsInsteadOfSucceeding() = runTest {
        val result = MediampScreenshot.capture(writePng = { path -> File(path).delete() })

        val failure = assertIs<PlayerResult.Failure>(result)
        assertIs<PlayerError.BackendFailure>(failure.error)
        assertTrue(
            failure.error.message.contains("not readable"),
            "a missing artefact must be reported as an unreadable result, was: ${failure.error.message}",
        )
    }

    @Test
    fun emptyFileFailsThePngCheck() = runTest {
        // createTempFile 已经建出一个 0 字节文件；writer 什么都不做即「写了 0 字节」这一真实失败模式。
        val result = MediampScreenshot.capture(writePng = { })

        val failure = assertIs<PlayerResult.Failure>(result)
        assertTrue(
            failure.error.message.contains("too short"),
            "an empty artefact must fail the PNG check, was: ${failure.error.message}",
        )
    }

    @Test
    fun corruptPngBytesAreRejected() = runTest {
        val corrupt = PNG_SIGNATURE + ByteArray(64) { 0x7F }
        val result = MediampScreenshot.capture(writePng = { path -> File(path).writeBytes(corrupt) })

        val failure = assertIs<PlayerResult.Failure>(result)
        assertTrue(
            failure.error.message.contains("decodable") || failure.error.message.contains("reader"),
            "corrupt bytes must be rejected by decoding, was: ${failure.error.message}",
        )
    }

    @Test
    fun nonPngBytesAreRejectedBeforeDecoding() = runTest {
        val result = MediampScreenshot.capture(
            writePng = { path -> File(path).writeBytes("this is not a png at all".toByteArray()) },
        )

        val failure = assertIs<PlayerResult.Failure>(result)
        assertTrue(
            failure.error.message.contains("PNG signature"),
            "a non-PNG artefact must fail the signature check, was: ${failure.error.message}",
        )
    }

    @Test
    fun writerFailureIsReportedLocally() = runTest {
        val result = MediampScreenshot.capture(
            writePng = { path -> File(path).writeBytes(PNG_SIGNATURE); throw java.io.IOException("disk full") },
        )

        val failure = assertIs<PlayerResult.Failure>(result)
        assertIs<PlayerError.BackendFailure>(failure.error)
        assertTrue(
            failure.error.message.contains("could not be produced"),
            "a throwing writer must surface locally, was: ${failure.error.message}",
        )
    }

    @Test
    fun runtimeFailureFromTheWriterIsAlsoReportedLocally() = runTest {
        // 上游是 native 调用，抛出的是任意运行时异常（不是 IOException）。这类异常同样必须落为**局部**
        // 失败，而不是从 captureScreenshot 逃逸出去打断播放页。
        val result = MediampScreenshot.capture(
            writePng = { throw IllegalStateException("native render context is gone") },
        )

        val failure = assertIs<PlayerResult.Failure>(result)
        assertIs<PlayerError.BackendFailure>(failure.error)
        assertTrue(
            failure.error.message.contains("native render context is gone"),
            "a runtime failure must be reported locally with its cause, was: ${failure.error.message}",
        )
    }

    @Test
    fun vmLevelErrorIsNotSwallowedAsAFailure() = runTest {
        // Error（OOM 等）不是「截图失败」：必须继续向上抛，不能被 catch(Exception) 伪装成局部失败。
        var caught: Throwable? = null
        try {
            MediampScreenshot.capture(writePng = { throw OutOfMemoryError("boom") })
        } catch (error: Throwable) {
            caught = error
        }

        assertIs<OutOfMemoryError>(caught, "a VM-level Error must propagate, not be turned into a failure")
    }

    @Test
    fun externalCancellationDuringTheWriteStillRemovesTheTempFile() = runTest {
        // 取消发生在 writer 挂起期间（不是 writer 自己抛 CancellationException）：创建与清理在同一作用域，
        // finally 仍持有 tempFile 引用，必须删掉它。这正是旧结构（创建单独放在会被取消的 withContext 里）
        // 会留下孤儿文件的路径。
        var produced: File? = null
        val writing = CompletableDeferred<Unit>()
        val job = launch {
            MediampScreenshot.capture(
                createTempFile = { File.createTempFile("yanamix-screenshot-test-", ".png").also { produced = it } },
                writePng = { writing.complete(Unit); awaitCancellation() },
            )
        }
        writing.await()
        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertFalse(
            assertNotNull(produced, "the temp file must have been created before the cancel").exists(),
            "a cancellation while the writer is in flight must still remove the temp file",
        )
    }

    @Test
    fun cleanupFailureIsObservableAndKeepsTheSuccessfulResult() = runTest {
        // delete() 失败（返回 false 且文件仍在）不得静默忽略，也不得把已成功的捕获变成失败；本用例断言
        // 告警通过 PlayerDiagnosticLogger 报告（可观察），且结果仍是 Success。
        val real = File.createTempFile("yanamix-screenshot-test-", ".png").apply { deleteOnExit() }
        val bytes = pngBytes(width = 3, height = 3)
        val logged = mutableListOf<Triple<PlayerDiagnosticLogLevel, String, String>>()
        val logger = PlayerDiagnosticLogger { level, tag, message, _ ->
            logged += Triple(level, tag, message)
        }
        val result = try {
            MediampScreenshot.capture(
                createTempFile = { UndeletableFile(real.path) },
                writePng = { path -> File(path).writeBytes(bytes) },
                diagnosticLogger = logger,
            )
        } finally {
            real.delete()
        }

        assertIs<PlayerResult.Success<me.paxton.yanamix.videoplayer.api.PlayerScreenshot>>(result)
        assertTrue(
            logged.any { (level, _, message) ->
                level == PlayerDiagnosticLogLevel.Warning &&
                    message.contains("could not delete the temporary screenshot file")
            },
            "a failed cleanup must be reported observably via PlayerDiagnosticLogger, captured was: $logged",
        )
    }

    @Test
    fun validPngComesBackWithItsDecodedSize() = runTest {
        val bytes = pngBytes(width = 7, height = 5)
        var produced: File? = null
        val result = MediampScreenshot.capture(
            createTempFile = { File.createTempFile("yanamix-screenshot-test-", ".png").also { produced = it } },
            writePng = { path -> File(path).writeBytes(bytes) },
        )

        val success = assertIs<PlayerResult.Success<me.paxton.yanamix.videoplayer.api.PlayerScreenshot>>(result)
        assertContentEquals(bytes, success.value.pngBytes, "the returned bytes must be the produced PNG verbatim")
        assertEquals(7, success.value.width)
        assertEquals(5, success.value.height)
        assertFalse(assertNotNull(produced, "the injected temp file must have been created").exists(),
            "the temporary PNG must be removed after a successful capture")
    }

    @Test
    fun temporaryFileIsRemovedOnFailureToo() = runTest {
        var produced: File? = null
        val result = MediampScreenshot.capture(
            createTempFile = { File.createTempFile("yanamix-screenshot-test-", ".png").also { produced = it } },
            writePng = { },
        )

        assertIs<PlayerResult.Failure>(result)
        assertFalse(assertNotNull(produced).exists(), "the temporary PNG must be removed on the failure path too")
    }

    @Test
    fun cancellationPropagatesAndStillCleansUp() = runTest {
        var produced: File? = null
        var caught: Throwable? = null
        try {
            MediampScreenshot.capture(
                createTempFile = { File.createTempFile("yanamix-screenshot-test-", ".png").also { produced = it } },
                writePng = { throw CancellationException("cancelled by the caller") },
            )
        } catch (error: Throwable) {
            caught = error
        }

        assertIs<CancellationException>(caught, "a caller cancellation must not be turned into a local failure")
        assertFalse(assertNotNull(produced).exists(), "cancellation must still remove the temporary PNG")
    }

    private fun pngBytes(width: Int, height: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        for (x in 0 until width) {
            for (y in 0 until height) {
                image.setRGB(x, y, 0xFF00FF00.toInt())
            }
        }
        val out = ByteArrayOutputStream()
        ImageIO.write(image, "png", out)
        return out.toByteArray()
    }

    private companion object {
        val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    }
}

/** 模拟「删除失败」的受控文件：`delete()` 恒失败、`exists()` 恒为真，用来验证清理失败是被显式处理的。 */
private class UndeletableFile(path: String) : File(path) {
    override fun delete(): Boolean = false

    override fun exists(): Boolean = true
}
